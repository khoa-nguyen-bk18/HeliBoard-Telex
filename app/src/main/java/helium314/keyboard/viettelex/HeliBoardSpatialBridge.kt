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

private class HeliBoardDictionaryProvider : SpatialDictionaryProvider {
    @JvmField
    var facilitator: DictionaryFacilitator? = null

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
    private val engine = TelexEngine().apply {
        contextualEnglish = false
    }
    private var lastSettings: VietTelexSettings.Values? = null
    private var settingsSyncedOnce = false

    override fun decode(rawInput: String): String {
        val vs = VietTelexSettings.current
        if (!settingsSyncedOnce || vs !== lastSettings) {
            engine.freeMarking = vs?.freeMarking ?: true
            engine.simpleTelex = vs?.simpleTelex ?: true
            engine.liveSpellCheck = vs?.liveSpellCheck ?: true
            engine.eagerEnglishRestore = vs?.autoRestore ?: true
            lastSettings = vs
            settingsSyncedOnce = true
        }
        engine.reset()
        for (ch in rawInput) engine.feed(ch)
        return engine.composed
    }
}

/**
 * Coordinates Pre-Telex spatial correction across the IME main thread (boundary auto-commit)
 * and the Suggest background thread (live suggestion strip), keeping separate decoders/scratch
 * buffers and caching corrector instances per layout geometry to avoid per-word allocations.
 */
object SpatialCorrectionManager {
    @Volatile
    @JvmStatic
    @VisibleForTesting
    var testGeometryOverride: KeyboardGeometryProvider? = null

    private class Lane {
        val lock = Any()
        val decoder = HeliBoardTelexDecoder()
        val dict = HeliBoardDictionaryProvider()
        var cachedGeometry: KeyboardGeometryProvider? = null
        var cachedCorrector: PreTelexSpatialCorrector? = null

        inline fun run(
            geometry: KeyboardGeometryProvider,
            facilitator: DictionaryFacilitator?,
            events: List<RawTouchEvent>,
            currentDecoded: String,
            prevWord: String?,
        ): CorrectionResult? = synchronized(lock) {
            val corrector = if (cachedGeometry === geometry && cachedCorrector != null) {
                cachedCorrector!!
            } else {
                PreTelexSpatialCorrector(geometry, decoder, dict).also {
                    cachedGeometry = geometry
                    cachedCorrector = it
                }
            }
            dict.facilitator = facilitator
            try {
                corrector.correct(events, currentDecoded, prevWord)
            } finally {
                dict.facilitator = null
            }
        }
    }

    private val boundaryLane = Lane()
    private val suggestLane = Lane()

    private fun resolveGeometry(keyboard: Keyboard?): KeyboardGeometryProvider? =
        testGeometryOverride ?: keyboard?.let { AdaptiveTouchController.geometryFor(it) }

    fun correctAtBoundary(
        events: List<RawTouchEvent>,
        currentDecoded: String,
        prevWord: String?,
        keyboard: Keyboard?,
        facilitator: DictionaryFacilitator?,
    ): CorrectionResult? {
        val geometry = resolveGeometry(keyboard) ?: return null
        return boundaryLane.run(geometry, facilitator, events, currentDecoded, prevWord)
    }

    fun suggestWhileTyping(
        events: List<RawTouchEvent>,
        currentDecoded: String,
        keyboard: Keyboard?,
        facilitator: DictionaryFacilitator?,
    ): CorrectionResult? {
        val geometry = resolveGeometry(keyboard) ?: return null
        return suggestLane.run(geometry, facilitator, events, currentDecoded, prevWord = null)
    }
}
