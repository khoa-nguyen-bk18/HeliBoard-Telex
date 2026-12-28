// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import android.content.Context
import android.content.SharedPreferences
import helium314.keyboard.latin.utils.prefs

/**
 * Vietnamese Telex preferences, kept outside HeliBoard's Settings/SettingsValues/Defaults so the
 * upstream files stay untouched. [current] is null until [install] runs (e.g. in JVM unit tests);
 * callers treat null exactly like the former "no SettingsValues" case.
 */
object VietTelexSettings {
    const val PREF_FREE_MARKING = "vn_free_marking"
    const val PREF_SIMPLE_TELEX = "vn_simple_telex"
    const val PREF_VIKEY_AUTO_SWITCH = "vn_vikey_auto_switch"
    const val PREF_CONTEXTUAL_ENGLISH = "vn_contextual_english"
    const val PREF_AUTO_FIX_ADJACENT = "vn_auto_fix_adjacent"
    const val PREF_SPATIAL_AUTO_CORRECT = "vn_spatial_auto_correct"
    const val PREF_AUTO_RESTORE = "vn_auto_restore"
    const val PREF_LIVE_SPELL_CHECK = "vn_live_spell_check"
    const val PREF_RE_EDIT_WORDS = "vn_re_edit_words"
    const val PREF_DYNAMIC_TAPZONES = "vn_dynamic_tapzones"
    const val PREF_ADAPTIVE_TOUCH_OFFSET = "vn_adaptive_touch_offset"
    const val PREF_DEBUG_TOUCH_OVERLAY = "vn_debug_touch_overlay"

    /** Display order in the settings UI. */
    val ALL_KEYS = listOf(
        PREF_FREE_MARKING, PREF_SIMPLE_TELEX, PREF_VIKEY_AUTO_SWITCH, PREF_CONTEXTUAL_ENGLISH, PREF_AUTO_FIX_ADJACENT,
        PREF_SPATIAL_AUTO_CORRECT, PREF_AUTO_RESTORE, PREF_LIVE_SPELL_CHECK, PREF_RE_EDIT_WORDS,
        PREF_DYNAMIC_TAPZONES, PREF_ADAPTIVE_TOUCH_OFFSET, PREF_DEBUG_TOUCH_OVERLAY,
    )

    /** All options default to on. */
    const val DEFAULT = true
    /** Debug overlay defaults to off. */
    const val DEFAULT_DEBUG = false

    class Values(
        val freeMarking: Boolean = DEFAULT,
        val simpleTelex: Boolean = DEFAULT,
        val vikeyAutoSwitch: Boolean = DEFAULT,
        val contextualEnglish: Boolean = DEFAULT,
        val autoFixAdjacent: Boolean = DEFAULT,
        val spatialAutoCorrect: Boolean = DEFAULT,
        val autoRestore: Boolean = DEFAULT,
        val liveSpellCheck: Boolean = DEFAULT,
        val reEditWords: Boolean = DEFAULT,
        val dynamicTapzones: Boolean = DEFAULT,
        val adaptiveTouchOffset: Boolean = DEFAULT,
        val debugTouchOverlay: Boolean = DEFAULT_DEBUG,
    ) {
        constructor(prefs: SharedPreferences) : this(
            freeMarking = prefs.getBoolean(PREF_FREE_MARKING, DEFAULT),
            simpleTelex = prefs.getBoolean(PREF_SIMPLE_TELEX, DEFAULT),
            vikeyAutoSwitch = prefs.getBoolean(PREF_VIKEY_AUTO_SWITCH, DEFAULT),
            contextualEnglish = prefs.getBoolean(PREF_CONTEXTUAL_ENGLISH, DEFAULT),
            autoFixAdjacent = prefs.getBoolean(PREF_AUTO_FIX_ADJACENT, DEFAULT),
            spatialAutoCorrect = prefs.getBoolean(PREF_SPATIAL_AUTO_CORRECT, DEFAULT),
            autoRestore = prefs.getBoolean(PREF_AUTO_RESTORE, DEFAULT),
            liveSpellCheck = prefs.getBoolean(PREF_LIVE_SPELL_CHECK, DEFAULT),
            reEditWords = prefs.getBoolean(PREF_RE_EDIT_WORDS, DEFAULT),
            dynamicTapzones = prefs.getBoolean(PREF_DYNAMIC_TAPZONES, DEFAULT),
            adaptiveTouchOffset = prefs.getBoolean(PREF_ADAPTIVE_TOUCH_OFFSET, DEFAULT),
            debugTouchOverlay = prefs.getBoolean(PREF_DEBUG_TOUCH_OVERLAY, DEFAULT_DEBUG),
        )
    }

    @Volatile
    @JvmStatic
    var current: Values? = null
        internal set // tests reset it

    // SharedPreferences keeps listeners in a weak map, so hold a strong reference here.
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @JvmStatic
    fun install(context: Context) {
        val prefs = context.prefs()
        current = Values(prefs)
        if (listener == null) {
            val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                if (key == null || key in ALL_KEYS) {
                    current = Values(sp)
                    TouchDebugOverlay.onSettingChanged(current?.debugTouchOverlay == true)
                    DynamicTapzoneController.onSettingsChanged()
                    AdaptiveTouchController.onSettingsChanged()
                    VikeyAutoSwitchOracle.syncSettings(current)
                }
            }
            listener = l
            prefs.registerOnSharedPreferenceChangeListener(l)
        }
    }
}
