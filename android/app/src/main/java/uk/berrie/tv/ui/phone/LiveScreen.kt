package uk.berrie.tv.ui.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.NowNext
import uk.berrie.tv.data.search
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(state: AppState, openGuideFor: (ChannelGroup) -> Unit = {}) {
    val groups by state.groups.collectAsState()
    val nowNext by state.nowNext.collectAsState()
    val status by state.status.collectAsState()
    val settings by state.settings.collectAsState()
    var query by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<ChannelGroup?>(null) }
    var statusInfo by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val visible = remember(groups, query, settings.hiddenGroups) {
        groups.filter { it.group !in settings.hiddenGroups || query.isNotBlank() }.search(query)
    }
    val favourites = remember(groups) { groups.filter { it.favorite } }
    val byGroup = remember(visible) { visible.groupBy { it.group } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { StatusChip(status) { statusInfo = true } }
        }
        OutlinedTextField(
            query, { query = it }, singleLine = true, placeholder = { Text("Search channel, number or group") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        )
        if (groups.isEmpty()) {
            Text("Loading channels…", color = Palette.muted, modifier = Modifier.padding(24.dp))
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (query.isBlank() && favourites.isNotEmpty()) {
                item { SectionHeader("★ Favourites", favourites.size) }
                item {
                    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(favourites, key = { "fav" + it.key }) { g ->
                            FavouriteCard(g, state.nowFor(g), onClick = { PlayerActivity.live(ctx, g.key) }, onLong = { menuFor = g })
                        }
                    }
                }
            }
            byGroup.forEach { (name, list) ->
                stickyHeader(key = "h_$name") { SectionHeader(name, list.size) }
                items(list, key = { it.key }) { g ->
                    ChannelRow(g, nowNext[g.variants.first().id] ?: state.nowFor(g),
                        onClick = { PlayerActivity.live(ctx, g.key) }, onLong = { menuFor = g })
                }
            }
        }
    }

    menuFor?.let { g ->
        ModalBottomSheet(onDismissRequest = { menuFor = null }) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text("${g.number}  ${g.name}", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text(g.group, color = Palette.muted, fontSize = 13.sp)
                state.nowFor(g)?.now?.let { Text("Now: ${it.title} (until ${Fmt.time(it.end)})", modifier = Modifier.padding(top = 6.dp)) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                TextButton(onClick = { state.toggleFavorite(g); menuFor = null }) { Text(if (g.favorite) "Remove from favourites" else "Add to favourites") }
                TextButton(onClick = { menuFor = null; openGuideFor(g) }) { Text("Open in guide") }
                TextButton(onClick = { menuFor = null; scope.launch { state.say(Actions.recordNow(state, g)) } }) {
                    Text("Record now (until the end of this programme)")
                }
                if (g.variants.size > 1) {
                    Text("Play in quality", color = Palette.cyan, modifier = Modifier.padding(top = 8.dp))
                    g.variants.forEach { v ->
                        TextButton(onClick = { menuFor = null; PlayerActivity.live(ctx, g.key, v.id) }) {
                            Text(v.name)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (statusInfo) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { statusInfo = false },
            title = { Text("Stream status") },
            text = {
                Column {
                    Text(statusText(status).second)
                    status.streams.forEach { s ->
                        Text("• ${if (s.kind == "recorder") "Recorder" else "Viewer"}: ${s.channel} since ${Fmt.time(s.since)}" +
                            (if (s.mine) " (you)" else ""), color = Palette.muted, fontSize = 13.sp)
                    }
                    status.nextRecording?.let { Text("Next recording: ${it.title}, ${Fmt.range(it.start, it.end)}", modifier = Modifier.padding(top = 8.dp)) }
                    Text("The provider allows one stream at a time; recordings have priority.", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                    status.recording?.let { r ->
                        TextButton(onClick = { statusInfo = false; PlayerActivity.recordingLive(ctx, r.id, r.title) }) { Text("Watch the recording live") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { statusInfo = false }) { Text("OK") } },
        )
    }
}

@Composable
fun SectionHeader(title: String, count: Int) {
    Row(Modifier.fillMaxWidth().background(androidx.compose.material3.MaterialTheme.colorScheme.background).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text("$count", color = Palette.muted, fontSize = 12.sp)
    }
}

@Composable
fun Logo(url: String, size: Int = 40) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface2), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
    }
}

fun progressOf(nn: NowNext?): Float? = nn?.now?.let {
    ((Fmt.now() - it.start) / (it.end - it.start)).toFloat().coerceIn(0f, 1f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(g: ChannelGroup, nn: NowNext?, onClick: () -> Unit, onLong: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${g.number}", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.width(36.dp))
        Logo(g.logo)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (g.favorite) Icon(Icons.Filled.Star, null, tint = Palette.amber, modifier = Modifier.size(14.dp).padding(start = 4.dp))
                if (g.variants.size > 1) Text("  " + g.variants.joinToString("/") { it.quality.ifBlank { "SD" } }, color = Palette.muted, fontSize = 11.sp)
            }
            nn?.now?.let {
                Text(it.title, color = Palette.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { progressOf(nn) ?: 0f }, modifier = Modifier.fillMaxWidth().padding(top = 3.dp).height(2.dp),
                    color = Palette.cyan, trackColor = Palette.surface2, drawStopIndicator = {})
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavouriteCard(g: ChannelGroup, nn: NowNext?, onClick: () -> Unit, onLong: () -> Unit) {
    Column(
        Modifier.width(150.dp).clip(RoundedCornerShape(12.dp)).background(Palette.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLong).padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Logo(g.logo, 32)
            Text(g.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
        }
        Text(nn?.now?.title ?: " ", color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        LinearProgressIndicator(progress = { progressOf(nn) ?: 0f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp),
            color = Palette.cyan, trackColor = Palette.surface2, drawStopIndicator = {})
    }
}
