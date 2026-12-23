package com.motionscout.camera

import com.motionscout.core.ignoreFailure
import androidx.core.content.edit
import android.content.ContentValues
import android.content.Context
import android.hardware.SensorManager
import android.net.Uri
import com.motionscout.motion.gpu.AndroidGl
import com.motionscout.motion.gpu.GlThread
import com.motionscout.motion.gpu.GpuChangeDetector
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.motionscout.BuildConfig
import com.motionscout.bundle.BundleManifest
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectSummary
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.LiteRtRunner
import com.motionscout.probe.ModelLabels
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionSummary
import com.motionscout.motion.MotionWorker
import com.motionscout.pipeline.GyroAlignment
import com.motionscout.pipeline.ClipPreset
import com.motionscout.pipeline.ClipRecorder
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.PipelineSummary
import com.motionscout.pipeline.PixelFormat
import com.motionscout.pipeline.SessionStats
import com.motionscout.probe.ProbeJson
import com.motionscout.settings.withSensitivity
import com.motionscout.profile.DeviceCameraProfile
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Everything the survey screen owns: camera, bus, gyro, thermal, recorder, stats. */
class SurveySession(private val context: Context) {
    val profile: DeviceCameraProfile = DeviceProfileProvider.get(context)
    val bus = FrameBus()
    val stats = SessionStats()
    val gyro = LiveGyro(context.getSystemService(SensorManager::class.java))
    val accel = LiveAccel(context.getSystemService(SensorManager::class.java))
    val thermal = ThermalMonitor(context)
    val camera = SurveyCamera(context, profile, bus, stats)
    val recorder = ClipRecorder(gyro.buffer, metaResolver = camera.metaCache::get, accel = accel.buffer)
    private val clips = ArrayList<ClipInfo>()
    @Volatile var lastClipUri: Uri? = null; private set

    val expectedSurveyLens: String? = profile.lenses.firstOrNull { it.role == com.motionscout.profile.LensRole.ULTRAWIDE }?.id

    private val openCvLoaded = org.opencv.android.OpenCVLoader.initLocal()

