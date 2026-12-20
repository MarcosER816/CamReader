package com.motionscout.distance

import com.motionscout.detect.AppClass
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import com.motionscout.profile.DeviceCameraProfile
import com.motionscout.profile.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Phase 5 proof (D-048), MASTER_PROMPT: "focal-px per lens vs hand-computed values from the probe JSON; pinhole math;
 * diopter conversion; fusion weights; zoom-ratio scaling". Every expected number below is computed by hand from Mark's
 * probe (test resource phase0_probe_poco_f7_ultra.json = docs/proof/phase0_probe.json), written out in the comment next
 * to it, so a change in the model or the profile shows here.
 */
class DistanceTest {
    private val profile = DeviceCameraProfile.from(ProbeJson.decodeFromString(ProbeReport.serializer(),
        javaClass.classLoader!!.getResource("phase0_probe_poco_f7_ultra.json")!!.readText()))
    private val model = CameraModel(profile)
    private val person = SizePrior("PERSON", Dimension.HEIGHT, 1.683, 0.100, "test")

    private fun f(lens: String?, z: Double, w: Int = 1280, h: Int = 960) = model.focalPx(lens, z, w, h)!!
    private fun p(s: String) = println(s)

    @Test fun focalPerLensFromProbe() {
        // Main (2), calibrated: f_x 2908.0981 of a 4096 px active array → 2908.0981 / 4096 × 1280 = 908.7807 px.
        // f_y 2909.7007 / 3072 × 960 = 909.2815. c_x: 640 + (2069.7236 − 2048) / 4096 × 1280 − 0.5 = 646.2886;
        // c_y: 480 + (1502.6062 − 1536) / 3072 × 960 − 0.5 = 469.0643.
        val main = f("2", 1.0)
        assertEquals(908.7807, main.fx, 1e-3); assertEquals(909.2815, main.fy, 1e-3)
        assertEquals(646.2886, main.cx, 1e-3); assertEquals(469.0643, main.cy, 1e-3)
        assertEquals("calibration", main.source); assertEquals(1.0, main.crop, 1e-12)
        // Ultrawide (3), calibrated, at its own full view (0.6×): 1425.0677 / 3280 × 1280 = 556.1240. Its 3280 × 2464
        // array (aspect 1.3312) is wider than 4:3, so a 4:3 stream keeps the full width: f_y = 1425.291 × 1280 / 3280 = 556.2111.
        val uw = f("3", 0.6)
        assertEquals(556.1240, uw.fx, 1e-3); assertEquals(556.2111, uw.fy, 1e-3); assertEquals(1.0, uw.crop, 1e-12)
        // Tele (4): calibration all zeros → nominal f / sensor width × pixels: 9.0 / 5.24288 × 4096 = 7031.25 px of the
        // array, at 1280 px: 7031.25 / 4096 × 1280 = 2197.27; f_y 9.0 / 3.93216 × 3072 / 3072 × 960 = 2197.27.
        val tele = f("4", 2.4)
        assertEquals(2197.2656, tele.fx, 1e-3); assertEquals(2197.2656, tele.fy, 1e-3)
        assertEquals("focal length / sensor width", tele.source); assertEquals(CameraModel.NOMINAL_REL_SIGMA, tele.relSigma, 0.0)
        assertEquals(639.5, tele.cx, 1e-9); assertEquals(479.5, tele.cy, 1e-9) // no calibration: the centre
        // Work frame 320 × 240 (what the motion and tracking stages measure boxes in): main 227.195, UW 139.031, tele 549.316
        assertEquals(227.1952, f("2", 1.0, 320, 240).fx, 1e-3)
        assertEquals(139.0310, f("3", 0.6, 320, 240).fx, 1e-3)
        assertEquals(549.3164, f("4", 2.4, 320, 240).fx, 1e-3)
        p("focal px (1280×960): " + listOf(main, uw, tele).joinToString { String.format(Locale.US, "lens %s %.4f×%.4f c(%.4f, %.4f) %s hFOV %.2f°", it.lensId, it.fx, it.fy, it.cx, it.cy, it.source, it.hFovDeg) })
    }

