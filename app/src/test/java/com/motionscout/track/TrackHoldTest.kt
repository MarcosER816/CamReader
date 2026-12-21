package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-055 (Mark, 2026-12-21: "It loses the object or person when it stops moving … too much noise … it detects too much
 * and don't maintain the box"): the "has really moved" gate and the appearance hold, on the synthetic textured scenes of
 * [HoldScenarios] (the probe's on-device tracker check runs the same code).
 */
class TrackHoldTest {
    @Test fun stoppedPersonKeepsBoxAndId() {
        val on = HoldScenarios.stopAndGo(TrackerConfig())
        val off = HoldScenarios.stopAndGo(TrackerConfig(hold = false))
        println("stop-and-go, hold on: $on; hold off: $off")
        assertEquals("one id through the stop", 1, on.ids)
        assertTrue("box on the stopped person (IoU ≥ 0.7) in ≥ 95 % of the stop: $on", on.stopFramesOnIt >= 86)
        assertEquals("without the hold nothing marks the stopped person", 0, off.stopFramesOnIt)
        assertTrue("without the hold the id changes: $off", off.ids >= 2)
    }

    @Test fun stoppedPersonKeepsBoxWhileTheCameraTurns() {
        val r = HoldScenarios.stopAndGo(TrackerConfig(), stopFrames = 60, pan = 1)
        println("stop-and-go under a 1 px/frame pan: $r")
        assertEquals(1, r.ids)
        assertTrue("$r", r.stopFramesOnIt >= 57)
    }

    /** The person stops, then is gone (walked out while the motion was missed): the box must not stay on the background. */
    @Test fun heldBoxLetsGoWhenThePersonIsGone() {
        val last = HoldScenarios.goneAfterStop(TrackerConfig())
        println("held until frame $last (person gone at 70)")
        assertTrue("held while there: $last", last >= 69)
        assertTrue("not held on the empty background: last seen $last", last < 71)
    }

    /** A box that wanders over static background (a flicker, a shadow edge): its look stays put, so it is never held. */
    @Test fun boxOverBackgroundIsNotHeld() {
        val r = HoldScenarios.boxOverBackground(TrackerConfig())
        println("box over background: $r")
        assertEquals(0L, r.heldFrames)
        assertTrue(r.lookFailed > 0)
    }

    /** Boxes that pop up and jitter in place: none has really moved, so none is shown; before the gate they were. */
    @Test fun jitteringNoiseIsNeverShown() {
        val before = HoldScenarios.jitter(TrackerConfig(verify = false, hold = false))
        val after = HoldScenarios.jitter(TrackerConfig())
        println("jittering noise: shown ids before the gate $before, after $after")
        assertTrue(before > 0)
        assertEquals(0, after)
    }

    /** A real mover is still shown quickly: once the mean of its last 2 boxes is 0.3 sizes from the mean of its first 2. */
    @Test fun realMoverIsShownQuickly() {
        val first = HoldScenarios.firstShown(TrackerConfig())
        println("real mover shown from frame $first")
        assertTrue("$first", first in 2..10)
    }

    /** The probe's on-device check: everything above in one pass/fail. */
    @Test fun selfTestPasses() {
        val r = HoldScenarios.run()
        println("self-test: $r")
        assertTrue(r.allPass)
    }
}
