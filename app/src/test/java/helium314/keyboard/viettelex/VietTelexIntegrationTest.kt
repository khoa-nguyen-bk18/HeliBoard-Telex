// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import com.viettelex.keyboard.MapKeyboardGeometry
import helium314.keyboard.event.Event
import helium314.keyboard.viettelex.VietTelexCombiner
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.WordComposer
import helium314.keyboard.latin.common.Constants
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.viettelex.VietTelexSettings
import helium314.keyboard.viettelex.VietTelexHooks
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.util.Locale
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class VietTelexIntegrationTest {

    /** Other Robolectric tests (InputLogicTest) leave global settings behind; start from "no settings". */
    @BeforeTest
    fun clearGlobalSettings() {
        val field = Settings::class.java.getDeclaredField("mSettingsValues").apply { isAccessible = true }
        field.set(Settings.getInstance(), null)
        VietTelexSettings.current = null
    }

    @AfterTest
    fun clearGeometryOverride() {
        SpatialCorrectionManager.testGeometryOverride = null
    }

    @Test
    fun testTouchEventsTrackThroughMidWordBackspace() {
        val combiner = VietTelexCombiner()
        fun tap(ch: Char, x: Int, y: Int) {
            combiner.processEvent(arrayListOf(), Event.createSoftwareKeypressEvent(ch.code, 0, x, y, false))
        }
        tap('n', 650, 350)
        tap('u', 650, 70)
        tap('z', 150, 350)
        combiner.processEvent(
            arrayListOf(),
            Event.createSoftwareKeypressEvent(
                Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
            )
        )
        tap('q', 95, 70)
        tap('a', 100, 210)
        tap('x', 250, 350)

        val events = combiner.rawTouchEvents
        assertEquals(5, events?.size)
        assertEquals(listOf('n', 'u', 'q', 'a', 'x'), events?.map { it.pressedChar })
        assertEquals(listOf(650f, 650f, 95f, 100f, 250f), events?.map { it.touchX })
        assertEquals(listOf(350f, 70f, 70f, 210f, 350f), events?.map { it.touchY })
    }

    @Test
    fun testSpatialAddSuggestionsPromotesClosestCandidate() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val geom = MapKeyboardGeometry.qwertyDefault(keyWidth = 100f, keyHeight = 140f)
        SpatialCorrectionManager.testGeometryOverride = geom

        val wc = WordComposer()
        wc.restartCombining("viet_telex")
        // Type "dsau" with 's' biased right toward 'd'
        val sKey = geom.getKey('s')!!
        val dKey = geom.getKey('d')!!
        val coords = mapOf(
            0 to (geom.getKey('d')!!.centerX to geom.getKey('d')!!.centerY),
            1 to (sKey.centerX + (dKey.centerX - sKey.centerX) * 0.45f to sKey.centerY),
            2 to (geom.getKey('a')!!.centerX to geom.getKey('a')!!.centerY),
            3 to (geom.getKey('u')!!.centerX to geom.getKey('u')!!.centerY),
        )
        "dsau".forEachIndexed { idx, ch ->
            val (x, y) = coords[idx]!!
            val ev = Event.createSoftwareKeypressEvent(ch.code, 0, x.toInt(), y.toInt(), false)
            wc.applyProcessedEvent(wc.processEvent(ev))
        }

        val container = ArrayList<SuggestedWordInfo>()
        VietTelexHooks.addSuggestions(wc, wc.typedWord, container, Locale.forLanguageTag("vi"))
        assertEquals("đau", container.firstOrNull()?.word)
    }

    @Test
    fun testReEditWordsFeature() {
        val combiner = VietTelexCombiner()
        // 1. Seed existing word on cursor/backspace ("viêt" -> add 'j' -> "việt")
        assertTrue(combiner.canSeedAndTransform("viêt", 'j'))
        assertTrue(combiner.seedForTransform("viêt"))
        val ev = combiner.processEvent(arrayListOf(), Event.createSoftwareKeypressEvent('j'.code, 0, 0, 0, false))
        assertTrue(ev.isConsumed)
        assertEquals("việt", combiner.combiningStateFeedback.toString())

        // 2. Resume committed word after space ("anh " -> backspace -> "anh" + 's' -> "ánh")
        combiner.resetContext()
        for (ch in "anh") {
            combiner.processEvent(arrayListOf(), Event.createSoftwareKeypressEvent(ch.code, 0, 0, 0, false))
        }
        assertEquals("anh", combiner.commitBoundary())
        combiner.resumeWord("anh")
        combiner.processEvent(arrayListOf(), Event.createSoftwareKeypressEvent('s'.code, 0, 0, 0, false))
        assertEquals("ánh", combiner.combiningStateFeedback.toString())
    }

    @Test
    fun testWordComposerWithVietTelexCombinerChain() {
        val wordComposer = WordComposer()
        wordComposer.restartCombining("viet_telex")
        assertTrue(wordComposer.hasVietTelexCombiner())

        for (ch in "tieengs") {
            val event = Event.createSoftwareKeypressEvent(ch.code, 0, 0, 0, false)
            val processed = wordComposer.processEvent(event)
            wordComposer.applyProcessedEvent(processed)
        }
        assertEquals("tiếng", wordComposer.typedWord)
        assertEquals("tieengs", wordComposer.vietTelexRawKeystrokes)

        // Copy preserves raw keystrokes and hasVietTelexCombiner for Suggest
        val copy = wordComposer.copy()
        assertTrue(copy.hasVietTelexCombiner())
        assertEquals("tieengs", copy.vietTelexRawKeystrokes)
    }

    @Test
    fun testVietnameseDictionaryPresence() {
        val dict = listOf("src/main/assets/dicts/main_vi.dict", "app/src/main/assets/dicts/main_vi.dict")
            .map { java.io.File(it) }.firstOrNull { it.isFile } ?: java.io.File("src/main/assets/dicts/main_vi.dict")
        assertTrue(dict.exists(), "main_vi.dict should exist in assets/dicts")
        assertTrue(dict.length() > 100_000, "main_vi.dict should be a valid non-empty dictionary file")
    }

    private fun VietTelexCombiner.type(text: String) {
        for (ch in text) processEvent(arrayListOf(), Event.createSoftwareKeypressEvent(ch.code, 0, 0, 0, false))
    }

    /** Word resumed by moving the cursor back to its end (no reopen snapshot), as in WordComposer.setComposingWord. */
    private fun resumed(word: String) = VietTelexCombiner().apply { reset(); resumeWord(word) }

    @Test
    fun reEditResumedWordThenMoreLettersThenTone() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val c = resumed("tiê")
        c.type("ngs")
        assertEquals("tiếng", c.combiningStateFeedback.toString())
    }

    @Test
    fun reEditAutoRestoredWordGetsTone() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val c = VietTelexCombiner()
        c.type("vieet")
        assertEquals("vieet", c.commitBoundary()) // invalid "viêt" is restored to raw keys
        c.reset()
        c.resumeWord("vieet") // backspace over the space
        c.type("j")
        assertEquals("việt", c.combiningStateFeedback.toString())
    }

    @Test
    fun reEditKeepsEnglishAndExistingBehaviour() {
        VietTelexSettings.current = VietTelexSettings.Values()
        resumed("google").let { it.type("s"); assertEquals("googles", it.combiningStateFeedback.toString()) }
        resumed("anh").let { it.type("s"); assertEquals("ánh", it.combiningStateFeedback.toString()) }
        resumed("tieng").let { it.type("s"); assertEquals("tiéng", it.combiningStateFeedback.toString()) }
        resumed("to").let { it.type("o"); assertEquals("tô", it.combiningStateFeedback.toString()) }
        resumed("hoc").let { it.type("j"); assertEquals("học", it.combiningStateFeedback.toString()) }
        // re-edit disabled: resumed word is locked, letters are appended literally
        VietTelexSettings.current = VietTelexSettings.Values(reEditWords = false)
        resumed("tiê").let { it.type("ngs"); assertEquals("tiêngs", it.combiningStateFeedback.toString()) }
        resumed("vieet").let { it.type("j"); assertEquals("vieetj", it.combiningStateFeedback.toString()) }
    }

    @Test
    fun seedAfterWordWithoutComposingHandlesRestoredWord() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val c = VietTelexCombiner()
        assertTrue(c.canSeedAndTransform("vieet", 'j'))
        assertTrue(c.seedForTransform("vieet"))
        c.type("j")
        assertEquals("việt", c.combiningStateFeedback.toString())
        assertEquals(false, VietTelexCombiner().canSeedAndTransform("google", 's'))
    }


    @Test
    fun suggestionsPromoteCompletionsTheDictionaryAlreadyHas() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val wordComposer = WordComposer()
        wordComposer.restartCombining("viet_telex")
        for (ch in "khoon") wordComposer.applyProcessedEvent(
            wordComposer.processEvent(Event.createSoftwareKeypressEvent(ch.code, 0, 0, 0, false)))
        assertEquals("khôn", wordComposer.typedWord)
        fun dict(word: String, score: Int) = SuggestedWordInfo(word, "", score, SuggestedWordInfo.KIND_CORRECTION,
            Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        // main dictionary already suggested the most frequent completion, but low in the list
        val container = arrayListOf(dict("khống", 120), dict("khôn", 110), dict("khống chế", 100), dict("không", 90))
        VietTelexHooks.addSuggestions(wordComposer, "khôn", container, Locale.forLanguageTag("vi"))
        assertEquals(listOf("không", "khốn", "khổng", "khống", "khồng"), container.take(5).map { it.word })
        assertEquals(1, container.count { it.word == "không" })
        assertEquals(1, container.count { it.word == "khống" })
        assertTrue(container.any { it.word == "khống chế" }) // other dictionary entries are kept
    }


    private fun composeVietnamese(keys: String) = WordComposer().apply {
        restartCombining("viet_telex")
        for (ch in keys) applyProcessedEvent(processEvent(Event.createSoftwareKeypressEvent(ch.code, 0, 0, 0, false)))
    }

    @Test
    fun capitalizationIsTrackedForComposedVietnameseWords() {
        VietTelexSettings.current = VietTelexSettings.Values()
        // HeliBoard capitalizes dictionary suggestions (and autocorrections) from these flags
        composeVietnamese("Vieej").let {
            assertEquals("Việ", it.typedWord)
            assertTrue(it.isOrWillBeOnlyFirstCharCapitalized)
            assertEquals(false, it.isAllUpperCase)
        }
        composeVietnamese("VIEEJT").let {
            assertEquals("VIỆT", it.typedWord)
            assertTrue(it.isAllUpperCase)
            assertTrue(it.isMostlyCaps)
            assertEquals(false, it.isOrWillBeOnlyFirstCharCapitalized)
        }
        composeVietnamese("vieejt").let {
            assertEquals("việt", it.typedWord)
            assertEquals(false, it.isOrWillBeOnlyFirstCharCapitalized)
            assertEquals(false, it.isAllUpperCase)
            assertEquals(false, it.isMostlyCaps)
        }
    }


    @Test
    fun vietnameseSuggestionsFollowTypedCase() {
        VietTelexSettings.current = VietTelexSettings.Values()
        val vi = Locale.forLanguageTag("vi")
        for ((keys, expected) in listOf("khoon" to "không", "Khoon" to "Không", "KHOON" to "KHÔNG")) {
            val wc = composeVietnamese(keys)
            val container = ArrayList<SuggestedWordInfo>()
            VietTelexHooks.addSuggestions(wc, wc.typedWord, container, vi)
            assertEquals(expected, container.first().word, "typed $keys")
        }
    }

}
