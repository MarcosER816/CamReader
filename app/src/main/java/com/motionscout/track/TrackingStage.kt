package com.motionscout.track

import com.motionscout.motion.Blob
import com.motionscout.motion.BlobSource
import com.motionscout.motion.Intrinsics
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import kotlinx.serialization.Serializable

/**
 * One motion frame with its tracks: [blobs] are the motion blobs relabelled with track ids (for detection and labels).
 * Phase 7 (D-050): [camera] is the homography from the previous frame to this one that moved the tracks (ego motion,
 * with a lens or zoom bridge); null with [restarted]: tracking started again and earlier positions do not carry over.
 */
class TrackedMotion(val motion: MotionResult, val tracks: TrackFrame, val blobs: List<Blob>, val camera: DoubleArray? = null, val restarted: Boolean = false)

/**
 * Phase 4 (D-046) on the live and replay paths: Phase 2 motion results → [ObjectTracker] → [TrackedMotion].
 * Observations are the confirmed blobs seen this frame (not the boxes Phase 2 keeps at a predicted place, not the
 * parallax-hidden ones); each brings its Phase 2 id as a hint and its sightings as hits. Camera: the frame's
 * homography for positions, the gyro's rotation (if any) for sizes. A restart of the motion engine restarts tracking,
 * except across a lens switch (Phase 6 task 3, D-049), which the engine bridges: the tracks are moved by it and kept.
 * Call from one thread (the motion thread).
 */
class TrackingStage(cfg: TrackerConfig = TrackerConfig(), follow: FollowConfig = FollowConfig(), private val unknown: UnknownConfig = UnknownConfig()) {
    private val ids = TrackIds()
    /** Moving regions (Phase 4): unknown movers, and the proof that a detected object moves. */
    val tracker = ObjectTracker(cfg, ids)
    /** D-059: whole objects, followed by the detector's boxes. */
    val follower = ObjectFollower(follow, ids)
    private val attached = AttachedMap(r2 = unknown.fixedRatio)
    private val unknowns = UnknownMovers(unknown, attached)
    private var lastTravelNs = Long.MIN_VALUE
    /** Motion tracks shown so far (an object found under one keeps its number). */
    private val shownIds = HashSet<Int>()
    @Volatile var latest: TrackedMotion? = null; private set
    private var segment = Int.MIN_VALUE
    private var lastTs = Long.MIN_VALUE
    /** Phase 2 blob id → track id, for the boxes Phase 2 keeps while a blob is unseen. */
    private var lastMap: Map<Int, Int> = emptyMap()
    /** Lens switches the tracks were carried across (Phase 6 task 3). */
    var bridged = 0; private set
    /** Results since the last bridge (Int.MAX_VALUE: none yet). */
    private var sinceBridge = Int.MAX_VALUE

