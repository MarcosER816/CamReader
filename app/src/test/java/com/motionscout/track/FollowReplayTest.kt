package com.motionscout.track

import com.motionscout.bundle.BundleReader
import com.motionscout.detect.DetectModel
import com.motionscout.detect.DetectionPipeline
import com.motionscout.detect.RecordedModelRunner
import com.motionscout.detect.SchedulerConfig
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
import kotlinx.serialization.json.jsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** Local tuning: "name=value,…" over the defaults. */
internal fun tuned(set: String): Triple<TrackerConfig, FollowConfig, UnknownConfig> {
    var t = TrackerConfig(); var f = FollowConfig(); var u = UnknownConfig()
    for (kv in set.split(',').filter { it.isNotBlank() }) {
        val (k, v) = kv.split('='); val d = v.toDoubleOrNull() ?: 0.0
        when (k) {
            "rfk" -> f = f.copy(tracker = f.tracker.copy(refindLook = d))
            "lk" -> f = f.copy(tracker = f.tracker.copy(lostLook = d))
            "start" -> f = f.copy(startScore = d); "match" -> f = f.copy(matchScore = d); "same" -> f = f.copy(sameIou = d); "side" -> f = f.copy(minSidePx = d)
            "alive" -> f = f.copy(aliveFlowPx = d); "thing" -> f = f.copy(thingFlowPx = d); "looks" -> f = f.copy(proofLooks = d.toInt())
            "travel" -> f = f.copy(travelPx = d); "travelSizes" -> f = f.copy(travelSizes = d); "blink" -> f = f.copy(blinkS = d)
            "hits" -> f = f.copy(tracker = f.tracker.copy(minHits = d.toInt())); "iou" -> f = f.copy(tracker = f.tracker.copy(iouThreshold = d)); "lostS" -> f = f.copy(tracker = f.tracker.copy(maxLostS = d))
            "gate" -> f = f.copy(tracker = f.tracker.copy(gateChi2 = d)); "weak" -> f = f.copy(tracker = f.tracker.copy(reacquireMinIou = d)); "scale" -> f = f.copy(tracker = f.tracker.copy(maxScaleRatio = d))
            "sn" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(sizeNoise = d))); "sa" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(sizeAccel = d)))
            "an" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(aspectNoise = d))); "aw" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(aspectWalk = d)))
            "pn" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(posNoise = d))); "cv" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(cvAccel = d))); "ct" -> f = f.copy(tracker = f.tracker.copy(filter = f.tracker.filter.copy(ctAccel = d)))
            "al" -> f = f.copy(aloneShare = d); "sw" -> f = f.copy(tracker = f.tracker.copy(swapLooks = d.toInt())); "swm" -> f = f.copy(tracker = f.tracker.copy(swapMargin = d))
            "inertia" -> f = f.copy(tracker = f.tracker.copy(inertia = d)); "imm" -> f = f.copy(tracker = f.tracker.copy(imm = d > 0))
            "uhits" -> u = u.copy(minHits = d.toInt()); "utravel" -> u = u.copy(travelPx = d); "usizes" -> u = u.copy(travelSizes = d); "attached" -> u = u.copy(attachedShare = d); "utrav" -> u = u.copy(travellingFactor = d); "proofS" -> f = f.copy(proofS = d); "uown" -> u = u.copy(ownFlowPx = d); "uwin" -> u = u.copy(window = d.toInt()); "outw" -> f = f.copy(outwardFreePx = d); "gapS" -> f = f.copy(thingGapS = d); "vis" -> f = f.copy(minVisible = d); "uarea" -> u = u.copy(proofMinArea = d)
            "hold" -> f = f.copy(tracker = f.tracker.copy(hold = d > 0)); "holdNcc" -> f = f.copy(tracker = f.tracker.copy(holdMinNcc = d)); "holdS" -> f = f.copy(tracker = f.tracker.copy(holdMaxS = d)); "holdN" -> f = f.copy(tracker = f.tracker.copy(holdMaxMovingFrames = d.toInt())); "holdR" -> f = f.copy(tracker = f.tracker.copy(holdRadiusSizes = d))
            "hideC" -> f = f.copy(hideCover = d); "hideN" -> f = f.copy(hideNcc = d); "wayS" -> f = f.copy(wayS = d); "rf" -> f = f.copy(tracker = f.tracker.copy(refindS = d)); "rfa" -> f = f.copy(tracker = f.tracker.copy(refindAlong = d)); "rfw" -> f = f.copy(tracker = f.tracker.copy(refindWay = d)); "rfc" -> f = f.copy(tracker = f.tracker.copy(refindAcross = d)); "tch" -> f = f.copy(touched = d); "agr" -> f = f.copy(agree = d); "ride" -> f = f.copy(ridePasses = d.toInt()); "rdr" -> f = f.copy(rideDrift = d); "st" -> f = f.copy(startScore = d); "agrr" -> f = f.copy(agreeRegion = d > 0); "fc" -> f = f.copy(flowCarry = d); "fcm" -> f = f.copy(flowMinSide = d); "back" -> f = f.copy(lookBack = d.toInt()); "apx" -> f = f.copy(aliveMovePx = d); "asz" -> f = f.copy(aliveMoveSizes = d); "tpx" -> f = f.copy(thingMovePx = d); "tsz" -> f = f.copy(thingMoveSizes = d); "wpx" -> f = f.copy(wayPx = d); "wsz" -> f = f.copy(waySizes = d); "bgr" -> f = f.copy(boxGrow = d); "bm" -> f = f.copy(boxMean = d.toInt())
            "spx" -> f = f.copy(stillMovePx = d); "ssz" -> f = f.copy(stillMoveSizes = d); "cerr" -> f = f.copy(cameraError = d)
            "tgr" -> f = f.copy(touchedGrow = d); "stay" -> f = f.copy(stayS = d); "sncc" -> f = f.copy(stayNcc = d); "lam" -> f = f.copy(tracker = f.tracker.copy(lookAtMiss = d > 0)); "trs" -> f = f.copy(travelShare = d)
            "aft" -> f = f.copy(aliveFlowTravelPx = d); "abs" -> f = f.copy(aliveBoxS = d); "tbs" -> f = f.copy(thingBoxS = d); "wtf" -> f = f.copy(wayTravel = d); "rqh" -> f = f.copy(tracker = f.tracker.copy(reacquireHeight = d)); "rfh" -> f = f.copy(tracker = f.tracker.copy(refindWhole = d > 0)); "lks" -> f = f.copy(tracker = f.tracker.copy(lostKeepsSize = d > 0))
            "ufix" -> u = u.copy(fixedShare = d); "fx" -> { f = f.copy(fixedAware = d > 0); u = u.copy(fixedBeside = d > 0) }; "urat" -> u = u.copy(fixedRatio = d); "tpa" -> u = u.copy(thingProofMinArea = d); "uexp" -> u = u.copy(explained = d); "ustop" -> u = u.copy(stoppedFrames = d.toInt()); "uslow" -> u = u.copy(slowHits = d.toInt())
            else -> error("unknown setting $k")
        }
    }
    return Triple(t, f, u)
}

