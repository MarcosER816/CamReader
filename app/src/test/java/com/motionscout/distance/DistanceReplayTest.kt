package com.motionscout.distance

import com.motionscout.bundle.BundleReader
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.RecordedModelRunner
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.ReplaySource
import com.motionscout.probe.ModelLabels
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import com.motionscout.profile.DeviceCameraProfile
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.TestOpenCv
import com.motionscout.track.TrackingStage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/**
 * Phase 5 offline replay (D-048), informational: the four public street clips (clean and degraded with
 * [FrameAugment]) through motion → tracking → detection (the shipped models' recorded outputs) → distance. The clips
 * come from unknown cameras without metadata, so the stage is given an assumed camera: the phone's main lens at 1.0×
 * (hFOV 70°). The distances are therefore not checked against truth (there is none); the replay checks that every
 * confirmed, labelled track gets a finite distance with its σ, and prints how far, how sure and how steady (median
 * frame-to-frame change of ln R) they are. CSV of the distances per frame: app/build/reports/distance/.
 */
class DistanceReplayTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/public/sources.json").exists() }
    private val ids = listOf("crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave")
    private val names = lenient.decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models
    private val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))
    private val profile = DeviceCameraProfile.from(ProbeJson.decodeFromString(ProbeReport.serializer(),
        File(root, "app/src/test/resources/phase0_probe_poco_f7_ultra.json").readText()))
    private val priors = SizePriorTable.parse(File(root, "app/src/main/assets/config/distance_priors.json").readText())
    private val outDir = File(root, "app/build/reports/distance").apply { mkdirs() }

    @Before fun load() = TestOpenCv.load()

    private companion object { val lenient = Json { ignoreUnknownKeys = true } }

    private class Out(val trackFrames: Int, val shownFrames: Int, val tracks: Int, val nonFinite: Int, val summary: DistanceSummary)

    private fun replay(id: String, variant: String, augment: (List<Frame>) -> List<Frame>): Out {
        val bus = FrameBus(); val clean = ArrayList<Frame>()
        bus.subscribe("collect") { clean += it }
        BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
        val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
        assertEquals(clean.size, rec.getValue("frames").jsonPrimitive.int)
        val frames = augment(clean)
        // the recorded detections belong to the clean frames: index each (maybe jittered) frame by the nearest clean one
        val index = frames.associate { f -> f.timestampNs to clean.indices.minByOrNull { abs(clean[it].timestampNs - f.timestampNs) }!! }
        val pipeline = DetectionPipeline(RecordedModelRunner(rec, index, modelNames), modelNames)
        val engine = MotionEngine(MotionConfig())
        val tracking = TrackingStage()
        val stage = DistanceStage(CameraModel(profile), priors)
        var trackFrames = 0; var shown = 0; var nonFinite = 0
        val ids = HashSet<Int>()
        val csv = StringBuilder("frame,timestamp_ns,track,class,range_m,range_sigma_m,shown,size_updates,size_this_frame\n")
        val last = HashMap<Int, Double>(); val steps = ArrayList<Double>()
        val byClass = HashMap<String, MutableList<Double>>(); val rel = ArrayList<Double>()
        for ((n, f) in frames.withIndex()) {
            pipeline.onFrame(f)
            val r = engine.process(f) ?: continue
            val t = tracking.onMotion(r)
            pipeline.onMotion(r, t.blobs)
            // assumed camera (see the class comment): the main lens at 1.0×
            val d = stage.onFrame(t.tracks, FrameMeta(f.timestampNs, zoomRatio = 1.0f, physicalCameraId = "2"), r.rotationDegrees, pipeline.labels)
            for (td in d.tracks.values) {
                trackFrames++
                if (!td.rangeM.isFinite() || !td.rangeSigmaM.isFinite() || td.rangeM <= 0) nonFinite++
                if (td.shown) {
                    shown++; ids += td.id
                    byClass.getOrPut(td.cls ?: "?") { ArrayList() } += td.rangeM; rel += td.sigmaM / td.depthM
                    last[td.id]?.let { steps += abs(ln(td.rangeM / it)) }
                    last[td.id] = td.rangeM
                } else last.remove(td.id)
                csv.append(String.format(Locale.US, "%d,%d,%d,%s,%.3f,%.3f,%b,%d,%s\n", n, f.timestampNs, td.id, td.cls ?: "", td.rangeM, td.rangeSigmaM, td.shown, td.sizeUpdates,
                    td.size?.detail?.substringAfter('(')?.substringBefore(' ') ?: ""))
            }
        }
        File(outDir, "${id}_$variant.csv").writeText(csv.toString())
        val s = stage.summary()
        fun med(l: List<Double>) = if (l.isEmpty()) Double.NaN else l.sorted()[l.size / 2]
        println(String.format(Locale.US, "%-22s %-6s tracks with a distance %2d, shown track-frames %4d of %4d; range by class (median m) %s; σ/Z median %.3f; " +
            "frame-to-frame |Δ ln R| median %.4f (p90 %.4f); size measurements detector %d / motion %d; gated out %s",
            id, variant, ids.size, shown, trackFrames, byClass.mapValues { String.format(Locale.US, "%.1f (n %d)", med(it.value), it.value.size) }, med(rel), med(steps),
            if (steps.isEmpty()) Double.NaN else steps.sorted()[(steps.size * 9) / 10], s.detectorSizeMeasurements, s.motionSizeMeasurements, s.rejectedMeasurements))
        return Out(trackFrames, shown, ids.size, nonFinite, s)
    }

    @Test fun publicClips() {
        val variants = listOf<Pair<String, (List<Frame>) -> List<Frame>>>(
            "clean" to { fs -> fs },
            "noise8" to { fs -> fs.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt()) } },
            "drop10" to { fs -> FrameAugment.dropAndJitter(fs, 0.1, 3_000_000L, seed = 9) },
        )
        var anyShown = 0
        for (id in ids) for ((v, fn) in variants) {
            val o = replay(id, v, fn)
            assertEquals("$id $v: non-finite distances", 0, o.nonFinite)
            if (v == "clean") anyShown += o.shownFrames
            // every distance comes from a measurement: a track without a class prior (or never inside the frame) has none
            assertTrue(o.summary.detectorSizeMeasurements + o.summary.motionSizeMeasurements >= o.tracks)
        }
        assertTrue("no distance shown on any public clip", anyShown > 0)
    }
}
