package com.motionscout.gallery

import com.motionscout.detect.AppClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Phase 7 proof (MASTER_PROMPT: "unit tests with synthetic embeddings"), D-050. Embeddings are random unit vectors:
 * one object's crops are its vector + noise (cosine of the averaged crops ≈ 0.9, as the real model gives for one car,
 * models/embed_study.py), another object is an independent vector (cosine ≈ 0).
 */
class SeenGalleryTest {
    private val w = 320; private val h = 240
    private val sec = 1_000_000_000L
    private val rnd = Random(50)
    private val dim = 256

    private fun unit(): FloatArray = Vec.normalized(FloatArray(dim) { rnd.nextGaussian().toFloat() })
    /** A crop of the object [base]: its vector plus noise (≈ 0.9 cosine to the base; two such crops ≈ 0.8). */
    private fun crop(base: FloatArray, noise: Double = 0.03): FloatArray = Vec.normalized(FloatArray(dim) { (base[it] + noise * rnd.nextGaussian()).toFloat() })

    private class Clock(var ms: Long = 1_000_000L) { fun now() = ms }

    private fun track(id: Int, cls: AppClass, cx: Double, cy: Double, vx: Double = 0.0, vy: Double = 0.0, size: Double = 20.0, seen: Boolean = true) =
        GalleryTrack(id, cls, cx - size / 2, cy - size / 2, size, size, vx, vy, seen)

    /** Feeds [t] for [frames] frames from [t0] (30 fps), embedding its crops inline; returns the last time. */
    private fun show(g: SeenGallery, t: GalleryTrack, base: FloatArray, t0: Long, frames: Int = 12, camera: DoubleArray? = IDENT, others: List<GalleryTrack> = emptyList()): Long {
        var ts = t0
        for (i in 0 until frames) {
            ts = t0 + i * sec / 30
            val want = g.onFrame(listOf(t) + others, camera, false, w, h, ts, ts / (sec / 30))
            for (x in want) if (x.id == t.id) g.addEmbedding(x, crop(base), w, ts, ts / (sec / 30))
        }
        return ts
    }

