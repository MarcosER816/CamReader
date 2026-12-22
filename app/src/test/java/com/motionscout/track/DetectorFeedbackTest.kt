package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-057: the detector's looks fed back into the tracker, on the synthetic scenes of [DetectorScenarios] (also run on the phone). */
class DetectorFeedbackTest {
    @Test fun scenarios() {
        val r = DetectorScenarios.run()
        println(r)
        assertTrue("box on the whole person: $r", r.wholeBoxIou >= 0.8)
        assertTrue("answers 6 frames late must not make the box trail: $r", r.wholeBoxLateIou >= 0.8)
        assertTrue("motion alone boxes the legs: $r", r.motionBoxIou < 0.4)
        assertEquals("a stopped person who turned round keeps the id: $r", 1, r.turnedKept.ids)
        assertTrue("$r", r.turnedKept.shownFrames >= 54)
        assertTrue("without the detector that box is lost: $r", r.turnedWithout.shownFrames <= 6)
        assertTrue("a held box the detector finds nothing under is let go: $r", r.vetoed.shownFrames <= 6)
        assertEquals("a part of the person is not shown on its own: $r", 0, r.part.shownInside)
        assertTrue("$r", r.part.partOfPerson && r.part.shownOutside)
        assertTrue("the box grows with a zoom step: $r", r.zoomIou >= 0.7)
        assertTrue(r.allPass)
    }
}
