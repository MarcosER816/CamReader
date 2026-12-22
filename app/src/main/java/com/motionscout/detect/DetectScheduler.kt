package com.motionscout.detect

import com.motionscout.motion.Blob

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
    val sceneSize: Int = 320,
)

/** One detection job: models to run on [view] of one frame, and optionally the scene model on [sceneView]. */
class DetectJob(
    val view: DetectView?,
    val models: List<DetectModel>,
    val sceneView: DetectView?,
    val kind: Kind,
    /** The track a crop is for. */
    val focusId: Int? = null,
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
        val mayCrop = frame - lastCropAt >= cfg.minCropGapFrames
        if (mayCrop) fresh.firstOrNull { small(it, scale) }?.let { return crop(it, "new") }
        // before the full pass: at a full pass every frame it would never get its turn (D-059)
        if (mayCrop) live.filter { b -> small(b, scale) && label(b.id).let { it == null || it.cls == AppClass.UNKNOWN } && frame - (lastCrop[b.id] ?: Int.MIN_VALUE / 2) >= cfg.cropRevisitFrames }
            .minByOrNull { lastCrop[it.id] ?: Int.MIN_VALUE / 2 }?.let { return crop(it, "revisit") }
        if (fresh.any { !small(it, scale) } || frame - lastFull >= cfg.everyFrames) {
            lastFull = frame; fullPasses++
            if (sceneView != null) lastScene = frame
            live.forEach { if (!small(it, scale)) seen += it.id }
            val wantOpen = fullPasses % cfg.openVocabEveryPasses == 0 && live.any { b ->
                val l = label(b.id)
                l == null || l.cls == AppClass.UNKNOWN || l.cls == AppClass.OTHER || l.region == Region.SKY || l.region == Region.WATER
            }
            val models = if (wantOpen) listOf(DetectModel.COCO, DetectModel.OPEN_VOCAB) else listOf(DetectModel.COCO)
            return DetectJob(DetectView.full(frameW, frameH, rotationDegrees, cfg.detectSize), models, sceneView, DetectJob.Kind.FULL)
        }
        if (sceneView != null) { lastScene = frame; return DetectJob(null, emptyList(), sceneView, DetectJob.Kind.SCENE) }
        return null
    }

    private fun small(b: Blob, scale: Double) = maxOf(b.w, b.h) * scale < cfg.smallSidePx

    fun reset() { seen.clear(); lastCrop.clear(); lastFull = Int.MIN_VALUE / 2; lastCropAt = Int.MIN_VALUE / 2; lastScene = Int.MIN_VALUE / 2; fullPasses = 0 }
}
