package com.motionscout.track

import com.motionscout.motion.MotionConfig
import com.motionscout.motion.MotionEngine
import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.FrameMeta
import com.motionscout.pipeline.PixelFormat
import com.motionscout.testing.FrameAugment
import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.atan
import kotlin.math.tan

/**
 * D-066 (Mark, 2026-12-23: "when the picture is taken and it does a zoom it doesn't loose the boxes of the others"): the reference clips, zoomed in on the
 * middle and back as for a photo (scaled pictures; another lens in the metadata, [Cut.gap] frames missing at each switch). For everybody who
 * moves and had a box just before: do they have it, under the same number, after the zoom? The clip without the zoom says what would have been.
 */
class ZoomOthersTest {
    /** Zoomed in [z] times on the frames [from] until [to]. */
    private class Cut(val from: Int, val to: Int, val z: Double, val gap: Int)
    private class Obj(val boxes: Map<Int, DoubleArray>, val hidden: Set<Int>)

    private class Score {
        val box = IntArray(AT.size); val same = IntArray(AT.size); val of = IntArray(AT.size)
        /** Boxes shown in the half second after the zoom, and those of them on nothing that is in the reference. */
        var shown = 0; var ghosts = 0
        /** Moving objects wholly or half in the zoomed picture, and their boxes there. */
        var inside = 0; var insideBox = 0; var insideSame = 0
        fun add(o: Score) { for (i in AT.indices) { box[i] += o.box[i]; same[i] += o.same[i]; of[i] += o.of[i] }; shown += o.shown; ghosts += o.ghosts; inside += o.inside; insideBox += o.insideBox; insideSame += o.insideSame }
        fun boxes(i: Int) = 100.0 * box[i] / maxOf(1, of[i]); fun numbers(i: Int) = 100.0 * same[i] / maxOf(1, of[i]); val inView get() = 100.0 * insideSame / maxOf(1, inside)
        fun line() = AT.indices.joinToString("  ") { String.format(Locale.US, "+%d: %3.0f/%3.0f %% of %d", AT[it], 100.0 * box[it] / maxOf(1, of[it]), 100.0 * same[it] / maxOf(1, of[it]), of[it]) } +
            String.format(Locale.US, "  | boxes after %d, on nothing %d | in the zoomed picture %3.0f/%3.0f %% of %d", shown, ghosts, 100.0 * insideBox / maxOf(1, inside), 100.0 * insideSame / maxOf(1, inside), inside)
    }

