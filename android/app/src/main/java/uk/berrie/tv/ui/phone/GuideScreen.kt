package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.data.search
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.Badge
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.LocalLook
import uk.berrie.tv.ui.common.selectedFill
import uk.berrie.tv.ui.common.glass
import androidx.compose.ui.draw.clip
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Days 0..6 from today in the phone's time zone: (label, start, end). */
fun guideDays(): List<Triple<String, Double, Double>> {
    val zone = Fmt.zone()
    val today = LocalDate.now(zone)
    val f = DateTimeFormatter.ofPattern("EEE d", uk.berrie.tv.data.I18n.locale())
    return (0..6).map { i ->
        val d = today.plusDays(i.toLong())
        val start = d.atStartOfDay(zone).toEpochSecond().toDouble()
        Triple(if (i == 0) T("Today") else if (i == 1) T("Tomorrow") else f.format(d), start, start + 86400)
    }
}

/** Programmes of all quality variants of a channel, without duplicates. */
fun dedupe(items: List<Programme>): List<Programme> =
    items.distinctBy { "${it.start.toLong()}|${it.title}" }.sortedBy { it.start }

@Composable
fun GuideScreen(state: AppState, initialKey: String?) {
    val groups by state.groups.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    val settings by state.settings.collectAsState()
    // 0 = grid (all channels), 1 = one channel, 2 = search
    var tab by remember(initialKey) { mutableIntStateOf(if (initialKey != null) 1 else if (settings.guideGrid) 0 else 1) }
    var selected by remember(initialKey, groups.isEmpty()) {
        mutableStateOf(initialKey?.let { state.groupByKey(it) } ?: groups.firstOrNull { it.favorite } ?: groups.firstOrNull())
    }
    var day by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<Programme?>(null) }
    var query by remember { mutableStateOf("") }
    val days = remember { guideDays() }

    Column(Modifier.fillMaxSize()) {
        AppBar(T("Guide"))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            listOf(T("Grid"), T("Channel"), T("Search")).forEachIndexed { i, label ->
                SegmentedButton(selected = tab == i, onClick = {
                    tab = i
                    if (i < 2) state.launch { state.sessions.update { it.copy(guideGrid = i == 0) } }
                }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
            }
        }
        if (tab != 2) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(days) { i, d -> FilterChip(selected = day == i, onClick = { day = i }, label = { Text(d.first) }) }
        }
        when (tab) {
            0 -> GuideGrid(state, groups, settings.hiddenGroups, days[day], upcoming) { details = it }
            1 -> ChannelDay(state, groups, selected, days[day], upcoming, onSelect = { selected = it }) { details = it }
            else -> SearchScreen(state, withBar = false)     // one search over everything (GET /search)
        }
    }
    details?.let { p -> ProgrammeSheet(state, p) { details = null } }
}

// --- grid: channels × time (G1) -----------------------------------------------------

private val ChannelColumn = 92.dp
private val RowHeight = 68.dp
private const val DP_PER_MIN = 3.2f

@Composable
private fun GuideGrid(
    state: AppState, groups: List<ChannelGroup>, hidden: Set<String>, day: Triple<String, Double, Double>,
    upcoming: List<Upcoming>?, onProgramme: (Programme) -> Unit,
) {
    val (_, from, to) = day
    val favourites = remember(groups) { groups.filter { it.favorite } }
    val groupNames = remember(groups, hidden) { groups.map { it.group }.distinct().filter { it !in hidden } }
    var filter by remember { mutableStateOf(if (favourites.isNotEmpty()) "★" else "") }
    val rows = remember(groups, hidden, filter) {
        when (filter) {
            "★" -> favourites
            "" -> groups.filter { it.group !in hidden }
            else -> groups.filter { it.group == filter }
        }
    }
    // programmes per channel, fetched in batches as rows scroll into view
    val cache = remember(from) { mutableStateMapOf<String, List<Programme>>() }
    val pending = remember(from) { linkedSetOf<String>() }
    LaunchedEffect(from) {
        while (true) {
            delay(150)
            val batch = pending.take(25)
            if (batch.isEmpty()) continue
            pending.removeAll(batch.toSet())
            val gs = batch.mapNotNull { state.groupByKey(it) }
            val items = state.guard { it.guide(from, to, gs.flatMap { g -> g.ids }) }?.items
            gs.forEach { g -> cache[g.key] = dedupe(items?.filter { it.channelId in g.ids } ?: emptyList()) }
        }
    }

    val hs = rememberScrollState()
    val density = LocalDensity.current
    val now = Fmt.now()
    val totalWidth = ((to - from) / 60 * DP_PER_MIN).dp
    LaunchedEffect(from, hs.maxValue > 0) {
        if (hs.maxValue == 0) return@LaunchedEffect
        // open at the current time of day (also on later days), half an hour back
        val secondsIntoDay = (now - guideDays()[0].second).mod(86400.0)
        val x = with(density) { (((secondsIntoDay - 1800).coerceAtLeast(0.0)) / 60 * DP_PER_MIN).dp.toPx() }
        hs.scrollTo(x.toInt())
    }

    Column(Modifier.fillMaxSize()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (favourites.isNotEmpty()) item { FilterChip(selected = filter == "★", onClick = { filter = "★" }, label = { Text(T("★ Favourites")) }) }
            item { FilterChip(selected = filter == "", onClick = { filter = "" }, label = { Text(T("All")) }) }
            items(groupNames) { n -> FilterChip(selected = filter == n, onClick = { filter = n }, label = { Text(n) }) }
        }
        TimeHeader(hs, from, totalWidth)
        if (rows.isEmpty()) { EmptyState(Icons.Filled.Tv, T("No channels in this selection")); return@Column }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows, key = { it.key }) { g ->
                LaunchedEffect(g.key, from) { if (g.key !in cache) pending.add(g.key) }
                GridRow(state, g, cache[g.key], from, to, now, hs, totalWidth, upcoming, onProgramme)
            }
        }
    }
}