    @Test fun zoomRatioScaling() {
        // CONTROL_ZOOM_RATIO is relative to the 1.0× view (the main lens): at zoom z the frame's focal length is z × the
        // main lens's (908.7807 px at 1280), never less than the active lens's own full view.
        val main1 = 908.7807
        // UW at 0.6: z × main = 545.27 < its own 556.12 → its full view (the HAL's 0.6× is the lens's 0.612×).
        assertEquals(556.1240, f(null, 0.6).fx, 1e-3); assertEquals("3", f(null, 0.6).lensId)
        // UW at 0.9 (still the UW, the sweep switched to the main lens at 1.0): cropped, 0.9 × 908.7807 = 817.9026
        val uw09 = f(null, 0.9)
        assertEquals("3", uw09.lensId); assertEquals(0.9 * main1, uw09.fx, 1e-3); assertEquals(0.9 * main1 / 556.1240, uw09.crop, 1e-5)
        // Main at 2.0: 1817.5614; the sweep is still on the main lens below 2.4
        assertEquals("2", f(null, 2.0).lensId); assertEquals(2 * main1, f(null, 2.0).fx, 1e-3)
        // Tele at 2.4: z × main = 2181.07 < its own 2197.27 → full view. At 2.5: cropped, 2.5 × main = 2271.95.
        assertEquals("4", f(null, 2.4).lensId); assertEquals(2197.2656, f(null, 2.4).fx, 1e-3)
        assertEquals(2.5 * main1, f(null, 2.5).fx, 1e-3); assertEquals(2.5 * main1 / 2197.2656, f(null, 2.5).crop, 1e-5)
        // Tele at 10× (the maximum): 9087.81 px, a 4.14× crop of the tele
        assertEquals(10 * main1, f(null, 10.0).fx, 1e-2)
        // The principal point's offset from the centre grows with the crop: main at 2× is 2 × (6.7886, −10.4357) off.
        val m2 = f("2", 2.0)
        assertEquals(639.5 + 2 * 6.7886, m2.cx, 1e-3); assertEquals(479.5 - 2 * 10.4357, m2.cy, 1e-3)
        // The frame's lens id wins over the zoom (the HAL may stay on a lens longer than the sweep saw)
        assertEquals("2", f("2", 2.5).lensId)
        p(String.format(Locale.US, "zoom: 0.6× %.2f px (UW full view), 0.9× %.2f (UW crop %.3f), 2.0× %.2f, 2.4× %.2f (tele full view), 2.5× %.2f, 10× %.2f",
            f(null, 0.6).fx, uw09.fx, uw09.crop, f(null, 2.0).fx, f(null, 2.4).fx, f(null, 2.5).fx, f(null, 10.0).fx))
    }

    @Test fun streamAspect() {
        // 16:9 from the 4:3 main array: the stream keeps the full width (height cropped): 2908.0981 / 4096 × 1920 = 1363.1710
        // and f_y = 2909.7007 / 3072 × 1440 = 1363.9222 (the array's full height would be 1440 px in this stream).
        val wide = f("2", 1.0, 1920, 1080)
        assertEquals(1363.1710, wide.fx, 1e-3); assertEquals(1363.9222, wide.fy, 1e-3)
        // 1:1: the full height, width cropped: the array's full width would be 1280 px → as the 1280 × 960 stream
        assertEquals(908.7807, f("2", 1.0, 960, 960).fx, 1e-3)
        // Same angle at any size: hFOV of 1280 and 320 px frames match
        assertEquals(f("2", 1.0).hFovDeg, f("2", 1.0, 320, 240).hFovDeg, 0.2)
    }

    @Test fun pinholeMath() {
        // Z = f × H / h: lens 2 at 1280 px, a 1.683 m person over 152.95 px along x → 908.7807 × 1.683 / 152.95 = 10.0 m
        val k = f("2", 1.0)
        val h = k.fx * 1.683 / 10.0
        val m = SizeDistance.estimate(500.0, 300.0, h, 60.0, 1280, 960, 90, k, person, true)!!
        assertEquals(10.0, m.depthM, 1e-9)
        // σ: prior 0.100 / 1.683 = 5.94 %, box 5 % + 0.5 px / 152.95 px = 5.33 %, focal 1 % → √(sum of squares) = 8.04 %
        val rel = sqrt((0.1 / 1.683).let { it * it } + (0.05 + 0.5 / h).let { it * it } + 0.01 * 0.01)
        assertEquals(rel, m.logSigma, 1e-12); assertEquals(0.1 / 1.683, m.priorRel, 1e-12)
        // Landscape (rotation 0): the height runs along y and f_y is used
        val my = SizeDistance.estimate(500.0, 300.0, 60.0, k.fy * 1.683 / 10.0, 1280, 960, 0, k, person, true)!!
        assertEquals(10.0, my.depthM, 1e-9)
        // Twice as far → half the pixels
        assertEquals(20.0, SizeDistance.estimate(500.0, 300.0, h / 2, 60.0, 1280, 960, 270, k, person, true)!!.depthM, 1e-9)
        // A box touching the edge along the measured axis may be cut off: no estimate; touching along the other axis is fine
        assertNull(SizeDistance.estimate(0.5, 300.0, h, 60.0, 1280, 960, 90, k, person, true))
        assertNull(SizeDistance.estimate(1280.0 - h - 0.5, 300.0, h, 60.0, 1280, 960, 90, k, person, true))
        assertNotNull(SizeDistance.estimate(500.0, 0.0, h, 60.0, 1280, 960, 90, k, person, true))
        // A motion box counts as less exact (15 %)
        assertTrue(SizeDistance.estimate(500.0, 300.0, h, 60.0, 1280, 960, 90, k, person, false)!!.logSigma > m.logSigma)
        // Range = Z √(1 + x² + y²): 10 m at (0.3, 0.4) is 11.180 m away
        assertEquals(11.18034, rangeFromDepth(10.0, 0.3, 0.4), 1e-5)
    }

