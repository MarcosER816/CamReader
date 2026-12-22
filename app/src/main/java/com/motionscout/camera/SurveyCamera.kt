package com.motionscout.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.SystemClock
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.FrameMetaCache
import com.motionscout.pipeline.PixelFormat
import com.motionscout.pipeline.PlanePacker
import com.motionscout.pipeline.SessionStats
import com.motionscout.pipeline.ZoomGuard
import com.motionscout.profile.DeviceCameraProfile
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Survey camera: CameraX Preview + ImageAnalysis on the back logical camera at the survey zoom
 * (profile.zoomRatioMin = ultrawide, Phase 0 D-003). Every analysis image becomes a [Frame] (I420 colour while the detector runs or a colour clip records, else GRAY8 luma;
 * sensor orientation, SENSOR_TIMESTAMP) with its capture metadata and is published on [bus] from a
 * single analysis thread.
 */
class SurveyCamera(
    private val context: Context,
    private val profile: DeviceCameraProfile,
    val bus: FrameBus,
    val stats: SessionStats,
) {
    val metaCache = FrameMetaCache()
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "analysis") }
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    @Volatile var analysisSize: Size? = null; private set
    @Volatile var lastError: String? = null; private set
    val surveyZoom: Float get() = profile.zoomRatioMin
    val zoomGuard = ZoomGuard(profile.zoomRatioMin)
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    /** Capture results arrive here, off the main and analysis threads. */
    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "capture-results") }

    /** Asks for the zoom the guard holds (the survey zoom unless [setZoom] chose another). */
    private fun applySurveyZoom() { camera?.cameraControl?.setZoomRatio(zoomGuard.target) }
    private var analysisUseCase: ImageAnalysis? = null

    /** Main thread. Zooms to [ratio] and keeps it there (ZoomGuard), until called again (e.g. with [surveyZoom]). */
    fun setZoom(ratio: Float) {
        zoomGuard.target = ratio.coerceIn(profile.zoomRatioMin, profile.zoomRatioMax)
        applySurveyZoom()
    }

    /**
     * Main thread. Phase 5 (D-048): puts the AF region on ([xNorm], [yNorm]) of the analysis frame (0–1, sensor
     * orientation, like the frames) and triggers an AF scan that locks focus. [onDone] gets whether AF converged and
     * the elapsedRealtime of the answer; CameraX keeps the lock for [FOCUS_HOLD_S], then returns to
     * continuous AF; auto-capture gives it back as soon as it is done (D-060).
     */
    fun focusOn(xNorm: Float, yNorm: Float, size: Float = 0.1f, meterExposure: Boolean = false, onDone: (Boolean, Long) -> Unit) {
        // Every path calls onDone once: the caller waits for it before it asks again.
        val cam = camera ?: return onDone(false, SystemClock.elapsedRealtimeNanos())
        val use = analysisUseCase ?: return onDone(false, SystemClock.elapsedRealtimeNanos())
        try {
            // SurfaceOrientedMeteringPointFactory with the analysis use case: points in that surface's orientation,
            // normalised by the 1 × 1 area; "CameraX will then adjust the final sensor coordinates by aspect ratio of
            // ImageAnalysis" (CameraX docs). The docs do not say whether that is the buffer before rotation: the AF
            // point landing on the object is a device check (D-048). A cancelled or failed action completes with false.
            // D-054: [size] is the region's width and height as a share of the frame ("the (normalized) percentage of the
            // sensor width/height", MeteringPointFactory); with [meterExposure] the same region is AE's metering area, so
            // the object, not the scene around it, sets the exposure (FLAG_AE meters, it does not lock).
            val point = androidx.camera.core.SurfaceOrientedMeteringPointFactory(1f, 1f, use).createPoint(xNorm, yNorm, size.coerceIn(0.01f, 1f))
            val flags = androidx.camera.core.FocusMeteringAction.FLAG_AF or (if (meterExposure) androidx.camera.core.FocusMeteringAction.FLAG_AE else 0)
            val action = androidx.camera.core.FocusMeteringAction.Builder(point, flags)
                .setAutoCancelDuration(FOCUS_HOLD_S, java.util.concurrent.TimeUnit.SECONDS).build()
            val f = cam.cameraControl.startFocusAndMetering(action)
            f.addListener({
                val ok = runCatching { f.get().isFocusSuccessful }.getOrDefault(false)
                onDone(ok, SystemClock.elapsedRealtimeNanos())
            }, mainExecutor)
        } catch (e: Exception) {
            lastError = "focus: ${e.javaClass.simpleName}: ${e.message}"
            onDone(false, SystemClock.elapsedRealtimeNanos())
        }
    }

    fun cancelFocus() { camera?.cameraControl?.cancelFocusAndMetering() }

    /**
     * Main thread. D-054: AE metering only (no AF) on a region of the analysis frame, for lenses without autofocus: the
     * object, not the scene around it, sets the exposure. Fire and forget (CameraX cancels it after [FOCUS_HOLD_S]).
     */
    fun meterOn(xNorm: Float, yNorm: Float, size: Float) {
        val cam = camera ?: return
        val use = analysisUseCase ?: return
        try {
            val point = androidx.camera.core.SurfaceOrientedMeteringPointFactory(1f, 1f, use).createPoint(xNorm, yNorm, size.coerceIn(0.01f, 1f))
            cam.cameraControl.startFocusAndMetering(
                androidx.camera.core.FocusMeteringAction.Builder(point, androidx.camera.core.FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(FOCUS_HOLD_S, java.util.concurrent.TimeUnit.SECONDS).build(),
            )
        } catch (e: Exception) {
            lastError = "meter: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // ---- D-054: per-object shutter and ISO for the still ----

    /** The bound logical camera's characteristics (read at bind; null before, or if CameraX could not give them). */
    @Volatile private var logical: CameraCharacteristics? = null
    private val physicalLimits = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<CameraCharacteristics>>()

    /**
     * Any thread. What the app may ask of the sensor while physical camera [lensId] is active: the logical camera's
     * ranges (requests go to it) intersected with the physical camera's (the one that takes the picture; CameraManager,
     * an advertised physical id of the logical camera, Phase 0). Null: not known (nothing is changed then).
     */
    fun exposureLimits(lensId: String?): com.motionscout.capture.SensorLimits? {
        val l = logical ?: return null
        val phys = lensId?.let { id ->
            physicalLimits.getOrPut(id) {
                java.util.Optional.ofNullable(runCatching { context.getSystemService(CameraManager::class.java).getCameraCharacteristics(id) }.getOrNull())
            }.orElse(null)
        }
        return ExposureControl.limits(l, phys)
    }

    /** The keys [setExposure] last set (cleared again with the next call). Main thread. */
    private var exposureKeys: List<CaptureRequest.Key<*>> = emptyList()

    /**
     * Main thread. D-054: the still's settings for one object, or (null) back to the camera's AE. CameraControl-level
     * Camera2 options go with every repeating and single request CameraX sends (the frames and the still), until
     * cleared. MANUAL: AE off, the plan's shutter and ISO, the frame duration kept at the survey's 30 fps.
     * SHUTTER_PRIORITY (API 36): AE on, the shutter fixed, AE picks the ISO. OIS on for the capture when the lens has it.
     * Video stabilisation stays off (set again here: control-level options override the session's).
     */
    fun setExposure(plan: com.motionscout.capture.ExposurePlan?, applied: (Boolean) -> Unit = {}) {
        val cam = camera ?: return applied(false)
        val opts = ArrayList<Pair<CaptureRequest.Key<*>, Any>>()
        val e = plan?.exposureNs
        if (plan != null && e != null) {
            when (plan.mode) {
                com.motionscout.capture.ExposureMode.MANUAL -> plan.iso?.let { iso ->
                    opts += CaptureRequest.CONTROL_AE_MODE to CaptureRequest.CONTROL_AE_MODE_OFF
                    opts += CaptureRequest.SENSOR_EXPOSURE_TIME to e
                    opts += CaptureRequest.SENSOR_SENSITIVITY to iso
                    opts += CaptureRequest.SENSOR_FRAME_DURATION to maxOf(FRAME_NS, e)
                }
                com.motionscout.capture.ExposureMode.SHUTTER_PRIORITY -> if (Build.VERSION.SDK_INT >= 36) {
                    opts += CaptureRequest.CONTROL_AE_PRIORITY_MODE to CaptureRequest.CONTROL_AE_PRIORITY_MODE_SENSOR_EXPOSURE_TIME_PRIORITY
                    opts += CaptureRequest.SENSOR_EXPOSURE_TIME to e
                }
                com.motionscout.capture.ExposureMode.AUTO -> Unit
            }
            if (opts.isNotEmpty() && plan.ois) opts += CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE to CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        }
        val clear = exposureKeys
        exposureKeys = opts.map { it.first }
        try {
            val f = cam.cameraControl.applyCamera2InteropAsync {
                clear.forEach { clearCaptureRequestOption(it) }
                setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                @Suppress("UNCHECKED_CAST")
                for ((k, v) in opts) setCaptureRequestOption(k as CaptureRequest.Key<Any>, v)
            }
            // completes once CameraX has the options for its requests (1.7.0 can complete before the repeating request's
            // result shows them: the still request is built after it, so it carries them; the sidecar's still EXIF checks)
            f.addListener({ applied(runCatching { f.get() }.isSuccess) }, mainExecutor)
        } catch (ex: Exception) {
            lastError = "exposure: ${ex.javaClass.simpleName}: ${ex.message}"
            applied(false)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
            val ts = r[CaptureResult.SENSOR_TIMESTAMP] ?: return
            metaCache.put(
                FrameMeta(
                    sensorTimestampNs = ts, frameNumber = r.frameNumber, zoomRatio = r[CaptureResult.CONTROL_ZOOM_RATIO],
                    physicalCameraId = r[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID],
                    focalLengthMm = r[CaptureResult.LENS_FOCAL_LENGTH], focusDistanceDiopters = r[CaptureResult.LENS_FOCUS_DISTANCE],
                    exposureTimeNs = r[CaptureResult.SENSOR_EXPOSURE_TIME], sensitivityIso = r[CaptureResult.SENSOR_SENSITIVITY],
                    frameDurationNs = r[CaptureResult.SENSOR_FRAME_DURATION], afState = r[CaptureResult.CONTROL_AF_STATE],
                    aeState = r[CaptureResult.CONTROL_AE_STATE],
                ),
            )
            val now = SystemClock.elapsedRealtimeNanos()
            stats.onCaptureResult(now)
            if (zoomGuard.onResult(r[CaptureResult.CONTROL_ZOOM_RATIO], now)) mainExecutor.execute(::applySurveyZoom)
        }
    }

    /**
     * Phase 6 (D-049): the still use case, bound only while auto-capture is on (binding it changes the camera's stream
     * set, so the survey alone keeps the stream set Phases 1–5 were checked with). Largest JPEG the probe confirmed,
     * CAPTURE_MODE_MINIMIZE_LATENCY ("images may capture faster but the image quality may be reduced"), flash off.
     */
    @Volatile var captureEnabled = false; private set
    @Volatile private var imageCapture: ImageCapture? = null
    @Volatile var stillSize: Size? = null; private set
    private val stillExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "still") }
    private var boundOwner: LifecycleOwner? = null
    private var boundSurface: Preview.SurfaceProvider? = null

    /** Main thread. Binds or unbinds the still use case (the camera restarts: about a second without frames). */
    fun setCaptureEnabled(on: Boolean) {
        if (on == captureEnabled) return
        captureEnabled = on
        val o = boundOwner; val sp = boundSurface
        if (o != null && sp != null) bind(o, sp)
    }

    /**
     * Any thread. Takes a still; [done] once, on the still thread (or main, for a failure before the request): JPEG
     * bytes, buffer size, rotation, sensor timestamp. Review pass (D-049): the request is posted to the main thread, like
     * [setZoom] and [focusOn] (use-case calls; auto-capture asks from the analysis thread).
     */
    fun takePicture(done: (com.motionscout.capture.StillResult) -> Unit) { mainExecutor.execute { takePictureOnMain(done) } }

    private fun takePictureOnMain(done: (com.motionscout.capture.StillResult) -> Unit) {
        val ic = imageCapture ?: return done(com.motionscout.capture.StillResult.Failed("still use case not bound"))
        try {
            ic.takePicture(stillExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val r = try {
                        if (image.format != android.graphics.ImageFormat.JPEG) com.motionscout.capture.StillResult.Failed("format ${image.format}, not JPEG")
                        else {
                            val buf = image.planes[0].buffer
                            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                            com.motionscout.capture.StillResult.Ok(com.motionscout.capture.Still(bytes, image.width, image.height, image.imageInfo.rotationDegrees,
                                image.imageInfo.timestamp, ExposureControl.readStill(bytes))) // D-054: what the still really got
                        }
                    } catch (e: Exception) {
                        com.motionscout.capture.StillResult.Failed("${e.javaClass.simpleName}: ${e.message}")
                    } finally { image.close() }
                    done(r)
                }
                override fun onError(exception: androidx.camera.core.ImageCaptureException) {
                    done(com.motionscout.capture.StillResult.Failed("ImageCaptureException ${exception.imageCaptureError}: ${exception.message}"))
                }
            })
        } catch (e: Exception) {
            done(com.motionscout.capture.StillResult.Failed("${e.javaClass.simpleName}: ${e.message}"))
        }
    }

    fun bind(owner: LifecycleOwner, surfaceProvider: Preview.SurfaceProvider) {
        boundOwner = owner; boundSurface = surfaceProvider
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get(); provider = p
                // 4:3 = the full sensor field of view (16:9 would crop it). Analysis size from the probe's YUV list.
                val ratio43 = AspectRatioStrategy(androidx.camera.core.AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_NONE)
                val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio43).build())
                    .build().also { it.surfaceProvider = surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setAspectRatioStrategy(ratio43)
                            .setResolutionStrategy(ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build().also { it.setAnalyzer(analysisExecutor, ::analyze); analysisUseCase = it }
                // Session-level configuration (CameraX 1.7 SessionConfig, replaces the deprecated Camera2Interop.Extender, D-027):
                // fixed 30 fps, EIS off, and the repeating-request callback that feeds FrameMetaCache / ZoomGuard / HUD.
                // Phase 6: the still use case while auto-capture is on: 4:3, the probe's largest JPEG size.
                val still = if (!captureEnabled) null else ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setAspectRatioStrategy(ratio43)
                            .setResolutionStrategy(ResolutionStrategy(profile.maxJpegSize?.let { Size(it.first, it.second) } ?: STILL_FALLBACK_SIZE,
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build(),
                    ).build()
                imageCapture = still
                val session = SessionConfig.Builder(listOfNotNull(preview, analysis, still))
                    .setFrameRateRange(Range(FPS, FPS))
                    .camera2Interop {
                        setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                        setRepeatingCaptureCallback(callbackExecutor, captureCallback)
                    }
                    .build()
                p.unbindAll()
                val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, session)
                camera = cam
                cam.cameraControl.setZoomRatio(zoomGuard.target)
                // CameraX resets zoom to 1.0 whenever the camera closes (app in background, Share sheet, screen off).
                // Set it again on every reopen; ZoomGuard catches any other drift.
                stillSize = still?.resolutionInfo?.resolution
                logical = runCatching { cam.cameraInfo.cameraCharacteristics }.getOrNull() // D-054: exposure limits
                // D-054: options set before an unbind (app in the background mid-capture: the reset found no camera)
                // must not carry AE-off into the survey; clearing keys that are not set does nothing
                if (exposureKeys.isNotEmpty()) setExposure(null)
                cam.cameraInfo.cameraState.removeObservers(owner) // a re-bind (auto-capture toggled) must not stack observers
                cam.cameraInfo.cameraState.observe(owner) { st ->
                    if (st.type == CameraState.Type.OPEN) {
                        zoomGuard.onCameraOpened(SystemClock.elapsedRealtimeNanos())
                        applySurveyZoom()
                    }
                    // Phase 8 (D-051): camera in use by another app, disabled, failed: shown in the HUD and logged.
                    val err = st.error?.let { CameraErrors.describe(it.code) }
                    if (err != cameraError || st.type != lastStateType) {
                        com.motionscout.perf.AppLog.i("CAMERA", "state ${st.type}" + (err?.let { " error ${it.name}: ${it.message}" } ?: ""))
                    }
                    if (err != null && err != cameraError) errorsSeen += err.name
                    cameraError = err; lastStateType = st.type
                }
                lastError = null
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Phase 8 (D-051): the camera's current error (null: none), and every kind seen since start. */
    @Volatile var cameraError: CameraErrors.Info? = null; private set
    val errorsSeen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var lastStateType: CameraState.Type? = null

    fun unbind() {
        provider?.unbindAll()
        camera = null; imageCapture = null
    }

    fun shutdown() { unbind(); analysisExecutor.shutdown(); callbackExecutor.shutdown(); stillExecutor.shutdown() }

    /** Whether frames must carry chroma (I420); otherwise only the Y plane is copied (GRAY8). */
    @Volatile var wantChroma: () -> Boolean = { false }

    private fun analyze(img: ImageProxy) {
        val arrival = SystemClock.elapsedRealtimeNanos()
        var closed = false
        try {
            val w = img.width; val h = img.height
            analysisSize = Size(w, h)
            val (y, u, v) = img.planes
            // Colour for the detector and for colour (FULL) clips; motion analysis uses Y alone (D-036).
            val colour = wantChroma()
            val data = if (colour) PlanePacker.toI420(
                y.buffer, y.rowStride, y.pixelStride, u.buffer, u.rowStride, u.pixelStride,
                v.buffer, v.rowStride, v.pixelStride, w, h,
            ) else PlanePacker.toGray(y.buffer, y.rowStride, y.pixelStride, w, h)
            val ts = img.imageInfo.timestamp
            val frame = Frame(ts, w, h, if (colour) PixelFormat.I420 else PixelFormat.GRAY8, data, img.imageInfo.rotationDegrees, metaCache.get(ts), arrival)
            img.close(); closed = true
            bus.publish(frame)
            stats.onFrame(frame, SystemClock.elapsedRealtimeNanos() - arrival)
        } catch (e: Throwable) {
            lastError = "analyze: ${e.javaClass.simpleName}: ${e.message}"
            if (!closed) img.close()
        }
    }

    companion object {
        /**
         * 4:3 like the sensor, in every back camera's YUV list (probe). 1280×960 (1.2 MP, D-036): the small-object path
         * runs at this resolution; the flow path still downsizes to 320×240.
         */
        val ANALYSIS_SIZE = Size(1280, 960)
        /** Longest an AF / AE point is held (s): the waits of one attempt and its burst fit in it (3 s could end inside a burst, D-060). */
        const val FOCUS_HOLD_S = 6L
        /** Fixed 30 fps: in the probe's AE range list ("30-30"); prevents low-light drops to 15 fps. */
        const val FPS = 30
        /** One frame at the survey's 30 fps (ns): the frame duration kept while the exposure is manual (D-054). */
        const val FRAME_NS = 1_000_000_000L / FPS
        /** Still size when the profile has no JPEG size (the probe's 4:3 maximum on Mark's phone). */
        val STILL_FALLBACK_SIZE = Size(4096, 3072)
    }
}
