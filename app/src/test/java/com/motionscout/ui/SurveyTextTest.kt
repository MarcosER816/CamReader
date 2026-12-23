package com.motionscout.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.motionscout.capture.CaptureState
import com.motionscout.perf.PerfLevel
import com.motionscout.perf.StorageGuard
import com.motionscout.settings.OverlayLayers
import com.motionscout.track.Radial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-065: the status in plain words, the picture's labels, and the colours' contrast. Plain JVM. */
class SurveyTextTest {
    private fun title(f: SurveyFacts) = SurveyText.message(f).title

    @Test fun whatIsBrokenComesFirst() {
        val all = SurveyFacts(running = false, cameraError = "another app is using the camera: waiting for it", recognitionError = "x", storage = StorageGuard.State.FULL, auto = true, state = CaptureState.ZOOMING)
        assertEquals(SurveyMessage("The camera is not available", "Another app is using the camera: waiting for it.", Tone.PROBLEM), SurveyText.message(all))
        assertEquals("Starting the camera…", title(all.copy(cameraError = null)))
        assertEquals("The storage is full", title(all.copy(cameraError = null, running = true)))
        assertEquals("The last photo was not saved", title(SurveyFacts(auto = true, saveError = "no room")))
        assertEquals("Objects cannot be recognised", title(all.copy(cameraError = null, running = true, storage = StorageGuard.State.OK)))
        // without photos a full storage is no problem yet
        assertEquals("Nothing is moving", title(SurveyFacts(storage = StorageGuard.State.FULL)))
    }

    @Test fun saysWhatItIsDoing() {
        val f = SurveyFacts(auto = true, target = "person", photographed = 1)
        assertEquals("Getting ready for the person", title(f.copy(state = CaptureState.CANDIDATE)))
        assertEquals("Zooming in on the person", title(f.copy(state = CaptureState.ZOOMING)))
        assertEquals("Photographing the moving object", title(f.copy(state = CaptureState.CAPTURING, target = "unknown")))
        assertEquals("Turn the phone left", title(f.copy(state = CaptureState.CANDIDATE, turn = "left")))
        assertEquals(SurveyMessage("2 moving objects", "1 object photographed"), SurveyText.message(f.copy(moving = 2)))
        assertEquals(SurveyMessage("1 moving object", "Tap Start photos: each new object once."), SurveyText.message(SurveyFacts(moving = 1)))
        assertEquals("The phone is hot: working slower", SurveyText.message(f.copy(perf = PerfLevel.LOW, hot = true)).detail)
        assertEquals("Recording a test clip, 40 %", title(f.copy(clip = 0.4)))
    }

    /** The words agree with the arrow: the phone's sensor lies on its side (90°), so "sensor up" (−y) is the picture's right. */
    @Test fun turnsTheRightWay() {
        assertEquals("right", SurveyText.turn(0.0, -1.0, 90)); assertEquals("left", SurveyText.turn(0.0, 1.0, 90))
        assertEquals("down", SurveyText.turn(1.0, 0.2, 90)); assertEquals("up", SurveyText.turn(-1.0, 0.2, 90))
        assertEquals("right", SurveyText.turn(1.0, 0.0, 0)); assertEquals("down", SurveyText.turn(0.0, 1.0, 0))
    }

    @Test fun labels() {
        val l = OverlayLayers()
        assertEquals("person #3 ▲ ✓", pictureLabel(3, "person", null, Radial.APPROACHING, true, l))
        assertEquals("#3", pictureLabel(3, null, null, Radial.LATERAL, false, l))
        assertEquals("", pictureLabel(3, "person", null, Radial.APPROACHING, true, l.copy(ids = false)))
        // never outside the picture: above the box, else below, and not past the right edge
        assertEquals(70f, labelPlace(floatArrayOf(90f, 50f, 98f, 60f), 30f, 10f, 2f, 100f, 100f).x)
        assertEquals(38f, labelPlace(floatArrayOf(90f, 50f, 98f, 60f), 30f, 10f, 2f, 100f, 100f).y)
        assertEquals(62f, labelPlace(floatArrayOf(5f, 5f, 98f, 60f), 30f, 10f, 2f, 100f, 100f).y)
        assertEquals(90f, labelPlace(floatArrayOf(0f, 0f, 100f, 100f), 30f, 10f, 2f, 100f, 100f).y)
        // two names at the same height: the second goes above the first
        val first = floatArrayOf(10f, 38f, 40f, 48f)
        assertEquals(27f, labelPlace(floatArrayOf(20f, 50f, 60f, 90f), 30f, 10f, 2f, 100f, 100f, listOf(first)).y)
    }

    /** D-066: zoomed in: somebody outside the picture is pointed at from its edge. */
    @Test fun whereTheOthersAre() {
        val view = floatArrayOf(0f, 100f, 400f, 700f)
        assertEquals(null, edgePoint(399f, 101f, view, 20f))
        val (right, way) = edgePoint(900f, 400f, view, 20f)!!; assertEquals(380f, right.x, 0.01f); assertEquals(400f, right.y, 0.01f); assertEquals(1f, way.x, 0.001f)
        val (up, wayUp) = edgePoint(200f, -500f, view, 20f)!!; assertEquals(120f, up.y, 0.01f); assertEquals(200f, up.x, 0.01f); assertEquals(-1f, wayUp.y, 0.001f)
        for (x in -900..1300 step 100) for (y in -900..1700 step 100) edgePoint(x.toFloat(), y.toFloat(), view, 20f)?.let { (p, _) -> assertTrue("$x $y $p", p.x in 19.9f..380.1f && p.y in 119.9f..680.1f) }
    }

    @Test fun textCanBeRead() {
        fun ratio(a: Color, b: Color): Double { val x = a.luminance() + 0.05; val y = b.luminance() + 0.05; return maxOf(x, y) / minOf(x, y) }
        fun pairs(c: ColorScheme) = listOf(c.onPrimary to c.primary, c.onPrimaryContainer to c.primaryContainer, c.onSecondaryContainer to c.secondaryContainer,
            c.onSurface to c.surface, c.onSurface to c.surfaceContainer, c.onSurface to c.surfaceContainerHighest, c.onSurfaceVariant to c.surface, c.onSurfaceVariant to c.surfaceContainer,
            c.primary to c.surface, c.primary to c.surfaceContainer, c.error to c.surface, c.error to c.surfaceContainer)
        val worst = listOf(DarkColors, LightColors).flatMap { pairs(it) }.minOf { (a, b) -> ratio(a, b) }
        val black = listOf(DarkColors.primary, DarkColors.error, DarkColors.onSurfaceVariant).minOf { ratio(it, Color.Black) }
        println("lowest contrast: screens ${"%.1f".format(worst)}, on black ${"%.1f".format(black)}")
        assertTrue("$worst", worst >= 4.5 && black >= 4.5)
    }
}
