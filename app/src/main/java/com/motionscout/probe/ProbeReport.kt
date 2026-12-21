package com.motionscout.probe

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Schema of the Camera Probe JSON export (Phase 0). Pure Kotlin: no android.* imports, so the
 * JVM unit tests can parse a probe file and later phases can read the device profile from it.
 * Bump [CURRENT_SCHEMA] on any breaking change.
 */
const val CURRENT_SCHEMA = 1

val ProbeJson = Json {
    prettyPrint = true
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = true
}

@Serializable
data class ProbeReport(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val createdAtUtc: String,
    val app: AppInfo,
    val device: DeviceInfo,
    val cameras: CamerasReport? = null,
    val cameraX: CameraXReport? = null,
    val zoomSweep: ZoomSweepReport? = null,
    val physicalStreams: PhysicalStreamReport? = null,
    val gyro: GyroReport? = null,
    val openCv: OpenCvReport? = null,
    val liteRt: LiteRtReport? = null,
    /** D-037: GPU change stage vs CPU on synthetic frames, on this phone. */
    val gpuChange: com.motionscout.motion.gpu.GpuSelfTestReport? = null,
    /** Phase 4 tracking scenarios run on the device (D-046). */
    val tracker: com.motionscout.track.TrackerSelfTest? = null,
    /** Phase 5 (D-048): focal lengths per lens and zoom from the shipped profile, and the synthetic distance check. */
    val distance: com.motionscout.distance.DistanceSelfTest.Result? = null,
    /** Phase 6 (D-049): EXIF written by the app, read back by android.media.ExifInterface; BitmapRegionDecoder crop. */
    val capture: com.motionscout.camera.CaptureSelfTest.Result? = null,
    /** Phase 7 (D-050): SeenGallery entry through Room; the embedder's output against the Python reference. */
    val gallery: com.motionscout.gallery.GallerySelfTest.Result? = null,
    /** Phase 9 (review D-053): settings round trip, gallery listing, GPS EXIF via android.media.ExifInterface, permissions. */
    val ui: com.motionscout.settings.UiSelfTest.Result? = null,
    val errors: List<String> = emptyList(),
)

@Serializable
data class AppInfo(val versionName: String, val versionCode: Long, val gitSha: String)

@Serializable
data class DeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val product: String,
    val hardware: String,
    val socManufacturer: String,
    val socModel: String,
    val sdkInt: Int,
    val release: String,
    val incremental: String,
    val securityPatch: String,
    val fingerprint: String,
)

// ---------------------------------------------------------------- static camera characteristics

@Serializable
data class CamerasReport(
    val cameraIdList: List<String>,
    /** CameraManager.getConcurrentCameraIds(): sets of ids that may stream at the same time. */
    val concurrentCameraIdSets: List<List<String>>,
    /** Every id in cameraIdList plus every physical id of a logical camera. */
    val cameras: List<CameraInfoReport>,
)

@Serializable
data class CameraInfoReport(
    val id: String,
    val listedInCameraIdList: Boolean,
    /** Logical camera ids that list this id in getPhysicalCameraIds(). */
    val physicalOf: List<String> = emptyList(),
    val lensFacing: String,
    val hardwareLevel: String?,
    val capabilities: List<String>,
    val physicalCameraIds: List<String>,
    val logicalSensorSyncType: String?,
    val zoomRatioRange: List<Float>?,
    val maxDigitalZoom: Float?,
    val focalLengthsMm: List<Float>,
    val aperturesF: List<Float>,
    val sensorPhysicalSizeMm: List<Float>?,
    val pixelArraySize: List<Int>?,
    /** left, top, right, bottom in pixel-array coordinates. */
    val activeArraySize: List<Int>?,
    val pixelArraySizeMaxRes: List<Int>?,
    val activeArraySizeMaxRes: List<Int>?,
    /** [f_x, f_y, c_x, c_y, s] if the HAL publishes LENS_INTRINSIC_CALIBRATION. */
    val intrinsicCalibration: List<Float>?,
    val distortion: List<Float>?,
    val poseTranslation: List<Float>?,
    val poseRotation: List<Float>?,
    val poseReference: String?,
    val minFocusDistanceDiopters: Float?,
    val hyperfocalDistanceDiopters: Float?,
    val focusDistanceCalibration: String?,
    val opticalStabilizationModes: List<String>,
    val videoStabilizationModes: List<String>,
    val timestampSource: String?,
    val sensorOrientation: Int?,
    val yuvSizes: List<String>,
    val jpegSizes: List<String>,
    val privateSizes: List<String>,
    val yuvSizesMaxRes: List<String>,
    val jpegSizesMaxRes: List<String>,
    val aeFpsRanges: List<String>,
    /** For the keys later phases rely on: is it in getAvailableCaptureResultKeys()? */
    val resultKeysOfInterest: Map<String, Boolean>,
    val requestKeysOfInterest: Map<String, Boolean>,
    /** Every characteristic key (including vendor keys the framework lists) stringified. */
    val rawCharacteristics: Map<String, String>,
)

