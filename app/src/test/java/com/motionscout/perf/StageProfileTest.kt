package com.motionscout.perf

import com.motionscout.bundle.BundleReader
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.RecordedModelRunner
import com.motionscout.gallery.GalleryStage
import com.motionscout.gallery.SeenGallery
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.probe.ModelLabels
import com.motionscout.testing.TestOpenCv
import com.motionscout.track.TrackingStage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Phase 8 (D-051, MASTER_PROMPT: "profile each stage"): per-frame time of every stage of the app's per-frame path on the
 * 4 public clips, the way the app chains them (motion → tracking → detection host side → gallery). The detector
 * models are not run here (recorded outputs, as in the other replays): their phone times come from the probe and the
 * soak export. The numbers are this desktop JVM's: they rank the stages, they are not the phone's.
 */
class StageProfileTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val ids = listOf("crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave")
    private val names = com.motionscout.TestJson.decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models
    private val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))

    @Before fun load() = TestOpenCv.load()

    private fun pct(v: List<Double>, p: Double) = if (v.isEmpty()) Double.NaN else v.sorted()[minOf(v.size - 1, (v.size * p).toInt())]

    @Test fun profileEachStage() {
        val outer = LinkedHashMap<String, ArrayList<Double>>()
        val inner = LinkedHashMap<String, ArrayList<Double>>()
        var frames = 0; var size = ""
        for (id in ids) {
            val bus = FrameBus(); val clean = ArrayList<Frame>()
            bus.subscribe("collect") { clean += it }
            BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
            val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
            check(clean.size == rec.getValue("frames").jsonPrimitive.int)
            val index = clean.indices.associate { clean[it].timestampNs to it }
            val engine = MotionEngine(MotionConfig(), { 70.0 }, { _, _ -> doubleArrayOf(0.0, 0.0, 0.0) })
            val tracking = TrackingStage()
            val pipeline = DetectionPipeline(RecordedModelRunner(rec, index, modelNames), modelNames)
            val gallery = GalleryStage(SeenGallery(), embedder = null)
            size = "${clean[0].width}×${clean[0].height}"
            fun <T> time(name: String, block: () -> T): T {
                val t0 = System.nanoTime(); val r = block()
                outer.getOrPut(name) { ArrayList() } += (System.nanoTime() - t0) / 1e6
                return r
            }
            for (f in clean) {
                time("detect.onFrame") { pipeline.onFrame(f) }
                val r = time("motion (engine total)") { engine.process(f) } ?: continue
                frames++
                r.stageMs.forEach { (k, v) -> if (k != "total") inner.getOrPut(k) { ArrayList() } += v }
                val t = time("tracking") { tracking.onMotion(r) }
                time("detect.onMotion (host: schedule, preprocess, decode, fuse)") { pipeline.onMotion(r, t.blobs) }
                time("gallery.onTracks (no embedder)") { gallery.onTracks(t, HashMap(pipeline.labels)) }
            }
            engine.close()
        }
        println("Per-frame stage times on this JVM over $frames frames of the 4 public clips ($size), median / p95 ms:")
        for ((k, v) in outer) println(String.format(Locale.US, "  %-60s %7.2f / %7.2f", k, pct(v, 0.5), pct(v, 0.95)))
        println("Inside the motion engine (its own stage timers), by median:")
        for ((k, v) in inner.entries.sortedByDescending { pct(it.value, 0.5) }.take(12)) println(String.format(Locale.US, "  %-40s %7.2f / %7.2f", k, pct(v, 0.5), pct(v, 0.95)))
        assertTrue(frames > 400)
        assertTrue(outer.values.all { v -> v.all { it.isFinite() && it >= 0 } })
    }
}
