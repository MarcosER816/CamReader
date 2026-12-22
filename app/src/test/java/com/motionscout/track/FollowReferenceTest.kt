package com.motionscout.track

import com.motionscout.testing.TestOpenCv
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.TreeMap

/**
 * D-059, D-061: what the app would show, against reference objects from a far larger detector than its own, checked by eye
 * (testdata/<set>/reference). The replay runs the app's own order of its two detectors, a full-size pass taking two frames.
 * D-064: with the who-is-who network's recorded answers (models/who_looks.py), but in grey: colour comes on top in the app.
 * The rules are those of tools/bench/objects.py ("values"), which gives the same numbers from the CSVs of [FollowReplayTest.dump]:
 *  - time with a box: frames from ten after a moving object has visibly moved, at least half of it beside the pole;
 *  - keeps its number: frames under its most frequent number, of all from the first box on;
 *  - right boxes: on something that moves. Wrong: on background, on a piece of something, on what stands (a person who has
 *    not moved yet is not to be boxed: Mark, 2026-12-22) and on the rider's own things. Unclear ones count neither way.
 */
class FollowReferenceTest {
    private class Obj(val state: String?, val person: Boolean, val due: Int, val boxes: Map<Int, DoubleArray>, val hidden: Set<Int>)

    private class Score {
        /** D-062: moving objects with at least five frames to be shown in, and those of them that had a box in at least three. */
        var objects = 0; var found = 0
        var frames = 0; var covered = 0; var due = 0; var same = 0; var sameOf = 0; var changes = 0; var right = 0; var background = 0; var piece = 0; var parked = 0; var standing = 0; var rig = 0; var unclear = 0; var iou = 0.0; var matched = 0
        /** D-064: objects whose number changed more than once. */
        var restless = 0
        val wrong get() = background + piece + parked + standing + rig
        fun add(o: Score) {
            objects += o.objects; found += o.found; frames += o.frames; covered += o.covered; due += o.due; same += o.same; sameOf += o.sameOf; changes += o.changes; right += o.right; background += o.background; piece += o.piece
            parked += o.parked; standing += o.standing; rig += o.rig; unclear += o.unclear; restless += o.restless; iou += o.iou; matched += o.matched
        }
        fun line() = String.format(Locale.US, "objects found %d of %d, has a box %5.1f %% of %d, keeps its number %5.1f %%, changes %d (more than one: %d objects), right boxes %5.1f %% of %d (background %d, piece %d, parked %d, standing %d, rider's own %d; unclear %d), box IoU %.2f",
            found, objects, 100.0 * covered / maxOf(1, due), due, 100.0 * same / maxOf(1, sameOf), changes, restless, 100.0 * right / maxOf(1, right + wrong), right + wrong, background, piece, parked, standing, rig, unclear, iou / maxOf(1, matched))
        /** At least these shares (%). */
        fun atLeast(name: String, foundObjects: Int, box: Double, number: Double, rightBoxes: Double) {
            assertTrue("$name: objects found ${line()}", found >= foundObjects)
            assertTrue("$name: a box ${line()}", 100.0 * covered >= box * due); assertTrue("$name: its number ${line()}", 100.0 * same >= number * sameOf); assertTrue("$name: right boxes ${line()}", 100.0 * right >= rightBoxes * (right + wrong))
        }
    }

    private fun box(e: JsonElement, from: Int = 0) = e.jsonArray.let { a -> DoubleArray(4) { a[from + it].jsonPrimitive.content.toDouble() } }

