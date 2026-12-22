package com.motionscout.detect

import com.motionscout.motion.Blob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3 proof: fusion rules (D-044) on hand-made blobs and detections (work px). */
class ClassFusionTest {
    private fun blob(id: Int, x: Double, y: Double, w: Double = 20.0, h: Double = 30.0) =
        Blob(id, x, y, w, h, x + w / 2, y + h / 2, w * h, 1.0, 0.0, null, 5)

    private fun det(cls: String, score: Float, x0: Double, y0: Double, x1: Double, y1: Double) =
        ObjectDet(cls, Taxonomy.map(cls)!!, score, x0, y0, x1, y1, DetectModel.COCO)

    private val all = doubleArrayOf(0.0, 0.0, 320.0, 240.0)

    @Test fun staticDetectionWithoutBlobIsIgnored() {
        val f = ClassFusion()
        val moving = blob(1, 10.0, 10.0)
        repeat(20) { f.onFrame(listOf(moving)) }
        // A parked car far from the only moving blob: no track gets it, it is counted as ignored.
        val o = f.onDetections(listOf(moving), listOf(det("car", 0.9f, 200.0, 150.0, 260.0, 190.0)), all, 320.0, 240.0)
        assertEquals(1, o.ignoredDetections); assertEquals(0, o.matchedBlobs); assertEquals(1, o.unmatchedBlobs)
        assertTrue(f.label(1)?.cls != AppClass.CAR)
        // No blob at all: nothing is created for the parked car.
        val g = ClassFusion()
        g.onFrame(emptyList())
        assertEquals(1, g.onDetections(emptyList(), listOf(det("car", 0.9f, 200.0, 150.0, 260.0, 190.0)), all, 320.0, 240.0).ignoredDetections)
        assertNull(g.label(0))
    }

    @Test fun blobWithoutDetectionIsUnknownAfterKFrames() {
        val cfg = FusionConfig()
        val f = ClassFusion(cfg)
        val b = blob(7, 50.0, 60.0)
        var unknownAt = -1
        for (frame in 1..40) {
            f.onFrame(listOf(b))
            if (frame % 3 == 0) f.onDetections(listOf(b), emptyList(), all, 320.0, 240.0) // detector every 3 frames, never matches
            val l = f.label(7)
            if (frame < cfg.unknownAfterFrames) assertNull("frame $frame: too early to call it unknown", l)
            if (l?.cls == AppClass.UNKNOWN && unknownAt < 0) unknownAt = frame
        }
        println("blob with no detection: unknown from frame $unknownAt (K = ${cfg.unknownAfterFrames})")
        assertEquals(cfg.unknownAfterFrames, unknownAt)
        assertEquals(AppClass.UNKNOWN, f.label(7)!!.cls) // still tracked: it stays, as unknown
    }

    @Test fun slowDetectorDoesNotMakeEverythingUnknown() {
        val f = ClassFusion()
        val b = blob(3, 50.0, 60.0)
        repeat(30) { f.onFrame(listOf(b)) }
        f.onDetections(listOf(b), emptyList(), all, 320.0, 240.0) // only one pass looked at it
        assertNull(f.label(3))
        f.onDetections(listOf(b), emptyList(), all, 320.0, 240.0)
        assertEquals(AppClass.UNKNOWN, f.label(3)!!.cls)
    }

    @Test fun blobOutsideACropIsNotJudged() {
        val f = ClassFusion()
        val b = blob(4, 250.0, 200.0)
        repeat(30) { f.onFrame(listOf(b)) }
        repeat(5) { f.onDetections(listOf(b), emptyList(), doubleArrayOf(0.0, 0.0, 100.0, 100.0), 320.0, 240.0) }
        // D-062: nor one the crop shows a part of; one that sticks out of the picture itself is judged
        repeat(5) { f.onDetections(listOf(b), emptyList(), doubleArrayOf(0.0, 0.0, b.x + b.w - 2, 240.0), 320.0, 240.0) }
        assertNull(f.label(4))
    }