/** D-059: what the app shows on a clip, frame by frame, for the scorers (tools/bench/follow.py): the app's own path with recorded detections. */
object FollowReplay {
    private val names = com.motionscout.TestJson
        .decodeFromString(ModelLabels.serializer(), File(TrackReplay.root, "app/src/main/assets/models/labels.json").readText()).models
    val modelNames = mapOf(DetectModel.COCO to names.getValue(DetectModel.COCO.asset), DetectModel.OPEN_VOCAB to names.getValue(DetectModel.OPEN_VOCAB.asset))

    class Clip(val id: String, val frames: List<Frame>, val results: List<MotionResult>, val rec: JsonObject)

    /** [pole]: an artificial pole of this share (%) of the picture's width is painted over the middle of every frame ([Pole]); the detections must be of the same pictures. */
    fun load(id: String, zip: File, detections: File, pole: Double = 0.0): Clip {
        TestOpenCv.load()
        val bus = FrameBus(); val frames = ArrayList<Frame>()
        bus.subscribe("collect") { frames += if (pole > 0) Pole.paint(it, pole) else it }
        BundleReader(zip).use { ReplaySource(it, bus).run() }
        val engine = MotionEngine(MotionConfig())
        val results = frames.mapNotNull { engine.process(it) }
        System.getenv("MOTIONSCOUT_CHROMA")?.let { File(it, "$id.uv") }?.takeIf { it.exists() }?.let { colour(it, frames, results, pole) }
        return Clip(id, frames, results, Json.parseToJsonElement(detections.readText()).jsonObject)
    }

