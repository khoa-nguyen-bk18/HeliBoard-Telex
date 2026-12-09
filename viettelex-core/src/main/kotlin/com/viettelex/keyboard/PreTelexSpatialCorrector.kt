package com.viettelex.keyboard

import kotlin.math.hypot
import kotlin.math.sqrt

/** A single letter keypress with its touch coordinates in keyboard pixel space. */
data class RawTouchEvent(
    val pressedChar: Char,
    val touchX: Float,
    val touchY: Float,
)

/** Geometry of a single key on the active keyboard layout. */
data class KeyGeometry(
    val char: Char,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
)

/** Ranked candidate returned by [PreTelexSpatialCorrector]. */
data class ScoredCandidate(
    val decodedWord: String,
    val rawSequence: String,
    val spatialScore: Float,
    val languageScore: Float,
    val totalScore: Float,
    val allowAutoCommit: Boolean = true,
)

/** Result of Pre-Telex spatial correction at a word boundary or during typing. */
data class CorrectionResult(
    val bestAutoCommit: String?,
    val suggestions: List<String>,
    val candidates: List<ScoredCandidate>,
)

interface KeyboardGeometryProvider {
    fun getKey(char: Char): KeyGeometry?

    /** Returns up to [limit] keys with normalized distance <= [maxNormDist] from `(x, y)`, sorted closest-first. */
    fun getNearestKeys(
        x: Float,
        y: Float,
        maxNormDist: Float = 1.45f,
        limit: Int = 4,
    ): List<Pair<KeyGeometry, Float>>
}

interface TelexDecoder {
    /** Stateless Telex decode without boundary English auto-restore (e.g., `"chaos"` -> `"cháo"`). */
    fun decode(rawInput: String): String
}

interface SpatialDictionaryProvider {
    /** Wide check for Stage 1 fast-path gate so valid/rare/teencode syllables are never touched. */
    fun isValidVietnameseSyllable(word: String): Boolean

    /** Strict lexicon check for Stage 3 candidates so auto-commit only targets real syllables. */
    fun isKnownVietnameseLexiconWord(word: String): Boolean

    fun isEnglishOrUserWord(rawInput: String): Boolean

    /** Log-probability (negative, closer to 0 = more frequent). */
    fun getVietnameseLogProb(syllable: String, prevWord: String?): Float
}

/** Flat 26-letter [KeyboardGeometryProvider] implementation with optional QWERTY default for JVM tests. */
class MapKeyboardGeometry(keys: Iterable<KeyGeometry>) : KeyboardGeometryProvider {
    private val byChar = arrayOfNulls<KeyGeometry>(26)
    private val allKeys: Array<KeyGeometry>

    init {
        val list = ArrayList<KeyGeometry>(26)
        for (k in keys) {
            val c = k.char.lowercaseChar()
            if (c in 'a'..'z' && k.width > 0f && k.height > 0f) {
                val idx = c - 'a'
                if (byChar[idx] == null) {
                    val norm = if (k.char == c) k else k.copy(char = c)
                    byChar[idx] = norm
                    list.add(norm)
                }
            }
        }
        allKeys = list.toTypedArray()
    }

    override fun getKey(char: Char): KeyGeometry? {
        val c = char.lowercaseChar()
        if (c !in 'a'..'z') return null
        return byChar[c - 'a']
    }

