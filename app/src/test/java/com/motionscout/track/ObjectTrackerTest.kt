package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Phase 4 tracker lifecycle, predictor API, camera compensation and the OC-SORT parts (D-046). */
class ObjectTrackerTest {
    /**
     * D-055: these tests check OC-SORT's mechanics with boxes that mostly stand still, so the "has really moved" gate
     * (which reports such tracks as tentative) is off here; it has its own tests (TrackHoldTest).
     */
    private val MECHANICS = TrackerConfig(verify = false)

    private val dtNs = 33_333_333L
    private fun box(cx: Double, cy: Double, w: Double = 20.0, h: Double = 40.0, hint: Int = -1, prior: Int = 0) = Observation(cx - w / 2, cy - h / 2, w, h, hint, prior)

    @Test fun lifecycleTentativeConfirmedLostDeleted() {
        val t = ObjectTracker(MECHANICS)
        var f = 0
        fun step(vararg o: Observation) = t.update(o.toList(), null, f++ * dtNs, 320, 240)
        assertEquals(TrackState.TENTATIVE, step(box(100.0, 100.0)).tracks.single().state)
        assertEquals(TrackState.TENTATIVE, step(box(101.0, 100.0)).tracks.single().state)
        val c = step(box(102.0, 100.0)).tracks.single()
        assertEquals("3 hits confirm (OC-SORT min_hits)", TrackState.CONFIRMED, c.state)
        // unseen: lost for maxLostFrames (2 s at 30 fps, D-046; OC-SORT's max_age is 30), then deleted
        assertEquals(60, t.cfg.maxLostFrames)
        for (i in 1..t.cfg.maxLostFrames) { val s = step().tracks.single(); assertEquals(TrackState.LOST, s.state); assertEquals(i, s.lostFrames) }
        assertTrue(step().tracks.isEmpty())
        assertEquals(1L, t.stats.deletedExpired)
    }

    @Test fun tentativeMissingAFrameIsDropped() {
        val t = ObjectTracker(MECHANICS)
        t.update(listOf(box(100.0, 100.0)), null, 0, 320, 240)
        assertTrue(t.update(emptyList(), null, dtNs, 320, 240).tracks.isEmpty())
        assertEquals(1L, t.stats.tentativeDropped)
    }

    @Test fun phase2SightingsConfirmAtOnce() {
        val t = ObjectTracker(MECHANICS)
        assertEquals(TrackState.CONFIRMED, t.update(listOf(box(100.0, 100.0, hint = 7, prior = 5)), null, 0, 320, 240).tracks.single().state)
    }

    @Test fun lostTrackLeavingThePictureIsDeleted() {
        val t = ObjectTracker(MECHANICS)
        var f = 0
        for (i in 0 until 20) t.update(listOf(box(150.0 + 6.0 * i, 100.0)), null, f++ * dtNs, 320, 240)
        var frames = 0
        while (t.update(emptyList(), null, f++ * dtNs, 320, 240).tracks.isNotEmpty()) frames++
        assertTrue("deleted after $frames frames", frames < 20)
        assertEquals(1L, t.stats.deletedLeft)
    }

    /** predict(trackId, dtMs): a straight mover's box ahead, with a covariance that grows with the look-ahead. */
    @Test fun predictorApi() {
        val t = ObjectTracker(MECHANICS)
        var tf: TrackFrame? = null
        for (i in 0 until 40) tf = t.update(listOf(box(50.0 + 1.5 * i, 120.0)), null, i * dtNs, 320, 240)
        val id = tf!!.shown.single().id
        val p5 = tf.predict(id, 500.0)!!; val p10 = tf.predict(id, 1000.0)!!
        assertEquals(50.0 + 1.5 * 39 + 45.0 * 0.5, p5.cx, 1.0)
        assertEquals(120.0, p5.cy, 1.0)
        assertEquals(20.0, p5.w, 1.0); assertEquals(40.0, p5.h, 2.0)
        assertTrue(p10.sigmaX > p5.sigmaX && p5.sigmaX > 0)
        assertEquals(16, p5.cov.size)
        assertNull(tf.predict(999, 100.0))
        assertEquals(5, tf.path(id).size)
    }

