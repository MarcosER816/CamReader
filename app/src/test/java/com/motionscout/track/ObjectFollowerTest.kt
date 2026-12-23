package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-059: following whole objects by the detector's boxes, on the synthetic scenes of [FollowScenarios] (also run on the phone). */
class ObjectFollowerTest {
    private fun followed(what: String, r: FollowScenarios.Followed, soon: Int) {
        assertTrue("$what shown soon: $r", r.firstShown in 0..soon)
        assertEquals("$what: a box on it in every frame from then on: $r", r.of, r.onIt)
        assertEquals("$what keeps its number: $r", 1, r.ids)
    }

    @Test fun scenarios() {
        val r = FollowScenarios.run()
        println(r)
        followed("a walker while the phone turns", r.walker, 14)
        followed("the same with answers 6 frames late", r.walkerLate, 20)
        followed("a person who stops, seen by a detector that blinks", r.stopAndGo, 15)
        followed("a car coming fast", r.approach, 16)
        followed("a walker through a zoom step", r.zoom, 15)
        followed("somebody who came in, stopped, and is lost by the detector for 2 s, with a camera that stands still", r.lostWhileStanding, 50)
        assertEquals("a parked car seen from a walking camera is never shown", 0, r.parkedFrames)
        assertEquals("nor one that drifts away from where the camera heads", 0, r.parkedAwayFrames)
        assertTrue("a ball the detector does not know is shown: ${r.unknown}", r.unknown.ballShown)
        assertEquals("a strap hanging from the phone is not", 0, r.unknown.strapFrames)
        assertEquals("a foot is not shown beside its person", 0, r.footFrames)
        assertTrue(r.allPass)
    }

    /** The detector off: moving regions are shown as before (D-055), nothing waits for detections. */
    @Test fun withoutTheDetectorMotionStillShows() {
        val stage = TrackingStage()
        var shown = 0
        for (f in 0 until 40) {
            val r = com.motionscout.motion.MotionResult(f * 33_333_333L, 320, 240, 90, com.motionscout.motion.EgoMotion(com.motionscout.motion.EgoMethod.HOMOGRAPHY, 0, 0, 1.0, emptyList()),
                listOf(com.motionscout.motion.Blob(1, 40.0 + 3 * f, 100.0, 20.0, 40.0, 50.0 + 3 * f, 120.0, 700.0, 3.0, 0.0, null, f + 3)), emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap())
            if (stage.onMotion(r).tracks.shown.isNotEmpty()) shown++
        }
        assertTrue("$shown", shown >= 30)
    }

    private class Mover(val x: Double, val y: Double, val w: Double, val h: Double, val vx: Double, val kind: ObjectKind)

