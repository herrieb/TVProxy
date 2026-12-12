package uk.berrie.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import uk.berrie.tv.download.Downloads
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.PatchRecording
import uk.berrie.tv.data.ProgressBody
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.T
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.player.Players
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Badge
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass
import androidx.compose.ui.graphics.Color
import uk.berrie.tv.ui.common.glassBar
import uk.berrie.tv.ui.common.selectedFill
import uk.berrie.tv.ui.common.badgeColor
import uk.berrie.tv.ui.common.badgeLabel
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(state: AppState, startUpcoming: Boolean) {
    var tab by remember(startUpcoming) { mutableIntStateOf(if (startUpcoming) 1 else 0) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val upcoming by state.upcoming.collectAsState()
    val active = upcoming?.count { it.state == "recording" } ?: 0
    // fresh every time Recordings is opened, and every 60 s while it is open
    LaunchedEffect(Unit) {
        while (true) {
            launch { state.refreshLibrary() }
            launch { state.refreshUpcoming() }
            delay(60_000)
        }
    }
    Column(Modifier.fillMaxSize()) {
        AppBar(T("Recordings"))
        PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent, modifier = Modifier.glassBar(edgeAtTop = false),
            indicator = {
                // the selected tab: a short red gradient bar with a glow
                Box(Modifier.tabIndicatorOffset(tab, matchContentSize = true).padding(horizontal = 8.dp).height(3.dp).fillMaxWidth()
                    .selectedFill(true, 2.dp))
            }) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(T("Library")) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(if (active > 0) T("Upcoming") + "  ●" else T("Upcoming")) })
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
            refreshing = true
            scope.launch { state.refreshLibrary(); state.refreshUpcoming(); state.probeHome(); refreshing = false }
        }, modifier = Modifier.fillMaxSize()) {
            if (tab == 0) LibraryList(state) else UpcomingList(state)
        }
    }
}

@Composable
private fun LibraryList(state: AppState) {
    val library by state.library.collectAsState()
    val homeOk by state.homeOk.collectAsState()
    var kind by remember { mutableStateOf(Actions.Kind.ALL) }
    var open by remember { mutableStateOf<Recording?>(null) }
    val list = remember(library, kind) { Actions.filter(library ?: emptyList(), kind) }
    val resume = remember(library) { (library ?: emptyList()).filter { it.resumeAt != null }.sortedByDescending { it.progress?.updatedAt ?: 0.0 }.take(10) }
    val home = homeOk.values.any { it }
    val downloads by Downloads.items.collectAsState()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (resume.isNotEmpty()) {
            item { SectionTitle(T("Continue watching")) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(resume, key = { "r${it.id}" }) { r -> ContinueCard(r) { open = r } }
                }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Actions.Kind.entries.toList()) { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
            }
        }
        if (library == null) item { EmptyState(Icons.Filled.VideoLibrary, T("Loading…")) }
        else if (list.isEmpty()) item { EmptyState(Icons.Filled.VideoLibrary, T("No recordings here yet")) }
        items(list, key = { it.id }) { r ->
            val dl = state.api?.baseUrl?.let { downloads[Downloads.idFor(it, r.id)] }
            RecordingCard(r, home = home && r.sources.any { it.where == "home" }, dl = dl) { open = r }
        }
    }
    open?.let { r -> RecordingSheet(state, r) { open = null } }
}

