package com.motionscout.track

import com.motionscout.motion.Intrinsics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.acos
import kotlin.math.sqrt

/** Phase 4 3D motion vector (D-046): angular velocity, τ, the flag and the metric velocity. */
class KinematicsTest {
    private val k = Intrinsics(100.0, 100.0, 160.0, 120.0)

    @Test fun angularVelocityIsPixelVelocityOverFocalLength() {
        val m = Kinematics.of(160.0, 120.0, 10.0, -5.0, 0.0, 0.01, k, Radial.LATERAL)
        assertEquals(0.1, m.angularX!!, 1e-12); assertEquals(-0.05, m.angularY!!, 1e-12)
        assertEquals(Math.toDegrees(sqrt(0.1 * 0.1 + 0.05 * 0.05)), m.angularSpeedDegS!!, 1e-9) // at the centre: the same
    }

    /** Off-centre the true rate of the line of sight is smaller than v/f; checked against two rays 1 ms apart. */
    @Test fun angularSpeedOffCentre() {
        val cx = 300.0; val cy = 40.0; val vx = 30.0; val vy = 12.0
        val m = Kinematics.of(cx, cy, vx, vy, 0.0, 0.01, k, Radial.LATERAL)
        fun ray(u: Double, v: Double): DoubleArray { val x = (u - k.cx) / k.fx; val y = (v - k.cy) / k.fy; val n = sqrt(x * x + y * y + 1); return doubleArrayOf(x / n, y / n, 1 / n) }
        val a = ray(cx, cy); val b = ray(cx + vx * 1e-3, cy + vy * 1e-3)
        val deg = Math.toDegrees(acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceAtMost(1.0))) / 1e-3
        assertEquals(deg, m.angularSpeedDegS!!, 1e-3)
    }

    @Test fun timeToContactAndFlag() {
        val a = Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.25, 0.02, null, Radial.LATERAL)
        assertEquals(4.0, a.ttcS!!, 1e-12); assertEquals(Radial.APPROACHING, a.radial); assertEquals(-0.25, a.radialRate, 1e-12)
        assertEquals(Radial.RECEDING, Kinematics.of(0.0, 0.0, 0.0, 0.0, -0.2, 0.02, null, Radial.LATERAL).radial)
        assertEquals(Radial.LATERAL, Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.05, 0.02, null, Radial.LATERAL).radial)
        // hysteresis: an approaching track stays approaching while its rate is above half the threshold
        assertEquals(Radial.APPROACHING, Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.05, 0.02, null, Radial.APPROACHING).radial)
        assertEquals(Radial.LATERAL, Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.03, 0.02, null, Radial.APPROACHING).radial)
        // an uncertain rate is not enough: 0.15 ± 0.1 needs 0.2
        assertEquals(Radial.LATERAL, Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.15, 0.1, null, Radial.LATERAL).radial)
        assertNull(Kinematics.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.02, null, Radial.LATERAL).ttcS)
    }

    /** P = (1, 0.5, 10) m moving (0.5, 0, −1.4) m/s: its image motion and scale rate give back Ṗ once Z = 10 m is known. */
    @Test fun metricVelocityFromTheImage() {
        val p = doubleArrayOf(1.0, 0.5, 10.0); val pd = doubleArrayOf(0.5, 0.0, -1.4)
        val x = p[0] / p[2]; val y = p[1] / p[2]
        val xd = (pd[0] * p[2] - p[0] * pd[2]) / (p[2] * p[2]); val yd = (pd[1] * p[2] - p[1] * pd[2]) / (p[2] * p[2])
        val u = k.cx + k.fx * x; val v = k.cy + k.fy * y
        val rate = -pd[2] / p[2] // s ∝ 1/Z
        val m = Kinematics.of(u, v, xd * k.fx, yd * k.fy, rate, 0.01, k, Radial.LATERAL)
        val metric = m.metric(10.0)!!
        for (i in 0 until 3) assertEquals(pd[i], metric[i], 1e-9)
        assertEquals(10.0 / 1.4, m.ttcS!!, 1e-9)
    }
}
