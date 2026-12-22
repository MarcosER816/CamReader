package com.motionscout.track

import com.motionscout.bundle.BundleReader
import com.motionscout.core.Stats
import com.motionscout.motion.Blob
import com.motionscout.motion.BlobSource
import com.motionscout.motion.EgoMethod
import com.motionscout.motion.EgoMotion
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.motion.MotionResult
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameBus
import com.motionscout.pipeline.ReplaySource
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

/**
 * Phase 4 replays (D-046), informational: Mark's three phone clips (as derived tracker input, see
 * [TrackFixtureLocalTest]) and the four public street clips (Phase 2 engine run here). Prints, per clip, the ids
 * shown, id changes per minute ([TrackReplay.idChanges], the same measure for the tracks and for Phase 2's own blob
 * ids: there is no ground truth), re-found tracks, flags and time; writes a CSV of the tracks per frame to
 * app/build/reports/tracks/.
 */
class TrackReplayTest {
    private val root = TrackReplay.root

    @Test fun marksClips() {
        val files = TrackReplay.phoneFixtures()
        assertTrue("fixtures missing", files.size == 3)
        for (f in files) {
            val results = TrackReplay.fixture(f)
            assertTrue(results.size > 250)
            val s = TrackReplay.replay(f.nameWithoutExtension.removePrefix("phase4_tracker_input_"), results)
            assertTrue(s.summary.frames == results.size.toLong())
        }
    }

    @Test fun publicClips() {
        TestOpenCv.load()
        for (id in TrackReplay.PUBLIC) TrackReplay.replay("public_$id", TrackReplay.publicResults(id))
    }

    /** The same clips degraded with [FrameAugment] (sensor noise; dropped and jittered frames): the tracker still runs and reports. */
    @Test fun publicClipsDegraded() {
        TestOpenCv.load()
        val variants = listOf<Pair<String, (List<Frame>) -> List<Frame>>>(
            "noise8" to { fs -> fs.map { FrameAugment.gaussian(it, 8.0, seed = (it.timestampNs / 1000).toInt()) } },
            "drop10" to { fs -> FrameAugment.dropAndJitter(fs, 0.1, 3_000_000L, seed = 9) },
        )
        for (id in TrackReplay.PUBLIC) for ((v, fn) in variants) {
            val results = TrackReplay.publicResults(id, fn)
            val s = TrackReplay.replay("public_${id}_$v", results)
            assertTrue(s.summary.frames == results.size.toLong())
        }
    }
}

/** Replay helpers shared by [TrackReplayTest] and local tuning runs. */
object TrackReplay {
    val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/phone").exists() }
    private val outDir = File(root, "app/build/reports/tracks").apply { mkdirs() }
    val PUBLIC = listOf("crosswalk_close_call", "alewife_intersection", "red_light_cyclist", "appleton_mass_ave")
    /** D-057: moving-camera clips (no gyro), cut from one CC0 video; tuning and the D-055 proxy. */
    val WALKING = listOf("arroyo_booths", "arroyo_walk_with")

    /** Local runs of single clips side by side (tools/bench/run.sh): MOTIONSCOUT_CLIPS=id,id keeps only those; unset: all. */
    fun selected(ids: List<String>): List<String> =
        System.getenv("MOTIONSCOUT_CLIPS")?.takeIf { it.isNotBlank() }?.split(',')?.let { keep -> ids.filter { it in keep } } ?: ids

    fun phoneFixtures(): List<File> = File(root, "testdata/phone").listFiles { f -> f.name.startsWith("phase4_tracker_input_") }!!.sortedBy { it.name }

    fun publicResults(id: String, augment: (List<Frame>) -> List<Frame> = { it }): List<MotionResult> {
        val bus = FrameBus(); val frames = ArrayList<Frame>()
        bus.subscribe("collect") { frames += it }
        BundleReader(File(root, "testdata/public/$id.zip")).use { ReplaySource(it, bus).run() }
        val engine = MotionEngine(MotionConfig())
        return augment(frames).mapNotNull { engine.process(it) }
    }

    class Result(val summary: TrackSummary, val trackIds: Int, val phase2Ids: Int, val trackIdChanges: Int, val phase2IdChanges: Int)

    /**
     * The id-change measure without ground truth, the same for any sequence of ids: an id seen for the first time within
     * 1.5 sizes of where another id was last seen, at most 15 frames ago, that other id not seen in this frame
     * (likely the same object under a new id). Each frame: [id, cx, cy, size] of what is seen.
     */
    fun idChanges(frames: List<List<DoubleArray>>): Int {
        val last = HashMap<Int, Pair<DoubleArray, Int>>()
        val known = HashSet<Int>(); var n = 0
        for ((f, seen) in frames.withIndex()) {
            val now = seen.map { it[0].toInt() }.toHashSet()
            for (s in seen) if (known.add(s[0].toInt())) {
                if (last.any { (id, v) -> id !in now && f - v.second <= 15 && kotlin.math.hypot(v.first[1] - s[1], v.first[2] - s[2]) <= 1.5 * maxOf(s[3], v.first[3]) }) n++
            }
            for (s in seen) last[s[0].toInt()] = s to f
        }
        return n
    }