    private fun iou(a: DoubleArray, b: DoubleArray): Double {
        val x = minOf(a[2], b[2]) - maxOf(a[0], b[0]); val y = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        return if (x <= 0 || y <= 0) 0.0 else x * y / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - x * y)
    }

    private fun lens(z: Double) = if (z > 1.03) "4" else "3"
    private fun fov(z: Double) = Math.toDegrees(2 * atan(tan(Math.toRadians(35.0)) / z))

    /** (without a zoom, with it), for the same moments. */
    private fun score(set: String, id: String, cuts: List<Cut>, follow: FollowConfig): Pair<Score, Score> {
        val dir = File(TrackReplay.root, "testdata/$set"); fun json(p: String) = Json.parseToJsonElement(File(dir, "$p/$id.json").readText()).jsonObject
        fun s(e: kotlinx.serialization.json.JsonElement?) = e?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
        fun b(e: kotlinx.serialization.json.JsonElement, k: Int = 0) = DoubleArray(4) { e.jsonArray[k + it].jsonPrimitive.content.toDouble() }
        val ref = json("reference"); val all = ref.getValue("objects").jsonArray.map { it.jsonObject }.filter { s(it["state"]) != "drop" }
        val every = all.map { j -> Obj(j.getValue("boxes").jsonObject.map { (f, v) -> f.toInt() to b(v) }.toMap(), j["hidden"]?.jsonArray?.map { s(it)!!.toInt() }?.toSet().orEmpty()) }
        val moves = every.filterIndexed { i, _ -> s(all[i]["state"]) == "moves" }
        val faint = ref.getValue("weak").jsonObject.map { (f, l) -> f.toInt() to l.jsonArray.map { b(it, 2) } }.toMap()
        val clip = CLIPS.getOrPut(id) { FollowReplay.load(id, File(dir, "$id.zip"), File(dir, "detections/$id.json")) }; val full = json("detections_full")

        fun play(cuts: List<Cut>): Map<Int, List<Pair<Int, DoubleArray>>> {
            fun z(i: Int) = cuts.firstOrNull { i >= it.from && i < it.to }?.z ?: 1.0
            val c = if (cuts.isEmpty()) clip else {
                val numbers = clip.frames.withIndex().associate { it.value.timestampNs to it.index }
                val frames = clip.frames.filterIndexed { i, _ -> cuts.none { i >= it.from && i < it.from + it.gap || i >= it.to && i < it.to + it.gap } }.map { f ->
                    val k = z(numbers.getValue(f.timestampNs))
                    Frame(f.timestampNs, f.width, f.height, PixelFormat.GRAY8, FrameAugment.zoomed(f, k), f.rotationDegrees, FrameMeta(f.timestampNs, zoomRatio = (0.6 * k).toFloat(), physicalCameraId = lens(k)), f.arrivalNs)
                }
                val engine = MotionEngine(MotionConfig(), { f -> fov(z(numbers.getValue(f.timestampNs))) })
                FollowReplay.Clip(id, frames, frames.mapNotNull { engine.process(it) }, clip.rec, numbers) { z(numbers.getValue(it)) }
            }
            val who = FollowReplay.Who.read(listOf(clip.rec, full), listOf(File(dir, "who/$id.bin.gz"), File(dir, "who_full/$id.bin.gz"))).atMost(6)
            val out = HashMap<Int, List<Pair<Int, DoubleArray>>>()
            FollowReplay.run(c, TrackerConfig(), every = 1, late = 1, follow = follow, mix = FollowReplay.Mix(full, fullFrames = 2), who = who) { f, tm, _ ->
                val k = z(f); fun u(v: Double, m: Double) = m + (v - m) / k
                out[f] = tm.tracks.shown.filter { it.seen }.map { it.id to doubleArrayOf(u(it.x, 159.5), u(it.y, 119.5), u(it.x + it.w, 159.5), u(it.y + it.h, 119.5)) }
            }
            return out
        }

        /** The number each of [objs] has on frame [f]. */
        fun numbers(shown: List<Pair<Int, DoubleArray>>, f: Int, objs: List<Obj>, view: DoubleArray? = null): Map<Obj, Int> {
            fun cut(q: DoubleArray) = if (view == null) q else doubleArrayOf(maxOf(q[0], view[0]), maxOf(q[1], view[1]), minOf(q[2], view[2]), minOf(q[3], view[3]))
            val used = HashSet<Int>(); val out = HashMap<Obj, Int>()
            shown.indices.flatMap { k -> objs.mapNotNull { o -> o.boxes[f]?.let { Triple(iou(shown[k].second, cut(it)), k, o) } } }.filter { it.first >= 0.4 }.sortedByDescending { it.first }
                .forEach { (_, k, o) -> if (k !in used && o !in out) { used += k; out[o] = shown[k].first } }
            return out
        }
        fun rate(run: Map<Int, List<Pair<Int, DoubleArray>>>): Score {
            val sc = Score()
            for (cut in cuts) {
                fun at(f: Int) = numbers(run[f].orEmpty(), f, every)
                val before = HashMap<Obj, Int>(); for (f in cut.from - 3 until cut.from) at(f).forEach { (o, n) -> if (o in moves) before[o] = n }
                for ((i, k) in AT.withIndex()) {
                    val f = cut.to + cut.gap + k; val now = at(f)
                    for ((o, n) in before) { val q = o.boxes[f] ?: continue; if (f in o.hidden || q[2] - q[0] < 1.5 || q[3] - q[1] < 4) continue
                    sc.of[i]++; if (o in now) sc.box[i]++; if (now[o] == n) sc.same[i]++ }
                }
                for (f in cut.to + cut.gap + 1..cut.to + cut.gap + 15) {
                    val near = faint.minByOrNull { kotlin.math.abs(it.key - f) }?.value.orEmpty(); val refs = every.mapNotNull { it.boxes[f] }
                    for ((_, q) in run[f].orEmpty()) { sc.shown++; val x = (q[0] + q[2]) / 2; val y = (q[1] + q[3]) / 2; if ((refs + near).none { x in it[0]..it[2] && y in it[1]..it[3] || iou(it, q) > 0.3 }) sc.ghosts++ }
                }
                val hw = 160 / cut.z; val hh = 120 / cut.z; val view = doubleArrayOf(159.5 - hw, 119.5 - hh, 159.5 + hw, 119.5 + hh)
                for (f in cut.from + cut.gap + 5 until cut.to) { val now = numbers(run[f].orEmpty(), f, every, view)
                    for ((o, n) in before) { val q = o.boxes[f] ?: continue; if (f in o.hidden) continue; val ix = minOf(q[2], view[2]) - maxOf(q[0], view[0]); val iy = minOf(q[3], view[3]) - maxOf(q[1], view[1])
                        if (ix <= 0 || iy <= 0 || ix * iy < 0.5 * (q[2] - q[0]) * (q[3] - q[1])) continue; sc.inside++; if (o in now) sc.insideBox++; if (now[o] == n) sc.insideSame++ } }
            }
            return sc
        }
        return rate(PLAIN.getOrPut(id) { play(emptyList()) }) to rate(play(cuts))
    }

    /** Local tuning: MOTIONSCOUT_SET="name=value,…" ([tuned]). */
    private val follow = tuned(System.getenv("MOTIONSCOUT_SET") ?: "").second

    @Test fun theOthersKeepTheirBoxes() {
        TestOpenCv.load(); val a = Score(); val b = Score()
        val ids = TrackReplay.selected(TrackReplay.PUBLIC + TrackReplay.WALKING + listOf("far_transit", "in_stairs", "in_mall_b", "still_transit"))
        for (id in ids) {
            val set = if (File(TrackReplay.root, "testdata/public/$id.zip").exists()) "public" else "small_indoor"
            val starts = if (id == "still_transit") listOf(50, 150, 250) else listOf(45)
            val x = Score(); val y = Score()
            for ((z, len, gap) in System.getenv("MOTIONSCOUT_CUT")?.split(",")?.let { listOf(Triple(it[0].toDouble(), it[1].toInt(), it[2].toInt())) } ?: listOf(Triple(4.0, 45, 3), Triple(2.4, 30, 0), Triple(1.6, 30, 10))) {
                val (p, q) = score(set, id, starts.map { Cut(it, it + len, z, gap) }, follow)
                println(String.format(Locale.US, "%-22s zoom %.1f for %d frames, %2d missing: without %s", id, z, len, gap, p.line())); println(String.format(Locale.US, "%-61s with %s", "", q.line()))
                x.add(p); y.add(q)
            }
            println("SUM $id without ${x.line()}"); println("SUM $id with    ${y.line()}"); a.add(x); b.add(y); forget()
        }
        println("ALL without ${a.line()}"); println("ALL with    ${b.line()}")
        if (System.getenv("MOTIONSCOUT_CUT") != null) return
        // before D-066: 8 and 15 % of them had their box on the second frame after the zoom, 15 % over all clips, 77 % after 0.2 s
        if (b.of[0] >= 20) { assertTrue(b.line(), b.boxes(0) >= 60); assertTrue(b.line(), b.boxes(1) >= 85); assertTrue(b.line(), b.boxes(3) >= 94); assertTrue(b.line(), b.numbers(3) >= 82) }
        if (b.inside >= 80) assertTrue(b.line(), b.inView >= 88)
        assertTrue(b.line(), b.ghosts <= 0.06 * b.shown + 8)
    }

    /** D-066: the camera gives no pictures for 0.7 s at each switch (a slow lens change, a full-size photo): nobody is forgotten. */
    @Test fun aLongPauseAtTheSwitch() {
        TestOpenCv.load()
        for (id in TrackReplay.selected(listOf("still_transit", "far_transit"))) {
            val (p, q) = score("small_indoor", id, (if (id == "still_transit") listOf(50, 200) else listOf(45)).map { Cut(it, it + 50, 2.4, 20) }, FollowConfig())
            println("PAUSE $id without ${p.line()}"); println("PAUSE $id with    ${q.line()}")
            forget(); assertTrue(q.line(), q.boxes(3) >= 85); assertTrue(q.line(), q.numbers(3) >= 70)
        }
    }

    @After fun forget() { CLIPS.clear(); PLAIN.clear() }

    private companion object {
        /** Frames after the first one back. */
        val AT = listOf(1, 5, 10, 20)
        /** The clip being measured, for its next zoom; let go before the next clip (all test classes share one JVM and its memory). */
        val CLIPS = HashMap<String, FollowReplay.Clip>()
        /** What is shown without a zoom. */
        val PLAIN = HashMap<String, Map<Int, List<Pair<Int, DoubleArray>>>>()
    }
}
