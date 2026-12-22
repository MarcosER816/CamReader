package com.motionscout.detect

import com.motionscout.core.Yolo
import com.motionscout.motion.Blob
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.SummaryStat
import kotlinx.serialization.Serializable
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Phase 3 (D-044): detection, classification and scene context on top of the motion tracks. Frames come from the
 * frame bus ([onFrame]), motion results from the motion thread ([onMotion]); jobs run on [executor] (one detection
 * thread; null = inline, for tests and replay), one at a time, on the frame the motion result is for. The motion
 * pipeline never waits for it. [labels] is the newest class per track id for the overlay.
 */
class DetectionPipeline(
    private val runner: ModelRunner,
    /** Class names per detection model (assets/models/labels.json). */
    private val names: Map<DetectModel, List<String>>,
    val schedCfg: SchedulerConfig = SchedulerConfig(),
    fusionCfg: FusionConfig = FusionConfig(),
    private val executor: Executor? = null,
    /** Raw detections below this score are dropped right after decoding (labels need [FusionConfig.minScore]; the follower uses weak ones too, D-059). */
    private val decodeMinScore: Float = 0.1f,
    /** D-064: at most this many people per pass are shown to the who-is-who network ([DetectModel.WHO]), and no longer than [whoMs]; 0: none. */
    private val whoPeople: Int = 6,
    private val whoMs: Double = 12.0,
) {
    private val lock = Any()
    private val fusion = ClassFusion(fusionCfg)
    private val scheduler = DetectScheduler(schedCfg)

    /** Phase 8 (D-051): the detection rates in force (the thermal policy lowers them from [schedCfg]). */
    var rates: SchedulerConfig
        get() = scheduler.cfg
        set(v) { wantFull = v.fullRes; scheduler.cfg = if (fullRes.on) v else v.copy(fullRes = false) }
    /** The full-size detector is wanted, whether or not [fullRes] lets it run now. */
    @Volatile private var wantFull = schedCfg.fullRes
    private val pre = DetectPreprocess()
    private val whoPre = com.motionscout.gallery.EmbedPreprocess(DetectModel.WHO.inputSize, DetectModel.WHO.inputHeight, 0.0)
    private var whoTurn = 0
    private var whoFailed = false
    private val frames = ArrayDeque<Frame>()
    private val busy = AtomicBoolean(false)
    private var inDetect = FloatArray(0)
    private var inFull = FloatArray(0)
    /** D-061: whether the full-size detector keeps up on this phone. */
    val fullRes = FullResPolicy()
    /** The models of the last job taken (tests: how long it keeps the thread). */
    @Volatile internal var lastJobModels: List<DetectModel> = emptyList(); private set
    private var inScene = FloatArray(0)
    @Volatile var scene: SceneMap? = null; private set
    /** Newest label per track id (tracks of the last motion frame). */
    @Volatile var labels: Map<Int, TrackLabel> = emptyMap(); private set
    /** Detections of the last pass (work px), for the overlay's debug layer and the stats. */
    @Volatile var lastDetections: List<ObjectDet> = emptyList(); private set
    @Volatile var lastError: String? = null; private set
    val stats = DetectStats()
    /** D-059: the finished passes not yet handed to the object follower ([takePasses]). */
    private val pendingPasses = ArrayList<com.motionscout.track.DetectorPass>()

    /** D-059: the passes finished since the last call (oldest first), for [com.motionscout.track.TrackingStage.onDetector]. */
    fun takePasses(): List<com.motionscout.track.DetectorPass> = synchronized(lock) { ArrayList(pendingPasses).also { pendingPasses.clear() } }

    /**
     * Phase 6 (D-049): the zoom or the lens changed. The scene map (sky / water / ground) is in the old view's pixels:
     * drop it until the next scene pass rather than read regions off the wrong place.
     */
    fun onCameraChange(atNs: Long) { changedAtNs = atNs; scene = null; stats.cameraChanges++ }

    /**
     * Review pass (D-049): the frame time of the last camera change. A scene pass that started on a frame before it
     * finishes after [onCameraChange] cleared the map: its map is of the old view and is not installed.
     */
    @Volatile private var changedAtNs = Long.MIN_VALUE

    /** Frame bus subscriber: keeps the last few frames, so a job can run on the frame its motion result describes. */
    fun onFrame(f: Frame) = synchronized(frames) {
        frames.addLast(f)
        while (frames.size > KEEP_FRAMES) frames.removeFirst()
    }

    private fun frameAt(ts: Long): Frame? = synchronized(frames) { frames.lastOrNull { it.timestampNs == ts } }

    /**
     * Motion thread: update fusion and labels, then start a job if the detection thread is free. Returns at once.
     * [blobs]: the motion blobs to label; Phase 4 (D-046) passes them with track ids, so a label follows the track.
     */
    fun onMotion(r: MotionResult, blobs: List<Blob> = r.blobs) {
        val f = frameAt(r.timestampNs)
        val job = synchronized(lock) {
            fusion.onFrame(blobs)
            val scale = if (f != null) f.width.toDouble() / r.width else null
            scene?.let { m -> if (scale != null) for (b in blobs) fusion.setRegion(b.id, m.regionOf(frameBox(b, scale))) }
            labels = blobs.mapNotNull { b -> fusion.label(b.id)?.let { b.id to it } }.toMap()
            stats.onFrame(labels.values)
            if (f == null) { stats.noFrame++; return }
            if (!busy.compareAndSet(false, true)) { stats.busyFrames++; return }
            if (wantFull && fullRes.onAt(r.timestampNs) != scheduler.cfg.fullRes) scheduler.cfg = scheduler.cfg.copy(fullRes = fullRes.on)
            scheduler.next(fusion.frame, blobs, f.width, f.height, f.rotationDegrees, f.width.toDouble() / r.width) { fusion.label(it) }
                ?: run { busy.set(false); return }
        }
        lastJobModels = job.models
        val task = Runnable {
            try { execute(job, f!!, r, blobs) } catch (e: Throwable) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"; stats.errors++
            } finally { busy.set(false) }
        }
        executor?.execute(task) ?: task.run()
    }

    private fun execute(job: DetectJob, f: Frame, r: MotionResult, blobs: List<Blob>) {
        val toWork = r.width.toDouble() / f.width
        val t0 = System.nanoTime()
        job.sceneView?.let { v ->
            inScene = pre.prepare(f, v, inScene)
            val out = runner.run(DetectModel.SCENE, inScene, f, v)
            if (out != null) {
                val g = v.size / 8
                if (f.timestampNs >= changedAtNs) scene = SceneMap(out, g, out.size / SceneMap.CHANNELS.size / g, v, f.timestampNs)
                else stats.staleScenes++
                stats.model(DetectModel.SCENE, runner.backend(DetectModel.SCENE), runner.lastMs(DetectModel.SCENE))
            }
        }
        val dets = ArrayList<ObjectDet>()
        val v = job.view
        // D-062: did the detector that looks for objects give an answer? None is not "looked, nothing there": every object would count as missed
        var answered = false
        if (v != null && job.models.isNotEmpty()) {
            var ready: DetectView? = null
            for (m in job.models) {
                val t = System.nanoTime()
                // the full-size detector and the open-vocabulary model take the same picture at different sizes
                val mv = if (m == DetectModel.COCO_FULL || v.sizeH == v.size) v else DetectView(v.cropX, v.cropY, v.cropW, v.cropH, v.rotationDegrees, m.inputSize, m.inputHeight)
                val big = mv.sizeH != mv.size
                if (big) inFull = pre.prepare(f, mv, inFull) else if (ready !== mv) { inDetect = pre.prepare(f, mv, inDetect); ready = mv }
                val out = runner.run(m, if (big) inFull else inDetect, f, mv)
                if (out == null) { if (m == DetectModel.COCO_FULL) fullRes.giveUp("it does not load"); continue }
                if (m != DetectModel.OPEN_VOCAB) answered = true
                stats.model(m, runner.backend(m), runner.lastMs(m))
                dets += decode(out, m, mv, toWork)
                if (m == DetectModel.COCO_FULL) fullRes.onPass((System.nanoTime() - t) / 1e6, runner.backend(m), r.timestampNs)
            }
        }
        pre.forget() // the frame's buffers are not needed any more
        val who = if (answered) looks(f, dets, toWork) else emptyMap()
        val ms = (System.nanoTime() - t0) / 1e6
        if (v == null) { stats.pass(job.kind, ms, null); return }
        if (!answered) { stats.unanswered++; return }
        val covered = doubleArrayOf(v.cropX * toWork, v.cropY * toWork, (v.cropX + v.cropW) * toWork, (v.cropY + v.cropH) * toWork)
        synchronized(lock) {
            val outcome = fusion.onDetections(blobs, dets, covered, r.width.toDouble(), r.height.toDouble())
            pendingPasses += com.motionscout.track.DetectorPass(r.timestampNs, dets.mapNotNull { d -> kindOf(d.cls)?.let { com.motionscout.track.DetectedBox(d.x0, d.y0, d.x1, d.y1, d.score.toDouble(), it, who[d]) } }, covered,
                job.minSide * maxOf(r.width, r.height), if (job.maxSide >= 1.0) Double.MAX_VALUE else job.maxSide * maxOf(r.width, r.height))
            while (pendingPasses.size > MAX_PENDING_PASSES) pendingPasses.removeAt(0)
            if (scheduler.cfg.fullRes) scheduler.found((dets.filter { it.score >= FOUND_MIN_SCORE && kindOf(it.cls) != null }.maxOfOrNull { maxOf(it.x1 - it.x0, it.y1 - it.y0) } ?: 0.0) / maxOf(r.width, r.height))
            lastDetections = dets.filter { it.score >= LIST_MIN_SCORE }
            stats.pass(job.kind, ms, outcome)
        }
    }

    /**
     * D-064: what the people of this pass look like to the who-is-who network, by detection: those near somebody else
     * first (they are the ones that get mixed up), the others by turns, as many as the time allows. Only with colour.
     */
    private fun looks(f: Frame, dets: List<ObjectDet>, toWork: Double): Map<ObjectDet, FloatArray> {
        if (whoPeople <= 0 || f.format != com.motionscout.pipeline.PixelFormat.I420) return emptyMap()
        val people = dets.filter { it.cls == AppClass.PERSON && it.score >= WHO_MIN_SCORE && min(it.x1 - it.x0, it.y1 - it.y0) >= WHO_MIN_SIDE * toWork && max(it.x1 - it.x0, it.y1 - it.y0) >= WHO_MIN_LONG * toWork }
        val out = HashMap<ObjectDet, FloatArray>(); val t0 = System.nanoTime()
        for (i in com.motionscout.track.WhoLook.pick(people.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) }, whoPeople, whoTurn++)) {
            if ((System.nanoTime() - t0) / 1e6 > whoMs) break
            val d = people[i]
            val x = whoPre.prepare(f, doubleArrayOf(d.x0 / toWork, d.y0 / toWork, d.x1 / toWork, d.y1 / toWork)) ?: continue
            out[d] = com.motionscout.track.WhoLook.unit(runWho(x) ?: break) ?: continue
            stats.model(DetectModel.WHO, runner.backend(DetectModel.WHO), runner.lastMs(DetectModel.WHO))
        }
        whoPre.forget()
        return out
    }

    /** Without it people are told apart by colour: a failure of this network must not cost the pass its detections. */
    private fun runWho(x: FloatArray): FloatArray? {
        if (whoFailed) return null
        return try { runner.run(DetectModel.WHO, x) } catch (e: Throwable) { whoFailed = true; lastError = "who: ${e.javaClass.simpleName}: ${e.message}"; null }
    }

    /** NMS-free rows → detections in work px. Unmapped labels (a vocabulary change not in Taxonomy) count as OTHER. */
    fun decode(out: FloatArray, m: DetectModel, v: DetectView, toWork: Double): List<ObjectDet> {
        val stride = out.size / MAX_DET
        val labelNames = names[m] ?: names[DetectModel.COCO].orEmpty()
        return Yolo.decode(out, stride, labelNames, decodeMinScore).map { d ->
            val b = v.boxToFrame(doubleArrayOf(d.box[0].toDouble(), d.box[1].toDouble(), d.box[2].toDouble(), d.box[3].toDouble()))
            ObjectDet(d.label, Taxonomy.map(d.label) ?: AppClass.OTHER, d.score, b[0] * toWork, b[1] * toWork, b[2] * toWork, b[3] * toWork, if (m == DetectModel.COCO_FULL) DetectModel.COCO else m)
        }
    }

    private fun frameBox(b: Blob, scale: Double) = doubleArrayOf(b.x * scale, b.y * scale, (b.x + b.w) * scale, (b.y + b.h) * scale)

    fun summary(): DetectSummary = stats.summary(lastError).copy(fullRes = if (schedCfg.fullRes) fullRes.note else "not used")

    fun close() { pre.close(); whoPre.close(); runner.close() }

    companion object {
        const val KEEP_FRAMES = 8
        /** D-059: passes kept for the follower if it falls behind. */
        const val MAX_PENDING_PASSES = 8
        /** Weaker detections only help the follower keep objects it has; they are not listed. */
        const val LIST_MIN_SCORE = 0.25f
        /** D-061: a thing this sure decides whether the 640 px detector takes turns with the full-size one. */
        const val FOUND_MIN_SCORE = 0.35f
        /** D-064: the weakest detection the who-is-who network looks at, and the narrowest and shortest (px of the analysis frame): less shows nothing. */
        const val WHO_MIN_SCORE = 0.15f
        const val WHO_MIN_SIDE = 6.0
        const val WHO_MIN_LONG = 16.0

        /** What is followed as an object: things that can move by themselves. Null (a bag, a bench, a glove taken for something): only a motion can make it a track. */
        fun kindOf(c: AppClass): com.motionscout.track.ObjectKind? = when (c) {
            AppClass.PERSON -> com.motionscout.track.ObjectKind.PERSON
            AppClass.CAR, AppClass.BUS, AppClass.TRUCK, AppClass.TRAILER -> com.motionscout.track.ObjectKind.VEHICLE
            AppClass.BICYCLE -> com.motionscout.track.ObjectKind.BICYCLE
            AppClass.MOTORCYCLE -> com.motionscout.track.ObjectKind.MOTORCYCLE
            AppClass.DOG, AppClass.CAT, AppClass.BIRD, AppClass.OTHER_ANIMAL, AppClass.FISH -> com.motionscout.track.ObjectKind.ANIMAL
            AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE, AppClass.BOAT, AppClass.FLOATING_PLANT -> com.motionscout.track.ObjectKind.CRAFT
            AppClass.OTHER, AppClass.UNKNOWN -> null
        }
    }
}

