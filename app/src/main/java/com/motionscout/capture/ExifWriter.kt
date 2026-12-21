package com.motionscout.capture

import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/**
 * The phone's position for a photo's GPS IFD (Phase 9, D-052): written only when "GPS in EXIF" is on and a recent fix
 * exists.
 */
data class GpsFix(
    val latitudeDeg: Double,
    val longitudeDeg: Double,
    /**
     * Height above mean sea level (m), which is what EXIF's GPSAltitude means. Android's Location.getAltitude() is above
     * the WGS84 ellipsoid instead (tens of metres apart), so only getMslAltitudeMeters() goes here; null: not written.
     */
    val altitudeMslM: Double?,
    /** Horizontal accuracy (m, 68 %), as GPSHPositioningError. */
    val accuracyM: Double?,
    /** The fix's time, UTC ms (GPSDateStamp, GPSTimeStamp). */
    val timeUtcMs: Long,
)

/**
 * What the app writes into a saved photo's EXIF (Phase 6 task 6, D-049). GPS only with Phase 9's "GPS in EXIF" setting
 * (D-052).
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
    /** The GPS IFD (Phase 9); null: none. */
    val gps: GpsFix? = null,
    /**
     * D-054: the still's exposure time (ns), f-number and ISO, as the camera recorded them in its own EXIF (which this
     * EXIF replaces); null: not known, not written.
     */
    val exposureTimeNs: Long? = null,
    val fNumber: Double? = null,
    val iso: Int? = null,
)

/**
 * A minimal EXIF writer (pure Kotlin, so the JVM tests check the exact bytes the phone writes): a little-endian TIFF
 * structure with IFD0 and the Exif IFD, in an APP1 segment. Tag numbers and types as the AndroidX ExifInterface
 * reference lists them (RESEARCH "Phase 6"); the tests read the result back with an independent reader
 * (metadata-extractor) and the on-device self-test with the platform's android.media.ExifInterface.
 */
object ExifWriter {
    private const val BYTE = 1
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
        // D-054: ExposureTime (s), FNumber, PhotographicSensitivity
        f.exposureTimeNs?.let { exposureRational(it) }?.let { (n, d) -> exif += Entry(0x829A, RATIONAL, 1, le32(n.toInt()) + le32(d.toInt())) }
        f.fNumber?.let { exif += rational(0x829D, it) }
        f.iso?.let { exif += short(0x8827, it.coerceIn(0, 0xFFFF)) }
        f.uniqueId?.let { require(it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }) { "ImageUniqueID: 32 hex" }; exif += ascii(0xA420, it) }

        val gps = f.gps?.let { gpsEntries(it) }

        // Layout: header (8) | IFD0 | IFD0 values | Exif IFD | its values | GPS IFD | its values. The Exif and GPS IFD
        // pointers are IFD0 entries.
        val ifd0Entries = (ifd0 + Entry(EXIF_POINTER, LONG, 1, ByteArray(4)) + listOfNotNull(gps?.let { Entry(GPS_POINTER, LONG, 1, ByteArray(4)) }))
            .sortedBy { it.tag }
        val subIfds = listOfNotNull(EXIF_POINTER to exif.sortedBy { it.tag }, gps?.let { GPS_POINTER to it.sortedBy { e -> e.tag } })
        val ifd0At = 8
        var at = even(ifd0At + ifdSize(ifd0Entries.size) + valuesSize(ifd0Entries))
        val offsets = subIfds.map { (tag, es) ->
            val start = at
            le32(start).copyInto(ifd0Entries.first { it.tag == tag }.value)
            at = even(start + ifdSize(es.size) + valuesSize(es))
            start
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0)); out.write(le32(ifd0At))
        writeIfd(out, ifd0Entries, ifd0At + ifdSize(ifd0Entries.size))
        subIfds.forEachIndexed { i, (_, es) ->
            while (out.size() < offsets[i]) out.write(0)
            writeIfd(out, es, offsets[i] + ifdSize(es.size))
        }
        return out.toByteArray()
    }

    /** GPS IFD entries (EXIF 2.32 / CIPA DC-008, tags 0x0000–0x001F). */
    private fun gpsEntries(g: GpsFix): List<Entry> {
        require(g.latitudeDeg in -90.0..90.0 && g.longitudeDeg in -180.0..180.0) { "GPS position out of range" }
        val t = java.time.Instant.ofEpochMilli(g.timeUtcMs).atZone(java.time.ZoneOffset.UTC)
        val es = mutableListOf(
            Entry(0x0000, BYTE, 4, byteArrayOf(2, 3, 0, 0)), // GPSVersionID 2.3.0.0
            ascii(0x0001, if (g.latitudeDeg >= 0) "N" else "S"),
            dms(0x0002, kotlin.math.abs(g.latitudeDeg)),
            ascii(0x0003, if (g.longitudeDeg >= 0) "E" else "W"),
            dms(0x0004, kotlin.math.abs(g.longitudeDeg)),
            rationals(0x0007, listOf(t.hour.toDouble(), t.minute.toDouble(), t.second + t.nano / 1e9)), // GPSTimeStamp (UTC)
            ascii(0x001D, t.format(GPS_DATE)), // GPSDateStamp (UTC)
        )
        g.altitudeMslM?.let { a ->
            es += Entry(0x0005, BYTE, 1, byteArrayOf(if (a < 0) 1 else 0)) // GPSAltitudeRef: 0 above, 1 below sea level
            es += rational(0x0006, kotlin.math.abs(a))
        }
        g.accuracyM?.let { es += rational(0x001F, it) } // GPSHPositioningError (m)
        return es
    }

    /** Degrees as three rationals: degrees, minutes, seconds (seconds to 1/1000). */
    private fun dms(tag: Int, deg: Double): Entry {
        val totalMs = Math.round(deg * 3_600_000.0) // in 1/1000 s of arc
        val d = totalMs / 3_600_000; val m = totalMs / 60_000 % 60; val ms = totalMs % 60_000
        return Entry(tag, RATIONAL, 3, le32(d.toInt()) + le32(1) + le32(m.toInt()) + le32(1) + le32(ms.toInt()) + le32(1000))
    }

    private fun rationals(tag: Int, vs: List<Double>): Entry =
        Entry(tag, RATIONAL, vs.size, vs.fold(ByteArray(0)) { b, v -> b + le32((v * 1000).roundToLong().coerceIn(0, 0xFFFF_FFFFL).toInt()) + le32(1000) })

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

    /**
     * D-054: an exposure time (ns) as the EXIF rational of seconds, the way cameras write it: 1/N when that is within
     * 0.1 % (33 333 333 ns → 1/30), else ns / 1e9 reduced (exact up to 4.29 s). Null: not representable.
     */
    internal fun exposureRational(ns: Long): Pair<Long, Long>? {
        if (ns !in 1..0xFFFF_FFFFL) return null
        var a = ns; var b = 1_000_000_000L
        while (b != 0L) { val r = a % b; a = b; b = r }
        val n = ns / a; val d = 1_000_000_000L / a
        if (n == 1L || ns >= 1_000_000_000L) return n to d
        val inv = Math.round(1e9 / ns)
        return if (inv >= 1 && kotlin.math.abs(1e9 / inv - ns) <= 1e-3 * ns) 1L to inv else n to d
    }

    private const val EXIF_POINTER = 0x8769
    private const val GPS_POINTER = 0x8825
    private val GPS_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd", Locale.US)
    private val DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val OFFSET = DateTimeFormatter.ofPattern("xxx", Locale.US) // +01:00
}
