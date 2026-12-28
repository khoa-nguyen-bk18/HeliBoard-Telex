// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import android.content.Context
import android.graphics.Canvas
import com.viettelex.keyboard.AdjacentKeyFixer
import com.viettelex.keyboard.KeyboardData
import com.viettelex.keyboard.ReEdit
import com.viettelex.keyboard.VNSuggest
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.latin.DictionaryFacilitator
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.WordComposer
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.inputlogic.SpaceState
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.util.Locale

/**
 * Every place where HeliBoard code calls into Vietnamese Telex goes through this object, so the
 * upstream files only carry one-line hook calls. Keep the logic here, not in the upstream files.
 */
object VietTelexHooks {
    const val COMBINING_SPEC = "viet_telex"

    // ---- LatinIME ----

    /** Called from LatinIME.onCreate: lexicon asset access and preference snapshot. */
    @JvmStatic
    fun onCreate(context: Context) {
        val assets = context.applicationContext.assets
        KeyboardData.install { name -> runCatching { assets.open(name) }.getOrNull() }
        VietTelexSettings.install(context)
        AdaptiveTouchController.install(context)
    }

    // ---- InputLogic ----

    /** Vietnamese subtypes without explicit combining rules use the Telex combiner. */
    @JvmStatic
    fun combiningSpecFor(combiningSpec: String?, settingsValues: SettingsValues?): String? =
        if (combiningSpec.isNullOrEmpty() && settingsValues != null && settingsValues.mLocale.language == "vi")
            COMBINING_SPEC
        else combiningSpec

    /** [beforeCodeInput] result: nothing for InputLogic to do. */
    const val ACTION_NONE = 0
    /** [beforeCodeInput] result: unlearn the composing word and reset the entire input state. */
    const val ACTION_UNLEARN_AND_RESET = 1
    /** [beforeCodeInput] result: commit the composing word without separator. */
    const val ACTION_COMMIT_TYPED = 2
    /** [beforeCodeInput] result: reset the entire input state, keeping the composing word in the text. */
    const val ACTION_RESET = 3

    /**
     * Runs at the start of InputLogic.onCodeInput (inside the batch edit). Finishes a word picked
     * from the suggestion strip when typing continues after it, and re-seeds the word before the
     * cursor when a tone/horn key follows a finished word ("Sửa dấu từ đã gõ").
     * Returns one of the ACTION_ constants for things only InputLogic can do.
     */
    @JvmStatic
    fun beforeCodeInput(
        wordComposer: WordComposer, connection: RichInputConnection, spaceState: Int,
        settingsValues: SettingsValues, event: Event
    ): Int {
        if (!wordComposer.hasVietTelexCombiner()) return ACTION_NONE
        if (SpaceState.PHANTOM == spaceState && wordComposer.isComposingWord
            && !event.isFunctionalKeyEvent && event.codePoint >= 0
            && !settingsValues.isWordSeparator(event.codePoint)
        ) {
            return if (wordComposer.isCursorFrontOrMiddleOfComposingWord) ACTION_UNLEARN_AND_RESET
            else ACTION_COMMIT_TYPED
        }
        // A letter typed at the front or in the middle of the composing word, e.g. after the app
        // emptied the field while a word was being composed (search box "X"). InputLogic resets in
        // handleNonSeparatorEvent, but only after the combiner has already passed the key through
        // raw; reset first (same rules as handleNonSeparatorEvent) so the combiner starts clean.
        if (wordComposer.isComposingWord && wordComposer.isCursorFrontOrMiddleOfComposingWord
            && !event.isFunctionalKeyEvent && event.codePoint > 0
            && !settingsValues.isWordSeparator(event.codePoint)
        ) {
            return if (wordComposer.isCursorInFrontOfComposingWord) ACTION_RESET else ACTION_UNLEARN_AND_RESET
        }
        if (!wordComposer.isComposingWord && (VietTelexSettings.current?.reEditWords ?: true)
            && !event.isFunctionalKeyEvent && event.codePoint > 0 && event.codePoint < 128
            && !connection.hasSelection()
        ) {
            val ch = event.codePoint.toChar()
            if (!ReEdit.isTransformKey(ch, false)) return ACTION_NONE
            val before = connection.getTextBeforeCursor(64, 0) ?: return ACTION_NONE
            val after = connection.getTextAfterCursor(2, 0)
            if (!ReEdit.atWordEnd(after?.toString() ?: "")) return ACTION_NONE
            val trailing = ReEdit.trailingWord(before.toString()) ?: return ACTION_NONE
            val vt = wordComposer.vietTelexCombiner ?: return ACTION_NONE
            if (vt.canSeedAndTransform(trailing, ch)) {
                connection.deleteTextBeforeCursor(trailing.length)
                wordComposer.reset()
                if (vt.seedForTransform(trailing)) wordComposer.syncVietTelexState(true, true)
            }
        }
        return ACTION_NONE
    }

