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
            "aft" -> f = f.copy(aliveFlowTravelPx = d); "wtf" -> f = f.copy(wayTravel = d); "rgs" -> f = f.copy(regionShare = d); "rqh" -> f = f.copy(tracker = f.tracker.copy(reacquireHeight = d)); "rfh" -> f = f.copy(tracker = f.tracker.copy(refindWhole = d > 0)); "lks" -> f = f.copy(tracker = f.tracker.copy(lostKeepsSize = d > 0))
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
        return Clip(id, frames, frames.mapNotNull { engine.process(it) }, Json.parseToJsonElement(detections.readText()).jsonObject)
    }

    /**
     * D-061: the app's own order with two detectors, [full]: what the full-size one found. A full-size pass keeps the
     * detection thread busy for [fullFrames] frames, any other for [smallFrames]; its answer comes one frame after that.
     */
    class Mix(val full: JsonObject, val fullFrames: Int, val smallFrames: Int = 1, val sched: SchedulerConfig = SchedulerConfig())

    /** One full pass every [every] frames at most, its answer reaching the tracker [late] frames after the frame it looked at. */
    fun run(c: Clip, cfg: TrackerConfig, every: Int, late: Int, follow: FollowConfig = FollowConfig(), unknown: UnknownConfig = UnknownConfig(), looks: StringBuilder? = null, mix: Mix? = null, onFrame: (Int, TrackedMotion, DetectionPipeline) -> Unit): TrackSummary {
        val index = c.frames.withIndex().associate { it.value.timestampNs to it.index }
        // with two detectors each job waits here until the phone would have finished it, and the next one is only taken then
        var job: Runnable? = null; var free = 0; var n = 0
        val runner = RecordedModelRunner(c.rec, index, modelNames, full = mix?.full)
        val pipeline = if (mix == null) DetectionPipeline(runner, modelNames, SchedulerConfig(everyFrames = every))
            else DetectionPipeline(runner, modelNames, mix.sched.copy(everyFrames = 1, fullRes = true, fullResAnyShape = true), executor = { job = it })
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
            if (mix != null && n >= free) job?.let { free = n + if (pipeline.lastJobFullSize) mix.fullFrames else mix.smallFrames }
            onFrame(index.getValue(r.timestampNs), tm, pipeline)
        }
        looks?.let { out -> for ((i, w) in stage.follower.why) out.append("#$i,$w\n") }
        return stage.summary()
    }
}

class FollowReplayTest {
    /** tools/bench/objects.py's "follow" score of one clip: counts, added over the clips. */
    private class Score {
        var frames = 0; var cover = 0; var coverOf = 0; var follow = 0; var followOf = 0; var changes = 0; var right = 0; var background = 0; var piece = 0; var parked = 0; var iou = 0.0; var good = 0
        fun line() = String.format(Locale.US, "movers covered %3.0f %%, keeps its number %3.0f %%, changes %2d, box IoU %.2f | per frame: right %.2f, on background %.2f, piece %.2f, parked or the rider's own %.2f",
            100.0 * cover / maxOf(1, coverOf), 100.0 * follow / maxOf(1, followOf), changes, iou / maxOf(1, good), right.toDouble() / frames, background.toDouble() / frames, piece.toDouble() / frames, parked.toDouble() / frames)
        fun add(o: Score) { frames += o.frames; cover += o.cover; coverOf += o.coverOf; follow += o.follow; followOf += o.followOf; changes += o.changes; right += o.right; background += o.background; piece += o.piece; parked += o.parked; iou += o.iou; good += o.good }
    }

