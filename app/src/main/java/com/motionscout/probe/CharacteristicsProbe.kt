package com.motionscout.probe

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.Key
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Size

/** Static camera facts from the public Camera2 API only (no hidden/vendor APIs, no unlisted ids). */
class CharacteristicsProbe(private val manager: CameraManager) {

    fun run(): CamerasReport {
        val listed = manager.cameraIdList.toList()
        val physicalParents = LinkedHashMap<String, MutableList<String>>()
        for (id in listed) {
            for (p in manager.getCameraCharacteristics(id).physicalCameraIds) {
                physicalParents.getOrPut(p) { mutableListOf() } += id
            }
        }
        val all = (listed + physicalParents.keys).distinct()
        val concurrent = runCatching { manager.concurrentCameraIds.map { it.sorted() } }.getOrDefault(emptyList())
        return CamerasReport(
            cameraIdList = listed,
            concurrentCameraIdSets = concurrent,
            cameras = all.map { id -> describe(id, id in listed, physicalParents[id].orEmpty()) },
        )
    }

    private fun describe(id: String, listed: Boolean, parents: List<String>): CameraInfoReport {
        val c = manager.getCameraCharacteristics(id)
        val map = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        val mapMax = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]
        val resultKeys = c.availableCaptureResultKeys.map { it.name }.toSet()
        val requestKeys = c.availableCaptureRequestKeys.map { it.name }.toSet()
        return CameraInfoReport(
            id = id,
            listedInCameraIdList = listed,
            physicalOf = parents,
            lensFacing = when (c[CameraCharacteristics.LENS_FACING]) {
                CameraMetadata.LENS_FACING_BACK -> "BACK"
                CameraMetadata.LENS_FACING_FRONT -> "FRONT"
                CameraMetadata.LENS_FACING_EXTERNAL -> "EXTERNAL"
                else -> "UNKNOWN"
            },
            hardwareLevel = c[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]?.let(::hwLevel),
            capabilities = c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.map(::capability).orEmpty(),
            physicalCameraIds = c.physicalCameraIds.toList(),
            logicalSensorSyncType = c[CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE]?.let {
                if (it == CameraMetadata.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED) "CALIBRATED" else "APPROXIMATE"
            },
            zoomRatioRange = c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.let { listOf(it.lower, it.upper) },
            maxDigitalZoom = c[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM],
            focalLengthsMm = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList().orEmpty(),
            aperturesF = c[CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES]?.toList().orEmpty(),
            sensorPhysicalSizeMm = c[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]?.let { listOf(it.width, it.height) },
            pixelArraySize = c[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE]?.let { listOf(it.width, it.height) },
            activeArraySize = c[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?.let { listOf(it.left, it.top, it.right, it.bottom) },
            pixelArraySizeMaxRes = c[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION]?.let { listOf(it.width, it.height) },
            activeArraySizeMaxRes = c[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION]?.let { listOf(it.left, it.top, it.right, it.bottom) },
            intrinsicCalibration = c[CameraCharacteristics.LENS_INTRINSIC_CALIBRATION]?.toList(),
            distortion = c[CameraCharacteristics.LENS_DISTORTION]?.toList(),
            poseTranslation = c[CameraCharacteristics.LENS_POSE_TRANSLATION]?.toList(),
            poseRotation = c[CameraCharacteristics.LENS_POSE_ROTATION]?.toList(),
            poseReference = c[CameraCharacteristics.LENS_POSE_REFERENCE]?.let {
                when (it) {
                    CameraMetadata.LENS_POSE_REFERENCE_PRIMARY_CAMERA -> "PRIMARY_CAMERA"
                    CameraMetadata.LENS_POSE_REFERENCE_GYROSCOPE -> "GYROSCOPE"
                    CameraMetadata.LENS_POSE_REFERENCE_UNDEFINED -> "UNDEFINED"
                    CameraMetadata.LENS_POSE_REFERENCE_AUTOMOTIVE -> "AUTOMOTIVE"
                    else -> "UNKNOWN($it)"
                }
            },
            minFocusDistanceDiopters = c[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE],
            hyperfocalDistanceDiopters = c[CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE],
            focusDistanceCalibration = c[CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION]?.let {
                when (it) {
                    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "UNCALIBRATED"
                    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "APPROXIMATE"
                    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "CALIBRATED"
                    else -> "UNKNOWN($it)"
                }
            },
            opticalStabilizationModes = c[CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]
                ?.map { if (it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) "ON" else "OFF" }.orEmpty(),
            videoStabilizationModes = c[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]?.map {
                when (it) {
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF -> "OFF"
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON -> "ON"
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION -> "PREVIEW_STABILIZATION"
                    else -> "UNKNOWN($it)"
                }
            }.orEmpty(),
            timestampSource = c[CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE]?.let {
                if (it == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) "REALTIME" else "UNKNOWN"
            },
            sensorOrientation = c[CameraCharacteristics.SENSOR_ORIENTATION],
            yuvSizes = sizes(map, ImageFormat.YUV_420_888),
            jpegSizes = sizes(map, ImageFormat.JPEG),
            privateSizes = map?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.let(::fmt).orEmpty(),
            yuvSizesMaxRes = sizes(mapMax, ImageFormat.YUV_420_888),
            jpegSizesMaxRes = sizes(mapMax, ImageFormat.JPEG),
            aeFpsRanges = c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.map { "${it.lower}-${it.upper}" }.orEmpty(),
            resultKeysOfInterest = RESULT_KEYS.associateWith { it in resultKeys },
            requestKeysOfInterest = REQUEST_KEYS.associateWith { it in requestKeys },
            rawCharacteristics = c.keys.associate { k -> k.name to runCatching { stringify(c[k]) }.getOrElse { "<error ${it.javaClass.simpleName}>" } },
        )
    }

