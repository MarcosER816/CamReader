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
    /** D-061: corners on what is fixed to the camera ([AttachedMap]: a pole, handlebars, a finger) say nothing about its motion. */
    val skipAttached: Boolean = true,
    val attachedRatio: Double = 0.35,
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
    /** D-041: a confirmed object seen for n frames is kept up to clamp(n/2, [coastFrames], this) frames while unseen. */
    val coastMaxFrames: Int = 15,
    /** D-041: a kept box's own motion is multiplied by this each unseen frame. */
    val coastVelocityDamping: Double = 0.85,
    /** D-041: change blobs (which hand tremor fakes for a few frames) must be seen in this many frames before shown. */
    val minChangeTrackAge: Int = 5,
    /** D-041: a change blob within this share of the width from the picture's edge needs [minEdgeChangeTrackAge] frames. */
    val changeEdgeMarginFraction: Double = 0.06,
    val minEdgeChangeTrackAge: Int = 10,
    /** D-041: and in at least this share of the frames since the track started. */
    val minTrackSeenFraction: Double = 0.7,
    /**
     * D-042: an unconfirmed track may go unseen this many frames while it gathers sightings (M-of-N), unshown. Off: no
     * gain in the synthetic walk scene (faint 2 px object shown 0.28 → 0.26), and on Mark's clips at 1280 it let the hand's
     * tremor noise gather sightings too (boxes per frame median 4 → 6 and 7 → 9, measured with the 3 px ε cap).
     */
    val tentativeMaxMissed: Int = 0,
    /** D-042: a shown track seen in fewer than this share of its last [trackHitWindow] frames is dropped (P-of-Q deletion). */
    val minTrackHitRate: Double = 0.5,
    val trackHitWindow: Int = 20,
    /** D-042: optimal (Hungarian) matching of blobs to tracks instead of greedy best-first. */
    val hungarian: Boolean = false,
    /**
     * D-042: change blobs the engine would drop beside flow objects may continue a shown track (ByteTrack's second pass).
     * Off: on Mark's clips at 1280 it kept change boxes on the pieces of a waving arm next to its flow box (84 of 300 frames
     * with overlapping boxes, none without), and in the synthetic scenes it was mixed.
     */
    val weakBlobs: Boolean = false,
    /** D-042: own motion (px/frame) that tells a track from the flow object beside it (and ends a kept box covered by it). */
    val weakMotionDiffPx: Double = 1.0,
    /** D-041: reported box size = this·previous + (1−this)·measured (0 = raw mask box). */
    val boxSizeSmoothing: Double = 0.6,
    /** D-041: blobs inside a confirmed track's predicted box grown by this share per side are pieces of it (< 0: off). */
    val pieceMarginFraction: Double = 0.25,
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
    /**
     * D-042: above 640 px the cap grows with the change resolution (misregistration is geometric: 1.5 work px is 3 px at
     * 640 and 6 px at 1280). At 1280 the fixed 3 px cap was half as wide, and the hand's tremor left noise at edges.
     */
    val changeEpsMaxScales: Boolean = true,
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
    // Parallax (D-040): a walking camera's near objects move against the background along lines through the epipole.
    /** Hide confirmed blobs whose own motion runs along the epipolar line (parallax of static things) while walking. */
    val parallaxFilter: Boolean = true,
    /** The epipole is measured between frame t and t − this (parallax adds up over frames; the change stage's longest baseline). */
    val epipoleBaselineFrames: Int = 8,
    val epipoleMinBaselineFrames: Int = 3,
    /** Feature residuals (work px, over the baseline) at least this long count as parallax evidence for the epipole. */
    val epipoleMinParallaxPx: Double = 1.0,
    /** A feature supports an epipole if its residual's part across the line to it is ≤ this (work px) + fraction × its length. */
    val epipolePerpTolPx: Double = 0.2,
    val epipolePerpTolFraction: Double = 0.1,
    val epipoleMinInliers: Int = 10,
    /** ... and at least this share of all parallax features agrees ... */
    val epipoleMinInlierRatio: Double = 0.5,
    /** ... spread over at least this many of the gridCols × gridRows cells (one moving object is in one place). */
    val epipoleMinCells: Int = 6,
    val epipoleRansacIterations: Int = 150,
    /** Features tracked over the baseline for the epipole (evenly picked from the ego-motion corners). */
    val epipoleMaxFeatures: Int = 400,
    val epipoleLkWindow: Int = 15,
    /**
     * Median parallax (work px, over the baseline) the inliers need: walking leaves ≥ 3 (synthetic walk: median 5.3,
     * p10 3.4); standing with the phone in hand 1.7–2.0 (Mark's three clips, p90 2.2–4.0), where the filter must stay off.
     */
    val epipoleMinMedianParallaxPx: Double = 3.0,
    /**
     * ... and the background itself must have moved this much over the baseline (largest corner displacement of the
     * homography chain, work px): a fixed camera watching traffic on a straight road would otherwise take the road's
     * vanishing point for an epipole. Fixed street camera (alewife): median 3.0, p90 5.7; synthetic walk: median 10.4,
     * p10 5.4; riding (crosswalk): median 78, p10 50.
     */
    val epipoleMinCameraMotionPx: Double = 6.0,
    /** Keep the last epipole (moved with the camera homography) for this many frames without a new one. */
    val epipoleHoldFrames: Int = 5,
    /**
     * Take the camera's rotation over the baseline from the gyro (D-043) instead of a homography fitted to the features:
     * then every static feature's remaining motion points at the epipole, not only the features off one plane.
     */
    val epipoleGyro: Boolean = true,
    /**
     * While the accelerometer shows steps (D-043), the camera is known to travel: the epipole then needs only this
     * median parallax (work px over the baseline) instead of [epipoleMinMedianParallaxPx]. With the gyro's rotation
     * removed, a 1.4 m/s walk leaves a median of ≈ 1.8 (synthetic street), a 0.6 m/s walk ≈ 1.2; standing ≈ 1.4 too,
     * which is why the camera alone can't decide.
     */
    val epipoleWalkMinMedianParallaxPx: Double = 0.8,
    /** Walk detection (D-043, [WalkDetector]): window, and the spread of |a| (m/s²) and step rhythm to start / to stop. */
    val walkWindowNs: Long = 2_000_000_000L,
    val walkStartStdMs2: Double = 0.6,
    val walkStartRhythm: Double = 0.5,
    val walkStopStdMs2: Double = 0.35,
    val walkStopRhythm: Double = 0.2,
    /**
     * Parallax explains a blob whose motion across its epipolar line, summed with sign over its last
     * [parallaxFrames] matched frames, is ≤ this (work px) + fraction × the distance it moved in that time. Static
     * things (and the jitter of blobs at depth edges) don't get across; a mover keeps going the same way.
     */
    val parallaxAcrossPx: Double = 1.0,
    val parallaxAcrossFraction: Double = 0.2,
    val parallaxFrames: Int = 8,
    /** Residual (work px/frame) above which a pixel moving along its epipolar line is in the parallax zone; change blobs there are dropped. */
    val parallaxZonePx: Double = 0.6,
    /** ... when at least this share of the change blob's box is in the zone. */
    val parallaxZoneFraction: Double = 0.5,
    // Pipeline
    val maxFrameGapNs: Long = 200_000_000L,
    /**
     * Phase 6 task 3 (D-049): a lens switch restarts the engine, but the tracker carries its tracks across it when the
     * frames before and after are at most this far apart (below the trackers' own 1 s gap limit). D-066: also across a pause
     * of the camera on the same lens; 0.95 s, was 0.45 s, after which everybody was forgotten.
     */
    val maxBridgeGapNs: Long = 950_000_000L,
    /**
     * Phase 6 review (D-049): a zoom step on the same lens restarts the engine too, bridged by the zoom's scale. Without
     * it, the change baselines and blob ids from before the step survive into the zoomed view and hand the tracker
     * fragments (the public-clip replay: 2 of 2 captures after a same-lens zoom on the wrong place). Relative step.
     */
    val restartOnZoomStep: Boolean = true,
    val zoomStepTolerance: Float = 1e-3f,
    val arrowStepPx: Int = 16,
) {
    /** The ε cap (px) at a change resolution [width] px wide. */
    fun changeEpsMaxFor(width: Int): Double = if (changeEpsMaxScales) changeEpsMax * maxOf(1.0, width / 640.0) else changeEpsMax
}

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
/** FLOW: residual flow; CHANGE: small-object change stage; HELD (D-055): a stopped tracked object found by its look (tracking stage). */
enum class BlobSource { FLOW, CHANGE, HELD }

