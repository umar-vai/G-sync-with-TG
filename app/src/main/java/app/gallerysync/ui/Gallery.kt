package app.gallerysync.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.DateUtils
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.gallerysync.CloudGallery
import app.gallerysync.CloudItem
import app.gallerysync.Download
import app.gallerysync.GalleryViewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar
import java.util.Locale

/** A row of the grid: a day header or a photo. */
private sealed interface Cell {
    /** [key] is unique even when the same day shows up twice (photos are in upload order, not date order). */
    data class Header(val key: String, val label: String) : Cell
    data class Photo(val index: Int, val item: CloudItem) : Cell
}

@Composable
fun GalleryScreen(vm: GalleryViewModel) {
    LaunchedEffect(Unit) { vm.start() }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val grid = rememberLazyGridState()

    val cells by remember {
        derivedStateOf {
            val out = ArrayList<Cell>(vm.items.size + 32)
            var lastDay = Long.MIN_VALUE
            val seen = HashMap<Long, Int>()
            vm.items.forEachIndexed { i, it ->
                val day = dayStart(it.takenAt)
                if (day != lastDay) {
                    // A LazyGrid key may be used only once, or the app crashes.
                    val n = seen.merge(day, 1, Int::plus)!!
                    out += Cell.Header("d$day#$n", dayLabel(day))
                    lastDay = day
                }
                out += Cell.Photo(i, it)
            }
            out
        }
    }

    // Fetch the next page shortly before the end is reached.
    LaunchedEffect(grid) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= grid.layoutInfo.totalItemsCount - 30) vm.loadMore() }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(vm.columns),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = insets.calculateTopPadding() + 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "top") { Header(vm) }
            cells.forEach { cell ->
                when (cell) {
                    is Cell.Header -> item(span = { GridItemSpan(maxLineSpan) }, key = cell.key, contentType = "h") {
                        Text(
                            cell.label,
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 8.dp)
                        )
                    }
                    is Cell.Photo -> item(key = cell.item.messageId, contentType = "p") {
                        Tile(cell.item) { vm.viewing = cell.index }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "bottom") { Footer(vm) }
        }

        val open = vm.viewing
        AnimatedVisibility(open != null, enter = fadeIn(), exit = fadeOut()) {
            if (open != null) Viewer(vm, open)
        }
    }
}

@Composable
private fun Header(vm: GalleryViewModel) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("গ্যালারি", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Telegram-এ রাখা ছবি ও ভিডিও",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { vm.columns = if (vm.columns >= 5) 3 else vm.columns + 1 }) {
                Icon(Icons.Rounded.GridView, "কলাম বদলান")
            }
            IconButton(onClick = { vm.reload() }) { Icon(Icons.Rounded.Refresh, "আবার আনুন") }
        }
        if (vm.albums.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 10.dp)
            ) {
                item { FilterChip(selected = vm.album == null, onClick = { vm.selectAlbum(null) }, label = { Text("সব ছবি") }) }
                items(vm.albums) { a ->
                    FilterChip(selected = vm.album == a, onClick = { vm.selectAlbum(a) }, label = { Text(a.first) })
                }
            }
        }
    }
}

