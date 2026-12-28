// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.viettelex

import android.content.Context
import android.content.SharedPreferences
import com.viettelex.keyboard.AdaptiveKeyboardGeometry
import com.viettelex.keyboard.AdaptiveTouchProfile
import com.viettelex.keyboard.KeyboardGeometryProvider
import com.viettelex.keyboard.RawTouchEvent
import com.viettelex.keyboard.VNSuggest
import com.viettelex.telexcore.EnglishWordLookup
import com.viettelex.telexcore.SyllableValidator
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.utils.prefs
import java.lang.ref.WeakReference

/**
 * Manages per-posture [AdaptiveTouchProfile] instances and provides EMA-calibrated
 * [KeyboardGeometryProvider]s shared across Layer 1 ([DynamicTapzoneController]) and
 * Layer 2 ([SpatialCorrectionManager]).
 */
object AdaptiveTouchController {
    private const val PREF_KEY_PREFIX = "vn_ema_profile_"
    private const val FLUSH_INTERVAL_WORDS = 10

    @Volatile
    private var prefs: SharedPreferences? = null

    private val profilesByBucket = HashMap<String, AdaptiveTouchProfile>(4)
    private val dirtyWordsByBucket = HashMap<String, Int>(4)

    private var cachedKeyboardRef: WeakReference<Keyboard>? = null
    private var cachedBucket: String? = null
    private var cachedAdaptiveGeom: AdaptiveKeyboardGeometry? = null

    @JvmStatic
    fun install(context: Context) {
        prefs = context.applicationContext.prefs()
    }

    @JvmStatic
    fun isEnabled(): Boolean = VietTelexSettings.current?.adaptiveTouchOffset != false

    @Synchronized
    fun geometryFor(keyboard: Keyboard): KeyboardGeometryProvider {
        val base = HeliBoardKeyboardGeometry.from(keyboard)
        if (!isEnabled()) return base

        val bucket = bucketFor(keyboard)
        if (cachedKeyboardRef?.get() === keyboard && cachedBucket == bucket) {
            cachedAdaptiveGeom?.let { return it }
        }
        val profile = profileForBucket(bucket)
        return AdaptiveKeyboardGeometry(base, profile).also {
            cachedKeyboardRef = WeakReference(keyboard)
            cachedBucket = bucket
            cachedAdaptiveGeom = it
        }
    }

    @Synchronized
    fun activeProfileFor(keyboard: Keyboard?): AdaptiveTouchProfile? {
        if (!isEnabled() || keyboard == null) return null
        return profileForBucket(bucketFor(keyboard))
    }

    @JvmStatic
    fun onCleanBoundaryWord(
        keyboard: Keyboard?,
        events: List<RawTouchEvent>,
        rawWord: String,
        committedWord: String,
        hadBackspace: Boolean,
        snappedFlags: BooleanArray?,
        layer2Rescued: Boolean,
    ) {
        if (!isEnabled() || keyboard == null || hadBackspace || layer2Rescued || events.size < 2) return
        val lowerCommitted = committedWord.lowercase()
        val lowerRaw = rawWord.lowercase()
        val isCleanKnown = SyllableValidator.isValidSyllable(lowerCommitted, teencode = false) ||
            VNSuggest.contains(lowerCommitted) ||
            EnglishWordLookup.isKnownEnglishWord(lowerRaw)
        if (!isCleanKnown) return

        val base = HeliBoardKeyboardGeometry.from(keyboard)
        val bucket = bucketFor(keyboard)
        val profile = synchronized(this) { profileForBucket(bucket) }
        val accepted = profile.observeCleanWord(events, base, snappedFlags)
        if (accepted <= 0) return

        synchronized(this) {
            val dirty = (dirtyWordsByBucket[bucket] ?: 0) + 1
            if (dirty >= FLUSH_INTERVAL_WORDS) {
                dirtyWordsByBucket[bucket] = 0
                prefs?.edit()?.putString(PREF_KEY_PREFIX + bucket, profile.serialize())?.apply()
            } else {
                dirtyWordsByBucket[bucket] = dirty
            }
        }
        if (TouchDebugOverlay.isEnabled()) {
            TouchDebugOverlay.invalidateVoronoi()
        }
    }

    @Synchronized
    @JvmStatic
    fun onSettingsChanged() {
        cachedKeyboardRef = null
        cachedBucket = null
        cachedAdaptiveGeom = null
        TouchDebugOverlay.invalidateVoronoi()
    }

    private fun bucketFor(keyboard: Keyboard): String {
        val id = keyboard.mId
        val orient = if (id.width > (id.height * 2.1f)) "land" else "port"
        val split = if (id.isSplitLayout) "_split" else ""
        val oneHanded = if (id.oneHandedModeEnabled) "_1h" else ""
        return "$orient$split$oneHanded"
    }

    private fun profileForBucket(bucket: String): AdaptiveTouchProfile {
        profilesByBucket[bucket]?.let { return it }
        val p = AdaptiveTouchProfile()
        prefs?.getString(PREF_KEY_PREFIX + bucket, null)?.let { saved ->
            p.deserialize(saved)
        }
        profilesByBucket[bucket] = p
        return p
    }
}
