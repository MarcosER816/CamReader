package com.motionscout.track

import com.motionscout.motion.AttachedMap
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
     * What is [fixed] to the camera is no background either.
     * [flow]: [com.motionscout.motion.MotionResult.flow] of a [width] × [height] picture. Also that of the ring itself (last two values).
     */
    fun of(flow: FloatArray, width: Int, height: Int, x: Double, y: Double, w: Double, h: Double, others: List<DoubleArray> = emptyList(), fixed: AttachedMap? = null): DoubleArray? {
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
            if (on(near, px, py) || fixed != null && fixed.staysAt(px * st + 0.5, py * st + 0.5)) continue
            val i = 2 * (py * gw + px); rx += flow[i]; ry += flow[i + 1]
        }
        if (rx.size < 6) return null
        fun med(a: ArrayList<Float>): Double { a.sort(); return a[a.size / 2].toDouble() }
        val mx = med(rx); val my = med(ry)
        return doubleArrayOf(med(cx) - mx, med(cy) - my, mx, my)
    }

    /** Median residual flow (work px per frame) of the core of a box, points on [others] left out; null when too little of it is left. At most ~100 points. */
    fun core(flow: FloatArray, width: Int, height: Int, x: Double, y: Double, w: Double, h: Double, others: List<DoubleArray> = emptyList()): DoubleArray? {
        val st = com.motionscout.motion.MotionResult.FLOW_STEP
        val gw = width / st; val gh = height / st
        if (flow.size != 2 * gw * gh) return null
        val front = others.filter { it[1] + it[3] > y + h && it[0] < x + w && it[0] + it[2] > x && it[1] < y + h && it[1] + it[3] > y }
        val nx = (0.6 * w / st).roundToInt().coerceIn(1, 10); val ny = (0.7 * h / st).roundToInt().coerceIn(1, 10)
        val cx = FloatArray(nx * ny); val cy = FloatArray(nx * ny); var n = 0
        for (j in 0 until ny) for (i in 0 until nx) {
            val px = x + (0.2 + 0.6 * (i + 0.5) / nx) * w; val py = y + (0.12 + 0.7 * (j + 0.5) / ny) * h
            if (px < 0 || py < 0 || px >= width || py >= height || front.any { px >= it[0] && px <= it[0] + it[2] && py >= it[1] && py <= it[1] + it[3] }) continue
            val k = 2 * ((py / st).toInt().coerceAtMost(gh - 1) * gw + (px / st).toInt().coerceAtMost(gw - 1)); cx[n] = flow[k]; cy[n] = flow[k + 1]; n++
        }
        if (n < 2 || n < 0.4 * nx * ny) return null
        cx.sort(0, n); cy.sort(0, n)
        return doubleArrayOf(cx[n / 2].toDouble(), cy[n / 2].toDouble())
    }

    /** Length of the mean of the [looks] (noise cancels, a steady motion stays). */
    fun mean(looks: Collection<DoubleArray>): Double = if (looks.isEmpty()) 0.0 else hypot(looks.sumOf { it[0] } / looks.size, looks.sumOf { it[1] } / looks.size)
}

/**
 * One finished detection pass: [boxes] of the frame taken at [atNs], looked for in [covered] (x0, y0, x1, y1, work px).
 * D-061: [minSide] .. [maxSide]: larger side (work px) of the things this detector finds reliably. One outside it that it did not find is not missed.
 */
class DetectorPass(val atNs: Long, val boxes: List<DetectedBox>, val covered: DoubleArray, val minSide: Double = 0.0, val maxSide: Double = Double.MAX_VALUE) {
    fun sees(side: Double) = side in minSide..maxSide
}

