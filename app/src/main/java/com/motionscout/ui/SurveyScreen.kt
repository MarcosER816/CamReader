package com.motionscout.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.motionscout.BuildConfig
import com.motionscout.camera.SurveySession
import com.motionscout.gallery.MediaStoreCaptures
import com.motionscout.pipeline.ClipPreset
import com.motionscout.probe.ProbeExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

private const val CLIP_SECONDS = 10

/**
 * Survey screen: full-screen, edge-to-edge, immersive, screen kept on, portrait-locked (manifest). Preview at the
 * survey zoom (widest FOV) with the overlay; status and controls beside it (D-065: [SurveyLayout]); the debug HUD is the
 * technical view, everything else is in the tools sheet. [auto]: photos were on when this screen was left.
 */
@Composable
fun SurveyScreen(activity: ComponentActivity, auto: Boolean, onAuto: (Boolean) -> Unit, onOpen: (String) -> Unit) {
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; asked = true }
    // Phase 8 (D-051): the permission can be revoked in Settings while the app is in the background; check on every
    // resume (Android usually restarts the process then, but not always for a one-time grant that expired).
    androidx.compose.runtime.DisposableEffect(activity) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                if (now != granted) { com.motionscout.perf.AppLog.i("LIFE", "camera permission ${if (now) "granted" else "revoked"}"); granted = now }
            }
        }
        activity.lifecycle.addObserver(o)
        onDispose { activity.lifecycle.removeObserver(o) }
    }

    if (granted) {
        SurveyContent(activity, auto, onAuto, onOpen)
    } else {
        // After a refusal Android may stop showing the dialog, so offer app settings too.
        CameraPermission(
            blocked = asked && !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA),
            onAsk = { permission.launch(Manifest.permission.CAMERA) },
            onSettings = { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) },
        )
    }
}

/** Before the first picture: what the app does, and why it needs the camera. Coming back from the phone's settings is noticed by itself. */
@Composable
fun CameraPermission(blocked: Boolean, onAsk: () -> Unit, onSettings: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically)) {
            Icon(AppIcons.camera, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Text("MotionScout finds what moves and photographs it", style = MaterialTheme.typography.headlineSmall)
            Text("For that it needs the camera. The pictures stay on this phone: the app has no access to the internet.", style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (blocked) Text("Android does not ask again. Open the app's settings and choose Permissions, Camera, Allow.", style = MaterialTheme.typography.bodyLarge)
            Button(onClick = if (blocked) onSettings else onAsk, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(if (blocked) "Open app settings" else "Allow the camera") }
        }
    }
}

