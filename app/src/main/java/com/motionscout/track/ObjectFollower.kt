package com.motionscout.track

import com.motionscout.motion.Intrinsics
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What a detection is, for matching (a person never becomes a car) and for the proof of motion it needs. */
enum class ObjectKind {
    PERSON, VEHICLE, BICYCLE, MOTORCYCLE, ANIMAL,
    /** Aircraft, boats, things afloat. */
    CRAFT;
    /** Moves by itself most of the time: little proof is needed. Vehicles and bicycles mostly stand parked. */
    val alive get() = this == PERSON || this == ANIMAL
}

/** One detection of a pass, work px (edges). */
class DetectedBox(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val score: Double, val kind: ObjectKind) {
    val w get() = x1 - x0
    val h get() = y1 - y0
    fun iou(o: DetectedBox): Double {
        val ix = min(x1, o.x1) - max(x0, o.x0); val iy = min(y1, o.y1) - max(y0, o.y0)
        return if (ix <= 0 || iy <= 0) 0.0 else ix * iy / (w * h + o.w * o.h - ix * iy)
    }
}

/** D-059: does a thing move against what is right beside it? */
object OwnMotion {
    /**
     * Own motion (work px per frame) of the thing in box [x], [y], [w], [h]: the median residual flow of its core less
     * that of the ring beside and below it. Things at the same distance shift alike when the camera travels, so what is
     * left is the thing's own. Points on [others] (boxes x, y, w, h) are left out; null when too little is left to look at.
     * [flow]: [com.motionscout.motion.MotionResult.flow] of a [width] × [height] picture.
     */
    fun of(flow: FloatArray, width: Int, height: Int, x: Double, y: Double, w: Double, h: Double, others: List<DoubleArray> = emptyList()): DoubleArray? {
        val st = com.motionscout.motion.MotionResult.FLOW_STEP
        val gw = width / st; val gh = height / st
        if (flow.size != 2 * gw * gh) return null
        val near = others.filter { it[0] < x + 2 * w && it[0] + it[2] > x - w && it[1] < y + 2 * h && it[1] + it[3] > y - h }
        // of two overlapping things the one reaching lower in the picture is in front
        val front = near.filter { it[1] + it[3] > y + h }
        fun g(v: Double, n: Int) = (v / st).roundToInt().coerceIn(0, n - 1)
        fun on(l: List<DoubleArray>, px: Int, py: Int) = l.any { px * st >= it[0] && px * st <= it[0] + it[2] && py * st >= it[1] && py * st <= it[1] + it[3] }
        val cx = ArrayList<Float>(); val cy = ArrayList<Float>(); var core = 0
        for (py in g(y + 0.1 * h, gh)..g(y + 0.85 * h, gh)) for (px in g(x + 0.2 * w, gw)..g(x + 0.8 * w, gw)) {
            core++
            if (on(front, px, py)) continue
            val i = 2 * (py * gw + px); cx += flow[i]; cy += flow[i + 1]
        }
        if (cx.size < 2 || cx.size < 0.4 * core) return null
        val m = max(4.0, max(0.35 * min(w, h), 0.25 * w))
        val rx = ArrayList<Float>(); val ry = ArrayList<Float>()
        val bx0 = g(x, gw); val bx1 = g(x + w, gw); val by1 = g(y + h, gh)
        for (py in g(y + 0.3 * h, gh)..g(y + h + m, gh)) for (px in g(x - m, gw)..g(x + w + m, gw)) {
            if (px in bx0..bx1 && py <= by1) continue
            if (on(near, px, py)) continue
            val i = 2 * (py * gw + px); rx += flow[i]; ry += flow[i + 1]
        }
        if (rx.size < 6) return null
        fun med(a: ArrayList<Float>): Double { a.sort(); return a[a.size / 2].toDouble() }
        return doubleArrayOf(med(cx) - med(rx), med(cy) - med(ry))
    }

    /** Length of the mean of the [looks] (noise cancels, a steady motion stays). */
    fun mean(looks: Collection<DoubleArray>): Double = if (looks.isEmpty()) 0.0 else hypot(looks.sumOf { it[0] } / looks.size, looks.sumOf { it[1] } / looks.size)
}

/** One finished detection pass: [boxes] of the frame taken at [atNs], looked for in [covered] (x0, y0, x1, y1, work px). */
class DetectorPass(val atNs: Long, val boxes: List<DetectedBox>, val covered: DoubleArray)

