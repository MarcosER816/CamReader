package com.motionscout.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-041: boxes that stay while their object is in view, and noise that never shows. Identity camera motion. */
class BlobAssociatorTest {
    private val still = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
    private val w = 320; private val h = 240

    private fun blob(cx: Double, cy: Double, size: Double, src: BlobSource = BlobSource.CHANGE, dx: Double = 0.0) =
        RawBlob(cx - size / 2, cy - size / 2, size, size, cx, cy, size * size, dx, 0.0, src)

    @Test fun tremorFlashIsNeverShown() {
        val a = BlobAssociator()
        // A change blob seen 4 frames running (hand tremor at an edge in the picture), then gone.
        repeat(4) { a.associate(listOf(blob(160.0, 120.0, 3.0)), still, w, h); assertTrue(a.confirmed.isEmpty()) }
        repeat(5) { a.associate(emptyList(), still, w, h); assertTrue(a.confirmed.isEmpty()) }
    }

    @Test fun changeBlobNeedsFiveFramesFlowThree() {
        val c = BlobAssociator()
        val shownAt = (1..6).first { i -> c.associate(listOf(blob(100.0 + i, 120.0, 3.0)), still, w, h); c.confirmed.isNotEmpty() }
        assertEquals(5, shownAt)
        val f = BlobAssociator()
        val flowAt = (1..6).first { i -> f.associate(listOf(blob(100.0 + i, 120.0, 12.0, BlobSource.FLOW, 1.0)), still, w, h); f.confirmed.isNotEmpty() }
        assertEquals(3, flowAt)
    }

    @Test fun edgeBandNeedsTenFrames() {
        val a = BlobAssociator()
        val shownAt = (1..12).first { a.associate(listOf(blob(8.0, 120.0, 3.0)), still, w, h); a.confirmed.isNotEmpty() }
        assertEquals(10, shownAt)
    }

    @Test fun boxStaysWhileObjectIsUnseenThenComesBackWithSameId() {
        val a = BlobAssociator()
        var x = 100.0
        repeat(20) { a.associate(listOf(blob(x, 120.0, 4.0)), still, w, h); x += 1.0 }
        val id = a.confirmed.single()
        // Lost for 8 frames (more than the old fixed 3): the box stays, moving on with the object.
        repeat(8) { val out = a.associate(emptyList(), still, w, h); x += 1.0; assertEquals(id, out.single().id); assertTrue(out.single().missed > 0) }
        val back = a.associate(listOf(blob(x, 120.0, 4.0)), still, w, h)
        assertEquals(listOf(id), back.map { it.id })
        assertEquals(0, back.single().missed)
    }

    @Test fun boxGoesWhenObjectLeavesThePicture() {
        val a = BlobAssociator()
        var x = 280.0
        repeat(20) { a.associate(listOf(blob(x, 120.0, 6.0, BlobSource.FLOW, 2.0)), still, w, h); x += 2.0 }
        // Unseen from here; its predicted centre crosses the right edge within a few frames and the box is dropped then.
        val left = (1..15).first { a.associate(emptyList(), still, w, h).isEmpty() }
        assertTrue("dropped after $left frames", left <= 3)
    }

    @Test fun piecesOfOneObjectKeepOneBox() {
        val a = BlobAssociator()
        repeat(6) { a.associate(listOf(blob(150.0, 120.0, 20.0, BlobSource.FLOW, 0.5)), still, w, h) }
        val id = a.confirmed.single()
        // The mask breaks into two pieces inside the object's box: still one box, same id.
        val out = a.associate(listOf(blob(144.0, 114.0, 8.0, BlobSource.FLOW, 0.5), blob(156.0, 126.0, 8.0, BlobSource.FLOW, 0.5)), still, w, h)
        assertEquals(listOf(id), out.filter { it.id in a.confirmed }.map { it.id })
        assertEquals(1, out.size)
    }

    @Test fun boxSizeDoesNotPump() {
        val a = BlobAssociator()
        val sizes = (0 until 30).map { i -> a.associate(listOf(blob(150.0, 120.0, if (i % 2 == 0) 16.0 else 24.0, BlobSource.FLOW, 0.5)), still, w, h).single().w }
        val late = sizes.drop(10)
        // Raw masks alternate 16 ↔ 24 px; the box swings less than half of that.
        assertTrue("box width ${late.min()}..${late.max()}", late.max() - late.min() < 4.0)
    }

    // D-042

    @Test fun hungarianMatchesBruteForce() {
        val rnd = java.util.Random(7)
        repeat(300) {
            val n = 1 + rnd.nextInt(5); val m = 1 + rnd.nextInt(5)
            val c = Array(n) { DoubleArray(m) { if (rnd.nextInt(4) == 0) 1e6 else rnd.nextDouble() * 2 } }
            val a = BlobAssociator.hungarian(c)
            fun total(x: IntArray) = x.withIndex().filter { it.value >= 0 }.sumOf { c[it.index][it.value] }
            // Brute force over all injective assignments of min(n, m) pairs.
            var best = Double.MAX_VALUE
            fun rec(i: Int, used: Int, sum: Double, left: Int) {
                if (i == n) { if (left == 0) best = minOf(best, sum); return }
                if (n - i > left) rec(i + 1, used, sum, left) // row i unassigned (only while rows outnumber what is left)
                for (j in 0 until m) if (used and (1 shl j) == 0) rec(i + 1, used or (1 shl j), sum + c[i][j], left - 1)
            }
            rec(0, 0, 0.0, minOf(n, m))
            assertEquals(best, total(a), 1e-6)
            assertEquals(minOf(n, m), a.count { it >= 0 })
            assertEquals(a.filter { it >= 0 }.size, a.filter { it >= 0 }.toSet().size)
        }
    }

