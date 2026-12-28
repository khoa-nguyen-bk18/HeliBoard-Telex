package com.viettelex.keyboard

import com.viettelex.telexcore.EnglishWordLookup

/**
 * Computes a 26-letter (`'a'..'z'`) probability distribution over the next physical key
 * in **Telex key space**, projecting compatible Vietnamese syllables from `vnlexicon.bin`
 * across three channels (next base letter, missing quality/đ mark, missing tone mark) and
 * blending with an English prefix distribution for seamless bilingual code-switching.
 */
class TelexNextKeyModel {
    private val wordStartViPriors: FloatArray by lazy {
        val b = VNLexicon2Data.blob
        val mass = FloatArray(26)
        var sum = 0f
        for (id in 0 until VNLexicon2Data.count) {
            val start = b.offsets[id]
            val c = b.foldedByte(start) - 'a'.code
            if (c in 0..25) {
                val w = (b.freq(id) + 1).toFloat()
                mass[c] += w
                sum += w
            }
        }
        if (sum > 0f) {
            for (i in 0 until 26) mass[i] /= sum
        }
        mass
    }

    private val englishSortedWords: Array<String> by lazy {
        EnglishWordLookup.allWordsForPrefixIndex().toTypedArray()
    }

    private val wordStartEnPriors: FloatArray by lazy {
        val mass = FloatArray(26)
        var sum = 0f
        for (w in englishSortedWords) {
            val c = w[0] - 'a'
            if (c in 0..25) {
                mass[c] += 1f
                sum += 1f
            }
        }
        if (sum > 0f) {
            for (i in 0 until 26) mass[i] /= sum
        }
        mass
    }

    private val wordStartBlendedPriors: FloatArray by lazy {
        val vi = wordStartViPriors
        val en = wordStartEnPriors
        FloatArray(26) { i -> 0.75f * vi[i] + 0.25f * en[i] }
    }

