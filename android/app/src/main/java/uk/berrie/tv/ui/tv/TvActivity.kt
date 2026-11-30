package uk.berrie.tv.ui.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.BuildConfig
import uk.berrie.tv.appState
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.player.Players
import uk.berrie.tv.ui.common.Actions
import uk.berrie.tv.ui.common.AppTheme
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.LoginScreen
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.badgeColor
import uk.berrie.tv.ui.phone.dedupe
import uk.berrie.tv.ui.phone.guideDays
import uk.berrie.tv.ui.phone.progressOf
import uk.berrie.tv.ui.phone.statusText

private val tvColors = darkColorScheme(
    primary = Palette.cyan, onPrimary = Palette.bg, background = Palette.bg, onBackground = Palette.text,
    surface = Palette.surface, onSurface = Palette.text, surfaceVariant = Palette.surface2, onSurfaceVariant = Palette.muted,
    secondary = Palette.green, border = Palette.cyan,
)

/** Detail pages are full screens on TV (no dialogs). */
private sealed interface TvPage {
    data object Main : TvPage
    data class Rec(val r: Recording) : TvPage
    data class Up(val u: Upcoming) : TvPage
    data class Prog(val p: Programme) : TvPage
}

class TvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = appState
        // T5: start straight on the last channel, like a set-top box
        state.launch {
            val s = state.settings.value
            if (savedInstanceState == null && s.tvStartOnLive && s.lastChannelKey.isNotBlank()) {
                repeat(20) { if (state.groups.value.isNotEmpty()) return@repeat; delay(250) }
                state.groupByKey(s.lastChannelKey)?.let { PlayerActivity.live(this@TvActivity, it.key) }
            }
        }
        setContent {
            AppTheme(forceDark = true) {
                MaterialTheme(colorScheme = tvColors) {
                    Box(Modifier.fillMaxSize().background(Palette.bg)) {
                        val session by state.session.collectAsState()
                        when (val s = session) {
                            SessionState.Loading -> Text("TVProxy", color = Palette.cyan, fontSize = 32.sp, modifier = Modifier.align(Alignment.Center))
                            is SessionState.SignedOut -> LoginScreen(state, s)
                            is SessionState.SignedIn -> TvMain(state)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvMain(state: AppState) {
    var page by remember { mutableStateOf<TvPage>(TvPage.Main) }
    var tab by remember { mutableIntStateOf(0) }
    val message by state.message.collectAsState()
    LaunchedEffect(message) { if (message != null) { delay(4000); state.say(null) } }
    // overscan-safe margins
    Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp)) {
        when (val p = page) {
            TvPage.Main -> Column {
                StatusStrip(state)
                TabRow(selectedTabIndex = tab, modifier = Modifier.padding(vertical = 8.dp)) {
                    listOf("Home", "Channels", "Guide", "Recordings", "Upcoming", "Settings").forEachIndexed { i, t ->
                        Tab(selected = tab == i, onFocus = { tab = i }) { Text(t, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) }
                    }
                }
                when (tab) {
                    0 -> HomeTab(state) { page = it }
                    1 -> ChannelsTab(state)
                    2 -> GuideTab(state) { page = it }
                    3 -> RecordingsTab(state) { page = it }
                    4 -> UpcomingTab(state) { page = it }
                    else -> SettingsTab(state)
                }
            }
            is TvPage.Rec -> RecordingPage(state, p.r) { page = TvPage.Main }
            is TvPage.Up -> UpcomingPage(state, p.u) { page = TvPage.Main }
            is TvPage.Prog -> ProgrammePage(state, p.p) { page = TvPage.Main }
        }
        message?.let {
            Text(it, color = Color.Black, modifier = Modifier.align(Alignment.BottomCenter).background(Palette.cyan, RoundedCornerShape(8.dp)).padding(12.dp))
        }
    }
    if (page != TvPage.Main) BackHandler { page = TvPage.Main }
    uk.berrie.tv.ui.common.ErrorReportsDialog(state)
}

@Composable
private fun StatusStrip(state: AppState) {
    val status by state.status.collectAsState()
    val serverTz = state.me?.server?.timeZone
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(serverTz) { while (true) { clock = Fmt.withServerTime(Fmt.now(), serverTz); delay(15_000) } }
    val (color, text) = statusText(status)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("TVProxy", color = Palette.cyan, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.width(24.dp))
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, modifier = Modifier.padding(start = 8.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(clock, fontSize = 18.sp)
    }
}

// --- rows ---------------------------------------------------------------------------

@Composable
private fun RowTitle(t: String) = Text(t, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))

@Composable
private fun ChannelCard(state: AppState, g: ChannelGroup, focus: FocusRequester? = null) {
    val ctx = LocalContext.current
    val nn = state.nowFor(g)
    Card(
        onClick = { PlayerActivity.live(ctx, g.key) },
        onLongClick = { state.toggleFavorite(g); state.say(if (g.favorite) "Removed from favourites" else "Added to favourites") },
        modifier = Modifier.width(210.dp).height(118.dp).let { if (focus != null) it.focusRequester(focus) else it },
        scale = CardDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surface2)) {
                    if (g.logo.isNotBlank()) AsyncImage(g.logo, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
                }
                Text("${g.number} ${g.name}", fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
            }
            Text(nn?.now?.title ?: "", fontSize = 12.sp, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            progressOf(nn)?.let { f ->
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).background(Palette.surface2)) {
                    Box(Modifier.fillMaxWidth(f).height(3.dp).background(Palette.cyan))
                }
            }
        }
    }
}

