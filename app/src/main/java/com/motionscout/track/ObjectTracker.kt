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
     * view because of the zoom, not gone: it is neither deleted as "left" nor aged, for at most this many frames in a row.
     */
    val maxOffViewFrames: Int = 180,
    /** D-066: ... outside: less than this share of its box is in the zoomed picture. Its time away does not count as time lost. */
    val offViewShare: Double = 0.7,
    /** D-066: a box cut by the edge of the zoomed picture belongs to the track whose box, cut the same way, it overlaps this much; its size stays. 0: off. */
    val cutMinIou: Double = 0.4,
    /** ... if at least this share of it is in the picture. */
    val cutMinShare: Double = 0.2,
    /** Frames further apart than this (s) restart tracking (the camera may have moved anywhere). */
    val maxGapS: Double = 1.0,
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
    /** D-061: longest time (s) a track is held by its look alone, without a measured box; null: no limit. */
    val holdMaxS: Double? = null,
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
    /** D-059: a confirmed track unseen this long (s) is deleted, instead of [maxLostFrames] (updates that are not every frame); null: frames. */
    val maxLostS: Double? = null,
    /**
     * D-061: a confirmed track unseen up to this long (s) is found again by a new box nothing else explains, where its
     * walk before it went behind something leads ([ObjectTracker.refind]); 0: off. The filters cannot do that: a box that
     * a pole covers from one side shrinks and stops, and they take it for the thing slowing down.
     */
    val refindS: Double = 0.0,
    /** ... at most this many of its sizes off along its way, plus this share of the way it should have come; ... */
    val refindAlong: Double = 0.6,
    val refindWay: Double = 0.45,
    /** ... this many sizes off across it, and as tall as before up to this factor. */
    val refindAcross: Double = 0.4,
    val refindHeight: Double = 1.35,
    /** ... its way and height taken from boxes in which neither its width nor its height was cut. */
    val refindWhole: Boolean = true,
    /**
     * D-064: ... also when a new track took that box, as long as it is not older than this (s), began after the lost one was last seen and was too
     * small then to be them: what comes out from behind something is a sliver first, which fits nobody, and starts a track of its own. (Whoever was
     * whole at once was compared then; to do it again takes other people's numbers in a crowd.) 0: off.
     */
    val refindYoungS: Double = 0.5,
    /**
     * D-061: a weak detection finds a lost track again only if it is at least this share as tall as the thing was before
     * something covered it: somebody who went behind a pillar shrinks to a sliver, and that fits any small dark thing behind.
     */
    val reacquireHeight: Double = 0.7,
    /** D-061: a lost box keeps its size (it was often shrinking because something covered it), as ByteTrack and BoT-SORT do. */
    val lostKeepsSize: Boolean = true,
    /**
     * D-061: two of a kind met (their boxes touched) and are apart again: if over the next [swapLooks] passes in which
     * both are seen alone each looks more like what the other was before, together by [swapMargin], they swapped numbers
     * and get their own back; 0 looks: off. (The look as part of the matching itself was tried: more switches, not fewer.)
     */
    val swapLooks: Int = 0,
    val swapMargin: Double = 0.1,
    /** D-062: with [hold] off: how much the picture still looks like a track that was missed is measured ([lookOf]), nothing else. */
    val lookAtMiss: Boolean = false,
    /**
     * D-063: an object not found for over [LOST_FRAMES] updates is matched by its look too, when that look has colour
     * ([BodyLook]): this much cost per unlikeness (0..1). In grey, or for objects seen just before, it gained nothing.
     */
    val lostLook: Double = 0.0,
    /** D-063: ... and what comes out from behind something ([refindS]) looks at least this much like it in colour. */
    val refindLook: Double = 0.0,
    /**
     * D-064: who is who, by the network's look ([WhoLook]): a box that looks less like a track than the track usually looks like
     * itself (cosine, over [whoSlack]) costs this much per unit in the matching, once it was looked at [whoLooks] times; ... and what comes out from behind something is at least this much like it (cosine); 0: off.
     */
    val whoCost: Double = 4.0,
    val whoSlack: Double = 0.05,
    val whoLooks: Int = 3,
    val whoBack: Double = 0.6,
    /** D-064: a lost object is kept at most this long (s) for each time it was seen; 0: off. */
    val keepPerHit: Double = 0.0,
    /** ... a look is learned while it is at least this much like the ones before (cosine); */
    val whoKeep: Double = 0.5,
    /** ... and this much while it is close to somebody else; */
    val whoKeepMet: Double = 0.7,
    /** ... two that met swapped numbers when each looks more like the other did before: by at least a quarter of this at every look, by this in all over 2 and more; 0: off. */
    val whoSwap: Double = 0.6,
)

/**
 * One measured box for the tracker, work px, top-left + size. [hint]: the Phase 2 blob id (−1: none); [priorHits]: its
 * Phase 2 sightings; [vx], [vy]: its own motion measured by Phase 2 (px/s; NaN: none), the start velocity of a new track.
 */
