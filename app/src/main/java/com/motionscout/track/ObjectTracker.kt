package com.motionscout.track

import com.motionscout.motion.BlobAssociator
import com.motionscout.motion.Intrinsics
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Phase 4 tracker settings (D-046). Frames are motion frames; boxes are work pixels. */
data class TrackerConfig(
    /** IMM of constant velocity + coordinated turn (true) or constant velocity alone (false), see D-046. */
    val imm: Boolean = true,
    val filter: FilterParams = FilterParams(),
    val radial: RadialConfig = RadialConfig(),
    /** OC-SORT `min_hits`: observations before a track is confirmed (a track started from a Phase 2 blob brings its sightings). */
    val minHits: Int = 3,
    /** OC-SORT `max_age`: a confirmed track unseen this many frames is deleted (lost tracks wait this long to be re-found). */
    val maxLostFrames: Int = 60,
    /** OC-SORT `delta_t`: frames back for the observed direction (velocity-direction consistency). */
    val deltaT: Int = 3,
    /** OC-SORT `inertia` (λ): weight of the direction term in the association score. */
    val inertia: Double = 0.2,
    /** OC-SORT `iou_threshold`: a pair is allowed with at least this IoU ... */
    val iouThreshold: Double = 0.3,
    /** ... or with the centre inside this Mahalanobis gate (χ², 2 dof, 99.7 %): small boxes have little IoU. */
    val gateChi2: Double = 11.83,
    /** Sizes of a matched pair differ at most by this factor. */
    val maxScaleRatio: Double = 2.0,
    /** A Phase 2 blob that keeps its id is matched to its track within this × the gate (the motion stage already linked it). */
    val hintGateFactor: Double = 4.0,
    /** OC-SORT parts (on in the app; switches for the comparison in D-046). */
    val oru: Boolean = true,
    val ocm: Boolean = true,
    val ocr: Boolean = true,
    /** Directions over less than this share of the size are noise and not used by the direction term. */
    val minDirSizes: Double = 0.1,
    /** A lost track whose predicted centre is this many sizes outside the picture has left it: deleted ... */
    val exitSizes: Double = 0.5,
    /** ... if it was last seen within this many sizes of the edge. */
    val edgeSizes: Double = 2.0,
    /**
     * D-056: while the camera is zoomed in past the survey view (a capture), a lost track outside the picture is out of
     * view because of the zoom, not gone: it is neither deleted as "left" nor aged, for at most this many frames.
     */
    val maxOffViewFrames: Int = 180,
    /** Frames further apart than this (s) restart tracking (the camera may have moved anywhere). */
    val maxGapS: Double = 0.5,
    /** Look-ahead times (ms) of the predicted path drawn by the overlay. */
    val pathMs: List<Int> = listOf(200, 400, 600, 800, 1000),
    /** Phase 6 review (D-049): a re-acquisition box (see [ObjectTracker.update]) must overlap the prediction this much. */
    val reacquireMinIou: Double = 0.3,
    /**
     * D-055 (precision first, Mark 2026-12-21: "too much noise … it detects too much"): a track is reported (shown,
     * labelled, captured) only once it has really moved. Its ends are averaged: the mean of its first [verifyWindow]
     * boxes and of its last [verifyWindow] (camera-compensated), so a box jittering in place does not get there by chance.
     * - moved (after [minHits] hits): the ends at least [minMovePx] and [moveSizes] × its size apart, along a path at
     *   least [minStraightness] straight (net / path length: flicker and tremor jitter in place, a walker goes somewhere);
     * - or, after 2 × [minHits] hits, straight towards or away from the camera: its size changed by [approachRatio], or
     *   by a quarter of that (in log) with its scale rate now [verifyRateSigmas] σ from 0 (and the radial flag set).
     * Until then it is tracked but reported as TENTATIVE. Once verified, always verified. An unverified track that
     * comes back after a gap more than [verifyJumpSizes] sizes away (likely another blob) starts again.
     */
    val verify: Boolean = true,
    val minMovePx: Double = 5.0,
    val moveSizes: Double = 0.3,
    val minStraightness: Double = 0.5,
    val approachRatio: Double = 1.6,
    val verifyWindow: Int = 2,
    val verifyRateSigmas: Double = 2.0,
    val verifyJumpSizes: Double = 1.0,
    /**
     * D-055: appearance hold. A verified track that no motion box matched is looked for by its look (the image inside its
     * last motion-observed box, [Template]) and, found with NCC ≥ [holdMinNcc], observed there:
     * - stopped: within [holdStillSizes] × its size (at least [holdMinRadiusPx] px) of its last box, for as long as it
     *   stays there (a stopped object keeps its box and id);
     * - still moving (its motion was missed): within [holdRadiusSizes] × its size of its prediction, for at most
     *   [holdMaxMovingFrames] frames in a row.
     * Only a track whose look moved with its box ([lookCheck]) is held.
     */
    val hold: Boolean = true,
    val holdMinNcc: Double = 0.7,
    val holdRadiusSizes: Double = 0.5,
    val holdMinRadiusPx: Double = 3.0,
    val holdStillSizes: Double = 0.15,
    /** A stopped object's filtered velocity is scaled by this each frame it is held at its last box. */
    val holdSettle: Double = 0.3,
    val holdMaxMovingFrames: Int = 5,
    /**
     * D-055: hold only a track whose look moved with its box: after the box moved [lookMoveSizes] × its size, the
     * earlier look matches the image at the new box with NCC ≥ [lookMinHere] and beats the image at the old place by
     * [lookMargin] (a box over background, or a flicker, fails: its look stays where it was, or is not there at all).
     */
    val lookCheck: Boolean = true,
    val lookMoveSizes: Double = 0.5,
    val lookMinHere: Double = 0.5,
    val lookMargin: Double = 0.25,
    /** The template is taken only when at least this share of the box is motion (the object, not the background beside a stray box). */
    val templateMinMotion: Double = 0.2,
    /**
     * D-057: the detector's looks ([ObjectTracker.onDetector]) feed back into tracking:
     * - veto: a track held by its look is let go once [detVetoPasses] detection passes in a row covered it and none of
     *   their detections matched it (a stopped box over background, common with a walking camera);
     * - keep: a verified track whose look is lost (NCC below [holdMinNcc]) but that the last pass matched with a named
     *   class is observed at that detection (the object stopped, the detector still sees it);
     * - box: for [detBoxFrames] frames after a match with a named class, the shown box is the detection's size at its
     *   offset from the track (the whole object, where motion boxes only a moving part).
     */
    val detector: Boolean = true,
    val detVetoPasses: Int = 2,
    val detBoxFrames: Int = 30,
    /** Smoothing of the detection box's offset and size (weight of the newest pass). */
    val detBoxGain: Double = 0.5,
    /** A track inside another's detection box and smaller than this share of it is a part of that object ([ObjectTracker.hideParts]). */
    val partMaxArea: Double = 0.5,
)

