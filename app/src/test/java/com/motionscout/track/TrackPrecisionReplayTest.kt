package com.motionscout.track

import com.motionscout.bundle.BundleReader
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.double
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * D-055, informational: the tracker before (no "has moved" gate, no appearance hold) and after, on
 *  - Mark's three phone clips (derived boxes, no images: the gate alone) — boxes shown, ids, per frame;
 *  - the four public street clips (images: gate and hold), with a precision proxy: the share of shown, seen
 *    track-frames whose box overlaps a recorded detector box of a moving-object class (person, bicycle, car,
 *    motorcycle, bus, truck) in that frame. A proxy only: the detector also boxes parked cars, and it misses things.
 */
class TrackPrecisionReplayTest {
    private val root = TrackReplay.root
    private val movers = setOf("person", "bicycle", "car", "motorcycle", "bus", "truck")
    private val before = TrackerConfig(verify = false, hold = false)
    private val after = TrackerConfig()

    class Run(val ids: Int, val shownFrames: Int, val boxesPerFrame: Double, val onDetector: Double?, val held: Long, val verified: Long, val heldOn: Double? = null)

    private fun run(results: List<MotionResult>, cfg: TrackerConfig, dets: ((Long) -> List<DoubleArray>?)? = null): Run {
        val stage = TrackingStage(cfg)
        val ids = HashSet<Int>(); var shown = 0; var hit = 0; var judged = 0; var hHit = 0; var hJudged = 0
        for (r in results) {
            val tm = stage.onMotion(r)
            val seen = tm.tracks.shown.filter { it.seen }
            shown += seen.size
            seen.forEach { ids += it.id }
            val d = dets?.invoke(r.timestampNs) ?: continue
            for (t in seen) {
                judged++
                val on = d.any { b -> overlaps(t, b) }
                if (on) hit++
                if (t.held) { hJudged++; if (on) hHit++ }
            }
        }
        val s = stage.summary()
        return Run(ids.size, shown, shown.toDouble() / max(1, results.size), if (judged > 0) hit.toDouble() / judged else null, s.heldFrames, s.verified, if (hJudged > 0) hHit.toDouble() / hJudged else null)
    }

    private fun overlaps(t: TrackOut, b: DoubleArray): Boolean {
        val ix = min(t.x + t.w, b[2]) - max(t.x, b[0]); val iy = min(t.y + t.h, b[3]) - max(t.y, b[1])
        if (ix <= 0 || iy <= 0) return false
        val inter = ix * iy
        val iou = inter / (t.w * t.h + (b[2] - b[0]) * (b[3] - b[1]) - inter)
        return iou >= 0.1 || (t.cx in b[0]..b[2] && t.cy in b[1]..b[3])
    }

    private fun line(name: String, a: Run, b: Run) = String.format(Locale.US,
        "%-26s before: ids %3d, seen track-frames %4d (%.2f/frame)%s | after: ids %3d, track-frames %4d (%.2f/frame)%s, held %d%s, verified %d",
        name, a.ids, a.shownFrames, a.boxesPerFrame, a.onDetector?.let { String.format(Locale.US, ", on a detector box %.0f %%", it * 100) } ?: "",
        b.ids, b.shownFrames, b.boxesPerFrame, b.onDetector?.let { String.format(Locale.US, ", on a detector box %.0f %%", it * 100) } ?: "", b.held, b.heldOn?.let { String.format(Locale.US, " (on a detector box %.0f %%)", it * 100) } ?: "", b.verified)

    @Test fun phoneClips() {
        for (f in TrackReplay.phoneFixtures()) {
            val res = TrackReplay.fixture(f)
            val a = run(res, before); val b = run(res, after)
            println(line(f.nameWithoutExtension.removePrefix("phase4_tracker_input_"), a, b))
            assertTrue(b.shownFrames <= a.shownFrames)
        }
    }

    @Test fun publicClips() {
        TestOpenCv.load()
        for (id in TrackReplay.PUBLIC + TrackReplay.WALKING) {
            val bus = FrameBus(); val frames = ArrayList<Frame>()
            bus.subscribe("collect") { frames += it }
            BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
            val engine = MotionEngine(MotionConfig())
            val results = frames.mapNotNull { engine.process(it) }
            val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
            val scale = 320.0 / rec.getValue("width").jsonPrimitive.double
            val perFrame = rec.getValue("detections").jsonArray.map { fr ->
                fr.jsonArray.mapNotNull { d ->
                    val a = d.jsonArray
                    if (a[1].jsonPrimitive.content !in movers) null
                    else DoubleArray(4) { k -> a[3 + k].jsonPrimitive.double * scale }
                }
            }
            val index = frames.withIndex().associate { (i, f) -> f.timestampNs to i }
            val dets = { ts: Long -> index[ts]?.let { perFrame.getOrNull(it) } }
            val a = run(results, before, dets); val b = run(results, after, dets)
            val g = run(results, TrackerConfig(hold = false), dets)
            println(line(id, a, b) + String.format(Locale.US, " | gate only: track-frames %d, on a detector box %.0f %%", g.shownFrames, (g.onDetector ?: 0.0) * 100))
        }
    }

