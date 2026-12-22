package com.motionscout.detect

import com.motionscout.motion.Blob
import com.motionscout.motion.BlobSource

/** When and where to run the detectors (D-044). Frames are motion frames; sizes in frame (camera) pixels. */
data class SchedulerConfig(
    /**
     * A full-frame detection pass every this many frames, when the detection thread is free (D-059: every frame; the phone
     * needs ~20 ms per pass on the GPU, Phase 0 probe). The objects are followed by these passes.
     */
    val everyFrames: Int = 1,
    /** Scene model every this many frames (15 at 30 fps = 2 Hz). */
    val sceneEveryFrames: Int = 15,
    /** A new blob whose larger side is below this (frame px) is first looked at in a crop ... */
    val smallSidePx: Int = 96,
    /** ... of this side (frame px), scaled up to the model's 640: a 20 px object becomes 40 px. */
    val cropSide: Int = 320,
    /** Frames between two crop passes at least: they run two models, and the full passes that follow the objects must not wait (D-059). */
    val minCropGapFrames: Int = 10,
    /** An unlabelled small track gets another crop pass after this many frames. */
    val cropRevisitFrames: Int = 15,
    /** The open-vocabulary model runs on every n-th full pass, and only while some track lacks a COCO class or is in the sky or water. */
    val openVocabEveryPasses: Int = 6,
    val detectSize: Int = 640,
    /**
     * D-061: full-frame passes use the full-size detector ([DetectModel.COCO_FULL]) when the upright picture has its shape
     * (3:4). Off here (replays, other pictures); the app turns it on while [FullResPolicy] finds it fast enough.
     */
    val fullRes: Boolean = false,
    /**
     * ... and every this many of them is one with the 640 px detector while something big ([bigSide]) is in the picture:
     * the full-size one misses what fills much of it (coco128: things of over half its height 55-62 % against 82-83 %),
     * the small one what is tiny. With nothing big around, only every [smallInputProbe]-th looks for it: taking turns all
     * the time follows small things less (14 clips: tiny people 88-90 % against 92 %).
     */
    val smallInputEvery: Int = 2,
    val smallInputProbe: Int = 10,
    /** Something this large (larger side, share of the picture's longer side) counts as big, for this many full passes after it was last found. */
    val bigSide: Double = 0.4,
    val bigPasses: Int = 10,
    /** What each of the two finds reliably, larger side as a share of the picture's longer side: the full-size one below, the 640 px one above. */
    val fullResMaxSide: Double = 0.5,
    val smallInputMinSide: Double = 0.1,
    /** Replays of landscape clips: the full-size detector for any shape. */
    val fullResAnyShape: Boolean = false,
    val sceneSize: Int = 320,
)

/**
 * D-061: is the full-size detector fast enough on this phone? It runs on the GPU or NPU only, and while its median pass
 * takes at most [maxMs]: measured on 14 clips, a full-size pass every 67 ms follows more than the 640 px one every 33 ms
 * does, one every 100 ms about as much, and slower ones less. Too slow, it pauses for [pauseS] (something else may have
 * kept the phone busy) and is tried again, each time after twice as long, up to [maxPauseS]. Where it cannot run (no GPU,
 * it does not load) it stays off until [reset] (new accelerator). A replay's times say nothing about the phone: not judged.
 */
class FullResPolicy(val maxMs: Double = 95.0, private val warmUp: Int = 3, private val window: Int = 15, private val pauseS: Double = 30.0, private val maxPauseS: Double = 480.0) {
    @Volatile var on = true; private set
    /** Why it is off, or its median time. */
    @Volatile var note = "not measured yet"; private set
    private val ms = ArrayDeque<Double>()
    private var n = 0
    /** When it is tried again (frame time, ns); null: not by itself. */
    private var againNs: Long? = null
    private var pause = pauseS