data class FollowConfig(
    val enabled: Boolean = true,
    /** ByteTrack: a detection this sure starts an object; one at least [matchScore] continues any; a weaker one only a confirmed one it overlaps. */
    val startScore: Double = 0.5,
    val matchScore: Double = 0.35,
    /** Detections of one kind overlapping more than this are one (the detectors' own duplicates; two models see the same car). */
    val sameIou: Double = 0.6,
    /** Smaller side (work px) a detection needs to start an object. */
    val minSidePx: Double = 4.0,
    /**
     * The object tracker: OC-SORT over the detections, one update per pass. Detector boxes are far steadier than motion
     * boxes (log-size noise ~0.05 against 0.12), so its filters follow them closely: a car coming fast keeps its box.
     */
    val tracker: TrackerConfig = TrackerConfig(verify = false, hold = false, minHits = 3, maxLostS = 2.0, maxGapS = 1.0,
        filter = FilterParams(sizeNoise = 0.06, sizeAccel = 0.5, aspectNoise = 0.05, aspectWalk = 0.6, cvAccel = 1.0)),
    /** An object no pass found for this long (s) is still drawn as seen: detectors blink. After that it is lost (kept [TrackerConfig.maxLostS]). */
    val blinkS: Double = 0.2,
    /** An object with less than this share of its box still in the picture has left it. */
    val minVisible: Double = 0.35,
    /**
     * Proof that it moves: its own motion (the residual flow inside it less the residual flow beside it, which the
     * camera's travel moves alike), averaged over the looks of the last [proofS] seconds (at least [proofLooks]), at least this long (work px per frame):
     * living things, and vehicles and bicycles (which stand parked, and a camera riding past makes them seem to move).
     * Measured on the public clips: standing 0.01–0.16, walking and driving 0.2–3.
     */
    val aliveFlowPx: Double = 0.2,
    val thingFlowPx: Double = 0.35,
    /**
     * While the camera travels, a parked thing nearer than what is behind it drifts straight away from the point the
     * camera heads for (the epipole). For vehicles and bicycles that part of the motion counts only beyond this (px per
     * frame): crossing it or coming towards that point is their own.
     */
    val outwardFreePx: Double = 1.0,
    /** A vehicle or bicycle found again after this long (s) has to prove again that it moves: it may be the parked one behind. */
    val thingGapS: Double = 0.4,
    val proofS: Double = 0.3,
    val proofLooks: Int = 4,
    /** ... or, with a camera that does not travel, a straight way of at least this many px and sizes from where it was first seen. */
    val travelPx: Double = 8.0,
    val travelSizes: Double = 0.4,
    /** Frames kept to look back at when a pass answers late. */
    val keepFrames: Int = 30,
)

/**
 * D-059 (Mark, 2026-12-22: "make it follow objects better, if you need to spend more computational power you can … as
 * little noise as possible"): follows whole objects from the detector's boxes. Until D-058 a track could only begin with
 * a moving region, mostly a piece of a person, and the detector corrected it; now each detected object is a track of its
 * own ([ObjectTracker], OC-SORT, with ByteTrack's second look at weak detections), and motion only proves that it moves.
 *
 * A pass answers some frames after the frame it looked at. The object tracker runs at the passes' own times (camera
 * motion composed over the frames between them); [now] carries its objects on to the newest frame with their own motion
 * and the camera's, so a late answer does not leave a box behind. Not thread-safe (the motion thread).
 */
class ObjectFollower(val cfg: FollowConfig = FollowConfig(), private val ids: TrackIds = TrackIds()) {
    private class Step(val ts: Long, val h: DoubleArray?, val hSize: DoubleArray?, val flow: FloatArray?, val travelling: Boolean, val zoomedIn: Boolean, val epipole: DoubleArray?)
    private class Obj {
        var lastSeenNs = 0L
        /** Its own motion against its surroundings at the last looks, and when (s). */
        val own = ArrayDeque<DoubleArray>()
        var moves = false
        var kind = ObjectKind.CRAFT
    }

    val tracker = ObjectTracker(cfg.tracker, ids)
    private val steps = ArrayDeque<Step>()
    private val objs = HashMap<Int, Obj>()
    private var passNs = Long.MIN_VALUE
    private var last: TrackFrame? = null
    private var w = 0; private var h = 0
    private var k: Intrinsics? = null
    /** Numbers taken over from a motion track that was shown first (the follower's own number → the number shown). */
    private val shownAs = HashMap<Int, Int>()
    var passes = 0L; private set
    var stalePasses = 0L; private set
    var proven = 0L; private set

