package com.motionscout.camera

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Range
import androidx.core.util.and
import com.motionscout.capture.SensorLimits
import com.motionscout.capture.StillExposure

/** D-054: the camera side of the per-object exposure (shared by SurveyCamera and the on-device self-test). */
object ExposureControl {
    /**
     * What the app may ask of the sensor: the logical camera's ranges (requests go to it) intersected with the active
     * physical camera's [p] (the one that takes the picture), when known. Null: no exposure or ISO range reported.
     */
    fun limits(l: CameraCharacteristics, p: CameraCharacteristics?): SensorLimits? {
        fun <T : Comparable<T>> both(k: CameraCharacteristics.Key<Range<T>>): Range<T>? {
            val a = l[k] ?: return null
            val b = p?.get(k) ?: return a
            return runCatching { a and b }.getOrNull() // the intersection; disjoint (throws): not usable
        }
        val e = both(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return null
        val s = both(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return null
        val caps = l[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: IntArray(0)
        val analog = listOfNotNull(l[CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY], p?.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)).minOrNull()
        val ois = l[CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        return SensorLimits(
            e.lower, e.upper, s.lower, s.upper, analog,
            manualSensor = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            shutterPriority = if (Build.VERSION.SDK_INT >= 36) {
                aePriorityModes(l)?.contains(CaptureRequest.CONTROL_AE_PRIORITY_MODE_SENSOR_EXPOSURE_TIME_PRIORITY) == true
            } else false,
            ois = ois,
        )
    }

    /** CONTROL_AE_AVAILABLE_PRIORITY_MODES (API 36; "If no AE priority modes are available for a device, this will only list OFF"); null below API 36. */
    fun aePriorityModes(c: CameraCharacteristics): IntArray? =
        if (Build.VERSION.SDK_INT >= 36) c[CameraCharacteristics.CONTROL_AE_AVAILABLE_PRIORITY_MODES] else null

    /**
     * The exposure the camera wrote into a JPEG's own EXIF (ExposureTime in s, FNumber, ISO: tag 0x8827, named
     * ISOSpeedRatings by the platform reader, PhotographicSensitivity since Exif 2.3); null: none of them there. The
     * platform reader on a byte stream: read-only, no file.
     */
    @SuppressLint("ExifInterface")
    fun readStill(jpeg: ByteArray): StillExposure? = try {
        val x = android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
        val t = x.getAttributeDouble(android.media.ExifInterface.TAG_EXPOSURE_TIME, -1.0).takeIf { it > 0 }
        val f = x.getAttributeDouble(android.media.ExifInterface.TAG_F_NUMBER, -1.0).takeIf { it > 0 }
        val iso = x.getAttributeInt(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS, -1).takeIf { it > 0 }
        if (t == null && f == null && iso == null) null else StillExposure(t?.let { Math.round(it * 1e9) }, f, iso)
    } catch (e: Exception) { null }
}
