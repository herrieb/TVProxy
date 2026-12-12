package uk.berrie.tv.ui.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.SportLeague
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportSub
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TableRow
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.ui.common.ChancesBar
import uk.berrie.tv.ui.common.Crest
import uk.berrie.tv.ui.common.CrestImage
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.MatchClockText
import uk.berrie.tv.ui.common.Pitch
import uk.berrie.tv.ui.common.ScoreText
import uk.berrie.tv.ui.common.SportColors
import uk.berrie.tv.ui.common.SportLiveRefresh
import uk.berrie.tv.ui.common.SportPlay
import uk.berrie.tv.ui.common.StatBar
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.TodayActions
import uk.berrie.tv.ui.common.glass

// Sport on the phone (webOS sportView, sportTableView, sportMatchView): the day per league, the table, a match.

/** Show scores / Hide scores. */
@Composable
internal fun ScoresButton(state: AppState) {
    val show by state.showScores.collectAsState()
    TextButton(onClick = { state.toggleScores() }) { Text(if (show) "🙈 " + T("Hide scores") else "👁 " + T("Show scores")) }
}

/** The Sport screen; [back] leaves it (to More). */
@Composable
fun SportScreen(state: AppState, back: () -> Unit) {
    val model = state.sport
    val sub by model.sub.collectAsState()
    var teams by remember { mutableStateOf(false) }
    SportLiveRefresh(model)
    LaunchedEffect(Unit) { state.follow.loadPrefs() }
    BackHandler { if (teams) teams = false else if (sub != SportSub.DAY) model.back() else back() }
    if (teams) { MyTeamsPage(state) { teams = false }; return }
    when (sub) {
        SportSub.DAY -> SportDayPage(state, back) { teams = true }
        SportSub.TABLE -> SportTablePage(state)
        SportSub.MATCH -> SportMatchPage(state)
    }
}

@Composable
private fun BackIcon(onClick: () -> Unit) = IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) }

@Composable
private fun SportDayPage(state: AppState, back: () -> Unit, openTeams: () -> Unit) {
    val model = state.sport
    val ds by model.day.collectAsState()
    val show by state.showScores.collectAsState()
    LaunchedEffect(Unit) { if (ds.day == null && !ds.loading) model.loadDay(ds.date) }
    Column(Modifier.fillMaxSize()) {
        AppBar(T("Sport"), navigationIcon = { BackIcon(back) }) {
            ScoresButton(state)
        }
        val d = ds.day
        val prefs by state.follow.prefs.collectAsState()
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { model.toggleAll() }) { Text(if (ds.all) T("My competitions") else T("All competitions")) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = openTeams) { Text("★ " + T("My teams") + (prefs?.teams?.size?.takeIf { it > 0 }?.let { " · $it" } ?: "")) }
        }
        GoalAlertChips(state)
        if (d == null) { Text(ds.error ?: T("Loading…"), color = Tone.muted, modifier = Modifier.padding(16.dp)); return@Column }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(d.days, key = { "d-${it.date}" }) { x ->
                FilterChip(selected = x.date == d.date, onClick = { model.loadDay(x.date) }, label = { Text(SportLogic.dayChip(x, d.today)) })
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (d.leagues.isEmpty()) item(key = "none") {
                Text(if (ds.loading) T("Loading…") else T("No matches of your competitions on this day"), color = Tone.muted, modifier = Modifier.padding(16.dp))
            }
            SportLogic.mineFirst(d.leagues).forEach { lg ->
                item(key = "l-${lg.id}") { LeagueHead(lg) { model.openTable(lg.id, lg.name) } }
                items(lg.matches, key = { "m-${lg.id}-${it.id}" }) { m -> MatchLine(m, show) { model.openMatch(m) } }
            }
        }
    }
}

@Composable
private fun LeagueHead(lg: SportLeague, openTable: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 22.dp); Spacer(Modifier.width(8.dp)) }
        Text(SportLogic.leagueTitle(lg), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (lg.table) TextButton(onClick = openTable) { Text("📊 " + SportLogic.tableLabel(lg)) }
    }
}