/**
 * D-057: what one detection pass saw of track [trackId] (it covered the track): [box] the matching detection (x0, y0,
 * x1, y1, work px) or null (no detection matched, and none is around its centre); [named]: the detection has a class
 * (not "other"); [around]: the box did not match it but holds its centre (its object, the track too small to match).
 */
class DetectorLook(val trackId: Int, val box: DoubleArray?, val named: Boolean, val around: Boolean = false,
                   /** The frame the pass looked at (its answer comes some frames later); [NOW]: the newest one. */
                   val atNs: Long = NOW) {
    companion object { const val NOW = Long.MIN_VALUE }
}

/**
 * One measured box for the tracker, work px, top-left + size. [hint]: the Phase 2 blob id (−1: none); [priorHits]: its
 * Phase 2 sightings; [vx], [vy]: its own motion measured by Phase 2 (px/s; NaN: none), the start velocity of a new track.
 */
class Observation(val x: Double, val y: Double, val w: Double, val h: Double, val hint: Int = -1, val priorHits: Int = 0,
                  val vx: Double = Double.NaN, val vy: Double = Double.NaN) {
    val cx get() = x + w / 2
    val cy get() = y + h / 2
    val size get() = sqrt(max(w * h, 1e-6))
}

enum class TrackState { TENTATIVE, CONFIRMED, LOST }

/** A track as reported for one frame (filtered box, work px). */
@Serializable
data class TrackOut(
    val id: Int,
    val state: TrackState,
    /** Observed in this frame. */
    val seen: Boolean,
    val x: Double, val y: Double, val w: Double, val h: Double,
    /** Own (camera-compensated) velocity, px/s, and turn rate, rad/s (0 without the turn model). */
    val vx: Double, val vy: Double,
    val turnRate: Double,
    /** Probability of the coordinated-turn model (0 without IMM). */
    val turnProb: Double,
    val hits: Int,
    val ageFrames: Int,
    val lostFrames: Int,
    /** Phase 2 blob id observed this frame (−1: none). */
    val blobId: Int,
    val motion: Motion3d,
    /** D-055: found this frame by its look, not by motion (a stopped object). */
    val held: Boolean = false,
    /** D-057: reported tentative as a moving part of this track's object ([ObjectTracker.hideParts]); −1: none. */
    val partOf: Int = -1,
) {
    val cx get() = x + w / 2
    val cy get() = y + h / 2
}

/** Box predicted [dtMs] ahead (work px, current frame, camera assumed still from now on) with its 4×4 covariance over (cx, cy, w, h). */
@Serializable
data class PredictedBox(val cx: Double, val cy: Double, val w: Double, val h: Double, val cov: List<Double>) {
    val sigmaX get() = sqrt(max(cov[0], 0.0))
    val sigmaY get() = sqrt(max(cov[5], 0.0))
}

/**
 * A track's filters, copied for [TrackFrame.predict]; [stabInv] maps the current image to the track's birth view.
 * D-057 [det]: the shown detection box (dx, dy, w, h: offset from the filtered centre and size) and the filters' own box
 * size now (w, h): predictions are of that box, grown as the filtered size grows.
 */
class Filters(val centre: CentreFilter, val size: SizeFilter, private val stabInv: DoubleArray, val det: DoubleArray? = null) {
    fun toBirth(x: Double, y: Double): Double {
        val h = stabInv
        val wz = h[6] * x + h[7] * y + h[8]
        val u = (h[0] * x + h[1] * y + h[2]) / wz; val v = (h[3] * x + h[4] * y + h[5]) / wz
        return sqrt(abs(((h[0] - u * h[6]) * (h[4] - v * h[7]) - (h[1] - u * h[7]) * (h[3] - v * h[6])) / (wz * wz)))
    }
}

/** Everything the tracker reports for one frame. Immutable: [predict] may be called from any thread. */
class TrackFrame(
    val timestampNs: Long,
    val width: Int,
    val height: Int,
    val intrinsics: Intrinsics?,
    val tracks: List<TrackOut>,
    private val filters: Map<Int, Filters>,
    /** Phase 2 blob id → track id, for the blobs of this frame. */
    val blobToTrack: Map<Int, Int>,
    private val pathMs: List<Int>,
    val ms: Double,
) {
    /** Confirmed tracks, seen or lost (what is drawn and reported). */
    val shown: List<TrackOut> get() = tracks.filter { it.state != TrackState.TENTATIVE }

    /** Predictor API: box and covariance of track [id] [dtMs] ms after this frame (null: no such track). */
    fun predict(id: Int, dtMs: Double): PredictedBox? {
        val fl = filters[id] ?: return null
        val c = fl.centre.copy(); val s = fl.size.copy()
        val dt = dtMs / 1000.0
        val m0 = c.mean()
        c.predict(dt, s.size / fl.toBirth(m0[0], m0[1])); s.predict(dt)
        val m = c.mean(); val pc = c.cov(); val ss = s.state(); val sp = s.cov()
        val kb = fl.toBirth(m[0], m[1])
        val w = exp(ss[0] + ss[2] / 2) / kb; val h = exp(ss[0] - ss[2] / 2) / kb
        // (w, h) from (ls, lr): ∂w = w·(1, ½), ∂h = h·(1, −½); ls is state 0, lr state 2 of the size filter
        val a = doubleArrayOf(w, w / 2, h, -h / 2)
        val vls = sp[0]; val vlr = sp[8]; val clr = sp[2]
        val ww = a[0] * a[0] * vls + 2 * a[0] * a[1] * clr + a[1] * a[1] * vlr
        val hh = a[2] * a[2] * vls + 2 * a[2] * a[3] * clr + a[3] * a[3] * vlr
        val wh = a[0] * a[2] * vls + (a[0] * a[3] + a[1] * a[2]) * clr + a[1] * a[3] * vlr
        val n = CentreFilter.N
        val d = fl.det
        if (d != null) {
            // D-057: the detection's box at its offset, scaled with the filtered size
            val kx = d[2] / d[4]; val ky = d[3] / d[5]
            val cov = listOf(pc[0], pc[1], 0.0, 0.0, pc[n], pc[n + 1], 0.0, 0.0, 0.0, 0.0, ww * kx * kx, wh * kx * ky, 0.0, 0.0, wh * kx * ky, hh * ky * ky)
            return PredictedBox(m[0] + d[0], m[1] + d[1], w * kx, h * ky, cov)
        }
        val cov = listOf(pc[0], pc[1], 0.0, 0.0, pc[n], pc[n + 1], 0.0, 0.0, 0.0, 0.0, ww, wh, 0.0, 0.0, wh, hh)
        return PredictedBox(m[0], m[1], w, h, cov)
    }

    /** Predicted centres at the configured look-ahead times (the overlay's path dots). */
    fun path(id: Int): List<PredictedBox> = pathMs.mapNotNull { predict(id, it.toDouble()) }
}

