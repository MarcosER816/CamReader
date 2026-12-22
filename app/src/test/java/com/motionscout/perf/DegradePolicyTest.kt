package com.motionscout.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 8 proof (MASTER_PROMPT: "unit tests for the degradation policy"), D-051. Fake clock, synthetic inputs. */
class DegradePolicyTest {
    private val NONE = 0; private val LIGHT = 1; private val MODERATE = 2; private val SEVERE = 3; private val CRITICAL = 4

    /** Feeds the same input every 500 ms for [ms]; returns the time after. */
    private fun run(p: DegradePolicy, from: Long, ms: Long, status: Int, fps: Double? = 30.0, headroom: Float = Float.NaN): Long {
        var t = from
        while (t < from + ms) { p.update(DegradeInput(t, status, headroom, fps)); t += 500 }
        return t
    }

    @Test fun heatMapsToLevels() {
        val p = DegradePolicy()
        assertEquals(PerfLevel.FULL, p.thermalLevel(NONE, Float.NaN))
        assertEquals(PerfLevel.FULL, p.thermalLevel(LIGHT, 0.5f))
        assertEquals(PerfLevel.REDUCED, p.thermalLevel(MODERATE, Float.NaN))
        assertEquals(PerfLevel.LOW, p.thermalLevel(SEVERE, Float.NaN))
        assertEquals(PerfLevel.MINIMAL, p.thermalLevel(CRITICAL, Float.NaN))
        assertEquals(PerfLevel.MINIMAL, p.thermalLevel(6, Float.NaN))
        // the forecast acts before the status does
        assertEquals(PerfLevel.REDUCED, p.thermalLevel(NONE, 0.9f))
        assertEquals(PerfLevel.LOW, p.thermalLevel(LIGHT, 1.05f))
    }

    @Test fun heatingStepsDownAtOnceAndComesBackSlowly() {
        val p = DegradePolicy()
        var t = run(p, 0, 10_000, NONE)
        assertEquals(PerfLevel.FULL, p.level)
        p.update(DegradeInput(t, SEVERE, Float.NaN, 30.0))
        assertEquals("down at once", PerfLevel.LOW, p.level)
        assertTrue(p.reason.startsWith("heat"))
        // cooled: stays LOW for 30 s, then one step a time
        t = run(p, t + 500, 29_000, NONE)
        assertEquals("held", PerfLevel.LOW, p.level)
        t = run(p, t, 2_000, NONE)
        assertEquals(PerfLevel.REDUCED, p.level)
        t = run(p, t, 29_000, NONE)
        assertEquals("one step at a time", PerfLevel.REDUCED, p.level)
        run(p, t, 2_000, NONE)
        assertEquals(PerfLevel.FULL, p.level)
        assertEquals(3, p.summary().changes.size)
    }

    @Test fun flappingAtAThresholdDoesNotFlap() {
        val p = DegradePolicy()
        var t = 0L
        var changes = 0; var last = p.level
        // MODERATE and LIGHT alternate every 2 s for 2 minutes
        repeat(60) { k ->
            t = run(p, t, 2_000, if (k % 2 == 0) MODERATE else LIGHT)
            if (p.level != last) { changes++; last = p.level }
        }
        assertEquals("one step down, never back while it flaps", 1, changes)
        assertEquals(PerfLevel.REDUCED, p.level)
    }

    @Test fun slowFramesStepDownButNotPastLow() {
        val p = DegradePolicy()
        var t = run(p, 0, 4_000, NONE, fps = 15.0)
        assertEquals("under 5 s: nothing yet", PerfLevel.FULL, p.level)
        t = run(p, t, 1_500, NONE, fps = 15.0)
        assertEquals(PerfLevel.REDUCED, p.level)
        assertTrue(p.reason, p.reason.startsWith("slow"))
        t = run(p, t, 60_000, NONE, fps = 12.0)
        assertEquals("speed alone stops at LOW", PerfLevel.LOW, p.level)
        // fast again: one step back after 30 s fast plus the 30 s hold, then the next
        t = run(p, t, 61_000, NONE, fps = 29.0)
        assertEquals(PerfLevel.REDUCED, p.level)
        run(p, t, 61_000, NONE, fps = 29.0)
        assertEquals(PerfLevel.FULL, p.level)
    }

    @Test fun inBetweenSpeedKeepsTheLevel() {
        val p = DegradePolicy()
        var t = run(p, 0, 6_000, NONE, fps = 15.0)
        assertEquals(PerfLevel.REDUCED, p.level)
        t = run(p, t, 120_000, NONE, fps = 25.5) // ≥ 24 but < 27: no reason to go either way
        assertEquals(PerfLevel.REDUCED, p.level)
        run(p, t, 10_000, NONE, fps = null) // no frames (camera closed): nothing changes
        assertEquals(PerfLevel.REDUCED, p.level)
    }

    @Test fun heatAndSpeedTakeTheLowerLevel() {
        val p = DegradePolicy()
        val t = run(p, 0, 6_000, MODERATE, fps = 15.0)
        assertEquals(PerfLevel.REDUCED, p.level)
        run(p, t, 6_000, MODERATE, fps = 15.0)
        assertEquals("the lower of heat (REDUCED) and speed (LOW) wins", PerfLevel.LOW, p.level)
    }

    @Test fun knobsKeepDetectionUpWhileTheyCan() {
        val full = PerfKnobs.of(PerfLevel.FULL)
        assertEquals(1, full.detectEveryFrames) // as fast as the detector answers (D-059)
        assertEquals(1280, full.changeMaxWidth)
        val reduced = PerfKnobs.of(PerfLevel.REDUCED)
        assertEquals("REDUCED keeps 15 Hz detection (it leads the tracking, D-059)", 2, reduced.detectEveryFrames)
        assertTrue(reduced.sceneEveryFrames > full.sceneEveryFrames && reduced.embedEveryFrames > full.embedEveryFrames)
        // every level costs no more than the one above it
        for ((a, b) in PerfLevel.entries.zipWithNext()) {
            val ka = PerfKnobs.of(a); val kb = PerfKnobs.of(b)
            assertTrue(kb.detectEveryFrames >= ka.detectEveryFrames && kb.sceneEveryFrames >= ka.sceneEveryFrames &&
                kb.openVocabEveryPasses >= ka.openVocabEveryPasses && kb.changeMaxWidth <= ka.changeMaxWidth &&
                kb.embedEveryFrames >= ka.embedEveryFrames && kb.embedPerFrame <= ka.embedPerFrame)
        }
    }

    @Test fun summaryCountsTimeAtEachLevel() {
        val p = DegradePolicy()
        var t = run(p, 0, 10_000, NONE)
        t = run(p, t, 10_000, SEVERE)
        val s = p.summary()
        assertEquals("LOW", s.level)
        // each interval is credited to the level in force at its start: 0…10 s FULL, then LOW from 10 s to the last sample
        assertEquals(10_000L, s.msAt["FULL"])
        assertEquals(9_500L, s.msAt["LOW"])
        assertTrue(s.changes.single().contains("FULL → LOW"))
    }
}
