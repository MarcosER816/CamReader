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

    /** D-062: a small object the detector already follows needs no crop to learn what it is; a small region that moves does. */
    @Test fun followedObjectsNeedNoCrop() {
        fun crops(source: com.motionscout.motion.BlobSource): Int { val s = DetectScheduler(); return (1..60).count { f -> next(s, f, listOf(blob(1, 100.0, 50.0, 10.0, 8.0).copy(source = source)))!!.kind == DetectJob.Kind.CROP } }
        assertEquals(0, crops(com.motionscout.motion.BlobSource.HELD)); assertTrue(crops(com.motionscout.motion.BlobSource.FLOW) >= 3)
    }

    /** D-061: full passes with the full-size detector on the whole upright 3:4 picture; other shapes, and the crops, stay at 640 px. */
    @Test fun fullSizeDetectorForUprightPictures() {
        val s = DetectScheduler(slow.copy(fullRes = true))
        val j = next(s, 1, emptyList())!!
        assertEquals(DetectJob.Kind.FULL, j.kind); assertEquals(listOf(DetectModel.COCO_FULL), j.models)
        val v = j.view!!
        assertEquals(960, v.size); assertEquals(1280, v.sizeH); assertEquals(0, v.letterbox.padX); assertEquals(0, v.letterbox.padY)
        // a frame point there and back: portrait, one model pixel per camera pixel
        val m = v.toModel(400.0, 300.0); val b = v.toFrame(m[0], m[1])
        assertEquals(400.0, b[0], 1e-6); assertEquals(300.0, b[1], 1e-6); assertEquals(1f, v.letterbox.scale, 1e-6f)
        // 10×8 work px = 40 frame px: still a crop; 20×18 = 80 px is big enough for the full-size detector
        val small = next(s, 2, listOf(blob(1, 100.0, 50.0, 10.0, 8.0)))!!
        assertEquals(DetectJob.Kind.CROP, small.kind); assertEquals(listOf(DetectModel.COCO, DetectModel.OPEN_VOCAB), small.models); assertEquals(640, small.view!!.sizeH)
        assertEquals(DetectJob.Kind.FULL, next(s, 3, listOf(blob(2, 100.0, 50.0, 20.0, 18.0)))!!.kind)
        // a landscape or 16:9 picture would be half bars: the 640 px detector
        assertEquals(listOf(DetectModel.COCO), DetectScheduler(slow.copy(fullRes = true)).next(1, emptyList(), 1280, 960, 0, 4.0) { null }!!.models)
        assertEquals(listOf(DetectModel.COCO), DetectScheduler(slow.copy(fullRes = true)).next(1, emptyList(), 1280, 720, 90, 4.0) { null }!!.models)
    }

    /** D-061: the full-size detector stays only where it is fast enough, and only on the GPU or NPU. */
    /** D-061: the two detectors take turns only while something big is around; without, the small one just looks for it now and then. */
    @Test fun smallDetectorTakesTurnsWhileSomethingBigIsNear() {
        val s = DetectScheduler(SchedulerConfig(fullRes = true)); var f = 0
        fun small(n: Int) = (1..n).count { next(s, ++f, emptyList())!!.models.first() == DetectModel.COCO }
        assertEquals(3, small(30))
        s.found(0.3); assertEquals(1, small(10)) // not big
        s.found(0.6); assertEquals(5, small(10))
        assertEquals(2, small(20)) // gone for 10 passes: back to looking now and then
        val j = DetectScheduler(SchedulerConfig(fullRes = true)).let { q -> q.found(0.6); (1..2).map { next(q, it, emptyList())!! } }
        assertEquals(DetectModel.COCO_FULL, j[0].models.first()); assertEquals(0.5, j[0].maxSide, 0.0); assertEquals(0.0, j[0].minSide, 0.0)
        assertEquals(DetectModel.COCO, j[1].models.first()); assertEquals(1.0, j[1].maxSide, 0.0); assertEquals(0.1, j[1].minSide, 0.0)
    }

    @Test fun fullSizeDetectorIsGivenUpWhenTooSlow() {
        fun after(backend: String, ms: (Int) -> Double) = FullResPolicy().also { p -> repeat(40) { p.onPass(ms(it), backend) } }
        val fast = after("GPU") { if (it < 3) 900.0 else 70.0 + it % 5 }
        assertTrue(fast.note, fast.on) // the slow first passes (compiling) do not count
        val slowOne = after("GPU") { 130.0 }
        assertTrue(slowOne.note, !slowOne.on && "130 ms" in slowOne.note)
        val spikes = after("GPU") { if (it % 4 == 0) 200.0 else 75.0 }
        assertTrue(spikes.note, spikes.on)
        val cpu = after("CPU (failed: GPU: no memory)") { 40.0 }
        assertTrue(cpu.note, !cpu.on)
        assertTrue("a replay's times are not the phone's", after("replay") { 500.0 }.on)
        // too slow: tried again after a pause, the next time after twice as long; no GPU: not by itself
        assertTrue(!slowOne.onAt(29_000_000_000L)); assertTrue(slowOne.onAt(31_000_000_000L))
        repeat(40) { slowOne.onPass(130.0, "GPU", 31_000_000_000L) }
        assertTrue(!slowOne.onAt(90_000_000_000L)); assertTrue(slowOne.onAt(92_000_000_000L)); assertTrue(!cpu.onAt(Long.MAX_VALUE))
        repeat(40) { slowOne.onPass(130.0, "GPU", 92_000_000_000L) }
        slowOne.reset(); assertTrue(slowOne.on)
        println("full-size detector: ${fast.note} → on; ${slowOne.note}; spikes ${spikes.note} → on; ${cpu.note}")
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