/** Counters and timings of the detection pipeline (bounded), for the diagnostics export and the HUD. */
class DetectStats(private val keep: Int = 600) {
    /** Per model and accelerator ("COCO GPU", "COCO CPU"): the HUD's GPU-vs-CPU switch keeps both (D-044). */
    private val modelMs = LinkedHashMap<String, ArrayDeque<Double>>()
    private val backends = LinkedHashMap<DetectModel, String>()
    private val passMs = LinkedHashMap<DetectJob.Kind, ArrayDeque<Double>>()
    private val passes = LinkedHashMap<DetectJob.Kind, Long>()
    private val shownClasses = LinkedHashMap<String, Long>()
    private val regions = LinkedHashMap<String, Long>()
    var noFrame = 0L
    var busyFrames = 0L
    var errors = 0L
    /** D-062: passes whose detector gave no answer (it did not load, or failed): they count as no look at all. */
    @Volatile var unanswered = 0L
    /** Zoom or lens changes that dropped the scene map (Phase 6). */
    @Volatile var cameraChanges = 0L
    /** Scene passes whose frame was before the last camera change: map not installed (review pass, D-049). */
    @Volatile var staleScenes = 0L
    private var matched = 0L
    private var unmatched = 0L
    private var ignored = 0L
    private var used = 0L

