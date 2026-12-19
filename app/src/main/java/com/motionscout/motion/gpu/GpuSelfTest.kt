package com.motionscout.motion.gpu

import com.motionscout.core.Stats
import com.motionscout.motion.ChangeDetector
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.StageTimer
import kotlinx.serialization.Serializable
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Result of [GpuSelfTest]: the GPU change stage against the CPU one on the same synthetic frames (D-037). */
@Serializable
data class GpuSelfTestReport(
    val renderer: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val frames: Int = 0,
    val changedPxCpu: Long = 0,
    val changedPxUnion: Long = 0,
    val differingPx: Long = 0,
    val blobsCpu: Int = 0,
    val blobsGpu: Int = 0,
    val blobsMatched: Int = 0,
    /** Median time of one detect() call (ms), all baselines, after a warm-up. */
    val cpuMsMedian: Double? = null,
    val gpuMsMedian: Double? = null,
    /** GPU detector, per part (median ms): CPU side ("change.upload", "change.gpu" = GPU work and read-back, "change.cc"). */
    val gpuStagesMs: Map<String, Double> = emptyMap(),
    /** Same frames through a profiled GPU detector that waits after each pass ("gpu.prep", "gpu.sample", …). */
    val gpuPassesMs: Map<String, Double> = emptyMap(),
    val limits: GlLimits? = null,
    /** Prep variant this GPU chose, and the timing it chose by (ms, median). */
    val prepMode: String? = null,
    val prepTimesMs: Map<String, Double> = emptyMap(),
    /** Warp variant this GPU chose ("BUFFER" loads or "TEXTURE" textureGather), and the timing it chose by (ms, median). */
    val warpMode: String? = null,
    val warpTimesMs: Map<String, Double> = emptyMap(),
    /** Whether texture warps gave exactly the buffer result on this GPU (checked at the first frame; if not, buffer warps are used). */
    val warpCheck: String? = null,
    val pass: Boolean = false,
    val error: String? = null,
)

/**
 * Runs the CPU [ChangeDetector] and the [GpuChangeDetector] on the same synthetic 1280×960 frames (textured scene,
 * handheld-like camera motion, two small moving objects, noise σ 3) and compares masks, blobs and time. Used by the
 * phone's probe screen and by the JVM tests (with Mesa). Needs OpenCV loaded.
 */
