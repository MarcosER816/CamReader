package com.motionscout.capture

import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.track.ObjectTracker
import com.motionscout.track.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Phase 6 state machine (D-049) with a fake camera controller: MASTER_PROMPT Phase 6 proof, second bullet (happy path,
 * object lost mid-zoom, two new objects, timeouts) plus the aim fallback. The scene is simulated in the survey view
 * (320 × 240 at 0.6×); a frame at zoom z shows it scaled by z / 0.6 about the centre, as CONTROL_ZOOM_RATIO does. The
 * real Phase 4 tracker runs on it; a zoom step hands the tracker the scale homography, as the motion stage does
 * (withZoom / the lens-switch bridge, Phase 6 task 3). Stills: 4096 × 3072, rotation 90 like the analysis frames, so a
 * box maps by × 12.8: the expected box in the still is the true box × 12.8, independent of StillMapping. The motion boxes
 * carry 0.7 px of noise per edge (survey px; a 10 × 24 px person) and their own velocity, as Phase 2's blobs do.
 */
class AutoCaptureTest {
    private val w = 320; private val h = 240
    private val survey = 0.6; private val tele = 2.4
    private val dtNs = 33_333_333L

    /** An object in the survey view: centre at time t (s) and size, seen from [from] to [until] (s). */
    private class Obj(val x0: Double, val y0: Double, val vx: Double, val vy: Double, val bw: Double, val bh: Double, val from: Double = 0.0, val until: Double = 1e9) {
        fun at(t: Double) = doubleArrayOf(x0 + vx * t, y0 + vy * t)
    }

    /** Fake CameraX: a zoom shows after [zoomFrames] frames, AF answers after [focusFrames], the still after [stillFrames]. */
    private class FakeCamera(start: Double) : CaptureCamera {
        var zoom = start; private set
        var zoomFrames = 10; var focusFrames = 3; var stillFrames = 4
        var answersZoom = true; var answersFocus = true; var answersStill = true; var stillLateFrames = -1; var hasAf = true
        val zoomCalls = ArrayList<Double>(); var focusCalls = 0; var stillCalls = 0
        private var pendingZoom: Pair<Double, Int>? = null
        private var pendingFocus: Pair<(Boolean) -> Unit, Int>? = null
        private var pendingStill: Pair<(StillResult) -> Unit, Int>? = null
        override fun setZoom(ratio: Double) { zoomCalls += ratio; if (answersZoom) pendingZoom = ratio to zoomFrames }
        override fun focus(trackId: Int, xNorm: Double, yNorm: Double, done: (Boolean) -> Unit): Boolean {
            if (!hasAf) return false
            focusCalls++; if (answersFocus) pendingFocus = done to focusFrames
            return true
        }
        override fun takePicture(done: (StillResult) -> Unit) {
            stillCalls++
            if (answersStill) pendingStill = done to stillFrames else if (stillLateFrames >= 0) pendingStill = done to stillLateFrames
        }
        /** Start of a frame: the zoom that frame shows. */
        fun beginFrame() { pendingZoom = pendingZoom?.let { (z, n) -> if (n <= 1) { zoom = z; null } else z to n - 1 } }
        /** After the frame was handled: callbacks that are due, with the exposure time of this frame. */
        fun endFrame(ts: Long) {
            pendingFocus?.let { (cb, n) -> if (n <= 1) { pendingFocus = null; cb(true) } else pendingFocus = cb to n - 1 }
            pendingStill?.let { (cb, n) -> if (n <= 1) { pendingStill = null; cb(StillResult.Ok(Still(ByteArray(0), 4096, 3072, 90, ts))) } else pendingStill = cb to n - 1 }
        }
    }

    private class Run(val auto: AutoCapture, val cam: FakeCamera, val jobs: List<CaptureJob>, val states: List<CaptureState>, val truthAt: (Long, Int) -> RectD?)

