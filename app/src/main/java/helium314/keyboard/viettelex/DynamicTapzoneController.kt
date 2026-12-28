// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import com.viettelex.keyboard.DynamicHitboxResolver
import com.viettelex.keyboard.TelexNextKeyModel
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardMode
import java.lang.ref.WeakReference

/**
 * Bridges [DynamicHitboxResolver] / [TelexNextKeyModel] with HeliBoard's [KeyDetector]
 * and [VietTelexCombiner], adding Backspace-Undo Dampening and O(1) per-keyboard key lookup.
 */
object DynamicTapzoneController {
    private const val BACKSPACE_DAMPEN_WINDOW_MS = 1500L

    private val model = TelexNextKeyModel()
    private val resolver = DynamicHitboxResolver(model)

    @Volatile
    private var currentPriors: FloatArray? = null

    @Volatile
    private var currentPrefixLen: Int = 0

    @Volatile
    private var activeForComposing: Boolean = true

    @Volatile
    private var dampenNextTap: Boolean = false

    @Volatile
    var isSamplingForOverlay: Boolean = false

    @Volatile
    private var lastResolvedSnappedChar: Char = '\u0000'

    @Volatile
    private var lastResolvedGeometricChar: Char = '\u0000'

    @Volatile
    private var lastSnapTimeMs: Long = 0L

    @Volatile
    private var lastSnapChar: Char = '\u0000'

    private var cachedKeyboardRef: WeakReference<Keyboard>? = null
    private var lowerKeys = arrayOfNulls<Key>(26)
    private var upperKeys = arrayOfNulls<Key>(26)

    @JvmStatic
    fun resolveHitKey(
        keyboard: Keyboard?,
        touchX: Int,
        touchY: Int,
        primaryKey: Key?,
    ): Key? {
        if (keyboard == null || primaryKey == null) return primaryKey
        val dynamicOn = VietTelexSettings.current?.dynamicTapzones != false
        val adaptiveOn = AdaptiveTouchController.isEnabled()
        if (!dynamicOn && !adaptiveOn) return primaryKey
        if (!activeForComposing || dampenNextTap) return primaryKey
        if (!isEligibleKeyboard(keyboard)) return primaryKey

        val code = primaryKey.code
        val isUpper = code in 'A'.code..'Z'.code
        val primaryLower = when {
            code in 'a'.code..'z'.code -> code.toChar()
            isUpper -> (code + 32).toChar()
            else -> return primaryKey
        }

        val geometry = AdaptiveTouchController.geometryFor(keyboard)
        val geoKey = geometry.getKey(primaryLower) ?: return primaryKey
        val priors = if (dynamicOn) {
            currentPriors ?: model.computeNextKeyPriors("", "", freeMarking = resolver.freeMarking, simpleTelex = resolver.simpleTelex, previousWordEnglish = false)
                .also { currentPriors = it }
        } else {
            null
        }

        val resolved = resolver.resolveWithPriors(
            touchX = touchX.toFloat(),
            touchY = touchY.toFloat(),
            geometricKey = geoKey,
            geometry = geometry,
            priors = priors,
            prefixLen = currentPrefixLen,
        )

        if (!isSamplingForOverlay) {
            lastResolvedGeometricChar = primaryLower
            lastResolvedSnappedChar = resolved.char
        }

        if (resolved.char == primaryLower) return primaryKey
        return lookupLetterKey(keyboard, resolved.char, isUpper) ?: primaryKey
    }

