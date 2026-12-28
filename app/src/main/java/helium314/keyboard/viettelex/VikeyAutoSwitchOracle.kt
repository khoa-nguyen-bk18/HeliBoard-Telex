// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import android.os.SystemClock

/**
 * JNI declarations for [libvikey_autoswitch.so] (see `app/src/main/jni/vikey_autoswitch_jni.cpp`).
 */
internal object VikeyAutoSwitchNative {
    val loaded: Boolean = runCatching {
        System.loadLibrary("vikey_autoswitch")
        true
    }.getOrDefault(false)

    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun language(h: Long): Int
    @JvmStatic external fun setLanguage(h: Long, lang: Int)
    @JvmStatic external fun configure(
        h: Long,
        autoSwitch: Boolean,
        pauseSec: Double,
        telexStyle: Int,
        modernOrthography: Boolean,
    )
    @JvmStatic external fun typeChar(h: Long, c: Char, nowSec: Double): String
    @JvmStatic external fun backspace(h: Long, nowSec: Double): String
    @JvmStatic external fun manualSwitch(h: Long, nowSec: Double)
    @JvmStatic external fun resetContext(h: Long)
}

/**
 * Shadow oracle backed by ViKey's C++17 auto-switch engine (`Engine/Driver.cpp`).
 *
 * Keeps HeliBoard-Telex's existing [VietTelexCombiner], [WordComposer], and suggestion pipeline
 * intact while delegating VI<->EN auto-switching, look-back (1-2 words), doubled-key fixes,
 * 2-tap Backspace undo, and manual-switch pause to ViKey's native engine.
 *
 * Safe on JVM unit tests: when the native library is unavailable, all methods are no-ops.
 */
object VikeyAutoSwitchOracle {
    data class SwitchEdit(
        val deleteCount: Int,
        val text: String,
        val languageChanged: Boolean,
    )

    private var handle: Long = 0L
    private var lastSimpleTelex: Boolean? = null
    private var lastEnabled: Boolean? = null

    val isAvailable: Boolean
        get() = VikeyAutoSwitchNative.loaded

    val isEnabled: Boolean
        get() = isAvailable && (VietTelexSettings.current?.vikeyAutoSwitch ?: false)

    val isEnglishMode: Boolean
        get() {
            val h = ensureHandle()
            if (h == 0L) return false
            return VikeyAutoSwitchNative.language(h) == 0
        }

    private fun nowSeconds(): Double = runCatching {
        SystemClock.uptimeMillis() / 1000.0
    }.getOrElse {
        System.nanoTime() / 1_000_000_000.0
    }

    private fun ensureHandle(): Long {
        if (!VikeyAutoSwitchNative.loaded) return 0L
        if (handle == 0L) {
            handle = VikeyAutoSwitchNative.create()
        }
        return handle
    }

    private fun unpack(packed: String): SwitchEdit {
        if (packed.length < 2) return SwitchEdit(0, "", false)
        return SwitchEdit(
            deleteCount = packed[0].code,
            text = packed.substring(2),
            languageChanged = (packed[1].code and 1) != 0,
        )
    }

    fun syncSettings(vs: VietTelexSettings.Values? = VietTelexSettings.current) {
        val h = ensureHandle()
        if (h == 0L || vs == null) return
        val enabled = vs.vikeyAutoSwitch
        val simpleTelex = vs.simpleTelex
        if (lastEnabled == enabled && lastSimpleTelex == simpleTelex) return
        lastEnabled = enabled
        lastSimpleTelex = simpleTelex
        // telexStyle: 0 = Telex, 1 = Simple Telex 1, 2 = Simple Telex 2
        val telexStyle = if (simpleTelex) 1 else 0
        VikeyAutoSwitchNative.configure(
            h = h,
            autoSwitch = enabled,
            pauseSec = 5.0,
            telexStyle = telexStyle,
            modernOrthography = true,
        )
        if (!enabled) {
            VikeyAutoSwitchNative.setLanguage(h, 1)
            VikeyAutoSwitchNative.resetContext(h)
        }
    }

    /**
     * Feed a letter or digit keystroke. Returns a [SwitchEdit] only when ViKey triggers an
     * immediate mid-word switch (e.g. doubled tone key VI -> EN like "tomorr" or "boss").
     */
    fun onCharacter(ch: Char): SwitchEdit? {
        if (!isEnabled) return null
        val h = ensureHandle()
        if (h == 0L) return null
        syncSettings()
        val edit = unpack(VikeyAutoSwitchNative.typeChar(h, ch, nowSeconds()))
        return if (edit.languageChanged) edit else null
    }

    /**
     * Feed a word boundary character (space, punctuation, enter, etc.).
     * Returns a [SwitchEdit] when ViKey wants to replace the committed word(s) (auto-switch
     * VI<->EN with optional look-back, or end-of-word doubled-key fix like "mixx" -> "mix").
     */
    fun onBoundary(ch: Char): SwitchEdit? {
        if (!isEnabled) return null
        val h = ensureHandle()
        if (h == 0L) return null
        syncSettings()
        val edit = unpack(VikeyAutoSwitchNative.typeChar(h, ch, nowSeconds()))
        return if (edit.languageChanged || edit.deleteCount > 0) edit else null
    }

    /**
     * Feed a Backspace keystroke. Returns a [SwitchEdit] only when ViKey's 2-tap Undo fires
     * (restoring the pre-switch text and previous language).
     */
    fun onBackspace(): SwitchEdit? {
        if (!isEnabled) return null
        val h = ensureHandle()
        if (h == 0L) return null
        syncSettings()
        val edit = unpack(VikeyAutoSwitchNative.backspace(h, nowSeconds()))
        return if (edit.text.isNotEmpty() || edit.languageChanged) edit else null
    }

    /** Notify that the user manually toggled language (pauses auto-switch for 5s). */
    fun onManualSwitch() {
        val h = ensureHandle()
        if (h == 0L) return
        VikeyAutoSwitchNative.manualSwitch(h, nowSeconds())
    }

    /** Reset word & look-back context (field change, cursor jump, suggestion picked). */
    fun resetContext(resetToVietnamese: Boolean = false) {
        val h = ensureHandle()
        if (h == 0L) return
        if (resetToVietnamese) {
            VikeyAutoSwitchNative.setLanguage(h, 1)
        } else {
            VikeyAutoSwitchNative.resetContext(h)
        }
    }
}
