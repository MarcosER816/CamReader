package com.motionscout.profile

import com.motionscout.core.ZoomSweepPlan
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parses the SYNTHETIC sample probe JSON (src/test/resources) into a DeviceCameraProfile. */
class DeviceCameraProfileTest {
    private val json = javaClass.classLoader!!.getResource("sample_probe_synthetic.json")!!.readText()
    private val report = ProbeJson.decodeFromString(ProbeReport.serializer(), json)

    @Test fun parsesSampleProbeJsonIntoProfile() {
        val p = DeviceCameraProfile.fromJson(json)
        assertEquals("0", p.logicalCameraId)
        assertEquals(0.6f, p.zoomRatioMin)
        assertEquals(60f, p.zoomRatioMax)
        assertTrue(p.ultrawideAdvertised)
        assertEquals(listOf("3" to LensRole.ULTRAWIDE, "2" to LensRole.MAIN, "4" to LensRole.TELE), p.lenses.map { it.id to it.role })
    }

    @Test fun lensGeometryFromFocalLengthAndSensor() {
        val p = DeviceCameraProfile.from(report)
        val main = p.lens(LensRole.MAIN)!!
        // hFOV = 2 atan(9.8 / (2 * 6.2)) = 76.640 deg
        assertEquals(76.640, main.hFovDeg!!, 0.001)
        assertEquals(1.0f, main.zoomEquivalent!!, 1e-4f)
        // (f_tele / w_tele) / (f_main / w_main) = (8.86/5.6) / (6.2/9.8) = 2.5008
        assertEquals(2.501f, p.lens(LensRole.TELE)!!.zoomEquivalent!!, 0.002f)
        assertEquals(0.1f, main.minFocusDistanceM!!, 1e-6f)
    }

    @Test fun sweepDerivedFacts() {
        val p = DeviceCameraProfile.from(report)
        assertEquals(true, p.ultrawideReachableViaZoom)
        assertEquals(true, p.teleReachableViaZoom)
        assertEquals(mapOf("3" to 0.6f, "2" to 1.0f, "4" to 2.5f), p.switchUpRatios)
        assertEquals(2.3f, p.switchDownRatios["2"])
        assertEquals(0.95f, p.switchDownRatios["3"]) // first value below 1.0 on the way down
        assertEquals(2.5f, p.opticalMaxZoomRatio)
        assertTrue(p.opticalMaxSource.startsWith("observed"))
        assertEquals((195.5 + 210.0) / 2, p.medianSwitchLatencyMs!!, 1e-9)
        assertEquals(230.1, p.maxSwitchLatencyMs!!, 1e-9)
    }

    @Test fun capabilitiesAndSizes() {
        val p = DeviceCameraProfile.from(report)
        assertEquals(4096 to 3072, p.maxJpegSize)
        assertEquals(4096 to 3072, p.maxYuvSize)
        assertEquals(8192 to 6144, p.maxResolutionJpegSize)
        assertTrue(p.timestampRealtime)
        assertEquals(true, p.concurrentPhysicalStreams) // trial ["3","4"] configured with frames
    }

    @Test fun withoutSweepOpticalMaxIsComputedFromTeleGeometry() {
        val p = DeviceCameraProfile.from(report.copy(zoomSweep = null))
        assertNull(p.ultrawideReachableViaZoom)
        assertNull(p.teleReachableViaZoom)
        assertEquals(2.501f, p.opticalMaxZoomRatio, 0.002f)
        assertTrue(p.opticalMaxSource.startsWith("computed"))
        // Without a sweep the main lens is the physical camera matching the logical FOV.
        assertEquals("2", p.lens(LensRole.MAIN)!!.id)
    }

    @Test fun teleNeverActiveMeansOpticalMaxIsMain() {
        val sweep = report.zoomSweep!!
        val noTele = sweep.copy(steps = sweep.steps.map { if (it.settledPhysicalId == "4") it.copy(settledPhysicalId = "2") else it })
        val p = DeviceCameraProfile.from(report.copy(zoomSweep = noTele))
        assertEquals(false, p.teleReachableViaZoom)
        assertEquals(1.0f, p.opticalMaxZoomRatio)
    }

    @Test fun ultrawideNotActiveAtMinZoomIsReported() {
        val sweep = report.zoomSweep!!
        val noUw = sweep.copy(steps = sweep.steps.map { if (it.settledPhysicalId == "3") it.copy(settledPhysicalId = "2") else it })
        val p = DeviceCameraProfile.from(report.copy(zoomSweep = noUw))
        assertEquals(false, p.ultrawideReachableViaZoom)
    }

    @Test fun sampleSweepFollowsTheAppsPlan() {
        val plan = ZoomSweepPlan.build(0.6f, 60f)
        assertEquals(plan.map { it.ratio to it.direction }, report.zoomSweep!!.steps.map { it.requestedRatio to it.direction })
    }

    @Test fun reportRoundTripsAndIgnoresUnknownKeys() {
        assertTrue(json.contains("futureFieldThatOldParsersMustIgnore"))
        val again = ProbeJson.decodeFromString(ProbeReport.serializer(), ProbeJson.encodeToString(ProbeReport.serializer(), report))
        assertEquals(report, again)
        assertFalse(report.createdAtUtc.isEmpty())
    }

    @Test fun summaryMentionsKeyFindings() {
        val text = ProfileSummary.lines(report).joinToString("\n")
        assertTrue(text, text.contains("optical max zoom = 2.50×"))
        assertTrue(text, text.contains("ultrawide via zoom: YES · tele via zoom: YES"))
    }
}