    /** D-063, local: the colour of a clip whose bundle is grey ([MotionResult.chroma] of every frame in a row; tools/bench/chroma.py); on the [pole] none. */
    private fun colour(f: File, frames: List<Frame>, results: List<MotionResult>, pole: Double) {
        val index = frames.withIndex().associate { it.value.timestampNs to it.index }; val n = results[0].width * results[0].height
        java.io.RandomAccessFile(f, "r").use { r ->
            check(r.length() == 2L * n * frames.size) { "${f.name}: ${r.length()} bytes for ${frames.size} frames" }
            for (m in results) {
                val b = ByteArray(2 * n); r.seek(2L * n * index.getValue(m.timestampNs)); r.readFully(b)
                if (pole > 0) for (p in 0..1) for (y in 0 until m.height) for (x in Pole.span(m.width, pole)) b[p * n + y * m.width + x] = 128.toByte()
                m.chroma = b
            }
        }
    }

    /**
     * D-061: the app's own order with two detectors, [full]: what the full-size one found. A full-size pass keeps the
     * detection thread busy for [fullFrames] frames, any other for [smallFrames]; its answer comes one frame after that.
     */
    class Mix(val full: JsonObject, val fullFrames: Int, val smallFrames: Int = 1, val sched: SchedulerConfig = SchedulerConfig())

    /** The sizes in camera px for a replay's smaller pictures (the phone's are 1280 px wide). Until D-062 a replay's "crop" was the whole picture. */
    private fun SchedulerConfig.forWidth(w: Int): SchedulerConfig { val k = 1280 / w; return copy(smallSidePx = smallSidePx / k, cropSide = cropSide / k) }

