package com.viettelex.keyboard

import kotlin.math.abs
import kotlin.math.ln

/**
 * Layer-1 Dynamic Hitbox Resolver (Weighted Voronoi with Core Deadzone).
 * Decouples the invisible touch hitbox from the visual keycap in boundary regions
 * using Telex-space next-key priors from [TelexNextKeyModel].
 */
class DynamicHitboxResolver(
    private val nextKeyModel: TelexNextKeyModel = TelexNextKeyModel(),
    private val coreRatio: Float = 0.48f,
    private val sigmaX: Float = 0.52f,
    private val sigmaY: Float = 0.42f,
    private val lambdaStart: Float = 0.14f,
    private val lambdaShort: Float = 0.28f,
    private val lambdaMid: Float = 0.42f,
    private val epsilon: Float = 0.015f,
    private val maxCandidateNormDist: Float = 1.15f,
) : KeyHitResolver {
    override val name: String = "TelexDynamic"

    @Volatile
    var freeMarking: Boolean = true

    @Volatile
    var simpleTelex: Boolean = true

    private val twoSigmaXSq = 2f * sigmaX * sigmaX
    private val twoSigmaYSq = 2f * sigmaY * sigmaY
    private val halfCore = coreRatio * 0.5f

    fun computePriors(
        composedPrefix: String,
        rawPrefix: String,
        previousWordEnglish: Boolean,
    ): FloatArray? = nextKeyModel.computeNextKeyPriors(
        composedPrefix = composedPrefix,
        rawPrefix = rawPrefix,
        freeMarking = freeMarking,
        simpleTelex = simpleTelex,
        previousWordEnglish = previousWordEnglish,
    )

    override fun resolveKey(
        touchX: Float,
        touchY: Float,
        geometricKey: KeyGeometry,
        geometry: KeyboardGeometryProvider,
        composedPrefix: String,
        rawPrefix: String,
        prevWord: String?,
        previousWordEnglish: Boolean,
    ): KeyGeometry {
        val priors = computePriors(composedPrefix, rawPrefix, previousWordEnglish)
        return resolveWithPriors(
            touchX = touchX,
            touchY = touchY,
            geometricKey = geometricKey,
            geometry = geometry,
            priors = priors,
            prefixLen = composedPrefix.length,
        )
    }

    /** Zero-recompute fast path using pre-computed [priors] cached on the controller. */
    fun resolveWithPriors(
        touchX: Float,
        touchY: Float,
        geometricKey: KeyGeometry,
        geometry: KeyboardGeometryProvider,
        priors: FloatArray?,
        prefixLen: Int,
    ): KeyGeometry {
        if (geometricKey.width <= 0f || geometricKey.height <= 0f) {
            return geometricKey
        }
        val useCalibratedSpatialOnly = priors == null &&
            geometry is AdaptiveKeyboardGeometry &&
            geometry.profile.hasLearnedOffsets()
        if (priors == null && !useCalibratedSpatialOnly) {
            return geometricKey
        }

        val dx0 = (touchX - geometricKey.centerX) / geometricKey.width
        val dy0 = (touchY - geometricKey.centerY) / geometricKey.height
        if (abs(dx0) <= halfCore && abs(dy0) <= halfCore) {
            return geometricKey
        }

        val lambda = when {
            priors == null -> 0f
            prefixLen <= 0 -> lambdaStart
            prefixLen == 1 -> lambdaShort
            else -> lambdaMid
        }

        val candidates = geometry.getNearestKeys(
            x = touchX,
            y = touchY,
            maxNormDist = maxCandidateNormDist,
            limit = 5,
        )
        if (candidates.isEmpty()) return geometricKey

        var bestKey = geometricKey
        var bestScore = Float.NEGATIVE_INFINITY
        var evaluatedGeometric = false

        for ((candKey, _) in candidates) {
            if (candKey.char == geometricKey.char) evaluatedGeometric = true
            val score = scoreKey(touchX, touchY, candKey, priors, lambda)
            if (score > bestScore) {
                bestScore = score
                bestKey = candKey
            }
        }

        if (!evaluatedGeometric) {
            val geoScore = scoreKey(touchX, touchY, geometricKey, priors, lambda)
            if (geoScore >= bestScore) {
                bestKey = geometricKey
            }
        }

        return bestKey
    }

    private fun scoreKey(
        touchX: Float,
        touchY: Float,
        key: KeyGeometry,
        priors: FloatArray?,
        lambda: Float,
    ): Float {
        val dx = (touchX - key.centerX) / key.width
        val dy = (touchY - key.centerY) / key.height
        val spatialScore = -(dx * dx / twoSigmaXSq + dy * dy / twoSigmaYSq)
        if (priors == null || lambda == 0f) return spatialScore
        val idx = key.char - 'a'
        val prior = if (idx in 0..25) priors[idx] else 0f
        val langScore = lambda * ln(prior + epsilon)
        return spatialScore + langScore
    }
}