    /**
     * After a backspace when suggestions are not looked up: re-open the word that was just
     * committed so tones can be changed. Deletes it from the field and returns the text that
     * InputLogic must set as composing text, or null.
     */
    @JvmStatic
    fun reopenAfterDelete(wordComposer: WordComposer, connection: RichInputConnection): String? {
        if (!wordComposer.hasVietTelexCombiner() || connection.hasSelection()) return null
        val vt = wordComposer.vietTelexCombiner ?: return null
        val before = connection.getTextBeforeCursor(64, 0) ?: return null
        if (VikeyAutoSwitchOracle.isEnabled) {
            val autoWord = vt.lastAutoSwitchWord
            if (autoWord != null && before.toString().endsWith(autoWord)) {
                VikeyAutoSwitchOracle.onBackspace()
                vt.reopenAutoSwitchWord(autoWord)
                wordComposer.syncVietTelexState(true, true)
                connection.deleteTextBeforeCursor(autoWord.length)
                return autoWord
            }
            VikeyAutoSwitchOracle.onBackspace()
        }
        if (!(VietTelexSettings.current?.reEditWords ?: true)) return null
        if (!vt.engine.canReopenLastCommit) return null
        val reopened = vt.engine.reopenLastCommit()
        if (reopened == null || !before.toString().endsWith(reopened)) {
            vt.engine.reset()
            return null
        }
        wordComposer.syncVietTelexState(true, true)
        connection.deleteTextBeforeCursor(reopened.length)
        return reopened
    }

    /** Applies auto-restore etc. to the composing word right before it is committed at a boundary. */
    @JvmStatic
    fun finishBoundary(wordComposer: WordComposer) {
        val vt = wordComposer.vietTelexCombiner ?: return
        if (!wordComposer.isComposingWord || wordComposer.isBatchMode) return
        val raw = vt.rawKeystrokes ?: wordComposer.typedWord
        val committed = vt.commitBoundary()
        wordComposer.syncVietTelexState(true, false)
        wordComposer.setAutoCorrection(null)
        if (TouchDebugOverlay.isEnabled()) {
            TouchDebugOverlay.onBoundaryCommit(raw, committed, committed, layer2Rescued = false)
        }
        DynamicTapzoneController.onBoundaryOrReset(vt.autoEnglishMode || vt.engine.previousWordEnglish)
    }

    /** A separator was committed; may apply a retroactive English correction to previous words. */
    @JvmStatic
    fun noteBoundaryCharacter(wordComposer: WordComposer, codePoint: Int, connection: RichInputConnection) {
        if (codePoint < 0 || codePoint > 0xFFFF) return
        wordComposer.vietTelexCombiner?.noteBoundaryCharacter(codePoint.toChar(), connection)
    }

