package com.motionscout.pipeline

import com.motionscout.bundle.BundleManifest
import com.motionscout.bundle.BundleReader
import com.motionscout.bundle.BundleWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A recorded bundle replays through the same FrameBus, in order, with gyro interleaved by time. */
class ReplaySourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun bundle(): Pair<File, List<Frame>> {
        val frames = (0 until 20).map { i ->
            val ts = 1_000_000_000L + i * 33_333_333L
            Frame(ts, 8, 6, PixelFormat.GRAY8, ByteArray(48) { (it + i).toByte() }, 90, FrameMeta(ts, exposureTimeNs = 10_000_000L), ts + 5_000_000L)
        }
        val gyro = (0 until 400).map { GyroSample(990_000_000L + it * 2_000_000L, it.toFloat(), 0f, 0f) }
        val f = File(tmp.root, "r.zip")
        f.outputStream().use { os ->
            BundleWriter(os, BundleManifest(createdAtUtc = "t", appGitSha = "t", deviceModel = "t", preset = "T", width = 8, height = 6,
                format = PixelFormat.GRAY8, sourceWidth = 8, sourceHeight = 6, zoomRatioRequested = null, cameraTimestampSourceRealtime = true)).use { w ->
                frames.forEach(w::writeFrame); w.finish(gyro)
            }
        }
        return f to frames
    }

    @Test fun replaysFramesInOrderWithGyroBeforeEachFrame() {
        val (file, original) = bundle()
        val bus = FrameBus()
        val events = ArrayList<Any>()
        val seen = ArrayList<Frame>()
        bus.subscribe("test") { seen += it; events += it }
        val other = bus.subscribe("second") { }
        val n = BundleReader(file).use { ReplaySource(it, bus, gyroSink = { g -> events += g }).run() }
        assertEquals(20, n)
        assertEquals(20L, other.frames)
        assertEquals(original.map { it.timestampNs }, seen.map { it.timestampNs })
        original.zip(seen).forEach { (a, b) -> assertArrayEquals(a.data, b.data); assertEquals(a.meta, b.meta) }
        assertEquals(400, events.count { it is GyroSample })
        // Every gyro sample delivered before a frame is no later than that frame's mid-exposure,
        // and every sample up to that instant has been delivered.
        var lastGyro = Long.MIN_VALUE
        var delivered = 0
        for (e in events) {
            if (e is GyroSample) { assertTrue(e.timestampNs > lastGyro); lastGyro = e.timestampNs; delivered++ }
            else if (e is Frame) {
                assertTrue(lastGyro <= e.midExposureNs)
                assertEquals((e.midExposureNs - 990_000_000L) / 2_000_000L + 1, delivered.toLong())
            }
        }
    }

    @Test fun realtimeSleepsRecordedIntervals() {
        val (file, _) = bundle()
        val sleeps = ArrayList<Long>()
        BundleReader(file).use { ReplaySource(it, FrameBus(), realtime = true, sleeper = { ns -> sleeps += ns }).run() }
        assertEquals(19, sleeps.size)
        assertTrue(sleeps.all { it == 33_333_333L })
    }
}
