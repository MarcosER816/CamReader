package com.motionscout.motion

import com.motionscout.testing.TestOpenCv
import com.motionscout.testing.WalkScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.opencv.imgcodecs.Imgcodecs

/**
 * D-040: a camera walking forward sees near things move against the far background (parallax). One homography can't
 * remove that, so the change and flow stages report them. Static points move along lines through the epipole (the
 * focus of expansion); things that really move leave those lines.
 */
class ParallaxTest {
    @Before fun load() = TestOpenCv.load()

    /** [shown]: like [recall], boxes kept at their predicted place counted too (what the screen shows, D-041). */
    class Score(val falsePerFrame: Double, val recall: List<Double>, val epipoleFrames: Int, val frames: Int, val epipoleErrPx: Double?,
                val shown: List<Double> = emptyList()) {
        override fun toString() = "false blobs/frame %.2f, mover recall %s (shown %s), frames with an epipole %d of %d, epipole error median %s work px".format(
            falsePerFrame, recall.joinToString { "%.2f".format(it) }, shown.joinToString { "%.2f".format(it) }, epipoleFrames, frames, epipoleErrPx?.let { "%.1f".format(it) } ?: "-")
    }

    internal fun run(cfg: MotionConfig, scene: WalkScene, frames: Int = 60, dump: String? = null,
                     gyro: ((Long, Long) -> DoubleArray?)? = null, hFovDeg: Double = 96.9,
                     accel: ((Long, Long) -> List<com.motionscout.pipeline.GyroSample>)? = null): Score {
        val engine = MotionEngine(cfg, hFovFor = { if (gyro == null) null else hFovDeg }, gyro = gyro, accel = accel)
        val k = scene.width.toDouble() / cfg.workWidth
        var falses = 0; var evaluated = 0; var epi = 0; val errs = ArrayList<Double>(); val pars = ArrayList<Double>()
        val hits = IntArray(scene.layers.count { it.mover }); val seenIn = IntArray(hits.size); val shownHits = IntArray(hits.size)
        for (i in 0 until frames) {
            val f = scene.frame(i)
            if (dump != null && i % 20 == 0) { val m = org.opencv.core.Mat(scene.height, scene.width, org.opencv.core.CvType.CV_8U); m.put(0, 0, f.luma()); Imgcodecs.imwrite("$dump/walk_$i.png", m) }
            val r = engine.process(f) ?: continue
            if (i < 10) continue
            evaluated++
            r.parallaxPx?.let { pars += it }
            r.epipole?.let { e ->
                epi++
                val t = scene.epipole(i, minOf(i, cfg.epipoleBaselineFrames))
                if (kotlin.math.abs(e[2]) > 1e-9 && kotlin.math.abs(t[2]) > 1e-9) errs += kotlin.math.hypot(e[0] / e[2] - t[0] / t[2] / k, e[1] / e[2] - t[1] / t[2] / k)
            }
            val boxes = scene.moverBoxes(i).map { b -> DoubleArray(4) { b[it] / k } }
            val tol = 3.0
            fun inBox(b: DoubleArray, x: Double, y: Double) = x >= b[0] - tol && x <= b[2] + tol && y >= b[1] - tol && y <= b[3] + tol
            val seen = r.blobs.filter { it.missed == 0 }
            if (System.getenv("MOTIONSCOUT_DEBUG") != null && cfg.parallaxFilter && i % 5 == 0) {
                val ep = r.epipole?.let { e -> if (kotlin.math.abs(e[2]) > 1e-9) "%.1f,%.1f".format(e[0] / e[2], e[1] / e[2]) else "inf" }
                println("frame $i epipole $ep movers ${boxes.joinToString { b -> b.joinToString(",") { "%.0f".format(it) } }} thr %.2f".format(r.thresholdPx))
                for (bl in seen) println("   blob ${bl.source} c %.1f,%.1f size %.0fx%.0f v %.2f,%.2f age ${bl.age}".format(bl.cx, bl.cy, bl.w, bl.h, bl.flowDx, bl.flowDy))
                for (bl in r.parallaxHidden.filter { it.missed == 0 }) println("   hidden ${bl.source} c %.1f,%.1f v %.2f,%.2f".format(bl.cx, bl.cy, bl.flowDx, bl.flowDy))
                for (bl in r.candidates) println("   cand ${bl.source} c %.1f,%.1f".format(bl.cx, bl.cy))
            }
            falses += seen.count { bl -> boxes.none { inBox(it, bl.cx, bl.cy) } }
            for ((j, b) in boxes.withIndex()) {
                if (b[2] < 4 || b[0] > cfg.workWidth - 4) continue // outside the view
                seenIn[j]++
                if (seen.any { inBox(b, it.cx, it.cy) }) hits[j]++
                if (r.blobs.any { inBox(b, it.cx, it.cy) }) shownHits[j]++
            }
        }
        engine.close()
        if (pars.isNotEmpty()) println("  fresh epipoles ${pars.size}, inlier parallax median %.2f, p10 %.2f, p90 %.2f work px".format(pars.sorted()[pars.size / 2], pars.sorted()[pars.size / 10], pars.sorted()[pars.size * 9 / 10]))
        return Score(falses.toDouble() / evaluated.coerceAtLeast(1), hits.indices.map { if (seenIn[it] == 0) Double.NaN else hits[it].toDouble() / seenIn[it] }, epi, evaluated,
            errs.sorted().getOrNull(errs.size / 2), hits.indices.map { if (seenIn[it] == 0) Double.NaN else shownHits[it].toDouble() / seenIn[it] })
    }

