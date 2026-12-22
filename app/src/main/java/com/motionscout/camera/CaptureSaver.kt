package com.motionscout.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import com.motionscout.capture.CaptureJob
import com.motionscout.capture.CaptureNames
import com.motionscout.capture.CaptureOutputs
import com.motionscout.capture.CaptureRecord
import com.motionscout.capture.CaptureSidecar
import com.motionscout.capture.ExifWriter
import com.motionscout.capture.StillLens
import com.motionscout.probe.ProbeJson
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Phase 6 tasks 5–6 (D-049), on its own thread: the crop (BitmapRegionDecoder reads only that region of the JPEG),
 * turned upright and upscaled only below the minimum size, JPEG 98 with the app's EXIF; the full still (setting,
 * default on) keeps the camera's JPEG bytes, its EXIF replaced by the app's (orientation tag instead of re-encoding);
 * both in Pictures/MotionScout via MediaStore (no storage permission needed for the app's own files on Android 10+).
 * The JSON sidecar goes to Download/MotionScout/captures (MediaStore keeps non-image files out of Pictures/).
 */
class CaptureSaver(
    private val context: Context,
    private val lensFor: (CaptureJob) -> StillLens,
    private val sensorAspect: Double,
    private val software: String,
    private val appVersion: String,
    private val gitSha: String,
    private val onSaved: (CaptureRecord) -> Unit,
) {
    @Volatile var saveFull = true
    /** Phase 9 (D-052): the phone's recent position for the photos' EXIF; null (the default): no GPS is written. */
    @Volatile var location: (() -> com.motionscout.capture.GpsFix?)? = null
    private val exec: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "capture-save") }

    fun enqueue(job: CaptureJob) { exec.execute { onSaved(save(sharpest(job))) } }

    /** D-060: of the stills of one attempt, the one in which the object is sharpest (compared at the same, reduced size). */
    private fun sharpest(job: CaptureJob): CaptureJob {
        if (job.others.isEmpty()) return job
        val all = listOf(job) + job.others
        val scores = all.map { j -> runCatching { sharpness(j) }.getOrElse { e -> com.motionscout.perf.AppLog.e("CAPTURE", "sharpness: ${e.javaClass.simpleName}: ${e.message}"); 0.0 } }
        val i = com.motionscout.capture.Sharpness.best(scores)
        return all[i].chosen(i, scores)
    }

    private fun sharpness(j: CaptureJob): Double {
        val p = com.motionscout.capture.CropPlanner.plan(j.boxInStill, j.still.width, j.still.height, j.still.rotationDegrees, margin = 0.0)
        val dec = BitmapRegionDecoder.newInstance(j.still.jpeg, 0, j.still.jpeg.size)
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(p.width, p.height) / COMPARE_LONG_SIDE)) }
        val b = try { dec.decodeRegion(Rect(p.left, p.top, p.right, p.bottom), opts) } finally { dec.recycle() } ?: return 0.0
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val w = b.width; val h = b.height; b.recycle()
        for (k in px.indices) { val c = px[k]; px[k] = (77 * (c shr 16 and 255) + 151 * (c shr 8 and 255) + 28 * (c and 255)) shr 8 }
        return com.motionscout.capture.Sharpness.of(px, w, h)
    }
    fun shutdown() = exec.shutdown()

    private fun save(job: CaptureJob): CaptureRecord {
        val t0 = System.nanoTime()
        // The still's sensor timestamp is on the boot-time clock (timestampRealtime in the profile): turn it into wall time.
        // Review pass (D-049): a timestamp that is not (in the future, or over a minute old for a still saved at once)
        // means another clock source; the save time is used then.
        val age = SystemClock.elapsedRealtimeNanos() - job.still.timestampNs
        val nowMs = System.currentTimeMillis()
        val wallMs = if (age in 0..MAX_STILL_AGE_NS) nowMs - age / 1_000_000 else nowMs
        val time = ZonedDateTime.ofInstant(Instant.ofEpochMilli(wallMs), ZoneId.systemDefault())
        val lens = lensFor(job)
        val out = try {
            CaptureOutputs.of(job, sensorAspect, lens, time, android.os.Build.MANUFACTURER, android.os.Build.MODEL, software, appVersion, gitSha, saveFull && !job.sharedStill)
        } catch (e: Exception) {
            return CaptureRecord("?", job.trackId, null, null, null, job.frame.zoom, job.frame.lensId, null, null, null, emptyList(), ms(t0), "plan: ${e.message}")
        }
        val gps = location?.let { l -> runCatching { l() }.getOrNull() }
        var crop: Uri? = null; var full: Uri? = null; var side: Uri? = null
        val error = try {
            crop = insertImage(CaptureNames.crop(out.base), cropJpeg(job, out, gps), wallMs)
            // D-060: a photo cut from a still taken for another object: that one saves the full picture
            if (saveFull && !job.sharedStill) full = insertImage(CaptureNames.full(out.base), ExifWriter.replaceExif(job.still.jpeg, ExifWriter.app1(out.fullExif.copy(gps = gps))), wallMs)
            side = insertDownload(CaptureNames.sidecar(out.base), ProbeJson.encodeToString(CaptureSidecar.serializer(), out.sidecar).toByteArray())
            null
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.message}"
        }
        val p = out.crop
        return CaptureRecord(out.base, job.trackId, out.sidecar.cls, out.sidecar.distanceM, out.sidecar.distanceSigmaM, job.frame.zoom,
            out.sidecar.physicalCameraId, crop?.toString(), full?.toString(), side?.toString(), listOf(p.left, p.top, p.right, p.bottom), ms(t0), error)
    }

    private fun cropJpeg(job: CaptureJob, out: CaptureOutputs, gps: com.motionscout.capture.GpsFix?): ByteArray {
        val p = out.crop
        val dec = BitmapRegionDecoder.newInstance(job.still.jpeg, 0, job.still.jpeg.size)
        val region = try { dec.decodeRegion(Rect(p.left, p.top, p.right, p.bottom), null) } finally { dec.recycle() }
            ?: error("decodeRegion returned null")
        val m = Matrix().apply {
            postRotate(job.still.rotationDegrees.toFloat())
            if (p.upscale > 1.0) postScale(p.upscale.toFloat(), p.upscale.toFloat())
        }
        val upright = Bitmap.createBitmap(region, 0, 0, region.width, region.height, m, true)
        val bytes = ByteArrayOutputStream().use { o -> upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, o); o.toByteArray() }
        // the crop's EXIF with the size the bitmap really has (rounding of the scale)
        val w = upright.width; val h = upright.height
        if (upright !== region) upright.recycle()
        region.recycle()
        return ExifWriter.replaceExif(bytes, ExifWriter.app1(out.cropExif.copy(width = w, height = h, gps = gps)))
    }

    private fun insertImage(name: String, bytes: ByteArray, takenMs: Long): Uri {
        val r = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureNames.PHOTO_DIR)
            put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) { "MediaStore insert failed: $name" }
        try {
            requireNotNull(r.openOutputStream(uri)) { "no output stream for $name" }.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null); throw e
        }
        return uri
    }

    private fun insertDownload(name: String, bytes: ByteArray): Uri {
        val r = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureNames.SIDECAR_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1) // review pass: like the photos, no half-written file is visible
        }
        val uri = requireNotNull(r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "MediaStore insert failed: $name" }
        try {
            requireNotNull(r.openOutputStream(uri)) { "no output stream for $name" }.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null); throw e
        }
        return uri
    }

    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1e6

    companion object {
        /** The crop is cut from a JPEG and compressed again: 98 keeps that second loss out of sight (95 before D-060). */
        const val JPEG_QUALITY = 98
        /** Longer side (px) at which the stills of a burst are compared. */
        const val COMPARE_LONG_SIDE = 640
        const val MAX_STILL_AGE_NS = 60_000_000_000L
    }
}
