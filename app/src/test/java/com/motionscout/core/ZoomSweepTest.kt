package com.motionscout.core

import com.motionscout.probe.FrameSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomSweepTest {
    @Test fun planCoversRangeUpAndDown() {
        val plan = ZoomSweepPlan.build(0.6f, 10f)
        val up = plan.filter { it.direction == "UP" }.map { it.ratio }
        val down = plan.filter { it.direction == "DOWN" }.map { it.ratio }
        assertEquals(0.6f, up.first()); assertEquals(10f, up.last())
        assertEquals(up.sorted(), up)
        assertEquals(up.dropLast(1).reversed(), down)
        assertTrue(up.containsAll(listOf(0.7f, 0.9f, 1.0f, 2.4f, 2.5f, 2.6f)))
        assertEquals(plan.indices.toList(), plan.map { it.index })
    }

    @Test fun planClampsToNarrowRange() {
        val up = ZoomSweepPlan.build(1.0f, 2.0f).filter { it.direction == "UP" }.map { it.ratio }
        assertEquals(listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f), up)
    }

    @Test fun analysisFindsSwitchLatencyAndZoomApplied() {
        val steps = listOf(ZoomStep(0, 1.0f, "UP"), ZoomStep(1, 2.5f, "UP"), ZoomStep(2, 3.0f, "UP"))
        val f = listOf(
            FrameSample(0, 30.0, 1, 1.0f, "2", 6.2f, 0f),
            FrameSample(0, 63.0, 2, 1.0f, "2", 6.2f, 0f),
            // step 1: two stale frames from the old request, then zoom applied on main, then tele
            FrameSample(1, 10.0, 3, 1.0f, "2", 6.2f, 0f),
            FrameSample(1, 43.0, 4, 2.5f, "2", 6.2f, 0f),
            FrameSample(1, 210.5, 5, 2.5f, "4", 8.9f, 0f),
            FrameSample(1, 243.0, 6, 2.5f, "4", 8.9f, 0f),
            // step 2: stays on tele
            FrameSample(2, 30.0, 7, 3.0f, "4", 8.9f, 0f),
        )
        val r = ZoomSweepAnalysis.analyze(steps, f)
        assertNull(r[0].switchedFrom)
        assertEquals("2", r[0].settledPhysicalId)
        assertEquals("2", r[1].switchedFrom)
        assertEquals("4", r[1].settledPhysicalId)
        assertEquals(210.5, r[1].switchLatencyMs!!, 0.0)
        assertEquals(43.0, r[1].zoomAppliedMs!!, 0.0)
        assertEquals(10.0, r[1].firstFrameMs!!, 0.0)
        assertEquals(mapOf("2" to 2, "4" to 2), r[1].physicalIdCounts)
        assertEquals(listOf(6.2f, 8.9f), r[1].focalLengthsMm)
        assertNull(r[2].switchedFrom)
        assertNull(r[2].switchLatencyMs)
    }

    @Test fun stepWithoutFramesIsReportedEmpty() {
        val r = ZoomSweepAnalysis.analyze(listOf(ZoomStep(0, 1f, "UP")), emptyList())
        assertEquals(0, r[0].framesReceived)
        assertNull(r[0].settledPhysicalId)
        assertNull(r[0].firstFrameMs)
    }

    @Test fun missingPhysicalIdDoesNotFakeASwitch() {
        val steps = listOf(ZoomStep(0, 1f, "UP"), ZoomStep(1, 2f, "UP"), ZoomStep(2, 3f, "UP"))
        val f = listOf(FrameSample(0, 5.0, 1, 1f, "2", null, null), FrameSample(1, 5.0, 2, 2f, null, null, null), FrameSample(2, 5.0, 3, 3f, "2", null, null))
        val r = ZoomSweepAnalysis.analyze(steps, f)
        assertNull(r[1].switchedFrom); assertNull(r[2].switchedFrom)
    }
}