@Composable
private fun RecordingCard(r: Recording, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.width(260.dp).height(118.dp), scale = CardDefaults.scale(focusedScale = 1.06f)) {
        Column(Modifier.padding(12.dp)) {
            Text(r.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text("${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)}", color = Palette.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (r.watched) Text("✓ watched", color = Palette.green, fontSize = 11.sp)
                r.badges.forEach { Text(it, color = badgeColor(it), fontSize = 11.sp) }
                if (r.markers.isNotEmpty()) Text("▶ ${r.markers.joinToString(" · ") { it.label }}", color = Palette.cyan, fontSize = 11.sp)
            }
            r.resumeAt?.let { pos ->
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(Palette.surface2)) {
                    Box(Modifier.fillMaxWidth((pos / r.durationS.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)).height(3.dp).background(Palette.cyan))
                }
            }
        }
    }
}

@Composable
private fun UpcomingCard(u: Upcoming, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.width(260.dp).height(118.dp), scale = CardDefaults.scale(focusedScale = 1.06f)) {
        Column(Modifier.padding(12.dp)) {
            Text(Actions.stateText(u), color = badgeColor(if (u.state == "recording now") "recording" else u.state), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(u.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text("${Fmt.range(u.start, u.end)} · ${u.channel}", color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HomeTab(state: AppState, open: (TvPage) -> Unit) {
    val groups by state.groups.collectAsState()
    val library by state.library.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    val favourites = remember(groups) { groups.filter { it.favorite } }
    val resume = remember(library) { library.orEmpty().filter { it.resumeAt != null }.sortedByDescending { it.progress?.updatedAt ?: 0.0 } }
    val fresh = remember(library) { library.orEmpty().filter { !it.watched && it.resumeAt == null }.take(20) }
    val first = remember { FocusRequester() }
    LazyColumn {
        if (resume.isNotEmpty()) {
            item { RowTitle("Continue watching") }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) { items(resume, key = { it.id }) { r -> RecordingCard(r) { open(TvPage.Rec(r)) } } } }
        }
        if (favourites.isNotEmpty()) {
            item { RowTitle("Favourites") }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    itemsIndexed(favourites, key = { _, g -> g.key }) { i, g -> ChannelCard(state, g, if (i == 0 && resume.isEmpty()) first else null) }
                }
            }
        }
        if (fresh.isNotEmpty()) {
            item { RowTitle("New recordings") }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) { items(fresh, key = { it.id }) { r -> RecordingCard(r) { open(TvPage.Rec(r)) } } } }
        }
        val next = upcoming.orEmpty().take(12)
        if (next.isNotEmpty()) {
            item { RowTitle("Coming up") }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) { items(next) { u -> UpcomingCard(u) { open(TvPage.Up(u)) } } } }
        }
        if (groups.isEmpty()) item { Text("Loading channels…", color = Palette.muted, modifier = Modifier.padding(20.dp)) }
    }
}

