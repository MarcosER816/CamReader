package com.motionscout.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.motionscout.BuildConfig
import com.motionscout.settings.About
import com.motionscout.settings.Credit

/** Phase 9 (D-052): build, libraries and models with their versions and licences (docs/RESEARCH.md). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = { TopAppBar(title = { Text("About MotionScout") }, actions = { TextButton(onClick = onBack) { Text("Survey") } }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("MotionScout ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.GIT_SHA}", style = MaterialTheme.typography.titleMedium)
            Text(About.PRIVACY, style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Libraries", style = MaterialTheme.typography.titleMedium)
            About.libraries.forEach { CreditRow(it) }
            HorizontalDivider()
            Text("Models", style = MaterialTheme.typography.titleMedium)
            About.models.forEach { CreditRow(it) }
            Text("The AGPL-3.0 models are fine for this personal, non-distributed app; they matter if it is ever distributed.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun CreditRow(c: Credit) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Text("${c.name} · ${c.version}", style = MaterialTheme.typography.bodyMedium)
        Text("${c.licence} · ${c.source}", style = MaterialTheme.typography.bodySmall)
    }
}
