package com.motionscout.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import androidx.core.graphics.get
import com.motionscout.capture.ExifFields
import com.motionscout.capture.ExifWriter
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Phase 6 on-device check (D-049, Probe → capture): the app's EXIF, spliced into a JPEG the phone's own encoder made,
 * read back by the platform's android.media.ExifInterface; and BitmapRegionDecoder cutting a known region. Writes only
 * to the app's cache (nothing in Pictures/). The platform reader is deliberate (review pass, D-049): it is what the
 * phone's own apps read; the unit tests already check the bytes with an independent reader (metadata-extractor).
 */
@android.annotation.SuppressLint("ExifInterface")
object CaptureSelfTest {
    @Serializable
    data class Result(val read: Map<String, String?>, val mismatches: List<String>, val regionSize: String, val regionPixelOk: Boolean, val allPass: Boolean)

    fun run(context: Context): Result {
        val w = 400; val h = 300
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; (0xFF shl 24) or ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or 0x40 }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, o); o.toByteArray() }
        bmp.recycle()
        val t = ZonedDateTime.of(2026, 12, 20, 14, 3, 7, 45_000_000, ZoneOffset.ofHours(1))
        val f = ExifFields("SelfTestMake", "Self Test Model", "MotionScout self-test", t, 6, w, h, 9.0, 59, 1.25,
            "0123456789abcdef0123456789abcdef", "MotionScout self-test #1")
        val out = ExifWriter.replaceExif(jpeg, ExifWriter.app1(f))
        val file = File(context.cacheDir, "capture_selftest.jpg").apply { writeBytes(out) }
        val e = ExifInterface(file.absolutePath)
        val tags = listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_SOFTWARE, ExifInterface.TAG_ORIENTATION,
            ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_DIGITAL_ZOOM_RATIO, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_IMAGE_UNIQUE_ID, ExifInterface.TAG_PIXEL_X_DIMENSION, ExifInterface.TAG_PIXEL_Y_DIMENSION, ExifInterface.TAG_IMAGE_DESCRIPTION)
        val read = tags.associateWith { e.getAttribute(it) }
        val bad = ArrayList<String>()
        fun check(name: String, ok: Boolean) { if (!ok) bad += "$name: ${read[name]}" }
        check(ExifInterface.TAG_MAKE, read[ExifInterface.TAG_MAKE] == "SelfTestMake")
        check(ExifInterface.TAG_ORIENTATION, e.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) == ExifInterface.ORIENTATION_ROTATE_90)
        check(ExifInterface.TAG_DATETIME_ORIGINAL, read[ExifInterface.TAG_DATETIME_ORIGINAL] == "2026:12:20 14:03:07")
        check(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, read[ExifInterface.TAG_SUBSEC_TIME_ORIGINAL] == "045")
        check(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, read[ExifInterface.TAG_OFFSET_TIME_ORIGINAL] == "+01:00")
        check(ExifInterface.TAG_FOCAL_LENGTH, kotlin.math.abs(e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0) - 9.0) < 1e-6)
        check(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, kotlin.math.abs(e.getAttributeDouble(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, 0.0) - 1.25) < 1e-6)
        check(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0) == 59)
        check(ExifInterface.TAG_IMAGE_UNIQUE_ID, read[ExifInterface.TAG_IMAGE_UNIQUE_ID] == f.uniqueId)
        check(ExifInterface.TAG_PIXEL_X_DIMENSION, e.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0) == w)
        file.delete()
        // BitmapRegionDecoder: the region x 100…200, y 50…250 of the gradient; its middle pixel's red ≈ 150·255/400
        val dec = BitmapRegionDecoder.newInstance(out, 0, out.size)
        val region = try { dec.decodeRegion(Rect(100, 50, 200, 250), null) } finally { dec.recycle() }
        val size = "${region?.width}x${region?.height}"
        val mid = region?.get(50, 100)
        val pixelOk = mid != null && kotlin.math.abs(((mid shr 16) and 0xFF) - 150 * 255 / w) <= 6 && kotlin.math.abs(((mid shr 8) and 0xFF) - 150 * 255 / h) <= 6
        region?.recycle()
        return Result(read, bad, size, pixelOk, bad.isEmpty() && size == "100x200" && pixelOk)
    }
}