class Observation(val x: Double, val y: Double, val w: Double, val h: Double, val hint: Int = -1, val priorHits: Int = 0,
                  val vx: Double = Double.NaN, val vy: Double = Double.NaN,
                  /** D-059: what it is (a person never becomes a car: only equal kinds match); −1: unknown, matches any. */
                  val kind: Int = -1,
                  /** D-059: may start a track (false: only continue one). */
                  val mayStart: Boolean = true,
                  /** D-061: its look ([BodyLook]), and whether nothing else of its kind touches it (only then is the look its own). */
                  val look: FloatArray? = null, val alone: Boolean = true,
                  /** D-064: who it is ([WhoLook]: unit length); null: not looked at. */
                  val who: FloatArray? = null,
                  /** D-064: nothing of its kind in front of it covers much of it (only then is [who] its own). */
                  val clear: Boolean = true) {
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
    /** Reported tentative as a moving part of this track's object ([TrackingStage]); −1: none. */
    val partOf: Int = -1,
    /** D-059: how far it has come from where it started (px, moved with the camera): the proof an unknown mover needs. */
    val travelPx: Double = 0.0,
    /** D-059: its box is the detector's whole object, not a moving region. */
    val whole: Boolean = false,
    /** D-059: time since it was last found (s). */
    val unseenS: Double = 0.0,
    /** D-066: out of the picture because the camera is zoomed in on something else; it is carried on and comes back with the survey view. */
    val away: Boolean = false,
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
 */
class Filters(val centre: CentreFilter, val size: SizeFilter, private val stabInv: DoubleArray) {
    /** D-059: the same filters [dt] s later, seen after the camera moved by [h] (positions) and [hSize] (sizes); null: it did not move. */
    fun carried(dt: Double, h: DoubleArray?, hSize: DoubleArray?): Filters {
        val c = centre.copy(); val s = size.copy()
        val m0 = c.mean()
        if (dt > 0) { c.predict(dt, s.size / toBirth(m0[0], m0[1])); s.predict(dt) }
        if (h != null) c.warp(h)
        val back = hSize?.let { SmallMat.inv(it, 3) }
        return Filters(c, s, if (back == null) stabInv else SmallMat.mul(stabInv, back, 3, 3, 3))
    }

    /** The filtered box now [x, y, w, h]. */
    fun box(): DoubleArray {
        val m = centre.mean(); val kb = toBirth(m[0], m[1])
        val w = exp(size.logSize + size.logAspect / 2) / kb; val h = exp(size.logSize - size.logAspect / 2) / kb
        return doubleArrayOf(m[0] - w / 2, m[1] - h / 2, w, h)
    }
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

    internal fun filtersOf(id: Int): Filters? = filters[id]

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
        val cov = listOf(pc[0], pc[1], 0.0, 0.0, pc[n], pc[n + 1], 0.0, 0.0, 0.0, 0.0, ww, wh, 0.0, 0.0, wh, hh)
        return PredictedBox(m[0], m[1], w, h, cov)
    }

    /** Predicted centres at the configured look-ahead times (the overlay's path dots). */
    fun path(id: Int): List<PredictedBox> = pathMs.mapNotNull { predict(id, it.toDouble()) }
}