/**
 * Phase 4 tracker (D-046): OC-SORT (Cao et al., CVPR 2023) re-implemented in Kotlin, over the Phase 2 motion blobs.
 *  - State: centre with velocity and turn rate (IMM of CV + CT, [CentreFilter]) and size [ls = ln √(wh), d ls/dt,
 *    lr = ln w/h] ([SizeFilter]): SORT's [cx, cy, s, r, vx, vy, vs] plus the turn rate.
 *  - Ego-motion: every prediction (and the stored last observations) is moved by the frame's camera homography before
 *    association.
 *  - Association, in order: (0) a Phase 2 blob that kept its id goes to its track (loose gate); (1) Hungarian over the
 *    predictions: IoU plus Mahalanobis closeness plus OC-SORT's velocity-direction consistency (OCM, λ·(π/2 − Δθ)/π);
 *    (2) OC-SORT's observation-centric recovery (OCR): leftover tracks' last observations against leftover boxes.
 *  - Re-found after a gap: OC-SORT's observation-centric re-update (ORU): the filter goes back to its state at the last
 *    observation and is updated along a straight virtual path to the new one, so the drift while lost is undone.
 *  - Lifecycle: TENTATIVE → CONFIRMED (≥ [TrackerConfig.minHits] hits) → LOST (unseen, kept [TrackerConfig.maxLostFrames]
 *    frames for re-association) → deleted. A tentative track that misses a frame is dropped.
 * Not thread-safe (one motion thread); the [TrackFrame] it returns is.
 */
class ObjectTracker(val cfg: TrackerConfig = TrackerConfig()) {
    private class Track(
        val id: Int,
        var centre: CentreFilter,
        var size: SizeFilter,
        val born: Long,
    ) {
        var state = TrackState.TENTATIVE
        var hits = 0
        var lostFrames = 0
        var lastHint = -1
        var radial = Radial.LATERAL
        /** OC-SORT: filters right after the last observation (moved with the camera since), for the re-update. */
        var savedCentre: CentreFilter? = null
        var savedSize: SizeFilter? = null
        /** Last observed box [x, y, w, h], moved with the camera. */
        var lastObs = DoubleArray(4)
        /** Observed centres by frame number (moved with the camera), the last few. */
        val history = ArrayDeque<DoubleArray>() // [frame, cx, cy]
        /** Time steps (s) since the last observation. */
        val gapDts = ArrayList<Double>()
        var matched = -1
        /** The matched box jumped beyond the gate: start the filters again at it (same id). */
        var restart = false
        var everConfirmed = false
        /**
         * The camera's rotation since this track started (view at birth → current image, row-major 3×3). The size
         * filter works in the birth view: turning the phone changes the apparent size of things off-centre (their
         * depth along the turned optical axis changes), which is not the object coming closer.
         */
        var stab = SmallMat.eye(3)
        var stabInv = SmallMat.eye(3)
        /** D-055: where it started [cx, cy, size] (moved with the camera), the path length of its observed centre, and whether it has moved. */
        /** Verification: where it started (mean of its first [TrackerConfig.verifyWindow] boxes: cx, cy, size) and its last boxes. */
        var origin = DoubleArray(3)
        var originN = 0
        val recent = ArrayDeque<DoubleArray>()
        /** Path length of its averaged centre, in chords of at least [ObjectTracker.chord] px (box noise doesn't add up), and the last chord's end. */
        var pathLen = 0.0
        var pathAt = DoubleArray(2)
        var verified = false
        /** D-055: its look, from its last motion-observed box, and the camera's scale change since. */
        var template: Template? = null
        var templateScale = 1.0
        var heldNow = false
        /** Look check: an earlier look, where it was (current image) and its zoom since. */
        var anchor: Template? = null
        var anchorAt = DoubleArray(2)
        var anchorScale = 1.0
        var lookOk = false
        /** D-057: its template was taken where a detection confirmed it (until motion boxes give a new one). */
        var lookSeen = false
        /** Frames in a row held away from the last box (moving). */
        var heldMoving = 0
        /** D-056: frames kept out of the zoomed view. */
        var offView = 0
        /** D-057: passes in a row that covered it and matched nothing; the newest named match (for [hold]), and its box. */
        var detMiss = 0
        /** That match as a correction of the track's centre (dx, dy, px), measured in the frame the pass looked at. */
        var detPending: DoubleArray? = null
        /** Its centre in the last frames (time ns; x, y in that frame's image; the camera's scale since), to compare a late pass with. */
        val trail = ArrayDeque<Pair<Long, DoubleArray>>()
        var detFrame = Long.MIN_VALUE
        var detAtNs = DetectorLook.NOW
        /** Detection box: centre offset from the track's centre and size (dx, dy, w, h), smoothed. */
        var detBox: DoubleArray? = null
    }

    private var tracks = ArrayList<Track>()
    private var nextId = 1
    private var frame = 0L
    private var lastT = Long.MIN_VALUE
    val stats = TrackStats()

    @Volatile var latest: TrackFrame? = null; private set

    /**
     * D-057: the looks of finished detection passes (oldest first), between two [update]s. A box is of the frame the pass
     * looked at ([DetectorLook.atNs], some frames back on a phone): it is compared with the track's centre in that frame,
     * so a moving object's box does not trail behind it. A pass older than the track's trail is not used for the box.
     */
    fun onDetector(looks: List<DetectorLook>) {
        if (!cfg.detector || looks.isEmpty()) return
        val byId = tracks.associateBy { it.id }
        for (l in looks) {
            val tr = byId[l.trackId] ?: continue
            val b = l.box
            if (b == null) { tr.detMiss++; stats.detectorMisses++; continue }
            tr.detMiss = 0
            if (!l.named) continue
            stats.detectorMatches++
            val m = if (l.atNs == DetectorLook.NOW) tr.centre.mean() else tr.trail.lastOrNull { it.first == l.atNs }?.second ?: continue
            val g = if (l.atNs == DetectorLook.NOW) 1.0 else m[2]
            val now = doubleArrayOf(((b[0] + b[2]) / 2 - m[0]) * g, ((b[1] + b[3]) / 2 - m[1]) * g, (b[2] - b[0]) * g, (b[3] - b[1]) * g)
            val old = tr.detBox
            tr.detBox = if (old == null || frame - tr.detFrame > cfg.detBoxFrames) now
                else DoubleArray(4) { old[it] + cfg.detBoxGain * (now[it] - old[it]) }
            tr.detFrame = frame; tr.detAtNs = l.atNs
            tr.detPending = tr.detBox!!.let { doubleArrayOf(now[0] - it[0], now[1] - it[1]) }
        }
    }

    /** A new camera segment: tracks and the recently-deleted list (boxes of the old view) go. Ids keep counting. */
    fun reset() { tracks.clear(); recentlyGone.clear(); lastT = Long.MIN_VALUE }

