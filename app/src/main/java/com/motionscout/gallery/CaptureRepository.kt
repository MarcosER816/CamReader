package com.motionscout.gallery

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.core.net.toUri
import com.motionscout.capture.CaptureNames

/** Phase 9 (D-052): the gallery screen's data: list, delete and share the saved captures. */
interface CaptureRepository {
    /** Every capture, newest first. Blocking (MediaStore queries): call it off the main thread. */
    fun list(): List<CaptureItem>
    /** Deletes every file of [item]; returns null, or what failed. Blocking. */
    fun delete(item: CaptureItem): String?
    /** A small picture of [file]; null if none. Blocking. */
    fun thumbnail(file: SavedFile, sizePx: Int): Bitmap?
    /** [file] itself, upright, its longer side at most [maxPx] pixels; null if it cannot be read. Blocking. */
    fun picture(file: SavedFile, maxPx: Int): Bitmap?
    /** The newest photo, without reading any sidecar (for the camera screen's button). Blocking. */
    fun latest(): SavedFile?
    /** Opens the share sheet for the photos and sidecars of [items] (the user picks where they go; the app sends nothing). */
    fun share(items: List<CaptureItem>)
}

/**
 * The captures in MediaStore: photos in Pictures/MotionScout, sidecars in Download/MotionScout/captures. Without a
 * media permission the app sees only the files it wrote itself (scoped storage), which are exactly its captures; files
 * written by an earlier install of the app are not listed (RESEARCH "Phase 9").
 */
class MediaStoreCaptures(private val context: Context) : CaptureRepository {
    override fun list(): List<CaptureItem> {
        val photos = query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, CaptureNames.PHOTO_DIR)
        val sidecars = query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, CaptureNames.SIDECAR_DIR)
        return CaptureIndex.build(photos, sidecars) { f ->
            if (f.bytes > MAX_SIDECAR_BYTES) null
            else context.contentResolver.openInputStream(f.uri.toUri())?.use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }

    private fun query(collection: Uri, dir: String): List<SavedFile> {
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        // The exact folder, not its sub-folders; the platform stores RELATIVE_PATH with a trailing '/' (both forms asked
        // for, so the query does not depend on that).
        val out = ArrayList<SavedFile>()
        context.contentResolver.query(collection, cols, "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?)", arrayOf("$dir/", dir), null)?.use { c ->
            val id = c.getColumnIndexOrThrow(cols[0]); val name = c.getColumnIndexOrThrow(cols[1])
            val size = c.getColumnIndexOrThrow(cols[2]); val date = c.getColumnIndexOrThrow(cols[3])
            while (c.moveToNext()) {
                val n = c.getString(name) ?: continue
                out += SavedFile(n, ContentUris.withAppendedId(collection, c.getLong(id)).toString(), c.getLong(size), c.getLong(date) * 1000)
            }
        }
        return out
    }

    override fun delete(item: CaptureItem): String? {
        val failed = item.files.mapNotNull { f ->
            try {
                if (context.contentResolver.delete(f.uri.toUri(), null, null) > 0) null else "${f.name}: not found"
            } catch (e: SecurityException) {
                "${f.name}: ${e.message}"
            }
        }
        return failed.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    override fun thumbnail(file: SavedFile, sizePx: Int): Bitmap? =
        runCatching { context.contentResolver.loadThumbnail(file.uri.toUri(), Size(sizePx, sizePx), null) }.getOrNull()

    override fun picture(file: SavedFile, maxPx: Int): Bitmap? = runCatching {
        // ImageDecoder turns the picture upright by its EXIF orientation.
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, file.uri.toUri())) { d, info, _ ->
            val long = maxOf(info.size.width, info.size.height)
            if (long > maxPx) d.setTargetSize((info.size.width.toLong() * maxPx / long).toInt().coerceAtLeast(1), (info.size.height.toLong() * maxPx / long).toInt().coerceAtLeast(1))
        }
    }.getOrNull()

    override fun latest(): SavedFile? = CaptureIndex.latest(query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, CaptureNames.PHOTO_DIR))

    override fun share(items: List<CaptureItem>) {
        val uris = ArrayList(items.flatMap { it.files }.map { it.uri.toUri() })
        if (uris.isEmpty()) return
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = if (items.any { it.sidecar != null }) "*/*" else "image/jpeg"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, if (items.size == 1) "Share ${items[0].base}" else "Share ${items.size} photos").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private companion object { const val MAX_SIDECAR_BYTES = 1_000_000L }
}
