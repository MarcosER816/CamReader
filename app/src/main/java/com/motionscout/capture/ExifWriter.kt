package com.motionscout.capture

import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/**
 * What the app writes into a saved photo's EXIF (Phase 6 task 6, D-049). GPS is not written: the app has no location
 * permission (Phase 9's setting adds it).
 */
data class ExifFields(
    val make: String,
    val model: String,
    val software: String,
    /** Local time of the capture, with its UTC offset (DateTimeOriginal, SubSecTimeOriginal, OffsetTimeOriginal). */
    val time: ZonedDateTime,
    /** EXIF orientation: 1 upright, 6 rotate 90° clockwise to view, 3 rotate 180°, 8 rotate 270° clockwise. */
    val orientation: Int,
    val width: Int,
    val height: Int,
    /** The physical lens's focal length (mm). */
    val focalLengthMm: Double?,
    /** 35 mm-equivalent focal length of this image's field of view (mm, rounded). */
    val focalLength35mm: Int?,
    /** Magnification beyond the lens's own field of view (camera digital zoom × the crop's virtual zoom); 1 = none. */
    val digitalZoomRatio: Double?,
    /** 32 hex characters (128 bits). */
    val uniqueId: String?,
    /** One ASCII line: class, track, distance, zoom. */
    val description: String?,
)

/**
 * A minimal EXIF writer (pure Kotlin, so the JVM tests check the exact bytes the phone writes): a little-endian TIFF
 * structure with IFD0 and the Exif IFD, in an APP1 segment. Tag numbers and types as the AndroidX ExifInterface
 * reference lists them (RESEARCH "Phase 6"); the tests read the result back with an independent reader
 * (metadata-extractor) and the on-device self-test with the platform's android.media.ExifInterface.
 */
object ExifWriter {
    private const val BYTE_ASCII = 2
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val UNDEFINED = 7

    private class Entry(val tag: Int, val type: Int, val count: Int, val value: ByteArray)

    fun orientationFor(rotationDegrees: Int): Int = when ((rotationDegrees % 360 + 360) % 360) {
        0 -> 1; 90 -> 6; 180 -> 3; 270 -> 8
        else -> throw IllegalArgumentException("rotation $rotationDegrees")
    }

    /** The APP1 segment (marker FFE1, length, "Exif\0\0", TIFF) for [f]. */
    fun app1(f: ExifFields): ByteArray {
        val tiff = tiff(f)
        val len = tiff.size + 2 + 6
        require(len <= 0xFFFF) { "EXIF too large: $len bytes" }
        return ByteArrayOutputStream().apply {
            write(0xFF); write(0xE1); write(len ushr 8); write(len and 0xFF)
            write("Exif".toByteArray(Charsets.US_ASCII)); write(0); write(0)
            write(tiff)
        }.toByteArray()
    }

    internal fun tiff(f: ExifFields): ByteArray {
        val dt = f.time.format(DATE)
        val ifd0 = mutableListOf(
            ascii(0x010F, f.make), ascii(0x0110, f.model), short(0x0112, f.orientation),
            ascii(0x0131, f.software), ascii(0x0132, dt),
        )
        f.description?.let { ifd0 += ascii(0x010E, it) }
        val exif = mutableListOf(
            Entry(0x9000, UNDEFINED, 4, "0232".toByteArray(Charsets.US_ASCII)),
            ascii(0x9003, dt),
            ascii(0x9011, f.time.format(OFFSET)),
            ascii(0x9291, String.format(Locale.US, "%03d", f.time.nano / 1_000_000)),
            short(0xA001, 1), // sRGB
            short(0xA002, f.width), short(0xA003, f.height),
        )
        f.focalLengthMm?.let { exif += rational(0x920A, it) }
        f.digitalZoomRatio?.let { exif += rational(0xA404, it) }
        f.focalLength35mm?.let { exif += short(0xA405, it.coerceIn(0, 0xFFFF)) }
        f.uniqueId?.let { require(it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }) { "ImageUniqueID: 32 hex" }; exif += ascii(0xA420, it) }