    fun reset() { tracker.reset(); steps.clear(); objs.clear(); shownAs.clear(); passNs = Long.MIN_VALUE; last = null }

    /** The newest pass is at most [maxAgeS] old (else the detector is off, or far behind). */
    fun fresh(nowNs: Long, maxAgeS: Double = 1.0) = passNs != Long.MIN_VALUE && (nowNs - passNs) / 1e9 <= maxAgeS

    /** Every motion frame, before [now]: [h] and [hSize] move the last frame's picture to this one (null: did not move). */
    fun onFrame(ts: Long, h: DoubleArray?, hSize: DoubleArray?, flow: FloatArray?, travelling: Boolean, width: Int, height: Int, intrinsics: Intrinsics?, zoomedIn: Boolean = false, epipole: DoubleArray? = null) {
        w = width; this.h = height; k = intrinsics
        steps.addLast(Step(ts, h, hSize, flow, travelling, zoomedIn, epipole))
        while (steps.size > cfg.keepFrames) steps.removeFirst()
    }

    /** The camera's motion from the frame at [from] to the one at [to] (both kept); null: identity. */
    private fun chain(from: Long, to: Long, size: Boolean): DoubleArray? {
        var m: DoubleArray? = null
        for (s in steps) if (s.ts > from && s.ts <= to) { val x = (if (size) s.hSize else s.h) ?: continue; m = m?.let { SmallMat.mul(x, it, 3, 3, 3) } ?: x }
        return m
    }

    fun onPass(p: DetectorPass) {
        if (!cfg.enabled) return
        val step = steps.lastOrNull { it.ts == p.atNs }
        // of a frame no longer kept, from before a restart, or overtaken by a newer pass
        if (step == null || p.atNs <= passNs) { stalePasses++; return }
        if (passNs != Long.MIN_VALUE && steps.first().ts > passNs) { tracker.reset(); objs.clear(); shownAs.clear() } // the frames between are gone
        passes++
        val boxes = dedupe(p.boxes)
        fun obs(b: DetectedBox) = Observation(b.x0, b.y0, b.w, b.h, kind = b.kind.ordinal, mayStart = b.score >= cfg.startScore && min(b.w, b.h) >= cfg.minSidePx)
        val strong = boxes.filter { it.score >= cfg.matchScore }; val weak = boxes.filter { it.score < cfg.matchScore }
        val full = p.covered[0] <= 0 && p.covered[1] <= 0 && p.covered[2] >= w - 1 && p.covered[3] >= h - 1
        val tf = tracker.update(strong.map(::obs), chain(passNs, p.atNs, false), p.atNs, w, h, k, chain(passNs, p.atNs, true) ?: chain(passNs, p.atNs, false), weak.map(::obs),
            zoomedIn = step.zoomedIn, covered = if (full) null else p.covered)
        passNs = p.atNs; last = tf
        val alive = tf.tracks.mapTo(HashSet()) { it.id }
        objs.keys.retainAll(alive); shownAs.keys.retainAll(alive)
        for (t in tf.tracks) {
            val o = objs.getOrPut(t.id) { Obj() }
            if (!t.seen) continue
            boxes.maxByOrNull { b -> overlap(t, b) }?.let { o.kind = it.kind }
            if (o.lastSeenNs != 0L && (p.atNs - o.lastSeenNs) / 1e9 > cfg.thingGapS) { o.own.clear(); if (!o.kind.alive) o.moves = false }
            o.lastSeenNs = p.atNs
            step.flow?.let { fl -> OwnMotion.of(fl, w, h, t.x, t.y, t.w, t.h, tf.tracks.filter { it.id != t.id && it.seen }.map { doubleArrayOf(it.x, it.y, it.w, it.h) })?.let { d0 -> val d = if (o.kind.alive) d0 else withoutParallax(d0, t, step.epipole); o.own.addLast(doubleArrayOf(d[0], d[1], p.atNs / 1e9)); while (p.atNs / 1e9 - o.own.first()[2] > cfg.proofS) o.own.removeFirst() } }
            if (!o.moves && t.state != TrackState.TENTATIVE && proof(o, t, step.travelling)) { o.moves = true; proven++ }
        }
    }

