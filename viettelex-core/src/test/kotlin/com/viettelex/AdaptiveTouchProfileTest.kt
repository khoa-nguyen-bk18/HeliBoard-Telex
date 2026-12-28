// SPDX-License-Identifier: GPL-3.0-only
package com.viettelex

import com.viettelex.keyboard.AdaptiveKeyboardGeometry
import com.viettelex.keyboard.AdaptiveTouchProfile
import com.viettelex.keyboard.DynamicHitboxResolver
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.RawTouchEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveTouchProfileTest {
    private val baseGeom = MapKeyboardGeometry.qwertyDefault(keyWidth = 100f, keyHeight = 140f)

    @Test
    fun hierarchicalHandPriorTransfersToUnseenSameHandKeysOnly() {
        val profile = AdaptiveTouchProfile()
        for (ch in listOf('a', 's', 'd')) {
            val k = baseGeom.getKey(ch)!!
            repeat(8) {
                assertTrue(profile.observeCleanTap(ch, k.centerX + 0.12f * k.width, k.centerY + 0.14f * k.height, k))
            }
        }

        // Unseen left-hand key 'q' inherits positive left-hand bias
        assertTrue(profile.getOffsetX('q') > 0.05f, "Expected unseen left key 'q' dx > 0.05, got ${profile.getOffsetX('q')}")
        assertTrue(profile.getOffsetY('q') > 0.06f, "Expected unseen left key 'q' dy > 0.06, got ${profile.getOffsetY('q')}")

        // Unseen right-hand key 'p' stays at 0
        assertEquals(0f, profile.getOffsetX('p'), 1e-5f)
        assertEquals(0f, profile.getOffsetY('p'), 1e-5f)
    }

    @Test
    fun perKeyRefinementOverridesHandAverageAndRejectsOutliersAndClamps() {
        val profile = AdaptiveTouchProfile()
        val keyA = baseGeom.getKey('a')!!
        val keyS = baseGeom.getKey('s')!!

        // Establish right-shifted left hand bias (+0.10) on 's'
        repeat(20) {
            profile.observeCleanTap('s', keyS.centerX + 0.10f * keyS.width, keyS.centerY, keyS)
        }
        // Train 'a' specifically with negative bias (-0.12)
        repeat(25) {
            profile.observeCleanTap('a', keyA.centerX - 0.12f * keyA.width, keyA.centerY, keyA)
        }
        assertTrue(profile.getOffsetX('a') < -0.05f, "Expected key-specific 'a' dx < -0.05, got ${profile.getOffsetX('a')}")

        // Outlier rejection (|dx| = 0.60 > 0.45)
        val verBefore = profile.version
        assertFalse(profile.observeCleanTap('a', keyA.centerX + 0.60f * keyA.width, keyA.centerY, keyA))
        assertEquals(verBefore, profile.version)

        // Hard clamp at [-0.22, +0.22]
        val keyP = baseGeom.getKey('p')!!
        repeat(40) {
            profile.observeCleanTap('p', keyP.centerX + 0.40f * keyP.width, keyP.centerY - 0.40f * keyP.height, keyP)
        }
        assertTrue(profile.getOffsetX('p') <= 0.2201f, "Expected clamped dx <= 0.22, got ${profile.getOffsetX('p')}")
        assertTrue(profile.getOffsetY('p') >= -0.2201f, "Expected clamped dy >= -0.22, got ${profile.getOffsetY('p')}")
    }

    @Test
    fun observeCleanWordSkipsSnappedTapsAndSerializationRoundTrips() {
        val profile = AdaptiveTouchProfile()
        val kA = baseGeom.getKey('a')!!
        val kN = baseGeom.getKey('n')!!
        val events = listOf(
            RawTouchEvent('a', kA.centerX + 0.10f * kA.width, kA.centerY + 0.10f * kA.height),
            RawTouchEvent('n', kN.centerX - 0.12f * kN.width, kN.centerY + 0.08f * kN.height),
        )
        // Skip index 1 because it was L1-snapped
        val accepted = profile.observeCleanWord(events, baseGeom, snappedFlags = booleanArrayOf(false, true))
        assertEquals(1, accepted)
        assertEquals(1, profile.totalSamples)

        val serialized = profile.serialize()
        val restored = AdaptiveTouchProfile()
        assertTrue(restored.deserialize(serialized))
        assertEquals(profile.totalSamples, restored.totalSamples)
        assertEquals(profile.getOffsetX('a'), restored.getOffsetX('a'), 1e-4f)
        assertEquals(profile.getOffsetY('a'), restored.getOffsetY('a'), 1e-4f)
        assertEquals(profile.getOffsetX('n'), restored.getOffsetX('n'), 1e-4f)

        assertFalse(restored.deserialize("bad|format"))
    }

    @Test
    fun adaptiveGeometryShiftsCentersAndRescuesUnknownWordBiasWithoutPriors() {
        val profile = AdaptiveTouchProfile()
        val adaptiveGeom = AdaptiveKeyboardGeometry(baseGeom, profile)
        val resolver = DynamicHitboxResolver()

        // Train systematic right-ward left-hand bias (+0.18w) on 'a' and 's'
        val kA = baseGeom.getKey('a')!!
        val kS = baseGeom.getKey('s')!!
        repeat(30) {
            profile.observeCleanTap('a', kA.centerX + 0.18f * kA.width, kA.centerY, kA)
            profile.observeCleanTap('s', kS.centerX + 0.18f * kS.width, kS.centerY, kS)
        }

        val shiftedA = adaptiveGeom.getKey('a')!!
        assertTrue(shiftedA.centerX > kA.centerX + 12f, "Expected shifted 'a' centerX > ${kA.centerX + 12f}, got ${shiftedA.centerX}")

        // User intends 'a', but thumb bias pushes tap 0.52w to the right (barely onto 's' edge)
        val tapX = kA.centerX + 0.52f * kA.width
        val tapY = kA.centerY
        val rawGeoKey = baseGeom.getNearestKeys(tapX, tapY, maxNormDist = 2f, limit = 1).first().first
        assertEquals('s', rawGeoKey.char)

        // Even with priors = null (unknown word "xzq"), calibrated geometry rescues it back to 'a'
        val calibratedGeoS = adaptiveGeom.getKey('s')!!
        val resolved = resolver.resolveWithPriors(
            touchX = tapX,
            touchY = tapY,
            geometricKey = calibratedGeoS,
            geometry = adaptiveGeom,
            priors = null,
            prefixLen = 3,
        )
        assertEquals('a', resolved.char)
    }
}
