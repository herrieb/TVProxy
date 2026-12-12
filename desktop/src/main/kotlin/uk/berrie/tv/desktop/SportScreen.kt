package uk.berrie.tv.desktop

import androidx.compose.runtime.setValue

import androidx.compose.runtime.mutableStateOf

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import uk.berrie.tv.data.Chances
import uk.berrie.tv.data.ClockKind
import uk.berrie.tv.data.Lineup
import uk.berrie.tv.data.MatchStat
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.SportLeague
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportSub
import uk.berrie.tv.data.SportTeam
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TableRow
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.ui.common.Fmt

// Sport on the desktop (webOS sportView, sportTableView, sportMatchView): the day per league, the (live) table, a
// match page. Mouse and keyboard: Escape or Backspace goes back from a table or a match.

internal object SportColors {
    val live = Color(0xFFFF5A5F)
    val home = Color(0xFF4FC3F7)
    val away = Color(0xFFFFB74D)
    val draw = Color(0xFF9E9E9E)
    val win = Color(0xFF43A047)
    val loss = Color(0xFFE53935)
    val pitch = Color(0xFF2E7D32)
    fun result(r: String): Color = when (r) { "W" -> win; "L" -> loss; else -> draw }
    fun of(hex: String?): Color? = hex?.let { SportLogic.argb(it) }?.let { Color(it) }
}

@Composable
internal fun CrestImage(logo: String, name: String, size: Dp) {
    if (logo.isNotBlank()) AsyncImage(logo, name, contentScale = ContentScale.Fit, modifier = Modifier.size(size))
    else Box(Modifier.size(size).background(Color(0x33808080), CircleShape), contentAlignment = Alignment.Center) {
        Text(name.take(3), fontSize = (size.value / 3).sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
internal fun Crest(t: SportTeam, size: Dp = 28.dp) = CrestImage(t.logo, t.short.ifBlank { t.name }, size)

@Composable
internal fun ClockText(m: SportMatch, fontSize: TextUnit = 14.sp) {
    val c = SportLogic.clock(m)
    if (c.kind == ClockKind.LIVE) {
        val pulse = rememberInfiniteTransition(label = "live")
        val a by pulse.animateFloat(1f, .45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "liveA")
        Text(c.text, color = SportColors.live, fontWeight = FontWeight.Bold, fontSize = fontSize, modifier = Modifier.alpha(a), maxLines = 1)
    } else Text(c.text, fontSize = fontSize, maxLines = 1, color = if (c.kind == ClockKind.OVER) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        fontWeight = if (c.kind == ClockKind.KICKOFF) FontWeight.SemiBold else FontWeight.Normal)
}

@Composable
internal fun Score(m: SportMatch, show: Boolean, fontSize: TextUnit, modifier: Modifier = Modifier) =
    Text(SportLogic.scoreText(m, show), fontSize = fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1,
        modifier = modifier.alpha(if (SportLogic.hidden(m, show)) .55f else 1f))

@Composable
private fun ScoresButton(state: DesktopState) {
    val show = state.settings.showScores
    TextButton(onClick = { state.toggleScores() }) { Text(if (show) "🙈 " + T("Hide scores") else "👁 " + T("Show scores")) }
}

/** The Sport section. */
@Composable
fun SportScreen(state: DesktopState) {
    val model = state.sport
    val sub by model.sub.collectAsState()
    var teams by remember { mutableStateOf(false) }
    LaunchedEffect(model) { while (true) { delay(30_000); model.refreshLive() } }
    LaunchedEffect(Unit) { state.follow.loadPrefs() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(sub, teams) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { e ->
        if (e.type == KeyEventType.KeyDown && e.key == Key.Escape && teams) { teams = false; true }
        else if (e.type == KeyEventType.KeyDown && sub != SportSub.DAY && (e.key == Key.Escape || e.key == Key.Backspace)) { model.back(); true } else false
    }) {
        if (teams) { MyTeamsPage(state) { teams = false }; return@Box }
        when (sub) {
            SportSub.DAY -> DayPage(state) { teams = true }
            SportSub.TABLE -> TablePage(state)
            SportSub.MATCH -> MatchPage(state)
        }
    }
}

@Composable
private fun DayPage(state: DesktopState, openTeams: () -> Unit) {
    val model = state.sport
    val ds by model.day.collectAsState()
    val show = state.settings.showScores
    LaunchedEffect(Unit) { if (ds.day == null && !ds.loading) model.loadDay(ds.date) }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Sport")) {
            ScoresButton(state)
            TextButton(onClick = { model.toggleAll() }) { Text(if (ds.all) T("My competitions") else T("All competitions")) }
            TextButton(onClick = openTeams) { Text("★ " + T("My teams")) }
        }
        GoalAlertChips(state)
        val d = ds.day
        if (d == null) { Empty(Icons.Filled.SportsSoccer, ds.error ?: T("Loading…")); return@Column }
        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(d.days, key = { it.date }) { x -> FilterChip(selected = x.date == d.date, onClick = { model.loadDay(x.date) }, label = { Text(SportLogic.dayChip(x, d.today)) }) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            if (d.leagues.isEmpty()) item(key = "none") {
                Empty(Icons.Filled.SportsSoccer, if (ds.loading) T("Loading…") else T("No matches of your competitions on this day"))
            }
            SportLogic.mineFirst(d.leagues).forEach { lg ->
                item(key = "l-${lg.id}") {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 24.dp); Spacer(Modifier.width(8.dp)) }
                        Text(SportLogic.leagueTitle(lg), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        if (lg.table) OutlinedButton(onClick = { model.openTable(lg.id, lg.name) }) { Text("📊 " + SportLogic.tableLabel(lg)) }
                    }
                }
                items(lg.matches, key = { "m-${lg.id}-${it.id}" }) { m -> DayRow(m, show) { model.openMatch(m) } }
            }
        }
    }
}

