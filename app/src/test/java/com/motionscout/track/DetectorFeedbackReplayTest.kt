package com.motionscout.track

import com.motionscout.bundle.BundleReader
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.RecordedModelRunner
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.probe.ModelLabels
import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * D-057: the detector's looks fed back into the tracker (veto of held boxes, keep at a detection, whole-object box),
 * on the app's own path: motion → [TrackingStage] → [DetectionPipeline] (recorded detections stand in for LiteRT, a
 * full pass every 3rd frame as in the app) → [TrackingStage.onDetector] before the next frame, as SurveySession does.
 *
 * Measures per clip and tracker (proxies, no hand labels; the detector misses things and boxes parked cars too):
 *  - on-mover: share of shown, seen track-frames whose centre is inside a recorded detector box of a moving-object class
 *    (person, bicycle, car, motorcycle, bus, truck; score ≥ 0.4) in that frame (precision);
 *  - held on-mover: the same for the frames held without motion (a stopped object, or a stuck box);
 *  - box IoU: of the on-mover track-frames, the mean IoU of the shown box with the best such detector box (does the box
 *    cover the object, or only a moving part of it);
 *  - movers covered: share of mover detections (score ≥ 0.5, side ≥ 12 work px) that some shown track's centre is in
 *    (recall, of everything the detector sees, still or not: an upper bound nobody reaches, as standing people do not count).
 */