    private fun key(m: DetectModel, backend: String) = "${m.name} ${backend.substringBefore(" (")}"

    @Synchronized fun model(m: DetectModel, backend: String, ms: Double) {
        backends[m] = backend
        modelMs.getOrPut(key(m, backend)) { ArrayDeque() }.let { q -> q.addLast(ms); if (q.size > keep) q.removeFirst() }
    }

    @Synchronized fun pass(kind: DetectJob.Kind, ms: Double, o: PassOutcome?) {
        passes.merge(kind, 1L, Long::plus)
        passMs.getOrPut(kind) { ArrayDeque() }.let { q -> q.addLast(ms); if (q.size > keep) q.removeFirst() }
        if (o != null) { matched += o.matchedBlobs; unmatched += o.unmatchedBlobs; ignored += o.ignoredDetections; used += o.usedDetections }
    }

    /** Per motion frame: the shown labels (track-frames per class and region). */
    @Synchronized fun onFrame(labels: Collection<TrackLabel>) {
        for (l in labels) { shownClasses.merge(l.cls.label, 1L, Long::plus); regions.merge(l.region.name, 1L, Long::plus) }
    }

    @Synchronized fun backend(m: DetectModel): String? = backends[m]

    /** Median ms of [m] on the accelerator it ran on last. */
    @Synchronized fun medianMs(m: DetectModel): Double? =
        backends[m]?.let { b -> modelMs[key(m, b)] }?.let { com.motionscout.core.Stats.median(it.toList()) }

    @Synchronized fun summary(lastError: String?) = DetectSummary(
        backends = backends.mapKeys { it.key.name },
        modelMs = modelMs.entries.associate { it.key to SummaryStat.of(it.value.toList()) },
        passes = passes.mapKeys { it.key.name },
        passMs = passMs.entries.associate { it.key.name to SummaryStat.of(it.value.toList()) },
        matchedBlobs = matched, unmatchedBlobs = unmatched, ignoredDetections = ignored, usedDetections = used,
        trackFramesByClass = LinkedHashMap(shownClasses), trackFramesByRegion = LinkedHashMap(regions),
        framesWithoutImage = noFrame, framesWhileBusy = busyFrames, errors = errors, lastError = lastError, cameraChanges = cameraChanges,
        staleScenes = staleScenes, unanswered = unanswered,
    )
}

@Serializable
data class DetectSummary(
    /** Per model: "GPU", "CPU", or "CPU (GPU failed: …)". */
    val backends: Map<String, String>,
    /** Per model and accelerator ("COCO GPU", "COCO CPU"), inference ms (input write + run + output read). */
    val modelMs: Map<String, SummaryStat>,
    /** Passes run per kind (FULL frame, CROP around a small blob, SCENE only). */
    val passes: Map<String, Long>,
    /** Whole pass ms per kind (preprocessing + models + decoding). */
    val passMs: Map<String, SummaryStat>,
    /** Blob judgements in passes: a detection matched / none did. */
    val matchedBlobs: Long,
    val unmatchedBlobs: Long,
    /** Detections no motion blob overlapped (parked cars, people standing still): ignored. */
    val ignoredDetections: Long,
    val usedDetections: Long,
    /** Shown labels, counted per track per motion frame. */
    val trackFramesByClass: Map<String, Long>,
    val trackFramesByRegion: Map<String, Long>,
    val framesWithoutImage: Long,
    /** Motion frames that arrived while a detection job was running (no new job started). */
    val framesWhileBusy: Long,
    val errors: Long,
    val lastError: String?,
    /** Zoom or lens changes that dropped the scene map (Phase 6, D-049). */
    val cameraChanges: Long = 0,
    /** Scene passes that finished after a camera change on a frame from before it: their map was dropped. */
    val staleScenes: Long = 0,
    /** D-062: passes whose detector gave no answer (it did not load, or failed): not counted as a look. */
    val unanswered: Long = 0,
    /** D-061: the full-size detector: its median pass time, or why it is off. */
    val fullRes: String? = null,
)
