package com.motionscout.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.motionscout.capture.CaptureState
import com.motionscout.capture.CaptureStatus
import com.motionscout.detect.AppClass
import com.motionscout.detect.Region
import com.motionscout.detect.TrackLabel
import com.motionscout.distance.TrackDistance
import com.motionscout.gallery.CaptureItem
import com.motionscout.gallery.CaptureRepository
import com.motionscout.gallery.SavedFile
import com.motionscout.motion.EgoMethod
import com.motionscout.motion.EgoMotion
import com.motionscout.motion.MotionResult
import com.motionscout.settings.AppSettings
import com.motionscout.settings.MemorySettingsStore
import com.motionscout.track.Motion3d
import com.motionscout.track.Radial
import com.motionscout.track.TrackFrame
import com.motionscout.track.TrackOut
import com.motionscout.track.TrackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * D-065: the real screens, drawn on the JVM at the phone's size (20:9, 411 dp wide). The checks: nothing lies on the camera
 * picture, everything that can be tapped is at least 48 dp, also with large text and on a small phone; every button does
 * its thing. With MOTIONSCOUT_SCREENS=<dir> the pictures are written there, to be looked at.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @get:Rule(order = 0) val activity = ComposeTestActivity()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val dir = System.getenv("MOTIONSCOUT_SCREENS")?.let { File(it) }
    private fun picture(name: String): Bitmap = dir?.resolve(name)?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        ?: Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF6A7A6A.toInt()) }

    private fun shot(name: String) {
        compose.waitForIdle()
        val b = compose.onRoot().captureToImage().asAndroidBitmap()
        dir?.resolve("$name.png")?.outputStream()?.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // Public clip arroyo_booths, frame 60, its left 180 of 320 px (testdata/public/reference).
    private val walkers = listOf(
        Triple(12, doubleArrayOf(66.0, 89.0, 144.0, 201.0), AppClass.PERSON), Triple(14, doubleArrayOf(37.0, 83.0, 79.0, 208.0), AppClass.PERSON),
        Triple(17, doubleArrayOf(0.0, 120.0, 82.0, 240.0), AppClass.PERSON), Triple(9, doubleArrayOf(79.0, 139.0, 154.0, 240.0), AppClass.BICYCLE),
    )
    private val motion = MotionResult(1L, 180, 240, 0, EgoMotion(EgoMethod.entries.first(), 0, 0, 0.0, listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)),
        emptyList(), emptyList(), ByteArray(180 * 240), 0.0, 0.0, FloatArray(0), emptyMap())
    private val tracks = TrackFrame(1L, 180, 240, null, walkers.map { (id, b, _) ->
        TrackOut(id, TrackState.CONFIRMED, true, b[0], b[1], b[2] - b[0], b[3] - b[1], 20.0, 0.0, 0.0, 0.0, 30, 30, 0, -1,
            MOTION.copy(radial = if (id == 17) Radial.APPROACHING else Radial.LATERAL))
    }, emptyMap(), emptyMap(), emptyList(), 0.0)
    private val labels = walkers.associate { it.first to TrackLabel(it.third, 3.0, Region.GROUND, it.third.label, 0) }
    private val distances = mapOf(12 to far(12, 5.2, 0.4), 14 to far(14, 11.6, 1.4))
    private fun far(id: Int, m: Double, s: Double) = TrackDistance(id, "person", m, s, m, s, true, 9, 0, 1.0, null, null, null, null)

    @Composable private fun Camera(ui: SurveyUi, status: CaptureStatus? = null, tracks: TrackFrame = this.tracks, tap: (String) -> Unit = {}) = MotionScoutTheme(dark = true) {
        SurveyLayout(ui, { tap("main") }, { tap("photos") }, { tap("tools") }, { tap("settings") }) {
            Box(Modifier.fillMaxSize().testTag("picture")) {
                Image(picture("frame.png").asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                MotionOverlay(motion, Modifier.fillMaxSize(), labels, tracks, distances, status, technical = ui.hud != null)
            }
        }
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Nothing overlaps, everything is on the screen, and every tap target is ≥ 48 dp. */
    private fun checkCamera(density: Float) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot; val pic = bounds("picture")
        for (t in listOf("status", "main", "side-Photos", "side-Tools")) {
            val b = bounds(t)
            assertTrue("$t $b on the picture $pic", b.bottom <= pic.top + 1 || b.top >= pic.bottom - 1)
            assertTrue("$t $b outside $root", b.left >= root.left && b.right <= root.right && b.top >= root.top && b.bottom <= root.bottom)
        }
        assertTrue("the picture has ${pic.height} of ${root.height}", pic.height >= root.height * 0.45f)
        val taps = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(taps.size >= 4)
        for (n in taps) assertTrue("${n.config} ${n.touchBoundsInRoot}", n.touchBoundsInRoot.width >= 48 * density - 1 && n.touchBoundsInRoot.height >= 48 * density - 1)
    }

    @Test fun cameraScreen() {
        val taps = ArrayList<String>()
        compose.setContent { Camera(SurveyUi(SurveyText.message(SurveyFacts(moving = 4)), lastPhoto = picture("p1.png").asImageBitmap()), tap = { taps += it }) }
        checkCamera(2f); shot("camera_idle")
        compose.onNodeWithText("Start photos").performClick(); compose.onNodeWithText("Photos").performClick()
        compose.onNodeWithText("Tools").performClick(); compose.onNodeWithContentDescription("Settings").performClick()
        assertEquals(listOf("main", "photos", "tools", "settings"), taps)
    }

    @Test fun cameraWhilePhotographing() {
        val f = SurveyFacts(auto = true, state = CaptureState.ZOOMING, target = "person", moving = 4, photographed = 7)
        compose.setContent { Camera(SurveyUi(SurveyText.message(f), auto = true, lastPhoto = picture("p1.png").asImageBitmap()),
            CaptureStatus(CaptureState.ZOOMING, true, 12, 2.4, capturedIds = setOf(14))) }
        checkCamera(2f); shot("camera_auto")
        compose.onNodeWithText("Zooming in on the person").assertExists(); compose.onNodeWithText("Stop photos").assertExists()
    }

    /** D-066: zoomed in on one of them, the others are pointed at from the picture's edge. */
    @Test fun cameraZoomedInOnOne() {
        fun out(id: Int, x: Double, y: Double) = tracks.tracks.first { it.id == id }.copy(state = TrackState.LOST, seen = false, x = x, y = y, w = 160.0, h = 160.0, away = true)
        val f = SurveyFacts(auto = true, state = CaptureState.ZOOMING, target = "person", moving = 4, photographed = 7); val others = listOf(out(14, -300.0, 40.0), out(17, -200.0, 400.0), out(9, 60.0, 500.0))
        val zoomed = TrackFrame(1L, 180, 240, null, tracks.tracks.filter { it.id == 12 } + others, emptyMap(), emptyMap(), emptyList(), 0.0)
        compose.setContent { Camera(SurveyUi(SurveyText.message(f), auto = true), CaptureStatus(CaptureState.ZOOMING, true, 12, 2.4, capturedIds = setOf(14)), zoomed) }
        shot("camera_zoomed")
        val b = compose.onNodeWithTag("picture", useUnmergedTree = true).captureToImage().asAndroidBitmap(); val scale = minOf(b.width / 180f, b.height / 240f); val left = ((b.width - 180 * scale) / 2).toInt()
        val far = tracks.tracks.first { it.id == 14 }; assertEquals(false, far.away)
        // the arrow of #14 stands in the leftmost strip of the picture, in the colour of somebody photographed
        val green = PictureColors.done.toArgb(); val strip = (left until left + 60).sumOf { x -> (0 until b.height).count { y -> b.getPixel(x, y) == green } }
        assertTrue("$strip", strip > 100)
    }

    @Test fun cameraTurnAndTechnicalView() {
        val f = SurveyFacts(auto = true, state = CaptureState.CANDIDATE, target = "person", turn = "left", moving = 4)
        compose.setContent { Camera(SurveyUi(SurveyText.message(f), auto = true), CaptureStatus(CaptureState.CANDIDATE, true, 17, aimX = -1.0, aimY = 0.0)) }
        shot("camera_turn")
    }

    @Test fun cameraTechnical() {
        compose.setContent { Camera(SurveyUi(SurveyText.message(SurveyFacts(moving = 4)), hud = List(26) { "line $it: fps camera 30.0  analysis 30.0  latency 41.0 ms" })) }
        compose.onNodeWithTag("hud").assertExists(); checkCamera(2f); shot("camera_technical")
    }

    @Test @Config(qualifiers = "w360dp-h720dp-xhdpi") fun cameraOnASmallPhoneWithLargeText() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1.5f)) {
                Camera(SurveyUi(SurveyMessage("Objects cannot be recognised", "The models could not be loaded on this phone, which is a long sentence.", Tone.PROBLEM), zoomTest = true))
            }
        }
        checkCamera(2f); shot("camera_small_large_text")
    }

    @Test fun permission() {
        var asked = 0
        compose.setContent { MotionScoutTheme(true) { CameraPermission(false, { asked++ }, {}) } }
        shot("permission"); compose.onNodeWithText("Allow the camera").performClick(); assertEquals(1, asked)
    }

    @Test fun everyToolDoesItsThing() {
        val did = ArrayList<String>()
        fun f(n: String): () -> Unit = { did += n }
        compose.setContent { MotionScoutTheme(true) { Surface { ToolsContent(ToolsUi(clipReady = true, note = "Stats saved: Download/MotionScout/motionscout_report_20261223_101500.json"),
            ToolsActions(f("technical"), f("overlay"), f("detect"), f("processor"), f("record"), f("preset"), f("share"), f("zoom"), f("session"), f("recapture"), f("stats"), f("logs"), f("probe"), f("about"))) } } }
        shot("tools")
        val all = listOf("session", "recapture", "overlay", "technical", "detect", "processor", "zoom", "record", "preset", "share", "stats", "logs", "probe", "about")
        for (t in all) compose.onNodeWithTag("tool-$t").performScrollTo().performClick()
        assertEquals(all, did); shot("tools_end")
    }

    @Test fun settingsAndAbout() {
        compose.setContent { MotionScoutTheme(true) { SettingsScreen(MemorySettingsStore(AppSettings(technicalView = true)), {}, {}) { it(true) } } }
        shot("settings_top"); compose.onNodeWithTag("region-GROUND").performClick(); shot("settings_classes")
        compose.onNodeWithTag("overlay-3").performScrollTo(); shot("settings_picture"); compose.onNodeWithTag("about").performScrollTo(); shot("settings_end")
    }

    @Test fun settingsLight() { compose.setContent { MotionScoutTheme(false) { SettingsScreen(MemorySettingsStore(), {}, {}) { it(true) } } }; shot("settings_light") }
    @Test fun aboutScreen() { compose.setContent { MotionScoutTheme(false) { AboutScreen {} } }; shot("about_light") }

    private inner class Photos : CaptureRepository {
        val names = listOf("20261223_101502_100_person_12", "20261223_101455_100_bicycle_9", "20261223_101431_100_person_4", "20261222_173010_100_car_31", "20261222_172954_100_person_30", "20261222_172920_100_unknown_28")
        override fun list() = names.map { n ->
            val f = SavedFile("$n.jpg", n, 1, 0); val p = n.split('_')
            CaptureItem(n, f, f.copy(name = "${n}_full.jpg"), null, p[3], p[4].toInt(), "11.6 ± 1.4 m", 2.4, "GROUND", null)
        }
        override fun delete(item: CaptureItem): String? = null
        override fun thumbnail(file: SavedFile, sizePx: Int) = picture("p${names.indexOf(file.uri) + 1}.png")
        override fun picture(file: SavedFile, maxPx: Int) = if ("full" in file.name) this@ScreensTest.picture("frame.png") else thumbnail(file, maxPx)
        override fun latest(): SavedFile? = null
        override fun share(items: List<CaptureItem>) {}
    }

    @Test fun gallery() {
        compose.setContent { MotionScoutTheme(true) { GalleryScreen(Photos(), {}) } }
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("gallery-list")).fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(500); shot("gallery")
        compose.onNodeWithTag("capture-20261223_101502_100_person_12").performClick()
        compose.waitForIdle(); Thread.sleep(500); shot("viewer")
    }

    private companion object { val MOTION = Motion3d(null, null, null, 0.0, 0.1, 0.0, null, Radial.LATERAL, null) }
}
