package com.motionscout.bundle

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.GyroSample
import com.motionscout.pipeline.PixelFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Replay bundle write → read round-trip is lossless (Phase 1 proof). */
class ClipBundleTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun header(w: Int, h: Int, fmt: PixelFormat) = BundleManifest(
        createdAtUtc = "2026-12-18T00:00:00Z", appGitSha = "test", deviceModel = "JVM", preset = "TEST",
        width = w, height = h, format = fmt, sourceWidth = 640, sourceHeight = 480, zoomRatioRequested = 0.6f,
        cameraTimestampSourceRealtime = true,
    )

    private fun frames(w: Int, h: Int, fmt: PixelFormat, n: Int, rnd: Random): List<Frame> = (0 until n).map { i ->
        val ts = 9_000_000_000_000L + i * 33_333_333L + rnd.nextLong(-50_000, 50_000)
        val meta = when (i % 3) {
            0 -> null // capture result missing for this frame
            1 -> FrameMeta(ts) // all optional fields null
            else -> FrameMeta(
                ts, frameNumber = 100L + i, zoomRatio = 0.6f, physicalCameraId = "3", focalLengthMm = Float.MIN_VALUE,
                focusDistanceDiopters = Float.MAX_VALUE, exposureTimeNs = Long.MAX_VALUE, sensitivityIso = Int.MIN_VALUE,
                frameDurationNs = 33_333_333L,
            )
        }
        Frame(ts, w, h, fmt, rnd.nextBytes(fmt.byteCount(w, h)), listOf(0, 90, 180, 270)[i % 4], meta, ts + 12_000_000L + i)
    }

    private fun gyro(n: Int, rnd: Random) = (0 until n).map { i ->
        val v = when (i) { 0 -> -0f; 1 -> Float.MIN_VALUE; 2 -> Float.MAX_VALUE; 3 -> -Float.MAX_VALUE; else -> rnd.nextFloat() * 20 - 10 }
        GyroSample(9_000_000_000_000L + i * 2_132_196L, v, rnd.nextFloat(), -v)
    }

    private fun roundTrip(w: Int, h: Int, fmt: PixelFormat, n: Int, seed: Int) {
        val rnd = Random(seed)
        val fs = frames(w, h, fmt, n, rnd)
        val gs = gyro(n * 16, rnd)
        val acc = if (seed % 2 == 0) emptyList() else gyro(n * 3, rnd) // accelerometer (same layout), absent in some bundles
        val file = File(tmp.root, "clip_$fmt.zip")
        val written = file.outputStream().use { os ->
            BundleWriter(os, header(w, h, fmt)).use { bw -> fs.forEach(bw::writeFrame); bw.finish(gs, droppedFrames = 3, notes = "röund trip ✓", accel = acc) }
        }
        BundleReader(file).use { r ->
            assertEquals(written, r.manifest)
            assertEquals(n, r.manifest.frameCount)
            assertEquals(gs.size, r.manifest.gyroCount)
            assertEquals(acc, r.accel()) // D-043
            assertEquals(gs, r.gyro())
            assertEquals(fs.first().timestampNs, r.manifest.firstTimestampNs)
            assertEquals(fs.last().timestampNs, r.manifest.lastTimestampNs)
            assertEquals(3, r.manifest.droppedFrames)
            assertEquals("röund trip ✓", r.manifest.notes)
            val back = r.frames().toList()
            assertEquals(n, back.size)
            for ((a, b) in fs.zip(back)) {
                assertEquals(a.timestampNs, b.timestampNs)
                assertEquals(a.arrivalNs, b.arrivalNs)
                assertEquals(a.rotationDegrees, b.rotationDegrees)
                assertEquals(a.width, b.width); assertEquals(a.height, b.height); assertEquals(a.format, b.format)
                assertArrayEquals(a.data, b.data)
                assertEquals(a.meta, b.meta)
            }
            val gb = r.gyro()
            assertEquals(gs.size, gb.size)
            for ((a, b) in gs.zip(gb)) {
                assertEquals(a.timestampNs, b.timestampNs)
                // Bit-exact, including -0f.
                assertEquals(a.x.toRawBits(), b.x.toRawBits()); assertEquals(a.y.toRawBits(), b.y.toRawBits()); assertEquals(a.z.toRawBits(), b.z.toRawBits())
            }
        }
    }

    @Test fun gray8RoundTripIsLossless() = roundTrip(320, 240, PixelFormat.GRAY8, 30, seed = 1)

    @Test fun i420RoundTripIsLossless() = roundTrip(640, 480, PixelFormat.I420, 12, seed = 2)

    @Test fun emptyClipRoundTrips() {
        val file = File(tmp.root, "empty.zip")
        file.outputStream().use { os -> BundleWriter(os, header(4, 4, PixelFormat.GRAY8)).use { it.finish(emptyList()) } }
        BundleReader(file).use { r ->
            assertEquals(0, r.manifest.frameCount)
            assertEquals(null, r.manifest.firstTimestampNs)
            assertEquals(0, r.frames().count())
            assertEquals(0, r.gyro().size)
        }
    }

    @Test fun rejectsMismatchedFrame() {
        BundleWriter(File(tmp.root, "x.zip").outputStream(), header(4, 4, PixelFormat.GRAY8)).use { w ->
            assertThrows(IllegalArgumentException::class.java) { w.writeFrame(Frame(1, 4, 4, PixelFormat.I420, ByteArray(24), 0, null, 0)) }
        }
    }

    @Test fun rejectsUnknownVersion() {
        val file = File(tmp.root, "v.zip")
        file.outputStream().use { os -> BundleWriter(os, header(4, 4, PixelFormat.GRAY8).copy(version = 99)).use { it.finish(emptyList()) } }
        assertThrows(IllegalArgumentException::class.java) { BundleReader(file) }
    }
}