    private fun iou(a: DoubleArray, b: DoubleArray): Double {
        val x = minOf(a[2], b[2]) - maxOf(a[0], b[0]); val y = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        return if (x <= 0 || y <= 0) 0.0 else x * y / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - x * y)
    }

    /**
     * D-059: the six public clips against reference objects from a far larger detector than the app's
     * (testdata/public/reference), a pass every frame whose answer comes 2 frames later. The bounds are a little below what
     * the version of D-059 reaches (movers covered 78 %, number kept 89 %, 0.09 boxes on background per frame; before it:
     * 25 %, 50 %, 0.41).
     */
    @Test fun publicClipsAgainstTheReference() {
        val pub = File(TrackReplay.root, "testdata/public"); val all = Score()
        for (id in TrackReplay.selected(TrackReplay.PUBLIC + TrackReplay.WALKING)) {
            val ref = Json.parseToJsonElement(File(pub, "reference/$id.json").readText()).jsonObject
            fun box(e: kotlinx.serialization.json.JsonElement, from: Int = 0) = (e as kotlinx.serialization.json.JsonArray).let { a -> DoubleArray(4) { (a[from + it] as kotlinx.serialization.json.JsonPrimitive).content.toDouble() } }
            class Obj(val moves: Boolean, val hidden: Boolean, val rig: Boolean, val boxes: Map<Int, DoubleArray>)
            val objs = (ref.getValue("objects") as kotlinx.serialization.json.JsonArray).map { o ->
                val j = o.jsonObject; val state = (j.getValue("state") as kotlinx.serialization.json.JsonPrimitive).content; val person = (j.getValue("kind") as kotlinx.serialization.json.JsonPrimitive).content == "person"
                Obj(state == "moves", state == "camera_rig" || (state == "still" && !person), state == "camera_rig", j.getValue("boxes").jsonObject.map { (f, b) -> f.toInt() to box(b) }.toMap())
            }
            val weak = ref.getValue("weak").jsonObject.map { (f, l) -> f.toInt() to (l as kotlinx.serialization.json.JsonArray).map { box(it, 2) } }.toMap()
            val had = objs.map { java.util.TreeMap<Int, Int>() }
            val s = Score()
            val clip = FollowReplay.load(id, File(pub, "$id.zip"), File(pub, "detections/$id.json"))
            FollowReplay.run(clip, TrackerConfig(), every = 1, late = 2) { f, tm, _ ->
                val shown = tm.tracks.shown.filter { it.seen }.map { it.id to doubleArrayOf(it.x, it.y, it.x + it.w, it.y + it.h) }
                val here = objs.indices.filter { f in objs[it].boxes }
                val of = HashMap<Int, Int>()
                shown.indices.flatMap { k -> here.map { i -> Triple(iou(shown[k].second, objs[i].boxes.getValue(f)), k, i) } }.filter { it.first >= 0.4 }.sortedByDescending { it.first }.forEach { (v, k, i) ->
                    if (k !in of && i !in of.values) { of[k] = i; had[i][f] = shown[k].first; s.iou += v; s.good++ }
                }
                for ((k, t) in shown.withIndex()) {
                    val b = t.second; val x = (b[0] + b[2]) / 2; val y = (b[1] + b[3]) / 2
                    fun holds(q: DoubleArray) = x in q[0]..q[2] && y in q[1]..q[3]
                    when {
                        k in of -> if (objs[of.getValue(k)].hidden) s.parked++ else s.right++
                        here.any { holds(objs[it].boxes.getValue(f)) } -> s.piece++
                        weak[f - f % 2].orEmpty().any { holds(it) || iou(it, b) > 0.3 } -> Unit
                        else -> s.background++
                    }
                }
            }
            s.frames = clip.frames.size
            for ((i, o) in objs.withIndex()) if (!o.rig) {
                val fs = o.boxes.filterValues { minOf(it[2] - it[0], it[3] - it[1]) >= 6 }.keys.sorted()
                if (o.moves) { s.coverOf += maxOf(0, fs.size - 10); s.cover += fs.drop(10).count { it in had[i] } }
                val first = had[i].firstEntry()?.key ?: continue
                val rest = fs.filter { it >= first }; val seq = rest.mapNotNull { had[i][it] }
                if (rest.size >= 10) { s.follow += seq.groupingBy { it }.eachCount().values.maxOrNull() ?: 0; s.followOf += rest.size }
                s.changes += seq.zipWithNext().count { (a, b) -> a != b }
            }
            println(String.format(Locale.US, "%-22s %s", id, s.line()))
            all.add(s)
        }
        println("all                    ${all.line()}")
        if (System.getenv("MOTIONSCOUT_CLIPS").isNullOrBlank()) {
            org.junit.Assert.assertTrue("moving objects covered: ${all.line()}", all.cover >= 0.70 * all.coverOf)
            org.junit.Assert.assertTrue("an object keeps its number: ${all.line()}", all.follow >= 0.80 * all.followOf)
            org.junit.Assert.assertTrue("boxes on background: ${all.line()}", all.background <= 0.15 * all.frames)
            org.junit.Assert.assertTrue("boxes on parked things: ${all.line()}", all.parked <= 0.25 * all.frames)
        }
    }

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
                val base = clips.getOrPut(pole) { FollowReplay.load(id, zip, det, pole) }
                val c = FollowReplay.Clip(id, base.frames, base.results, Json.parseToJsonElement(det.readText()).jsonObject)
                val csv = StringBuilder("frame,id,x,y,w,h,state,seen,held,cls,whole,hits,travel\n")
                val looks = StringBuilder("frame,id,kind,x,y,w,h,travelling,dx,dy,rx,ry,travel,e0,e1,e2\n")
                val s = FollowReplay.run(c, tc, every.toInt(), late.toInt(), fc, uc, looks, mix) { i, tm, p ->
                    // also the whole objects it holds but does not show (state T: not proven to move)
                    for (t in tm.tracks.tracks) if (t.state != TrackState.TENTATIVE || t.whole) csv.append(String.format(Locale.US, "%d,%d,%.1f,%.1f,%.1f,%.1f,%s,%d,%d,%s,%d,%d,%.1f\n", i, t.id, t.x, t.y, t.w, t.h, t.state.name.take(1),
                        if (t.seen) 1 else 0, if (t.held) 1 else 0, p.labels[t.id]?.cls?.name ?: "", if (t.whole) 1 else 0, t.hits, t.travelPx))
                }
                File(dir, "$name@$id.csv").writeText(csv.toString()); File(dir, "$name@$id.looks").writeText(looks.toString())
                println("$name $id ${s.trackerMs}")
            }
        }
    }
}
