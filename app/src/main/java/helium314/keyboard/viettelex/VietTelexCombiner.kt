// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import com.viettelex.keyboard.Cp
import com.viettelex.keyboard.RawTouchEvent
import com.viettelex.keyboard.ReEdit
import com.viettelex.telexcore.TelexAction
import com.viettelex.telexcore.TelexEngine
import helium314.keyboard.event.Combiner
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.settings.Settings
import java.util.ArrayList

/**
 * Vietnamese Telex combiner powered by [TelexEngine] from VietTelex.
 */
class VietTelexCombiner : Combiner {
    data class BoundarySpatialSnapshot(
        val events: List<RawTouchEvent>,
        val rawString: String,
        val wasEnglishRun: Boolean,
        val hadBackspace: Boolean = false,
        val snappedFlags: BooleanArray = BooleanArray(0),
    )

    val engine = TelexEngine()
    private val committedPrefix = StringBuilder()
    private var pendingSeedWord: String? = null
    private var boundaryCommittedWord: String? = null
    private var isResumedLocked = false
    var cursorAtWordEnd = true
    var autoEnglishMode: Boolean = false
        private set
    private val recentCommittedWords = ArrayDeque<String>(4)
    internal var lastAutoSwitchWord: String? = null
        private set
    private var reopenedFromAutoSwitch = false

    private val touchEvents = ArrayList<RawTouchEvent>(16)
    private val snappedFlags = ArrayList<Boolean>(16)
    private var hadBackspaceInWord = false
    private var hasInvalidTouchCoord = false
    var lastBoundarySnapshot: BoundarySpatialSnapshot? = null
        private set

    private fun clearTouchBuffer() {
        touchEvents.clear()
        snappedFlags.clear()
        hadBackspaceInWord = false
        hasInvalidTouchCoord = false
    }

    private fun reconcileTouchEventsAfterBackspace() {
        hadBackspaceInWord = true
        if (hasInvalidTouchCoord) return
        val surviving = engine.rawKeystrokes
        if (surviving.isEmpty()) {
            touchEvents.clear()
            snappedFlags.clear()
            return
        }
        val reconciled = ArrayList<RawTouchEvent>(surviving.length)
        val reconciledSnaps = ArrayList<Boolean>(surviving.length)
        var ti = 0
        for (si in surviving.indices) {
            val ch = surviving[si]
            while (ti < touchEvents.size && touchEvents[ti].pressedChar != ch) {
                ti++
            }
            if (ti >= touchEvents.size) {
                clearTouchBuffer()
                hasInvalidTouchCoord = true
                return
            }
            reconciled.add(touchEvents[ti])
            reconciledSnaps.add(if (ti < snappedFlags.size) snappedFlags[ti] else false)
            ti++
        }
        touchEvents.clear()
        touchEvents.addAll(reconciled)
        snappedFlags.clear()
        snappedFlags.addAll(reconciledSnaps)
    }

    fun syncSettings(vs: VietTelexSettings.Values? = VietTelexSettings.current) {
        if (vs == null) return
        VikeyAutoSwitchOracle.syncSettings(vs)
        val vikeyOn = VikeyAutoSwitchOracle.isEnabled
        engine.freeMarking = vs.freeMarking
        engine.simpleTelex = vs.simpleTelex
        engine.contextualEnglish = if (vikeyOn) false else vs.contextualEnglish
        engine.retroactiveEnglish = if (vikeyOn) false else vs.contextualEnglish
        engine.liveSpellCheck = vs.liveSpellCheck
        engine.eagerEnglishRestore = if (vikeyOn) false else vs.autoRestore
        autoEnglishMode = if (vikeyOn) VikeyAutoSwitchOracle.isEnglishMode else false
    }

    val isEmpty: Boolean
        get() = engine.isEmpty && committedPrefix.isEmpty() && pendingSeedWord == null && boundaryCommittedWord == null