    /** D-041: which tracker rule costs what in these scenes (MOTIONSCOUT_VARIANTS=1; informational). */
    @Test fun trackerVariants() {
        if (System.getenv("MOTIONSCOUT_VARIANTS") == null) return
        val base = MotionConfig()
        val v = linkedMapOf("v0.2.6" to base.d040Tracker(), "v0.2.7" to base.d041Tracker(), "D-042" to base,
            "gaps 2 (M-of-N)" to base.copy(tentativeMaxMissed = 2), "Hungarian" to base.copy(hungarian = true),
            "weak blobs" to base.copy(weakBlobs = true), "no seldom-seen deletion" to base.copy(minTrackHitRate = 0.0))
        for ((n, c) in v) {
            println("variant $n: standing ${run(c, WalkScene(walkPerFrame = 0.0))}")
            println("variant $n: walking  ${run(c, WalkScene())}")
        }
    }

    /** D-043 exploration (MOTIONSCOUT_GYRO_EXPLORE=1; informational). */
    @Test fun gyroEpipoleExplore() {
        if (System.getenv("MOTIONSCOUT_GYRO_EXPLORE") == null) return
        val c = MotionConfig()
        val off = c.gyroTimeOffsetNs
        for (shake in listOf(1.0, 6.0)) for (speed in listOf(0.047, 0.02)) {
            val sc = WalkScene(walkPerFrame = speed, shake = shake)
            val tag = "shake $shake walk ${"%.1f".format(speed * 30)} m/s"
            println("$tag, fitted plane:          ${run(c.copy(epipoleGyro = false), sc, gyro = sc.gyro(off))}")
            println("$tag, fitted plane + steps:  ${run(c.copy(epipoleGyro = false), sc, gyro = sc.gyro(off), accel = sc.accel())}")
            println("$tag, gyro + steps:          ${run(c, sc, gyro = sc.gyro(off), accel = sc.accel())}")
            println("$tag, gyro + steps, fov +3 %: ${run(c, sc, gyro = sc.gyro(off), hFovDeg = 96.9 * 1.03, accel = sc.accel())}")
            println("$tag, gyro + steps, 4 ms late: ${run(c, sc, gyro = sc.gyro(off, 4_000_000), accel = sc.accel())}")
            println("$tag, no filter:             ${run(c.copy(parallaxFilter = false), sc, gyro = sc.gyro(off))}")
        }
        for (shake in listOf(1.0, 6.0)) {
            val sc = WalkScene(walkPerFrame = 0.0, shake = shake)
            println("shake $shake standing, gyro + steps: ${run(c, sc, gyro = sc.gyro(off), accel = sc.accel())}")
            println("shake $shake standing, no filter:    ${run(c.copy(parallaxFilter = false), sc, gyro = sc.gyro(off))}")
        }
    }

