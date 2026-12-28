// SPDX-License-Identifier: GPL-3.0-only
package com.viettelex

import com.viettelex.keyboard.DynamicHitboxResolver
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.TelexNextKeyModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelexDynamicTapzonesTest {
    private val model = TelexNextKeyModel()
    private val resolver = DynamicHitboxResolver(model)
    private val geometry = MapKeyboardGeometry.qwertyDefault(keyWidth = 100f, keyHeight = 140f)

    private fun tapBetween(from: Char, toward: Char, ratio: Float): Pair<Float, Float> {
        val k1 = geometry.getKey(from)!!
        val k2 = geometry.getKey(toward)!!
        return (k1.centerX + (k2.centerX - k1.centerX) * ratio) to
            (k1.centerY + (k2.centerY - k1.centerY) * ratio)
    }

    @Test
    fun nextKeyModelProjectsToneConstraintsOnStopRime() {
        val priors = model.computeNextKeyPriors(composedPrefix = "viêt", rawPrefix = "vieet")
        assertNotNull(priors)
        val pS = priors['s' - 'a']
        val pJ = priors['j' - 'a']
        val pF = priors['f' - 'a']
        val pR = priors['r' - 'a']
        val pX = priors['x' - 'a']
        val pH = priors['h' - 'a']
        val pK = priors['k' - 'a']
        assertTrue(pS > 0.10f && pJ > 0.10f, "Expected high priors for 's' ($pS) and 'j' ($pJ) after 'viêt'")
        assertTrue(pF < 0.01f && pR < 0.01f && pX < 0.01f, "Expected near-zero priors for f=$pF r=$pR x=$pX")
        assertTrue(pH < 0.01f && pK < 0.01f, "Expected near-zero priors for h=$pH k=$pK")
    }

    @Test
    fun nextKeyModelProjectsImmediateDoublingAndNextLetters() {
        val priors = model.computeNextKeyPriors(composedPrefix = "tie", rawPrefix = "tie")
        assertNotNull(priors)
        val pE = priors['e' - 'a']
        val pN = priors['n' - 'a']
        val pW = priors['w' - 'a']
        val pQ = priors['q' - 'a']
        assertTrue(pE > 0.05f, "Expected strong immediate-doubling prior for 'e' after 'tie', got $pE")
        assertTrue(pN > 0.05f, "Expected strong next-letter prior for 'n' after 'tie', got $pN")
        assertTrue(pE > pW * 5f && pE > pQ * 5f, "Expected 'e' ($pE) >> 'w' ($pW), 'q' ($pQ)")
    }

    @Test
    fun nextKeyModelProjectsVowelsAfterOnsetClusterAndHornForNguo() {
        val khPriors = model.computeNextKeyPriors(composedPrefix = "kh", rawPrefix = "kh")
        assertNotNull(khPriors)
        val vowelMass = listOf('a', 'e', 'i', 'o', 'u').sumOf { khPriors[it - 'a'].toDouble() }
        val badConsonants = listOf('p', 'l', 'k', 'j', 'b', 'v').sumOf { khPriors[it - 'a'].toDouble() }
        assertTrue(vowelMass > 0.70, "Expected vowels to dominate after 'kh', got $vowelMass")
        assertTrue(badConsonants < 0.02, "Expected invalid consonants near zero after 'kh', got $badConsonants")

        val nguoPriors = model.computeNextKeyPriors(composedPrefix = "nguo", rawPrefix = "nguo")
        assertNotNull(nguoPriors)
        assertTrue(nguoPriors['w' - 'a'] > 0.10f, "Expected strong 'w' prior after 'nguo', got ${nguoPriors['w' - 'a']}")
        assertTrue(nguoPriors['q' - 'a'] < 0.01f, "Expected near-zero 'q' prior after 'nguo', got ${nguoPriors['q' - 'a']}")
    }

    @Test
    fun nextKeyModelHandlesBilingualAndUnknownPrefixes() {
        // Ambiguous ASCII 'co': 'd' (for 'code') must remain non-zero due to EN blend
        val coPriors = model.computeNextKeyPriors(composedPrefix = "co", rawPrefix = "co")
        assertNotNull(coPriors)
        assertTrue(coPriors['d' - 'a'] > 0.003f, "Expected non-zero 'd' prior for 'co' (code), got ${coPriors['d' - 'a']}")

        // Pure English prefix 'imp' -> uses English prefix distribution
        val impPriors = model.computeNextKeyPriors(composedPrefix = "imp", rawPrefix = "imp")
        assertNotNull(impPriors)
        assertTrue(impPriors['o' - 'a'] > 0.05f || impPriors['r' - 'a'] > 0.05f || impPriors['l' - 'a'] > 0.05f)

        // Unknown non-VN/non-EN prefix -> null (falls back to pure geometric)
        assertNull(model.computeNextKeyPriors(composedPrefix = "xzq", rawPrefix = "xzq"))
    }

    @Test
    fun resolverRespectsCoreDeadzoneAndRescuesBoundarySlips() {
        // Inside 48% core of 'f' after 'viêt': must NOT override 'f'
        val keyF = geometry.getKey('f')!!
        val coreRes = resolver.resolveKey(
            touchX = keyF.centerX + keyF.width * 0.15f,
            touchY = keyF.centerY,
            geometricKey = keyF,
            geometry = geometry,
            composedPrefix = "viêt",
            rawPrefix = "vieet",
            prevWord = null,
            previousWordEnglish = false,
        )
        assertEquals('f', coreRes.char)

        // Boundary slip on 'd' toward 's' (0.44) after 'viêt' -> snaps to 's'
        val keyD = geometry.getKey('d')!!
        val (dx, dy) = tapBetween('d', 's', 0.44f)
        val snapS = resolver.resolveKey(dx, dy, keyD, geometry, "viêt", "vieet", null, false)
        assertEquals('s', snapS.char)

        // Boundary slip on 'h' toward 'j' (0.44) after 'viêt' -> snaps to 'j'
        val keyH = geometry.getKey('h')!!
        val (hx, hy) = tapBetween('h', 'j', 0.44f)
        val snapJ = resolver.resolveKey(hx, hy, keyH, geometry, "viêt", "vieet", null, false)
        assertEquals('j', snapJ.char)

        // Boundary slip on 'q' toward 'w' (0.44) after 'nguo' -> snaps to 'w'
        val keyQ = geometry.getKey('q')!!
        val (qx, qy) = tapBetween('q', 'w', 0.44f)
        val snapW = resolver.resolveKey(qx, qy, keyQ, geometry, "nguo", "nguo", null, false)
        assertEquals('w', snapW.char)

        // Boundary slip on 'w' toward 'e' (0.44) after 'tie' -> snaps to 'e'
        val keyW = geometry.getKey('w')!!
        val (wx, wy) = tapBetween('w', 'e', 0.44f)
        val snapE = resolver.resolveKey(wx, wy, keyW, geometry, "tie", "tie", null, false)
        assertEquals('e', snapE.char)

        // Bilingual 'co' + tap on 'd' core -> stays 'd'
        val keepD = resolver.resolveKey(keyD.centerX, keyD.centerY, keyD, geometry, "co", "co", null, false)
        assertEquals('d', keepD.char)
    }

    @Test
    fun dynamicResolverLatencyUnder250MicrosPerKeystroke() {
        val keyD = geometry.getKey('d')!!
        val (dx, dy) = tapBetween('d', 's', 0.44f)
        repeat(100) {
            resolver.resolveKey(dx, dy, keyD, geometry, "viêt", "vieet", null, false)
        }
        val iters = 1000
        val t0 = System.nanoTime()
        repeat(iters) {
            val res = resolver.resolveKey(dx, dy, keyD, geometry, "viêt", "vieet", null, false)
            assertEquals('s', res.char)
        }
        val avgUs = (System.nanoTime() - t0) / 1000.0 / iters
        println("DynamicHitboxResolver avg latency (including prior calc): ${"%.2f".format(avgUs)} us/key")
        assertTrue(avgUs < 250.0, "Expected avg latency < 250 us/key, got $avgUs us")
    }
}
