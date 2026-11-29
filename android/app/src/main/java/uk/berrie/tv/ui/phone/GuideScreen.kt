package uk.berrie.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.search
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Badge
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Palette
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Days 0..6 from today in the phone's time zone: (label, start, end). */
fun guideDays(): List<Triple<String, Double, Double>> {
    val zone = Fmt.zone()
    val today = LocalDate.now(zone)
    val f = DateTimeFormatter.ofPattern("EEE d", Locale.getDefault())
    return (0..6).map { i ->
        val d = today.plusDays(i.toLong())
        val start = d.atStartOfDay(zone).toEpochSecond().toDouble()
        Triple(if (i == 0) "Today" else if (i == 1) "Tomorrow" else f.format(d), start, start + 86400)
    }
}

/** Programmes of all quality variants of a channel, without duplicates. */
fun dedupe(items: List<Programme>): List<Programme> =
    items.distinctBy { "${it.start.toLong()}|${it.title}" }.sortedBy { it.start }

@Composable
fun GuideScreen(state: AppState, initialKey: String?) {
    val groups by state.groups.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember(initialKey, groups.isEmpty()) {
        mutableStateOf(initialKey?.let { state.groupByKey(it) } ?: groups.firstOrNull { it.favorite } ?: groups.firstOrNull())
    }
    var day by remember { mutableIntStateOf(0) }
    var programmes by remember { mutableStateOf<List<Programme>?>(null) }
    var pickChannel by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<Programme?>(null) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Programme>?>(null) }
    val days = remember { guideDays() }
    val ctx = LocalContext.current

    LaunchedEffect(selected?.key, day) {
        val g = selected ?: return@LaunchedEffect
        programmes = null
        val (_, from, to) = days[day]
        programmes = state.guard { it.guide(from, to, g.ids) }?.items?.let(::dedupe) ?: emptyList()
    }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = null; return@LaunchedEffect }
        delay(400)
        results = state.guard { it.search(query.trim()) }?.items ?: emptyList()
    }

    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(12.dp)) {
            listOf("Channel", "Search").forEachIndexed { i, label ->
                SegmentedButton(selected = tab == i, onClick = { tab = i }, shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
            }
        }
        if (tab == 0) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickChannel = true }, modifier = Modifier.weight(1f)) {
                    Text(selected?.let { "${it.number}  ${it.name}" } ?: "Choose a channel", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                selected?.let { g -> TextButton(onClick = { PlayerActivity.live(ctx, g.key) }) { Text("Watch") } }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(days) { i, d -> FilterChip(selected = day == i, onClick = { day = i }, label = { Text(d.first) }) }
            }
            ProgrammeList(state, programmes, selected, upcoming, showChannel = false, empty = "No guide data for this day") { details = it }
        } else {
            OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("PSV, Formule 1, Champions League…") },
                leadingIcon = { Icon(Icons.Filled.Search, null) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            ProgrammeList(state, results, null, upcoming, showChannel = true, empty = if (query.length < 2) "Type at least 2 letters" else "Nothing found in the coming 7 days") { details = it }
        }
    }

    if (pickChannel) ChannelPicker(groups, onDismiss = { pickChannel = false }) { selected = it; pickChannel = false }
    details?.let { p -> ProgrammeDialog(state, p) { details = null } }
}

@Composable
private fun ProgrammeList(
    state: AppState, items: List<Programme>?, group: ChannelGroup?, upcoming: List<uk.berrie.tv.data.Upcoming>?,
    showChannel: Boolean, empty: String, onClick: (Programme) -> Unit,
) {
    when {
        items == null -> Text("Loading…", color = Palette.muted, modifier = Modifier.padding(24.dp))
        items.isEmpty() -> Text(empty, color = Palette.muted, modifier = Modifier.padding(24.dp))
        else -> {
            val now = Fmt.now()
            val first = items.indexOfFirst { it.end > now }.coerceAtLeast(0)
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = first)
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(items, key = { it.id }) { p ->
                    val g = group ?: state.groupOf(p.channelId)
                    val planned = Actions.plannedFor(upcoming, g?.ids ?: listOf(p.channelId), p)
                    val onAir = p.start <= now && p.end > now
                    Row(
                        Modifier.fillMaxWidth().clickable { onClick(p) }
                            .background(if (onAir) Palette.surface else androidx.compose.ui.graphics.Color.Transparent)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Column(Modifier.width(if (showChannel) 86.dp else 56.dp)) {
                            Text(if (showChannel) Fmt.dayTime(p.start) else Fmt.time(p.start), color = if (onAir) Palette.cyan else Palette.muted, fontSize = 13.sp)
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(p.title, fontWeight = if (onAir) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                planned?.let { Badge(if (it.state == "recording") "● rec" else "planned", if (it.state == "skipped") Palette.muted else Palette.red) }
                            }
                            if (showChannel) Text(g?.name ?: "", color = Palette.muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChannelPicker(groups: List<ChannelGroup>, onDismiss: () -> Unit, onPick: (ChannelGroup) -> Unit) {
    var q by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Channel") },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth())
                val list = remember(q, groups) { (groups.filter { it.favorite } + groups.filter { !it.favorite }).search(q) }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list, key = { it.key }) { g ->
                        Text((if (g.favorite) "★ " else "") + "${g.number}  ${g.name}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(g) }.padding(vertical = 10.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun ProgrammeDialog(state: AppState, p: Programme, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val serverTz = state.me?.server?.timeZone
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.title) },
        text = {
            Column {
                Text("${g?.name ?: ""}\n${Fmt.day(p.start)} ${Fmt.withServerTime(p.start, serverTz)} – ${Fmt.time(p.end)} (${Fmt.duration(p.end - p.start)})",
                    color = Palette.muted, fontSize = 13.sp)
                if (p.description.isNotBlank()) Text(p.description, modifier = Modifier.padding(top = 8.dp))
                result?.let { Text(it, color = Palette.cyan, modifier = Modifier.padding(top = 10.dp)) }
            }
        },
        confirmButton = {
            Row {
                if (p.start <= now && p.end > now && g != null) TextButton(onClick = { onDismiss(); PlayerActivity.live(ctx, g.key) }) { Text("Watch") }
                if (p.end > now) TextButton(enabled = !busy && result == null, onClick = {
                    busy = true
                    scope.launch { result = Actions.record(state, p); busy = false }
                }) { Text("Record") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