    private fun lens(id: String) = profile.lenses.first { it.id == id }

    @Test fun focusDistance() {
        val tele = lens("4") // min focus 10 D, hyperfocal 0.03160494 D, APPROXIMATE
        // Diopters → metres: 1 / D. 0.1 D = 10 m.
        val o = FocusDistance.estimate(0.1f, FocusDistance.AF_STATE_FOCUSED_LOCKED, tele, 0.0)
        val m = o.measurement!!
        assertEquals(10.0, m.depthM, 1e-5); assertEquals("ok", o.reason)
        // σ_D = D_h √(1/3 + 0.5²) = 0.03160494 × 0.763763 = 0.024139 D → ln-σ = 0.024139 / 0.1 = 0.24139 (±2.4 m at 10 m)
        assertEquals(0.03160494 * sqrt(1.0 / 3 + 0.25) / 0.1, m.logSigma, 1e-6)
        assertEquals(0.5, FocusDistance.estimate(2.0f, 4, tele, 0.0).measurement!!.depthM, 1e-9)
        // An approaching object (|Ż/Z| 0.5/s) adds 0.5 × 0.3 s = 15 % for the AF latency
        val moving = FocusDistance.estimate(0.1f, 4, tele, 0.5).measurement!!
        assertEquals(sqrt(m.logSigma * m.logSigma + 0.15 * 0.15), moving.logSigma, 1e-9)
        // "Say so": every case without a value gives its reason
        assertTrue(FocusDistance.estimate(0.1f, 4, lens("3"), 0.0).reason.contains("fixed-focus")) // the UW has min focus 0
        assertTrue(FocusDistance.estimate(0.1f, 4, tele.copy(focusDistanceCalibration = "UNCALIBRATED"), 0.0).reason.contains("UNCALIBRATED: focus ignored"))
        assertTrue(FocusDistance.estimate(0.1f, 4, tele.copy(focusDistanceCalibration = null), 0.0).reason.contains("not reported"))
        assertTrue(FocusDistance.estimate(0.1f, 2, tele, 0.0).reason.startsWith("AF not locked")) // passive: not on the object
        assertTrue(FocusDistance.estimate(0.1f, null, tele, 0.0).reason.startsWith("AF not locked"))
        assertTrue(FocusDistance.estimate(null, 4, tele, 0.0).reason.contains("no focus distance"))
        // At or beyond the hyperfocal distance (31.6 m for the tele) everything far is sharp: no value
        assertNull(FocusDistance.estimate(0.03f, 4, tele, 0.0).measurement)
        // CALIBRATED: depth of field only, σ_D = D_h / √3
        assertEquals(0.03160494 / sqrt(3.0) / 0.1, FocusDistance.estimate(0.1f, 4, tele.copy(focusDistanceCalibration = "CALIBRATED"), 0.0).measurement!!.logSigma, 1e-6)
        // Main lens: hyperfocal 0.09425 D → ln-σ at 5 m 0.07199 / 0.2 = 0.36: focus helps only close up there
        p(String.format(Locale.US, "focus σ (ln Z): tele 5 m %.3f, 10 m %.3f, 20 m %.3f; main 5 m %.3f, 10 m %.3f (hyperfocal: tele %.1f m, main %.1f m, UW fixed focus)",
            FocusDistance.estimate(0.2f, 4, tele, 0.0).measurement!!.logSigma, m.logSigma, FocusDistance.estimate(0.05f, 4, tele, 0.0).measurement!!.logSigma,
            FocusDistance.estimate(0.2f, 4, lens("2"), 0.0).measurement!!.logSigma, FocusDistance.estimate(0.1f, 4, lens("2"), 0.0).measurement?.logSigma ?: Double.NaN,
            1 / tele.hyperfocalDiopters!!, 1 / lens("2").hyperfocalDiopters!!))
    }