    val rawKeystrokes: String?
        get() {
            if (!engine.isEmpty) {
                return if (committedPrefix.isEmpty()) engine.rawKeystrokes
                else committedPrefix.toString() + engine.rawKeystrokes
            }
            return pendingSeedWord
        }

    val rawTouchEvents: List<RawTouchEvent>?
        get() {
            if (hasInvalidTouchCoord || committedPrefix.isNotEmpty() || pendingSeedWord != null || isResumedLocked) {
                return null
            }
            if (touchEvents.isEmpty() || touchEvents.size != engine.rawKeystrokes.length) {
                return null
            }
            return ArrayList(touchEvents)
        }

    override fun processEvent(previousEvents: ArrayList<Event>?, event: Event): Event {
        val sv = Settings.getValues()
        val vs = VietTelexSettings.current
        syncSettings(vs)

        if (event.keyCode == KeyCode.DELETE) {
            if (!cursorAtWordEnd) return event
            boundaryCommittedWord = null
            lastBoundarySnapshot = null
            if (VikeyAutoSwitchOracle.isEnabled && !isEmpty) {
                val undoEdit = VikeyAutoSwitchOracle.onBackspace()
                if (undoEdit != null) {
                    reopenedFromAutoSwitch = false
                    lastAutoSwitchWord = null
                    engine.reset()
                    committedPrefix.setLength(0)
                    pendingSeedWord = null
                    clearTouchBuffer()
                    hasInvalidTouchCoord = true
                    isResumedLocked = false
                    autoEnglishMode = VikeyAutoSwitchOracle.isEnglishMode
                    if (undoEdit.text.isNotEmpty()) {
                        committedPrefix.append(undoEdit.text)
                    }
                    return Event.createConsumedEvent(event)
                }
            }
            reopenedFromAutoSwitch = false
            pendingSeedWord?.let { w ->
                pendingSeedWord = null
                clearTouchBuffer()
                val dropped = Cp.dropLast(w, 1)
                if (dropped.isNotEmpty()) committedPrefix.append(dropped)
                if (TouchDebugOverlay.isEnabled()) {
                    TouchDebugOverlay.onComposingChanged(rawKeystrokes.orEmpty(), combiningStateFeedback.toString())
                }
                DynamicTapzoneController.onBackspace(combiningStateFeedback.toString(), rawKeystrokes.orEmpty(), engine.previousWordEnglish, cursorAtWordEnd, isResumedLocked)
                return Event.createConsumedEvent(event)
            }
            if (!engine.isEmpty) {
                engine.backspace()
                reconcileTouchEventsAfterBackspace()
                if (TouchDebugOverlay.isEnabled()) {
                    TouchDebugOverlay.onComposingChanged(rawKeystrokes.orEmpty(), combiningStateFeedback.toString())
                }
                DynamicTapzoneController.onBackspace(engine.composed, engine.rawKeystrokes, engine.previousWordEnglish, cursorAtWordEnd, isResumedLocked)
                return Event.createConsumedEvent(event)
            }
            if (committedPrefix.isNotEmpty()) {
                clearTouchBuffer()
                val dropped = Cp.dropLast(committedPrefix.toString(), 1)
                committedPrefix.setLength(0)
                committedPrefix.append(dropped)
                if (committedPrefix.isEmpty()) isResumedLocked = false
                if (TouchDebugOverlay.isEnabled()) {
                    TouchDebugOverlay.onComposingChanged(rawKeystrokes.orEmpty(), combiningStateFeedback.toString())
                }
                DynamicTapzoneController.onBackspace(combiningStateFeedback.toString(), rawKeystrokes.orEmpty(), engine.previousWordEnglish, cursorAtWordEnd, isResumedLocked)
                return Event.createConsumedEvent(event)
            }
            return event
        }

        if (event.isFunctionalKeyEvent || event.isGesture || event.isSuggestionStripPress) {
            return event
        }

        val codePoint = event.codePoint
        if (codePoint < 0) return event

        if (sv != null) {
            if (sv.mInputAttributes.mIsPasswordField || sv.mInputAttributes.isTypeNull()) {
                return event
            }
            val isSeparator = Character.getType(codePoint) == Character.OTHER_SYMBOL.toInt()
                || (Character.getType(codePoint) == Character.UNASSIGNED.toInt() && StringUtils.mightBeEmoji(codePoint))
                || sv.isWordSeparator(codePoint)
            if (isSeparator) {
                return event
            }
            if (!cursorAtWordEnd) {
                return event
            }
            if (isEmpty && !sv.isWordCodePoint(codePoint)) {
                return event
            }
            if (isEmpty && sv.mSpacingAndPunctuations.isWordConnector(codePoint)) {
                if (codePoint <= 0xFFFF) engine.noteBoundaryCharacter(codePoint.toChar())
                return event
            }
        } else {
            if (Character.isWhitespace(codePoint)) return event
        }

        boundaryCommittedWord = null
        lastBoundarySnapshot = null

        if (isResumedLocked) {
            clearTouchBuffer()
            hasInvalidTouchCoord = true
            committedPrefix.appendCodePoint(codePoint)
            return Event.createConsumedEvent(event)
        }

        pendingSeedWord?.let { w ->
            pendingSeedWord = null
            clearTouchBuffer()
            hasInvalidTouchCoord = true
            if (codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code) {
                val ch = codePoint.toChar()
                if (engine.seed(w)) {
                    val action = engine.feed(ch)
                    if (isReEditKey(ch) && action is TelexAction.Replace && action.backspaces > 0 && engine.composed != w + ch) {
                        return Event.createConsumedEvent(event)
                    }
                    // a plain letter extends the word ("tiê" + n): keep it in the engine so later tone keys apply
                    if (engine.composed == w + ch) return Event.createConsumedEvent(event)
                    engine.reset()
                } else if (isReEditKey(ch) && replayRawWord(engine, w, ch)) {
                    return Event.createConsumedEvent(event)
                }
            }
            committedPrefix.append(w)
            if (codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code) {
                engine.feed(codePoint.toChar())
            } else {
                if (codePoint <= 0xFFFF) engine.noteBoundaryCharacter(codePoint.toChar())
                committedPrefix.appendCodePoint(codePoint)
            }
            return Event.createConsumedEvent(event)
        }

        if (codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code) {
            val ch = codePoint.toChar()
            reopenedFromAutoSwitch = false
            lastAutoSwitchWord = null
            if (VikeyAutoSwitchOracle.isEnabled) {
                val midSwitch = VikeyAutoSwitchOracle.onCharacter(ch)
                if (midSwitch != null) {
                    autoEnglishMode = VikeyAutoSwitchOracle.isEnglishMode
                    engine.reset()
                    committedPrefix.setLength(0)
                    committedPrefix.append(midSwitch.text)
                    clearTouchBuffer()
                    hasInvalidTouchCoord = true
                    return Event.createConsumedEvent(event)
                }
                if (autoEnglishMode) {
                    clearTouchBuffer()
                    hasInvalidTouchCoord = true
                    committedPrefix.append(ch)
                    return Event.createConsumedEvent(event)
                }
            }
            engine.feed(ch)
            val geoChar = DynamicTapzoneController.onLetterCommitted(
                ch, engine.composed, engine.rawKeystrokes,
                engine.previousWordEnglish, cursorAtWordEnd, isResumedLocked,
            )
            if (!hasInvalidTouchCoord && committedPrefix.isEmpty()
                && Constants.isValidCoordinate(event.x) && Constants.isValidCoordinate(event.y)
                && touchEvents.size + 1 == engine.rawKeystrokes.length
            ) {
                touchEvents.add(RawTouchEvent(ch, event.x.toFloat(), event.y.toFloat()))
                snappedFlags.add(geoChar != ch.lowercaseChar())
                if (TouchDebugOverlay.isEnabled()) {
                    TouchDebugOverlay.onLetterTouch(ch, event.x.toFloat(), event.y.toFloat(), engine.rawKeystrokes, engine.composed, geometricChar = geoChar)
                }
            } else {
                clearTouchBuffer()
                hasInvalidTouchCoord = true
            }
            return Event.createConsumedEvent(event)
        }

        clearTouchBuffer()
        hasInvalidTouchCoord = true
        if (!engine.isEmpty) {
            committedPrefix.append(engine.commitText(vs?.autoRestore ?: true))
        }
        if (codePoint <= 0xFFFF) {
            if (VikeyAutoSwitchOracle.isEnabled) {
                VikeyAutoSwitchOracle.onCharacter(codePoint.toChar())
                autoEnglishMode = VikeyAutoSwitchOracle.isEnglishMode
            }
            engine.noteBoundaryCharacter(codePoint.toChar())
        }
        committedPrefix.appendCodePoint(codePoint)
        return Event.createConsumedEvent(event)
    }