    /** A still object while the camera pans: with the homography its own velocity stays near 0; without it, it doesn't. */
    @Test fun egoMotionWarpBeforeAssociation() {
        fun run(warp: Boolean): Double {
            val t = ObjectTracker(MECHANICS)
            val rnd = java.util.Random(1)
            var prev = TrackScenarios.camera(0, true, rnd)
            var last: TrackFrame? = null
            for (i in 0 until 60) {
                val c = if (i == 0) prev else TrackScenarios.camera(i, true, rnd)
                val b = TrackScenarios.see(c, doubleArrayOf(200.0, 80.0, 20.0, 40.0))
                val h = if (i == 0) null else SmallMat.mul(c, SmallMat.inv(prev, 3)!!, 3, 3, 3)
                last = t.update(listOf(Observation(b[0], b[1], b[2], b[3])), if (warp) h else null, i * dtNs, 320, 240)
                prev = c
            }
            val tr = last!!.shown.single()
            return hypot(tr.vx, tr.vy)
        }
        val with = run(true); val without = run(false)
        println("own speed of a still object under pan: with warp $with px/s, without $without px/s")
        assertTrue(with < 1.0)
        assertTrue(without > 5.0)
    }

    /** OC-SORT ORU: after 10 unseen frames the re-found track continues with the same id, re-updated along the gap. */
    @Test fun reUpdateAfterOcclusion() {
        val t = ObjectTracker(MECHANICS)
        var tf: TrackFrame? = null
        var id = -1
        for (i in 0 until 60) {
            val o = if (i in 25 until 35) emptyList() else listOf(box(40.0 + 1.5 * i, 120.0))
            tf = t.update(o, null, i * dtNs, 320, 240)
            if (i == 24) id = tf.shown.single().id
            if (i in 25 until 35) assertEquals(TrackState.LOST, tf.shown.single().state)
        }
        assertEquals(id, tf!!.shown.single().id)
        assertEquals(1L, t.stats.refound); assertEquals(1L, t.stats.reUpdates)
        assertEquals(45.0, tf.shown.single().vx, 3.0)
    }

    /**
     * ORU with uneven frame times (a dropped frame of 0.2 s inside the gap): the virtual path is spaced by time, not by
     * frame count, so the re-found speed is the object's own (review pass of Phase 4).
     */
    @Test fun reUpdateFollowsTimeNotFrameCount() {
        val t = ObjectTracker(MECHANICS)
        var tNs = 0L
        var tf: TrackFrame? = null
        for (i in 0..35) {
            if (i > 0) tNs += if (i == 25) 200_000_000L else dtNs
            val x = 40.0 + 45.0 * tNs / 1e9
            tf = t.update(if (i in 25 until 35) emptyList() else listOf(box(x, 120.0)), null, tNs, 320, 240)
        }
        assertEquals(1L, t.stats.reUpdates)
        println("re-found speed with a 0.2 s frame drop in the gap: ${tf!!.shown.single().vx} px/s (true 45)")
        assertEquals(45.0, tf.shown.single().vx, 5.0)
    }

    /** OC-SORT OCR: an object that stops while unseen is found at its last observed place, not where the prediction ran. */
    @Test fun recoveryOnTheLastObservation() {
        fun run(ocr: Boolean): Pair<Int, Int> {
            val t = ObjectTracker(MECHANICS.copy(ocr = ocr))
            var first = -1; var last = -1
            for (i in 0 until 55) {
                // 12 px object at 60 px/s (5 sizes/s, a car far away), unseen for 20 frames, then found where it stopped
                val o = when {
                    i < 20 -> listOf(box(40.0 + 2.0 * i, 120.0, 12.0, 12.0))
                    i < 40 -> emptyList()
                    else -> listOf(box(40.0 + 2.0 * 19, 120.0, 12.0, 12.0))
                }
                val tf = t.update(o, null, i * dtNs, 320, 240)
                tf.shown.firstOrNull { it.seen }?.let { if (first < 0) first = it.id; last = it.id }
            }
            return first to last
        }
        val (a, b) = run(true)
        assertEquals("same id with OCR", a, b)
        val (c, d) = run(false)
        println("without OCR: ids $c → $d")
        assertNotEquals("without OCR the stopped object gets a new id", c, d)
    }

    /** A blob that keeps its Phase 2 id stays with its track even when its box jumps (the motion stage linked it). */
    @Test fun phase2IdHint() {
        val t = ObjectTracker(MECHANICS)
        var tf: TrackFrame? = null
        for (i in 0 until 10) tf = t.update(listOf(box(100.0 + i, 100.0, hint = 3, prior = 5), box(200.0 - i, 100.0, hint = 4, prior = 5)), null, i * dtNs, 320, 240)
        val ids = tf!!.shown.associate { it.blobId to it.id }
        tf = t.update(listOf(box(125.0, 100.0, hint = 3, prior = 6), box(175.0, 100.0, hint = 4, prior = 6)), null, 10 * dtNs, 320, 240)
        assertEquals(ids, tf.shown.associate { it.blobId to it.id })
        assertTrue(t.stats.hintMatches >= 20)
    }
}
