package com.motionscout.distance

import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.GyroSample
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import com.motionscout.profile.DeviceCameraProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Review pass (D-048): the person's height from gravity, not from the display rotation (the app is locked to portrait,
 * the phone may be held sideways or tilted). Synthetic projections through the phone's camera model.
 */
class UprightTest {
    private val profile = DeviceCameraProfile.from(ProbeJson.decodeFromString(ProbeReport.serializer(),
        javaClass.classLoader!!.getResource("phase0_probe_poco_f7_ultra.json")!!.readText()))
    private val f = CameraModel(profile).focalPx("2", 1.0, 1280, 960)!!
    private val person = SizePrior("PERSON", Dimension.HEIGHT, 1.683, 0.100, "test")
    private val axes = MotionEngine.DEFAULT_GYRO_AXES

    private fun accel(x: Double, y: Double, z: Double, n: Int = 30) = List(n) { GyroSample(it * 10_000_000L, x.toFloat(), y.toFloat(), z.toFloat()) }

    @Test fun verticalFromGravity() {
        val g = Upright.G
        // Portrait, upright (the accelerometer reads +g along the device's y): the height runs along the sensor's x
        val portrait = Upright.cameraVertical(accel(0.0, g, 0.0), axes)!!
        assertEquals(1.0, abs(portrait[0]), 1e-9); assertEquals(Upright.Axis.X, Upright.axis(portrait, 30.0, 60.0))
        // Held sideways (landscape): along the sensor's y
        val landscape = Upright.cameraVertical(accel(g, 0.0, 0.0), axes)!!
        assertEquals(Upright.Axis.Y, Upright.axis(landscape, 30.0, 60.0))
        // Rolled 45°: the box mixes height and width: no axis
        assertNull(Upright.axis(Upright.cameraVertical(accel(g * 0.7071, g * 0.7071, 0.0), axes)!!, 30.0, 60.0))
        // Rolled 25°: still x
        assertEquals(Upright.Axis.X, Upright.axis(Upright.cameraVertical(accel(g * sin(Math.toRadians(25.0)), g * cos(Math.toRadians(25.0)), 0.0), axes)!!, 30.0, 60.0))
        // Pointing 70° down: no axis
        assertNull(Upright.axis(Upright.cameraVertical(accel(0.0, g * cos(Math.toRadians(70.0)), g * sin(Math.toRadians(70.0))), axes)!!, 30.0, 60.0))
        // Accelerated (1.5 g), or too few samples: no vertical
        assertNull(Upright.cameraVertical(accel(0.0, 1.5 * g, 0.0), axes))
        assertNull(Upright.cameraVertical(accel(0.0, g, 0.0, n = 3), axes))
    }

    /** Box of a vertical segment of height [h] (m) along [d] (camera axes, unit) centred at depth [z] and normalised (px, py). */
    private fun box(d: DoubleArray, z: Double, px: Double, py: Double, h: Double = 1.683): DoubleArray {
        val p = doubleArrayOf(z * px, z * py, z)
        val ends = listOf(-0.5, 0.5).map { s -> DoubleArray(3) { p[it] + s * h * d[it] } }
        val us = ends.map { f.cx + f.fx * it[0] / it[2] }; val vs = ends.map { f.cy + f.fy * it[1] / it[2] }
        // a person is about 0.3 of their height wide: the box is the segment's extent plus that along the other axis
        val wx = us.max() - us.min(); val wy = vs.max() - vs.min()
        return doubleArrayOf(us.min(), vs.min(), wx, wy)
    }

    @Test fun tiltedPhoneAndSidewaysPhone() {
        val out = StringBuilder()
        for (alpha in listOf(0.0, 15.0, 30.0)) for (pa in listOf(-0.3, 0.0, 0.3)) for (z in listOf(5.0, 10.0, 20.0)) {
            // portrait, camera tilted down by alpha: "up" in device axes = (0, cos α, sin α) (the back camera looks along −z)
            val g = Upright.G
            val v = Upright.cameraVertical(accel(0.0, g * cos(Math.toRadians(alpha)), g * sin(Math.toRadians(alpha))), axes)!!
            // the person at depth z, centred at normalised position pa along the height's axis (x), 0.05 across
            val b = box(v, z, pa, 0.05)
            val m = SizeDistance.estimate(b[0], b[1] - 30, b[2], b[3] + 60, 1280, 960, 90, f, person, true, vertical = v)!!
            val old = SizeDistance.estimate(b[0], b[1] - 30, b[2], b[3] + 60, 1280, 960, 90, f, person, true)!!
            out.append(String.format(Locale.US, "tilt %4.1f° at p %+.1f, %4.1f m: with gravity %6.3f m (%+.2f %%), without %6.3f m (%+.2f %%)\n",
                alpha, pa, z, m.depthM, 100 * (m.depthM / z - 1), old.depthM, 100 * (old.depthM / z - 1)))
            assertEquals("tilt $alpha p $pa z $z", z, m.depthM, z * 0.01)
            if (alpha == 0.0) assertEquals(old.depthM, m.depthM, 1e-9) // level phone: as before
        }
        // Sideways (landscape): the height runs along y; the display rotation still says 90°
        val side = Upright.cameraVertical(accel(Upright.G, 0.0, 0.0), axes)!!
        val b = box(side, 10.0, 0.0, 0.1)
        val w = 0.3 * b[3] // the person's width, along x
        val m = SizeDistance.estimate(640.0 - w / 2, b[1], w, b[3], 1280, 960, 90, f, person, true, vertical = side)!!
        val old = SizeDistance.estimate(640.0 - w / 2, b[1], w, b[3], 1280, 960, 90, f, person, true)!!
        out.append(String.format(Locale.US, "sideways at 10 m: with gravity %.3f m, by the display rotation %.3f m (measures the width)\n", m.depthM, old.depthM))
        println(out)
        assertEquals(10.0, m.depthM, 0.01)
        assertTrue(old.depthM > 30) // the old rule took the width for the height
        // ambiguous roll or a steep view: no estimate rather than a wrong one
        val rolled = Upright.cameraVertical(accel(Upright.G * 0.7071, Upright.G * 0.7071, 0.0), axes)!!
        assertNull(SizeDistance.estimate(600.0, 400.0, 80.0, 80.0, 1280, 960, 90, f, person, true, vertical = rolled))
    }
}