    /**
     * Finalize the current composing word at a word boundary (space, punctuation, enter),
     * applying auto-restore and updating cross-word English context and reopen state.
     */
    fun commitBoundary(): String {
        val vs = VietTelexSettings.current
        syncSettings(vs)
        boundaryCommittedWord?.let { return it }
        pendingSeedWord?.let { w ->
            pendingSeedWord = null
            clearTouchBuffer()
            lastBoundarySnapshot = null
            boundaryCommittedWord = w
            return w
        }
        val validTouch = rawTouchEvents
        lastBoundarySnapshot = if (validTouch != null && !engine.isEmpty) {
            BoundarySpatialSnapshot(
                events = validTouch,
                rawString = engine.rawKeystrokes,
                wasEnglishRun = engine.previousWordEnglish,
                hadBackspace = hadBackspaceInWord,
                snappedFlags = BooleanArray(snappedFlags.size) { i -> snappedFlags[i] },
            )
        } else {
            null
        }
        clearTouchBuffer()
        val autoRestore = if (VikeyAutoSwitchOracle.isEnabled) false else (vs?.autoRestore ?: true)
        val tail = if (!engine.isEmpty) engine.commitText(autoRestore) else ""
        val result = if (committedPrefix.isEmpty()) tail else committedPrefix.toString() + tail
        committedPrefix.setLength(0)
        isResumedLocked = false
        boundaryCommittedWord = result
        if (result.isNotEmpty()) {
            if (recentCommittedWords.size >= 3) recentCommittedWords.removeFirst()
            recentCommittedWords.addLast(result)
        }
        return result
    }

