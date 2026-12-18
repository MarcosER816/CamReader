package com.motionscout

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.motionscout.probe.ProbeExporter
import com.motionscout.probe.ProbeRunner
import com.motionscout.profile.ProfileSummary
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Characters; clipboard data travels through Binder, whose transaction buffer is ~1 MB. */
private const val CLIPBOARD_LIMIT = 300_000

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { ProbeScreen(this) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ProbeScreen(activity: MainActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logLines = remember { mutableStateListOf<String>() }
    var busy by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf(listOf<String>()) }
    var texture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var savedUri by remember { mutableStateOf<Uri?>(null) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val runner = remember {
        ProbeRunner(context, activity) { line -> activity.runOnUiThread { logLines.add(0, line); if (logLines.size > 200) logLines.removeAt(logLines.lastIndex) } }
    }

    fun launch(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } finally {
                summary = ProfileSummary.lines(runner.report)
                busy = false
            }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("MotionScout · Camera Probe") }) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Phase 0 · build ${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_SHA}", style = MaterialTheme.typography.labelMedium)
            if (!granted) {
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("Grant camera permission") }
                return@Column
            }
            Text("Preview (watch it during the zoom sweep):", style = MaterialTheme.typography.labelLarge)
            AndroidView(
                modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f),
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { texture = st }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { texture = null; return true }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                        }
                    }
                },
            )
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { launch { runner.runAll(texture) } }) {
                Text(if (busy) "Running… (keep the phone still, pointed at a scene > 3 m away)" else "Run full probe")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ProbeRunner.Section.entries.forEach { s ->
                    OutlinedButton(enabled = !busy, onClick = { launch { runner.run(s, texture) } }) { Text(s.name.lowercase().replace('_', ' '), fontSize = 12.sp) }
                }
            }
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(enabled = !busy, onClick = {
                    val name = "motionscout_probe_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.json"
                    runCatching { ProbeExporter.save(context, name, runner.json()) }
                        .onSuccess { savedUri = it; logLines.add(0, "saved Download/MotionScout/$name") }
                        .onFailure { logLines.add(0, "export failed: ${it.message}") }
                }) { Text("Export JSON") }
                OutlinedButton(enabled = !busy, onClick = {
                    val full = runner.json()
                    val text = if (full.length <= CLIPBOARD_LIMIT) full else runner.compactJson()
                    if (text.length > CLIPBOARD_LIMIT) {
                        logLines.add(0, "JSON too large for the clipboard (${text.length} chars): use Export + Share")
                    } else {
                        ProbeExporter.copy(context, text)
                        logLines.add(0, if (text === full) "JSON copied to clipboard" else "COMPACT JSON copied (no raw frames); Export has the full file")
                    }
                }) { Text("Copy JSON") }
                OutlinedButton(enabled = savedUri != null, onClick = { savedUri?.let { ProbeExporter.share(context, it) } }) { Text("Share JSON") }
            }
            Card(Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Column(Modifier.padding(10.dp)) {
                        Text("Key findings", style = MaterialTheme.typography.titleSmall)
                        (summary.ifEmpty { listOf("Run the probe to see results.") }).forEach {
                            Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
            Text("Log", style = MaterialTheme.typography.titleSmall)
            logLines.take(40).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
            Spacer(Modifier.height(24.dp))
        }
    }
}