    @JvmStatic
    fun onLetterCommitted(
        pressedChar: Char,
        composed: String,
        raw: String,
        previousWordEnglish: Boolean,
        cursorAtWordEnd: Boolean,
        isResumedLocked: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Char {
        val normPressed = pressedChar.lowercaseChar()
        val geoChar = if (lastResolvedSnappedChar == normPressed && lastResolvedGeometricChar in 'a'..'z') {
            lastResolvedGeometricChar
        } else {
            normPressed
        }
        lastResolvedSnappedChar = '\u0000'
        lastResolvedGeometricChar = '\u0000'

        if (geoChar != normPressed) {
            lastSnapChar = normPressed
            lastSnapTimeMs = nowMs
        } else {
            lastSnapChar = '\u0000'
            lastSnapTimeMs = 0L
        }
        dampenNextTap = false
        updateState(composed, raw, previousWordEnglish, cursorAtWordEnd, isResumedLocked)
        return geoChar
    }

    @JvmStatic
    fun onBackspace(
        composed: String,
        raw: String,
        previousWordEnglish: Boolean,
        cursorAtWordEnd: Boolean,
        isResumedLocked: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (lastSnapChar != '\u0000' && (nowMs - lastSnapTimeMs) <= BACKSPACE_DAMPEN_WINDOW_MS) {
            dampenNextTap = true
            lastSnapChar = '\u0000'
            lastSnapTimeMs = 0L
        }
        updateState(composed, raw, previousWordEnglish, cursorAtWordEnd, isResumedLocked)
    }

    @JvmStatic
    fun onBoundaryOrReset(previousWordEnglish: Boolean) {
        lastResolvedSnappedChar = '\u0000'
        lastResolvedGeometricChar = '\u0000'
        lastSnapChar = '\u0000'
        lastSnapTimeMs = 0L
        dampenNextTap = false
        updateState("", "", previousWordEnglish, cursorAtWordEnd = true, isResumedLocked = false)
    }

    @JvmStatic
    fun onSettingsChanged() {
        syncSettings()
        if (VietTelexSettings.current?.dynamicTapzones == false) {
            currentPriors = null
            dampenNextTap = false
        }
        TouchDebugOverlay.invalidateVoronoi()
    }

    private fun updateState(
        composed: String,
        raw: String,
        previousWordEnglish: Boolean,
        cursorAtWordEnd: Boolean,
        isResumedLocked: Boolean,
    ) {
        syncSettings()
        activeForComposing = cursorAtWordEnd && !isResumedLocked
        currentPrefixLen = composed.length
        currentPriors = if (activeForComposing && VietTelexSettings.current?.dynamicTapzones != false) {
            resolver.computePriors(composed, raw, previousWordEnglish)
        } else {
            null
        }
        if (TouchDebugOverlay.isEnabled()) {
            TouchDebugOverlay.invalidateVoronoi()
        }
    }

    private fun syncSettings() {
        val vs = VietTelexSettings.current
        resolver.freeMarking = vs?.freeMarking ?: true
        resolver.simpleTelex = vs?.simpleTelex ?: true
    }

    private fun isEligibleKeyboard(keyboard: Keyboard): Boolean {
        val id = keyboard.mId
        return id.element.isAlphabet &&
            id.locale.language == "vi" &&
            !id.isPasswordInput &&
            (id.mode == KeyboardMode.TEXT || id.mode == KeyboardMode.IM)
    }

    @Synchronized
    private fun lookupLetterKey(keyboard: Keyboard, lowerChar: Char, preferUpper: Boolean): Key? {
        if (cachedKeyboardRef?.get() !== keyboard) {
            val l = arrayOfNulls<Key>(26)
            val u = arrayOfNulls<Key>(26)
            for (k in keyboard.sortedKeys) {
                val c = k.code
                if (c in 'a'.code..'z'.code && l[c - 'a'.code] == null) {
                    l[c - 'a'.code] = k
                } else if (c in 'A'.code..'Z'.code && u[c - 'A'.code] == null) {
                    u[c - 'A'.code] = k
                }
            }
            lowerKeys = l
            upperKeys = u
            cachedKeyboardRef = WeakReference(keyboard)
        }
        val idx = lowerChar - 'a'
        if (idx !in 0..25) return null
        return if (preferUpper) (upperKeys[idx] ?: lowerKeys[idx]) else lowerKeys[idx]
    }
}