    /** [zoomedIn]: the frame is zoomed in past the survey view for a capture (D-056: tracks out of view are kept). */
    fun onMotion(r: MotionResult, zoomedIn: Boolean = false): TrackedMotion {
        // Phase 6 task 3 (D-049): a lens switch hands over a bridge from our last frame; anything else starts again.
        val bridge = r.bridge?.takeIf { it.size == 9 && r.segment != segment && r.bridgeFrom == segment && lastTs != Long.MIN_VALUE }
        var restarted = false
        if (r.segment != segment) {
            if (bridge == null) { tracker.reset(); follower.reset(); unknowns.reset(); attached.reset(); lastTs = Long.MIN_VALUE; sinceBridge = Int.MAX_VALUE; restarted = true } else { bridged++; sinceBridge = 0 }
            segment = r.segment; lastMap = emptyMap()
        } else if (sinceBridge < Int.MAX_VALUE) sinceBridge++
        // Phase 2's own motion is px per frame pair: px/s over that pair's interval.
        val pair = if (r.prevTimestampNs != Long.MIN_VALUE && r.timestampNs > r.prevTimestampNs) r.timestampNs - r.prevTimestampNs
            else if (lastTs != Long.MIN_VALUE && r.timestampNs > lastTs) r.timestampNs - lastTs else 0L
        val dt = if (pair > 0) pair / 1e9 else 1 / 30.0
        lastTs = r.timestampNs
        val obs = r.blobs.filter { it.missed == 0 }.map { Observation(it.x, it.y, it.w, it.h, it.id, it.age, it.flowDx / dt, it.flowDy / dt) }
        val k = r.hFovDeg?.let { Intrinsics.fromHfov(r.width, r.height, it) }
        // Camera motion: the ego estimate. When the flow fails for a pair (blur), the engine itself falls back to the gyro's
        // rotation (method GYRO, with a zoom step: MotionEngine.withZoom). `?: r.rotationH` only covers a result without
        // an ego matrix, which has no gyro rotation either (review pass, D-049: kept as a guard, not a second fallback).
        val ego = r.ego.h.takeIf { it.size == 9 }?.toDoubleArray()
        var h = ego ?: r.rotationH
        var hSize = r.rotationH ?: h
        if (bridge != null) {
            h = h?.let { MotionEngine.mul3(it, bridge) } ?: bridge
            hSize = hSize?.let { MotionEngine.mul3(it, bridge) } ?: bridge
        }
        // Phase 6 review (D-049): after a bridge Phase 2 starts again and confirms nothing for a few frames (up to 13 on
        // the replays); meanwhile its unconfirmed candidates may re-find the carried tracks (never start new ones).
        val reacquire = if (sinceBridge <= REACQUIRE_FRAMES) r.candidates.map { Observation(it.x, it.y, it.w, it.h, -1, 0, it.flowDx / dt, it.flowDy / dt) } else emptyList()
        val mt = tracker.update(obs, h, r.timestampNs, r.width, r.height, k, hSize, reacquire, r.work, r.mask, zoomedIn)
        if (r.epipole != null || r.walking == true) lastTravelNs = r.timestampNs
        val travelling = lastTravelNs != Long.MIN_VALUE && r.timestampNs - lastTravelNs <= ObjectFollower.TRAVEL_HOLD_FRAMES * 33_333_333L
        follower.onFrame(r.timestampNs, h, hSize, r.flow, travelling, r.width, r.height, k, zoomedIn, r.epipole, r.work)
        attached.onFrame(r.flow, h, r.width, r.height)
        val tf = merge(mt, h, travelling, r.flow)
        val alive = tf.shown.map { it.id }.toHashSet()
        val used = HashSet<Int>()
        // what the detector is asked to look at and to name: the shown objects by their boxes, and the moving regions
        // that may become unknown movers by their blobs (a crop around a small one often finds what it is)
        val out = ArrayList<Blob>(tf.tracks.size)
        for (t in tf.tracks) if (t.whole && t.state != TrackState.TENTATIVE && used.add(t.id)) out += Blob(t.id, t.x, t.y, t.w, t.h, t.cx, t.cy, t.w * t.h, 0.0, 0.0, null, t.hits, if (t.seen) 0 else t.lostFrames.coerceAtLeast(1), BlobSource.HELD)
        val regions = mt.shown.filter { m -> tf.tracks.none { it.id == m.id && (it.whole || it.partOf >= 0) } }.mapTo(HashSet()) { it.id }
        for (b in r.blobs) if (b.missed == 0) mt.blobToTrack[b.id]?.takeIf { it in regions && used.add(it) }?.let { out += b.copy(id = it) }
        for (b in r.blobs) if (b.missed > 0) lastMap[b.id]?.takeIf { it in alive && it in regions && used.add(it) }?.let { out += b.copy(id = it) }
        // D-055: a track held by its look has no motion blob: report its box, so its label stays with it.
        for (t in tf.shown) if (t.held && used.add(t.id)) out += Blob(t.id, t.x, t.y, t.w, t.h, t.cx, t.cy, t.w * t.h, 0.0, 0.0, null, t.hits, 0, BlobSource.HELD)
        val blobIds = r.blobs.map { it.id }.toHashSet()
        lastMap = (lastMap.filterKeys { it in blobIds } + mt.blobToTrack)
        return TrackedMotion(r, tf, out, if (restarted) null else h, restarted).also { latest = it }
    }

    /** D-059: the detection passes finished since the last frame ([com.motionscout.detect.DetectionPipeline.takePasses]); call before [onMotion]. */
    fun onDetector(passes: List<DetectorPass>) = passes.forEach(follower::onPass)

