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

    /** What a rule did before D-064, whose scene model does part of the same work with a camera that stands still. */
    private fun FollowConfig.noScene() = copy(still = still.copy(enabled = false))

    private class World(val name: String, val frames: Int, val at: (Int) -> List<T>)

    /** [gone]: null: a plain wall; else the background has stripes and has gone this far to the right, as from a camera that turns or travels. */
    private fun picture(things: List<T>, gone: Double? = null): ByteArray {
        val p = ByteArray(320 * 240) { if (gone == null) (120 + it % 7).toByte() else (125 + 30 * kotlin.math.sin((it % 320 - gone) * 0.35) + 20 * kotlin.math.sin((it % 320 - gone) * 0.11 + it / 320 * 0.2)).toInt().toByte() }
        for (t in things) for (y in t.y.toInt().coerceAtLeast(0) until (t.y + t.h).toInt().coerceAtMost(240)) for (x in t.x.toInt().coerceAtLeast(0) until (t.x + t.w).toInt().coerceAtMost(320))
            p[y * 320 + x] = (if (y < t.y + t.h / 2) t.top else t.low).toByte()
        return p
    }

    private fun flow(things: List<T>): FloatArray {
        val st = MotionResult.FLOW_STEP; val gw = 320 / st; val f = FloatArray(2 * gw * (240 / st))
        for (t in things) for (j in 0 until 240 / st) for (i in 0 until gw) if (i * st >= t.x && i * st <= t.x + t.w && j * st >= t.y && j * st <= t.y + t.h) f[2 * (j * gw + i)] = t.vx.toFloat()
        return f
    }

    /** Every frame is a pass, answered at once. [travelling]: the background goes by, 3 px a frame. */
    private fun play(w: World, cfg: FollowConfig = FollowConfig(), travelling: Boolean = false, look: (Int, List<ObjectFollower.Now>, List<T>) -> Unit): ObjectFollower {
        val o = ObjectFollower(cfg)
        for (f in 0 until w.frames) {
            val s = w.at(f)
            o.onFrame(f * dt, null, null, flow(s), travelling, 320, 240, null, work = picture(s, if (travelling) 3.0 * f else null))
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

    /** D-063: two people equally bright, one in red and one in blue: grey cannot tell them apart, colour can. */
    @Test fun colourTellsTwoEquallyBrightPeopleApart() {
        val a = T(50.0, 60.0, 14.0, 40.0, 0.0); val b = T(150.0, 60.0, 14.0, 40.0, 0.0); val p = picture(listOf(a, b)); val n = 320 * 240
        val uv = ByteArray(2 * n) { 128.toByte() }
        for (y in 60 until 100) { for (x in 50 until 64) { uv[y * 320 + x] = 105; uv[n + y * 320 + x] = 170.toByte() }; for (x in 150 until 164) { uv[y * 320 + x] = 165.toByte(); uv[n + y * 320 + x] = 110 } }
        fun look(t: T, c: ByteArray?) = BodyLook.of(p, 320, 240, t.x, t.y, t.w, t.h, c)!!
        val grey = BodyLook.like(look(a, null), look(b, null)); val colour = BodyLook.like(look(a, uv), look(b, uv)); val mixed = BodyLook.like(look(a, null), look(b, uv))
        println(String.format(java.util.Locale.US, "equally bright, red and blue: likeness in grey %.2f, in colour %.2f, one of each %.2f", grey, colour, mixed))
        assertEquals(1.0, grey, 1e-3); assertTrue(colour < 0.5); assertEquals(grey, mixed, 1e-3); assertEquals(1.0, BodyLook.like(look(a, uv), look(a, uv)), 1e-3)
    }

    /** D-063: somebody not seen for half a second; then two stand where they should be, the stranger a little nearer to the place. */
    @Test fun somebodyLostIsFoundAgainByTheirColour() {
        val red = FloatArray(48) { if (it % 8 == if (it < 16) 3 else 1) 1f else 0f }; val blue = FloatArray(48) { if (it % 8 == if (it < 16) 3 else 6) 1f else 0f }
        fun kept(weight: Double, planes: Int, otherLens: Boolean = false): Boolean {
            val t = ObjectTracker(FollowConfig().tracker.copy(lostLook = weight)); var before = -1; var after = -2
            fun ob(x: Double, l: FloatArray) = Observation(x, 80.0, 20.0, 50.0, look = l.copyOf(16 * planes))
            for (f in 0 until 60) {
                if (otherLens && f == 40) t.forgetColour()
                val tf = t.update(if (f < 30) listOf(ob(60.0 + f, red)) else if (f < 45) emptyList() else listOf(ob(62.0 + f, blue), ob(55.0 + f, red)), null, f * dt, 320, 240)
                if (f == 29) before = tf.tracks.single { it.seen }.id
                if (f == 59) after = tf.tracks.filter { it.seen }.minBy { kotlin.math.abs(it.x - 114) }.id
            }
            return before == after
        }
        println("found again by the right person: with colour ${kept(2.0, 3)}, in grey ${kept(2.0, 1)}, without the look ${kept(0.0, 3)}")
        assertTrue(kept(2.0, 3)); assertEquals(false, kept(0.0, 3))
        assertEquals("after a change of lens as in grey", kept(2.0, 1), kept(2.0, 3, otherLens = true))
    }

    /** D-063: somebody is behind something for 2.3 s; meanwhile the lens changes and shows every colour differently: still the same number. */
    @Test fun anotherLensDoesNotHideSomebody() {
        val n = 320 * 240
        fun kept(told: Boolean): Boolean {
            val o = ObjectFollower(FollowConfig().noScene()); var before = -1; var after = -2
            for (f in 0 until 130) {
                val t = T(60.0 + f, 80.0, 16.0, 40.0, 1.0); val l = if (f in 30 until 100) emptyList() else listOf(t)
                val shift = if (f >= 60) 25 else 0; val uv = ByteArray(2 * n) { (128 + if (it < n) shift else -shift).toByte() }
                for (y in 80 until 120) for (c in t.x.toInt() until (t.x + t.w).toInt()) { uv[y * 320 + c] = (110 + shift).toByte(); uv[n + y * 320 + c] = (160 - shift).toByte() }
                if (told && f == 60) o.forgetColour()
                o.onFrame(f * dt, null, null, flow(l), false, 320, 240, null, work = picture(l), chroma = uv)
                o.onPass(DetectorPass(f * dt, l.map { DetectedBox(it.x, it.y, it.x + it.w, it.y + it.h, 0.8, it.kind) }, doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                val now = o.now(f * dt); if (f == 28) before = numberOf(t, now) ?: -1; if (f == 125) after = numberOf(t, now) ?: -2
            }
            println("another lens while hidden for 2.3 s, the app ${if (told) "forgets" else "keeps"} the colours: #$before, then #$after"); return before == after
        }
        assertTrue(kept(true)); assertEquals("without it the colours say somebody else", false, kept(false))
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
            val now = numbers(FollowConfig()); val before = numbers(FollowConfig().noScene().let { it.copy(tracker = it.tracker.copy(refindS = 0.0, lostKeepsSize = false)) })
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

    /** D-064: ... and comes out on the other side after a second, first as a sliver, which fits nobody and starts a track: once whole it is them. Somebody else, half as tall, is not. */
    @Test fun whoComesOutAsASliverGetsTheirNumberBack() {
        fun same(cfg: FollowConfig, tall: Double = 50.0): Boolean {
            val o = ObjectFollower(cfg); var first: Int? = null; var last: Int? = null
            for (f in 0 until 110) {
                val x = 40.0 + 1.5 * f; val a = if (x < 138) x else maxOf(x, 170.0); val z = if (x < 138) minOf(x + 20, 138.0) else x + 20
                val h = if (x < 138) 50.0 else tall; val part = z - a
                // out of the last 3 px or less the detector makes nothing; a sliver is less tall, too
                val s = if (part <= 3) emptyList() else listOf(T(a, 140 - h * if (part < 10) 0.6 else 1.0, part, h * if (part < 10) 0.6 else 1.0, 1.5))
                o.onFrame(f * dt, null, null, flow(s), false, 320, 240, null, work = picture(s))
                o.onPass(DetectorPass(f * dt, s.map { DetectedBox(it.x, it.y, it.x + it.w, it.y + it.h, 0.8, it.kind) }, doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                val now = o.now(f * dt).filter { it.moves && it.out.seen }; if (f == 40) first = now.single().id; if (f == 105) last = now.maxByOrNull { it.out.x }?.id
            }
            assertTrue("$first, $last", first != null && last != null); return first == last
        }
        val c = FollowConfig(); val without = same(c.copy(tracker = c.tracker.copy(refindYoungS = 0.0)))
        println("out from behind a pillar as a sliver first: their number again ${same(c)}, without the rule $without; somebody half as tall takes it: ${same(c, tall = 26.0)}")
        assertTrue(same(c)); assertTrue("it needs the rule", !without); assertTrue("somebody else", !same(c, tall = 26.0))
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
        // the scene (D-064) knows the parked car, too: the rule has to do it alone where there is none
        assertTrue("creeps, no scene", !shown(0.05, FollowConfig().noScene())); assertTrue("it needs the rule", shown(0.05, FollowConfig(thingBoxS = 99.0).noScene()))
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
        val now = parkedShown(FollowConfig()); val before = parkedShown(FollowConfig().noScene().copy(agree = 0.0))
        println("a parked car people walk past in front of: shown on $now frames; without asking its box $before")
        assertEquals(0, now); assertTrue(before > 0)
    }

    /** D-062: the detector misses a walker for a third of a second. While the picture still shows them their box stays; when they are gone from it, the box goes at the first miss. */
    @Test fun aBoxStaysAsLongAsThePictureShowsTheObject() {
        fun shown(gone: Boolean, cfg: FollowConfig = FollowConfig()): Int {
            val o = ObjectFollower(cfg); var n = 0
            for (f in 0 until 50) {
                val t = T(60.0 + 1.5 * f, 80.0, 20.0, 50.0, 1.5); val miss = f in 40..49; val s = if (miss && gone) emptyList() else listOf(t)
                o.onFrame(f * dt, null, null, flow(s), false, 320, 240, null, work = picture(s))
                o.onPass(DetectorPass(f * dt, if (miss) emptyList() else listOf(DetectedBox(t.x, t.y, t.x + t.w, t.y + t.h, 0.8, t.kind)), doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                if (miss && o.now(f * dt).any { it.out.seen && kotlin.math.abs(it.out.cx - t.x - 10) < 6 }) n++
            }
            return n
        }
        val c = FollowConfig(); val blind = c.noScene().copy(tracker = c.tracker.copy(lookAtMiss = false))
        println("missed for 10 frames: box on ${shown(false)} while still in the picture, ${shown(true)} when gone from it; without looking (0.9.9) ${shown(false, blind)} and ${shown(true, blind)}")
        assertEquals(10, shown(false)); assertEquals(0, shown(true))
        assertTrue("it needs the rule", shown(false, blind) < 10 && shown(true, blind) > 0)
    }

    /** D-062: a crop shows a part of a person: neither is the piece in it their box, nor were they missed where they were not looked for. */
    @Test fun aPieceAtTheEdgeOfACropIsNotTheObject() {
        val o = ObjectFollower(FollowConfig()); var id: Int? = null
        for (f in 0 until 60) {
            val t = T(60.0 + 1.0 * f, 80.0, 20.0, 50.0, 1.0); val crop = f in 30..36
            o.onFrame(f * dt, null, null, flow(listOf(t)), false, 320, 240, null, work = picture(listOf(t)))
            // the crop ends in the middle of the person: the detector's box ends there too
            val right = if (crop) t.x + 10 else 320.0
            o.onPass(DetectorPass(f * dt, listOf(DetectedBox(t.x, t.y, minOf(t.x + t.w, right), t.y + t.h, 0.8, t.kind)), doubleArrayOf(0.0, 0.0, right, 240.0)))
            val n = o.now(f * dt).filter { it.moves && it.out.seen }
            if (f == 25) id = n.single().id
            if (f > 25 && f !in 35..36) { assertEquals("frame $f: one box, the same number", listOf(id), n.map { it.id }); assertEquals("frame $f: as wide as before", 20.0, n[0].out.w, 2.0) }
        }
    }

    /** D-062: how far a box has to go: with a camera that stands still, less; a camera that turns adds its error to where the box was. */
    @Test fun aSmallStepProvesMoreWithASteadyCamera() {
        fun shown(step: Double, pan: Double, cfg: FollowConfig = FollowConfig()): Boolean {
            val o = ObjectFollower(cfg); var any = false
            for (f in 0 until 40) {
                // the far person shifts their box by [step] in the 20th frame; no flow, as its own noise is larger; the picture goes by [pan] px a frame
                val x = 150.0 + pan * f + if (f >= 20) step else 0.0; val t = T(x, 80.0, 4.0, 10.0, 0.0)
                val h = if (pan == 0.0 || f == 0) null else doubleArrayOf(1.0, 0.0, pan, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
                o.onFrame(f * dt, h, null, flow(emptyList()), false, 320, 240, null, work = picture(listOf(t), if (pan == 0.0) null else pan * f))
                o.onPass(DetectorPass(f * dt, listOf(DetectedBox(t.x, t.y, t.x + t.w, t.y + t.h, 0.8, t.kind)), doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                any = any || o.now(f * dt).any { it.moves }
            }
            return any
        }
        assertTrue("1.2 px, steady", shown(1.2, 0.0)); assertTrue("0.6 px is the detector's own error", !shown(0.6, 0.0))
        assertTrue("1.2 px while the camera turns", !shown(1.2, 2.0)); assertTrue("3 px while it turns", shown(3.0, 2.0))
        assertTrue("it needs the rule", !shown(1.2, 0.0, FollowConfig(stillMovePx = 1.5, stillMoveSizes = 0.25)))
    }

    /** D-062: a car comes closer in a queue: other cars touch its box all the time. Somebody who walks past in front of a parked one takes a part of one side only. */
    @Test fun aCarThatGrowsInAQueueMoves() {
        fun shown(queue: Boolean, cfg: FollowConfig = FollowConfig()): Boolean {
            val o = ObjectFollower(cfg); var any = false
            for (f in 0 until 60) {
                val k = if (queue) 1 + 0.5 * f / 60 else 1.0; val w = 24 * k; val h = 16 * k
                val car = DetectedBox(160 - w / 2, 120 - h / 2, 160 + w / 2, 120 + h / 2, 0.8, ObjectKind.VEHICLE)
                val px = 140.0 + 0.7 * f; val covers = !queue && px + 8 > car.x0 && px < car.x1
                val other = if (queue) DetectedBox(car.x1 - 1, car.y0, car.x1 + 20, car.y1, 0.8, ObjectKind.VEHICLE) else DetectedBox(px, 100.0, px + 8, 135.0, 0.8, ObjectKind.PERSON)
                // the person in front hides the car's left end, then its right one
                val seen = if (covers && px <= car.x0 + 4) DetectedBox(px + 8, car.y0, car.x1, car.y1, 0.8, car.kind) else if (covers && px + 8 >= car.x1 - 4) DetectedBox(car.x0, car.y0, px, car.y1, 0.8, car.kind) else car
                o.onFrame(f * dt, null, null, flow(emptyList()), false, 320, 240, null, work = picture(listOf(T(car.x0, car.y0, w, h, 0.0), T(other.x0, other.y0, other.w, other.h, 0.0, top = 90, low = 90))))
                o.onPass(DetectorPass(f * dt, listOf(seen, other), doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                any = any || o.now(f * dt).any { it.moves && it.kind == ObjectKind.VEHICLE && kotlin.math.abs(it.out.cx - 160) < 8 }
            }
            return any
        }
        assertTrue("comes closer", shown(true)); assertTrue("parked", !shown(false))
        assertTrue("it needs the rule", !shown(true, FollowConfig(touchedGrow = 0.0)))
    }

    /** D-062: dropped frames make every step longer; a standing person's noise is not a walk for that. */
    @Test fun droppedFramesDoNotMakeAStandingPersonWalk() {
        fun shown(px: Double, every: Int): Boolean {
            val o = ObjectFollower(FollowConfig()); var any = false
            for (f in 0 until 60 / every) {
                val t = T(100.0, 80.0, 20.0, 50.0, px * every) // the flow between two pictures [every] frames apart
                o.onFrame(f * every * dt, null, null, flow(listOf(t)), true, 320, 240, null, work = picture(listOf(t)), pairS = every / 30.0)
                o.onPass(DetectorPass(f * every * dt, listOf(DetectedBox(t.x + px * f * every, t.y, t.x + t.w + px * f * every, t.y + t.h, 0.8, t.kind)), doubleArrayOf(0.0, 0.0, 320.0, 240.0)))
                any = any || o.now(f * every * dt).any { it.moves }
            }
            return any
        }
        for (every in 1..3) { assertTrue("every $every. frame: 0.25 px a frame is no walk from a travelling camera", !shown(0.25, every)); assertTrue("0.6 is", shown(0.6, every)) }
    }
}