data class FollowConfig(
    val enabled: Boolean = true,
    /** ByteTrack: a detection this sure starts an object; one at least [matchScore] continues any; a weaker one only a confirmed one it overlaps. */
    val startScore: Double = 0.5,
    val matchScore: Double = 0.35,
    /** Detections of one kind overlapping more than this are one (the detectors' own duplicates; two models see the same car). */
    val sameIou: Double = 0.6,
    /** Smaller side (work px) a detection needs to start an object. */
    val minSidePx: Double = 2.0,
    /**
     * The object tracker: OC-SORT over the detections, one update per pass. Detector boxes are far steadier than motion
     * boxes (log-size noise ~0.05 against 0.12), so its filters follow them closely: a car coming fast keeps its box.
     */
    val tracker: TrackerConfig = TrackerConfig(verify = false, hold = false, lookAtMiss = true, lostLook = 2.0, refindLook = 0.9, lookCheck = false, holdMinNcc = 0.75, holdMaxMovingFrames = 15, holdMaxS = 1.0, minHits = 3, maxLostS = 2.0, refindS = 5.0, swapLooks = 4, maxGapS = 1.0,
        filter = FilterParams(sizeNoise = 0.06, sizeAccel = 0.5, aspectNoise = 0.05, aspectWalk = 0.6, cvAccel = 1.0)),
    /** An object no pass found for this long (s) is still drawn as seen: detectors blink. After that it is lost (kept [TrackerConfig.maxLostS]). */
    val blinkS: Double = 0.2,
    /**
     * D-061: an object a pass did not find is gone at once, without waiting [blinkS], when objects in front of it cover
     * this share of its box, or its look is not there (NCC below [hideNcc]). A blinking detector leaves the look in place.
     */
    val hideCover: Double = 0.5,
    val hideNcc: Double = 0.4,
    /** D-062: a box stays this long (s) instead of [blinkS] while the picture in it still looks like the object (NCC of [stayNcc] and more at the last pass, which missed it). */
    val stayS: Double = 0.5,
    val stayNcc: Double = 0.8,
    /** An object with less than this share of its box still in the picture has left it. */
    val minVisible: Double = 0.35,
    /**
     * Proof that it moves: its own motion (the residual flow inside it less the residual flow beside it, which the
     * camera's travel moves alike), averaged over the looks of the last [proofS] seconds (at least [proofLooks]), at least this long (work px per frame):
     * living things, and vehicles and bicycles (which stand parked, and a camera riding past makes them seem to move).
     * Measured on the public clips: standing 0.01–0.16, walking and driving 0.2–3.
     */
    val aliveFlowPx: Double = 0.2,
    /** D-061: ... with a travelling camera living things need this: people who stand, nearer than what is behind them, reached 0.30 there. */
    val aliveFlowTravelPx: Double = 0.35,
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
    /**
     * D-061: ... or, its own motion over the last [wayS] seconds adds up to this many px and this share of its size: slow
     * but steady (a far walker, a car rolling up). With a travelling camera only for living things.
     */
    val wayS: Double = 1.0,
    val wayPx: Double = 2.5,
    val waySizes: Double = 0.18,
    /** D-061: ... this many times as much with a travelling camera (somebody who stands drifts there too). */
    val wayTravel: Double = 2.0,
    /**
     * D-061: ... or, with a camera that does not travel, its box moved away from where it was: both its left and right (or
     * top and bottom) edges the same way against the background, by this many px and this share of its size. One edge
     * alone is something passing in front of it. Vehicles stand parked while others pass and cover them: more. Means of [boxMean] boxes, compared over the last [boxLooks].
     */
    val aliveMovePx: Double = 1.5,
    val aliveMoveSizes: Double = 0.25,
    /**
     * D-062: ... for living things only this far while the camera stands still, as every turn of the camera adds an error
     * to where a box was: [cameraError] px per px the picture went there since, up to [aliveMovePx].
     */
    val stillMovePx: Double = 0.9,
    val stillMoveSizes: Double = 0.15,
    val cameraError: Double = 0.03,
    val thingMovePx: Double = 2.5,
    val thingMoveSizes: Double = 0.4,
    /**
     * D-061: ... or, with a camera that does not travel, it came closer or went away: its box grew or shrank in width
     * and in height by [boxGrow], comparing means of [boxMean] boxes nothing else touched, over the last [boxLooks].
     */
    val boxGrow: Double = 1.15,
    /** D-062: ... this much when something else touched the box: what passes in front changes one side, not both (cars in a queue touch each other all the time); 0: not then. */
    val touchedGrow: Double = 1.3,
    val boxMean: Int = 3,
    val boxLooks: Int = 90,
    /**
     * D-061: ... and at most this long (s), living things and the rest: the error of the camera's motion adds up, and after
     * some seconds everything that stands has "moved". A far walker needs the longer look, a car that drives does not.
     */
    val aliveBoxS: Double = 2.5,
    val thingBoxS: Double = 1.5,
    /**
     * D-061: between two passes, and while a pass answers late, an object goes where the picture inside its box went
     * ([OwnMotion.core], measured on every frame), not where its last velocity points: 1 = only that, 0 = only the
     * velocity. Not for boxes narrower than [flowMinSide] px: the flow there is that of the background.
     */
    val flowCarry: Double = 1.0,
    val flowMinSide: Double = 6.0,
    /** D-061: a newly found object is looked back at over this many frames: whether it moved before it was found. */
    val lookBack: Int = 9,
    /** D-061: ... a vehicle's boxes that something else touched (it may cover a part of it) have to move this many times as far. */
    val touched: Double = 2.0,
    /**
     * D-061: with a camera that does not travel, motion inside a box is only believed when the box went there too: at
     * least this share of the way the flow says it came in the last [wayS] seconds. Someone walking past a parked car
     * makes the picture there move, but not the car's box. 0: off.
     */
    val agree: Double = 0.4,
    /** ... also asked of a vehicle whose motion a moving region proves. */
    val agreeRegion: Boolean = true,
    /**
     * D-061: a bicycle or motorcycle that stays at the same place of a person who really moves is ridden or pushed: over
     * this many passes in a row (0: off) their centres' distance changes at most by [rideDrift] of its size.
     */
    val ridePasses: Int = 5,
    val rideDrift: Double = 0.15,
    /** D-061: what is fixed to the camera ([AttachedMap]) is left out of the background beside an object, and an object it cuts needs proof of its own. */
    val fixedAware: Boolean = true,
    /** D-061: a box of which others of its kind cover at most this share is seen alone: its look ([BodyLook]) is its own. */
    val aloneShare: Double = 0.35,
    /** D-062: share of the background that moves against the camera's motion when the camera travels ([TravelSense]); 0: not used. */
    val travelShare: Double = 0.38,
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
    private class Step(val ts: Long, val h: DoubleArray?, val hSize: DoubleArray?, val flow: FloatArray?, val travelling: Boolean, val zoomedIn: Boolean, val epipole: DoubleArray?, val work: ByteArray?, val pace: Double, var chroma: ByteArray?)
    /** D-061: what is fixed to the camera (a pole, handlebars). */
    private var fixed: AttachedMap? = null
    private class Obj {
        var lastSeenNs = 0L
        /** Its own motion against its surroundings at the last looks, and when (s). */
        val own = ArrayDeque<DoubleArray>()
        var moves = false
        var kind = ObjectKind.CRAFT
        /** D-061: behind something, or its look is gone: not drawn until it is found again. */
        var hidden = false
        /** D-062: how much the picture there looked like it when the last pass missed it (NCC). */
        var look = 0.0
        /** D-061: something fixed to the camera hid a part of it once: how far it is from where it was first seen is not all its own way. */
        var cut = false
        /** D-061: its detected boxes (edges), moved with the camera since; last value 1: whole and nothing else touched it, 0.5: it reached the picture's edge, 0: something touched it, -1: something fixed to the camera hid a part of it; when (s); how far the picture went there since (px). */
        val boxes = ArrayDeque<DoubleArray>()
        /** D-061: its centre carried by the flow up to [flowNs]; NaN: starts from the last pass. */
        var fx = Double.NaN; var fy = 0.0; var flowNs = 0L
        /** Its own motion of the last [FollowConfig.wayS] seconds: px since the look before, time (s). */
        val way = ArrayDeque<DoubleArray>()
        /** D-061: a bicycle's place relative to a person it overlaps (the person's id → the last passes' distance x, y, in its sizes). */
        val riders = HashMap<Int, ArrayDeque<DoubleArray>>()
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
    /** Tests: every look at a found object, with its own motion against its surroundings. */
    internal var onLook: ((TrackOut, ObjectKind, Long, Boolean, DoubleArray?, DoubleArray?) -> Unit)? = null
    /** Tests: what proved each object. */
    internal val why = HashMap<Int, String>(); private var by = ""
    var passes = 0L; private set
    var stalePasses = 0L; private set
    var proven = 0L; private set

    fun reset() { tracker.reset(); steps.clear(); objs.clear(); shownAs.clear(); passNs = Long.MIN_VALUE; last = null }

    /**
     * D-063: another lens or zoom: it may show every colour differently (6 levels of U and V are enough for half of the people
     * not to look like themselves), so what was learned of colours is dropped; the grey looks stay.
     */
    fun forgetColour() { tracker.forgetColour(); for (s in steps) s.chroma = null }

    /** The newest pass is at most [maxAgeS] old (else the detector is off, or far behind). */
    fun fresh(nowNs: Long, maxAgeS: Double = 1.0) = passNs != Long.MIN_VALUE && (nowNs - passNs) / 1e9 <= maxAgeS

    /** Every motion frame, before [now]: [h] and [hSize] move the last frame's picture to this one (null: did not move); [pairS]: the time between them. */
    fun onFrame(ts: Long, h: DoubleArray?, hSize: DoubleArray?, flow: FloatArray?, travelling: Boolean, width: Int, height: Int, intrinsics: Intrinsics?, zoomedIn: Boolean = false, epipole: DoubleArray? = null, work: ByteArray? = null, attached: AttachedMap? = null, pairS: Double = FRAME_S, chroma: ByteArray? = null) {
        w = width; this.h = height; k = intrinsics; fixed = attached.takeIf { cfg.fixedAware }
        steps.addLast(Step(ts, h, hSize, flow, travelling, zoomedIn, epipole, work, if (pairS > 0) (FRAME_S / pairS).coerceIn(0.1, 2.0) else 1.0, chroma))
        while (steps.size > cfg.keepFrames) steps.removeFirst()
        look(steps.last())
    }

    /** D-061: every frame, not only when the detector answers: does each object found lately move against what is beside it? */
    private fun look(step: Step) {
        val flow = step.flow ?: return
        val seen = now(step.ts).filter { it.out.seen }
        val at = seen.map { doubleArrayOf(it.out.x, it.out.y, it.out.w, it.out.h) }
        for ((i, n) in seen.withIndex()) {
            val o = objs[n.id] ?: continue
            // the part of it that is not beside something fixed to the camera
            val b = if (fixed == null) at[i] else fixed?.clear(n.out.x, n.out.y, n.out.w, n.out.h)
            val raw = b?.let { OwnMotion.of(flow, w, h, it[0], it[1], it[2], it[3], at.filterIndexed { j, _ -> j != i }, fixed) }
            if (raw != null) o.add(own(raw, o, n.out.cx, n.out.cy, step), step)
            onLook?.invoke(n.out.copy(id = n.id), o.kind, step.ts, step.travelling, raw, step.epipole)
            if (!o.moves && n.confirmed && proof(o, n.out, step.travelling)) { o.moves = true; proven++; why[n.id] = by }
        }
    }

    private fun own(d: DoubleArray, o: Obj, cx: Double, cy: Double, s: Step) = if (o.kind.alive) d else withoutParallax(d, cx, cy, s.epipole)

    /** D-062: [own] is a speed, px per 1/30 s also when frames were dropped; [way] adds up what was moved. */
    private fun Obj.add(d: DoubleArray, s: Step) {
        val t = s.ts / 1e9
        own.addLast(doubleArrayOf(d[0] * s.pace, d[1] * s.pace, t)); while (t - own.first()[2] > cfg.proofS) own.removeFirst()
        way.addLast(doubleArrayOf(d[0], d[1], t)); while (t - way.first()[2] > cfg.wayS) way.removeFirst()
    }

    /** D-061: how a newly found object moved in the frames before it was found: its box carried back by the flow and the camera. */
    private fun lookBack(o: Obj, t: TrackOut, atNs: Long, others: List<DoubleArray>) {
        var cx = t.cx; var cy = t.cy; val back = ArrayList<Pair<DoubleArray, Step>>()
        for (s in steps.filter { it.ts <= atNs }.takeLast(cfg.lookBack).asReversed()) {
            val flow = s.flow ?: break
            val x = cx - t.w / 2; val y = cy - t.h / 2
            if (x < 0 || y < 0 || x + t.w > w || y + t.h > h) break
            OwnMotion.of(flow, w, h, x, y, t.w, t.h, others, fixed)?.let { back += own(it, o, cx, cy, s) to s }
            val d = OwnMotion.core(flow, w, h, x, y, t.w, t.h, others) ?: break
            cx -= d[0]; cy -= d[1]
            s.h?.let { SmallMat.inv(it, 3) }?.let { m -> val p = com.motionscout.motion.BlobAssociator.apply(m, cx, cy); cx = p.first; cy = p.second }
        }
        for ((d, s) in back.asReversed()) o.add(d, s)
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
        val full = p.covered[0] <= 0 && p.covered[1] <= 0 && p.covered[2] >= w - 1 && p.covered[3] >= h - 1
        // D-062: a box that ends at the edge of a crop, inside the picture, is a piece of something
        val boxes = dedupe(if (full) p.boxes else p.boxes.filterNot { cutBy(it, p.covered) })
        fun obs(b: DetectedBox) = Observation(b.x0, b.y0, b.w, b.h, kind = b.kind.ordinal, mayStart = b.score >= cfg.startScore && min(b.w, b.h) >= cfg.minSidePx,
            look = if (cfg.tracker.swapLooks > 0) step.work?.let { BodyLook.of(it, w, h, b.x0, b.y0, b.w, b.h, step.chroma) } else null,
            alone = boxes.none { it !== b && it.kind == b.kind && (min(it.x1, b.x1) - max(it.x0, b.x0)).coerceAtLeast(0.0) * (min(it.y1, b.y1) - max(it.y0, b.y0)).coerceAtLeast(0.0) > cfg.aloneShare * b.w * b.h })
        val strong = boxes.filter { it.score >= cfg.matchScore }; val weak = boxes.filter { it.score < cfg.matchScore }
        val cam = chain(passNs, p.atNs, false)
        val tf = tracker.update(strong.map(::obs), cam, p.atNs, w, h, k, chain(passNs, p.atNs, true) ?: cam, weak.map(::obs),
            image = step.work, zoomedIn = step.zoomedIn, covered = if (full) null else p.covered, sees = p::sees)
        if (cam != null) for (o in objs.values) for (b in o.boxes) {
            val s = scaleAt(cam, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2)
            b[6] += hypot(s[0] - (b[0] + b[2]) / 2, s[1] - (b[1] + b[3]) / 2)
            val bw = (b[2] - b[0]) * s[2] / 2; val bh = (b[3] - b[1]) * s[2] / 2
            b[0] = s[0] - bw; b[2] = s[0] + bw; b[1] = s[1] - bh; b[3] = s[1] + bh
        }
        // numbers given back after a crossing: what was measured of the boxes stays with them; both had been shown to move or not
        for ((a, b) in tracker.swapped) { val oa = objs.remove(a); val ob = objs.remove(b); oa?.let { objs[b] = it }; ob?.let { objs[a] = it }; if (oa != null && ob != null && oa.kind.alive) { val m = oa.moves || ob.moves; oa.moves = m; ob.moves = m } }
        passNs = p.atNs; last = tf
        val alive = tf.tracks.mapTo(HashSet()) { it.id }
        objs.keys.retainAll(alive); shownAs.keys.retainAll(alive)
        for (o in objs.values) o.fx = Double.NaN
        for (t in tf.tracks) {
            var new = false
            val o = objs.getOrPut(t.id) { new = true; Obj() }
            val looked = (full || inside(t, p.covered)) && p.sees(max(t.w, t.h))
            if (!t.seen || t.held) {
                if (looked) { val l = tracker.lookOf(t.id); o.look = l ?: 0.0; o.hidden = behind(t, tf.tracks) || !t.held && (l ?: 1.0) < cfg.hideNcc }
                if (!t.seen) continue
            } else { o.hidden = false; o.look = 0.0 }
            if (!t.held) boxes.maxByOrNull { b -> overlap(t, b) }?.let { b ->
                o.kind = b.kind
                val alone = boxes.none { it !== b && it.x0 < b.x1 + 2 && it.x1 > b.x0 - 2 && it.y0 < b.y1 + 2 && it.y1 > b.y0 - 2 && !(it.kind == b.kind && it.iou(b) > cfg.sameIou) }
                val cut = fixed?.cuts(b.x0, b.y0, b.w, b.h) == true; if (cut) o.cut = true
                val clean = if (cut) -1.0 else if (!alone) 0.0 else if (b.x0 > 2 && b.y0 > 2 && b.x1 < w - 2 && b.y1 < h - 2) 1.0 else 0.5
                o.boxes.addLast(doubleArrayOf(b.x0, b.y0, b.x1, b.y1, clean, p.atNs / 1e9, 0.0)); while (o.boxes.size > cfg.boxLooks || o.boxes.last()[5] - o.boxes.first()[5] > if (o.kind.alive) cfg.aliveBoxS else cfg.thingBoxS) o.boxes.removeFirst()
            }
            if (o.lastSeenNs != 0L && (p.atNs - o.lastSeenNs) / 1e9 > cfg.thingGapS) { o.own.clear(); o.way.clear(); if (!o.kind.alive) o.moves = false }
            o.lastSeenNs = p.atNs
            if (cfg.ridePasses > 0 && !o.moves && (o.kind == ObjectKind.BICYCLE || o.kind == ObjectKind.MOTORCYCLE) && !t.held) ridden(o, t, tf.tracks)
            if (new && t.seen) lookBack(o, t, p.atNs, tf.tracks.filter { it.id != t.id && it.seen }.map { doubleArrayOf(it.x, it.y, it.w, it.h) })
        }
    }

    /** [d] less what the camera's travel can explain for a still thing at ([cx], [cy]): up to [FollowConfig.outwardFreePx] away from the epipole [e] (homogeneous). */
    private fun withoutParallax(d: DoubleArray, cx: Double, cy: Double, e: DoubleArray?): DoubleArray {
        if (e == null || e.size != 3) return d
        val s = if (e[2] < 0) -1.0 else 1.0
        val ux = s * (cx * e[2] - e[0]); val uy = s * (cy * e[2] - e[1]); val n = hypot(ux, uy)
        if (n < 1e-9) return d
        val out = (d[0] * ux + d[1] * uy) / n
        val drop = out.coerceIn(0.0, cfg.outwardFreePx)
        return doubleArrayOf(d[0] - drop * ux / n, d[1] - drop * uy / n)
    }

    private fun proof(o: Obj, t: TrackOut, travelling: Boolean): Boolean {
        val agreed = travelling || agrees(o)
        if (agreed && o.own.size >= cfg.proofLooks && o.own.last()[2] - o.own.first()[2] >= cfg.proofS / 2 && OwnMotion.mean(o.own) >= if (!o.kind.alive) cfg.thingFlowPx else if (travelling) cfg.aliveFlowTravelPx else cfg.aliveFlowPx) { by = "flow"; return true }
        if (agreed && (o.kind.alive || !travelling) && o.way.size >= cfg.proofLooks && hypot(o.way.sumOf { it[0] }, o.way.sumOf { it[1] }) >= (if (travelling) cfg.wayTravel else 1.0) * max(cfg.wayPx, cfg.waySizes * sqrt(t.w * t.h))) { by = "way"; return true }
        if (travelling) return false
        if (t.travelPx >= max(cfg.travelPx, cfg.travelSizes * sqrt(t.w * t.h)) + if (o.cut) max(t.w, 0.5 * t.h) else 0.0) { by = "travel"; return true }
        by = "boxes"; return boxesMoved(o)
    }

    /** D-061: does it go with somebody who moves ([FollowConfig.ridePasses])? */
    private fun ridden(o: Obj, t: TrackOut, all: List<TrackOut>) {
        val size = sqrt(t.w * t.h); val here = HashSet<Int>()
        for (p in all) {
            val q = objs[p.id] ?: continue
            if (!p.seen || p.held || q.kind != ObjectKind.PERSON) continue
            if (min(p.x + p.w, t.x + t.w) - max(p.x, t.x) < 0.4 * min(p.w, t.w) || min(p.y + p.h, t.y + t.h) - max(p.y, t.y) < 0.2 * min(p.h, t.h)) continue
            here += p.id
            val d = o.riders.getOrPut(p.id) { ArrayDeque() }
            d.addLast(doubleArrayOf((p.cx - t.cx) / size, (p.cy - t.cy) / size)); while (d.size > cfg.ridePasses) d.removeFirst()
            val goes = q.moves && q.way.size >= cfg.proofLooks && hypot(q.way.sumOf { it[0] }, q.way.sumOf { it[1] }) >= max(cfg.wayPx, cfg.waySizes * sqrt(p.w * p.h))
            if (goes && d.size >= cfg.ridePasses && d.maxOf { it[0] } - d.minOf { it[0] } <= cfg.rideDrift && d.maxOf { it[1] } - d.minOf { it[1] } <= cfg.rideDrift) { o.moves = true; proven++; why[t.id] = "ridden"; return }
        }
        o.riders.keys.retainAll(here)
    }

    /** D-061: its box went where the flow inside it says ([FollowConfig.agree]), over the time both were looked at. */
    private fun agrees(o: Obj): Boolean {
        if (cfg.agree <= 0) return true
        val q = o.boxes; val end = q.lastOrNull()?.get(5) ?: return false
        val from = o.way.firstOrNull()?.get(2) ?: return false
        var fx = 0.0; var fy = 0.0; for (d in o.way) if (d[2] <= end) { fx += d[0]; fy += d[1] }
        val f = hypot(fx, fy); if (f < 1e-6) return false
        val b = q.filter { it[5] >= from - 0.1 }; val n = min(cfg.boxMean, b.size / 2); if (n < 1) return false
        fun c(l: List<DoubleArray>, k: Int) = l.sumOf { it[k] + it[k + 2] } / (2 * l.size)
        val a = b.subList(0, n); val z = b.subList(b.size - n, b.size)
        // the means lie half a stretch in from both ends: the way between them is that share of the whole
        val span = (z.sumOf { it[5] } - a.sumOf { it[5] }) / n; val share = (span / max(1e-6, end - from)).coerceIn(0.0, 1.0)
        return ((c(z, 0) - c(a, 0)) * fx + (c(z, 1) - c(a, 1)) * fy) / f >= cfg.agree * f * share
    }

    /** Where [m] moves (x, y), and how much it scales there. */
    private fun scaleAt(m: DoubleArray, x: Double, y: Double): DoubleArray {
        val d = m[6] * x + m[7] * y + m[8]; val u = (m[0] * x + m[1] * y + m[2]) / d; val v = (m[3] * x + m[4] * y + m[5]) / d
        val det = ((m[0] - u * m[6]) * (m[4] - v * m[7]) - (m[1] - u * m[7]) * (m[3] - v * m[6])) / (d * d)
        return doubleArrayOf(u, v, sqrt(kotlin.math.abs(det)))
    }

    /** Means of [FollowConfig.boxMean] of its boxes in a row, newest first; then the least of theirs (did something touch it?), and how far the picture went since. */
    private fun means(o: Obj): List<DoubleArray> {
        val n = cfg.boxMean; val q = o.boxes
        return (q.size - n downTo 0 step n).map { i -> DoubleArray(6) { j -> if (j == 4) (i until i + n).minOf { q[it][4] } else { var m = 0.0; for (k in i until i + n) m += q[k][if (j == 5) 6 else j]; m / n } } }
    }

    /** D-061: its box moved away ([FollowConfig.aliveMovePx]), or came closer or went away ([FollowConfig.boxGrow]). */
    private fun boxesMoved(o: Obj): Boolean {
        val q = means(o); val a = q.firstOrNull() ?: return false; val alive = o.kind.alive
        if (a[4] < 0) return false
        for (b in q) {
            if (b[4] < 0) continue
            val turned = if (cfg.aliveMovePx > cfg.stillMovePx) (cfg.cameraError * b[5] / (cfg.aliveMovePx - cfg.stillMovePx)).coerceAtMost(1.0) else 1.0
            fun limit(still: Double, turning: Double) = still + turned * (turning - still)
            val need = if (alive) max(limit(cfg.stillMovePx, cfg.aliveMovePx), limit(cfg.stillMoveSizes, cfg.aliveMoveSizes) * size(a)) else max(cfg.thingMovePx, cfg.thingMoveSizes * size(a))
            val k = need * if (alive || a[4] > 0 && b[4] > 0) 1.0 else cfg.touched
            fun both(i: Int) = (a[i] - b[i]) * (a[i + 2] - b[i + 2]) > 0 && min(kotlin.math.abs(a[i] - b[i]), kotlin.math.abs(a[i + 2] - b[i + 2])) >= k
            if (both(0) || both(1)) return true
            val grow = if (a[4] >= 1.0 && b[4] >= 1.0) cfg.boxGrow else if (cfg.touchedGrow > 0 && a[4] in 0.0..1.0 && a[4] != 0.5 && b[4] != 0.5) cfg.touchedGrow else continue
            val gw = (a[2] - a[0]) / (b[2] - b[0]); val gh = (a[3] - a[1]) / (b[3] - b[1])
            if (min(gw, gh) >= grow || max(gw, gh) <= 1 / grow) return true
        }
        return false
    }

    private fun size(b: DoubleArray) = sqrt(max(0.0, (b[2] - b[0]) * (b[3] - b[1])))

    /** Things in front (reaching lower in the picture), or bigger ones of its own kind (it is a piece of them), that a pass did find cover [FollowConfig.hideCover] of [t]. */
    private fun behind(t: TrackOut, all: List<TrackOut>): Boolean {
        val kind = objs[t.id]?.kind
        val front = all.filter { it.id != t.id && it.seen && !it.held && it.w * it.h > 0.5 * t.w * t.h && (it.y + it.h > t.y + 0.95 * t.h || objs[it.id]?.kind == kind) }
        if (front.isEmpty()) return false
        var n = 0
        for (i in 0 until 6) for (j in 0 until 6) { val px = t.x + (i + 0.5) / 6 * t.w; val py = t.y + (j + 0.5) / 6 * t.h; if (front.any { px >= it.x && px <= it.x + it.w && py >= it.y && py <= it.y + it.h }) n++ }
        return n >= cfg.hideCover * 36
    }

    /** All of it, as far as it is in the picture, lies in [c]. */
    private fun inside(t: TrackOut, c: DoubleArray) = max(t.x, 0.0) >= c[0] && min(t.x + t.w, w.toDouble()) <= c[2] && max(t.y, 0.0) >= c[1] && min(t.y + t.h, h.toDouble()) <= c[3]

    private fun cutBy(b: DetectedBox, c: DoubleArray) = c[0] > 0 && b.x0 < c[0] + CUT_PX || c[1] > 0 && b.y0 < c[1] + CUT_PX || c[2] < w - 1 && b.x1 > c[2] - CUT_PX || c[3] < h - 1 && b.y1 > c[3] - CUT_PX


    /** A motion track lies inside object [id] and has moved for sure: so does the object. [shownId]: the number it was shown under, kept if the object was not shown yet. */
    fun provenBy(id: Int, shownId: Int?, travelling: Boolean = true) {
        val o = objs[id] ?: return
        if (o.moves || (o.boxes.lastOrNull()?.get(4) ?: 0.0) < 0 || cfg.agreeRegion && !o.kind.alive && !travelling && !agrees(o)) return
        o.moves = true; proven++; why[id] = "region"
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
    class Now(val id: Int, val out: TrackOut, val filters: Filters, val moves: Boolean, val kind: ObjectKind, internal val confirmed: Boolean)

    /** D-061: moves [f] (an object carried on by its velocity to [ts]) to where the flow inside its box took it since the last pass, frame by frame. */
    private fun byFlow(o: Obj, f0: Filters, f: Filters, ts: Long) {
        val b = f.box(); val v = f0.centre.mean()
        if (min(b[2], b[3]) < cfg.flowMinSide) return
        if (o.fx.isNaN()) { o.fx = v[0]; o.fy = v[1]; o.flowNs = passNs }
        for (s in steps) {
            if (s.ts <= o.flowNs || s.ts > ts) continue
            s.h?.let { val p = com.motionscout.motion.BlobAssociator.apply(it, o.fx, o.fy); o.fx = p.first; o.fy = p.second }
            val d = s.flow?.let { OwnMotion.core(it, w, h, o.fx - b[2] / 2, o.fy - b[3] / 2, b[2], b[3]) }
            val dt = (s.ts - o.flowNs) / 1e9
            o.fx += d?.get(0) ?: (v[2] * dt); o.fy += d?.get(1) ?: (v[3] * dt); o.flowNs = s.ts
        }
        val c = f.centre.mean()
        f.centre.warp(doubleArrayOf(1.0, 0.0, cfg.flowCarry * (o.fx - c[0]), 0.0, 1.0, cfg.flowCarry * (o.fy - c[1]), 0.0, 0.0, 1.0))
    }

    /** The objects carried on to the newest frame ([ts]). */
    fun now(ts: Long): List<Now> {
        val tf = last ?: return emptyList()
        val dt = max(0.0, (ts - passNs) / 1e9)
        val hc = chain(passNs, ts, false); val hs = chain(passNs, ts, true) ?: hc
        return tf.tracks.mapNotNull { t ->
            val o = objs[t.id] ?: return@mapNotNull null
            val f0 = tf.filtersOf(t.id) ?: return@mapNotNull null
            val f = f0.carried(dt, hc, hs)
            if (cfg.flowCarry > 0 && ts > passNs) byFlow(o, f0, f, ts)
            // the box as far as it is in the picture (the detector's boxes end at its edge too)
            val raw = f.box()
            val x0 = raw[0].coerceIn(0.0, w.toDouble()); val y0 = raw[1].coerceIn(0.0, h.toDouble())
            val x1 = (raw[0] + raw[2]).coerceIn(0.0, w.toDouble()); val y1 = (raw[1] + raw[3]).coerceIn(0.0, h.toDouble())
            val inView = (x1 - x0) * (y1 - y0) >= cfg.minVisible * raw[2] * raw[3]
            val b = if (inView) doubleArrayOf(x0, y0, x1 - x0, y1 - y0) else raw
            val unseen = (ts - o.lastSeenNs) / 1e9
            val seen = inView && !o.hidden && unseen <= max(if (o.look >= cfg.stayNcc) max(cfg.stayS, cfg.blinkS) else cfg.blinkS, dt + 1e-9)
            val state = when { !o.moves || t.state == TrackState.TENTATIVE -> TrackState.TENTATIVE; seen -> TrackState.CONFIRMED; else -> TrackState.LOST }
            val c = f.centre.mean()
            val id = shownAs[t.id] ?: t.id
            Now(t.id, t.copy(id = id, state = state, seen = seen, x = b[0], y = b[1], w = b[2], h = b[3], vx = c[2], vy = c[3], whole = true, held = t.held, unseenS = unseen), f, o.moves, o.kind, t.state != TrackState.TENTATIVE)
        }
    }

    companion object {
        /** The camera travels when an epipole was seen at most this many frames ago (parallax: no way measured in the picture is proof). */
        const val TRAVEL_HOLD_FRAMES = 30
        /** The speeds of [FollowConfig] are px per this time (s). */
        const val FRAME_S = 1 / 30.0
        /** Work px from the edge of a crop: a box ending there goes on beyond it. */
        const val CUT_PX = 1.0
    }
}
