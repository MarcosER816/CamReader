package com.motionscout.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.motionscout.gallery.CaptureItem
import com.motionscout.gallery.CaptureRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Phase 9 (D-052): the saved captures, newest first, with their sidecar's facts (class, track, distance, zoom,
 * region, time); tap a row for its files; share or delete (asks first).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(repo: CaptureRepository, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<CaptureItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<CaptureItem?>(null) }

    LaunchedEffect(reload) {
        val r = withContext(Dispatchers.IO) { runCatching { repo.list() } }
        items = r.getOrNull() ?: items.orEmpty()
        error = r.exceptionOrNull()?.let { "Listing failed: ${it.message}" }
    }

    BackHandler(onBack = onBack)
    // Review pass: the title is computed here, not read inside the top bar's slot. Read there, the count did not
    // update when the list arrived (seen in GalleryScreenTest: the bar kept "Captures").
    val title = "Captures" + (items?.let { " (${it.size})" } ?: "")
    Scaffold(topBar = {
        TopAppBar(title = { Text(title) }, actions = { TextButton(onClick = onBack) { Text("Survey") } })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
            val list = items
            when {
                list == null -> Text("Loading…", Modifier.padding(12.dp))
                list.isEmpty() -> Text("No captures yet. Turn on Auto on the survey screen; photos go to Pictures/MotionScout.", Modifier.padding(12.dp).testTag("gallery-empty"))
                else -> LazyColumn(Modifier.fillMaxSize().testTag("gallery-list")) {
                    items(list, key = { it.base }) { item ->
                        CaptureRow(item, repo, expanded == item.base,
                            onToggle = { expanded = if (expanded == item.base) null else item.base },
                            onShare = { runCatching { repo.share(item) }.onFailure { error = "Share failed: ${it.message}" } },
                            onDelete = { confirm = item })
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    confirm?.let { item ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete this capture?") },
            text = { Text("${item.base}\n${item.files.size} file(s): ${item.files.joinToString { it.name }}") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        val failed = withContext(Dispatchers.IO) { runCatching { repo.delete(item) }.getOrElse { it.message ?: "error" } }
                        error = failed?.let { "Delete: $it" }
                        reload++
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CaptureRow(item: CaptureItem, repo: CaptureRepository, expanded: Boolean, onToggle: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, item.picture?.uri) {
        value = item.picture?.let { f -> withContext(Dispatchers.IO) { runCatching { repo.thumbnail(f, THUMB_PX)?.asImageBitmap() }.getOrNull() } }
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 12.dp, vertical = 8.dp).testTag("capture-${item.base}")) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(88.dp).background(Color(0xFF202020)), contentAlignment = Alignment.Center) {
                val t = thumb
                if (t != null) Image(t, contentDescription = item.base, contentScale = ContentScale.Crop, modifier = Modifier.size(88.dp))
                else Text(if (item.picture == null) "no photo" else "…", style = MaterialTheme.typography.labelSmall)
            }
            Column(Modifier.weight(1f)) {
                Text("${item.cls ?: "unknown"} #${item.trackId ?: "?"}", style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(item.distance, item.zoom?.let { String.format(Locale.US, "zoom %.2f×", it) }, item.region?.lowercase(Locale.US))
                    .joinToString(" · ").ifEmpty { "no sidecar facts" }, style = MaterialTheme.typography.bodyMedium)
                Text(item.createdAt ?: item.base.take(19), style = MaterialTheme.typography.bodySmall)
                item.sidecarError?.let { Text("sidecar unreadable: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (expanded) {
            Text(item.files.joinToString("\n") { "${it.name}  ${it.bytes / 1024} KB" } + (if (item.full == null) "\n(no full still)" else "") + (if (item.sidecar == null) "\n(no sidecar)" else ""),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                OutlinedButton(onClick = onShare) { Text("Share") }
                OutlinedButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
}

private const val THUMB_PX = 256
