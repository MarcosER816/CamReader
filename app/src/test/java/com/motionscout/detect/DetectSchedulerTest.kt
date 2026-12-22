package com.motionscout.detect

import com.motionscout.motion.Blob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3: when and where the detectors run (D-044). Frame 1280×960, work 320×240 (scale 4), portrait (90°). */
class DetectSchedulerTest {
    private fun blob(id: Int, x: Double, y: Double, w: Double, h: Double, missed: Int = 0) =
        Blob(id, x, y, w, h, x + w / 2, y + h / 2, w * h, 1.0, 0.0, null, 5, missed)

    private fun next(s: DetectScheduler, frame: Int, blobs: List<Blob>, label: (Int) -> TrackLabel? = { null }) =
        s.next(frame, blobs, 1280, 960, 90, 4.0, label)

    /** The rates of Phase 3 (a full pass every 3rd frame), at which the order of the jobs is easy to read. */
    private val slow = SchedulerConfig(everyFrames = 3, openVocabEveryPasses = 2, minCropGapFrames = 1)

    /** D-059: the objects are followed by the full passes: one on every free frame; a crop at most every 10th, also for one that stays unknown. */
    @Test fun shippedRatesFollowEveryFrameWithRoomForCrops() {
        val s = DetectScheduler()
        val small = blob(1, 100.0, 50.0, 10.0, 8.0)
        val unknown = TrackLabel(AppClass.UNKNOWN, 0.0, Region.SKY, null, null)
        val kinds = (1..60).map { f -> next(s, f, listOf(small)) { unknown }?.kind }
        println("shipped rates, one unknown small region, frames 1..60: ${kinds.joinToString("") { it?.name?.take(1) ?: "-" }}")
        assertTrue(kinds.none { it == null })
        val crops = kinds.indices.filter { kinds[it] == DetectJob.Kind.CROP }
        assertTrue("$crops", crops.size in 3..6 && crops.zipWithNext().all { (a, b) -> b - a >= SchedulerConfig().minCropGapFrames })
        assertTrue(kinds.count { it == DetectJob.Kind.FULL } >= 54)
    }

    @Test fun fullPassEveryThirdFrameAndSceneAt2Hz() {
        val s = DetectScheduler(slow)
        val kinds = (1..30).map { f -> next(s, f, emptyList())?.let { "${it.kind}${if (it.sceneView != null) "+scene" else ""}" } ?: "-" }
        println("no blobs, frames 1..30: $kinds")
        assertEquals("FULL+scene", kinds[0])
        assertEquals(10, kinds.count { it.startsWith("FULL") })
        assertEquals(2, kinds.count { it.contains("scene") }) // every 15 frames, riding on the job then due
        assertEquals(listOf("-", "-", "FULL"), kinds.subList(1, 4))
    }

    @Test fun newSmallBlobGetsACropAtOnceAndANewLargeOneAFullPass() {
        val s = DetectScheduler(slow)
        next(s, 1, emptyList())
        // 10×8 work px = 40×32 frame px: small → crop of 320 px around it, both detectors.
        val small = blob(1, 100.0, 50.0, 10.0, 8.0)
        val j = next(s, 2, listOf(small))!!
        assertEquals(DetectJob.Kind.CROP, j.kind); assertEquals(1, j.focusId)
        assertEquals(listOf(DetectModel.COCO, DetectModel.OPEN_VOCAB), j.models)
        val v = j.view!!
        assertEquals(320, v.cropW); assertTrue(v.cropX <= 420 && v.cropX + 320 >= 440 && v.cropY <= 200 && v.cropY + 320 >= 232)
        // A new large blob (60×50 work px = 240×200 frame px) right after: a full pass, not a crop.
        val large = blob(2, 150.0, 100.0, 60.0, 50.0)
        assertEquals(DetectJob.Kind.FULL, next(s, 3, listOf(small, large))!!.kind)
        // Both are known now: nothing until the next full pass is due.
        assertNull(next(s, 4, listOf(small, large)))
        assertNull(next(s, 5, listOf(small, large)))
        assertEquals(DetectJob.Kind.FULL, next(s, 6, listOf(small, large))!!.kind)
    }

    @Test fun unlabelledSmallTrackIsRevisited() {
        val s = DetectScheduler(slow)
        val small = blob(1, 100.0, 50.0, 10.0, 8.0)
        val unknown = TrackLabel(AppClass.UNKNOWN, 0.0, Region.SKY, null, null)
        val crops = (1..40).mapNotNull { f -> next(s, f, listOf(small)) { unknown }?.takeIf { it.kind == DetectJob.Kind.CROP }?.let { f } }
        println("crops of an unknown small track at frames $crops")
        assertEquals(1, crops.first())
        assertTrue(crops.zipWithNext().all { (a, b) -> b - a >= SchedulerConfig().cropRevisitFrames })
        assertTrue(crops.size >= 2)
        // A labelled one is not revisited.
        val t = DetectScheduler(slow)
        val car = TrackLabel(AppClass.CAR, 1.0, Region.GROUND, "car", 0)
        assertEquals(1, (1..40).count { f -> next(t, f, listOf(small)) { car }?.kind == DetectJob.Kind.CROP })
    }

    @Test fun openVocabularyOnlyWhenSomethingNeedsIt() {
        val s = DetectScheduler(slow)
        val big = blob(1, 100.0, 100.0, 60.0, 50.0)
        val car = TrackLabel(AppClass.CAR, 1.0, Region.GROUND, "car", 0)
        val withCar = (1..30).mapNotNull { f -> next(s, f, listOf(big)) { car } }.filter { it.kind == DetectJob.Kind.FULL }
        assertTrue(withCar.all { it.models == listOf(DetectModel.COCO) })
        val t = DetectScheduler(slow)
        val sky = TrackLabel(AppClass.BIRD, 1.0, Region.SKY, "bird", 0)
        val withSky = (1..30).mapNotNull { f -> next(t, f, listOf(big)) { sky } }.filter { it.kind == DetectJob.Kind.FULL }
        assertEquals(withSky.size / 2, withSky.count { DetectModel.OPEN_VOCAB in it.models }) // every second full pass
    }

    @Test fun keptBoxesDoNotTriggerJobs() {
        val s = DetectScheduler(slow)
        next(s, 1, emptyList())
        assertNull(next(s, 2, listOf(blob(5, 100.0, 50.0, 10.0, 8.0, missed = 2))))
        assertNotNull(next(s, 4, emptyList()))
    }
}