object GpuSelfTest {
    fun run(makeGl: () -> Gl, frames: Int = 40, w: Int = 1280, h: Int = 960): GpuSelfTestReport {
        val cfg = MotionConfig()
        val scale = w / cfg.workWidth.toDouble()
        val gpu = try { GpuChangeDetector(cfg, GlThread("gpu-selftest", makeGl)) } catch (e: Throwable) {
            return GpuSelfTestReport(error = "GPU start: ${e.javaClass.simpleName}: ${e.message}")
        }
        val cpu = ChangeDetector(cfg)
        var prof: GpuChangeDetector? = null // made after the first frame, with the variants [gpu] chose
        return try {
            Core.setRNGSeed(7)
            val tex = Mat(h + 300, w + 400, CvType.CV_8U)
            Core.randu(tex, 0.0, 255.0)
            val fine = Mat(); Imgproc.GaussianBlur(tex, fine, Size(0.0, 0.0), 1.5)
            val coarse = Mat(); Imgproc.GaussianBlur(tex, coarse, Size(0.0, 0.0), 8.0)
            Core.normalize(coarse, coarse, 0.0, 255.0, Core.NORM_MINMAX)
            Core.addWeighted(fine, 0.5, coarse, 0.5, 0.0, tex)
            val noise = Mat(h, w, CvType.CV_16S); val img16 = Mat()
            var camPrev: Mat? = null
            var cpuPx = 0L; var unionPx = 0L; var diffPx = 0L; var bc = 0; var bg = 0; var bm = 0
            val cpuMs = ArrayList<Double>(); val gpuMs = ArrayList<Double>()
            val x = Mat(); val u = Mat(); val timer = StageTimer()
            val stages = HashMap<String, ArrayList<Double>>(); val passes = HashMap<String, ArrayList<Double>>()
            for (i in 0 until frames) {
                val a = 0.002 * sin(i * 0.3)
                val cam = Mat(3, 3, CvType.CV_64F).apply {
                    put(0, 0, cos(a), -sin(a), -200.0 - 1.3 * i - 4 * sin(i * 0.5), sin(a), cos(a), -150.0 - 0.6 * i + 3 * cos(i * 0.4), 1e-7 * i, 0.0, 1.0)
                }
                val world = tex.clone()
                Imgproc.rectangle(world, Point(600.0 + 2.0 * i, 500.0 + 0.5 * i), Point(602.0 + 2.0 * i, 502.0 + 0.5 * i), Scalar(20.0), -1)
                Imgproc.rectangle(world, Point(900.0 - 1.5 * i, 700.0), Point(907.0 - 1.5 * i, 707.0), Scalar(235.0), -1)
                val img = Mat(); Imgproc.warpPerspective(world, img, cam, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT)
                world.release()
                Core.randn(noise, 0.0, 3.0); img.convertTo(img16, CvType.CV_16S); Core.add(img16, noise, img16); img16.convertTo(img, CvType.CV_8U)
                val hFull = camPrev?.let { p -> val r = Mat(); Core.gemm(cam, p.inv(), 1.0, Mat(), 0.0, r); r } ?: Mat.eye(3, 3, CvType.CV_64F)
                val hWork = ChangeDetector.scaled(hFull, 1.0 / scale)
                var t0 = System.nanoTime()
                val blobsC = cpu.detect(img, hWork, scale, timer, true)
                val tc = (System.nanoTime() - t0) / 1e6
                val gt = StageTimer()
                t0 = System.nanoTime()
                val blobsG = gpu.detect(img, hWork, scale, gt, true)
                val tg = (System.nanoTime() - t0) / 1e6
                if (i == 0) prof = try {
                    GpuChangeDetector(cfg, GlThread("gpu-selftest-profile", makeGl), profile = true, prepChoice = gpu.prepMode, warpChoice = gpu.warpMode)
                } catch (e: Throwable) { null }
                val pt = StageTimer(); prof?.detect(img, hWork, scale, pt, true)
                if (i >= 10) {
                    for (k in listOf("change.upload", "change.gpu", "change.cc")) gt.ms[k]?.let { stages.getOrPut(k) { ArrayList() } += it }
                    for ((k, v) in pt.ms) if (k.startsWith("gpu.")) passes.getOrPut(k) { ArrayList() } += v
                }
                camPrev?.release(); camPrev = cam; img.release(); hFull.release(); hWork.release()
                if (cpu.info.isEmpty()) continue
                if (i >= 10) { cpuMs += tc; gpuMs += tg } // after warm-up and once all baselines run
                Core.bitwise_xor(cpu.mask, gpu.mask, x); diffPx += Core.countNonZero(x)
                Core.bitwise_or(cpu.mask, gpu.mask, u); unionPx += Core.countNonZero(u)
                cpuPx += Core.countNonZero(cpu.mask)
                bc += blobsC.size; bg += blobsG.size
                bm += blobsC.count { c -> blobsG.any { g -> hypot(g.cx - c.cx, g.cy - c.cy) < 1.0 } }
            }
            val pass = cpuPx > 500 && diffPx <= 0.01 * unionPx && bm >= 0.97 * bc && kotlin.math.abs(bg - bc) <= 0.03 * bc + 1
            GpuSelfTestReport(gpu.backend.removePrefix("gpu: "), w, h, frames, cpuPx, unionPx, diffPx, bc, bg, bm, Stats.median(cpuMs), Stats.median(gpuMs),
                stages.mapValues { Stats.median(it.value) ?: 0.0 }.toSortedMap(), passes.mapValues { Stats.median(it.value) ?: 0.0 }.toSortedMap(), gpu.limits,
                gpu.prepMode.name, LinkedHashMap(gpu.prepTimesMs), gpu.warpMode.name, LinkedHashMap(gpu.warpTimesMs), gpu.warpCheck, pass)
        } catch (e: Throwable) {
            GpuSelfTestReport(renderer = gpu.backend.removePrefix("gpu: "), error = "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            gpu.close(); prof?.close()
        }
    }
}