@Composable
private fun ChannelsTab(state: AppState) {
    val groups by state.groups.collectAsState()
    val settings by state.settings.collectAsState()
    val byGroup = remember(groups, settings.hiddenGroups) { groups.filter { it.group !in settings.hiddenGroups }.groupBy { it.group }.toList() }
    LazyColumn {
        items(byGroup, key = { it.first }) { (name, list) ->
            Column {
                RowTitle("$name (${list.size})")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    items(list, key = { it.key }) { g -> ChannelCard(state, g) }
                }
            }
        }
    }
}

@Composable
private fun RecordingsTab(state: AppState, open: (TvPage) -> Unit) {
    val library by state.library.collectAsState()
    val list = library ?: return Text("Loading…", color = Palette.muted)
    if (list.isEmpty()) return Text("No recordings", color = Palette.muted)
    val kinds = remember(list) { Actions.Kind.entries.filter { it != Actions.Kind.ALL }.map { it to Actions.filter(list, it) }.filter { it.second.isNotEmpty() } }
    LazyColumn {
        items(kinds, key = { it.first.name }) { (k, rs) ->
            Column {
                RowTitle("${k.label} (${rs.size})")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    items(rs, key = { it.id }) { r -> RecordingCard(r) { open(TvPage.Rec(r)) } }
                }
            }
        }
    }
}

