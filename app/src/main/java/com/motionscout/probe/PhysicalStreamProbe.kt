package com.motionscout.probe

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.os.SystemClock
import android.util.Size
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * "If it fails, try" path from the Phase 0 prompt, and the concurrency question:
 * on the logical camera, request streams from specific PHYSICAL cameras via the public
 * OutputConfiguration.setPhysicalCameraId(). Physical ids come from getPhysicalCameraIds()
 * (advertised by the framework); no unlisted camera id is ever opened.
 *
 * Trials: each physical camera alone, then every pair at once (e.g. ultrawide + tele: can the wide
 * survey stream stay open while the tele streams?).
 */
class PhysicalStreamProbe(
    private val manager: CameraManager,
    private val runMs: Long = 1500,
    private val onProgress: (String) -> Unit = {},
) {
    suspend fun run(logicalId: String): PhysicalStreamReport {
        val physical = manager.getCameraCharacteristics(logicalId).physicalCameraIds.toList()
        val trials = ArrayList<PhysicalStreamTrial>()
        for (p in physical) trials += trial(logicalId, listOf(p))
        for (i in physical.indices) for (j in i + 1 until physical.size) trials += trial(logicalId, listOf(physical[i], physical[j]))
        return PhysicalStreamReport(logicalId, trials)
    }

    private suspend fun trial(logicalId: String, ids: List<String>): PhysicalStreamTrial {
        onProgress("physical streams ${ids.joinToString("+")}")
        val thread = CameraThread("phys-${ids.joinToString("-")}")
        val sizes = ids.map { pickSize(it) }
        val counters = ids.associateWith { AtomicInteger(0) }
        val readers = ids.mapIndexed { k, id ->
            ImageReader.newInstance(sizes[k].width, sizes[k].height, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { it.close(); counters.getValue(id).incrementAndGet() } }, thread.handler)
            }
        }
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val t0 = SystemClock.elapsedRealtime()
        return try {
            device = manager.openSuspend(logicalId, thread)
            val outputs = readers.mapIndexed { k, r -> OutputConfiguration(r.surface).apply { setPhysicalCameraId(ids[k]) } }
            session = device.createSessionSuspend(outputs, thread)
            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                readers.forEach { addTarget(it.surface) }
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }.build()
            session.setRepeatingRequest(req, null, thread.handler)
            delay(runMs)
            session.stopRepeating()
            PhysicalStreamTrial(ids, sizes.map { "${it.width}x${it.height}" }, true,
                counters.mapValues { it.value.get() }, SystemClock.elapsedRealtime() - t0)
        } catch (e: Exception) {
            PhysicalStreamTrial(ids, sizes.map { "${it.width}x${it.height}" }, false,
                counters.mapValues { it.value.get() }, SystemClock.elapsedRealtime() - t0, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            quietly { session?.close() }
            quietly { device?.close() }
            readers.forEach { it.close() }
            thread.close()
        }
    }

    /** 640x480 YUV if the physical camera offers it, else its smallest YUV size >= 320x240. */
    private fun pickSize(physicalId: String): Size {
        val map = manager.getCameraCharacteristics(physicalId)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        return sizes.firstOrNull { it.width == 640 && it.height == 480 }
            ?: sizes.filter { it.width >= 320 && it.height >= 240 }.minByOrNull { it.width.toLong() * it.height }
            ?: Size(640, 480)
    }
}