    /**
     * Phase 3 (D-044): detectors + scene model on their own thread, fed by the motion results (null without OpenCV,
     * which the preprocessing uses). [detectEnabled] pauses it (and the colour frames it needs).
     */
    private val detectExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "detect") }
    private val runner = LiteRtRunner(context)
    val detection: DetectionPipeline? = if (!openCvLoaded) null else runCatching {
        val labels = ProbeJson.decodeFromString(ModelLabels.serializer(), context.assets.open("models/labels.json").bufferedReader().use { it.readText() }).models
        DetectionPipeline(
            runner,
            names = mapOf(
                DetectModel.COCO to labels.getValue(DetectModel.COCO.asset),
                DetectModel.OPEN_VOCAB to labels.getValue(DetectModel.OPEN_VOCAB.asset),
            ),
            // D-061: the full-size detector for tiny people, while it is fast enough
            schedCfg = com.motionscout.detect.SchedulerConfig(fullRes = true),
            executor = detectExec,
        )
    }.getOrNull()
    @Volatile var detectEnabled = true
    /** Detectors on the GPU (CPU as fallback) or on the CPU only: the device check compares their latency (D-044). */
    @Volatile var detectGpu = true
        set(v) { field = v; reloadDetectors() }
    /** Phase 8 (D-051): NPU first (then GPU, then CPU); off until device check P3 shows it works. */
    @Volatile var detectNpu = false
        set(v) { field = v; reloadDetectors() }
    @Volatile var npuNote: String? = null; private set
    private fun reloadDetectors() {
        val npu = detectNpu; val gpu = detectGpu
        detectExec.execute {
            ignoreFailure {
                // Review (D-051): logged first, so a native crash while compiling for the NPU leaves its trace in the log.
                com.motionscout.perf.AppLog.i("DETECT", "loading the detectors: npu=$npu gpu=$gpu")
                runner.setAccelerators(npu, gpu); runner.warmUp(WARM_UP); detection?.let { d -> d.fullRes.reset(); d.rates = d.rates.copy(fullRes = perf.policy.knobs.detectFullRes) }
                npuNote = runner.npuNote
                com.motionscout.perf.AppLog.i("DETECT", "accelerators npu=$npu gpu=$gpu: " + DetectModel.entries.joinToString { "${it.name} ${runner.backend(it)}" })
            }
        }
    }

    /** Phase 4 (D-046): stable track ids, 3D motion vector and prediction, fed by the motion thread. */
    val tracking = com.motionscout.track.TrackingStage()

    /** Phase 5 (D-048): the pinhole model of the phone's cameras, from the profile (lens, zoom, stream size). */
    val cameraModel = com.motionscout.distance.CameraModel(profile)
    /** Phase 5: distance ± σ per confirmed track, on the motion thread after detection. */
    val distance = com.motionscout.distance.DistanceStage(cameraModel,
        com.motionscout.distance.SizePriorTable.parse(context.assets.open(com.motionscout.distance.SizePriorTable.ASSET).bufferedReader().use { it.readText() }))

    /**
     * Phase 5 zoom test (D-048, until Phase 6's auto-zoom): the camera goes to the optical maximum (the telephoto's
     * switch-in ratio from the probe) and, every [FOCUS_EVERY_NS], puts the AF region on the confirmed track nearest the
     * centre; the focus distance it locks on is that track's second distance estimate.
     */
    @Volatile var zoomTest = false; private set
    @Volatile var focusNote: String? = null; private set
    private var lastFocusNs = Long.MIN_VALUE / 2
    @Volatile private var focusBusy = false

    fun toggleZoomTest() {
        if (!zoomTest && autoCaptureOn) toggleAutoCapture() // one of the two drives the zoom
        zoomTest = !zoomTest
        distance.afRequest = null; focusNote = null
        if (zoomTest) camera.setZoom(profile.opticalMaxZoomRatio) else { camera.cancelFocus(); camera.setZoom(camera.surveyZoom) }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Phase 6 (D-049): the capture state machine's view of the camera. */
    private val captureCamera = object : com.motionscout.capture.CaptureCamera {
        override fun setZoom(ratio: Double) { main.post { camera.setZoom(ratio.toFloat()) } }
        override fun focus(trackId: Int, xNorm: Double, yNorm: Double, sizeNorm: Double, done: (Boolean) -> Unit): Boolean {
            val m = camera.metaCache.latest
            val lens = cameraModel.lensFor(m?.physicalCameraId, m?.zoomRatio?.toDouble())
            if (lens == null || !lens.hasAutofocus) {
                // D-054: no AF on this lens, but AE still meters on the object
                main.post { camera.meterOn(xNorm.toFloat(), yNorm.toFloat(), sizeNorm.toFloat()) }
                return false
            }
            main.post {
                camera.focusOn(xNorm.toFloat(), yNorm.toFloat(), sizeNorm.toFloat(), meterExposure = true) { ok, at ->
                    // the lock is also the Phase 5 focus-distance reading for this track ("re-estimate after zooming")
                    if (ok) distance.afRequest = com.motionscout.distance.AfRequest(trackId, xNorm, yNorm, at)
                    done(ok)
                }
            }
            return true
        }
        override fun takePicture(done: (com.motionscout.capture.StillResult) -> Unit) = camera.takePicture(done)
        // D-054: the setting off: no limits, so no plan (AE and AF still meter on the object)
        override fun exposureLimits(lensId: String?) = if (settings.objectExposure) camera.exposureLimits(lensId) else null
        override val stillLongSide: Int? get() = camera.stillSize?.let { maxOf(it.width, it.height) }
        override fun setExposure(plan: com.motionscout.capture.ExposurePlan?, applied: (Boolean) -> Unit) { main.post { camera.setExposure(plan, applied) } }
        override fun releaseFocus() { main.post { camera.cancelFocus() } }
    }

    /** Width / height of the sensor in sensor orientation (the main lens's active array; 4:3 on Mark's phone). */
    private val sensorAspect: Double = profile.lens(com.motionscout.profile.LensRole.MAIN)?.let { l ->
        val w = l.activeArrayWidth ?: l.pixelArrayWidth; val h = l.activeArrayHeight ?: l.pixelArrayHeight
        if (w != null && h != null && h > 0) w.toDouble() / h else null
    } ?: (4.0 / 3.0)

    /**
     * Phase 7 (D-050): the SeenGallery (captured objects, in Room) and the appearance embedder on its own thread. The
     * session id and the re-capture setting live in SharedPreferences, so a session lasts until Mark resets it.
     */
    private val prefs = context.getSharedPreferences(GALLERY_PREFS, Context.MODE_PRIVATE)
    /**
     * Phase 9 (D-052): the user's settings, read once per survey screen (the screen, and this session, are made anew
     * when coming back from the settings). The Phase 7 re-capture preference moves into them once.
     */
    private val settingsStore = com.motionscout.settings.PrefsSettingsStore(context)
    @Volatile var settings: com.motionscout.settings.AppSettings = settingsStore.load().let { s ->
        if (!prefs.contains(PREF_RECAPTURE_MIN)) s
        else s.copy(recaptureAfterMin = prefs.getInt(PREF_RECAPTURE_MIN, 0).takeIf { it > 0 }).also {
            settingsStore.save(it); prefs.edit { remove(PREF_RECAPTURE_MIN) }
        }
    }
        private set
    /** Phase 9: the phone's position for the photos' EXIF, only while "GPS in EXIF" is on. */
    val location = LiveLocation(context)
    private val dbExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "gallery-db") }
    private val embedExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "embed") }
    private val seenDb = com.motionscout.gallery.SeenDatabase.open(context)
    val gallery = com.motionscout.gallery.SeenGallery(
        com.motionscout.gallery.GalleryConfig(recaptureAfterMin = settings.recaptureAfterMin),
        store = com.motionscout.gallery.AsyncGalleryStore(com.motionscout.gallery.RoomGalleryStore(seenDb), dbExec) { e -> galleryStoreError = e },
        session = prefs.getLong(PREF_SESSION, 0L).takeIf { it != 0L } ?: System.currentTimeMillis().also { prefs.edit { putLong(PREF_SESSION, it) } },
    )
    @Volatile private var galleryStoreError: String? = null
    private val embedder = if (openCvLoaded) com.motionscout.gallery.LiteRtEmbedder(context) else null
    val galleryStage = com.motionscout.gallery.GalleryStage(gallery, embedder, embedExec)

    /** "Allow re-capture after N minutes" (null: never in this session, the default). */
    var recaptureAfterMin: Int?
        get() = gallery.cfg.recaptureAfterMin
        set(v) {
            settings = settings.copy(recaptureAfterMin = v).also { settingsStore.save(it) }
            synchronized(gallery) { gallery.cfg = gallery.cfg.copy(recaptureAfterMin = v) }
        }

    /** D-065: the technical view of the camera screen, kept for the next time. */
    var technicalView: Boolean
        get() = settings.technicalView
        set(v) { settings = settings.copy(technicalView = v).also { settingsStore.save(it) } }

    /** Session reset (Mark's button): a new session; the old one's gallery rows are deleted. */
    fun resetSession() {
        val id = System.currentTimeMillis()
        prefs.edit { putLong(PREF_SESSION, id) }
        gallery.reset(id)
        autoCapture.clearCaptured()
    }

    private val captures = ArrayList<com.motionscout.capture.CaptureRecord>()
    @Volatile var lastCapture: com.motionscout.capture.CaptureRecord? = null; private set

    /** Phase 6: crops and saves on its own thread. */
    val saver = CaptureSaver(context, lensFor = { job ->
        val z = job.frame.zoom
        val l = cameraModel.lensFor(job.frame.lensId, z)
        com.motionscout.capture.StillLens(job.frame.lensId ?: l?.id, job.frame.focalLengthMm ?: l?.focalLengthMm?.toDouble(), l?.zoomEquivalent?.toDouble())
    }, sensorAspect = sensorAspect, software = "MotionScout ${BuildConfig.VERSION_NAME}", appVersion = BuildConfig.VERSION_NAME, gitSha = BuildConfig.GIT_SHA) { rec ->
        synchronized(captures) { captures += rec; while (captures.size > MAX_CAPTURE_RECORDS) captures.removeAt(0) }
        lastCapture = rec
        if (rec.error == null) gallery.onSaved(rec.trackId, rec.base)
        if (rec.error == null) com.motionscout.perf.AppLog.i("CAPTURE", "saved ${rec.base} #${rec.trackId}") else com.motionscout.perf.AppLog.e("CAPTURE", "save failed #${rec.trackId}: ${rec.error}")
    }

    /**
     * Phase 6 (D-049): SURVEY → CANDIDATE → ZOOMING → CAPTURING → COOLDOWN. Zoom latency: the probe's slowest lens
     * switch (D-005), [DEFAULT_ZOOM_LATENCY_MS] if the probe has none.
     */
    val autoCapture = com.motionscout.capture.AutoCapture(
        captureCamera, surveyZoom = camera.surveyZoom.toDouble(), opticalMax = profile.opticalMaxZoomRatio.toDouble(),
        zoomLatencyMs = profile.maxSwitchLatencyMs ?: DEFAULT_ZOOM_LATENCY_MS, sensorAspect = sensorAspect,
        expectedLens = { z -> cameraModel.lensFor(null, z)?.id },
        sink = { job -> galleryStage.onCaptured(job); job.with?.let { galleryStage.onCapturedWith(job, it) }; saver.enqueue(job) },
    ).also { a ->
        a.dedup = gallery
        val s = settings
        a.filter = com.motionscout.capture.CaptureFilter(allow = s::captureAllowed, minObjectPx = s.minObjectPx, maxZoom = s.maxZoom)
        saver.saveFull = s.saveFullStill
        if (s.gpsInExif) saver.location = location::fix
    }
    @Volatile var autoCaptureOn = false; private set

    /** Main thread. Auto-capture on (binds the still use case: the camera restarts) or off (back to the survey zoom). */
    fun toggleAutoCapture() {
        autoCaptureOn = !autoCaptureOn
        if (autoCaptureOn && zoomTest) toggleZoomTest()
        camera.setCaptureEnabled(autoCaptureOn)
        autoCapture.setEnabled(autoCaptureOn)
        if (!autoCaptureOn) { camera.cancelFocus(); camera.setZoom(camera.surveyZoom) }
    }

    private var lastZoom: Float? = null
    private var lastLens: String? = null

    /** Motion thread: while zoomed, now and then an AF action on the track nearest the centre. */
    private fun maybeFocus(tf: com.motionscout.track.TrackFrame, meta: com.motionscout.pipeline.FrameMeta?) {
        if (!zoomTest || focusBusy) return
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        if (now - lastFocusNs < FOCUS_EVERY_NS) return
        val z = meta?.zoomRatio ?: return
        if (kotlin.math.abs(z - camera.zoomGuard.target) > 0.05f) return // the zoom has not arrived yet
        val lens = cameraModel.lensFor(meta.physicalCameraId, z.toDouble())
        if (lens == null || !lens.hasAutofocus) { focusNote = "lens ${lens?.id ?: "?"} is fixed-focus: no focus distance"; return }
        val t = tf.shown.filter { it.seen }.minByOrNull { kotlin.math.hypot(it.cx - tf.width / 2.0, it.cy - tf.height / 2.0) } ?: return
        val x = (t.cx / tf.width).toFloat().coerceIn(0f, 1f); val y = (t.cy / tf.height).toFloat().coerceIn(0f, 1f)
        lastFocusNs = now; focusBusy = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            camera.focusOn(x, y) { ok, at ->
                focusBusy = false
                if (ok) distance.afRequest = com.motionscout.distance.AfRequest(t.id, x.toDouble(), y.toDouble(), at)
                focusNote = if (ok) "AF locked on #${t.id}" else "AF did not converge on #${t.id}"
            }
        }
    }

    /**
     * Phase 8 (D-051): lowers the rates of detection, scene, open vocabulary, change stage and appearance crops when
     * the phone heats up or frames come too slowly; records the soak rows; watches free storage.
     */
    val perf = com.motionscout.perf.PerfMonitor(
        context, thermalStatus = { thermal.status }, headroom = { thermal.headroom() }, fps = { motion?.fps()?.takeIf { it > 0 } },
        // Detector passes only (full frame and crops); scene-only passes run the small scene model.
        detectPasses = { detection?.summary()?.passes?.filterKeys { it != "SCENE" }?.values?.sum() },
        captures = { synchronized(captures) { captures.size } }, galleryEntries = { gallery.entries().size },
        apply = { k -> applyKnobs(k) },
    )

    private fun applyKnobs(k: com.motionscout.perf.PerfKnobs) {
        // D-061: the frame rate fell while the full-size detector shared the GPU: do without it, rather than try again every 30 s
        if (!k.detectFullRes && perf.policy.reason.startsWith("slow")) detection?.fullRes?.giveUp("the motion stage fell behind")
        detection?.let { d -> d.rates = d.schedCfg.copy(everyFrames = k.detectEveryFrames, sceneEveryFrames = k.sceneEveryFrames, openVocabEveryPasses = k.openVocabEveryPasses, fullRes = k.detectFullRes) }
        motion?.engine?.changeWidthCap = k.changeMaxWidth
        synchronized(gallery) { gallery.cfg = gallery.cfg.copy(everyFrames = k.embedEveryFrames, perFrame = k.embedPerFrame) }
    }

    /** Phase 2: ego-motion-compensated motion segmentation, on its own thread (null if OpenCV failed to load). */
    val motion: MotionWorker? = if (openCvLoaded) MotionWorker(
        MotionEngine(
            // Phase 9 (D-052): the sensitivity setting scales the noise multiples of the flow and change stages.
            cfg = com.motionscout.motion.MotionConfig().withSensitivity(settings.sensitivity),
            // D-048: the field of view of the frame's lens at its zoom (calibration first), not the lens's nominal full view.
            hFovFor = { f ->
                f.meta?.physicalCameraId?.let { id -> cameraModel.focalPx(id, f.meta.zoomRatio?.toDouble(), f.width, f.height)?.hFovDeg }
            },
            gyro = { t0, t1 ->
                // Integrate the live gyro over the frame interval (small margin so interpolation has samples on both sides).
                val samples = gyro.buffer.range(t0 - GYRO_MARGIN_NS, t1 + GYRO_MARGIN_NS)
                if (samples.size < 2) null else GyroAlignment(samples).integrate(t0, t1)
            },
            // D-043: steps from the accelerometer tell the motion stage that the phone travels.
            accel = { t0, t1 -> accel.buffer.range(t0, t1) },
            // D-037: change stage on the GPU (OpenGL ES 3.1 compute); falls back to the CPU if it can't start.
            gpuChange = { c -> if (c.gpuChange) GpuChangeDetector(c, GlThread("motion-gpu") { AndroidGl() }) else error("GPU change stage off in MotionConfig") },
        ),
        // Phase 4 (D-046): tracks over the motion blobs on the motion thread; detection labels follow the track ids.
        onResult = { r ->
            val meta = camera.metaCache.get(r.timestampNs)
            // D-056: zoomed in past the survey view (a capture): tracks out of the narrower view are kept, not deleted
            val zoomedIn = meta?.zoomRatio?.let { it > camera.surveyZoom * 1.03f } ?: false
            // D-059: the detections of the passes finished since the last frame: the objects are followed by them
            if (detectEnabled) detection?.let { tracking.onDetector(it.takePasses()) }
            val t = tracking.onMotion(r, zoomedIn)
            if (detectEnabled) detection?.onMotion(r, t.blobs)
            // Phase 5 (D-048): distances from this frame's labels and camera metadata.
            // Review pass (D-048): the world's vertical from gravity; the app is locked to portrait, the phone may not be.
            val vertical = com.motionscout.distance.Upright.cameraVertical(
                accel.buffer.range(r.timestampNs - distance.cfg.gravityWindowNs, r.timestampNs), MotionEngine.DEFAULT_GYRO_AXES)
            val labels = if (detectEnabled) detection?.labels.orEmpty() else emptyMap()
            val df = distance.onFrame(t.tracks, meta, r.rotationDegrees, labels, vertical)
            maybeFocus(t.tracks, meta)
            // Phase 6 (D-049): a zoom step or lens switch moves everything in the image: the scene map is stale.
            // Review pass: a result that lacks the key (null) is no change; the last known value is kept.
            if (meta != null) {
                val z = meta.zoomRatio; val l = meta.physicalCameraId
                if ((z != null && lastZoom != null && z != lastZoom) || (l != null && lastLens != null && l != lastLens)) detection?.onCameraChange(r.timestampNs)
                if (z != null) lastZoom = z
                if (l != null) lastLens = l
            }
            // Phase 7 (D-050): the gallery follows the camera and the tracks; new tracks' crops are embedded and checked.
            galleryStage.onTracks(t, labels)
            autoCapture.onFrame(com.motionscout.capture.CaptureFrame(t.tracks, meta?.zoomRatio?.toDouble(), meta?.physicalCameraId,
                meta?.focalLengthMm?.toDouble(), r.rotationDegrees, labels, df.tracks, meta?.exposureTimeNs, meta?.sensitivityIso, meta?.aeState, t.camera))
            // Phase 8 (D-051): heat and speed policy, soak record, storage guard.
            perf.onFrame(r.stageMs["total"])
            autoCapture.hold = if (perf.storageState == com.motionscout.perf.StorageGuard.State.FULL) "storage full" else null
        },
    ) else null
    val motionLoadError: String? = if (motion == null) "OpenCVLoader.initLocal() returned false" else null
    val detectLoadError: String? = when {
        !openCvLoaded -> "OpenCV not loaded"
        detection == null -> "labels.json missing or unreadable"
        else -> null
    }

    init {
        // Detection needs colour (COCO models on grey lose accuracy); the motion stage reads the luma plane only.
        camera.wantChroma = { recorder.wantsChroma || (detectEnabled && detection != null) }
        bus.subscribe("clip-recorder", recorder::onFrame)
        detection?.let { d ->
            bus.subscribe("detect", d::onFrame)
            // First GPU compiles take ~2 s per model (D-006): do them on the detection thread now, not on the first object.
            detectExec.execute { ignoreFailure { runner.warmUp(WARM_UP) } }
        }
        motion?.let { m -> bus.subscribe("motion", m::submit) }
        bus.subscribe("gallery", galleryStage::onFrame)
        dbExec.execute { gallery.load() }
    }

    private var running = false
    /**
     * Phase 8 (D-051): foreground. Called on the screen's ON_START (also after screen off, Home, another app); safe to
     * call twice. The camera follows the lifecycle by itself (CameraX).
     */
    @Synchronized fun start() {
        if (running) return
        running = true; gyro.start(); accel.start(); thermal.start()
        if (settings.gpsInExif) location.start()
        com.motionscout.perf.AppLog.i("LIFE", "foreground")
    }
    /** Background (ON_STOP: Home, screen off, another app on top): sensors off, a clip stops, the gallery is stored. */
    @Synchronized fun stop() {
        if (!running) return
        running = false; recorder.stop(); gyro.stop(); accel.stop(); thermal.stop(); location.stop()
        gallery.flush()
        com.motionscout.perf.AppLog.i("LIFE", "background (captures ${synchronized(captures) { captures.size }}, level ${perf.policy.level})")
    }
    fun shutdown() {
        location.shutdown()
        motion?.shutdown()
        saver.shutdown()
        detectExec.execute { detection?.close() ?: runner.close() }
        detectExec.shutdown()
        embedExec.execute { embedder?.close() }
        embedExec.shutdown()
        gallery.flush()
        dbExec.execute { seenDb.close() }
        dbExec.shutdown()
    }

    /** Records [seconds] of frames; [onDone] gets a line for the log. */
    fun record(seconds: Int, preset: ClipPreset, onDone: (String) -> Unit): Boolean {
        val src = camera.analysisSize ?: return false
        // Phase 8 (D-051): no clip below the storage stop line (a FULL clip is ≈ 460 KB per frame).
        if (perf.storageState == com.motionscout.perf.StorageGuard.State.FULL) { onDone("clip refused: storage almost full"); return false }
        val (w, h, fmt) = when (preset) {
            ClipPreset.SMALL -> Triple(src.width / 4, src.height / 4, PixelFormat.GRAY8)
            ClipPreset.COMPACT -> Triple(src.width / 2, src.height / 2, PixelFormat.GRAY8)
            ClipPreset.FULL -> Triple(src.width, src.height, PixelFormat.I420)
        }
        val name = "motionscout_clip_${stamp()}_${preset.name.lowercase()}_${seconds}s.zip"
        val dir = File(context.cacheDir, "clips").apply { mkdirs() }
        val header = BundleManifest(
            createdAtUtc = Instant.now().toString(), appGitSha = BuildConfig.GIT_SHA, deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            preset = preset.name, width = w, height = h, format = fmt, sourceWidth = src.width, sourceHeight = src.height,
            zoomRatioRequested = camera.surveyZoom, cameraTimestampSourceRealtime = profile.timestampRealtime,
        )
        return recorder.start(File(dir, name), header, preset, seconds * 1_000_000_000L) { r ->
            val line = try {
                val m = r.manifest ?: error(r.error ?: "unknown error")
                val uri = publish(r.file, name, "application/zip", "clips")
                lastClipUri = uri
                val info = ClipInfo(name, m.frameCount, m.droppedFrames, m.gyroCount, r.file.length(), m.width, m.height, m.format.name, m.accelCount)
                synchronized(clips) { clips += info }
                "clip saved Download/MotionScout/clips/$name: ${m.frameCount} frames, ${m.droppedFrames} dropped, ${m.gyroCount} gyro, ${m.accelCount} accel, ${r.file.length() / 1024} KiB"
            } catch (e: Exception) {
                "clip FAILED: ${e.message}"
            } finally {
                r.file.delete()
            }
            onDone(line)
        }
    }

    /** Diagnostics export: Phase 1 pipeline numbers plus Phase 2 motion analysis (for the device checks). */
    fun exportReport(): String {
        val report = Phase1Report(
            createdAtUtc = Instant.now().toString(), appGitSha = BuildConfig.GIT_SHA,
            device = "${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} ${Build.VERSION.INCREMENTAL}",
            logicalCameraId = profile.logicalCameraId, surveyZoomRequested = camera.surveyZoom,
            expectedSurveyPhysicalId = expectedSurveyLens,
            analysisSize = camera.analysisSize?.let { "${it.width}x${it.height}" },
            cameraFpsNow = stats.cameraFps(), pipeline = stats.summary(),
            gyroSamplesBuffered = gyro.buffer.count(), thermalStatusNow = thermal.statusName(),
            thermalStatusesSeen = thermal.seen.sorted(), thermalHeadroom10s = thermal.headroom().takeUnless { it.isNaN() },
            clips = synchronized(clips) { clips.toList() }, lastError = camera.lastError,
            zoomReapplies = camera.zoomGuard.reapplies, offTargetZoomResults = camera.zoomGuard.offTargetResults,
            busSubscribers = bus.subscriptions.map { "${it.name}: frames=${it.frames} errors=${it.errors}" },
            motion = motion?.let { m ->
                MotionReport(
                    fpsNow = m.fps(), processed = m.processed, skipped = m.skipped, errors = m.errors, lastError = m.lastError,
                    summary = m.summary(),
                )
            },
            motionLoadError = motionLoadError,
            detection = detection?.summary(),
            tracking = if (motion != null) tracking.summary() else null,
            distance = if (motion != null) distance.summary() else null,
            distanceFocal = camera.analysisSize?.let { a -> cameraModel.table(a.width, a.height, profile.switchUpRatios.values.sorted().map { it.toDouble() } + profile.opticalMaxZoomRatio.toDouble()) },
            sizePriorsVersion = distance.priors.version,
            distanceTracks = distance.latest?.tracks?.values?.sortedBy { it.id },
            autoCaptureOn = autoCaptureOn,
            capture = autoCapture.summary(),
            captures = synchronized(captures) { captures.toList() },
            stillSize = camera.stillSize?.let { "${it.width}x${it.height}" },
            tracksBridged = tracking.bridged,
            gallery = gallery.summary().let { g -> if (galleryStoreError != null && g.lastError == null) g.copy(lastError = galleryStoreError) else g },
            galleryEmbedder = embedder?.loadError ?: if (embedder == null) "OpenCV not loaded" else "CPU",
            galleryBusyFrames = galleryStage.busyFrames,
            detectEnabled = detectEnabled,
            detectGpu = detectGpu,
            detectNpu = detectNpu,
            npuNote = npuNote,
            perf = perf.report(),
            cameraError = camera.cameraError?.let { "${it.name}: ${it.message}" },
            cameraErrorsSeen = camera.errorsSeen.toList(),
            settings = settings, location = if (settings.gpsInExif) location.note else "off",
        )
        val json = ProbeJson.encodeToString(Phase1Report.serializer(), report)
        val name = "motionscout_report_${stamp()}.json"
        val tmp = File(context.cacheDir, name).apply { writeText(json) }
        publish(tmp, name, "application/json", "")
        tmp.delete()
        return name
    }

    /** Phase 8 (D-051): the app log (all rotated files, oldest first) to Download/MotionScout/logs. */
    fun exportLogs(): String {
        val text = com.motionscout.perf.AppLog.file?.readAll() ?: error("no log file")
        val name = "motionscout_log_${stamp()}.txt"
        val tmp = File(context.cacheDir, name).apply { writeText(text) }
        try { publish(tmp, name, "text/plain", "logs") } finally { tmp.delete() }
        return name
    }

    private fun publish(src: File, name: String, mime: String, sub: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MotionScout" + if (sub.isEmpty()) "" else "/$sub")
        }
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "MediaStore insert failed" }
        context.contentResolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 1 shl 16) } }
        return uri
    }

    private companion object {
        const val GYRO_MARGIN_NS = 20_000_000L
        /** Loaded at the start; the full-size detector first, as it leads the following (D-061). */
        val WARM_UP = listOf(DetectModel.COCO_FULL, DetectModel.COCO, DetectModel.OPEN_VOCAB, DetectModel.SCENE, DetectModel.WHO)
        /** Zoom test: a new AF action at most this often (CameraX keeps a lock 3 s). */
        const val FOCUS_EVERY_NS = 2_000_000_000L
        /** Lens-switch latency when the probe measured none (D-005 measured 340 ms median, 379 ms max on Mark's phone). */
        const val DEFAULT_ZOOM_LATENCY_MS = 400.0
        const val MAX_CAPTURE_RECORDS = 200
        const val GALLERY_PREFS = "gallery"
        const val PREF_SESSION = "session"
        const val PREF_RECAPTURE_MIN = "recaptureAfterMin"
    }

    private fun stamp() = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
}