    private fun iou(a: DoubleArray, b: DoubleArray): Double {
        val x = minOf(a[2], b[2]) - maxOf(a[0], b[0]); val y = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        return if (x <= 0 || y <= 0) 0.0 else x * y / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - x * y)
    }

    /** The share of [b]'s width beside a pole of [pole] % in the middle, and the boxes that would be right: whole, or one side. */
    private fun visible(b: DoubleArray, pole: Double): Pair<Double, List<DoubleArray>> {
        if (pole <= 0) return 1.0 to listOf(b)
        val a = 160 - 1.6 * pole; val z = 160 + 1.6 * pole; val hid = maxOf(0.0, minOf(b[2], z) - maxOf(b[0], a)); val ok = arrayListOf(b)
        if (hid > 0) { if (b[0] < a) ok += doubleArrayOf(b[0], b[1], minOf(a, b[2]), b[3]); if (b[2] > z) ok += doubleArrayOf(maxOf(z, b[0]), b[1], b[2], b[3]) }
        return 1 - hid / maxOf(b[2] - b[0], 1e-6) to ok
    }

    private fun score(set: String, id: String, pole: Int = 0, turned: Boolean = false, network: Boolean = true): Score {
        val dir = File(TrackReplay.root, "testdata/$set"); val at = if (pole > 0) "${id}_p$pole" else id
        val ref = Json.parseToJsonElement(File(dir, "reference/$id.json").readText()).jsonObject
        fun s(e: JsonElement?) = e?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
        val objs = ref.getValue("objects").jsonArray.map { it.jsonObject }.filter { s(it["state"]) != "drop" }.map { j ->
            Obj(s(j["state"]), s(j["kind"]) == "person", s(j["due"])?.toInt() ?: 0, j.getValue("boxes").jsonObject.map { (f, b) -> f.toInt() to box(b) }.toMap(), j["hidden"]?.jsonArray?.map { s(it)!!.toInt() }?.toSet().orEmpty())
        }
        val seen = objs.map { o -> o.boxes.mapValues { visible(it.value, pole.toDouble()) } }
        val weak = ref.getValue("weak").jsonObject.map { (f, l) -> f.toInt() to l.jsonArray.map { box(it, 2) } }.toMap()
        val had = objs.map { TreeMap<Int, Int>() }; val c = Score()
        val clip = FollowReplay.load(id, File(dir, "$id.zip"), File(dir, "detections/$at.json"), pole.toDouble(), turned)
        val full = Json.parseToJsonElement(File(dir, "detections_full/$at.json").readText()).jsonObject
        // the who-is-who network's recorded answers, for as many people a pass as the app asks about
        val who = if (network) FollowReplay.Who.read(listOf(clip.rec, full), listOf(File(dir, "who/$at.bin.gz"), File(dir, "who_full/$at.bin.gz"))).atMost(PEOPLE_A_PASS) else null
        FollowReplay.run(clip, TrackerConfig(), every = 1, late = 1, mix = FollowReplay.Mix(full, fullFrames = 2), who = who, turned = turned) { f, tm, _ ->
            val shown = tm.tracks.shown.filter { it.seen }.map { it.id to if (turned) doubleArrayOf(320 - it.y - it.h, it.x, 320 - it.y, it.x + it.w) else doubleArrayOf(it.x, it.y, it.x + it.w, it.y + it.h) }; val of = HashMap<Int, Int>()
            shown.indices.flatMap { k -> objs.indices.mapNotNull { i -> seen[i][f]?.takeIf { it.first > 0.05 }?.let { v -> Triple(v.second.maxOf { iou(shown[k].second, it) }, k, i) } } }
                .filter { it.first >= 0.4 }.sortedByDescending { it.first }.forEach { (v, k, i) -> if (k !in of && i !in of.values) { of[k] = i; had[i][f] = shown[k].first; c.iou += v; c.matched++ } }
            val faint = weak.minByOrNull { kotlin.math.abs(it.key - f) }?.value.orEmpty()
            for ((k, t) in shown.withIndex()) {
                val b = t.second; val x = (b[0] + b[2]) / 2; val y = (b[1] + b[3]) / 2; val o = of[k]?.let { objs[it] }
                fun holds(q: DoubleArray) = x in q[0]..q[2] && y in q[1]..q[3]
                when {
                    o != null -> when { o.state == "camera_rig" -> c.rig++; o.state == null -> c.unclear++; o.state == "moves" -> c.right++; o.person -> c.standing++; else -> c.parked++ }
                    objs.any { q -> q.boxes[f]?.let(::holds) == true } -> c.piece++
                    faint.any { holds(it) || iou(it, b) > 0.3 } -> c.unclear++
                    else -> c.background++
                }
            }
        }
        c.frames = clip.frames.size
        for ((i, o) in objs.withIndex()) if (o.state == "moves") {
            val fs = o.boxes.filter { (f, b) -> f !in o.hidden && seen[i].getValue(f).first >= 0.5 && b[2] - b[0] >= 1.5 && b[3] - b[1] >= 4 }.keys.sorted()
            fs.filter { it >= o.due + 10 }.let { d -> val n = d.count { it in had[i] }; c.due += d.size; c.covered += n; if (d.size >= 5) { c.objects++; if (n >= 3) c.found++ } }
            val first = had[i].firstEntry()?.key ?: continue
            val rest = fs.filter { it >= first }; val ids = rest.mapNotNull { had[i][it] }
            if (rest.size >= 10 && ids.isNotEmpty()) { c.same += ids.groupingBy { it }.eachCount().values.max(); c.sameOf += rest.size }
            ids.zipWithNext().count { (a, b) -> a != b }.let { c.changes += it; if (it > 1) c.restless++ }
        }
        println(String.format(Locale.US, "%-24s %s", at + (if (turned) ", on its side" else "") + (if (network) "" else ", no network"), c.line()))
        return c
    }

    private fun all(name: String, set: String, ids: List<String>, pole: Int = 0): Score? {
        TestOpenCv.load()
        val t = Score(); val sel = TrackReplay.selected(ids); sel.forEach { t.add(score(set, it, pole)) }
        println("$name: ${t.line()}"); return t.takeIf { sel.size == ids.size }
    }

    /** The bounds are a little below what D-062 reaches: boxes 0.1 px different move the street's values by up to a point. */
    @Test fun streetClips() { all("street", "public", TrackReplay.PUBLIC + TrackReplay.WALKING)?.atLeast("street", 33, 83.5, 89.0, 80.5) }

    @Test fun smallPeopleAndIndoors() { all("small and indoors", "small_indoor", NEW)?.atLeast("small and indoors", 18, 93.5, 91.0, 94.5) }

    /** Mark, 2026-12-22: "try putting an artificial pole (you put it on the middle of the camera)": 12 % of the picture's width ([Pole]). */
    @Test fun behindAPole() { all("behind a pole", "small_indoor", NEW, pole = 12)?.atLeast("behind a pole", 15, 91.0, 91.0, 89.0) }

    /**
     * Mark, 2026-12-22: "detect an object 99% of the time if the camera isn't moving and change box a maximum of 1 time, and follow it 99.9% of
     * the time" (D-064): 12 s of a camera that does not move, upright and on its side as the phone's pictures are; also as when the network that
     * tells people apart does not load.
     */
    @Test fun aCameraThatStands() {
        TestOpenCv.load(); if (TrackReplay.selected(listOf("still_transit")).isEmpty()) return
        for (network in listOf(true, false)) for (turned in listOf(false, true)) { val c = score("small_indoor", "still_transit", turned = turned, network = network); c.atLeast("standing camera", 15, 97.5, 96.0, 96.5) }
    }

    private companion object {
        val NEW = listOf("far_transit", "in_stairs", "in_mall_b")
        /** DetectionPipeline's whoPeople. */
        const val PEOPLE_A_PASS = 6
    }
}
