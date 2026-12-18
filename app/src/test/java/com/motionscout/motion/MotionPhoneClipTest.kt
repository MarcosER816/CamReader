package com.motionscout.motion

import com.motionscout.bundle.BundleReader
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.GyroAlignment
import com.motionscout.pipeline.PixelFormat
import com.motionscout.pipeline.ReplaySource
import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.sqrt

/**
 * Phase 2 on Mark's real Phase 1 clip, without its images (privacy): the committed bundle keeps timestamps, metadata
 * and the real gyro; `phase1_image_homographies.txt` keeps the frame-to-frame camera homographies measured on the real
 * images (derived numbers only, written by [PrivateClipLocalTest]).
 */
class MotionPhoneClipTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/phone").exists() }
    private val clip = File(root, "testdata/phone/phase1_clip_no_images.zip")
    private val hFile = File(root, "testdata/phone/phase1_image_homographies.txt")

    @Before fun load() = TestOpenCv.load()

    private fun homographies(): Map<Int, DoubleArray> = hFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { l -> val p = l.trim().split(Regex("\\s+")); p[0].toInt() to p.drop(1).map { it.toDouble() }.toDoubleArray() }

    private val corners = listOf(0.0 to 0.0, 319.0 to 0.0, 0.0 to 239.0, 319.0 to 239.0)
    private fun err(h1: DoubleArray, h2: DoubleArray) = sqrt(corners.sumOf { (x, y) ->
        val (a, b) = BlobAssociator.apply(h1, x, y); val (c, d) = BlobAssociator.apply(h2, x, y); (a - c) * (a - c) + (b - d) * (b - d) } / 4)
    private fun median(v: List<Double>) = v.sorted()[v.size / 2]

    /** The gyro mapping and time offset in [MotionEngine]/[MotionConfig] predict the real camera rotation best. */
    @Test fun calibratedGyroPredictsTheRealCameraMotion() {
        val hs = homographies()
        assertEquals(300, hs.size)
        val (frames, gyro) = BundleReader(clip).use { r -> r.frames().toList() to GyroAlignment(r.gyro()) }
        val k = Intrinsics.fromHfov(320, 240, 96.9)
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val off = MotionConfig().gyroTimeOffsetNs
        // Pairs where the camera clearly moved (> 1.5 px at the corners without compensation).
        val big = hs.filter { (_, h) -> err(h, identity) > 1.5 }
        fun medianFor(axes: GyroAxes, offNs: Long) = median(big.map { (i, h) ->
            val th = gyro.integrate(frames[i - 1].midExposureNs + offNs, frames[i].midExposureNs + offNs)!!
            val g = DoubleArray(9); axes.homography(th, k).get(0, 0, g); err(h, g) })
        val none = median(big.values.map { err(it, identity) })
        val chosen = medianFor(GyroAxes(MotionEngine.DEFAULT_GYRO_AXES), off)
        val others = GyroAxes.all().filter { it.map != MotionEngine.DEFAULT_GYRO_AXES }.map { it.map to medianFor(it, off) }.sortedBy { it.second }
        println("pairs with motion: ${big.size}; median corner error px: none ${"%.2f".format(none)}, " +
            "axes ${MotionEngine.DEFAULT_GYRO_AXES} +${off / 1_000_000} ms ${"%.2f".format(chosen)}, " +
            "no offset ${"%.2f".format(medianFor(GyroAxes(MotionEngine.DEFAULT_GYRO_AXES), 0))}, next best ${others[0].first} ${"%.2f".format(others[0].second)}")
        assertTrue(big.size >= 80)
        assertTrue(chosen < 0.4 * none)
        assertTrue(chosen < 0.7 * others[0].second)
        assertTrue(chosen < 1.0)
    }

    /** Image-free bundle replayed as recorded: no crash, nothing reported. */
    @Test fun imageFreeBundleReplaysWithoutCrash() {
        val engine = MotionEngine(hFovFor = { 96.9 })
        val bus = FrameBus(); var results = 0; var seen = 0
        bus.subscribe("motion") { f -> seen++; if (engine.process(f) != null) results++ }
        BundleReader(clip).use { ReplaySource(it, bus).run() }
        assertEquals(301, seen); assertEquals(0, results)
    }

    /**
     * End-to-end replay with Mark's real camera motion (measured homographies), real timestamps, metadata and gyro, on a
     * synthetic texture: with only the camera moving there must be no blobs; with a person-sized patch walking across,
     * one stable blob. Logs blobs per frame.
     */
    @Test fun replayWithMarksRealCameraMotion() {
        for (walker in listOf(false, true)) {
            val (frames, gyro) = BundleReader(clip).use { r -> r.frames().toList() to GyroAlignment(r.gyro()) }
            val hs = homographies()
            val tex = SyntheticScene.texture(11, 960, 720, 1.0)
            val person = SyntheticScene.texture(12, 60, 120, 1.0)
            var cam = Mat(3, 3, CvType.CV_64F).apply { put(0, 0, 1.0, 0.0, -320.0, 0.0, 1.0, -240.0, 0.0, 0.0, 1.0) }
            val engine = MotionEngine(hFovFor = { f -> if (f.meta?.physicalCameraId == "3") 96.9 else null }, gyro = { a, b -> gyro.integrate(a, b) })
            val log = StringBuilder(); val results = ArrayList<MotionResult?>()
            for ((i, src) in frames.withIndex()) {
                if (i > 0) { val h = Mat(3, 3, CvType.CV_64F); h.put(0, 0, *hs.getValue(i)); val c = Mat(); Core.gemm(h, cam, 1.0, Mat(), 0.0, c); cam = c }
                // The walker moves through the world (texture) at 1.5 px/frame, 20×40 px, and is filmed with the real camera motion.
                val world = if (walker && i in 60..239) tex.clone().also { w ->
                    val r = Rect(320 + 20 + ((i - 60) * 1.5).toInt(), 240 + 110, 20, 40)
                    val p = Mat(); Imgproc.resize(person, p, Size(20.0, 40.0), 0.0, 0.0, Imgproc.INTER_AREA); p.copyTo(w.submat(r))
                } else tex
                val img = Mat(); Imgproc.warpPerspective(world, img, cam, Size(320.0, 240.0), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT)
                val data = ByteArray(320 * 240); img.get(0, 0, data)
                val r = engine.process(Frame(src.timestampNs, 320, 240, PixelFormat.GRAY8, data, src.rotationDegrees, src.meta, src.arrivalNs))
                results += r
                if (r != null) log.append("$i ${r.ego.method} ${r.ego.inliers}/${r.ego.tracked} blobs=${r.blobs.map { "#${it.id} ${it.x},${it.y} ${it.w}x${it.h}" }}\n")
            }
            val s = engine.stats.summary()
            println("walker=$walker frames=${s.frames} ego=${s.egoMethods} blobsPerFrame=${s.blobsPerFrame}")
            s.stageMs.forEach { (k, v) -> println("  stage $k: median ${"%.2f".format(v.median)} ms, p95 ${"%.2f".format(v.p95)} ms") }
            print(log.lines().filter { it.isNotBlank() }.let { it.take(3) + "…" + it.drop(it.size - 3) }.joinToString("\n", postfix = "\n"))
            val homography = s.egoMethods[EgoMethod.HOMOGRAPHY.name] ?: 0
            assertTrue("homography on $homography of ${s.frames}", homography >= 0.95 * s.frames)
            if (!walker) {
                assertEquals("camera-only blobs", 0, results.sumOf { it?.blobs?.size ?: 0 })
            } else {
                val during = (66..239).map { results[it]!!.blobs }
                val hit = during.count { b -> b.size == 1 }
                val ids = during.flatten().map { it.id }.groupingBy { it }.eachCount()
                println("walker: exactly one blob on $hit of ${during.size} frames; ids $ids; blobs outside the walk ${(0..59).sumOf { results[it]?.blobs?.size ?: 0 } + (246 until results.size).sumOf { results[it]?.blobs?.size ?: 0 }}")
                assertTrue(hit >= 0.9 * during.size)
                assertTrue("one dominant id", ids.values.max() >= 0.9 * during.size)
            }
        }
    }
}