    /** Captures [t] (with its crops seen first), then lets it leave (no tracks for [gapFrames] frames). */
    private fun captureAndLeave(g: SeenGallery, t: GalleryTrack, base: FloatArray, t0: Long, gapFrames: Int = 30, camera: DoubleArray? = IDENT): Long {
        val ts = show(g, t, base, t0)
        g.onCaptured(t, w, ts)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(t.id))
        var now = ts
        for (i in 1..gapFrames) { now = ts + i * sec / 30; g.onFrame(emptyList(), camera, false, w, h, now, now / (sec / 30)) }
        return now
    }

    @Test fun sameObjectReEnteringIsMatched() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        // leaves at the right edge moving right, comes back 1 s later at the same edge
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 300.0, 120.0, vx = 40.0), a, 0L)
        val back = track(2, AppClass.PERSON, 305.0, 122.0, vx = -40.0)
        assertEquals("nothing known yet: wait", DedupStatus.PENDING, g.status(2))
        show(g, back, a, t + sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
        val s = g.summary()
        assertEquals(1L, s.matched); assertEquals(1, s.entries)
        println("same object: best cosines ${s.bestCosines}")
    }

    @Test fun differentObjectOfTheSameClassIsNotMatched() {
        val g = SeenGallery(GalleryConfig())
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 300.0, 120.0, vx = 40.0), unit(), 0L)
        show(g, track(2, AppClass.PERSON, 305.0, 122.0, vx = -40.0), unit(), t + sec / 30)
        assertEquals(DedupStatus.NEW, g.status(2))
        assertEquals(setOf("appearance"), g.summary().refused.keys)
    }

    @Test fun impossibleJumpIsNotMatched() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        // last seen at the right edge, 0.2 s later the "same" appearance at the left edge: 0.9 frame widths in 0.2 s
        val t = captureAndLeave(g, track(1, AppClass.CAR, 300.0, 120.0, vx = 40.0), a, 0L, gapFrames = 6)
        show(g, track(2, AppClass.CAR, 15.0, 120.0, vx = 40.0), a, t + sec / 30)
        assertEquals(DedupStatus.NEW, g.status(2))
        assertEquals(setOf("position"), g.summary().refused.keys)
    }

    @Test fun theSameJumpLaterIsPlausible() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        // 3 s out of view: anywhere in the frame is reachable (0.1 + 0.5 · 3 > 1 frame width)
        val t = captureAndLeave(g, track(1, AppClass.CAR, 300.0, 120.0, vx = 40.0), a, 0L, gapFrames = 90)
        show(g, track(2, AppClass.CAR, 15.0, 120.0, vx = 40.0), a, t + sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
    }

    @Test fun anotherFamilyIsNotMatchedButANeighbouringClassIs() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.CAR, 160.0, 120.0), a, 0L)
        // the same appearance called a dog: another family, never the captured car
        show(g, track(2, AppClass.DOG, 160.0, 120.0), a, t + sec / 30)
        assertEquals(DedupStatus.NEW, g.status(2))
        // called a truck: the vehicle family, matched
        show(g, track(3, AppClass.TRUCK, 160.0, 120.0), a, t + 20 * sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(3))
    }

    @Test fun twoLookalikesInViewAtOnceAreTwoObjects() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        val t1 = track(1, AppClass.PERSON, 100.0, 120.0)
        val ts = show(g, t1, a, 0L)
        g.onCaptured(t1, w, ts)
        // track 1 is still in view: a second track with a similar look is another person
        show(g, track(2, AppClass.PERSON, 200.0, 120.0), a, ts + sec / 30, others = listOf(t1))
        assertEquals(DedupStatus.NEW, g.status(2))
        assertEquals(setOf("in view"), g.summary().refused.keys)
    }

    @Test fun recaptureAfterNMinutes() {
        val clock = Clock()
        val g = SeenGallery(GalleryConfig(recaptureAfterMin = 5), wallMs = clock::now)
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 160.0, 120.0), a, 0L)
        show(g, track(2, AppClass.PERSON, 160.0, 120.0), a, t + sec / 30)
        assertEquals("1 s later: still captured", DedupStatus.CAPTURED_BEFORE, g.status(2))
        clock.ms += 5 * 60_000L
        assertEquals("5 min later: allowed again", DedupStatus.NEW, g.status(2))
        // default (off): never within the session
        g.cfg = g.cfg.copy(recaptureAfterMin = null)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
        // a re-capture replaces the entry (one per object)
        g.cfg = g.cfg.copy(recaptureAfterMin = 5)
        g.onCaptured(track(2, AppClass.PERSON, 160.0, 120.0), w, t + sec)
        assertEquals(1, g.entries().size)
        assertEquals("captured again just now", DedupStatus.CAPTURED_BEFORE, g.status(2))
    }

    @Test fun entriesFollowTheCameraWhileOutOfView() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        // captured at x = 160 still, then the camera pans: the scene moves 4 px left per frame for 30 frames (−120 px)
        val pan = doubleArrayOf(1.0, 0.0, -4.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 160.0, 120.0), a, 0L, gapFrames = 30, camera = pan)
        assertEquals("the entry moved with the scene", 40.0 / w, g.entries().single().cx, 1e-9)
        // reappears where the pan put it (x = 40), 1 s later: matched; the stale place (160) would also pass the 1 s
        // gate (0.1 + 0.5 = 0.6 frame widths), so check the gate itself on a short gap
        val e = g.entries().single()
        val q = SeenGallery.Query(ClassFamily.PERSON, a, 40.0 / w, 120.0 / w, e.lastTimeNs + sec / 10)
        val stale = SeenGallery.Query(ClassFamily.PERSON, a, 160.0 / w, 120.0 / w, e.lastTimeNs + sec / 10)
        assertTrue(g.plausible(e, q)); assertFalse(g.plausible(e, stale))
        show(g, track(2, AppClass.PERSON, 40.0, 120.0), a, t + sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
    }

    @Test fun aBrokenCameraChainLeavesAppearanceToDecide() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 300.0, 120.0), a, 0L, gapFrames = 3)
        g.onFrame(emptyList(), null, true, w, h, t + sec / 30, 999) // tracking restarted (no bridge)
        assertFalse(g.entries().single().positionKnown)
        // a jump that would be impossible with a known position is accepted on appearance
        show(g, track(2, AppClass.PERSON, 12.0, 120.0), a, t + 2 * sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
    }

    @Test fun statusIsNewWhenThereIsNothingToCompare() {
        val g = SeenGallery(GalleryConfig())
        g.onFrame(listOf(track(1, AppClass.PERSON, 160.0, 120.0)), IDENT, false, w, h, 0L, 0L)
        assertEquals(DedupStatus.NEW, g.status(1))
        // a captured car does not make a person wait
        val t = captureAndLeave(g, track(5, AppClass.CAR, 100.0, 100.0), unit(), sec)
        g.onFrame(listOf(track(6, AppClass.PERSON, 160.0, 120.0)), IDENT, false, w, h, t + sec / 30, 500)
        assertEquals(DedupStatus.NEW, g.status(6))
        g.onFrame(listOf(track(7, AppClass.CAR, 160.0, 120.0)), IDENT, false, w, h, t + 2 * sec / 30, 501)
        assertEquals(DedupStatus.PENDING, g.status(7))
    }

    @Test fun storeKeepsTheSessionAcrossARestartAndResetClearsIt() {
        val store = MemoryStore()
        val g = SeenGallery(GalleryConfig(), store, session = 7L)
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.PERSON, 160.0, 120.0), a, 0L)
        g.onSaved(1, "20261221_101010_000_person_1")
        // app restart: a new gallery on the same store and session
        val g2 = SeenGallery(GalleryConfig(), store, session = 7L).also { it.load() }
        val e = g2.entries().single()
        assertEquals("20261221_101010_000_person_1", e.capturedFile)
        assertFalse("positions do not line up after a restart", e.positionKnown)
        assertArrayEquals(g.entries().single().embedding, e.embedding, 0f)
        // review: the new process hands out track id 1 again, to another person; the stored entry must not take it
        show(g2, track(1, AppClass.PERSON, 200.0, 100.0), unit(), t + sec)
        assertEquals("an old id is not the old object", DedupStatus.NEW, g2.status(1))
        show(g2, track(9, AppClass.PERSON, 20.0, 20.0), a, t + 2 * sec)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g2.status(9))
        g2.reset(8L)
        assertTrue(g2.entries().isEmpty()); assertTrue(store.load(7L).isEmpty())
        assertEquals(8L, g2.session)
    }

    /** Review pass: a track without a class family yet is checked once it has one (the check is not used up). */
    @Test fun aTrackIsCheckedOnceItsClassIsKnown() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.CAR, 300.0, 120.0, vx = 40.0), a, 0L)
        val before = g.summary().checks // the captured car's own checks (at 3 and 5 crops)
        val noClass = GalleryTrack(2, null, 295.0, 112.0, 20.0, 20.0, -40.0, 0.0, true)
        val t2 = show(g, noClass, a, t + sec / 30, frames = 8)
        assertEquals("no family: no check yet", before, g.summary().checks)
        show(g, track(2, AppClass.CAR, 300.0, 120.0, vx = -40.0), a, t2 + sec / 30, frames = 4)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
    }

    /**
     * Review (D-053): unknown movers are captured, so they are deduplicated too: an unknown mover that leaves and comes
     * back is matched with its entry (family UNKNOWN); a known class is not matched with an unknown entry, and a track
     * that had a known family keeps it when its label turns unknown.
     */
    @Test fun unknownMoversAreDeduplicatedAmongThemselves() {
        val g = SeenGallery(GalleryConfig())
        val a = unit()
        val t = captureAndLeave(g, track(1, AppClass.UNKNOWN, 300.0, 120.0, vx = 40.0), a, 0L)
        assertEquals(ClassFamily.UNKNOWN, g.entries().single().family)
        assertEquals(AppClass.UNKNOWN, g.entries().single().cls)
        val t2 = show(g, track(2, AppClass.UNKNOWN, 305.0, 122.0, vx = -40.0), a, t + sec / 30)
        assertEquals(DedupStatus.CAPTURED_BEFORE, g.status(2))
        // the same appearance called a person: another family, not the unknown entry
        show(g, track(3, AppClass.PERSON, 160.0, 120.0), a, t2 + 60 * sec / 30)
        assertEquals(DedupStatus.NEW, g.status(3))
        // a car whose label turns unknown (detections lost) stays a vehicle
        val g2 = SeenGallery(GalleryConfig())
        val c = unit()
        val t3 = captureAndLeave(g2, track(1, AppClass.CAR, 300.0, 120.0, vx = 40.0), c, 0L)
        val t4 = show(g2, track(2, AppClass.CAR, 305.0, 122.0, vx = -40.0), unit(), t3 + sec / 30, frames = 2)
        show(g2, track(2, AppClass.UNKNOWN, 305.0, 122.0, vx = -40.0), c, t4 + sec / 30)
        g2.onCaptured(track(2, AppClass.UNKNOWN, 305.0, 122.0), w, t4 + sec)
        assertEquals(ClassFamily.VEHICLE, g2.entries().last().family)
    }

    /** Review pass: an entry of another embedding size (another model) is skipped, not a crash on the embed thread. */
    @Test fun anEntryOfAnotherSizeIsSkipped() {
        val store = MemoryStore()
        val g0 = SeenGallery(GalleryConfig(), store, session = 3L)
        g0.onCaptured(track(1, AppClass.CAR, 100.0, 100.0), w, 0L)
        store.rows.values.single().embedding = FloatArray(8) { 0.5f }
        val g = SeenGallery(GalleryConfig(), store, session = 3L).also { it.load() }
        show(g, track(5, AppClass.CAR, 100.0, 100.0), unit(), sec)
        assertEquals(DedupStatus.NEW, g.status(5))
        assertNull(g.summary().lastError)
    }

    /** Review pass: while its track coasts unseen, an entry's last place follows the camera. */
    @Test fun anEntryFollowsTheCameraWhileItsTrackCoasts() {
        val g = SeenGallery(GalleryConfig())
        val t = show(g, track(1, AppClass.CAR, 100.0, 100.0), unit(), 0L)
        g.onCaptured(track(1, AppClass.CAR, 100.0, 100.0), w, t)
        val shift = doubleArrayOf(1.0, 0.0, 30.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0) // the view pans: +30 px a frame
        val coasting = GalleryTrack(1, AppClass.CAR, 90.0, 90.0, 20.0, 20.0, 0.0, 0.0, seen = false, lostFrames = 1)
        g.onFrame(listOf(coasting), shift, false, w, h, t + sec / 30, 99)
        assertEquals(130.0 / w, g.entries().single().cx, 1e-9)
    }

    @Test fun bankKeepsTheLargestCropsAndThrottles() {
        val cfg = GalleryConfig(bestSamples = 3, everyFrames = 3)
        val b = AppearanceBank(cfg)
        val a = unit(); val other = unit()
        assertTrue(b.wants(1, 100.0, 0))
        b.add(1, 100.0, crop(other), 0)
        assertFalse("too soon", b.wants(1, 400.0, 1))
        for ((k, area) in listOf(400.0, 500.0, 600.0).withIndex()) b.add(1, area, a, 3L * (k + 1))
        assertEquals(3, b.samples(1)); assertEquals(4, b.added(1))
        // the small crop of the other look was dropped: the mean is the object's
        assertEquals(1.0, Vec.cosine(b.embedding(1)!!, Vec.normalized(a)), 1e-6)
        assertFalse("not larger than the kept ones", b.wants(1, 300.0, 20))
        assertTrue(b.wants(1, 900.0, 20))
        b.retain(emptySet()); assertNull(b.embedding(1))
    }

    @Test fun cropRectMatchesThePythonStudy() {
        // embed_study.crop_input: box + 10 % per side, floor / ceil, clamped (expected values printed by that Python code)
        assertArrayEquals(intArrayOf(9, 18, 61, 82), EmbedPreprocess.cropRect(doubleArrayOf(14.0, 24.0, 56.0, 76.0), 640, 480))
        assertArrayEquals(intArrayOf(0, 0, 640, 480), EmbedPreprocess.cropRect(doubleArrayOf(-5.0, 2.0, 700.0, 479.0), 640, 480))
        assertArrayEquals(intArrayOf(99, 50, 112, 70), EmbedPreprocess.cropRect(doubleArrayOf(100.5, 52.0, 110.5, 68.0), 640, 480))
        assertNull(EmbedPreprocess.cropRect(doubleArrayOf(700.0, 10.0, 720.0, 20.0), 640, 480))
    }

    @Test fun familiesCoverEveryClass() {
        for (c in AppClass.entries) if (c != AppClass.UNKNOWN) assertNotNull(c.name, ClassFamily.of(c))
        assertNull(ClassFamily.of(AppClass.UNKNOWN))
    }

    companion object { val IDENT = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0) }
}