    /**
     * Notify the engine of a boundary character committed after a word, and apply any
     * retroactive cross-word English correction when contextualEnglish + autoRestore are enabled.
     */
    fun noteBoundaryCharacter(ch: Char, connection: RichInputConnection? = null) {
        val vs = VietTelexSettings.current
        syncSettings(vs)
        if (VikeyAutoSwitchOracle.isEnabled) {
            val edit = VikeyAutoSwitchOracle.onBoundary(ch)
            autoEnglishMode = VikeyAutoSwitchOracle.isEnglishMode
            if (edit != null && ch != '\n' && connection != null && !connection.hasSelection()) {
                val applied = applyVikeyBoundaryEdit(edit, ch, connection)
                if (applied) {
                    val replacedWords = edit.text.removeSuffix(ch.toString()).split(' ')
                    lastAutoSwitchWord = if (replacedWords.size == 1 && edit.text.endsWith(ch)) replacedWords[0] else null
                    recentCommittedWords.clear()
                    if (ch == ' ') {
                        for (w in replacedWords) {
                            if (w.isNotEmpty()) {
                                if (recentCommittedWords.size >= 3) recentCommittedWords.removeFirst()
                                recentCommittedWords.addLast(w)
                            }
                        }
                    }
                    engine.forgetLastCommit()
                    return
                }
            }
            lastAutoSwitchWord = null
            if (ch != ' ') recentCommittedWords.clear()
            return
        }
        engine.noteBoundaryCharacter(ch)
        val retro = engine.pendingRetroCorrection
        if (retro != null && !retro.flipBack && (vs?.contextualEnglish ?: true) && (vs?.autoRestore ?: true)
            && ch != '\n' && connection != null && !connection.hasSelection()
        ) {
            val before = connection.getTextBeforeCursor(retro.expected.length + 4, 0)?.toString()
            if (before != null && before.endsWith(retro.expected)) {
                engine.takeRetroCorrection()
                connection.deleteTextBeforeCursor(retro.expected.length)
                connection.commitText(retro.insert, 1)
            }
        }
    }

