package com.motionscout.capture

import com.motionscout.bundle.BundleReader
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.RecordedModelRunner
import com.motionscout.detect.TrackLabel
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.PixelFormat
import com.motionscout.pipeline.ReplaySource
import com.motionscout.probe.ModelLabels
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.TestOpenCv
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import com.motionscout.track.TrackingStage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.tan

/**
 * Phase 6 offline replay (D-049), informational: the four public street clips (clean and degraded with [FrameAugment])
 * through motion → tracking → auto-capture, with a simulated camera that zooms. The clips have one fixed view, so a zoom
 * is simulated digitally: a frame at zoom z is the clip frame scaled by z / 1.0 about its centre (what CONTROL_ZOOM_RATIO
 * does), and the camera is given the phone's lens map: the main lens "2" below 2.4×, the tele "4" from 2.4× (a lens
 * switch: the motion engine restarts and bridges, Phase 6 task 3). The phone held still: the gyro reports no rotation, so
 * a same-lens zoom reaches the motion engine as its prior (withZoom). Zoom latency 100 ms on the same lens, 340 ms for a
 * lens switch (D-005); AF answers after 200 ms; the still comes 150 ms after asking.
 *
 * Classes: the detector's recorded outputs exist only for the clip's own frames, so a run without zoom gives the labels
 * (as in the Phase 5 replay), and each track of the zoomed run takes the label of the unzoomed track it overlaps most
 * (IoU ≥ 0.3, both in the unzoomed view). Each capture is then checked against the unzoomed run at the still's time:
 * the IoU of the captured box (mapped back to the unzoomed view) with the best unzoomed track, whether that is the same
 * object that gave the label when the attempt started, and how much of that object's box the saved crop (box + 20 %)
 * covers. The unzoomed run's boxes are estimates too: there is no ground truth. CSV: app/build/reports/capture/.
 */
class CaptureReplayTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val ids = com.motionscout.track.TrackReplay.selected(com.motionscout.track.TrackReplay.PUBLIC + com.motionscout.track.TrackReplay.WALKING)
    private val names = com.motionscout.TestJson.decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models
    private val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))
    private val outDir = File(root, "app/build/reports/capture").apply { mkdirs() }
    private val survey = 1.0; private val tele = 2.4
    /** The assumed camera of the Phase 5 replay: the phone's main lens at 1.0×, hFOV 70°. */
    private val hFov0 = 70.0
    private val stillW = 1280; private val stillH = 960

    @Before fun load() = TestOpenCv.load()

    /** Local comparison only: MOTIONSCOUT_D057=0 runs the tracker without the detector's feedback (as before D-057). */
    private val trackerCfg = com.motionscout.track.TrackerConfig(detector = System.getenv("MOTIONSCOUT_D057") != "0")
    /** Local comparison only: MOTIONSCOUT_ORDER=farthest runs D-056's order without "about to leave first" (D-058). */
    private val captureCfg = if (System.getenv("MOTIONSCOUT_ORDER") == "farthest") AutoCaptureConfig(exitOrder = false) else AutoCaptureConfig()
    /** Local comparison only: MOTIONSCOUT_CAPTURE_SEEDS=n adds n more noisy and n more frame-dropping versions of each clip. */
    private val moreSeeds = System.getenv("MOTIONSCOUT_CAPTURE_SEEDS")?.toIntOrNull() ?: 0

    private fun lensFor(z: Double) = if (z < tele - 1e-9) "2" else "4"
    private fun hFov(z: Double) = Math.toDegrees(2 * atan(tan(Math.toRadians(hFov0) / 2) * survey / z))

    /** The clip frame at zoom [z]: scaled by z / survey about the centre (bilinear), with the zoom and lens in its metadata. */
    private fun zoomed(f: Frame, z: Double): Frame {
        val s = z / survey; val w = f.width; val h = f.height; val src = f.luma()
        val out = if (abs(s - 1) < 1e-9) src.copyOf() else ByteArray(w * h).also { o ->
            val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0 // pixel centres, as MotionEngine.scaleAboutCentre
            for (y in 0 until h) {
                val sy = cy + (y - cy) / s; val y0 = floor(sy).toInt().coerceIn(0, h - 2); val fy = sy - y0
                for (x in 0 until w) {
                    val sx = cx + (x - cx) / s; val x0 = floor(sx).toInt().coerceIn(0, w - 2); val fx = sx - x0
                    val i = y0 * w + x0
                    val a = (src[i].toInt() and 255) * (1 - fx) + (src[i + 1].toInt() and 255) * fx
                    val b = (src[i + w].toInt() and 255) * (1 - fx) + (src[i + w + 1].toInt() and 255) * fx
                    o[y * w + x] = (a * (1 - fy) + b * fy + 0.5).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return Frame(f.timestampNs, w, h, PixelFormat.GRAY8, out, f.rotationDegrees, FrameMeta(f.timestampNs, zoomRatio = z.toFloat(), physicalCameraId = lensFor(z)), f.arrivalNs)
    }

    /** The simulated camera, on the clip's clock: [beginFrame] applies a zoom that is due, [endFrame] answers AF and stills. */
    private inner class SimCamera(start: Double, private val rotation: Int) : CaptureCamera {
        var zoom = start; private set
        private var now = 0L
        private var pendingZoom: Pair<Double, Long>? = null
        private var pendingFocus: Pair<(Boolean) -> Unit, Long>? = null
        private var pendingStill: Pair<(StillResult) -> Unit, Long>? = null
        override fun setZoom(ratio: Double) {
            val switch = lensFor(ratio) != lensFor(pendingZoom?.first ?: zoom)
            pendingZoom = ratio to now + if (switch) 340_000_000L else 100_000_000L
        }
        override fun focus(trackId: Int, xNorm: Double, yNorm: Double, sizeNorm: Double, done: (Boolean) -> Unit): Boolean { pendingFocus = done to now + 200_000_000L; return true }
        override fun takePicture(done: (StillResult) -> Unit) { pendingStill = done to now + 150_000_000L }
        // D-054: with [limits], exposure control. The clips carry no exposure metadata: the frames report a fixed AE
        // ([aeNs], [aeIso], assumed), and a plan shows in the frames 67 ms (2 frames) after it is asked for.
        var limits: SensorLimits? = null
        var aeNs = 33_000_000L; var aeIso = 200
        var frameNs = aeNs; var frameIso = aeIso
        private var pendingExposure: Pair<ExposurePlan?, Long>? = null
        override fun exposureLimits(lensId: String?) = limits
        override val stillLongSide: Int get() = max(stillW, stillH)
        private var pendingAnswer: Pair<(Boolean) -> Unit, Long>? = null
        /** The camera has the settings at the next frame; the frames show them 67 ms (2 frames) after the ask. */
        override fun setExposure(plan: ExposurePlan?, applied: (Boolean) -> Unit) { pendingExposure = plan to now + 67_000_000L; pendingAnswer = applied to now + 1 }
        fun beginFrame(ts: Long) {
            now = ts; pendingZoom?.let { (z, due) -> if (ts >= due) { zoom = z; pendingZoom = null } }
            pendingExposure?.let { (p, due) -> if (ts >= due) { frameNs = p?.exposureNs ?: aeNs; frameIso = p?.iso ?: aeIso; pendingExposure = null } }
        }
        fun endFrame(ts: Long) {
            pendingAnswer?.let { (cb, due) -> if (ts >= due) { pendingAnswer = null; cb(true) } }
            pendingFocus?.let { (cb, due) -> if (ts >= due) { pendingFocus = null; cb(true) } }
            pendingStill?.let { (cb, due) -> if (ts >= due) { pendingStill = null; cb(StillResult.Ok(Still(ByteArray(0), stillW, stillH, rotation, ts))) } }
        }
    }

    private fun box(t: TrackOut) = RectD(t.x, t.y, t.x + t.w, t.y + t.h)
    private fun iou(a: RectD, b: RectD): Double { val i = a.intersect(b).area(); return i / max(a.area() + b.area() - i, 1e-9) }

    class Capture(val trackId: Int, val cls: String, val zoom: Double, val limit: String?, val iou: Double, val sameObject: Boolean, val cropCover: Double, val stateMs: Map<String, Double>,
                  /** Clip time of the still (ms) and the box in the unzoomed frame (work px), to look the capture up in the clip. */
                  val tMs: Double = 0.0, val box: RectD? = null, val exposure: ExposurePlan? = null)
    class Out(val frames: Int, val zoomedResults: Int, val captures: List<Capture>, val summary: CaptureSummary, val bridged: Int, val zooms: List<Double>)

    private fun replay(id: String, variant: String, augment: (List<Frame>) -> List<Frame>, csv: StringBuilder, limits: SensorLimits? = null): Out {
        val bus = FrameBus(); val clean = ArrayList<Frame>()
        bus.subscribe("collect") { clean += it }
        BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
        val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
        assertEquals(clean.size, rec.getValue("frames").jsonPrimitive.int)
        val frames = augment(clean)
        val index = frames.associate { f -> f.timestampNs to clean.indices.minByOrNull { abs(clean[it].timestampNs - f.timestampNs) }!! }
        val still: (Long, Long) -> DoubleArray? = { _, _ -> doubleArrayOf(0.0, 0.0, 0.0) } // the phone held still

        // 1. Without zoom: tracks and their labels per frame.
        val pipeline = DetectionPipeline(RecordedModelRunner(rec, index, modelNames), modelNames)
        val baseEngine = MotionEngine(MotionConfig(), { hFov(survey) }, still)
        val baseTracking = TrackingStage(trackerCfg)
        val base = java.util.TreeMap<Long, Pair<TrackFrame, Map<Int, TrackLabel>>>()
        for (f in frames) {
            pipeline.onFrame(f)
            val r = baseEngine.process(f) ?: continue
            baseTracking.onDetector(pipeline.takeLooks()) // D-057, as SurveySession
            val t = baseTracking.onMotion(r)
            pipeline.onMotion(r, t.blobs)
            base[f.timestampNs] = t.tracks to HashMap(pipeline.labels)
        }

        // 2. With auto-capture and the simulated zoom.
        val trace = System.getenv("MOTIONSCOUT_CAPTURE_TRACE")?.split(',')?.contains("$id/$variant") == true
        val rot = frames.first().rotationDegrees
        val cam = SimCamera(survey, rot).also { it.limits = limits }
        val engine = MotionEngine(MotionConfig(), { f -> f.meta?.zoomRatio?.let { hFov(it.toDouble()) } }, still)
        val tracking = TrackingStage(trackerCfg)
        val aspect = CaptureOutputs.uprightAspect(4.0 / 3.0, rot)
        val labelFrom = HashMap<Int, Int>() // zoomed track → the unzoomed track it was labelled from (last frame)
        val labelAtPick = HashMap<Int, Int>()
        val captures = ArrayList<Capture>()
        val zooms = ArrayList<Double>()
        var results = 0
        // D-057: the zoomed run's own detection pipeline (the recorded detections scaled into the zoomed view), for the
        // tracker's feedback as in the app; the labels still come from the unzoomed run (the "same object" reference).
        val zPipeline = DetectionPipeline(RecordedModelRunner(rec, index, modelNames) { f -> (f.meta?.zoomRatio?.toDouble() ?: survey) / survey }, modelNames)
        val auto = AutoCapture(cam, survey, tele, zoomLatencyMs = 340.0, sensorAspect = 4.0 / 3.0, cfg = captureCfg, expectedLens = ::lensFor) { job ->
            val z = job.frame.zoom ?: survey
            val sv = StreamGeom(job.frame.tracks.width, job.frame.tracks.height, rot, survey)
            val sg = StreamGeom(job.still.width, job.still.height, job.still.rotationDegrees, z)
            val boxS = StillMapping.map(job.boxInStill, sg, sv, aspect)
            val crop = CropPlanner.plan(job.boxInStill, job.still.width, job.still.height, job.still.rotationDegrees)
            val cropS = StillMapping.map(RectD(crop.left.toDouble(), crop.top.toDouble(), crop.right.toDouble(), crop.bottom.toDouble()), sg, sv, aspect)
            val b = base.floorEntry(job.still.timestampNs)?.value
            val best = b?.first?.shown?.maxByOrNull { iou(box(it), boxS) }
            val bi = best?.let { iou(box(it), boxS) } ?: 0.0
            val cover = best?.let { box(it).intersect(cropS).area() / max(box(it).area(), 1e-9) } ?: 0.0
            val same = best != null && labelAtPick[job.trackId] == best.id
            val cls = job.label?.cls?.name ?: "?"
            captures += Capture(job.trackId, cls, z, job.plan?.limit, bi, same, cover, job.stateMs, (job.still.timestampNs - frames.first().timestampNs) / 1e6, boxS, job.exposure)
            csv.append(String.format(Locale.US, "%s,%s,%d,%s,%.2f,%s,%.3f,%b,%.3f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f\n", id, variant, job.trackId, cls, z, job.plan?.limit ?: "",
                bi, same, cover, boxS.left, boxS.top, boxS.right, boxS.bottom, job.stateMs["ZOOMING"] ?: 0.0, job.predictedMs))
        }
        auto.setEnabled(true)
        for (f in frames) {
            cam.beginFrame(f.timestampNs)
            val z = cam.zoom
            if (zooms.lastOrNull() != z) zooms += z
            val zf = zoomed(f, z)
            zPipeline.onFrame(zf)
            val r = engine.process(zf)
            if (r != null) {
                results++
                tracking.onDetector(zPipeline.takeLooks())
                val t = tracking.onMotion(r)
                zPipeline.onMotion(r, t.blobs)
                // labels from the unzoomed run: the track each zoomed track overlaps most, in the unzoomed view
                val b = base.floorEntry(f.timestampNs)?.value
                val labels = HashMap<Int, TrackLabel>()
                if (b != null) {
                    val from = StreamGeom(t.tracks.width, t.tracks.height, rot, z); val to = StreamGeom(t.tracks.width, t.tracks.height, rot, survey)
                    for (tr in t.tracks.shown) {
                        val m = StillMapping.map(box(tr), from, to, aspect)
                        val best = b.first.shown.maxByOrNull { iou(box(it), m) } ?: continue
                        if (iou(box(best), m) < 0.3) continue
                        val l = b.second[best.id] ?: continue
                        labels[tr.id] = l; labelFrom[tr.id] = best.id
                    }
                }
                val before = auto.status.targetId
                auto.onFrame(CaptureFrame(t.tracks, z, lensFor(z), null, rot, labels, exposureNs = cam.frameNs, iso = cam.frameIso, aeState = 2))
                val now = auto.status.targetId
                if (now != null && now != before) labelFrom[now]?.let { labelAtPick[now] = it }
                if (trace && (auto.status.state != CaptureState.SURVEY || before != null)) {
                    val id = auto.status.targetId ?: before
                    val tr = t.tracks.tracks.firstOrNull { it.id == id }
                    val from = StreamGeom(t.tracks.width, t.tracks.height, rot, z); val to = StreamGeom(t.tracks.width, t.tracks.height, rot, survey)
                    val m = tr?.let { StillMapping.map(box(it), from, to, aspect) }
                    val bb = m?.let { mm -> b?.first?.shown?.maxByOrNull { iou(box(it), mm) } }
                    val src = labelAtPick[id]?.let { sid -> b?.first?.tracks?.firstOrNull { it.id == sid } }
                    println(String.format(Locale.US, "  t %5.0f ms z %.2f lens %s ego %s/%d blobs %d  %s #%s %s  %s  unzoomed best #%s IoU %.2f (label from #%s: %s)",
                        (f.timestampNs - frames.first().timestampNs) / 1e6, z, lensFor(z), r.ego.method, r.ego.inliers, r.blobs.size, auto.status.state, id,
                        tr?.let { "${it.state} seen ${it.seen} lost ${it.lostFrames} hits ${it.hits} v %.0f,%.0f".format(Locale.US, it.vx, it.vy) } ?: "-",
                        m?.let { "box %.0f,%.0f %.0fx%.0f".format(Locale.US, it.left, it.top, it.width, it.height) } ?: "",
                        bb?.id, if (bb != null) iou(box(bb), m) else 0.0, labelAtPick[id],
                        src?.let { "%s %.0f,%.0f %.0fx%.0f v %.0f,%.0f".format(Locale.US, if (it.seen) "seen" else "unseen", it.x, it.y, it.w, it.h, it.vx, it.vy) } ?: "-"))
                }
            } else if (trace && auto.status.state != CaptureState.SURVEY) println(String.format(Locale.US, "  t %5.0f ms z %.2f lens %s: engine restart (no result)", (f.timestampNs - frames.first().timestampNs) / 1e6, z, lensFor(z)))
            cam.endFrame(f.timestampNs)
        }
        val s = auto.summary()
        println(String.format(Locale.US, "%-22s %-6s frames %3d (results %3d), attempts %d, captures %d, aborts %s, aimed %d, re-plans %d, zooms %s, bridged %d, plans %s",
            id, variant, frames.size, results, s.attempts, s.captures, s.aborts, s.aimed, s.replans, zooms.joinToString("→") { "%.2f".format(Locale.US, it) }, tracking.bridged,
            s.recentPlans.joinToString { "%.2f (%s)".format(Locale.US, it.zoom, it.limit) }))
        for (c in captures) println(String.format(Locale.US, "    captured #%d %-8s at %.2f× (%s): IoU with the unzoomed track %.2f, same object %s, crop covers %.0f %% of it; ms %s; t %.0f ms box %s",
            c.trackId, c.cls, c.zoom, c.limit ?: "-", c.iou, if (c.sameObject) "yes" else "no", c.cropCover * 100, c.stateMs.mapValues { "%.0f".format(Locale.US, it.value) },
            c.tMs, c.box?.let { "%.0f,%.0f,%.0f,%.0f".format(Locale.US, it.left, it.top, it.right, it.bottom) } ?: "-") +
            (c.exposure?.let { p -> String.format(Locale.US, "; exposure %s (%s), %.0f px/s, blur %.2f → %.2f px (budget %.2f)%s", p.describe(), p.reason, p.speedPxS,
                p.aeBlurPx ?: Double.NaN, p.planBlurPx ?: Double.NaN, p.blurBudgetPx, p.limitedBy?.let { ", $it" } ?: "") } ?: ""))
        if (limits != null) println("    exposure plans ${s.exposurePlans}, not seen in time ${s.exposureNotSeen}, AE not settled ${s.aeNotSettled}")
        // D-056/D-057: each object once: captures whose unzoomed object (the track the label came from) was already photographed
        val objs = captures.map { labelAtPick[it.trackId] }
        println(String.format(Locale.US, "    objects photographed %d, photographed again %d; followed to the whole object %d", objs.filterNotNull().toSet().size, objs.filterNotNull().size - objs.filterNotNull().toSet().size, s.retargeted))
        // D-057, independent of the tracks: the photo's box against the recorded detections of that frame (a proxy, no hand labels)
        val kinds = setOf("person", "bicycle", "car", "motorcycle", "bus", "truck")
        val k = frames.first().width / rec.getValue("width").jsonPrimitive.double
        for (c in captures) {
            val bx = c.box!!
            val i = index.minByOrNull { abs((it.key - frames.first().timestampNs) / 1e6 - c.tMs) }!!.value
            val ds = rec.getValue("detections").jsonArray[i].jsonArray.map { it.jsonArray }
                .filter { it[1].jsonPrimitive.content in kinds && it[2].jsonPrimitive.content.toDouble() >= 0.4 }
                .map { d -> val v = DoubleArray(4) { j -> d[3 + j].jsonPrimitive.content.toDouble() * k }; RectD(v[0], v[1], v[2], v[3]) }
            val cx = (bx.left + bx.right) / 2; val cy = (bx.top + bx.bottom) / 2
            val on = ds.filter { cx in it.left..it.right && cy in it.top..it.bottom }
            println(String.format(Locale.US, "    photo %s/%s #%d %s: %s a detected mover, IoU %.2f", id, variant, c.trackId, c.cls, if (on.isEmpty()) "not on" else "on", on.maxOfOrNull { iou(it, bx) } ?: 0.0))
        }
        return Out(frames.size, results, captures, s, tracking.bridged, zooms)
    }

    @Test fun publicClips() {
        val variants = listOf<Pair<String, (List<Frame>) -> List<Frame>>>(
            "clean" to { fs -> fs },
            "noise8" to { fs -> fs.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt()) } },
            "drop10" to { fs -> FrameAugment.dropAndJitter(fs, 0.1, 3_000_000L, seed = 9) },
        ) + (1..moreSeeds).flatMap { n ->
            listOf<Pair<String, (List<Frame>) -> List<Frame>>>(
                "noise8s$n" to { fs -> fs.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt() + 7919 * n) } },
                "drop10s$n" to { fs -> FrameAugment.dropAndJitter(fs, 0.1, 3_000_000L, seed = 9 + 100 * n) },
            )
        }
        val csv = StringBuilder("clip,variant,track,class,zoom,limit,iou_unzoomed,same_object,crop_cover,left,top,right,bottom,zooming_ms,predicted_ms\n")
        val outs = ArrayList<Out>()
        for (id in ids) for ((v, fn) in variants) outs += replay(id, v, fn, csv)
        File(outDir, "captures.csv").writeText(csv.toString())
        val all = outs.flatMap { it.captures }
        fun good(c: Capture) = c.sameObject && c.iou >= 0.5
        val zoomed = all.filter { it.zoom > survey + 1e-6 }
        println(String.format(Locale.US, "all: %d captures in %d runs; same object %d; IoU median %.2f; crop covers ≥ 95 %% in %d; " +
            "zooms that reached the frames %d, captures after a zoom %d (same object and IoU ≥ 0.5: %d)",
            all.size, outs.size, all.count { it.sameObject }, all.map { it.iou }.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }, all.count { it.cropCover >= 0.95 },
            outs.sumOf { o -> o.zooms.count { it > survey + 1e-6 } }, zoomed.size, zoomed.count(::good)))
        for (o in outs) {
            assertTrue("every frame after the first gives a result or is a restart", o.zoomedResults > 0)
            assertEquals("captures in the summary", o.captures.size, o.summary.captures)
        }
    }

    /**
     * D-054 on real trajectories: the clean clips again with per-object exposure on a camera with manual control, the
     * frames at an assumed 1/30 s ISO 200 (a dull day or dusk: the clips have no exposure metadata). Shows the speeds
     * and shutters the plans pick for real objects at the zoom used, and what the waits (AE settle, settings showing
     * in the frames) do to the captures.
     */
    @Test fun publicClipsWithPerObjectExposure() {
        val limits = SensorLimits(10_000L, 500_000_000L, 50, 6400, 800, manualSensor = true, shutterPriority = false, ois = true)
        val csv = StringBuilder()
        val pairs = ids.map { id -> replay(id, "clean", { it }, csv) to replay(id, "clean+ex", { it }, csv, limits) }
        val off = pairs.flatMap { it.first.captures }; val on = pairs.flatMap { it.second.captures }
        val plans = on.mapNotNull { it.exposure }
        val manual = plans.filter { it.mode == ExposureMode.MANUAL }
        println(String.format(Locale.US, "exposure off: %d captures (same object %d); on: %d captures (same object %d); plans %s; manual shutters %s ms; blur %s → %s px",
            off.size, off.count { it.sameObject }, on.size, on.count { it.sameObject },
            plans.groupingBy { "${it.mode} ${it.reason}" }.eachCount(),
            manual.map { "%.1f".format(Locale.US, it.exposureNs!! / 1e6) }, manual.map { "%.2f".format(Locale.US, it.aeBlurPx) }, manual.map { "%.2f".format(Locale.US, it.planBlurPx) }))
        assertTrue("every capture with exposure control has a plan", on.all { it.exposure != null })
        for (p in manual) assertTrue("blur within budget unless the ISO ceiling stopped it: $p", p.planBlurPx!! <= p.blurBudgetPx + 1e-6 || p.limitedBy == "iso ceiling")
        for (o in pairs.map { it.second }) assertEquals(o.captures.size, o.summary.captures)
    }
}
