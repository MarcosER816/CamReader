package com.motionscout.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Frame-timestamp ↔ gyro alignment on synthetic data (Phase 1 proof). */
class GyroAlignmentTest {
    private val t0 = 5_000_000_000_000L // ~83 min of boottime, like a real device

    /** Samples at ~469 Hz (Phase 0 measured rate), optional ±jitter ns, rate = f(t seconds since t0). */
    private fun samples(seconds: Double, jitterNs: Long = 0, seed: Int = 1, f: (Double) -> Triple<Double, Double, Double>): List<GyroSample> {
        val period = 1_000_000_000L / 469
        val rnd = Random(seed)
        val n = (seconds * 469).toInt()
        return (0..n).map { i ->
            val ts = t0 + i * period + if (jitterNs > 0) rnd.nextLong(-jitterNs, jitterNs + 1) else 0
            val (x, y, z) = f((ts - t0) / 1e9)
            GyroSample(ts, x.toFloat(), y.toFloat(), z.toFloat())
        }
    }

    @Test fun constantRateIntegratesToRateTimesDuration() {
        val g = GyroAlignment(samples(2.0) { Triple(0.5, -1.0, 2.0) })
        // A 33.3 ms frame interval in the middle, not on sample boundaries.
        val a = t0 + 500_123_456L; val b = a + 33_333_333L
        val r = requireNotNull(g.integrate(a, b))
        assertEquals(0.5 * 0.033333333, r[0], 1e-6)
        assertEquals(-1.0 * 0.033333333, r[1], 1e-6)
        assertEquals(2.0 * 0.033333333, r[2], 1e-6)
        val rate = g.rateAt(a)!!
        assertEquals(0.5f, rate[0], 1e-6f); assertEquals(-1f, rate[1], 1e-6f); assertEquals(2f, rate[2], 1e-6f)
    }

    @Test fun sinusoidMatchesAnalyticIntegral() {
        val w = 2 * PI * 1.5 // 1.5 Hz hand shake
        val g = GyroAlignment(samples(3.0, jitterNs = 300_000) { t -> Triple(sin(w * t), cos(w * t), 0.2) })
        // Integrate across 30 consecutive 30 fps frame intervals and compare with the closed form.
        for (k in 0 until 30) {
            val a = t0 + 1_000_000_000L + k * 33_333_333L; val b = a + 33_333_333L
            val ta = (a - t0) / 1e9; val tb = (b - t0) / 1e9
            val r = g.integrate(a, b)!!
            assertEquals((cos(w * ta) - cos(w * tb)) / w, r[0], 2e-5)
            assertEquals((sin(w * tb) - sin(w * ta)) / w, r[1], 2e-5)
            assertEquals(0.2 * (tb - ta), r[2], 1e-6)
        }
    }

    @Test fun interpolatesBetweenSamples() {
        val s = listOf(GyroSample(1_000, 0f, 0f, 0f), GyroSample(2_000, 1f, 2f, -4f))
        val g = GyroAlignment(s)
        val r = g.rateAt(1_250)!!
        assertEquals(0.25f, r[0], 1e-6f); assertEquals(0.5f, r[1], 1e-6f); assertEquals(-1f, r[2], 1e-6f)
        // Linear ramp: integral 0..1 µs of x = 0.5 * 1 * 1e-6
        assertEquals(0.5e-6, g.integrate(1_000, 2_000)!![0], 1e-12)
        assertEquals(1f, g.rateAt(2_000)!![0], 0f)
    }

    @Test fun offsetShiftsCameraTimeOntoGyroClock() {
        // Rate is a step: 0 before t0+1 s, 1 rad/s after. With a +10 ms camera→gyro offset, a frame at
        // camera time t0+0.995 s maps to gyro time t0+1.005 s and must see the step.
        val s = samples(2.0) { t -> Triple(if (t >= 1.0) 1.0 else 0.0, 0.0, 0.0) }
        val camT = t0 + 995_000_000L
        assertEquals(0f, GyroAlignment(s).rateAt(camT)!![0], 0f)
        assertEquals(1f, GyroAlignment(s, cameraToGyroOffsetNs = 10_000_000L).rateAt(camT)!![0], 0f)
    }

    @Test fun nullOutsideCoverageAndOrderEnforced() {
        val s = samples(1.0) { Triple(1.0, 1.0, 1.0) }
        val g = GyroAlignment(s)
        assertNull(g.rateAt(s.first().timestampNs - 1))
        assertNull(g.rateAt(s.last().timestampNs + 1))
        assertNull(g.integrate(s.last().timestampNs - 1_000_000, s.last().timestampNs + 1_000_000))
        assertNull(GyroAlignment(emptyList()).rateAt(t0))
        assertThrows(IllegalArgumentException::class.java) { GyroAlignment(listOf(s[1], s[0])) }
    }

    @Test fun midExposureUsesExposureTime() {
        val f = Frame(1_000_000, 2, 2, PixelFormat.GRAY8, ByteArray(4), 90, FrameMeta(1_000_000, exposureTimeNs = 8_000_000), 0)
        assertEquals(5_000_000L, f.midExposureNs)
        assertEquals(7L, Frame(7, 2, 2, PixelFormat.GRAY8, ByteArray(4), 0, null, 0).midExposureNs)
    }

    @Test fun ringBufferKeepsNewestInOrder() {
        val b = GyroBuffer(capacity = 8)
        for (i in 0 until 20) b.add(GyroSample(i.toLong(), i.toFloat(), 0f, 0f))
        assertEquals(8, b.count())
        assertEquals((12L..19L).toList(), b.range(0, Long.MAX_VALUE).map { it.timestampNs })
        assertEquals(listOf(14L, 15L), b.range(14, 15).map { it.timestampNs })
    }
}
