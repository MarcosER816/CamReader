package com.motionscout.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6 review pass (D-049): after a lens switch or zoom step Phase 2 confirms nothing for a few frames; its
 * unconfirmed candidates ([ObjectTracker.update]'s `reacquire`) may re-find a carried track near its prediction, and
 * never start a track of their own.
 */
class ReacquireTest {
    private val w = 320; private val h = 240; private val dtNs = 33_333_333L

    /** A 12 × 24 px object moving 60 px/s to the right, seen for 10 frames: one confirmed track. */
    private fun confirmed(): Pair<ObjectTracker, Int> {
        val tr = ObjectTracker()
        var id = -1
        for (i in 0 until 10) {
            val x = 100.0 + 2.0 * i
            val f = tr.update(listOf(Observation(x, 100.0, 12.0, 24.0, hint = 7, priorHits = 3 + i, vx = 60.0, vy = 0.0)), null, i * dtNs, w, h)
            id = f.tracks.single().id
        }
        return tr to id
    }

    @Test fun aCandidateNearThePredictionReFindsTheTrack() {
        val (tr, id) = confirmed()
        // frame 10: no confirmed blob, a candidate where the object is now (x ≈ 120)
        val f = tr.update(emptyList(), null, 10 * dtNs, w, h, reacquire = listOf(Observation(120.5, 100.5, 12.0, 23.0)))
        val t = f.tracks.single { it.id == id }
        assertTrue("seen through the candidate", t.seen)
        assertEquals(0, t.lostFrames)
        assertEquals("no new track", 1, f.tracks.size)
        assertEquals(1L, tr.stats.summary().reacquired)
    }

    @Test fun aCandidateElsewhereIsIgnoredAndStartsNothing() {
        val (tr, id) = confirmed()
        val f = tr.update(emptyList(), null, 10 * dtNs, w, h, reacquire = listOf(Observation(250.0, 30.0, 12.0, 24.0)))
        val t = f.tracks.single { it.id == id }
        assertFalse("not matched far from the prediction", t.seen)
        assertEquals("the candidate starts no track", 1, f.tracks.size)
        assertEquals(0L, tr.stats.summary().reacquired)
    }

    @Test fun aFragmentIsIgnored() {
        val (tr, id) = confirmed()
        // centred on the prediction but 3 × 6 px (a fragment): IoU 0.06 < reacquireMinIou 0.3. (IoU ≥ 0.3 already keeps
        // the sizes within √(1/0.3) = 1.83× of each other, inside the scale gate's 2×.)
        val f = tr.update(emptyList(), null, 10 * dtNs, w, h, reacquire = listOf(Observation(124.5, 109.0, 3.0, 6.0)))
        assertFalse(f.tracks.single { it.id == id }.seen)
        assertEquals(0L, tr.stats.summary().reacquired)
    }
}