    /**
     * D-059: one list from the two trackers. A moving region inside a detected object is a part of it: not reported on its
     * own, but it proves that the object moves; an object found under a region that was already shown keeps its number.
     * A region no detection covers is an unknown mover: with the detector at work it needs more proof ([UnknownConfig]).
     */
    private fun merge(mt: TrackFrame, h: DoubleArray?, travelling: Boolean, flow: FloatArray?): TrackFrame {
        val detecting = follower.fresh(mt.timestampNs)
        unknowns.onFrame(mt, h, flow)
        if (!detecting) { mt.shown.forEach { shownIds += it.id }; return mt }
        var objs = follower.now(mt.timestampNs)
        val host = HashMap<Int, ObjectFollower.Now>()
        for (t in mt.tracks) {
            val o = objs.filter { it.out.seen || it.out.state == TrackState.LOST && it.out.unseenS <= LOST_HOST_S }.filter { inside(t, it.out) }.minByOrNull { it.out.w * it.out.h } ?: continue
            host[t.id] = o
            if (!o.moves && t.state == TrackState.CONFIRMED && t.seen && (o.kind.alive || !travelling) && t.w * t.h >= (if (o.kind.alive) unknown.proofMinArea else unknown.thingProofMinArea) * o.out.w * o.out.h) follower.provenBy(o.id, t.id.takeIf { it in shownIds }, travelling)
        }
        objs = follower.now(mt.timestampNs)
        val out = ArrayList<TrackOut>(); val filters = HashMap<Int, Filters>()
        for (o in objs) { out += o.out; if (o.out.state != TrackState.TENTATIVE) { filters[o.out.id] = o.filters; shownIds += o.out.id } }
        val taken = out.mapTo(HashSet()) { it.id }
        for (t in mt.tracks) {
            if (t.id in taken) continue
            val o = host[t.id] ?: explained(t, objs)
            val own = o == null && t.state != TrackState.TENTATIVE && unknowns.shows(t, travelling)
            if (own) { shownIds += t.id; out += t; mt.filtersOf(t.id)?.let { filters[t.id] = it } }
            else out += t.copy(state = TrackState.TENTATIVE, partOf = o?.out?.id ?: -1)
        }
        return TrackFrame(mt.timestampNs, mt.width, mt.height, mt.intrinsics, out, filters, mt.blobToTrack, tracker.cfg.pathMs, mt.ms)
    }

    /** D-061: a region over followed objects ([UnknownConfig.explained] of its box, or an object's centre in it) is their motion: two people side by side, someone and their shadow. */
    private fun explained(t: TrackOut, objs: List<ObjectFollower.Now>): ObjectFollower.Now? {
        val near = objs.filter { it.out.seen && it.out.x < t.x + t.w && it.out.x + it.out.w > t.x && it.out.y < t.y + t.h && it.out.y + it.out.h > t.y }
        near.firstOrNull { it.out.cx >= t.x && it.out.cx <= t.x + t.w && it.out.cy >= t.y && it.out.cy <= t.y + t.h && unknown.explained < 1 }?.let { return it }
        var n = 0
        for (i in 0 until 6) for (j in 0 until 6) { val x = t.x + (i + 0.5) / 6 * t.w; val y = t.y + (j + 0.5) / 6 * t.h; if (near.any { x >= it.out.x && x <= it.out.x + it.out.w && y >= it.out.y && y <= it.out.y + it.out.h }) n++ }
        return if (n >= unknown.explained * 36) near.firstOrNull() else null
    }

    private fun inside(t: TrackOut, o: TrackOut): Boolean {
        val mx = 0.1 * o.w; val my = 0.1 * o.h
        return t.cx in (o.x - mx)..(o.x + o.w + mx) && t.cy in (o.y - my)..(o.y + o.h + my) && t.w * t.h <= 2 * o.w * o.h
    }

    fun summary(): TrackSummary = tracker.stats.summary().copy(objectPasses = follower.passes, objectPassesStale = follower.stalePasses, objectsProven = follower.proven, unknownsShown = unknowns.count)

    companion object {
        /** Results after a bridge during which Phase 2's candidates may re-find tracks (1 s at 30 fps; the capture's reacquire timeout). */
        const val REACQUIRE_FRAMES = 30
        /** An object unseen for longer (s) no longer claims the motion where it should be. */
        const val LOST_HOST_S = 2.0
    }
}

/**
 * D-059: the proof a moving region needs to be reported as an unknown mover while the detector is at work and names
 * nothing there. On the public clips most of these are false: near things shifting as the camera travels, the rider's own
 * hand and wheel, the edge of a shadow. A real one (a ball, a robot, a branch blown along) goes somewhere.
 */
