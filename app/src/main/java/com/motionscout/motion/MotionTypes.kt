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
    /** A blob is reported only once it has been matched in this many frames (object-level temporal consistency). */
    val minTrackAge: Int = 3,
    // Blob association (D-035)
    /** Centre-distance gate (work px) besides IoU, so small and fast blobs still match: max(this, 0.75·box size) + speed. */
    val assocGatePx: Double = 4.0,
    val assocDistanceGate: Boolean = true,
    /** A confirmed object missing from the mask is kept (at its predicted position) for this many frames: no flicker. */
    val coastFrames: Int = 3,
    /** Flow blobs closer than this (work px) with similar own motion are one object (a person splitting into pieces). */
    val mergeGapPx: Double = 3.0,
    val mergeFlowPx: Double = 1.0,
    // Small-object path (D-035)
    /** Use the dense-flow blobs (false only for experiments: change detection alone). */
    val flowBlobs: Boolean = true,
    val smallObjects: Boolean = true,
    /** Change detection runs at the frame's own resolution, capped at this width (live: 1280, 4× the work resolution, D-036). */
    val changeMaxWidth: Int = 1280,
    /** Run the change stage on the GPU (OpenGL ES 3.1 compute, D-037) where the app provides one; CPU otherwise. */
    val gpuChange: Boolean = true,
    /**
     * Threads for the motion engine: > 1 runs the change stage concurrently with the flow stage, and its baselines in
     * parallel if [parallelBaselines] (D-036). Results are the same for any value; only the time changes.
     */
    val threads: Int = 4,
    /**
     * Above [changeCoarseWidth], baseline pairs reaching further back than 2 frames run at [changeCoarseWidth] (slow
     * movers build up displacement over 4–8 frames, so they need fewer pixels), the short pairs at full resolution;
     * both concurrently. Saves about a quarter of the time but loses slow tiny objects (2 px at 0.5 px/frame: 0.93 →
     * 0.00 found), so it is off by default (D-036).
     */
    val splitLongPairs: Boolean = false,
    val changeCoarseWidth: Int = 640,
    /** In split mode, compute the long pairs only every n-th frame (their frames are still stored every frame). */
    val longPairEvery: Int = 1,
    /** Also run the change stage's baselines on separate threads (OpenCV already spreads each operation over cores). */
    val parallelBaselines: Boolean = false,
    /** Change-blob minimum area grows with resolution by this factor × (width/640)² (0 = always [changeMinAreaPx]). */
    val changeMinAreaScale: Double = 0.0,
    /** Baseline pairs (frames back): a pixel must differ from both frames of a pair (three-frame differencing). */
    val changePairs: List<Pair<Int, Int>> = listOf(1 to 2, 4 to 8),
    val changeNoiseK: Double = 4.0,
    /** Registration tolerance ε = this × RMS of D/G over a tile's edge pixels (2 ≈ 95th percentile), bounded to [min, max] px. */
    val changeEpsPerRms: Double = 2.0,
    val changeEpsMin: Double = 0.25,
    val changeEpsMax: Double = 3.0,
    val changeBorderPx: Int = 8,
    val changeTilesX: Int = 8,
    val changeTilesY: Int = 6,
    /** Edge pixels a tile needs to measure its own ε; fewer = ε max (few edges = little that can misregister). */
    val changeTileMinEdges: Int = 30,
    /** Change blobs closer than this (work px) are one object (an object and the trail of its recent positions). */
    val changeMergeGapPx: Double = 2.0,
    /** At the change resolution. */
    val changeMinAreaPx: Int = 3,
    val changeMaxAreaFraction: Double = 0.02,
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

/** Which detector found a blob: dense residual flow (larger objects) or change detection (small objects). */
enum class BlobSource { FLOW, CHANGE }

/** A connected component before cross-frame association, in work-resolution pixels (fractional for small objects). */
class RawBlob(
    val x: Double, val y: Double, val w: Double, val h: Double,
    val cx: Double, val cy: Double, val area: Double,
    /** Mean residual flow (FLOW blobs; 0 for CHANGE blobs, whose motion comes from tracking). */
    val dx: Double, val dy: Double,
    val source: BlobSource = BlobSource.FLOW,
)

/** A moving region in the current frame, in work-resolution pixels (sensor orientation, like the analysis frame). */
@Serializable
data class Blob(
    val id: Int,
    val x: Double, val y: Double, val w: Double, val h: Double,
    val cx: Double, val cy: Double,
    val area: Double,
    /** Own motion relative to the background, px per frame, forward in time (residual flow, or tracked for small blobs). */
    val flowDx: Double, val flowDy: Double,
    /** Relative area change per frame (+ growing ⇒ approaching, − shrinking ⇒ receding), fitted over up to 6 frames; null before 3. */
    val areaRate: Double?,
    /** Frames this blob has been matched. */
    val age: Int,
    /** 0 = seen in this frame; > 0 = not seen for that many frames, box predicted (kept so the display doesn't flicker). */
    val missed: Int = 0,
    val source: BlobSource = BlobSource.FLOW,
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
