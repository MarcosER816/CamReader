package com.motionscout.motion

import kotlinx.serialization.Serializable
import org.opencv.video.DISOpticalFlow

/** All Phase 2 tuning in one place. Pixel values are at the work resolution ([workWidth], 320 px). */
data class MotionConfig(
    val workWidth: Int = 320,
    // Ego-motion (background model)
    val maxCorners: Int = 400,
    val gfttQuality: Double = 0.01,
    val gfttMinDistance: Double = 6.0,
    val gridCols: Int = 8,
    val gridRows: Int = 6,
    val cornersPerCell: Int = 8,
    val lkWindow: Int = 21,
    val lkLevels: Int = 3,
    val forwardBackwardMaxPx: Double = 1.0,
    val ransacThresholdPx: Double = 1.0,
    val minInliers: Int = 20,
    val minInlierRatio: Double = 0.4,
    // Dense residual flow
    val disPreset: Int = DISOpticalFlow.PRESET_ULTRAFAST,
    /** DIS finest pyramid level (0 = full work resolution). The FAST preset's default (2) is 1/4 resolution and smears small objects. */
    val disFinestScale: Int = 1,
    // Motion mask
    /** Use only the edge-normal residual on straight edges (aperture problem), see MotionSegmenter. */
    val apertureAware: Boolean = true,
    val tensorWindowPx: Int = 5,
    /** Structure-tensor eigenvalue added to both (Sobel units²): below ~2 grey levels/px a region counts as flat. */
    val tensorFlatLevel: Float = 256f,
    val borderMarginPx: Int = 4,
    val noiseK: Double = 5.0,
    val minThresholdPx: Double = 0.6,
    val temporalFrames: Int = 2,
    val temporalDilatePx: Int = 7,
    val openPx: Int = 3,
    val closePx: Int = 5,
    val minBlobArea: Int = 40,
    val maxBlobAreaFraction: Double = 0.4,
    /** A blob is reported only once it has been matched in this many consecutive frames (object-level temporal consistency). */
    val minTrackAge: Int = 3,
    /** Also require a camera-compensated intensity change (sharp edges; dense flow smears past object borders). */
    val photometricGate: Boolean = true,
    val diffNoiseK: Double = 5.0,
    val minDiffLevels: Double = 10.0,
    val diffDilatePx: Int = 3,
    /** Added to camera mid-exposure times before integrating the gyro (rolling-shutter readout; measured, D-033). */
    val gyroTimeOffsetNs: Long = 8_000_000L,
    // Pipeline
    val maxFrameGapNs: Long = 200_000_000L,
    val arrowStepPx: Int = 16,
)

/** How the background (camera) motion of a frame pair was obtained. */
enum class EgoMethod {
    /** RANSAC homography from tracked features. */
    HOMOGRAPHY,

    /** Rotation-only homography from the integrated gyro (few features, e.g. sky or water). */
    GYRO,

    /** No usable estimate: no blobs are reported for this frame. */
    NONE,
}

@Serializable
data class EgoMotion(
    val method: EgoMethod,
    val tracked: Int,
    val inliers: Int,
    val inlierRatio: Double,
    /** Row-major 3×3 homography mapping previous-frame pixels to current-frame pixels (work resolution). */
    val h: List<Double>,
)

/** A moving region in the current frame, in work-resolution pixels (sensor orientation, like the analysis frame). */
@Serializable
data class Blob(
    val id: Int,
    val x: Int, val y: Int, val w: Int, val h: Int,
    val cx: Double, val cy: Double,
    val area: Int,
    /** Mean residual (object-own) motion, px per frame, forward in time. */
    val flowDx: Double, val flowDy: Double,
    /** Relative area change per frame (+ growing ⇒ approaching, − shrinking ⇒ receding), fitted over up to 6 frames; null before 3. */
    val areaRate: Double?,
    /** Frames this blob has been followed. */
    val age: Int,
)

/** One processed frame. [mask] is 0/255, width×height, final (filtered) motion mask. */
class MotionResult(
    val timestampNs: Long,
    val width: Int,
    val height: Int,
    /** The analysed frame's rotation (sensor → upright, clockwise), for the overlay. */
    val rotationDegrees: Int,
    val ego: EgoMotion,
    /** Confirmed moving objects (tracked for at least [MotionConfig.minTrackAge] frames). */
    val blobs: List<Blob>,
    /** Segmented this frame but not yet confirmed (overlay only). */
    val candidates: List<Blob>,
    val mask: ByteArray,
    val noiseFloorPx: Double,
    val thresholdPx: Double,
    /** Sampled residual flow for the overlay: x, y, dx, dy per arrow. */
    val arrows: FloatArray,
    val stageMs: Map<String, Double>,
)
