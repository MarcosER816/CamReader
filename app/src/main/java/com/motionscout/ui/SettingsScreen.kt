package com.motionscout.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.motionscout.detect.Region
import com.motionscout.settings.AppSettings
import com.motionscout.settings.OverlayLayers
import com.motionscout.settings.Sensitivity
import com.motionscout.settings.SettingsStore
import java.util.Locale

/**
 * Phase 9 (D-052): the settings. Each change is saved at once ([store]); the survey screen reads them when it opens.
 * [askLocation] asks for the location permission and answers whether it was granted ("GPS in EXIF" stays off if not).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(store: SettingsStore, onBack: () -> Unit, askLocation: (onResult: (Boolean) -> Unit) -> Unit) {
    var s by remember { mutableStateOf(store.load()) }
    var note by remember { mutableStateOf<String?>(null) }
    fun set(n: AppSettings) { s = n; store.save(n) }

    BackHandler(onBack = onBack)
    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }, actions = { TextButton(onClick = onBack) { Text("Survey") } }) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp).verticalScroll(rememberScrollState()).testTag("settings"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Section("Overlay")
            val o = s.overlay
            val layers: List<Triple<String, Boolean, (OverlayLayers) -> OverlayLayers>> = listOf(
                Triple("Motion mask", o.mask) { it.copy(mask = !it.mask) },
                Triple("Flow arrows", o.flow) { it.copy(flow = !it.flow) },
                Triple("Boxes", o.boxes) { it.copy(boxes = !it.boxes) },
                Triple("IDs and classes", o.ids) { it.copy(ids = !it.ids) },
                Triple("Velocity vectors", o.vectors) { it.copy(vectors = !it.vectors) },
                Triple("Predicted paths", o.predictions) { it.copy(predictions = !it.predictions) },
                Triple("Distance", o.distance) { it.copy(distance = !it.distance) },
            )
            layers.forEachIndexed { i, (label, on, flip) ->
                Toggle(label, on, "overlay-$i") { set(s.copy(overlay = flip(s.overlay))) }
            }

            Section("Auto-capture: classes per region")
            Text("Unticked classes are tracked and shown but never zoomed on or saved. \"unknown\" is a mover no detection " +
                "matched (it may be an object the models do not know, or leaves and shadows).", style = MaterialTheme.typography.bodySmall)
            for (region in Region.entries) {
                Text(regionName(region), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (cls in AppSettings.classesOf(region)) {
                        val on = s.classEnabled(region, cls)
                        FilterChip(selected = on, onClick = { set(s.withClass(region, cls, !on)) }, label = { Text(cls.label) },
                            modifier = Modifier.testTag("class-${region.name}-${cls.name}"))
                    }
                }
            }

            Section("Motion sensitivity")
            Choices(Sensitivity.entries, s.sensitivity, { it.label }, "sensitivity") { set(s.copy(sensitivity = it)) }

            Section("Smallest object to capture")
            Choices(AppSettings.MIN_SIZES, s.minObjectPx, { if (it == 0) "any size" else "$it px" }, "minsize") { set(s.copy(minObjectPx = it)) }
            Text("Shorter side of the box, in pixels of a 1280-wide frame.", style = MaterialTheme.typography.bodySmall)

            Section("Highest auto-capture zoom")
            Choices(AppSettings.ZOOM_CAPS, s.maxZoom, { z -> z?.let { String.format(Locale.US, "%.1f×", it) } ?: "optical max" }, "maxzoom") { set(s.copy(maxZoom = it)) }

            Section("Photos")
            Toggle("Save the full still too", s.saveFullStill, "save-full") { set(s.copy(saveFullStill = !s.saveFullStill)) }
            Toggle("Shutter and ISO for each object", s.objectExposure, "object-exposure") { set(s.copy(objectExposure = !s.objectExposure)) }
            Text("A shutter short enough for the object's speed, the ISO raised to keep the brightness.", style = MaterialTheme.typography.bodySmall)
            Toggle("GPS position in EXIF", s.gpsInExif, "gps-exif") {
                if (s.gpsInExif) set(s.copy(gpsInExif = false))
                else askLocation { ok ->
                    if (ok) { set(s.copy(gpsInExif = true)); note = null } else note = "Location permission refused: GPS stays off."
                }
            }
            note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            Section("Re-capture the same object")
            Choices(AppSettings.RECAPTURE, s.recaptureAfterMin, { m -> m?.let { "after $it min" } ?: "never (once per session)" }, "recapture") {
                set(s.copy(recaptureAfterMin = it))
            }
            Text("Changes apply when the survey screen opens again.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 12.dp))
        }
    }
}

private fun regionName(r: Region) = when (r) {
    Region.GROUND -> "Ground"; Region.SKY -> "Sky"; Region.WATER -> "Water"; Region.UNSURE -> "Unsure region"
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Toggle(label: String, on: Boolean, tag: String, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = { onToggle() }, modifier = Modifier.testTag(tag))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(options: List<T>, selected: T, label: (T) -> String, tag: String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, v ->
            FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) }, modifier = Modifier.testTag("$tag-$i"))
        }
    }
}