@Composable
private fun UpcomingTab(state: AppState, open: (TvPage) -> Unit) {
    val upcoming by state.upcoming.collectAsState()
    val list = upcoming ?: return Text("Loading…", color = Palette.muted)
    if (list.isEmpty()) return Text("Nothing planned", color = Palette.muted)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
        items(list) { u ->
            Card(onClick = { open(TvPage.Up(u)) }, modifier = Modifier.fillMaxWidth(), scale = CardDefaults.scale(focusedScale = 1.02f)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Actions.stateText(u), color = badgeColor(if (u.state == "recording now") "recording" else u.state), modifier = Modifier.width(220.dp))
                    Column(Modifier.weight(1f)) {
                        Text(u.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${Fmt.range(u.start, u.end)} · ${u.channel}" + (u.rule?.let { " · ${it.name}" } ?: ""), color = Palette.muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideTab(state: AppState, open: (TvPage) -> Unit) {
    val groups by state.groups.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    val choices = remember(groups) { groups.filter { it.favorite }.ifEmpty { groups.take(40) } }
    var selected by remember(choices) { mutableStateOf(choices.firstOrNull()) }
    var day by remember { mutableIntStateOf(0) }
    val days = remember { guideDays() }
    var items by remember { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(selected?.key, day) {
        val g = selected ?: return@LaunchedEffect
        items = null
        items = state.guard { it.guide(days[day].second, days[day].third, g.ids) }?.items?.let(::dedupe) ?: emptyList()
    }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(6.dp)) {
            items(choices, key = { it.key }) { g ->
                Card(onClick = { selected = g }, modifier = Modifier.fillMaxWidth(), scale = CardDefaults.scale(focusedScale = 1.03f)) {
                    Text("${g.number} ${g.name}", color = if (g.key == selected?.key) Palette.cyan else Palette.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp))
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
                itemsIndexed(days) { i, d ->
                    if (i == day) Button(onClick = { day = i }) { Text(d.first) } else OutlinedButton(onClick = { day = i }) { Text(d.first) }
                }
            }
            val list = items
            when {
                list == null -> Text("Loading…", color = Palette.muted)
                list.isEmpty() -> Text("No guide data", color = Palette.muted)
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(6.dp)) {
                    items(list, key = { it.id }) { p ->
                        val now = Fmt.now()
                        val planned = Actions.plannedFor(upcoming, selected?.ids ?: emptyList(), p)
                        Card(onClick = { open(TvPage.Prog(p)) }, modifier = Modifier.fillMaxWidth(), scale = CardDefaults.scale(focusedScale = 1.02f)) {
                            Row(Modifier.padding(10.dp)) {
                                Text(Fmt.time(p.start), color = if (p.start <= now && p.end > now) Palette.cyan else Palette.muted, modifier = Modifier.width(70.dp))
                                Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (planned != null) Text("● planned", color = Palette.red, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(state: AppState) {
    val me = state.me ?: return
    val settings by state.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(6.dp)) {
        item { Text("${me.account.email} · watching as ${me.viewer.name} · ${me.server.name}", color = Palette.muted) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quality", modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf("auto", "FHD", "HD", "SD").forEach { q ->
                    val on = settings.preferQuality == q
                    val click = { state.launch { state.sessions.update { it.copy(preferQuality = q) } }; Unit }
                    if (on) Button(onClick = click) { Text(if (q == "auto") "Auto" else q) } else OutlinedButton(onClick = click) { Text(if (q == "auto") "Auto" else q) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Recordings from", modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf("auto" to "Automatic", "home" to "srv01 (home)", "server" to "Server").forEach { (k, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(homeMode = k) } }; Unit }
                    if (settings.homeMode == k) Button(onClick = click) { Text(label) } else OutlinedButton(onClick = click) { Text(label) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Buffer (live TV)", modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                uk.berrie.tv.data.BUFFER_CHOICES.forEach { v ->
                    val click = { state.launch { state.sessions.update { it.copy(bufferSeconds = v) } }; Unit }
                    if (settings.bufferSeconds == v) Button(onClick = click) { Text("$v s") } else OutlinedButton(onClick = click) { Text("$v s") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("When the app starts", modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                listOf(false to "Home screen", true to "Last channel").forEach { (v, label) ->
                    val click = { state.launch { state.sessions.update { it.copy(tvStartOnLive = v) } }; Unit }
                    if (settings.tvStartOnLive == v) Button(onClick = click) { Text(label) } else OutlinedButton(onClick = click) { Text(label) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Error reports", modifier = Modifier.width(220.dp).align(Alignment.CenterVertically))
                val on = settings.errorReports == "yes"
                val yes = { state.launch { state.sessions.update { it.copy(errorReports = "yes") } }; Unit }
                val no = { state.launch { state.sessions.update { it.copy(errorReports = "no") } }; Unit }
                if (on) Button(onClick = yes) { Text("Sending") } else OutlinedButton(onClick = yes) { Text("Send them") }
                if (!on) Button(onClick = no) { Text("Don't send") } else OutlinedButton(onClick = no) { Text("Don't send") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val rel = Actions.checkUpdate(state)
                        if (rel == null) state.say("The app is up to date (${BuildConfig.VERSION_NAME})")
                        else state.api?.let { api -> state.say(runCatching { Actions.installUpdate(ctx, api, rel) }.getOrElse { it.message }) }
                    }
                }) { Text("Check for updates") }
                OutlinedButton(onClick = { state.refreshAll() }) { Text("Reload") }
                OutlinedButton(onClick = { state.logout() }) { Text("Sign out") }
            }
        }
    }
}

// --- detail pages --------------------------------------------------------------------

@Composable
private fun DetailFrame(title: String, sub: String, body: String = "", buttons: @Composable () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(sub, color = Palette.muted, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
        if (body.isNotBlank()) Text(body, modifier = Modifier.padding(top = 12.dp).width(800.dp), maxLines = 6, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.focusRequester(focus)) { buttons() }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun RecordingPage(state: AppState, r: Recording, back: () -> Unit) {
    val ctx = LocalContext.current
    val downloads by uk.berrie.tv.download.Downloads.items.collectAsState()
    val dl = state.api?.baseUrl?.let { downloads[uk.berrie.tv.download.Downloads.idFor(it, r.id)] }
    val playable = state.orderedSources(r).isNotEmpty() || dl?.done == true
    val dlText = when {
        dl == null -> ""
        dl.done -> "On this box (${Fmt.bytes(dl.bytes)}): plays without depending on the Wi-Fi."
        dl.failed -> "The download failed."
        else -> "Downloading ${dl.progress}: you can watch already, with a growing buffer."
    }
    DetailFrame(r.title, "${r.channel} · ${Fmt.dayTime(r.start)} · ${Fmt.duration(r.durationS)}",
        listOf(if (!playable) "Only at home: this copy is on srv01, which is not reachable from here." else "", dlText).filter { it.isNotBlank() }.joinToString("\n")) {
        r.resumeAt?.let { pos -> Button(onClick = { back(); PlayerActivity.recording(ctx, r.id, resume = true) }, enabled = playable) { Text("Resume at ${Fmt.duration(pos)}") } }
        Button(onClick = { back(); PlayerActivity.recording(ctx, r.id) }, enabled = playable) { Text("▶ From the start") }
        r.markers.forEach { m ->
            Button(onClick = { back(); PlayerActivity.recording(ctx, r.id, m.byte, Players.offsetOf(r, m)) }, enabled = playable) { Text("▶ ${m.label}") }
        }
        when {
            dl == null -> OutlinedButton(onClick = { state.say(uk.berrie.tv.download.Downloads.start(ctx, state, r)) }) { Text("Download") }
            dl.failed -> OutlinedButton(onClick = { uk.berrie.tv.download.Downloads.remove(ctx, dl.id); state.say(uk.berrie.tv.download.Downloads.start(ctx, state, r)) }) { Text("Retry download") }
            else -> OutlinedButton(onClick = { uk.berrie.tv.download.Downloads.remove(ctx, dl.id) }) { Text(if (dl.done) "Delete download" else "Stop download") }
        }
        OutlinedButton(onClick = back) { Text("Back") }
    }
}

@Composable
private fun UpcomingPage(state: AppState, u: Upcoming, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    DetailFrame(u.title, "${Actions.stateText(u)} · ${Fmt.range(u.start, u.end)} · ${u.channel}", u.note.takeIf { u.state != "scheduled" } ?: "") {
        if (u.state == "recording" && u.id != null) {
            Button(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title) }) { Text("Watch live") }
            Button(onClick = { PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true) }) { Text("From the start") }
            Button(onClick = {
                if (uk.berrie.tv.download.Downloads.ofId(state, u.id) == null)
                    state.say(uk.berrie.tv.download.Downloads.startLive(ctx, state, u.id, u.title, u.channel, u.start ?: 0.0))
                PlayerActivity.recordingLive(ctx, u.id, u.title, fromStart = true)
            }) { Text("Download & watch (big buffer)") }
        }
        if (u.canCancel) {
            if (!confirm) OutlinedButton(onClick = { confirm = true }) { Text(if (u.state == "recording") "Stop recording" else "Cancel recording") }
            else Button(onClick = { scope.launch { state.say(Actions.cancel(state, u)); back() } }) { Text("Yes, cancel it (auto-record won't re-add it)") }
        }
        if (u.kind == "autorecord" && u.rule != null) {
            if (u.state == "skipped") OutlinedButton(onClick = { scope.launch { state.say(Actions.skip(state, u, undo = true)); back() } }) { Text("Un-skip") }
            else OutlinedButton(onClick = { scope.launch { state.say(Actions.skip(state, u)); back() } }) { Text("Skip this one") }
        }
        OutlinedButton(onClick = back) { Text("Back") }
    }
}

@Composable
private fun ProgrammePage(state: AppState, p: Programme, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    var done by remember { mutableStateOf(false) }
    DetailFrame(p.title, "${g?.name ?: ""} · ${Fmt.day(p.start)} ${Fmt.withServerTime(p.start, state.me?.server?.timeZone)}–${Fmt.time(p.end)}", p.description) {
        if (p.start <= now && p.end > now && g != null) Button(onClick = { PlayerActivity.live(ctx, g.key) }) { Text("Watch") }
        if (p.end > now && !done) Button(onClick = { scope.launch { state.say(Actions.record(state, p)); done = true } }) { Text("Record") }
        OutlinedButton(onClick = back) { Text("Back") }
    }
}