    /** One full pass every [every] frames at most, its answer reaching the tracker [late] frames after the frame it looked at. */
    fun run(c: Clip, cfg: TrackerConfig, every: Int, late: Int, follow: FollowConfig = FollowConfig(), unknown: UnknownConfig = UnknownConfig(), looks: StringBuilder? = null, mix: Mix? = null, onFrame: (Int, TrackedMotion, DetectionPipeline) -> Unit): TrackSummary {
        val index = c.frames.withIndex().associate { it.value.timestampNs to it.index }
        // with two detectors each job waits here until the phone would have finished it, and the next one is only taken then
        var job: Runnable? = null; var free = 0; var n = 0
        val runner = RecordedModelRunner(c.rec, index, modelNames, full = mix?.full)
        val pipeline = if (mix == null) DetectionPipeline(runner, modelNames, SchedulerConfig(everyFrames = every))
            else DetectionPipeline(runner, modelNames, mix.sched.copy(everyFrames = 1, fullRes = true, fullResAnyShape = true).forWidth(c.frames[0].width), executor = { job = it })
        val stage = TrackingStage(cfg, follow, unknown)
        val byTs = c.frames.associateBy { it.timestampNs }
        val queue = ArrayDeque<List<DetectorPass>>()
        looks?.let { out -> stage.follower.onLook = { t, k, ts, tr, d, e -> out.append(String.format(Locale.US, "%d,%d,%s,%.2f,%.2f,%.2f,%.2f,%d,%.3f,%.3f,%.3f,%.3f,%.2f,%s\n", index[ts], t.id, k, t.x, t.y, t.w, t.h, if (tr) 1 else 0, d?.get(0) ?: Double.NaN, d?.get(1) ?: Double.NaN, d?.get(2) ?: Double.NaN, d?.get(3) ?: Double.NaN, t.travelPx, e?.joinToString(",") { "%.5f".format(Locale.US, it) } ?: ",,")) } }
        for (r in c.results) {
            byTs[r.timestampNs]?.let { pipeline.onFrame(it) }
            // the pass on frame f is taken here before frame f + 1: late = 1 hands it over then, late = n n − 1 frames later
            if (mix != null) { n++; stage.onDetector(pipeline.takePasses()) }
            else { queue.addLast(pipeline.takePasses()); if (queue.size >= late) stage.onDetector(queue.removeFirst()) }
            val tm = stage.onMotion(r)
            // a job taken after frame n's motion ends before the motion of frame n + its length: its answer is used one frame later
            if (mix != null && n >= free) { job?.run(); job = null }
            pipeline.onMotion(r, tm.blobs)
            // each further model of the job (the open-vocabulary one) takes a frame too
            if (mix != null && n >= free) job?.let { val m = pipeline.lastJobModels; free = n + (if (DetectModel.COCO_FULL in m) mix.fullFrames else mix.smallFrames) + maxOf(0, m.size - 1) }
            onFrame(index.getValue(r.timestampNs), tm, pipeline)
        }
        looks?.let { out -> for ((i, w) in stage.follower.why) out.append("#$i,$w\n") }
        return stage.summary()
    }
}

/** Local tools (tools/bench); the checks are in [FollowReferenceTest]. */
class FollowReplayTest {
    private fun passes(p: DetectionPipeline?) = p?.summary()?.passes

