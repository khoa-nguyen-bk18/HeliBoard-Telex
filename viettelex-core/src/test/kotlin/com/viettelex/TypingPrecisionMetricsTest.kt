// SPDX-License-Identifier: GPL-3.0-only
package com.viettelex

import com.viettelex.keyboard.GeometricKeyResolver
import com.viettelex.keyboard.KeyGeometry
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.TouchTelemetryRecorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypingPrecisionMetricsTest {

    @Test
    fun coreVsBoundaryClassificationRespectsCoreRatio() {
        val recorder = TouchTelemetryRecorder(maxSamples = 10, coreRatio = 0.50f)
        val keyA = KeyGeometry('a', centerX = 100f, centerY = 100f, width = 100f, height = 100f)

        // dxNorm = 0.24 <= 0.25 -> inCore
        recorder.recordLetterTouch('a', 'a', touchX = 124f, touchY = 100f, key = keyA, rawKeystrokes = "a", composed = "a")
        // dxNorm = 0.26 > 0.25 -> boundary
        recorder.recordLetterTouch('a', 'a', touchX = 126f, touchY = 100f, key = keyA, rawKeystrokes = "aa", composed = "â")
        // dyNorm = -0.26 -> boundary
        recorder.recordLetterTouch('a', 's', touchX = 100f, touchY = 74f, key = keyA, rawKeystrokes = "aas", composed = "ấ")

        val snap = recorder.snapshot()
        assertEquals(3, snap.totalTaps)
        assertEquals(1, snap.coreHits)
        assertEquals(2, snap.boundaryHits)
        assertEquals(1, snap.snappedHits)
        assertTrue(snap.samples[0].inCore)
        assertFalse(snap.samples[0].snapped)
        assertFalse(snap.samples[1].inCore)
        assertFalse(snap.samples[2].inCore)
        assertTrue(snap.samples[2].snapped)
    }

    @Test
    fun ringBufferEvictsOldestSamplesAtMaxSamples() {
        val recorder = TouchTelemetryRecorder(maxSamples = 3, coreRatio = 0.50f)
        val geom = MapKeyboardGeometry.qwertyDefault(100f, 140f)

        for (ch in listOf('a', 'b', 'c', 'd', 'e')) {
            val k = geom.getKey(ch)!!
            recorder.recordLetterTouch(ch, ch, k.centerX, k.centerY, k, ch.toString(), ch.toString())
        }

        val snap = recorder.snapshot()
        assertEquals(5, snap.totalTaps)
        assertEquals(3, snap.samples.size)
        assertEquals(listOf('c', 'd', 'e'), snap.samples.map { it.pressedChar })
    }

    @Test
    fun computesLeftAndRightHandOffsetMeansAndLayer2Rescues() {
        val recorder = TouchTelemetryRecorder(maxSamples = 16, coreRatio = 0.50f)
        val keyA = KeyGeometry('a', centerX = 100f, centerY = 100f, width = 100f, height = 100f)
        val keyJ = KeyGeometry('j', centerX = 500f, centerY = 100f, width = 100f, height = 100f)

        // Left hand: +0.10 dx, +0.20 dy
        recorder.recordLetterTouch('a', 'a', 110f, 120f, keyA, "a", "a")
        // Right hand: -0.20 dx, +0.10 dy
        recorder.recordLetterTouch('j', 'j', 480f, 110f, keyJ, "aj", "ạ")

        recorder.recordBoundary("aj", "ạ", "ạ", layer2Rescued = false)
        recorder.recordBoundary("nuqax", "nuqax", "nữa", layer2Rescued = true)

        val snap = recorder.snapshot()
        assertEquals(0.10f, snap.leftMeanDxNorm, 1e-4f)
        assertEquals(0.20f, snap.leftMeanDyNorm, 1e-4f)
        assertEquals(-0.20f, snap.rightMeanDxNorm, 1e-4f)
        assertEquals(0.10f, snap.rightMeanDyNorm, 1e-4f)
        assertEquals(-0.05f, snap.meanDxNorm, 1e-4f)
        assertEquals(0.15f, snap.meanDyNorm, 1e-4f)
        assertEquals(2, snap.totalWords)
        assertEquals(1, snap.layer2Rescues)
        assertEquals("nữa", snap.lastBoundary?.finalCommitted)
    }

    @Test
    fun resetClearsAllTelemetryState() {
        val recorder = TouchTelemetryRecorder()
        val keyA = KeyGeometry('a', 50f, 70f, 100f, 140f)
        recorder.recordLetterTouch('a', 's', 60f, 80f, keyA, "a", "a")
        recorder.recordBoundary("a", "a", "a", layer2Rescued = false)

        recorder.reset()
        val snap = recorder.snapshot()
        assertTrue(snap.samples.isEmpty())
        assertEquals(0, snap.totalTaps)
        assertEquals(0, snap.coreHits)
        assertEquals(0, snap.boundaryHits)
        assertEquals(0, snap.snappedHits)
        assertEquals(0, snap.totalWords)
        assertEquals(0, snap.layer2Rescues)
        assertEquals("", snap.currentRaw)
        assertEquals("", snap.currentComposed)
        assertNull(snap.lastBoundary)
    }

    @Test
    fun geometricResolverReturnsGeometricKeyUnchanged() {
        val geom = MapKeyboardGeometry.qwertyDefault(100f, 140f)
        val keyE = geom.getKey('e')!!
        val resolved = GeometricKeyResolver.resolveKey(
            touchX = keyE.centerX + 35f,
            touchY = keyE.centerY,
            geometricKey = keyE,
            geometry = geom,
            composedPrefix = "ti",
            rawPrefix = "ti",
            prevWord = null,
            previousWordEnglish = false,
        )
        assertEquals(keyE, resolved)
    }
}