    /**
     * Runs [frames] frames. Observations: each visible object's box at the frame's zoom (centre inside the frame), a
     * Phase 2 id per zoom step, reported once Phase 2 has seen it 3 frames (it restarts its tracks on a lens switch).
     */
    private fun run(objs: List<Obj>, frames: Int, cfg: AutoCaptureConfig = AutoCaptureConfig(), label: Boolean = true, labelCls: AppClass = AppClass.PERSON,
                    /** The class of each object by its index (the track's nearest object); null: [labelCls] for all. */
                    labelOf: ((Int) -> AppClass)? = null, vanishOnZoom: Boolean = false,
                    shrinkAfterZoom: Double = 0.0, dedup: com.motionscout.gallery.DedupCheck? = null, filter: CaptureFilter = CaptureFilter(),
                    setup: (FakeCamera) -> Unit = {}): Run {
        val cam = FakeCamera(survey).also(setup)
        val jobs = ArrayList<CaptureJob>()
        val states = arrayListOf(CaptureState.SURVEY)
        val auto = AutoCapture(cam, survey, tele, zoomLatencyMs = 340.0, sensorAspect = 4.0 / 3.0, cfg = cfg, onTransition = { _, to -> states += to }) { jobs += it }
        auto.setEnabled(true)
        auto.dedup = dedup
        auto.filter = filter
        val tracker = ObjectTracker()
        val rnd = java.util.Random(49)
        var lastZoom = survey
        var epoch = 0
        val seenIn = IntArray(objs.size)
        val zoomAt = HashMap<Long, Double>()
        var framesZoomed = 0
        fun boxAt(o: Obj, t: Double, z: Double): RectD {
            val c = o.at(t); val s = z / survey
            val cx = w / 2.0 + (c[0] - w / 2.0) * s; val cy = h / 2.0 + (c[1] - h / 2.0) * s
            return RectD(cx - o.bw * s / 2, cy - o.bh * s / 2, cx + o.bw * s / 2, cy + o.bh * s / 2)
        }
        for (i in 0 until frames) {
            val ts = i * dtNs; val t = ts / 1e9
            cam.beginFrame()
            val z = cam.zoom
            zoomAt[ts] = z
            var hm: DoubleArray? = null
            if (z != lastZoom) {
                val s = z / lastZoom; val cx = w / 2.0; val cy = h / 2.0
                hm = doubleArrayOf(s, 0.0, cx * (1 - s), 0.0, s, cy * (1 - s), 0.0, 0.0, 1.0)
                epoch++; seenIn.fill(0); lastZoom = z
            }
            if (z != survey) framesZoomed++ else framesZoomed = 0
            val obs = ArrayList<Observation>()
            objs.forEachIndexed { k, o ->
                if (t < o.from || t > o.until || (vanishOnZoom && cam.zoomCalls.isNotEmpty())) return@forEachIndexed
                // the motion blob: the true box with 0.7 px (survey px) of noise on every edge
                val n = 0.7 * z / survey
                val tb0 = boxAt(o, t, z)
                // [shrinkAfterZoom]: the blob covers less of the object every frame after the zoom (fragments), to 20 %
                val f = if (z == survey) 1.0 else max(0.2, 1 - shrinkAfterZoom * framesZoomed)
                val tb = RectD(tb0.cx - tb0.width * f / 2, tb0.cy - tb0.height * f / 2, tb0.cx + tb0.width * f / 2, tb0.cy + tb0.height * f / 2)
                val b = RectD(tb.left + n * rnd.nextGaussian(), tb.top + n * rnd.nextGaussian(), tb.right + n * rnd.nextGaussian(), tb.bottom + n * rnd.nextGaussian())
                if (b.cx !in 0.0..w.toDouble() || b.cy !in 0.0..h.toDouble()) return@forEachIndexed
                seenIn[k]++
                if (seenIn[k] < 3) return@forEachIndexed
                val l = max(0.0, b.left); val r = min(w.toDouble(), b.right); val tp = max(0.0, b.top); val bt = min(h.toDouble(), b.bottom)
                // with the blob's own motion, px/s at this zoom, as Phase 2's residual flow gives it
                obs += Observation(l, tp, r - l, bt - tp, hint = 1000 * epoch + k, priorHits = seenIn[k], vx = o.vx * z / survey, vy = o.vy * z / survey)
            }
            val tf = tracker.update(obs, hm, ts, w, h, null, hm)
            fun clsOf(tr: com.motionscout.track.TrackOut): AppClass = labelOf?.let { f ->
                f(objs.indices.minBy { k -> val b = boxAt(objs[k], t, z); hypot(b.cx - tr.cx, b.cy - tr.cy) })
            } ?: labelCls
            val labels = if (label) tf.tracks.associate { tr -> val c = clsOf(tr); tr.id to TrackLabel(c, if (c == AppClass.UNKNOWN) 0.0 else 3.0, Region.GROUND, c.label, 0) } else emptyMap()
            auto.onFrame(CaptureFrame(tf, z, if (z >= tele) "4" else if (z >= 1.0) "2" else "3", 9.0, 90, labels))
            cam.endFrame(ts)
        }
        // true box of object k at the frame time ts, in the still (× 12.8)
        val truth = { ts: Long, k: Int -> zoomAt[ts]?.let { z -> boxAt(objs[k], ts / 1e9, z) }?.let { b -> RectD(b.left * 12.8, b.top * 12.8, b.right * 12.8, b.bottom * 12.8) } }
        return Run(auto, cam, jobs, states, truth)
    }