/** How long the status line shows what a tool said (ms). */
private const val NOTE_MS = 5_000L
/** No camera picture for this long (ms): "Starting the camera…". */
private const val NO_PICTURE_MS = 1_500L
private const val LAST_PHOTO_PX = 192

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SurveyContent(activity: ComponentActivity, auto: Boolean, onAuto: (Boolean) -> Unit, onOpen: (String) -> Unit) {
    // D-065: photos that were on stay on after a look at the gallery or the settings (each visit makes a new session).
    val session = remember { SurveySession(activity.applicationContext).also { if (auto) it.toggleAutoCapture() } }
    val repo = remember { MediaStoreCaptures(activity.applicationContext) }
    val view = LocalView.current
    var hud by remember { mutableStateOf<List<String>?>(null) }
    var technical by remember { mutableStateOf(session.technicalView) }
    var message by remember { mutableStateOf(SurveyMessage("Starting the camera…")) }
    var note by remember { mutableStateOf<String?>(null) }
    var noteAtMs by remember { mutableLongStateOf(0L) }
    var tools by remember { mutableStateOf(false) }
    var preset by remember { mutableStateOf(ClipPreset.SMALL) }
    var recording by remember { mutableStateOf(false) }
    var clipUri by remember { mutableStateOf<Uri?>(null) }
    var overlay by remember { mutableStateOf(true) }
    var motionResult by remember { mutableStateOf<com.motionscout.motion.MotionResult?>(null) }
    var trackLabels by remember { mutableStateOf<Map<Int, com.motionscout.detect.TrackLabel>>(emptyMap()) }
    var tracks by remember { mutableStateOf<com.motionscout.track.TrackFrame?>(null) }
    var distances by remember { mutableStateOf<Map<Int, com.motionscout.distance.TrackDistance>>(emptyMap()) }
    var zoomTest by remember { mutableStateOf(session.zoomTest) }
    var autoCapture by remember { mutableStateOf(session.autoCaptureOn) }
    var captureStatus by remember { mutableStateOf<com.motionscout.capture.CaptureStatus?>(null) }
    var detectOn by remember { mutableStateOf(session.detectEnabled) }
    var detectGpu by remember { mutableStateOf(session.detectGpu) }
    var detectNpu by remember { mutableStateOf(session.detectNpu) }
    var recapture by remember { mutableStateOf(session.recaptureAfterMin) }
    var lastSaved by remember { mutableStateOf<String?>(null) }
    val lastPhoto by produceState<ImageBitmap?>(null, lastSaved) {
        value = withContext(Dispatchers.IO) { runCatching { repo.latest()?.let { repo.thumbnail(it, LAST_PHOTO_PX) }?.asImageBitmap() }.getOrNull() } ?: value
    }
    fun note(s: String) = activity.runOnUiThread { note = s.replaceFirstChar { it.uppercase() }; noteAtMs = SystemClock.elapsedRealtime() }
    fun syncModes() { autoCapture = session.autoCaptureOn; zoomTest = session.zoomTest; onAuto(autoCapture) }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        val ctl = WindowCompat.getInsetsController(activity.window, view)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        // Phase 8 (D-051): sensors follow the screen's lifecycle (ON_START / ON_STOP: Home, screen off, another app).
        // A newly added observer gets the current state's events, so this also starts the session the first time.
        val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> session.start()
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> session.stop()
                else -> {}
            }
        }
        activity.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            activity.lifecycle.removeObserver(lifecycleObserver)
            session.stop()
            session.camera.shutdown()
            session.shutdown()
            ctl.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(overlay) {
        // Overlay refresh ~15 Hz from the motion thread's newest result (the overlay is a debug view).
        while (overlay) {
            // Phase 4: the tracks and the motion result they were made from (same frame).
            val tm = session.tracking.latest
            motionResult = tm?.motion ?: session.motion?.latest; tracks = tm?.tracks
            // Phase 5: distances by track id (one frame behind the tracks at most; they change slowly).
            distances = session.distance.latest?.tracks.orEmpty()
            trackLabels = if (session.detectEnabled) session.detection?.labels.orEmpty() else emptyMap()
            captureStatus = session.autoCapture.status.takeIf { it.enabled || it.state != com.motionscout.capture.CaptureState.SURVEY }
            delay(66)
        }
        motionResult = null; trackLabels = emptyMap(); tracks = null; distances = emptyMap()
    }

    LaunchedEffect(technical) {
        var frame = 0L; var frameAtMs = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val newest = session.camera.metaCache.latest?.sensorTimestampNs ?: 0L
            if (newest != frame) { frame = newest; frameAtMs = now }
            recording = session.recorder.isRecording
            lastSaved = session.lastCapture?.takeIf { it.error == null }?.base ?: lastSaved
            message = note?.takeIf { now - noteAtMs < NOTE_MS && !recording }?.let { SurveyMessage(it.substringBefore(": "), it.substringAfter(": ", "").ifEmpty { null }) }
                ?: SurveyText.message(facts(session, running = frame != 0L && now - frameAtMs < NO_PICTURE_MS))
            // Only the technical view shows these lines: without it they are not even made.
            hud = if (technical) hudLines(session) else null
            delay(250)
        }
    }

    SurveyLayout(
        SurveyUi(message, autoCapture, zoomTest, recording, lastPhoto, hud),
        onMain = {
            if (zoomTest) session.toggleZoomTest() else session.toggleAutoCapture()
            syncModes()
        },
        onPhotos = { onOpen("gallery") }, onTools = { note = null; tools = true }, onSettings = { onOpen("settings") },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PreviewView(ctx).apply {
                    // FIT_CENTER: show the whole 4:3 survey field of view, letterboxed, never cropped.
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    session.camera.bind(activity, surfaceProvider)
                }
            },
        )
        if (overlay) MotionOverlay(motionResult, Modifier.fillMaxSize(), trackLabels, tracks, distances, captureStatus, session.settings.overlay, technical)
    }

    if (tools) ModalBottomSheet(onDismissRequest = { tools = false }) {
        ToolsContent(
            ToolsUi(technical, overlay, session.detection != null, detectOn, when { detectNpu -> "NPU"; detectGpu -> "GPU"; else -> "CPU" }, recording, CLIP_SECONDS, preset,
                clipUri != null, zoomTest, "${session.profile.opticalMaxZoomRatio}×", recapture, note),
            ToolsActions(
                technical = { technical = !technical; session.technicalView = technical },
                overlay = { overlay = !overlay },
                detect = { detectOn = !detectOn; session.detectEnabled = detectOn },
                // Phase 8 (D-051): GPU (default) → NPU (then GPU, then CPU) → CPU only.
                processor = {
                    when {
                        detectNpu -> { detectNpu = false; detectGpu = false }
                        detectGpu -> detectNpu = true
                        else -> detectGpu = true
                    }
                    session.detectNpu = detectNpu; session.detectGpu = detectGpu
                    note(when { detectNpu -> "detectors: NPU first, then GPU, then CPU"; detectGpu -> "detectors: GPU, then CPU"; else -> "detectors: CPU only" })
                },
                record = {
                    val ok = session.record(CLIP_SECONDS, preset) { line ->
                        note(if (line.startsWith("clip saved")) "test clip saved: Tools, Share bundle sends it (${line.substringAfter(": ")})" else line)
                        activity.runOnUiThread { clipUri = session.lastClipUri }
                    }
                    if (ok) tools = false else note("cannot record: no frames yet or already recording")
                },
                preset = { preset = preset.next() },
                shareClip = { clipUri?.let { ProbeExporter.share(activity, it, "application/zip", "Share clip bundle") } },
                // Phase 5 zoom test (D-048): optical maximum + AF on the track nearest the centre.
                zoomTest = { session.toggleZoomTest(); syncModes(); tools = false },
                // Phase 7 (D-050): a new session (the gallery forgets every object) and the re-capture policy.
                newSession = { session.resetSession(); note("new session: every object may be photographed again") },
                recapture = {
                    val next = RECAPTURE_STEPS[(RECAPTURE_STEPS.indexOf(recapture) + 1) % RECAPTURE_STEPS.size]
                    session.recaptureAfterMin = next; recapture = next
                },
                stats = {
                    runCatching { session.exportReport() }
                        .onSuccess { note("stats saved: Download/MotionScout/$it") }
                        .onFailure { note("stats export failed: ${it.message}") }
                },
                // Phase 8 (D-051): the app log (crash-safe, rotating) to Download/MotionScout/logs.
                logs = {
                    runCatching { session.exportLogs() }
                        .onSuccess { note("log saved: Download/MotionScout/logs/$it") }
                        .onFailure { note("log export failed: ${it.message}") }
                },
                probe = { onOpen("probe") }, about = { onOpen("about") },
            ),
        )
    }
}

