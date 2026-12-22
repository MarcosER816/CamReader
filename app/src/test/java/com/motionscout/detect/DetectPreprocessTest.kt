package com.motionscout.detect

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Phase 3 proof: the app's model input (colour conversion, crop, upright turn, letterbox) equals the Python reference
 * (models/validate_models.app_input, cv2 4.13) on synthetic frames; and the box mapping matches the pixels it moves.
 */
class DetectPreprocessTest {
    private val golden = File(generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "models/manifest.json").exists() },
        "app/src/test/resources/golden")

    @Before fun load() = TestOpenCv.load()

    /** Same formula as validate_models.synthetic_frame. */
    private fun synthetic(w: Int, h: Int, fmt: PixelFormat): ByteArray {
        val out = ByteArray(fmt.byteCount(w, h))
        for (j in 0 until h) for (i in 0 until w) out[j * w + i] = ((i * 3 + j * 5 + (i * j) / 7) % 256).toByte()
        if (fmt == PixelFormat.I420) {
            val w2 = w / 2; val h2 = h / 2; val u0 = w * h; val v0 = u0 + w2 * h2
            for (j in 0 until h2) for (i in 0 until w2) {
                out[u0 + j * w2 + i] = ((i * 11 + j * 2 + 64) % 256).toByte()
                out[v0 + j * w2 + i] = ((i * 4 + j * 9 + 128) % 256).toByte()
            }
        }
        return out
    }

    @Test fun matchesPythonReference() {
        val cases = Json.parseToJsonElement(File(golden, "preprocess.json").readText()).jsonObject.getValue("cases").jsonArray
        DetectPreprocess().use { pre ->
            for (c in cases.map { it.jsonObject }) {
                val w = c.getValue("w").jsonPrimitive.int; val h = c.getValue("h").jsonPrimitive.int
                val fmt = PixelFormat.valueOf(c.getValue("fmt").jsonPrimitive.content)
                val rot = c.getValue("rotation").jsonPrimitive.int
                val crop = c.getValue("crop").jsonArray.map { it.jsonPrimitive.int }
                val size = c.getValue("size").jsonPrimitive.int; val sizeH = c["height"]?.jsonPrimitive?.int ?: size; val step = c.getValue("step").jsonPrimitive.int
                val want = c.getValue("samples").jsonArray.map { it.jsonPrimitive.int }
                val f = Frame(1L, w, h, fmt, synthetic(w, h, fmt), rot, null, 0L)
                val input = pre.prepare(f, DetectView(crop[0], crop[1], crop[2], crop[3], rot, size, sizeH))
                assertEquals(3 * size * sizeH, input.size)
                val got = ArrayList<Int>()
                for (ch in 0 until 3) for (y in step / 2 until sizeH step step) for (x in step / 2 until size step step)
                    got += (input[ch * size * sizeH + y * size + x] * 255f).roundToInt()
                assertEquals(want.size, got.size)
                val maxDiff = want.indices.maxOf { abs(want[it] - got[it]) }
                println("preprocess $fmt ${w}x$h rot $rot crop $crop → ${size}x$sizeH: ${want.size} samples, max diff $maxDiff")
                assertTrue("max diff $maxDiff", maxDiff <= 1)
            }
        }
    }

    /** A bright dot at a frame point lands where DetectView.toModel says, for every rotation and a crop. */
    @Test fun viewMapsPointsWhereThePixelsGo() {
        DetectPreprocess().use { pre ->
            val w = 200; val h = 120
            for (rot in listOf(0, 90, 180, 270)) for (crop in listOf(intArrayOf(0, 0, w, h), intArrayOf(60, 20, 80, 64))) {
                val px = 100; val py = 50
                val data = ByteArray(w * h); for (dy in -2..2) for (dx in -2..2) data[(py + dy) * w + px + dx] = 255.toByte()
                val view = DetectView(crop[0], crop[1], crop[2], crop[3], rot, 320)
                val input = pre.prepare(Frame(1L, w, h, PixelFormat.GRAY8, data, rot, null, 0L), view)
                var sx = 0.0; var sy = 0.0; var sw = 0.0
                for (y in 0 until 320) for (x in 0 until 320) { val v = input[y * 320 + x] - 114f / 255f; if (v > 0.2f) { sx += x * v; sy += y * v; sw += v } }
                val m = view.toModel(px + 0.5, py + 0.5)
                val back = view.toFrame(m[0], m[1])
                assertEquals(px + 0.5, back[0], 1e-9); assertEquals(py + 0.5, back[1], 1e-9)
                assertTrue("rot $rot crop ${crop.toList()}: centroid ${sx / sw},${sy / sw} vs ${m.toList()}",
                    abs(sx / sw + 0.5 - m[0]) < 1.0 && abs(sy / sw + 0.5 - m[1]) < 1.0)
            }
        }
    }

    @Test fun cropStaysInsideTheFrameWithEvenCorners() {
        val v = DetectView.crop(1280, 960, 1270.0, 5.0, 320, 90, 640)
        assertEquals(960, v.cropX); assertEquals(0, v.cropY); assertEquals(320, v.cropW); assertEquals(320, v.cropH)
        val s = DetectView.crop(200, 150, 100.0, 75.0, 320, 0, 640)
        assertEquals(0, s.cropX); assertEquals(200, s.cropW); assertEquals(150 and 1.inv(), s.cropH)
        // Upright 960x1280 frame letterboxed into 640: 480x640 with 80 px bars.
        val full = DetectView.full(1280, 960, 90, 640)
        assertEquals(480, full.letterbox.newW); assertEquals(80, full.letterbox.padX)
        val b = full.boxToFrame(full.boxToModel(doubleArrayOf(100.0, 200.0, 300.0, 260.0)))
        assertEquals(listOf(100.0, 200.0, 300.0, 260.0), b.map { Math.round(it * 1e6) / 1e6 })
    }
}