    private fun iou(a: RectD, b: RectD) = a.intersect(b).area() / (a.area() + b.area() - a.intersect(b).area())
    private fun contains(outer: CropPlan, b: RectD) = outer.left <= b.left && outer.top <= b.top && outer.right >= b.right && outer.bottom >= b.bottom

    @Test fun happyPath() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150)
        println("states ${r.states}  zooms ${r.cam.zoomCalls}  summary ${r.auto.summary()}")
        assertEquals(listOf(CaptureState.SURVEY, CaptureState.CANDIDATE, CaptureState.ZOOMING, CaptureState.CAPTURING, CaptureState.COOLDOWN, CaptureState.SURVEY), r.states)
        val job = r.jobs.single()
        assertEquals("optical max: centred and slow", tele, job.plan!!.zoom, 1e-9)
        assertEquals(tele, job.frame.zoom!!, 1e-9)
        assertEquals(listOf(tele, survey), r.cam.zoomCalls)
        assertEquals("AF before the still", 1, r.cam.focusCalls)
        val truth = r.truthAt(job.still.timestampNs, 0)!!
        val crop = CropPlanner.plan(job.boxInStill, 4096, 3072, 90)
        println("still box ${job.boxInStill}  truth $truth  IoU ${iou(job.boxInStill, truth)}  σ ${job.predictSigmaPx} px  crop $crop")
        assertTrue("IoU ${iou(job.boxInStill, truth)}", iou(job.boxInStill, truth) > 0.7)
        assertTrue("the crop holds the whole object", contains(crop, truth))
        assertEquals(1, r.auto.status.captured)
        assertTrue("captured once", r.auto.isCaptured(job.trackId))
        for (k in listOf("CANDIDATE", "ZOOMING", "CAPTURING")) assertTrue("time in $k", k in job.stateMs)
    }

    @Test fun objectLostMidZoomSavesNothing() {
        // the object is gone from the moment the zoom is asked for
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, vanishOnZoom = true)
        val s = r.auto.summary()
        println("states ${r.states}  summary $s")
        assertTrue(r.jobs.isEmpty())
        assertEquals(0, r.cam.stillCalls)
        assertTrue(s.aborts.keys.toString(), s.aborts.keys.any { it == "not seen again after zooming" || it == "lost mid-zoom" })
        assertEquals("back to survey", survey, r.cam.zoom, 1e-9)
        assertEquals(CaptureState.SURVEY, r.auto.status.state)
    }

    /**
     * Review pass (D-049): after the zoom the track follows a blob that shrinks to fragments of the object (on the
     * replay: 14×30 → 3×5 px, then another object). Its size against the plan's (× the zoom) leaves 2.5×: nothing saved.
     */
    @Test fun targetThatShrinksAfterTheZoomSavesNothing() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, shrinkAfterZoom = 0.12)
        val s = r.auto.summary()
        println("states ${r.states}  summary $s")
        assertTrue("no capture: ${r.jobs.size}", r.jobs.isEmpty())
        // every attempt (the object can come back as a new track after a zoom) ends at the guard
        assertTrue(s.aborts.toString(), (s.aborts["size changed after zooming"] ?: 0) >= 1 && s.aborts.keys == setOf("size changed after zooming"))
        // the same run without the shrink captures (happyPath): the guard is what stopped it
        assertEquals(1, run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150).jobs.size)
    }

    /** Phase 9 (D-052): a class the user turned off in its region is never attempted; other classes still are. */
    @Test fun classTurnedOffInItsRegionIsNotAttempted() {
        val person = Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)
        val off = com.motionscout.settings.AppSettings().withClass(Region.GROUND, AppClass.PERSON, false)
        val r = run(listOf(person), 150, filter = CaptureFilter(allow = off::captureAllowed))
        assertTrue(r.jobs.isEmpty())
        assertEquals(0, r.auto.summary().attempts)
        assertTrue(r.cam.zoomCalls.isEmpty())
        // persons in the sky (or cars on the ground) off: a person on the ground is still captured
        val other = com.motionscout.settings.AppSettings().withClass(Region.SKY, AppClass.PERSON, false).withClass(Region.GROUND, AppClass.CAR, false)
        assertEquals(1, run(listOf(person), 150, filter = CaptureFilter(allow = other::captureAllowed)).jobs.size)
    }

    /** Phase 9: the smallest object, in px of a 1280-wide frame: the 10 × 24 px person at 320 wide is 40 px there. */
    @Test fun objectsUnderTheMinimumSizeAreNotAttempted() {
        val person = Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)
        assertEquals(1, run(listOf(person), 150, filter = CaptureFilter(minObjectPx = 32)).jobs.size)
        val r = run(listOf(person), 150, filter = CaptureFilter(minObjectPx = 64))
        assertTrue(r.jobs.isEmpty())
        assertEquals(0, r.auto.summary().attempts)
    }

    /** Phase 9: the zoom cap replaces the optical maximum in the plan; the capture still happens, at the cap. */
    @Test fun zoomCapLimitsThePlan() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, filter = CaptureFilter(maxZoom = 1.5))
        val job = r.jobs.single()
        println("capped: plan ${job.plan?.zoom}  zooms ${r.cam.zoomCalls}")
        assertEquals(1.5, job.plan!!.zoom, 1e-9)
        assertTrue(r.cam.zoomCalls.toString(), r.cam.zoomCalls.all { it <= 1.5 + 1e-9 })
        assertEquals(1.5, r.auto.zoomMax, 1e-9)
        // a cap under the survey zoom or above the optical maximum is clamped to them
        assertEquals(survey, run(emptyList(), 1, filter = CaptureFilter(maxZoom = 0.3)).auto.zoomMax, 1e-9)
        assertEquals(tele, run(emptyList(), 1, filter = CaptureFilter(maxZoom = 9.0)).auto.zoomMax, 1e-9)
    }

    /** Phase 7 (D-050): a track the gallery knows as captured before is never attempted. */
    @Test fun trackCapturedBeforeIsNotAttempted() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, dedup = { com.motionscout.gallery.DedupStatus.CAPTURED_BEFORE })
        assertTrue(r.jobs.isEmpty())
        assertEquals(0, r.auto.summary().attempts)
        assertTrue(r.cam.zoomCalls.isEmpty())
    }

    /** While the gallery has no answer CANDIDATE waits (dedupWaitNs), then goes on and counts the attempt unchecked. */
    @Test fun pendingGalleryWaitsThenCapturesUnchecked() {
        val base = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150).jobs.single()
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, dedup = { com.motionscout.gallery.DedupStatus.PENDING })
        val job = r.jobs.single()
        println("candidate ms: no gallery ${base.stateMs["CANDIDATE"]}, pending ${job.stateMs["CANDIDATE"]}")
        assertTrue(job.stateMs.getValue("CANDIDATE") >= AutoCaptureConfig().dedupWaitNs / 1e6 - 40)
        assertEquals(1, r.auto.summary().dedupUnchecked)
    }

    /** The gallery answers after a few frames: the capture goes on, checked. */
    @Test fun galleryAnswerInTimeIsChecked() {
        var calls = 0
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, dedup = {
            calls++; if (calls < 10) com.motionscout.gallery.DedupStatus.PENDING else com.motionscout.gallery.DedupStatus.NEW
        })
        assertEquals(1, r.jobs.size)
        assertEquals(0, r.auto.summary().dedupUnchecked)
    }

    /** B heads for the right edge (gone within the exit horizon), A stays near the centre: B first, then A; both captured. */
    @Test fun twoNewObjectsBothCapturedInOrder() {
        val a = Obj(150.0, 125.0, 4.0, 0.0, 10.0, 24.0)
        val b = Obj(200.0, 110.0, 45.0, 0.0, 10.0, 24.0)
        val r = run(listOf(a, b), 240)
        println("states ${r.states}  zooms ${r.cam.zoomCalls}  plans ${r.jobs.map { it.plan }}")
        assertEquals(2, r.jobs.size)
        val first = r.jobs[0]; val second = r.jobs[1]
        assertTrue("B (leaving) first: ${first.boxInStill}", iou(first.boxInStill, r.truthAt(first.still.timestampNs, 1)!!) > 0.6)
        assertTrue("then A: ${second.boxInStill}", iou(second.boxInStill, r.truthAt(second.still.timestampNs, 0)!!) > 0.6)
        assertTrue("B leaving: less zoom (${first.plan!!.zoom}) than A (${second.plan!!.zoom})", first.plan.zoom < second.plan.zoom)
        assertTrue(first.trackId != second.trackId)
    }

    /**
     * Review D-053: an unknown mover waits for the labelled candidates. The same two objects as above, the leaving one
     * (B) unknown: the person (A) goes first now, although B leaves first.
     */
    @Test fun unknownMoverGoesAfterLabelledObjects() {
        val a = Obj(150.0, 125.0, 4.0, 0.0, 10.0, 24.0)
        val b = Obj(200.0, 110.0, 45.0, 0.0, 10.0, 24.0)
        val r = run(listOf(a, b), 240, labelOf = { k -> if (k == 1) AppClass.UNKNOWN else AppClass.PERSON })
        println("labelled first: ${r.jobs.map { it.label?.cls }}")
        val first = r.jobs.first()
        assertEquals(AppClass.PERSON, first.label?.cls)
        assertTrue("A first: ${first.boxInStill}", iou(first.boxInStill, r.truthAt(first.still.timestampNs, 0)!!) > 0.6)
        r.jobs.getOrNull(1)?.let { assertEquals(AppClass.UNKNOWN, it.label?.cls) }
    }

    @Test fun zoomThatNeverArrivesTimesOut() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150) { it.answersZoom = false }
        assertTrue(r.jobs.isEmpty())
        assertTrue(r.auto.summary().aborts.toString(), (r.auto.summary().aborts["zoom did not arrive"] ?: 0) >= 1)
    }

    @Test fun stillThatNeverComesTimesOutAndALateOneIsIgnored() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 220, AutoCaptureConfig(maxAttempts = 1)) {
            it.answersStill = false; it.stillLateFrames = 110 // 3.7 s: after the 3 s timeout
        }
        val s = r.auto.summary()
        println("summary $s")
        assertTrue(r.jobs.isEmpty())
        assertEquals(1, s.aborts["no still within 3000 ms"])
        assertEquals(1, s.lateCallbacks)
    }

    @Test fun focusThatNeverAnswersStillCaptures() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150) { it.answersFocus = false }
        assertEquals(1, r.jobs.size)
        assertEquals(1, r.auto.summary().focusTimeouts)
        assertTrue("the still waited ≈ focusTimeout", r.jobs.single().stateMs.getValue("CAPTURING") >= 800.0)
    }

    @Test fun objectAtTheEdgeShowsTheArrowAndCapturesAtSurveyZoom() {
        val r = run(listOf(Obj(305.0, 40.0, 0.0, 0.0, 10.0, 24.0)), 90) { it.hasAf = false }
        val job = r.jobs.single()
        println("plan ${job.plan}  states ${r.states}")
        assertEquals(survey, job.plan!!.zoom, 1e-9)
        assertTrue(job.aimed)
        assertTrue(CaptureState.ZOOMING !in r.states)
        assertTrue("no zoom asked", r.cam.zoomCalls.isEmpty())
        assertTrue(iou(job.boxInStill, r.truthAt(job.still.timestampNs, 0)!!) > 0.7)
    }

    @Test fun disabledOrUnlabelledDoesNothing() {
        val cam = FakeCamera(survey)
        val off = AutoCapture(cam, survey, tele, 340.0, 4.0 / 3.0) { error("no capture") }
        val tracker = ObjectTracker()
        for (i in 0 until 30) {
            val tf = tracker.update(listOf(Observation(160.0, 110.0, 10.0, 24.0, hint = 1, priorHits = 5)), null, i * dtNs, w, h)
            off.onFrame(CaptureFrame(tf, survey, "3", 1.86, 90, tf.tracks.associate { it.id to TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 0) }))
        }
        assertTrue(cam.zoomCalls.isEmpty() && cam.stillCalls == 0)
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 90, label = false)
        assertTrue("tracks without a class verdict yet are not captured", r.jobs.isEmpty() && r.cam.stillCalls == 0)
    }

    /**
     * Review (D-053): an unknown mover (no detection matched it: ClassFusion's UNKNOWN verdict) is captured, as
     * MASTER_PROMPT §0.5 and Phase 3 ask ("still tracked & capturable"); the "unknown" switch of its region turns it off.
     */
    @Test fun unknownMoverIsCapturedUnlessItsSwitchIsOff() {
        val mover = Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)
        val r = run(listOf(mover), 150, labelCls = AppClass.UNKNOWN)
        assertEquals(1, r.jobs.size)
        assertEquals(AppClass.UNKNOWN, r.jobs[0].label?.cls)
        val off = com.motionscout.settings.AppSettings().withClass(Region.GROUND, AppClass.UNKNOWN, false)
        val r2 = run(listOf(mover), 150, labelCls = AppClass.UNKNOWN, filter = CaptureFilter(allow = off::captureAllowed))
        assertTrue(r2.jobs.isEmpty())
        assertEquals(0, r2.auto.summary().attempts)
        // the switch is per region: unknown off in the sky leaves unknown movers on the ground on
        val sky = com.motionscout.settings.AppSettings().withClass(Region.SKY, AppClass.UNKNOWN, false)
        assertEquals(1, run(listOf(mover), 150, labelCls = AppClass.UNKNOWN, filter = CaptureFilter(allow = sky::captureAllowed)).jobs.size)
    }

    @Test fun exitTimePriority() {
        val auto = AutoCapture(FakeCamera(survey), survey, tele, 340.0, 4.0 / 3.0) {}
        val tracker = ObjectTracker()
        var tf = tracker.update(emptyList(), null, 0, w, h)
        for (i in 1..20) tf = tracker.update(listOf(
            Observation(100.0 + 3.0 * i, 100.0, 10.0, 20.0, hint = 1, priorHits = 5), // 90 px/s to the right, at x ≈ 165: out in 1.7 s
            Observation(200.0, 150.0 - 1.0 * i, 10.0, 20.0, hint = 2, priorHits = 5), // 30 px/s up, at y ≈ 140: 4.7 s
        ), null, i * dtNs, w, h)
        val (right, up) = tf.shown.sortedBy { it.cx }
        assertEquals((w - right.cx) / right.vx, auto.exitTime(right, w, h), 0.05)
        assertEquals(Double.POSITIVE_INFINITY, auto.exitTime(up, w, h), 0.0) // 4.7 s > the 3 s horizon
    }
}
