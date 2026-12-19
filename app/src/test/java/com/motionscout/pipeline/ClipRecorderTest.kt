package com.motionscout.pipeline

import com.motionscout.bundle.BundleManifest
import com.motionscout.bundle.BundleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClipRecorderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val header = BundleManifest(
        createdAtUtc = "t", appGitSha = "t", deviceModel = "t", preset = "COMPACT", width = 4, height = 4, format = PixelFormat.GRAY8,
        sourceWidth = 8, sourceHeight = 8, zoomRatioRequested = 0.6f, cameraTimestampSourceRealtime = true,
    )

    private fun frame(i: Int, meta: Boolean = true): Frame {
        val ts = 2_000_000_000L + i * 33_333_333L
        return Frame(ts, 8, 8, PixelFormat.I420, ByteArray(96) { i.toByte() }, 90, if (meta) FrameMeta(ts) else null, ts + 1)
    }

    private fun record(rec: ClipRecorder, file: File, seconds: Double, feed: (ClipRecorder) -> Unit): ClipResult {
        val done = CountDownLatch(1)
        var result: ClipResult? = null
        assertTrue(rec.start(file, header, ClipPreset.COMPACT, (seconds * 1e9).toLong()) { result = it; done.countDown() })
        assertTrue(rec.isRecording)
        feed(rec)
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return requireNotNull(result)
    }

    @Test fun recordsExactDurationAndGyroWindow() {
        val gyro = GyroBuffer()
        // Gyro from 1.9 s to 3.2 s at 500 Hz.
        for (k in 0..650) gyro.add(GyroSample(1_900_000_000L + k * 2_000_000L, k.toFloat(), 0f, 0f))
        val rec = ClipRecorder(gyro, metaResolver = { ts -> FrameMeta(ts, physicalCameraId = "late") })
        val file = File(tmp.root, "c.zip")
        val r = record(rec, file, 1.0) { for (i in 0 until 60) it.onFrame(frame(i, meta = i % 2 == 0)) }
        assertEquals(null, r.error)
        assertFalse(rec.isRecording)
        BundleReader(file).use { b ->
            // Frames with ts - first < 1 s: i * 33_333_333 < 1e9 -> i = 0..30.
            assertEquals(31, b.manifest.frameCount)
            assertEquals(0, b.manifest.droppedFrames)
            val fs = b.frames().toList()
            assertEquals(4, fs[0].width); assertEquals(PixelFormat.GRAY8, fs[0].format)
            assertEquals(2_000_000_000L + 30 * 33_333_333L, fs.last().timestampNs)
            // A frame published before its capture result gets the metadata at write time.
            assertEquals("late", fs[1].meta?.physicalCameraId); assertEquals(null, fs[0].meta?.physicalCameraId)
            val g = b.gyro()
            assertTrue(g.first().timestampNs >= 2_000_000_000L - 50_000_000L)
            assertTrue(g.first().timestampNs < 2_000_000_000L - 48_000_000L)
            assertTrue(g.last().timestampNs <= fs.last().midExposureNs + 50_000_000L)
            assertTrue(g.last().timestampNs > fs.last().midExposureNs + 48_000_000L)
        }
        // A second clip can start after the first finished.
        val r2 = record(rec, File(tmp.root, "d.zip"), 0.1) { for (i in 0 until 10) it.onFrame(frame(i)) }
        assertEquals(4, r2.manifest!!.frameCount) // i = 0..3 (99.99 ms < 100 ms)
    }

    @Test fun dropsWhenWriterQueueIsFullAndStopKeepsFrames() {
        val rec = ClipRecorder(GyroBuffer(), queueCapacity = 0)
        val r = record(rec, File(tmp.root, "e.zip"), 10.0) { for (i in 0 until 5) it.onFrame(frame(i)); it.stop() }
        assertEquals(0, r.manifest!!.frameCount)
        assertEquals(5, r.manifest.droppedFrames)
        val rec2 = ClipRecorder(GyroBuffer())
        val r2 = record(rec2, File(tmp.root, "f.zip"), 10.0) { for (i in 0 until 5) it.onFrame(frame(i)); it.stop() }
        assertEquals(5, r2.manifest!!.frameCount)
        assertEquals(0, r2.manifest.gyroCount)
    }

    /** D-043: the quarter-size preset, with the accelerometer from 2 s before the first frame (the walk detector's window). */
    @Test fun smallPresetRecordsAccelerometer() {
        val acc = GyroBuffer()
        for (k in 0..400) acc.add(GyroSample(k * 10_000_000L, 0f, 9.81f, 0f)) // 0 to 4 s at 100 Hz
        val rec = ClipRecorder(GyroBuffer(), accel = acc)
        val done = CountDownLatch(1); var result: ClipResult? = null
        val file = File(tmp.root, "s.zip")
        assertTrue(rec.start(file, header.copy(width = 2, height = 2, format = PixelFormat.GRAY8), ClipPreset.SMALL, 500_000_000L) { result = it; done.countDown() })
        for (i in 0 until 20) rec.onFrame(frame(i))
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(null, result!!.error)
        BundleReader(file).use { b ->
            val f = b.frames().first()
            assertEquals(2, f.width); assertEquals(2, f.height); assertEquals(PixelFormat.GRAY8, f.format)
            val a = b.accel()
            assertEquals(b.manifest.accelCount, a.size)
            assertEquals(0L, a.first().timestampNs) // 2 s before the first frame (at 2 s), clipped to what the buffer has
            assertTrue(a.last().timestampNs <= b.frames().last().midExposureNs + 50_000_000L)
        }
        assertEquals(ClipPreset.COMPACT, ClipPreset.SMALL.next()); assertEquals(ClipPreset.SMALL, ClipPreset.FULL.next())
    }

    @Test fun refusesSecondConcurrentRecording() {
        val rec = ClipRecorder(GyroBuffer())
        val done = CountDownLatch(1)
        assertTrue(rec.start(File(tmp.root, "g.zip"), header, ClipPreset.COMPACT, 1_000_000_000L) { done.countDown() })
        assertFalse(rec.start(File(tmp.root, "h.zip"), header, ClipPreset.COMPACT, 1_000_000_000L) { })
        rec.stop()
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }
}
