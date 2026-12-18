package com.motionscout.pipeline

import com.motionscout.bundle.BundleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Mark's first real clip from the POCO F7 Ultra (Phase 1 device check), images removed for privacy.
 * Proves the on-device recorder output: timing, capture metadata and gyro alignment on real data.
 */
class PhoneClipTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/phone").exists() }
    private val clip = File(root, "testdata/phone/phase1_clip_no_images.zip")

    @Test fun recordedOnTheSurveyLensAt30FpsWithoutDrops() {
        BundleReader(clip).use { r ->
            val m = r.manifest
            assertEquals("Xiaomi 24122RKC7G", m.deviceModel)
            assertEquals(301, m.frameCount); assertEquals(0, m.droppedFrames)
            assertEquals(640, m.sourceWidth); assertEquals(480, m.sourceHeight)
            assertTrue(m.cameraTimestampSourceRealtime)
            val frames = r.frames().toList()
            assertEquals(301, frames.size)
            frames.zipWithNext().forEach { (a, b) -> assertEquals(33.333, (b.timestampNs - a.timestampNs) / 1e6, 0.01) }
            assertTrue(frames.all { it.rotationDegrees == 90 })
            val metas = frames.map { assertNotNull(it.meta); it.meta!! }
            assertTrue(metas.all { it.sensorTimestampNs == frames[metas.indexOf(it)].timestampNs })
            assertTrue(metas.all { it.zoomRatio == 0.6f && it.physicalCameraId == "3" && it.focalLengthMm == 1.86f })
            assertTrue(metas.all { it.frameDurationNs == 33_333_333L })
        }
    }

    @Test fun realGyroCoversAndAlignsWithEveryFrame() {
        BundleReader(clip).use { r ->
            val gyro = r.gyro()
            assertEquals(r.manifest.gyroCount, gyro.size)
            val rate = (gyro.size - 1) / ((gyro.last().timestampNs - gyro.first().timestampNs) / 1e9)
            assertEquals(469.0, rate, 5.0) // Phase 0 measured 469 Hz (lsm6dsv)
            val align = GyroAlignment(gyro)
            val frames = r.frames().toList()
            // Every frame's mid-exposure has a gyro rate, and every inter-frame rotation can be integrated.
            assertTrue(frames.all { align.rateAt(it.midExposureNs) != null })
            val angles = frames.zipWithNext().map { (a, b) -> align.integrate(a.midExposureNs, b.midExposureNs)!! }
            // Hand-held walking: rotation per frame is small but non-zero (sanity bounds, not a tuning target).
            val mags = angles.map { sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) }
            assertTrue(mags.all { it < 0.1 })              // < 5.7 degrees per 33 ms
            assertTrue(mags.sorted()[mags.size / 2] > 1e-4) // the phone was moving
            // Integrating frame by frame equals integrating the whole span (no gaps between intervals).
            val whole = align.integrate(frames.first().midExposureNs, frames.last().midExposureNs)!!
            for (k in 0..2) assertEquals(whole[k], angles.sumOf { it[k] }, 1e-9 + abs(whole[k]) * 1e-9)
        }
    }
}