    private fun applyVikeyBoundaryEdit(
        edit: VikeyAutoSwitchOracle.SwitchEdit,
        breakChar: Char,
        connection: RichInputConnection,
    ): Boolean {
        val body = if (edit.text.endsWith(breakChar)) edit.text.dropLast(1) else edit.text
        val wordCount = if (body.isEmpty()) 1 else body.count { it == ' ' } + 1
        if (recentCommittedWords.size >= wordCount) {
            val expectedWords = recentCommittedWords.toList().takeLast(wordCount).joinToString(" ")
            val expected = expectedWords + breakChar
            val before = connection.getTextBeforeCursor(expected.length + 4, 0)?.toString()
            if (before != null && before.endsWith(expected)) {
                connection.deleteTextBeforeCursor(expected.length)
                connection.commitText(edit.text, 1)
                return true
            }
        }
        val fallbackDelete = edit.deleteCount + 1
        val before = connection.getTextBeforeCursor(fallbackDelete + 2, 0)?.toString()
        if (before != null && before.length >= fallbackDelete && before.endsWith(breakChar)) {
            connection.deleteTextBeforeCursor(fallbackDelete)
            connection.commitText(edit.text, 1)
            return true
        }
        return false
    }

    /**
     * Reopen the word just committed by ViKey auto-switch when Backspace deletes the trailing
     * separator, so a second immediate Backspace triggers ViKey's 2-tap Undo.
     */
    internal fun reopenAutoSwitchWord(word: String) {
        engine.reset()
        committedPrefix.setLength(0)
        committedPrefix.append(word)
        pendingSeedWord = null
        boundaryCommittedWord = null
        lastBoundarySnapshot = null
        clearTouchBuffer()
        hasInvalidTouchCoord = true
        isResumedLocked = false
        cursorAtWordEnd = true
        reopenedFromAutoSwitch = true
    }

    /**
     * Resume composition on an already-typed [word] (e.g. when backspacing a boundary or touching a word).
     */
    fun resumeWord(word: String) {
        val vs = VietTelexSettings.current
        syncSettings(vs)
        committedPrefix.setLength(0)
        pendingSeedWord = null
        boundaryCommittedWord = null
        lastBoundarySnapshot = null
        clearTouchBuffer()
        isResumedLocked = false
        cursorAtWordEnd = true
        if (word.isEmpty()) return

        val reEdit = vs?.reEditWords ?: true
        if (!reEdit) {
            if (!engine.isEmpty) engine.commitText(false)
            engine.forgetLastCommit()
            committedPrefix.append(word)
            isResumedLocked = true
            return
        }

        if (engine.canReopenLastCommit) {
            val reopened = engine.reopenLastCommit()
            if (reopened == word) {
                return
            }
            engine.reset()
        }
        pendingSeedWord = word
    }

    /**
     * Test whether [word] at the cursor can be seeded and transformed by [ch] when not currently composing.
     */
    fun canSeedAndTransform(word: String, ch: Char): Boolean {
        val vs = VietTelexSettings.current
        if (!(vs?.reEditWords ?: true)) return false
        if (!ReEdit.isTransformKey(ch, false)) return false
        val trial = createTrialEngine(vs)
        if (!trial.seed(word)) return replayRawWord(trial, word, ch)
        val action = trial.feed(ch)
        return action is TelexAction.Replace && action.backspaces > 0 && trial.composed != word + ch
    }