@Composable
private fun TimeHeader(hs: ScrollState, from: Double, totalWidth: androidx.compose.ui.unit.Dp) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Spacer(Modifier.width(ChannelColumn))
        Box(Modifier.weight(1f).horizontalScroll(hs)) {
            Box(Modifier.width(totalWidth).height(24.dp)) {
                for (h in 0 until 24) {
                    Text(Fmt.time(from + h * 3600), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.offset(x = (h * 60 * DP_PER_MIN).dp).padding(start = 4.dp))
                    Text("·", color = MaterialTheme.colorScheme.outline, modifier = Modifier.offset(x = ((h * 60 + 30) * DP_PER_MIN).dp))
                }
            }
        }
    }
}

@Composable
private fun GridRow(
    state: AppState, g: ChannelGroup, items: List<Programme>?, from: Double, to: Double, now: Double, hs: ScrollState,
    totalWidth: androidx.compose.ui.unit.Dp, upcoming: List<Upcoming>?, onProgramme: (Programme) -> Unit,
) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().height(RowHeight)) {
        Column(
            Modifier.width(ChannelColumn).fillMaxHeight().clickable { PlayerActivity.live(ctx, g.key) }.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Logo(g.logo, 30)
            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hs)) {
            Box(Modifier.width(totalWidth).fillMaxHeight()) {
                when {
                    items == null -> Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp))
                    items.isEmpty() -> Text(T("No guide data"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.offset(x = (((now - from).coerceIn(0.0, to - from)) / 60 * DP_PER_MIN).dp).align(Alignment.CenterStart).padding(start = 12.dp))
                    else -> items.forEach { p ->
                        val s = maxOf(p.start, from); val e = minOf(p.end, to)
                        if (e <= s) return@forEach
                        val onAir = p.start <= now && p.end > now
                        val planned = Actions.plannedFor(upcoming, g.ids, p)
                        Surface(
                            onClick = { onProgramme(p) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (onAir) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            contentColor = if (onAir) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.offset(x = ((s - from) / 60 * DP_PER_MIN).dp)
                                .width((((e - s) / 60 * DP_PER_MIN).dp - 3.dp).coerceAtLeast(4.dp))
                                .fillMaxHeight().padding(vertical = 4.dp)
                                .let { if (onAir) it else it.glass(RoundedCornerShape(10.dp)) },
                        ) {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (planned != null) Box(Modifier.padding(end = 4.dp).size(7.dp).background(if (planned.state == "skipped") Tone.muted else Tone.live, CircleShape))
                                    Text(p.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("${Fmt.time(p.start)}–${Fmt.time(p.end)}", style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                    color = if (onAir) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (now in from..to) Box(Modifier.offset(x = ((now - from) / 60 * DP_PER_MIN).dp).width(2.dp).fillMaxHeight().background(Tone.live))
            }
        }
    }
}

// --- one channel, one day ---------------------------------------------------------------

@Composable
private fun ChannelDay(
    state: AppState, groups: List<ChannelGroup>, selected: ChannelGroup?, day: Triple<String, Double, Double>,
    upcoming: List<Upcoming>?, onSelect: (ChannelGroup) -> Unit, onProgramme: (Programme) -> Unit,
) {
    var programmes by remember { mutableStateOf<List<Programme>?>(null) }
    var pick by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    LaunchedEffect(selected?.key, day.second) {
        val g = selected ?: return@LaunchedEffect
        programmes = null
        programmes = state.guard { it.guide(day.second, day.third, g.ids) }?.items?.let(::dedupe) ?: emptyList()
    }
    Column {
        ListItem(
            headlineContent = { Text(selected?.name ?: T("Choose a channel"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(T("Tap to choose another channel")) },
            leadingContent = { selected?.let { Logo(it.logo) } },
            trailingContent = { selected?.let { g -> FilledTonalButton(onClick = { PlayerActivity.live(ctx, g.key) }, colors = tonalColors()) { Text(T("Watch")) } } },
            modifier = Modifier.clickable { pick = true },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        ProgrammeList(state, programmes, selected, upcoming, showChannel = false, empty = T("No guide data for this day"), onClick = onProgramme)
    }
    if (pick) ChannelPicker(groups, onDismiss = { pick = false }) { onSelect(it); pick = false }
}

@Composable
private fun SearchGuide(state: AppState, query: String, onQuery: (String) -> Unit, upcoming: List<Upcoming>?, onProgramme: (Programme) -> Unit) {
    var results by remember { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = null; return@LaunchedEffect }
        delay(400)
        results = state.guard { it.search(query.trim()) }?.items ?: emptyList()
    }
    Column {
        SearchField(query, onQuery, "PSV, Formule 1, Champions League…", Modifier.padding(16.dp))
        if (query.trim().length < 2) EmptyState(Icons.Filled.CalendarMonth, T("Search the coming 7 days of the guide"))
        else ProgrammeList(state, results, null, upcoming, showChannel = true, empty = T("Nothing found in the coming 7 days"), onClick = onProgramme)
    }
}

@Composable
private fun ProgrammeList(
    state: AppState, items: List<Programme>?, group: ChannelGroup?, upcoming: List<Upcoming>?,
    showChannel: Boolean, empty: String, onClick: (Programme) -> Unit,
) {
    when {
        items == null -> EmptyState(Icons.Filled.CalendarMonth, T("Loading…"))
        items.isEmpty() -> EmptyState(Icons.Filled.SearchOff, empty)
        else -> {
            val now = Fmt.now()
            val first = items.indexOfFirst { it.end > now }.coerceAtLeast(0)
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = first)
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(items, key = { it.id }) { p ->
                    val g = group ?: state.groupOf(p.channelId)
                    val planned = Actions.plannedFor(upcoming, g?.ids ?: listOf(p.channelId), p)
                    val onAir = p.start <= now && p.end > now
                    ListItem(
                        modifier = Modifier.padding(horizontal = 8.dp).selectedFill(onAir, 18.dp).clip(RoundedCornerShape(18.dp)).clickable { onClick(p) },
                        // on air: the selected red, with white text
                        colors = if (onAir) ListItemDefaults.colors(
                            containerColor = Color.Transparent,
                            headlineColor = LocalLook.current.onSelected, supportingColor = LocalLook.current.onSelected.copy(alpha = 0.85f),
                        ) else ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Text(if (showChannel) Fmt.dayTime(p.start) else Fmt.time(p.start), style = MaterialTheme.typography.labelLarge,
                                color = if (onAir) LocalLook.current.onSelected else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(if (showChannel) 92.dp else 48.dp))
                        },
                        headlineContent = {
                            Text(p.title, fontWeight = if (onAir) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = if (showChannel) { { Text(g?.name ?: "") } } else null,
                        trailingContent = planned?.let {
                            { Badge(if (it.state == "recording") T("● rec") else if (it.state == "skipped") T("skipped") else T("planned"), if (it.state == "skipped") Tone.muted else Tone.live) }
                        },
                    )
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
        title = { Text(T("Channel")) },
        text = {
            Column {
                SearchField(q, { q = it }, T("Search"))
                val list = remember(q, groups) { (groups.filter { it.favorite } + groups.filter { !it.favorite }).search(q) }
                LazyColumn(Modifier.heightIn(max = 420.dp).padding(top = 8.dp)) {
                    items(list, key = { it.key }) { g ->
                        ListItem(
                            headlineContent = { Text((if (g.favorite) "★ " else "") + uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Logo(g.logo, 32) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onPick(g) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

/** Programme details (G3) with Watch, Record and Remind me (G4, G5). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProgrammeSheet(state: AppState, p: Programme, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    val reminders by state.reminders.collectAsState()
    val reminded = reminders.any { it.programmeId == p.id }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val serverTz = state.me?.server?.timeZone
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Text(p.title, style = MaterialTheme.typography.headlineSmall)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                g?.let { Logo(it.logo, 28); Spacer(Modifier.width(8.dp)) }
                Text(
                    "${g?.name ?: ""}\n${Fmt.day(p.start)} ${Fmt.withServerTime(p.start, serverTz)} – ${Fmt.time(p.end)} · ${Fmt.duration(p.end - p.start)}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp))
            result?.let {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 16.dp).fillMaxWidth()) {
                    Text(it, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 20.dp, bottom = 32.dp)) {
                if (p.start <= now && p.end > now && g != null) Button(onClick = { onDismiss(); PlayerActivity.live(ctx, g.key) }) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(T("Watch"))
                }
                if (p.end > now) FilledTonalButton(enabled = !busy && result == null, colors = tonalColors(), onClick = {
                    busy = true
                    scope.launch { result = Actions.record(state, p); busy = false }
                }) { Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(18.dp), tint = Tone.live); Spacer(Modifier.width(6.dp)); Text(T("Record")) }
                if (p.start > now + 60 && g != null) OutlinedButton(onClick = { scope.launch { result = state.toggleReminder(p) } }) {
                    Icon(if (reminded) Icons.Filled.NotificationsActive else Icons.Filled.Notifications, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text(if (reminded) T("Reminder on") else T("Remind me"))
                }
            }
        }
    }
}