@Composable
private fun Footer(vm: GalleryViewModel) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        when {
            vm.error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(vm.error!!, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                TextButton(onClick = { vm.loadMore() }) { Text("আবার চেষ্টা") }
            }
            vm.loading -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            vm.reachedEnd && vm.items.isEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    "এখনো কোনো ছবি Telegram-এ যায়নি",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
                )
            }
            vm.reachedEnd -> Text(
                "${vm.items.size}টি ছবি ও ভিডিও",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun Tile(item: CloudItem, onClick: () -> Unit) {
    Box(
        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick)
    ) {
        Preview(item, ContentScale.Crop, Modifier.fillMaxSize())
        if (item.isVideo) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(12.dp))
                if (item.durationSec > 0) Text(
                    DateUtils.formatElapsedTime(item.durationSec.toLong()),
                    color = Color.White, style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

/** Blurry mini preview at once, then the real thumbnail. */
@Composable
private fun Preview(item: CloudItem, scale: ContentScale, modifier: Modifier) {
    val mini = remember(item.messageId) {
        item.mini?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
    }
    val thumb by produceState<String?>(null, item.messageId) {
        value = item.thumb?.let { CloudGallery.thumbnail(it) }
    }
    Box(modifier) {
        if (mini != null && thumb == null) {
            Image(mini, null, contentScale = scale, modifier = Modifier.fillMaxSize().blur(8.dp))
        }
        thumb?.let { AsyncImage(model = File(it), contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize()) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Viewer(vm: GalleryViewModel, start: Int) {
    BackHandler { vm.viewing = null }
    val pager = rememberPagerState(initialPage = start) { vm.items.size }
    var chrome by remember { mutableStateOf(true) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { p ->
            if (p >= vm.items.size - 5) vm.loadMore()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { vm.items.getOrNull(it)?.messageId ?: it }) { page ->
            val item = vm.items.getOrNull(page) ?: return@HorizontalPager
            if (item.isVideo) VideoPage(item, active = pager.currentPage == page, onTap = { chrome = !chrome })
            else PhotoPage(item, onTap = { chrome = !chrome })
        }
        val item = vm.items.getOrNull(pager.currentPage)
        AnimatedVisibility(chrome && item != null, enter = fadeIn(), exit = fadeOut()) {
            if (item != null) ViewerChrome(item, onBack = { vm.viewing = null })
        }
    }
}

@Composable
private fun ViewerChrome(item: CloudItem, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    var saving by remember(item.messageId) { mutableStateOf<Float?>(null) }

    fun save() {
        scope.launch {
            saving = 0f
            try {
                var path: String? = null
                CloudGallery.download(item.full).collect { d: Download -> saving = d.progress; if (d.path != null) path = d.path }
                val name = CloudGallery.saveToPhone(ctx, item, path ?: throw IllegalStateException("ডাউনলোড হয়নি"))
                Toast.makeText(ctx, "ফোনের গ্যালারিতে রাখা হলো: $name", Toast.LENGTH_SHORT).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(ctx, "সেভ করা যায়নি: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                saving = null
            }
        }
    }
    val askWrite = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) save() }

    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
                .padding(top = insets.calculateTopPadding(), start = 4.dp, end = 12.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "ফিরে যান", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(dateTime(item.takenAt), color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(item.fileName, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Icon(
                if (item.isOriginal) Icons.Rounded.HighQuality else Icons.Rounded.CloudDone,
                if (item.isOriginal) "আসল ফাইল" else "Telegram-এ আছে",
                tint = Color.White.copy(alpha = 0.8f)
            )
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                .padding(bottom = insets.calculateBottomPadding() + 12.dp, top = 24.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            val p = saving
            TextButton(
                enabled = p == null,
                onClick = {
                    val needAsk = Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(
                        ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                    if (needAsk) askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else save()
                }
            ) {
                if (p != null) CircularProgressIndicator(progress = { p }, Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Download, null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text(if (p != null) "নামানো হচ্ছে ${(p * 100).toInt()}%" else "ফোনে সেভ করুন", color = Color.White)
            }
        }
    }
}

@Composable
private fun PhotoPage(item: CloudItem, onTap: () -> Unit) {
    val full by produceState<Download?>(null, item.messageId) {
        CloudGallery.download(item.full).collect { value = it }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(item.messageId) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f },
                )
            }
            .pointerInput(item.messageId) {
                // Pinch to zoom; drag only moves the photo while zoomed, otherwise the pager swipes.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1 || scale > 1f) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                            val maxX = size.width * (scale - 1) / 2
                            val maxY = size.height * (scale - 1) / 2
                            val o = offset + event.calculatePan()
                            offset = if (scale == 1f) Offset.Zero else Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val layer = Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        }
        val path = full?.path
        if (path == null) Preview(item, ContentScale.Fit, layer)
        else AsyncImage(model = File(path), contentDescription = null, contentScale = ContentScale.Fit, modifier = layer)
        val d = full
        if (path == null && d != null && d.total > 0) {
            CircularProgressIndicator(progress = { d.progress }, Modifier.size(36.dp), color = Color.White, strokeWidth = 3.dp)
        }
    }
}

@Composable
private fun VideoPage(item: CloudItem, active: Boolean, onTap: () -> Unit) {
    var play by remember(item.messageId) { mutableStateOf(false) }
    if (!active) play = false
    Box(
        Modifier.fillMaxSize().pointerInput(item.messageId) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center
    ) {
        if (!play) {
            Preview(item, ContentScale.Fit, Modifier.fillMaxSize())
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable { play = true },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Rounded.PlayArrow, "চালান", tint = Color.White, modifier = Modifier.size(40.dp)) }
        } else {
            val d by produceState<Download?>(null, item.messageId) {
                CloudGallery.download(item.full).collect { value = it }
            }
            val path = d?.path
            if (path == null) {
                Preview(item, ContentScale.Fit, Modifier.fillMaxSize())
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(progress = { d?.progress ?: 0f }, Modifier.size(44.dp), color = Color.White, strokeWidth = 3.dp)
                    Spacer(Modifier.height(8.dp))
                    Text("ভিডিও নামানো হচ্ছে ${((d?.progress ?: 0f) * 100).toInt()}%", color = Color.White)
                }
            } else {
                AndroidView(
                    factory = { c ->
                        VideoView(c).apply {
                            setMediaController(MediaController(c).also { it.setAnchorView(this) })
                            setVideoPath(path)
                            setOnPreparedListener { start() }
                        }
                    },
                    onRelease = { it.stopPlayback() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun dayStart(ms: Long): Long = Calendar.getInstance().run {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    timeInMillis
}

private val bnLocale = Locale.forLanguageTag("bn-BD")

private fun dayLabel(day: Long): String {
    val today = dayStart(System.currentTimeMillis())
    return when (day) {
        today -> "আজ"
        today - DateUtils.DAY_IN_MILLIS -> "গতকাল"
        else -> {
            val sameYear = Calendar.getInstance().apply { timeInMillis = day }.get(Calendar.YEAR) ==
                Calendar.getInstance().get(Calendar.YEAR)
            java.text.SimpleDateFormat(if (sameYear) "EEEE, d MMMM" else "d MMMM yyyy", bnLocale).format(day)
        }
    }
}

private fun dateTime(ms: Long): String =
    java.text.SimpleDateFormat("d MMMM yyyy, h:mm a", bnLocale).format(ms)
