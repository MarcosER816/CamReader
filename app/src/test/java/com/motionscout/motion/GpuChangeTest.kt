package com.motionscout.motion

import com.motionscout.motion.gpu.GlThread
import com.motionscout.motion.gpu.GpuChangeDetector
import com.motionscout.motion.gpu.LwjglGl
import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * D-037: the GPU change stage (OpenGL ES 3.1 compute shaders) against the CPU [ChangeDetector], which is the reference.
 * The shaders run on Mesa's software GPU through LWJGL; on the phone the same shader text runs on the Adreno driver.
 * CI sets MOTIONSCOUT_REQUIRE_GPU_TEST=1, so a missing GL there fails instead of skipping.
 */
class GpuChangeTest {
    private var gpu: GlThread? = null

    @Before fun setUp() {
        TestOpenCv.load()
        val (t, why) = LwjglGl.tryThread()
        if (t == null && System.getenv("MOTIONSCOUT_REQUIRE_GPU_TEST") != null) throw AssertionError("no GLES 3.1 context: $why")
        assumeTrue("no GLES 3.1 context: $why", t != null)
        gpu = t
    }

    @After fun tearDown() { /* each GpuChangeDetector closes its own GL thread */ gpu = null }

    /** Same frames and homographies into both detectors; compare masks, noise, tolerance and blobs frame by frame. */
    @Test fun gpuMaskMatchesCpu() {
        gpu!!.close()
        for (prep in GpuChangeDetector.Prep.entries) for (warp in GpuChangeDetector.Warp.entries)
            maskMatchesCpu(GpuChangeDetector(MotionConfig(), LwjglGl.tryThread().first!!, prepChoice = prep, warpChoice = warp))
    }

    private fun maskMatchesCpu(gpuDet: GpuChangeDetector) {
        val w = 1280; val h = 960; val scale = w / 320.0
        val cpu = ChangeDetector(FIXED_CAP)
        println("GPU: ${gpuDet.backend}")
        val tex = SyntheticScene.texture(5, w + 400, h + 300, 1.0)
        val noise = Mat(h, w, CvType.CV_16S)
        var camPrev: Mat? = null
        var diffPx = 0L; var unionPx = 0L; var cpuPx = 0L
        var blobsCpu = 0; var blobsMatched = 0; var blobsGpu = 0
        var maxSRel = 0.0; var maxEpsAbs = 0.0; var identicalFrames = 0; var framesCompared = 0
        val timer = StageTimer()
        for (i in 0 until 40) {
            // Handheld-like camera: drift, sway and a slight roll; two small objects (3 px and 8 px) moving.
            val a = 0.002 * sin(i * 0.3)
            val cam = Mat(3, 3, CvType.CV_64F).apply {
                put(0, 0, cos(a), -sin(a), -200.0 - 1.3 * i - 4 * sin(i * 0.5), sin(a), cos(a), -150.0 - 0.6 * i + 3 * cos(i * 0.4), 1e-7 * i, 0.0, 1.0)
            }
            val world = tex.clone()
            Imgproc.rectangle(world, Point(600.0 + 2.0 * i, 500.0 + 0.5 * i), Point(602.0 + 2.0 * i, 502.0 + 0.5 * i), Scalar(20.0), -1)
            Imgproc.rectangle(world, Point(900.0 - 1.5 * i, 700.0), Point(907.0 - 1.5 * i, 707.0), Scalar(235.0), -1)
            val img = Mat(); Imgproc.warpPerspective(world, img, cam, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT)
            Core.randn(noise, 0.0, 3.0); val img16 = Mat(); img.convertTo(img16, CvType.CV_16S); Core.add(img16, noise, img16); img16.convertTo(img, CvType.CV_8U)
            // Previous → current at the change resolution, handed over at the work resolution as the engine does.
            val hFull = camPrev?.let { p -> val r = Mat(); Core.gemm(cam, p.inv(), 1.0, Mat(), 0.0, r); r } ?: Mat.eye(3, 3, CvType.CV_64F)
            val hWork = ChangeDetector.scaled(hFull, 1.0 / scale)
            val bc = cpu.detect(img, hWork, scale, timer, true)
            val bg = gpuDet.detect(img, hWork, scale, timer, true)
            camPrev = cam
            if (cpu.info.isEmpty()) continue
            assertEquals("baselines active at frame $i", cpu.info.keys, gpuDet.info.keys)
            for ((k, v) in cpu.info) {
                val g = gpuDet.info.getValue(k)
                maxSRel = maxOf(maxSRel, abs(g.first - v.first) / v.first)
                val te = cpu.tileEps.getValue(k); val tg = gpuDet.tileEps.getValue(k)
                maxEpsAbs = maxOf(maxEpsAbs, te.indices.maxOf { abs(te[it] - tg[it]).toDouble() })
            }
            val x = Mat(); Core.bitwise_xor(cpu.mask, gpuDet.mask, x); diffPx += Core.countNonZero(x)
            val u = Mat(); Core.bitwise_or(cpu.mask, gpuDet.mask, u); unionPx += Core.countNonZero(u)
            cpuPx += Core.countNonZero(cpu.mask)
            blobsCpu += bc.size; blobsGpu += bg.size
            blobsMatched += bc.count { c -> bg.any { g -> hypot(g.cx - c.cx, g.cy - c.cy) < 1.0 } }
            if (bc.map { listOf(it.x, it.y, it.w, it.h, it.area) } == bg.map { listOf(it.x, it.y, it.w, it.h, it.area) }) identicalFrames++
            framesCompared++
        }
        val timing = timer.ms.entries.joinToString { "${it.key} %.1f".format(it.value) }
        println("changed px: CPU $cpuPx, union $unionPx, differing $diffPx (%.3f %% of union)".format(100.0 * diffPx / unionPx.coerceAtLeast(1)))
        println("noise s: max relative difference %.4f; tolerance ε per tile: max difference %.4f px".format(maxSRel, maxEpsAbs))
        println("blobs: CPU $blobsCpu, GPU $blobsGpu, CPU blobs with a GPU blob within 1 work px: $blobsMatched; frames with an identical blob list (same order): $identicalFrames of $framesCompared")
        println("time summed over 40 frames (ms; GPU on a software rasteriser, not the phone): $timing")
        gpuDet.close()
        assertTrue("objects must be found at all ($cpuPx px)", cpuPx > 500)
        assertTrue("masks differ on $diffPx of $unionPx px", diffPx <= 0.01 * unionPx)
        assertTrue("noise differs by ${maxSRel * 100} %", maxSRel <= 0.01)
        assertTrue("tolerance differs by $maxEpsAbs px", maxEpsAbs <= 0.02)
        assertTrue("blobs matched $blobsMatched of $blobsCpu (GPU $blobsGpu)", blobsMatched >= 0.97 * blobsCpu && abs(blobsGpu - blobsCpu) <= 0.03 * blobsCpu + 1)
    }