/** A connected component before cross-frame association, in work-resolution pixels (fractional for small objects). */
class RawBlob(
    val x: Double, val y: Double, val w: Double, val h: Double,
    val cx: Double, val cy: Double, val area: Double,
    /** Mean residual flow (FLOW blobs; 0 for CHANGE blobs, whose motion comes from tracking). */
    val dx: Double, val dy: Double,
    val source: BlobSource = BlobSource.FLOW,
    /** D-042: evidence the engine would have dropped; may only continue a shown track. */
    val weak: Boolean = false,
    /** Own motion of the flow object a weak blob lies beside (NaN: none). */
    val refDx: Double = Double.NaN, val refDy: Double = Double.NaN,
) {
    fun weakened(refDx: Double, refDy: Double) = RawBlob(x, y, w, h, cx, cy, area, dx, dy, source, true, refDx, refDy)
}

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
    /** Epipole (focus of expansion) in work px, homogeneous (x, y, w; w = 0 at infinity); null = camera not translating enough (D-040). */
    val epipole: DoubleArray? = null,
    /** Confirmed blobs hidden this frame because parallax explains their motion. */
    val parallaxHidden: List<Blob> = emptyList(),
    /** This frame's freshly measured epipole: median parallax of its inliers (work px over the baseline); null if none. */
    val parallaxPx: Double? = null,
) {
    /** Change regions found this frame before merging (D-043). */
    var changeRegions: Int = 0
    /** The accelerometer showed steps (D-043); null without an accelerometer. */
    var walking: Boolean? = null
    /** This frame's fresh epipole used the gyro's rotation (D-043). */
    var epipoleGyro: Boolean = false
    /** Phase 4 (D-046): horizontal FOV (deg) of the lens of this frame; null when unknown (replays without metadata). */
    var hFovDeg: Double? = null
    /** Phase 4: the camera's rotation alone between the two frames (gyro, row-major 3×3, work px); null without a gyro. */
    var rotationH: DoubleArray? = null
    /** Phase 4: counts the engine's restarts (gap, lens or size change); a new value means the frames don't chain. */
    var segment: Int = 0
    /** Timestamp of the frame this one was compared with (its pair; Long.MIN_VALUE if unknown). */
    var prevTimestampNs: Long = Long.MIN_VALUE
    /**
     * Phase 6 task 3 (D-049), on the first result after a lens switch: the homography (row-major 3×3, work px) from the
     * last frame of segment [bridgeFrom] to this result's pair's first frame: the focal-length ratio of the two lenses
     * about the centre times the gyro's rotation over the gap. The tracker composes it with this pair's motion and keeps
     * its tracks; null: the segments don't chain.
     */
    var bridge: DoubleArray? = null
    var bridgeFrom: Int = -1
    /** D-055: the work image of this frame (GRAY8, [width] × [height]), for the tracker's appearance hold; null: none (fixtures). */
    var work: ByteArray? = null
    /** D-063: the colour of the same picture: its U plane, then its V plane, [width] × [height] each (128: no colour); null: a grey frame. */
    var chroma: ByteArray? = null
    /**
     * D-059: the residual flow (own motion after the camera's, work px per frame pair, forward in time) at every
     * [FLOW_STEP]-th pixel and row: dx, dy interleaved, ([width] / step) × ([height] / step) points; null: none (fixtures).
     */
    var flow: FloatArray? = null

    companion object { const val FLOW_STEP = 2 }
}