    override fun getNearestKeys(
        x: Float,
        y: Float,
        maxNormDist: Float,
        limit: Int,
    ): List<Pair<KeyGeometry, Float>> {
        if (allKeys.isEmpty() || limit <= 0) return emptyList()
        val maxDistSq = maxNormDist * maxNormDist
        if (limit <= 4) {
            // Fast insertion-selected top-K using squared distances (avoids hypot & List sort on all 26 keys)
            val topKeys = arrayOfNulls<KeyGeometry>(limit)
            val topDistSq = FloatArray(limit)
            var count = 0
            for (k in allKeys) {
                val dx = (x - k.centerX) / k.width
                val dy = (y - k.centerY) / k.height
                val distSq = dx * dx + dy * dy
                if (distSq > maxDistSq) continue
                if (count < limit || distSq < topDistSq[count - 1]) {
                    var pos = if (count < limit) count else limit - 1
                    while (pos > 0 && distSq < topDistSq[pos - 1]) {
                        topKeys[pos] = topKeys[pos - 1]
                        topDistSq[pos] = topDistSq[pos - 1]
                        pos--
                    }
                    topKeys[pos] = k
                    topDistSq[pos] = distSq
                    if (count < limit) count++
                }
            }
            if (count == 0) return emptyList()
            val out = ArrayList<Pair<KeyGeometry, Float>>(count)
            for (i in 0 until count) {
                out.add(topKeys[i]!! to sqrt(topDistSq[i]))
            }
            return out
        }

        val matches = ArrayList<Pair<KeyGeometry, Float>>(limit + 2)
        for (k in allKeys) {
            val dx = (x - k.centerX) / k.width
            val dy = (y - k.centerY) / k.height
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq) {
                matches.add(k to sqrt(distSq))
            }
        }
        if (matches.size > 1) {
            matches.sortBy { it.second }
        }
        return if (matches.size > limit) matches.subList(0, limit) else matches
    }

    companion object {
        private val QWERTY_ROWS = listOf(
            "qwertyuiop" to 0.0f,
            "asdfghjkl" to 0.5f,
            "zxcvbnm" to 1.5f,
        )

        fun qwertyDefault(keyWidth: Float = 100f, keyHeight: Float = 140f): MapKeyboardGeometry {
            val keys = ArrayList<KeyGeometry>(26)
            QWERTY_ROWS.forEachIndexed { row, (chars, offset) ->
                chars.forEachIndexed { col, ch ->
                    keys.add(
                        KeyGeometry(
                            char = ch,
                            centerX = (offset + col + 0.5f) * keyWidth,
                            centerY = (row + 0.5f) * keyHeight,
                            width = keyWidth,
                            height = keyHeight,
                        )
                    )
                }
            }
            return MapKeyboardGeometry(keys)
        }
    }
}

/**
 * 4-stage Pre-Telex Spatial Correction pipeline:
 * 1. Fast-Path Gate (valid VN syllable / known English / non-letter / length)
 * 2. Pruned Candidate Generation: Edit-1 substitution, Adjacent Swap, Fat-Finger Deletion, Targeted Edit-2
 * 3. Stateless Telex re-decode + strict lexicon filter + deduplication
 * 4. 2D Gaussian spatial + language scoring & confidence gate
 *
 * Not thread-safe: each thread/caller should own its own instance to reuse scratch buffers.
 */
