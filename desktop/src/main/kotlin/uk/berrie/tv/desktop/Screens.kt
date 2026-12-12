@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.ChannelTab
import uk.berrie.tv.data.Section
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.data.NowNext
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.data.Viewer
import uk.berrie.tv.data.search
import uk.berrie.tv.ui.common.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// --- shared pieces -------------------------------------------------------------------------

@Composable
fun TopBar(title: String, actions: @Composable () -> Unit = {}) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().background(look.glass).edgeLine(look.glassEdge, right = false).padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        actions()
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
fun SearchField(query: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    TextField(
        value = query, onValueChange = onChange, singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, T("Clear")) } },
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.glass(RoundedCornerShape(28.dp)),
    )
}

@Composable
fun SectionTitle(title: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        trailing?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun Logo(url: String, size: Dp = 40.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) AsyncImage(url, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
    }
}

@Composable
fun Empty(icon: ImageVector, text: String) {
    Column(Modifier.fillMaxWidth().padding(64.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun progressOf(nn: NowNext?): Float = nn?.now?.let { ((Fmt.now() - it.start) / (it.end - it.start)).toFloat().coerceIn(0f, 1f) } ?: 0f

@Composable
fun Progress(f: Float, modifier: Modifier = Modifier) =
    LinearProgressIndicator(progress = { f }, modifier = modifier.fillMaxWidth().height(4.dp), drawStopIndicator = {}, gapSize = 0.dp,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)

@Composable
fun statusText(s: StreamStatus): Pair<Color, String> = when {
    s.state == "recording" && s.recording != null -> Tone.live to T("Recording %s until %s", s.recording!!.title, Fmt.time(s.recording!!.end))
    s.state == "recording" -> Tone.live to T("Stream in use by the recorder")
    s.state == "watching" -> Tone.warn to (T("Watching") + (s.streams.firstOrNull { it.kind == "viewer" }?.let { " ${it.channel}" } ?: ""))
    s.startingSoon && s.nextRecording != null -> Tone.warn to T("Recording %s starts at %s", s.nextRecording!!.title, Fmt.time(s.nextRecording!!.start))
    else -> Tone.ok to (T("Stream free") + (s.nextRecording?.let { T(" · next recording ") + Fmt.dayTime(it.start) } ?: ""))
}

// --- login --------------------------------------------------------------------------------------

private val SERVERS = listOf("https://tv.berrie.uk" to "Pi (tv.berrie.uk)", "https://tv2.berrie.uk" to "srv01 (tv2.berrie.uk)")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoginScreen(state: DesktopState) {
    var server by remember { mutableStateOf(state.settings.server.ifBlank { SERVERS.first().first }) }
    var email by remember { mutableStateOf(state.settings.email) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var choose by remember { mutableStateOf<List<Viewer>>(emptyList()) }
    val scope = rememberCoroutineScope()
    fun submit(viewerId: Long? = null) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            val e = state.login(server, email, password, viewerId)
            busy = false
            when {
                e == null -> Unit
                e.code == "CHOOSE_VIEWER" -> choose = e.viewers
                else -> error = e.message
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(484.dp).glass(RoundedCornerShape(28.dp), strong = true).padding(32.dp)) {
            if (!ThemeCrest(state.theme, 64.dp))
            Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.LiveTv, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(34.dp))
            }
            BrandTitle(MaterialTheme.typography.displaySmall, Modifier.padding(top = 16.dp))
            Text(T("Sign in with your Berrie TV account"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            if (choose.isNotEmpty()) {
                Text(T("Which viewer does this computer watch as?"), style = MaterialTheme.typography.titleMedium)
                choose.forEach { v -> Button(onClick = { submit(v.id) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), enabled = !busy) { Text(v.name) } }
                TextButton(onClick = { choose = emptyList() }) { Text(T("Back")) }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    SERVERS.forEach { (url, label) -> Pill(server == url, { server = url }) { Text(label) } }
                }
                OutlinedTextField(server, { server = it }, label = { Text(T("Server address")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(email, { email = it }, label = { Text(T("Email")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, label = { Text(T("Password")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { submit() }))
                Button(onClick = { submit() }, enabled = !busy && email.isNotBlank() && password.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(T("Sign in"))
                }
                Text(T("The Pi and srv01 each have their own accounts and recordings."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
        }
    }
}

// --- live --------------------------------------------------------------------------------------------

/** The group tabs of Live TV (★ Favourites, then the groups), scrolled so the chosen one shows. */
@Composable
fun ChannelTabsRow(tabs: List<ChannelTab>, chosen: String?, onChoose: (String) -> Unit, modifier: Modifier = Modifier) {
    val rowState = rememberLazyListState()
    LaunchedEffect(chosen, tabs.size) {
        val i = tabs.indexOfFirst { it.key == chosen }
        if (i >= 0) rowState.animateScrollToItem(i)
    }
    LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp), modifier = modifier) {
        items(tabs, key = { it.key }) { t -> Pill(t.key == chosen, { onChoose(t.key) }) { Text(t.label, maxLines = 1) } }
    }
}

/** One channel in a list: number, logo, name, what is on now. */
@Composable
fun ChannelRow(state: DesktopState, g: ChannelGroup, playing: Boolean = false, onMenu: ((ChannelGroup) -> Unit)? = null,
               /** Split screen open: can this channel play now (its server's streams); not: dimmed, the reason, [onBlocked]. */
               avail: uk.berrie.tv.data.Playable? = null, onBlocked: ((String) -> Unit)? = null) {
    val nn = state.nowFor(g)
    val blocked = avail != null && !avail.ok && !playing
    ListItem(
        modifier = Modifier.tappable(RoundedCornerShape(12.dp)) { if (blocked) onBlocked?.invoke(avail!!.reason) else state.playLive(g) }
            .then(if (blocked) Modifier.alpha(.45f) else Modifier)
            .then(if (onMenu != null) Modifier.onRightClick { onMenu(g) } else Modifier)
            .then(if (playing) Modifier.background(SelectedBrush, RoundedCornerShape(12.dp)) else Modifier),
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${g.number}", style = MaterialTheme.typography.labelMedium, color = if (playing) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(36.dp))
                Logo(g.logo)
            }
        },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                uk.berrie.tv.ui.common.SourceBadge(avail?.badge ?: uk.berrie.tv.data.SourceLogic.rowBadge(g), Modifier.padding(end = 6.dp))
                Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (g.favorite) Icon(Icons.Filled.Star, T("Favourite"), tint = Tone.warn, modifier = Modifier.padding(start = 6.dp).size(16.dp))
                if (avail?.avail == uk.berrie.tv.data.Avail.FREE) Text("  ● " + T("Free"), color = Color(0xFF4CAF50), style = MaterialTheme.typography.labelSmall)
            }
        },
        supportingContent = if (blocked) ({ Text(avail!!.reason, color = Color(0xFFFFB74D), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            else nn?.now?.let { now -> { Column { Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Progress(progressOf(nn), Modifier.padding(top = 6.dp).widthIn(max = 480.dp)) } } },
        trailingContent = onMenu?.let { menu -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (g.variants.size > 1) Text(g.variants.joinToString(" ") { it.quality.ifBlank { "SD" } }, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = { menu(g) }) { Icon(Icons.Filled.MoreVert, T("More")) }
            }
        } },
        colors = if (playing) ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = Color.White, supportingColor = Color.White.copy(alpha = 0.85f))
            else ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveScreen(state: DesktopState, openGuide: (ChannelGroup) -> Unit) {
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<ChannelGroup?>(null) }
    var statusInfo by remember { mutableStateOf(false) }
    val groups = state.groups
    val tabs = remember(groups, state.watch, state.settings.hiddenGroups) { state.channelTabs() }
    val chosen = Tabs.pick(tabs, state.settings.liveTab)
    val tab = tabs.firstOrNull { it.key == chosen }
    // searching: every group (also hidden ones), each under its heading
    val found = remember(groups, query) { if (query.isBlank()) emptyList() else groups.search(query).groupBy { it.group }.map { (n, l) -> Section(n, l) } }
    val sections = if (query.isNotBlank()) found else tab?.sections ?: emptyList()
    val headings = query.isNotBlank() || sections.size > 1
    val listState = rememberLazyListState()
    LaunchedEffect(chosen) { listState.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Live TV")) { SearchField(query, { query = it }, "Search channel, number or group", Modifier.width(360.dp)) }
        val (color, text) = statusText(state.status)
        Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).tappable(RoundedCornerShape(16.dp)) { statusInfo = true }.glass(RoundedCornerShape(16.dp))) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(color, CircleShape))
                Text(text, modifier = Modifier.padding(start = 12.dp), fontWeight = FontWeight.Medium)
            }
        }
        if (groups.isEmpty()) { Empty(Icons.Filled.LiveTv, T("Loading channels…")); return@Column }
        if (query.isBlank()) ChannelTabsRow(tabs, chosen, { state.chooseLiveTab(it) }, Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 32.dp, bottom = 24.dp)) {
                if (sections.isEmpty()) item { Empty(Icons.Filled.SearchOff, T("No channels")) }
                sections.forEach { sec ->
                    if (headings) stickyHeader(key = "h${sec.title}") {
                        // opaque enough that the rows scrolling under it stay out of the way; a little of the aurora shows
                        Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background.copy(alpha = 0.86f), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp)) {
                            SectionTitle(sec.title, "${sec.items.size}")
                        }
                    }
                    items(sec.items, key = { "${sec.title}|${it.key}" }) { g -> ChannelRow(state, g, onMenu = { menu = it }) }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 8.dp))
        }
    }
    menu?.let { g ->
        val nn = state.nowFor(g)
        AlertDialog(
            onDismissRequest = { menu = null },
            icon = { Logo(g.logo, 48.dp) },
            title = { Text(g.name) },
            text = {
                Column {
                    nn?.now?.let { Text(T("Now: %s · until %s", it.title, Fmt.time(it.end)), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (g.variants.size > 1) {
                        Text(T("Play in quality"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            g.variants.forEach { v -> FilledTonalButton(onClick = { menu = null; state.playLive(g, v) }) { Text(v.quality.ifBlank { "SD" }) } }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                        OutlinedButton(onClick = { state.toggleFavorite(g); menu = null }) {
                            Icon(if (g.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, null, Modifier.size(18.dp))
                            Text(if (g.favorite) "  " + T("Remove favourite") else "  " + T("Favourite"))
                        }
                        OutlinedButton(onClick = { menu = null; openGuide(g) }) { Text(T("Guide")) }
                        OutlinedButton(onClick = { menu = null; state.recordNow(g) }) {
                            Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(18.dp), tint = Tone.live); Text("  " + T("Record now"))
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { menu = null; state.playLive(g) }) { Text(T("Watch")) } },
            dismissButton = { TextButton(onClick = { menu = null }) { Text(T("Close")) } },
        )
    }
    if (statusInfo) {
        val s = state.status
        AlertDialog(
            onDismissRequest = { statusInfo = false },
            title = { Text(T("Stream status")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(statusText(s).second)
                    s.streams.forEach { x -> Text("• " + if (x.kind == "recorder") T("Recorder: %s since %s", x.channel, Fmt.time(x.since)) else T("Viewer: %s since %s", x.channel, Fmt.time(x.since)), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(T("The provider allows one stream at a time. A recording on the channel being watched shares it; another channel stops the viewer."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { s.recording?.let { r -> TextButton(onClick = { statusInfo = false; state.playRecordingLive(r.id, r.title) }) { Text(T("Watch the recording")) } } },
            dismissButton = { TextButton(onClick = { statusInfo = false }) { Text(T("Close")) } },
        )
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.onRightClick(action: () -> Unit) = this.onPointerEvent(PointerEventType.Press) { e ->
    if (e.buttons.isSecondaryPressed) action()
}

// --- guide -----------------------------------------------------------------------------------------------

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

fun dedupe(items: List<Programme>) = items.distinctBy { "${it.start.toLong()}|${it.title}" }.sortedBy { it.start }

@Composable
fun GuideScreen(state: DesktopState, initial: ChannelGroup?) {
    var tab by remember(initial) { mutableIntStateOf(if (initial != null) 1 else 0) }
    var day by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<Programme?>(null) }
    var selected by remember(initial) { mutableStateOf(initial) }
    val days = remember { guideDays() }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Guide")) {
            Segmented(listOf(T("Grid"), T("Channel")), tab, { tab = it })
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(days.size) { i -> Pill(day == i, { day = i }) { Text(days[i].first) } }
        }
        when (tab) {
            0 -> GuideGrid(state, days[day]) { details = it }
            else -> ChannelDay(state, selected ?: state.groups.firstOrNull { it.favorite } ?: state.groups.firstOrNull(), days[day], { selected = it }) { details = it }
        }
    }
    details?.let { p -> ProgrammeDialog(state, p) { details = null } }
}

private const val DP_PER_MIN = 4f

@Composable
private fun GuideGrid(state: DesktopState, day: Triple<String, Double, Double>, onProgramme: (Programme) -> Unit) {
    val (_, from, to) = day
    val favourites = state.groups.filter { it.favorite }
    var filter by remember { mutableStateOf(if (favourites.isNotEmpty()) "★" else "") }
    val names = remember(state.groups, state.settings.hiddenGroups) { state.visibleGroups().map { it.group }.distinct() }
    val rows = when (filter) { "★" -> favourites; "" -> state.visibleGroups(); else -> state.groups.filter { it.group == filter } }
    val cache = remember(from) { mutableStateMapOf<String, List<Programme>>() }
    val pending = remember(from) { linkedSetOf<String>() }
    LaunchedEffect(from) {
        while (true) {
            delay(150)
            val batch = pending.take(25)
            if (batch.isEmpty()) continue
            pending.removeAll(batch.toSet())
            val gs = batch.mapNotNull { k -> state.groups.firstOrNull { it.key == k } }
            val items = state.guard { it.guide(from, to, gs.flatMap { g -> g.ids }) }?.items
            gs.forEach { g -> cache[g.key] = dedupe(items?.filter { it.channelId in g.ids } ?: emptyList()) }
        }
    }
    val hs = rememberScrollState()
    val density = LocalDensity.current
    val now = Fmt.now()
    LaunchedEffect(from, hs.maxValue > 0) {
        if (hs.maxValue == 0) return@LaunchedEffect
        val secs = (now - guideDays()[0].second).mod(86400.0)
        hs.scrollTo(with(density) { (((secs - 1800).coerceAtLeast(0.0)) / 60 * DP_PER_MIN).dp.toPx() }.toInt())
    }
    val total = ((to - from) / 60 * DP_PER_MIN).dp
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp), modifier = Modifier.padding(vertical = 2.dp)) {
            if (favourites.isNotEmpty()) item { Pill(filter == "★", { filter = "★" }) { Text(T("★ Favourites")) } }
            item { Pill(filter == "", { filter = "" }) { Text(T("All")) } }
            items(names) { n -> Pill(filter == n, { filter = n }) { Text(n) } }
        }
        Box(Modifier.fillMaxSize().padding(bottom = 16.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))) {
            Column {
                Row(Modifier.fillMaxWidth().height(28.dp)) {
                    Spacer(Modifier.width(170.dp))
                    Box(Modifier.weight(1f).horizontalScroll(hs)) {
                        Box(Modifier.width(total).fillMaxHeight()) {
                            for (h in 0 until 24) Text(Fmt.time(from + h * 3600), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.offset(x = (h * 60 * DP_PER_MIN).dp + 6.dp, y = 6.dp))
                        }
                    }
                }
                val ls = rememberLazyListState()
                Box(Modifier.weight(1f)) {
                    LazyColumn(state = ls, modifier = Modifier.fillMaxSize()) {
                        items(rows, key = { it.key }) { g ->
                            LaunchedEffect(g.key, from) { if (g.key !in cache) pending.add(g.key) }
                            Row(Modifier.fillMaxWidth().height(64.dp)) {
                                Row(Modifier.width(170.dp).fillMaxHeight().clickable { state.playLive(g) }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Logo(g.logo, 32.dp)
                                    Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                                }
                                Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hs)) {
                                    Box(Modifier.width(total).fillMaxHeight()) {
                                        val items = cache[g.key]
                                        items?.forEach { p ->
                                            val s = maxOf(p.start, from); val e = minOf(p.end, to)
                                            if (e > s) {
                                                val onAir = p.start <= now && p.end > now
                                                val planned = state.upcoming?.any { u -> u.start != null && (u.channelId == null || u.channelId in g.ids) && u.start!! < p.end && (u.end ?: (u.start!! + 3600)) > p.start } == true
                                                Surface(
                                                    onClick = { onProgramme(p) }, shape = RoundedCornerShape(10.dp),
                                                    color = if (onAir) MaterialTheme.colorScheme.primaryContainer else LocalLook.current.glass,
                                                    contentColor = if (onAir) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                                    border = if (onAir) null else BorderStroke(1.dp, LocalLook.current.glassEdge),
                                                    modifier = Modifier.offset(x = ((s - from) / 60 * DP_PER_MIN).dp).width((((e - s) / 60 * DP_PER_MIN).dp - 3.dp).coerceAtLeast(4.dp)).fillMaxHeight().padding(vertical = 4.dp),
                                                ) {
                                                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            if (planned) Box(Modifier.padding(end = 4.dp).size(7.dp).background(Tone.live, CircleShape))
                                                            Text(p.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        }
                                                        Text("${Fmt.time(p.start)}–${Fmt.time(p.end)}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                                    }
                                                }
                                            }
                                        }
                                        if (now in from..to) Box(Modifier.offset(x = ((now - from) / 60 * DP_PER_MIN).dp).width(2.dp).fillMaxHeight().background(Tone.live))
                                    }
                                }
                            }
                        }
                    }
                    VerticalScrollbar(rememberScrollbarAdapter(ls), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
                HorizontalScrollbar(rememberScrollbarAdapter(hs), Modifier.fillMaxWidth().padding(start = 170.dp))
            }
        }
    }
}

@Composable
private fun ChannelDay(state: DesktopState, g: ChannelGroup?, day: Triple<String, Double, Double>, onSelect: (ChannelGroup) -> Unit, onProgramme: (Programme) -> Unit) {
    var items by remember { mutableStateOf<List<Programme>?>(null) }
    var pick by remember { mutableStateOf(false) }
    LaunchedEffect(g?.key, day.second) {
        if (g == null) return@LaunchedEffect
        items = null
        items = state.guard { it.guide(day.second, day.third, g.ids) }?.items?.let(::dedupe) ?: emptyList()
    }
    Column(Modifier.padding(horizontal = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            OutlinedButton(onClick = { pick = true }) { g?.let { Logo(it.logo, 24.dp) }; Text("  " + (g?.name ?: T("Choose a channel"))) }
            Spacer(Modifier.width(8.dp))
            g?.let { FilledTonalButton(onClick = { state.playLive(it) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Watch")) } }
        }
        ProgrammeList(state, items, g, false, onProgramme)
    }
    if (pick) ChannelPicker(state.groups, { pick = false }) { onSelect(it); pick = false }
}

@Composable
private fun ProgrammeList(state: DesktopState, items: List<Programme>?, group: ChannelGroup?, showChannel: Boolean, onClick: (Programme) -> Unit) {
    when {
        items == null -> Empty(Icons.Filled.CalendarMonth, T("Loading…"))
        items.isEmpty() -> Empty(Icons.Filled.SearchOff, T("Nothing here"))
        else -> {
            val now = Fmt.now()
            val ls = rememberLazyListState(initialFirstVisibleItemIndex = items.indexOfFirst { it.end > now }.coerceAtLeast(0))
            LazyColumn(state = ls) {
                items(items, key = { it.id }) { p ->
                    val g = group ?: state.groupOf(p.channelId)
                    val onAir = p.start <= now && p.end > now
                    // on air: the red "active" gradient, like .prog.onair on the TV
                    ListItem(
                        modifier = Modifier.padding(vertical = 2.dp).tappable(RoundedCornerShape(12.dp)) { onClick(p) }
                            .then(if (onAir) Modifier.background(SelectedBrush) else Modifier),
                        colors = if (onAir) ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = Color.White, supportingColor = Color.White.copy(alpha = 0.85f))
                            else ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { Text(if (showChannel) Fmt.dayTime(p.start) else Fmt.time(p.start), style = MaterialTheme.typography.labelLarge,
                            color = if (onAir) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(if (showChannel) 130.dp else 52.dp)) },
                        headlineContent = { Text(p.title, fontWeight = if (onAir) FontWeight.SemiBold else FontWeight.Normal) },
                        supportingContent = if (showChannel) { { Text(g?.name ?: "") } } else null,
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
        onDismissRequest = onDismiss, title = { Text(T("Channel")) },
        text = {
            Column {
                SearchField(q, { q = it }, T("Search"), Modifier.fillMaxWidth())
                val list = remember(q, groups) { (groups.filter { it.favorite } + groups.filter { !it.favorite }).search(q) }
                LazyColumn(Modifier.heightIn(max = 440.dp).padding(top = 8.dp)) {
                    items(list, key = { it.key }) { g ->
                        ListItem(headlineContent = { Text((if (g.favorite) "★ " else "") + uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name)) }, leadingContent = { Logo(g.logo, 32.dp) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable { onPick(g) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

@Composable
fun ProgrammeDialog(state: DesktopState, p: Programme, onDismiss: () -> Unit) {
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.title) },
        text = {
            Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    g?.let { Logo(it.logo, 28.dp); Spacer(Modifier.width(8.dp)) }
                    Text("${g?.name ?: ""} · ${Fmt.day(p.start)} ${Fmt.time(p.start)}–${Fmt.time(p.end)} · ${Fmt.duration(p.end - p.start)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (p.description.isNotBlank()) Text(p.description, modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemindButton(state, p, g?.name ?: "")
                if (p.end > now) FilledTonalButton(onClick = { onDismiss(); state.record(p) }) {
                    Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(18.dp), tint = Tone.live); Text("  " + T("Record"))
                }
                if (p.start <= now && p.end > now && g != null) Button(onClick = { onDismiss(); state.playLive(g) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Watch")) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

// --- recordings --------------------------------------------------------------------------------------------

private val F1 = Regex("""\b(F1|Formule 1|Formula 1|Grand Prix|GP)\b""", RegexOption.IGNORE_CASE)
private val FOOTBALL = Regex("""(Eredivisie|Champions League|Europa League|Conference League|KNVB|Süper Lig|Premier League|Bundesliga|Serie A|UEFA|\w+ [-–] \w+)""", RegexOption.IGNORE_CASE)
private fun kindOf(r: Recording) = when {
    F1.containsMatchIn(r.title) -> "F1"
    r.markers.any { it.label.contains("helft") || it.label.contains("Aftrap") } || FOOTBALL.containsMatchIn(r.title) -> "Football"
    else -> "Other"
}

@Composable
fun RecordingsScreen(state: DesktopState) {
    var tab by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // library + upcoming every time Recordings opens, and every minute while it is open
    LaunchedEffect(Unit) { while (true) { state.refreshLibrary(); state.refreshUpcoming(); delay(60_000) } }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Recordings")) { IconButton(onClick = { scope.launch { state.refreshLibrary(); state.refreshUpcoming() } }) { Icon(Icons.Filled.Refresh, T("Refresh")) } }
        Segmented(listOf(T("Library"), T("Upcoming")), tab, { tab = it }, Modifier.padding(horizontal = 24.dp))
        if (tab == 0) Library(state) else UpcomingList(state)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Library(state: DesktopState) {
    var kind by remember { mutableStateOf("All") }
    var open by remember { mutableStateOf<Recording?>(null) }
    val library = state.library
    if (library == null) { Empty(Icons.Filled.VideoLibrary, T("Loading…")); return }
    val list = library.filter { kind == "All" || (kind == "Not watched" && !it.watched) || kindOf(it) == kind }
    val resume = library.filter { it.resumeAt != null }.sortedByDescending { it.progress?.updatedAt ?: 0.0 }.take(8)
    LazyVerticalGrid(GridCells.Adaptive(330.dp), contentPadding = PaddingValues(24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (resume.isNotEmpty()) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { SectionTitle(T("Continue watching")) }
            items(resume, key = { "r${it.id}" }) { r ->
                Box(Modifier.tappable(RoundedCornerShape(16.dp)) { state.playRecording(r, resume = true) }.glass(RoundedCornerShape(16.dp))) {
                    Column(Modifier.padding(16.dp)) {
                        Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(T("%s of %s", Fmt.duration(r.resumeAt ?: 0.0), Fmt.duration(r.durationS)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Progress(((r.resumeAt ?: 0.0) / r.durationS.coerceAtLeast(1.0)).toFloat(), Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                listOf("All", "Not watched", "Football", "F1", "Other").forEach { k -> Pill(kind == k, { kind = k }) { Text(T(k)) } }
            }
        }
        if (list.isEmpty()) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Empty(Icons.Filled.VideoLibrary, T("No recordings here")) }
        items(list, key = { it.id }) { r ->
            Box(Modifier.tappable(RoundedCornerShape(16.dp)) { open = r }.glass(RoundedCornerShape(16.dp))) {
                Column(Modifier.padding(16.dp)) {
                    Row {
                        Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (r.watched) Icon(Icons.Filled.CheckCircle, T("Watched"), tint = Tone.ok, modifier = Modifier.size(20.dp))
                    }
                    Text("${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)} · ${r.channel}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    if (r.badges.isNotEmpty() || r.markers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                        r.badges.forEach { Badge(if (it == "channel_switched") T("switched channel") else it, badgeColor(it)) }
                        r.markers.forEach { Badge("▶ ${it.label}", MaterialTheme.colorScheme.primary) }
                    }
                    r.resumeAt?.let { Progress((it / r.durationS.coerceAtLeast(1.0)).toFloat(), Modifier.padding(top = 10.dp)) }
                }
            }
        }
    }
    open?.let { r -> RecordingDialog(state, r) { open = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingDialog(state: DesktopState, r: Recording, onDismiss: () -> Unit) {
    val playable = state.orderedSources(r).isNotEmpty()
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(r.source), r.title)) },
        text = {
            Column(Modifier.widthIn(max = 600.dp)) {
                Text("${r.channel} · ${Fmt.dayTime(r.start)}–${Fmt.time(r.end)} · ${Fmt.duration(r.durationS)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!playable) Text(T("Only at home: this copy is on srv01, which is not reachable from here."), color = Tone.warn, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                    r.resumeAt?.let { pos -> Button(enabled = playable, onClick = { onDismiss(); state.playRecording(r, resume = true) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Resume at %s", Fmt.duration(pos))) } }
                    if (r.resumeAt == null) Button(enabled = playable, onClick = { onDismiss(); state.playRecording(r) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Play")) }
                    else OutlinedButton(enabled = playable, onClick = { onDismiss(); state.playRecording(r) }) { Text(T("From the start")) }
                    r.markers.forEach { m -> FilledTonalButton(enabled = playable, onClick = { onDismiss(); state.playRecording(r, m.byte, m.at - r.start) }) { Text("▶ ${m.label}") } }
                }
                if (r.note.isNotBlank()) Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
        dismissButton = {
            Row {
                TextButton(onClick = { state.setWatched(r, !r.watched); onDismiss() }) { Text(if (r.watched) T("Mark as not watched") else T("Mark as watched")) }
                if (r.sources.any { uk.berrie.tv.data.SourceLogic.onServer(it.where) }) TextButton(onClick = { confirmDelete = true }) { Text(T("Delete"), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, title = { Text(T("Delete recording?")) },
        text = { Text(T("“%s” is deleted from the server. A copy on srv01 (home) stays.", r.title)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDismiss(); state.delete(r) }) { Text(T("Delete"), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(T("Keep")) } },
    )
}

fun stateText(u: Upcoming) = when (u.state) {
    "recording" -> T("Recording now"); "waiting" -> T("Waiting for the stream"); "cancelling" -> T("Stopping…")
    "conflict" -> T("Not recorded (conflict)"); "skipped" -> T("Skipped"); "planned" -> T("Will be planned"); else -> T("Scheduled")
}

@Composable
private fun UpcomingList(state: DesktopState) {
    val list = state.upcoming
    var cancelItem by remember { mutableStateOf<Upcoming?>(null) }
    if (list == null) { Empty(Icons.Filled.CalendarMonth, T("Loading…")); return }
    if (list.isEmpty()) { Empty(Icons.Filled.CalendarMonth, T("Nothing planned")); return }
    val byDay = list.groupBy { u -> u.start?.let { Instant.ofEpochSecond(it.toLong()).atZone(Fmt.zone()).toLocalDate() } }
    LazyColumn(contentPadding = PaddingValues(24.dp)) {
        byDay.forEach { (_, items) ->
            item { SectionTitle(items.first().start?.let { Fmt.dayTime(it).substringBeforeLast(' ') } ?: T("Later"), "${items.size}") }
            items(items, key = { "${it.kind}_${it.id}_${it.rule?.key}_${it.start}" }) { u ->
                val color = badgeColor(u.state)
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))) {
                    Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                        Box(Modifier.width(6.dp).fillMaxHeight().background(color))
                        Column(Modifier.padding(16.dp).weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Badge(stateText(u), color)
                                u.badges.forEach { Badge(it, badgeColor(it)) }
                                if (state.isManager && u.viewer.isNotBlank()) Text(u.viewer, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.recordingBadge(u.source), u.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                            Text("${u.start?.let { Fmt.time(it) } ?: ""}–${u.end?.let { Fmt.time(it) } ?: ""} · ${u.channel}" + (u.rule?.let { T(" · auto-record: ") + it.name } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (u.note.isNotBlank() && u.state != "scheduled") Text(u.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(Modifier.align(Alignment.CenterVertically).padding(end = 8.dp)) {
                            if (u.state == "recording" && u.id != null) {
                                TextButton(onClick = { state.playRecordingLive(u.id!!, u.title, fromStart = true) }) { Text(T("From the start")) }
                                TextButton(onClick = { state.playRecordingLive(u.id!!, u.title) }) { Text(T("Watch live")) }
                            }
                            if (u.kind == "autorecord" && u.rule != null) {
                                if (u.state == "skipped") TextButton(onClick = { state.skip(u, undo = true) }) { Text(T("Un-skip")) }
                                else TextButton(onClick = { state.skip(u, undo = false) }) { Text(T("Skip")) }
                            }
                            if (u.canCancel) TextButton(onClick = { cancelItem = u }) { Text(if (u.state == "recording") T("Stop") else T("Cancel"), color = MaterialTheme.colorScheme.error) }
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
            text = { Text("“${u.title}”" + (if (u.state == "recording") " " + T("is stopped and the part recorded so far is deleted.") else " " + T("is removed.")) + (if (u.rule != null) " " + T("Auto-record will not add it again.") else "")) },
            confirmButton = { TextButton(onClick = { cancelItem = null; state.cancel(u) }) { Text(T("Yes, cancel"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { cancelItem = null }) { Text(T("No")) } },
        )
    }
}

// --- settings ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(state: DesktopState, fullscreen: Boolean, setFullscreen: (Boolean) -> Unit) {
    val s = state.settings
    val me = state.me
    val scope = rememberCoroutineScope()
    var confirmLogout by remember { mutableStateOf(false) }
    @Composable
    fun Row2(title: String, sub: String?, control: @Composable () -> Unit) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(title)
                sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            control()
        }
    }
    @Composable
    fun <T> Seg(options: List<Pair<T, String>>, value: T, onPick: (T) -> Unit) {
        Segmented(options.map { it.second }, options.indexOfFirst { it.first == value }, { onPick(options[it].first) })
    }
    @Composable
    fun Card(content: @Composable () -> Unit) {
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).padding(vertical = 4.dp)) { content() }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Settings"))
        Column(Modifier.widthIn(max = 820.dp).padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Card {
                ListItem(
                    leadingContent = {
                        Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Text((me?.account?.name?.ifBlank { me.account.email } ?: "?").take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    },
                    headlineContent = { Text(me?.account?.name?.ifBlank { me.account.email } ?: "") },
                    supportingContent = { Text((me?.account?.role ?: "") + T(" · watching as ") + (me?.viewer?.name ?: "") + " · " + s.server) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            // family profiles: owner-only changes behind the parent PIN (webOS profilesRow)
            state.profiles?.let { profiles ->
                SectionTitle(uk.berrie.tv.data.Family.Text.PROFILES)
                Card {
                    if (profiles.items.size > 1) Row2(uk.berrie.tv.data.Family.Text.watchingAs(state.currentProfile().name), null) {
                        FilledTonalButton(onClick = { state.ask(uk.berrie.tv.data.FamilyAsk.Who) }) { Text(uk.berrie.tv.data.Family.Text.SWITCH) }
                    }
                    Text(uk.berrie.tv.data.Family.Text.PROFILES_ABOUT + " " + uk.berrie.tv.data.Family.summary(profiles), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    profiles.items.forEach { p ->
                        Row2(uk.berrie.tv.data.Family.describe(p) + if (p.main) uk.berrie.tv.data.T(" · main") else "", null) {
                            TextButton(onClick = { state.ask(uk.berrie.tv.data.FamilyAsk.Edit(p)) }) { Text(uk.berrie.tv.data.T("Edit")) }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { state.ask(uk.berrie.tv.data.FamilyAsk.Edit(null, "kid")) }) { Text(uk.berrie.tv.data.Family.Text.ADD_KID) }
                        TextButton(onClick = { state.ask(uk.berrie.tv.data.FamilyAsk.Edit(null, "adult")) }) { Text(uk.berrie.tv.data.Family.Text.ADD_PERSON) }
                        TextButton(onClick = { state.ask(uk.berrie.tv.data.FamilyAsk.ParentPin) }) {
                            Text(if (profiles.pinSet) uk.berrie.tv.data.Family.Text.CHANGE_PIN else uk.berrie.tv.data.Family.Text.SET_PIN)
                        }
                    }
                }
            }
            SectionTitle(T("Theme"))
            Card { Column(Modifier.padding(16.dp)) {
                Text(uk.berrie.tv.data.Themes.name(state.theme) + T(" · your own colours and background; everyone in the family can have their own"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    uk.berrie.tv.data.Themes.ALL.forEach { t -> ThemeCardView(t, t.id == state.theme) { state.chooseTheme(t.id) } }
                }
            } }
            SectionTitle(T("Appearance"))
            Card { Row2(T("Light or dark"), if (uk.berrie.tv.data.Themes.followsLightDark(state.theme)) null else T("Only with the Berrie theme; the other themes are dark")) { Seg(listOf("system" to T("System"), "light" to T("Light"), "dark" to T("Dark")), s.theme) { v -> state.updateSettings { it.copy(theme = v) } } } }
            SectionTitle(T("Window"))
            Card {
                Row2(T("Berrie TV window"), T("F11 switches between full screen and windowed; size and position are remembered")) {
                    Seg(listOf(false to T("Windowed"), true to T("Full screen")), fullscreen) { setFullscreen(it) }
                }
                Row2(T("Open the player"), T("Full screen when you start a channel or recording; F or a double click in the picture switches")) {
                    Seg(listOf(false to T("Windowed"), true to T("Full screen")), s.playerFullscreen) { v -> state.updateSettings { it.copy(playerFullscreen = v) } }
                }
            }
            SectionTitle(T("Playback"))
            Card {
                Row2(T("Quality"), T("Which version of a channel to play")) { Seg(listOf("auto" to T("Auto"), "FHD" to "FHD", "HD" to "HD", "SD" to "SD"), s.quality) { v -> state.updateSettings { it.copy(quality = v) } } }
                Row2(T("Buffer (live TV)"), T("Seconds collected before playing: more starts later and runs further behind live, but rides out connection dips. Recordings always read far ahead, on disk.")) {
                    Seg(listOf(2 to "2 s", 10 to "10 s", 30 to "30 s", 60 to "60 s"), s.bufferS) { v -> state.updateSettings { it.copy(bufferS = v) } }
                }
                Row2(T("Recordings from"), T("srv01 at home is faster; the server works everywhere")) {
                    Seg(listOf("auto" to T("Automatic"), "home" to "srv01", "server" to T("Server")), s.homeMode) { v -> state.updateSettings { it.copy(homeMode = v) } }
                }
            }
            SectionTitle(T("Split screen"))
            Card { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(T("Layout, backdrop and sound of two matches at once"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SplitSettingsBlock(state, Modifier.height(420.dp))
            } }
            SectionTitle(T("Subtitles"))
            Card { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { SubtitleSettingsPanel(state) } }
            SectionTitle(T("Notifications"))
            Card { Row2(T("5 minutes before a recording"), T("Cancel it, or watch it while it records")) { Switch(s.notifySoon, { v -> state.updateSettings { it.copy(notifySoon = v) } }) } }
            SectionTitle(T("Keys"))
            Card {
                Text(T("Page Up / Page Down: next / previous channel · Backspace: last channel · C or ↓: channel list · Space: pause / play (live TV goes on where it was paused) · ← →: live TV 30 s back / forward, recordings and films 10 s back / 30 s forward · Enter: skip ads in a recording · F or double click: full screen · Esc: leave full screen · #: audio track. Radio: Space pause / play · ← → 30 s back / forward · ↑ ↓ visualizer · Page Up / Page Down station · Esc: stop"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            }
            SectionTitle(T("Privacy"))
            Card {
                Row2(T("Send error reports"), T("Crashes and playback errors go to your server; nothing else")) {
                    Switch(s.errorReports == "yes", { v -> state.setErrorReports(v) })
                }
                if (state.adult.available) Row2(T("Show Adult section"), T("Until the app is closed: hidden again at the next start. Off also locks it again")) {
                    Switch(state.adultShown, { v -> state.showAdult(v) })
                }
                Text(T("Only the error: the type, the message with its stack trace, the app version, the computer and the operating system.") + " " +
                    T("No passwords, no tokens, no viewing history."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            SectionTitle(T("App"))
            Card {
                Row2("Berrie TV ${state.version}", if (Mpv.isWindows) "Windows" else "Ubuntu") { FilledTonalButton(onClick = { scope.launch { state.checkUpdate(true) } }) { Text(T("Check for updates")) } }
                Row2(T("Sign out"), T("This computer is signed out on the server too")) { OutlinedButton(onClick = { confirmLogout = true }) { Text(T("Sign out"), color = MaterialTheme.colorScheme.error) } }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
    if (confirmLogout) AlertDialog(
        onDismissRequest = { confirmLogout = false }, title = { Text(T("Sign out?")) }, text = { Text(T("This computer is signed out on the server too.")) },
        confirmButton = { TextButton(onClick = { confirmLogout = false; state.logout() }) { Text(T("Sign out"), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(T("Cancel")) } },
    )
}