    /** [d] less what the camera's travel can explain for a still thing at [t]: up to [FollowConfig.outwardFreePx] away from the epipole [e] (homogeneous). */
    private fun withoutParallax(d: DoubleArray, t: TrackOut, e: DoubleArray?): DoubleArray {
        if (e == null || e.size != 3) return d
        val s = if (e[2] < 0) -1.0 else 1.0
        val ux = s * (t.cx * e[2] - e[0]); val uy = s * (t.cy * e[2] - e[1]); val n = hypot(ux, uy)
        if (n < 1e-9) return d
        val out = (d[0] * ux + d[1] * uy) / n
        val drop = out.coerceIn(0.0, cfg.outwardFreePx)
        return doubleArrayOf(d[0] - drop * ux / n, d[1] - drop * uy / n)
    }

    private fun proof(o: Obj, t: TrackOut, travelling: Boolean): Boolean {
        if (o.own.size >= cfg.proofLooks && o.own.last()[2] - o.own.first()[2] >= cfg.proofS / 2 && OwnMotion.mean(o.own) >= if (o.kind.alive) cfg.aliveFlowPx else cfg.thingFlowPx) return true
        return !travelling && t.travelPx >= max(cfg.travelPx, cfg.travelSizes * sqrt(t.w * t.h))
    }

    /** A motion track lies inside object [id] and has moved for sure: so does the object. [shownId]: the number it was shown under, kept if the object was not shown yet. */
    fun provenBy(id: Int, shownId: Int?) {
        val o = objs[id] ?: return
        if (o.moves) return
        o.moves = true; proven++
        if (shownId != null) shownAs[id] = shownId
    }

    /** The detectors see one thing twice: the surer box of overlapping ones of one kind. */
    private fun dedupe(b: List<DetectedBox>): List<DetectedBox> {
        val out = ArrayList<DetectedBox>()
        for (x in b.sortedByDescending { it.score }) if (out.none { it.kind == x.kind && it.iou(x) > cfg.sameIou }) out += x
        return out
    }

    private fun overlap(t: TrackOut, b: DetectedBox): Double = DetectedBox(t.x, t.y, t.x + t.w, t.y + t.h, 0.0, b.kind).iou(b)

    /** One object as it is on the newest frame: [out] (its number is the one shown), its filters, whether it was proven to move. */
    class Now(val id: Int, val out: TrackOut, val filters: Filters, val moves: Boolean, val kind: ObjectKind)

    /** The objects carried on to the newest frame ([ts]). */
    fun now(ts: Long): List<Now> {
        val tf = last ?: return emptyList()
        val dt = max(0.0, (ts - passNs) / 1e9)
        val hc = chain(passNs, ts, false); val hs = chain(passNs, ts, true) ?: hc
        return tf.tracks.mapNotNull { t ->
            val o = objs[t.id] ?: return@mapNotNull null
            val f0 = tf.filtersOf(t.id) ?: return@mapNotNull null
            val f = f0.carried(dt, hc, hs)
            // the box as far as it is in the picture (the detector's boxes end at its edge too)
            val raw = f.box()
            val x0 = raw[0].coerceIn(0.0, w.toDouble()); val y0 = raw[1].coerceIn(0.0, h.toDouble())
            val x1 = (raw[0] + raw[2]).coerceIn(0.0, w.toDouble()); val y1 = (raw[1] + raw[3]).coerceIn(0.0, h.toDouble())
            val inView = (x1 - x0) * (y1 - y0) >= cfg.minVisible * raw[2] * raw[3]
            val b = if (inView) doubleArrayOf(x0, y0, x1 - x0, y1 - y0) else raw
            val unseen = (ts - o.lastSeenNs) / 1e9
            val seen = inView && unseen <= max(cfg.blinkS, dt + 1e-9)
            val state = when { !o.moves || t.state == TrackState.TENTATIVE -> TrackState.TENTATIVE; seen -> TrackState.CONFIRMED; else -> TrackState.LOST }
            val c = f.centre.mean()
            val id = shownAs[t.id] ?: t.id
            Now(t.id, t.copy(id = id, state = state, seen = seen, x = b[0], y = b[1], w = b[2], h = b[3], vx = c[2], vy = c[3], whole = true, held = false, unseenS = unseen), f, o.moves, o.kind)
        }
    }

    companion object {
        /** The camera travels when an epipole was seen at most this many frames ago (parallax: no way measured in the picture is proof). */
        const val TRAVEL_HOLD_FRAMES = 30
    }
}
