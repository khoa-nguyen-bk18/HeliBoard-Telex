// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import androidx.annotation.VisibleForTesting
import com.viettelex.keyboard.CorrectionResult
import com.viettelex.keyboard.KeyGeometry
import com.viettelex.keyboard.KeyboardGeometryProvider
import com.viettelex.keyboard.MapKeyboardGeometry
import com.viettelex.keyboard.PreTelexSpatialCorrector
import com.viettelex.keyboard.RawTouchEvent
import com.viettelex.keyboard.SpatialDictionaryProvider
import com.viettelex.keyboard.TelexDecoder
import com.viettelex.keyboard.VNSuggest
import com.viettelex.telexcore.EnglishWordLookup
import com.viettelex.telexcore.SyllableValidator
import com.viettelex.telexcore.TelexEngine
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.DictionaryFacilitator
import java.lang.ref.WeakReference
import kotlin.math.ln

/**
 * Extracts and caches [KeyGeometry] for `'a'..'z'` from a HeliBoard [Keyboard].
 */
object HeliBoardKeyboardGeometry {
    private var cachedKeyboard: WeakReference<Keyboard>? = null
    private var cachedGeometry: MapKeyboardGeometry? = null

    @Synchronized
    fun from(keyboard: Keyboard): MapKeyboardGeometry {
        if (cachedKeyboard?.get() === keyboard) {
            cachedGeometry?.let { return it }
        }
        val fallbackW = keyboard.mMostCommonKeyWidth.toFloat().coerceAtLeast(1f)
        val fallbackH = keyboard.mMostCommonKeyHeight.toFloat().coerceAtLeast(1f)
        val keys = ArrayList<KeyGeometry>(26)
        for (key in keyboard.sortedKeys) {
            val code = key.code
            if (code in 'a'.code..'z'.code || code in 'A'.code..'Z'.code) {
                val w = if (key.width > 0) key.width.toFloat() else fallbackW
                val h = if (key.height > 0) key.height.toFloat() else fallbackH
                keys.add(
                    KeyGeometry(
                        char = code.toChar().lowercaseChar(),
                        centerX = key.x + key.width / 2f,
                        centerY = key.y + key.height / 2f,
                        width = w,
                        height = h,
                    )
                )
            }
        }
        val geom = MapKeyboardGeometry(keys)
        cachedKeyboard = WeakReference(keyboard)
        cachedGeometry = geom
        return geom
    }
}

private class HeliBoardDictionaryProvider(
    private val facilitator: DictionaryFacilitator?,
) : SpatialDictionaryProvider {
    override fun isValidVietnameseSyllable(word: String): Boolean =
        SyllableValidator.isValidSyllable(word, teencode = true) || VNSuggest.contains(word)

    override fun isKnownVietnameseLexiconWord(word: String): Boolean =
        VNSuggest.frequency(word) != null

    override fun isEnglishOrUserWord(rawInput: String): Boolean =
        EnglishWordLookup.isKnownEnglishWord(rawInput) ||
            (facilitator?.isValidSpellingWord(rawInput) == true)

    override fun getVietnameseLogProb(syllable: String, prevWord: String?): Float {
        val f = VNSuggest.frequency(syllable) ?: return -8f
        return ln((f + 1.0) / 256.0).toFloat()
    }
}

private class HeliBoardTelexDecoder : TelexDecoder {
    private val engine = TelexEngine()

    override fun decode(rawInput: String): String {
        val vs = VietTelexSettings.current
        engine.freeMarking = vs?.freeMarking ?: true
        engine.simpleTelex = vs?.simpleTelex ?: true
        engine.liveSpellCheck = vs?.liveSpellCheck ?: true
        engine.eagerEnglishRestore = vs?.autoRestore ?: true
        engine.contextualEnglish = false
        engine.reset()
        for (ch in rawInput) engine.feed(ch)
        return engine.composed
    }
}

/**
 * Coordinates Pre-Telex spatial correction across the IME main thread (boundary auto-commit)
 * and the Suggest background thread (live suggestion strip), keeping separate decoders/scratch
 * buffers so neither thread blocks or races with the other.
 */
object SpatialCorrectionManager {
    @Volatile
    @JvmStatic
    @VisibleForTesting
    var testGeometryOverride: KeyboardGeometryProvider? = null

    private val boundaryLock = Any()
    private val boundaryDecoder = HeliBoardTelexDecoder()

    private val suggestLock = Any()
    private val suggestDecoder = HeliBoardTelexDecoder()

    private fun resolveGeometry(keyboard: Keyboard?): KeyboardGeometryProvider? =
        testGeometryOverride ?: keyboard?.let { HeliBoardKeyboardGeometry.from(it) }

    fun correctAtBoundary(
        events: List<RawTouchEvent>,
        currentDecoded: String,
        prevWord: String?,
        keyboard: Keyboard?,
        facilitator: DictionaryFacilitator?,
    ): CorrectionResult? {
        val geometry = resolveGeometry(keyboard) ?: return null
        synchronized(boundaryLock) {
            val corrector = PreTelexSpatialCorrector(
                geometry = geometry,
                telex = boundaryDecoder,
                dict = HeliBoardDictionaryProvider(facilitator),
            )
            return corrector.correct(events, currentDecoded, prevWord)
        }
    }

    fun suggestWhileTyping(
        events: List<RawTouchEvent>,
        currentDecoded: String,
        keyboard: Keyboard?,
        facilitator: DictionaryFacilitator?,
    ): CorrectionResult? {
        val geometry = resolveGeometry(keyboard) ?: return null
        synchronized(suggestLock) {
            val corrector = PreTelexSpatialCorrector(
                geometry = geometry,
                telex = suggestDecoder,
                dict = HeliBoardDictionaryProvider(facilitator),
            )
            return corrector.correct(events, currentDecoded, prevWord = null)
        }
    }
}
