package com.motionscout

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.motionscout.camera.LiveLocation
import com.motionscout.gallery.MediaStoreCaptures
import com.motionscout.settings.PrefsSettingsStore
import com.motionscout.ui.AboutScreen
import com.motionscout.ui.GalleryScreen
import com.motionscout.ui.MotionScoutTheme
import com.motionscout.ui.ProbeScreen
import com.motionscout.ui.SettingsScreen
import com.motionscout.ui.SurveyScreen

/**
 * Screens: Survey (default: preview, HUD, overlay, auto-capture), the Phase 0 Camera Probe, and Phase 9's Settings,
 * Gallery and About (D-052). Leaving the survey screen closes its camera session; coming back opens a new one with the
 * current settings.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 8 (D-051): the crash-safe log, once per process (also installs the crash handler).
        com.motionscout.perf.AppLog.init(applicationContext, "start ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA}) on ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}")
        enableEdgeToEdge()
        setContent {
            var screen by rememberSaveable { mutableStateOf(SURVEY) }
            // About opens from the settings and from the tools: back leads to where one came from (D-065).
            var before by rememberSaveable { mutableStateOf(SURVEY) }
            // Photos on: kept while the other screens are open, and when the activity is made anew.
            var auto by rememberSaveable { mutableStateOf(false) }
            val back = { screen = SURVEY }
            MotionScoutTheme(dark = screen == SURVEY || isSystemInDarkTheme()) {
                when (screen) {
                    "probe" -> ProbeScreen(this, back)
                    "settings" -> {
                        val store = remember { PrefsSettingsStore(applicationContext) }
                        var pending by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
                        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
                            pending?.invoke(r.values.any { it }); pending = null
                        }
                        SettingsScreen(store, back, onAbout = { before = "settings"; screen = "about" }) { onResult ->
                            if (LiveLocation.granted(applicationContext)) onResult(true)
                            else { pending = onResult; ask.launch(LiveLocation.PERMISSIONS) }
                        }
                    }
                    "gallery" -> GalleryScreen(remember { MediaStoreCaptures(applicationContext) }, back)
                    "about" -> AboutScreen { screen = before }
                    else -> SurveyScreen(this, auto, onAuto = { auto = it }) { before = SURVEY; screen = it }
                }
            }
        }
    }

    private companion object { const val SURVEY = "survey" }
}
