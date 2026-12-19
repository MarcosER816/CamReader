package com.motionscout.detect

import com.motionscout.bundle.BundleReader
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.probe.ModelLabels
import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Phase 3 offline replay (D-044): the four public street clips through the motion engine and the app's detection
 * pipeline (scheduler, crops, decoding, box mapping, scene regions, fusion). LiteRT has no JVM build, so the detector
 * and scene outputs are the shipped models' own results on the colour version of each frame, recorded by
 * models/detect_clips.py; a crop pass gets the full-frame detections inside the crop (a real crop pass sees more).
 */
class DetectionReplayTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val ids = listOf("crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave")
    private val names = Json { ignoreUnknownKeys = true }
        .decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models

    @Before fun load() = TestOpenCv.load()

    /** Answers from the recorded results of the frame (index by timestamp) as rows in the job's model input. */
    private class Replay(private val rec: JsonObject, private val index: Map<Long, Int>, private val names: Map<DetectModel, List<String>>) : ModelRunner {
        private val recW = rec.getValue("width").jsonPrimitive.int
        private val frames = rec.getValue("detections").jsonArray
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
            val k = frame.width.toDouble() / recW
            var row = 0
            for (d in frames[i].jsonArray.map { it.jsonArray }) {
                if (d[0].jsonPrimitive.content != model.name) continue
                val b = DoubleArray(4) { d[3 + it].jsonPrimitive.double * k }
                val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2
                if (cx < view.cropX || cx > view.cropX + view.cropW || cy < view.cropY || cy > view.cropY + view.cropH) continue
                val m = view.boxToModel(b)
                val o = row++ * stride
                for (j in 0 until 4) out[o + j] = m[j].toFloat()
                out[o + 4] = d[2].jsonPrimitive.float
                out[o + 5] = names.getValue(model).indexOf(d[1].jsonPrimitive.content).toFloat()
            }
            return out
        }
    }

    @Test fun publicClipsReplay() {
        val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))
        val report = StringBuilder()
        val results = HashMap<String, Pair<DetectSummary, Map<Int, AppClass>>>()
        for (id in ids) {
            val bus = FrameBus(); val frames = ArrayList<Frame>()
            bus.subscribe("collect") { frames += it }
            BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
            val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
            assertEquals(frames.size, rec.getValue("frames").jsonPrimitive.int)
            val index = frames.withIndex().associate { it.value.timestampNs to it.index }
            val pipeline = DetectionPipeline(Replay(rec, index, modelNames), modelNames)
            val engine = MotionEngine(MotionConfig())
            val finalClass = HashMap<Int, AppClass>()
            val raw = HashMap<String, Int>()
            for (f in frames) {
                pipeline.onFrame(f)
                val r = engine.process(f) ?: continue
                pipeline.onMotion(r)
                for ((tid, l) in pipeline.labels) { finalClass[tid] = l.cls; if (l.cls != AppClass.UNKNOWN) raw.merge("${l.cls.label}←${l.rawLabel}", 1, Int::plus) }
            }
            val s = pipeline.summary()
            results[id] = s to finalClass
            val byClass = finalClass.values.groupingBy { it.label }.eachCount()
            report.append("$id: ${frames.size} frames; passes ${s.passes}; blob judgements matched ${s.matchedBlobs} / unmatched ${s.unmatchedBlobs}; " +
                "detections used ${s.usedDetections}, ignored (no motion) ${s.ignoredDetections}; tracks by last label $byClass; " +
                "track-frames by label ${s.trackFramesByClass} (from raw labels $raw); by region ${s.trackFramesByRegion}\n")
        }
        println(report)
        for ((id, r) in results) {
            val (s, classes) = r
            // Still things the detectors name (parked cars, traffic lights) are ignored, never labelled as movers.
            assertTrue("$id: detections without motion must be ignored", s.ignoredDetections > s.usedDetections)
            // Street clips: no mover is called a sky or water class.
            assertTrue("$id: $classes", classes.values.none { it in setOf(AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE, AppClass.FISH, AppClass.BOAT) })
            assertEquals(0L, s.errors)
        }
    }
}
