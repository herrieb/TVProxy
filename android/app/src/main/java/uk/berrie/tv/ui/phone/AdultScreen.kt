package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.Fmt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Password
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import android.content.Context
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AdultItem
import uk.berrie.tv.data.AdultPin
import uk.berrie.tv.data.AppState
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.AdultBrowser
import uk.berrie.tv.ui.common.AdultSearchEffect
import uk.berrie.tv.ui.common.ChangePinDialog
import uk.berrie.tv.ui.common.PosterGradient
import uk.berrie.tv.ui.common.UnlockDialog

/** More → Adult: locked with a PIN; categories as chips, the videos as a grid, search, refresh, Change PIN. */
@Composable
fun AdultScreen(state: AppState, back: () -> Unit) {
    val info by state.adult.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val b = remember { AdultBrowser(state) }
    var unlock by remember { mutableStateOf(false) }
    var changePin by remember { mutableStateOf(false) }
    var download by remember { mutableStateOf<AdultItem?>(null) }
    var downloadStep by remember { mutableStateOf(0) }      // 1 = the Pi fetches it, 2 = the device takes it
    var downloadBytes by remember { mutableStateOf(0L) }
    var downloadTotal by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { state.refreshAdult(); if (!state.adult.value.unlocked) unlock = true }
    val cats = info.categories
    LaunchedEffect(cats) { if (b.category == null || cats.none { it.id == b.category }) cats.firstOrNull()?.let { b.load(it.id) } }
    AdultSearchEffect(b)

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Adult"), navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } }, actions = {
            if (info.unlocked) {
                IconButton(onClick = { scope.launch { b.refresh() } }, enabled = !b.busy) { Icon(Icons.Filled.Refresh, T("Refresh")) }
                IconButton(onClick = { changePin = true }) { Icon(Icons.Filled.Password, T("Change PIN")) }
            }
        })
        if (!info.unlocked) {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyState(Icons.Filled.Lock, T("Locked"))
                Button(onClick = { unlock = true }) { Text(T("Enter the PIN")) }
            }
        } else {
            if (cats.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)) {
                items(cats, key = { it.id }) { c ->
                    FilterChip(selected = c.id == b.category && b.query.length < 2, label = { Text(c.name, maxLines = 1) },
                        onClick = { b.query = ""; scope.launch { b.load(c.id) } })
                }
            }
            SearchField(b.query, { b.query = it }, T("Search the videos"), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            val items = b.items
            when {
                b.busy -> EmptyState(Icons.Filled.Refresh, T("Refreshing… this takes a while"))
                items == null -> EmptyState(Icons.Filled.Lock, T("Loading…"))
                items.isEmpty() -> EmptyState(Icons.Filled.SearchOff, if (b.query.length >= 2) T("Nothing matches “%s”", b.query) else T("No videos yet: Refresh fills this category"))
                else -> LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    gridItems(items, key = { it.id }) { item ->
                        AdultCard(item, onDownload = {
                            download = item; downloadStep = 1; downloadBytes = 0; downloadTotal = 0
                            scope.launch { downloadAdult(state, ctx, item) { step, bytes, total ->
                                downloadStep = step; downloadBytes = bytes; downloadTotal = total
                            } }
                        }) { PlayerActivity.adult(ctx, item) }
                    }
                }
            }
        }
    }
    if (unlock) UnlockDialog(state, onUnlocked = { unlock = false }, onDismiss = { unlock = false })
    if (changePin) ChangePinDialog(state) { changePin = false }
    download?.let { item ->
        DownloadProgressDialog(item, downloadStep, downloadBytes, downloadTotal) { download = null; downloadStep = 0 }
    }
    androidx.activity.compose.BackHandler(onBack = back)
}

/**
 * The two steps of a download: the Pi fetches the video (the address of the site is short lived
 * and the device has no key of the section), then the device takes it from the Pi.
 */
@Composable
private fun DownloadProgressDialog(item: AdultItem, step: Int, bytes: Long, total: Long, onDismiss: () -> Unit) {
    val downloads by uk.berrie.tv.download.Downloads.items.collectAsState()
    val info = downloads.values.firstOrNull { it.meta.recordingId == item.id }
    AlertDialog(
        onDismissRequest = { if (step != 1) onDismiss() },
        title = { Text(T("Downloading…")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                if (step == 1) {
                    Text(T("The Pi is fetching the video…"))
                    LinearProgressIndicator(
                        progress = { if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth(), drawStopIndicator = {}, gapSize = 0.dp)
                    Text(if (total > 0) "${Fmt.bytes(bytes)} of ${Fmt.bytes(total)}" else Fmt.bytes(bytes),
                        style = MaterialTheme.typography.labelSmall)
                } else if (step == 2) {
                    Text(T("Downloading to this device…"))
                    val p = (info?.percent ?: 0f) / 100f
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(),
                        drawStopIndicator = {}, gapSize = 0.dp)
                    Text(if (info?.done == true) T("On this device") else
                        "${(info?.percent ?: 0f).toInt()}% · ${Fmt.bytes(info?.bytes ?: 0L)}",
                        style = MaterialTheme.typography.labelSmall)
                } else {
                    Text(T("The download failed"))
                }
            }
        },
        confirmButton = { if (step != 1) TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

/** A video: the 16:9 picture with its length, the title under it. */
@Composable
private fun AdultCard(item: AdultItem, onDownload: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(PosterGradient)) {
            if (item.poster.isNotBlank()) AsyncImage(item.poster, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val d = AdultPin.duration(item.durationS)
            if (d.isNotEmpty()) Text(d, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color(0xD90D1220), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp))
            IconButton(onClick = onDownload, modifier = Modifier.align(Alignment.TopEnd).size(34.dp)) {
                Icon(Icons.Filled.Download, T("Download to this device"), tint = Color.White)
            }
        }
        Text(item.title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    }
}

/**
 * The video is fetched to the Pi first (the address of the site is short lived and the device
 * does not have the key of the section), then the device downloads it from the Pi. Both steps
 * show their progress.
 */
private suspend fun downloadAdult(state: AppState, ctx: Context, item: AdultItem, onProgress: (Int, Long, Long) -> Unit) {
    val api = state.api ?: return
    onProgress(1, 0, 0)
    api.adultDownload(item.id)
    var st = api.adultDownloadState(item.id)
    while (st.state == "downloading") {
        onProgress(1, st.bytes, st.total)
        delay(1500)
        st = api.adultDownloadState(item.id)
    }
    if (st.state != "done") {
        state.say(T("The video could not be fetched: %s", st.error.ifBlank { st.state }))
        onProgress(-1, 0, 0)
        return
    }
    onProgress(1, st.bytes, st.total)
    val url = api.mediaLink("/adult/file/${item.id}")
    val msg = uk.berrie.tv.download.Downloads.startAdult(ctx, state, item.id, item.title, url, st.size)
    state.say(msg)
    // the second step: the device pulls it from the Pi (the download manager shows it)
    onProgress(2, 0, 0)
}
