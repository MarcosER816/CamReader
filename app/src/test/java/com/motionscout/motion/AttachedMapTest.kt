package com.motionscout.motion

import com.motionscout.testing.SyntheticScene
import com.motionscout.testing.TestOpenCv
import com.motionscout.track.Pole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import kotlin.math.hypot

/** D-061: what is fixed to the camera (Mark's pole in the middle of the picture) is found, and does not bend the camera's motion. */
class AttachedMapTest {
    @Before fun opencv() = TestOpenCv.load()

    /** Where a point of the background is said to be after [n] frames of a slow pan, less where it is (px, the worst of five points). */
    private fun drift(pole: Double, skip: Boolean, n: Int = 90): Double {
        val scene = SyntheticScene(seed = 5, rotDegPerFrame = 0.0, shiftPerFrame = -0.9 to 0.0, scalePerFrame = 1.0)
        val engine = MotionEngine(MotionConfig(skipAttached = skip))
        val at = listOf(60.0 to 60.0, 260.0 to 60.0, 160.0 to 120.0, 60.0 to 180.0, 260.0 to 180.0).map { doubleArrayOf(it.first, it.second, it.first, it.second) }
        for (t in 0 until n) {
            val f = scene.frame(t); val r = engine.process(if (pole > 0) Pole.paint(f, pole) else f) ?: continue
            val h = r.ego.h.toDoubleArray(); val m = scene.trueH(t); val k = DoubleArray(9).also { m.get(0, 0, it) }
            for (p in at) { val a = BlobAssociator.apply(h, p[0], p[1]); p[0] = a.first; p[1] = a.second; val b = BlobAssociator.apply(k, p[2], p[3]); p[2] = b.first; p[3] = b.second }
        }
        engine.close()
        return at.maxOf { hypot(it[0] - it[2], it[1] - it[3]) }
    }

    @Test fun poleDoesNotBendTheCameraMotion() {
        val none = drift(0.0, true)
        for (p in listOf(3.0, 6.0, 12.0, 20.0)) {
            val with = drift(p, true); val without = drift(p, false)
            println(String.format(Locale.US, "pole %.0f %%: after 90 frames of 0.9 px the background is off by %.2f px (%.2f before D-061; %.2f without a pole)", p, with, without, none))
            // most of what is left builds up in the first frames, before the pole is known
            assertTrue("pole $p: $with, was $without", with <= 5.0 && with <= without / 3)
        }
    }

    /** A flow field in which the background moves by [bg] px a frame; [still]: columns that do not. */
    private fun flow(bg: Double, still: IntRange): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = 320 / st; val gh = 240 / st
        return FloatArray(2 * gw * gh) { if (it % 2 == 0 && (it / 2 % gw) * st in still) (-bg).toFloat() else 0f }
    }
    private fun pan(px: Double) = doubleArrayOf(1.0, 0.0, px, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    @Test fun findsWhatIsFixedAndWhatItCuts() {
        val m = AttachedMap(0.35); val pole = 150..169
        repeat(3) { m.onFrame(flow(0.5, pole), pan(0.5), 320, 240) }
        assertEquals("too early to say", 0.0, m.share(150.0, 0.0, 20.0, 240.0), 0.0)
        repeat(20) { m.onFrame(flow(0.5, pole), pan(0.5), 320, 240) }
        assertTrue(m.share(153.0, 0.0, 13.0, 239.0) > 0.99); assertEquals(0.0, m.share(20.0, 0.0, 100.0, 239.0), 0.0)
        assertTrue(m.staysAt(160.0, 100.0)); assertTrue(!m.staysAt(60.0, 100.0))
        assertTrue("ends at the pole", m.cuts(120.0, 80.0, 28.0, 60.0)); assertTrue("comes out on the other side", m.cuts(171.0, 80.0, 15.0, 60.0))
        assertTrue("away from it", !m.cuts(90.0, 80.0, 30.0, 60.0))
        // the camera follows somebody: that person stays in the same place, but nothing beside them does
        val follow = AttachedMap(0.35); repeat(40) { follow.onFrame(flow(1.0, 140..179), pan(1.0), 320, 240) }
        assertTrue("a followed person is not cut", !follow.cuts(140.0, 0.0, 40.0, 240.0))
        // the camera stands: nothing new is learned; the pole is taken away: it is forgotten
        repeat(400) { m.onFrame(flow(0.0, pole), pan(0.0), 320, 240) }; assertTrue(!m.staysAt(160.0, 100.0))
        repeat(20) { m.onFrame(flow(0.5, pole), pan(0.5), 320, 240) }; assertTrue(m.staysAt(160.0, 100.0))
        repeat(60) { m.onFrame(flow(0.5, 0..-1), pan(0.5), 320, 240) }; assertTrue(!m.staysAt(160.0, 100.0))
    }
}