    /**
     * One frame: [obs] measured boxes, [h] the camera homography from the previous frame (row-major 3×3; null =
     * identity), [timestampNs] the frame time, [width] × [height] the work frame, [k] the intrinsics (null: no angles).
     * [hSize]: the camera's rotation alone (from the gyro), which changes the size of things off-centre without changing
     * their distance; sizes are compensated with it, so the time to contact stays relative to the camera (default: [h]).
     */
    fun update(obs: List<Observation>, h: DoubleArray?, timestampNs: Long, width: Int, height: Int, k: Intrinsics? = null,
               hSize: DoubleArray? = h, reacquire: List<Observation> = emptyList(),
               /** D-055: the work image (GRAY8, [width] × [height]) and the motion mask (0/255; empty: unknown), for the appearance hold. */
               image: ByteArray? = null, mask: ByteArray? = null,
               /** D-056: the camera is zoomed in past the survey view (see [TrackerConfig.maxOffViewFrames]). */
               zoomedIn: Boolean = false): TrackFrame {
        val t0 = System.nanoTime()
        frame++
        var dt = if (lastT == Long.MIN_VALUE) 0.0 else (timestampNs - lastT) / 1e9
        if (lastT != Long.MIN_VALUE && (dt <= 0 || dt > cfg.maxGapS)) {
            if (tracks.isNotEmpty()) stats.resets++
            tracks.clear(); recentlyGone.clear(); dt = 0.0
        }
        lastT = timestampNs
        val hm = h?.takeIf { it.size == 9 }
        val hs = hSize?.takeIf { it.size == 9 }
        for (tr in tracks) {
            if (hs != null) { tr.stab = SmallMat.mul(hs, tr.stab, 3, 3, 3); tr.stabInv = SmallMat.inv(tr.stab, 3) ?: tr.stabInv }
            if (hm != null) {
                // D-057: detection boxes measured before a zoom step grow with the picture
                val c = tr.centre.mean(); val g = sqrt(abs(jacDet(hm, c[0], c[1])))
                tr.detBox?.let { for (i in it.indices) it[i] *= g }
                tr.detPending?.let { for (i in it.indices) it[i] *= g }
                for (e in tr.trail) e.second[2] *= g
                warp(tr, hm)
            }
            tr.centre.predict(dt, imageSize(tr)); tr.size.predict(dt)
            tr.gapDts += dt
            tr.matched = -1; tr.restart = false; tr.heldNow = false
        }

        val free = BooleanArray(obs.size) { true }
        // (0) Phase 2 ids: the motion stage already linked this blob to the one this track saw last (with the pieces of a
        // broken mask and its own-motion gate), so the track takes it. If the box jumped beyond the gate (a mask that
        // grew or shrank at once), the track keeps its id and its filters start again at the box.
        for (tr in tracks) {
            if (tr.lastHint < 0) continue
            val j = obs.indices.firstOrNull { free[it] && obs[it].hint == tr.lastHint } ?: continue
            val o = obs[j]
            tr.matched = j; free[j] = false; stats.hintMatches++
            if (!scaleOk(tr, o) || (mahal(tr, o) > cfg.gateChi2 * cfg.hintGateFactor && iou(predBox(tr), o) < 0.1)) tr.restart = true
        }
        // (1) Hungarian over the camera-compensated predictions.
        assign(tracks.filter { it.matched < 0 }, obs, free, recovery = false)
        // (2) OCR: leftover tracks' last observations.
        if (cfg.ocr) assign(tracks.filter { it.matched < 0 && it.hits > 0 }, obs, free, recovery = true)
        // (3) Phase 6 review (D-049): [reacquire] boxes (right after a lens switch or zoom step: Phase 2's candidates,
        // not yet confirmed by it) may re-find a confirmed track carried across the switch. Strict: overlap with the
        // prediction and a plausible size; they never start a track.
        val reMatch = HashMap<Track, Observation>()
        if (reacquire.isNotEmpty()) {
            val freeR = BooleanArray(reacquire.size) { true }
            for (tr in tracks.filter { it.matched < 0 && it.state != TrackState.TENTATIVE }.sortedByDescending { it.hits }) {
                val pb = predBox(tr)
                var best = -1; var bestIou = cfg.reacquireMinIou
                for (j in reacquire.indices) if (freeR[j]) {
                    val u = iou(pb, reacquire[j])
                    if (u >= bestIou && scaleOk(tr, reacquire[j])) { best = j; bestIou = u }
                }
                if (best >= 0) { freeR[best] = false; reMatch[tr] = reacquire[best]; stats.reacquired++ }
            }
        }

        val gone = ArrayList<Track>()
        val img = image?.takeIf { cfg.hold && it.size == width * height }
        for (tr in tracks) {
            if (tr.matched >= 0) { tr.detPending = null; apply(tr, obs[tr.matched]); takeTemplate(tr, img, mask, width, height); continue }
            val ro = reMatch[tr]
            if (ro != null) { tr.detPending = null; apply(tr, ro); continue }
            if (img != null && hold(tr, img, width, height)) continue
            when (tr.state) {
                TrackState.TENTATIVE -> { gone += tr; stats.tentativeDropped++ }
                else -> {
                    if (tr.state == TrackState.CONFIRMED) { tr.state = TrackState.LOST; stats.lostEvents++ }
                    val c = tr.centre.mean(); val s = imageSize(tr)
                    val out = c[0] < -cfg.exitSizes * s || c[1] < -cfg.exitSizes * s || c[0] > width + cfg.exitSizes * s || c[1] > height + cfg.exitSizes * s
                    // D-056: out of the zoomed view, kept for when the camera is back at survey zoom (still once)
                    if (zoomedIn && out && tr.everConfirmed && tr.offView < cfg.maxOffViewFrames) { tr.offView++; stats.keptOffView++; continue }
                    tr.lostFrames++
                    // Left the picture: the prediction is outside and it was last seen near the edge. A track whose
                    // prediction ran out from the middle (the object stopped, and stopped moving objects have no blob)
                    // waits for its age limit instead.
                    val b = tr.lastObs
                    val ox = b[0] + b[2] / 2; val oy = b[1] + b[3] / 2
                    val edge = cfg.edgeSizes * s
                    val nearEdge = ox < edge || oy < edge || ox > width - edge || oy > height - edge
                    if (out && nearEdge) { gone += tr; stats.deletedLeft++ }
                    else if (tr.lostFrames > cfg.maxLostFrames) { gone += tr; stats.deletedExpired++ }
                }
            }
        }
        if (gone.isNotEmpty()) {
            tracks.removeAll(gone.toSet())
            for (g in gone) if (g.everConfirmed) { recentlyGone.addLast(g to frame); stats.lifetime((frame - g.born).toInt()) }
        }
        while (recentlyGone.isNotEmpty() && frame - recentlyGone.first().second > SUSPECT_FRAMES) recentlyGone.removeFirst()

        for (j in obs.indices) if (free[j]) {
            val o = obs[j]
            val tr = Track(nextId++, CentreFilter.start(o.cx, o.cy, o.size, cfg.filter, cfg.imm, o.vx, o.vy), SizeFilter.start(o.w, o.h, cfg.filter), frame)
            tr.matched = j
            stats.births++
            record(tr, o)
            tr.origin = doubleArrayOf(o.cx, o.cy, o.size); tr.originN = 1; tr.pathAt = doubleArrayOf(o.cx, o.cy)
            tr.recent.addLast(doubleArrayOf(o.cx, o.cy, o.size))
            tr.verified = !cfg.verify
            tr.hits = max(1, o.priorHits)
            if (tr.hits >= cfg.minHits) confirm(tr)
            tracks += tr
        }

        val outs = ArrayList<TrackOut>(tracks.size)
        val anchored = ArrayList<Boolean>(tracks.size)
        val filters = HashMap<Int, Filters>()
        val blobMap = HashMap<Int, Int>()
        for (tr in tracks) {
            val m = tr.centre.mean()
            val s = tr.size
            val kb = toBirth(tr, m[0], m[1])
            var w = exp(s.logSize + s.logAspect / 2) / kb; var hh = exp(s.logSize - s.logAspect / 2) / kb
            // D-057: the detection's box (the whole object) while a named match is recent
            var bx = m[0]; var by = m[1]
            val db = tr.detBox
            val anchoredNow = cfg.detector && db != null && frame - tr.detFrame <= cfg.detBoxFrames
            tr.trail.addLast(timestampNs to doubleArrayOf(m[0], m[1], 1.0))
            while (tr.trail.size > TRAIL_FRAMES) tr.trail.removeFirst()
            val det = if (anchoredNow) doubleArrayOf(db[0], db[1], db[2], db[3], w, hh) else null
            if (anchoredNow) { bx += db[0]; by += db[1]; w = db[2]; hh = db[3] }
            anchored += anchoredNow
            val mo = Kinematics.of(m[0], m[1], m[2], m[3], s.rate, s.rateSigma, k, tr.radial, cfg.radial)
            tr.radial = mo.radial
            val seen = tr.matched >= 0 || tr in reMatch || tr.heldNow
            val blob = if (tr.matched >= 0) obs[tr.matched].hint else -1
            if (blob >= 0) blobMap[blob] = tr.id
            // D-055: not yet verified (has not really moved): tracked, but reported as tentative (not shown).
            val state = if (tr.verified) tr.state else TrackState.TENTATIVE
            outs += TrackOut(tr.id, state, seen, bx - w / 2, by - hh / 2, w, hh, m[2], m[3], m[4], tr.centre.turnProb,
                tr.hits, (frame - tr.born).toInt() + 1, tr.lostFrames, blob, mo, tr.heldNow)
            if (state != TrackState.TENTATIVE) filters[tr.id] = Filters(tr.centre.copy(), tr.size.copy(), tr.stabInv.copyOf(), det)
        }
        if (cfg.detector) hideParts(outs, anchored, filters)
        val ms = (System.nanoTime() - t0) / 1e6
        val tf = TrackFrame(timestampNs, width, height, k, outs, filters, blobMap, cfg.pathMs, ms)
        stats.onFrame(tf)
        latest = tf
        return tf
    }

