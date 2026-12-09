package com.viettelex.keyboard

import kotlin.math.abs

/**
 * Pluggable Layer-1 key-hit resolver contract shared between the offline precision benchmark
 * and the live keyboard pipeline (e.g. future DynamicHitboxResolver).
 */
interface KeyHitResolver {
    val name: String

    fun resolveKey(
        touchX: Float,
        touchY: Float,
        geometricKey: KeyGeometry,
        geometry: KeyboardGeometryProvider,
        composedPrefix: String,
        rawPrefix: String,
        prevWord: String?,
        previousWordEnglish: Boolean,
    ): KeyGeometry
}

/** Baseline geometric resolver (returns the geometrically hit key unchanged). */
object GeometricKeyResolver : KeyHitResolver {
    override val name: String = "Geometric"

    override fun resolveKey(
        touchX: Float,
        touchY: Float,
        geometricKey: KeyGeometry,
        geometry: KeyboardGeometryProvider,
        composedPrefix: String,
        rawPrefix: String,
        prevWord: String?,
        previousWordEnglish: Boolean,
    ): KeyGeometry = geometricKey
}

/** Single recorded letter touch sample with normalized offset from key center. */
data class TouchSample(
    val pressedChar: Char,
    val geometricChar: Char,
    val touchX: Float,
    val touchY: Float,
    val dxNorm: Float,
    val dyNorm: Float,
    val inCore: Boolean,
    val snapped: Boolean,
    val timestampMs: Long,
)

/** Outcome of committing a word at a word boundary (space/punctuation/enter). */
data class BoundaryOutcome(
    val rawTyped: String,
    val composedBeforeL2: String,
    val finalCommitted: String,
    val layer2Rescued: Boolean,
    val timestampMs: Long,
)

/** Immutable snapshot of live touch telemetry for HUD rendering and diagnostics. */
data class TouchTelemetrySnapshot(
    val samples: List<TouchSample>,
    val totalTaps: Int,
    val coreHits: Int,
    val boundaryHits: Int,
    val snappedHits: Int,
    val totalWords: Int,
    val layer2Rescues: Int,
    val meanDxNorm: Float,
    val meanDyNorm: Float,
    val leftMeanDxNorm: Float,
    val leftMeanDyNorm: Float,
    val rightMeanDxNorm: Float,
    val rightMeanDyNorm: Float,
    val currentRaw: String,
    val currentComposed: String,
    val lastBoundary: BoundaryOutcome?,
    val version: Long,
)

/**
 * Thread-safe bounded telemetry recorder tracking core vs. boundary hits,
 * left/right-hand thumb offset means, Layer-1 snaps, and Layer-2 rescues.
 */