/** Track numbers of one session, never used twice (D-059: one source for all trackers). */
class TrackIds { private var n = 0; @Synchronized fun next() = ++n }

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
class ObjectTracker(
    val cfg: TrackerConfig = TrackerConfig(),
    /** Where new track numbers come from (shared by the motion and the object tracker, D-059). */
    private val ids: TrackIds = TrackIds(),
) {
    /** D-064: which way is up in the picture (the phone's frames lie on their side). */
    var up: Up = Up.UPRIGHT

    private class Track(
        var id: Int,
        var centre: CentreFilter,
        var size: SizeFilter,
        val born: Long,
    ) {
        var state = TrackState.TENTATIVE
        /** D-059: what it is ([Observation.kind]). */
        var kind = -1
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
        /** D-061: its observed boxes of the last [WALK_S] seconds [time, cx, cy, w, h], moved with the camera. */
        val walk = ArrayDeque<DoubleArray>()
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
        /** Frames in a row held away from the last box (moving). */
        var heldMoving = 0
        /** D-061: time (s) held by its look since the last measured box, and how well that look matched the last time it was needed (null: not looked). */
        var heldS = 0.0
        var look: Double? = null
        /** D-056, D-066: frames in a row and time (s) out of the zoomed view; is it now? */
        var offView = 0; var awayS = 0.0; var away = false
        /** D-061: what it looks like (mean over the passes in which it was seen alone), over how many. */
        var body: FloatArray? = null
        var bodyN = 0
        /** D-066: the look learned in the survey view, while the camera is zoomed in (another lens may show other colours). */
        var surveyBody: FloatArray? = null; var surveyBodyN = 0
        /** D-064: who it is: the mean of the network's looks at it alone, over how many. */
        var who: FloatArray? = null; var whoN = 0; var whoSelf = 0.0
        /** Tracks of its kind it touched, since when it has been apart from them again: the summed evidence for a swap and its looks. */
        val met = HashMap<Track, DoubleArray>()
    }

    private var tracks = ArrayList<Track>()
    private var frame = 0L
    private var lastT = Long.MIN_VALUE
    val stats = TrackStats()

    @Volatile var latest: TrackFrame? = null; private set

    /** A new camera segment: tracks and the recently-deleted list (boxes of the old view) go. Ids keep counting. */
    fun reset() { tracks.clear(); recentlyGone.clear(); lastT = Long.MIN_VALUE }

    /** D-063: keeps only the grey part of the learned looks; the next look in colour starts them anew. */
    fun forgetColour() { for (t in tracks) t.body?.takeIf { it.size > 2 * BodyLook.LEVELS }?.let { t.body = it.copyOf(2 * BodyLook.LEVELS) } }

    /** D-066: the camera zooms in: what was learned of everybody's look in the survey view is put aside. */
    fun asideLooks() { for (t in tracks) { t.surveyBody = t.body?.copyOf(); t.surveyBodyN = t.bodyN }; forgetColour() }

    /** D-066: back in the survey view, through the same lens: so is what was learned there. */
    fun backLooks() { forgetColour(); for (t in tracks) { t.surveyBody?.let { t.body = it; t.bodyN = t.surveyBodyN }; t.surveyBody = null } }

    /** D-061: pairs of tracks that got their numbers back in the last update ([TrackerConfig.swapLooks]). */
    var swapped: List<Pair<Int, Int>> = emptyList(); private set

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
               zoomedIn: Boolean = false,
               /** D-059: the part of the picture the boxes were looked for in (x0, y0, x1, y1); tracks not wholly in it are neither missed nor aged. Null: all of it. */
               covered: DoubleArray? = null,
               /** D-061: can this pass see things of this size (larger side, px)? A track it cannot see is neither missed nor aged. Null: all. */
               sees: ((Double) -> Boolean)? = null,
               /** D-064: where a track no box matched still is (its centre), known by other means than a box; null: not known. */
               there: ((Int, List<DoubleArray>) -> DoubleArray?)? = null,
               /** D-066: how much of the time since the last update the camera gave no pictures (s): it moves things on, but nobody was lost in it. */
               pausedS: Double = 0.0): TrackFrame {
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
            if (hm != null) warp(tr, hm)
            tr.centre.predict(dt, imageSize(tr)); if (cfg.lostKeepsSize && tr.lostFrames > 0) tr.size.settle(); tr.size.predict(dt)
            tr.gapDts += dt; tr.awayS += min(dt, pausedS)
            tr.matched = -1; tr.restart = false; tr.heldNow = false; tr.away = false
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
        // (0b) D-066: zoomed in: boxes cut by the picture's edge
        val whole = if (zoomedIn && cfg.cutMinIou > 0) cutByView(obs, free, width.toDouble(), height.toDouble()) else emptyMap()
        // (1) Hungarian over the camera-compensated predictions.
        val near = tracks.filter { tr -> (cfg.refindS <= 0 || gap(tr) <= (cfg.maxLostS ?: Double.MAX_VALUE)) && !brief(tr) }
        assign(near.filter { it.matched < 0 }, obs, free, recovery = false)
        // (2) OCR: leftover tracks' last observations.
        if (cfg.ocr) assign(near.filter { it.matched < 0 && it.hits > 0 }, obs, free, recovery = true)
        val back = if (cfg.refindS > 0) refind(obs, free) else emptyMap()
        // (3) Phase 6 review (D-049): [reacquire] boxes (right after a lens switch or zoom step: Phase 2's candidates,
        // not yet confirmed by it) may re-find a confirmed track carried across the switch. Strict: overlap with the
        // prediction and a plausible size; they never start a track.
        val reMatch = HashMap<Track, Observation>()
        if (reacquire.isNotEmpty()) {
            val freeR = BooleanArray(reacquire.size) { true }
            for (tr in tracks.filter { it.matched < 0 && it.state != TrackState.TENTATIVE }.sortedByDescending { it.hits }) {
                val pb = predBox(tr); val least = if (tr.lostFrames > 0) cfg.reacquireHeight * most(tr, tall) else 0.0
                var best = -1; var bestIou = cfg.reacquireMinIou
                for (j in reacquire.indices) if (freeR[j] && up.tall(reacquire[j].w, reacquire[j].h) >= least) {
                    val u = iou(pb, reacquire[j])
                    if (u >= bestIou && scaleOk(tr, reacquire[j]) && kindOk(tr, reacquire[j])) { best = j; bestIou = u }
                }
                if (best >= 0) { freeR[best] = false; reMatch[tr] = reacquire[best]; stats.reacquired++ }
            }
        }

        // what the weak boxes were given to is no longer to be had
        val taken = if (there == null) emptyList() else reMatch.values.map { doubleArrayOf(it.x, it.y, it.w, it.h) }
        val gone = ArrayList<Track>()
        val img = image?.takeIf { (cfg.hold || cfg.lookAtMiss) && it.size == width * height }
        for (tr in tracks) {
            if (tr.matched >= 0) { apply(tr, whole[tr] ?: back[tr] ?: obs[tr.matched]); takeTemplate(tr, img, mask, width, height); continue }
            val ro = reMatch[tr]
            if (ro != null) { apply(tr, ro); continue }
            // D-056, D-066: out of the zoomed view: put aside as it is until the camera is back at survey zoom
            if (zoomedIn && tr.offView < cfg.maxOffViewFrames && inPicture(tr, width, height) < cfg.offViewShare) { putAside(tr); tr.awayS += dt - min(dt, pausedS); stats.keptOffView++; continue }
            if (there != null && tr.state != TrackState.TENTATIVE) { val c = there(tr.id, taken); if (c != null) { stay(tr, c); continue } }
            if (img != null && cfg.hold) { if (hold(tr, img, width, height, dt)) continue } else if (img != null) tr.look = lookAt(tr, img, width, height)
            // D-062: only in the part all of it lies in could it have been found
            if (covered != null) { val b = predBox(tr); if (max(b[0], 0.0) < covered[0] || max(b[1], 0.0) < covered[1] || min(b[0] + b[2], width.toDouble()) > covered[2] || min(b[1] + b[3], height.toDouble()) > covered[3]) continue }
            if (sees != null && gap(tr) <= (cfg.maxLostS ?: Double.MAX_VALUE)) { val b = predBox(tr); if (!sees(max(b[2], b[3]))) continue }
            when (tr.state) {
                TrackState.TENTATIVE -> { gone += tr; stats.tentativeDropped++ }
                else -> {
                    if (tr.state == TrackState.CONFIRMED) { tr.state = TrackState.LOST; stats.lostEvents++ }
                    val c = tr.centre.mean(); val s = imageSize(tr)
                    val out = c[0] < -cfg.exitSizes * s || c[1] < -cfg.exitSizes * s || c[0] > width + cfg.exitSizes * s || c[1] > height + cfg.exitSizes * s
                    tr.lostFrames++
                    // Left the picture: the prediction is outside and it was last seen near the edge. A track whose
                    // prediction ran out from the middle (the object stopped, and stopped moving objects have no blob)
                    // waits for its age limit instead.
                    val b = tr.lastObs
                    val ox = b[0] + b[2] / 2; val oy = b[1] + b[3] / 2
                    val edge = cfg.edgeSizes * s
                    val nearEdge = ox < edge || oy < edge || ox > width - edge || oy > height - edge
                    if (out && nearEdge) { gone += tr; stats.deletedLeft++ }
                    else if (brief(tr)) { gone += tr; stats.deletedExpired++ }
                    else if (cfg.maxLostS?.let { gap(tr) > max(it, if (tr.everConfirmed) cfg.refindS else 0.0) } ?: (tr.lostFrames > cfg.maxLostFrames)) { gone += tr; stats.deletedExpired++ }
                }
            }
        }
        swapped = if (cfg.swapLooks > 0) unswap(obs) else emptyList()
        if (cfg.swapLooks > 0) learn(obs)
        if (gone.isNotEmpty()) {
            tracks.removeAll(gone.toSet()); for (t in tracks) t.met.keys.removeAll(gone.toSet())
            for (g in gone) if (g.everConfirmed) { recentlyGone.addLast(g to frame); stats.lifetime((frame - g.born).toInt()) }
        }
        while (recentlyGone.isNotEmpty() && frame - recentlyGone.first().second > SUSPECT_FRAMES) recentlyGone.removeFirst()

        for (j in obs.indices) if (free[j] && obs[j].mayStart) {
            val o = obs[j]
            val tr = Track(ids.next(), CentreFilter.start(o.cx, o.cy, o.size, cfg.filter, cfg.imm, o.vx, o.vy), SizeFilter.start(o.w, o.h, cfg.filter), frame)
            tr.matched = j
            stats.births++
            record(tr, o)
            tr.origin = doubleArrayOf(o.cx, o.cy, o.size); tr.originN = 1; tr.pathAt = doubleArrayOf(o.cx, o.cy)
            tr.recent.addLast(doubleArrayOf(o.cx, o.cy, o.size))
            tr.verified = !cfg.verify; tr.kind = o.kind
            tr.hits = max(1, o.priorHits)
            if (tr.hits >= cfg.minHits) confirm(tr)
            tracks += tr
        }

        val outs = ArrayList<TrackOut>(tracks.size)
        val filters = HashMap<Int, Filters>()
        val blobMap = HashMap<Int, Int>()
        for (tr in tracks) {
            val m = tr.centre.mean()
            val s = tr.size
            val kb = toBirth(tr, m[0], m[1])
            val w = exp(s.logSize + s.logAspect / 2) / kb; val hh = exp(s.logSize - s.logAspect / 2) / kb
            val mo = Kinematics.of(m[0], m[1], m[2], m[3], s.rate, s.rateSigma, k, tr.radial, cfg.radial)
            tr.radial = mo.radial
            val seen = tr.matched >= 0 || tr in reMatch || tr.heldNow
            val blob = if (tr.matched >= 0) obs[tr.matched].hint else -1
            if (blob >= 0) blobMap[blob] = tr.id
            // D-055: not yet verified (has not really moved): tracked, but reported as tentative (not shown).
            val state = if (tr.verified) tr.state else TrackState.TENTATIVE
            outs += TrackOut(tr.id, state, seen, m[0] - w / 2, m[1] - hh / 2, w, hh, m[2], m[3], m[4], tr.centre.turnProb,
                tr.hits, (frame - tr.born).toInt() + 1, tr.lostFrames, blob, mo, tr.heldNow, unseenS = gap(tr), away = tr.away, travelPx = recentMean(tr).let { hypot(it[0] - tr.origin[0], it[1] - tr.origin[1]) })
            if (state != TrackState.TENTATIVE || !cfg.verify) filters[tr.id] = Filters(tr.centre.copy(), tr.size.copy(), tr.stabInv.copyOf())
        }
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

    /** D-066: the picture says that the camera stood before it zoomed in ([StillScene.firm]). */
    var stood = false

    /** D-066: where the look of track [id] is in [img], up to [sizes] of its sizes from ([cx], [cy]), and how well it fits (NCC); null: it has none. */
    fun find(id: Int, img: ByteArray, w: Int, h: Int, cx: Double, cy: Double, scale: Double, sizes: Double): Template.Match? {
        val tr = tracks.firstOrNull { it.id == id } ?: return null; val t = tr.template ?: return null
        val k = tr.templateScale * scale; return t.find(img, w, h, cx, cy, sizes * sqrt(t.boxW * t.boxH) * k, k)
    }

    /** D-061: how well track [id]'s look matched the picture when no box did (NCC); null: it was measured, or has no look. */
    fun lookOf(id: Int): Double? = tracks.firstOrNull { it.id == id }?.look

    private fun apply(tr: Track, o: Observation) {
        val wasLost = tr.lostFrames > 0
        tr.heldS = 0.0; tr.look = null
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
        if (cfg.refindS > 0) { tr.walk.addLast(doubleArrayOf(lastT / 1e9, o.cx, o.cy, o.w, o.h, o.cx, o.cy, o.w)); while (lastT / 1e9 - tr.walk.first()[0] > WALK_S) tr.walk.removeFirst() }
        tr.history.addLast(doubleArrayOf(frame.toDouble(), o.cx, o.cy))
        while (tr.history.size > cfg.deltaT + 1) tr.history.removeFirst()
        tr.savedCentre = tr.centre.copy(); tr.savedSize = tr.size.copy()
        tr.gapDts.clear(); tr.awayS = 0.0; tr.offView = 0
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
        for (p in tr.walk) { val (x, y) = BlobAssociator.apply(h, p[1], p[2]); p[1] = x; p[2] = y; p[3] *= sc; p[4] *= sc }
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
        tr.template = t; tr.templateScale = 1.0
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
    private fun hold(tr: Track, img: ByteArray, w: Int, h: Int, dt: Double): Boolean {
        if (!tr.verified || tr.state == TrackState.TENTATIVE) return false
        val t = tr.template ?: return false
        if (cfg.lookCheck && !tr.lookOk) return false
        tr.heldS += dt
        if (cfg.holdMaxS != null && tr.heldS > cfg.holdMaxS) { tr.look = null; return false }
        val size = imageSize(tr)
        val b = tr.lastObs
        // stopped: at its last box
        val still = t.find(img, w, h, b[0] + b[2] / 2, b[1] + b[3] / 2, max(cfg.holdMinRadiusPx, cfg.holdStillSizes * size), tr.templateScale)
        var best = still?.takeIf { it.ncc >= cfg.holdMinNcc }
        tr.look = still?.ncc ?: -1.0
        if (best != null) tr.heldMoving = 0
        else if (tr.heldMoving < cfg.holdMaxMovingFrames) {
            // still moving, its motion missed: near its prediction
            val m = tr.centre.mean()
            best = t.find(img, w, h, m[0], m[1], max(cfg.holdMinRadiusPx, cfg.holdRadiusSizes * size), tr.templateScale)?.also { tr.look = max(tr.look ?: -1.0, it.ncc) }?.takeIf { it.ncc >= cfg.holdMinNcc }
            if (best != null) tr.heldMoving++
        }
        if (best == null) { stats.holdMisses++; return false }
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
        tr.gapDts.clear(); tr.awayS = 0.0; tr.offView = 0
        tr.heldNow = true; stats.heldFrames++
        return true
    }

    /** D-064: it is still there, its centre at [c]: observed with the size it had. */
    private fun stay(tr: Track, c: DoubleArray) {
        val size = imageSize(tr); val b = predBox(tr)
        tr.centre.update(c[0], c[1], size); tr.size.settle()
        tr.lostFrames = 0; tr.look = null
        if (tr.state == TrackState.LOST) tr.state = TrackState.CONFIRMED
        tr.lastObs = doubleArrayOf(c[0] - b[2] / 2, c[1] - b[3] / 2, b[2], b[3])
        tr.history.addLast(doubleArrayOf(frame.toDouble(), c[0], c[1])); while (tr.history.size > cfg.deltaT + 1) tr.history.removeFirst()
        tr.savedCentre = tr.centre.copy(); tr.savedSize = tr.size.copy()
        tr.gapDts.clear(); tr.awayS = 0.0; tr.offView = 0; tr.heldNow = true; stats.heldFrames++
    }

    /** D-062: the best NCC of its template near its prediction or its last box; null: no template to compare. */
    private fun lookAt(tr: Track, img: ByteArray, w: Int, h: Int): Double? {
        val t = tr.template ?: return null
        val size = imageSize(tr); val b = tr.lastObs; val m = tr.centre.mean(); val r = max(cfg.holdMinRadiusPx, cfg.holdStillSizes * size)
        return listOfNotNull(t.find(img, w, h, m[0], m[1], r, tr.templateScale)?.ncc, t.find(img, w, h, b[0] + b[2] / 2, b[1] + b[3] / 2, r, tr.templateScale)?.ncc).maxOrNull()
    }

    /** Length scale from the current image to the track's birth view at ([x], [y]). */
    private fun toBirth(tr: Track, x: Double, y: Double) = sqrt(abs(jacDet(tr.stabInv, x, y)))

    private fun jacDet(h: DoubleArray, x: Double, y: Double): Double {
        val wz = h[6] * x + h[7] * y + h[8]
        val u = (h[0] * x + h[1] * y + h[2]) / wz; val v = (h[3] * x + h[4] * y + h[5]) / wz
        return ((h[0] - u * h[6]) * (h[4] - v * h[7]) - (h[1] - u * h[7]) * (h[3] - v * h[6])) / (wz * wz)
    }

    /** Time (s) since it was last found, without the time it was out of the zoomed view. */
    private fun gap(tr: Track) = tr.gapDts.sum() - tr.awayS

    /**
     * D-066: out of the zoomed view: carried on by its average way of the last seconds and with the size it has. The last moment's
     * speed and growth, right for the next frame, are far off after a second and a half.
     */
    private fun putAside(tr: Track) {
        val z = tr.walk.lastOrNull()
        if (tr.offView == 0 && z != null) {
            // if the camera stood: where the boxes were in the picture itself (5, 6; their width there, 7), as its measured motion is never quite nothing and adds up
            val k = z[3] / z[7]; val a = if (stood) tr.walk.first { abs(it[3] / it[7] / k - 1) < 0.02 } else tr.walk.first(); val dt = z[0] - a[0]
            if (dt >= 0.3) { if (stood) tr.centre.go(k * (z[5] - a[5]) / dt, k * (z[6] - a[6]) / dt) else tr.centre.go((z[1] - a[1]) / dt, (z[2] - a[2]) / dt) }
        }
        tr.size.settle(); tr.away = true; tr.offView++
    }

    /** D-066: tracks partly in the zoomed picture → the boxes of what can be seen of them, made whole with the rest of the predicted box. */
    private fun cutByView(obs: List<Observation>, free: BooleanArray, w: Double, h: Double): Map<Track, Observation> {
        val pairs = ArrayList<Triple<Double, Track, Int>>()
        for (tr in tracks) {
            if (tr.matched >= 0) continue
            val b = predBox(tr); val c = doubleArrayOf(max(b[0], 0.0), max(b[1], 0.0), min(b[0] + b[2], w), min(b[1] + b[3], h))
            if (c[2] <= c[0] || c[3] <= c[1] || (c[2] - c[0]) * (c[3] - c[1]) > 0.98 * b[2] * b[3]) continue
            val cut = doubleArrayOf(c[0], c[1], c[2] - c[0], c[3] - c[1])
            for (j in obs.indices) if (free[j] && kindOk(tr, obs[j]) && (obs[j].x < 2 || obs[j].y < 2 || obs[j].x + obs[j].w > w - 2 || obs[j].y + obs[j].h > h - 2)) {
                val u = iou(cut, obs[j]); if (u >= cfg.cutMinIou) pairs += Triple(u, tr, j)
            }
        }
        val out = HashMap<Track, Observation>()
        for ((_, tr, j) in pairs.sortedByDescending { it.first }) if (tr.matched < 0 && free[j]) {
            free[j] = false; val o = obs[j]; val b = predBox(tr)
            val left = o.x < 2; val right = o.x + o.w > w - 2; val top = o.y < 2; val bottom = o.y + o.h > h - 2
            // too little of it to say where it is: that detection is nothing new, and the track stays put aside
            if (left && right && top && bottom || inPicture(tr, w.toInt(), h.toInt()) < cfg.cutMinShare) continue
            tr.matched = j; val v = tr.centre.mean()
            // the side that is seen whole tells how much it has grown; else its size stays
            val grown = if (!left && !right) o.w / b[2] else if (!top && !bottom) o.h / b[3] else { tr.size.settle(); 1.0 }
            // along each side: cut at both ends: where it should be; at one: the size it had, from the end that is seen
            fun side(from: Double, len: Double, a: Boolean, z: Boolean, p: Double, size: Double): Pair<Double, Double> {
                val l = max(len, size * grown)
                return when { a && z -> p + (size - size * grown) / 2 to size * grown; a -> from + len - l to l; z -> from to l; else -> from to len }
            }
            tr.centre.go(if (left && right) 0.0 else v[2], if (top && bottom) 0.0 else v[3])
            val (x0, bw) = side(o.x, o.w, left, right, b[0], b[2]); val (y0, bh) = side(o.y, o.h, top, bottom, b[1], b[3])
            out[tr] = Observation(x0, y0, bw, bh, o.hint, o.priorHits, o.vx, o.vy, o.kind, o.mayStart, null, false, null, false)
        }
        return out
    }

    /** The share of its predicted box that lies in the picture. */
    private fun inPicture(tr: Track, width: Int, height: Int): Double {
        val b = predBox(tr); val x = min(b[0] + b[2], width.toDouble()) - max(b[0], 0.0); val y = min(b[1] + b[3], height.toDouble()) - max(b[1], 0.0)
        return if (x <= 0 || y <= 0) 0.0 else x * y / (b[2] * b[3])
    }

    private fun predBox(tr: Track): DoubleArray {
        val m = tr.centre.mean(); val s = tr.size
        val k = toBirth(tr, m[0], m[1])
        val w = exp(s.logSize + s.logAspect / 2) / k; val h = exp(s.logSize - s.logAspect / 2) / k
        return doubleArrayOf(m[0] - w / 2, m[1] - h / 2, w, h)
    }

    /** Size of the track in the current image (px). */
    private fun imageSize(tr: Track): Double { val m = tr.centre.mean(); return tr.size.size / toBirth(tr, m[0], m[1]) }

    /** Distance of the centres, in sizes of [o]. */
    private fun iou(b: DoubleArray, o: Observation) = BlobAssociator.iou(o.x, o.y, o.w, o.h, b)

    private fun mahal(tr: Track, o: Observation): Double {
        val m = tr.centre.mean()
        return SmallMat.mahalanobis2(o.cx - m[0], o.cy - m[1], tr.centre.innovationCov(o.size))
    }

    private fun kindOk(tr: Track, o: Observation) = tr.kind < 0 || o.kind < 0 || tr.kind == o.kind

    /** D-064: seen only a few times, and lost for longer than those are worth: it is not kept to take somebody else's box. */
    private fun brief(tr: Track) = cfg.keepPerHit > 0 && gap(tr) > cfg.keepPerHit * tr.hits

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

    /** D-063: how much a box looks like [tr], 0..1; null: not both have a look in colour. */
    private fun likeInColour(tr: Track, o: Observation): Double? {
        val a = tr.body ?: return null; val b = o.look ?: return null
        return if (tr.bodyN < 3 || min(a.size, b.size) <= 2 * BodyLook.LEVELS) null else BodyLook.like(a, b)
    }

    /** D-064: how much a box looks like [tr] to the network (cosine); null: one of them was not looked at (often enough). */
    private fun likeWho(tr: Track, o: Observation): Double? { val a = tr.who ?: return null; val b = o.who ?: return null; return if (!o.clear || tr.whoN < cfg.whoLooks) null else WhoLook.like(a, b) }

    private fun unlike(tr: Track, o: Observation): Double = likeWho(tr, o)?.takeIf { cfg.whoCost > 0 }?.let { cfg.whoCost * max(0.0, tr.whoSelf - it - cfg.whoSlack) } ?: if (cfg.lostLook <= 0 || tr.history.isEmpty() || frame - tr.history.last()[0].toLong() <= LOST_FRAMES) 0.0 else cfg.lostLook * (1 - (likeInColour(tr, o) ?: 1.0))

    private fun assign(ts: List<Track>, obs: List<Observation>, free: BooleanArray, recovery: Boolean) {
        val cols = obs.indices.filter { free[it] }
        if (ts.isEmpty() || cols.isEmpty()) return
        val cost = Array(ts.size) { DoubleArray(cols.size) { NO } }
        for ((i, tr) in ts.withIndex()) for ((jj, j) in cols.withIndex()) {
            val o = obs[j]
            if (!scaleOk(tr, o) || !kindOk(tr, o)) continue
            if (recovery) {
                val b = tr.lastObs
                val ov = iou(b, o)
                val d = hypot(b[0] + b[2] / 2 - o.cx, b[1] + b[3] / 2 - o.cy) / max(o.size, sqrt(max(b[2] * b[3], 1e-6)))
                if (ov < cfg.iouThreshold && d > OCR_NEAR_SIZES) continue
                cost[i][jj] = 2 - ov - (1 - min(d, 1.0)) + unlike(tr, o)
            } else {
                val ov = iou(predBox(tr), o)
                val d2 = mahal(tr, o)
                if (ov < cfg.iouThreshold && d2 > cfg.gateChi2) continue
                cost[i][jj] = 3 - ov - max(0.0, 1 - d2 / cfg.gateChi2) - direction(tr, o) + unlike(tr, o)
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

    /** D-061: what each track looks like, learned while it is seen alone and is not suspected of a swap. */
    private fun learn(obs: List<Observation>) {
        for (tr in tracks) {
            val o = obs.getOrNull(tr.matched) ?: continue
            // the network's look also in a crowd, as long as it goes on looking like that
            if (o.who != null && o.clear && (tr.whoN < 1 || WhoLook.like(tr.who!!, o.who) >= if (tr.met.isEmpty()) cfg.whoKeep else cfg.whoKeepMet)) {
                tr.whoN++; val part = max(1f / tr.whoN, LEARN)
                tr.who?.let { tr.whoSelf += max(1.0 / (tr.whoN - 1), LEARN.toDouble()) * (WhoLook.like(it, o.who) - tr.whoSelf) }
                tr.who = WhoLook.mean(tr.who, o.who, part)
            }
            if (!o.alone || tr.met.isNotEmpty()) continue
            val l = o.look ?: continue
            val b = tr.body
            if (b == null || b.size != l.size) { tr.body = l.copyOf(); tr.bodyN = 1 } else { tr.bodyN++; val a = max(1f / tr.bodyN, LEARN); for (i in b.indices) b[i] += a * (l[i] - b[i]) }
        }
    }

    /** Adds a look's evidence for a swap to [e] (sum, looks); true when it is enough ([TrackerConfig.whoSwap]). */
    private fun sum(e: DoubleArray, n: Double): Boolean {
        if (n < cfg.whoSwap / 4) { e[0] = 0.0; e[1] = 0.0; return false }
        e[0] += n; e[1]++
        return e[1] >= 2 && e[0] >= cfg.whoSwap
    }

    private fun unswap(obs: List<Observation>): List<Pair<Int, Int>> {
        val ts = tracks.filter { it.everConfirmed && (it.bodyN >= 3 || it.whoN >= cfg.whoLooks) }; val out = ArrayList<Pair<Int, Int>>()
        val at = ts.map { t -> obs.getOrNull(t.matched)?.let { doubleArrayOf(it.x, it.y, it.w, it.h) } ?: predBox(t) }
        for (i in ts.indices) for (j in i + 1 until ts.size) {
            val a = ts[i]; val b = ts[j]; if (a.kind != b.kind) continue
            val p = at[i]; val q = at[j]
            val touch = (min(p[0] + p[2], q[0] + q[2]) - max(p[0], q[0])).coerceAtLeast(0.0) * (min(p[1] + p[3], q[1] + q[3]) - max(p[1], q[1])).coerceAtLeast(0.0) > MEET * min(p[2] * p[3], q[2] * q[3])
            val oa = obs.getOrNull(a.matched); val ob = obs.getOrNull(b.matched)
            // how much more each looks like the other did before: by the network where it can tell, also while they still touch
            val na = if (oa == null) null else likeWho(b, oa)?.let { x -> likeWho(a, oa)?.let { y -> x - y } }; val nb = if (ob == null) null else likeWho(a, ob)?.let { x -> likeWho(b, ob)?.let { y -> x - y } }
            val n = if (na == null && nb == null) null else (na ?: 0.0) + (nb ?: 0.0)
            if (touch) {
                val e = a.met[b] ?: doubleArrayOf(0.0, 0.0).also { a.met[b] = it; b.met[a] = it }
                if (n == null || cfg.whoSwap <= 0) continue
                if (!sum(e, n)) continue
                e[0] = 0.0; e[1] = 0.0
            } else {
                val e = a.met[b] ?: continue
                if (n != null && cfg.whoSwap > 0) {
                    // sure that they did not swap: as good as apart for good
                    if (na != null && nb != null && n < -cfg.whoSwap / 4) { a.met.remove(b); b.met.remove(a); continue }
                    if (!sum(e, n)) continue
                    a.met.remove(b); b.met.remove(a)
                } else {
                    if (oa == null || ob == null || !oa.alone || !ob.alone) continue
                    val la = oa.look ?: continue; val lb = ob.look ?: continue
                    if (a.body == null || b.body == null) continue
                    e[0] += BodyLook.like(a.body!!, lb) + BodyLook.like(b.body!!, la) - BodyLook.like(a.body!!, la) - BodyLook.like(b.body!!, lb); e[1]++
                    if (e[1] < cfg.swapLooks) continue
                    a.met.remove(b); b.met.remove(a)
                    if (e[0] / e[1] < cfg.swapMargin) continue
                }
            }
            // the box, its motion and its history stay where they are; the number and the look go to the other one
            val id = a.id; a.id = b.id; b.id = id
            val l = a.body; a.body = b.body; b.body = l; val k = a.bodyN; a.bodyN = b.bodyN; b.bodyN = k
            val f = a.who; a.who = b.who; b.who = f; val g = a.whoN; a.whoN = b.whoN; b.whoN = g; val v = a.whoSelf; a.whoSelf = b.whoSelf; b.whoSelf = v
            out += a.id to b.id; stats.swapsUndone++
        }
        return out
    }

    /** Places of the width and the height, as seen upright, in [Track.walk]. */
    private val wide get() = if (up.sideways) 4 else 3
    private val tall get() = if (up.sideways) 3 else 4

    /** Its width ([wide]) or height ([tall]) while nothing covered it: the upper quartile of its last boxes. */
    private fun most(tr: Track, i: Int) = if (tr.walk.isEmpty()) 0.0 else tr.walk.map { it[i] }.sorted().let { it[(it.size - 1) * 3 / 4] }

    /**
     * D-061: lost tracks → boxes no track took. Where should it be by now? From its boxes before something covered it:
     * those nearly as wide and as tall as it was ([FULL_SIDE] of [most]), their way per second, carried on to now.
     */
    private fun refind(obs: List<Observation>, free: BooleanArray): Map<Track, Observation> {
        // boxes of tracks so young that they may be the rest of a lost one, by box
        val young = if (cfg.refindYoungS <= 0) emptyMap() else tracks.filter { it.matched >= 0 && it.walk.isNotEmpty() && lastT / 1e9 - it.walk.first()[0] <= cfg.refindYoungS }.associateBy { it.matched }
        val now = lastT / 1e9; val pairs = ArrayList<Triple<Double, Track, Int>>(); val v = HashMap<Track, DoubleArray>()
        for (tr in tracks) {
            if (tr.matched >= 0 || !tr.everConfirmed || tr.walk.size < 3) continue
            val gap = tr.gapDts.sum(); if (gap(tr) > cfg.refindS) continue
            // its boxes before something covered a part of it, from the side or from below (somebody passing in front)
            val widest = most(tr, wide); val tallest = if (cfg.refindWhole) most(tr, tall) else 0.0
            val full = tr.walk.filter { it[wide] >= FULL_SIDE * widest && it[tall] >= FULL_SIDE * tallest }.ifEmpty { continue }
            val a = full.first(); val z = full.last(); val dt = z[0] - a[0]
            val vx = if (dt >= 0.15) (z[1] - a[1]) / dt else 0.0; val vy = if (dt >= 0.15) (z[2] - a[2]) / dt else 0.0
            v[tr] = doubleArrayOf(vx, vy)
            val t = now - z[0]; val way = hypot(vx, vy) * t; val size = 1.6 * sqrt(z[3] * z[4])
            val ux = if (way > 1e-6) vx * t / way else 1.0; val uy = if (way > 1e-6) vy * t / way else 0.0
            for (j in obs.indices) {
                val o = obs[j]
                if (!free[j] && young[j]?.let { now - it.walk.first()[0] < gap && it.walk.first()[tall] * cfg.refindHeight < z[tall] } != true || !o.mayStart || !kindOk(tr, o) || abs(ln(up.tall(o.w, o.h) / z[tall])) > ln(cfg.refindHeight) || up.wide(o.w, o.h) > 1.6 * widest) continue
                val who = likeWho(tr, o)
                if (who != null && cfg.whoBack > 0) { if (who < cfg.whoBack) continue } else if (cfg.refindLook > 0 && (likeInColour(tr, o) ?: 1.0) < cfg.refindLook) continue
                val ex = o.cx - z[1] - vx * t; val ey = o.cy - z[2] - vy * t
                val along = abs(ex * ux + ey * uy) / (cfg.refindAlong * size + cfg.refindWay * way); val across = abs(ey * ux - ex * uy) / (cfg.refindAcross * size + 0.15 * way)
                if (along <= 1 && across <= 1) pairs += Triple(hypot(along, across), tr, j)
            }
        }
        val out = HashMap<Track, Observation>()
        for ((_, tr, j) in pairs.sortedBy { it.first }) if (tr.matched < 0 && (free[j] || young[j]?.matched == j)) {
            young[j]?.takeIf { !free[j] }?.let { y -> y.matched = -1; tracks.remove(y); for (t in tracks) t.met.remove(y); stats.youngMerged++ }
            val o = obs[j]; tr.matched = j; free[j] = false; tr.restart = true; stats.refoundBehind++
            out[tr] = Observation(o.x, o.y, o.w, o.h, o.hint, o.priorHits, v.getValue(tr)[0], v.getValue(tr)[1], o.kind, o.mayStart, o.look, o.alone, o.who, o.clear)
        }
        return out
    }

    private companion object {
        const val WALK_S = 1.5
        /** Share of a new look in the learned one, once enough were seen. */
        const val LEARN = 0.05f
        /** Two met when their boxes overlap by over this share of the smaller one. */
        const val MEET = 0.2
        const val FULL_SIDE = 0.8
        const val LOST_FRAMES = 2
        const val NO = 1e6
        /** OCR also takes a box whose centre is within this many sizes of the last observation (small boxes have little IoU). */
        const val OCR_NEAR_SIZES = 0.5
        /** Suspected switch: a new track within this many sizes of a lost or just-deleted track's last box ... */
        const val SUSPECT_SIZES = 1.5
        /** ... deleted at most this many frames ago. */
        const val SUSPECT_FRAMES = 15L
    }
}
