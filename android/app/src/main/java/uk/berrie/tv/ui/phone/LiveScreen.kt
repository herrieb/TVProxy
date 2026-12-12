package uk.berrie.tv.ui.phone

import androidx.compose.material.icons.filled.SettingsRemote

import uk.berrie.tv.data.T
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.ui.common.glassBar
import uk.berrie.tv.ui.common.selectedFill
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.NowNext
import uk.berrie.tv.data.search
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(state: AppState, openRemote: () -> Unit = {}, openGuideFor: (ChannelGroup) -> Unit = {}) {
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
    val byGroup = remember(visible) { visible.groupBy { it.group } }
    // the group tabs: ★ Favourites (in sections), NL Algemeen, NL Sport, TR Sport, the rest
    val watch by state.watch.collectAsState()
    val tabs = remember(groups, watch, settings.hiddenGroups) { Tabs.channelTabs(groups, watch, Fmt.now(), settings.hiddenGroups) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val shown = Tabs.pick(tabs, chosen ?: settings.liveTab)
    // a new tab (the first favourite) does not move you: the tab shown stays chosen
    LaunchedEffect(shown) { if (shown != null) chosen = shown }
    val tab = tabs.firstOrNull { it.key == shown }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Live TV"), subtitle = if (groups.isEmpty()) null else T("%s channels", groups.size)) {
            // the phone as the TV's remote (docs/API_DEC12.md E)
            androidx.compose.material3.IconButton(onClick = openRemote) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.SettingsRemote, T("Remote")) }
        }
        StatusCard(status) { statusInfo = true }
        SearchField(query, { query = it }, T("Search channel, number or group"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        if (groups.isEmpty()) {
            EmptyState(Icons.Filled.LiveTv, T("Loading channels…"))
            return@Column
        }
        if (visible.isEmpty()) {
            EmptyState(Icons.Filled.SearchOff, T("No channel matches “%s”", query))
            return@Column
        }
        if (query.isBlank() && tab != null) {
            val index = tabs.indexOf(tab)
            PrimaryScrollableTabRow(selectedTabIndex = index, containerColor = Color.Transparent, edgePadding = 16.dp,
                modifier = Modifier.glassBar(edgeAtTop = false),
                indicator = {
                    Box(Modifier.tabIndicatorOffset(index, matchContentSize = true).padding(horizontal = 8.dp).height(3.dp).fillMaxWidth()
                        .selectedFill(true, 2.dp))
                }) {
                tabs.forEach { t ->
                    Tab(selected = t.key == tab.key, onClick = {
                        chosen = t.key
                        state.launch { state.sessions.update { it.copy(liveTab = t.key) } }
                    }, text = { Text(T(t.label), maxLines = 1) })
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (query.isBlank() && tab != null) {
                tab.sections.forEach { sec ->
                    // the favourites: a heading per section (Most watched, Nederland, Türkiye, Other)
                    if (tab.sections.size > 1) stickyHeader(key = "s_${tab.key}_${sec.title}") { SectionHeader(T(sec.title), sec.items.size) }
                    items(sec.items, key = { "${tab.key}|${sec.title}|${it.key}" }) { g ->
                        ChannelRow(g, nowNext[g.variants.first().id] ?: state.nowFor(g),
                            onClick = { PlayerActivity.live(ctx, g.key) }, onLong = { menuFor = g })
                    }
                }
                return@LazyColumn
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
            ListItem(
                headlineContent = { Text(g.name, style = MaterialTheme.typography.titleMedium) },
                supportingContent = { Text("${g.number} · ${g.group}") },
                leadingContent = { Logo(g.logo, 48) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            )
            state.nowFor(g)?.now?.let { now ->
                Text(T("Now: ") + now.title + T(" · until ") + Fmt.time(now.end), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SheetAction(Icons.Filled.PlayArrow, T("Watch")) { menuFor = null; PlayerActivity.live(ctx, g.key) }
            SheetAction(if (g.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, if (g.favorite) T("Remove from favourites") else T("Add to favourites")) {
                state.toggleFavorite(g); menuFor = null
            }
            SheetAction(Icons.Filled.CalendarMonth, T("Open in guide")) { menuFor = null; openGuideFor(g) }
            SheetAction(Icons.Filled.FiberManualRecord, T("Record now"), T("Until the end of this programme"), tint = Tone.live) {
                menuFor = null; scope.launch { state.say(Actions.recordNow(state, g)) }
            }
            if (g.variants.size > 1) {
                SectionTitle(T("Play in quality"))
                g.variants.forEach { v ->
                    SheetAction(Icons.Filled.HighQuality, v.quality.ifBlank { "SD" }, v.name) { menuFor = null; PlayerActivity.live(ctx, g.key, v.id) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (statusInfo) {
        AlertDialog(
            onDismissRequest = { statusInfo = false },
            icon = { Icon(Icons.Outlined.Info, null) },
            title = { Text(T("Stream status")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(statusText(status).second, style = MaterialTheme.typography.bodyLarge)
                    status.streams.forEach { s ->
                        Text("• " + (if (s.kind == "recorder") T("Recorder: %s since %s", s.channel, Fmt.time(s.since)) else T("Viewer: %s since %s", s.channel, Fmt.time(s.since))) +
                            (if (s.mine) T(" (you)") else ""), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    status.nextRecording?.let { Text(T("Next recording: %s, %s", it.title, Fmt.range(it.start, it.end))) }
                    Text(T("The provider allows one stream at a time; recordings have priority."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                status.recording?.let { r ->
                    TextButton(onClick = { statusInfo = false; PlayerActivity.recordingLive(ctx, r.id, r.title) }) { Text(T("Watch the recording")) }
                }
            },
            dismissButton = { TextButton(onClick = { statusInfo = false }) { Text(T("Close")) } },
        )
    }
}

@Composable
fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, sub: String? = null,
                tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = sub?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        leadingContent = { Icon(icon, null, tint = tint) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(g: ChannelGroup, nn: NowNext?, onClick: () -> Unit, onLong: () -> Unit) {
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLong),
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${g.number}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(34.dp))
                Logo(g.logo)
            }
        },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (g.favorite) Icon(Icons.Filled.Star, T("Favourite"), tint = Tone.warn, modifier = Modifier.padding(start = 4.dp).size(16.dp))
            }
        },
        supportingContent = nn?.now?.let { now ->
            {
                Column {
                    Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(
                        progress = { progressOf(nn) ?: 0f },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp),
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {}, gapSize = 0.dp,
                    )
                }
            }
        },
        trailingContent = if (g.variants.size > 1) {
            { Text(g.variants.joinToString(" ") { it.quality.ifBlank { "SD" } }, style = MaterialTheme.typography.labelSmall) }
        } else null,
    )
}