    @Synchronized fun onPass(passMs: Double, backend: String, atNs: Long = 0L) {
        if (!on || backend == "replay") return
        if (!backend.startsWith("GPU") && !backend.startsWith("NPU")) { giveUp("it runs on $backend"); return }
        if (++n <= warmUp) return
        ms.addLast(passMs); if (ms.size > window) ms.removeFirst()
        val m = com.motionscout.core.Stats.median(ms.toList()) ?: return
        note = String.format(java.util.Locale.US, "%.0f ms", m)
        if (ms.size == window && m > maxMs) {
            giveUp(String.format(java.util.Locale.US, "%.0f ms per pass, over %.0f; again after %.0f s", m, maxMs, pause))
            againNs = atNs + (pause * 1e9).toLong(); pause = minOf(2 * pause, maxPauseS)
        }
    }

    @Synchronized fun giveUp(why: String) { if (on) { on = false; note = "off: $why" } }
    /** Is it in use at frame time [nowNs]? Turns it on again after a pause. */
    @Synchronized fun onAt(nowNs: Long): Boolean {
        val t = againNs
        if (!on && t != null && nowNs >= t) { on = true; againNs = null; note = "trying again"; ms.clear(); n = 0 }
        return on
    }
    @Synchronized fun reset() { on = true; note = "not measured yet"; ms.clear(); n = 0; againNs = null; pause = pauseS }
}

/** One detection job: models to run on [view] of one frame, and optionally the scene model on [sceneView]. */
class DetectJob(
    val view: DetectView?,
    val models: List<DetectModel>,
    val sceneView: DetectView?,
    val kind: Kind,
    /** The track a crop is for. */
    val focusId: Int? = null,
    /** D-061: what these models find reliably on this view (larger side, share of the picture's longer side; 1 and more: any size). */
    val minSide: Double = 0.0,
    val maxSide: Double = 1.0,
) {
    enum class Kind { FULL, CROP, SCENE }
}

/**
 * Decides the next job when the detection thread is free (never queues: a slow detector simply runs less often).
 * Order: a new small blob → a crop around it (both detectors); an unlabelled small track not looked at closely for a while
 * → a crop (crops at least [SchedulerConfig.minCropGapFrames] apart); a new blob, or a full pass due → full frame; else the
 * scene model alone if it is due.
 */
class DetectScheduler(cfg: SchedulerConfig = SchedulerConfig()) {
    /** Phase 8 (D-051): the thermal policy changes the rates while the app runs (motion thread, like [next]). */
    @Volatile var cfg: SchedulerConfig = cfg
    private val seen = HashSet<Int>()
    private val lastCrop = HashMap<Int, Int>()
    private var lastFull = Int.MIN_VALUE / 2
    private var lastCropAt = Int.MIN_VALUE / 2
    private var lastScene = Int.MIN_VALUE / 2
    private var fullPasses = 0
    private var lastBig = Int.MIN_VALUE / 2

    /** D-061: the larger side of the largest thing the last pass found (share of the picture's longer side). */
    fun found(largest: Double) { if (largest >= cfg.bigSide) lastBig = fullPasses }

