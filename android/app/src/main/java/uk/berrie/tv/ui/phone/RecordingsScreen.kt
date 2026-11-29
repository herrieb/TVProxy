package uk.berrie.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.PatchRecording
import uk.berrie.tv.data.ProgressBody
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.player.Players
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Badge
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.badgeColor
import uk.berrie.tv.ui.common.badgeLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(state: AppState, startUpcoming: Boolean) {
    var tab by remember(startUpcoming) { mutableIntStateOf(if (startUpcoming) 1 else 0) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(12.dp)) {
            listOf("Library", "Upcoming").forEachIndexed { i, label ->
                SegmentedButton(selected = tab == i, onClick = { tab = i }, shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
            }
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
            refreshing = true
            scope.launch { state.refreshLibrary(); state.refreshUpcoming(); state.probeHome(); refreshing = false }
        }, modifier = Modifier.fillMaxSize()) {
            if (tab == 0) LibraryList(state) else UpcomingList(state)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryList(state: AppState) {
    val library by state.library.collectAsState()
    val homeOk by state.homeOk.collectAsState()
    var kind by remember { mutableStateOf(Actions.Kind.ALL) }
    var open by remember { mutableStateOf<Recording?>(null) }
    val list = remember(library, kind) { Actions.filter(library ?: emptyList(), kind) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(Actions.Kind.entries.toList()) { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
            }
        }
        if (library == null) item { Text("Loading…", color = Palette.muted, modifier = Modifier.padding(24.dp)) }
        else if (list.isEmpty()) item { Text("No recordings", color = Palette.muted, modifier = Modifier.padding(24.dp)) }
        items(list, key = { it.id }) { r ->
            RecordingCard(r, home = r.sources.any { it.where == "home" && homeOk.values.any { ok -> ok } }) { open = r }
        }
    }
    open?.let { r -> RecordingSheet(state, r) { open = null } }
}

@Composable
private fun RecordingCard(r: Recording, home: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).clip(RoundedCornerShape(12.dp))
            .background(Palette.surface).clickable(onClick = onClick).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (r.watched) Icon(Icons.Filled.CheckCircle, "Watched", tint = Palette.green, modifier = Modifier.size(18.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            Text("${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)} · ${r.channel}", color = Palette.muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (r.sources.any { it.where == "server" }) Icon(Icons.Filled.Cloud, "On the server", tint = Palette.muted, modifier = Modifier.size(14.dp))
            if (home) Icon(Icons.Filled.Home, "At home (srv01)", tint = Palette.green, modifier = Modifier.size(14.dp))
        }
        if (r.badges.isNotEmpty() || r.markers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                r.badges.forEach { Badge(badgeLabel(it), badgeColor(it)) }
                r.markers.forEach { Badge("▶ ${it.label}", Palette.cyan) }
            }
        }
        r.resumeAt?.let { pos ->
            LinearProgressIndicator(progress = { (pos / r.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp), color = Palette.cyan, trackColor = Palette.surface2, drawStopIndicator = {})
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun RecordingSheet(state: AppState, r: Recording, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val playable = state.orderedSources(r).isNotEmpty()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(r.title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Text("${r.channel}\n${Fmt.dayTime(r.start)}–${Fmt.time(r.end)} · ${Fmt.duration(r.durationS)}", color = Palette.muted, fontSize = 13.sp)
            if (!playable) Text("Only at home: this copy is on srv01, which is not reachable from here.", color = Palette.amber, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                r.resumeAt?.let { pos ->
                    Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id, resume = true) }) { Text("Resume at ${Fmt.duration(pos)}") }
                }
                OutlinedButton(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id) }) { Text("▶ From the start") }
                r.markers.forEach { m ->
                    Button(enabled = playable, onClick = { onDismiss(); PlayerActivity.recording(ctx, r.id, m.byte, Players.offsetOf(r, m)) }) { Text("▶ ${m.label}") }
                }
            }
            if (r.note.isNotBlank()) {
                Text("Recorder notes", color = Palette.cyan, modifier = Modifier.padding(top = 12.dp))
                Text(r.note, color = Palette.muted, fontSize = 12.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Row {
                TextButton(onClick = {
                    scope.launch {
                        state.guard { it.saveProgress(r.id, ProgressBody(if (r.watched) 0.0 else r.durationS, 0, r.durationS, !r.watched)) }
                        state.refreshLibrary(); onDismiss()
                    }
                }) { Text(if (r.watched) "Mark as not watched" else "Mark as watched") }
                if (r.sources.any { it.where == "server" }) TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = Palette.red) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete recording?") },
        text = { Text("“${r.title}” is deleted from the server. A copy on srv01 (home) stays.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { state.say(Actions.delete(state, r)); onDismiss() } }) { Text("Delete", color = Palette.red) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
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
    LazyColumn(Modifier.fillMaxSize()) {
        val list = upcoming
        if (list == null) item { Text("Loading…", color = Palette.muted, modifier = Modifier.padding(24.dp)) }
        else if (list.isEmpty()) item { Text("Nothing planned", color = Palette.muted, modifier = Modifier.padding(24.dp)) }
        items(list ?: emptyList(), key = { "${it.kind}_${it.id}_${it.rule?.key}_${it.start}" }) { u ->
            val color = badgeColor(if (u.state == "recording now") "recording" else u.state)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).clip(RoundedCornerShape(12.dp))
                    .background(Palette.surface).padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Badge(Actions.stateText(u), color)
                    u.badges.forEach { Badge(badgeLabel(it), badgeColor(it)) }
                    if (manager && u.viewer.isNotBlank()) Text(u.viewer, color = Palette.muted, fontSize = 11.sp)
                }
                Text(u.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                Text("${Fmt.range(u.start, u.end)} · ${u.channel}", color = Palette.muted, fontSize = 12.sp)
                u.rule?.let { Text("Auto-record: ${it.name}", color = Palette.muted, fontSize = 12.sp) }
                if (u.note.isNotBlank() && u.state != "scheduled") Text(u.note, color = Palette.muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Row {
                    if (u.state == "recording" && u.id != null) TextButton(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title) }) { Text("Watch live") }
                    if (u.state == "recording" && u.id != null) TextButton(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true) }) { Text("From the start") }
                    if (u.canEdit) TextButton(onClick = { editItem = u }) { Text("Edit") }
                    if (u.canCancel) TextButton(onClick = { cancelItem = u }) { Text("Cancel", color = Palette.red) }
                    if (u.kind == "autorecord" && u.rule != null) {
                        if (u.state == "skipped") TextButton(onClick = { scope.launch { state.say(Actions.skip(state, u, undo = true)) } }) { Text("Un-skip") }
                        else TextButton(onClick = { scope.launch { state.say(Actions.skip(state, u)) } }) { Text("Skip this one") }
                    }
                }
            }
        }
    }
    cancelItem?.let { u ->
        AlertDialog(
            onDismissRequest = { cancelItem = null },
            title = { Text(if (u.state == "recording") "Stop this recording?" else "Cancel this recording?") },
            text = {
                Text(
                    "“${u.title}”" + (if (u.state == "recording") " is stopped and the part recorded so far is deleted." else " is removed.") +
                        (if (u.rule != null) " Auto-record will not add it again." else ""),
                )
            },
            confirmButton = { TextButton(onClick = { cancelItem = null; scope.launch { state.say(Actions.cancel(state, u)) } }) { Text("Yes, cancel", color = Palette.red) } },
            dismissButton = { TextButton(onClick = { cancelItem = null }) { Text("No") } },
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
        Text("$label ${Fmt.dayTime(value)}", modifier = Modifier.padding(top = 8.dp))
        Row { listOf(-15, -5, 5, 15).forEach { m -> TextButton(onClick = { set(value + m * 60) }) { Text(if (m > 0) "+$m" else "$m") } } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(u.title) },
        text = {
            Column {
                Shift("Start", start) { start = it }
                Shift("End", end) { end = it }
                msg?.let { Text(it, color = Palette.amber, modifier = Modifier.padding(top = 8.dp)) }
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
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