private fun facts(s: SurveySession, running: Boolean): SurveyFacts {
    val status = s.autoCapture.status
    val tf = s.tracking.latest
    val rotation = tf?.motion?.rotationDegrees ?: 90
    val ax = status.aimX; val ay = status.aimY
    return SurveyFacts(
        running = running, cameraError = s.camera.cameraError?.message ?: s.camera.lastError.takeIf { !running },
        recognitionError = s.motionLoadError ?: s.detectLoadError.takeIf { s.detection == null },
        storage = s.perf.storageState, saveError = s.lastCapture?.error,
        clip = s.recorder.progress.toDouble().takeIf { s.recorder.isRecording }, zoomTest = s.zoomTest,
        auto = s.autoCaptureOn, state = status.state, target = status.targetId?.let { id -> s.detection?.labels?.get(id)?.cls?.label },
        turn = if (ax != null && ay != null) SurveyText.turn(ax, ay, rotation) else null,
        moving = tf?.tracks?.shown?.count { it.state == com.motionscout.track.TrackState.CONFIRMED && !it.held } ?: 0,
        photographed = s.gallery.summary().entries, perf = s.perf.policy.level,
        hot = s.thermal.status >= android.os.PowerManager.THERMAL_STATUS_MODERATE,
    )
}

/** "Allow re-capture after N minutes" choices (Phase 7, D-050): off (the default), then 1, 5, 15, 60 minutes. */
private val RECAPTURE_STEPS: List<Int?> = com.motionscout.settings.AppSettings.RECAPTURE

