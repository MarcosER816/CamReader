package com.motionscout.motion

import com.motionscout.bundle.BundleReader
import com.motionscout.motion.gpu.GlThread
import com.motionscout.motion.gpu.GpuChangeDetector
import com.motionscout.motion.gpu.LwjglGl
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

    internal fun loadForOtherTests() = TestOpenCv.load()

    private val old = MotionConfig(smallObjects = false, coastFrames = 0, mergeGapPx = -1.0, assocDistanceGate = false).d040Tracker()
    private val new = MotionConfig()

    private fun homographies(): List<DoubleArray> = File(root, "testdata/phone/phase1_image_homographies.txt").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { l -> l.trim().split(Regex("\\s+")).drop(1).map { it.toDouble() }.toDoubleArray() }

    /**
     * [shown]: fraction of frames with a box (seen or kept) on the object; [dropouts]: times that box went away while the
     * object was still in view; [ids]: different ids on the object (1 = never lost); [falseBoxes]: boxes elsewhere per
     * frame, kept ones included (what Mark sees). D-041.
     */
    class Score(val recall: Double, val fpPerFrame: Double, val msMedian: Double, val stages: Map<String, Double> = emptyMap(),
                val shown: Double = 0.0, val dropouts: Int = 0, val ids: Int = 0, val falseBoxes: Double = 0.0)

    /** One run: a dark square of [side] px moving [speed] px/frame through the scene (or none if side = 0). */
    private val textures = HashMap<Pair<Long, Int>, Mat>()

    /** [gpu]: run the change stage on the GPU (LWJGL + Mesa, D-037); the test fails if the GPU stage isn't the one used. */
    internal fun run(cfg: MotionConfig, side: Int, speed: Double, frames: Int = 80, seed: Long = 21, width: Int = 640, gpu: Boolean = false,
                     /** Phase 8: frame index → [MotionEngine.changeWidthCap] from that frame on (the thermal policy's knob). */
                     capAt: Map<Int, Int> = emptyMap()): Score {
        val hs = homographies()
        val height = width * 3 / 4
        val tex = textures.getOrPut(seed to width) {
            // The texture's detail is defined at 640 px; render it there and upscale for larger frames (same scene).
            val t = SyntheticScene.texture(seed, 1920, 1440, 1.0)
            if (width == 640) t else Mat().also { Imgproc.resize(t, it, Size(3.0 * width, 3.0 * height), 0.0, 0.0, Imgproc.INTER_CUBIC) }
        }
        val r640 = width / 640.0
        var cam = Mat(3, 3, CvType.CV_64F).apply { put(0, 0, 1.0, 0.0, -width.toDouble(), 0.0, 1.0, -height.toDouble(), 0.0, 0.0, 1.0) }
        val engine = if (!gpu) MotionEngine(cfg) else MotionEngine(cfg, gpuChange = { c -> GpuChangeDetector(c, GlThread("bench-gpu") { LwjglGl() }) })
        var hits = 0; var evaluated = 0; var fps = 0
        var shownN = 0; var dropouts = 0; var wasShown = false; val idSet = HashSet<Int>(); var falseBoxes = 0
        val ms = ArrayList<Double>()
        val dir = doubleArrayOf(1.0 / hypot(1.0, 0.3), 0.3 / hypot(1.0, 0.3))
        for (i in 0 until frames) {
            if (i > 0) { val h = ChangeDetector.scaled(Mat(3, 3, CvType.CV_64F).apply { put(0, 0, *hs[i - 1]) }, width / 320.0); val c = Mat(); Core.gemm(h, cam, 1.0, Mat(), 0.0, c); cam = c }
            val world = if (side > 0) tex.clone() else tex
            var gtCentre: Point? = null
            if (side > 0) {
                val wx = width + 260 * r640 + i * speed * dir[0]; val wy = height + 200 * r640 + i * speed * dir[1]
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
            val img = Mat(); Imgproc.warpPerspective(world, img, cam, Size(width.toDouble(), height.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT)
            if (side > 0) world.release()
            val data = ByteArray(width * height); img.get(0, 0, data)
            val ts = 1_000_000_000L + i * 33_333_333L
            val f = FrameAugment.gaussian(Frame(ts, width, height, PixelFormat.GRAY8, data, 90, null, ts), 3.0, seed = i + seed.toInt() * 1000)
            capAt[i]?.let { engine.changeWidthCap = it }
            val r = engine.process(f) ?: continue
            ms += r.stageMs["total"] ?: 0.0
            if (i < 12) continue
            val seen = r.blobs.filter { it.missed == 0 }
            val g = gtCentre
            val k = width.toDouble() / cfg.workWidth // frame px per work px
            val tol = (side / 2.0 + 6.0 * r640) / k // half the side plus 6 px (at 640; scaled), in work px
            val hit = g != null && seen.any { hypot(it.cx - g.x / k, it.cy - g.y / k) <= tol }
            if (g != null) { evaluated++; if (hit) hits++ }
            fps += seen.count { b -> g == null || hypot(b.cx - g.x / k, b.cy - g.y / k) > tol }
            // Everything drawn, kept boxes included (box tolerance: the object's centre inside the box, grown by tol).
            fun covers(b: Blob) = g != null && g.x / k >= b.x - tol && g.x / k <= b.x + b.w + tol && g.y / k >= b.y - tol && g.y / k <= b.y + b.h + tol
            val on = r.blobs.filter { covers(it) }
            if (g != null) {
                if (on.isNotEmpty()) { shownN++; idSet += on.map { it.id } } else if (wasShown) dropouts++
                wasShown = on.isNotEmpty()
            }
            falseBoxes += r.blobs.count { !covers(it) }
        }
        if (gpu) check(engine.changeBackend.startsWith("gpu") && engine.changeError == null) { "GPU change stage not in use (${engine.changeBackend}): ${engine.changeError}" }
        engine.close()
        val n = (frames - 12).coerceAtLeast(1)
        return Score(if (evaluated == 0) 0.0 else hits.toDouble() / evaluated, fps.toDouble() / n, ms.sorted()[ms.size / 2],
            engine.stats.summary().stageMs.mapValues { it.value.median ?: 0.0 },
            if (evaluated == 0) 0.0 else shownN.toDouble() / evaluated, dropouts, idSet.size, falseBoxes.toDouble() / n)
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

    /**
     * D-036: the live stream is now 1280×960. Objects of 1–4 px at 1280 (0.5–2 px at 640) with change detection at
     * 640 vs 1280, and the cost with 1 vs 4 threads.
     */
    @Test fun higherResolutionFindsSmallerObjects() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") != null || System.getenv("MOTIONSCOUT_FLOW_EXPERIMENT") != null || System.getenv("MOTIONSCOUT_SPLIT_EXPERIMENT") != null) return
        val at640 = MotionConfig(changeMaxWidth = 640); val at1280 = MotionConfig(changeMaxWidth = 1280)
        val sides = listOf(1, 2, 3, 4); val speeds = listOf(0.5, 1.0, 2.0, 4.0)
        val lo = HashMap<Pair<Int, Double>, Score>(); val hi = HashMap<Pair<Int, Double>, Score>()
        for (s in sides) for (v in speeds) { lo[s to v] = run(at640, s, v, width = 1280); hi[s to v] = run(at1280, s, v, width = 1280) }
        println("1280×960 frames. Recall, side px at 1280 × speed px/frame at 1280; change detection at 640 → at 1280")
        for (s in sides) println("%4d  ".format(s) + speeds.joinToString("") { v -> "| %.2f → %.2f  ".format(lo[s to v]!!.recall, hi[s to v]!!.recall) })
        val camHi = run(at1280, 0, 0.0, width = 1280)
        val camHi1 = run(at1280.copy(threads = 1), 0, 0.0, width = 1280)
        val camLo = run(at640, 0, 0.0, width = 1280)
        println("False blobs per frame, camera motion only: change at 640 %.3f, at 1280 %.3f".format(camLo.fpPerFrame, camHi.fpPerFrame))
        println("Total ms per frame (median, JVM): change at 640 %.1f; at 1280 (change concurrent with flow) %.1f, same on one thread %.1f"
            .format(camLo.msMedian, camHi.msMedian, camHi1.msMedian))
        println("  stages, 1280, concurrent: " + camHi.stages.entries.joinToString { "${it.key} %.2f".format(it.value) })
        println("  stages, 1280, one thread: " + camHi1.stages.entries.joinToString { "${it.key} %.2f".format(it.value) })
        val meanLo = lo.values.map { it.recall }.average(); val meanHi = hi.values.map { it.recall }.average()
        println("Mean recall, objects 1–4 px at 1280: change at 640 %.3f → at 1280 %.3f".format(meanLo, meanHi))
        assertTrue(meanHi > meanLo)
        for (v in speeds) assertTrue("2 px at $v px/f: ${hi[2 to v]!!.recall}", hi[2 to v]!!.recall >= 0.85)
        assertTrue("camera-only false blobs ${camHi.fpPerFrame}", camHi.fpPerFrame <= 0.02)
    }

    /**
     * Phase 8 (D-051): the thermal policy's change-stage knob, switched while running (1280 → 640 at frame 30, back at
     * 55). The change stage restarts at each switch; nothing breaks, small objects are still found, and the 640 cap
     * costs less (desktop JVM time: a ranking, not the phone's numbers).
     */
    @Test fun changeWidthCapSwitchesWhileRunning() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") != null || System.getenv("MOTIONSCOUT_FLOW_EXPERIMENT") != null || System.getenv("MOTIONSCOUT_SPLIT_EXPERIMENT") != null) return
        val cfg = MotionConfig(changeMaxWidth = 1280)
        val full = run(cfg, 4, 2.0, width = 1280)
        val capped = run(cfg, 4, 2.0, width = 1280, capAt = mapOf(0 to 640))
        val switching = run(cfg, 4, 2.0, width = 1280, capAt = mapOf(30 to 640, 55 to Int.MAX_VALUE))
        val camOnly = run(cfg, 0, 0.0, width = 1280, capAt = mapOf(30 to 640, 55 to Int.MAX_VALUE))
        println("4 px object at 2 px/frame, 1280×960: recall 1280 %.3f, capped 640 %.3f, switching %.3f; total ms median %.1f / %.1f / %.1f; camera-only false blobs while switching %.3f"
            .format(full.recall, capped.recall, switching.recall, full.msMedian, capped.msMedian, switching.msMedian, camOnly.fpPerFrame))
        assertTrue("the cap saves time: ${capped.msMedian} vs ${full.msMedian}", capped.msMedian < full.msMedian)
        assertTrue("switching still finds the object: ${switching.recall}", switching.recall >= 0.6)
        assertTrue("no false blobs from the restarts: ${camOnly.fpPerFrame}", camOnly.fpPerFrame <= 0.05)
    }

    @Test fun splitVariants() {
        if (System.getenv("MOTIONSCOUT_SPLIT_EXPERIMENT") == null) return
        val base = MotionConfig(changeMaxWidth = 1280)
        val variants = linkedMapOf(
            "all baselines at 1280, one detector" to base.copy(splitLongPairs = false),
            "split, long pairs at 640" to base,
            "split, long pairs at 1280 (own thread)" to base.copy(changeCoarseWidth = 1280),
            "split, long pairs at 1280 every 2nd frame" to base.copy(changeCoarseWidth = 1280, longPairEvery = 2),
        )
        for ((name, cfg) in variants) {
            val cam = run(cfg, 0, 0.0, width = 1280)
            val cells = listOf(1 to 0.5, 1 to 1.0, 2 to 0.5, 2 to 1.0, 3 to 0.5, 2 to 4.0).map { (s, v) -> "${s}px@${v}: %.2f".format(run(cfg, s, v, width = 1280).recall) }
            println("== $name: total ms median %.1f, camera-only false blobs %.3f; ".format(cam.msMedian, cam.fpPerFrame) + cells.joinToString(", "))
        }
    }

    /**
     * D-041: boxes that come and go. For objects of 2–24 px at 0.5–4 px/frame, filmed with Mark's real handheld motion:
     * frames with a box, drop-outs, ids per object, and false boxes. Informational (MOTIONSCOUT_STABILITY=1) unless
     * asserted in [stableBoxes].
     */
    class Stability(val shown: Double, val dropouts: Int, val ids: Int, val objects: Int, val falseBoxes: Double, val cameraOnly: Double) {
        override fun toString() = "shown %.3f, dropouts %d, ids %d (of %d objects), false boxes/frame with object %.3f, camera only %.3f".format(
            shown, dropouts, ids, objects, falseBoxes, cameraOnly)
    }

    internal fun stability(cfg: MotionConfig, width: Int = 640): Stability {
        val cells = listOf(2 to 0.5, 2 to 2.0, 4 to 1.0, 8 to 0.5, 8 to 4.0, 16 to 1.0, 24 to 2.0)
        val r = cells.map { (s, v) -> run(cfg, s, v, width = width) }
        val cam = run(cfg, 0, 0.0, width = width)
        return Stability(r.map { it.shown }.average(), r.sumOf { it.dropouts }, r.sumOf { it.ids }, cells.size, r.map { it.falseBoxes }.average(), cam.falseBoxes)
    }

    /** D-041: one box per object that stays while the object is in view, without losing what was found. */
    @Test fun stableBoxes() {
        val old = stability(MotionConfig().d040Tracker()); val new = stability(MotionConfig())
        println("stability at 640, v0.2.6 tracker: $old")
        println("stability at 640, this build: $new")
        assertTrue("ids per object must drop by a third ($old → $new)", new.ids <= old.ids * 2 / 3)
        assertTrue("drop-outs must not rise ($old → $new)", new.dropouts <= old.dropouts)
        assertTrue("a box on the object ≥ 97 % of frames ($new)", new.shown >= 0.97)
        assertTrue("false boxes must not rise ($old → $new)", new.falseBoxes <= old.falseBoxes + 1e-9 && new.cameraOnly <= old.cameraOnly + 1e-9)
    }

    @Test fun stabilityReport() {
        if (System.getenv("MOTIONSCOUT_STABILITY") == null) return
        for (w in listOf(640, 1280)) {
            println("stability at $w, v0.2.6 tracker: ${stability(MotionConfig().d040Tracker(), w)}")
            println("stability at $w, v0.2.7 tracker: ${stability(MotionConfig().d041Tracker(), w)}")
            println("stability at $w, D-042 tracker: ${stability(MotionConfig(), w)}")
        }
    }

    @Test fun timingOnly() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") == null) return
        val r = run(new, 0, 0.0)
        println("NEW per-stage median ms at 640×480: " + r.stages.entries.joinToString { "${it.key} %.2f".format(it.value) })
    }

    @Test fun smallObjectsOldVsNew() {
        if (System.getenv("MOTIONSCOUT_TIMING_ONLY") != null || System.getenv("MOTIONSCOUT_FLOW_EXPERIMENT") != null || System.getenv("MOTIONSCOUT_SPLIT_EXPERIMENT") != null) return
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

/** The tracker as it was before D-041 (v0.2.6), for before/after comparisons. */
internal fun MotionConfig.d040Tracker() = d041Tracker().copy(minChangeTrackAge = 0, minTrackSeenFraction = 0.0, changeEdgeMarginFraction = 0.0, coastMaxFrames = coastFrames,
    boxSizeSmoothing = 0.0, pieceMarginFraction = -1.0)

/** v0.2.7 (D-041): before D-042's deletion of seldom-seen tracks, weak blobs and the resolution-scaled ε cap. */
internal fun MotionConfig.d041Tracker() = copy(tentativeMaxMissed = 0, hungarian = false, weakBlobs = false, minTrackHitRate = 0.0,
    changeEpsMaxScales = false)
