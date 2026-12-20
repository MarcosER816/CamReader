package com.motionscout.distance

import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.pipeline.FrameMeta
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import com.motionscout.profile.DeviceCameraProfile
import com.motionscout.track.Kinematics
import com.motionscout.track.Radial
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import com.motionscout.track.TrackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Phase 5 proof (D-048), MASTER_PROMPT: "Synthetic test: box of known real size at known distances through the camera
 * model → recovered Z within 2 %", and the whole stage (size prior, focus after the zoom, fusion and the track filter) on
 * a synthetic walk through the phone's camera model.
 */
class DistanceStageTest {
    private val profile = DeviceCameraProfile.from(ProbeJson.decodeFromString(ProbeReport.serializer(),
        javaClass.classLoader!!.getResource("phase0_probe_poco_f7_ultra.json")!!.readText()))
    private val model = CameraModel(profile)
    private val priors = SizePriorTable.parse(File("src/main/assets/config/distance_priors.json").readText())

    @Test fun knownSizeAtKnownDistancesWithin2Percent() {
        val r = DistanceSelfTest.run(profile)
        println(String.format(Locale.US, "self-test %d×%d: %d rows, worst exact error %.2e (limit %.2f), all pass %s", r.width, r.height, r.rows.size, r.worstExactRel, r.maxRel, r.allPass))
        println("lens  zoom  fx(px)   Z(m)  off(°)  box(px)  Z exact      err      err rounded  range  range back")
        for (row in r.rows) println(String.format(Locale.US, "%-4s %5.2f %8.2f %6.1f %6.1f %8.2f %9.4f %9.1e %9.4f %%  %6.2f %6.2f",
            row.lensId, row.zoomRatio, row.fxAnalysis, row.distanceM, row.offAxisDeg, row.boxPx, row.recoveredM, row.rel, 100 * row.roundedRel, row.rangeM, row.rangeRecoveredM))
        assertTrue(r.allPass)
        assertTrue(r.rows.size >= 30)
        // every lens and zoom appears: UW (0.6), main (1.0, 1.2, 2.0), tele (2.4, 4.8)
        assertEquals(setOf("2", "3", "4"), r.rows.map { it.lensId }.toSet())
        for (row in r.rows) {
            assertTrue(row.rel < DistanceSelfTest.MAX_REL)
            // Boxes rounded to whole pixels: each edge moves ≤ 0.5 px, so the error is at most 1 / (box − 1); within
            // 2 % once the box is ≥ 51 px (on the 1280 px stream: a person up to 12.6 m on the UW at 0.6×, 66 m on the tele).
            assertTrue("${row.lensId} ${row.distanceM} m: ${row.roundedRel}", row.roundedRel <= 1 / (row.boxPx - 1) + 1e-9)
            if (row.boxPx >= 51) assertTrue(row.roundedRel < 0.02)
        }
    }

    private fun motion(z: Double, zDot: Double, cx: Double, cy: Double) =
        Kinematics.of(cx, cy, 0.0, 0.0, -zDot / z, 0.02, null, Radial.LATERAL)

    private class Walk(val stage: DistanceStage) { val log = ArrayList<String>() }

    /** One frame: person [id] (true height [hTrue]) at depth [z] seen by lens [lens] at [zoom]; a detection every 3 frames. */
    private fun frame(w: Walk, frameNo: Int, tNs: Long, id: Int, z: Double, zDot: Double, lens: String, zoom: Float, hTrue: Double,
                      rnd: Random, focusD: Float? = null, afState: Int? = null): TrackDistance? {
        val f = model.focalPx(lens, zoom.toDouble(), 320, 240)!!
        val ext = f.fx * hTrue / z // the height runs along the sensor's x (portrait, rotation 90°)
        val cx = f.cx + 3.0; val cy = f.cy - 20.0
        val bw = ext; val bh = 0.35 * ext
        val tr = TrackOut(id, TrackState.CONFIRMED, true, cx - bw / 2, cy - bh / 2, bw * exp(0.10 * rnd.nextGaussian()), bh, 0.0, 0.0, 0.0, 0.0,
            frameNo, frameNo, 0, id, motion(z, zDot, cx, cy))
        val age = frameNo % 3
        // The detector box from the last pass (3 % noise on its height), the same list until the next pass. Below 10 px
        // the detector finds no person (Phase 3): the track keeps its class, the stage falls back to the motion box.
        val det = if (ext < 10) null else
            detBoxes.getOrPut(id to frameNo - age) { val e = ext * exp(0.03 * rnd.nextGaussian()); listOf(cx - e / 2, cy - bh / 2, cx + e / 2, cy + bh / 2) }
        val label = TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", if (det == null) 100 else age, det, AppClass.PERSON)
        val tf = TrackFrame(tNs, 320, 240, f.intrinsics(), listOf(tr), emptyMap(), emptyMap(), emptyList(), 0.0)
        val meta = FrameMeta(tNs, zoomRatio = zoom, physicalCameraId = lens, focusDistanceDiopters = focusD, afState = afState)
        return w.stage.onFrame(tf, meta, 90, mapOf(id to label)).tracks[id]
    }
    private val detBoxes = HashMap<Pair<Int, Int>, List<Double>>()