    @Test fun overlappingDetectionLabelsTheTrack() {
        val f = ClassFusion()
        val b = blob(2, 100.0, 100.0, 40.0, 30.0)
        f.onFrame(listOf(b))
        f.onDetections(listOf(b), listOf(det("car", 0.8f, 98.0, 102.0, 142.0, 128.0), det("person", 0.9f, 10.0, 10.0, 30.0, 60.0)), all, 320.0, 240.0)
        val l = f.label(2)!!
        assertEquals(AppClass.CAR, l.cls); assertEquals("car", l.rawLabel); assertEquals(0, l.framesSinceMatch)
        assertEquals("the detector's confidence of the match (review D-053)", 0.8, l.detScore!!, 1e-6)
        // A moving arm inside a person's box is that person; noise much smaller than a parked car's box is not the car.
        val arm = blob(5, 20.0, 30.0, 6.0, 10.0)
        val g = ClassFusion()
        g.onFrame(listOf(arm))
        g.onDetections(listOf(arm), listOf(det("person", 0.9f, 10.0, 10.0, 40.0, 80.0)), all, 320.0, 240.0)
        assertEquals(AppClass.PERSON, g.label(5)!!.cls)
        val speck = blob(6, 120.0, 120.0, 2.0, 2.0)
        assertEquals(0.0, g.matchQuality(speck, det("car", 0.9f, 100.0, 100.0, 180.0, 150.0)), 0.0)
    }

    @Test fun regionReweightsSuspiciousClasses() {
        val f = ClassFusion()
        val b = blob(8, 100.0, 20.0, 20.0, 10.0)
        f.onFrame(listOf(b))
        f.onDetections(listOf(b), listOf(det("car", 0.9f, 100.0, 20.0, 120.0, 30.0)), all, 320.0, 240.0)
        assertEquals(AppClass.CAR, f.label(8)!!.cls)
        f.setRegion(8, Region.SKY) // a "car" in the sky
        val l = f.label(8)!!
        assertEquals(AppClass.OTHER, l.cls); assertEquals(Region.SKY, l.region)
        assertEquals(0.9 * Taxonomy.OUT_OF_REGION_WEIGHT, l.evidence, 1e-6)
        // In the sky a bird beats the down-weighted car at once.
        f.onFrame(listOf(b))
        f.onDetections(listOf(b), listOf(det("bird", 0.6f, 100.0, 20.0, 120.0, 30.0)), all, 320.0, 240.0)
        assertEquals(AppClass.BIRD, f.label(8)!!.cls)
    }

    @Test fun labelIsStableThenFadesToUnknown() {
        val cfg = FusionConfig()
        val f = ClassFusion(cfg)
        val b = blob(9, 100.0, 100.0, 30.0, 40.0)
        val person = det("person", 0.8f, 100.0, 100.0, 130.0, 140.0)
        val dog = det("dog", 0.5f, 100.0, 100.0, 130.0, 140.0)
        for (i in 1..30) { f.onFrame(listOf(b)); if (i % 3 == 0) f.onDetections(listOf(b), listOf(person), all, 320.0, 240.0) }
        assertEquals(AppClass.PERSON, f.label(9)!!.cls)
        // One weaker, different class in between does not flip the label (hysteresis).
        f.onFrame(listOf(b)); f.onDetections(listOf(b), listOf(dog), all, 320.0, 240.0)
        assertEquals(AppClass.PERSON, f.label(9)!!.cls)
        // Missed detections (blur): the label is held for holdFrames, then the mover is unknown.
        var lastPerson = 0
        for (i in 1..60) {
            f.onFrame(listOf(b)); if (i % 3 == 0) f.onDetections(listOf(b), emptyList(), all, 320.0, 240.0)
            if (f.label(9)!!.cls == AppClass.PERSON) lastPerson = i
        }
        println("label held for $lastPerson frames after the last match (holdFrames ${cfg.holdFrames})")
        assertEquals(cfg.holdFrames, lastPerson) // counted from the dog pass, which also matched the blob
        assertEquals(AppClass.UNKNOWN, f.label(9)!!.cls)
    }

    @Test fun endedTracksAreForgotten() {
        val f = ClassFusion()
        f.onFrame(listOf(blob(1, 0.0, 0.0)))
        repeat(100) { f.onFrame(emptyList()) }
        assertTrue(!f.knows(1))
    }
}