    /**
     * D-043: while the accelerometer shows steps, the gyro's rotation gives the epipole from every feature. A slow walk
     * (0.6 m/s) leaves little parallax off the main planes, so the fitted plane often finds no epipole and the parallax
     * boxes stay; a phone in a walking hand shakes ≈ 40°/s (shake 6). Standing, nothing changes.
     */
    @Test fun walkingWithStepsAndTheGyro() {
        val c = MotionConfig(); val off = c.gyroTimeOffsetNs
        for (shake in listOf(1.0, 6.0)) {
            val sc = WalkScene(walkPerFrame = 0.02, shake = shake)
            val plane = run(c, sc, gyro = sc.gyro(off)) // no accelerometer: the fitted plane, as in v0.2.8
            val gyro = run(c, sc, gyro = sc.gyro(off), accel = sc.accel())
            val none = run(c.copy(parallaxFilter = false), sc, gyro = sc.gyro(off))
            println("slow walk, shake $shake, no filter:              $none")
            println("slow walk, shake $shake, fitted plane (v0.2.8):  $plane")
            println("slow walk, shake $shake, steps + gyro (D-043):   $gyro")
            assertTrue("epipole in ≥ 90 % of frames while walking (${gyro.epipoleFrames} of ${gyro.frames})", gyro.epipoleFrames >= 0.9 * gyro.frames)
            assertTrue("fewer false boxes than the fitted plane (${plane.falsePerFrame} → ${gyro.falsePerFrame})", gyro.falsePerFrame <= 0.8 * plane.falsePerFrame)
            assertTrue("more accurate epipole (${plane.epipoleErrPx} → ${gyro.epipoleErrPx})", gyro.epipoleErrPx!! < plane.epipoleErrPx!!)
        }
        val fast = WalkScene(shake = 6.0)
        val fastGyro = run(c, fast, gyro = fast.gyro(off), accel = fast.accel())
        val fastLate = run(c, fast, gyro = fast.gyro(off, 4_000_000), accel = fast.accel(), hFovDeg = 96.9 * 1.02)
        println("walk 1.4 m/s, shake 6, steps + gyro:                    $fastGyro")
        println("walk 1.4 m/s, shake 6, steps + gyro, 4 ms late, fov +2 %: $fastLate")
        assertTrue("1.4 m/s walk: few false boxes (${fastGyro.falsePerFrame})", fastGyro.falsePerFrame <= 0.2)
        assertTrue("gyro errors cost little (${fastLate.falsePerFrame})", fastLate.falsePerFrame <= 0.3)
        // Standing with the accelerometer: no steps, so exactly the v0.2.8 behaviour (no epipole).
        val still = WalkScene(walkPerFrame = 0.0, shake = 6.0)
        val stand = run(c, still, gyro = still.gyro(off), accel = still.accel())
        val standOff = run(c.copy(parallaxFilter = false), still, gyro = still.gyro(off))
        println("standing, shake 6, steps + gyro: $stand")
        assertEquals("no epipole while standing", 0, stand.epipoleFrames)
        assertEquals(standOff.falsePerFrame, stand.falsePerFrame, 1e-9)
        assertEquals(standOff.recall, stand.recall)
    }

    @Test fun walkingForward() {
        val dump = System.getenv("MOTIONSCOUT_DUMP")
        val off = run(MotionConfig(parallaxFilter = false), WalkScene(), dump = dump)
        val on = run(MotionConfig(parallaxFilter = true), WalkScene())
        println("walking, parallax filter off: $off")
        println("walking, parallax filter on:  $on")
        // Movers: person at 9 m and small object at 15 m (both cross close to the horizon through the heading point,
        // nearly along their epipolar lines), car at 7 m crossing the walking path.
        assertTrue("false blobs must drop at least 5× (${off.falsePerFrame} → ${on.falsePerFrame})", on.falsePerFrame <= 0.2 * off.falsePerFrame && on.falsePerFrame <= 0.5)
        assertTrue("epipole in ≥ 90 % of frames (${on.epipoleFrames} of ${on.frames})", on.epipoleFrames >= 0.9 * on.frames)
        assertTrue("epipole within 10 work px of the true heading (${on.epipoleErrPx})", on.epipoleErrPx!! <= 10.0)
        assertTrue("the car crossing the path is still found (${on.recall[2]})", on.recall[2] >= 0.75)
    }

    @Test fun standingStillIsUnchanged() {
        val off = run(MotionConfig(parallaxFilter = false), WalkScene(walkPerFrame = 0.0))
        val on = run(MotionConfig(parallaxFilter = true), WalkScene(walkPerFrame = 0.0))
        println("standing (handheld sway), parallax filter off: $off")
        println("standing (handheld sway), parallax filter on:  $on")
        assertEquals("no epipole while standing", 0, on.epipoleFrames)
        assertEquals(off.falsePerFrame, on.falsePerFrame, 1e-9)
        assertEquals(off.recall, on.recall)
        assertTrue("few false blobs while standing (${on.falsePerFrame})", on.falsePerFrame <= 0.2)
    }
}
