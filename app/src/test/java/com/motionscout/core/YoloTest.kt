package com.motionscout.core

import com.motionscout.probe.Detection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloTest {
    @Test fun letterboxMatchesPythonSpec() {
        // 481x640 portrait (the bundled COCO sample): scale 1.0, padded left/right.
        val a = Letterbox.of(481, 640)
        assertEquals(1.0f, a.scale); assertEquals(481, a.newW); assertEquals(640, a.newH); assertEquals(79, a.padX); assertEquals(0, a.padY)
        // 1920x1080 camera frame: scale 1/3, 640x360, pad 140 top/bottom.
        val b = Letterbox.of(1920, 1080)
        assertEquals(640, b.newW); assertEquals(360, b.newH); assertEquals(0, b.padX); assertEquals(140, b.padY)
        assertEquals(listOf(0f, 0f, 1920f, 1080f), b.unmap(listOf(0f, 140f, 640f, 500f)).map { Math.round(it).toFloat() })
    }

    @Test fun argbToNchwIsRgbPlanarScaled() {
        val px = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF808080.toInt())
        val x = Yolo.argbToNchw(px, 2)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 128 / 255f, 0f, 1f, 0f, 128 / 255f, 0f, 0f, 1f, 128 / 255f), x, 1e-6f)
    }

    @Test fun decodeNmsFreeRows() {
        val names = listOf("person", "bicycle", "car")
        val out = floatArrayOf(
            10f, 20f, 30f, 40f, 0.9f, 0f,
            1f, 1f, 2f, 2f, 0.1f, 2f,
            5f, 5f, 50f, 50f, 0.6f, 2f,
        )
        val d = Yolo.decode(out, 6, names, 0.25f)
        assertEquals(listOf("person", "car"), d.map { it.label })
        assertEquals(listOf(10f, 20f, 30f, 40f), d[0].box)
    }

    @Test fun decodeSkipsMaskCoefficientsWithStride38() {
        val row = FloatArray(38).also { it[0] = 1f; it[1] = 2f; it[2] = 3f; it[3] = 4f; it[4] = 0.8f; it[5] = 1f; it[6] = 99f }
        val d = Yolo.decode(row + FloatArray(38), 38, listOf("drone", "helicopter"), 0.5f)
        assertEquals(1, d.size); assertEquals("helicopter", d[0].label)
    }

    @Test fun iouAndMatching() {
        assertEquals(1f, Yolo.iou(listOf(0f, 0f, 10f, 10f), listOf(0f, 0f, 10f, 10f)), 1e-6f)
        assertEquals(0f, Yolo.iou(listOf(0f, 0f, 10f, 10f), listOf(20f, 20f, 30f, 30f)), 1e-6f)
        assertEquals(25f / 175f, Yolo.iou(listOf(0f, 0f, 10f, 10f), listOf(5f, 5f, 15f, 15f)), 1e-6f)
        val exp = listOf(Detection("person", 0.91f, listOf(173f, 155f, 480f, 638f)))
        assertTrue(Yolo.matches(exp, listOf(Detection("person", 0.88f, listOf(175f, 157f, 478f, 640f)))))
        assertFalse(Yolo.matches(exp, listOf(Detection("dog", 0.88f, listOf(175f, 157f, 478f, 640f)))))
        assertFalse(Yolo.matches(exp, listOf(Detection("person", 0.3f, listOf(175f, 157f, 478f, 640f)))))
    }
}
