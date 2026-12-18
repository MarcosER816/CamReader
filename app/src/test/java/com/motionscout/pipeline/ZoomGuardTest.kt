package com.motionscout.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomGuardTest {
    private val frame = 33_333_333L

    @Test fun onTargetNeverReapplies() {
        val g = ZoomGuard(0.6f)
        for (i in 0 until 300) assertFalse(g.onResult(if (i % 2 == 0) 0.6f else 0.61f, i * frame))
        assertFalse(g.onResult(null, 300 * frame)) // missing key: no evidence either way
        assertEquals(0, g.reapplies); assertEquals(0L, g.offTargetResults)
    }

    @Test fun resetToOneXIsCaughtAfterHalfASecondAndRateLimited() {
        val g = ZoomGuard(0.6f)
        // Camera came back at 1.0x (the bug in Mark's export): first request on the 15th off-target result.
        val asks = (0 until 90).filter { g.onResult(1.0f, it * frame) }
        assertEquals(listOf(14, 45, 76), asks) // then at most once per full second (30 frames = 0.99999999 s, so 31)
        assertEquals(3, g.reapplies); assertEquals(90L, g.offTargetResults)
    }

    @Test fun shortTransitionDuringZoomApplyIsIgnored() {
        val g = ZoomGuard(0.6f)
        // Zoom apply takes ~250 ms (Phase 0): 8 results ramping, then on target. No extra request.
        val ramp = listOf(1.0f, 0.95f, 0.9f, 0.85f, 0.8f, 0.7f, 0.65f, 0.62f)
        ramp.forEachIndexed { i, z -> assertFalse(g.onResult(z, i * frame)) }
        for (i in 8 until 100) assertFalse(g.onResult(0.6f, i * frame))
        assertEquals(0, g.reapplies)
    }

    @Test fun cameraReopenCountsAndDelaysTheWatchdog() {
        val g = ZoomGuard(0.6f)
        g.onCameraOpened(0)
        assertEquals(1, g.reapplies)
        // The explicit request just went out: the watchdog waits a full second before asking again.
        val asks = (0 until 40).filter { g.onResult(1.0f, it * frame) }
        assertEquals(listOf(31), asks) // first frame at least 1 s after the reopen
        assertTrue(g.reapplies == 2)
    }
}
