package com.motionscout.capture

import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.track.ObjectTracker
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackerConfig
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
        /** Stills after this many never arrive. */
        var stillsAnswered = Int.MAX_VALUE
        val zoomCalls = ArrayList<Double>(); var focusCalls = 0; var stillCalls = 0
        private var pendingZoom: Pair<Double, Int>? = null
        private var pendingFocus: Pair<(Boolean) -> Unit, Int>? = null
        private var pendingStill: Pair<(StillResult) -> Unit, Int>? = null
        override fun setZoom(ratio: Double) { zoomCalls += ratio; if (answersZoom) pendingZoom = ratio to zoomFrames }
        override fun focus(trackId: Int, xNorm: Double, yNorm: Double, sizeNorm: Double, done: (Boolean) -> Unit): Boolean {
            if (!hasAf) return false
            focusCalls++; events += "focus"; searching = aeSearchingFrames; if (answersFocus) pendingFocus = done to focusFrames
            return true
        }
        override fun takePicture(done: (StillResult) -> Unit) {
            stillCalls++; events += "still"
            if (answersStill && stillCalls <= stillsAnswered) pendingStill = done to stillFrames else if (stillLateFrames >= 0) pendingStill = done to stillLateFrames
        }
        // D-054: exposure control. [limits] null: none (the default: the Phase 6 tests run as before). The frames show
        // AE's 1/30 s at ISO 200 (a dim scene) until a plan arrives, [exposureFrames] frames after it is asked for; the
        // first [aeSearchingFrames] frames after the focus call report AE_STATE_SEARCHING.
        var limits: SensorLimits? = null
        var exposureFrames = 2; var aeSearchingFrames = 0
        var aeExposureNs = 33_000_000L; var aeIso = 200
        val exposureCalls = ArrayList<ExposurePlan?>(); val events = ArrayList<String>()
        var frameExposureNs = aeExposureNs; var frameIso = aeIso; var aeState = 2
        private var pendingExposure: Pair<ExposurePlan?, Int>? = null
        private var searching = 0
        override fun exposureLimits(lensId: String?) = limits
        override val stillLongSide: Int get() = 4096
        /** The camera's answer to setExposure comes after [answerFrames] frames ([answersExposure] false: never). */
        var answerFrames = 1; var answersExposure = true; var exposureOk = true
        private var pendingAnswer: Pair<(Boolean) -> Unit, Int>? = null
        override fun setExposure(plan: ExposurePlan?, applied: (Boolean) -> Unit) {
            exposureCalls += plan; events += if (plan == null) "reset" else "exposure"; pendingExposure = plan to exposureFrames
            if (answersExposure) pendingAnswer = applied to answerFrames
        }
        /** Start of a frame: the zoom (and exposure) that frame shows. */
        fun beginFrame() {
            pendingZoom = pendingZoom?.let { (z, n) -> if (n <= 1) { zoom = z; null } else z to n - 1 }
            pendingExposure = pendingExposure?.let { (p, n) ->
                if (n <= 1) { frameExposureNs = p?.exposureNs ?: aeExposureNs; frameIso = p?.iso ?: if (p != null) (aeExposureNs * aeIso / p.exposureNs!!).toInt() else aeIso; null }
                else p to n - 1
            }
            aeState = if (searching > 0) { searching--; 1 } else 2
        }
        /** After the frame was handled: callbacks that are due, with the exposure time of this frame. */
        fun endFrame(ts: Long) {
            pendingAnswer?.let { (cb, n) -> if (n <= 1) { pendingAnswer = null; cb(exposureOk) } else pendingAnswer = cb to n - 1 }
            pendingFocus?.let { (cb, n) -> if (n <= 1) { pendingFocus = null; cb(true) } else pendingFocus = cb to n - 1 }
            pendingStill?.let { (cb, n) -> if (n <= 1) { pendingStill = null; cb(StillResult.Ok(Still(ByteArray(0), 4096, 3072, 90, ts))) } else pendingStill = cb to n - 1 }
        }
    }

    private class Run(val auto: AutoCapture, val cam: FakeCamera, val jobs: List<CaptureJob>, val states: List<CaptureState>, val truthAt: (Long, Int) -> RectD?, val keptOffView: Long = 0)

    /**
     * Runs [frames] frames. Observations: each visible object's box at the frame's zoom (centre inside the frame), a
     * Phase 2 id per zoom step, reported once Phase 2 has seen it 3 frames (it restarts its tracks on a lens switch).
     */
    private fun run(objs: List<Obj>, frames: Int, /** One still per attempt here, so its steps are easy to read; [threeStillsForOneObjectAlone] has the shipped number. */ cfg: AutoCaptureConfig = AutoCaptureConfig(shots = 1), label: Boolean = true, labelCls: AppClass = AppClass.PERSON,
                    /** The class of each object by its index (the track's nearest object); null: [labelCls] for all. */
                    labelOf: ((Int) -> AppClass)? = null, vanishOnZoom: Boolean = false,
                    shrinkAfterZoom: Double = 0.0, dedup: com.motionscout.gallery.DedupCheck? = null, filter: CaptureFilter = CaptureFilter(),
                    /** D-055: the tracker's config; still or crawling objects (under ~1 px/frame) need the gate off to be shown. */
                    tracker: TrackerConfig = TrackerConfig(),
                    /** D-060: the lens at a zoom ratio, as the zoom sweep saw it (null: not known, every zoom counts). */
                    lenses: ((Double) -> String?)? = null,
                    /** D-060: the phone turns: the picture shifts left by this (px/s at the survey zoom); objects keep their own speed against the ground. */
                    turn: Double = 0.0,
                    /** D-060: what the tracking stage makes of the tracker's frame (whole objects, parts), at time t (s). */
                    stage: (TrackFrame, Double) -> TrackFrame = { f, _ -> f },
                    setup: (FakeCamera) -> Unit = {}): Run {
        val cam = FakeCamera(survey).also(setup)
        val jobs = ArrayList<CaptureJob>()
        val states = arrayListOf(CaptureState.SURVEY)
        val auto = AutoCapture(cam, survey, tele, zoomLatencyMs = 340.0, sensorAspect = 4.0 / 3.0, cfg = cfg, expectedLens = lenses ?: { null }, onTransition = { _, to -> states += to }) { jobs += it }
        auto.setEnabled(true)
        auto.dedup = dedup
        auto.filter = filter
        val tracker = ObjectTracker(tracker)
        val rnd = java.util.Random(49)
        var lastZoom = survey
        var epoch = 0
        val seenIn = IntArray(objs.size)
        val zoomAt = HashMap<Long, Double>()
        var framesZoomed = 0
        fun boxAt(o: Obj, t: Double, z: Double): RectD {
            val c = o.at(t); val s = z / survey
            val cx = w / 2.0 + (c[0] - turn * t - w / 2.0) * s; val cy = h / 2.0 + (c[1] - h / 2.0) * s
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
            if (turn != 0.0 && i > 0) {
                val d = -turn * dtNs / 1e9 * z / survey
                hm = hm?.let { doubleArrayOf(it[0], 0.0, it[2] + d, 0.0, it[4], it[5], 0.0, 0.0, 1.0) } ?: doubleArrayOf(1.0, 0.0, d, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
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
            val tf = stage(tracker.update(obs, hm, ts, w, h, null, hm, zoomedIn = z > survey * 1.03), t)
            fun clsOf(tr: com.motionscout.track.TrackOut): AppClass = labelOf?.let { f ->
                f(objs.indices.minBy { k -> val b = boxAt(objs[k], t, z); hypot(b.cx - tr.cx, b.cy - tr.cy) })
            } ?: labelCls
            val labels = if (label) tf.tracks.associate { tr -> val c = clsOf(tr); tr.id to TrackLabel(c, if (c == AppClass.UNKNOWN) 0.0 else 3.0, Region.GROUND, c.label, 0) } else emptyMap()
            auto.onFrame(CaptureFrame(tf, z, if (z >= tele) "4" else if (z >= 1.0) "2" else "3", 9.0, 90, labels, exposureNs = cam.frameExposureNs, iso = cam.frameIso, aeState = cam.aeState, camera = hm ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)))
            cam.endFrame(ts)
        }
        // true box of object k at the frame time ts, in the still (× 12.8)
        val truth = { ts: Long, k: Int -> zoomAt[ts]?.let { z -> boxAt(objs[k], ts / 1e9, z) }?.let { b -> RectD(b.left * 12.8, b.top * 12.8, b.right * 12.8, b.bottom * 12.8) } }
        return Run(auto, cam, jobs, states, truth, tracker.stats.keptOffView)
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
     * D-056 (Mark: "Every object should be photographed once at the start when it appears", "Farthest to the center
     * first"): D is alone at the start and is taken at once. A (near the left edge), B (at the centre) and C (in
     * between) appear 0.3 s later and wait for D's photo; then A, C, B. Each object is photographed once, although
     * each zoom puts the others out of view (their tracks are kept, not started again).
     */
    @Test fun farthestFromTheCentreFirstEachOnce() {
        val d = Obj(110.0, 60.0, 12.0, 0.0, 10.0, 24.0)
        val a = Obj(20.0, 175.0, 12.0, 0.0, 10.0, 24.0, from = 0.3) // ~130 px from the centre when D is done
        val b = Obj(165.0, 125.0, 12.0, 0.0, 10.0, 24.0, from = 0.3) // ~25 px
        val c = Obj(240.0, 95.0, 12.0, 0.0, 10.0, 24.0, from = 0.3) // ~100 px
        val r = run(listOf(d, a, b, c), 480)
        fun objOf(j: CaptureJob) = (0..3).maxBy { k -> r.truthAt(j.still.timestampNs, k)?.let { iou(j.boxInStill, it) } ?: -1.0 }
        val order = r.jobs.map { objOf(it) }
        println("capture order (0 = D alone first, 1 = A at the edge, 2 = B at the centre, 3 = C between): $order, track ids ${r.jobs.map { it.trackId }}, kept off view ${r.keptOffView}")
        println("  states ${r.states}  aborts ${r.auto.summary().aborts}  attempts ${r.auto.summary().attempts}")
        assertEquals("D, then A, C, B, each once", listOf(0, 1, 3, 2), order)
        assertEquals(4, r.jobs.map { it.trackId }.toSet().size)
    }

    // ---- D-060: how the pictures are taken ----

    /** Lens "3" below 1×, "2" from 1×, "4" from the tele's ratio, as on Mark's phone. */
    private val phoneLenses = { z: Double -> if (z >= tele - 1e-6) "4" else if (z >= 1.0) "2" else "3" }

    /** The tracker's frame with every track marked as a whole object (what the detector-led tracking gives). */
    private fun whole(f: TrackFrame) = remade(f, f.tracks.map { it.copy(whole = true) })
    private fun remade(f: TrackFrame, t: List<com.motionscout.track.TrackOut>) =
        TrackFrame(f.timestampNs, f.width, f.height, f.intrinsics, t, t.mapNotNull { o -> f.filtersOf(o.id)?.let { o.id to it } }.toMap(), f.blobToTrack, listOf(200), f.ms)

    /** Nobody else waits: three stills, one photo; the saver picks the sharpest. */
    @Test fun threeStillsForOneObjectAlone() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 200, cfg = AutoCaptureConfig())
        val j = r.jobs.single()
        println("one object: stills ${r.auto.summary().stills}, others in the job ${j.others.size}")
        assertEquals(3, r.auto.summary().stills); assertEquals(2, j.others.size)
        val times = (listOf(j) + j.others).map { it.still.timestampNs }
        assertEquals("three different moments", 3, times.toSet().size)
        for (o in listOf(j) + j.others) assertTrue("each with its own box", iou(o.boxInStill, r.truthAt(o.still.timestampNs, 0)!!) > 0.7)
        assertTrue("not when switched off", run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 200, cfg = AutoCaptureConfig(shots = 1)).jobs.single().others.isEmpty())
    }

    /**
     * The second still of a burst never comes: after the 3 s limit the first is saved, with the box the object had when
     * it was taken (review of D-060: only 1.5 s of frames were kept, so it got the box of 1.5 s later).
     */
    @Test fun aStillThatNeverComesLeavesTheFirstWithItsOwnBox() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 250, cfg = AutoCaptureConfig(), setup = { it.stillsAnswered = 1 })
        val j = r.jobs.first(); val now = r.truthAt(j.still.timestampNs, 0)!!
        println("second still never came: photos ${r.jobs.size}, stills asked ${r.auto.summary().stills}, box overlap ${iou(j.boxInStill, now)}")
        assertEquals(1, r.jobs.size); assertTrue(j.others.isEmpty())
        assertTrue(iou(j.boxInStill, now) > 0.7)
    }

    /** Someone else's still shows a rider and their bicycle, the bicycle farther from the centre: one photo, the person's. */
    @Test fun aRiderInSomeoneElsesStillIsThePersonsPhoto() {
        val alone = Obj(290.0, 60.0, -5.0, 0.0, 10.0, 24.0); val bike = Obj(34.0, 195.0, 5.0, 0.0, 26.0, 22.0, from = 0.12); val person = Obj(46.0, 186.0, 5.0, 0.0, 16.0, 40.0, from = 0.12)
        val r = run(listOf(alone, bike, person), 200, labelOf = { k -> if (k == 1) AppClass.BICYCLE else AppClass.PERSON }, stage = { f, _ -> whole(f) }, cfg = AutoCaptureConfig(shots = 1, minHits = 8), lenses = phoneLenses, tracker = TrackerConfig(verify = false))
        val shared = r.jobs.filter { it.sharedStill }
        println("rider in someone else's still: photos ${r.jobs.map { it.frame.labels[it.trackId]?.cls }}, shared ${shared.size}, with ${r.jobs.map { it.with != null }}")
        assertEquals(2, r.jobs.size); assertEquals(1, shared.size)
        assertEquals(AppClass.PERSON, shared.single().frame.labels[shared.single().trackId]?.cls); assertTrue(shared.single().with != null)
    }

    /**
     * Two people far off-centre, whom no zoom could bring onto the next lens: no zoom is made (on the same lens it would only
     * enlarge the same picture), and one still gives both photos. Before D-060: two zooms on the ultrawide, two stills.
     */
    @Test fun oneStillForAllThatNoLongerLensWouldShowBetter() {
        val a = Obj(50.0, 60.0, 14.0, 0.0, 10.0, 24.0); val b = Obj(265.0, 180.0, -14.0, 0.0, 10.0, 24.0)
        val r = run(listOf(a, b), 120, lenses = phoneLenses, cfg = AutoCaptureConfig())
        val s = r.auto.summary()
        println("two far off-centre: photos ${r.jobs.size}, stills ${s.stills}, zooms ${r.cam.zoomCalls}, from the same still ${s.fromSameStill}, same-lens zooms skipped ${s.sameLensZoomsSkipped}")
        assertEquals(2, r.jobs.size); assertEquals(1, s.stills); assertTrue(r.cam.zoomCalls.isEmpty())
        assertEquals(listOf(false, true), r.jobs.map { it.sharedStill })
        assertEquals(1, s.fromSameStill)
        for (j in r.jobs) assertTrue("the crop is on its own object", (0..1).maxOf { k -> iou(j.boxInStill, r.truthAt(j.still.timestampNs, k)!!) } > 0.6)
        // centred enough for the main lens, it is zoomed as before
        assertEquals(listOf(tele, survey), run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 200, lenses = phoneLenses).cam.zoomCalls)
    }

    /** The phone turns right: the person on the left leaves the picture first, though the other one is farther from the centre. */
    @Test fun whoLeavesFirstDependsOnThePhonesTurnToo() {
        val left = Obj(240.0, 190.0, 12.0, 0.0, 10.0, 24.0); val right = Obj(330.0, 60.0, 12.0, 0.0, 10.0, 24.0)
        // both have been seen long enough at the same moment (25 frames)
        val r = run(listOf(left, right), 200, turn = 90.0, cfg = AutoCaptureConfig(shots = 1, minHits = 25), lenses = phoneLenses)
        val order = r.jobs.map { j -> (0..1).maxBy { k -> r.truthAt(j.still.timestampNs, k)?.let { iou(j.boxInStill, it) } ?: -1.0 } }
        println("turning phone: order $order (0 left, 1 right), at ${r.jobs.map { "%.1f s".format(java.util.Locale.US, it.still.timestampNs / 1e9) }}")
        assertEquals("the one the turn pushes out goes first", 0, order.first())
        assertEquals("both have a photo", setOf(0, 1), order.toSet())
    }

    /** A person pushing a bicycle: one photo, with both in it. */
    @Test fun personAndBicycleAreOnePhoto() {
        val person = Obj(150.0, 110.0, 14.0, 0.0, 16.0, 40.0); val bike = Obj(162.0, 119.0, 14.0, 0.0, 26.0, 22.0)
        val r = run(listOf(person, bike), 300, labelOf = { k -> if (k == 0) AppClass.PERSON else AppClass.BICYCLE }, stage = { f, _ -> whole(f) }, cfg = AutoCaptureConfig(shots = 1))
        val j = r.jobs.single()
        val p = r.truthAt(j.still.timestampNs, 0)!!; val b = r.truthAt(j.still.timestampNs, 1)!!
        println("person and bicycle: ${r.jobs.size} photo, of ${j.label?.cls} with #${j.with?.id}, together ${r.auto.summary().together}")
        assertEquals(AppClass.PERSON, j.label?.cls); assertTrue(j.with != null)
        assertTrue("both are in the crop", contains(CropPlanner.plan(j.boxInStill, 4096, 3072, 90), p) && contains(CropPlanner.plan(j.boxInStill, 4096, 3072, 90), b))
    }

    /** The tracking stage's view of a foot and the body it belongs to: the body, once seen, is the whole object, the foot its part. */
    private fun footOfBody(f: TrackFrame): TrackFrame {
        val big = f.shown.firstOrNull { it.h > 1.6 * it.w } // the person, at any zoom (the foot is nearly square)
        return remade(f, f.tracks.map { t -> if (big == null) t else if (t.id == big.id) t.copy(whole = true) else t.copy(state = com.motionscout.track.TrackState.TENTATIVE, partOf = big.id) })
    }

    /** A foot is the target; the detector then finds the person: followed to the person, photographed once, at the first try. */
    @Test fun aPartBecomesTheWholePersonWithoutASecondTry() {
        val foot = Obj(150.0, 137.0, 12.0, 0.0, 9.0, 10.0); val body = Obj(150.0, 118.0, 12.0, 0.0, 22.0, 50.0, from = 0.35)
        val r = run(listOf(foot, body), 300, tracker = TrackerConfig(verify = false), stage = { f, _ -> footOfBody(f) })
        val s = r.auto.summary()
        println("foot, then person: ${r.jobs.size} photos, attempts ${s.attempts}, aborts ${s.aborts}, followed ${s.retargeted}")
        assertEquals(1, r.jobs.size); assertEquals(1, s.retargeted); assertEquals(1, s.attempts)
        val j = r.jobs.single()
        assertTrue(iou(j.boxInStill, r.truthAt(j.still.timestampNs, 1)!!) > 0.7)
    }

    /** The foot was photographed before the person was found: that is not a photo of the person, who still gets one. */
    @Test fun aPhotoOfAFootDoesNotCountForThePerson() {
        val foot = Obj(150.0, 137.0, 12.0, 0.0, 9.0, 10.0); val body = Obj(150.0, 118.0, 12.0, 0.0, 22.0, 50.0, from = 2.0)
        val r = run(listOf(foot, body), 300, tracker = TrackerConfig(verify = false), stage = { f, _ -> footOfBody(f) })
        println("foot photographed, then the person: ${r.jobs.size} photos, whole ${r.jobs.map { it.track.whole }}")
        assertEquals(listOf(false, true), r.jobs.map { it.track.whole })
        val j = r.jobs.last()
        assertTrue(iou(j.boxInStill, r.truthAt(j.still.timestampNs, 1)!!) > 0.7)
    }

    /** The phone follows a walking person: they stand still in the picture, so nothing needs a short shutter. */
    @Test fun aPersonFollowedWithThePhoneNeedsNoShortShutter() {
        val limits = SensorLimits(10_000L, 500_000_000L, 50, 6400, 800, manualSensor = true, shutterPriority = false, ois = true)
        val o = Obj(165.0, 118.0, 60.0, 0.0, 10.0, 24.0)
        fun plan(turn: Double) = run(listOf(o), 200, turn = turn, setup = { it.limits = limits; it.aeExposureNs = 20_000_000L }).jobs.firstOrNull()?.exposure
        val still = plan(0.0); val followed = plan(60.0)
        println("walking past a still phone: ${still?.describe()} ${still?.reason}, ${still?.speedPxS} px/s; followed with the phone: ${followed?.describe()} ${followed?.reason}, ${followed?.speedPxS} px/s")
        assertTrue("${followed?.speedPxS} px/s", followed!!.speedPxS < 0.4 * 60)
    }

    /** D-056: 3 objects, 3 photos; without keeping the tracks a zoom puts out of view, one gets a new track and a second photo. */
    @Test fun keepingOffViewTracksTakesEachObjectOnce() {
        // three objects from the start: the first zoom puts the other two out of view
        val a = Obj(40.0, 170.0, 12.0, 0.0, 10.0, 24.0)
        val b = Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)
        val c = Obj(250.0, 80.0, 12.0, 0.0, 10.0, 24.0)
        val kept = run(listOf(a, b, c), 420)
        println("keeping: ${kept.jobs.size} captures, track ids ${kept.jobs.map { it.trackId }}")
        assertEquals(3, kept.jobs.size)
        val r = run(listOf(a, b, c), 420, tracker = TrackerConfig(maxOffViewFrames = 0))
        println("without keeping: ${r.jobs.size} captures, track ids ${r.jobs.map { it.trackId }}")
        assertTrue("${r.jobs.size}", r.jobs.size > 3)
    }

    /**
     * Review D-053: an unknown mover waits for the labelled candidates. The same two objects as above, the leaving one
     * (B) unknown: the person (A) goes first now, although B leaves first.
     */
    @Test fun unknownMoverGoesAfterLabelledObjects() {
        val a = Obj(150.0, 125.0, 4.0, 0.0, 10.0, 24.0)
        val b = Obj(200.0, 110.0, 45.0, 0.0, 10.0, 24.0)
        // A crawls at 4 px/s (0.13 px/frame): with the D-055 gate it would be shown only after B, so the gate is off here
        val r = run(listOf(a, b), 240, labelOf = { k -> if (k == 1) AppClass.UNKNOWN else AppClass.PERSON }, tracker = TrackerConfig(verify = false))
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
        val r = run(listOf(Obj(305.0, 40.0, 0.0, 0.0, 10.0, 24.0)), 90, tracker = TrackerConfig(verify = false)) { it.hasAf = false } // a still box: D-055 gate off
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
        val f = CaptureFrame(tf, survey, null, null, 90)
        assertEquals((w - right.cx) / right.vx, auto.exitTime(f, right), 0.05)
        assertEquals(Double.POSITIVE_INFINITY, auto.exitTime(f, up), 0.0) // 4.7 s > the 3 s horizon
    }

    // ---- D-054: per-object shutter and ISO ----

    private val manual = SensorLimits(10_000L, 500_000_000L, 50, 6400, 800, manualSensor = true, shutterPriority = false, ois = true)

    /**
     * A walker at 12 px/s (survey) is 48 px/s at 2.4×; its crop (96 px box + 2 × 20 %) allows 0.67 px of blur: 1/72 s.
     * AE's 1/30 s would smear it 1.6 px. The plan: 1/72 s at ISO ≈ 475 (same brightness), set after AF and before the
     * still, which waits for the frames to show it; the camera goes back to AE in COOLDOWN.
     */
    @Test fun movingObjectGetsAShorterShutterBeforeTheStill() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual })
        val job = r.jobs.single()
        val p = job.exposure!!
        println("plan $p  ${p.describe()}  events ${r.cam.events}  summary ${r.auto.summary()}")
        assertEquals(ExposureMode.MANUAL, p.mode)
        assertEquals("motion", p.reason)
        assertTrue("speed ${p.speedPxS}", p.speedPxS in 40.0..56.0)
        assertTrue("shorter than AE's: ${p.exposureNs}", p.exposureNs!! < 33_000_000L / 1.25)
        assertEquals("brightness kept (exposure × ISO)", 33_000_000.0 * 200, p.exposureNs.toDouble() * p.iso!!, 0.02 * 33_000_000.0 * 200)
        assertTrue("blur within the budget", p.planBlurPx!! <= p.blurBudgetPx + 1e-9)
        assertEquals(listOf("focus", "exposure", "still", "reset"), r.cam.events)
        assertEquals(p, r.cam.exposureCalls.first()); assertEquals(null, r.cam.exposureCalls.last())
        val s = r.auto.summary()
        assertEquals(mapOf("MANUAL motion" to 1), s.exposurePlans)
        assertEquals("the frames showed it before the still", 0, s.exposureNotSeen)
    }

    /**
     * Shutter priority (no manual control): AE picks the ISO for the new shutter, so the still waits for frames that
     * show the shutter with AE no longer searching, even after the camera has answered.
     */
    @Test fun shutterPriorityWaitsForTheFrames() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual.copy(manualSensor = false, shutterPriority = true); it.exposureFrames = 5 })
        val p = r.jobs.single().exposure!!
        assertEquals(ExposureMode.SHUTTER_PRIORITY, p.mode)
        assertEquals(null, p.iso)
        assertEquals(0, r.auto.summary().exposureNotSeen)
        val m = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.exposureFrames = 5 })
        val waited = r.jobs.single().stateMs["CAPTURING"]!! - m.jobs.single().stateMs["CAPTURING"]!!
        println("CAPTURING: shutter priority ${r.jobs.single().stateMs["CAPTURING"]} ms, manual ${m.jobs.single().stateMs["CAPTURING"]} ms")
        assertTrue("shutter priority waits for the frames, manual goes on the camera's answer: $waited ms", waited > 60.0)
    }

    /** Manual: the still goes on the camera's answer, before the frames show the settings (they lag by pipeline depth). */
    @Test fun manualStillGoesOnTheCamerasAnswer() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.exposureFrames = 10_000 })
        assertEquals(1, r.jobs.size)
        assertEquals(0, r.auto.summary().exposureNotSeen)
        assertTrue("no 300 ms wait: ${r.jobs.single().stateMs}", r.jobs.single().stateMs["CAPTURING"]!! < 300.0)
        // refused: the still goes at once with AE's exposure, counted
        val x = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.exposureOk = false })
        assertEquals(1, x.jobs.size); assertEquals(1, x.auto.summary().exposureRefused)
        assertEquals(listOf("focus", "exposure", "still", "reset"), x.cam.events)
    }

    /** A slow object: AE's shutter is already sharp enough, nothing is changed and the still is not delayed. */
    @Test fun slowObjectKeepsTheCamerasExposure() {
        val r = run(listOf(Obj(165.0, 118.0, 1.0, 0.0, 10.0, 24.0)), 150, tracker = TrackerConfig(verify = false), setup = { it.limits = manual }) // 1 px/s: D-055 gate off
        val p = r.jobs.single().exposure!!
        assertEquals(ExposureMode.AUTO, p.mode); assertEquals("AE shutter sharp enough", p.reason)
        assertTrue(r.cam.exposureCalls.isEmpty())
        assertEquals(listOf("focus", "still"), r.cam.events)
    }

    /** Without exposure control (the default fake, or the setting off) nothing is planned: the Phase 6 behaviour. */
    @Test fun noExposureControlOrSettingOffChangesNothing() {
        val a = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150)
        assertEquals(null, a.jobs.single().exposure); assertTrue(a.cam.exposureCalls.isEmpty())
        val b = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, cfg = AutoCaptureConfig(shots = 1, exposure = ExposureConfig(enabled = false)), setup = { it.limits = manual })
        assertEquals(null, b.jobs.single().exposure); assertTrue(b.cam.exposureCalls.isEmpty())
    }

    /** No answer from the camera and frames that never show the settings: the still after applyWait anyway (counted), and AE comes back. */
    @Test fun exposureThatNeverShowsStillCaptures() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.exposureFrames = 10_000; it.answersExposure = false })
        assertEquals(1, r.jobs.size)
        val s = r.auto.summary()
        assertEquals(1, s.exposureNotSeen)
        assertEquals(listOf("focus", "exposure", "still", "reset"), r.cam.events)
        val st = r.jobs.single().stateMs["CAPTURING"]!!
        assertTrue("CAPTURING $st ms includes the 300 ms wait", st >= 300.0)
    }

    /** AE still searching after AF: wait for it (up to 200 ms); always searching: plan anyway, counted. */
    @Test fun searchingAeIsWaitedFor() {
        val a = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.aeSearchingFrames = 4 })
        assertEquals(0, a.auto.summary().aeNotSettled); assertEquals(ExposureMode.MANUAL, a.jobs.single().exposure!!.mode)
        val b = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.aeSearchingFrames = 10_000 })
        assertEquals(1, b.auto.summary().aeNotSettled); assertEquals(1, b.jobs.size)
    }

    /** An abort after the settings were set (no still) also returns the camera to AE. */
    @Test fun abortAfterExposureReturnsToAe() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.answersStill = false })
        assertTrue(r.jobs.isEmpty())
        assertTrue(r.auto.summary().aborts.toString(), r.auto.summary().aborts.keys.any { it.startsWith("no still") })
        val ev = r.cam.events
        assertTrue(ev.toString(), ev.count { it == "exposure" } >= 1 && ev.count { it == "exposure" } == ev.count { it == "reset" })
        assertEquals("reset", ev.last { it == "exposure" || it == "reset" })
    }

    /** A lens without AF: no AF, but the plan is still made (AE meters on the object through the session). */
    @Test fun lensWithoutAfStillGetsAPlan() {
        val r = run(listOf(Obj(165.0, 118.0, 12.0, 0.0, 10.0, 24.0)), 150, setup = { it.limits = manual; it.hasAf = false })
        assertEquals(ExposureMode.MANUAL, r.jobs.single().exposure!!.mode)
        assertEquals(listOf("exposure", "still", "reset"), r.cam.events)
    }
}
