package com.motionscout.detect

import com.motionscout.pipeline.Frame
import kotlinx.serialization.Serializable

/** The shipped models Phase 3 runs (assets/models, pinned in models/manifest.json). */
enum class DetectModel(val asset: String, val inputSize: Int, val inputHeight: Int = inputSize) {
    /**
     * YOLO26n, 80 COCO classes, NMS-free rows x1, y1, x2, y2, score, class (input px). Also the CPU fallback: the int8
     * weight file (yolo26n_w8a32, twice as fast on the CPU, D-006) loses the easy boat of the Phase 3 check, D-044.
     */
    COCO("yolo26n.tflite", 640),

    /**
     * D-061: the same YOLO26n for the whole upright 960×1280 picture: twice as sharp as [COCO], which sees the picture at
     * 480×640 with bars beside it. Finds people of 7–15 px (of 320) that [COCO] misses; about 3.4 times the work.
     */
    COCO_FULL("yolo26n_960x1280.tflite", 960, 1280),

    /** YOLOE-26n with the words of models/vocabulary.json baked in; rows carry 32 mask coefficients (ignored). */
    OPEN_VOCAB("yoloe26n_seg_custom.tflite", 640),

    /** Sky / water / ground / object / other probabilities at 1/8 of the input (D-044). */
    SCENE("scene_regions.tflite", 320),

    /**
     * D-064, who is who: OSNet x0.25. A person's crop (RGB in 0..1, colour last) → [com.motionscout.track.WhoLook.DIM]
     * numbers that stay much the same between two views of one person: keeps the numbers of people who cross apart.
     */
    WHO("osnet_x0_25_msmt17.tflite", 128, 256),
}

/** Rows of the NMS-free detection heads (Ultralytics export default max_det). */
const val MAX_DET = 1000

/** A detection in work-resolution pixels (the motion blobs' frame), ready for fusion. */
@Serializable
data class ObjectDet(
    val rawLabel: String,
    val cls: AppClass,
    val score: Float,
    val x0: Double, val y0: Double, val x1: Double, val y1: Double,
    val model: DetectModel,
) {
    val area: Double get() = (x1 - x0).coerceAtLeast(0.0) * (y1 - y0).coerceAtLeast(0.0)
}

/** Runs one shipped model on a prepared input; returns its main output (detection rows, or the scene map). */
interface ModelRunner : AutoCloseable {
    /** "GPU", "CPU", or "CPU (GPU failed: …)", per model as last run. */
    fun backend(model: DetectModel): String

    /** Inference time of the last [run] of [model], ms (write + run + read). */
    fun lastMs(model: DetectModel): Double

    /** Null if the model can't run at all (it failed to load on both GPU and CPU). */
    fun run(model: DetectModel, input: FloatArray): FloatArray?

    /**
     * What the pipeline calls: [input] shows [view] of [frame]. Only the offline replay uses them (it answers from
     * results recorded for that frame, DetectionReplayTest); a real runner just runs the model on [input].
     */
    fun run(model: DetectModel, input: FloatArray, frame: Frame, view: DetectView): FloatArray? = run(model, input)
}
