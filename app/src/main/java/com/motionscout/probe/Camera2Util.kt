package com.motionscout.probe

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A background thread for camera callbacks. Close it when done. */
class CameraThread(name: String) : AutoCloseable {
    private val thread = HandlerThread(name).apply { start() }
    val handler = Handler(thread.looper)
    val executor = Executor { handler.post(it) }
    override fun close() { thread.quitSafely() }
}

class CameraOpenException(msg: String) : Exception(msg)

@SuppressLint("MissingPermission") // caller checks CAMERA permission
suspend fun CameraManager.openSuspend(id: String, thread: CameraThread): CameraDevice =
    suspendCancellableCoroutine { cont ->
        openCamera(id, thread.executor, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) { if (cont.isActive) cont.resume(device) else device.close() }
            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (cont.isActive) cont.resumeWithException(CameraOpenException("camera $id disconnected"))
            }
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (cont.isActive) cont.resumeWithException(CameraOpenException("camera $id error $error"))
            }
        })
    }

/** Returns the configured session, or throws with the reason when the HAL rejects the outputs. */
suspend fun CameraDevice.createSessionSuspend(outputs: List<OutputConfiguration>, thread: CameraThread): CameraCaptureSession =
    suspendCancellableCoroutine { cont ->
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR, outputs, thread.executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) { if (cont.isActive) cont.resume(session) }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (cont.isActive) cont.resumeWithException(CameraOpenException("onConfigureFailed"))
                }
            },
        )
        createCaptureSession(config)
    }

/** Run a cleanup step whose failure must not mask the real result (close() on a dead device, etc.). */
inline fun quietly(block: () -> Unit) {
    try { block() } catch (_: Throwable) { }
}
