package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/** Phase 4 filters (D-046): the turn model's exact step and Jacobian, the IMM's model choice, camera warp, sizes. */
class MotionFiltersTest {
    private val p = FilterParams()

    /** State [x, y, vx, vy, ω] after [t] s of v̇x = −ω·vy, v̇y = ω·vx (RK4, small steps). */
    private fun integrate(x0: DoubleArray, t: Double): DoubleArray {
        val n = 20000; val h = t / n
        var s = x0.copyOf()
        fun d(s: DoubleArray) = doubleArrayOf(s[2], s[3], -s[4] * s[3], s[4] * s[2], 0.0)
        repeat(n) {
            val k1 = d(s); val k2 = d(DoubleArray(5) { s[it] + h / 2 * k1[it] })
            val k3 = d(DoubleArray(5) { s[it] + h / 2 * k2[it] }); val k4 = d(DoubleArray(5) { s[it] + h * k3[it] })
            s = DoubleArray(5) { s[it] + h / 6 * (k1[it] + 2 * k2[it] + 2 * k3[it] + k4[it]) }
        }
        return s
    }

    /** The CT step of the filter, read through a one-model filter's predicted mean. */
    private fun ctStep(x0: DoubleArray, t: Double): DoubleArray {
        val f = CentreFilter.start(x0[0], x0[1], 10.0, p, imm = true)
        // put the state into both models and give the turn model all the probability
        val fld = CentreFilter::class.java.getDeclaredField("xs").apply { isAccessible = true }
        val mu = CentreFilter::class.java.getDeclaredField("mu").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val xs = fld.get(f) as Array<DoubleArray>
        xs[1] = x0.copyOf(); xs[0] = x0.copyOf()
        val m = mu.get(f) as DoubleArray; m[0] = 0.0; m[1] = 1.0
        f.predict(t, 10.0)
        @Suppress("UNCHECKED_CAST") return (fld.get(f) as Array<DoubleArray>)[1]
    }

    @Test fun turnStepIsTheExactSolution() {
        for (w in listOf(0.0, 1e-7, 0.3, -1.2, 2.5)) {
            val x0 = doubleArrayOf(10.0, -4.0, 30.0, -12.0, w)
            val exact = integrate(x0, 0.5)
            val step = ctStep(x0, 0.5)
            for (i in 0 until 5) assertEquals("ω=$w component $i", exact[i], step[i], 1e-6)
        }
    }

    @Test fun turnJacobianMatchesFiniteDifferences() {
        val m = CentreFilter::class.java.getDeclaredMethod("transition", Int::class.javaPrimitiveType, DoubleArray::class.java, Double::class.javaPrimitiveType).apply { isAccessible = true }
        val f = CentreFilter.start(0.0, 0.0, 10.0, p, imm = true)
        for (w in listOf(0.0, 0.7, -2.0)) {
            val x = doubleArrayOf(5.0, 3.0, 20.0, -7.0, w)
            @Suppress("UNCHECKED_CAST") val (jac, _) = m.invoke(f, 1, x, 0.2) as Pair<DoubleArray, DoubleArray>
            for (c in 0 until 5) {
                val e = 1e-6
                @Suppress("UNCHECKED_CAST") val a = (m.invoke(f, 1, x.copyOf().also { it[c] += e }, 0.2) as Pair<DoubleArray, DoubleArray>).second
                @Suppress("UNCHECKED_CAST") val b = (m.invoke(f, 1, x.copyOf().also { it[c] -= e }, 0.2) as Pair<DoubleArray, DoubleArray>).second
                for (r in 0 until 5) assertEquals("ω=$w d$r/d$c", (a[r] - b[r]) / (2 * e), jac[r * 5 + c], 1e-5)
            }
        }
    }

    /**
     * A steady turn moves the IMM's weight to the turn model, whose turn rate is the true one; on a straight line the
     * combined turn rate stays near 0 (CT with ω = 0 is CV, so there the two models share the weight).
     */
    @Test fun immPicksTheModel() {
        val rnd = java.util.Random(3)
        fun run(w: Double): CentreFilter {
            val f = CentreFilter.start(100.0, 100.0, 30.0, p, imm = true)
            var x = 100.0; var y = 100.0; var vx = 40.0; var vy = 0.0
            val dt = 1 / 30.0
            repeat(90) {
                val c = kotlin.math.cos(w * dt); val s = kotlin.math.sin(w * dt)
                val nvx = c * vx - s * vy; val nvy = s * vx + c * vy
                x += (vx + nvx) / 2 * dt; y += (vy + nvy) / 2 * dt; vx = nvx; vy = nvy
                f.predict(dt, 30.0); f.update(x + rnd.nextGaussian() * 0.5, y + rnd.nextGaussian() * 0.5, 30.0)
            }
            return f
        }
        val straight = run(0.0); val turning = run(1.5)
        println("turn prob straight ${straight.turnProb}, turning ${turning.turnProb}, ω estimate ${turning.mean()[4]}")
        assertEquals(0.0, straight.mean()[4], 0.1)
        assertTrue(turning.turnProb > straight.turnProb + 0.1)
        assertEquals("turn model's rate", 1.5, turning.mean()[4] / turning.turnProb, 0.2)
    }

    /** A still point seen by a turning camera: the warp moves it exactly, and its own velocity stays zero. */
    @Test fun warpFollowsTheCamera() {
        val f = CentreFilter.start(250.0, 60.0, 20.0, p, imm = true)
        val h = TrackScenarios.rotationHomography(Math.toRadians(2.0), Math.toRadians(-1.0), Math.toRadians(0.5))
        f.warp(h)
        val (u, v) = com.motionscout.motion.BlobAssociator.apply(h, 250.0, 60.0)
        val m = f.mean()
        assertEquals(u, m[0], 1e-9); assertEquals(v, m[1], 1e-9)
        assertEquals(0.0, hypot(m[2], m[3]), 1e-12)
    }

    /** The size filter's rate converges to d ln s/dt, and one merged (doubled) box moves it only a little. */
    @Test fun sizeRateAndRobustUpdate() {
        val rate = 0.2
        val s = SizeFilter.start(20.0, 40.0, p)
        val dt = 1 / 30.0
        val rnd = java.util.Random(5)
        for (i in 1..90) {
            val k = exp(rate * i * dt)
            s.predict(dt); s.update(20 * k * (1 + 0.03 * rnd.nextGaussian()), 40 * k * (1 + 0.03 * rnd.nextGaussian()))
        }
        assertEquals(rate, s.rate, 0.05)
        val before = s.rate
        val k = exp(rate * 91 * dt)
        s.predict(dt); s.update(2 * 20 * k, 2 * 40 * k)
        println("rate before ${before}, after one doubled box ${s.rate}")
        assertTrue("one outlier box changed the rate by ${abs(s.rate - before)}", abs(s.rate - before) < 0.1)
    }
}
