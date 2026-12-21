package com.motionscout

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.motionscout.ui.ProbeScreen
import com.motionscout.ui.SurveyScreen

/** Two screens: Survey (default; Phase 1 preview + HUD + clip recorder) and the Phase 0 Camera Probe. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 8 (D-051): the crash-safe log, once per process (also installs the crash handler).
        com.motionscout.perf.AppLog.init(applicationContext, "start ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_SHA}) on ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}")
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var screen by rememberSaveable { mutableStateOf("survey") }
                when (screen) {
                    "probe" -> ProbeScreen(this) { screen = "survey" }
                    else -> SurveyScreen(this) { screen = "probe" }
                }
            }
        }
    }
}
