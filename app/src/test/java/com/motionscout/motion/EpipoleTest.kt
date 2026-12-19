package com.motionscout.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** D-040: the epipole from feature residuals, on exact synthetic geometry (work resolution 320×240, ultrawide). */
class EpipoleTest {
    private val w = 320; private val h = 240; private val f = 141.7
    /** Geometry tests: no minimum parallax (the gate is tested on its own below). */
    private val cfg = MotionConfig(epipoleMinMedianParallaxPx = 0.0)

    /** Random static points (depth 2–30 m) seen before and after a camera move (rotation [yawDeg], translation [t]). */
    private fun features(t: DoubleArray, yawDeg: Double, noise: Double, seed: Long = 5, n: Int = 300, zMax: Double = 30.0): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val rnd = Random(seed)
        val a = Math.toRadians(yawDeg); val r = doubleArrayOf(cos(a), 0.0, sin(a), 0.0, 1.0, 0.0, -sin(a), 0.0, cos(a))
        val src = ArrayList<Double>(); val dst = ArrayList<Double>()
        while (src.size < 2 * n) {
            val u = rnd.nextDouble() * w; val v = rnd.nextDouble() * h; val z = 2.0 + (zMax - 2.0) * rnd.nextDouble()
            val x = doubleArrayOf((u - w / 2.0) / f * z, (v - h / 2.0) / f * z, z)
            val c = DoubleArray(3) { i -> r[3 * i] * (x[0] - t[0]) + r[3 * i + 1] * (x[1] - t[1]) + r[3 * i + 2] * (x[2] - t[2]) }
            if (c[2] < 0.5) continue
            val u2 = f * c[0] / c[2] + w / 2.0; val v2 = f * c[1] / c[2] + h / 2.0
            if (u2 !in 0.0..w.toDouble() || v2 !in 0.0..h.toDouble()) continue
            src += u; src += v; dst += u2 + noise * rnd.nextGaussian(); dst += v2 + noise * rnd.nextGaussian()
        }
        // The rotation-only homography K R K⁻¹ (the plane at infinity): what is left is pure translation parallax.
        val k = doubleArrayOf(f, 0.0, w / 2.0, 0.0, f, h / 2.0, 0.0, 0.0, 1.0)
        val kinv = doubleArrayOf(1 / f, 0.0, -w / 2.0 / f, 0.0, 1 / f, -h / 2.0 / f, 0.0, 0.0, 1.0)
        return Triple(WalkMath.mul(k, WalkMath.mul(r, kinv)), src.toDoubleArray(), dst.toDoubleArray())
    }

    /** True epipole in the second image: K R (C1 − C2) with C1 = 0, C2 = t. */
    private fun truth(t: DoubleArray, yawDeg: Double): DoubleArray {
        val a = Math.toRadians(yawDeg); val d = doubleArrayOf(-t[0], -t[1], -t[2])
        val rd = doubleArrayOf(cos(a) * d[0] + sin(a) * d[2], d[1], -sin(a) * d[0] + cos(a) * d[2])
        return doubleArrayOf(f * rd[0] + w / 2.0 * rd[2], f * rd[1] + h / 2.0 * rd[2], rd[2])
    }

    @Test fun walkingForwardFindsTheFocusOfExpansion() {
        val t = doubleArrayOf(0.05, -0.02, 0.4); val yaw = 1.5
        val (hm, s, d) = features(t, yaw, noise = 0.1)
        val e = Epipole.estimate(hm, s, d, w, h, cfg)
        assertNotNull("walking forward must give an epipole", e)
        val p = e!!.point!!; val tr = truth(t, yaw)
        val err = hypot(p.first - tr[0] / tr[2], p.second - tr[1] / tr[2])
        println("forward walk: epipole %.1f, %.1f; true %.1f, %.1f; error %.2f px; inliers ${e.inliers} of ${e.parallaxFeatures}".format(p.first, p.second, tr[0] / tr[2], tr[1] / tr[2], err))
        assertTrue("epipole error $err px", err < 3.0)
        // A static point's parallax runs along its line; motion across it does not.
        assertTrue(e.across(40.0, 200.0, (40.0 - p.first) * 0.05, (200.0 - p.second) * 0.05) < 1e-6)
        assertTrue(e.across(40.0, 200.0, 0.0, 1.0) > 0.5)
    }

    @Test fun sidewaysMotionPutsTheEpipoleAtInfinity() {
        val (hm, s, d) = features(doubleArrayOf(0.3, 0.0, 0.0), 0.0, noise = 0.1)
        val e = Epipole.estimate(hm, s, d, w, h, cfg)
        assertNotNull(e)
        val dir = e!!.direction(160.0, 120.0)!!
        println("sideways: e = %.3f, %.3f, %.4f".format(e.e[0], e.e[1], e.e[2]))
        assertTrue("far from the image: |w| ${e.e[2]}", e.point == null || abs(e.point!!.first) > 20 * w)
        assertEquals("lines are horizontal", 1.0, abs(dir.first), 0.01)
    }

    @Test fun rotationOnlyGivesNoEpipole() {
        val (hm, s, d) = features(doubleArrayOf(0.0, 0.0, 0.0), 2.0, noise = 0.2)
        assertNull(Epipole.estimate(hm, s, d, w, h, cfg))
    }

    @Test fun oneMovingObjectIsNotAnEpipole() {
        // Static camera; 40 features of one object in one corner move 3 px to the right, the rest stay.
        val rnd = Random(9)
        val s = ArrayList<Double>(); val d = ArrayList<Double>()
        repeat(260) { val x = rnd.nextDouble() * w; val y = rnd.nextDouble() * h; s += x; s += y; d += x + 0.1 * rnd.nextGaussian(); d += y + 0.1 * rnd.nextGaussian() }
        repeat(40) { val x = 30 + rnd.nextDouble() * 50; val y = 30 + rnd.nextDouble() * 50; s += x; s += y; d += x + 3 + 0.1 * rnd.nextGaussian(); d += y + 0.1 * rnd.nextGaussian() }
        val id = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        assertNull("a single object is all in one place", Epipole.estimate(id, s.toDoubleArray(), d.toDoubleArray(), w, h, cfg))
    }

    @Test fun epipoleIsNotSupportedWithoutTheBlobThatMadeIt() {
        val (hm, s, d) = features(doubleArrayOf(0.0, 0.0, 0.4), 0.0, noise = 0.1)
        val e = Epipole.estimate(hm, s, d, w, h, cfg)!!
        assertTrue(e.supportsWithout(10.0, 10.0, 40.0, 40.0))
        assertTrue("without the whole frame there is no evidence", !e.supportsWithout(0.0, 0.0, w.toDouble(), h.toDouble()))
    }

    @Test fun handheldSwayIsNotWalking() {
        // 2 cm of sway sideways: the parallax is far below what walking leaves.
        val (hm, s, d) = features(doubleArrayOf(0.02, 0.01, 0.0), 0.5, noise = 0.1)
        val geometric = Epipole.estimate(hm, s, d, w, h, MotionConfig(epipoleMinMedianParallaxPx = 0.0))
        println("2 cm sway: median inlier parallax ${geometric?.medianParallaxPx}")
        assertNull(Epipole.estimate(hm, s, d, w, h, MotionConfig()))
        // Walking 0.37 m (8 frames at 1.4 m/s) among things 2–12 m away passes the default gate ...
        val (hw, sw, dw) = features(doubleArrayOf(0.0, 0.0, 0.37), 0.5, noise = 0.1, zMax = 12.0)
        assertNotNull(Epipole.estimate(hw, sw, dw, w, h, MotionConfig()))
        // ... past things 2–30 m away it doesn't (median parallax < 3 px; their parallax noise is small too).
        val (hf, sf, df) = features(doubleArrayOf(0.0, 0.0, 0.37), 0.5, noise = 0.1)
        println("walking past 2–30 m: median inlier parallax ${Epipole.estimate(hf, sf, df, w, h, cfg)?.medianParallaxPx}")
    }

    @Test fun smallestEigenvector() {
        // diag(3, 1, 2) rotated: the smallest eigenvalue's vector is the rotated y axis.
        val a = Math.toRadians(30.0); val r = doubleArrayOf(cos(a), -sin(a), 0.0, sin(a), cos(a), 0.0, 0.0, 0.0, 1.0)
        val rt = DoubleArray(9) { r[3 * (it % 3) + it / 3] }
        val m = WalkMath.mul(r, WalkMath.mul(doubleArrayOf(3.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 2.0), rt))
        val v = Epipole.smallestEigenvector(m)
        assertEquals(1.0, abs(v[0] * -sin(a) + v[1] * cos(a)), 1e-9)
    }
}