    /** More changed pixels than the list holds (a 44 % of the view changes at once): the GPU reads the full mask instead. */
    @Test fun gpuFullMaskFallbackMatchesCpu() {
        gpu!!.close()
        // The fixed 3 px ε cap: with D-042's resolution-scaled cap this cut changes fewer pixels than the list holds, and
        // this test is about the overflow path (gpuMaskMatchesCpu covers the scaled cap at 1280).
        for (warp in GpuChangeDetector.Warp.entries) fullMaskMatchesCpu(GpuChangeDetector(FIXED_CAP, LwjglGl.tryThread().first!!, warpChoice = warp))
    }

    private fun fullMaskMatchesCpu(gpuDet: GpuChangeDetector) {
        val w = 1280; val h = 960; val scale = w / 320.0
        val cpu = ChangeDetector(FIXED_CAP)
        val a = SyntheticScene.texture(11, w, h, 1.0)
        val b = a.clone(); SyntheticScene.texture(12, w, h, 1.0).submat(150, 750, 200, 1100).copyTo(b.submat(150, 750, 200, 1100))
        val id = ChangeDetector.scaled(Mat.eye(3, 3, CvType.CV_64F), 1.0 / scale); val timer = StageTimer()
        var changed = 0
        for (i in 0 until 12) {
            val img = if (i < 10) a else b
            val bc = cpu.detect(img, id, scale, timer, true); val bg = gpuDet.detect(img, id, scale, timer, true)
            val x = Mat(); org.opencv.core.Core.bitwise_xor(cpu.mask, gpuDet.mask, x)
            val diff = org.opencv.core.Core.countNonZero(x); changed = org.opencv.core.Core.countNonZero(cpu.mask)
            assertTrue("frame $i: masks differ on $diff px", diff <= 0.001 * changed + 2)
            assertEquals("frame $i blobs", bc.map { listOf(it.x, it.y, it.w, it.h, it.area) }, bg.map { listOf(it.x, it.y, it.w, it.h, it.area) })
        }
        println("${gpuDet.backend}: 44 % of the view changed: $changed changed px (list holds ${gpuDet.cap}): full-mask path, same mask and blobs as the CPU")
        gpuDet.close()
        assertTrue("the cut must overflow the list ($changed ≤ ${w * h / 16})", changed > w * h / 16)
    }

    /** The self-test the phone's probe screen runs (GPU_CHANGE) passes here too. */
    @Test fun selfTestPasses() {
        gpu!!.close()
        val r = com.motionscout.motion.gpu.GpuSelfTest.run({ LwjglGl() })
        println("self-test: $r")
        assertTrue(r.toString(), r.pass && r.error == null)
        assertTrue("texture warps must equal buffer warps: ${r.warpCheck}", r.warpCheck!!.startsWith("texture = buffer"))
    }

    /** The whole engine with the GPU stage finds the same small objects as with the CPU stage, at 1280×960. */
    @Test fun gpuEngineFindsSameSmallObjects() {
        gpu!!.close() // the benchmark makes its own GL thread per run
        val bench = SmallObjectBenchmarkTest().apply { loadForOtherTests() }
        val cfg = MotionConfig(changeMaxWidth = 1280)
        val cells = listOf(1 to 1.0, 2 to 0.5, 2 to 2.0, 3 to 0.5, 4 to 4.0)
        val lines = ArrayList<String>()
        for ((side, speed) in cells) {
            val c = bench.run(cfg, side, speed, width = 1280)
            val g = bench.run(cfg, side, speed, width = 1280, gpu = true)
            lines += "%d px @ %.1f px/f: recall CPU %.2f, GPU %.2f; false blobs/frame CPU %.3f, GPU %.3f".format(side, speed, c.recall, g.recall, c.fpPerFrame, g.fpPerFrame)
            assertTrue(lines.last(), abs(c.recall - g.recall) <= 0.05 && g.fpPerFrame <= c.fpPerFrame + 0.02)
        }
        val cam = bench.run(cfg, 0, 0.0, width = 1280, gpu = true)
        lines += "camera only, GPU: false blobs/frame %.3f".format(cam.fpPerFrame)
        lines.forEach(::println)
        assertTrue(lines.last(), cam.fpPerFrame <= 0.02)
    }

    private companion object { val FIXED_CAP = MotionConfig(changeEpsMaxScales = false) }
}
