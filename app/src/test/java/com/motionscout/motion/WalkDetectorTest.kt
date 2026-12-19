package com.motionscout.motion

import com.motionscout.pipeline.GyroSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** D-043: steps from the accelerometer (|a|, m/s², gravity included), synthetic signals at 100 Hz. */
class WalkDetectorTest {
    private val g = 9.81

    /** |a| = [mag](t) along a fixed tilted direction, from 0 to [seconds]. */
    private fun signal(seconds: Double, seed: Long = 1, mag: (Double) -> Double): List<GyroSample> {
        val rnd = java.util.Random(seed)
        return (0..(seconds * 100).toInt()).map { i ->
            val t = i / 100.0; val m = mag(t) + 0.05 * rnd.nextGaussian()
            GyroSample((t * 1e9).toLong(), (0.6 * m).toFloat(), (0.8 * m).toFloat(), 0f)
        }
    }

    /** Runs the detector every frame (30 Hz) and returns the state at the end and the first walking time (s). */
    private fun run(s: List<GyroSample>, seconds: Double): Pair<WalkDetector.State, Double?> {
        val d = WalkDetector(); var first: Double? = null; var last: WalkDetector.State? = null
        var t = 0.0
        while (t <= seconds) {
            val ns = (t * 1e9).toLong()
            last = d.update(s, ns)
            if (last.walking && first == null) first = t
            t += 1 / 30.0
        }
        return last!! to first
    }

    @Test fun walkingIsSeenWithinTheWindow() {
        val (st, first) = run(signal(6.0) { t -> g + 2.0 * sin(2 * PI * 1.9 * t) + 0.6 * sin(2 * PI * 0.95 * t + 1) }, 6.0)
        assertTrue("walking ($st)", st.walking)
        assertTrue("seen within 2.5 s ($first)", first != null && first <= 2.5)
        assertTrue("pace of steps or strides ($st)", st.stepHz in 0.8..2.2)
    }

    @Test fun slowWalkIsWalking() {
        val (st, _) = run(signal(6.0) { t -> g + 1.0 * sin(2 * PI * 1.4 * t) }, 6.0)
        assertTrue("slow walk ($st)", st.walking)
    }

    @Test fun standingWithTremorIsNot() {
        val (st, first) = run(signal(6.0) { t -> g + 0.1 * sin(2 * PI * 9.0 * t) + 0.05 * sin(2 * PI * 0.3 * t) }, 6.0)
        assertFalse("standing ($st)", st.walking); assertEquals(null, first)
    }

    @Test fun oneBumpIsNot() {
        // Lifting the phone: a 0.3 s swing of 5 m/s².
        val (_, first) = run(signal(6.0) { t -> g + if (t in 3.0..3.3) 5.0 * sin(PI * (t - 3.0) / 0.3) else 0.0 }, 6.0)
        assertEquals("a bump is not a walk", null, first)
    }

    @Test fun irregularVibrationIsNot() {
        // Riding over a rough road: strong but without a step rhythm (random, every 10 ms), several draws.
        for (seed in 1L..8L) {
            val rnd = java.util.Random(seed); val v = DoubleArray(700) { rnd.nextGaussian() * 1.5 }
            val (_, first) = run(signal(6.0, seed) { t -> g + v[(t * 100).toInt().coerceIn(0, 699)] }, 6.0)
            assertEquals("vibration without rhythm is not a walk (seed $seed)", null, first)
        }
    }

    @Test fun unevenStepsAreStillWalking() {
        // Steps 0.5 s ± 8 % apart, each a 0.2 s swing of 3 m/s² (a real walk is not a sine).
        val rnd = java.util.Random(5); val steps = ArrayList<Double>(); var t = 0.0
        while (t < 7) { steps += t; t += 0.5 * (1 + 0.08 * rnd.nextGaussian()) }
        val (st, _) = run(signal(6.0) { x -> g + steps.sumOf { s0 -> if (x in s0..s0 + 0.2) 3.0 * sin(PI * (x - s0) / 0.2) else 0.0 } - 1.0 }, 6.0)
        assertTrue("uneven steps ($st)", st.walking)
    }

    @Test fun engineBuzzIsNot() {
        // A steady 30 Hz vibration (a motor), 2 m/s²: strong and regular, but far faster than steps.
        val (_, first) = run(signal(6.0) { t -> g + 2.0 * sin(2 * PI * 30.0 * t) }, 6.0)
        assertEquals("a buzz is not a walk", null, first)
    }

    @Test fun stoppingEndsTheWalk() {
        val s = signal(9.0) { t -> g + if (t < 4.0) 2.0 * sin(2 * PI * 1.9 * t) else 0.1 * sin(2 * PI * 9.0 * t) }
        val d = WalkDetector()
        var walkingAt4 = false; var stoppedAt: Double? = null
        var t = 0.0
        while (t <= 9.0) { val st = d.update(s, (t * 1e9).toLong()); if (t in 3.9..4.0) walkingAt4 = st.walking; if (t > 4 && !st.walking && stoppedAt == null) stoppedAt = t; t += 1 / 30.0 }
        assertTrue(walkingAt4)
        assertTrue("stops within the window after the last step ($stoppedAt)", stoppedAt != null && stoppedAt <= 6.1)
    }

    @Test fun tooFewSamplesIsNotWalking() {
        val s = signal(6.0) { t -> g + 2.0 * sin(2 * PI * 1.9 * t) }.filterIndexed { i, _ -> i % 10 == 0 } // 10 Hz
        assertFalse(run(s, 6.0).first.walking)
    }
}