    /** Recently deleted confirmed tracks (for the suspected-id-switch count). */
    private val recentlyGone = ArrayDeque<Pair<Track, Long>>()

    private fun confirm(tr: Track) {
        tr.state = TrackState.CONFIRMED
        if (!tr.everConfirmed) {
            tr.everConfirmed = true; stats.confirmed++
            // A new object right where a lost (or just deleted) one was last seen: probably the same object, not bridged.
            val c = tr.history.last()
            val suspect = tracks.any { it !== tr && it.state == TrackState.LOST && near(it.lastObs, c[1], c[2], imageSize(tr)) } ||
                recentlyGone.any { (g, _) -> near(g.lastObs, c[1], c[2], imageSize(tr)) }
            if (suspect) stats.suspectedSwitches++
        }
    }

    private fun near(b: DoubleArray, cx: Double, cy: Double, size: Double): Boolean {
        val s = max(size, sqrt(max(b[2] * b[3], 1e-6)))
        return hypot(b[0] + b[2] / 2 - cx, b[1] + b[3] / 2 - cy) <= SUSPECT_SIZES * s
    }

    private fun apply(tr: Track, o: Observation) {
        val wasLost = tr.lostFrames > 0
        if (tr.restart) {
            tr.centre = CentreFilter.start(o.cx, o.cy, o.size, cfg.filter, cfg.imm, o.vx, o.vy)
            tr.size = SizeFilter.start(o.w * toBirth(tr, o.cx, o.cy), o.h * toBirth(tr, o.cx, o.cy), cfg.filter)
            stats.restarts++
            tr.history.clear() // a direction across the jump means nothing
        } else if (wasLost && cfg.oru && tr.savedCentre != null && tr.gapDts.size >= 2) {
            reUpdate(tr, o); stats.reUpdates++
        } else {
            tr.centre.update(o.cx, o.cy, o.size)
            val k = toBirth(tr, o.cx, o.cy); tr.size.update(o.w * k, o.h * k)
        }
        if (wasLost) { stats.refound++; stats.refoundGap(tr.lostFrames) }
        tr.lostFrames = 0
        tr.hits = max(tr.hits + 1, o.priorHits)
        val b = tr.lastObs
        val step = hypot(o.cx - b[0] - b[2] / 2, o.cy - b[1] - b[3] / 2)
        // not yet verified: a restart, or a jump of over a size after a gap (another blob, not the same thing having
        // moved), starts the verification again
        if (!tr.verified && (tr.restart || (wasLost && step > cfg.verifyJumpSizes * o.size))) {
            tr.origin = doubleArrayOf(o.cx, o.cy, o.size); tr.originN = 1; tr.pathLen = 0.0; tr.recent.clear()
            tr.pathAt = doubleArrayOf(o.cx, o.cy)
        } else {
            if (tr.originN < cfg.verifyWindow) {
                val n = tr.originN.toDouble()
                tr.origin = doubleArrayOf((tr.origin[0] * n + o.cx) / (n + 1), (tr.origin[1] * n + o.cy) / (n + 1), (tr.origin[2] * n + o.size) / (n + 1))
                tr.originN++
            }
        }
        tr.recent.addLast(doubleArrayOf(o.cx, o.cy, o.size))
        while (tr.recent.size > cfg.verifyWindow) tr.recent.removeFirst()
        if (!tr.verified) {
            val m = recentMean(tr)
            val d = hypot(m[0] - tr.pathAt[0], m[1] - tr.pathAt[1])
            if (d >= chord(m[2])) { tr.pathLen += d; tr.pathAt = doubleArrayOf(m[0], m[1]) }
        }
        record(tr, o)
        verify(tr, o)
        if (tr.state == TrackState.LOST) tr.state = TrackState.CONFIRMED
        else if (tr.state == TrackState.TENTATIVE && tr.hits >= cfg.minHits) confirm(tr)
    }

