package com.motionscout.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.settings.AppSettings
import com.motionscout.settings.OverlayLayers
import com.motionscout.settings.PrefsSettingsStore
import com.motionscout.settings.Sensitivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Phase 9 proof (MASTER_PROMPT): settings persistence. Every control of the real SettingsScreen is changed by a click;
 * the values must be in SharedPreferences for a new store (as the survey screen reads them) and shown again when the
 * screen is opened anew. Runs on the JVM with Robolectric (D-052).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsScreenTest {
    @get:Rule(order = 0) val activity = ComposeTestActivity()
    @get:Rule(order = 1) val compose = createComposeRule()

    @Test fun everySettingPersists() {
        val ctx = RuntimeEnvironment.getApplication()
        var shown by mutableStateOf(true)
        var asked = 0
        compose.setContent { if (shown) SettingsScreen(PrefsSettingsStore(ctx), onBack = {}) { done -> asked++; done(true) } }

        compose.onNodeWithTag("technical").performScrollTo().performClick() // on: its layers appear (D-065)
        compose.onNodeWithTag("overlay-0").performScrollTo().performClick() // motion mask off
        compose.onNodeWithTag("overlay-5").performScrollTo().performClick() // predicted paths off
        openRegion("SKY"); compose.onNodeWithTag("class-SKY-BIRD").performScrollTo().performClick()
        openRegion("GROUND"); compose.onNodeWithTag("class-GROUND-CAR").performScrollTo().performClick()
        openRegion("WATER"); compose.onNodeWithTag("class-WATER-UNKNOWN").performScrollTo().performClick() // review D-053: the unknown switch
        compose.onNodeWithTag("sensitivity-0").performScrollTo().performClick() // LOW
        compose.onNodeWithTag("minsize-3").performScrollTo().performClick() // 32 px
        compose.onNodeWithTag("maxzoom-2").performScrollTo().performClick() // 1.5×
        compose.onNodeWithTag("save-full").performScrollTo().performClick() // off
        compose.onNodeWithTag("object-exposure").performScrollTo().performClick() // off (D-054)
        compose.onNodeWithTag("gps-exif").performScrollTo().performClick() // on (permission granted)
        compose.onNodeWithTag("recapture-2").performScrollTo().performClick() // 5 min
        compose.waitForIdle()

        val expected = AppSettings(
            overlay = OverlayLayers(mask = false, predictions = false),
            disabled = setOf(AppSettings.key(Region.SKY, AppClass.BIRD), AppSettings.key(Region.GROUND, AppClass.CAR), AppSettings.key(Region.WATER, AppClass.UNKNOWN)),
            sensitivity = Sensitivity.LOW, minObjectPx = 32, maxZoom = 1.5, saveFullStill = false, recaptureAfterMin = 5, gpsInExif = true,
            objectExposure = false, technicalView = true,
        )
        val stored = PrefsSettingsStore(ctx)
        assertEquals(expected, stored.load())
        assertEquals(1, asked)
        println("stored: " + ctx.getSharedPreferences(PrefsSettingsStore.FILE, 0).getString(PrefsSettingsStore.KEY, null))

        // the screen opened again shows what was stored
        shown = false; compose.waitForIdle(); shown = true; compose.waitForIdle()
        compose.onNodeWithTag("overlay-0").performScrollTo().assertIsOff()
        compose.onNodeWithTag("overlay-1").performScrollTo().assertIsOn()
        compose.onNodeWithText("Everything but bird").assertExists()
        openRegion("SKY"); compose.onNodeWithTag("class-SKY-BIRD").performScrollTo().assertIsNotSelected()
        openRegion("WATER"); compose.onNodeWithTag("class-WATER-UNKNOWN").performScrollTo().assertIsNotSelected()
        openRegion("GROUND"); compose.onNodeWithTag("class-GROUND-BIRD").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("class-GROUND-UNKNOWN").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("sensitivity-0").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("minsize-3").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("maxzoom-2").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("save-full").performScrollTo().assertIsOff()
        compose.onNodeWithTag("object-exposure").performScrollTo().assertIsOff()
        compose.onNodeWithTag("gps-exif").performScrollTo().assertIsOn()
        compose.onNodeWithTag("recapture-2").performScrollTo().assertIsSelected()

        // turning GPS off asks nothing
        compose.onNodeWithTag("gps-exif").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(false, PrefsSettingsStore(ctx).load().gpsInExif)
        assertEquals(1, asked)
    }

    private fun openRegion(r: String) { compose.onNodeWithTag("region-$r").performScrollTo().performClick(); compose.waitForIdle() }

    @Test fun resetAsksAndPutsEverythingBack() {
        val ctx = RuntimeEnvironment.getApplication()
        PrefsSettingsStore(ctx).save(AppSettings(minObjectPx = 32, saveFullStill = false))
        compose.setContent { SettingsScreen(PrefsSettingsStore(ctx), onBack = {}) { done -> done(true) } }
        compose.onNodeWithTag("reset").performScrollTo().performClick()
        assertEquals(32, PrefsSettingsStore(ctx).load().minObjectPx)
        compose.onNodeWithTag("confirm-reset").performClick()
        compose.waitForIdle()
        assertEquals(AppSettings(), PrefsSettingsStore(ctx).load())
        compose.onNodeWithTag("save-full").performScrollTo().assertIsOn()
    }

    @Test fun refusedLocationPermissionKeepsGpsOff() {
        val ctx = RuntimeEnvironment.getApplication()
        compose.setContent { SettingsScreen(PrefsSettingsStore(ctx), onBack = {}) { done -> done(false) } }
        compose.onNodeWithTag("gps-exif").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("gps-exif").assertIsOff()
        compose.onNodeWithText("Location permission refused: GPS stays off.").assertExists()
        assertEquals(false, PrefsSettingsStore(ctx).load().gpsInExif)
    }
}