    /** Input restarted or the cursor moved: forget cross-word context. */
    @JvmStatic
    fun resetContext(wordComposer: WordComposer) {
        val vt = wordComposer.vietTelexCombiner ?: return
        vt.resetContext()
        wordComposer.syncVietTelexState(false, false)
        if (TouchDebugOverlay.isEnabled()) {
            TouchDebugOverlay.onComposingChanged("", "")
        }
        DynamicTapzoneController.onBoundaryOrReset(vt.engine.previousWordEnglish)
    }

    /** Resolves Layer-1 dynamic tapzones for Vietnamese Telex when enabled. */
    @JvmStatic
    fun resolveDynamicHitKey(keyboard: Keyboard?, touchX: Int, touchY: Int, primaryKey: Key?): Key? =
        DynamicTapzoneController.resolveHitKey(keyboard, touchX, touchY, primaryKey)

    /** Draws the live touch & hitbox debug overlay when enabled in Vietnamese Telex settings. */
    @JvmStatic
    fun drawDebugOverlay(view: MainKeyboardView, canvas: Canvas, keyboard: Keyboard?, keyDetector: KeyDetector?) {
        TouchDebugOverlay.draw(view, canvas, keyboard, keyDetector)
    }

    /**
     * Resolves a Pre-Telex spatial auto-correction at word boundary (space/punctuation) and sets it on
     * [wordComposer] so InputLogic commits it and enables native Backspace undo via LastComposedWord.
     */
    @JvmStatic
    fun resolveBoundaryAutoCorrection(
        wordComposer: WordComposer,
        dictionaryFacilitator: DictionaryFacilitator?,
        keyboard: Keyboard?,
        connection: RichInputConnection,
        settingsValues: SettingsValues,
    ) {
        val vt = wordComposer.vietTelexCombiner ?: return
        if (!wordComposer.isComposingWord || wordComposer.isBatchMode || wordComposer.isResumed) return
        val snapshot = vt.lastBoundarySnapshot ?: return

        if (VietTelexSettings.current?.spatialAutoCorrect == false || snapshot.wasEnglishRun || vt.autoEnglishMode) {
            AdaptiveTouchController.onCleanBoundaryWord(
                keyboard = keyboard,
                events = snapshot.events,
                rawWord = snapshot.rawString,
                committedWord = wordComposer.typedWord,
                hadBackspace = snapshot.hadBackspace,
                snappedFlags = snapshot.snappedFlags,
                layer2Rescued = false,
            )
            return
        }

        val ngram = connection.getNgramContextFromNthPreviousWord(settingsValues.mSpacingAndPunctuations, 2)
        val prevWord = ngram.extractPrevWordsContextArray().firstOrNull()?.takeIf { it.isNotEmpty() }
        val result = SpatialCorrectionManager.correctAtBoundary(
            events = snapshot.events,
            currentDecoded = wordComposer.typedWord,
            prevWord = prevWord,
            keyboard = keyboard,
            facilitator = dictionaryFacilitator,
        )
        val commitWord = result?.bestAutoCommit
        if (commitWord == null || commitWord == wordComposer.typedWord) {
            AdaptiveTouchController.onCleanBoundaryWord(
                keyboard = keyboard,
                events = snapshot.events,
                rawWord = snapshot.rawString,
                committedWord = wordComposer.typedWord,
                hadBackspace = snapshot.hadBackspace,
                snappedFlags = snapshot.snappedFlags,
                layer2Rescued = false,
            )
            return
        }
        if (TouchDebugOverlay.isEnabled()) {
            TouchDebugOverlay.markLastBoundaryLayer2Rescue(commitWord)
        }

        wordComposer.setAutoCorrection(
            SuggestedWordInfo(
                commitWord, "", SuggestedWordInfo.MAX_SCORE - 1,
                SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_USER_TYPED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE
            )
        )
    }

    // ---- Suggest ----

