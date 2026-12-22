package com.motionscout.track

import com.motionscout.motion.BlobAssociator
import kotlinx.serialization.Serializable
import java.util.Random

/**
 * D-057: synthetic scenes for the detector's looks fed back into the tracker ([ObjectTracker.onDetector]). The person is
 * [HoldScenarios]' 24 × 48 px one at 3 px/frame; a detection pass looks at every 3rd frame. The JVM proof
 * (DetectorFeedbackTest) and the probe's on-device tracker check run this same code.
 */
object DetectorScenarios {
    private const val W = HoldScenarios.W
    private const val H = HoldScenarios.H
    private const val OW = HoldScenarios.OW
    private const val OH = HoldScenarios.OH
    private const val DT = HoldScenarios.DT_NS

    private fun iou(t: TrackOut, x: Double, y: Double, w: Double, h: Double) = BlobAssociator.iou(x, y, w, h, doubleArrayOf(t.x, t.y, t.w, t.h))
    private fun shown(f: TrackFrame) = f.tracks.filter { it.state != TrackState.TENTATIVE }

    /**
     * Motion boxes only the walking person's legs (20 × 16 px at the bottom); the passes answer [late] frames after the
     * frame they looked at. The lowest IoU of the shown box with the whole person from frame 25 on (0: not shown).
     */
    fun wholeBox(cfg: TrackerConfig, late: Int): Double {
        val t = ObjectTracker(cfg)
        val answers = ArrayDeque<Pair<Int, DetectorLook>>()
        var worst = 1.0
        for (f in 0 until 60) {
            while (answers.isNotEmpty() && answers.first().first <= f) t.onDetector(listOf(answers.removeFirst().second))
            val x = 40.0 + 3.0 * f; val y = 90.0
            val out = t.update(listOf(Observation(x + 2, y + 32, 20.0, 16.0)), null, f * DT, W, H)
            val tr = out.tracks.first()
            if (f % 3 == 0) answers.addLast(f + 1 + late to DetectorLook(tr.id, doubleArrayOf(x, y, x + OW, y + OH), true, atNs = f * DT))
            if (f >= 25) worst = minOf(worst, shown(out).maxOfOrNull { iou(it, x, y, OW.toDouble(), OH.toDouble()) } ?: 0.0)
        }
        return worst
    }

    /** Walks 40 frames, then stands for 60 without motion boxes. Frames of the stop with a shown, seen box on the person (IoU ≥ 0.6), and ids. */
    @Serializable
    data class Stop(val shownFrames: Int, val ids: Int)

    /**
     * [turns]: at the stop the person turns round (another look: the appearance hold can't find them). [detected]: the
     * passes see the person; false: they cover the place and find nothing.
     */
    fun stop(cfg: TrackerConfig, turns: Boolean, detected: Boolean): Stop {
        val t = ObjectTracker(cfg); val noise = Random(3L)
        val ids = HashSet<Int>(); var on = 0
        var x = 60.0; val y = 100.0; val w = OW.toDouble(); val h = OH.toDouble()
        for (f in 0 until 100) {
            val moving = f < 40
            if (moving && f > 0) x += 3.0
            val img = if (turns && !moving) HoldScenarios.frame(x, y, 0, noise, HoldScenarios.turnedTex) else HoldScenarios.frame(x, y, 0, noise)
            val out = t.update(if (moving) listOf(Observation(x, y, w, h)) else emptyList(), null, f * DT, W, H, image = img,
                mask = if (moving) HoldScenarios.mask(x, y) else ByteArray(W * H))
            val s = shown(out); s.forEach { ids += it.id }
            if (!moving && s.any { it.seen && iou(it, x, y, w, h) >= 0.6 }) on++
            if (f % 3 == 0) out.tracks.firstOrNull()?.let { t.onDetector(listOf(DetectorLook(it.id, if (detected) doubleArrayOf(x, y, x + w, y + h) else null, detected, atNs = f * DT))) }
        }
        return Stop(on, ids.size)
    }