    /**
     * Seed [word] into the engine so the immediately following [processEvent] transforms it.
     */
    fun seedForTransform(word: String): Boolean {
        syncSettings()
        committedPrefix.setLength(0)
        pendingSeedWord = null
        boundaryCommittedWord = null
        lastBoundarySnapshot = null
        clearTouchBuffer()
        isResumedLocked = false
        cursorAtWordEnd = true
        if (engine.seed(word)) return true
        // word left as raw keys by auto-restore ("vieet"): canSeedAndTransform already checked the next key
        if (!isRawAsciiWord(word)) return false
        engine.reset()
        for (c in word) engine.feed(c)
        return true
    }

    override val combiningStateFeedback: CharSequence
        get() {
            boundaryCommittedWord?.let { return it }
            pendingSeedWord?.let { return it }
            return if (committedPrefix.isEmpty()) engine.composed
            else committedPrefix.toString() + engine.composed
        }

    override fun reset() {
        // Only clear the in-progress word; keep cross-word English context and reopen snapshot
        // when reset() is called at the end of committing a word.
        if (!engine.isEmpty) {
            engine.commitText(false)
            engine.forgetLastCommit()
        }
        committedPrefix.setLength(0)
        pendingSeedWord = null
        boundaryCommittedWord = null
        lastBoundarySnapshot = null
        clearTouchBuffer()
        isResumedLocked = false
        cursorAtWordEnd = true
    }

    fun resetContext() {
        engine.reset()
        engine.resetContext()
        VikeyAutoSwitchOracle.resetContext(resetToVietnamese = true)
        autoEnglishMode = false
        recentCommittedWords.clear()
        lastAutoSwitchWord = null
        reopenedFromAutoSwitch = false
        committedPrefix.setLength(0)
        pendingSeedWord = null
        boundaryCommittedWord = null
        lastBoundarySnapshot = null
        clearTouchBuffer()
        isResumedLocked = false
        cursorAtWordEnd = true
    }

    companion object {
        /** Keys that may transform an already typed word: tone/horn keys and the doubling vowels / d. */
        private fun isReEditKey(ch: Char) = ReEdit.isTransformKey(ch, false) || ch.lowercaseChar() in "aeod"

        private fun isRawAsciiWord(word: String) =
            word.isNotEmpty() && word.length <= ReEdit.MAX_WORD && word.all { it in 'a'..'z' || it in 'A'..'Z' }

        /**
         * A word that auto-restore left as its raw keys ("vieet", since "viêt" is not a valid syllable)
         * cannot be [TelexEngine.seed]ed, because seeding needs an exact round trip. Replay its raw keys
         * plus [ch] instead, and accept only a valid Vietnamese result, i.e. one the boundary would not
         * restore again — so English words ("google" + s) stay literal. On failure [e] is reset.
         */
        private fun replayRawWord(e: TelexEngine, word: String, ch: Char): Boolean {
            if (!isRawAsciiWord(word)) return false
            e.reset()
            for (c in word) e.feed(c)
            e.feed(ch)
            val composed = e.composed
            if (composed != word + ch && e.peekCommitText(VietTelexSettings.current?.autoRestore ?: true) == composed) return true
            e.reset()
            return false
        }

        fun createTrialEngine(vs: VietTelexSettings.Values? = VietTelexSettings.current): TelexEngine =
            TelexEngine().apply {
                if (vs != null) {
                    freeMarking = vs.freeMarking
                    simpleTelex = vs.simpleTelex
                    liveSpellCheck = vs.liveSpellCheck
                    eagerEnglishRestore = vs.autoRestore
                    contextualEnglish = false
                }
            }

        @JvmStatic
        fun composeTrial(raw: String): String {
            val t = createTrialEngine()
            for (ch in raw) t.feed(ch)
            return t.composed
        }
    }
}