        // Layout: header (8) | IFD0 | IFD0 values | Exif IFD | Exif IFD values. The Exif IFD pointer is an IFD0 entry.
        val ifd0Entries = (ifd0 + Entry(0x8769, LONG, 1, ByteArray(4))).sortedBy { it.tag }
        val exifEntries = exif.sortedBy { it.tag }
        val ifd0At = 8
        val ifd0Values = ifd0At + ifdSize(ifd0Entries.size)
        val exifAt = even(ifd0Values + valuesSize(ifd0Entries))
        val exifValues = exifAt + ifdSize(exifEntries.size)
        val pointer = ifd0Entries.first { it.tag == 0x8769 }
        le32(exifAt).copyInto(pointer.value)
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0)); out.write(le32(ifd0At))
        writeIfd(out, ifd0Entries, ifd0Values)
        while (out.size() < exifAt) out.write(0)
        writeIfd(out, exifEntries, exifValues)
        return out.toByteArray()
    }

    private fun ifdSize(n: Int) = 2 + 12 * n + 4
    private fun even(n: Int) = n + (n and 1)
    private fun valuesSize(es: List<Entry>) = es.filter { it.value.size > 4 }.sumOf { even(it.value.size) }

    private fun writeIfd(out: ByteArrayOutputStream, es: List<Entry>, valuesAt: Int) {
        out.write(le16(es.size))
        var at = valuesAt
        for (e in es) {
            out.write(le16(e.tag)); out.write(le16(e.type)); out.write(le32(e.count))
            if (e.value.size <= 4) out.write(e.value.copyOf(4)) else { out.write(le32(at)); at += even(e.value.size) }
        }
        out.write(le32(0)) // no next IFD (no thumbnail)
        for (e in es) if (e.value.size > 4) { out.write(e.value); if (e.value.size and 1 == 1) out.write(0) }
    }

    private fun ascii(tag: Int, s: String): Entry {
        val b = s.map { c -> if (c.code in 0x20..0x7E) c else '?' }.joinToString("").toByteArray(Charsets.US_ASCII) + 0
        return Entry(tag, BYTE_ASCII, b.size, b)
    }
    private fun short(tag: Int, v: Int) = Entry(tag, SHORT, 1, le16(v))
    /** Unsigned rational with a fixed denominator of 1000 (enough for mm and zoom ratios). */
    private fun rational(tag: Int, v: Double): Entry {
        val num = (v * 1000).roundToLong().coerceIn(0, 0xFFFF_FFFFL)
        return Entry(tag, RATIONAL, 1, le32(num.toInt()) + le32(1000))
    }
    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), (v ushr 8 and 0xFF).toByte())
    private fun le32(v: Int) = byteArrayOf((v and 0xFF).toByte(), (v ushr 8 and 0xFF).toByte(), (v ushr 16 and 0xFF).toByte(), (v ushr 24 and 0xFF).toByte())

    /**
     * [jpeg] with its EXIF APP1 segments replaced by [app1] (other segments and the image data unchanged). The new
     * segment goes right after SOI, or after a leading JFIF APP0 (which must come first in a JFIF file).
     */
    fun replaceExif(jpeg: ByteArray, app1: ByteArray): ByteArray {
        require(jpeg.size >= 4 && u8(jpeg, 0) == 0xFF && u8(jpeg, 1) == 0xD8) { "not a JPEG (no SOI)" }
        val out = ByteArrayOutputStream(jpeg.size + app1.size)
        out.write(jpeg, 0, 2)
        var i = 2
        var inserted = false
        var first = true
        while (i < jpeg.size) {
            require(u8(jpeg, i) == 0xFF) { "bad JPEG marker at $i" }
            var j = i + 1
            while (j < jpeg.size && u8(jpeg, j) == 0xFF) j++ // fill bytes
            require(j < jpeg.size) { "truncated JPEG" }
            val m = u8(jpeg, j)
            if (m == 0xDA || m == 0xD9) { // start of scan (or end): the rest is image data
                if (!inserted) out.write(app1)
                out.write(jpeg, i, jpeg.size - i)
                return out.toByteArray()
            }
            if (m in 0xD0..0xD7 || m == 0x01) { out.write(jpeg, i, j + 1 - i); i = j + 1; continue }
            require(j + 2 < jpeg.size) { "truncated JPEG segment" }
            val len = (u8(jpeg, j + 1) shl 8) or u8(jpeg, j + 2)
            val end = j + 1 + len
            require(len >= 2 && end <= jpeg.size) { "bad JPEG segment length at $i" }
            val isExif = m == 0xE1 && len >= 8 && String(jpeg, j + 3, 4, Charsets.US_ASCII) == "Exif" && jpeg[j + 7].toInt() == 0 && jpeg[j + 8].toInt() == 0
            val isJfif = m == 0xE0 && len >= 7 && String(jpeg, j + 3, 4, Charsets.US_ASCII) == "JFIF"
            if (!inserted && !(first && isJfif)) { out.write(app1); inserted = true }
            if (!isExif) out.write(jpeg, i, end - i)
            if (first && isJfif) { out.write(app1); inserted = true }
            first = false
            i = end
        }
        throw IllegalArgumentException("JPEG without start of scan")
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private val DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val OFFSET = DateTimeFormatter.ofPattern("xxx", Locale.US) // +01:00
}
