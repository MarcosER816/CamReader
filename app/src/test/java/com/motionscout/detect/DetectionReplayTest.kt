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
            val pipeline = DetectionPipeline(RecordedModelRunner(rec, index, modelNames), modelNames)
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
