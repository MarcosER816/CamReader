package com.motionscout.settings

import android.content.Context
import androidx.core.content.edit
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.Taxonomy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Phase 9 (D-052): what the survey overlay draws. Everything on by default (the overlay is a debug view). */
@Serializable
data class OverlayLayers(
    /** Motion-mask tint (flow and small-object change). */
    val mask: Boolean = true,
    /** Residual-flow arrows (the motion left after the camera's own motion is taken out). */
    val flow: Boolean = true,
    /** Track boxes. */
    val boxes: Boolean = true,
    /** "#id class · region" labels (with ▲ approaching, ✓ captured). */
    val ids: Boolean = true,
    /** Each track's own velocity: a line to where it will be in 0.5 s. */
    val vectors: Boolean = true,
    /** The predicted path for the next second (dots every 0.2 s). */
    val predictions: Boolean = true,
    /** Distance ± σ in the label. */
    val distance: Boolean = true,
)

/**
 * Motion sensitivity: multiplies the noise multiples above which motion counts (MotionConfig.noiseK for the flow,
 * changeNoiseK for the small-object change stage). On the public clips Low marks 4–26 % fewer motion pixels and High
 * 3–20 % more (MotionPublicClipsTest); the number of boxes does not follow monotonically (a stricter threshold can split
 * an object into fragments), so the labels promise only the threshold (D-052).
 */
enum class Sensitivity(val factor: Double, val label: String) {
    LOW(1.3, "Low: only clear motion"),
    NORMAL(1.0, "Normal"),
    HIGH(0.8, "High: fainter motion too"),
}

/**
 * Phase 9 (D-052): the user's settings, stored as one JSON string ([SettingsStore]). Missing fields take these
 * defaults and unknown ones are ignored, so a settings string from an older or newer build still loads.
 */
@Serializable
data class AppSettings(
    val overlay: OverlayLayers = OverlayLayers(),
    /** Classes auto-capture leaves alone, per region, as "REGION:CLASS" ("SKY:BIRD"). Empty: everything is captured. */
    val disabled: Set<String> = emptySet(),
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    /**
     * Auto-capture leaves alone objects whose box's shorter side is under this many pixels of a 1280-pixel-wide
     * analysis frame (CaptureFilter.REFERENCE_WIDTH). 0: no limit.
     */
    val minObjectPx: Int = 0,
    /** Highest zoom auto-capture may ask for; null: the optical maximum (the tele lens). */
    val maxZoom: Double? = null,
    /** Save the full still next to the crop. */
    val saveFullStill: Boolean = true,
    /** "Allow re-capture after N minutes"; null: an object is captured once per session (Phase 7, D-050). */
    val recaptureAfterMin: Int? = null,
    /** Write the phone's position into the photos' EXIF. Off by default; needs the location permission. */
    val gpsInExif: Boolean = false,
    /**
     * D-054: shutter and ISO for each object's photo (a shutter short enough for its speed, the ISO raised to keep the
     * brightness; AE and AF metered on the object). Off: the camera's own exposure, metered on the object.
     */
    val objectExposure: Boolean = true,
) {
    /** May auto-capture take an object of class [cls] in [region]? An object without a class yet is not filtered here. */
    fun captureAllowed(cls: AppClass?, region: Region?): Boolean = cls == null || key(region ?: Region.UNSURE, cls) !in disabled

    fun classEnabled(region: Region, cls: AppClass): Boolean = key(region, cls) !in disabled

    fun withClass(region: Region, cls: AppClass, enabled: Boolean): AppSettings =
        copy(disabled = if (enabled) disabled - key(region, cls) else disabled + key(region, cls))

    companion object {
        fun key(region: Region, cls: AppClass) = "${region.name}:${cls.name}"

        /**
         * The classes the settings screen lists per region: the region's own list (§0.5) and "unknown" (a mover no
         * detection matched: auto-capture takes it, MASTER_PROMPT §0.5 / Phase 3; review D-053).
         */
        fun classesOf(region: Region): List<AppClass> =
            AppClass.entries.filter { it in Taxonomy.REGION_CLASSES.getValue(region) || it == AppClass.UNKNOWN }

        val ZOOM_CAPS: List<Double?> = listOf(null, 1.0, 1.5, 2.0)
        val MIN_SIZES: List<Int> = listOf(0, 8, 16, 32, 64)
        val RECAPTURE: List<Int?> = listOf(null, 1, 5, 15, 60)

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
        fun decode(text: String?): AppSettings =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: AppSettings()
        fun encode(s: AppSettings): String = json.encodeToString(serializer(), s)
    }
}

/** [this] with the noise multiples of the flow and change stages scaled by [s] (Phase 9 motion sensitivity). */
fun com.motionscout.motion.MotionConfig.withSensitivity(s: Sensitivity): com.motionscout.motion.MotionConfig =
    if (s.factor == 1.0) this else copy(noiseK = noiseK * s.factor, changeNoiseK = changeNoiseK * s.factor)

/** Where the settings live: SharedPreferences on the phone, memory in tests. */
interface SettingsStore {
    fun load(): AppSettings
    fun save(s: AppSettings)
}

class MemorySettingsStore(private var s: AppSettings = AppSettings()) : SettingsStore {
    var saves = 0; private set
    @Synchronized override fun load() = s
    @Synchronized override fun save(s: AppSettings) { this.s = s; saves++ }
}

/** The app's settings in SharedPreferences "settings" (written at once: the next screen reads them). [file]: another file (self-test). */
class PrefsSettingsStore(context: Context, file: String = FILE) : SettingsStore {
    private val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    override fun load() = AppSettings.decode(prefs.getString(KEY, null))
    override fun save(s: AppSettings) { prefs.edit(commit = true) { putString(KEY, AppSettings.encode(s)) } }
    fun hasSaved(): Boolean = prefs.contains(KEY)

    companion object {
        const val FILE = "settings"
        const val KEY = "app_settings_json"
    }
}
