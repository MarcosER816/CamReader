package com.motionscout.settings

import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.motion.MotionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 9 (D-052): the settings' defaults, storage format and the rules the app applies from them. */
class AppSettingsTest {
    @Test fun defaultsAreTheBehaviourBeforePhase9() {
        val s = AppSettings()
        assertEquals(OverlayLayers(true, true, true, true, true, true, true), s.overlay)
        assertEquals(Sensitivity.NORMAL, s.sensitivity)
        assertEquals(0, s.minObjectPx)
        assertEquals(null, s.maxZoom)
        assertTrue(s.saveFullStill)
        assertEquals(null, s.recaptureAfterMin)
        assertFalse("no GPS unless the user turns it on", s.gpsInExif)
        assertTrue("per-object shutter and ISO on (D-054)", s.objectExposure)
        for (r in Region.entries) for (c in AppClass.entries) assertTrue(s.captureAllowed(c, r))
        // NORMAL leaves the motion thresholds as they were
        assertEquals(MotionConfig(), MotionConfig().withSensitivity(Sensitivity.NORMAL))
    }

    @Test fun jsonRoundTripAndTolerance() {
        val s = AppSettings(OverlayLayers(mask = false, distance = false), setOf("SKY:BIRD"), Sensitivity.HIGH, 16, 1.5, false, 15, true)
        val text = AppSettings.encode(s)
        println(text)
        assertEquals(s, AppSettings.decode(text))
        // a newer build's extra field and a missing one: the rest still loads
        assertEquals(s.copy(gpsInExif = false), AppSettings.decode(text.replace(",\"gpsInExif\":true", "").replace("{\"overlay\"", "{\"future\":1,\"overlay\"")))
        // a settings string from before D-054 (no objectExposure): on
        assertTrue(AppSettings.decode(text.replace(",\"objectExposure\":true", "")).objectExposure)
        // garbage or nothing: defaults
        assertEquals(AppSettings(), AppSettings.decode("not json"))
        assertEquals(AppSettings(), AppSettings.decode(null))
        // an unknown enum value (a removed sensitivity) falls back to its default
        assertEquals(Sensitivity.NORMAL, AppSettings.decode(text.replace("\"HIGH\"", "\"EXTREME\"")).sensitivity)
    }

    @Test fun classesPerRegion() {
        val s = AppSettings().withClass(Region.SKY, AppClass.BIRD, false)
        assertFalse(s.captureAllowed(AppClass.BIRD, Region.SKY))
        assertTrue("only in the sky", s.captureAllowed(AppClass.BIRD, Region.GROUND))
        assertTrue("no class yet: not filtered", s.captureAllowed(null, Region.SKY))
        assertFalse("no region: the UNSURE list", AppSettings().withClass(Region.UNSURE, AppClass.CAR, false).captureAllowed(AppClass.CAR, null))
        assertEquals(AppSettings(), s.withClass(Region.SKY, AppClass.BIRD, true))
        // the screen lists each region's own classes (§0.5) and "unknown" (auto-capture takes unknown movers, D-053)
        assertEquals(listOf(AppClass.BIRD, AppClass.AIRPLANE, AppClass.HELICOPTER, AppClass.DRONE, AppClass.OTHER, AppClass.UNKNOWN), AppSettings.classesOf(Region.SKY))
        assertEquals(AppClass.entries.toList(), AppSettings.classesOf(Region.UNSURE))
        for (r in Region.entries) assertTrue(r.name, AppClass.UNKNOWN in AppSettings.classesOf(r))
        assertTrue("unknown on by default", AppSettings().captureAllowed(AppClass.UNKNOWN, Region.GROUND))
        assertFalse(AppSettings().withClass(Region.GROUND, AppClass.UNKNOWN, false).captureAllowed(AppClass.UNKNOWN, Region.GROUND))
    }

    @Test fun sensitivityScalesBothNoiseMultiples() {
        val base = MotionConfig()
        val low = base.withSensitivity(Sensitivity.LOW); val high = base.withSensitivity(Sensitivity.HIGH)
        assertEquals(base.noiseK * 1.3, low.noiseK, 1e-12); assertEquals(base.changeNoiseK * 1.3, low.changeNoiseK, 1e-12)
        assertEquals(base.noiseK * 0.8, high.noiseK, 1e-12); assertEquals(base.changeNoiseK * 0.8, high.changeNoiseK, 1e-12)
        assertEquals(base.copy(noiseK = low.noiseK, changeNoiseK = low.changeNoiseK), low)
    }

    @Test fun memoryStore() {
        val st = MemorySettingsStore()
        st.save(AppSettings(minObjectPx = 8))
        assertEquals(8, st.load().minObjectPx)
        assertEquals(1, st.saves)
    }
}
