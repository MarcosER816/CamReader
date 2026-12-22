package com.motionscout.track

import com.motionscout.motion.MotionResult
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-062: a camera that goes somewhere is recognised by the background alone. */
class TravelSenseTest {
    private val gw = 320 / MotionResult.FLOW_STEP; private val gh = 240 / MotionResult.FLOW_STEP

    /** Residual flow: [px] in the lower [share] of the picture (the ground, nearer than what the camera's motion was fitted to), a little noise elsewhere. */
    private fun flow(share: Double, px: Double) = FloatArray(2 * gw * gh) { k -> if (k % 2 == 0) (if (k / 2 / gw >= gh * (1 - share)) px.toFloat() else 0.08f) else 0f }

    private fun after(frames: Int, share: Double, px: Double, objects: List<DoubleArray> = emptyList(), pairS: Double = 1 / 30.0): Boolean {
        val s = TravelSense(FollowConfig().travelShare); var r = false; repeat(frames) { r = s.onFrame(flow(share, px), 320, 240, objects, null, pairS) }; return r
    }

    @Test fun aLargeShareOfTheBackgroundSlides() {
        assertTrue("walking", after(9, 0.6, 0.6)); assertTrue("not from a single frame", !after(3, 0.6, 0.6))
        assertTrue("a strip that does not fit, as when turning", !after(30, 0.25, 0.6)); assertTrue("noise", !after(30, 0.6, 0.2))
    }

    /** What the followed objects cover is not background: a crowd that walks past a still camera does not make it travel. */
    @Test fun peopleAreNotBackground() {
        assertTrue("the crowd fills the lower half", !after(30, 0.5, 1.0, listOf(doubleArrayOf(0.0, 118.0, 320.0, 122.0))))
        assertTrue("nothing left to tell by", !after(30, 1.0, 1.0, listOf(doubleArrayOf(0.0, 20.0, 320.0, 220.0))))
    }

    /** With dropped frames the same noise adds up over a longer step. */
    @Test fun longerStepsCountTheirTime() {
        assertTrue(!after(30, 0.6, 0.5, pairS = 3 / 30.0)); assertTrue(after(30, 0.6, 1.8, pairS = 3 / 30.0))
    }
}
