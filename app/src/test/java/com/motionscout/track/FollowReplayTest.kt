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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
            "sc" -> f = f.copy(still = f.still.copy(enabled = d > 0)); "scA" -> f = f.copy(still = f.still.copy(minAge = d.toInt())); "scD" -> f = f.copy(still = f.still.copy(minDiff = d)); "scN" -> f = f.copy(still = f.still.copy(noiseGain = d))
            "scE" -> f = f.copy(still = f.still.copy(edgePx = d)); "scC" -> f = f.copy(still = f.still.copy(chroma = d)); "scB" -> f = f.copy(still = f.still.copy(absorbFrames = d.toInt()))
            "thS" -> f = f.copy(thereShare = d); "thL" -> f = f.copy(thereLeast = d); "thT" -> f = f.copy(thereS = d)
            "thM" -> f = f.copy(thereStep = d); "cvS" -> f = f.copy(coverS = d); "cvA" -> f = f.copy(coverAlive = d > 0); "thR" -> f = f.copy(thereLeft = d); "th1" -> f = f.copy(thereOnce = d > 0)
            "who" -> f = f.copy(tracker = f.tracker.copy(whoCost = d)); "whB" -> f = f.copy(tracker = f.tracker.copy(whoBack = d)); "whK" -> f = f.copy(tracker = f.tracker.copy(whoKeep = d)); "kph" -> f = f.copy(tracker = f.tracker.copy(keepPerHit = d)); "set" -> f = f.copy(settledShare = d); "rfy" -> f = f.copy(tracker = f.tracker.copy(refindYoungS = d)); "hom" -> f = f.copy(homes = d > 0); "scF" -> f = f.copy(sceneFixed = d); "thW" -> f = f.copy(thereSameWay = d); "thE" -> f = f.copy(thereSame = d); "frm" -> f = f.copy(still = f.still.copy(firmPx = d)); "seT" -> f = f.copy(settledThing = d); "whM" -> f = f.copy(tracker = f.tracker.copy(whoKeepMet = d)); "whS" -> f = f.copy(tracker = f.tracker.copy(whoSwap = d)); "whN" -> f = f.copy(tracker = f.tracker.copy(whoLooks = d.toInt()))
            "nws" -> f = f.copy(newScore = d)
            "nw" -> f = f.copy(newShare = d); "nwt" -> f = f.copy(newThingShare = d); "nwl" -> f = f.copy(newLooks = d.toInt())
            "ovs" -> f = f.copy(tracker = f.tracker.copy(offViewShare = d)); "cut" -> f = f.copy(tracker = f.tracker.copy(cutMinIou = d))
            "bkn" -> f = f.copy(backNcc = d); "bks" -> f = f.copy(backSizes = d)
            "cms" -> f = f.copy(tracker = f.tracker.copy(cutMinShare = d))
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

    class Clip(val id: String, val frames: List<Frame>, val results: List<MotionResult>, val rec: JsonObject,
               /** D-066: the clip's own frame number by time, when some were left out, and how far each frame is zoomed in (about its middle). */
               val numbers: Map<Long, Int>? = null, val zoom: (Long) -> Double = { 1.0 })

    /** [pole]: an artificial pole of this share (%) of the picture's width is painted over the middle of every frame ([Pole]); the detections must be of the same pictures. */
    fun load(id: String, zip: File, detections: File, pole: Double = 0.0, turn: Boolean = false): Clip {
        TestOpenCv.load()
        val bus = FrameBus(); val frames = ArrayList<Frame>()
        bus.subscribe("collect") { frames += (if (pole > 0) Pole.paint(it, pole) else it).let { f -> if (turn) onItsSide(f) else f } }
        BundleReader(zip).use { ReplaySource(it, bus).run() }
        val engine = MotionEngine(MotionConfig())
        val results = frames.mapNotNull { engine.process(it) }
        System.getenv("MOTIONSCOUT_CHROMA")?.let { File(it, "$id.uv") }?.takeIf { it.exists() }?.let { colour(it, frames, results, pole, turn) }
        return Clip(id, frames, results, Json.parseToJsonElement(detections.readText()).jsonObject)
    }

    /** D-064: the picture as the phone's sensor gives it when the phone is held upright: turned a quarter against the clock ([Frame.rotationDegrees] 90 turns it back). */
    private fun onItsSide(f: Frame): Frame {
        val luma = f.luma()
        return Frame(f.timestampNs, f.height, f.width, com.motionscout.pipeline.PixelFormat.GRAY8, onItsSide(luma, f.width, f.height), 90, f.meta, f.arrivalNs)
    }

    /** [w] × [h] → [h] × [w]: what was at (x, y) goes to (y, w − 1 − x). */
    fun onItsSide(p: ByteArray, w: Int, h: Int): ByteArray { val o = ByteArray(w * h); for (y in 0 until h) for (x in 0 until w) o[(w - 1 - x) * h + y] = p[y * w + x]; return o }

    /** D-063, local: the colour of a clip whose bundle is grey ([MotionResult.chroma] of every frame in a row; tools/bench/chroma.py); on the [pole] none. */
    private fun colour(f: File, frames: List<Frame>, results: List<MotionResult>, pole: Double, turn: Boolean = false) {
        val index = frames.withIndex().associate { it.value.timestampNs to it.index }; val n = results[0].width * results[0].height
        java.io.RandomAccessFile(f, "r").use { r ->
            check(r.length() == 2L * n * frames.size) { "${f.name}: ${r.length()} bytes for ${frames.size} frames" }
            for (m in results) {
                val b = ByteArray(2 * n); r.seek(2L * n * index.getValue(m.timestampNs)); r.readFully(b)
                if (pole > 0) for (p in 0..1) for (y in 0 until minOf(m.width, m.height)) for (x in Pole.span(maxOf(m.width, m.height), pole)) b[p * n + y * maxOf(m.width, m.height) + x] = 128.toByte()
                m.chroma = if (!turn) b else onItsSide(b.copyOfRange(0, n), m.height, m.width) + onItsSide(b.copyOfRange(n, 2 * n), m.height, m.width)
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

    /** D-064: the network's looks of the recorded detections (models/who_looks.py), by frame: boxes in work px (edges) and the look. */
    class Who(val of: List<List<Pair<DoubleArray, FloatArray>>>, private val most: Int = 99) {
        private var turn = 0
        fun atMost(n: Int) = Who(of, n)
        /** [turned]: the boxes are of the picture on its side; the width of the upright one. */
        fun into(p: DetectorPass, frame: Int, turned: Double? = null): DetectorPass { val people = p.boxes.filter { it.kind == ObjectKind.PERSON }; val asked = WhoLook.pick(people.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) }, most, turn++).mapTo(HashSet()) { people[it] }; return DetectorPass(p.atNs, p.boxes.map { b ->
            fun iou(u: DoubleArray): Double { val q = if (turned == null) u else doubleArrayOf(u[1], turned - u[2], u[3], turned - u[0]); val ix = minOf(b.x1, q[2]) - maxOf(b.x0, q[0]); val iy = minOf(b.y1, q[3]) - maxOf(b.y0, q[1]); return if (ix <= 0 || iy <= 0) 0.0 else ix * iy / (b.w * b.h + (q[2] - q[0]) * (q[3] - q[1]) - ix * iy) }
            val m = if (b.kind != ObjectKind.PERSON || b !in asked) null else of.getOrNull(frame)?.maxByOrNull { iou(it.first) }?.takeIf { iou(it.first) > 0.8 }
            DetectedBox(b.x0, b.y0, b.x1, b.y1, b.score, b.kind, m?.second)
        }, p.covered, p.minSide, p.maxSide) }
        companion object {
            fun read(json: List<JsonObject>, bin: List<File>): Who {
                val out = ArrayList<ArrayList<Pair<DoubleArray, FloatArray>>>()
                for ((j, f) in json.zip(bin)) {
                    val b = if (f.name.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()).use { it.readBytes() } else f.readBytes(); var at = 0; val k = 320.0 / j.getValue("width").jsonPrimitive.content.toDouble()
                    for ((i, dets) in j.getValue("detections").jsonArray.withIndex()) {
                        while (out.size <= i) out.add(ArrayList())
                        for (d in dets.jsonArray) if (b[at++] != 0.toByte()) {
                            val v = FloatArray(512) { b[at + it].toFloat() }; at += 512; var s = 0.0; for (x in v) s += x * x; val n = (1 / Math.sqrt(s)).toFloat(); for (x in v.indices) v[x] *= n
                            out[i].add(DoubleArray(4) { d.jsonArray[3 + it].jsonPrimitive.content.toDouble() * k } to v)
                        }
                    }
                }
                return Who(out)
            }
        }
    }

    /** The recorded looks for a pass over a picture zoomed in by [z]: they belong to boxes of the whole picture (320 × 240). */
    private fun looked(who: Who, p: DetectorPass, frame: Int, z: Double, turned: Double?): DetectorPass {
        if (z == 1.0) return who.into(p, frame, turned)
        fun u(v: Double, c: Double) = c + (v - c) / z
        val w = who.into(DetectorPass(p.atNs, p.boxes.map { DetectedBox(u(it.x0, 159.5), u(it.y0, 119.5), u(it.x1, 159.5), u(it.y1, 119.5), it.score, it.kind) }, p.covered, p.minSide, p.maxSide), frame).boxes
        return DetectorPass(p.atNs, p.boxes.mapIndexed { i, b -> DetectedBox(b.x0, b.y0, b.x1, b.y1, b.score, b.kind, w[i].who) }, p.covered, p.minSide, p.maxSide)
    }

    /** One full pass every [every] frames at most, its answer reaching the tracker [late] frames after the frame it looked at. */
    fun run(c: Clip, cfg: TrackerConfig, every: Int, late: Int, follow: FollowConfig = FollowConfig(), unknown: UnknownConfig = UnknownConfig(), looks: StringBuilder? = null, mix: Mix? = null, who: Who? = null, turned: Boolean = false, onFrame: (Int, TrackedMotion, DetectionPipeline) -> Unit): TrackSummary {
        val index = c.numbers ?: c.frames.withIndex().associate { it.value.timestampNs to it.index }
        // with two detectors each job waits here until the phone would have finished it, and the next one is only taken then
        var job: Runnable? = null; var free = 0; var n = 0; var zoomed = 1.0
        val runner = RecordedModelRunner(c.rec, index, modelNames, full = mix?.full, turned = turned, zoomOf = { c.zoom(it.timestampNs) })
        val pipeline = if (mix == null) DetectionPipeline(runner, modelNames, SchedulerConfig(everyFrames = every))
            else DetectionPipeline(runner, modelNames, mix.sched.copy(everyFrames = 1, fullRes = true, fullResAnyShape = true).forWidth(maxOf(c.frames[0].width, c.frames[0].height)), executor = { job = it })
        val stage = TrackingStage(cfg, follow, unknown)
        val byTs = c.frames.associateBy { it.timestampNs }
        val queue = ArrayDeque<List<DetectorPass>>()
        looks?.let { out -> stage.follower.onLook = { t, k, ts, tr, d, e -> out.append(String.format(Locale.US, "%d,%d,%s,%.2f,%.2f,%.2f,%.2f,%d,%.3f,%.3f,%.3f,%.3f,%.2f,%s\n", index[ts], t.id, k, t.x, t.y, t.w, t.h, if (tr) 1 else 0, d?.get(0) ?: Double.NaN, d?.get(1) ?: Double.NaN, d?.get(2) ?: Double.NaN, d?.get(3) ?: Double.NaN, t.travelPx, e?.joinToString(",") { "%.5f".format(Locale.US, it) } ?: ",,")) } }
        for (r in c.results) {
            byTs[r.timestampNs]?.let { pipeline.onFrame(it) }
            // the pass on frame f is taken here before frame f + 1: late = 1 hands it over then, late = n n − 1 frames later
            fun taken() = pipeline.takePasses().let { ps -> if (who == null) ps else ps.map { p -> looked(who, p, index.getValue(p.atNs), c.zoom(p.atNs), if (turned) c.frames[0].height * 320.0 / maxOf(c.frames[0].width, c.frames[0].height) else null) } }
            if (mix != null) { n++; stage.onDetector(taken()) }
            else { queue.addLast(taken()); if (queue.size >= late) stage.onDetector(queue.removeFirst()) }
            val z = c.zoom(r.timestampNs); val tm = stage.onMotion(r, zoomedIn = z > 1.03); if (z != zoomed) { pipeline.onCameraChange(r.timestampNs); zoomed = z }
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
            val clips = HashMap<Pair<Double, Boolean>, FollowReplay.Clip>()
            for (run in runs) {
                val (name, every, late, suffix) = run
                // "mix=<full-size passes' frames>/<every n-th is a small one>/<largest share>/<smallest share>[/<every n-th with nothing big>]" and the full-size detections' folder after "&"
                // "turn": the picture on its side, as the phone's camera gives it; the boxes are written upright again
                val all = (run.getOrNull(4) ?: "").split(','); val turn = "turn=1" in all; val whoMost = all.firstOrNull { it.startsWith("whP=") }?.substringAfter('=')?.toInt()
                val opts = all.filterNot { it == "turn=1" || it.startsWith("whP=") }.groupBy { it.startsWith("mix=") }
                val (tc, fc, uc) = tuned(opts[false].orEmpty().joinToString(","))
                val mixOf = opts[true]?.single()?.substringAfter('=')?.split('/')
                val det = if (suffix.isEmpty()) File(pub, "detections/$id.json").takeIf { it.exists() } ?: File(more, "detections/$id.json") else suffix.split("%").let { File(System.getenv("MOTIONSCOUT_DET_DIR"), "${it[0].substringBefore('&')}/$id${it.getOrElse(1) { "" }}.json") }
                val mix = mixOf?.let { m -> suffix.split("%").let { File(System.getenv("MOTIONSCOUT_DET_DIR"), "${it[0].substringAfter('&')}/$id${it.getOrElse(1) { "" }}.json") }.let { f ->
                    FollowReplay.Mix(Json.parseToJsonElement(f.readText()).jsonObject, m[0].toInt(), sched = SchedulerConfig(smallInputEvery = m[1].toInt(), smallInputProbe = m.getOrNull(4)?.toInt() ?: m[1].toInt(), fullResMaxSide = m[2].toDouble(), smallInputMinSide = m[3].toDouble())) } }
                val pole = run.getOrNull(5)?.toDoubleOrNull() ?: 0.0
                val t0 = System.nanoTime()
                val base = clips.getOrPut(pole to turn) { FollowReplay.load(id, zip, det, pole, turn) }
                val t1 = System.nanoTime()
                val c = FollowReplay.Clip(id, base.frames, base.results, Json.parseToJsonElement(det.readText()).jsonObject)
                // the looks of the same detections: MOTIONSCOUT_WHO=<dir>/<detector's folder>/<clip>.bin
                val who = System.getenv("MOTIONSCOUT_WHO")?.takeIf { suffix.isNotEmpty() && '%' !in suffix.dropLast(1) }?.let { w -> suffix.trimEnd('%').split('&').map { File(w, "$it/$id.bin") } }?.takeIf { l -> l.all { it.exists() } }
                    ?.let { l -> FollowReplay.Who.read(listOfNotNull(c.rec, mix?.full), l).let { w -> if (whoMost != null) w.atMost(whoMost) else w } }
                val csv = StringBuilder("frame,id,x,y,w,h,state,seen,held,cls,whole,hits,travel\n")
                val looks = StringBuilder("frame,id,kind,x,y,w,h,travelling,dx,dy,rx,ry,travel,e0,e1,e2\n")
                var p0: DetectionPipeline? = null
                val s = FollowReplay.run(c, tc, every.toInt(), late.toInt(), fc, uc, looks, mix, who, turned = turn) { i, tm, p ->
                    val tall = tm.motion.height
                    fun box(t: TrackOut) = if (turn) doubleArrayOf(tall - t.y - t.h, t.x, t.h, t.w) else doubleArrayOf(t.x, t.y, t.w, t.h)
                    p0 = p
                    // also the whole objects it holds but does not show (state T: not proven to move)
                    for (t in tm.tracks.tracks) if (t.state != TrackState.TENTATIVE || t.whole) box(t).let { b -> csv.append(String.format(Locale.US, "%d,%d,%.1f,%.1f,%.1f,%.1f,%s,%d,%d,%s,%d,%d,%.1f\n", i, t.id, b[0], b[1], b[2], b[3], t.state.name.take(1),
                        if (t.seen) 1 else 0, if (t.held) 1 else 0, p.labels[t.id]?.cls?.name ?: "", if (t.whole) 1 else 0, t.hits, t.travelPx)) }
                }
                File(dir, "$name@$id.csv").writeText(csv.toString()); File(dir, "$name@$id.looks").writeText(looks.toString())
                println("$name $id passes ${passes(p0)} load ${(t1 - t0) / 1000000} ms, run ${(System.nanoTime() - t1) / 1000000} ms")
            }
        }
    }
}