class PreTelexSpatialCorrector(
    private val geometry: KeyboardGeometryProvider,
    private val telex: TelexDecoder,
    private val dict: SpatialDictionaryProvider,
    private val sigma: Float = 0.55f,
    private val langWeight: Float = 0.35f,
    private val swapPenalty: Float = -1.4f,
    private val duplicateDeletionPenalty: Float = -1.7f,
    private val adjacentDeletionPenalty: Float = -1.75f,
    private val autoCommitThreshold: Float = -6.5f,
    private val shortSubstMinBaseCost: Float = 0.1225f,
    private val shortSubstMaxNeighborDist: Float = 0.72f,
    private val substMinBaseCost: Float = 0.0225f,
    private val substMaxNeighborDist: Float = 0.92f,
) {
    private val twoSigmaSq = 2f * sigma * sigma
    private val workingChars = CharArray(12)
    private val deleteChars = CharArray(12)
    private val baseCosts = FloatArray(12)

    private class PoolEntry(
        var rawSeq: String,
        var spatialScore: Float,
        var allowAutoCommit: Boolean,
    )

    private val validPool = HashMap<String, PoolEntry>(32)

    fun correct(
        events: List<RawTouchEvent>,
        currentDecoded: String,
        prevWord: String? = null,
    ): CorrectionResult? {
        val n = events.size
        if (n < 2 || n > 11) return null

        for (i in 0 until n) {
            val c = events[i].pressedChar
            if (c !in 'a'..'z' && c !in 'A'..'Z') return null
            workingChars[i] = c.lowercaseChar()
        }
        val lowerRaw = String(workingChars, 0, n)
        val lowerCurrent = currentDecoded.lowercase()

        // Stage 1: Fast-Path Gate
        if (dict.isValidVietnameseSyllable(lowerCurrent)) return null
        if (dict.isEnglishOrUserWord(lowerRaw)) return null

        var baseCostSum = 0f
        for (i in 0 until n) {
            val pressedKey = geometry.getKey(workingChars[i])
            val cost = if (pressedKey != null) squaredNormDist(events[i], pressedKey) else 0f
            baseCosts[i] = cost
            baseCostSum += cost
        }
        val baseSpatialScore = -baseCostSum / twoSigmaSq
        val perPosNeighbors = Array(n) { i ->
            geometry.getNearestKeys(events[i].touchX, events[i].touchY, maxNormDist = 1.45f, limit = 4)
        }

        validPool.clear()

        fun evaluateAndRecord(buf: CharArray, len: Int, spatialScore: Float, allowAutoCommit: Boolean) {
            val rawCandidate = String(buf, 0, len)
            val decoded = telex.decode(rawCandidate).lowercase()
            if (!dict.isKnownVietnameseLexiconWord(decoded)) return

            val existing = validPool[decoded]
            if (existing == null || spatialScore > existing.spatialScore ||
                (spatialScore == existing.spatialScore && allowAutoCommit && !existing.allowAutoCommit)
            ) {
                if (existing == null) {
                    validPool[decoded] = PoolEntry(rawCandidate, spatialScore, allowAutoCommit)
                } else {
                    existing.rawSeq = rawCandidate
                    existing.spatialScore = spatialScore
                    existing.allowAutoCommit = allowAutoCommit
                }
            }
        }

        if (n <= 10) {
            // Stage 2A: Edit-1 substitution
            for (i in 0 until n) {
                val origChar = workingChars[i]
                val origCost = baseCosts[i]
                for ((neighborKey, normDist) in perPosNeighbors[i]) {
                    if (neighborKey.char == origChar) continue
                    workingChars[i] = neighborKey.char
                    val delta = -(normDist * normDist - origCost) / twoSigmaSq
                    evaluateAndRecord(
                        workingChars,
                        n,
                        baseSpatialScore + delta,
                        allowAutoCommit = hasSubstitutionSpatialEvidence(n, origCost, normDist),
                    )
                }
                workingChars[i] = origChar
            }

            // Stage 2B: Adjacent Swap (restrict auto-commit to n >= 4 to avoid 3-letter slang like "nma" -> "nam")
            for (i in 0 until n - 1) {
                if (workingChars[i] == workingChars[i + 1]) continue
                swap(workingChars, i, i + 1)
                evaluateAndRecord(workingChars, n, baseSpatialScore + swapPenalty, allowAutoCommit = n >= 4)
                swap(workingChars, i, i + 1)
            }
        }

        // Stage 2D: Fat-Finger Deletion (extra accidental tap on duplicate or adjacent key)
        if (n in 3..11) {
            for (i in 0 until n) {
                val ch = workingChars[i]
                val isDuplicate = (i > 0 && workingChars[i - 1] == ch) ||
                    (i + 1 < n && workingChars[i + 1] == ch)
                val isAdjacentBrush = !isDuplicate && (
                    (i > 0 && keysAreAdjacent(ch, workingChars[i - 1])) ||
                        (i + 1 < n && keysAreAdjacent(ch, workingChars[i + 1]))
                    )
                if (!isDuplicate && !isAdjacentBrush) continue

                if (i > 0) System.arraycopy(workingChars, 0, deleteChars, 0, i)
                if (i + 1 < n) System.arraycopy(workingChars, i + 1, deleteChars, i, n - i - 1)
                val penalty = if (isDuplicate) duplicateDeletionPenalty else adjacentDeletionPenalty
                val scoreWithoutI = baseSpatialScore + baseCosts[i] / twoSigmaSq + penalty
                val allowDeleteCommit = when {
                    n < 4 -> false
                    isDuplicate -> true
                    n == 4 -> baseCosts[i] >= substMinBaseCost
                    else -> true
                }
                evaluateAndRecord(deleteChars, n - 1, scoreWithoutI, allowAutoCommit = allowDeleteCommit)
            }
        }

        // Stage 2C: Targeted Edit-2 fallback (only if Edit-1, Swap, and Deletion found nothing)
        if (validPool.isEmpty() && n in 3..10) {
            var idx1 = -1
            var idx2 = -1
            var max1 = -1f
            var max2 = -1f
            for (i in 0 until n) {
                val c = baseCosts[i]
                if (c > max1) {
                    max2 = max1; idx2 = idx1
                    max1 = c; idx1 = i
                } else if (c > max2) {
                    max2 = c; idx2 = i
                }
            }
            if (idx1 >= 0 && idx2 >= 0) {
                val orig1 = workingChars[idx1]
                val orig2 = workingChars[idx2]
                val neighbors1 = perPosNeighbors[idx1]
                val neighbors2 = perPosNeighbors[idx2]
                val lim1 = minOf(3, neighbors1.size)
                val lim2 = minOf(3, neighbors2.size)
                for (a in 0 until lim1) {
                    val (key1, dist1) = neighbors1[a]
                    for (b in 0 until lim2) {
                        val (key2, dist2) = neighbors2[b]
                        if (key1.char == orig1 && key2.char == orig2) continue
                        workingChars[idx1] = key1.char
                        workingChars[idx2] = key2.char
                        val delta = -((dist1 * dist1 - baseCosts[idx1]) + (dist2 * dist2 - baseCosts[idx2])) / twoSigmaSq
                        val ok1 = key1.char == orig1 || hasSubstitutionSpatialEvidence(n, baseCosts[idx1], dist1)
                        val ok2 = key2.char == orig2 || hasSubstitutionSpatialEvidence(n, baseCosts[idx2], dist2)
                        evaluateAndRecord(workingChars, n, baseSpatialScore + delta, allowAutoCommit = ok1 && ok2)
                    }
                }
                workingChars[idx1] = orig1
                workingChars[idx2] = orig2
            }
        }

        if (validPool.isEmpty()) return null

        val caseRef = currentDecoded.ifEmpty {
            buildString(n) { events.forEach { append(it.pressedChar) } }
        }
        val ranked = ArrayList<ScoredCandidate>(validPool.size)
        for ((decoded, entry) in validPool) {
            val langScore = dict.getVietnameseLogProb(decoded, prevWord)
            val total = entry.spatialScore + langWeight * langScore
            ranked.add(
                ScoredCandidate(
                    decodedWord = preserveCase(decoded, caseRef),
                    rawSequence = entry.rawSeq,
                    spatialScore = entry.spatialScore,
                    languageScore = langScore,
                    totalScore = total,
                    allowAutoCommit = entry.allowAutoCommit,
                )
            )
        }
        ranked.sortByDescending { it.totalScore }

        val best = ranked[0]
        val autoCommit = if (best.allowAutoCommit && best.totalScore >= autoCommitThreshold) {
            best.decodedWord
        } else {
            null
        }
        return CorrectionResult(
            bestAutoCommit = autoCommit,
            suggestions = ranked.take(3).map { it.decodedWord },
            candidates = ranked,
        )
    }

    private fun hasSubstitutionSpatialEvidence(wordLen: Int, origCost: Float, neighborDist: Float): Boolean =
        when {
            wordLen <= 2 -> false
            wordLen == 3 -> origCost >= shortSubstMinBaseCost && neighborDist <= shortSubstMaxNeighborDist
            else -> origCost >= substMinBaseCost || neighborDist <= substMaxNeighborDist
        }

    private fun keysAreAdjacent(a: Char, b: Char): Boolean {
        val ka = geometry.getKey(a) ?: return false
        val kb = geometry.getKey(b) ?: return false
        val avgW = (ka.width + kb.width) * 0.5f
        val avgH = (ka.height + kb.height) * 0.5f
        val dist = hypot((ka.centerX - kb.centerX) / avgW, (ka.centerY - kb.centerY) / avgH)
        return dist <= 1.45f
    }

    private fun squaredNormDist(ev: RawTouchEvent, key: KeyGeometry): Float {
        val dx = (ev.touchX - key.centerX) / key.width
        val dy = (ev.touchY - key.centerY) / key.height
        return dx * dx + dy * dy
    }

    private fun swap(arr: CharArray, i: Int, j: Int) {
        val tmp = arr[i]
        arr[i] = arr[j]
        arr[j] = tmp
    }

    private fun preserveCase(target: String, original: String): String = when {
        original.isEmpty() -> target
        original.any { it.isLetter() } && original.none { it.isLowerCase() } -> target.uppercase()
        original.first().isUpperCase() -> target.replaceFirstChar { it.uppercase() }
        else -> target
    }
}
