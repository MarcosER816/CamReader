package com.motionscout.track

import com.motionscout.motion.Blob
import com.motionscout.motion.BlobAssociator
import com.motionscout.motion.EgoMethod
import com.motionscout.motion.EgoMotion
import com.motionscout.motion.MotionResult
import kotlinx.serialization.Serializable

/**
 * D-059: synthetic scenes for following whole objects ([ObjectFollower] inside [TrackingStage], the app's own path): the
 * detector's boxes, the residual flow field and the motion regions are given. The JVM proof (ObjectFollowerTest) and the
 * probe's on-device tracker check run this same code. A person is 24 × 48 px, a car 60 × 30; 30 frames/s.
 */
object FollowScenarios {
    private const val W = 320
    private const val H = 240
    private const val DT = 33_333_333L

    /** What is where on a frame: a box and its own motion against the ground (px per frame, what the flow shows inside it). */
    private class Thing(val x: Double, val y: Double, val w: Double, val h: Double, val vx: Double, val vy: Double, val kind: ObjectKind? = ObjectKind.PERSON, val score: Double = 0.8)

    /** The flow field: [ground] everywhere, plus each thing's own motion inside its box. */
    private fun flow(things: List<Thing>, ground: DoubleArray): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = W / st; val gh = H / st
        val f = FloatArray(2 * gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            val i = 2 * (y * gw + x); f[i] = ground[0].toFloat(); f[i + 1] = ground[1].toFloat()
            for (t in things) if (x * st >= t.x && x * st <= t.x + t.w && y * st >= t.y && y * st <= t.y + t.h) { f[i] += t.vx.toFloat(); f[i + 1] += t.vy.toFloat() }
        }
        return f
    }

    private fun result(f: Int, h: DoubleArray?, flow: FloatArray, blobs: List<Blob> = emptyList(), epipole: DoubleArray? = null) =
        MotionResult(f * DT, W, H, 90, EgoMotion(EgoMethod.HOMOGRAPHY, 0, 0, 1.0, (h ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)).toList()),
            blobs, emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap(), epipole).also { it.flow = flow; it.prevTimestampNs = (f - 1) * DT }

    /** What the camera sees, for the rules that look at the picture: a patterned wall with a little noise, the things bright on it. */
    private fun picture(things: List<Thing>, f: Int): ByteArray {
        val p = ByteArray(W * H) { i -> (90 + (i % W) / 16 % 3 * 12 + (i / W) / 20 % 2 * 10 + (i * 7 + f * 13) % 3).toByte() }
        for (t in things) for (y in t.y.toInt().coerceAtLeast(0) until (t.y + t.h).toInt().coerceAtMost(H)) for (x in t.x.toInt().coerceAtLeast(0) until (t.x + t.w).toInt().coerceAtMost(W)) p[y * W + x] = 215.toByte()
        return p
    }

    private fun iou(t: TrackOut, a: Thing) = BlobAssociator.iou(a.x, a.y, a.w, a.h, doubleArrayOf(t.x, t.y, t.w, t.h))

    /** Feeds [frames] frames of [scene]; each frame is a detection pass whose answer comes [late] frames later. */
    private fun play(stage: TrackingStage, frames: Int, late: Int, scene: (Int) -> Scene, look: (Int, TrackedMotion, Scene) -> Unit) {
        val waiting = ArrayDeque<Pair<Int, DetectorPass>>()
        for (f in 0 until frames) {
            while (waiting.isNotEmpty() && waiting.first().first <= f) stage.onDetector(listOf(waiting.removeFirst().second))
            val s = scene(f)
            val tm = stage.onMotion(result(f, s.camera, flow(s.things, s.ground), s.blobs, s.epipole).also { if (s.picture) it.work = picture(s.things, f) })
            look(f, tm, s)
            if (s.pass) waiting.addLast(f + late to DetectorPass(f * DT, s.things.mapNotNull { t -> t.kind?.let { DetectedBox(t.x, t.y, t.x + t.w, t.y + t.h, t.score, it) } }, doubleArrayOf(0.0, 0.0, W.toDouble(), H.toDouble())))
        }
    }

    private class Scene(val things: List<Thing>, val camera: DoubleArray? = null, val ground: DoubleArray = doubleArrayOf(0.0, 0.0), val blobs: List<Blob> = emptyList(), val epipole: DoubleArray? = null, val pass: Boolean = true, val picture: Boolean = false)

    @Serializable
    data class Followed(
        /** The first frame it was shown (−1: never), the frames after that with a box on it (IoU ≥ 0.6), of how many, and the numbers it had. */
        val firstShown: Int, val onIt: Int, val of: Int, val ids: Int, val worstIou: Double)

    private fun follow(frames: Int, late: Int, cfg: FollowConfig, scene: (Int) -> Scene): Followed {
        var first = -1; var on = 0; var n = 0; val ids = HashSet<Int>(); var worst = 1.0
        play(TrackingStage(follow = cfg), frames, late, scene) { f, tm, s ->
            val best = tm.tracks.shown.filter { it.seen }.maxByOrNull { iou(it, s.things[0]) }
            val v = best?.let { iou(it, s.things[0]) } ?: 0.0
            if (first < 0 && v >= 0.6) first = f
            if (first >= 0) { n++; worst = minOf(worst, v); if (v >= 0.6) { on++; ids += best!!.id } }
        }
        return Followed(first, on, n, ids.size, worst)
    }

    /** Walks at 3 px/frame while the phone turns 1 px/frame; answers [late] frames late. */
    fun walker(cfg: FollowConfig, late: Int) = follow(70, late, cfg) { f ->
        Scene(listOf(Thing(40.0 + 2.0 * f, 90.0, 24.0, 48.0, 3.0, 0.0)), camera = if (f > 0) doubleArrayOf(1.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0) else null)
    }

    /** Walks 40 frames, slows down over 10 (a third of a second), stands for 60, walks on; the detector misses it in every 4th pass (it blinks). */
    fun stopAndGo(cfg: FollowConfig): Followed {
        fun speed(f: Int) = 3.0 * when { f < 40 -> 1.0; f < 50 -> (50 - f) / 10.0; f < 110 -> 0.0; f < 120 -> (f - 110) / 10.0; else -> 1.0 }
        return follow(150, 2, cfg) { f -> Scene(listOf(Thing(20.0 + (1..f).sumOf(::speed), 90.0, 24.0, 48.0, speed(f), 0.0, score = if (f % 4 == 3) 0.05 else 0.8))) }
    }

    /**
     * D-064: the camera stands still. Somebody (lying on their side in the picture, as the phone's frames are) comes in after a second, walks,
     * stops, and the detector loses them for 2 s: what the empty scene looks like is known, so the box stays on them.
     */
    fun lostWhileStanding(cfg: FollowConfig): Followed = follow(180, 2, cfg) { f ->
        val g = f - 30; Scene(if (g < 0) listOf(Thing(-100.0, -100.0, 1.0, 1.0, 0.0, 0.0, kind = null)) else listOf(Thing(100.0, minOf(20.0 + 2.0 * g, 120.0), 48.0, 22.0, 0.0, if (g < 50) 2.0 else 0.0, score = if (g in 70..130) 0.0 else 0.8)), picture = true)
    }

    /** A car coming at the camera, 6 % larger every frame. */
    fun approach(cfg: FollowConfig) = follow(40, 2, cfg) { f ->
        val k = Math.pow(1.06, f.toDouble()); val w = 20 * k; val h = 12 * k
        Scene(listOf(Thing(160 - w / 2 - 0.5 * f, 120 - h / 2 + 0.6 * f, w, h, -0.8, 0.8, ObjectKind.VEHICLE)))
    }

    /** The camera zooms ×1.5 at frame 30. */
    fun zoom(cfg: FollowConfig) = follow(60, 2, cfg) { f ->
        val s = 1.5; val cx = (W - 1) / 2.0; val cy = (H - 1) / 2.0; val z = f >= 30; val k = if (z) s else 1.0
        fun bx(v: Double) = cx + (v - cx) * k
        fun by(v: Double) = cy + (v - cy) * k
        Scene(listOf(Thing(bx(110.0 + 1.5 * f), by(90.0), 24.0 * k, 48.0 * k, 1.5 * k, 0.0)),
            camera = if (f == 30) doubleArrayOf(s, 0.0, cx * (1 - s), 0.0, s, cy * (1 - s), 0.0, 0.0, 1.0) else null)
    }

    /** Frames on which something is shown, of 90: a parked car the walking camera passes (it shifts exactly like the ground beside it, or straight away from where the camera heads for). */
    fun parked(cfg: FollowConfig, away: Boolean): Int {
        var n = 0
        play(TrackingStage(follow = cfg), 90, 2, { f ->
            val v = if (away) 0.6 else 0.0
            Scene(listOf(Thing(200.0 + 0.8 * f * (if (away) 1 else 0), 120.0, 60.0, 30.0, v, 0.0, ObjectKind.VEHICLE)), ground = doubleArrayOf(0.8, 0.4), epipole = doubleArrayOf(120.0, 135.0, 1.0))
        }) { _, tm, _ -> if (tm.tracks.shown.isNotEmpty()) n++ }
        return n
    }

    /** Regions the detector names nothing in: a ball that really flies (shown?), and a strap that hangs from the phone (shown?). */
    @Serializable
    data class Unknown(val ballShown: Boolean, val strapFrames: Int)

    fun unknown(cfg: FollowConfig): Unknown {
        fun run(strap: Boolean): Int {
            var n = 0
            play(TrackingStage(follow = cfg), 80, 2, { f ->
                // the strap stays put in the picture while the phone turns 3 px/frame; the ball flies over a still scene
                val x = if (strap) 60.0 + (f % 3) else 20.0 + 3.0 * f; val y = if (strap) 180.0 else 100.0
                val v = if (strap) 3.0 else 3.0
                Scene(listOf(Thing(x, y, 14.0, 14.0, v, 0.0, kind = null)), camera = if (strap && f > 0) doubleArrayOf(1.0, 0.0, -3.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0) else null,
                    blobs = listOf(Blob(1, x, y, 14.0, 14.0, x + 7, y + 7, 150.0, v, 0.0, null, f + 3)))
            }) { _, tm, _ -> if (tm.tracks.shown.any { it.seen }) n++ }
            return n
        }
        return Unknown(run(false) > 20, run(true))
    }

    /** A walking person whose foot is seen moving on its own: is the foot ever shown beside the person? Frames. */
    fun footShown(cfg: FollowConfig): Int {
        var n = 0
        play(TrackingStage(follow = cfg), 70, 2, { f ->
            val x = 40.0 + 3.0 * f
            Scene(listOf(Thing(x, 90.0, 24.0, 48.0, 3.0, 0.0)), blobs = listOf(Blob(1, x + 6, 126.0, 12.0, 10.0, x + 12, 131.0, 90.0, 3.0, 0.0, null, f + 3)))
        }) { f, tm, _ -> if (f >= 20 && tm.tracks.shown.size > 1) n++ }
        return n
    }

    @Serializable
    data class Result(val walker: Followed, val walkerLate: Followed, val stopAndGo: Followed, val approach: Followed, val zoom: Followed, val lostWhileStanding: Followed,
                      val parkedFrames: Int, val parkedAwayFrames: Int, val unknown: Unknown, val footFrames: Int, val allPass: Boolean)

    /** All of them with the shipped config; pass/fail by the same thresholds as the JVM proof. */
    fun run(cfg: FollowConfig = FollowConfig()): Result {
        val a = walker(cfg, 1); val b = walker(cfg, 6); val c = stopAndGo(cfg); val d = approach(cfg); val e = zoom(cfg); val g = lostWhileStanding(cfg)
        val p = parked(cfg, false); val q = parked(cfg, true); val u = unknown(cfg); val f = footShown(cfg)
        fun whole(x: Followed, soon: Int) = x.firstShown in 0..soon && x.onIt == x.of && x.ids == 1
        return Result(a, b, c, d, e, g, p, q, u, f, whole(a, 14) && whole(b, 20) && whole(c, 15) && whole(d, 16) && whole(e, 15) && whole(g, 50) && p == 0 && q == 0 && u.ballShown && u.strapFrames == 0 && f == 0)
    }
}
