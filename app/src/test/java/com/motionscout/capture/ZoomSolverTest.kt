package com.motionscout.capture

import com.motionscout.track.ObjectTracker
import com.motionscout.track.Observation
import com.motionscout.track.PredictedBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Phase 6 zoom solver (D-049): MASTER_PROMPT Phase 6 proof, first bullet. Frame 320 × 240, survey 0.6×, optical max 2.4×. */
class ZoomSolverTest {
    private val w = 320; private val h = 240
    private val survey = 0.6; private val max = 2.4

    private fun box(cx: Double, cy: Double, bw: Double, bh: Double, sx: Double = 0.0, sy: Double = 0.0, sw: Double = 0.0, sh: Double = 0.0) =
        PredictedBox(cx, cy, bw, bh, listOf(sx * sx, 0.0, 0.0, 0.0, 0.0, sy * sy, 0.0, 0.0, 0.0, 0.0, sw * sw, 0.0, 0.0, 0.0, 0.0, sh * sh))

    @Test fun centredSlowObjectGetsTheOpticalMax() {
        val p = ZoomSolver.solve(listOf(box(161.0, 119.0, 10.0, 24.0, 1.0, 1.0)), w, h, survey, survey, max)
        println("centred: $p")
        assertEquals(max, p.zoom, 1e-9)
        assertEquals("optical max", p.limit)
        assertNull(p.aimX)
    }

    /** Hand-computed: ex = 10·1.4 = 14, ey = 20·1.4 = 28; r = min(160 / (40 + 14), 120 / 28) = 2.963 → 1.778× → 1.75 (0.05 steps). */
    @Test fun handComputedBound() {
        val p = ZoomSolver.solve(listOf(box(200.0, 120.0, 20.0, 40.0)), w, h, survey, survey, max)
        assertEquals(0.6 * 160 / 54, p.maxByPosition, 1e-9)
        assertEquals(0.6 * 120 / 28, p.maxBySize, 1e-9)
        assertEquals(1.75, p.zoom, 1e-9)
        assertEquals("position", p.limit)
        // σx = 5 px on the centre: ex = 14 + 2·5 = 24 → r = 160 / 64 = 2.5 → 1.5×
        val q = ZoomSolver.solve(listOf(box(200.0, 120.0, 20.0, 40.0, sx = 5.0)), w, h, survey, survey, max)
        assertEquals(1.5, q.zoom, 1e-9)
        // σw = 4 px on the width: the half-width's σ is 2 → ex = 14 + 2·2 = 18 → r = 160 / 58 → 1.655 → 1.65×
        val s = ZoomSolver.solve(listOf(box(200.0, 120.0, 20.0, 40.0, sw = 4.0)), w, h, survey, survey, max)
        assertEquals(1.65, s.zoom, 1e-9)
    }

    @Test fun objectNearTheEdgeGetsLowZoomOrTheAimArrow() {
        val near = ZoomSolver.solve(listOf(box(270.0, 120.0, 10.0, 24.0)), w, h, survey, survey, max)
        println("near edge: $near")
        assertTrue("low zoom ${near.zoom}", near.zoom in 0.8..0.9)
        val edge = ZoomSolver.solve(listOf(box(305.0, 60.0, 10.0, 24.0)), w, h, survey, survey, max)
        println("at edge: $edge")
        assertEquals("no zoom: capture at survey", survey, edge.zoom, 1e-9)
        assertEquals("position", edge.limit)
        val ax = edge.aimX!!; val ay = edge.aimY!!
        assertTrue("arrow right and up: ($ax, $ay)", ax > 0.9 && ay < -0.3)
        // A big object at the centre is held back by its size, not its position: no arrow.
        val big = ZoomSolver.solve(listOf(box(160.0, 120.0, 200.0, 180.0)), w, h, survey, survey, max)
        assertEquals(survey, big.zoom, 1e-9); assertEquals("size", big.limit); assertNull(big.aimX)
    }

    @Test fun neverAboveOpticalMaxNorBelowSurvey() {
        val rnd = Random(6)
        repeat(2000) {
            val b = box(rnd.nextDouble() * 360 - 20, rnd.nextDouble() * 280 - 20, 1 + rnd.nextDouble() * 150, 1 + rnd.nextDouble() * 150,
                rnd.nextDouble() * 20, rnd.nextDouble() * 20, rnd.nextDouble() * 10, rnd.nextDouble() * 10)
            val p = ZoomSolver.solve(listOf(b), w, h, survey, survey, max)
            assertTrue("$p", p.zoom in survey..max)
        }
    }

    /**
     * The same object at the same place, heading out of the frame vs heading in: with the Phase 4 predictor at the lens
     * switch (340 ms, D-005) and the still (+150 ms), the one leaving gets the lower zoom.
     */
    @Test fun fastObjectHeadingOutGetsLessZoomThanHeadingIn() {
        fun plan(vx: Double): ZoomPlan {
            val t = ObjectTracker()
            val dtNs = 33_333_333L
            var tf = t.update(emptyList(), null, 0, w, h)
            for (i in 0 until 30) {
                val cx = 215.0 + vx * (i - 29) / 30.0 // at x = 215 on the last frame
                tf = t.update(listOf(Observation(cx - 6, 110.0, 12.0, 28.0)), null, i * dtNs, w, h)
            }
            val id = tf.shown.single().id
            val boxes = listOf(340.0, 490.0).map { tf.predict(id, it)!! }
            return ZoomSolver.solve(boxes, w, h, survey, survey, max)
        }
        val out = plan(90.0); val into = plan(-90.0)
        println("heading out: $out\nheading in: $into")
        assertTrue("out ${out.zoom} < in ${into.zoom}", out.zoom < into.zoom)
    }
}
