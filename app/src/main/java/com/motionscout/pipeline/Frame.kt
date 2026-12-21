package com.motionscout.pipeline

import kotlinx.serialization.Serializable

/** Pixel layout of [Frame.data]. */
enum class PixelFormat {
    /** Y plane only, width*height bytes. */
    GRAY8,

    /** Planar Y (w*h), U (w/2*h/2), V (w/2*h/2). */
    I420;

    fun byteCount(w: Int, h: Int): Int = when (this) {
        GRAY8 -> w * h
        I420 -> w * h + 2 * ((w / 2) * (h / 2))
    }
}

/**
 * Per-frame camera metadata from the TotalCaptureResult with the same SENSOR_TIMESTAMP.
 * Nullable fields: the HAL may omit a key on some frames.
 */
@Serializable
data class FrameMeta(
    val sensorTimestampNs: Long,
    val frameNumber: Long? = null,
    val zoomRatio: Float? = null,
    val physicalCameraId: String? = null,
    val focalLengthMm: Float? = null,
    val focusDistanceDiopters: Float? = null,
    val exposureTimeNs: Long? = null,
    val sensitivityIso: Int? = null,
    val frameDurationNs: Long? = null,
    /** CONTROL_AF_STATE (CaptureResult constants: 2 PASSIVE_FOCUSED, 4 FOCUSED_LOCKED, 5 NOT_FOCUSED_LOCKED, …). */
    val afState: Int? = null,
    /** CONTROL_AE_STATE (1 SEARCHING, 2 CONVERGED, 3 LOCKED, …), D-054. */
    val aeState: Int? = null,
)

/**
 * One analysis frame, in SENSOR orientation (rotate by [rotationDegrees] for display-upright).
 * [timestampNs] is SENSOR_TIMESTAMP (start of exposure, CLOCK_BOOTTIME / elapsedRealtimeNanos when
 * the camera's timestamp source is REALTIME — confirmed on the POCO F7 Ultra in Phase 0).
 * [data] is owned by the frame: subscribers may keep it.
 */
class Frame(
    val timestampNs: Long,
    val width: Int,
    val height: Int,
    val format: PixelFormat,
    val data: ByteArray,
    val rotationDegrees: Int,
    val meta: FrameMeta?,
    /** elapsedRealtimeNanos when the frame entered the pipeline (live) or was replayed. */
    val arrivalNs: Long,
) {
    init {
        require(data.size == format.byteCount(width, height)) { "data ${data.size} != ${format.byteCount(width, height)} for $format ${width}x$height" }
    }

    /** Middle of the exposure, the instant to align gyro samples with. */
    val midExposureNs: Long get() = timestampNs + (meta?.exposureTimeNs ?: 0L) / 2

    fun luma(): ByteArray = if (format == PixelFormat.GRAY8) data else data.copyOf(width * height)
}
