package com.motionscout.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

/**
 * D-054: the per-object shutter and ISO. Synthetic numbers: a sensor with 10 µs – 0.5 s, ISO 50 – 6400, analog up to
 * ISO 800, manual control. Blur = speed × exposure; brightness = exposure × ISO.
 */
class ExposurePlannerTest {
    private val lim = SensorLimits(10_000L, 500_000_000L, 50, 6400, 800, manualSensor = true, shutterPriority = false, ois = true)
    private fun ev(a: Double, b: Double) = ln(a / b) / ln(2.0)

    @Test fun nothingToDoKeepsAe() {
        assertEquals("object still", ExposurePlanner.plan(0.0, 200.0, null, 20_000_000, 100, lim).reason)
        assertEquals("AE values unknown", ExposurePlanner.plan(500.0, 200.0, null, null, 100, lim).reason)
        assertEquals("AE values unknown", ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, null, lim).reason)
        assertEquals("no manual exposure on this camera", ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 100, lim.copy(manualSensor = false)).reason)
        assertEquals("no manual exposure on this camera", ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 100, null).reason)
        assertEquals("off", ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 100, lim, ExposureConfig(enabled = false)).reason)
        // 100 px/s, budget 1 px: 10 ms allowed; AE's 10 ms (and 12 ms, within 1.25×) is sharp enough
        for (ae in listOf(10_000_000L, 12_000_000L)) {
            val p = ExposurePlanner.plan(100.0, 200.0, null, ae, 100, lim)
            assertEquals(ExposureMode.AUTO, p.mode); assertEquals("AE shutter sharp enough", p.reason)
            assertNull(p.exposureNs); assertNull(p.iso)
        }
    }

    /** 500 px/s, 200 px crop (1 px budget): 2 ms. AE 1/50 s ISO 100 → 1/500 s ISO 1000, over the analog 800: ISO 800, 0.32 EV darker. */
    @Test fun fastObjectGetsTheMotionShutterAndTheIsoToMatch() {
        val p = ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 100, lim)
        println("$p  ${p.describe()}")
        assertEquals(ExposureMode.MANUAL, p.mode)
        assertEquals(1.0, p.blurBudgetPx, 1e-9)
        assertEquals(2_000_000L, p.exposureNs)
        assertEquals(800, p.iso)
        assertEquals("iso ceiling", p.limitedBy)
        assertEquals(ev(20e6 * 100, 2e6 * 800), p.underEv, 0.01)
        assertEquals(10.0, p.aeBlurPx!!, 1e-9); assertEquals(1.0, p.planBlurPx!!, 1e-9)
        assertTrue(p.ois)
        assertEquals("1/500 s ISO 800 (manual)", p.describe())
        // within the analog range the brightness is kept exactly: 1/50 s ISO 50 → 1/500 s ISO 500
        val q = ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 50, lim)
        assertEquals(2_000_000L, q.exposureNs); assertEquals(500, q.iso); assertEquals(0.0, q.underEv, 1e-9); assertNull(q.limitedBy)
    }

    /** Dark and very fast: ISO at its ceiling, at most 1 EV darker, then a longer shutter than the motion asks. */
    @Test fun darkSceneStopsAtTheIsoCeilingAndOneEvUnder() {
        val p = ExposurePlanner.plan(2000.0, 200.0, null, 33_000_000, 800, lim)
        assertEquals(800, p.iso)
        assertEquals(16_500_000L, p.exposureNs)
        assertEquals(1.0, p.underEv, 1e-6)
        assertEquals("iso ceiling", p.limitedBy)
        assertTrue("still half AE's blur", p.planBlurPx!! <= p.aeBlurPx!! / 2 + 1e-6)
        // the ceiling is never below AE's own ISO, and without a reported analog limit it is isoCap (1600)
        assertEquals(3200, ExposurePlanner.plan(2000.0, 200.0, null, 33_000_000, 3200, lim).iso)
        assertEquals(1600, ExposurePlanner.plan(2000.0, 200.0, null, 33_000_000, 800, lim.copy(maxAnalogIso = null)).iso)
    }

    /** Bright sun and a very fast object: the shortest exposure the sensor has. */
    @Test fun shortestExposureLimits() {
        val p = ExposurePlanner.plan(1_000_000.0, 200.0, null, 100_000, 50, lim)
        assertEquals(10_000L, p.exposureNs); assertEquals(500, p.iso); assertEquals("shortest exposure", p.limitedBy)
        assertEquals(0.0, p.underEv, 1e-9)
    }

    /** The budget is a share of the crop, but never under one still pixel (here 12.8 still px per analysis px). */
    @Test fun blurBudgetFollowsTheCropWithAOneStillPixelFloor() {
        assertEquals(0.005 * 640, ExposurePlanner.plan(100.0, 640.0, 12.8, 50_000_000, 100, lim).blurBudgetPx, 1e-9)
        assertEquals(1 / 12.8, ExposurePlanner.plan(100.0, 10.0, 12.8, 50_000_000, 100, lim).blurBudgetPx, 1e-9)
    }

    /** Shutter priority (API 36), on a camera without manual control: the shutter is set, the camera keeps choosing the ISO. */
    @Test fun shutterPriorityLeavesTheIsoToAe() {
        val p = ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 50, lim.copy(manualSensor = false, shutterPriority = true))
        assertEquals(ExposureMode.SHUTTER_PRIORITY, p.mode)
        assertEquals(2_000_000L, p.exposureNs); assertNull(p.iso); assertEquals(0.0, p.underEv, 1e-9)
        assertEquals("1/500 s ISO auto (shutter priority)", p.describe())
        // with both, manual: no wait for AE to pick the ISO
        assertEquals(ExposureMode.MANUAL, ExposurePlanner.plan(500.0, 200.0, null, 20_000_000, 50, lim.copy(shutterPriority = true)).mode)
    }
}
