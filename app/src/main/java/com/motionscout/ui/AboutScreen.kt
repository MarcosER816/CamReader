package com.motionscout.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.motionscout.BuildConfig
import com.motionscout.settings.About
import com.motionscout.settings.Credit

/** Phase 9 (D-052): build, libraries and models with their versions and licences (docs/RESEARCH.md). */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = { BackBar("About MotionScout", onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()).verticalScroll(rememberScrollState()).padding(bottom = pad.calculateBottomPadding()).padding(horizontal = Space.m), verticalArrangement = Arrangement.spacedBy(Space.l)) {
            Column(Modifier.padding(horizontal = Space.m)) {
                Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                Text("Build ${BuildConfig.VERSION_CODE} · ${BuildConfig.GIT_SHA}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(About.PRIVACY, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Space.s))
            }
            Group("Libraries") { About.libraries.forEach { CreditRow(it) } }
            Group("Models") { About.models.forEach { CreditRow(it) } }
            Text("The AGPL-3.0 models are fine for this personal, non-distributed app; they matter if it is ever distributed.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = Space.m).padding(bottom = Space.xl))
        }
    }
}

@Composable
private fun CreditRow(c: Credit) {
    Column(Modifier.padding(horizontal = Space.m, vertical = Space.s)) {
        Text("${c.name} · ${c.version}", style = MaterialTheme.typography.bodyMedium)
        Text("${c.licence} · ${c.source}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
