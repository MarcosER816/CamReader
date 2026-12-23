package com.motionscout.ui

import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.motionscout.gallery.CaptureItem
import com.motionscout.gallery.CaptureRepository
import com.motionscout.gallery.SavedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Phase 9 (D-052), D-065: the saved photos, newest first, by day. Tap one to see it large, with its sidecar's facts;
 * hold one to choose several; share or delete (asks first).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(repo: CaptureRepository, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<CaptureItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirm by remember { mutableStateOf<List<CaptureItem>>(emptyList()) }
    val thumbs = remember { LruCache<String, ImageBitmap>(THUMBS_KEPT) }
    val grid = rememberLazyGridState()

    LaunchedEffect(reload) {
        val r = withContext(Dispatchers.IO) { runCatching { repo.list() } }
        items = r.getOrNull() ?: items.orEmpty()
        error = r.exceptionOrNull()?.let { "Listing failed: ${it.message}" } ?: error
    }

    val all = items
    val shown = remember(all, kind) { all.orEmpty().filter { kind == null || GalleryText.kind(it) == kind } }
    fun share(list: List<CaptureItem>) { runCatching { repo.share(list) }.onFailure { error = "Share failed: ${it.message}" } }

    val openAt = shown.indexOfFirst { it.base == open }
    if (openAt >= 0) {
        PhotoViewer(shown, openAt, repo, onShown = { open = it }, onClose = { open = null }, onShare = { share(listOf(it)) }, onDelete = { confirm = listOf(it) })
    } else {
        BackHandler { if (chosen.isNotEmpty()) chosen = emptySet() else onBack() }
        // Review pass (D-052): the title is computed here, not read inside the top bar's slot. Read there, the count did
        // not update when the list arrived.
        val title = if (chosen.isNotEmpty()) "${chosen.size} chosen" else "Photos" + (all?.let { " (${it.size})" } ?: "")
        val picked = shown.filter { it.base in chosen }
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (chosen.isNotEmpty()) IconButton(onClick = { chosen = emptySet() }) { Icon(AppIcons.close, "Choose none") }
                    else IconButton(onClick = onBack) { Icon(AppIcons.back, "Back") }
                },
                actions = {
                    if (chosen.isNotEmpty()) {
                        TextButton(onClick = { chosen = shown.map { it.base }.toSet() }) { Text("All") }
                        IconButton(onClick = { share(picked) }) { Icon(AppIcons.share, "Share") }
                        IconButton(onClick = { confirm = picked }) { Icon(AppIcons.delete, "Delete") }
                    }
                },
            )
        }) { pad ->
            when {
                all == null -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                all.isEmpty() -> Column(Modifier.fillMaxSize().padding(pad).padding(Space.xl).testTag("gallery-empty"), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterVertically)) {
                    Icon(AppIcons.photos, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("No photos yet", style = MaterialTheme.typography.titleLarge)
                    Text("Tap Start photos on the camera screen. Each new moving object is photographed once.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                else -> {
                    val dir = LocalLayoutDirection.current
                    val today = remember(all) { LocalDate.now() }
                    LazyVerticalGrid(
                        GridCells.Adaptive(112.dp), state = grid, modifier = Modifier.fillMaxSize().testTag("gallery-list"),
                        contentPadding = PaddingValues(Space.xs + pad.calculateStartPadding(dir), pad.calculateTopPadding(), Space.xs + pad.calculateEndPadding(dir), pad.calculateBottomPadding() + Space.m),
                        horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        error?.let { e -> item("error", { GridItemSpan(maxLineSpan) }, "text") { Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(Space.m)) } }
                        val kinds = all.groupingBy { GalleryText.kind(it) }.eachCount().entries.sortedByDescending { it.value }
                        if (kinds.size > 1) item("kinds", { GridItemSpan(maxLineSpan) }, "kinds") {
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                FilterChip(kind == null, { kind = null; chosen = emptySet() }, { Text("All") }, Modifier.testTag("kind-all"))
                                kinds.forEach { (k, n) -> FilterChip(kind == k, { kind = if (kind == k) null else k; chosen = emptySet() }, { Text("$k $n") }, Modifier.testTag("kind-$k")) }
                            }
                        }
                        for ((day, ofDay) in shown.groupBy { it.base.take(8) }) {
                            item("day-$day", { GridItemSpan(maxLineSpan) }, "day") {
                                Text(GalleryText.day(day, today), style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(start = Space.s, top = Space.m, bottom = Space.xs).semantics { heading() })
                            }
                            items(ofDay, key = { it.base }, contentType = { "photo" }) { item ->
                                PhotoTile(item, repo, thumbs, chosen = item.base in chosen,
                                    onClick = { if (chosen.isEmpty()) open = item.base else chosen = if (item.base in chosen) chosen - item.base else chosen + item.base },
                                    onHold = { chosen = chosen + item.base })
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirm.isNotEmpty()) {
        val list = confirm; val n = list.size
        AlertDialog(
            onDismissRequest = { confirm = emptyList() },
            title = { Text(if (n == 1) "Delete this photo?" else "Delete $n photos?") },
            text = { Text("${list.sumOf { it.files.size }} files are removed from the phone: the close-up, the whole picture and the details" + (if (n == 1) "." else " of each.") + " This cannot be undone.") },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("confirm-delete"), onClick = {
                    confirm = emptyList()
                    // After deleting in the viewer the next photo is shown (or the one before, at the end).
                    val at = shown.indexOfFirst { it.base == open }
                    if (at >= 0) open = (shown.getOrNull(at + 1) ?: shown.getOrNull(at - 1))?.base
                    scope.launch {
                        val failed = withContext(Dispatchers.IO) { list.mapNotNull { i -> runCatching { repo.delete(i) }.getOrElse { it.message ?: "error" } } }
                        error = failed.takeIf { it.isNotEmpty() }?.let { "Not deleted: ${it.joinToString("; ")}" }
                        chosen = emptySet(); reload++
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = emptyList() }) { Text("Keep") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoTile(item: CaptureItem, repo: CaptureRepository, thumbs: LruCache<String, ImageBitmap>, chosen: Boolean, onClick: () -> Unit, onHold: () -> Unit) {
    val uri = item.picture?.uri
    val thumb by produceState(uri?.let { thumbs.get(it) }, uri) {
        if (value == null) value = item.picture?.let { f -> withContext(Dispatchers.IO) { runCatching { repo.thumbnail(f, THUMB_PX)?.asImageBitmap() }.getOrNull() } }?.also { thumbs.put(uri!!, it) }
    }
    val name = GalleryText.name(item)
    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .combinedClickable(onLongClickLabel = "Choose", onClickLabel = "Open", onLongClick = onHold, onClick = onClick)
        .testTag("capture-${item.base}").semantics(mergeDescendants = true) { selected = chosen; contentDescription = "$name, ${GalleryText.time(item)}" }) {
        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (item.picture == null) Text("No photo", style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.Center))
        Text(name, style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 4.dp))
        if (chosen) Box(Modifier.fillMaxSize().border(4.dp, MaterialTheme.colorScheme.primary)) {
            Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape, modifier = Modifier.align(Alignment.TopEnd).padding(Space.s).size(24.dp)) { Icon(AppIcons.check, null, Modifier.padding(4.dp)) }
        }
    }
}

/** One photo large: swipe for the next, pinch or double-tap to look closer; close-up or the whole picture. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoViewer(items: List<CaptureItem>, at: Int, repo: CaptureRepository, onShown: (String) -> Unit, onClose: () -> Unit, onShare: (CaptureItem) -> Unit, onDelete: (CaptureItem) -> Unit) {
    BackHandler(onBack = onClose)
    val pager = rememberPagerState(at) { items.size }
    var whole by rememberSaveable { mutableStateOf(false) }
    var zoomed by remember { mutableStateOf(false) }
    val current = items[pager.currentPage.coerceIn(items.indices)]
    LaunchedEffect(pager.settledPage) { items.getOrNull(pager.settledPage)?.let { onShown(it.base) } }
    // The list changed under the viewer (a photo was deleted): show the one that was asked for.
    LaunchedEffect(items) { if (pager.currentPage != at) pager.scrollToPage(at) }
    MotionScoutTheme(dark = true) {
        Scaffold(
            containerColor = Color.Black, contentColor = Color.White,
            topBar = {
                TopAppBar(
                    title = { Text("${pager.currentPage + 1} of ${items.size}") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                    navigationIcon = { IconButton(onClick = onClose) { Icon(AppIcons.back, "Back") } },
                    actions = {
                        IconButton(onClick = { onShare(current) }) { Icon(AppIcons.share, "Share") }
                        IconButton(onClick = { onDelete(current) }) { Icon(AppIcons.delete, "Delete") }
                    },
                )
            },
            bottomBar = {
                Column(Modifier.fillMaxWidth().background(Color.Black).navigationBarsPadding().padding(Space.m).testTag("viewer-facts"), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    if (current.crop != null && current.full != null) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        FilterChip(!whole, { whole = false }, { Text("Close-up") }, Modifier.testTag("view-crop"))
                        FilterChip(whole, { whole = true }, { Text("Whole picture") }, Modifier.testTag("view-whole"))
                    }
                    Text(GalleryText.name(current), style = MaterialTheme.typography.titleLarge)
                    Text(GalleryText.facts(current), style = MaterialTheme.typography.bodyMedium)
                    Text(GalleryText.time(current), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    current.sidecarError?.let { Text("The details could not be read: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
        ) { pad ->
            HorizontalPager(pager, Modifier.fillMaxSize().padding(pad).testTag("viewer"), key = { items.getOrNull(it)?.base ?: it }, userScrollEnabled = !zoomed) { page ->
                val item = items.getOrNull(page) ?: return@HorizontalPager
                ZoomablePhoto(repo, if (whole) item.full ?: item.picture else item.picture, GalleryText.name(item), active = page == pager.currentPage, onZoomed = { zoomed = it })
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(repo: CaptureRepository, file: SavedFile?, name: String, active: Boolean, onZoomed: (Boolean) -> Unit) {
    var failed by remember(file) { mutableStateOf(false) }
    val image by produceState<ImageBitmap?>(null, file) {
        value = null
        value = file?.let { f -> withContext(Dispatchers.IO) { runCatching { repo.picture(f, VIEW_PX)?.asImageBitmap() }.getOrNull() } }
        failed = value == null
    }
    var scale by remember(file, active) { mutableFloatStateOf(1f) }
    var shift by remember(file, active) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(scale > 1f, active) { if (active) onZoomed(scale > 1f) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(file, active) {
                detectTapGestures(onDoubleTap = { p ->
                    if (scale > 1f) { scale = 1f; shift = Offset.Zero }
                    else { scale = 3f; shift = limit((Offset(size.width / 2f, size.height / 2f) - p) * 2f, 3f, size.width, size.height) }
                })
            }
            // One finger pages while the photo is not enlarged; two fingers, or one on an enlarged photo, move it.
            .pointerInput(file, active) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val e = awaitPointerEvent()
                        if (e.changes.count { it.pressed } > 1 || scale > 1f) {
                            scale = (scale * e.calculateZoom()).coerceIn(1f, 8f)
                            shift = limit(shift + e.calculatePan(), scale, size.width, size.height)
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val i = image
        when {
            i != null -> Image(i, name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y })
            file == null -> Text("The photo itself is gone; only its details are left.", textAlign = TextAlign.Center, modifier = Modifier.padding(Space.xl))
            failed -> Text("This photo cannot be opened.", modifier = Modifier.padding(Space.xl))
            else -> CircularProgressIndicator()
        }
    }
}

/** An enlarged photo stays in the view. */
private fun limit(shift: Offset, scale: Float, w: Int, h: Int): Offset {
    val mx = w * (scale - 1f) / 2f; val my = h * (scale - 1f) / 2f
    return Offset(shift.x.coerceIn(-mx, mx), shift.y.coerceIn(-my, my))
}

private const val THUMB_PX = 256
/** At most 256 KB each: 38 MB. */
private const val THUMBS_KEPT = 150
private const val VIEW_PX = 2560
