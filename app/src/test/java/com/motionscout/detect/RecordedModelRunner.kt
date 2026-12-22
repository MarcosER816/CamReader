package com.motionscout.detect

import com.motionscout.pipeline.Frame
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The shipped models' recorded outputs on the public clips (testdata/public/detections/<id>.json, written by
 * models/detect_clips.py; LiteRT has no JVM build), shared by the Phase 3 and Phase 5 replays.
 * Answers from the recorded results of the frame (index by timestamp) as rows in the job's model input.
 */
internal class RecordedModelRunner(private val rec: JsonObject, private val index: Map<Long, Int>, private val names: Map<DetectModel, List<String>>,
                                   /** D-061: what the full-size detector found, if it was recorded too. */
                                   full: JsonObject? = null,
                                   /** D-064: the frames lie on their side (rotation 90, like the phone's) and what was recorded is of the upright picture. */
                                   private val turned: Boolean = false,
                                   /** D-057: the frame's simulated digital zoom (scale about the centre, 1 = the recorded view): boxes are scaled with it. */
                                   private val zoomOf: (Frame) -> Double = { 1.0 }) : ModelRunner {
    private val recs = listOfNotNull(rec, full).map { it.getValue("width").jsonPrimitive.int to it.getValue("detections").jsonArray }
    private val scenes = rec.getValue("scene").jsonObject
    private val sceneEvery = rec.getValue("scene_every").jsonPrimitive.int
    override fun backend(model: DetectModel) = "replay"
    override fun lastMs(model: DetectModel) = 0.0
    override fun close() {}
    override fun run(model: DetectModel, input: FloatArray): FloatArray? = error("replay needs the frame")
    override fun run(model: DetectModel, input: FloatArray, frame: Frame, view: DetectView): FloatArray? {
        val i = index[frame.timestampNs] ?: return null
        if (model == DetectModel.SCENE) {
            val key = (i / sceneEvery * sceneEvery).toString()
            return scenes.getValue(key).jsonArray.map { it.jsonPrimitive.int / 100f }.toFloatArray()
        }
        val stride = if (model == DetectModel.OPEN_VOCAB) 38 else 6
        val out = FloatArray(MAX_DET * stride)
        val (recW, frames) = if (model == DetectModel.COCO_FULL) recs.last() else recs.first()
        val k = (if (turned) frame.height else frame.width).toDouble() / recW
        var row = 0
        for (d in frames[i].jsonArray.map { it.jsonArray }) {
            if (d[0].jsonPrimitive.content != (if (model == DetectModel.COCO_FULL) DetectModel.COCO else model).name) continue
            val zs = zoomOf(frame)
            val c = doubleArrayOf((frame.width - 1) / 2.0, (frame.height - 1) / 2.0)
            val r = DoubleArray(4) { d[3 + it].jsonPrimitive.double * k }
            val at = if (turned) doubleArrayOf(r[1], frame.height - r[2], r[3], frame.height - r[0]) else r
            val b = DoubleArray(4) { c[it % 2] + (at[it] - c[it % 2]) * zs }
            if (b[2] <= 0 || b[3] <= 0 || b[0] >= frame.width || b[1] >= frame.height) continue
            for (j in 0 until 4) b[j] = b[j].coerceIn(0.0, (if (j % 2 == 0) frame.width else frame.height).toDouble())
            val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2
            if (cx < view.cropX || cx > view.cropX + view.cropW || cy < view.cropY || cy > view.cropY + view.cropH) continue
            val m = view.boxToModel(b)
            val o = row++ * stride
            for (j in 0 until 4) out[o + j] = m[j].toFloat()
            out[o + 4] = d[2].jsonPrimitive.float
            out[o + 5] = (names[model] ?: names.getValue(DetectModel.COCO)).indexOf(d[1].jsonPrimitive.content).toFloat()
        }
        return out
    }
}