data class UnknownConfig(
    val minHits: Int = 12,
    /** It has come at least this far from its start (px, and sizes), measured against the background. */
    val travelPx: Double = 12.0,
    val travelSizes: Double = 1.0,
    /** It moves against what is beside it ([OwnMotion]) by this much (work px per frame, mean of the last [window] looks); only for things big enough for the flow ([minFlowSide]). */
    val ownFlowPx: Double = 0.4,
    val minFlowSide: Double = 8.0,
    /** While the camera travels, near things shift by themselves: every distance above times this. */
    val travellingFactor: Double = 3.0,
    /** Attached to the phone (a finger, a strap, handlebars): over [window] frames it moved less in the picture than this share of what the background did. */
    val window: Int = 15,
    val attachedShare: Double = 0.6,
    /**
     * D-061: parts of the picture that stay where they are while the background moves under them are fixed to the phone
     * or its owner ([AttachedMap]): a region with this share of its box on them is not a mover. [fixedRatio]: a spot
     * counts as fixed when it moves less than this share of what the background does.
     */
    val fixedShare: Double = 0.4,
    val fixedRatio: Double = 0.35,
    /** D-061: a region followed objects cover by this share is theirs, not an unknown mover. */
    val explained: Double = 0.3,
    /** D-061: an unknown mover that stopped is shown this many frames more: nothing names it, and it may have gone behind something. */
    val stoppedFrames: Int = 5,
    /**
     * D-061: shown only after this many sightings, as shadows, reflections and leaves come this far too; 0: [minHits] is
     * enough. With a camera that does not travel, one of at least [quickSide] px (root of the area) that came
     * [quickSizes] times its size does not wait: a thrown ball crosses the picture in less than a second.
     */
    val slowHits: Int = 30,
    val quickSide: Double = 10.0,
    val quickSizes: Double = 3.0,
    /** Share of a detected object's box a moving region inside needs to prove that the object moves. */
    val proofMinArea: Double = 0.03,
    /** D-061: ... for a vehicle or a bicycle: someone walking past a parked one moves a small part of its box. */
    val thingProofMinArea: Double = 0.25,
)

/**
 * D-061: which parts of the picture are fixed to the camera (a pole, a strap, handlebars, a finger)? Where the camera's
 * motion says the background moves by at least [minPx] and the picture there moves less than [r2] of that, a spot counts
 * as fixed; a running mean over the last looks.
 */
internal class AttachedMap(private val r2: Double, private val minPx: Double = 0.7, private val rate: Float = 0.08f) {
    private val gw = 80; private val gh = 60
    private val a = FloatArray(gw * gh)
    private var w = 0; private var h = 0
    fun reset() = a.fill(0f)

    fun onFrame(flow: FloatArray?, hm: DoubleArray?, width: Int, height: Int) {
        w = width; h = height
        val st = com.motionscout.motion.MotionResult.FLOW_STEP; val fw = width / st; val fh = height / st
        if (flow == null || hm == null || flow.size != 2 * fw * fh) return
        for (j in 0 until gh) for (i in 0 until gw) {
            val x = (i + 0.5) * width / gw; val y = (j + 0.5) * height / gh
            val (u, v) = com.motionscout.motion.BlobAssociator.apply(hm, x, y)
            val ex = u - x; val ey = v - y; val e = kotlin.math.hypot(ex, ey)
            if (e < minPx) continue
            val k = 2 * ((y / st).toInt().coerceAtMost(fh - 1) * fw + (x / st).toInt().coerceAtMost(fw - 1))
            val on = if (kotlin.math.hypot(flow[k] + ex, flow[k + 1] + ey) <= r2 * e) 1f else 0f
            a[j * gw + i] += rate * (on - a[j * gw + i])
        }
    }

    /** Mean over the box: 0 = all of it moves with the background or by itself, 1 = all of it is fixed to the camera. */
    fun share(x: Double, y: Double, bw: Double, bh: Double): Double {
        if (w == 0) return 0.0
        val x0 = (x * gw / w).toInt().coerceIn(0, gw - 1); val x1 = ((x + bw) * gw / w).toInt().coerceIn(x0, gw - 1)
        val y0 = (y * gh / h).toInt().coerceIn(0, gh - 1); val y1 = ((y + bh) * gh / h).toInt().coerceIn(y0, gh - 1)
        var s = 0.0; for (j in y0..y1) for (i in x0..x1) s += a[j * gw + i]
        return s / ((x1 - x0 + 1) * (y1 - y0 + 1))
    }
}