    private fun sizes(map: StreamConfigurationMap?, format: Int): List<String> =
        runCatching { map?.getOutputSizes(format)?.let(::fmt) }.getOrNull().orEmpty()

    private fun fmt(s: Array<Size>) = s.sortedByDescending { it.width.toLong() * it.height }.map { "${it.width}x${it.height}" }

    companion object {
        val RESULT_KEYS = listOf(
            CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID.name,
            CaptureResult.CONTROL_ZOOM_RATIO.name,
            CaptureResult.LENS_FOCAL_LENGTH.name,
            CaptureResult.LENS_FOCUS_DISTANCE.name,
            CaptureResult.LENS_INTRINSIC_CALIBRATION.name,
            CaptureResult.LENS_DISTORTION.name,
            CaptureResult.SCALER_CROP_REGION.name,
            CaptureResult.SENSOR_TIMESTAMP.name,
            CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW.name,
            CaptureResult.SENSOR_EXPOSURE_TIME.name,
            CaptureResult.STATISTICS_OIS_DATA_MODE.name,
        )
        val REQUEST_KEYS = listOf(
            CaptureRequest.CONTROL_ZOOM_RATIO.name,
            CaptureRequest.SCALER_CROP_REGION.name,
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE.name,
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE.name,
            CaptureRequest.SENSOR_PIXEL_MODE.name,
        )

        fun hwLevel(v: Int) = when (v) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN($v)"
        }

        fun capability(v: Int) = when (v) {
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "BACKWARD_COMPATIBLE"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "MANUAL_SENSOR"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> "MANUAL_POST_PROCESSING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING -> "PRIVATE_REPROCESSING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS -> "READ_SENSOR_SETTINGS"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "BURST_CAPTURE"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING -> "YUV_REPROCESSING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT -> "DEPTH_OUTPUT"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> "CONSTRAINED_HIGH_SPEED_VIDEO"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING -> "MOTION_TRACKING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "LOGICAL_MULTI_CAMERA"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME -> "MONOCHROME"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_SECURE_IMAGE_DATA -> "SECURE_IMAGE_DATA"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_SYSTEM_CAMERA -> "SYSTEM_CAMERA"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_OFFLINE_PROCESSING -> "OFFLINE_PROCESSING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR -> "ULTRA_HIGH_RESOLUTION_SENSOR"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_REMOSAIC_REPROCESSING -> "REMOSAIC_REPROCESSING"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT -> "DYNAMIC_RANGE_TEN_BIT"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_STREAM_USE_CASE -> "STREAM_USE_CASE"
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_COLOR_SPACE_PROFILES -> "COLOR_SPACE_PROFILES"
            else -> "UNKNOWN($v)"
        }

        /** Human-readable value of any metadata object, including arrays and framework types. */
        fun stringify(v: Any?): String = when (v) {
            null -> "null"
            is IntArray -> v.joinToString(",", "[", "]")
            is FloatArray -> v.joinToString(",", "[", "]")
            is LongArray -> v.joinToString(",", "[", "]")
            is ByteArray -> v.joinToString(",", "[", "]")
            is BooleanArray -> v.joinToString(",", "[", "]")
            is DoubleArray -> v.joinToString(",", "[", "]")
            is Array<*> -> v.joinToString(",", "[", "]") { stringify(it) }
            is Key<*> -> v.name
            else -> v.toString()
        }
    }
}
