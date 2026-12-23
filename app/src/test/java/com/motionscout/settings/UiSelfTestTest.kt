package com.motionscout.settings

import android.graphics.Bitmap
import com.motionscout.gallery.CaptureItem
import com.motionscout.gallery.CaptureRepository
import com.motionscout.gallery.SavedFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Review (D-053): the Phase 9 on-device self-test (Probe → ui) run on the JVM, on Robolectric's Android: the settings
 * round trip leaves the user's settings alone, the GPS IFD reads back through android.media.ExifInterface, the merged
 * manifest asks for no network permission, and a failing gallery fails the check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UiSelfTestTest {
    private class FakeCaptures(val items: List<CaptureItem>, val fail: Boolean = false) : CaptureRepository {
        override fun list(): List<CaptureItem> = if (fail) error("MediaStore gone") else items
        override fun delete(item: CaptureItem): String? = error("the self-test must not delete")
        override fun thumbnail(file: SavedFile, sizePx: Int): Bitmap? = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        override fun picture(file: SavedFile, maxPx: Int): Bitmap? = null
        override fun latest(): SavedFile? = null
        override fun share(items: List<CaptureItem>) = error("the self-test must not share")
    }

    private val item = CaptureItem("20261221_100000_000_car_3", SavedFile("20261221_100000_000_car_3.jpg", "content://x/1", 1000, 0), null, null,
        "car", 3, null, null, null, null, sidecarError = "no sidecar")

    @Test fun passesAndLeavesTheUsersSettingsAlone() {
        val ctx = RuntimeEnvironment.getApplication()
        val mine = AppSettings(minObjectPx = 64)
        PrefsSettingsStore(ctx).save(mine)
        val r = UiSelfTest.run(ctx, FakeCaptures(listOf(item)))
        println("ui self-test: $r")
        assertTrue(r.settingsError ?: "settings", r.settingsRoundTrip)
        assertEquals(mine, r.currentSettings)
        assertEquals("the user's settings are untouched", mine, PrefsSettingsStore(ctx).load())
        assertFalse("the scratch file is removed", ctx.getSharedPreferences(UiSelfTest.SCRATCH_PREFS, 0).contains(PrefsSettingsStore.KEY))
        assertEquals(1, r.captures); assertEquals(1, r.sidecarErrors); assertEquals(true, r.thumbnailOk)
        assertNull(r.gpsError); assertEquals(emptyList<String>(), r.gpsMismatches)
        assertEquals(-33.8567844, r.gpsRead!![0], 1e-4); assertEquals(151.2152967, r.gpsRead[1], 1e-4); assertEquals(58.3, r.gpsRead[2], 0.01)
        assertTrue(r.requestedPermissions.toString(), "android.permission.CAMERA" in r.requestedPermissions)
        assertEquals(emptyList<String>(), r.networkPermissions)
        assertTrue(r.allPass)
    }

    @Test fun aBrokenGalleryFailsTheCheck() {
        val ctx = RuntimeEnvironment.getApplication()
        val r = UiSelfTest.run(ctx, FakeCaptures(emptyList(), fail = true))
        assertTrue(r.galleryError!!.contains("MediaStore gone"))
        assertNull(r.currentSettings) // never saved: the defaults apply
        assertFalse(r.allPass)
        // no captures: nothing to thumbnail, still a pass
        assertNull(UiSelfTest.run(ctx, FakeCaptures(emptyList())).thumbnailOk)
    }
}