    private fun walk(hTrue: Double, seed: Long): Map<String, Double> {
        val rnd = Random(seed)
        detBoxes.clear()
        val w = Walk(DistanceStage(model, priors))
        val dtNs = 33_333_333L
        var t = 1_000_000_000L
        var n = 0
        val res = LinkedHashMap<String, Double>()
        fun rec(key: String, d: TrackDistance, zTrue: Double) {
            res["$key.err"] = ln(d.depthM / zTrue); res["$key.rel"] = d.sigmaM / d.depthM
            println(String.format(Locale.US, "  %-26s truth %5.2f m  → %5.2f ± %4.2f m (%+5.1f %%, σ %4.1f %%, %4.2f σ)  size %d focus %d factor %.3f",
                key, zTrue, d.depthM, d.sigmaM, 100 * (d.depthM / zTrue - 1), 100 * d.sigmaM / d.depthM, abs(ln(d.depthM / zTrue)) / (d.sigmaM / d.depthM), d.sizeUpdates, d.focusUpdates, d.sizeFactor))
        }
        println(String.format(Locale.US, "walk: a %.3f m person, survey zoom 0.6× (UW, fixed focus): 3 s standing at 40 m, then to 10 m at 2 m/s; then zoom 2.4× (tele) and AF", hTrue))
        // Survey: standing at 40 m for 3 s (5.9 px: motion boxes only), then approaching to 10 m at 2 m/s (15 s)
        var last: TrackDistance? = null
        repeat(90) { last = frame(w, n, t, 1, 40.0, 0.0, "3", 0.6f, hTrue, rnd); t += dtNs; n++ }
        rec("UW 0.6× at 40 m (motion box)", last!!, 40.0)
        val marks = mutableListOf(20.0, 10.0)
        var k = 0
        var sizeUw: DistanceMeasurement? = null
        while (true) {
            val z = 40.0 - 2.0 * k * dtNs / 1e9
            if (z < 10.0 - 1e-6) break
            last = frame(w, n, t, 1, z, -2.0, "3", 0.6f, hTrue, rnd)
            sizeUw = last!!.size ?: sizeUw
            if (marks.isNotEmpty() && z <= marks[0] + 1e-6) { rec("UW 0.6× at ${marks[0].toInt()} m (walking)", last, z); marks.removeAt(0) }
            t += dtNs; n++; k++
        }
        // An AF request on the UW (fixed focus): no value, and the stage says why
        w.stage.afRequest = AfRequest(1, 0.5, 0.42, t - 1)
        frame(w, n, t, 1, 10.0, 0.0, "3", 0.6f, hTrue, rnd, 0.1f, 4); t += dtNs; n++
        res["uwFocusNoteFixed"] = if (w.stage.latest!!.focusNote!!.contains("fixed-focus")) 1.0 else 0.0
        // Zoom 2.4×: the HAL switches to the tele; the motion engine restarts on a lens change, so the track is new (id 2)
        t += 300_000_000L
        var tele: TrackDistance? = null
        var sizeTele: DistanceMeasurement? = null
        repeat(45) { tele = frame(w, n, t, 2, 10.0, 0.0, "4", 2.4f, hTrue, rnd); sizeTele = tele!!.size ?: sizeTele; t += dtNs; n++ }
        rec("tele 2.4× at 10 m, size", tele!!, 10.0)
        // AF on the track's box (the session sets the request once CameraX reports focus locked): 10 m → 0.1 D, with a
        // small reading error; read once, on the next frame
        w.stage.afRequest = AfRequest(2, 0.5, 0.42, t - 1)
        val withFocus = frame(w, n, t, 2, 10.0, 0.0, "4", 2.4f, hTrue, rnd, (1 / 10.4).toFloat(), 4)!!
        t += dtNs; n++
        res["focusNoteOk"] = if (w.stage.latest!!.focusNote == "ok") 1.0 else 0.0
        res["focusFilterRel"] = withFocus.sigmaM / withFocus.depthM; res["beforeFocusRel"] = tele!!.sigmaM / tele.depthM
        res["focusOnlyThisFrame"] = if (withFocus.focus != null && withFocus.fused != null) 1.0 else 0.0
        rec("tele 2.4× at 10 m, + focus", withFocus, 10.0)
        // The same request is read once only
        frame(w, n, t, 2, 10.0, 0.0, "4", 2.4f, hTrue, rnd, (1 / 10.4).toFloat(), 4); t += dtNs; n++
        res["focusReadOnce"] = if (w.stage.latest!!.focusNote == null) 1.0 else 0.0
        res["singleRelUw"] = sizeUw!!.logSigma
        res["singleRelTele"] = sizeTele!!.logSigma
        println(String.format(Locale.US, "  one detector measurement at 10 m: UW %.1f px → σ %.1f %%; tele %.1f px → σ %.1f %%",
            sizeUw.depthM.let { 139.031 * 1.683 / it }, 100 * sizeUw.logSigma, sizeTele.depthM.let { 549.316 * 1.683 / it }, 100 * sizeTele.logSigma))
        val s = w.stage.summary()
        println("  summary: detector sizes ${s.detectorSizeMeasurements}, motion sizes ${s.motionSizeMeasurements}, focus ${s.focusOutcomes}")
        res["focusOkCount"] = (s.focusOutcomes["ok"] ?: 0L).toDouble()
        return res
    }

