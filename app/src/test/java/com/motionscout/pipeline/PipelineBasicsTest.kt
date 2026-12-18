package com.motionscout.pipeline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer

class PipelineBasicsTest {
    @Test fun packerHandlesRowPaddingAndInterleavedChroma() {
        val w = 6; val h = 4
        // Y with rowStride 8 (2 bytes padding per row).
        val y = ByteBuffer.allocateDirect(8 * h).apply { for (r in 0 until h) for (c in 0 until 8) put(r * 8 + c, if (c < w) (r * w + c).toByte() else 0x7F) }
        // Semi-planar chroma as on most HALs: U and V buffers view one interleaved array, pixelStride 2, rowStride 8.
        val cw = w / 2; val ch = h / 2
        val uv = ByteArray(8 * ch) { 0x55 }
        for (r in 0 until ch) for (c in 0 until cw) { uv[r * 8 + 2 * c] = (100 + r * cw + c).toByte(); uv[r * 8 + 2 * c + 1] = (-100 + r * cw + c).toByte() }
        val u = ByteBuffer.wrap(uv)
        val v = ByteBuffer.wrap(uv, 1, uv.size - 1).slice()
        val out = PlanePacker.toI420(y, 8, 1, u, 8, 2, v, 8, 2, w, h)
        assertArrayEquals(ByteArray(w * h) { it.toByte() }, out.copyOfRange(0, w * h))
        assertArrayEquals(ByteArray(cw * ch) { (100 + it).toByte() }, out.copyOfRange(w * h, w * h + cw * ch))
        assertArrayEquals(ByteArray(cw * ch) { (-100 + it).toByte() }, out.copyOfRange(w * h + cw * ch, out.size))
        assertEquals(0, y.position()) // source buffer untouched
    }

    @Test fun downscaleIsRoundedBoxAverage() {
        val src = byteArrayOf(0, 1, 10, 20, 2, 3, 30, 40, 255.toByte(), 255.toByte(), 0, 0, 255.toByte(), 254.toByte(), 0, 1)
        assertArrayEquals(byteArrayOf(2, 25, 255.toByte(), 0), PlanePacker.downscale2x(src, 4, 4))
    }

    @Test fun compactPresetIsHalfSizeGray() {
        val f = Frame(1, 4, 4, PixelFormat.I420, ByteArray(24) { 40 }, 90, null, 2)
        val c = ClipPreset.COMPACT.convert(f)
        assertEquals(2, c.width); assertEquals(2, c.height); assertEquals(PixelFormat.GRAY8, c.format)
        assertArrayEquals(ByteArray(4) { 40 }, c.data)
        assertEquals(90, c.rotationDegrees)
        assertEquals(f, ClipPreset.FULL.convert(f))
        assertThrows(IllegalArgumentException::class.java) { Frame(1, 4, 4, PixelFormat.I420, ByteArray(16), 0, null, 0) }
    }

    @Test fun busIsolatesFailingSubscriberAndUnsubscribes() {
        val bus = FrameBus()
        val got = ArrayList<Long>()
        val bad = bus.subscribe("bad") { error("boom") }
        val good = bus.subscribe("good") { got += it.timestampNs }
        repeat(3) { bus.publish(Frame(it.toLong(), 2, 2, PixelFormat.GRAY8, ByteArray(4), 0, null, 0)) }
        assertEquals(listOf(0L, 1L, 2L), got)
        assertEquals(3L, bad.errors); assertEquals(0L, bad.frames); assertEquals("boom", bad.lastError?.message)
        assertEquals(3L, good.frames)
        bus.unsubscribe(good)
        bus.publish(Frame(9, 2, 2, PixelFormat.GRAY8, ByteArray(4), 0, null, 0))
        assertEquals(3, got.size)
        assertEquals(listOf("bad"), bus.subscriptions.map { it.name })
    }

    @Test fun fpsMeterOverSlidingWindow() {
        val m = FpsMeter()
        assertEquals(0.0, m.fps(), 0.0)
        for (i in 0..60) m.tick(i * 33_333_333L) // 30 fps for 2 s
        assertEquals(30.0, m.fps(), 1e-6)
        for (i in 1..20) m.tick(2_000_000_000L + i * 66_666_667L) // then 15 fps
        assertEquals(15.0, m.fps(), 0.1)
    }

    @Test fun metaCacheEvictsOldest() {
        val c = FrameMetaCache(capacity = 4)
        for (t in 1L..6L) c.put(FrameMeta(t))
        assertNull(c.get(1)); assertNull(c.get(2))
        assertEquals(FrameMeta(6), c.get(6)); assertEquals(FrameMeta(6), c.latest)
    }

    @Test fun sessionStatsSummarise() {
        val s = SessionStats()
        for (i in 0 until 90) {
            val ts = 1_000_000_000L + i * 33_333_333L
            s.onCaptureResult(ts + 10_000_000L)
            val meta = if (i % 10 == 0) null else FrameMeta(ts, physicalCameraId = if (i < 45) "3" else "2")
            s.onFrame(Frame(ts, 2, 2, PixelFormat.GRAY8, ByteArray(4), 0, meta, ts + 20_000_000L), 1_500_000L)
        }
        val sum = s.summary()
        assertEquals(90L, sum.frames); assertEquals(90L, sum.captureResults)
        assertEquals(81.0 / 90, sum.metaHitRate!!, 1e-9)
        assertEquals(20.0, sum.pipelineLatencyMs.median!!, 1e-9)
        assertEquals(1.5, sum.handleMs.median!!, 1e-9)
        assertEquals(mapOf("2" to 41, "3" to 40), sum.physicalCameraFrames)
        assertEquals(30.0, s.analysisFps(), 1e-6)
        assertEquals(30.0, s.cameraFps(), 1e-6)
    }
}
