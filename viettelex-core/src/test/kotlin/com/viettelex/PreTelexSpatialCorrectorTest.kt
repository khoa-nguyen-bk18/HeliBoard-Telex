// SPDX-License-Identifier: GPL-3.0-only
package com.viettelex

import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.PreTelexSpatialCorrector
import com.viettelex.keyboard.RawTouchEvent
import com.viettelex.keyboard.SpatialDictionaryProvider
import com.viettelex.keyboard.TelexDecoder
import com.viettelex.keyboard.VNLexicon2Data
import com.viettelex.keyboard.VNSuggest
import com.viettelex.telexcore.EnglishWordLookup
import com.viettelex.telexcore.SyllableValidator
import com.viettelex.telexcore.TelexEngine
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreTelexSpatialCorrectorTest {
    private val geometry = MapKeyboardGeometry.qwertyDefault(keyWidth = 100f, keyHeight = 140f)

    private val telex = object : TelexDecoder {
        private val engine = TelexEngine().apply {
            freeMarking = true
            simpleTelex = true
            liveSpellCheck = true
            eagerEnglishRestore = true
            contextualEnglish = false
        }

        override fun decode(rawInput: String): String {
            engine.reset()
            for (ch in rawInput) engine.feed(ch)
            return engine.composed
        }
    }

    private val dict = object : SpatialDictionaryProvider {
        override fun isValidVietnameseSyllable(word: String): Boolean =
            SyllableValidator.isValidSyllable(word, teencode = true) || VNSuggest.contains(word)

        override fun isKnownVietnameseLexiconWord(word: String): Boolean =
            VNSuggest.frequency(word) != null

        override fun isEnglishOrUserWord(rawInput: String): Boolean =
            EnglishWordLookup.isKnownEnglishWord(rawInput)

        override fun getVietnameseLogProb(syllable: String, prevWord: String?): Float {
            val f = VNSuggest.frequency(syllable) ?: return -8f
            return ln((f + 1.0) / 256.0).toFloat()
        }
    }

    private fun newCorrector() = PreTelexSpatialCorrector(geometry, telex, dict)

    private fun centerTap(ch: Char): RawTouchEvent {
        val k = geometry.getKey(ch.lowercaseChar()) ?: error("Missing key $ch")
        return RawTouchEvent(ch, k.centerX, k.centerY)
    }

    private fun biasedTap(ch: Char, toward: Char, ratio: Float = 0.45f): RawTouchEvent {
        val k = geometry.getKey(ch.lowercaseChar()) ?: error("Missing key $ch")
        val target = geometry.getKey(toward.lowercaseChar()) ?: error("Missing key $toward")
        return RawTouchEvent(
            pressedChar = ch,
            touchX = k.centerX + (target.centerX - k.centerX) * ratio,
            touchY = k.centerY + (target.centerY - k.centerY) * ratio,
        )
    }

    private fun tapWord(raw: String, overrides: Map<Int, RawTouchEvent> = emptyMap()): List<RawTouchEvent> =
        raw.mapIndexed { idx, ch ->
            overrides[idx] ?: if (ch in 'a'..'z' || ch in 'A'..'Z') centerTap(ch) else RawTouchEvent(ch, 0f, 0f)
        }

    @Test
    fun correctsCoreConversationTypos() {
        val c = newCorrector()

        // nuqax -> nữa (q biased toward w)
        val nuqax = tapWord("nuqax", mapOf(2 to biasedTap('q', 'w')))
        assertEquals("nữa", c.correct(nuqax, telex.decode("nuqax"))?.bestAutoCommit)

        // dsau -> đau (s biased toward d)
        val dsau = tapWord("dsau", mapOf(1 to biasedTap('s', 'd')))
        assertEquals("đau", c.correct(dsau, telex.decode("dsau"))?.bestAutoCommit)

        // chawo & chaow (chăo) -> cháo (w biased toward s)
        val chawo = tapWord("chawo", mapOf(3 to biasedTap('w', 's')))
        assertEquals("cháo", c.correct(chawo, telex.decode("chawo"))?.bestAutoCommit)
        val chaow = tapWord("chaow", mapOf(4 to biasedTap('w', 's')))
        assertEquals("cháo", c.correct(chaow, telex.decode("chaow"))?.bestAutoCommit)

        // dduqocj -> được (q biased toward w)
        val dduqocj = tapWord("dduqocj", mapOf(3 to biasedTap('q', 'w')))
        assertEquals("được", c.correct(dduqocj, telex.decode("dduqocj"))?.bestAutoCommit)

        // nguqoif -> người (q biased toward w)
        val nguqoif = tapWord("nguqoif", mapOf(3 to biasedTap('q', 'w')))
        assertEquals("người", c.correct(nguqoif, telex.decode("nguqoif"))?.bestAutoCommit)

        // cyar -> của (y biased toward u)
        val cyar = tapWord("cyar", mapOf(1 to biasedTap('y', 'u')))
        assertEquals("của", c.correct(cyar, telex.decode("cyar"))?.bestAutoCommit)

        // vieeth -> việt (h biased toward j)
        val vieeth = tapWord("vieeth", mapOf(5 to biasedTap('h', 'j')))
        assertEquals("việt", c.correct(vieeth, telex.decode("vieeth"))?.bestAutoCommit)

        // moptj -> một (p biased toward o)
        val moptj = tapWord("moptj", mapOf(2 to biasedTap('p', 'o')))
        assertEquals("một", c.correct(moptj, telex.decode("moptj"))?.bestAutoCommit)
    }

    @Test
    fun spatialBiasDisambiguatesBetweenCompetingNeighbors() {
        val c = newCorrector()

        // dsau: 's' biased right toward 'd' -> "đau" (ddau)
        val towardD = tapWord("dsau", mapOf(1 to biasedTap('s', 'd', 0.48f)))
        assertEquals("đau", c.correct(towardD, "dsau")?.bestAutoCommit)

        // dsau: 's' biased left toward 'a' -> "dâu" (daau)
        val towardA = tapWord("dsau", mapOf(1 to biasedTap('s', 'a', 0.48f)))
        assertEquals("dâu", c.correct(towardA, "dsau")?.bestAutoCommit)
    }

    @Test
    fun adjacentSwapCorrectsLongWordsButDoesNotAutoCommitShortSlang() {
        val c = newCorrector()

        assertEquals("nữa", c.correct(tapWord("nwuax"), telex.decode("nwuax"))?.bestAutoCommit)
        assertEquals("bạn", c.correct(tapWord("bnaj"), telex.decode("bnaj"))?.bestAutoCommit)

        // 3-letter slang "nma": should not auto-commit to "nam"
        val nmaRes = c.correct(tapWord("nma"), telex.decode("nma"))
        assertNull(nmaRes?.bestAutoCommit)
        assertTrue(nmaRes == null || nmaRes.suggestions.contains("nam"))
    }

    @Test
    fun fatFingerDeletionCorrectsExtraAdjacentAndDuplicateTaps() {
        val c = newCorrector()

        // ddsau -> đau (s grazed next to d)
        val ddsau = tapWord("ddsau", mapOf(2 to biasedTap('s', 'd', 0.35f)))
        assertEquals("đau", c.correct(ddsau, telex.decode("ddsau"))?.bestAutoCommit)

        // nuqwax -> nữa (q grazed next to w)
        assertEquals("nữa", c.correct(tapWord("nuqwax"), telex.decode("nuqwax"))?.bestAutoCommit)

        // nnuwax -> nữa (accidental double n)
        assertEquals("nữa", c.correct(tapWord("nnuwax"), telex.decode("nnuwax"))?.bestAutoCommit)

        // chawos -> cháo (w grazed next to s)
        val chawos = tapWord("chawos", mapOf(3 to biasedTap('w', 's', 0.45f)))
        assertEquals("cháo", c.correct(chawos, telex.decode("chawos"))?.bestAutoCommit)
    }

    @Test
    fun targetedEdit2FallbackCorrectsDoubleSlip() {
        val c = newCorrector()
        // nuqac: q biased toward w, c biased toward x -> nuwax -> nữa
        val events = tapWord(
            "nuqac",
            mapOf(
                2 to biasedTap('q', 'w', 0.45f),
                4 to biasedTap('c', 'x', 0.45f),
            )
        )
        val res = c.correct(events, telex.decode("nuqac"))
        assertNotNull(res)
        assertEquals("nữa", res.bestAutoCommit)
    }

    @Test
    fun fastPathGateAndBilingualEnglishSafety() {
        val c = newCorrector()

        // Valid Vietnamese syllables return null immediately
        for (vn in listOf("nuwax", "dduwowcj", "khoong", "ddau", "chaso")) {
            assertNull(c.correct(tapWord(vn), telex.decode(vn)), "Expected null for valid VN '$vn'")
        }

        // Known English words must not be corrupted into Vietnamese
        for (en in listOf("fix", "bug", "set", "log", "text", "query", "nginx", "google")) {
            assertNull(c.correct(tapWord(en), telex.decode(en)), "Expected null for English '$en'")
        }

        // Non-letter or >11 chars return null
        assertNull(c.correct(tapWord("nu1ax"), "nu1ax"))
        assertNull(c.correct(tapWord("abcdefghijkl"), "abcdefghijkl"))
    }

    @Test
    fun preservesTypedCase() {
        val c = newCorrector()

        val capFirst = tapWord("Nuqax", mapOf(2 to biasedTap('q', 'w')))
        assertEquals("Nữa", c.correct(capFirst, telex.decode("Nuqax"))?.bestAutoCommit)

        val allCaps = tapWord("NUQAX", mapOf(2 to biasedTap('q', 'w')))
        assertEquals("NỮA", c.correct(allCaps, telex.decode("NUQAX"))?.bestAutoCommit)

        val capDsau = tapWord("Dsau", mapOf(1 to biasedTap('s', 'd')))
        assertEquals("Đau", c.correct(capDsau, telex.decode("Dsau"))?.bestAutoCommit)
    }

    @Test
    fun latencyBenchmarkUnder3msPerWord() {
        val c = newCorrector()
        val nuqax = tapWord("nuqax", mapOf(2 to biasedTap('q', 'w')))
        val decoded = telex.decode("nuqax")

        repeat(100) { c.correct(nuqax, decoded) }

        val iterations = 1000
        val startNs = System.nanoTime()
        repeat(iterations) {
            val res = c.correct(nuqax, decoded)
            assertEquals("nữa", res?.bestAutoCommit)
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / iterations
        println("PreTelexSpatialCorrector avg latency: ${"%.4f".format(avgMs)} ms/word ($iterations runs in ${"%.2f".format(elapsedMs)} ms)")
        assertTrue(avgMs < 3.0, "Expected avg latency < 3.0 ms, got $avgMs ms")
    }

    @Test
    fun coverageAuditVnLexiconVsSyllableValidator() {
        assertNotNull(VNLexicon2Data.blob)
        val total = VNLexicon2Data.count
        var covered = 0
        val uncovered = ArrayList<String>()

        for (id in 0 until total) {
            val word = VNSuggest.display(id)
            if (SyllableValidator.isValidSyllable(word, teencode = true)) {
                covered++
            } else {
                uncovered.add(word)
            }
        }
        val pct = covered * 100.0 / total
        println("Coverage audit (vnlexicon.bin vs SyllableValidator): $covered / $total (${"%.2f".format(pct)}%). Uncovered (${uncovered.size}): $uncovered")
        assertTrue(pct >= 98.0, "Expected >= 98% coverage of vnlexicon.bin, got $pct% ($uncovered)")
    }

    @Test
    fun spatialEvidenceGateBlocksDeadCenterSlangAcronymsAndNames() {
        val c = newCorrector()
        for (w in listOf("ko", "dc", "cx", "bt", "ntn", "mik", "git", "phuc", "ngoc", "thik")) {
            val res = c.correct(tapWord(w), telex.decode(w))
            assertNull(res?.bestAutoCommit, "Expected null bestAutoCommit for dead-center '$w', got '${res?.bestAutoCommit}'")
        }
        // Suggestions remain populated for the suggestion strip (use 'thik', which is not in EnglishWordLookup)
        val thikRes = c.correct(tapWord("thik"), telex.decode("thik"))
        assertNotNull(thikRes)
        assertTrue(thikRes.suggestions.isNotEmpty(), "Expected suggestions to remain available for 'thik'")
    }

    @Test
    fun spatialEvidenceGateAllowsBiasedShortWordSlips() {
        val c = newCorrector()

        // cop -> cô (p biased 0.40f toward o)
        val cop = tapWord("cop", mapOf(2 to biasedTap('p', 'o', 0.40f)))
        assertEquals("cô", c.correct(cop, telex.decode("cop"))?.bestAutoCommit)

        // dsi -> đi (s biased 0.40f toward d)
        val dsi = tapWord("dsi", mapOf(1 to biasedTap('s', 'd', 0.40f)))
        assertEquals("đi", c.correct(dsi, telex.decode("dsi"))?.bestAutoCommit)

        // meh -> mẹ (h biased 0.40f toward j)
        val meh = tapWord("meh", mapOf(2 to biasedTap('h', 'j', 0.40f)))
        assertEquals("mẹ", c.correct(meh, telex.decode("meh"))?.bestAutoCommit)

        // Biased 2-keystroke slang ('vk' with 'k' biased 0.40f toward 'i') must not auto-commit, but still suggests 'vi'
        val vkBiased = tapWord("vk", mapOf(1 to biasedTap('k', 'i', 0.40f)))
        val vkRes = c.correct(vkBiased, telex.decode("vk"))
        assertNull(vkRes?.bestAutoCommit)
        assertNotNull(vkRes)
        assertTrue(vkRes.suggestions.contains("vi"))

        // Moderate bias (0.25f) on a 3-letter word ('cop' biased 0.25f toward 'o') must not auto-commit
        val copWeak = tapWord("cop", mapOf(2 to biasedTap('p', 'o', 0.25f)))
        assertNull(c.correct(copWeak, telex.decode("cop"))?.bestAutoCommit)
    }
}
