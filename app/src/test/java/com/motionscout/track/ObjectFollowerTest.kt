package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-059: following whole objects by the detector's boxes, on the synthetic scenes of [FollowScenarios] (also run on the phone). */
class ObjectFollowerTest {
    private fun followed(what: String, r: FollowScenarios.Followed, soon: Int) {
        assertTrue("$what shown soon: $r", r.firstShown in 0..soon)
        assertEquals("$what: a box on it in every frame from then on: $r", r.of, r.onIt)
        assertEquals("$what keeps its number: $r", 1, r.ids)
    }

    @Test fun scenarios() {
        val r = FollowScenarios.run()
        println(r)
        followed("a walker while the phone turns", r.walker, 14)
        followed("the same with answers 6 frames late", r.walkerLate, 20)
        followed("a person who stops, seen by a detector that blinks", r.stopAndGo, 15)
        followed("a car coming fast", r.approach, 16)
        followed("a walker through a zoom step", r.zoom, 15)
        followed("somebody who came in, stopped, and is lost by the detector for 2 s, with a camera that stands still", r.lostWhileStanding, 50)
        assertEquals("a parked car seen from a walking camera is never shown", 0, r.parkedFrames)
        assertEquals("nor one that drifts away from where the camera heads", 0, r.parkedAwayFrames)
        assertTrue("a ball the detector does not know is shown: ${r.unknown}", r.unknown.ballShown)
        assertEquals("a strap hanging from the phone is not", 0, r.unknown.strapFrames)
        assertEquals("a foot is not shown beside its person", 0, r.footFrames)
        assertTrue(r.allPass)
    }

    /** The detector off: moving regions are shown as before (D-055), nothing waits for detections. */
    @Test fun withoutTheDetectorMotionStillShows() {
        val stage = TrackingStage()
        var shown = 0
        for (f in 0 until 40) {
            val r = com.motionscout.motion.MotionResult(f * 33_333_333L, 320, 240, 90, com.motionscout.motion.EgoMotion(com.motionscout.motion.EgoMethod.HOMOGRAPHY, 0, 0, 1.0, emptyList()),
                listOf(com.motionscout.motion.Blob(1, 40.0 + 3 * f, 100.0, 20.0, 40.0, 50.0 + 3 * f, 120.0, 700.0, 3.0, 0.0, null, f + 3)), emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap())
            if (stage.onMotion(r).tracks.shown.isNotEmpty()) shown++
        }
        assertTrue("$shown", shown >= 30)
    }
}
