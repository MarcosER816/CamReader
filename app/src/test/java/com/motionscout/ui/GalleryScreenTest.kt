package com.motionscout.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import com.motionscout.capture.CaptureNames
import com.motionscout.gallery.CaptureIndex
import com.motionscout.gallery.CaptureItem
import com.motionscout.gallery.CaptureRepository
import com.motionscout.gallery.SavedFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 9 proof (MASTER_PROMPT): the gallery listing. The real GalleryScreen over a repository of files as MediaStore
 * lists them (paired by CaptureIndex): every capture is listed newest first, and opens with its sidecar's facts; delete
 * removes it after asking; share hands over all its files; several at once (D-065). Runs on the JVM with Robolectric (D-052).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GalleryScreenTest {
    @get:Rule(order = 0) val activity = ComposeTestActivity()
    @get:Rule(order = 1) val compose = createComposeRule()

    private class FakeRepo(bases: List<String>) : CaptureRepository {
        val photos = bases.flatMap { listOf(file(CaptureNames.crop(it)), file(CaptureNames.full(it))) }.toMutableList()
        val sides = bases.map { file(CaptureNames.sidecar(it)) }.toMutableList()
        val deleted = ArrayList<String>(); val shared = ArrayList<CaptureItem>(); val opened: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        override fun list() = CaptureIndex.build(photos, sides) { f ->
            val b = f.name.removeSuffix(".json"); val id = b.substringAfterLast('_')
            """{"appVersion":"0.9","appGitSha":"x","createdAtLocal":"${b.take(8)} local","cropFile":null,"fullFile":null,"trackId":$id,
               "cls":"${CaptureIndex.classFromName(b)}","classEvidence":1.0,"detectorLabel":null,"region":"SKY","distanceM":42.0,"distanceSigmaM":4.0,
               "depthM":null,"distanceShown":true,"velocityMS":null,"radial":"LATERAL","radialRatePerS":null,"ttcS":null,"zoomPlanned":null,
               "zoomUsed":2.4,"zoomLimit":null,"physicalCameraId":null,"focalLengthMm":null,"fullWidth":4096,"fullHeight":3072,"boxInFull":[0.0,0.0,1.0,1.0],
               "cropInFull":null,"cropUpscale":null,"clipped":false,"predictedMs":0.0,"predictSigmaPx":null,"stateMs":{},"aimed":false}"""
        }
        override fun delete(item: CaptureItem): String? {
            deleted += item.files.map { it.name }
            photos.removeAll(item.files); sides.removeAll(item.files)
            return null
        }
        override fun thumbnail(file: SavedFile, sizePx: Int): Bitmap? = null
        override fun picture(file: SavedFile, maxPx: Int): Bitmap? { opened += file.name; return Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888) }
        override fun latest(): SavedFile? = CaptureIndex.latest(photos)
        override fun share(items: List<CaptureItem>) { shared += items }
        companion object { fun file(n: String) = SavedFile(n, "content://test/$n", 2048, 0) }
    }

    /** The listing runs on Dispatchers.IO: wait (up to 10 s, the full suite runs in parallel) for the title it sets. */
    private fun waitForTitle(n: Int) {
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Photos ($n)").fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            println(compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString("\n---\n") { it.toString() })
            println(compose.onRoot(useUnmergedTree = true).printToString())
            throw e
        }
    }

    private val older = "20261221_090000_000_bird_4"; private val newer = "20261221_101500_250_airplane_9"; private val oldest = "20261220_080000_000_bird_2"
    private fun waitForText(t: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }

    @Test fun listsNewestFirstAndOpensAPhotoWithItsFacts() {
        val repo = FakeRepo(listOf(older, newer, oldest))
        compose.setContent { GalleryScreen(repo, onBack = {}) }
        waitForTitle(3)
        compose.onNodeWithTag("gallery-list").assertExists()
        fun at(b: String) = compose.onNodeWithTag("capture-$b").fetchSemanticsNode().boundsInRoot
        assertTrue("newest first in its row", at(newer).top == at(older).top && at(newer).left < at(older).left)
        assertTrue("the older day below", at(oldest).top > at(older).bottom)
        compose.onNodeWithText("21 December 2026").assertExists(); compose.onNodeWithText("20 December 2026").assertExists()

        compose.onNodeWithTag("capture-$newer").performClick()
        waitForText("1 of 3")
        compose.onNodeWithText("airplane #9").assertExists()
        compose.onNodeWithText("42.0 ± 4.0 m away · zoom 2.40× · in the sky").assertExists()
        compose.onNodeWithText("21 December 2026, 10:15:00").assertExists()
        compose.waitUntil(10_000) { CaptureNames.crop(newer) in repo.opened }
        compose.onNodeWithTag("view-whole").performClick()
        compose.waitUntil(10_000) { CaptureNames.full(newer) in repo.opened }

        // the next photo with a swipe
        compose.onNodeWithTag("viewer").performTouchInput { swipeLeft() }
        waitForText("2 of 3"); compose.onNodeWithText("bird #4").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        waitForTitle(3)
    }

    @Test fun sharesAndDeletesOneFromTheViewer() {
        val repo = FakeRepo(listOf(older, newer))
        compose.setContent { GalleryScreen(repo, onBack = {}) }
        waitForTitle(2)
        compose.onNodeWithTag("capture-$newer").performClick(); waitForText("1 of 2")
        compose.onNodeWithContentDescription("Share").performClick()
        assertEquals(listOf(newer), repo.shared.map { it.base })
        assertEquals("all three files", 3, repo.shared.single().files.size)

        // delete asks first; then every file goes and the next photo is shown
        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithText("Delete this photo?").assertExists()
        assertTrue(repo.deleted.isEmpty())
        compose.onNodeWithTag("confirm-delete").performClick()
        waitForText("1 of 1"); compose.onNodeWithText("bird #4").assertExists()
        assertEquals(listOf(CaptureNames.crop(newer), CaptureNames.full(newer), CaptureNames.sidecar(newer)), repo.deleted)
    }

    @Test fun choosesSeveralByHoldingAndDeletesThem() {
        val repo = FakeRepo(listOf(older, newer, oldest))
        compose.setContent { GalleryScreen(repo, onBack = {}) }
        waitForTitle(3)
        compose.onNodeWithTag("capture-$older").performTouchInput { longClick() }
        compose.onNodeWithText("1 chosen").assertExists()
        compose.onNodeWithTag("capture-$oldest").performClick(); compose.onNodeWithText("2 chosen").assertExists()
        compose.onNodeWithContentDescription("Share").performClick(); assertEquals(listOf(older, oldest), repo.shared.map { it.base })
        compose.onNodeWithContentDescription("Delete").performClick(); compose.onNodeWithText("Delete 2 photos?").assertExists()
        compose.onNodeWithText("Keep").performClick(); assertTrue(repo.deleted.isEmpty())
        compose.onNodeWithContentDescription("Delete").performClick(); compose.onNodeWithTag("confirm-delete").performClick()
        waitForTitle(1)
        assertEquals(6, repo.deleted.size); compose.onNodeWithTag("capture-$newer").assertExists()
    }

    @Test fun showsOneKindOnly() {
        compose.setContent { GalleryScreen(FakeRepo(listOf(older, newer, oldest)), onBack = {}) }
        waitForTitle(3)
        compose.onNodeWithText("bird 2").performClick()
        compose.onNodeWithTag("capture-$newer").assertDoesNotExist(); compose.onNodeWithTag("capture-$older").assertExists()
        compose.onNodeWithTag("kind-all").performClick(); compose.onNodeWithTag("capture-$newer").assertExists()
    }

    @Test fun theNewestPhotoIsTheCloseUp() {
        val f = { n: String -> SavedFile(n, n, 1, 0) }
        assertEquals("$newer.jpg", CaptureIndex.latest(listOf(f("$older.jpg"), f("${newer}_full.jpg"), f("$newer.jpg"), f("zzz.jpg")))?.name)
        assertEquals("${newer}_full.jpg", CaptureIndex.latest(listOf(f("$older.jpg"), f("${newer}_full.jpg")))?.name)
        assertEquals(null, CaptureIndex.latest(emptyList()))
    }

    @Test fun emptyGallerySaysSo() {
        compose.setContent { GalleryScreen(FakeRepo(emptyList()), onBack = {}) }
        waitForTitle(0)
        compose.onNodeWithTag("gallery-empty").assertExists()
    }
}