    @Test fun afStateConstantsMatchTheSdk() {
        // The capture callback passes CONTROL_AF_STATE through as an Int; the values are the SDK's own constants
        // (compile-time constants of android.jar, inlined here).
        assertEquals(android.hardware.camera2.CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED, FocusDistance.AF_STATE_FOCUSED_LOCKED)
        assertEquals(android.hardware.camera2.CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED, FocusDistance.AF_STATE_PASSIVE_FOCUSED)
        assertEquals(5, android.hardware.camera2.CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) // as FrameMeta.afState's comment says
    }

    @Test fun fusionWeights() {
        // ln-σ 0.1 and 0.2: weights 1/0.01 = 100 and 1/0.04 = 25 → 0.8 and 0.2; ln Z = 0.8 ln 10 + 0.2 ln 12;
        // fused ln-σ = 1 / √125 = 0.089443
        val a = DistanceMeasurement(DistanceSource.SIZE, 10.0, 1.0, "a")
        val b = DistanceMeasurement(DistanceSource.FOCUS, 12.0, 2.4, "b")
        val fz = DistanceFusion.inverseVariance(listOf(a, b))!!
        assertEquals(listOf(0.8, 0.2), fz.weights.map { Math.round(it * 1e9) / 1e9 })
        assertEquals(exp(0.8 * ln(10.0) + 0.2 * ln(12.0)), fz.depthM, 1e-9)
        assertEquals(1 / sqrt(125.0), fz.logSigma, 1e-9)
        // Equal σ: the geometric mean, σ / √2
        val c = DistanceFusion.inverseVariance(listOf(a, a.copy(depthM = 40.0, sigmaM = 4.0)))!!
        assertEquals(20.0, c.depthM, 1e-9); assertEquals(0.1 / sqrt(2.0), c.logSigma, 1e-12)
        // One alone passes through; nothing usable → null
        assertEquals(10.0, DistanceFusion.inverseVariance(listOf(a))!!.depthM, 1e-12)
        assertNull(DistanceFusion.inverseVariance(listOf(a.copy(sigmaM = 0.0), a.copy(depthM = Double.NaN))))
        assertNull(DistanceFusion.inverseVariance(emptyList()))
    }

    private fun sizeM(z: Double, noiseRel: Double, priorRel: Double = 0.1 / 1.683) =
        DistanceMeasurement(DistanceSource.SIZE, z, z * sqrt(noiseRel * noiseRel + priorRel * priorRel), "s", priorRel)

    @Test fun filterKeepsThePriorsBias() {
        // A man 1.90 m tall standing still at 10 m: with the 1.683 m prior every size measurement says 10 × 1.683/1.90
        // = 8.858 m, plus 7 % box noise. 300 measurements average the noise, not the prior's error: the filter's σ must
        // stay at the prior's 5.9 % (a one-state filter would shrink it to 0.5 % and call 8.86 m certain).
        val rnd = Random(5)
        val biased = 10.0 * 1.683 / 1.90
        var fl: DistanceFilter? = null
        repeat(300) {
            val m = sizeM(biased * exp(0.07 * rnd.nextGaussian()), 0.07)
            fl = fl?.also { f -> f.predict(1 / 30.0, DistanceConfig()); f.add(m) } ?: DistanceFilter.start(m)
        }
        val f = fl!!
        val err = abs(ln(f.depthM / 10.0))
        assertEquals(biased, f.depthM, 0.15)
        assertTrue("σ ${f.logSigma} fell below the prior's spread", f.logSigma >= 0.1 / 1.683 * 0.99)
        assertTrue("true distance outside 2.5 σ", err < 2.5 * f.logSigma)
        val sizeOnly = String.format(Locale.US, "size only (300 frames) → %.2f m ± %.1f %% (truth 10 m, %.1f σ away)", f.depthM, 100 * f.logSigma, err / f.logSigma)
        // Focus readings (unbiased, ±12 %) learn the man's size: depth → 10 m, size factor → 1.90 / 1.683 = 1.129
        repeat(40) { f.add(DistanceMeasurement(DistanceSource.FOCUS, 10.0 * exp(0.12 * rnd.nextGaussian()), 1.2, "f")); repeat(5) { f.add(sizeM(biased * exp(0.07 * rnd.nextGaussian()), 0.07)) } }
        assertEquals(10.0, f.depthM, 0.35); assertEquals(1.90 / 1.683, f.sizeFactor, 0.04)
        assertTrue(f.logSigma < 0.1 / 1.683)
        p(String.format(Locale.US, "filter, a 1.90 m man at 10 m with the 1.683 m prior: %s; after 40 focus readings → %.2f m ± %.1f %%, size factor %.3f (truth 1.129)",
            sizeOnly, f.depthM, 100 * f.logSigma, f.sizeFactor))
    }

