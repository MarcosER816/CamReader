package com.motionscout.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 coordinate mapping (D-049): a known box in the analysis frame → the box in the still, for each aspect ratio and
 * rotation combination; and the crop plan. Expected values are worked out by hand in the comments.
 * Phone: 4:3 sensor mounted at 90° (upright crop region 3:4), analysis 1280 × 960 with rotation 90.
 */
class StillMappingTest {
    private val aspect = 3.0 / 4.0
    private val analysis = StreamGeom(1280, 960, 90, 1.0)
    private fun eq(e: RectD, a: RectD, tol: Double = 1e-6) {
        assertEquals("left $a", e.left, a.left, tol); assertEquals("top $a", e.top, a.top, tol)
        assertEquals("right $a", e.right, a.right, tol); assertEquals("bottom $a", e.bottom, a.bottom, tol)
    }
    private val box = RectD(100.0, 200.0, 300.0, 400.0)

    /** Same aspect and rotation (the still at 4096 × 3072): a plain scale by 3.2. */
    @Test fun sameAspectSameRotation() =
        eq(RectD(320.0, 640.0, 960.0, 1280.0), StillMapping.map(box, analysis, StreamGeom(4096, 3072, 90, 1.0), aspect))

    /**
     * The HAL rotated the JPEG's pixels (3072 × 4096, rotation 0). Analysis corners upright (rotation 90: (H − y, x)):
     * (100, 200) → (760, 100), (300, 400) → (560, 300): x 560…760, y 100…300 of 960 × 1280; × 3.2.
     */
    @Test fun stillStoredUpright() =
        eq(RectD(1792.0, 320.0, 2432.0, 960.0), StillMapping.map(box, analysis, StreamGeom(3072, 4096, 0, 1.0), aspect))

    /**
     * A 16:9 still (4096 × 2304, rotation 90) is a centred cut of the 4:3 crop region: upright 2304 × 4096, narrower than
     * 3:4, so its height covers the crop region (units per px 1 / (0.75·4096) = 1/3072). Analysis upright (760, 100) →
     * units ((760 − 480)/960, (100 − 640)/960) = (0.29167, −0.5625) → still upright (0.29167·3072 + 1152, −0.5625·3072 + 2048)
     * = (2048, 320) → buffer (rotation 90 inverse: x = v, y = H − u) = (320, 2304 − 2048 = 256). Other corner: upright
     * (560, 300) → units (0.08333, −0.35417) → (1408, 960) → buffer (960, 896).
     */
    @Test fun sixteenByNineStill() =
        eq(RectD(320.0, 256.0, 960.0, 896.0), StillMapping.map(box, analysis, StreamGeom(4096, 2304, 90, 1.0), aspect), 1e-6)

    /** Sensor mounted at 270° (both streams rotation 270): (y, W − x) upright; same aspect → × 3.2 in the buffer as well. */
    @Test fun rotation270() {
        val a = StreamGeom(1280, 960, 270, 1.0)
        eq(RectD(320.0, 640.0, 960.0, 1280.0), StillMapping.map(box, a, StreamGeom(4096, 3072, 270, 1.0), aspect))
        // and against a still the HAL stored upright: upright corners (200, 1180), (400, 980) → × 3.2
        eq(RectD(640.0, 3136.0, 1280.0, 3776.0), StillMapping.map(box, a, StreamGeom(3072, 4096, 0, 1.0), aspect))
    }

    /** A box seen at 0.6× maps into a still at 2.4× scaled 4× about the centre (640, 480): x 100 → 640 + (100 − 640)·4. */
    @Test fun zoomScalesAboutTheCentre() {
        val r = StillMapping.map(box, StreamGeom(1280, 960, 90, 0.6), StreamGeom(1280, 960, 90, 2.4), aspect)
        eq(RectD(640 + (100 - 640) * 4.0, 480 + (200 - 480) * 4.0, 640 + (300 - 640) * 4.0, 480 + (400 - 480) * 4.0), r)
    }

    @Test fun roundTripsAreIdentity() {
        val gs = listOf(StreamGeom(4096, 3072, 90, 1.0), StreamGeom(3072, 4096, 0, 1.0), StreamGeom(4096, 2304, 90, 1.0),
            StreamGeom(1920, 1080, 270, 1.0), StreamGeom(2000, 2000, 180, 2.0))
        for (g in gs) eq(box, StillMapping.map(StillMapping.map(box, analysis, g, aspect), g, analysis, aspect), 1e-6)
    }

    @Test fun uprightBoxForTheSidecar() =
        eq(RectD(560.0, 100.0, 760.0, 300.0), StillMapping.upright(box, analysis))

    /** Box 200 × 400 at (1000, 1000), margin 20 %: 960…1240 × 920…1480 (280 × 560), long side < 640 → × 640/560, sideways out. */
    @Test fun cropWithMarginAndMinimumSize() {
        val c = CropPlanner.plan(RectD(1000.0, 1000.0, 1200.0, 1400.0), 4096, 3072, 90)
        assertEquals(listOf(960, 920, 1240, 1480), listOf(c.left, c.top, c.right, c.bottom))
        assertEquals(640.0 / 560, c.upscale, 1e-9)
        assertEquals("upright width = buffer height × upscale", 640, c.outWidth); assertEquals(320, c.outHeight)
        assertFalse(c.clipped)
        // large enough: no upscale, rotation 0 keeps the sides
        val big = CropPlanner.plan(RectD(1000.0, 1000.0, 1500.0, 2000.0), 4096, 3072, 0)
        assertEquals(1.0, big.upscale, 0.0); assertEquals(700, big.outWidth); assertEquals(1400, big.outHeight)
    }

    @Test fun cropNearTheEdgeMovesInsideAndClipsOnlyWhenItMustCut() {
        val near = CropPlanner.plan(RectD(10.0, 100.0, 110.0, 300.0), 4096, 3072, 0)
        assertEquals("moved inside, size kept", listOf(0, 60, 140, 340), listOf(near.left, near.top, near.right, near.bottom))
        assertFalse(near.clipped)
        val past = CropPlanner.plan(RectD(-20.0, 100.0, 80.0, 300.0), 4096, 3072, 0)
        assertEquals(0, past.left); assertTrue("the box itself is cut", past.clipped)
        val huge = CropPlanner.plan(RectD(0.0, 0.0, 4000.0, 3000.0), 4096, 3072, 0)
        assertEquals(listOf(0, 0, 4096, 3072), listOf(huge.left, huge.top, huge.right, huge.bottom)); assertTrue(huge.clipped)
    }
}
