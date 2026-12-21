package com.motionscout.camera

import androidx.camera.core.CameraState

/**
 * Phase 8 (D-051): CameraX's camera-state errors (androidx.camera.core.CameraState, CameraX 1.7.0) in words for the
 * HUD and the log. "Recoverable" errors are retried by CameraX itself when the camera becomes free again (another app
 * releases it); the others need the user.
 */
object CameraErrors {
    data class Info(val name: String, val message: String, val recoverable: Boolean)

    fun describe(code: Int): Info = when (code) {
        CameraState.ERROR_CAMERA_IN_USE -> Info("CAMERA_IN_USE", "another app is using the camera: waiting for it", true)
        CameraState.ERROR_MAX_CAMERAS_IN_USE -> Info("MAX_CAMERAS_IN_USE", "too many cameras open (another app): waiting", true)
        CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> Info("OTHER_RECOVERABLE_ERROR", "camera error: retrying", true)
        CameraState.ERROR_STREAM_CONFIG -> Info("STREAM_CONFIG", "the camera refused the stream setup", false)
        CameraState.ERROR_CAMERA_DISABLED -> Info("CAMERA_DISABLED", "the camera is disabled (device policy or privacy toggle)", false)
        CameraState.ERROR_CAMERA_FATAL_ERROR -> Info("CAMERA_FATAL_ERROR", "the camera failed: restart the app or the phone", false)
        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> Info("DO_NOT_DISTURB", "Do Not Disturb blocks the camera on this phone", false)
        CameraState.ERROR_CAMERA_REMOVED -> Info("CAMERA_REMOVED", "the camera is gone", false)
        else -> Info("UNKNOWN($code)", "camera error $code", false)
    }
}
