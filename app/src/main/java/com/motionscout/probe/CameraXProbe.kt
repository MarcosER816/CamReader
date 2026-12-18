package com.motionscout.probe

import android.content.Context
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * What CameraX itself sees: which camera id it picks for DEFAULT_BACK_CAMERA and the zoom range it
 * exposes. If CameraX's min zoom is < 1.0 the ultrawide is reachable through CameraX.setZoomRatio
 * (CameraX maps that to CONTROL_ZOOM_RATIO on API 30+).
 */
class CameraXProbe(private val context: Context, private val owner: LifecycleOwner) {
    // LENS_FACING_EXTERNAL is marked experimental in CameraX 1.7; the probe only reads it to label cameras.
    @androidx.annotation.OptIn(markerClass = [androidx.camera.core.ExperimentalLensFacing::class])
    suspend fun run(): CameraXReport {
        val provider = try { awaitProvider() } catch (e: Exception) {
            return CameraXReport(emptyList(), null, null, null, "ProcessCameraProvider: ${e.message}")
        }
        val cams = provider.availableCameraInfos.map { info ->
            CameraXCamera(
                cameraId = info.cameraId,
                lensFacing = when (info.lensFacing) {
                    CameraSelector.LENS_FACING_BACK -> "BACK"
                    CameraSelector.LENS_FACING_FRONT -> "FRONT"
                    CameraSelector.LENS_FACING_EXTERNAL -> "EXTERNAL"
                    else -> "UNKNOWN"
                },
                intrinsicZoomRatio = info.intrinsicZoomRatio,
                physicalCameraIds = runCatching { info.physicalCameraInfos.map { it.cameraId } }.getOrDefault(emptyList()),
            )
        }
        return try {
            val analysis = ImageAnalysis.Builder().build().apply {
                setAnalyzer(ContextCompat.getMainExecutor(context)) { it.close() }
            }
            provider.unbindAll()
            val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
            var zoom = camera.cameraInfo.zoomState.value
            var waited = 0
            while (zoom == null && waited < 3000) { delay(100); waited += 100; zoom = camera.cameraInfo.zoomState.value }
            val id = camera.cameraInfo.cameraId
            provider.unbindAll()
            CameraXReport(cams, zoom?.minZoomRatio, zoom?.maxZoomRatio, id)
        } catch (e: Exception) {
            quietly { provider.unbindAll() }
            CameraXReport(cams, null, null, null, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private suspend fun awaitProvider(): ProcessCameraProvider = suspendCancellableCoroutine { cont ->
        val f = ProcessCameraProvider.getInstance(context)
        f.addListener({
            try { cont.resume(f.get()) } catch (e: Exception) { cont.resumeWithException(e) }
        }, ContextCompat.getMainExecutor(context))
    }
}
