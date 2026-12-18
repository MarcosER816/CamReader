package com.motionscout.profile

import com.motionscout.core.ZoomSweepPlan
import com.motionscout.probe.ProbeJson
import com.motionscout.probe.ProbeReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mark's real probe from the POCO F7 Ultra (docs/proof/phase0_probe.json, copied to test resources).
 * Pins the facts later phases rely on; if a future probe differs, this test tells us what changed.
 */
class RealDeviceProfileTest {
    private val json = javaClass.classLoader!!.getResource("phase0_probe_poco_f7_ultra.json")!!.readText()
    private val report = ProbeJson.decodeFromString(ProbeReport.serializer(), json)
    private val p = DeviceCameraProfile.from(report)

    @Test fun device() {
        assertEquals("SM8750", report.device.socModel)
        assertEquals(37, report.device.sdkInt)
    }

    @Test fun lenses() {
        assertEquals("0", p.logicalCameraId)
        assertEquals(listOf("3" to LensRole.ULTRAWIDE, "2" to LensRole.MAIN, "4" to LensRole.TELE), p.lenses.map { it.id to it.role })
        // hFOV from focal length and sensor width: main 2*atan(8.2575/11.7) = 70.4 deg
        assertEquals(70.43, p.lens(LensRole.MAIN)!!.hFovDeg!!, 0.01)
        assertEquals(96.91, p.lens(LensRole.ULTRAWIDE)!!.hFovDeg!!, 0.01)
        assertEquals(0.625f, p.lens(LensRole.ULTRAWIDE)!!.zoomEquivalent!!, 0.001f)
        assertEquals(2.423f, p.lens(LensRole.TELE)!!.zoomEquivalent!!, 0.001f)
        assertNull(p.lens(LensRole.ULTRAWIDE)!!.minFocusDistanceM) // 0 diopters: fixed focus
        assertEquals(0.1f, p.lens(LensRole.TELE)!!.minFocusDistanceM!!, 1e-6f)
    }

    @Test fun zoomAndSwitching() {
        assertEquals(0.6f, p.zoomRatioMin); assertEquals(10f, p.zoomRatioMax)
        assertEquals(true, p.ultrawideReachableViaZoom)
        assertEquals(true, p.teleReachableViaZoom)
        assertEquals(mapOf("3" to 0.6f, "2" to 1.0f, "4" to 2.4f), p.switchUpRatios)
        assertEquals(mapOf("4" to 8.0f, "2" to 2.3f, "3" to 0.95f), p.switchDownRatios)
        assertEquals(2.4f, p.opticalMaxZoomRatio)
        assertEquals((342.0 + 343.6) / 2, p.medianSwitchLatencyMs!!, 1e-9)
        assertEquals(379.4, p.maxSwitchLatencyMs!!, 1e-9)
        assertEquals(ZoomSweepPlan.build(0.6f, 10f).map { it.ratio }, report.zoomSweep!!.steps.map { it.requestedRatio })
    }

    @Test fun streamsAndSizes() {
        assertEquals(4096 to 3072, p.maxJpegSize)       // 12.6 MP: the 50 MP mode is NOT exposed
        assertNull(p.maxResolutionJpegSize)
        assertTrue(p.timestampRealtime)
        assertEquals(true, p.concurrentPhysicalStreams) // ultrawide + tele streamed together
    }

    @Test fun liteRtEndToEnd() {
        val gpu = report.liteRt!!.runs.first { it.model == "yolo26n.tflite" && it.accelerator == "GPU" }
        assertEquals(19.59, LiteRtTiming.endToEndMs(gpu)!!, 0.01)
        assertTrue(report.liteRt!!.runs.filter { it.model.startsWith("yolo26n") }.all { it.matchesExpected == true })
    }
}
