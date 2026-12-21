package com.motionscout.settings

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.ExifInterface
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.motionscout.camera.LiveLocation
import com.motionscout.capture.ExifFields
import com.motionscout.capture.ExifWriter
import com.motionscout.capture.GpsFix
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.gallery.CaptureRepository
import com.motionscout.gallery.MediaStoreCaptures
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * Phase 9 on-device check (review D-053, MASTER_PROMPT rule 5; Probe → ui). Runs what Phase 9 added that the JVM tests
 * cannot see on the phone itself:
 * - settings: non-default values written to a scratch SharedPreferences file (never the user's) and read back by a new
 *   store; the user's own settings are reported as they are;
 * - gallery: the MediaStore listing of the app's captures (count, sidecars that do not parse, time) and one thumbnail;
 * - GPS in EXIF: a GPS IFD written by [ExifWriter] read back by the platform's android.media.ExifInterface;
 * - permissions: the installed package asks for no network permission (MASTER_PROMPT rule 7); the location state.
 * Writes only to the app's private files and cache; reads, never changes, the user's settings and captures.
 */
@android.annotation.SuppressLint("ExifInterface")
object UiSelfTest {
    const val SCRATCH_PREFS = "settings_selftest"
    /** Permissions that would let the app reach a network (any of them fails the check). */
    val NETWORK_PERMISSIONS = setOf(
        "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_NETWORK_STATE", "android.permission.CHANGE_WIFI_STATE",
    )

    @Serializable
    data class Result(
        val settingsRoundTrip: Boolean,
        val settingsError: String? = null,
        /** The user's settings as stored now (null: never saved, the defaults apply). */
        val currentSettings: AppSettings? = null,
        val captures: Int? = null,
        val sidecarErrors: Int? = null,
        val listMs: Double? = null,
        /** The first capture's thumbnail decoded (null: no captures to try). */
        val thumbnailOk: Boolean? = null,
        val galleryError: String? = null,
        /** Latitude, longitude, altitude as android.media.ExifInterface reads them. */
        val gpsRead: List<Double>? = null,
        val gpsMismatches: List<String> = emptyList(),
        val gpsError: String? = null,
        val requestedPermissions: List<String> = emptyList(),
        val networkPermissions: List<String> = emptyList(),
        val locationGranted: Boolean,
        val allPass: Boolean,
    )

    fun run(context: Context, captures: CaptureRepository = MediaStoreCaptures(context)): Result {
        // 1. settings through a scratch file
        var settingsOk = false; var settingsErr: String? = null
        try {
            context.getSharedPreferences(SCRATCH_PREFS, Context.MODE_PRIVATE).edit(commit = true) { clear() }
            val probe = AppSettings(
                overlay = OverlayLayers(mask = false, predictions = false),
                disabled = setOf(AppSettings.key(Region.SKY, AppClass.BIRD), AppSettings.key(Region.WATER, AppClass.UNKNOWN)),
                sensitivity = Sensitivity.HIGH, minObjectPx = 16, maxZoom = 1.5, saveFullStill = false, recaptureAfterMin = 15, gpsInExif = true,
                objectExposure = false,
            )
            PrefsSettingsStore(context, SCRATCH_PREFS).save(probe)
            val back = PrefsSettingsStore(context, SCRATCH_PREFS).load()
            settingsOk = back == probe && !back.captureAllowed(AppClass.UNKNOWN, Region.WATER) && back.captureAllowed(AppClass.UNKNOWN, Region.GROUND)
            if (!settingsOk) settingsErr = "read back ${AppSettings.encode(back)}"
        } catch (e: Exception) { settingsErr = "${e.javaClass.simpleName}: ${e.message}" } finally {
            try { context.deleteSharedPreferences(SCRATCH_PREFS) } catch (_: Exception) { } // best effort
        }
        val user = PrefsSettingsStore(context)
        val current = if (user.hasSaved()) user.load() else null

        // 2. the gallery listing
        var n: Int? = null; var bad: Int? = null; var ms: Double? = null; var thumb: Boolean? = null; var galErr: String? = null
        try {
            val t0 = System.nanoTime()
            val items = captures.list()
            ms = (System.nanoTime() - t0) / 1e6
            n = items.size; bad = items.count { it.sidecarError != null }
            items.firstOrNull { it.picture != null }?.let { item -> thumb = captures.thumbnail(item.picture!!, 160)?.also { it.recycle() } != null }
        } catch (e: Exception) { galErr = "${e.javaClass.simpleName}: ${e.message}" }

        // 3. GPS IFD read back by the platform
        var gps: List<Double>? = null; val gpsBad = ArrayList<String>(); var gpsErr: String? = null
        try {
            val bmp = createBitmap(64, 48).apply { eraseColor(0xFF406080.toInt()) }
            val jpeg = ByteArrayOutputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, o); o.toByteArray() }
            bmp.recycle()
            val t = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, ZoneOffset.UTC)
            val fix = GpsFix(-33.8567844, 151.2152967, 58.3, 4.5, t.toInstant().toEpochMilli())
            val f = ExifFields("SelfTestMake", "Self Test Model", "MotionScout self-test", t, 1, 64, 48, 9.0, 59, 1.0,
                "0123456789abcdef0123456789abcdef", "MotionScout GPS self-test", gps = fix)
            val file = File(context.cacheDir, "ui_selftest_gps.jpg").apply { writeBytes(ExifWriter.replaceExif(jpeg, ExifWriter.app1(f))) }
            try {
                val e = ExifInterface(file.absolutePath)
                // the platform class has only the float form (the double[] getLatLong() is AndroidX's): 1e-4° ≈ 11 m
                val ll = FloatArray(2).takeIf { e.getLatLong(it) }
                val alt = e.getAltitude(Double.NaN)
                gps = listOfNotNull(ll?.get(0)?.toDouble(), ll?.get(1)?.toDouble(), alt.takeIf { !it.isNaN() })
                if (ll == null) gpsBad += "no latitude/longitude"
                else {
                    if (abs(ll[0] - fix.latitudeDeg) > 1e-4) gpsBad += "latitude ${ll[0]}"
                    if (abs(ll[1] - fix.longitudeDeg) > 1e-4) gpsBad += "longitude ${ll[1]}"
                }
                if (e.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF) != "S" || e.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF) != "E")
                    gpsBad += "hemisphere ${e.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF)}${e.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF)}"
                if (alt.isNaN() || abs(alt - fix.altitudeMslM!!) > 0.01) gpsBad += "altitude $alt"
                if (e.getAttribute(ExifInterface.TAG_GPS_DATESTAMP) != "2026:12:21") gpsBad += "date ${e.getAttribute(ExifInterface.TAG_GPS_DATESTAMP)}"
            } finally { file.delete() }
        } catch (e: Exception) { gpsErr = "${e.javaClass.simpleName}: ${e.message}" }

        // 4. permissions of the installed package
        val requested = try {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
                .requestedPermissions?.toList().orEmpty()
        } catch (e: Exception) { listOf("ERROR ${e.javaClass.simpleName}: ${e.message}") }
        val network = requested.filter { it in NETWORK_PERMISSIONS }

        val pass = settingsOk && galErr == null && thumb != false && gpsErr == null && gpsBad.isEmpty() &&
            network.isEmpty() && requested.none { it.startsWith("ERROR") }
        return Result(settingsOk, settingsErr, current, n, bad, ms, thumb, galErr, gps, gpsBad, gpsErr, requested, network,
            LiveLocation.granted(context), pass)
    }
}
