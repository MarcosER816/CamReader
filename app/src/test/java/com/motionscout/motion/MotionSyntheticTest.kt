package com.motionscout.motion

import com.motionscout.pipeline.Frame
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.core.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Phase 2 proofs on synthetic frames with exact ground truth (JVM + desktop OpenCV 4.13.0). */
class MotionSyntheticTest {
    @Before fun opencv() = TestOpenCv.load()

    private val corners = listOf(0.0 to 0.0, 319.0 to 0.0, 0.0 to 239.0, 319.0 to 239.0)

    private fun apply(h: DoubleArray, x: Double, y: Double) = BlobAssociator.apply(h, x, y)
    private fun matToArray(m: Mat) = DoubleArray(9).also { m.get(0, 0, it) }

    private fun cornerRms(est: DoubleArray, truth: DoubleArray): Double {
        var s = 0.0
        for ((x, y) in corners) {
            val (ax, ay) = apply(est, x, y); val (bx, by) = apply(truth, x, y)
            s += (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
        }
        return sqrt(s / corners.size)
    }

    private fun iou(b: Blob, r: Rect): Double {
        val ix = max(0.0, min(b.x + b.w, (r.x + r.width).toDouble()) - max(b.x, r.x.toDouble()))
        val iy = max(0.0, min(b.y + b.h, (r.y + r.height).toDouble()) - max(b.y, r.y.toDouble()))
        val inter = ix * iy
        return inter / (b.w * b.h + r.width.toDouble() * r.height - inter)
    }

    private fun run(scene: SyntheticScene, n: Int, engine: MotionEngine = MotionEngine(), map: (Frame) -> Frame = { it }) =
        (0 until n).map { t -> engine.process(map(scene.frame(t))) }

    /** Square 40×40 moving (+3, −1.5) px/frame relative to the frame, starting near the middle. */
    private val movingSquare: (Int) -> Rect = { t -> Rect(110 + 3 * t, 110 - (1.5 * t).toInt(), 40, 40) }

    @Test fun homographyErrorBelowOnePixelRmsOnCorners() {
        val scene = SyntheticScene().apply { square = movingSquare }
        val results = run(scene, 12)
        val errs = results.mapIndexedNotNull { t, r -> r?.let { cornerRms(it.ego.h.toDoubleArray(), matToArray(scene.trueH(t))) } }
        println("homography corner RMS px per frame: ${errs.map { "%.3f".format(it) }}")
        assertEquals(11, errs.size)
        assertTrue(results.drop(1).all { it!!.ego.method == EgoMethod.HOMOGRAPHY })
        assertTrue("max ${errs.max()}", errs.all { it < 1.0 })
    }

    @Test fun movingSquareIsOneBlobWithIouAtLeast08() {
        val scene = SyntheticScene().apply { square = movingSquare }
        val results = run(scene, 14)
        // Frame 0 has no pair and frame 1 has no mask history yet, so the square is segmented from frame 2 and,
        // after 3 consecutive matches (minTrackAge), reported from frame 4.
        assertTrue((0 until 4).all { results[it]?.blobs.isNullOrEmpty() })
        val ious = (4 until 14).map { t ->
            val blobs = results[t]!!.blobs
            assertEquals("frame $t blobs ${blobs.map { "${it.x},${it.y} ${it.w}x${it.h}" }}", 1, blobs.size)
            iou(blobs[0], movingSquare(t))
        }
        println("moving square IoU per frame: ${ious.map { "%.3f".format(it) }}")
        assertTrue("min IoU ${ious.min()}", ious.all { it >= 0.8 })
        // Its residual flow is the square's motion relative to the (camera-moved) background, and the id is stable.
        val flowErr = (4 until 14).map { t ->
            val b = results[t]!!.blobs[0]; val g = movingSquare(t); val gp = movingSquare(t - 1)
            val (bx, by) = apply(matToArray(scene.trueH(t)), gp.x + 20.0, gp.y + 20.0) // where the background under the old centre went
            Math.hypot(b.flowDx - (g.x - bx + 20.0), b.flowDy - (g.y - by + 20.0))
        }
        println("blob flow error vs true residual (px): ${flowErr.map { "%.2f".format(it) }}")
        assertTrue("mean flow error ${flowErr.average()}", flowErr.average() < 0.7)
        assertEquals(1, results.drop(4).map { it!!.blobs[0].id }.distinct().size)
    }

    @Test fun zeroBlobsWhenOnlyTheCameraMoves() {
        val scene = SyntheticScene(rotDegPerFrame = 0.5, shiftPerFrame = 3.0 to -2.0, scalePerFrame = 1.004)
        val results = run(scene, 30)
        val counts = results.map { it?.blobs?.size ?: 0 }
        println("camera-only blobs per frame: $counts; thresholds: ${results.mapNotNull { it?.thresholdPx }.map { "%.2f".format(it) }}")
        assertEquals(0, counts.sum())
    }

    @Test fun zeroBlobsWhenOnlyTheCameraMovesWithSensorNoise() {
        val scene = SyntheticScene(seed = 7, rotDegPerFrame = -0.4, shiftPerFrame = -2.0 to 1.5)
        val results = run(scene, 30) { FrameAugment.gaussian(it, 4.0, seed = it.timestampNs.toInt()) }
        assertEquals(0, results.sumOf { it?.blobs?.size ?: 0 })
    }

    @Test fun growingSquareHasPositiveAreaRateAndShrinkingNegative() {
        fun rates(growth: Double): List<Double> {
            val scene = SyntheticScene(seed = 3).apply {
                square = { t ->
                    val s = 48.0 * Math.pow(growth, t.toDouble())
                    val cx = 150.0 + 1.5 * t; val cy = 120.0
                    Rect((cx - s / 2).toInt(), (cy - s / 2).toInt(), s.toInt(), s.toInt())
                }
            }
            val results = run(scene, 14)
            return results.drop(3).mapNotNull { r -> r!!.blobs.maxByOrNull { it.area }?.areaRate }
        }
        val grow = rates(1.05); val shrink = rates(1 / 1.05)
        println("area rate, growing 5%/frame: ${grow.map { "%.3f".format(it) }}")
        println("area rate, shrinking 5%/frame: ${shrink.map { "%.3f".format(it) }}")
        assertTrue(grow.size >= 8 && shrink.size >= 8)
        // Side +5 %/frame = area +10.25 %/frame.
        assertTrue("growing mean ${grow.average()}", grow.average() > 0.05)
        assertTrue("growing last ${grow.last()}", grow.takeLast(5).all { it > 0 })
        assertTrue("shrinking mean ${shrink.average()}", shrink.average() < -0.05)
    }

    @Test fun gyroTakesOverWhenTheSceneHasTooFewFeatures() {
        // Sky-like: only the bottom 10 % of the background is textured, the camera only rotates.
        val axes = GyroAxes(listOf(1, 2, 3))
        val k = Intrinsics.fromHfov(320, 240, 96.9)
        val theta = doubleArrayOf(0.002, -0.003, 0.004) // rad per frame, device axes
        val scene = SyntheticScene(seed = 5, rotDegPerFrame = 0.0, shiftPerFrame = 0.0 to 0.0, scalePerFrame = 1.0,
            perspective = 0.0 to 0.0, texturedFraction = 0.1)
        // Frames generated by the same rotation homography each step.
        val h = matToArray(axes.homography(theta, k))
        val engine = MotionEngine(hFovFor = { 96.9 }, gyro = { _, _ -> theta }, gyroAxes = axes)
        var img = scene.frame(0)
        val results = (0 until 6).map { t ->
            if (t > 0) {
                val m = Mat(240, 320, org.opencv.core.CvType.CV_8U); m.put(0, 0, img.data)
                val out = Mat(); val hm = Mat(3, 3, org.opencv.core.CvType.CV_64F); hm.put(0, 0, *h)
                org.opencv.imgproc.Imgproc.warpPerspective(m, out, hm, m.size(), org.opencv.imgproc.Imgproc.INTER_LINEAR, org.opencv.core.Core.BORDER_REPLICATE)
                val d = ByteArray(320 * 240); out.get(0, 0, d)
                img = Frame(img.timestampNs + 33_333_333L, 320, 240, img.format, d, 90, null, img.timestampNs + 33_333_333L)
            }
            engine.process(img)
        }.drop(1)
        assertTrue(results.map { it!!.ego.method }.toString(), results.all { it!!.ego.method == EgoMethod.GYRO })
        assertTrue(results.all { cornerRms(it!!.ego.h.toDoubleArray(), h) < 1e-6 })
        // Same scene without a gyro: no estimate, and so no (false) blobs.
        val noGyro = MotionEngine()
        val r2 = (0 until 3).map { noGyro.process(scene.frame(0, 1_000_000_000L + it * 33_333_333L)) }.drop(1)
        assertTrue(r2.all { it!!.ego.method == EgoMethod.NONE && it.blobs.isEmpty() })
    }

    @Test fun gyroPriorDoesNotOverrideAGoodHomography() {
        val scene = SyntheticScene().apply { square = movingSquare }
        // A deliberately wrong gyro prior: the image homography must still win.
        val engine = MotionEngine(hFovFor = { 96.9 }, gyro = { _, _ -> doubleArrayOf(0.01, 0.0, 0.0) })
        val results = run(scene, 8, engine)
        assertTrue(results.drop(1).all { it!!.ego.method == EgoMethod.HOMOGRAPHY })
        val errs = results.mapIndexedNotNull { t, r -> r?.let { cornerRms(it.ego.h.toDoubleArray(), matToArray(scene.trueH(t))) } }
        assertTrue("max ${errs.max()}", errs.all { it < 1.0 })
    }
}
