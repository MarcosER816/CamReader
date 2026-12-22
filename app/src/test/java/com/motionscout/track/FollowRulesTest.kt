package com.motionscout.track

import com.motionscout.motion.MotionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-061: who is who after a crossing or a pole, bicycles that are ridden, and motion that belongs to somebody else; on drawn pictures. */
class FollowRulesTest {
    private val dt = 33_333_333L

    /** A box with its way per frame and how bright its upper and its lower half are; [seen]: the detector finds it. */
    private class T(val x: Double, val y: Double, val w: Double, val h: Double, val vx: Double, val kind: ObjectKind = ObjectKind.PERSON, val top: Int = 200, val low: Int = 40, val seen: Boolean = true)

    private class World(val name: String, val frames: Int, val at: (Int) -> List<T>)

    private fun picture(things: List<T>): ByteArray {
        val p = ByteArray(320 * 240) { (120 + it % 7).toByte() }
        for (t in things) for (y in t.y.toInt().coerceAtLeast(0) until (t.y + t.h).toInt().coerceAtMost(240)) for (x in t.x.toInt().coerceAtLeast(0) until (t.x + t.w).toInt().coerceAtMost(320))
            p[y * 320 + x] = (if (y < t.y + t.h / 2) t.top else t.low).toByte()
        return p
    }