    /**
     * D-066 (Mark: "when the picture is taken and it does a zoom it doesn't loose the boxes of the others"): somebody in the middle is zoomed in
     * on for 1.5 s, a walker and a car are out of that view meanwhile. [gap] frames are missing at each switch.
     */
    private fun others(gap: Int, zoom: Double = 2.4): Triple<Map<Int, Map<Int, TrackOut>>, Int, Int> {
        val all = listOf(Mover(150.0, 96.0, 20.0, 46.0, 0.6, ObjectKind.PERSON), Mover(30.0, 40.0, 14.0, 34.0, 0.5, ObjectKind.PERSON), Mover(20.0, 190.0, 50.0, 26.0, 1.2, ObjectKind.VEHICLE))
        val zin = 45; val zout = 90; val stage = TrackingStage(); val out = HashMap<Int, Map<Int, TrackOut>>(); val waiting = ArrayDeque<DetectorPass>(); var prev = 0; var seg = 0; val ms33 = 33_333_333L
        for (f in 0 until 130) {
            if (f in zin until zin + gap || f in zout until zout + gap) continue
            val k = if (f in zin until zout) zoom else 1.0; val kp = if (prev in zin until zout) zoom else 1.0
            fun at(m: Mover) = doubleArrayOf(160 + (m.x + m.vx * f - 160) * k, 120 + (m.y - 120) * k, m.w * k, m.h * k)
            while (waiting.isNotEmpty() && waiting.first().atNs <= (f - 2) * ms33) stage.onDetector(listOf(waiting.removeFirst()))
            val switched = f > 0 && (k != kp || f - prev > 1); val from = seg; if (switched) seg++
            val bridge = if (switched) doubleArrayOf(k / kp, 0.0, 160 * (1 - k / kp), 0.0, k / kp, 120 * (1 - k / kp), 0.0, 0.0, 1.0) else null
            val st = com.motionscout.motion.MotionResult.FLOW_STEP; val gw = 320 / st; val gh = 240 / st; val flow = FloatArray(2 * gw * gh)
            for (y in 0 until gh) for (x in 0 until gw) for (m in all) { val b = at(m); if (x * st >= b[0] && x * st <= b[0] + b[2] && y * st >= b[1] && y * st <= b[1] + b[3]) flow[2 * (y * gw + x)] = (m.vx * k).toFloat() }
            val r = com.motionscout.motion.MotionResult(f * ms33, 320, 240, 90, com.motionscout.motion.EgoMotion(com.motionscout.motion.EgoMethod.HOMOGRAPHY, 0, 0, 1.0, listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)),
                emptyList(), emptyList(), ByteArray(0), 0.0, 0.0, FloatArray(0), emptyMap()).also { it.segment = seg; it.bridge = bridge; it.bridgeFrom = if (switched) from else -1; it.flow = flow; it.prevTimestampNs = (f - 1) * ms33 }
            val tm = stage.onMotion(r, zoomedIn = k > 1.03)
            out[f] = all.indices.mapNotNull { i -> val b = at(all[i]); tm.tracks.shown.maxByOrNull { com.motionscout.motion.BlobAssociator.iou(b[0], b[1], b[2], b[3], doubleArrayOf(it.x, it.y, it.w, it.h)) }
                ?.takeIf { com.motionscout.motion.BlobAssociator.iou(b[0], b[1], b[2], b[3], doubleArrayOf(it.x, it.y, it.w, it.h)) > 0.4 }?.let { i to it } }.toMap()
            waiting += DetectorPass(f * ms33, all.mapNotNull { m -> val b = at(m); val x0 = maxOf(b[0], 0.0); val y0 = maxOf(b[1], 0.0); val x1 = minOf(b[0] + b[2], 320.0); val y1 = minOf(b[1] + b[3], 240.0)
                if (x1 - x0 < 3 || y1 - y0 < 3) null else DetectedBox(x0, y0, x1, y1, 0.8, m.kind) }, doubleArrayOf(0.0, 0.0, 320.0, 240.0))
            prev = f
        }
        return Triple(out, zin + gap, zout + gap)
    }

    @Test fun aPhotoOfOneKeepsTheOthers() {
        for (gap in listOf(0, 3, 10, 20)) {
            val (seen, zin, back) = others(gap)
            val before = seen.getValue(44); assertEquals("all three followed before: $before", 3, before.size)
            val during = seen.getValue(back - gap - 2); println("$gap frames missing: numbers ${before.map { it.value.id }}, zoomed in ${during.map { (i, t) -> "$i: #${t.id}${if (t.away) " away" else ""}" }}, first frame back ${seen.getValue(back).map { it.value.id }}")
            assertEquals("the one in the middle keeps box and number", before[0]?.id, during[0]?.id); assertTrue(during.getValue(0).seen)
            for (i in 1..2) { assertTrue("$i is put aside, not lost", during[i]?.away == true); assertEquals(before[i]?.id, during[i]?.id); assertEquals(0, during.getValue(i).lostFrames); assertTrue("${during.getValue(i).unseenS}", during.getValue(i).unseenS < 0.5) }
            // on every frame after the zoom, from the first: a box on each, under its number
            for (f in back..129) for (i in 0..2) { val t = seen.getValue(f)[i]; assertTrue("$gap: frame $f: $i ${seen.getValue(f)}", t != null && t.seen && t.id == before[i]?.id) }
            assertTrue(zin < back)
        }
    }
}
