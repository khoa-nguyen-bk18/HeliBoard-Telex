package com.viettelex.keyboard

import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

data class HandBiasSummary(
    val leftDx: Float,
    val leftDy: Float,
    val leftCount: Int,
    val rightDx: Float,
    val rightDy: Float,
    val rightCount: Int,
    val totalSamples: Int,
)

/**
 * Thread-safe hierarchical EMA touch-offset learner.
 * Learns per-hand (left/right thumb) and per-key normalized `(dx, dy)` offsets from
 * clean, uncorrected taps only, with outlier rejection and hard anti-drift clamping.
 */
class AdaptiveTouchProfile(
    private val keyAlpha: Float = 0.08f,
    private val handAlpha: Float = 0.03f,
    private val maxOffsetX: Float = 0.22f,
    private val maxOffsetY: Float = 0.22f,
    private val maxRawSampleDist: Float = 0.45f,
    private val handWarmupPrior: Float = 10f,
    private val keyShrinkagePrior: Float = 8f,
) {
    private val keyDx = FloatArray(26)
    private val keyDy = FloatArray(26)
    private val keyCount = IntArray(26)

    private var leftDx = 0f
    private var leftDy = 0f
    private var leftCount = 0

    private var rightDx = 0f
    private var rightDy = 0f
    private var rightCount = 0

    @Volatile
    var version: Long = 0L
        private set

    val totalSamples: Int
        @Synchronized get() = leftCount + rightCount

    @Synchronized
    fun hasLearnedOffsets(): Boolean = leftCount > 0 || rightCount > 0

    @Synchronized
    fun observeCleanTap(
        char: Char,
        touchX: Float,
        touchY: Float,
        baseKey: KeyGeometry,
    ): Boolean {
        val c = char.lowercaseChar()
        val idx = c - 'a'
        if (idx !in 0..25 || baseKey.width <= 0f || baseKey.height <= 0f) return false

        val dx = (touchX - baseKey.centerX) / baseKey.width
        val dy = (touchY - baseKey.centerY) / baseKey.height
        if (abs(dx) > maxRawSampleDist || abs(dy) > maxRawSampleDist) return false

        val kc = keyCount[idx]
        val effKeyAlpha = maxOf(keyAlpha, 1f / (kc + 1))
        keyDx[idx] = (keyDx[idx] + effKeyAlpha * (dx - keyDx[idx])).coerceIn(-maxOffsetX, maxOffsetX)
        keyDy[idx] = (keyDy[idx] + effKeyAlpha * (dy - keyDy[idx])).coerceIn(-maxOffsetY, maxOffsetY)
        keyCount[idx] = kc + 1

        if (c in LEFT_HAND_CHARS) {
            val effHandAlpha = maxOf(handAlpha, 1f / (leftCount + 1))
            leftDx = (leftDx + effHandAlpha * (dx - leftDx)).coerceIn(-maxOffsetX, maxOffsetX)
            leftDy = (leftDy + effHandAlpha * (dy - leftDy)).coerceIn(-maxOffsetY, maxOffsetY)
            leftCount++
        } else if (c in RIGHT_HAND_CHARS) {
            val effHandAlpha = maxOf(handAlpha, 1f / (rightCount + 1))
            rightDx = (rightDx + effHandAlpha * (dx - rightDx)).coerceIn(-maxOffsetX, maxOffsetX)
            rightDy = (rightDy + effHandAlpha * (dy - rightDy)).coerceIn(-maxOffsetY, maxOffsetY)
            rightCount++
        }

        version++
        return true
    }

    @Synchronized
    fun observeCleanWord(
        events: List<RawTouchEvent>,
        baseGeometry: KeyboardGeometryProvider,
        snappedFlags: BooleanArray? = null,
    ): Int {
        var accepted = 0
        for (i in events.indices) {
            if (snappedFlags != null && i < snappedFlags.size && snappedFlags[i]) continue
            val ev = events[i]
            val key = baseGeometry.getKey(ev.pressedChar) ?: continue
            if (observeCleanTap(ev.pressedChar, ev.touchX, ev.touchY, key)) {
                accepted++
            }
        }
        return accepted
    }

    @Synchronized
    fun getOffsetX(char: Char): Float {
        val c = char.lowercaseChar()
        val idx = c - 'a'
        if (idx !in 0..25) return 0f
        val (handDx, handCount) = handXAndCount(c)
        val wHand = if (handCount > 0) handCount / (handCount + handWarmupPrior) else 0f
        val kc = keyCount[idx]
        val wKey = if (kc > 0) kc / (kc + keyShrinkagePrior) else 0f
        return (wKey * keyDx[idx] + (1f - wKey) * (wHand * handDx)).coerceIn(-maxOffsetX, maxOffsetX)
    }

    @Synchronized
    fun getOffsetY(char: Char): Float {
        val c = char.lowercaseChar()
        val idx = c - 'a'
        if (idx !in 0..25) return 0f
        val (handDy, handCount) = handYAndCount(c)
        val wHand = if (handCount > 0) handCount / (handCount + handWarmupPrior) else 0f
        val kc = keyCount[idx]
        val wKey = if (kc > 0) kc / (kc + keyShrinkagePrior) else 0f
        return (wKey * keyDy[idx] + (1f - wKey) * (wHand * handDy)).coerceIn(-maxOffsetY, maxOffsetY)
    }

    @Synchronized
    fun handSummary(): HandBiasSummary = HandBiasSummary(
        leftDx = leftDx,
        leftDy = leftDy,
        leftCount = leftCount,
        rightDx = rightDx,
        rightDy = rightDy,
        rightCount = rightCount,
        totalSamples = leftCount + rightCount,
    )

    @Synchronized
    fun reset() {
        keyDx.fill(0f)
        keyDy.fill(0f)
        keyCount.fill(0)
        leftDx = 0f
        leftDy = 0f
        leftCount = 0
        rightDx = 0f
        rightDy = 0f
        rightCount = 0
        version++
    }

    @Synchronized
    fun serialize(): String = buildString {
        append("v1|")
        append(String.format(Locale.US, "%d,%.5f,%.5f|", leftCount, leftDx, leftDy))
        append(String.format(Locale.US, "%d,%.5f,%.5f|", rightCount, rightDx, rightDy))
        var first = true
        for (i in 0 until 26) {
            if (keyCount[i] <= 0) continue
            if (!first) append(';')
            first = false
            append(String.format(Locale.US, "%d,%d,%.5f,%.5f", i, keyCount[i], keyDx[i], keyDy[i]))
        }
    }

    @Synchronized
    fun deserialize(data: String?): Boolean {
        if (data.isNullOrBlank()) return false
        val parts = data.split('|')
        if (parts.size < 4 || parts[0] != "v1") return false
        return try {
            val lParts = parts[1].split(',')
            val rParts = parts[2].split(',')
            if (lParts.size != 3 || rParts.size != 3) return false

            val newLeftCount = lParts[0].toInt().coerceAtLeast(0)
            val newLeftDx = lParts[1].toFloat().coerceIn(-maxOffsetX, maxOffsetX)
            val newLeftDy = lParts[2].toFloat().coerceIn(-maxOffsetY, maxOffsetY)
            val newRightCount = rParts[0].toInt().coerceAtLeast(0)
            val newRightDx = rParts[1].toFloat().coerceIn(-maxOffsetX, maxOffsetX)
            val newRightDy = rParts[2].toFloat().coerceIn(-maxOffsetY, maxOffsetY)

            val newKeyCount = IntArray(26)
            val newKeyDx = FloatArray(26)
            val newKeyDy = FloatArray(26)
            if (parts[3].isNotEmpty()) {
                for (item in parts[3].split(';')) {
                    if (item.isEmpty()) continue
                    val kv = item.split(',')
                    if (kv.size != 4) return false
                    val idx = kv[0].toInt()
                    if (idx !in 0..25) continue
                    newKeyCount[idx] = kv[1].toInt().coerceAtLeast(0)
                    newKeyDx[idx] = kv[2].toFloat().coerceIn(-maxOffsetX, maxOffsetX)
                    newKeyDy[idx] = kv[3].toFloat().coerceIn(-maxOffsetY, maxOffsetY)
                }
            }

            leftCount = newLeftCount
            leftDx = newLeftDx
            leftDy = newLeftDy
            rightCount = newRightCount
            rightDx = newRightDx
            rightDy = newRightDy
            System.arraycopy(newKeyCount, 0, keyCount, 0, 26)
            System.arraycopy(newKeyDx, 0, keyDx, 0, 26)
            System.arraycopy(newKeyDy, 0, keyDy, 0, 26)
            version++
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun handXAndCount(c: Char): Pair<Float, Int> = when (c) {
        in LEFT_HAND_CHARS -> leftDx to leftCount
        in RIGHT_HAND_CHARS -> rightDx to rightCount
        else -> 0f to 0
    }

    private fun handYAndCount(c: Char): Pair<Float, Int> = when (c) {
        in LEFT_HAND_CHARS -> leftDy to leftCount
        in RIGHT_HAND_CHARS -> rightDy to rightCount
        else -> 0f to 0
    }

    companion object {
        private const val LEFT_HAND_CHARS = "qwertasdfgzxcvb"
        private const val RIGHT_HAND_CHARS = "yuiophjklnm"
    }
}

/**
 * [KeyboardGeometryProvider] decorator that shifts each key's `(centerX, centerY)`
 * by the user's learned [AdaptiveTouchProfile] offsets, caching shifted [KeyGeometry]
 * instances against [AdaptiveTouchProfile.version] for zero per-call allocations.
 */
class AdaptiveKeyboardGeometry(
    val base: KeyboardGeometryProvider,
    val profile: AdaptiveTouchProfile,
) : KeyboardGeometryProvider {
    private val cachedKeys = arrayOfNulls<KeyGeometry>(26)
    private var cachedAll: Array<KeyGeometry> = emptyArray()
    private var cachedVersion: Long = -1L

    @Synchronized
    private fun refreshIfNeeded() {
        val ver = profile.version
        if (cachedVersion == ver) return
        val list = ArrayList<KeyGeometry>(26)
        for (i in 0 until 26) {
            val ch = ('a'.code + i).toChar()
            val bk = base.getKey(ch)
            if (bk != null && bk.width > 0f && bk.height > 0f) {
                val offX = profile.getOffsetX(ch)
                val offY = profile.getOffsetY(ch)
                val shifted = if (offX == 0f && offY == 0f) {
                    bk
                } else {
                    bk.copy(
                        centerX = bk.centerX + offX * bk.width,
                        centerY = bk.centerY + offY * bk.height,
                    )
                }
                cachedKeys[i] = shifted
                list.add(shifted)
            } else {
                cachedKeys[i] = null
            }
        }
        cachedAll = list.toTypedArray()
        cachedVersion = ver
    }

    override fun getKey(char: Char): KeyGeometry? {
        refreshIfNeeded()
        val idx = char.lowercaseChar() - 'a'
        if (idx !in 0..25) return base.getKey(char)
        return cachedKeys[idx]
    }

    override fun getNearestKeys(
        x: Float,
        y: Float,
        maxNormDist: Float,
        limit: Int,
    ): List<Pair<KeyGeometry, Float>> {
        refreshIfNeeded()
        val all = cachedAll
        if (all.isEmpty() || limit <= 0) return emptyList()
        val maxDistSq = maxNormDist * maxNormDist
        if (limit <= 5) {
            val topKeys = arrayOfNulls<KeyGeometry>(limit)
            val topDistSq = FloatArray(limit)
            var count = 0
            for (k in all) {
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
        for (k in all) {
            val dx = (x - k.centerX) / k.width
            val dy = (y - k.centerY) / k.height
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq) {
                matches.add(k to sqrt(distSq))
            }
        }
        if (matches.size > 1) matches.sortBy { it.second }
        return if (matches.size > limit) matches.subList(0, limit) else matches
    }
}