private fun hudLines(s: SurveySession): List<String> {
    val st = s.stats
    val meta = s.camera.metaCache.latest
    val size = s.camera.analysisSize
    val headroom = s.thermal.headroom()
    val rec = s.recorder
    fun f1(v: Double?) = if (v == null) "–" else String.format(Locale.US, "%.1f", v)
    val summary = st.summary()
    return listOfNotNull(
        "MotionScout ${BuildConfig.VERSION_NAME} ${BuildConfig.GIT_SHA}",
        "fps camera ${f1(st.cameraFps())}  analysis ${f1(st.analysisFps())}",
        "latency ${f1(st.latencyMedianMs())} ms  handle ${f1(st.handleMedianMs())} ms",
        meta?.physicalCameraId?.takeIf { it != s.expectedSurveyLens && !s.zoomTest && !s.autoCaptureOn }?.let { "⚠ lens $it active, survey lens is ${s.expectedSurveyLens}: re-applying ${s.camera.surveyZoom}x" },
        "zoom ${meta?.zoomRatio?.let { String.format(Locale.US, "%.2f", it) } ?: "–"} (req ${s.camera.zoomGuard.target})  phys ${meta?.physicalCameraId ?: "–"}  f ${meta?.focalLengthMm ?: "–"} mm",
        // Phase 5 (D-048): the focal length in use, the nearest shown distance, and the focus reading.
        s.distance.latest?.let { d ->
            val fp = d.focal?.let { String.format(Locale.US, "lens %s f %.0f px (%s)", it.lensId, it.fx, if (it.source == "calibration") "calibrated" else "nominal") } ?: "no focal length"
            val near = d.tracks.values.filter { it.shown }.minByOrNull { it.rangeM }
            "distance: $fp" + (near?.let { String.format(Locale.US, "  #%d %.1f ± %.1f m (%s%s)", it.id, it.rangeM, it.rangeSigmaM,
                if (it.sizeUpdates > 0) "size" else "", if (it.focusUpdates > 0) (if (it.sizeUpdates > 0) "+focus" else "focus") else "") } ?: "")
        },
        if (s.zoomTest) "focus: ${s.distance.latest?.focusNote ?: s.focusNote ?: "waiting for a track near the centre"}" else null,
        // Phase 6 (D-049): the capture state machine and the last saved capture.
        s.autoCapture.status.let { c ->
            if (!s.autoCaptureOn && c.state == com.motionscout.capture.CaptureState.SURVEY) "capture: off"
            else "capture: ${c.state}" + (c.targetId?.let { " #$it" } ?: "") + (c.zoomAsked?.let { String.format(Locale.US, " → %.2f×", it) } ?: "") +
                "  captured ${c.captured}  still ${s.camera.stillSize?.let { "${it.width}x${it.height}" } ?: "–"}" + (c.note?.let { "  ($it)" } ?: "")
        },
        // Phase 9 (D-052): the settings in force (changed on the Settings screen).
        s.settings.let { c ->
            "settings: sensitivity ${c.sensitivity.name.lowercase(Locale.US)}  min ${c.minObjectPx} px  zoom cap ${c.maxZoom?.let { String.format(Locale.US, "%.1f×", it) } ?: "optical"}" +
                "  full still ${if (c.saveFullStill) "on" else "off"}  gps ${if (c.gpsInExif) s.location.note else "off"}" +
                "  shutter/ISO per object ${if (c.objectExposure) "on" else "off"}" +
                (if (c.disabled.isNotEmpty()) "  ${c.disabled.size} class(es) off" else "")
        },
        // Phase 7 (D-050): the SeenGallery.
        s.gallery.summary().let { g ->
            "gallery: ${g.entries} seen  checks ${g.checks}  matched ${g.matched}  skipped ${g.skippedCaptured}  re-capture ${g.recaptureAfterMin?.let { "${it} min" } ?: "off"}" +
                (g.embedMsMedian?.let { String.format(Locale.US, "  embed %.1f ms", it) } ?: "") + (g.lastError?.let { "  ⚠ $it" } ?: "")
        },
        s.lastCapture?.let { c -> if (c.error != null) "⚠ save failed: ${c.error}" else "saved ${c.base}" + (c.distanceM?.let { d -> String.format(Locale.US, " %.1f±%.1f m", d, c.distanceSigmaM ?: Double.NaN) } ?: "") + String.format(Locale.US, " %.0f ms", c.saveMs) },
        "analysis ${size?.let { "${it.width}x${it.height}" } ?: "–"}  meta hit ${summary.metaHitRate?.let { String.format(Locale.US, "%.0f%%", it * 100) } ?: "–"}  gyro ${s.gyro.buffer.count()}",
        "thermal ${s.thermal.statusName()}  headroom ${if (headroom.isNaN()) "n/a" else String.format(Locale.US, "%.2f", headroom)}",
        // Phase 8 (D-051): the level in force and why; storage; the camera's error, if any.
        s.perf.policy.let { p -> "perf ${p.level}" + (if (p.level != com.motionscout.perf.PerfLevel.FULL) " (${p.reason})" else "") } +
            "  storage ${s.perf.storageState}" + (s.perf.freeBytes?.let { " ${it / com.motionscout.perf.StorageGuard.MB / 1024} GB free" } ?: "") +
            (s.camera.cameraError?.let { "  ⚠ camera: ${it.message}" } ?: ""),
        "zoom re-applied ${s.camera.zoomGuard.reapplies}x",
        s.motion?.let { m ->
            val r = m.latest
            "motion ${f1(m.fps())} fps  skipped ${m.skipped}  ${r?.ego?.method ?: "–"} ${r?.ego?.let { "${it.inliers}/${it.tracked}" } ?: ""}  blobs ${r?.blobs?.size ?: "–"}"
        } ?: "motion OFF: ${s.motionLoadError}",
        s.motion?.latest?.let { r ->
            val ms = r.stageMs
            "motion ms ${f1(ms["total"])} (lk ${f1(ms["lk"])} dis ${f1(ms["dis"])} thr ${f1(ms["threshold"])} change ${f1(ms["change"])} wait ${f1(ms["change.wait"])})  thr ${String.format(Locale.US, "%.2f", r.thresholdPx)} px"
        },
        s.motion?.let { m -> "change stage: ${m.changeBackend}" + (m.changeError?.let { "  ($it)" } ?: "") },
        s.motion?.latest?.let { r ->
            // D-043: steps from the accelerometer.
            when (r.walking) { true -> "walking: yes (steps)"; false -> "walking: no"; null -> "walking: no accelerometer" }
        },
        s.motion?.latest?.let { r ->
            // D-040: while the phone travels (walking, riding), the heading point and the parallax boxes it hides.
            val e = r.epipole ?: return@let "parallax filter: off (not travelling)"
            val at = if (kotlin.math.abs(e[2]) < 1e-9) "far to the side" else String.format(Locale.US, "%.0f,%.0f", e[0] / e[2], e[1] / e[2])
            "parallax filter: ON${if (r.epipoleGyro) " (gyro)" else ""}, heading $at, hidden ${r.parallaxHidden.count { it.missed == 0 }}" + (r.parallaxPx?.let { String.format(Locale.US, ", parallax %.1f px", it) } ?: "")
        },
        s.motion?.lastError?.let { "motion error: $it" },
        // Phase 4 (D-046): tracks and the nearest approaching one.
        s.tracking.latest?.tracks?.let { tf ->
            val shown = tf.shown
            val st = s.tracking.tracker.stats
            "tracks ${shown.count { it.state == com.motionscout.track.TrackState.CONFIRMED }} (lost ${shown.count { it.state == com.motionscout.track.TrackState.LOST }}, still ${shown.count { it.held }})" +
                "  unverified ${tf.tracks.size - shown.size}" +
                "  looks ${s.tracking.follower.passes} (${s.tracking.follower.stalePasses} too late)" + // D-059: detection passes the objects were followed by
                "  refound ${st.refound}  new-near-lost ${st.suspectedSwitches}  ${String.format(Locale.US, "%.2f", tf.ms)} ms"
        },
        s.tracking.latest?.tracks?.shown?.filter { it.seen && it.motion.radial == com.motionscout.track.Radial.APPROACHING }
            ?.minByOrNull { it.motion.ttcS ?: Double.MAX_VALUE }?.let { t ->
                "#${t.id} ▲ approaching  τ ${t.motion.ttcS?.let { f1(it) } ?: "–"} s" + (t.motion.angularSpeedDegS?.let { "  ω ${f1(it)}°/s" } ?: "")
            },
        // Phase 3 (D-044): which accelerator each model really ran on, and its median time.
        s.detection?.let { d ->
            if (!s.detectEnabled) return@let "detect: off"
            fun m(model: com.motionscout.detect.DetectModel, name: String) =
                d.stats.backend(model)?.let { b -> "$name ${b.substringBefore(" (")} ${f1(d.stats.medianMs(model))} ms" } ?: "$name –"
            "detect: " + listOf(m(com.motionscout.detect.DetectModel.COCO, "coco"), m(com.motionscout.detect.DetectModel.COCO_FULL, "full size") + (if (d.fullRes.on) "" else " (${d.fullRes.note})"), m(com.motionscout.detect.DetectModel.OPEN_VOCAB, "open"),
                m(com.motionscout.detect.DetectModel.SCENE, "scene"), m(com.motionscout.detect.DetectModel.WHO, "who")).joinToString("  ")
        } ?: "detect OFF: ${s.detectLoadError}",
        s.detection?.takeIf { s.detectEnabled }?.let { d ->
            val shown = d.labels.values.groupingBy { it.cls.label }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" }
            "labels: ${shown.ifEmpty { "–" }}" + (d.lastError?.let { "  error: $it" } ?: "")
        },
        s.detection?.let { d -> listOf(com.motionscout.detect.DetectModel.COCO, com.motionscout.detect.DetectModel.COCO_FULL, com.motionscout.detect.DetectModel.OPEN_VOCAB, com.motionscout.detect.DetectModel.SCENE)
            .firstNotNullOfOrNull { d.stats.backend(it)?.takeIf { b -> "GPU failed" in b } }?.let { "⚠ $it" } },
        if (rec.isRecording) "REC ${(rec.progress * 100).toInt()}%" else null,
        s.camera.lastError?.let { "error: $it" },
    )
}