    /**
     * [blobs] are this frame's reported blobs (work px); [scale] = frame px per work px; [label] the fusion's current
     * label of a track (null: none yet).
     */
    fun next(
        frame: Int, blobs: List<Blob>, frameW: Int, frameH: Int, rotationDegrees: Int, scale: Double,
        label: (Int) -> TrackLabel?,
    ): DetectJob? {
        val sceneView = if (frame - lastScene >= cfg.sceneEveryFrames) DetectView.full(frameW, frameH, rotationDegrees, cfg.sceneSize) else null
        fun crop(b: Blob, kind: String): DetectJob {
            lastCrop[b.id] = frame; lastCropAt = frame; seen += b.id
            if (sceneView != null) lastScene = frame
            val v = DetectView.crop(frameW, frameH, (b.x + b.w / 2) * scale, (b.y + b.h / 2) * scale, cfg.cropSide, rotationDegrees, cfg.detectSize)
            return DetectJob(v, listOf(DetectModel.COCO, DetectModel.OPEN_VOCAB), sceneView, DetectJob.Kind.CROP, b.id)
        }
        val live = blobs.filter { it.missed == 0 }
        val fresh = live.filter { it.id !in seen }
        // D-062: a followed object ([BlobSource.HELD]) was found by the detector itself: no crop to learn what it is
        val regions = live.filter { it.source != BlobSource.HELD }
        val mayCrop = frame - lastCropAt >= cfg.minCropGapFrames
        if (mayCrop) regions.firstOrNull { it.id !in seen && small(it, scale) }?.let { return crop(it, "new") }
        // before the full pass: at a full pass every frame it would never get its turn (D-059)
        if (mayCrop) regions.filter { b -> small(b, scale) && label(b.id).let { it == null || it.cls == AppClass.UNKNOWN } && frame - (lastCrop[b.id] ?: Int.MIN_VALUE / 2) >= cfg.cropRevisitFrames }
            .minByOrNull { lastCrop[it.id] ?: Int.MIN_VALUE / 2 }?.let { return crop(it, "revisit") }
        if (fresh.any { !small(it, scale) } || frame - lastFull >= cfg.everyFrames) {
            lastFull = frame; fullPasses++
            if (sceneView != null) lastScene = frame
            live.forEach { if (!small(it, scale)) seen += it.id }
            val wantOpen = fullPasses % cfg.openVocabEveryPasses == 0 && live.any { b ->
                val l = label(b.id)
                l == null || l.cls == AppClass.UNKNOWN || l.cls == AppClass.OTHER || l.region == Region.SKY || l.region == Region.WATER
            }
            val both = cfg.fullRes && fits(frameW, frameH, rotationDegrees)
            val turn = if (fullPasses - lastBig <= cfg.bigPasses) cfg.smallInputEvery else cfg.smallInputProbe
            val big = both && (turn <= 1 || fullPasses % turn != 0)
            val coco = if (big) DetectModel.COCO_FULL else DetectModel.COCO
            val models = if (wantOpen) listOf(coco, DetectModel.OPEN_VOCAB) else listOf(coco)
            val view = if (big) DetectView.full(frameW, frameH, rotationDegrees, coco.inputSize, coco.inputHeight) else DetectView.full(frameW, frameH, rotationDegrees, cfg.detectSize)
            return DetectJob(view, models, sceneView, DetectJob.Kind.FULL, minSide = if (both && !big) cfg.smallInputMinSide else 0.0, maxSide = if (big) cfg.fullResMaxSide else 1.0)
        }
        if (sceneView != null) { lastScene = frame; return DetectJob(null, emptyList(), sceneView, DetectJob.Kind.SCENE) }
        return null
    }

    /** The upright picture has the shape of the full-size detector's input (else half of it would be bars). */
    private fun fits(w: Int, h: Int, rotationDegrees: Int): Boolean {
        if (cfg.fullResAnyShape) return true
        val q = rotationDegrees == 90 || rotationDegrees == 270; val uw = if (q) h else w; val uh = if (q) w else h
        return kotlin.math.abs(uw.toDouble() / uh - DetectModel.COCO_FULL.inputSize.toDouble() / DetectModel.COCO_FULL.inputHeight) < 0.02
    }

    /** The full-size detector sees things of half that size as well as a crop of the small one would. */
    private fun small(b: Blob, scale: Double) = maxOf(b.w, b.h) * scale < if (cfg.fullRes) cfg.smallSidePx / 2 else cfg.smallSidePx

    fun reset() { seen.clear(); lastCrop.clear(); lastFull = Int.MIN_VALUE / 2; lastCropAt = Int.MIN_VALUE / 2; lastScene = Int.MIN_VALUE / 2; fullPasses = 0; lastBig = Int.MIN_VALUE / 2 }
}