    /** Local tuning only (MOTIONSCOUT_SWEEP=1): the gate's averaging window, jump restart and distance (D-055 table). */
    @Test fun sweep() {
        org.junit.Assume.assumeTrue(System.getenv("MOTIONSCOUT_SWEEP") == "1")
        TestOpenCv.load()
        val phone = TrackReplay.phoneFixtures().map { TrackReplay.fixture(it) }
        val pub = TrackReplay.PUBLIC.map { id ->
            val bus = FrameBus(); val frames = ArrayList<Frame>()
            bus.subscribe("collect") { frames += it }
            BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
            val engine = MotionEngine(MotionConfig())
            val results = frames.mapNotNull { engine.process(it) }
            val rec = Json.parseToJsonElement(File(root, "testdata/public/detections/$id.json").readText()).jsonObject
            val scale = 320.0 / rec.getValue("width").jsonPrimitive.double
            val perFrame = rec.getValue("detections").jsonArray.map { fr -> fr.jsonArray.mapNotNull { d -> val a = d.jsonArray
                if (a[1].jsonPrimitive.content !in movers) null else DoubleArray(4) { k -> a[3 + k].jsonPrimitive.double * scale } } }
            val index = frames.withIndex().associate { (i, f) -> f.timestampNs to i }
            results to { ts: Long -> index[ts]?.let { perFrame.getOrNull(it) } }
        }
        for (win in 1..2) for (j in listOf(1.0, 1e9)) for (ms in listOf(0.3, 0.5)) {
            val cfg = TrackerConfig(verifyWindow = win, verifyJumpSizes = j, moveSizes = ms)
            val ph = phone.map { run(it, cfg) }
            val pu = pub.map { (r, d) -> run(r, cfg, d) }
            println(String.format(Locale.US, "window %d jump %.0e moveSizes %.1f | phone ids %s frames %s | public ids %s frames %s on-detector %s",
                win, j, ms, ph.map { it.ids }, ph.map { it.shownFrames }, pu.map { it.ids }, pu.map { it.shownFrames },
                pu.map { String.format(Locale.US, "%.0f", (it.onDetector ?: 0.0) * 100) }))
        }
    }

    /** Local look only (MOTIONSCOUT_DUMP=dir): the public clips' frames with shown boxes (held: dashed). Never committed. */
    @Test fun dump() {
        val dir = System.getenv("MOTIONSCOUT_DUMP")
        org.junit.Assume.assumeTrue(dir != null)
        TestOpenCv.load()
        for (id in TrackReplay.PUBLIC + TrackReplay.WALKING) {
            val bus = FrameBus(); val frames = ArrayList<Frame>()
            bus.subscribe("collect") { frames += it }
            BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
            val engine = MotionEngine(MotionConfig())
            val stage = TrackingStage(after)
            var n = 0
            val csv = StringBuilder("frame,id,x,y,w,h,held\n")
            for (f in frames) {
                val r = engine.process(f) ?: continue
                val img = r.work!!.copyOf()
                val tm = stage.onMotion(r)
                for (t in tm.tracks.shown.filter { it.seen }) {
                    csv.append(String.format(Locale.US, "%d,%d,%.1f,%.1f,%.1f,%.1f,%d\n", n, t.id, t.x, t.y, t.w, t.h, if (t.held) 1 else 0))
                    val v: Byte = if (t.held) 0 else -1
                    val x0 = t.x.toInt().coerceIn(0, 319); val x1 = (t.x + t.w).toInt().coerceIn(0, 319)
                    val y0 = t.y.toInt().coerceIn(0, 239); val y1 = (t.y + t.h).toInt().coerceIn(0, 239)
                    for (x in x0..x1) if (!t.held || x % 4 < 2) { img[y0 * 320 + x] = v; img[y1 * 320 + x] = v }
                    for (y in y0..y1) if (!t.held || y % 4 < 2) { img[y * 320 + x0] = v; img[y * 320 + x1] = v }
                }
                File(dir, String.format(Locale.US, "%s_%03d.pgm", id, n++)).writeBytes("P5 320 240 255\n".toByteArray() + img)
            }
            File(dir, "${id}_tracks.csv").writeText(csv.toString())
        }
    }
}