@Composable
private fun ContinueCard(r: Recording, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.width(220.dp).glass(RoundedCornerShape(16.dp)), shape = RoundedCornerShape(16.dp), colors = glassCardColors()) {
        Column(Modifier.padding(14.dp)) {
            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(40.dp))
            Text(T("%s of %s", Fmt.duration(r.resumeAt ?: 0.0), Fmt.duration(r.durationS)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            LinearProgressIndicator(progress = { ((r.resumeAt ?: 0.0) / r.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp), drawStopIndicator = {}, gapSize = 0.dp,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingCard(r: Recording, home: Boolean, dl: Downloads.Info? = null, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).glass(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp), colors = glassCardColors()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (r.watched) Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.padding(start = 8.dp).size(20.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                Text("${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)} · ${r.channel}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (r.sources.any { uk.berrie.tv.data.SourceLogic.onServer(it.where) }) Icon(Icons.Filled.Cloud, T("On the server"), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                if (home) Icon(Icons.Filled.Home, T("At home (srv01)"), tint = Tone.ok, modifier = Modifier.size(14.dp))
                when {
                    dl?.done == true -> Icon(Icons.Filled.DownloadDone, T("On this device"), tint = Tone.ok, modifier = Modifier.size(14.dp))
                    dl != null && !dl.failed -> Text("↓ ${dl.progress}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (r.badges.isNotEmpty() || r.markers.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 10.dp)) {
                    r.badges.forEach { Badge(badgeLabel(it), badgeColor(it)) }
                    r.markers.forEach { Badge("▶ ${it.label}", MaterialTheme.colorScheme.primary) }
                }
            }
            r.resumeAt?.let { pos ->
                LinearProgressIndicator(progress = { (pos / r.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(4.dp), drawStopIndicator = {}, gapSize = 0.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecordingSheet(state: AppState, r: Recording, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val downloads by Downloads.items.collectAsState()
    val dl = state.api?.baseUrl?.let { downloads[Downloads.idFor(it, r.id)] }
    val playable = state.orderedSources(r).isNotEmpty() || dl?.done == true
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), style = MaterialTheme.typography.headlineSmall)
            Text("${r.channel} · ${Fmt.dayTime(r.start)}–${Fmt.time(r.end)} · ${Fmt.duration(r.durationS)}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            if (!playable) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 12.dp)) {
                Text(T("Only at home: this copy is on srv01, which is not reachable from here."), modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                r.resumeAt?.let { pos ->
                    Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id, resume = true) }) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(T("Resume at %s", Fmt.duration(pos)))
                    }
                }
                if (r.resumeAt == null) Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id) }) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(T("Play"))
                } else OutlinedButton(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id) }) { Text(T("From the start")) }
                r.markers.forEach { m ->
                    FilledTonalButton(enabled = playable, colors = tonalColors(), onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id, m.byte, Players.offsetOf(r, m)) }) { Text("▶ ${m.label}") }
                }
            }
            if (r.note.isNotBlank()) {
                Text(T("Recorder notes"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp))
                Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        DownloadRow(state, r, dl)
        SheetAction(if (r.watched) Icons.Filled.RemoveDone else Icons.Filled.DoneAll, if (r.watched) T("Mark as not watched") else T("Mark as watched")) {
            scope.launch {
                state.guard { it.saveProgress(r.id, ProgressBody(if (r.watched) 0.0 else r.durationS, 0, r.durationS, !r.watched)) }
                state.refreshLibrary(); onDismiss()
            }
        }
        if (r.sources.any { uk.berrie.tv.data.SourceLogic.onServer(it.where) }) SheetAction(Icons.Filled.Delete, T("Delete from the server"), tint = MaterialTheme.colorScheme.error) { confirmDelete = true }
        Spacer(Modifier.height(24.dp))
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        icon = { Icon(Icons.Filled.Delete, null) },
        title = { Text(T("Delete recording?")) },
        text = { Text(T("“%s” is deleted from the server. A copy on srv01 (home) stays.", r.title)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { state.say(Actions.delete(state, r)); onDismiss() } }) { Text(T("Delete"), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(T("Keep")) } },
    )
}