    /** Reads a tracker-input fixture into motion results (boxes, camera, time; no masks). */
    fun fixture(f: File): List<MotionResult> {
        val out = ArrayList<MotionResult>()
        var cur: MotionResult? = null
        var blobs = ArrayList<Blob>()
        fun flush() { cur?.let { r -> out += copyWithBlobs(r, blobs) }; blobs = ArrayList() }
        for (line in f.readLines()) {
            if (line.startsWith("#") || line.isBlank()) continue
            val p = line.trim().split(' ')
            when (p[0]) {
                "F" -> {
                    flush()
                    val h = if (p[8] == "-") emptyList() else p.subList(8, 17).map { it.toDouble() }
                    val rIdx = if (p[8] == "-") 9 else 17
                    val rot = if (p[rIdx] == "-") null else p.subList(rIdx, rIdx + 9).map { it.toDouble() }.toDoubleArray()
                    val r = MotionResult(p[2].toLong(), p[6].toInt(), p[7].toInt(), 90, EgoMotion(EgoMethod.valueOf(p[4]), 0, 0, 0.0, h),
                        emptyList(), emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap())
                    r.segment = p[3].toInt(); r.hFovDeg = p[5].takeIf { it != "-" }?.toDouble(); r.rotationH = rot
                    cur = r
                }
                "B" -> {
                    val x = p[2].toDouble(); val y = p[3].toDouble(); val w = p[4].toDouble(); val h = p[5].toDouble()
                    blobs += Blob(p[1].toInt(), x, y, w, h, x + w / 2, y + h / 2, w * h, p[6].toDouble(), p[7].toDouble(), null, p[8].toInt(), p[9].toInt(), BlobSource.valueOf(p[10]))
                }
            }
        }
        flush()
        return out
    }

    fun copyWithBlobs(r: MotionResult, blobs: List<Blob>) = MotionResult(r.timestampNs, r.width, r.height, r.rotationDegrees, r.ego, blobs,
        emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap()).also { it.segment = r.segment; it.hFovDeg = r.hFovDeg; it.rotationH = r.rotationH }

    fun replay(name: String, results: List<MotionResult>, cfg: TrackerConfig = TrackerConfig(), print: Boolean = true): Result {
        val stage = TrackingStage(cfg)
        val csv = StringBuilder("frame,t_s,id,state,seen,x,y,w,h,vx,vy,turn_rate,turn_prob,hits,lost_frames,blob_id,scale_rate,ttc_s,radial,angular_deg_s\n")
        val t0 = results.first().timestampNs
        val shownIds = HashSet<Int>()
        val trackSeen = ArrayList<List<DoubleArray>>(); val blobSeen = ArrayList<List<DoubleArray>>()
        fun g(v: Double?) = v?.let { String.format(Locale.US, "%.3f", it) } ?: ""
        for ((i, r) in results.withIndex()) {
            val tm = stage.onMotion(r)
            trackSeen += tm.tracks.shown.filter { it.seen }.map { doubleArrayOf(it.id.toDouble(), it.cx, it.cy, sqrt(it.w * it.h)) }
            blobSeen += r.blobs.filter { it.missed == 0 }.map { doubleArrayOf(it.id.toDouble(), it.cx, it.cy, sqrt(it.w * it.h)) }
            for (t in tm.tracks.shown) {
                shownIds += t.id
                if (!print) continue
                csv.append("$i,${g((r.timestampNs - t0) / 1e9)},${t.id},${t.state},${t.seen},${g(t.x)},${g(t.y)},${g(t.w)},${g(t.h)},${g(t.vx)},${g(t.vy)},")
                csv.append("${g(t.turnRate)},${g(t.turnProb)},${t.hits},${t.lostFrames},${t.blobId},${g(t.motion.scaleRate)},${g(t.motion.ttcS)},${t.motion.radial},${g(t.motion.angularSpeedDegS)}\n")
            }
        }
        val s = stage.summary()
        val p2ids = results.flatMap { r -> r.blobs.map { it.id } }.toSet().size
        val tc = idChanges(trackSeen); val pc = idChanges(blobSeen)
        if (print) {
            File(outDir, "$name.csv").writeText(csv.toString())
            val per = { n: Number -> if (s.minutes > 0) String.format(Locale.US, "%.1f", n.toDouble() / s.minutes) else "–" }
            println(String.format(Locale.US, "%-34s %.2f min  frames %d  ids: tracks %d, Phase 2 blobs %d  id changes: tracks %d (%s/min), Phase 2 %d (%s/min)  refound %d  restarts %d  lifetime median %s frames  radial %s  ms median %.3f p95 %.3f",
                name, s.minutes, s.frames, shownIds.size, p2ids, tc, per(tc), pc, per(pc), s.refound, s.restarts,
                s.lifetimeFrames.median?.let { String.format(Locale.US, "%.0f", it) } ?: "–", s.radialFrames, s.trackerMs.median ?: 0.0, s.trackerMs.p95 ?: 0.0))
        }
        return Result(s, shownIds.size, p2ids, tc, pc)
    }
}