    /** Local analysis only (MOTIONSCOUT_FLOW=dir): per result: frame index, camera homography, epipole, residual flow grid (little endian). */
    @Test fun dumpFlow() {
        val dir = System.getenv("MOTIONSCOUT_FLOW")
        assumeTrue(dir != null)
        val pub = File(TrackReplay.root, "testdata/public"); val more = System.getenv("MOTIONSCOUT_CLIP_DIR")?.let(::File)
        for (id in System.getenv("MOTIONSCOUT_CLIPS")!!.split(',')) {
            val c = FollowReplay.load(id, File(pub, "$id.zip").takeIf { it.exists() } ?: File(more, "$id.zip"), File(pub, "detections/$id.json").takeIf { it.exists() } ?: File(more, "detections/$id.json"))
            val index = c.frames.withIndex().associate { it.value.timestampNs to it.index }
            java.io.BufferedOutputStream(File(dir, "$id.flow").outputStream()).use { o ->
                for (r in c.results) {
                    val fl = r.flow!!
                    val b = java.nio.ByteBuffer.allocate(4 * (13 + fl.size)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    b.putFloat(index.getValue(r.timestampNs).toFloat())
                    val h = r.ego.h.takeIf { it.size == 9 } ?: List(9) { Double.NaN }
                    h.forEach { b.putFloat(it.toFloat()) }
                    (r.epipole ?: DoubleArray(3) { Double.NaN }).forEach { b.putFloat(it.toFloat()) }
                    fl.forEach { b.putFloat(it) }
                    o.write(b.array())
                }
            }
        }
    }

    /** Local only (MOTIONSCOUT_FOLLOW=dir): CSVs of the shown boxes, for each "name:every:late:detection-file-suffix[:settings[:pole %]]" in MOTIONSCOUT_RUNS. */
    @Test fun dump() {
        val dir = System.getenv("MOTIONSCOUT_FOLLOW")
        assumeTrue(dir != null)
        val pub = File(TrackReplay.root, "testdata/public")
        val more = System.getenv("MOTIONSCOUT_CLIP_DIR")?.let(::File)
        val ids = System.getenv("MOTIONSCOUT_CLIPS")!!.split(',')
        for (id in ids) {
            val zip = File(pub, "$id.zip").takeIf { it.exists() } ?: File(more, "$id.zip")
            val runs = System.getenv("MOTIONSCOUT_RUNS")!!.split(' ').map { it.split(':') }
            val clips = HashMap<Double, FollowReplay.Clip>()
            for (run in runs) {
                val (name, every, late, suffix) = run
                // "mix=<full-size passes' frames>/<every n-th is a small one>/<largest share>/<smallest share>[/<every n-th with nothing big>]" and the full-size detections' folder after "&"
                val opts = (run.getOrNull(4) ?: "").split(',').groupBy { it.startsWith("mix=") }
                val (tc, fc, uc) = tuned(opts[false].orEmpty().joinToString(","))
                val mixOf = opts[true]?.single()?.substringAfter('=')?.split('/')
                val det = if (suffix.isEmpty()) File(pub, "detections/$id.json").takeIf { it.exists() } ?: File(more, "detections/$id.json") else suffix.split("%").let { File(System.getenv("MOTIONSCOUT_DET_DIR"), "${it[0].substringBefore('&')}/$id${it.getOrElse(1) { "" }}.json") }
                val mix = mixOf?.let { m -> suffix.split("%").let { File(System.getenv("MOTIONSCOUT_DET_DIR"), "${it[0].substringAfter('&')}/$id${it.getOrElse(1) { "" }}.json") }.let { f ->
                    FollowReplay.Mix(Json.parseToJsonElement(f.readText()).jsonObject, m[0].toInt(), sched = SchedulerConfig(smallInputEvery = m[1].toInt(), smallInputProbe = m.getOrNull(4)?.toInt() ?: m[1].toInt(), fullResMaxSide = m[2].toDouble(), smallInputMinSide = m[3].toDouble())) } }
                val pole = run.getOrNull(5)?.toDoubleOrNull() ?: 0.0
                val t0 = System.nanoTime()
                val base = clips.getOrPut(pole) { FollowReplay.load(id, zip, det, pole) }
                val t1 = System.nanoTime()
                val c = FollowReplay.Clip(id, base.frames, base.results, Json.parseToJsonElement(det.readText()).jsonObject)
                val csv = StringBuilder("frame,id,x,y,w,h,state,seen,held,cls,whole,hits,travel\n")
                val looks = StringBuilder("frame,id,kind,x,y,w,h,travelling,dx,dy,rx,ry,travel,e0,e1,e2\n")
                var p0: DetectionPipeline? = null
                val s = FollowReplay.run(c, tc, every.toInt(), late.toInt(), fc, uc, looks, mix) { i, tm, p ->
                    p0 = p
                    // also the whole objects it holds but does not show (state T: not proven to move)
                    for (t in tm.tracks.tracks) if (t.state != TrackState.TENTATIVE || t.whole) csv.append(String.format(Locale.US, "%d,%d,%.1f,%.1f,%.1f,%.1f,%s,%d,%d,%s,%d,%d,%.1f\n", i, t.id, t.x, t.y, t.w, t.h, t.state.name.take(1),
                        if (t.seen) 1 else 0, if (t.held) 1 else 0, p.labels[t.id]?.cls?.name ?: "", if (t.whole) 1 else 0, t.hits, t.travelPx))
                }
                File(dir, "$name@$id.csv").writeText(csv.toString()); File(dir, "$name@$id.looks").writeText(looks.toString())
                println("$name $id passes ${passes(p0)} load ${(t1 - t0) / 1000000} ms, run ${(System.nanoTime() - t1) / 1000000} ms")
            }
        }
    }
}