class TouchTelemetryRecorder(
    private val maxSamples: Int = 24,
    private val coreRatio: Float = 0.50f,
) {
    init {
        require(maxSamples > 0) { "maxSamples must be > 0" }
        require(coreRatio in 0f..1f) { "coreRatio must be in [0, 1]" }
    }

    private val samples = ArrayDeque<TouchSample>(maxSamples)
    private var totalTaps = 0
    private var coreHits = 0
    private var boundaryHits = 0
    private var snappedHits = 0
    private var totalWords = 0
    private var layer2Rescues = 0

    private var sumDxNorm = 0.0
    private var sumDyNorm = 0.0
    private var leftTaps = 0
    private var leftSumDxNorm = 0.0
    private var leftSumDyNorm = 0.0
    private var rightTaps = 0
    private var rightSumDxNorm = 0.0
    private var rightSumDyNorm = 0.0

    private var currentRaw = ""
    private var currentComposed = ""
    private var lastBoundary: BoundaryOutcome? = null
    private var version = 0L

    @Synchronized
    fun recordLetterTouch(
        pressedChar: Char,
        geometricChar: Char,
        touchX: Float,
        touchY: Float,
        key: KeyGeometry?,
        rawKeystrokes: String,
        composed: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val normChar = pressedChar.lowercaseChar()
        val normGeo = geometricChar.lowercaseChar()
        val dxNorm = if (key != null && key.width > 0f) (touchX - key.centerX) / key.width else 0f
        val dyNorm = if (key != null && key.height > 0f) (touchY - key.centerY) / key.height else 0f
        val halfCore = coreRatio * 0.5f
        val inCore = abs(dxNorm) <= halfCore && abs(dyNorm) <= halfCore
        val snapped = normChar != normGeo

        val sample = TouchSample(
            pressedChar = normChar,
            geometricChar = normGeo,
            touchX = touchX,
            touchY = touchY,
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            inCore = inCore,
            snapped = snapped,
            timestampMs = timestampMs,
        )
        if (samples.size >= maxSamples) {
            samples.removeFirst()
        }
        samples.addLast(sample)

        totalTaps++
        if (inCore) coreHits++ else boundaryHits++
        if (snapped) snappedHits++

        sumDxNorm += dxNorm
        sumDyNorm += dyNorm
        if (normChar in LEFT_HAND_CHARS) {
            leftTaps++
            leftSumDxNorm += dxNorm
            leftSumDyNorm += dyNorm
        } else if (normChar in RIGHT_HAND_CHARS) {
            rightTaps++
            rightSumDxNorm += dxNorm
            rightSumDyNorm += dyNorm
        }

        currentRaw = rawKeystrokes
        currentComposed = composed
        version++
    }

    @Synchronized
    fun updateComposing(rawKeystrokes: String, composed: String) {
        currentRaw = rawKeystrokes
        currentComposed = composed
        version++
    }

    @Synchronized
    fun recordBoundary(
        rawTyped: String,
        composedBeforeL2: String,
        finalCommitted: String,
        layer2Rescued: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        totalWords++
        if (layer2Rescued) layer2Rescues++
        lastBoundary = BoundaryOutcome(
            rawTyped = rawTyped,
            composedBeforeL2 = composedBeforeL2,
            finalCommitted = finalCommitted,
            layer2Rescued = layer2Rescued,
            timestampMs = timestampMs,
        )
        currentRaw = ""
        currentComposed = ""
        version++
    }

    @Synchronized
    fun markLastBoundaryLayer2Rescue(
        finalCommitted: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val prev = lastBoundary
        if (prev != null) {
            if (!prev.layer2Rescued) {
                layer2Rescues++
            }
            lastBoundary = prev.copy(
                finalCommitted = finalCommitted,
                layer2Rescued = true,
                timestampMs = timestampMs,
            )
            version++
        } else {
            recordBoundary("", "", finalCommitted, layer2Rescued = true, timestampMs = timestampMs)
        }
    }

    @Synchronized
    fun reset() {
        samples.clear()
        totalTaps = 0
        coreHits = 0
        boundaryHits = 0
        snappedHits = 0
        totalWords = 0
        layer2Rescues = 0
        sumDxNorm = 0.0
        sumDyNorm = 0.0
        leftTaps = 0
        leftSumDxNorm = 0.0
        leftSumDyNorm = 0.0
        rightTaps = 0
        rightSumDxNorm = 0.0
        rightSumDyNorm = 0.0
        currentRaw = ""
        currentComposed = ""
        lastBoundary = null
        version++
    }

    @Synchronized
    fun snapshot(): TouchTelemetrySnapshot = TouchTelemetrySnapshot(
        samples = samples.toList(),
        totalTaps = totalTaps,
        coreHits = coreHits,
        boundaryHits = boundaryHits,
        snappedHits = snappedHits,
        totalWords = totalWords,
        layer2Rescues = layer2Rescues,
        meanDxNorm = if (totalTaps > 0) (sumDxNorm / totalTaps).toFloat() else 0f,
        meanDyNorm = if (totalTaps > 0) (sumDyNorm / totalTaps).toFloat() else 0f,
        leftMeanDxNorm = if (leftTaps > 0) (leftSumDxNorm / leftTaps).toFloat() else 0f,
        leftMeanDyNorm = if (leftTaps > 0) (leftSumDyNorm / leftTaps).toFloat() else 0f,
        rightMeanDxNorm = if (rightTaps > 0) (rightSumDxNorm / rightTaps).toFloat() else 0f,
        rightMeanDyNorm = if (rightTaps > 0) (rightSumDyNorm / rightTaps).toFloat() else 0f,
        currentRaw = currentRaw,
        currentComposed = currentComposed,
        lastBoundary = lastBoundary,
        version = version,
    )

    companion object {
        private const val LEFT_HAND_CHARS = "qwertasdfgzxcvb"
        private const val RIGHT_HAND_CHARS = "yuiophjklnm"
    }
}