@Composable
private fun UpcomingList(state: AppState) {
    val upcoming by state.upcoming.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cancelItem by remember { mutableStateOf<Upcoming?>(null) }
    var editItem by remember { mutableStateOf<Upcoming?>(null) }
    val manager = state.me?.account?.isManager == true
    val byDay = remember(upcoming) {
        (upcoming ?: emptyList()).groupBy { u -> u.start?.let { Instant.ofEpochSecond(it.toLong()).atZone(Fmt.zone()).toLocalDate() } }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (upcoming == null) item { EmptyState(Icons.Filled.EventBusy, T("Loading…")) }
        else if (upcoming!!.isEmpty()) item { EmptyState(Icons.Filled.EventBusy, T("Nothing planned")) }
        byDay.forEach { (date, list) ->
            item(key = "d_$date") { SectionTitle(list.first().start?.let { Fmt.dayTime(it).substringBeforeLast(' ') } ?: T("Later"), trailing = "${list.size}") }
            items(list, key = { "${it.kind}_${it.id}_${it.rule?.key}_${it.start}" }) { u ->
                val color = badgeColor(if (u.state == "recording now") "recording" else u.state)
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).glass(RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp), colors = glassCardColors()) {
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        Box(Modifier.width(6.dp).fillMaxHeight().background(color))
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Badge(Actions.stateText(u), color)
                                u.badges.forEach { Badge(badgeLabel(it), badgeColor(it)) }
                                if (manager && u.viewer.isNotBlank()) Text(u.viewer, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(u.source), u.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                            Text("${Fmt.time(u.start ?: 0.0)}–${u.end?.let { Fmt.time(it) } ?: ""} · ${u.channel}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            u.rule?.let { Text(T("Auto-record: %s", it.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            if (u.note.isNotBlank() && u.state != "scheduled") Text(u.note, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                if (u.state == "recording" && u.id != null) {
                                    TextButton(onClick = {
                                        if (Downloads.ofId(state, u.id) == null) state.say(Downloads.startLive(ctx, state, u.id, u.title, u.channel, u.start ?: 0.0))
                                        PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true)
                                    }) { Text(T("Download & watch")) }
                                    TextButton(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true) }) { Text(T("From the start")) }
                                    TextButton(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title) }) { Text(T("Watch live")) }
                                }
                                if (u.canEdit) TextButton(onClick = { editItem = u }) { Text(T("Edit")) }
                                if (u.kind == "autorecord" && u.rule != null) {
                                    if (u.state == "skipped") TextButton(onClick = { scope.launch { state.say(Actions.skip(state, u, undo = true)) } }) { Text(T("Un-skip")) }
                                    else TextButton(onClick = { scope.launch { state.say(Actions.skip(state, u)) } }) { Text(T("Skip")) }
                                }
                                if (u.canCancel) TextButton(onClick = { cancelItem = u }) { Text(if (u.state == "recording") T("Stop") else T("Cancel"), color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }
    cancelItem?.let { u ->
        AlertDialog(
            onDismissRequest = { cancelItem = null },
            title = { Text(if (u.state == "recording") T("Stop this recording?") else T("Cancel this recording?")) },
            text = {
                Text(
                    (if (u.state == "recording") T("“%s” is stopped and the part recorded so far is deleted.", u.title) else T("“%s” is removed.", u.title)) +
                        (if (u.rule != null) " " + T("Auto-record will not add it again.") else ""),
                )
            },
            confirmButton = { TextButton(onClick = { cancelItem = null; scope.launch { state.say(Actions.cancel(state, u)) } }) { Text(T("Yes, cancel"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { cancelItem = null }) { Text(T("No")) } },
        )
    }
    editItem?.let { u -> EditDialog(state, u) { editItem = null } }
}

/** Shift start and end of a scheduled recording (overlap check on the server). */
@Composable
private fun EditDialog(state: AppState, u: Upcoming, onDismiss: () -> Unit) {
    var start by remember { mutableDoubleStateOf(u.start ?: 0.0) }
    var end by remember { mutableDoubleStateOf(u.end ?: 0.0) }
    var msg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    @Composable
    fun Shift(label: String, value: Double, set: (Double) -> Unit) {
        Text("$label  ${Fmt.dayTime(value)}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(-15, -5, 5, 15).forEach { m -> FilterChip(selected = false, onClick = { set(value + m * 60) }, label = { Text(if (m > 0) "+$m" else "$m") }) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(u.title) },
        text = {
            Column {
                Shift(T("Start"), start) { start = it }
                Shift(T("End"), end) { end = it }
                msg?.let { Text(it, color = Tone.warn, modifier = Modifier.padding(top = 12.dp)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    val id = u.id ?: return@launch
                    state.attempt { it.editRecording(id, PatchRecording(start, end)) }.fold(
                        onSuccess = { r -> state.refreshUpcoming(); if (r.note.isBlank()) onDismiss() else msg = r.note },
                        onFailure = { msg = it.message },
                    )
                }
            }) { Text(T("Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}


/** Download to the device / progress / delete (R11). */
@Composable
fun DownloadRow(state: AppState, r: Recording, dl: Downloads.Info?) {
    val ctx = LocalContext.current
    val size = r.sources.firstNotNullOfOrNull { it.size }
    when {
        dl == null -> SheetAction(Icons.Filled.Download, T("Download to this device"),
            listOfNotNull(size?.let { Fmt.bytes(it) }, T("watch while it downloads"), T("%s free", Fmt.bytes(Downloads.freeBytes()))).joinToString(" · ")) {
            state.say(Downloads.start(ctx, state, r))
        }
        dl.done -> SheetAction(Icons.Filled.DownloadDone, T("On this device (%s)", Fmt.bytes(dl.bytes)), T("Plays without a connection · tap to delete it from this device"),
            tint = Tone.ok) { Downloads.remove(ctx, dl.id); state.say(T("Download deleted from this device")) }
        dl.failed -> SheetAction(Icons.Filled.ErrorOutline, T("Download failed"), T("Tap to try again"), tint = MaterialTheme.colorScheme.error) {
            Downloads.remove(ctx, dl.id); state.say(Downloads.start(ctx, state, r))
        }
        else -> Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Downloading, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(if (dl.state == androidx.media3.exoplayer.offline.Download.STATE_QUEUED) T("Waiting to download (Wi-Fi?)")
                         else T("Downloading %s", dl.progress))
                    Text((if (dl.total > 0) T("%s of %s", Fmt.bytes(dl.bytes), Fmt.bytes(dl.total)) else Fmt.bytes(dl.bytes)) + " · " + T("you can watch already"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { Downloads.remove(ctx, dl.id) }) { Text(T("Stop")) }

            }
            LinearProgressIndicator(progress = { dl.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp),
                drawStopIndicator = {}, gapSize = 0.dp, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}
