package com.motionscout.camera

import com.motionscout.capture.ExifFields
import com.motionscout.capture.ExifWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.time.ZonedDateTime
import javax.imageio.ImageIO

/**
 * D-054: the still's exposure is read from its JPEG bytes with the platform's android.media.ExifInterface (Robolectric's
 * android-all for SDK 36), the reader the phone uses: ExposureTime, FNumber and ISO (tag 0x8827, ISOSpeedRatings to
 * the platform). The JPEG carries EXIF written by ExifWriter, as a camera JPEG carries the HAL's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExposureControlTest {
    private fun jpeg(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
    private val time = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, ZoneOffset.UTC)
    private fun fields(ns: Long?, f: Double?, iso: Int?) =
        ExifFields("M", "P", "S", time, 1, 32, 24, 9.0, null, null, null, null, exposureTimeNs = ns, fNumber = f, iso = iso)

    @Test fun readsTheStillsExposure() {
        for ((ns, expected) in listOf(13_888_889L to 13_888_889L, 2_000_000L to 2_000_000L, 600_000_000L to 600_000_000L)) {
            val e = ExposureControl.readStill(ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields(ns, 2.6, 475))))!!
            println("written $ns ns → read $e")
            // 1/72 s is written as 1/72 (0.0008 % off 13 888 889 ns); the read-back is within 0.1 %
            assertEquals(expected.toDouble(), e.exposureTimeNs!!.toDouble(), 1e-3 * expected)
            assertEquals(2.6, e.fNumber!!, 1e-6)
            assertEquals(475, e.iso)
        }
        // only some fields, or none
        val part = ExposureControl.readStill(ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields(null, null, 800))))!!
        assertNull(part.exposureTimeNs); assertNull(part.fNumber); assertEquals(800, part.iso)
        assertNull(ExposureControl.readStill(ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields(null, null, null)))))
        assertNull(ExposureControl.readStill(jpeg()))
        assertNull("not a JPEG", ExposureControl.readStill(ByteArray(10)))
    }
}