    private fun record(tr: Track, o: Observation) {
        if (o.hint >= 0) for (other in tracks) if (other !== tr && other.lastHint == o.hint) other.lastHint = -1
        tr.lastHint = o.hint
        tr.lastObs = doubleArrayOf(o.x, o.y, o.w, o.h)
        tr.history.addLast(doubleArrayOf(frame.toDouble(), o.cx, o.cy))
        while (tr.history.size > cfg.deltaT + 1) tr.history.removeFirst()
        tr.savedCentre = tr.centre.copy(); tr.savedSize = tr.size.copy()
        tr.gapDts.clear()
    }

    /**
     * OC-SORT ORU: from the state at the last observation, update along a straight virtual path to [o]. The virtual
     * boxes are spaced by time (OC-SORT spaces them by frame, its frames being evenly spaced; a dropped frame here
     * would bend the path and skew the speed).
     */
    private fun reUpdate(tr: Track, o: Observation) {
        val c = tr.savedCentre!!.copy(); val s = tr.savedSize!!.copy()
        val g = tr.gapDts.size
        val a = tr.lastObs
        val total = tr.gapDts.sum()
        var elapsed = 0.0
        for (i in 1 until g) {
            val dt = tr.gapDts[i - 1]
            elapsed += dt
            val f = if (total > 0) elapsed / total else i.toDouble() / g
            c.predict(dt, s.size); s.predict(dt)
            val w = a[2] + f * (o.w - a[2]); val h = a[3] + f * (o.h - a[3])
            val cx = a[0] + a[2] / 2 + f * (o.cx - a[0] - a[2] / 2); val cy = a[1] + a[3] / 2 + f * (o.cy - a[1] - a[3] / 2)
            c.update(cx, cy, sqrt(w * h))
            val k = toBirth(tr, cx, cy); s.update(w * k, h * k)
        }
        val dt = tr.gapDts[g - 1]
        c.predict(dt, s.size); s.predict(dt)
        c.update(o.cx, o.cy, o.size)
        val k = toBirth(tr, o.cx, o.cy); s.update(o.w * k, o.h * k)
        tr.centre = c; tr.size = s
    }

    private fun warp(tr: Track, h: DoubleArray) {
        tr.centre.warp(h)
        tr.savedCentre?.warp(h)
        val b = tr.lastObs
        val (u, v) = BlobAssociator.apply(h, b[0] + b[2] / 2, b[1] + b[3] / 2)
        val sc = sqrt(abs(jacDet(h, b[0] + b[2] / 2, b[1] + b[3] / 2)))
        val w = b[2] * sc; val hh = b[3] * sc
        tr.lastObs = doubleArrayOf(u - w / 2, v - hh / 2, w, hh)
        for (p in tr.history) { val (x, y) = BlobAssociator.apply(h, p[1], p[2]); p[1] = x; p[2] = y }
        val o = tr.origin
        val (ox, oy) = BlobAssociator.apply(h, o[0], o[1])
        tr.origin = doubleArrayOf(ox, oy, o[2] * sqrt(abs(jacDet(h, o[0], o[1]))))
        val (px, py) = BlobAssociator.apply(h, tr.pathAt[0], tr.pathAt[1]); tr.pathAt = doubleArrayOf(px, py)
        for (r in tr.recent) {
            val sr = sqrt(abs(jacDet(h, r[0], r[1])))
            val (rx, ry) = BlobAssociator.apply(h, r[0], r[1]); r[0] = rx; r[1] = ry; r[2] *= sr
        }
        tr.templateScale *= sc
        val (ax, ay) = BlobAssociator.apply(h, tr.anchorAt[0], tr.anchorAt[1])
        tr.anchorScale *= sqrt(abs(jacDet(h, tr.anchorAt[0], tr.anchorAt[1])))
        tr.anchorAt = doubleArrayOf(ax, ay)
    }

    /** D-055: has the track really moved (see [TrackerConfig.verify])? */
    private fun verify(tr: Track, o: Observation) {
        if (tr.verified) return
        // averaged ends (its first and last minHits boxes): a box jittering in place does not reach the distance by chance
        val (cx, cy, cs) = recentMean(tr)
        val net = hypot(cx - tr.origin[0], cy - tr.origin[1])
        val s = max(tr.origin[2], cs)
        val moved = tr.hits >= cfg.minHits && net >= max(cfg.minMovePx, cfg.moveSizes * s) && net >= cfg.minStraightness * (tr.pathLen + hypot(cx - tr.pathAt[0], cy - tr.pathAt[1]))
        // straight towards or away from the camera: the size changed a lot, or its scale rate is significant (the
        // radial flag, Kinematics), sustained over twice the confirmation hits
        val ratio = abs(ln(cs / max(tr.origin[2], 1e-6)))
        val grew = tr.hits >= 2 * cfg.minHits && (ratio >= ln(cfg.approachRatio) ||
            (tr.radial != Radial.LATERAL && ratio >= ln(cfg.approachRatio) / 4 && scaleSure(tr, cs >= tr.origin[2])))
        if (moved || grew) { tr.verified = true; stats.verified++; if (!moved) stats.verifiedByScale++ }
    }

    /** Mean centre and size of its last [TrackerConfig.verifyWindow] boxes. */
    private fun recentMean(tr: Track): DoubleArray {
        val n = tr.recent.size.toDouble()
        return doubleArrayOf(tr.recent.sumOf { it[0] } / n, tr.recent.sumOf { it[1] } / n, tr.recent.sumOf { it[2] } / n)
    }

    /** Shortest chord of the verification path: half the minimum move, or 0.1 size (D-055). */
    private fun chord(size: Double) = max(cfg.minMovePx / 2, 0.1 * size)

    /**
     * D-055: its size filter's scale rate, now, is [verifyRateSigmas] standard deviations from 0 (and at least the radial
     * flag's minimum rate), in the direction its size went ([grows]): the radial flag alone has hysteresis and a 2 σ entry,
     * which a long track of a box whose size jitters reaches by chance.
     */
    private fun scaleSure(tr: Track, grows: Boolean): Boolean {
        val r = if (grows) tr.size.rate else -tr.size.rate
        return r >= max(cfg.radial.rateMin, cfg.verifyRateSigmas * tr.size.rateSigma)
    }

