package com.motionscout.capture

import kotlinx.serialization.Serializable
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.sqrt

/** Phase 6 task 6 (D-049): where and under which names a capture is saved. */
object CaptureNames {
    /** MediaStore RELATIVE_PATH of the photos (Pictures/MotionScout). */
    const val PHOTO_DIR = "Pictures/MotionScout"
    /**
     * The sidecars (JSON) go to Download/MotionScout/captures: MediaStore files must sit "under a top-level directory
     * that is relevant to the media type" (MediaColumns.RELATIVE_PATH), and Pictures/ is for images (RESEARCH "Phase 6").
     */
    const val SIDECAR_DIR = "Download/MotionScout/captures"
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)

    /** YYYYMMDD_HHmmss_SSS_<class>_<trackId> (MASTER_PROMPT Phase 6 task 6). */
    fun base(time: ZonedDateTime, cls: String?, trackId: Int): String = "${time.format(STAMP)}_${safeClass(cls)}_$trackId"
    fun crop(base: String) = "$base.jpg"
    fun full(base: String) = "${base}_full.jpg"
    fun sidecar(base: String) = "$base.json"

    /** Lower-case letters and digits, other runs as one '-'; "unknown" when nothing is left. */
    fun safeClass(cls: String?): String =
        cls.orEmpty().lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "unknown" }

    /** 35 mm-equivalent focal length of an image [width] × [height] px whose focal length is [fPx] px (diagonal rule: 43.27 mm). */
    fun focal35mm(fPx: Double, width: Int, height: Int): Int = Math.round(fPx * FULL_FRAME_DIAGONAL_MM / sqrt(width.toDouble() * width + height.toDouble() * height)).toInt()

    /** √(36² + 24²) mm. */
    const val FULL_FRAME_DIAGONAL_MM = 43.266615305567875
}

/**
 * The JSON sidecar of one capture (MASTER_PROMPT Phase 6 task 6): class + confidence, region, distance ± σ, 3D
 * velocity, approaching / receding, zoom used, physical camera, box in the full image. Boxes are in the photos as a
 * viewer shows them (upright, EXIF orientation applied), px.
 */
@Serializable
data class CaptureSidecar(
    val schema: String = SCHEMA,
    val appVersion: String,
    val appGitSha: String,
    val createdAtLocal: String,
    val cropFile: String?,
    val fullFile: String?,
    val trackId: Int,
    /**
     * App class (Phase 3 taxonomy; "unknown" for a mover no detection matched) and the evidence behind it (detector
     * scores summed and decayed by ClassFusion, not a probability).
     */
    val cls: String?,
    val classEvidence: Double?,
    val detectorLabel: String?,
    /** The confidence: the score (0–1) the detector gave [detectorLabel] in the last detection matched to it (review D-053). */
    val detectorScore: Double? = null,
    /** Scene region of the object (Phase 3): GROUND, SKY, WATER or UNSURE. */
    val region: String?,
    /** Straight-line distance from the phone (m) ± σ, and depth along the optical axis; null when no estimate yet. */
    val distanceM: Double?,
    val distanceSigmaM: Double?,
    val depthM: Double?,
    val distanceShown: Boolean,
    /** Metric velocity (m/s, camera frame: x right, y down, z forward in the analysis frame's sensor orientation). */
    val velocityMS: List<Double>?,
    /** Phase 4's flag from the image scale (APPROACHING, RECEDING, LATERAL) and the distance filter's Ż/Z (1/s). */
    val radial: String,
    val radialRatePerS: Double?,
    val ttcS: Double?,
    /** Zoom the solver chose, the zoom of the frames at capture, and the camera that took them. */
    val zoomPlanned: Double?,
    val zoomUsed: Double?,
    val zoomLimit: String?,
    val physicalCameraId: String?,
    val focalLengthMm: Double?,
    /** Full still (upright px) and the object's box and the crop in it. */
    val fullWidth: Int,
    val fullHeight: Int,
    val boxInFull: List<Double>,
    val cropInFull: List<Int>?,
    val cropUpscale: Double?,
    /** The box reached past the still's edge (or did not fit with its margin): the crop is cut. */
    val clipped: Boolean,
    /** Time from the analysed frame the box was predicted from to the still (ms) and the box centre's σ there (still px). */
    val predictedMs: Double,
    val predictSigmaPx: Double?,
    /** The still's timestamp was not on the analysis frames' clock (> 2 s apart): the newest frame's box was used. */
    val stillClockMismatch: Boolean = false,
    /** Time spent in each state of this capture (ms). */
    val stateMs: Map<String, Double>,
    /**
     * D-054: the settings planned for this object (shutter for its speed, ISO; AUTO: left to AE metered on it), the
     * exposure of the analysed frame just before the still, and what the camera wrote into the still's own EXIF
     * (the values the photo was really taken with, when the camera records them).
     */
    val exposurePlan: ExposurePlan? = null,
    val frameExposureMs: Double? = null,
    val frameIso: Int? = null,
    val stillExposureMs: Double? = null,
    val stillIso: Int? = null,
    val stillFNumber: Double? = null,
    /** D-060: which still of the burst this is (0: the first), how sharp the object was in each; cut from a still taken for another object; what else is in it (a rider's "bicycle"). */
    val shot: Int = 0,
    val sharpness: List<Double> = emptyList(),
    val sharedStill: Boolean = false,
    val togetherWith: String? = null,
    /** The object was too far off-centre to zoom: the still is at the survey zoom and the aim arrow was shown. */
    val aimed: Boolean,
) {
    companion object { const val SCHEMA = "motionscout.capture/1" }
}