/** clock | home + crest | score | crest + away | channel | rec mark */
@Composable
private fun DayRow(m: SportMatch, show: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).tappable(shape, onClick).glass(shape).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(72.dp)) { ClockText(m) }
        Text(SportLogic.mineMark(m) + m.home.name, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            fontWeight = if (m.mine) FontWeight.SemiBold else FontWeight.Normal)
        Spacer(Modifier.width(8.dp)); Crest(m.home, 26.dp)
        Score(m, show, 17.sp, Modifier.width(80.dp))
        Crest(m.away, 26.dp); Spacer(Modifier.width(8.dp))
        Text(m.away.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(if (m.channels.isNotEmpty()) "📺 " + SportLogic.channelLine(m) else "", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(200.dp).padding(start = 12.dp))
        Box(Modifier.width(150.dp)) { (SportLogic.spoilerMark(m) ?: TodayLogic.recordMark(m.recording))?.let { Text(it, color = Tone.live, style = MaterialTheme.typography.labelMedium, maxLines = 1) } }
    }
}

// --- Today: "Games of today" ------------------------------------------------------------------------------------

/** Today: "Games of today", a row per league with the table card at the end; [openSport] shows the Sport section. */
internal fun LazyListScope.gamesBlock(state: DesktopState, leagues: List<SportLeague>, openSport: () -> Unit) {
    if (leagues.isEmpty()) return
    item(key = "g:head") {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(T("Games of today"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            ScoresButton(state)
            TextButton(onClick = { state.sport.openDay(); openSport() }) { Text("⚽ " + T("All sport")) }
        }
    }
    SportLogic.mineFirst(leagues).forEach { lg ->
        item(key = "g:l:${lg.id}") {
            Column {
                Row(Modifier.padding(top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 20.dp); Spacer(Modifier.width(8.dp)) }
                    Text(SportLogic.leagueTitle(lg), style = MaterialTheme.typography.labelLarge)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(lg.matches, key = { "g:${it.id}" }) { m -> GameCard(m, state.settings.showScores) { state.sport.openMatch(m); openSport() } }
                    if (lg.table) item(key = "gt:${lg.id}") {
                        val shape = RoundedCornerShape(16.dp)
                        Column(Modifier.width(130.dp).height(130.dp).tappable(shape) { state.sport.openTable(lg.id, lg.name); openSport() }.glass(shape).padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text("📊", fontSize = 28.sp)
                            Text(SportLogic.tableLabel(lg), textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GameCard(m: SportMatch, show: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.width(260.dp).height(130.dp).tappable(shape, onClick).glass(shape).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ClockText(m, 13.sp)
            Spacer(Modifier.weight(1f))
            if (m.mine) Text("★ ", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
            if (m.spoiler) Text("🎞", fontSize = 12.sp)
            else TodayLogic.recordMark(m.recording)?.let { Text("⏺", color = Tone.live, fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Crest(m.home, 30.dp); Text(m.home.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Score(m, show, 17.sp, Modifier.width(64.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Crest(m.away, 30.dp); Text(m.away.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(if (m.channels.isNotEmpty()) "📺 " + SportLogic.channelLine(m) else T("Not in your channels"), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// --- the table ------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TablePage(state: DesktopState) {
    val model = state.sport
    val ts by model.table.collectAsState()
    val show = state.settings.showScores
    val s = ts ?: return
    val t = s.table
    Column(Modifier.fillMaxSize()) {
        TopBar(s.name + " · " + T("Table")) {
            if (t?.live == true && !t.spoiler) Text("● " + T("LIVE"), color = SportColors.live, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
            ScoresButton(state)
            TextButton(onClick = { model.back() }) { Text(T("◀ Back")) }
        }
        if (t == null) { Empty(Icons.Filled.SportsSoccer, s.error ?: T("Loading…")); return@Column }
        val showLive = SportLogic.showLiveTable(t, show)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            SportLogic.tableNote(t, show)?.let { note -> item(key = "note") {
                Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 10.dp))
            } }
            t.groups.forEachIndexed { gi, g ->
                if (g.name.isNotBlank() && t.groups.size > 1) item(key = "g$gi") { SectionTitle(g.name) }
                item(key = "h$gi") { TableLine(null, showLive, SportLogic.tableHeads(showLive)) }
                SportLogic.tableAsShown(g.rows, showLive).forEachIndexed { i, r -> item(key = "r$gi-$i") { TableLine(r, showLive, emptyList()) } }
                val zones = SportLogic.zones(g.rows)
                if (zones.isNotEmpty()) item(key = "z$gi") {
                    FlowRow(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        zones.forEach { z ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(12.dp).background(SportColors.of(z.color) ?: Color.Gray, RoundedCornerShape(2.dp)))
                                Text(" " + z.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableLine(r: TableRow?, showLive: Boolean, heads: List<String>) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable fun cell(text: String, w: Int, bold: Boolean = false, color: Color = Color.Unspecified) =
        Text(text, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.width(w.dp))
    Row(Modifier.fillMaxWidth().widthIn(max = 1000.dp).padding(vertical = 3.dp)
        .then(if (r?.live != null && showLive) Modifier.background(Color(0x22FF5A5F), RoundedCornerShape(4.dp)) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(5.dp).height(24.dp).background(r?.zone?.let { SportColors.of(it.color) } ?: Color.Transparent))
        if (r == null) {
            val h = heads
            cell(h[0], 36, color = muted); Spacer(Modifier.width(30.dp))
            Text(h[2], color = muted, modifier = Modifier.weight(1f).padding(start = 8.dp))
            listOf(h[3], h[4], h[5], h[6]).forEach { cell(it, 40, color = muted) }
            cell(h[7], 70, color = muted); cell(h[8], 50, color = muted); cell(h[9], 50, color = muted)
            if (showLive) cell(h[10], 100, color = muted)
            return@Row
        }
        cell("${r.rank}", 36)
        CrestImage(r.logo, r.short.ifBlank { r.team }, 24.dp); Spacer(Modifier.width(6.dp))
        Text(r.team, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
        listOf(r.played, r.won, r.drawn, r.lost).forEach { cell("$it", 40) }
        cell("${r.gf}:${r.ga}", 70); cell(SportLogic.goalDiff(r.gd), 50); cell("${r.points}", 50, bold = true)
        if (showLive) Row(Modifier.width(100.dp), horizontalArrangement = Arrangement.Center) {
            r.live?.let { l -> Text(l.score, fontWeight = FontWeight.Bold, color = SportColors.result(l.result)) }
            if (r.move != 0) Text(" " + SportLogic.moveText(r.move), color = if (r.move > 0) SportColors.win else SportColors.loss)
        }
    }
}

// --- the match page -------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MatchPage(state: DesktopState) {
    val model = state.sport
    val ms by model.match.collectAsState()
    val showSetting = state.settings.showScores
    val s = ms ?: return
    val m = s.match
    val page = s.page
    // the page ended a spoiler (a recorded match not watched): ask first before the score shows
    var revealed by remember(s.id) { mutableStateOf(false) }
    val ask = page?.wasSpoiler == true && showSetting && !revealed
    val show = showSetting && !ask
    val d = page?.details
    val hidden = SportLogic.hidden(m, show)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { model.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) }
            Text(m.leagueName.ifBlank { T("Sport") }, style = MaterialTheme.typography.titleLarge)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "hero") { Hero(m, show) }
            if (ask) item(key = "spoiler") {
                Block(T("You recorded this match")) {
                    Text(T("Show the score?"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        SportLogic.watchableRecording(m)?.let { r -> Button(onClick = { playMatchRecording(state, m, r) }) { Text("▶ " + T("Watch recording")) } }
                        OutlinedButton(onClick = { revealed = true }) { Text("👁 " + T("Show")) }
                    }
                }
            }
            item(key = "actions") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SportLogic.watchableRecording(m)?.let { r -> Button(onClick = { playMatchRecording(state, m, r) }) { Text("▶ " + T("Watch recording")) } }
                    SportLogic.watchLabel(m)?.let { label -> Button(onClick = { state.playMatch(m) }) { Text("▶ $label") } }
                    // "Watch next to …": the live channel playing now, with this match as the second screen
                    val now = state.playing?.takeIf { it.mode == "live" }?.group
                    val cid = uk.berrie.tv.data.LiveMatchLogic.channelOf(m) { state.groupOf(it) != null }
                    val sg = cid?.let { state.groupOf(it) }
                    if (m.live && now != null && sg != null && m.channelIds.none { now.contains(it) }) {
                        SplitStatusLoop(state)
                        val pa = state.split.avail(sg)
                        OutlinedButton(onClick = { state.split.pick(sg, cid, m, pa) }, modifier = Modifier.alpha(if (pa.ok) 1f else .5f)) {
                            Column {
                                Text(uk.berrie.tv.data.SourceLogic.withBadge(pa.badge, "⧉ " + T("Watch next to %s", now.name)) +
                                    if (pa.avail == uk.berrie.tv.data.Avail.FREE) " · ● " + T("Free") else "")
                                if (!pa.ok && pa.reason.isNotBlank()) Text(pa.reason, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                    when (TodayLogic.recordAction(m.programId, SportLogic.endOf(m), m.recording, Fmt.now())) {
                        RecordAction.RECORD -> OutlinedButton(onClick = { state.recordProgramme(m.programId!!, m.title) }) { Text("● " + T("Record")) }
                        RecordAction.CANCEL, RecordAction.STOP -> OutlinedButton(onClick = { state.cancelProgramme(m.programId!!, m.recording!!, m.title) }) {
                            Text(if (m.recording?.state == "recording") T("Stop recording") else T("Cancel recording"), color = Tone.live)
                        }
                        RecordAction.NONE -> {}
                    }
                    SportLogic.programme(m)?.let { RemindButton(state, it, m.channels.firstOrNull()?.name ?: "") }
                    if (m.state != "pre" && !ask) OutlinedButton(onClick = { state.toggleScores() }) { Text(if (show) "🙈 " + T("Hide scores") else "👁 " + T("Show scores")) }
                    if (page?.hasTable == true) OutlinedButton(onClick = { model.openTable(m.league, m.leagueName) }) { Text("📊 " + T("Table")) }
                    OutlinedButton(onClick = { model.back() }) { Text(T("◀ Back")) }
                }
            }
            item(key = "ch") {
                Block(T("Where to watch")) {
                    Text(if (m.channels.isNotEmpty()) SportLogic.channelsWithTime(m) else T("This match is not in your channels (not in the guide)"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TodayLogic.recordMark(m.recording)?.let { Text(it, color = Tone.live, style = MaterialTheme.typography.labelMedium) }
                }
            }
            if (page == null) { item(key = "wait") { Text(T("Loading…"), color = MaterialTheme.colorScheme.onSurfaceVariant) }; return@LazyColumn }
            if (page.prediction != null || d?.odds != null) item(key = "pred") {
                Block(T("Who wins?")) {
                    page.prediction?.let { Bar3(SportLogic.predictionLabel(m, it), it) }
                    d?.odds?.let { Bar3(SportLogic.oddsLabel(it), it) }
                }
            }
            if (page.facts.isNotEmpty()) item(key = "facts") { Block(T("Good to know")) { page.facts.forEach { Text("• $it") } } }
            val form = d?.form
            if (form != null && (form.home.isNotEmpty() || form.away.isNotEmpty())) item(key = "form") {
                Block(T("Form: the last 5")) {
                    listOf(m.home.name to form.home, m.away.name to form.away).forEach { (name, games) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(200.dp))
                            games.forEach { g ->
                                Box(Modifier.padding(end = 4.dp).size(22.dp).background(SportColors.result(g.result), RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                                    Text(g.result, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text("  " + SportLogic.formLine(games), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            SportLogic.hiddenNote(m, show)?.let { note ->
                item(key = "hidden") { Block(T("Goals, cards and stats")) { Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            }
            if (!hidden) {
                val tl = SportLogic.timeline(d)
                if (tl.isNotEmpty()) item(key = "events") {
                    Block(T("Timeline")) {
                        tl.forEach { e ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = if (e.team == "away") Arrangement.End else Arrangement.Start) {
                                Text(e.minute, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
                                Text(e.icon + " " + e.text)
                            }
                        }
                    }
                }
                if (d?.stats?.isNotEmpty() == true) item(key = "stats") { Block(T("Stats")) { d.stats.forEach { StatRow(it) } } }
                if (d?.commentary?.isNotEmpty() == true) item(key = "comm") {
                    Block(if (m.state == "in") T("Live commentary") else T("Commentary")) {
                        d.commentary.take(8).forEach { c -> Text((if (c.minute.isNotBlank()) c.minute + " " else "") + c.text, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 2.dp)) }
                    }
                }
            }
            if (d?.lineups?.isNotEmpty() == true) item(key = "lineups") {
                Block(T("Lineups")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        listOf("home", "away").mapNotNull { sd -> d.lineups.firstOrNull { it.team == sd } }.forEach { lu -> Pitch(lu, Modifier.weight(1f)) }
                    }
                }
            }
            if (d?.h2h != null && d.h2h.games.isNotEmpty()) item(key = "h2h") {
                Block(T("Head to head")) {
                    if (d.h2h.summary.isNotBlank()) Text(d.h2h.summary, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SportLogic.h2hGames(m, hidden).forEach { g -> Text(g.date + "    " + g.home + "  " + g.score + "  " + g.away, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            val info = SportLogic.infoLine(d, hidden)
            if (info.isNotBlank()) item(key = "info") { Block(T("The match")) { Text(info, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        }
    }
}

@Composable
private fun Hero(m: SportMatch, show: Boolean) {
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.fillMaxWidth().glass(shape).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        HeroTeam(m.home, m.tableRows.home?.rank, Modifier.weight(1f))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(SportLogic.heroLine(m), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Score(m, show, 44.sp)
            ClockText(m, 16.sp)
            if (m.note.isNotBlank()) Text(m.note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        HeroTeam(m.away, m.tableRows.away?.rank, Modifier.weight(1f))
    }
}

@Composable
private fun HeroTeam(t: SportTeam, rank: Int?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Crest(t, 80.dp)
        Text(t.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        rank?.let { Text("#$it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Block(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().glass(shape).padding(16.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 6.dp))
        content()
    }
}

@Composable
internal fun StatRow(s: MatchStat) {
    val hp = SportLogic.statHomePct(s)
    Column(Modifier.fillMaxWidth().widthIn(max = 900.dp).padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(SportLogic.statValue(s.home, s.pct), fontWeight = FontWeight.Bold)
            Text(T(s.label), textAlign = TextAlign.Center, modifier = Modifier.weight(1f), maxLines = 1)
            Text(SportLogic.statValue(s.away, s.pct), fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
            if (hp > 0) Box(Modifier.weight(hp.toFloat()).height(6.dp).background(SportColors.home))
            if (hp < 100) Box(Modifier.weight((100 - hp).toFloat()).height(6.dp).background(SportColors.away))
        }
    }
}

@Composable
private fun Bar3(label: String, p: Chances) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        Row(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(6.dp))) {
            listOf(p.home to SportColors.home, p.draw to SportColors.draw, p.away to SportColors.away).forEach { (v, c) ->
                if (v > 0) Box(Modifier.weight(v.toFloat()).height(22.dp).background(c), contentAlignment = Alignment.Center) {
                    Text("$v%", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

/** The starting eleven on a green pitch, keeper at the bottom (shirt number and surname). */
@Composable
internal fun Pitch(lu: Lineup, modifier: Modifier) {
    val rows = SportLogic.formationRows(lu.formation, lu.starters)
    val shirt = if (lu.team == "away") SportColors.away else SportColors.home
    Column(modifier.background(SportColors.pitch, RoundedCornerShape(12.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (lu.formation.isNotBlank()) Text(lu.formation, color = Color.White, fontWeight = FontWeight.Bold)
        rows.reversed().forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                line.forEach { p ->
                    Column(Modifier.width(80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(28.dp).background(shirt, CircleShape), contentAlignment = Alignment.Center) {
                            Text(p.number, color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(SportLogic.surname(p.name), color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** "Watch recording" of a match: a finished one from the start, a running one from its start too. */
private fun playMatchRecording(state: DesktopState, m: SportMatch, r: uk.berrie.tv.data.ItemRecording) {
    val id = r.id ?: return
    if (r.state == "recording") state.playRecordingLive(id, m.title, fromStart = true) else state.playRecordingId(id, m.title)
}

// --- goal alerts and my teams (docs/API_DEC12.md A, B) ------------------------------------------------------------

/** "🔔 Goal alerts: Off · My teams · All matches". */
@Composable
internal fun GoalAlertChips(state: DesktopState) {
    val prefs by state.follow.prefs.collectAsState()
    val mode = uk.berrie.tv.data.GoalAlerts.of(prefs?.goalAlerts)
    Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("🔔 " + T("Goal alerts"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        uk.berrie.tv.data.GoalAlerts.entries.forEach { m -> FilterChip(selected = m == mode, onClick = { state.follow.setMode(m) }, label = { Text(m.label) }) }
    }
}

/** My teams: the order is the recording priority; add (search), remove, move up/down, Record per team. Escape goes back. */
@Composable
private fun MyTeamsPage(state: DesktopState, back: () -> Unit) {
    val prefs by state.follow.prefs.collectAsState()
    val teams = prefs?.teams ?: emptyList()
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<uk.berrie.tv.data.TeamHit>?>(null) }
    LaunchedEffect(Unit) { if (prefs == null) state.follow.loadPrefs() }
    LaunchedEffect(q) { delay(300); hits = state.follow.search(q.trim()) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize()) {
        TopBar("★ " + T("My teams")) { TextButton(onClick = back) { Text(T("◀ Back")) } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            item(key = "alerts") { Box(Modifier.padding(vertical = 4.dp)) { GoalAlertChips(state) } }
            item(key = "about") { Text(T("Higher in the list wins when two matches clash"), color = muted, modifier = Modifier.padding(vertical = 8.dp)) }
            if (prefs == null) item(key = "wait") { Text(T("Loading…"), color = muted) }
            else if (teams.isEmpty()) item(key = "none") { Text(T("You follow no teams yet. Search for one below."), color = muted) }
            items(teams.size, key = { "t-" + teams[it].teamId }) { i ->
                val t = teams[i]
                val shape = RoundedCornerShape(14.dp)
                Row(Modifier.fillMaxWidth().widthIn(max = 900.dp).padding(vertical = 3.dp).glass(shape).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(28.dp))
                    CrestImage(t.logo, t.short.ifBlank { t.name }, 26.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (t.leagueName.isNotBlank()) Text(t.leagueName, style = MaterialTheme.typography.labelSmall, color = muted)
                    }
                    if (prefs?.canRecord == true) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(T("Record"), style = MaterialTheme.typography.labelMedium, color = muted)
                        Spacer(Modifier.width(6.dp))
                        Switch(checked = t.record, onCheckedChange = { on -> state.follow.setTeams(uk.berrie.tv.data.GoalLogic.setRecord(teams, t.teamId, on)) })
                    }
                    TextButton(onClick = { state.follow.setTeams(uk.berrie.tv.data.GoalLogic.move(teams, i, i - 1)) }, enabled = i > 0) { Text("▲") }
                    TextButton(onClick = { state.follow.setTeams(uk.berrie.tv.data.GoalLogic.move(teams, i, i + 1)) }, enabled = i < teams.lastIndex) { Text("▼") }
                    TextButton(onClick = { state.follow.setTeams(uk.berrie.tv.data.GoalLogic.remove(teams, t.teamId)) }) { Text("✕") }
                }
            }
            item(key = "add") {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text(T("Add a team")) }, placeholder = { Text(T("Search a team")) },
                    modifier = Modifier.width(480.dp).padding(top = 16.dp, bottom = 6.dp))
            }
            val followed = teams.map { it.teamId }.toSet()
            val list = hits?.filter { it.teamId !in followed } ?: emptyList()
            if (hits != null && list.isEmpty()) item(key = "nohits") { Text(T("No teams found"), color = muted) }
            items(list.size, key = { "h-" + list[it].teamId }) { i ->
                val h = list[i]
                val full = teams.size >= uk.berrie.tv.data.GoalLogic.MAX_TEAMS
                Row(Modifier.fillMaxWidth().widthIn(max = 900.dp).tappable(RoundedCornerShape(10.dp)) { if (!full) state.follow.setTeams(uk.berrie.tv.data.GoalLogic.add(teams, h)) }
                    .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrestImage(h.logo, h.short.ifBlank { h.name }, 24.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (h.leagueName.isNotBlank()) Text(h.leagueName, style = MaterialTheme.typography.labelSmall, color = muted)
                    }
                    Text(if (full) T("Full") else "＋ " + T("Follow"), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/**
 * The goal banner (docs/API_DEC12.md A), ~8 s per goal: "⚽ Goal in Ajax – PSV", or with the scores shown
 * "⚽ 2–1 · 63' Player · Ajax – PSV". Over the content, or as a bar under the picture while a video shows (Compose
 * cannot draw over mpv). [onOpen]: a click opens the match page (null: it only closes the banner).
 */
@Composable
fun GoalBanner(state: DesktopState, modifier: Modifier = Modifier, onOpen: ((SportMatch) -> Unit)? = null) {
    val b by state.follow.banner.collectAsState()
    val g = b ?: return
    val shape = RoundedCornerShape(14.dp)
    Row(modifier.padding(8.dp).background(Color(0xF0101828), shape).tappable(shape) {
        state.follow.dismiss(); onOpen?.invoke(uk.berrie.tv.data.GoalLogic.stub(g.goal))
    }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!g.goal.spoiler) {
            CrestImage(g.goal.home.logo, g.goal.home.short.ifBlank { g.goal.home.name }, 24.dp); Spacer(Modifier.width(6.dp))
            CrestImage(g.goal.away.logo, g.goal.away.short.ifBlank { g.goal.away.name }, 24.dp); Spacer(Modifier.width(10.dp))
        }
        Text(g.text, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
