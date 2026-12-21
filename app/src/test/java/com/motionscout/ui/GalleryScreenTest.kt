package com.motionscout.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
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
 * lists them (paired by CaptureIndex): every capture is listed newest first with its sidecar's facts; delete removes
 * it after asking; share hands over all its files. Runs on the JVM with Robolectric (D-052).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GalleryScreenTest {
    @get:Rule(order = 0) val activity = ComposeTestActivity()
    @get:Rule(order = 1) val compose = createComposeRule()

    private class FakeRepo(bases: List<String>) : CaptureRepository {
        val photos = bases.flatMap { listOf(file(CaptureNames.crop(it)), file(CaptureNames.full(it))) }.toMutableList()
        val sides = bases.map { file(CaptureNames.sidecar(it)) }.toMutableList()
        val deleted = ArrayList<String>(); val shared = ArrayList<CaptureItem>()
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
        override fun share(item: CaptureItem) { shared += item }
        companion object { fun file(n: String) = SavedFile(n, "content://test/$n", 2048, 0) }
    }

    /** The listing runs on Dispatchers.IO: wait (up to 10 s, the full suite runs in parallel) for the title it sets. */
    private fun waitForTitle(n: Int) {
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Captures ($n)").fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            println(compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString("\n---\n") { it.toString() })
            println(compose.onRoot(useUnmergedTree = true).printToString())
            throw e
        }
    }

    @Test fun listsCapturesNewestFirstWithSidecarFacts() {
        val older = "20261221_090000_000_bird_4"; val newer = "20261221_101500_250_airplane_9"
        val repo = FakeRepo(listOf(older, newer))
        compose.setContent { GalleryScreen(repo, onBack = {}) }
        waitForTitle(2)
        compose.onNodeWithTag("gallery-list").assertExists()
        compose.onNodeWithText("bird #4").assertExists()
        compose.onNodeWithText("airplane #9").assertExists()
        compose.onAllNodesWithText("42.0 ± 4.0 m · zoom 2.40× · sky").fetchSemanticsNodes().let { assertEquals(2, it.size) }
        val top = { b: String -> compose.onNodeWithTag("capture-$b").fetchSemanticsNode().boundsInRoot.top }
        assertTrue("newest first", top(newer) < top(older))

        // share: all three files of the capture
        compose.onNodeWithTag("capture-$newer").performClick()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf(newer), repo.shared.map { it.base })
        assertEquals(3, repo.shared.single().files.size)

        // delete asks first, then removes every file and reloads the list
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this capture?").assertExists()
        compose.onAllNodesWithText("Delete").onLast().performClick()
        waitForTitle(1)
        assertEquals(listOf(CaptureNames.crop(newer), CaptureNames.full(newer), CaptureNames.sidecar(newer)), repo.deleted)
        compose.onNodeWithText("airplane #9").assertDoesNotExist()
        compose.onNodeWithText("bird #4").assertExists()
    }

    @Test fun emptyGallerySaysSo() {
        compose.setContent { GalleryScreen(FakeRepo(emptyList()), onBack = {}) }
        waitForTitle(0)
        compose.onNodeWithTag("gallery-empty").assertExists()
    }
}
