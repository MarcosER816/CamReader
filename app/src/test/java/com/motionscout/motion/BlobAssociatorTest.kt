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
}