    /** D-055: the track's look from its filtered box this frame, if enough of the box is motion (else the old look stays). */
    private fun takeTemplate(tr: Track, img: ByteArray?, mask: ByteArray?, w: Int, h: Int) {
        if (img == null || tr.state == TrackState.TENTATIVE) return
        val b = predBox(tr)
        if (mask != null && mask.size == w * h) {
            val x0 = max(0, b[0].toInt()); val y0 = max(0, b[1].toInt())
            val x1 = min(w - 1, (b[0] + b[2]).toInt()); val y1 = min(h - 1, (b[1] + b[3]).toInt())
            var on = 0; var all = 0
            for (y in y0..y1) for (x in x0..x1) { all++; if (mask[y * w + x] != 0.toByte()) on++ }
            if (all == 0 || on < cfg.templateMinMotion * all) return
        }
        val t = Template.of(img, w, h, b[0], b[1], b[2], b[3]) ?: return
        tr.template = t; tr.templateScale = 1.0; tr.lookSeen = false
        tr.heldMoving = 0
        val cx = b[0] + b[2] / 2; val cy = b[1] + b[3] / 2
        val a = tr.anchor
        if (a == null) { tr.anchor = t; tr.anchorAt = doubleArrayOf(cx, cy); tr.anchorScale = 1.0; return }
        if (hypot(cx - tr.anchorAt[0], cy - tr.anchorAt[1]) < max(cfg.minMovePx, cfg.lookMoveSizes * sqrt(b[2] * b[3]))) return
        // the earlier look: here now (it moved with the box), and no longer where it was
        val aw = a.boxW * tr.anchorScale; val ah = a.boxH * tr.anchorScale
        val here = a.find(img, w, h, cx, cy, max(cfg.holdMinRadiusPx, 0.15 * sqrt(aw * ah)), tr.anchorScale)?.ncc ?: -1.0
        val there = a.ncc(img, w, h, tr.anchorAt[0], tr.anchorAt[1], aw, ah) ?: -1.0
        val ok = here >= cfg.lookMinHere && here - there >= cfg.lookMargin
        if (ok) stats.lookPassed++ else stats.lookFailed++
        tr.lookOk = ok
        tr.anchor = t; tr.anchorAt = doubleArrayOf(cx, cy); tr.anchorScale = 1.0
    }

    /**
     * D-055: look for a verified track no motion box matched, by its look, around its prediction and its last box. Found:
     * observed there at its template's size (the object stopped, or its motion was missed this frame). True if found.
     */
    private fun hold(tr: Track, img: ByteArray, w: Int, h: Int): Boolean {
        val pending = tr.detPending.also { tr.detPending = null }
        if (!tr.verified || tr.state == TrackState.TENTATIVE) return false
        // D-057: passes looked here and saw nothing: not an object (a box over background), let it go
        if (cfg.detector && tr.detMiss >= cfg.detVetoPasses) { stats.detectorVetoes++; return false }
        val t = tr.template ?: return pending != null && cfg.detector && holdAtDetection(tr, pending, img, w, h)
        if (cfg.lookCheck && !tr.lookOk && !tr.lookSeen) return pending != null && cfg.detector && holdAtDetection(tr, pending, img, w, h)
        val size = imageSize(tr)
        val b = tr.lastObs
        // stopped: at its last box
        val still = t.find(img, w, h, b[0] + b[2] / 2, b[1] + b[3] / 2, max(cfg.holdMinRadiusPx, cfg.holdStillSizes * size), tr.templateScale)
        var best = still?.takeIf { it.ncc >= cfg.holdMinNcc }
        if (best != null) tr.heldMoving = 0
        else if (tr.heldMoving < cfg.holdMaxMovingFrames) {
            // still moving, its motion missed: near its prediction
            val m = tr.centre.mean()
            best = t.find(img, w, h, m[0], m[1], max(cfg.holdMinRadiusPx, cfg.holdRadiusSizes * size), tr.templateScale)?.takeIf { it.ncc >= cfg.holdMinNcc }
            if (best != null) tr.heldMoving++
        }
        if (best == null) {
            if (pending != null && cfg.detector && holdAtDetection(tr, pending, img, w, h)) return true
            stats.holdMisses++; return false
        }
        val bw = t.boxW * tr.templateScale; val bh = t.boxH * tr.templateScale
        val wasLost = tr.lostFrames > 0
        // stopped (not just slow): its velocity goes, so the box stays on it
        if (hypot(best.cx - b[0] - b[2] / 2, best.cy - b[1] - b[3] / 2) <= max(1.0, 0.05 * size)) tr.centre.settle(cfg.holdSettle)
        tr.centre.update(best.cx, best.cy, sqrt(bw * bh))
        val k = toBirth(tr, best.cx, best.cy); tr.size.update(bw * k, bh * k)
        if (wasLost) stats.refoundByLook++
        tr.lostFrames = 0
        if (tr.state == TrackState.LOST) tr.state = TrackState.CONFIRMED
        tr.lastObs = doubleArrayOf(best.cx - bw / 2, best.cy - bh / 2, bw, bh)
        tr.history.addLast(doubleArrayOf(frame.toDouble(), best.cx, best.cy))
        while (tr.history.size > cfg.deltaT + 1) tr.history.removeFirst()
        tr.savedCentre = tr.centre.copy(); tr.savedSize = tr.size.copy()
        tr.gapDts.clear()
        tr.heldNow = true; stats.heldFrames++
        return true
    }

    /**
     * D-057: a shown track whose centre is inside another shown track's detection box (the whole object), that is less
     * than [TrackerConfig.partMaxArea] of it and has no detection box of its own (or the same one: IoU ≥ 0.5, and it is
     * the younger) is a moving part of that object (a foot, a wheel): reported as tentative (not drawn, not captured on
     * its own). It is still tracked, and shown again once it is outside (an object of its own passing by).
     */
    private fun hideParts(outs: MutableList<TrackOut>, anchored: List<Boolean>, filters: MutableMap<Int, Filters>) {
        val wholes = outs.indices.filter { anchored[it] && outs[it].state != TrackState.TENTATIVE }
        if (wholes.isEmpty()) return
        for (i in outs.indices) {
            val b = outs[i]
            if (b.state == TrackState.TENTATIVE) continue
            val whole = wholes.firstOrNull { j ->
                val a = outs[j]
                j != i && b.cx in a.x..(a.x + a.w) && b.cy in a.y..(a.y + a.h) && b.w * b.h < cfg.partMaxArea * a.w * a.h &&
                    (!anchored[i] || (iouBox(a, b) >= 0.5 && b.ageFrames < a.ageFrames))
            } ?: continue
            outs[i] = b.copy(state = TrackState.TENTATIVE, partOf = outs[whole].id); filters.remove(b.id)
            stats.partsHidden++
        }
    }

    private fun iouBox(a: TrackOut, b: TrackOut): Double {
        val ix = min(a.x + a.w, b.x + b.w) - max(a.x, b.x); val iy = min(a.y + a.h, b.y + b.h) - max(a.y, b.y)
        if (ix <= 0 || iy <= 0) return 0.0
        return ix * iy / (a.w * a.h + b.w * b.h - ix * iy)
    }