    private fun flow(things: List<T>): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = 320 / st; val f = FloatArray(2 * gw * (240 / st))
        for (t in things) for (j in 0 until 240 / st) for (i in 0 until gw) if (i * st >= t.x && i * st <= t.x + t.w && j * st >= t.y && j * st <= t.y + t.h) f[2 * (j * gw + i)] = t.vx.toFloat()
        return f
    }

    /** Every frame is a pass, answered at once. */
    private fun play(w: World, cfg: FollowConfig = FollowConfig(), travelling: Boolean = false, look: (Int, List<ObjectFollower.Now>, List<T>) -> Unit): ObjectFollower {
        val o = ObjectFollower(cfg)
        for (f in 0 until w.frames) {
            val s = w.at(f)
            o.onFrame(f * dt, null, null, flow(s), travelling, 320, 240, null, work = picture(s))
            o.onPass(DetectorPass(f * dt, s.filter { it.seen }.map { DetectedBox(it.x, it.y, it.x + it.w, it.y + it.h, 0.8, it.kind) }, doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
            look(f, o.now(f * dt), s)
        }
        return o
    }

    private fun numberOf(t: T, now: List<ObjectFollower.Now>) = now.filter { it.out.seen }.maxByOrNull { DetectedBox(it.out.x, it.out.y, it.out.x + it.out.w, it.out.y + it.out.h, 0.0, it.kind).iou(DetectedBox(t.x, t.y, t.x + t.w, t.y + t.h, 0.0, t.kind)) }?.id

    @Test fun bodyLookTellsTwoPeopleApart() {
        val a = T(50.0, 60.0, 14.0, 40.0, 0.0, top = 220, low = 30); val b = T(150.0, 60.0, 14.0, 40.0, 0.0, top = 60, low = 160)
        val p = picture(listOf(a, b)); val moved = picture(listOf(T(90.0, 70.0, 16.0, 44.0, 0.0, top = 210, low = 40)))
        val la = BodyLook.of(p, 320, 240, a.x, a.y, a.w, a.h)!!; val lb = BodyLook.of(p, 320, 240, b.x, b.y, b.w, b.h)!!
        val later = BodyLook.of(moved, 320, 240, 90.0, 70.0, 16.0, 44.0)!!
        println(String.format(java.util.Locale.US, "likeness: itself %.2f, itself later and a little darker %.2f, somebody else %.2f", BodyLook.like(la, la), BodyLook.like(la, later), BodyLook.like(la, lb)))
        assertEquals(1.0, BodyLook.like(la, la), 1e-6)
        assertTrue(BodyLook.like(la, later) > 0.8); assertTrue(BodyLook.like(la, lb) < 0.5)
        assertEquals("too small to tell", null, BodyLook.of(p, 320, 240, 10.0, 10.0, 2.0, 5.0))
    }

    /** Two people walk up to each other, stand together where the detector sees one of them, and turn back: their ways alone say that they passed. */
    @Test fun twoWhoMeetAndTurnBackKeepTheirNumbers() {
        fun x(f: Int) = when { f < 40 -> 40.0 + 3 * f; f < 52 -> 160.0; else -> 160.0 - 3 * (f - 52) }
        val w = World("meet", 85) { f ->
            val v = when { f < 40 -> 3.0; f < 52 -> 0.0; else -> -3.0 }
            listOf(T(x(f) - 10, 80.0, 20.0, 50.0, v, top = 220, low = 30), T(320 - x(f) - 10 + 6, 80.0, 20.0, 50.0, -v, top = 60, low = 170, seen = f !in 38..53))
        }
        fun swaps(cfg: FollowConfig): Pair<Boolean, Long> {
            var before = emptyList<Int?>(); var after = emptyList<Int?>()
            val o = play(w, cfg) { f, now, s -> if (f == 25) before = s.map { numberOf(it, now) }; if (f == 80) after = s.map { numberOf(it, now) } }
            println("before $before after $after, given back ${o.tracker.stats.swapsUndone}")
            return (before == after) to o.tracker.stats.swapsUndone
        }
        assertTrue(swaps(FollowConfig()).first)
    }

    /** The repair itself: two walk up to each other, stand in front of each other for a second, and pass. The boxes alone look as if both had turned back. */
    @Test fun numbersSwappedInACrossingComeBack() {
        val dark = FloatArray(16) { if (it % 8 == 1) 1f else 0f }; val light = FloatArray(16) { if (it % 8 == 6) 1f else 0f }
        fun run(looks: Int): Pair<Boolean, Long> {
            val t = ObjectTracker(TrackerConfig(verify = false, swapLooks = looks)); var first = emptyList<Int>(); var last = emptyList<Int>()
            for (f in 0 until 90) {
                val d = when { f < 25 -> 60.0 - 2 * f; f < 55 -> 10.0; else -> 10.0 + 2 * (f - 55) }; val passed = f >= 40; val alone = d > 14
                fun ob(x: Double, l: FloatArray) = Observation(x, 80.0, 20.0, 50.0, look = l, alone = alone)
                val tf = t.update(listOf(ob(150 - d / 2, if (passed) light else dark), ob(150 + d / 2, if (passed) dark else light)), null, f * dt, 320, 240)
                val ids = tf.tracks.sortedBy { it.x }.map { it.id }; if (f == 10) first = ids; if (f == 89) last = ids
            }
            return (last == first.reversed()) to t.stats.swapsUndone
        }
        assertEquals("each number is where its look is", true to 1L, run(4))
        assertEquals("without the repair they keep the wrong ones", false to 0L, run(0))
    }

    /** A person walks behind a pole fixed in the middle of the picture: covered from one side, gone for over a second, and out on the other. */
    @Test fun foundAgainBehindAPole() {
        for (pole in listOf(10, 20, 38)) {
            val a = 160.0 - pole / 2.0; val b = 160.0 + pole / 2.0
            val w = World("pole", 190) { f ->
                val x0 = 60.0 + 1.0 * f; val x1 = x0 + 16
                // what is left of the box beside the pole, as a detector sees it
                val s = if (x1 <= a || x0 >= b) x0 to x1 else if (x0 < a) x0 to a else maxOf(b, x0) to x1
                listOf(T(s.first, 80.0, s.second - s.first, 40.0, 1.0, seen = s.second - s.first > 6))
            }
            fun numbers(cfg: FollowConfig): Pair<Int?, Int?> { var p: Int? = null; var q: Int? = null; play(w, cfg) { f, now, s -> if (f == 60) p = numberOf(s[0], now); if (f == 185) q = numberOf(s[0], now) }; return p to q }
            val now = numbers(FollowConfig()); val before = numbers(FollowConfig().let { it.copy(tracker = it.tracker.copy(refindS = 0.0, lostKeepsSize = false)) })
            println("pole $pole px: number before → after $now; without looking for them behind it $before")
            assertEquals("pole $pole px", now.first, now.second)
            if (pole == 38) assertNotEquals("the widest one needs it", before.first, before.second)
        }
    }

    /**
     * Two walk past each other, the farther one covered from the knees up, then up to the head: its box shrinks upwards, is gone,
     * and it stands there whole again. Its height from before that finds it; its last boxes would say it had almost vanished.
     */
    @Test fun coveredFromBelowKeepsItsNumber() {
        fun kept(cfg: FollowConfig): Boolean {
            var p: Int? = null; var q: Int? = null
            play(World("covered from below", 90) { f ->
                val x = 100.0 + if (f < 40) f else 40
                val h = when { f < 40 -> 60.0; f < 52 -> 60.0 - 4 * (f - 39); else -> 60.0 }
                listOf(T(x, 60.0, 18.0, h, if (f < 40) 1.0 else 0.0, seen = f !in 52..55))
            }, cfg) { f, now, s -> if (f == 35) p = numberOf(s[0], now); if (f == 85) q = now.firstOrNull { it.moves && it.out.seen }?.id }
            return p != null && p == q
        }
        val c = FollowConfig(); val before = kept(c.copy(tracker = c.tracker.copy(refindWhole = false, lostKeepsSize = false)))
        println("covered from below: the same number, still shown ${kept(c)}; before $before")
        assertTrue(kept(c)); assertTrue("it needs the rule", !before)
    }

    /** Somebody walks behind a pillar: the box shrinks to a sliver and is gone. A small thing there, weakly detected, is not them. */
    @Test fun aSliverIsNotRevivedBySomethingSmall() {
        fun jumps(cfg: FollowConfig): Boolean {
            val o = ObjectFollower(cfg); var id: Int? = null; var jumped = false
            for (f in 0 until 90) {
                val x = 60.0 + 1.5 * f; val right = minOf(x + 22, 150.0); val person = right - x > 6
                val s = if (person) listOf(T(x, 90.0, right - x, 50.0, 1.5)) else emptyList()
                o.onFrame(f * dt, null, null, flow(s), false, 320, 240, null, work = picture(s))
                val b = s.map { DetectedBox(it.x, it.y, it.x + it.w, it.y + it.h, 0.8, it.kind) } + if (f >= 58) listOf(DetectedBox(146.0, 100.0, 153.0, 120.0, 0.2, ObjectKind.PERSON)) else emptyList()
                o.onPass(DetectorPass(f * dt, b, doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                val now = o.now(f * dt); if (f == 40) id = now.firstOrNull { it.moves }?.id
                if (f >= 66) jumped = jumped || now.any { it.id == id && it.out.seen && it.out.h < 30 }
            }
            assertTrue(id != null); return jumped
        }
        val c = FollowConfig(); val before = jumps(c.copy(tracker = c.tracker.copy(reacquireHeight = 0.0)))
        println("behind a pillar, a small dark thing beside it: jumps there ${jumps(c)}; before $before")
        assertTrue(!jumps(c)); assertTrue("it needs the rule", before)
    }

    /** Riding past, somebody who stands nearer than the houses behind them seems to move a little (up to 0.30 px a frame on the clips); a walker moves more. */
    @Test fun standingPeopleStayOutFromATravellingCamera() {
        fun shown(px: Double, cfg: FollowConfig = FollowConfig()): Boolean {
            var any = false; play(World("riding past", 60) { f -> listOf(T(100.0 + px * f, 80.0, 20.0, 50.0, px)) }, cfg, travelling = true) { _, now, _ -> any = any || now.any { it.moves } }; return any
        }
        assertTrue("stands", !shown(0.28)); assertTrue("walks", shown(0.6))
        assertTrue("it needs the rule", shown(0.28, FollowConfig(aliveFlowTravelPx = 0.2, wayTravel = 1.0)))
    }

    /** The error of the camera's motion adds up: a parked car's box creeps 6 px away in 4 s. One that drives off goes there in one. */
    @Test fun aParkedCarThatCreepsAwayWithTheErrorOfTheCameraDoesNotMove() {
        fun shown(px: Double, cfg: FollowConfig = FollowConfig()): Boolean {
            var any = false; play(World("creeping", 120) { f -> listOf(T(100.0 + px * minOf(f, (6 / px).toInt()), 80.0, 13.0, 7.0, 0.0, ObjectKind.VEHICLE)) }, cfg) { _, now, _ -> any = any || now.any { it.moves } }; return any
        }
        assertTrue("creeps", !shown(0.05)); assertTrue("drives", shown(0.2))
        assertTrue("it needs the rule", shown(0.05, FollowConfig(thingBoxS = 99.0)))
    }

    /** From a camera that travels, a bicycle's own motion proves nothing here (its flow is that of the ground); but it stays with a person who walks. A parked one somebody walks past does not. */
    @Test fun aBicycleThatGoesWithSomebodyMoves() {
        fun moves(parked: Boolean, cfg: FollowConfig = FollowConfig()): Boolean {
            var any = false
            play(World("bicycle", 45) { f -> val p = 40.0 + 2 * f; listOf(T(p, 70.0, 20.0, 50.0, 2.0), T(if (parked) 90.0 else p - 6, 95.0, 36.0, 28.0, 0.0, ObjectKind.BICYCLE)) }, cfg, travelling = true) { _, now, _ -> any = any || now.any { it.kind == ObjectKind.BICYCLE && it.moves } }
            return any
        }
        assertTrue("pushed", moves(parked = false))
        assertTrue("without the rule it is not shown", !moves(parked = false, FollowConfig().copy(ridePasses = 0)))
        assertTrue("parked", !moves(parked = true))
    }

    /** Somebody walks past in front of a parked car: the picture moves inside the car's box, but the car's box stays. */
    @Test fun somebodyPassingDoesNotMoveAParkedCar() {
        fun parkedShown(cfg: FollowConfig): Int {
            var n = 0
            play(World("car", 70) { f ->
                // the walkers' flow covers the car's middle for many frames in a row
                listOf(T(120.0, 100.0, 60.0, 30.0, if (f in 15..60) 1.5 else 0.0, ObjectKind.VEHICLE))
            }, cfg) { _, now, _ -> if (now.any { it.kind == ObjectKind.VEHICLE && it.moves }) n++ }
            return n
        }
        val now = parkedShown(FollowConfig()); val before = parkedShown(FollowConfig().copy(agree = 0.0))
        println("a parked car people walk past in front of: shown on $now frames; without asking its box $before")
        assertEquals(0, now); assertTrue(before > 0)
    }
}