class DetectorFeedbackReplayTest {
    private val root = TrackReplay.root
    private val movers = setOf("person", "bicycle", "car", "motorcycle", "bus", "truck")
    private val names = com.motionscout.TestJson
        .decodeFromString(ModelLabels.serializer(), File(root, "app/src/main/assets/models/labels.json").readText()).models
    private val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))

    val configs = linkedMapOf(
        "before D-055" to TrackerConfig(verify = false, hold = false, detector = false),
        "D-055" to TrackerConfig(detector = false),
        "D-057" to TrackerConfig(),
    )

    class Clip(val id: String, val frames: List<Frame>, val results: List<MotionResult>, val rec: JsonObject, val movers: List<List<DoubleArray>>)

    class Score(val ids: Int, val trackFrames: Int, val perFrame: Double, val onMover: Double, val heldFrames: Int, val heldOnMover: Double,
                val boxIou: Double, val covered: Double, val summary: TrackSummary) {
        fun line() = String.format(Locale.US, "ids %3d, track-frames %4d (%.2f/frame), on a mover %3.0f %%, held %3d (on a mover %3.0f %%), box IoU %.2f, movers covered %3.0f %%, vetoes %d, held at a detection %d, parts hidden %d",
            ids, trackFrames, perFrame, onMover * 100, heldFrames, heldOnMover * 100, boxIou, covered * 100, summary.detectorVetoes, summary.heldByDetector, summary.partsHidden)
    }

    fun load(id: String): Clip {
        TestOpenCv.load()
        val bus = FrameBus(); val frames = ArrayList<Frame>()
        bus.subscribe("collect") { frames += it }
        BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
        val engine = MotionEngine(MotionConfig())
        val results = frames.mapNotNull { engine.process(it) }
        val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
        val scale = 320.0 / rec.getValue("width").jsonPrimitive.double
        val mv = rec.getValue("detections").jsonArray.map { fr ->
            fr.jsonArray.mapNotNull { d ->
                val a = d.jsonArray
                if (a[1].jsonPrimitive.content !in movers || a[2].jsonPrimitive.double < 0.4) null
                else DoubleArray(5) { k -> if (k < 4) a[3 + k].jsonPrimitive.double * scale else a[2].jsonPrimitive.double }
            }
        }
        return Clip(id, frames, results, rec, mv)
    }

    /** [late]: the detector's answers reach the tracker this many frames later (0: before the next frame, the replay's best case). */
    fun score(c: Clip, cfg: TrackerConfig, late: Int = 0, onFrame: ((Int, TrackedMotion) -> Unit)? = null): Score {
        val queue = ArrayDeque<List<DetectorLook>>()
        val index = c.frames.withIndex().associate { it.value.timestampNs to it.index }
        val pipeline = DetectionPipeline(RecordedModelRunner(c.rec, index, modelNames), modelNames)
        val stage = TrackingStage(cfg)
        val byTs = c.frames.associateBy { it.timestampNs }
        val ids = HashSet<Int>(); var shown = 0; var on = 0; var held = 0; var heldOn = 0; var iouSum = 0.0
        var targets = 0; var hitTargets = 0
        for (r in c.results) {
            byTs[r.timestampNs]?.let { pipeline.onFrame(it) }
            queue.addLast(pipeline.takeLooks())
            if (queue.size > late) stage.onDetector(queue.removeFirst())
            val tm = stage.onMotion(r)
            pipeline.onMotion(r, tm.blobs)
            val i = index.getValue(r.timestampNs)
            onFrame?.invoke(i, tm)
            val seen = tm.tracks.shown.filter { it.seen }
            val boxes = c.movers[i]
            for (t in seen) {
                ids += t.id; shown++
                val inside = boxes.filter { b -> t.cx in b[0]..b[2] && t.cy in b[1]..b[3] }
                if (t.held) held++
                if (inside.isEmpty()) continue
                on++; if (t.held) heldOn++
                iouSum += inside.maxOf { iou(t, it) }
            }
            for (b in boxes) {
                if (b[4] < 0.5 || min(b[2] - b[0], b[3] - b[1]) < 12) continue
                targets++
                if (seen.any { t -> t.cx in b[0]..b[2] && t.cy in b[1]..b[3] }) hitTargets++
            }
        }
        return Score(ids.size, shown, shown.toDouble() / max(1, c.results.size), on.toDouble() / max(1, shown), held,
            heldOn.toDouble() / max(1, held), iouSum / max(1, on), hitTargets.toDouble() / max(1, targets), stage.summary())
    }

    private fun iou(t: TrackOut, b: DoubleArray): Double {
        val ix = min(t.x + t.w, b[2]) - max(t.x, b[0]); val iy = min(t.y + t.h, b[3]) - max(t.y, b[1])
        if (ix <= 0 || iy <= 0) return 0.0
        val inter = ix * iy
        return inter / (t.w * t.h + (b[2] - b[0]) * (b[3] - b[1]) - inter)
    }

    /** Local look only (MOTIONSCOUT_DUMP=dir): per clip and tracker, the shown boxes per frame as CSV (frame, id, x, y, w, h, held). */
    @Test fun dump() {
        val dir = System.getenv("MOTIONSCOUT_DUMP")
        org.junit.Assume.assumeTrue(dir != null)
        for (id in TrackReplay.selected(TrackReplay.PUBLIC + TrackReplay.WALKING)) {
            val c = load(id)
            for ((name, cfg) in configs) {
                val csv = StringBuilder("frame,id,x,y,w,h,held\n")
                score(c, cfg) { i, tm ->
                    for (t in tm.tracks.shown.filter { it.seen })
                        csv.append(String.format(Locale.US, "%d,%d,%.1f,%.1f,%.1f,%.1f,%d\n", i, t.id, t.x, t.y, t.w, t.h, if (t.held) 1 else 0))
                }
                File(dir, "${id}_${name.replace(" ", "_")}.csv").writeText(csv.toString())
            }
        }
    }

    @Test fun allClips() {
        val all = HashMap<String, Map<String, Score>>()
        for (id in TrackReplay.selected(TrackReplay.PUBLIC + TrackReplay.WALKING)) {
            val c = load(id)
            val byCfg = configs.mapValues { (_, cfg) -> score(c, cfg) }
            all[id] = byCfg
            for (late in listOf(3, 6)) println(String.format(Locale.US, "%-22s D-057 late %d  %s", id, late, score(c, TrackerConfig(), late).line()))
            for ((name, s) in byCfg) println(String.format(Locale.US, "%-22s %-13s %s", id, name, s.line()))
        }
        // D-057 must not cost precision on any clip, and must cover the objects better where it holds boxes
        for ((id, m) in all) {
            val a = m.getValue("D-055"); val b = m.getValue("D-057")
            assertTrue("$id on-mover ${b.onMover} < ${a.onMover}", b.onMover >= a.onMover - 0.02)
            assertTrue("$id box IoU ${b.boxIou} < ${a.boxIou}", b.boxIou >= a.boxIou - 0.02)
        }
    }
}