// ---------------------------------------------------------------- CameraX view

@Serializable
data class CameraXReport(
    val cameras: List<CameraXCamera>,
    val backZoomMin: Float?,
    val backZoomMax: Float?,
    val backCameraIdUsedByCameraX: String?,
    val error: String? = null,
)

@Serializable
data class CameraXCamera(
    val cameraId: String,
    val lensFacing: String,
    val intrinsicZoomRatio: Float,
    val physicalCameraIds: List<String>,
)

// ---------------------------------------------------------------- live zoom sweep

@Serializable
data class ZoomSweepReport(
    val cameraId: String,
    val previewSize: String,
    val analysisSize: String,
    val holdMs: Long,
    val steps: List<ZoomStepResult>,
    /** Compact raw frames for offline re-analysis: see [FrameSample]. */
    val frames: List<FrameSample>,
    val error: String? = null,
)

/** One capture result received during the sweep. Times are ms since the step's request. */
@Serializable
data class FrameSample(
    val step: Int,
    val tMs: Double,
    val frameNumber: Long,
    val zoomRatio: Float?,
    val physicalId: String?,
    val focalLengthMm: Float?,
    val focusDistanceDiopters: Float?,
)

@Serializable
data class ZoomStepResult(
    val index: Int,
    val requestedRatio: Float,
    val direction: String,
    val framesReceived: Int,
    val firstFrameMs: Double?,
    /** First frame whose CONTROL_ZOOM_RATIO result equals the request (±0.005). */
    val zoomAppliedMs: Double?,
    val physicalIdCounts: Map<String, Int>,
    /** Physical id active at the end of the step (last frame). */
    val settledPhysicalId: String?,
    val focalLengthsMm: List<Float>,
    /** Settled physical id of the previous step, if it differs from this step's. */
    val switchedFrom: String?,
    /** ms from request to the first frame from the new physical camera (only when switchedFrom != null). */
    val switchLatencyMs: Double?,
)

// ---------------------------------------------------------------- physical streams

@Serializable
data class PhysicalStreamReport(
    val logicalCameraId: String,
    val trials: List<PhysicalStreamTrial>,
)

@Serializable
data class PhysicalStreamTrial(
    val physicalIds: List<String>,
    val sizes: List<String>,
    val configured: Boolean,
    val framesPerStream: Map<String, Int>,
    val durationMs: Long,
    val error: String? = null,
)

// ---------------------------------------------------------------- sensors / compute

@Serializable
data class GyroReport(
    val present: Boolean,
    val name: String? = null,
    val vendor: String? = null,
    val minDelayUs: Int? = null,
    val maxRangeRadS: Float? = null,
    val resolutionRadS: Float? = null,
    val fifoMaxEventCount: Int? = null,
    val samples: Int = 0,
    val measuredRateHz: Double? = null,
    /** median(arrival elapsedRealtimeNanos - event.timestamp) in ms: small & positive => same clock. */
    val medianArrivalMinusTimestampMs: Double? = null,
)

@Serializable
data class OpenCvReport(
    val loaded: Boolean,
    val version: String? = null,
    val lkHomographyMedianMs: Double? = null,
    val homographyTranslationPx: List<Double>? = null,
    val homographyExpectedPx: List<Double>? = null,
    val disUltrafast320MedianMs: Double? = null,
    val disMedianFlowPx: List<Double>? = null,
    val disExpectedFlowPx: List<Double>? = null,
    val pass: Boolean = false,
    val error: String? = null,
)

@Serializable
data class LiteRtReport(
    val availableAccelerators: List<String>,
    val runs: List<LiteRtRun>,
    val error: String? = null,
    /** Phase 8 (D-051): LiteRT's built-in Qualcomm NPU provider on this phone. */
    val npu: NpuInfo? = null,
)

@Serializable
data class NpuInfo(
    val deviceSupported: Boolean? = null,
    val libraryReady: Boolean? = null,
    val libraryDir: String? = null,
    /** Accelerators of the environment made with the NPU provider. */
    val accelerators: List<String> = emptyList(),
    val error: String? = null,
)

@Serializable
data class LiteRtRun(
    val model: String,
    val accelerator: String,
    val ok: Boolean,
    val error: String? = null,
    val initMs: Double? = null,
    val fullyAccelerated: Boolean? = null,
    val iterations: Int = 0,
    val firstRunMs: Double? = null,
    val medianRunMs: Double? = null,
    val p90RunMs: Double? = null,
    val medianWriteMs: Double? = null,
    val medianReadMs: Double? = null,
    val medianNativeMs: Double? = null,
    /**
     * Median of write + run + read per iteration: the real per-frame cost. On GPU, run() returns
     * before the inference finishes and read() waits for it, so medianRunMs alone is misleading.
     */
    val medianTotalMs: Double? = null,
    val topDetections: List<Detection> = emptyList(),
    /** Null when the model has no expectation file (e.g. YOLOE: no drones in the sample). */
    val matchesExpected: Boolean? = null,
)

@Serializable
data class Detection(val label: String, val score: Float, val box: List<Float>)