    /** Adds Vietnamese completions and slip corrections to [suggestionsContainer]. */
    @JvmStatic
    @JvmOverloads
    fun addSuggestions(
        wordComposer: WordComposer, typedWordString: String,
        suggestionsContainer: ArrayList<SuggestedWordInfo>, currentLocale: Locale,
        keyboard: Keyboard? = null, dictionaryFacilitator: DictionaryFacilitator? = null
    ) {
        if (!wordComposer.isComposingWord) return
        if (wordComposer.vietTelexCombiner?.autoEnglishMode == true) return
        if (currentLocale.language != "vi" && wordComposer.vietTelexRawKeystrokes == null) return
        val raw = wordComposer.vietTelexRawKeystrokes ?: typedWordString
        if (raw.isEmpty() || typedWordString.isEmpty()) return

        val pool = VNSuggest.matches(typedWordString, poolLimit = 24, excluding = typedWordString.lowercase())
        val autoFixAdjacent = VietTelexSettings.current?.autoFixAdjacent != false
        val spatialSuggestions = if (autoFixAdjacent && pool.isEmpty() && raw.length >= 2) {
            wordComposer.vietTelexTouchEvents?.let { touch ->
                SpatialCorrectionManager.suggestWhileTyping(touch, typedWordString, keyboard, dictionaryFacilitator)?.suggestions
            }.orEmpty()
        } else emptyList()
        val fix = if (autoFixAdjacent && pool.isEmpty() && spatialSuggestions.isEmpty() && raw.length >= 2) {
            AdjacentKeyFixer.lexiconCorrection(raw, { VietTelexCombiner.composeTrial(it) }, false)
        } else null
        val slip = if (autoFixAdjacent && spatialSuggestions.isEmpty() && fix == null && raw.length >= 2) {
            AdjacentKeyFixer.lexiconToneSlip(raw, { VietTelexCombiner.composeTrial(it) }, false)
        } else null

        // follow the case of what is being typed: "Viê" → "Việt", "VIÊ" → "VIỆT"
        val capitalizeFirst = typedWordString.firstOrNull()?.isUpperCase() == true
        val allCaps = typedWordString.codePointCount(0, typedWordString.length) > 1
            && typedWordString.any { it.isLetter() } && typedWordString.none { it.isLowerCase() }
        fun applyCase(word: String): String = when {
            word.isEmpty() -> word
            allCaps -> word.uppercase(currentLocale)
            capitalizeFirst -> word.replaceFirstChar { it.uppercase() }
            else -> word
        }
        fun info(word: String, score: Int) = SuggestedWordInfo(
            word, "", score, SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_USER_TYPED,
            SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE
        )

        val typedLower = typedWordString.lowercase()
        val placed = HashSet<String>()
        var insertPos = 0
        // Puts [word] at [insertPos]. A copy the main dictionary already suggested is moved here
        // instead of being kept further down: the dictionary often already has the most frequent
        // completions ("không" for "khôn"), and skipping them pushed them off the strip.
        fun place(word: String, score: Int): Boolean {
            val formatted = applyCase(word)
            val lower = formatted.lowercase()
            if (lower == typedLower || !placed.add(lower)) return false
            // only entries after insertPos can match: earlier ones are words placed here before
            suggestionsContainer.removeAll { it.word.lowercase() == lower }
            suggestionsContainer.add(insertPos++, info(formatted, score))
            return true
        }

        if (spatialSuggestions.isNotEmpty()) {
            var fixScore = SuggestedWordInfo.MAX_SCORE - 1
            for (s in spatialSuggestions.take(3)) {
                if (place(s, fixScore)) fixScore--
            }
        } else if (fix != null) {
            place(fix, SuggestedWordInfo.MAX_SCORE - 1)
        }

        var score = SuggestedWordInfo.MAX_SCORE - 10
        for (candidate in pool.take(5)) {
            if (place(candidate.word, score)) score--
        }

        if (slip != null) place(slip, score)
    }
}