/** A match of the day list: clock | home + crest | score | crest + away, the channel under it. */
@Composable
private fun MatchLine(m: SportMatch, show: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).glass(shape).clip(shape).clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(52.dp)) { MatchClockText(m, 13.sp) }
            Text(SportLogic.mineMark(m) + m.home.name, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, fontWeight = if (m.mine) FontWeight.SemiBold else FontWeight.Normal)
            Spacer(Modifier.width(6.dp)); Crest(m.home, 22.dp)
            ScoreText(m, show, 15.sp, Modifier.width(58.dp))
            Crest(m.away, 22.dp); Spacer(Modifier.width(6.dp))
            Text(m.away.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
        val ch = SportLogic.channelLine(m, "")
        val rec = SportLogic.spoilerMark(m) ?: TodayLogic.recordMark(m.recording)
        if (ch.isNotBlank() || rec != null) Row(Modifier.padding(start = 52.dp, top = 2.dp)) {
            if (ch.isNotBlank()) Text("📺 $ch", style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            else Spacer(Modifier.weight(1f))
            rec?.let { Text(it, color = Tone.live, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

// --- Today: "Games of today" ------------------------------------------------------------------------------------

/** Today: "Games of today" (one row per league, the table at the end), the scores button and "All sport". */
internal fun LazyListScope.gamesBlock(state: AppState, leagues: List<SportLeague>, show: Boolean, openSport: () -> Unit) {
    if (leagues.isEmpty()) return
    item(key = "g_head") {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(T("Games of today"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            ScoresButton(state)
            TextButton(onClick = { state.sport.openDay(); openSport() }) { Text("⚽ " + T("All sport")) }
        }
    }
    SportLogic.mineFirst(leagues).forEach { lg ->
        item(key = "g_l_${lg.id}") {
            Column {
                Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 18.dp); Spacer(Modifier.width(6.dp)) }
                    Text(SportLogic.leagueTitle(lg), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(lg.matches, key = { "g-${it.id}" }) { m -> GameCard(m, show) { state.sport.openMatch(m); openSport() } }
                    if (lg.table) item(key = "gt-${lg.id}") {
                        val shape = RoundedCornerShape(14.dp)
                        Column(Modifier.width(110.dp).height(118.dp).glass(shape).clip(shape).clickable { state.sport.openTable(lg.id, lg.name); openSport() }
                            .padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text("📊", fontSize = 26.sp)
                            Text(SportLogic.tableLabel(lg), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

/** A match in a league row of Today. */
@Composable
private fun GameCard(m: SportMatch, show: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(220.dp).height(118.dp).glass(shape).clip(shape).clickable(onClick = onClick).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MatchClockText(m, 13.sp)
            Spacer(Modifier.weight(1f))
            if (m.mine) Text("★ ", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
            if (m.spoiler) Text("🎞", fontSize = 12.sp)
            else TodayLogic.recordMark(m.recording)?.let { Text("⏺", color = Tone.live, fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Crest(m.home, 28.dp)
                Text(m.home.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ScoreText(m, show, 16.sp, Modifier.width(56.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Crest(m.away, 28.dp)
                Text(m.away.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(if (m.channels.isNotEmpty()) "📺 " + SportLogic.channelLine(m) else T("Not in your channels"), style = MaterialTheme.typography.labelSmall,
            color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// --- the table ------------------------------------------------------------------------------------------------------

@Composable
private fun SportTablePage(state: AppState) {
    val model = state.sport
    val ts by model.table.collectAsState()
    val show by state.showScores.collectAsState()
    val s = ts ?: return
    val t = s.table
    Column(Modifier.fillMaxSize()) {
        AppBar(s.name + " · " + T("Table"), subtitle = if (t?.live == true && !t.spoiler) "● " + T("LIVE") else null, navigationIcon = { BackIcon { model.back() } }) {
            ScoresButton(state)
        }
        if (t == null) { Text(s.error ?: T("Loading…"), color = Tone.muted, modifier = Modifier.padding(16.dp)); return@Column }
        val showLive = SportLogic.showLiveTable(t, show)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp)) {
            SportLogic.tableNote(t, show)?.let { note -> item(key = "note") {
                Text(note, style = MaterialTheme.typography.bodySmall, color = Tone.muted, modifier = Modifier.padding(8.dp))
            } }
            t.groups.forEachIndexed { gi, g ->
                if (g.name.isNotBlank() && t.groups.size > 1) item(key = "g$gi") { SectionTitle(g.name) }
                item(key = "h$gi") { TableLine(SportLogic.tableHeads(showLive), null, showLive, head = true) }
                SportLogic.tableAsShown(g.rows, showLive).forEachIndexed { i, r ->
                    item(key = "r$gi-$i") { TableLine(emptyList(), r, showLive) }
                }
                val zones = SportLogic.zones(g.rows)
                if (zones.isNotEmpty()) item(key = "z$gi") {
                    FlowRow2 {
                        zones.forEach { z ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp, top = 6.dp)) {
                                Box(Modifier.size(10.dp).background(SportColors.of(z.color) ?: Color.Gray, RoundedCornerShape(2.dp)))
                                Text(" " + z.label, style = MaterialTheme.typography.labelSmall, color = Tone.muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRow2(content: @Composable () -> Unit) = FlowRow(Modifier.padding(8.dp)) { content() }

/** One line of the table (or its head): #, crest, team, P W D L, goals, +/-, Pts, Now. */
@Composable
private fun TableLine(heads: List<String>, r: TableRow?, showLive: Boolean, head: Boolean = false) {
    val small = MaterialTheme.typography.labelMedium
    @Composable fun cell(text: String, w: Int, bold: Boolean = false, color: Color = Color.Unspecified) =
        Text(text, style = small, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color, textAlign = TextAlign.Center,
            maxLines = 1, modifier = Modifier.width(w.dp))
    val zone = r?.zone?.let { SportColors.of(it.color) }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).then(if (r?.live != null && showLive) Modifier.background(Color(0x22FF5A5F), RoundedCornerShape(4.dp)) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(20.dp).background(zone ?: Color.Transparent))
        if (head) {
            val h = heads
            cell(h[0], 22, color = Tone.muted); Spacer(Modifier.width(22.dp))
            Text(h[2], style = small, color = Tone.muted, modifier = Modifier.weight(1f).padding(start = 4.dp))
            listOf(h[3], h[4], h[5], h[6]).forEach { cell(it, 20, color = Tone.muted) }
            cell(h[7], 40, color = Tone.muted); cell(h[8], 28, color = Tone.muted); cell(h[9], 26, color = Tone.muted)
            if (showLive) cell(h[10], 56, color = Tone.muted)
            return@Row
        }
        r ?: return@Row
        cell("${r.rank}", 22)
        CrestImage(r.logo, r.short.ifBlank { r.team }, 18.dp); Spacer(Modifier.width(4.dp))
        Text(r.team, style = small, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 4.dp))
        listOf(r.played, r.won, r.drawn, r.lost).forEach { cell("$it", 20) }
        cell("${r.gf}:${r.ga}", 40); cell(SportLogic.goalDiff(r.gd), 28); cell("${r.points}", 26, bold = true)
        if (showLive) Row(Modifier.width(56.dp), horizontalArrangement = Arrangement.Center) {
            r.live?.let { l -> Text(l.score, style = small, fontWeight = FontWeight.Bold, color = SportColors.result(l.result)) }
            if (r.move != 0) Text(" " + SportLogic.moveText(r.move), style = small, color = if (r.move > 0) SportColors.win else SportColors.loss)
        }
    }
}

// --- the match page -------------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SportMatchPage(state: AppState) {
    val model = state.sport
    val ms by model.match.collectAsState()
    val showSetting by state.showScores.collectAsState()
    val reminders by state.reminders.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = ms ?: return
    val m = s.match
    val page = s.page
    // the page ended a spoiler (a recorded match not watched): ask first before the score shows
    var revealed by remember(s.id) { mutableStateOf(false) }
    val ask = page?.wasSpoiler == true && showSetting && !revealed
    val show = showSetting && !ask
    val hidden = SportLogic.hidden(m, show)
    val d = page?.details
    Column(Modifier.fillMaxSize()) {
        AppBar(m.leagueName.ifBlank { T("Sport") }, navigationIcon = { BackIcon { model.back() } })
        val nextSt = uk.berrie.tv.ui.common.rememberStreamsStatus(state, SportPlay.nextTo(state, m) != null)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item(key = "hero") { Hero(m, show) }
            if (ask) item(key = "spoiler") {
                Block(T("You recorded this match")) {
                    Text(T("Show the score?"), color = Tone.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        SportLogic.watchableRecording(m)?.let { r -> Button(onClick = { SportPlay.recording(ctx, m, r) }) { Text("▶ " + T("Watch recording")) } }
                        OutlinedButton(onClick = { revealed = true }) { Text("👁 " + T("Show")) }
                    }
                }
            }
            item(key = "actions") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    SportLogic.watchableRecording(m)?.let { r -> Button(onClick = { SportPlay.recording(ctx, m, r) }) { Text("▶ " + T("Watch recording")) } }
                    SportLogic.watchLabel(m)?.let { label -> Button(onClick = { SportPlay.watch(ctx, state, m) }) { Text("▶ $label") } }
                    SportPlay.nextTo(state, m)?.let { g ->
                        val pa = SportPlay.nextToAvail(nextSt, state, m, g)
                        OutlinedButton(onClick = { SportPlay.nextToPress(ctx, state, m, g, pa) }) {
                            Column(Modifier.alpha(if (pa.ok) 1f else .5f)) {
                                Text(SportPlay.nextToLabel(g, pa))
                                if (!pa.ok && pa.reason.isNotBlank()) Text(pa.reason, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                    val now = Fmt.now()
                    when (TodayLogic.recordAction(m.programId, SportLogic.endOf(m), m.recording, now)) {
                        RecordAction.RECORD -> OutlinedButton(onClick = { scope.launch { state.say(TodayActions.record(state, m.programId!!, m.title)) } }) { Text("● " + T("Record")) }
                        RecordAction.CANCEL, RecordAction.STOP -> OutlinedButton(onClick = { scope.launch { state.say(TodayActions.cancel(state, m.programId!!, m.recording!!, m.title)) } }) {
                            Text(if (m.recording?.state == "recording") T("Stop recording") else T("Cancel recording"), color = Tone.live)
                        }
                        RecordAction.NONE -> {}
                    }
                    SportLogic.programme(m)?.takeIf { m.kickoff > now + 60 }?.let { p ->
                        val on = reminders.any { it.programmeId == p.id }
                        OutlinedButton(onClick = { scope.launch { state.say(state.toggleReminder(p)) } }) { Text(if (on) T("Reminder on") else T("Remind me")) }
                    }
                    if (m.state != "pre" && !ask) OutlinedButton(onClick = { state.toggleScores() }) { Text(if (show) "🙈 " + T("Hide scores") else "👁 " + T("Show scores")) }
                    if (page?.hasTable == true) OutlinedButton(onClick = { model.openTable(m.league, m.leagueName) }) { Text("📊 " + T("Table")) }
                }
            }
            item(key = "ch") {
                Block(T("Where to watch")) {
                    Text(if (m.channels.isNotEmpty()) SportLogic.channelsWithTime(m) else T("This match is not in your channels (not in the guide)"),
                        style = MaterialTheme.typography.bodyMedium, color = Tone.muted)
                    TodayLogic.recordMark(m.recording)?.let { Text(it, color = Tone.live, style = MaterialTheme.typography.labelMedium) }
                }
            }
            if (page == null) { item(key = "wait") { Text(T("Loading…"), color = Tone.muted, modifier = Modifier.padding(8.dp)) }; return@LazyColumn }
            if (page.prediction != null || d?.odds != null) item(key = "pred") {
                Block(T("Who wins?")) {
                    page.prediction?.let { ChancesBar(SportLogic.predictionLabel(m, it), it, Tone.muted) }
                    d?.odds?.let { ChancesBar(SportLogic.oddsLabel(it), it, Tone.muted) }
                }
            }
            if (page.facts.isNotEmpty()) item(key = "facts") {
                Block(T("Good to know")) { page.facts.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) } }
            }
            val form = d?.form
            if (form != null && (form.home.isNotEmpty() || form.away.isNotEmpty())) item(key = "form") {
                Block(T("Form: the last 5")) {
                    listOf(m.home.name to form.home, m.away.name to form.away).forEach { (name, games) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(110.dp))
                            games.forEach { uk.berrie.tv.ui.common.WdlChip(it.result) }
                        }
                        Text(SportLogic.formLine(games), style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            SportLogic.hiddenNote(m, show)?.let { note -> item(key = "hidden") { Block(T("Goals, cards and stats")) { Text(note, color = Tone.muted) } } }
            if (!hidden) {
                val tl = SportLogic.timeline(d)
                if (tl.isNotEmpty()) item(key = "events") {
                    Block(T("Timeline")) {
                        tl.forEach { e ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = if (e.team == "away") Arrangement.End else Arrangement.Start) {
                                Text(e.minute, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 6.dp))
                                Text(e.icon + " " + e.text, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (d?.stats?.isNotEmpty() == true) item(key = "stats") { Block(T("Stats")) { d.stats.forEach { StatBar(it) } } }
                if (d?.commentary?.isNotEmpty() == true) item(key = "comm") {
                    Block(if (m.state == "in") T("Live commentary") else T("Commentary")) {
                        d.commentary.take(8).forEach { c ->
                            Text((if (c.minute.isNotBlank()) c.minute + " " else "") + c.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                        }
                    }
                }
            }
            if (d?.lineups?.isNotEmpty() == true) item(key = "lineups") {
                Block(T("Lineups")) {
                    listOf("home", "away").mapNotNull { sd -> d.lineups.firstOrNull { it.team == sd } }.forEach { lu ->
                        Text(if (lu.team == "home") m.home.name else m.away.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
                        Pitch(lu, Modifier.fillMaxWidth())
                    }
                }
            }
            val h2h = SportLogic.h2hGames(m, hidden)
            if (d?.h2h != null && d.h2h.games.isNotEmpty()) item(key = "h2h") {
                Block(T("Head to head")) {
                    if (d.h2h.summary.isNotBlank()) Text(d.h2h.summary, color = Tone.muted, style = MaterialTheme.typography.bodySmall)
                    h2h.forEach { g -> Text(g.date + "   " + g.home + "  " + g.score + "  " + g.away, style = MaterialTheme.typography.bodySmall) }
                }
            }
            val info = SportLogic.infoLine(d, hidden)
            if (info.isNotBlank()) item(key = "info") { Block(T("The match")) { Text(info, style = MaterialTheme.typography.bodySmall, color = Tone.muted) } }
        }
    }
}

@Composable
private fun Hero(m: SportMatch, show: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).glass(shape).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        HeroTeam(m.home, m.tableRows.home?.rank, Modifier.weight(1f))
        Column(Modifier.weight(1.2f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(SportLogic.heroLine(m), style = MaterialTheme.typography.labelSmall, color = Tone.muted, textAlign = TextAlign.Center)
            ScoreText(m, show, 32.sp)
            MatchClockText(m, 14.sp)
            if (m.note.isNotBlank()) Text(m.note, style = MaterialTheme.typography.labelSmall, color = Tone.muted, textAlign = TextAlign.Center)
        }
        HeroTeam(m.away, m.tableRows.away?.rank, Modifier.weight(1f))
    }
}

@Composable
private fun HeroTeam(t: uk.berrie.tv.data.SportTeam, rank: Int?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Crest(t, 56.dp)
        Text(t.name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        rank?.let { Text("#$it", style = MaterialTheme.typography.labelSmall, color = Tone.muted) }
    }
}

@Composable
private fun Block(title: String, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).glass(shape).padding(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 6.dp))
        content()
    }
}
