package com.motionscout.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.motionscout.capture.GpsFix
import java.util.concurrent.Executors

/**
 * Phase 9 (D-052): the phone's position for "GPS in EXIF", only while that setting is on and the survey screen is in
 * the foreground. LocationManager's fused provider when the phone has one (else GPS), an update every
 * [MIN_INTERVAL_MS] at most. The app itself has no network permission; how the platform's provider finds the position
 * is the platform's business.
 */
class LiveLocation(private val context: Context) {
    private val lm = context.getSystemService(LocationManager::class.java)
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "location") }
    @Volatile private var last: Location? = null
    @Volatile var note: String = "off"; private set
    private var running = false
    private val listener = LocationListener { l -> last = l }


    @Synchronized fun start() {
        if (running) return
        if (lm == null) { note = "no LocationManager"; return }
        if (!granted(context)) { note = "no location permission"; return }
        val provider = if (lm.hasProvider(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
        try {
            lm.getLastKnownLocation(provider)?.let { last = it }
            lm.requestLocationUpdates(provider, MIN_INTERVAL_MS, 0f, exec, listener)
            running = true; note = "on ($provider)"
        } catch (e: SecurityException) {
            note = "refused: ${e.message}"
        } catch (e: IllegalArgumentException) {
            note = "provider $provider: ${e.message}"
        }
    }

    @Synchronized fun stop() {
        if (!running) return
        running = false; note = "off"
        lm?.removeUpdates(listener)
    }

    fun shutdown() { stop(); exec.shutdown() }

    /** The latest fix if it is at most [MAX_AGE_NS] old, else null (no GPS written rather than a stale position). */
    fun fix(): GpsFix? {
        val l = last ?: return null
        if (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos > MAX_AGE_NS) return null
        return GpsFix(
            l.latitude, l.longitude,
            altitudeMslM = if (l.hasMslAltitude()) l.mslAltitudeMeters else null,
            accuracyM = if (l.hasAccuracy()) l.accuracy.toDouble() else null,
            timeUtcMs = l.time,
        )
    }

    companion object {
        /** Fine or coarse (Android lets the user give only an approximate position; its accuracy goes into EXIF). */
        fun granted(context: Context): Boolean = PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        const val MIN_INTERVAL_MS = 5_000L
        const val MAX_AGE_NS = 120_000_000_000L
    }
}
