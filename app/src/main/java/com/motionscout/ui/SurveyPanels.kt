package com.motionscout.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motionscout.pipeline.ClipPreset

/** What the camera screen shows besides the picture (D-065); plain values, so the screen is tested without a camera. */
data class SurveyUi(
    val message: SurveyMessage,
    val auto: Boolean = false,
    val zoomTest: Boolean = false,
    val recording: Boolean = false,
    /** The newest photo, small. */
    val lastPhoto: ImageBitmap? = null,
    /** The technical view's lines; null: it is off. */
    val hud: List<String>? = null,
)

/**
 * The camera screen: status on top, the whole picture, and the controls below it. The picture is 4:3 and the phone is
 * tall, so nothing has to lie on the picture.
 */
@Composable
fun SurveyLayout(ui: SurveyUi, onMain: () -> Unit, onPhotos: () -> Unit, onTools: () -> Unit, onSettings: () -> Unit, picture: @Composable BoxScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        // Room for a second line of details, so that the picture does not jump when the text changes.
        Row(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(start = Space.m, end = Space.xs, top = Space.s), verticalAlignment = Alignment.Top) {
            Row(Modifier.weight(1f).padding(top = Space.s).semantics(mergeDescendants = true) { if (ui.message.tone == Tone.PROBLEM) liveRegion = LiveRegionMode.Polite }) {
                if (ui.message.tone == Tone.PROBLEM) {
                    Icon(AppIcons.warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = Space.s, top = 2.dp))
                }
                Column {
                    Text(ui.message.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("status"),
                        color = when (ui.message.tone) { Tone.BUSY -> MaterialTheme.colorScheme.primary; Tone.PROBLEM -> MaterialTheme.colorScheme.error; Tone.NORMAL -> Color.White })
                    ui.message.detail?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("status-detail"))
                    }
                }
            }
            IconButton(enabled = !ui.recording, onClick = onSettings) { Icon(AppIcons.settings, "Settings", tint = if (ui.recording) Color.Gray else Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            picture()
            ui.hud?.let { lines ->
                Column(Modifier.background(Color(0x99000000)).verticalScroll(rememberScrollState()).padding(6.dp).testTag("hud")) {
                    lines.forEach { Text(it, color = Color(0xFF7CFC00), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 13.sp) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.m), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            SideButton("Photos", AppIcons.photos, ui.lastPhoto, enabled = !ui.recording, onClick = onPhotos)
            MainButton(ui, Modifier.weight(1f), onMain)
            SideButton("Tools", AppIcons.more, null, enabled = true, onClick = onTools)
        }
    }
}

@Composable
private fun MainButton(ui: SurveyUi, modifier: Modifier, onClick: () -> Unit) {
    val stop = ui.auto || ui.zoomTest
    Button(
        onClick = onClick, enabled = !ui.recording, modifier = modifier.heightIn(min = 64.dp).testTag("main"),
        colors = if (stop) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface) else ButtonDefaults.buttonColors(),
    ) {
        Icon(if (stop) AppIcons.stop else AppIcons.camera, null, tint = if (stop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary)
        Spacer(Modifier.width(Space.s))
        Text(when { ui.recording -> "Recording…"; ui.zoomTest -> "End zoom test"; ui.auto -> "Stop photos"; else -> "Start photos" },
            style = MaterialTheme.typography.titleMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SideButton(label: String, icon: ImageVector, photo: ImageBitmap?, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.widthIn(min = 64.dp).clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = Space.xs).testTag("side-$label"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = Modifier.size(52.dp)) {
            Box(contentAlignment = Alignment.Center) {
                if (photo != null) Image(photo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Icon(icon, null, tint = Color.White)
            }
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(top = Space.xs))
    }
}

/** The state of the tools sheet. */
data class ToolsUi(
    val technical: Boolean = false,
    val overlay: Boolean = true,
    val detectAvailable: Boolean = true,
    val detect: Boolean = true,
    val processor: String = "GPU",
    val recording: Boolean = false,
    val clipSeconds: Int = 10,
    val preset: ClipPreset = ClipPreset.SMALL,
    val clipReady: Boolean = false,
    val zoomTest: Boolean = false,
    val zoom: String = "2.4×",
    val recapture: Int? = null,
    /** The last thing a tool said ("stats saved …"). */
    val note: String? = null,
)

class ToolsActions(
    val technical: () -> Unit = {}, val overlay: () -> Unit = {}, val detect: () -> Unit = {}, val processor: () -> Unit = {},
    val record: () -> Unit = {}, val preset: () -> Unit = {}, val shareClip: () -> Unit = {}, val zoomTest: () -> Unit = {},
    val newSession: () -> Unit = {}, val recapture: () -> Unit = {}, val stats: () -> Unit = {}, val logs: () -> Unit = {},
    val probe: () -> Unit = {}, val about: () -> Unit = {},
)

/** Everything that is not needed for taking photos (D-065). docs/DEVICE_CHECKS.md uses these names. */
@Composable
fun ToolsContent(ui: ToolsUi, act: ToolsActions) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.m).navigationBarsPadding().padding(bottom = Space.l).testTag("tools"),
        verticalArrangement = Arrangement.spacedBy(Space.l)) {
        ui.note?.let {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(Space.m).semantics { liveRegion = LiveRegionMode.Polite }.testTag("tools-note"))
            }
        }
        Group("Photos") {
            ActionRow("New session", "Every object may be photographed again", tag = "tool-session", onClick = act.newSession)
            ActionRow("Re-capture", "When the same object may be photographed again", ui.recapture?.let { "after $it min" } ?: "never", tag = "tool-recapture", onClick = act.recapture)
        }
        Group("View") {
            SwitchRow("Boxes on the picture", ui.overlay, "tool-overlay", onToggle = act.overlay)
            SwitchRow("Technical view", ui.technical, "tool-technical", "Measurements, motion mask and predicted paths over the picture", onToggle = act.technical)
        }
        Group("Recognition") {
            SwitchRow("Detect", ui.detect, "tool-detect", "Says what each moving object is", enabled = ui.detectAvailable, onToggle = act.detect)
            ActionRow("Runs on", "The GPU is the normal choice", "Det ${ui.processor}", enabled = ui.detectAvailable && ui.detect, tag = "tool-processor", onClick = act.processor)
        }
        Group("Tests and reports") {
            ActionRow("Zoom ${ui.zoom}", "Full optical zoom, focus on the object nearest the middle", if (ui.zoomTest) "on" else null, enabled = !ui.recording, tag = "tool-zoom", onClick = act.zoomTest)
            ActionRow("Rec ${ui.clipSeconds}s", "Records a test clip of the camera", enabled = !ui.recording, tag = "tool-record", onClick = act.record)
            ActionRow("Clip size", "Small clips are easier to send", ui.preset.label, enabled = !ui.recording, tag = "tool-preset", onClick = act.preset)
            ActionRow("Share bundle", if (ui.clipReady) "The last test clip" else "Record a clip first", enabled = ui.clipReady && !ui.recording, tag = "tool-share", onClick = act.shareClip)
            ActionRow("Export stats", "Saves the measurements of this run", tag = "tool-stats", onClick = act.stats)
            ActionRow("Export logs", "Saves the app's log", tag = "tool-logs", onClick = act.logs)
            ActionRow("Probe", "Camera and self-tests", enabled = !ui.recording, tag = "tool-probe", onClick = act.probe)
        }
        Group("App") { ActionRow("About", "Version, models and licences", enabled = !ui.recording, tag = "tool-about", onClick = act.about) }
    }
}
