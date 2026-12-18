package com.motionscout.motion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayGeometryTest {
    /** 320×240 sensor frame, rotation 90 (the POCO back camera), shown in a 1080×2400 portrait view. */
    private val g = OverlayGeometry(320, 240, 90, 1080f, 2400f)

    @Test fun fitsUprightImageCentred() {
        assertEquals(240, g.uprightWidth); assertEquals(320, g.uprightHeight)
        assertEquals(4.5f, g.scale, 1e-6f)          // 1080 / 240
        assertEquals(0f, g.left, 1e-6f)
        assertEquals((2400f - 320 * 4.5f) / 2, g.top, 1e-4f)
    }

    @Test fun sensorCornersLandOnTheRotatedCorners() {
        // Sensor top-left is upright top-right after a 90° clockwise rotation.
        val (x0, y0) = g.toView(0f, 0f); assertEquals(1080f, x0, 1e-3f); assertEquals(g.top, y0, 1e-3f)
        // Sensor bottom-left → upright top-left; sensor top-right → upright bottom-right.
        val (x1, y1) = g.toView(0f, 240f); assertEquals(0f, x1, 1e-3f); assertEquals(g.top, y1, 1e-3f)
        val (x2, y2) = g.toView(320f, 0f); assertEquals(1080f, x2, 1e-3f); assertEquals(g.top + 1440f, y2, 1e-3f)
    }

    @Test fun vectorsAndBoxesRotateTheSameWay() {
        // Moving right on the sensor = moving down on screen; moving down on the sensor = moving left.
        g.vectorToView(2f, 0f).let { (x, y) -> assertEquals(0f, x, 1e-6f); assertEquals(9f, y, 1e-6f) }
        g.vectorToView(0f, 2f).let { (x, y) -> assertEquals(-9f, x, 1e-6f); assertEquals(0f, y, 1e-6f) }
        val (ax, ay) = g.toView(10f, 20f); val (dx, dy) = g.vectorToView(3f, 4f); val (bx, by) = g.toView(13f, 24f)
        assertEquals(bx, ax + dx, 1e-3f); assertEquals(by, ay + dy, 1e-3f)
        val r = g.boxToView(10, 20, 30, 40)
        assertArrayEquals(floatArrayOf((240 - 60) * 4.5f, g.top + 45f, (240 - 20) * 4.5f, g.top + 180f), r, 1e-3f)
    }

    @Test fun maskPixelsRotateWithTheImage() {
        val m = ByteArray(320 * 240); m[0] = 1; m[239 * 320 + 319] = 1 // sensor top-left and bottom-right
        val up = g.uprightMask(m, 7)
        assertEquals(7, up[0 * 240 + 239])  // upright top-right
        assertEquals(7, up[319 * 240 + 0])  // upright bottom-left
        assertEquals(2, up.count { it != 0 })
        for (rot in listOf(0, 180, 270)) assertEquals(2, OverlayGeometry(320, 240, rot, 100f, 100f).uprightMask(m, 1).count { it != 0 })
    }
}