    /**
     * D-057: observe [tr] where the newest detection pass saw it: its prediction moved by [by] (the pass's correction of
     * its centre, [Track.detPending]), its size unchanged (sizes stay those of its motion box; the detection's is shown).
     */
    private fun holdAtDetection(tr: Track, by: DoubleArray, img: ByteArray, w: Int, h: Int): Boolean {
        val size = imageSize(tr)
        val m = tr.centre.mean()
        val cx = m[0] + by[0]; val cy = m[1] + by[1]
        // the detection must be where the track can be (not a neighbour's)
        if (hypot(cx - m[0], cy - m[1]) > max(cfg.holdMinRadiusPx, cfg.holdRadiusSizes * size)) return false
        val b = tr.lastObs
        if (hypot(cx - b[0] - b[2] / 2, cy - b[1] - b[3] / 2) <= max(1.0, 0.05 * size)) tr.centre.settle(cfg.holdSettle)
        tr.centre.update(cx, cy, size)
        val wasLost = tr.lostFrames > 0
        if (wasLost) stats.refoundByLook++
        tr.lostFrames = 0
        if (tr.state == TrackState.LOST) tr.state = TrackState.CONFIRMED
        tr.lastObs = doubleArrayOf(cx - b[2] / 2, cy - b[3] / 2, b[2], b[3])
        tr.history.addLast(doubleArrayOf(frame.toDouble(), cx, cy))
        while (tr.history.size > cfg.deltaT + 1) tr.history.removeFirst()
        tr.savedCentre = tr.centre.copy(); tr.savedSize = tr.size.copy()
        tr.gapDts.clear()
        // its look now (it turned round, or its motion box was mostly background): holds it until the next pass
        // (only if it cannot have moved far since the frame the pass looked at: a late answer says nothing about a fast car's place now)
        val sinceS = if (tr.detAtNs == DetectorLook.NOW) 0.0 else (lastT - tr.detAtNs) / 1e9
        if (hypot(m[2], m[3]) * sinceS <= cfg.holdStillSizes * size) Template.of(img, w, h, tr.lastObs[0], tr.lastObs[1], tr.lastObs[2], tr.lastObs[3])?.let { tr.template = it; tr.templateScale = 1.0; tr.heldMoving = 0; tr.lookSeen = true }
        tr.heldNow = true; stats.heldFrames++; stats.heldByDetector++
        return true
    }

    /** Length scale from the current image to the track's birth view at ([x], [y]). */
    private fun toBirth(tr: Track, x: Double, y: Double) = sqrt(abs(jacDet(tr.stabInv, x, y)))

    private fun jacDet(h: DoubleArray, x: Double, y: Double): Double {
        val wz = h[6] * x + h[7] * y + h[8]
        val u = (h[0] * x + h[1] * y + h[2]) / wz; val v = (h[3] * x + h[4] * y + h[5]) / wz
        return ((h[0] - u * h[6]) * (h[4] - v * h[7]) - (h[1] - u * h[7]) * (h[3] - v * h[6])) / (wz * wz)
    }

    private fun predBox(tr: Track): DoubleArray {
        val m = tr.centre.mean(); val s = tr.size
        val k = toBirth(tr, m[0], m[1])
        val w = exp(s.logSize + s.logAspect / 2) / k; val h = exp(s.logSize - s.logAspect / 2) / k
        return doubleArrayOf(m[0] - w / 2, m[1] - h / 2, w, h)
    }

    /** Size of the track in the current image (px). */
    private fun imageSize(tr: Track): Double { val m = tr.centre.mean(); return tr.size.size / toBirth(tr, m[0], m[1]) }

    private fun iou(b: DoubleArray, o: Observation) = BlobAssociator.iou(o.x, o.y, o.w, o.h, b)

    private fun mahal(tr: Track, o: Observation): Double {
        val m = tr.centre.mean()
        return SmallMat.mahalanobis2(o.cx - m[0], o.cy - m[1], tr.centre.innovationCov(o.size))
    }

    private fun scaleOk(tr: Track, o: Observation) = abs(ln(o.size / imageSize(tr))) <= ln(cfg.maxScaleRatio)

    /** OC-SORT's k_previous_obs: the observation [deltaT] frames before [from] (else deltaT − 1, ...); null if none. */
    private fun obsBack(tr: Track, from: Long): DoubleArray? {
        for (d in cfg.deltaT downTo 1) tr.history.firstOrNull { it[0].toLong() == from - d }?.let { return it }
        return null
    }

    /**
     * OC-SORT OCM: λ·(π/2 − |Δθ|)/π between the track's observed direction (an observation up to [TrackerConfig.deltaT]
     * frames before the last one → the last one) and the direction from an observation [TrackerConfig.deltaT] frames
     * back (else the last one) to the candidate [o]. Directions shorter than [TrackerConfig.minDirSizes] sizes are noise
     * (a still object) and add nothing.
     */
    private fun direction(tr: Track, o: Observation): Double {
        if (!cfg.ocm || tr.history.size < 2) return 0.0
        val last = tr.history.last()
        val start = obsBack(tr, last[0].toLong()) ?: return 0.0
        val k = obsBack(tr, frame) ?: last
        val tx = last[1] - start[1]; val ty = last[2] - start[2]
        val ix = o.cx - k[1]; val iy = o.cy - k[2]
        val minLen = cfg.minDirSizes * imageSize(tr)
        val nt = hypot(tx, ty); val ni = hypot(ix, iy)
        if (nt < minLen || ni < minLen) return 0.0
        val cosA = ((tx * ix + ty * iy) / (nt * ni)).coerceIn(-1.0, 1.0)
        return cfg.inertia * (PI / 2 - acos(cosA)) / PI
    }

    private fun assign(ts: List<Track>, obs: List<Observation>, free: BooleanArray, recovery: Boolean) {
        val cols = obs.indices.filter { free[it] }
        if (ts.isEmpty() || cols.isEmpty()) return
        val cost = Array(ts.size) { DoubleArray(cols.size) { NO } }
        for ((i, tr) in ts.withIndex()) for ((jj, j) in cols.withIndex()) {
            val o = obs[j]
            if (!scaleOk(tr, o)) continue
            if (recovery) {
                val b = tr.lastObs
                val ov = iou(b, o)
                val d = hypot(b[0] + b[2] / 2 - o.cx, b[1] + b[3] / 2 - o.cy) / max(o.size, sqrt(max(b[2] * b[3], 1e-6)))
                if (ov < cfg.iouThreshold && d > OCR_NEAR_SIZES) continue
                cost[i][jj] = 2 - ov - (1 - min(d, 1.0))
            } else {
                val ov = iou(predBox(tr), o)
                val d2 = mahal(tr, o)
                if (ov < cfg.iouThreshold && d2 > cfg.gateChi2) continue
                cost[i][jj] = 3 - ov - max(0.0, 1 - d2 / cfg.gateChi2) - direction(tr, o)
            }
        }
        val a = BlobAssociator.hungarian(cost)
        for ((i, jj) in a.withIndex()) {
            if (jj < 0 || cost[i][jj] >= NO) continue
            val j = cols[jj]
            ts[i].matched = j; free[j] = false
            if (recovery) stats.ocrMatches++ else stats.gateMatches++
        }
    }

    private companion object {
        const val NO = 1e6
        /** OCR also takes a box whose centre is within this many sizes of the last observation (small boxes have little IoU). */
        const val OCR_NEAR_SIZES = 0.5
        /** Suspected switch: a new track within this many sizes of a lost or just-deleted track's last box ... */
        const val SUSPECT_SIZES = 1.5
        /** ... deleted at most this many frames ago. */
        const val SUSPECT_FRAMES = 15L
        /** D-057: frames a detection pass may take (2 s at 30 fps) for its box still to be compared with the track. */
        const val TRAIL_FRAMES = 60
    }
}