internal class UnknownMovers(private val cfg: UnknownConfig, private val map: AttachedMap) {
    /** Where each region was in the picture, and that place moved with the background since. */
    private val past = HashMap<Int, ArrayDeque<DoubleArray>>()
    private val own = HashMap<Int, ArrayDeque<DoubleArray>>()
    private val proven = HashSet<Int>()
    /** Frames each region has been held (it stopped) without a break. */
    private val stopped = HashMap<Int, Int>()
    /** How many were ever shown. */
    var count = 0; private set

    fun reset() { past.clear(); own.clear(); proven.clear(); stopped.clear() }

    fun onFrame(f: TrackFrame, h: DoubleArray?, flow: FloatArray?) {
        val ids = f.tracks.mapTo(HashSet()) { it.id }
        past.keys.retainAll(ids); own.keys.retainAll(ids); proven.retainAll(ids); stopped.keys.retainAll(ids)
        for (t in f.tracks) {
            if (t.held) stopped.merge(t.id, 1, Int::plus) else stopped -= t.id
            val q = past.getOrPut(t.id) { ArrayDeque() }
            if (h != null) for (p in q) { val (x, y) = com.motionscout.motion.BlobAssociator.apply(h, p[2], p[3]); p[2] = x; p[3] = y }
            q.addLast(doubleArrayOf(t.cx, t.cy, t.cx, t.cy))
            while (q.size > cfg.window) q.removeFirst()
            if (flow == null || !t.seen || t.state == TrackState.TENTATIVE) continue
            OwnMotion.of(flow, f.width, f.height, t.x, t.y, t.w, t.h)?.let { d -> own.getOrPut(t.id) { ArrayDeque() }.let { o -> o.addLast(d); while (o.size > cfg.window) o.removeFirst() } }
        }
    }

    /** Is this moving region reported on its own? Proven once, it stays, unless it turns out to be attached to the phone. */
    fun shows(t: TrackOut, travelling: Boolean): Boolean {
        val k = if (travelling) cfg.travellingFactor else 1.0
        if (attached(t) || map.share(t.x, t.y, t.w, t.h) >= cfg.fixedShare) { proven -= t.id; return false }
        if ((stopped[t.id] ?: 0) > cfg.stoppedFrames) return false
        if (t.id in proven) return true
        val size = kotlin.math.sqrt(t.w * t.h)
        if (!t.seen || t.hits < cfg.minHits || t.travelPx < k * maxOf(cfg.travelPx, cfg.travelSizes * size)) return false
        if (t.hits < cfg.slowHits && (travelling || size < cfg.quickSide || t.travelPx < cfg.quickSizes * size)) return false
        if ((past[t.id]?.size ?: 0) < cfg.window) return false
        if (minOf(t.w, t.h) >= cfg.minFlowSide) { val o = own[t.id]; if (o == null || o.size < cfg.window / 2 || OwnMotion.mean(o) < k * cfg.ownFlowPx) return false }
        proven += t.id; count++
        return true
    }

    private fun attached(t: TrackOut): Boolean {
        val q = past[t.id] ?: return false
        if (q.size < cfg.window) return false
        val p = q.first()
        val inPicture = kotlin.math.hypot(t.cx - p[0], t.cy - p[1]); val background = kotlin.math.hypot(p[2] - p[0], p[3] - p[1])
        return background >= 4.0 && inPicture < cfg.attachedShare * background
    }
}

/** The probe's on-device run of the Phase 4 scenarios (same code as the JVM proof). */
@Serializable
data class TrackerSelfTest(val seeds: String, val maxError: Double, val allPass: Boolean, val ms: Double, val scores: List<TrackScenarios.Score>,
                           /** D-055: the "has really moved" gate and the appearance hold ([HoldScenarios]). */
                           val hold: HoldScenarios.Result? = null,
                           /** D-059: whole objects followed by the detector's boxes ([FollowScenarios]). */
                           val follow: FollowScenarios.Result? = null)

object TrackSelfTest {
    fun run(seeds: IntRange = 1..5): TrackerSelfTest {
        val t0 = System.nanoTime()
        val scores = TrackScenarios.all(seeds)
        val hold = HoldScenarios.run()
        val follow = FollowScenarios.run()
        return TrackerSelfTest("${seeds.first}-${seeds.last}", TrackScenarios.MAX_ERROR, scores.all(TrackScenarios::passes) && hold.allPass && follow.allPass,
            (System.nanoTime() - t0) / 1e6, scores, hold, follow)
    }
}
