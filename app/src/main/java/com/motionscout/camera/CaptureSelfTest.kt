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
    data class Result(
        val read: Map<String, String?>, val mismatches: List<String>, val regionSize: String, val regionPixelOk: Boolean, val allPass: Boolean,
        /**
         * D-054: what each back camera allows for the per-object exposure ("<id>" a camera, "<logical>/<physical>" a
         * physical camera behind a logical one: the intersection used while it is active); null: no ranges reported.
         */
        val exposureLimits: Map<String, com.motionscout.capture.SensorLimits?> = emptyMap(),
        /** CONTROL_AE_AVAILABLE_PRIORITY_MODES per back camera (API 36; 0 OFF, 1 sensitivity, 2 exposure-time priority). */
        val aePriorityModes: Map<String, List<Int>?> = emptyMap(),
        /** What a sample plan does with them on the main back camera: 100 px/s, 200 px crop, AE 1/30 s ISO 200. */
        val samplePlan: String? = null,
        /** ExposureTime, FNumber and ISO the app writes, read back from the bytes as the still's are (ExposureControl.readStill). */
        val exposureReadBack: com.motionscout.capture.StillExposure? = null,
    )

    fun run(context: Context): Result {
        val w = 400; val h = 300
        val px = IntArray(w * h) { i -> val x = i % w; val y = i / w; (0xFF shl 24) or ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or 0x40 }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, o); o.toByteArray() }
        bmp.recycle()
        val t = ZonedDateTime.of(2026, 12, 20, 14, 3, 7, 45_000_000, ZoneOffset.ofHours(1))
        val f = ExifFields("SelfTestMake", "Self Test Model", "MotionScout self-test", t, 6, w, h, 9.0, 59, 1.25,
            "0123456789abcdef0123456789abcdef", "MotionScout self-test #1", exposureTimeNs = 13_888_889L, fNumber = 2.6, iso = 475)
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
        // D-054: the exposure fields, read from the bytes the way a still's are (1/72 s, f/2.6, ISO 475)
        val ex = ExposureControl.readStill(out)
        if (ex?.exposureTimeNs == null || kotlin.math.abs(ex.exposureTimeNs - 1e9 / 72) > 1_000) bad += "ExposureTime: ${ex?.exposureTimeNs}"
        if (ex?.fNumber == null || kotlin.math.abs(ex.fNumber - 2.6) > 1e-6) bad += "FNumber: ${ex?.fNumber}"
        if (ex?.iso != 475) bad += "ISO: ${ex?.iso}"
        val (limits, prio, sample) = exposureCameras(context)
        // BitmapRegionDecoder: the region x 100…200, y 50…250 of the gradient; its middle pixel's red ≈ 150·255/400
        val dec = BitmapRegionDecoder.newInstance(out, 0, out.size)
        val region = try { dec.decodeRegion(Rect(100, 50, 200, 250), null) } finally { dec.recycle() }
        val size = "${region?.width}x${region?.height}"
        val mid = region?.get(50, 100)
        val pixelOk = mid != null && kotlin.math.abs(((mid shr 16) and 0xFF) - 150 * 255 / w) <= 6 && kotlin.math.abs(((mid shr 8) and 0xFF) - 150 * 255 / h) <= 6
        region?.recycle()
        return Result(read, bad, size, pixelOk, bad.isEmpty() && size == "100x200" && pixelOk, limits, prio, sample, ex)
    }

    /** D-054: the exposure limits of every back camera and of the physical cameras behind each logical one. */
    private fun exposureCameras(context: Context): Triple<Map<String, com.motionscout.capture.SensorLimits?>, Map<String, List<Int>?>, String?> {
        val cm = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val limits = LinkedHashMap<String, com.motionscout.capture.SensorLimits?>()
        val prio = LinkedHashMap<String, List<Int>?>()
        var sample: String? = null
        for (id in cm.cameraIdList) {
            val c = cm.getCameraCharacteristics(id)
            if (c[android.hardware.camera2.CameraCharacteristics.LENS_FACING] != android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) continue
            val l = ExposureControl.limits(c, null)
            limits[id] = l; prio[id] = ExposureControl.aePriorityModes(c)?.toList()
            for (pid in c.physicalCameraIds) limits["$id/$pid"] = runCatching { ExposureControl.limits(c, cm.getCameraCharacteristics(pid)) }.getOrNull()
            if (sample == null && l != null) sample = com.motionscout.capture.ExposurePlanner.plan(100.0, 200.0, null, 33_333_333L, 200, l)
                .let { p -> "camera $id: ${p.describe()}, ${p.reason}" + (p.limitedBy?.let { ", $it" } ?: "") }
        }
        return Triple(limits, prio, sample)
    }
}