@Serializable
data class ClipInfo(val name: String, val frames: Int, val dropped: Int, val gyroSamples: Int, val bytes: Long, val width: Int, val height: Int, val format: String,
                    val accelSamples: Int = 0)

@Serializable
data class Phase1Report(
    val createdAtUtc: String,
    val appGitSha: String,
    val device: String,
    val logicalCameraId: String,
    val surveyZoomRequested: Float,
    val expectedSurveyPhysicalId: String?,
    val analysisSize: String?,
    val cameraFpsNow: Double,
    val pipeline: PipelineSummary,
    val gyroSamplesBuffered: Int,
    val thermalStatusNow: String,
    val thermalStatusesSeen: List<String>,
    val thermalHeadroom10s: Float?,
    val clips: List<ClipInfo>,
    val lastError: String?,
    val busSubscribers: List<String>,
    /** Times the survey zoom was requested again (camera reopened, or results off target for 0.5 s). */
    val zoomReapplies: Int = 0,
    /** Capture results whose zoom ratio was not the survey zoom. */
    val offTargetZoomResults: Long = 0,
    /** Phase 2 motion analysis (null if OpenCV did not load). */
    val motion: MotionReport? = null,
    val motionLoadError: String? = null,
    /** Phase 3 detection, classification and scene context (D-044); null without OpenCV. */
    val detection: DetectSummary? = null,
    val detectEnabled: Boolean = false,
    /** The HUD switch: GPU (with CPU fallback) or CPU only. */
    val detectGpu: Boolean = true,
    val detectNpu: Boolean = false,
    val npuNote: String? = null,
    /** Phase 8 (D-051): heat and speed policy, soak rows, storage. */
    val perf: com.motionscout.perf.PerfReport? = null,
    val cameraError: String? = null,
    val cameraErrorsSeen: List<String> = emptyList(),
    /** Phase 9 (D-052): the settings in force, and the location source for GPS in EXIF. */
    val settings: com.motionscout.settings.AppSettings? = null,
    val location: String? = null,
    /** Phase 4 tracking (D-046); null without OpenCV. */
    val tracking: com.motionscout.track.TrackSummary? = null,
    /** Phase 5 distance (D-048): measurements, focus outcomes, shown distances; null without OpenCV. */
    val distance: com.motionscout.distance.DistanceSummary? = null,
    /** Focal length of the analysis stream per lens at the zoom ratios the sweep switched lenses (and the optical max). */
    val distanceFocal: List<com.motionscout.distance.FocalPx>? = null,
    val sizePriorsVersion: Int? = null,
    /**
     * Phase 5 task 5 ("distance ± uncertainty … in capture metadata"): every confirmed track's distance at export time,
     * with this frame's size and focus measurements and their fusion. Phase 6's photo sidecar takes the same record.
     */
    val distanceTracks: List<com.motionscout.distance.TrackDistance>? = null,
    /** Phase 6 (D-049): auto-capture switch, the state machine's counters, the saved captures and the still size bound. */
    val autoCaptureOn: Boolean = false,
    val capture: com.motionscout.capture.CaptureSummary? = null,
    val captures: List<com.motionscout.capture.CaptureRecord> = emptyList(),
    val stillSize: String? = null,
    /** Lens switches the tracks were carried across (Phase 6 task 3). */
    val tracksBridged: Int = 0,
    /** Phase 7 (D-050): the SeenGallery's counters (entries, checks, matches, why candidates were refused, cosines). */
    val gallery: com.motionscout.gallery.GallerySummary? = null,
    /** The appearance embedder's accelerator ("CPU") or why it did not load. */
    val galleryEmbedder: String? = null,
    /** Motion frames that came while an embedding job ran (no crops taken). */
    val galleryBusyFrames: Long = 0,
)

@Serializable
data class MotionReport(
    /** Frames analysed per second at export time (motion runs on its own thread, on the newest frame). */
    val fpsNow: Double,
    val processed: Long,
    /** Frames that arrived while the engine was busy and were skipped. */
    val skipped: Long,
    val errors: Long,
    val lastError: String?,
    /** Ego-motion methods, blobs per frame and per-stage ms (median/p95) over the last ≤1800 analysed frames. */
    val summary: MotionSummary,
)