    /** A second mover (12 × 10 px) inside the person's box for 30 frames, then leaving it. Frames it was shown inside, whether it named the person as its whole, and whether it was shown once outside. */
    @Serializable
    data class Part(val shownInside: Int, val partOfPerson: Boolean, val shownOutside: Boolean)

    fun part(cfg: TrackerConfig): Part {
        val t = ObjectTracker(cfg)
        var inside = 0; var named = false; var outside = false
        var person = -1
        for (f in 0 until 80) {
            val x = 40.0 + 2.0 * f; val y = 60.0
            val fy = if (f < 45) y + 36 else y + 36 + 4.0 * (f - 45)
            val out = t.update(listOf(Observation(x, y, 24.0, 30.0), Observation(x + 6, fy, 12.0, 10.0)), null, f * DT, W, H)
            val p = out.tracks.minByOrNull { it.cy }!!; val foot = out.tracks.maxByOrNull { it.y + it.h / 2 - if (it.id == p.id) 1e6 else 0.0 }!!
            if (person < 0) person = p.id
            if (f % 3 == 0) t.onDetector(listOf(DetectorLook(person, doubleArrayOf(x, y, x + 24, y + 48), true, atNs = f * DT)))
            if (f in 15 until 45) { if (foot.state != TrackState.TENTATIVE) inside++; if (foot.partOf == person) named = true }
            if (f >= 70 && foot.state != TrackState.TENTATIVE && foot.partOf < 0) outside = true
        }
        return Part(inside, named, outside)
    }

    /** The camera zooms ×1.5 at frame 30 (no pass afterwards): IoU of the shown box with the grown person right after. */
    fun zoomStep(cfg: TrackerConfig): Double {
        val t = ObjectTracker(cfg)
        val s = 1.5; val cx = (W - 1) / 2.0; val cy = (H - 1) / 2.0
        for (f in 0..30) {
            val x = 100.0 + 2.0 * f; val y = 90.0
            val z = f == 30
            fun bx(v: Double) = if (z) cx + (v - cx) * s else v
            fun by(v: Double) = if (z) cy + (v - cy) * s else v
            val k = if (z) s else 1.0
            val h = if (z) doubleArrayOf(s, 0.0, cx * (1 - s), 0.0, s, cy * (1 - s), 0.0, 0.0, 1.0) else null
            val out = t.update(listOf(Observation(bx(x + 2), by(y + 32), 20.0 * k, 16.0 * k)), h, f * DT, W, H, hSize = h)
            if (z) return shown(out).maxOfOrNull { iou(it, bx(x), by(y), OW * k, OH * k) } ?: 0.0
            if (f % 3 == 0 && f < 28) t.onDetector(listOf(DetectorLook(out.tracks.first().id, doubleArrayOf(x, y, x + OW, y + OH), true, atNs = f * DT)))
        }
        return 0.0
    }

    @Serializable
    data class Result(
        val wholeBoxIou: Double, val wholeBoxLateIou: Double, val motionBoxIou: Double,
        val turnedKept: Stop, val turnedWithout: Stop, val vetoed: Stop, val part: Part, val zoomIou: Double, val allPass: Boolean,
    )

    /** All of them with the shipped config; pass/fail by the same thresholds as the JVM proof. */
    fun run(cfg: TrackerConfig = TrackerConfig()): Result {
        val a = wholeBox(cfg, 0); val b = wholeBox(cfg, 6); val m = wholeBox(cfg.copy(detector = false), 0)
        val kept = stop(cfg, turns = true, detected = true); val without = stop(cfg.copy(detector = false), turns = true, detected = true)
        val veto = stop(cfg, turns = false, detected = false)
        val p = part(cfg); val z = zoomStep(cfg)
        return Result(a, b, m, kept, without, veto, p, z,
            a >= 0.8 && b >= 0.8 && m < 0.4 && kept.ids == 1 && kept.shownFrames >= 54 && without.shownFrames <= 6 &&
                veto.shownFrames <= 6 && p.shownInside == 0 && p.partOfPerson && p.shownOutside && z >= 0.7)
    }
}
