package com.motionscout.track

import com.motionscout.core.Stats
import com.motionscout.motion.BlobAssociator
import com.motionscout.motion.Intrinsics
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 4 proof scenarios (D-046): synthetic trajectories with ground truth, no images. Boxes are defined in a
 * reference view (the camera at rest) of 320 × 240 work px at 30 fps and seen through a still or a panning camera
 * (a rotation homography K·R(t)·K⁻¹ with the ultrawide's focal length, sway plus hand tremor). Measured boxes get
 * noise: centre 3 % of the size + 0.2 px, width and height 5 % each (1 σ). Used by the JVM tests and by the probe's
 * on-device self-test, so both run the same code.
 */
object TrackScenarios {
    const val W = 320
    const val H = 240
    const val FPS = 30.0
    /** Ultrawide at 320 px: hFOV 96.9° (Phase 0 probe) → f = 160 / tan(48.45°). */
    val K = Intrinsics.fromHfov(W, H, 96.9)
    /** Frames after a track's first observation that are not scored (filters settle, N hits). */
    const val WARMUP = 30
    /** Look-ahead of the prediction check, frames (0.5 s). */
    const val AHEAD = 15
    /** X: the 0.5 s-ahead centre error must stay below this share of the box diagonal (median), see D-046. */
    const val MAX_ERROR = 0.25

    enum class Kind { STRAIGHT, ARC45, ARC90, STOP_GO, APPROACH, RECEDE, OCCLUSION, CROSSING, OCCLUSION_LONG }

    /** Ground truth: per object, its box [x, y, w, h] in the reference view for each frame. */
    class Truth(val kind: Kind, val boxes: List<Array<DoubleArray>>, val hidden: (Int, Int) -> Boolean, val expected: Radial,
                /** True time to contact per frame (s), approach/recede only. */
                val ttc: DoubleArray?) {
        val frames get() = boxes[0].size

        /** Object [o] overlaps another in frame [f]: the motion stage sees one blob for both. */
        fun merged(o: Int, f: Int): Boolean = boxes.indices.any { q -> q != o && overlap(boxes[o][f], boxes[q][f]) }
        fun merged(o: Int, fs: IntRange): Boolean = fs.any { it >= 0 && merged(o, it) }
    }

    private fun overlap(a: DoubleArray, b: DoubleArray) = a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]

    private fun box(cx: Double, cy: Double, w: Double, h: Double) = doubleArrayOf(cx - w / 2, cy - h / 2, w, h)

    fun truth(kind: Kind): Truth {
        val dt = 1 / FPS
        val v = 45.0 // px/s ≈ 1 box diagonal (20 × 40) per second: a person walking across at 10–15 m
        return when (kind) {
            Kind.STRAIGHT, Kind.OCCLUSION, Kind.OCCLUSION_LONG -> {
                val n = 150
                val b = Array(n) { i -> box(40 + v * i * dt, 140 + 5.0 * i * dt, 20.0, 40.0) }
                val hidden: (Int, Int) -> Boolean = when (kind) {
                    Kind.OCCLUSION -> { _, f -> f in 60 until 70 } // 10 frames (0.33 s)
                    Kind.OCCLUSION_LONG -> { _, f -> f in 50 until 110 } // 2 s: walking behind a parked car (~3 m at 1.4 m/s)
                    else -> { _, _ -> false }
                }
                Truth(kind, listOf(b), hidden, Radial.LATERAL, null)
            }
            Kind.ARC45, Kind.ARC90 -> {
                val wDeg = if (kind == Kind.ARC45) 45.0 else 90.0
                val n = if (kind == Kind.ARC45) 120 else 90 // 180° and 270°
                val w = Math.toRadians(wDeg)
                var x = 110.0; var y = 200.0; var vx = v; var vy = 0.0
                val b = Array(n) { i ->
                    if (i > 0) { // exact turn at constant rate, counter-clockwise on screen (y down)
                        val c = cos(-w * dt); val s = sin(-w * dt)
                        x += (s / -w) * vx - ((1 - c) / -w) * vy; y += ((1 - c) / -w) * vx + (s / -w) * vy
                        val nvx = c * vx - s * vy; val nvy = s * vx + c * vy; vx = nvx; vy = nvy
                    }
                    box(x, y, 20.0, 40.0)
                }
                Truth(kind, listOf(b), { _, _ -> false }, Radial.LATERAL, null)
            }
            Kind.STOP_GO -> {
                // move 1.2 s, slow down over 0.3 s, stand 1 s, speed up over 0.3 s, move again; repeated
                val n = 165
                var x = 30.0
                val b = Array(n) { i ->
                    val t = (i * dt) % 2.8
                    val sp = when {
                        t < 1.2 -> v
                        t < 1.5 -> v * (1.5 - t) / 0.3
                        t < 2.5 -> 0.0
                        else -> v * (t - 2.5) / 0.3
                    }
                    if (i > 0) x += sp * dt
                    box(x, 130.0, 20.0, 40.0)
                }
                Truth(kind, listOf(b), { _, _ -> false }, Radial.LATERAL, null)
            }
            Kind.APPROACH, Kind.RECEDE -> {
                // a person at 1.4 m/s along the line of sight, 10 m → 3 m (or back), 1.2 m drift sideways: size ∝ 1/Z
                val n = 150
                val z0 = if (kind == Kind.APPROACH) 10.0 else 3.0
                val vz = if (kind == Kind.APPROACH) -1.4 else 1.4
                val ttc = DoubleArray(n)
                val b = Array(n) { i ->
                    val z = z0 + vz * i * dt
                    ttc[i] = -z / vz // + approaching, − receding, like the tracker's τ
                    val xw = -0.6 + 0.24 * i * dt // m, sideways
                    val cx = W / 2.0 + K.fx * xw / z; val cy = H / 2.0 + K.fy * 0.2 / z
                    val hgt = K.fy * 1.7 / z
                    box(cx, cy, hgt / 2, hgt)
                }
                Truth(kind, listOf(b), { _, _ -> false }, if (kind == Kind.APPROACH) Radial.APPROACHING else Radial.RECEDING, ttc)
            }
            Kind.CROSSING -> {
                val n = 150
                val a = Array(n) { i -> box(40 + v * i * dt, 118.0, 20.0, 40.0) }
                val b = Array(n) { i -> box(280 - v * i * dt, 126.0, 20.0, 40.0) }
                Truth(kind, listOf(a, b), { _, _ -> false }, Radial.LATERAL, null)
            }
        }
    }

    /** Camera at frame [i]: reference view → image (row-major 3×3). Still = identity. */
    fun camera(i: Int, pan: Boolean, rnd: java.util.Random): DoubleArray {
        if (!pan) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val t = i / FPS
        val trem = Math.toRadians(0.05)
        val yaw = Math.toRadians(10.0) * sin(2 * PI * 0.25 * t) + trem * rnd.nextGaussian()
        val pitch = Math.toRadians(3.0) * sin(2 * PI * 0.5 * t) + trem * rnd.nextGaussian()
        val roll = Math.toRadians(1.0) * sin(2 * PI * 0.3 * t) + trem * rnd.nextGaussian()
        return rotationHomography(yaw, pitch, roll)
    }

    /** K · R · K⁻¹ for rotations about the camera's y (yaw), x (pitch) and z (roll) axes. */
    fun rotationHomography(yaw: Double, pitch: Double, roll: Double): DoubleArray {
        val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch); val cr = cos(roll); val sr = sin(roll)
        val ry = doubleArrayOf(cy, 0.0, sy, 0.0, 1.0, 0.0, -sy, 0.0, cy)
        val rx = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cp, -sp, 0.0, sp, cp)
        val rz = doubleArrayOf(cr, -sr, 0.0, sr, cr, 0.0, 0.0, 0.0, 1.0)
        val r = SmallMat.mul(SmallMat.mul(rz, rx, 3, 3, 3), ry, 3, 3, 3)
        val k = doubleArrayOf(K.fx, 0.0, K.cx, 0.0, K.fy, K.cy, 0.0, 0.0, 1.0)
        return SmallMat.mul(SmallMat.mul(k, r, 3, 3, 3), SmallMat.inv(k, 3)!!, 3, 3, 3)
    }

    /** A reference-view box seen through camera [c]: centre mapped, size scaled by the map's local area change. */
    fun see(c: DoubleArray, b: DoubleArray): DoubleArray {
        val x = b[0] + b[2] / 2; val y = b[1] + b[3] / 2
        val (u, v) = BlobAssociator.apply(c, x, y)
        val e = 0.5
        val (ux, vx) = BlobAssociator.apply(c, x + e, y); val (uy, vy) = BlobAssociator.apply(c, x, y + e)
        val s = sqrt(abs((ux - u) * (vy - v) - (uy - u) * (vx - v))) / e
        return box(u, v, b[2] * s, b[3] * s)
    }

    /** Per-frame observations as the tracker would get them (with noise, merges and occlusions). */
    class Run(val truth: Truth, val pan: Boolean, val seed: Long) {
        val cams: List<DoubleArray>
        val obs: List<List<Observation>>
        init {
            val rnd = java.util.Random(seed)
            cams = (0 until truth.frames).map { camera(it, pan, rnd) }
            obs = (0 until truth.frames).map { f ->
                val seen = truth.boxes.indices.filter { o -> !truth.hidden(o, f) }.map { o -> see(cams[f], truth.boxes[o][f]) }
                merged(seen).map { b ->
                    val s = sqrt(b[2] * b[3])
                    val pos = 0.03 * s + 0.2
                    val w = b[2] * (1 + 0.05 * rnd.nextGaussian()); val h = b[3] * (1 + 0.05 * rnd.nextGaussian())
                    val cx = b[0] + b[2] / 2 + pos * rnd.nextGaussian(); val cy = b[1] + b[3] / 2 + pos * rnd.nextGaussian()
                    Observation(cx - w / 2, cy - h / 2, w, h)
                }
            }
        }

        /** Overlapping objects make one motion blob (one connected region of the mask): their union box. */
        private fun merged(bs: List<DoubleArray>): List<DoubleArray> {
            if (bs.size < 2) return bs
            val a = bs[0]; val b = bs[1]
            val overlap = a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]
            if (!overlap) return bs
            val x0 = min(a[0], b[0]); val y0 = min(a[1], b[1])
            return listOf(doubleArrayOf(x0, y0, max(a[0] + a[2], b[0] + b[2]) - x0, max(a[1] + a[3], b[1] + b[3]) - y0))
        }

        /** Camera homography from frame [f] − 1 to [f]. */
        fun step(f: Int): DoubleArray? = if (f == 0) null else SmallMat.mul(cams[f], SmallMat.inv(cams[f - 1], 3)!!, 3, 3, 3)
    }

    @Serializable
    data class Score(
        val kind: String, val pan: Boolean, val imm: Boolean, val seeds: Int,
        val idSwitches: Int,
        /** Scored frames with a confirmed, seen track on each visible object. */
        val coverage: Double,
        /** 0.5 s-ahead centre error ÷ true box diagonal: median and 90th percentile over scored frames. */
        val errMedian: Double, val errP90: Double,
        /** Share of scored frames with the expected approaching / receding / lateral flag. */
        val radialOk: Double,
        /** |τ − true τ| / true τ, median (approach and recede only). */
        val ttcErrMedian: Double?,
        val frames: Int,
    )

    /** Tracks [seeds] runs of [kind] and scores them against the truth. */
    fun score(kind: Kind, pan: Boolean, seeds: IntRange, cfg: TrackerConfig = TrackerConfig()): Score {
        val t = truth(kind)
        var switches = 0; var scored = 0; var covered = 0; var radialOk = 0; var radialN = 0
        val errs = ArrayList<Double>(); val ttcErr = ArrayList<Double>()
        for (seed in seeds) {
            val run = Run(t, pan, seed.toLong())
            val tracker = ObjectTracker(cfg)
            val lastId = IntArray(t.boxes.size) { -1 }
            val firstSeen = IntArray(t.boxes.size) { -1 }
            for (f in 0 until t.frames) {
                val tf = tracker.update(run.obs[f], run.step(f), (f * 1e9 / FPS).toLong(), W, H, K)
                val live = tf.tracks.filter { it.state == TrackState.CONFIRMED && it.seen }
                // Objects seen on their own this frame (not hidden, not merged with another into one blob), matched one
                // to one to the confirmed tracks seen this frame (CLEAR-MOT style).
                val objs = t.boxes.indices.filter { o -> !t.hidden(o, f) && !t.merged(o, f) }
                val gts = objs.map { o -> see(run.cams[f], t.boxes[o][f]) }
                fun close(tr: TrackOut, gt: DoubleArray) = BlobAssociator.iou(tr.x, tr.y, tr.w, tr.h, gt) >= 0.2 ||
                    hypot(tr.cx - gt[0] - gt[2] / 2, tr.cy - gt[1] - gt[3] / 2) < 0.5 * hypot(gt[2], gt[3])
                val cost = Array(objs.size) { i -> DoubleArray(live.size) { j ->
                    if (close(live[j], gts[i])) 1 - BlobAssociator.iou(live[j].x, live[j].y, live[j].w, live[j].h, gts[i]) else 1e6 } }
                val asg = BlobAssociator.hungarian(cost)
                for ((i, o) in objs.withIndex()) {
                    if (firstSeen[o] < 0) firstSeen[o] = f
                    val m = asg[i].takeIf { it >= 0 && cost[i][it] < 1e6 }?.let { live[it] }
                    if (m != null) {
                        if (lastId[o] >= 0 && m.id != lastId[o]) switches++
                        lastId[o] = m.id
                    }
                    if (f < firstSeen[o] + WARMUP) continue
                    // The size filter settles for a second after two blobs merged: its flag is not scored then.
                    val settling = t.boxes.size > 1 && t.boxes.indices.any { q -> t.merged(q, f - WARMUP until f) }
                    scored++
                    if (m == null) continue
                    covered++
                    if (!settling) { radialN++; if (m.motion.radial == t.expected) radialOk++ }
                    t.ttc?.let { tt -> m.motion.ttcS?.let { ttcErr += abs(it - tt[f]) / abs(tt[f]) } }
                    if (f + AHEAD < t.frames) {
                        val p = tf.predict(m.id, AHEAD * 1000.0 / FPS) ?: continue
                        val truthAhead = see(run.cams[f], t.boxes[o][f + AHEAD]) // where it will be, seen by the camera of now
                        val diag = hypot(truthAhead[2], truthAhead[3])
                        errs += hypot(p.cx - truthAhead[0] - truthAhead[2] / 2, p.cy - truthAhead[1] - truthAhead[3] / 2) / diag
                    }
                }
            }
        }
        return Score(kind.name, pan, cfg.imm, seeds.count(), switches, covered.toDouble() / max(scored, 1),
            Stats.median(errs) ?: Double.NaN, Stats.percentile(errs, 90.0) ?: Double.NaN,
            radialOk.toDouble() / max(radialN, 1), if (ttcErr.isEmpty()) null else Stats.median(ttcErr), scored)
    }

    /** All scenarios, still and panning (the on-device self-test and the JVM proof). */
    fun all(seeds: IntRange, cfg: TrackerConfig = TrackerConfig()): List<Score> =
        listOf(false, true).flatMap { pan -> Kind.entries.map { score(it, pan, seeds, cfg) } }

    /** The Phase 4 pass rule: 0 id switches, median error < [MAX_ERROR], flags ≥ 95 %, coverage ≥ 95 %. */
    fun passes(s: Score) = s.idSwitches == 0 && s.errMedian < MAX_ERROR && s.radialOk >= 0.95 && s.coverage >= 0.95
}
