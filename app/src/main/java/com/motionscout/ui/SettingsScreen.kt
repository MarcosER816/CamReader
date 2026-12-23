package com.motionscout.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.motionscout.detect.Region
import com.motionscout.settings.AppSettings
import com.motionscout.settings.OverlayLayers
import com.motionscout.settings.Sensitivity
import com.motionscout.settings.SettingsStore
import java.util.Locale

/**
 * Phase 9 (D-052), D-065: the settings, what is changed most first. Each change is saved at once ([store]); the camera
 * screen reads them when it opens. [askLocation] asks for the location permission and answers whether it was granted
 * ("GPS position" stays off if not).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(store: SettingsStore, onBack: () -> Unit, onAbout: () -> Unit = {}, askLocation: (onResult: (Boolean) -> Unit) -> Unit) {
    var s by remember { mutableStateOf(store.load()) }
    var note by remember { mutableStateOf<String?>(null) }
    var openRegion by remember { mutableStateOf<Region?>(null) }
    var askReset by remember { mutableStateOf(false) }
    fun set(n: AppSettings) { s = n; store.save(n) }

    BackHandler(onBack = onBack)
    Scaffold(topBar = { BackBar("Settings", onBack) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()).verticalScroll(rememberScrollState()).padding(bottom = pad.calculateBottomPadding()).padding(horizontal = Space.m).testTag("settings"),
            verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            Group("What is photographed") {
                for (region in Region.entries) {
                    val classes = AppSettings.classesOf(region); val on = classes.filter { s.classEnabled(region, it) }
                    ActionRow(regionName(region), when {
                        on.size == classes.size -> "Everything"
                        on.isEmpty() -> "Nothing"
                        else -> "Everything but " + (classes - on.toSet()).joinToString { it.label }
                    }, if (openRegion == region) "Close" else "Change", tag = "region-${region.name}") { openRegion = if (openRegion == region) null else region }
                    if (openRegion == region) FlowRow(Modifier.padding(horizontal = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        for (cls in classes) {
                            val en = s.classEnabled(region, cls)
                            FilterChip(selected = en, onClick = { set(s.withClass(region, cls, !en)) }, label = { Text(cls.label) }, modifier = Modifier.testTag("class-${region.name}-${cls.name}"))
                        }
                    }
                }
                Hint("What is switched off is still followed, but not photographed. \"unknown\" is something that moves and that the app cannot name; it may also be leaves or a shadow.")
                ChoiceRow("Smallest object", AppSettings.MIN_SIZES, s.minObjectPx, "minsize", { if (it == 0) "any" else "$it px" },
                    "The shorter side of its box, in a picture 1280 pixels wide") { set(s.copy(minObjectPx = it)) }
                ChoiceRow("Photograph the same object again", AppSettings.RECAPTURE, s.recaptureAfterMin, "recapture", { m -> m?.let { "$it min" } ?: "never" }, "After this long") { set(s.copy(recaptureAfterMin = it)) }
            }

            Group("How it is photographed") {
                ChoiceRow("Highest zoom", AppSettings.ZOOM_CAPS, s.maxZoom, "maxzoom", { z -> z?.let { String.format(Locale.US, "%.1f×", it) } ?: "best lens" }) { set(s.copy(maxZoom = it)) }
                SwitchRow("Fast shutter for fast objects", s.objectExposure, "object-exposure", "Shutter and ISO are set for each object, so that it is not blurred") { set(s.copy(objectExposure = !s.objectExposure)) }
                SwitchRow("Save the whole picture too", s.saveFullStill, "save-full", "Next to the close-up") { set(s.copy(saveFullStill = !s.saveFullStill)) }
                SwitchRow("GPS position in the photo", s.gpsInExif, "gps-exif", "Whoever gets the photo can see where it was taken") {
                    if (s.gpsInExif) set(s.copy(gpsInExif = false))
                    else askLocation { ok ->
                        if (ok) { set(s.copy(gpsInExif = true)); note = null } else note = "Location permission refused: GPS stays off."
                    }
                }
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s)) }
            }

            Group("Finding what moves") {
                ChoiceRow("Sensitivity", Sensitivity.entries, s.sensitivity, "sensitivity", { it.label }) { set(s.copy(sensitivity = it)) }
            }

            Group("On the camera picture") {
                val o = s.overlay
                @Composable fun layer(i: Int, label: String, on: Boolean, detail: String? = null, flip: (OverlayLayers) -> OverlayLayers) =
                    SwitchRow(label, on, "overlay-$i", detail) { set(s.copy(overlay = flip(s.overlay))) }
                layer(2, "Boxes", o.boxes) { it.copy(boxes = !it.boxes) }
                layer(3, "Names and numbers", o.ids) { it.copy(ids = !it.ids) }
                layer(6, "Distance", o.distance) { it.copy(distance = !it.distance) }
                SwitchRow("Technical view", s.technicalView, "technical", "Measurements and what the app calculates") { set(s.copy(technicalView = !s.technicalView)) }
                if (s.technicalView) {
                    layer(0, "Motion mask", o.mask, "Red where something moves") { it.copy(mask = !it.mask) }
                    layer(1, "Flow arrows", o.flow) { it.copy(flow = !it.flow) }
                    layer(4, "Velocity vectors", o.vectors) { it.copy(vectors = !it.vectors) }
                    layer(5, "Predicted paths", o.predictions) { it.copy(predictions = !it.predictions) }
                }
            }

            Group("App", Modifier.padding(bottom = Space.xl)) {
                ActionRow("Reset the settings", "All settings back to how they were at first", enabled = s != AppSettings(), tag = "reset") { askReset = true }
                ActionRow("About", "Version, models and licences", tag = "about", onClick = onAbout)
            }
        }
    }
    if (askReset) AlertDialog(
        onDismissRequest = { askReset = false }, title = { Text("Reset the settings?") }, text = { Text("Your photos are not touched.") },
        confirmButton = { TextButton(onClick = { askReset = false; set(AppSettings()) }, modifier = Modifier.testTag("confirm-reset")) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { askReset = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s))

private fun regionName(r: Region) = when (r) {
    Region.GROUND -> "On the ground"; Region.SKY -> "In the sky"; Region.WATER -> "On the water"; Region.UNSURE -> "Where it is not clear"
}