    @Test fun walkZoomAndFocusThroughTheStage() {
        for ((hTrue, seed) in listOf(1.683 to 1L, 1.90 to 2L, 1.55 to 3L)) {
            val r = walk(hTrue, seed)
            // Every estimate within MASTER_PROMPT's ±25 % for 5–20 m, and the truth inside 3 σ of what the stage reports
            for (k in r.keys.filter { it.endsWith(".err") }) {
                val err = r[k]!!; val rel = r[k.removeSuffix(".err") + ".rel"]!!
                assertTrue("$hTrue $k: ${100 * (exp(err) - 1)} %", abs(exp(err) - 1) < 0.25)
                assertTrue("$hTrue $k: ${abs(err) / rel} σ", abs(err) < 3 * rel)
            }
            assertEquals(1.0, r["uwFocusNoteFixed"]!!, 0.0) // "say so": fixed focus on the survey lens
            assertEquals(1.0, r["focusNoteOk"]!!, 0.0); assertEquals(1.0, r["focusReadOnce"]!!, 0.0); assertEquals(1.0, r["focusOkCount"]!!, 0.0)
            // Zooming in puts more pixels on the person: a single tele measurement is less noisy than a UW one at 10 m
            assertTrue("tele ${r["singleRelTele"]} vs UW ${r["singleRelUw"]}", r["singleRelTele"]!! < r["singleRelUw"]!!)
            // the focus reading enters the fusion and narrows the track's distance
            assertEquals(1.0, r["focusOnlyThisFrame"]!!, 0.0)
            assertTrue(r["focusFilterRel"]!! < r["beforeFocusRel"]!!)
        }
    }