    @Test fun newTrackSurvivesAShortGap() {
        // With gaps allowed (off by default): seen, seen, missed, seen, seen, seen: one track (M-of-N), shown at its 5th sighting.
        val a = BlobAssociator(MotionConfig(tentativeMaxMissed = 2))
        val seen = listOf(true, true, false, true, true, true)
        var shownAt = -1; val ids = HashSet<Int>()
        for ((k, s) in seen.withIndex()) {
            val out = a.associate(if (s) listOf(blob(100.0 + k, 120.0, 3.0)) else emptyList(), still, w, h)
            ids += out.map { it.id }
            if (shownAt < 0 && a.confirmed.isNotEmpty()) shownAt = k
        }
        assertEquals(1, ids.size)
        assertEquals(5, shownAt)
        // The old tracker started again after the gap and had not shown it yet.
        val old = BlobAssociator(MotionConfig().d041Tracker())
        for ((k, s) in seen.withIndex()) old.associate(if (s) listOf(blob(100.0 + k, 120.0, 3.0)) else emptyList(), still, w, h)
        assertTrue(old.confirmed.isEmpty())
    }

    @Test fun speedAfterAGapIsMeasuredFromTheLastSighting() {
        val a = BlobAssociator()
        var x = 100.0
        repeat(10) { a.associate(listOf(blob(x, 120.0, 4.0)), still, w, h); x += 2.0 }
        repeat(3) { a.associate(emptyList(), still, w, h); x += 2.0 } // kept boxes drift with a fading guess
        val back = a.associate(listOf(blob(x, 120.0, 4.0)), still, w, h).single()
        // 2 px/frame all along: the new estimate stays near 2 (the old formula gave ~1.3 here).
        assertEquals(2.0, back.flowDx, 0.3)
    }

    @Test fun weakBlobContinuesAShownTrackButStartsNone() {
        val a = BlobAssociator(WEAK)
        var x = 100.0
        repeat(10) { a.associate(listOf(blob(x, 120.0, 3.0)), still, w, h); x += 1.0 }
        val id = a.confirmed.single()
        // Now beside a flow object moving 3 px/frame the other way: the engine marks the blob weak.
        repeat(10) {
            val out = a.associate(listOf(blob(x, 120.0, 3.0).weakened(-3.0, 0.0)), still, w, h)
            assertEquals(0, out.single { it.id == id }.missed); x += 1.0
        }
        // A weak blob alone never makes a track.
        val b = BlobAssociator(WEAK)
        repeat(10) { b.associate(listOf(blob(200.0, 120.0, 3.0).weakened(Double.NaN, Double.NaN)), still, w, h) }
        assertTrue(b.confirmed.isEmpty())
    }

    @Test fun weakTrailOfTheSameObjectDoesNotKeepAnOldBox() {
        val a = BlobAssociator(WEAK)
        var x = 100.0
        repeat(10) { a.associate(listOf(blob(x, 120.0, 3.0)), still, w, h); x += 1.0 }
        // The same object now shows as a flow blob (1 px/frame, like the track); its change trail is weak with that motion.
        var out = emptyList<Blob>()
        repeat(4) {
            out = a.associate(listOf(blob(x, 120.0, 14.0, BlobSource.FLOW, 1.0), blob(x - 3, 120.0, 3.0).weakened(1.0, 0.0)), still, w, h); x += 1.0
        }
        assertEquals("one box: ${out.map { "${it.id} ${it.source} m${it.missed}" }}", 1, out.count { it.id in a.confirmed })
    }

    @Test fun trackSeenSeldomIsDropped() {
        // Shown after 10 sightings, then seen only every third frame (noise a kept box keeps catching): dropped.
        val a = BlobAssociator()
        repeat(10) { a.associate(listOf(blob(150.0, 120.0, 3.0)), still, w, h) }
        val id = a.confirmed.single()
        var alive = 0
        for (k in 0 until 40) {
            a.associate(if (k % 3 == 0) listOf(blob(150.0, 120.0, 3.0)) else emptyList(), still, w, h)
            if (id in a.confirmed) alive = k
        }
        assertTrue("dropped after $alive frames", alive < 20)
        // The tracker of v0.2.7 kept it all along.
        val old = BlobAssociator(MotionConfig().d041Tracker())
        repeat(10) { old.associate(listOf(blob(150.0, 120.0, 3.0)), still, w, h) }
        val oldId = old.confirmed.single()
        for (k in 0 until 40) old.associate(if (k % 3 == 0) listOf(blob(150.0, 120.0, 3.0)) else emptyList(), still, w, h)
        assertTrue(oldId in old.confirmed)
    }

    private companion object { val WEAK = MotionConfig(weakBlobs = true) } // off by default (D-042)
}