    fun computeNextKeyPriors(
        composedPrefix: String,
        rawPrefix: String,
        freeMarking: Boolean = true,
        simpleTelex: Boolean = true,
        previousWordEnglish: Boolean = false,
    ): FloatArray? {
        if (composedPrefix.isEmpty()) {
            return if (previousWordEnglish) null else wordStartBlendedPriors.copyOf()
        }

        val dec = VNSuggest.decompose(composedPrefix) ?: return null
        val prefixLen = dec.size
        var prefixTone = 0
        var prefixHasMark = false
        var prefixHasVowel = false
        for (d in dec) {
            val a = d and 0xFF
            val q = a shr 3
            val t = a and 7
            if (q != 0) prefixHasMark = true
            if (t != 0 && prefixTone == 0) prefixTone = t
            val base = (d shr 8).toChar()
            if (isBaseVowel(base)) prefixHasVowel = true
        }
        val prefixHasTone = prefixTone != 0

        // 1. Vietnamese Telex-Space projection
        val viMass = FloatArray(26)
        var viSum = 0f
        val b = VNLexicon2Data.blob
        val range = VNSuggest.range(dec)

        for (id in range) {
            val start = b.offsets[id]
            val end = b.offsets[id + 1]
            val len = end - start
            if (len < prefixLen) continue

            // Quality compatibility on prefix positions
            var qOk = true
            for (i in 0 until prefixLen) {
                val preQ = (dec[i] and 0xFF) shr 3
                if (preQ != 0) {
                    val candQ = b.attr(start + i) shr 3
                    if (preQ != candQ) {
                        qOk = false
                        break
                    }
                }
            }
            if (!qOk) continue

            // Syllable tone across entire word (handles free-marking tone relocation)
            var sylTone = 0
            for (i in 0 until len) {
                val t = b.attr(start + i) and 7
                if (t != 0) {
                    sylTone = t
                    break
                }
            }
            if (prefixHasTone && sylTone != prefixTone) continue

            val w = (b.freq(id) + 1).toFloat()

            // Channel 1: Append next base letter
            if (len > prefixLen) {
                val nextBase = b.foldedByte(start + prefixLen) - 'a'.code
                val nextQ = b.attr(start + prefixLen) shr 3
                if (nextBase in 0..25) {
                    val lastPreQ = (dec[prefixLen - 1] and 0xFF) shr 3
                    val lastCandQ = b.attr(start + prefixLen - 1) shr 3
                    val immediateMarkPending = lastPreQ == 0 && lastCandQ != 0
                    val add = w * (if (immediateMarkPending) 0.85f else 1.0f)
                    viMass[nextBase] += add
                    viSum += add

                    if (nextBase == ('u' - 'a') && nextQ == 2 && (prefixLen >= 1 || !simpleTelex)) {
                        val wAdd = w * 0.35f
                        viMass['w' - 'a'] += wAdd
                        viSum += wAdd
                    }
                }
            }

            // Channel 2: Missing quality / đ mark on already-typed letters
            var addedW = false
            for (i in 0 until prefixLen) {
                val preQ = (dec[i] and 0xFF) shr 3
                if (preQ != 0) continue
                val candQ = b.attr(start + i) shr 3
                if (candQ == 0) continue
                val baseChar = (dec[i] shr 8).toChar()
                val telexKey = qualityTelexKey(baseChar, candQ) ?: continue
                if (telexKey == 'w') {
                    if (addedW) continue
                    addedW = true
                }
                val factor = when {
                    i == prefixLen - 1 -> 1.0f
                    freeMarking -> 0.40f
                    else -> 0f
                }
                if (factor > 0f) {
                    val add = w * factor
                    viMass[telexKey - 'a'] += add
                    viSum += add
                }
            }

            // Channel 3: Missing tone mark
            if (!prefixHasTone && sylTone != 0 && prefixHasVowel) {
                val toneKey = toneTelexKey(sylTone)
                if (toneKey != null) {
                    val factor = when {
                        len == prefixLen -> 1.20f
                        freeMarking -> 0.35f
                        else -> 0f
                    }
                    if (factor > 0f) {
                        val add = w * factor
                        viMass[toneKey - 'a'] += add
                        viSum += add
                    }
                }
            }
        }

        // 2. English prefix distribution (only when pure ASCII without Vietnamese marks)
        val enMass = FloatArray(26)
        var enSum = 0f
        if (!prefixHasMark && !prefixHasTone && rawPrefix.isNotEmpty()) {
            val rawLower = rawPrefix.lowercase()
            if (rawLower.all { it in 'a'..'z' }) {
                enSum = accumulateEnglishPrefix(rawLower, enMass)
            }
        }

        if (viSum > 0f) {
            for (i in 0 until 26) viMass[i] /= viSum
        }
        if (enSum > 0f) {
            for (i in 0 until 26) enMass[i] /= enSum
        }

        return when {
            previousWordEnglish -> if (enSum > 0f) enMass else null
            prefixHasMark || prefixHasTone -> if (viSum > 0f) viMass else null
            viSum == 0f && enSum == 0f -> null
            viSum == 0f -> enMass
            enSum == 0f -> viMass
            else -> FloatArray(26) { i -> 0.72f * viMass[i] + 0.28f * enMass[i] }
        }
    }

    private fun accumulateEnglishPrefix(prefix: String, outMass: FloatArray): Float {
        val words = englishSortedWords
        val n = words.size
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid] < prefix) lo = mid + 1 else hi = mid
        }
        var sum = 0f
        var idx = lo
        val pLen = prefix.length
        while (idx < n && words[idx].startsWith(prefix)) {
            val w = words[idx]
            if (w.length > pLen) {
                val c = w[pLen] - 'a'
                if (c in 0..25) {
                    outMass[c] += 1f
                    sum += 1f
                }
            }
            idx++
        }
        return sum
    }

    companion object {
        private fun isBaseVowel(c: Char): Boolean =
            c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y'

        private fun qualityTelexKey(base: Char, q: Int): Char? = when (base) {
            'a' -> when (q) {
                1 -> 'a'
                2 -> 'w'
                else -> null
            }
            'e' -> if (q == 1) 'e' else null
            'o' -> when (q) {
                1 -> 'o'
                2 -> 'w'
                else -> null
            }
            'u' -> if (q == 2) 'w' else null
            'd' -> if (q == 3) 'd' else null
            else -> null
        }

        private fun toneTelexKey(tone: Int): Char? = when (tone) {
            1 -> 's'
            2 -> 'f'
            3 -> 'r'
            4 -> 'x'
            5 -> 'j'
            else -> null
        }
    }
}