    /**
     * Review pass: the outlier gate. A person standing at 10 m (main lens, 320 × 240 work frame). [boxScale] scales the
     * motion box (a motion box over part of the person), [det] whether a fresh detector box comes with the frame,
     * [focusM] a focus reading (AF locked) on this frame.
     */
    private fun still(st: DistanceStage, n: Int, det: Boolean, boxScale: Double = 1.0, focusM: Double? = null, lens: String = "2", zoom: Float = 1f,
                      detScale: Double = 1.0): DistanceFrame {
        val f = model.focalPx(lens, zoom.toDouble(), 320, 240)!!
        val ext = f.fx * 1.683 / 10.0
        val cx = f.cx; val cy = f.cy
        val bw = ext * boxScale; val bh = 0.35 * ext
        val tNs = 1_000_000_000L + n * 33_333_333L
        val tr = TrackOut(5, TrackState.CONFIRMED, true, cx - bw / 2, cy - bh / 2, bw, bh, 0.0, 0.0, 0.0, 0.0, n, n, 0, 5, motion(10.0, 0.0, cx, cy))
        val de = ext * detScale
        val box = listOf(cx - de / 2, cy - bh / 2, cx + de / 2 + n * 1e-9, cy + bh / 2) // a new list per pass
        val label = if (det) TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 0, box, AppClass.PERSON)
            else TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 100, null, null)
        if (focusM != null) st.afRequest = AfRequest(5, 0.5, 0.5, tNs - 1)
        val tf = TrackFrame(tNs, 320, 240, f.intrinsics(), listOf(tr), emptyMap(), emptyMap(), emptyList(), 0.0)
        val meta = FrameMeta(tNs, zoomRatio = zoom, physicalCameraId = lens, focusDistanceDiopters = focusM?.let { (1 / it).toFloat() }, afState = focusM?.let { 4 })
        return st.onFrame(tf, meta, 90, mapOf(5 to label))
    }

    @Test fun outlierGate() {
        // 1. Detector boxes, then a motion box over an eighth of the person (it says 80 m): left out
        val a = DistanceStage(model, priors)
        var n = 0
        repeat(30) { still(a, n++, det = it % 3 == 0) }
        var d = a.latest!!.tracks[5]!!
        assertEquals(10.0, d.depthM, 0.5)
        repeat(40) { d = still(a, n++, det = false, boxScale = 1 / 8.0).tracks[5]!! }
        assertEquals(10.0, d.depthM, 1.0)
        assertTrue(a.summary().rejectedMeasurements.getValue("motion box") >= 3)
        // 2. A track that started on bad motion boxes: the first detector box starts it again
        val b = DistanceStage(model, priors)
        n = 0
        repeat(25) { still(b, n++, det = false, boxScale = 1 / 8.0) }
        assertTrue(b.latest!!.tracks[5]!!.depthM > 40)
        d = still(b, n++, det = true).tracks[5]!!
        assertEquals(10.0, d.depthM, 0.5); assertTrue(d.rejected.isEmpty())
        // 2b. Lock-out: the detector boxes now say 5 m (another object took the track) — refused twice, then the track
        // starts again from the third
        val e = DistanceStage(model, priors)
        n = 0
        repeat(30) { still(e, n++, det = it % 3 == 0) }
        val far = (0 until 9).map { still(e, n++, det = it % 3 == 0, detScale = 2.0).tracks[5]!! }
        assertEquals(2, e.summary().rejectedMeasurements.getValue("detector box").toInt())
        assertEquals(5.0, far.last().depthM, 0.3); assertEquals(1L, e.summary().gateRestarts)
        // 3. AF locked on something nearer (a fence at 3 m, ±7 %) for a person the size says is at 10 m (tele): left out,
        // and the HUD says so
        val c = DistanceStage(model, priors)
        n = 0
        repeat(30) { still(c, n++, det = it % 3 == 0, lens = "4", zoom = 2.4f) }
        d = still(c, n++, det = false, focusM = 3.0, lens = "4", zoom = 2.4f).tracks[5]!!
        assertEquals(listOf("focus"), d.rejected); assertEquals(0, d.focusUpdates)
        assertTrue(c.latest!!.focusNote!!.contains("rejected"))
        // AF on the far background (30 m, next to the tele's 31.6 m hyperfocal distance) is ±72 %: within the gate,
        // and it barely moves the distance
        val before = c.latest!!.tracks[5]!!.depthM
        d = still(c, n++, det = false, focusM = 30.0, lens = "4", zoom = 2.4f).tracks[5]!!
        assertEquals(1, d.focusUpdates); assertEquals(before, d.depthM, 0.02 * before)
        // ... while a reading that agrees (10.5 m) is used
        d = still(c, n++, det = false, focusM = 10.5, lens = "4", zoom = 2.4f).tracks[5]!!
        assertEquals(2, d.focusUpdates)
        println(String.format(Locale.US, "outlier gate: %s (bad motion boxes; distance stays %.2f m), restart on the first detector box → %.2f m, " +
            "AF on a fence at 3 m: %s, AF at 30 m: moved %.2f → %.2f m", a.summary().rejectedMeasurements, a.latest!!.tracks[5]!!.depthM,
            b.latest!!.tracks[5]!!.depthM, c.summary().rejectedMeasurements, before, c.latest!!.tracks[5]!!.depthM))
    }

    /**
     * Phase 6 (D-049): tracks now live through zoom steps, so a detector box measured on the main lens at 1.0× and fused
     * a frame after the switch to the tele at 2.4× (in the old view's pixels: 2.4× too small) must not be read with the
     * tele's focal length (it would say 24 m for a person at 10 m). It is skipped; the next detector box, measured on
     * the tele, is used.
     */
    @Test fun detectorBoxFromBeforeAZoomIsNotUsed() {
        val st = DistanceStage(model, priors)
        var n = 0
        repeat(30) { still(st, n++, det = it % 3 == 0) }
        assertEquals(10.0, st.latest!!.tracks[5]!!.depthM, 0.5)
        val main = model.focalPx("2", 1.0, 320, 240)!!
        val ext = main.fx * 1.683 / 10.0
        val stale = listOf(main.cx - ext / 2, main.cy - 0.175 * ext, main.cx + ext / 2, main.cy + 0.175 * ext)
        val tele = model.focalPx("4", 2.4, 320, 240)!!
        val before = st.summary().detectorSizeMeasurements
        for (k in 0 until 3) {
            val tNs = 1_000_000_000L + n++ * 33_333_333L
            val te = tele.fx * 1.683 / 10.0
            val tr = TrackOut(5, TrackState.CONFIRMED, true, tele.cx - te / 2, tele.cy - 0.175 * te, te, 0.35 * te, 0.0, 0.0, 0.0, 0.0, n, n, 0, 5, motion(10.0, 0.0, tele.cx, tele.cy))
            val label = TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 1 + k, stale, AppClass.PERSON)
            val tf = TrackFrame(tNs, 320, 240, tele.intrinsics(), listOf(tr), emptyMap(), emptyMap(), emptyList(), 0.0)
            st.onFrame(tf, FrameMeta(tNs, zoomRatio = 2.4f, physicalCameraId = "4"), 90, mapOf(5 to label))
        }
        assertEquals("the stale detector box is skipped", before, st.summary().detectorSizeMeasurements)
        assertEquals(10.0, st.latest!!.tracks[5]!!.depthM, 0.5)
        // a fresh detector box on the tele, once the focal length has been the tele's for the detection's latency
        repeat(6) { still(st, n++, det = it == 5, lens = "4", zoom = 2.4f) }
        assertEquals(before + 1, st.summary().detectorSizeMeasurements)
        assertEquals(10.0, st.latest!!.tracks[5]!!.depthM, 0.5)
    }

    @Test fun unknownClassAndCutOffBoxesGiveNoDistance() {
        val st = DistanceStage(model, priors)
        val f = model.focalPx("3", 0.6, 320, 240)!!
        val m = motion(10.0, 0.0, 160.0, 120.0)
        fun tf(x: Double, w: Double) = TrackFrame(1_000_000_000L, 320, 240, f.intrinsics(),
            listOf(TrackOut(7, TrackState.CONFIRMED, true, x, 100.0, w, 10.0, 0.0, 0.0, 0.0, 0.0, 5, 5, 0, 7, m)), emptyMap(), emptyMap(), emptyList(), 0.0)
        val meta = FrameMeta(1_000_000_000L, zoomRatio = 0.6f, physicalCameraId = "3")
        // a dog: no size prior in the table
        assertTrue(st.onFrame(tf(100.0, 30.0), meta, 90, mapOf(7 to TrackLabel(AppClass.DOG, 3.0, Region.GROUND, "dog", 0, listOf(100.0, 100.0, 130.0, 110.0), AppClass.DOG))).tracks.isEmpty())
        // unknown class: none
        assertTrue(st.onFrame(tf(100.0, 30.0), meta, 90, emptyMap()).tracks.isEmpty())
        // a person box touching the frame's edge along its height: may be cut off, none
        assertTrue(st.onFrame(tf(0.0, 30.0), meta, 90, mapOf(7 to TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 0, listOf(0.0, 100.0, 30.0, 110.0), AppClass.PERSON))).tracks.isEmpty())
        // the same box inside: a distance (1.683 m over 30 px of 139.03 px focal length = 7.80 m)
        val d = st.onFrame(tf(100.0, 30.0), meta, 90, mapOf(7 to TrackLabel(AppClass.PERSON, 3.0, Region.GROUND, "person", 0, listOf(100.0, 100.0, 130.0, 110.0), AppClass.PERSON))).tracks[7]!!
        assertEquals(139.0310 * 1.683 / 30.0, d.depthM, 0.01)
        assertEquals("person", d.cls)
    }
}
