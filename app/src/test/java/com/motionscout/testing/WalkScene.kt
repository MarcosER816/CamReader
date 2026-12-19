package com.motionscout.testing

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * A 3-D scene seen by a camera that walks forward (D-040): a far wall, a floor, posts at several depths (these give
 * parallax, which one homography can't remove) and objects that really move. Rendered plane by plane with exact
 * homographies, far to near, with anti-aliased edges. World metres: x right, y down, z forward; the camera starts at
 * the origin and walks along +z with a handheld sway and bob and small rotations.
 */
class WalkScene(
    val width: Int = 640,
    val height: Int = 480,
    hFovDeg: Double = 96.9, // the POCO's ultrawide (Phase 0)
    /** Walking speed, m per frame (1.4 m/s at 30 fps = 0.047). 0 = camera only sways (handheld, standing). */
    private val walkPerFrame: Double = 0.047,
    private val withMovers: Boolean = true,
    seed: Long = 3,
    /**
     * Multiplies the camera's small rotations (D-043). 1: yaw 0.6°, pitch 0.4°, roll 0.3° (≈ 5°/s at most). 6: a phone
     * held while walking, ≈ 40°/s at most (Mark's walk on the phone: rate p95 ≈ 30°/s).
     */
    private val shake: Double = 1.0,
) {
    private val f = width / 2.0 / tan(Math.toRadians(hFovDeg / 2))

    /** A textured rectangle in a plane: point (u, v) of [tex] (px) is at world [origin] + u/ppm·[du] + v/ppm·[dv]. */
    class Layer(val tex: Mat, val origin: DoubleArray, val du: DoubleArray, val dv: DoubleArray, val ppm: Double, val depth: Double,
                val move: (Int) -> DoubleArray = { doubleArrayOf(0.0, 0.0, 0.0) }, val mover: Boolean = false, val alongZ: Boolean = false) {
        /** Texture blurred to the scale it is seen at (a real lens and sensor integrate; plain resampling would shimmer). */
        lateinit var seen: Mat
    }

    private fun tex(s: Long, w: Int, h: Int, level: Double? = null): Mat {
        val t = SyntheticScene.texture(s, w, h, 1.0)
        if (level != null) { Core.multiply(t, Scalar(0.6), t); Core.add(t, Scalar(level), t) }
        return t
    }

    val layers: List<Layer> = buildList {
        add(Layer(tex(seed, 2400, 1500), doubleArrayOf(-30.0, -18.0, 25.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 40.0, 25.0))
        // Floor 1.5 m below the camera, from 3 m to 14 m ahead.
        add(Layer(tex(seed + 1, 1600, 550), doubleArrayOf(-16.0, 1.5, 3.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 50.0, 8.0, alongZ = true))
        // Posts (0.35 m × 2.5 m) at several depths, left and right of the path.
        val posts = listOf(-2.2 to 6.0, 2.0 to 8.0, -1.6 to 11.0, 2.6 to 13.0, -3.0 to 16.0, 1.2 to 19.0)
        for ((i, p) in posts.withIndex()) add(Layer(tex(seed + 10 + i, 70, 500, 40.0 + 25 * (i % 4)), doubleArrayOf(p.first, -1.0, p.second),
            doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 200.0, p.second))
        if (withMovers) {
            // A person-sized box crossing at 9 m (1.2 m/s), and a small object (0.25 m) crossing at 15 m (1 m/s).
            add(Layer(tex(seed + 30, 100, 340, 60.0), doubleArrayOf(-3.0, -0.2, 9.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 200.0, 9.0,
                move = { k -> doubleArrayOf(0.04 * k, 0.0, 0.0) }, mover = true))
            add(Layer(tex(seed + 31, 50, 50, 20.0), doubleArrayOf(2.5, 0.6, 15.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 200.0, 15.0,
                move = { k -> doubleArrayOf(-0.033 * k, 0.0, 0.0) }, mover = true))
            // A car-sized box (1.6 × 1.2 m) on the floor crossing the walking path at 7 m, 1.5 m/s.
            add(Layer(tex(seed + 32, 320, 240, 90.0), doubleArrayOf(-2.6, 0.3, 7.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 200.0, 7.0,
                move = { k -> doubleArrayOf(0.05 * k, 0.0, 0.0) }, mover = true))
        }
    }.sortedByDescending { it.depth }.onEach { l ->
        val texelsPerPx = l.ppm * l.depth / f // at the final resolution
        val su = 0.5 * texelsPerPx; val sv = if (l.alongZ) su * l.depth / 1.5 else su // the floor is foreshortened along z
        l.seen = if (su < 0.5) l.tex else Mat().also { Imgproc.GaussianBlur(l.tex, it, Size(0.0, 0.0), su, sv, Core.BORDER_REFLECT) }
    }

    /** True epipole in frame k of the pair (k − back, k): camera centre k − back seen from camera k (homogeneous, image px). */
    fun epipole(k: Int, back: Int): DoubleArray {
        val (c0, _) = pose(k - back); val (c1, r) = pose(k)
        val d = DoubleArray(3) { c0[it] - c1[it] }
        val rd = DoubleArray(3) { i -> r[3 * i] * d[0] + r[3 * i + 1] * d[1] + r[3 * i + 2] * d[2] }
        return doubleArrayOf(f * rd[0] + width / 2.0 * rd[2], f * rd[1] + height / 2.0 * rd[2], rd[2])
    }

    /** Camera centre and world → camera rotation at frame k. */
    fun pose(k: Int): Pair<DoubleArray, DoubleArray> = pose(k.toDouble())

    /** At a fractional frame time (for the gyro). */
    fun pose(k: Double): Pair<DoubleArray, DoubleArray> {
        val c = doubleArrayOf(0.03 * sin(2 * PI * k / 30), 0.02 * sin(2 * PI * k / 15), walkPerFrame * k)
        val yaw = Math.toRadians(shake * 0.6 * sin(2 * PI * k / 30 + 0.5)); val pitch = Math.toRadians(shake * 0.4 * sin(2 * PI * k / 15)); val roll = Math.toRadians(shake * 0.3 * sin(2 * PI * k / 40))
        fun rx(a: Double) = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(a), -sin(a), 0.0, sin(a), cos(a))
        fun ry(a: Double) = doubleArrayOf(cos(a), 0.0, sin(a), 0.0, 1.0, 0.0, -sin(a), 0.0, cos(a))
        fun rz(a: Double) = doubleArrayOf(cos(a), -sin(a), 0.0, sin(a), cos(a), 0.0, 0.0, 0.0, 1.0)
        return c to mul(rz(roll), mul(rx(pitch), ry(yaw)))
    }

    /** Homography from a layer's texture px to the image at frame k. */
    fun layerH(l: Layer, k: Int): DoubleArray {
        val (c, r) = pose(k)
        val o = l.origin.copyOf(); val mv = l.move(k); for (i in 0..2) o[i] += mv[i] - c[i]
        // Columns: du/ppm, dv/ppm, origin − C; then R, then K.
        val m = DoubleArray(9) { i -> val row = i / 3; when (i % 3) { 0 -> l.du[row] / l.ppm; 1 -> l.dv[row] / l.ppm; else -> o[row] } }
        val kk = doubleArrayOf(f, 0.0, width / 2.0, 0.0, f, height / 2.0, 0.0, 0.0, 1.0)
        return mul(kk, mul(r, m))
    }

    /** Projected bounding boxes (image px: x0, y0, x1, y1) of the moving objects at frame k. */
    fun moverBoxes(k: Int): List<DoubleArray> = layers.filter { it.mover }.map { l ->
        val h = layerH(l, k); val w = l.tex.cols().toDouble(); val hh = l.tex.rows().toDouble()
        val pts = listOf(0.0 to 0.0, w to 0.0, 0.0 to hh, w to hh).map { (u, v) -> val z = h[6] * u + h[7] * v + h[8]; ((h[0] * u + h[1] * v + h[2]) / z) to ((h[3] * u + h[4] * v + h[5]) / z) }
        doubleArrayOf(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
    }

    private val acc = Mat(); private val a = Mat(); private val layerImg = Mat(); private val one = Mat()

    /** Rendered at 2× and area-averaged down (anti-aliased edges). */
    fun image(k: Int): Mat {
        val ss = 2
        acc.create(height * ss, width * ss, CvType.CV_32F); acc.setTo(Scalar(128.0))
        val size = Size(width.toDouble() * ss, height.toDouble() * ss)
        val up = doubleArrayOf(ss.toDouble(), 0.0, (ss - 1) / 2.0, 0.0, ss.toDouble(), (ss - 1) / 2.0, 0.0, 0.0, 1.0)
        for (l in layers) {
            val hm = Mat(3, 3, CvType.CV_64F); hm.put(0, 0, *mul(up, layerH(l, k)))
            Imgproc.warpPerspective(l.seen, layerImg, hm, size, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
            if (one.size() != l.tex.size()) { one.create(l.tex.size(), CvType.CV_32F) }
            one.setTo(Scalar(1.0))
            Imgproc.warpPerspective(one, a, hm, size, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
            val li = Mat(); layerImg.convertTo(li, CvType.CV_32F)
            // acc = acc·(1 − a) + layer·a
            val t = Mat(); Core.subtract(li, acc, t); Core.multiply(t, a, t); Core.add(acc, t, acc)
            li.release(); t.release(); hm.release()
        }
        val small = Mat(); Imgproc.resize(acc, small, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val out = Mat(); small.convertTo(out, CvType.CV_8U); small.release()
        return out
    }

    fun frame(k: Int, noiseSigma: Double = 3.0): Frame {
        val img = image(k); val data = ByteArray(width * height); img.get(0, 0, data); img.release()
        val ts = 1_000_000_000L + k * 33_333_333L
        val fr = Frame(ts, width, height, PixelFormat.GRAY8, data, 90, null, ts)
        return if (noiseSigma > 0) FrameAugment.gaussian(fr, noiseSigma, seed = k + 77) else fr
    }

    /**
     * A gyro for [com.motionscout.motion.MotionEngine] (D-043): the device rotation (rad, device axes, the phone's axis
     * map [2, 1, 3]) between two camera times, exact for this scene's poses. [timeErrorNs] shifts the times it is read
     * at (a wrong camera/gyro offset); [gyroTimeOffsetNs] is the offset the engine adds, removed here.
     */
    fun gyro(gyroTimeOffsetNs: Long, timeErrorNs: Long = 0): (Long, Long) -> DoubleArray? = { t0, t1 ->
        fun k(t: Long) = (t - gyroTimeOffsetNs + timeErrorNs - 1_000_000_000L) / 33_333_333.0
        val r0 = pose(k(t0)).second; val r1 = pose(k(t1)).second
        val rr = mul(r1, transpose(r0)) // camera t0 → camera t1
        val v = rotationVector(rr)
        doubleArrayOf(v[1], v[0], v[2]) // camera x = device y, camera y = device x (D-033)
    }

    /**
     * An accelerometer for the walk detector (D-043), 100 Hz, m/s² with gravity: while walking, |a| swings ±2 m/s² at
     * 1.9 steps/s with a weaker stride harmonic (phone held in front, as in step-counting studies); standing, only the
     * hand's tremor (0.1 m/s² at 9 Hz) and sensor noise.
     */
    fun accel(): (Long, Long) -> List<com.motionscout.pipeline.GyroSample> = { t0, t1 ->
        val rnd = java.util.Random(t0 xor 0x5eed)
        val out = ArrayList<com.motionscout.pipeline.GyroSample>()
        var t = t0 - t0 % 10_000_000L
        while (t <= t1) {
            val s = t / 1e9
            val swing = if (walkPerFrame > 0) 2.0 * sin(2 * PI * 1.9 * s) + 0.6 * sin(2 * PI * 0.95 * s + 1.0) else 0.0
            val mag = 9.81 + swing + 0.1 * sin(2 * PI * 9.0 * s) + 0.05 * rnd.nextGaussian()
            out += com.motionscout.pipeline.GyroSample(t, (0.2 * mag).toFloat(), (0.97 * mag).toFloat(), (0.14 * mag).toFloat())
            t += 10_000_000L
        }
        out
    }

    companion object {
        fun transpose(a: DoubleArray) = DoubleArray(9) { i -> a[3 * (i % 3) + i / 3] }

        /** Axis × angle of a rotation matrix (the inverse of Rodrigues' formula). */
        fun rotationVector(r: DoubleArray): DoubleArray {
            val c = ((r[0] + r[4] + r[8] - 1) / 2).coerceIn(-1.0, 1.0)
            val a = kotlin.math.acos(c)
            val v = doubleArrayOf(r[7] - r[5], r[2] - r[6], r[3] - r[1])
            val s = if (a < 1e-12) 0.5 else a / (2 * sin(a))
            return DoubleArray(3) { v[it] * s }
        }

        fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> val r = i / 3; val c = i % 3; a[3 * r] * b[c] + a[3 * r + 1] * b[3 + c] + a[3 * r + 2] * b[6 + c] }
    }
}
