package com.motionscout.pipeline

/**
 * Keeps the camera at the survey zoom. CameraX resets zoom to 1.0 when the camera closes (for example when the app is
 * in the background), and Mark's first export showed 924 of 3,481 frames on the main lens after such a resume.
 * Fed with every capture result's CONTROL_ZOOM_RATIO. Asks for the zoom again when the results have been off target for
 * [settleResults] in a row: 15 results = 0.5 s, about twice the measured zoom-apply latency of 215–284 ms. It asks at most once per [minIntervalNs].
 * Pure JVM, thread-safe.
 */
class ZoomGuard(
    /** The zoom the camera must hold: the survey zoom, or a zoom the app chose (Phase 5 zoom test, Phase 6 capture). */
    @Volatile var target: Float,
    private val tolerance: Float = 0.02f,
    private val settleResults: Int = 15,
    private val minIntervalNs: Long = 1_000_000_000L,
) {
    private var offCount = 0
    private var lastRequestNs = Long.MIN_VALUE / 2
    @Volatile var reapplies = 0; private set
    @Volatile var offTargetResults = 0L; private set

    /** Returns true if the caller should call setZoomRatio([target]) now. */
    @Synchronized fun onResult(zoomRatio: Float?, nowNs: Long): Boolean {
        if (zoomRatio == null || kotlin.math.abs(zoomRatio - target) <= tolerance) { offCount = 0; return false }
        offTargetResults++
        offCount++
        if (offCount < settleResults || nowNs - lastRequestNs < minIntervalNs) return false
        offCount = 0
        lastRequestNs = nowNs
        reapplies++
        return true
    }

    /** The camera (re)opened: zoom is back at its default, ask again right away. */
    @Synchronized fun onCameraOpened(nowNs: Long) { offCount = 0; lastRequestNs = nowNs; reapplies++ }
}
