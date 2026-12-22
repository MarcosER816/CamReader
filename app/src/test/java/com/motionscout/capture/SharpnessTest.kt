package com.motionscout.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-060: picking the sharpest still of a burst. */
class SharpnessTest {
    private val w = 160; private val h = 200

    /** A textured object: random patches, reproducible. */
    private fun scene(): DoubleArray {
        val r = java.util.Random(7); val v = DoubleArray(w * h) { 120.0 }
        repeat(300) { val x = r.nextInt(w - 12); val y = r.nextInt(h - 12); val a = r.nextInt(160) + 40.0; val s = 3 + r.nextInt(9); for (j in 0 until s) for (i in 0 until s) v[(y + j) * w + x + i] = a }
        return v
    }

    /** Smeared over [n] px sideways (the object moved, or the phone did). */
    private fun smeared(v: DoubleArray, n: Int) = DoubleArray(w * h) { k -> val x = k % w; val y = k / w; (0 until n).sumOf { v[y * w + (x + it).coerceAtMost(w - 1)] } / n }

    /** Pixel noise of σ [s] (a higher ISO), [gain] × the brightness. */
    private fun shot(v: DoubleArray, s: Double, seed: Long, gain: Double = 1.0): IntArray { val r = java.util.Random(seed); return IntArray(w * h) { (v[it] * gain + s * r.nextGaussian()).toInt().coerceIn(0, 255) } }

    @Test fun lessSmearIsSharper() {
        val v = scene()
        val s = listOf(1, 2, 4, 8).map { Sharpness.of(shot(smeared(v, it), 3.0, it.toLong()), w, h) }
        println("sharpness at 1, 2, 4, 8 px of smear: ${s.map { "%.4f".format(java.util.Locale.US, it) }}")
        assertTrue("$s", s.zipWithNext().all { (a, b) -> a > 1.2 * b })
    }

    @Test fun brightnessAloneDoesNotDecide() {
        val v = scene()
        val a = Sharpness.of(shot(v, 3.0, 1), w, h); val b = Sharpness.of(shot(v, 3.0, 2, gain = 0.7), w, h)
        println("same sharpness, 0.7 × as bright: $a, $b")
        assertEquals(1.0, b / a, 0.1)
    }

    @Test fun theFirstIsKeptUnlessALaterOneIsClearlyBetter() {
        assertEquals(0, Sharpness.best(listOf(1.0, 1.05, 1.09)))
        assertEquals(2, Sharpness.best(listOf(1.0, 0.8, 1.3)))
        assertEquals(1, Sharpness.best(listOf(1.0, 1.3, 1.35)))
        assertEquals(0, Sharpness.best(listOf(0.0)))
    }
}
