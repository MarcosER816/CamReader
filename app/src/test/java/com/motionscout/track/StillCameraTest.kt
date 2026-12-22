package com.motionscout.track

import com.motionscout.motion.MotionResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

/** D-064: a camera that stands still: the learned scene, who is who by the network's look, and pictures that lie on their side as the phone's do; on drawn pictures. */
class StillCameraTest {
    private val dt = 33_333_333L
    private val w = 320; private val h = 240

    private class B(val x: Double, val y: Double, val w: Double, val h: Double, val v: Int, val vx: Double = 0.0, val kind: ObjectKind = ObjectKind.PERSON, val seen: Boolean = true, val who: FloatArray? = null, val low: Int = v)

    /** A room with some structure and its camera's noise, moved by ([dx], [dy]), [light] brighter; the things on top. */
    private fun picture(things: List<B>, f: Int = 0, dx: Double = 0.0, dy: Double = 0.0, light: Int = 0): ByteArray {
        val r = java.util.Random(1000L + f); val p = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val u = x - dx; val v = y - dy
            val wall = 110 + 30 * kotlin.math.sin(u / 9.0) * kotlin.math.cos(v / 13.0) + (10 * kotlin.math.sin(u * Math.PI / 40) * 20).coerceIn(-10.0, 10.0) // edges a camera's 2 px wide
            p[y * w + x] = (wall + light + r.nextGaussian() * 1.5).toInt().coerceIn(0, 255).toByte()
        }
        for (t in things) for (y in t.y.toInt().coerceAtLeast(0) until (t.y + t.h).toInt().coerceAtMost(h)) for (x in t.x.toInt().coerceAtLeast(0) until (t.x + t.w).toInt().coerceAtMost(w))
            p[y * w + x] = (if (y < t.y + t.h / 2) t.v else t.low).toByte()
        return p
    }

    private fun flow(things: List<B>): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = w / st; val f = FloatArray(2 * gw * (h / st))
        for (t in things) for (j in 0 until h / st) for (i in 0 until gw) if (i * st >= t.x && i * st <= t.x + t.w && j * st >= t.y && j * st <= t.y + t.h) f[2 * (j * gw + i)] = t.vx.toFloat()
        return f
    }

    private fun shift(dx: Double, dy: Double) = doubleArrayOf(1.0, 0.0, dx, 0.0, 1.0, dy, 0.0, 0.0, 1.0)

    // ---- the scene

    /** Somebody walks in and stops for 4 s: the scene without them is remembered; what stood there from the start is part of it. */
    @Test fun theSceneShowsWhoCameAndNotWhoWasThere() {
        val s = StillScene(); val stood = B(40.0, 100.0, 16.0, 45.0, 30); var last: StillScene.View? = null; var least = 1.0
        for (f in 0 until 200) {
            val came = B(minOf(300.0 - 2 * f, 300.0).coerceAtLeast(150.0), 90.0, 16.0, 45.0, 220); val there = f >= 20
            val all = listOf(stood) + if (there) listOf(came) else emptyList()
            last = s.onFrame(picture(all, f), null, w, h, null, true, if (there) listOf(doubleArrayOf(came.x, came.y, came.w, came.h)) else emptyList())
            if (f < StillConfig().minAge - 1) assertNull("frame $f: not known yet", last)
            if (f > 25) least = minOf(least, last!!.share(came.x, came.y, came.w, came.h)!!)
        }
        val v = last!!
        println(String.format(Locale.US, "share that differs from the scene: who came at least %.2f (also after 4 s of standing), who stood there %.2f, empty floor %.2f", least, v.share(40.0, 100.0, 16.0, 45.0), v.share(200.0, 60.0, 30.0, 30.0)))
        assertTrue(least > 0.9); assertTrue(v.share(40.0, 100.0, 16.0, 45.0)!! < 0.03); assertTrue(v.share(200.0, 60.0, 30.0, 30.0)!! < 0.03)
        // where it is: the middle of what differs, from a box that is 5 px off
        val m = v.middle(155.0, 90.0, 16.0, 45.0)!!
        println(String.format(Locale.US, "a box 5 px too far right: the thing is %.1f px from its middle", m[0] * 16)); assertTrue(m[0] * 16 in -5.5..-1.5)
        assertNull("covered by others: nothing to say", v.share(150.0, 90.0, 16.0, 45.0, listOf(doubleArrayOf(140.0, 80.0, 40.0, 70.0))))
    }

    /** A chair that somebody put down and left becomes part of the scene; a followed person who stands as long does not. */
    @Test fun whatIsLeftThereBecomesTheScene() {
        val s = StillScene(); val chair = B(100.0, 120.0, 20.0, 20.0, 240); val person = B(200.0, 90.0, 16.0, 45.0, 240); var v: StillScene.View? = null
        for (f in 0 until 20) s.onFrame(picture(emptyList(), f), null, w, h, null, true, emptyList())
        for (f in 20 until 20 + StillConfig().absorbFrames + 15) v = s.onFrame(picture(listOf(chair, person), f), null, w, h, null, true, listOf(doubleArrayOf(200.0, 90.0, 16.0, 45.0)))
        assertTrue(v!!.share(100.0, 120.0, 20.0, 20.0)!! < 0.05); assertTrue(v.share(200.0, 90.0, 16.0, 45.0)!! > 0.9)
    }

    /** A hand held still: the picture shifts by up to 3 px and back; and the exposure changes. The empty scene stays empty and somebody who came stays visible. */
    @Test fun aSteadyHandAndTheLightAreNoChange() {
        val s = StillScene(); var px = 0.0; var worst = 0.0; var least = 1.0
        for (f in 0 until 160) {
            val x = 3 * kotlin.math.sin(f / 12.0); val y = 2 * kotlin.math.sin(f / 17.0); val m = shift(x - px, y - 2 * kotlin.math.sin((f - 1) / 17.0)); px = x
            val t = B(150.0 + x, 90.0 + y, 18.0, 45.0, 235)
            val v = s.onFrame(picture(if (f >= 30) listOf(t) else emptyList(), f, x, y, if (f >= 80) 12 else 0), null, w, h, if (f == 0) null else m, true, if (f >= 30) listOf(doubleArrayOf(t.x, t.y, t.w, t.h)) else emptyList()) ?: continue
            if (f != 80) worst = maxOf(worst, v.share(30.0, 40.0, 80.0, 150.0)!!)
            if (f > 30) least = minOf(least, v.share(t.x, t.y, t.w, t.h)!!)
        }
        println(String.format(Locale.US, "held in the hand, exposure +12 at frame 80: empty wall differs by at most %.3f, the person by at least %.2f, learned anew %d times", worst, least, s.restarts))
        assertTrue(worst < 0.06); assertTrue(least > 0.8); assertEquals(0, s.restarts)
    }

    /** A camera that travels has no scene; one that was turned to something else learns the new one. */
    @Test fun aMovingCameraHasNoScene() {
        val s = StillScene()
        for (f in 0 until 40) assertNull(s.onFrame(picture(emptyList(), f), null, w, h, null, false, emptyList()))
        for (f in 0 until 40) s.onFrame(picture(emptyList(), f), null, w, h, null, true, emptyList())
        for (f in 0 until 20) assertNull("while it turns", s.onFrame(picture(emptyList(), f, 3.0 * (f + 1)), null, w, h, shift(3.0, 0.0), true, emptyList()))
        var v: StillScene.View? = null; for (f in 0 until 30) v = s.onFrame(picture(emptyList(), f, 60.0), null, w, h, null, true, emptyList())
        assertNotNull(v); assertTrue(v!!.share(30.0, 40.0, 80.0, 150.0)!! < 0.03)
    }

    // ---- the follower with it

    /** Plays [at] (every frame a pass); [turned]: the picture lies on its side, as the phone's; what comes out is upright again: number → box (x, y, w, h). */
    private fun play(frames: Int, cfg: FollowConfig = FollowConfig(), turned: Boolean = false, at: (Int) -> List<B>, look: (Int, Map<Int, DoubleArray>) -> Unit): ObjectFollower {
        val o = ObjectFollower(cfg); if (turned) o.up = Up.of(90)
        for (f in 0 until frames) {
            val s = at(f); val p = picture(s, f); var fl = flow(s)
            if (turned) { val st = MotionResult.FLOW_STEP; val gw = w / st; val gh = h / st; val t = FloatArray(fl.size); for (j in 0 until gh) for (i in 0 until gw) { val a = 2 * (j * gw + i); val b = 2 * ((gw - 1 - i) * gh + j); t[b] = fl[a + 1]; t[b + 1] = -fl[a] }; fl = t }
            o.onFrame(f * dt, null, null, fl, false, if (turned) h else w, if (turned) w else h, null, work = if (turned) FollowReplay.onItsSide(p, w, h) else p)
            val d = s.filter { it.seen }.map { if (turned) DetectedBox(it.y, w - it.x - it.w, it.y + it.h, w - it.x, 0.8, it.kind, it.who) else DetectedBox(it.x, it.y, it.x + it.w, it.y + it.h, 0.8, it.kind, it.who) }
            o.onPass(DetectorPass(f * dt, d, doubleArrayOf(0.0, 0.0, if (turned) h.toDouble() else w.toDouble(), if (turned) w.toDouble() else h.toDouble())))
            look(f, o.now(f * dt).filter { it.moves && it.out.seen }.associate { n -> n.out.let { it.id to if (turned) doubleArrayOf(w - it.y - it.h, it.x, it.h, it.w) else doubleArrayOf(it.x, it.y, it.w, it.h) } })
        }
        return o
    }

    /** The detector loses somebody who stopped, for 3 s: the picture still differs from the scene there, so the box and the number stay. When they are gone from the picture, so is the box. */
    @Test fun somebodyTheDetectorLosesKeepsTheirBox() {
        fun shown(cfg: FollowConfig, leaves: Boolean): Pair<Int, Set<Int>> {
            var n = 0; val ids = HashSet<Int>()
            play(200, cfg, at = { f -> if (leaves && f >= 80) emptyList() else listOf(B(minOf(60.0 + 1.5 * f, 165.0), 80.0, 18.0, 46.0, 230, if (f < 70) 1.5 else 0.0, seen = f !in 80..169)) }) { f, now ->
                now.keys.let { ids += it }; if (f in 80..169 && now.values.any { abs(it[0] - 165) < 5 && abs(it[1] - 80) < 5 }) n++ }
            return n to ids
        }
        val c = FollowConfig(); val off = c.copy(still = c.still.copy(enabled = false)); val a = shown(c, false); val b = shown(off, false); val g = shown(c, true)
        println("not detected for 90 frames: box on ${a.first} of them, numbers ${a.second}; without the scene ${b.first}; somebody gone from the picture ${g.first}")
        assertEquals(90, a.first); assertEquals(1, a.second.size); assertTrue("it needs the rule", b.first < 45); assertTrue("gone at once", g.first <= 2)
    }

    /** Somebody steps in from behind a door and stands there at once: new in the scene, so they are shown. Somebody who stood there from the start is not (Mark: "No"). */
    @Test fun whoComesInAndStopsIsShownAndWhoStoodThereIsNot() {
        fun shown(from: Int, cfg: FollowConfig = FollowConfig()): Int { var n = 0; play(90, cfg, at = { f -> if (f < from) emptyList() else listOf(B(150.0, 80.0, 18.0, 46.0, 230)) }) { _, now -> if (now.isNotEmpty()) n++ }; return n }
        val came = shown(40); val stood = shown(0); val without = shown(40, FollowConfig().let { it.copy(still = it.still.copy(enabled = false)) })
        println("standing: came at frame 40, shown on $came of 50 frames (without the scene $without); there from the start $stood of 90")
        assertTrue(came >= 45); assertEquals(0, stood); assertTrue("it needs the rule", without < came)
    }

    /** Tree shadows move over a parked car and its box jitters by 2 px, but nothing in its place differs from the scene: it does not move. */
    @Test fun aParkedCarThatIsPartOfTheSceneDoesNotMove() {
        fun shown(cfg: FollowConfig): Int {
            var n = 0; play(150, cfg, at = { f -> val c = B(150.0, 100.0, 40.0, 20.0, 60, if (f in 60..110) 0.8 else 0.0, ObjectKind.VEHICLE); listOf(c) }) { _, now -> if (now.isNotEmpty()) n++ }; return n
        }
        val c = FollowConfig(); val now = shown(c); val before = shown(c.copy(settledShare = 0.0, agree = 0.0))
        println("a parked car with flow on it: shown on $now frames; without asking the scene $before"); assertEquals(0, now); assertTrue("it needs the rule", before > 0)
    }

    /** A detection that flashes up twice is not kept as somebody lost for seconds: who comes past there later is somebody new. */
    @Test fun aFlashIsNotKeptAsSomebodyLost() {
        fun first(per: Double): Boolean {
            val t = ObjectTracker(FollowConfig().tracker.copy(keepPerHit = per)); var flash = emptySet<Int>(); var later = emptySet<Int>()
            for (f in 0 until 70) {
                val tf = t.update(when (f) { in 0..2 -> listOf(Observation(100.0, 80.0, 14.0, 36.0)); in 35..69 -> listOf(Observation(100.0 + 0.5 * (f - 35), 80.0, 14.0, 36.0)); else -> emptyList() }, null, f * dt, w, h)
                if (f == 2) flash = tf.tracks.map { it.id }.toSet(); if (f == 60) later = tf.tracks.filter { it.seen }.map { it.id }.toSet()
            }
            return later.any { it in flash }
        }
        assertEquals("kept .15 s for each time it was seen", false, first(0.15)); assertEquals("without the rule it comes back a second later", true, first(0.0))
    }

    // ---- who is who

    private fun face(seed: Int): FloatArray { val r = java.util.Random(seed.toLong()); return WhoLook.mean(null, FloatArray(WhoLook.DIM) { r.nextGaussian().toFloat() }, 1f).let { WhoLook.unit(it)!! } }
    /** The same person seen a little differently: alike by ~.9. */
    private fun again(a: FloatArray, f: Int): FloatArray { val r = java.util.Random(77L * f); return WhoLook.unit(FloatArray(a.size) { a[it] + 0.02f * r.nextGaussian().toFloat() })!! }

    @Test fun looksOfPeople() {
        val a = face(1); val b = face(2)
        assertEquals(1.0, WhoLook.like(a, a), 1e-5); assertTrue(WhoLook.like(a, again(a, 3)) > 0.85); assertTrue(abs(WhoLook.like(a, b)) < 0.2)
        assertEquals(1.0, WhoLook.mean(a, b, 0.3f).let { WhoLook.like(it, it) }, 1e-5)
        assertNull("no look", WhoLook.unit(FloatArray(WhoLook.DIM))); assertNull("the wrong size", WhoLook.unit(FloatArray(10) { 1f }))
        assertNull("not a number", WhoLook.unit(FloatArray(WhoLook.DIM) { Float.NaN })); assertEquals(0.0, WhoLook.like(a, FloatArray(3)), 0.0)
    }

    /** Ten people, time for four: the two who stand close together are always looked at, the others by turns, everybody within a few passes. */
    @Test fun whoIsLookedAtWhenTimeIsShort() {
        val alone = List(8) { doubleArrayOf(30.0 * it, 0.0, 30.0 * it + 10, 30.0) }; val two = listOf(doubleArrayOf(100.0, 100.0, 110.0, 130.0), doubleArrayOf(108.0, 100.0, 118.0, 130.0)); val all = alone + two
        val seen = HashSet<Int>()
        for (turn in 0 until 4) { val p = WhoLook.pick(all, 4, turn); assertEquals(4, p.distinct().size); assertTrue(8 in p && 9 in p); seen += p }
        assertEquals(10, seen.size); assertEquals(listOf(0, 1), WhoLook.pick(two, 4, 5)); assertEquals(emptyList<Int>(), WhoLook.pick(emptyList(), 4, 0))
        val crowd = List(9) { doubleArrayOf(8.0 * it, 0.0, 8.0 * it + 10, 30.0) }; val c = HashSet<Int>(); for (t in 0 until 3) c += WhoLook.pick(crowd, 3, t); assertEquals(9, c.size)
    }

    /** Two people dressed alike pass each other in the middle; the detector sees one of them for a third of a second, and both then slow down as if they had turned back. The network tells them apart, colour cannot. */
    @Test fun peopleDressedAlikeKeepTheirNumbersByTheNetworksLook() {
        val a = face(1); val b = face(2)
        fun run(looks: Boolean): Boolean {
            val t = ObjectTracker(FollowConfig().tracker); var first = emptyList<Int>(); var last = emptyList<Int>()
            for (f in 0 until 100) {
                val d = when { f < 25 -> 60.0 - 2 * f; f < 55 -> 10.0; else -> 10.0 + 2 * (f - 55) }; val passed = f >= 40; val clear = d > 14
                fun ob(x: Double, who: FloatArray) = Observation(x, 80.0, 20.0, 50.0, who = if (looks) again(who, f) else null, clear = clear, alone = clear)
                val tf = t.update(listOf(ob(150 - d / 2, if (passed) b else a), ob(150 + d / 2, if (passed) a else b)), null, f * dt, w, h)
                val ids = tf.tracks.sortedBy { it.x }.map { it.id }; if (f == 10) first = ids; if (f == 99) last = ids
            }
            return last == first.reversed()
        }
        assertTrue("each number is with its person", run(true)); assertEquals("without the looks they are swapped", false, run(false))
    }

    // ---- the phone's pictures lie on their side

    @Test fun whichWayIsUp() {
        // a person 10 wide and 40 high at (100, 50) in an upright 320×240 picture, in the picture as it lies on its side
        fun side(x: Double, y: Double, bw: Double, bh: Double) = doubleArrayOf(y, w - x - bw, bh, bw)
        val up = Up.of(90); val a = side(100.0, 50.0, 10.0, 40.0); val nearer = side(104.0, 60.0, 10.0, 45.0)
        assertEquals(40.0, up.tall(a[2], a[3]), 0.0); assertEquals(10.0, up.wide(a[2], a[3]), 0.0)
        assertTrue("reaches lower: in front", up.low(nearer[0], nearer[1], nearer[2], nearer[3]) > up.low(a[0], a[1], a[2], a[3]))
        // a quarter from the left, a fifth from the top of a box at (10, 20), 10 × 40 as seen upright
        for ((r, q) in listOf(0 to doubleArrayOf(12.5, 28.0), 90 to doubleArrayOf(18.0, 27.5), 180 to doubleArrayOf(17.5, 52.0), 270 to doubleArrayOf(42.0, 22.5))) {
            val s = r == 90 || r == 270; val u = Up.of(r)
            assertArrayEquals("turned by $r", q, doubleArrayOf(u.x(10.0, if (s) 40.0 else 10.0, 0.25, 0.2), u.y(20.0, if (s) 10.0 else 40.0, 0.25, 0.2)), 1e-9)
        }
        assertEquals(Up.UPRIGHT, Up.of(360)); assertEquals(270, Up.of(-90).rotation)
    }

    /** The colours of the upper and the lower half are those of the person's, not of their left and right. */
    @Test fun theLookOfAPersonIsTheSameLyingDown() {
        val t = B(100.0, 60.0, 14.0, 40.0, 220, low = 30); val p = picture(listOf(t)); val s = FollowReplay.onItsSide(p, w, h)
        val a = BodyLook.of(p, w, h, t.x, t.y, t.w, t.h)!!; val b = BodyLook.of(s, h, w, t.y, w - t.x - t.w, t.h, t.w, up = Up.of(90))!!; val old = BodyLook.of(s, h, w, t.y, w - t.x - t.w, t.h, t.w)!!
        println(String.format(Locale.US, "the same person upright and on their side: likeness %.3f; as 0.9.11 looked at it %.3f", BodyLook.like(a, b), BodyLook.like(a, old)))
        assertTrue(BodyLook.like(a, b) > 0.98); assertTrue("it needs the rule", BodyLook.like(a, old) < 0.8)
        assertNull("too low to tell", BodyLook.of(s, h, w, 10.0, 10.0, 5.0, 14.0, up = Up.of(90)))
    }

    /** One scene, played upright and lying on its side: the same numbers and the same boxes in every frame. Two people cross, one is covered from below, a car passes behind them. */
    @Test fun aPictureOnItsSideGivesTheSameBoxes() {
        val at = { f: Int ->
            val x = 60.0 + 1.2 * f; val y = 230.0 - 1.1 * f; val hid = f in 68..78
            listOf(B(x, 80.0, 18.0, 46.0, 230, 1.2, seen = !hid, low = 40), B(y, 92.0, 20.0, 52.0, 60, -1.1, low = 200), B(20.0 + 2 * f, 60.0, 44.0, 20.0, 170, 2.0, ObjectKind.VEHICLE))
        }
        val up = ArrayList<Map<Int, DoubleArray>>(); val side = ArrayList<Map<Int, DoubleArray>>()
        play(140, at = at) { _, n -> up += n }; play(140, turned = true, at = at) { _, n -> side += n }
        var most = 0.0; var boxes = 0
        for (f in up.indices) { assertEquals("frame $f: the same numbers", up[f].keys, side[f].keys); for ((id, b) in up[f]) { boxes++; for (i in 0..3) most = maxOf(most, abs(b[i] - side[f].getValue(id)[i])) } }
        println(String.format(Locale.US, "upright and on its side: %d boxes, the same numbers, at most %.2f px apart", boxes, most)); assertTrue(boxes > 300); assertTrue(most < 1.5)
    }
}