    @Test fun filterLearnsTheRate() {
        // Prediction: u += v·dt; σ² grows by dt²·σ_v² + random walk. From a start the rate is 0 ± 0.5/s.
        val cfg = DistanceConfig()
        val f0 = DistanceFilter.start(DistanceMeasurement(DistanceSource.FOCUS, 20.0, 1.0, "f"))
        val s0 = f0.logSigma; val sv = f0.rateSigma
        f0.predict(1.0, cfg)
        assertEquals(20.0, f0.depthM, 1e-9) // rate 0: no change
        assertEquals(sqrt(s0 * s0 + sv * sv + 0.05 * 0.05), f0.logSigma, 1e-9)
        f0.predict(0.0, cfg); assertEquals(20.0, f0.depthM, 1e-9) // dt 0: no change
        // A person walking toward the phone at 2 m/s from 20 m, detector boxes at 10 Hz (5 % noise): after 3 s the
        // filter has learned Ż/Z = −2/Z and follows the distance between measurements
        val rnd = Random(11)
        val prior = 0.1 / 1.683
        var f: DistanceFilter? = null
        var z = 20.0
        for (k in 0 until 90) {
            if (k > 0) { f!!.predict(1 / 30.0, cfg); z -= 2.0 / 30 }
            if (k % 3 == 0) {
                val m = DistanceMeasurement(DistanceSource.SIZE, z * exp(0.05 * rnd.nextGaussian()), z * sqrt(0.05 * 0.05 + prior * prior), "s", prior)
                f = f?.also { it.add(m) } ?: DistanceFilter.start(m)
            }
        }
        val ff = f!!
        p(String.format(Locale.US, "rate: walking 2 m/s from 20 m, after 3 s at %.1f m: filter %.2f m, Ż/Z %.3f ± %.3f /s (truth %.3f)", z, ff.depthM, ff.rate, ff.rateSigma, -2 / z))
        assertEquals(-2 / z, ff.rate, 3 * ff.rateSigma)
        assertTrue(ff.rateSigma < 0.1)
        assertEquals(z, ff.depthM, 2.5 * ff.sigmaM)
    }

    @Test fun priorsTable() {
        // The shipped table: every class with a source and a plausible size; the stage reads it by AppClass name
        val t = SizePriorTable.parse(File("src/main/assets/config/distance_priors.json").readText())
        assertEquals(1, t.version)
        assertEquals(setOf("PERSON", "CAR", "BUS", "TRUCK"), t.priors.map { it.cls }.toSet())
        for (pr in t.priors) {
            assertNotNull(AppClass.valueOf(pr.cls))
            assertTrue(pr.source.contains("http")); assertTrue(pr.meanM in 1.0..4.0); assertTrue(pr.sdM > 0 && pr.sdM < pr.meanM / 2)
            assertEquals(Dimension.HEIGHT, pr.dimension)
        }
        assertEquals(1.683, t.forClass(AppClass.PERSON)!!.meanM, 0.0)
        assertNull(t.forClass(AppClass.DOG)) // no prior: no size estimate (focus only)
        // Person: CDC means 175.3 and 161.3 cm, SDs from the 5th–95th percentile spans / 3.29 → mixture SD 10.0 cm
        val sm = (187.4 - 162.8) / 3.29; val sw = (172.5 - 149.8) / 3.29
        assertEquals(0.100, sqrt((sm * sm + sw * sw) / 2 + 7.0 * 7.0) / 100, 0.001)
        // Truck: uniform 1.6–4.0 m → SD 2.4/√12 = 0.693
        assertEquals(0.69, 2.4 / sqrt(12.0), 0.005)
    }

    @Test fun lensFocusFieldsFromProbe() {
        val l: List<LensProfile> = profile.lenses
        assertEquals(listOf(true, false, true), listOf("2", "3", "4").map { id -> l.first { it.id == id }.hasAutofocus })
        assertEquals(listOf("APPROXIMATE", "APPROXIMATE", "APPROXIMATE"), listOf("2", "3", "4").map { id -> l.first { it.id == id }.focusDistanceCalibration })
        assertEquals(0.03160494f, lens("4").hyperfocalDiopters!!, 1e-8f)
        assertEquals(3280, lens("3").activeArrayWidth); assertEquals(2464, lens("3").activeArrayHeight)
    }
}
