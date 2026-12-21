package com.motionscout.capture

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.distance.TrackDistance
import com.motionscout.motion.Intrinsics
import com.motionscout.probe.ProbeJson
import com.motionscout.track.Motion3d
import com.motionscout.track.Radial
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import com.motionscout.track.TrackState
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.time.ZonedDateTime
import javax.imageio.ImageIO

/**
 * Phase 6 saved-file proof (D-049): file names, the EXIF the app writes (read back with metadata-extractor, a reader
 * that shares no code with the writer) and the sidecar schema. The bytes are the ones the phone writes: the EXIF writer
 * and the JPEG splice are pure Kotlin; the phone's own JPEG encoder and MediaStore are covered by the on-device self-test.
 */
class CaptureFilesTest {
    private val time = ZonedDateTime.of(2026, 12, 20, 14, 3, 7, 45_000_000, ZoneOffset.ofHours(1))

    private fun jpeg(w: Int = 64, h: Int = 48): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, (x * 4 shl 16) or (y * 5 shl 8) or 0x40)
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private val fields = ExifFields(
        make = "TestMake", model = "Test Model", software = "MotionScout 0.6.0", time = time, orientation = 6, width = 64, height = 48,
        focalLengthMm = 9.0, focalLength35mm = 59, digitalZoomRatio = 1.25, uniqueId = "0123456789abcdef0123456789abcdef",
        description = "MotionScout person #12 10.3+-1.1 m zoom 2.40x",
    )

    /** APP1 Exif segments in a JPEG, in order. */
    private fun exifSegments(b: ByteArray): Int {
        var i = 2; var n = 0
        while (i + 4 <= b.size && (b[i].toInt() and 0xFF) == 0xFF) {
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xDA) break
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (m == 0xE1 && String(b, i + 4, 4, Charsets.US_ASCII) == "Exif") n++
            i += 2 + len
        }
        return n
    }

    @Test fun fileNames() {
        val base = CaptureNames.base(time, "person", 12)
        assertEquals("20261220_140307_045_person_12", base)
        assertEquals("20261220_140307_045_person_12.jpg", CaptureNames.crop(base))
        assertEquals("20261220_140307_045_person_12_full.jpg", CaptureNames.full(base))
        assertEquals("20261220_140307_045_person_12.json", CaptureNames.sidecar(base))
        assertEquals("floating-plant", CaptureNames.safeClass("floating plant"))
        assertEquals("unknown", CaptureNames.safeClass(null))
        assertEquals("unknown", CaptureNames.safeClass("  ?? "))
        assertTrue(Regex("\\d{8}_\\d{6}_\\d{3}_[a-z0-9-]+_\\d+").matches(CaptureNames.base(ZonedDateTime.now(), "Motor Cycle!", 3)))
        // 35 mm equivalent: the tele's nominal 7031.25 px at 4096 × 3072 (diagonal 5120 px) → 59 mm
        assertEquals(59, CaptureNames.focal35mm(7031.25, 4096, 3072))
    }

    @Test fun exifReadsBackWithAnIndependentReader() {
        val src = jpeg()
        val out = ExifWriter.replaceExif(src, ExifWriter.app1(fields))
        assertEquals(1, exifSegments(out))
        val md = ImageMetadataReader.readMetadata(ByteArrayInputStream(out))
        for (d in md.directories) assertFalse("${d.name}: ${d.errors.toList()}", d.hasErrors())
        val ifd0 = md.getFirstDirectoryOfType(ExifIFD0Directory::class.java)!!
        val sub = md.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)!!
        println("IFD0: " + ifd0.tags.joinToString { "${it.tagName}=${it.description}" })
        println("Exif: " + sub.tags.joinToString { "${it.tagName}=${it.description}" })
        assertEquals("TestMake", ifd0.getString(ExifDirectoryBase.TAG_MAKE))
        assertEquals("Test Model", ifd0.getString(ExifDirectoryBase.TAG_MODEL))
        assertEquals(6, ifd0.getInt(ExifDirectoryBase.TAG_ORIENTATION))
        assertEquals("MotionScout 0.6.0", ifd0.getString(ExifDirectoryBase.TAG_SOFTWARE))
        assertEquals("2026:12:20 14:03:07", ifd0.getString(ExifDirectoryBase.TAG_DATETIME))
        assertEquals(fields.description, ifd0.getString(ExifDirectoryBase.TAG_IMAGE_DESCRIPTION))
        assertEquals("2026:12:20 14:03:07", sub.getString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL))
        assertEquals("045", sub.getString(ExifDirectoryBase.TAG_SUBSECOND_TIME_ORIGINAL))
        assertEquals("+01:00", sub.getString(ExifDirectoryBase.TAG_TIME_ZONE_ORIGINAL))
        // the reader combines date, sub-seconds and offset into the instant
        assertEquals(time.toInstant().toEpochMilli(), sub.getDateOriginal()!!.time)
        assertEquals(9.0, sub.getRational(ExifDirectoryBase.TAG_FOCAL_LENGTH).toDouble(), 1e-9)
        assertEquals(1.25, sub.getRational(ExifDirectoryBase.TAG_DIGITAL_ZOOM_RATIO).toDouble(), 1e-9)
        assertEquals(59, sub.getInt(ExifDirectoryBase.TAG_35MM_FILM_EQUIV_FOCAL_LENGTH))
        assertEquals(64, sub.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH))
        assertEquals(48, sub.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT))
        assertEquals(fields.uniqueId, sub.getString(ExifDirectoryBase.TAG_IMAGE_UNIQUE_ID))
        assertEquals("0232", String(sub.getByteArray(ExifDirectoryBase.TAG_EXIF_VERSION)!!, Charsets.US_ASCII))
        assertEquals(1, sub.getInt(ExifDirectoryBase.TAG_COLOR_SPACE))
        // the image data is untouched: it still decodes, same size and pixels as before
        val a = ImageIO.read(ByteArrayInputStream(src)); val b = ImageIO.read(ByteArrayInputStream(out))
        assertEquals(64, b.width); assertEquals(48, b.height)
        for (y in 0 until 48 step 7) for (x in 0 until 64 step 9) assertEquals(a.getRGB(x, y), b.getRGB(x, y))
    }

    /** A camera JPEG already carries the HAL's EXIF: it is replaced, never doubled; a JFIF APP0 stays first. */
    @Test fun replacesAnExistingExif() {
        val once = ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields))
        val twice = ExifWriter.replaceExif(once, ExifWriter.app1(fields.copy(orientation = 1, description = null)))
        assertEquals(1, exifSegments(twice))
        assertEquals(0xE0, twice[3].toInt() and 0xFF) // APP0 (JFIF) right after SOI
        val ifd0 = ImageMetadataReader.readMetadata(ByteArrayInputStream(twice)).getFirstDirectoryOfType(ExifIFD0Directory::class.java)!!
        assertEquals(1, ifd0.getInt(ExifDirectoryBase.TAG_ORIENTATION))
        assertFalse(ifd0.containsTag(ExifDirectoryBase.TAG_IMAGE_DESCRIPTION))
        // A JPEG without JFIF (Exif first, as cameras write them): the new segment goes right after SOI.
        val noJfif = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + once.copyOfRange(2 + 2 + (((once[4].toInt() and 0xFF) shl 8) or (once[5].toInt() and 0xFF)), once.size)
        assertEquals(0xE1, noJfif[3].toInt() and 0xFF)
        val again = ExifWriter.replaceExif(noJfif, ExifWriter.app1(fields.copy(orientation = 8)))
        assertEquals(1, exifSegments(again)); assertEquals(0xE1, again[3].toInt() and 0xFF)
        assertEquals(8, ImageMetadataReader.readMetadata(ByteArrayInputStream(again)).getFirstDirectoryOfType(ExifIFD0Directory::class.java)!!.getInt(ExifDirectoryBase.TAG_ORIENTATION))
        assertEquals(64, ImageIO.read(ByteArrayInputStream(again)).width)
    }

    @Test fun orientationFromRotation() {
        assertEquals(listOf(1, 6, 3, 8), listOf(0, 90, 180, 270).map(ExifWriter::orientationFor))
    }

    @Test fun sidecarSchema() {
        val s = CaptureSidecar(
            appVersion = "0.6.0", appGitSha = "abc", createdAtLocal = time.toString(), cropFile = "a.jpg", fullFile = "a_full.jpg", trackId = 12,
            cls = "person", classEvidence = 2.5, detectorLabel = "person", region = "GROUND", distanceM = 10.3, distanceSigmaM = 1.1, depthM = 10.2,
            distanceShown = true, velocityMS = listOf(1.2, 0.0, -0.3), radial = "LATERAL", radialRatePerS = -0.03, ttcS = null, zoomPlanned = 2.4,
            zoomUsed = 2.4, zoomLimit = "optical max", physicalCameraId = "4", focalLengthMm = 9.0, fullWidth = 3072, fullHeight = 4096,
            boxInFull = listOf(1000.0, 1200.0, 1500.0, 2600.0), cropInFull = listOf(900, 920, 1600, 2880), cropUpscale = 1.0, clipped = false,
            predictedMs = 21.0, predictSigmaPx = 14.0, stateMs = mapOf("CANDIDATE" to 33.0, "ZOOMING" to 420.0), aimed = false,
        )
        val text = ProbeJson.encodeToString(CaptureSidecar.serializer(), s)
        val keys = ProbeJson.parseToJsonElement(text).jsonObject.keys
        for (k in listOf("schema", "trackId", "cls", "classEvidence", "region", "distanceM", "distanceSigmaM", "velocityMS", "radial",
            "zoomUsed", "physicalCameraId", "boxInFull", "cropInFull")) assertTrue("missing $k", k in keys)
        assertEquals(CaptureSidecar.SCHEMA, ProbeJson.decodeFromString(CaptureSidecar.serializer(), text).schema)
        assertEquals(s, ProbeJson.decodeFromString(CaptureSidecar.serializer(), text))
    }

    /**
     * What one capture writes, from a job: the tele at 2.4× (analysis 320 × 240 work px, f = 2197.27 · 320/1280 = 549.32 px),
     * a still 4096 × 3072 with rotation 90 (× 12.8). Hand values: the still's focal length 549.32 × 12.8 = 7031.2 px →
     * 35 mm 59 mm; digital zoom 2.4 / 2.42 (the tele's own view) → 1 (not below); upright full still 3072 × 4096.
     */
    @Test fun outputsOfOneCapture() {
        val m = Motion3d(0.01, 0.0, 0.6, -0.02, 0.01, 0.02, null, Radial.LATERAL, listOf(0.1, 0.0, 0.02))
        val t = TrackOut(12, TrackState.CONFIRMED, true, 140.0, 60.0, 40.0, 96.0, 3.0, 0.0, 0.0, 0.0, 30, 30, 0, 7, m)
        val tf = TrackFrame(5_000_000_000L, 320, 240, Intrinsics(549.3164, 549.3164, 159.5, 119.5), listOf(t), emptyMap(), emptyMap(), emptyList(), 0.0)
        val label = TrackLabel(AppClass.PERSON, 2.5, Region.GROUND, "person", 1, detCls = AppClass.PERSON, detScore = 0.83)
        val dist = TrackDistance(12, "person", 10.2, 0.7, 10.3, 0.72, true, 20, 1, 1.0, null, null, null, listOf(1.0, 0.0, 0.2), emptyList(), 0.02, 0.01)
        val frame = CaptureFrame(tf, 2.4, "4", 9.0, 90, mapOf(12 to label), mapOf(12 to dist))
        val still = Still(ByteArray(0), 4096, 3072, 90, 5_010_000_000L)
        val box = RectD(140.0 * 12.8, 60.0 * 12.8, 180.0 * 12.8, 156.0 * 12.8)
        val plan = ZoomPlan(2.4, 0.6, 3.0, 3.2, "optical max")
        val job = CaptureJob(still, 12, frame, t, box, 10.0, 25.0, false, plan, mapOf("ZOOMING" to 400.0), false)
        val o = CaptureOutputs.of(job, 4.0 / 3, StillLens("4", 9.0, 2.42), time, "M", "P", "S", "0.6.0", "abc", saveFull = true)
        assertEquals("20261220_140307_045_person_12", o.base)
        assertEquals(CropPlanner.plan(box, 4096, 3072, 90), o.crop)
        assertEquals(6, o.fullExif.orientation); assertEquals(1, o.cropExif.orientation)
        assertEquals(59, o.fullExif.focalLength35mm)
        assertEquals(1.0, o.fullExif.digitalZoomRatio!!, 1e-9)
        val cz = minOf(4096.0 / o.crop.width, 3072.0 / o.crop.height)
        assertEquals(cz, o.cropExif.digitalZoomRatio!!, 1e-9)
        assertEquals(CaptureNames.focal35mm(549.3164 * 12.8, o.crop.width, o.crop.height), o.cropExif.focalLength35mm)
        val sc = o.sidecar
        assertEquals(3072, sc.fullWidth); assertEquals(4096, sc.fullHeight)
        // upright box: rotation 90 → (H − y, x): x 3072 − 1996.8 … 3072 − 768, y 1792 … 2304
        assertEquals(listOf(3072 - 156 * 12.8, 140 * 12.8, 3072 - 60 * 12.8, 180 * 12.8), sc.boxInFull)
        assertEquals("person", sc.cls); assertEquals(10.3, sc.distanceM!!, 0.0); assertEquals(0.72, sc.distanceSigmaM!!, 0.0)
        assertEquals("GROUND", sc.region); assertEquals("LATERAL", sc.radial); assertEquals("4", sc.physicalCameraId)
        assertEquals(2.4, sc.zoomUsed!!, 0.0); assertEquals("20261220_140307_045_person_12_full.jpg", sc.fullFile)
        assertTrue(o.fullExif.description!!.startsWith("MotionScout person #12 10.3+-0.7 m zoom 2.40x lens 4"))
        // review D-053: "class + confidence": the detector's own score of its last matching detection
        assertEquals(0.83, sc.detectorScore!!, 0.0); assertEquals(2.5, sc.classEvidence!!, 0.0)
        // an unknown mover is saved as "unknown" (file name and sidecar), with no distance from a size prior
        val unkFrame = CaptureFrame(tf, 2.4, "4", 9.0, 90, mapOf(12 to TrackLabel(AppClass.UNKNOWN, 0.0, Region.GROUND, null, null)))
        val unkJob = CaptureJob(still, 12, unkFrame, t, box, 10.0, 25.0, false, plan, mapOf("ZOOMING" to 400.0), false)
        val unk = CaptureOutputs.of(unkJob, 4.0 / 3, StillLens("4", 9.0, 2.42), time, "M", "P", "S", "0.6.0", "abc", saveFull = false)
        assertEquals("20261220_140307_045_unknown_12", unk.base)
        assertEquals("unknown", unk.sidecar.cls); assertNull(unk.sidecar.detectorScore); assertNull(unk.sidecar.fullFile)
    }

    /**
     * Phase 9 (D-052): "GPS in EXIF" writes a GPS IFD (pointer 0x8825 in IFD0) that an independent reader decodes to
     * the same position, altitude, accuracy and UTC time; without a fix there is no GPS directory at all.
     */
    @Test fun gpsReadsBackWithAnIndependentReader() {
        val fixMs = time.toInstant().toEpochMilli() - 1500
        for (g in listOf(
            GpsFix(47.3769123, 8.5417456, 408.4, 3.9, fixMs),
            GpsFix(-33.8567844, -151.2152967, -2.5, null, fixMs), // southern and western hemisphere, below sea level
            GpsFix(51.5, -0.12, null, 12.0, fixMs), // no MSL altitude: none written
        )) {
            val out = ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields.copy(gps = g)))
            val md = ImageMetadataReader.readMetadata(ByteArrayInputStream(out))
            for (d in md.directories) assertFalse("${d.name}: ${d.errors.toList()}", d.hasErrors())
            val gps = md.getFirstDirectoryOfType(com.drew.metadata.exif.GpsDirectory::class.java)!!
            println("GPS: " + gps.tags.joinToString { "${it.tagName}=${it.description}" })
            val loc = gps.geoLocation!!
            // 1/1000 arc-second steps: < 0.02 m
            assertEquals(g.latitudeDeg, loc.latitude, 1e-6)
            assertEquals(g.longitudeDeg, loc.longitude, 1e-6)
            assertEquals(java.time.Instant.ofEpochMilli(fixMs), gps.gpsDate!!.toInstant())
            if (g.altitudeMslM != null) {
                val sign = if (gps.getInt(com.drew.metadata.exif.GpsDirectory.TAG_ALTITUDE_REF) == 1) -1 else 1
                assertEquals(g.altitudeMslM, sign * gps.getRational(com.drew.metadata.exif.GpsDirectory.TAG_ALTITUDE).toDouble(), 1e-3)
            } else assertFalse(gps.containsTag(com.drew.metadata.exif.GpsDirectory.TAG_ALTITUDE))
            if (g.accuracyM != null) assertEquals(g.accuracyM, gps.getRational(com.drew.metadata.exif.GpsDirectory.TAG_H_POSITIONING_ERROR).toDouble(), 1e-3)
            // the other directories are unchanged by the GPS IFD next to them
            assertEquals(6, md.getFirstDirectoryOfType(ExifIFD0Directory::class.java)!!.getInt(ExifDirectoryBase.TAG_ORIENTATION))
            assertEquals(9.0, md.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)!!.getRational(ExifDirectoryBase.TAG_FOCAL_LENGTH).toDouble(), 1e-9)
        }
        val none = ImageMetadataReader.readMetadata(ByteArrayInputStream(ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields))))
        assertEquals(null, none.getFirstDirectoryOfType(com.drew.metadata.exif.GpsDirectory::class.java))
    }

    /**
     * D-054: the still's exposure as the camera recorded it (ExposureTime, FNumber, ISO) is carried into the app's EXIF
     * (which replaces the camera's) and the sidecar, next to the plan and the frame's own exposure; read back with the
     * independent reader. Without it nothing is written.
     */
    @Test fun exposureReadsBackAndGoesIntoTheSidecar() {
        for ((ns, txt) in listOf(2_000_000L to "1/500 sec", 33_333_333L to "1/30 sec", 125_000L to "1/8000 sec")) {
            val out = ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields.copy(exposureTimeNs = ns, fNumber = 2.6, iso = 800)))
            val md = ImageMetadataReader.readMetadata(ByteArrayInputStream(out))
            for (d in md.directories) assertFalse("${d.name}: ${d.errors.toList()}", d.hasErrors())
            val sub = md.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)!!
            println("Exif: " + sub.tags.filter { it.tagType in listOf(0x829A, 0x829D, 0x8827) }.joinToString { "${it.tagName}=${it.description}" })
            assertEquals(ns / 1e9, sub.getRational(ExifDirectoryBase.TAG_EXPOSURE_TIME).toDouble(), 1e-3 * ns / 1e9)
            assertEquals(txt, sub.getDescription(ExifDirectoryBase.TAG_EXPOSURE_TIME))
            assertEquals(2.6, sub.getRational(ExifDirectoryBase.TAG_FNUMBER).toDouble(), 1e-6)
            assertEquals(800, sub.getInt(ExifDirectoryBase.TAG_ISO_EQUIVALENT))
            assertEquals(9.0, sub.getRational(ExifDirectoryBase.TAG_FOCAL_LENGTH).toDouble(), 1e-9)
        }
        // as cameras write it: 1/N within 0.1 %, else exact (reduced)
        assertEquals(1L to 72L, ExifWriter.exposureRational(13_888_889L))
        assertEquals(1L to 667L, ExifWriter.exposureRational(1_500_000L)) // 1/667 s is 0.05 % off
        assertEquals(3L to 5L, ExifWriter.exposureRational(600_000_000L))
        assertEquals(3L to 2L, ExifWriter.exposureRational(1_500_000_000L))
        assertEquals(null, ExifWriter.exposureRational(0L))
        val none = ImageMetadataReader.readMetadata(ByteArrayInputStream(ExifWriter.replaceExif(jpeg(), ExifWriter.app1(fields))))
            .getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)!!
        for (tag in listOf(ExifDirectoryBase.TAG_EXPOSURE_TIME, ExifDirectoryBase.TAG_FNUMBER, ExifDirectoryBase.TAG_ISO_EQUIVALENT)) assertFalse(none.containsTag(tag))

        // one capture: the plan, the frame before the still (1/72 s ISO 470) and the still's own EXIF (1/72 s ISO 475 f/2.6)
        val m = Motion3d(0.01, 0.0, 0.6, -0.02, 0.01, 0.02, null, Radial.LATERAL, listOf(0.1, 0.0, 0.02))
        val t = TrackOut(12, TrackState.CONFIRMED, true, 140.0, 60.0, 40.0, 96.0, 48.0, 0.0, 0.0, 0.0, 30, 30, 0, 7, m)
        val tf = TrackFrame(5_000_000_000L, 320, 240, Intrinsics(549.3164, 549.3164, 159.5, 119.5), listOf(t), emptyMap(), emptyMap(), emptyList(), 0.0)
        val frame = CaptureFrame(tf, 2.4, "4", 9.0, 90, exposureNs = 13_900_000L, iso = 470, aeState = 2)
        val still = Still(ByteArray(0), 4096, 3072, 90, 5_010_000_000L, StillExposure(13_888_889L, 2.6, 475))
        val plan = ExposurePlanner.plan(48.0, 134.4, 12.8, 33_000_000L, 200, SensorLimits(10_000L, 500_000_000L, 50, 6400, 800, true, false, true))
        val job = CaptureJob(still, 12, frame, t, RectD(1792.0, 768.0, 2304.0, 1996.8), 10.0, 25.0, false, null, emptyMap(), false, exposure = plan)
        val o = CaptureOutputs.of(job, 4.0 / 3, StillLens("4", 9.0, 2.42), time, "M", "P", "S", "0.9.2", "abc", saveFull = true)
        for (e in listOf(o.cropExif, o.fullExif)) { assertEquals(13_888_889L, e.exposureTimeNs); assertEquals(2.6, e.fNumber!!, 0.0); assertEquals(475, e.iso) }
        val sc = o.sidecar
        assertEquals(plan, sc.exposurePlan)
        assertEquals(13.9, sc.frameExposureMs!!, 1e-9); assertEquals(470, sc.frameIso)
        assertEquals(13.888889, sc.stillExposureMs!!, 1e-9); assertEquals(475, sc.stillIso); assertEquals(2.6, sc.stillFNumber!!, 0.0)
        val text = ProbeJson.encodeToString(CaptureSidecar.serializer(), sc)
        println(text.lines().filter { "xposure" in it || "Iso" in it || "FNumber" in it || "\"mode\"" in it }.joinToString("\n"))
        assertEquals(sc, ProbeJson.decodeFromString(CaptureSidecar.serializer(), text))
        // a still without the camera's EXIF: nothing claimed
        val bare = CaptureOutputs.of(CaptureJob(Still(ByteArray(0), 4096, 3072, 90, 5_010_000_000L), 12, frame, t, job.boxInStill, 10.0, 25.0, false, null, emptyMap(), false),
            4.0 / 3, StillLens("4", 9.0, 2.42), time, "M", "P", "S", "0.9.2", "abc", saveFull = false)
        assertNull(bare.cropExif.exposureTimeNs); assertNull(bare.sidecar.stillExposureMs); assertNull(bare.sidecar.exposurePlan)
    }
}
