package com.motionscout.motion

import com.motionscout.bundle.BundleReader
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.hypot

/**
 * Small moving objects at the live analysis resolution (640×480), filmed with Mark's real handheld camera motion
 * (his 300 measured homographies, scaled to 640) over a textured scene, with sensor noise σ = 3.
 * Compares the Phase 2 engine as first shipped (flow path only, IoU matching: [OLD]) with the small-object version
 * ([NEW]: change detection at 640, distance gating, coasting, merging), D-035.
 */
class SmallObjectBenchmarkTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/phone").exists() }

    @Before fun load() = TestOpenCv.load()

    private val old = MotionConfig(smallObjects = false, coastFrames = 0, mergeGapPx = -1.0, assocDistanceGate = false)
    private val new = MotionConfig()

    private fun homographies(): List<DoubleArray> = File(root, "testdata/phone/phase1_image_homographies.txt").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { l -> l.trim().split(Regex("\\s+")).drop(1).map { it.toDouble() }.toDoubleArray() }

    class Score(val recall: Double, val fpPerFrame: Double, val msMedian: Double, val stages: Map<String, Double> = emptyMap())

    /** One run: a dark square of [side] px moving [speed] px/frame through the scene (or none if side = 0). */
    private fun run(cfg: MotionConfig, side: Int, speed: Double, frames: Int = 80, seed: Long = 21): Score {
        val hs = homographies()
        val tex = SyntheticScene.texture(seed, 1920, 1440, 1.0)
        var cam = Mat(3, 3, CvType.CV_64F).apply { put(0, 0, 1.0, 0.0, -640.0, 0.0, 1.0, -480.0, 0.0, 0.0, 1.0) }
        val engine = MotionEngine(cfg)
        var hits = 0; var evaluated = 0; var fps = 0
        val ms = ArrayList<Double>()
        val dir = doubleArrayOf(1.0 / hypot(1.0, 0.3), 0.3 / hypot(1.0, 0.3))
        for (i in 0 until frames) {
            if (i > 0) { val h = ChangeDetector.scaled(Mat(3, 3, CvType.CV_64F).apply { put(0, 0, *hs[i - 1]) }, 2.0); val c = Mat(); Core.gemm(h, cam, 1.0, Mat(), 0.0, c); cam = c }
            val world = if (side > 0) tex.clone() else tex
            var gtCentre: Point? = null
            if (side > 0) {
                val wx = 640 + 260 + i * speed * dir[0]; val wy = 480 + 200 + i * speed * dir[1]
                // Sub-pixel position: draw at 4× and area-average down, so slow objects really move by fractions of a pixel.
                val big = Mat(side * 4 + 8, side * 4 + 8, CvType.CV_8U)
                val ox = wx - Math.floor(wx); val oy = wy - Math.floor(wy)
                val roi = Rect(Math.floor(wx).toInt() - 1, Math.floor(wy).toInt() - 1, side + 2, side + 2)
                Imgproc.resize(world.submat(roi), big, big.size(), 0.0, 0.0, Imgproc.INTER_NEAREST)
                Imgproc.rectangle(big, Point(4 + ox * 4, 4 + oy * 4), Point(4 + ox * 4 + side * 4 - 1, 4 + oy * 4 + side * 4 - 1), Scalar(40.0), -1)
                val small = Mat(); Imgproc.resize(big, small, roi.size(), 0.0, 0.0, Imgproc.INTER_AREA)
                small.copyTo(world.submat(roi))
                val pts = MatOfPoint2f(Point(wx + side / 2.0, wy + side / 2.0)); val out = MatOfPoint2f(); Core.perspectiveTransform(pts, out, cam)
                gtCentre = out.toArray()[0]
            }
            val img = Mat(); Imgproc.warpPerspective(world, img, cam, Size(640.0, 480.0), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT)
            val data = ByteArray(640 * 480); img.get(0, 0, data)
            val ts = 1_000_000_000L + i * 33_333_333L
            val f = FrameAugment.gaussian(Frame(ts, 640, 480, PixelFormat.GRAY8, data, 90, null, ts), 3.0, seed = i + seed.toInt() * 1000)
            val r = engine.process(f) ?: continue
            ms += r.stageMs["total"] ?: 0.0
            if (i < 12) continue
            val seen = r.blobs.filter { it.missed == 0 }
            val g = gtCentre
            val k = 640.0 / cfg.workWidth // 640-px frame per work px
            val tol = (side / 2.0 + 6.0) / k // half the side plus 6 px at 640, in work px
            val hit = g != null && seen.any { hypot(it.cx - g.x / k, it.cy - g.y / k) <= tol }
            if (g != null) { evaluated++; if (hit) hits++ }
            fps += seen.count { b -> g == null || hypot(b.cx - g.x / k, b.cy - g.y / k) > tol }
        }
        val n = (frames - 12).coerceAtLeast(1)
        return Score(if (evaluated == 0) 0.0 else hits.toDouble() / evaluated, fps.toDouble() / n, ms.sorted()[ms.size / 2],
            engine.stats.summary().stageMs.mapValues { it.value.median ?: 0.0 })
    }

    /**
     * Mark's question: does dense optical flow find small objects if it gets the full resolution? Flow-only variants
     * vs change detection, informational (run with MOTIONSCOUT_FLOW_EXPERIMENT=1; results in docs/proof/PHASE_2.md).
     */
    @Test fun flowVariants() {
        if (System.getenv("MOTIONSCOUT_FLOW_EXPERIMENT") == null) return
        val variants = linkedMapOf(
            "flow 320 (old)" to old,
            "flow 640, finest DIS level, small-blob settings" to MotionConfig(workWidth = 640, disFinestScale = 0, minBlobArea = 6, openPx = 1, closePx = 3, smallObjects = false),
            "change detection only" to MotionConfig(flowBlobs = false),
            "flow 320 + change (new default)" to new,
        )
        val sides = listOf(2, 3, 4, 6, 8, 12, 16, 24); val speeds = listOf(0.5, 1.0, 2.0, 4.0)
        for ((name, cfg) in variants) {
            val r = sides.flatMap { s -> speeds.map { v -> (s to v) to run(cfg, s, v) } }.toMap()
            val cam = run(cfg, 0, 0.0)
            println("== $name: total ms median %.1f; camera-only false blobs/frame %.3f; false blobs/frame with object %.3f".format(cam.msMedian, cam.fpPerFrame, r.values.map { it.fpPerFrame }.average()))
            for (s in sides) println("   side %2d: ".format(s) + speeds.joinToString("  ") { v -> "%.2f".format(r[s to v]!!.recall) })
            println("   mean recall ≤ 8 px %.3f, ≥ 12 px %.3f".format(r.filterKeys { it.first <= 8 }.values.map { it.recall }.average(), r.filterKeys { it.first >= 12 }.values.map { it.recall }.average()))
        }
    }

    @Test fun timingOnly() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") == null) return
        val r = run(new, 0, 0.0)
        println("NEW per-stage median ms at 640×480: " + r.stages.entries.joinToString { "${it.key} %.2f".format(it.value) })
    }

    @Test fun smallObjectsOldVsNew() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") != null || System.getenv("MOTIONSCOUT_FLOW_EXPERIMENT") != null) return
        val sides = listOf(2, 3, 4, 6, 8, 12, 16, 24)
        val speeds = listOf(0.5, 1.0, 2.0, 4.0)
        val oldR = HashMap<Pair<Int, Double>, Score>(); val newR = HashMap<Pair<Int, Double>, Score>()
        for (s in sides) for (v in speeds) { oldR[s to v] = run(old, s, v); newR[s to v] = run(new, s, v) }
        println("Recall (fraction of frames 12–79 with a confirmed blob on the object), side px at 640×480 × speed px/frame; OLD → NEW")
        println("side  " + speeds.joinToString("") { "| %-12s".format("$it px/f") })
        for (s in sides) println("%4d  ".format(s) + speeds.joinToString("") { v -> "| %.2f → %.2f  ".format(oldR[s to v]!!.recall, newR[s to v]!!.recall) })
        val camOld = run(old, 0, 0.0); val camNew = run(new, 0, 0.0)
        println("False blobs per frame, camera motion only: OLD %.3f, NEW %.3f".format(camOld.fpPerFrame, camNew.fpPerFrame))
        println("False blobs per frame with an object, mean over all runs: OLD %.3f, NEW %.3f".format(oldR.values.map { it.fpPerFrame }.average(), newR.values.map { it.fpPerFrame }.average()))
        println("Total ms per frame (median, JVM): OLD %.1f, NEW %.1f".format(camOld.msMedian, camNew.msMedian))
        println("NEW per-stage median ms at 640×480: " + camNew.stages.entries.joinToString { "${it.key} %.2f".format(it.value) })
        val smallestOld = sides.firstOrNull { s -> speeds.all { oldR[s to it]!!.recall >= 0.8 } }
        val smallestNew = sides.firstOrNull { s -> speeds.all { newR[s to it]!!.recall >= 0.8 } }
        println("Smallest side found on ≥ 80 % of frames at every speed: OLD $smallestOld px, NEW $smallestNew px")
        val sumOld = oldR.filterKeys { it.first <= 8 }.values.sumOf { it.recall }; val sumNew = newR.filterKeys { it.first <= 8 }.values.sumOf { it.recall }
        println("Objects ≤ 8 px: mean recall OLD %.3f → NEW %.3f".format(sumOld / 20, sumNew / 20))
        // The improvement Mark asked for (≥ 10×, "1000 % better") on small objects, with no new false blobs and no
        // real loss on large ones.
        assertTrue("mean recall ≤ 8 px: ${sumOld / 20} → ${sumNew / 20}", sumNew >= 10 * sumOld && sumNew / 20 >= 0.9)
        for (s in sides.filter { it <= 8 }) for (v in speeds) assertTrue("side $s speed $v: ${newR[s to v]!!.recall}", newR[s to v]!!.recall >= 0.85)
        for ((k, o) in oldR) assertTrue("$k: ${o.recall} → ${newR[k]!!.recall}", newR[k]!!.recall >= o.recall - 0.06)
        assertTrue("camera-only false blobs ${camNew.fpPerFrame}", camNew.fpPerFrame == 0.0)
        assertTrue(newR.values.map { it.fpPerFrame }.average() < 0.02)
    }
}
