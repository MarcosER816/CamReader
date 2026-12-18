package com.motionscout.probe

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import com.motionscout.core.ZoomStep
import com.motionscout.core.ZoomSweepAnalysis
import com.motionscout.core.ZoomSweepPlan
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Opens the back logical camera with a visible preview plus a small YUV analysis stream (the same
 * shape as the real pipeline), then sweeps CONTROL_ZOOM_RATIO min -> max -> min. For every capture
 * result it records the active physical camera, zoom ratio and focal length, and the time since
 * the step's request was issued.
 */
class ZoomSweepProbe(
    private val manager: CameraManager,
    private val holdMs: Long = 700,
    private val onProgress: (String) -> Unit = {},
) {
    suspend fun run(cameraId: String, previewTexture: SurfaceTexture?): ZoomSweepReport {
        val chars = manager.getCameraCharacteristics(cameraId)
        val range = chars[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]
            ?: return ZoomSweepReport(cameraId, "", "", holdMs, emptyList(), emptyList(), "CONTROL_ZOOM_RATIO_RANGE missing")
        val map = chars[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!
        val previewSize = choose(map.getOutputSizes(SurfaceTexture::class.java), 1440, 1080)
        val analysisSize = choose(map.getOutputSizes(ImageFormat.YUV_420_888), 640, 480)
        val steps = ZoomSweepPlan.build(range.lower, range.upper)

        val frames = ArrayList<FrameSample>(steps.size * 40)
        val currentStep = AtomicInteger(-1)
        val stepRequestNs = AtomicLong(0)
        val thread = CameraThread("zoom-sweep")
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val reader = ImageReader.newInstance(analysisSize.width, analysisSize.height, ImageFormat.YUV_420_888, 4)
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, thread.handler)
        val ownTexture = previewTexture == null
        val texture = previewTexture ?: SurfaceTexture(false)
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(texture)
        try {
            device = manager.openSuspend(cameraId, thread)
            session = device.createSessionSuspend(
                listOf(OutputConfiguration(previewSurface), OutputConfiguration(reader.surface)), thread,
            )
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val step = currentStep.get()
                    if (step < 0) return
                    val t = (SystemClock.elapsedRealtimeNanos() - stepRequestNs.get()) / 1e6
                    val sample = FrameSample(
                        step = step,
                        tMs = Math.round(t * 10) / 10.0,
                        frameNumber = result.frameNumber,
                        zoomRatio = result[CaptureResult.CONTROL_ZOOM_RATIO],
                        physicalId = result[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID],
                        focalLengthMm = result[CaptureResult.LENS_FOCAL_LENGTH],
                        focusDistanceDiopters = result[CaptureResult.LENS_FOCUS_DISTANCE],
                    )
                    synchronized(frames) { frames += sample }
                }
            }
            for (step in steps) {
                onProgress("zoom ${"%.2f".format(step.ratio)}× (${step.direction}) ${step.index + 1}/${steps.size}")
                val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurface)
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_ZOOM_RATIO, step.ratio)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                }.build()
                // Order matters: mark the new step, then issue the request, so no frame is
                // attributed to a step before its request time.
                stepRequestNs.set(SystemClock.elapsedRealtimeNanos())
                currentStep.set(step.index)
                session.setRepeatingRequest(req, callback, thread.handler)
                delay(holdMs)
            }
            currentStep.set(-1)
            session.stopRepeating()
        } catch (e: Exception) {
            val snapshot = synchronized(frames) { frames.toList() }
            return ZoomSweepReport(cameraId, previewSize.str(), analysisSize.str(), holdMs,
                ZoomSweepAnalysis.analyze(steps, snapshot), snapshot, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            quietly { session?.close() }
            quietly { device?.close() }
            reader.close()
            previewSurface.release()
            if (ownTexture) texture.release()
            thread.close()
        }
        val snapshot = synchronized(frames) { frames.toList() }
        return ZoomSweepReport(cameraId, previewSize.str(), analysisSize.str(), holdMs, ZoomSweepAnalysis.analyze(steps, snapshot), snapshot)
    }

    private fun Size.str() = "${width}x$height"

    /** Exact size if offered, else the smallest offered size that is at least as large in both axes. */
    private fun choose(sizes: Array<Size>, w: Int, h: Int): Size =
        sizes.firstOrNull { it.width == w && it.height == h }
            ?: sizes.filter { it.width >= w && it.height >= h }.minByOrNull { it.width.toLong() * it.height }
            ?: sizes.maxBy { it.width.toLong() * it.height }

    companion object {
        /** Steps the sweep will request for a given range (used by the UI to show the plan). */
        fun plan(min: Float, max: Float): List<ZoomStep> = ZoomSweepPlan.build(min, max)
    }
}
