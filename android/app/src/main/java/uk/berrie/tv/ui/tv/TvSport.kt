package uk.berrie.tv.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.SportLeague
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportSub
import uk.berrie.tv.data.SportTeam
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TableRow
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.ui.common.ChancesBar
import uk.berrie.tv.ui.common.Crest
import uk.berrie.tv.ui.common.CrestImage
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.MatchClockText
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.Pitch
import uk.berrie.tv.ui.common.ScoreText
import uk.berrie.tv.ui.common.SportColors
import uk.berrie.tv.ui.common.SportLiveRefresh
import uk.berrie.tv.ui.common.SportPlay
import uk.berrie.tv.ui.common.StatBar
import uk.berrie.tv.ui.common.TodayActions
import uk.berrie.tv.ui.common.WdlChip

// Sport on Android TV (webOS sportView, sportTableView, sportMatchView): everything is a card or a button, so the
// remote reaches every block and the page scrolls with it.

@Composable
private fun ScoresButton(state: AppState) {
    val show by state.showScores.collectAsState()
    TvButton(if (show) TvStyle.Selected else TvStyle.Secondary, onClick = { state.toggleScores() }) {
        Text(if (show) "🙈 " + T("Hide scores") else "👁 " + T("Show scores"))
    }
}

/** The Sport tab (or the full page opened from Today, [close] back to it). */
@Composable
internal fun TvSport(state: AppState, close: (() -> Unit)? = null) {
    val model = state.sport
    val sub by model.sub.collectAsState()
    var teams by remember { mutableStateOf(false) }
    SportLiveRefresh(model)
    LaunchedEffect(Unit) { state.follow.loadPrefs() }
    BackHandler(enabled = teams || sub != SportSub.DAY || close != null) {
        if (teams) teams = false else if (sub != SportSub.DAY) model.back() else close?.invoke()
    }
    if (teams) { TvMyTeams(state) { teams = false }; return }
    when (sub) {
        SportSub.DAY -> SportDay(state, autoFocus = close != null) { teams = true }
        SportSub.TABLE -> SportTablePage(state)
        SportSub.MATCH -> SportMatchPage(state, close)
    }
}

@Composable
private fun SportDay(state: AppState, autoFocus: Boolean, openTeams: () -> Unit) {
    val model = state.sport
    val ds by model.day.collectAsState()
    val show by state.showScores.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (ds.day == null && !ds.loading) model.loadDay(ds.date) }
    LaunchedEffect(ds.day != null) { if (autoFocus && ds.day != null) { delay(50); runCatching { focus.requestFocus() } } }
    val d = ds.day
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp)) {
        item(key = "head") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(T("Sport"), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                ScoresButton(state)
                TvButton(if (ds.all) TvStyle.Selected else TvStyle.Secondary, onClick = { model.toggleAll() }) {
                    Text(if (ds.all) T("My competitions") else T("All competitions"))
                }
                TvButton(TvStyle.Secondary, onClick = openTeams) { Text("★ " + T("My teams")) }
            }
        }
        item(key = "alerts") { TvGoalAlerts(state) }
        if (d == null) { item(key = "wait") { Text(ds.error ?: T("Loading…"), color = Palette.muted) }; return@LazyColumn }
        item(key = "days") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(d.days, key = { it.date }) { x ->
                    Box(if (x.date == d.date) Modifier.focusRequester(focus) else Modifier) {
                        TvChoice(x.date == d.date, SportLogic.dayChip(x, d.today)) { model.loadDay(x.date) }
                    }
                }
            }
        }
        if (d.leagues.isEmpty()) item(key = "none") {
            Text(if (ds.loading) T("Loading…") else T("No matches of your competitions on this day"), color = Palette.muted)
        }
        SportLogic.mineFirst(d.leagues).forEach { lg ->
            item(key = "l-${lg.id}") {
                Row(Modifier.padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 26.dp); Spacer(Modifier.width(10.dp)) }
                    Text(SportLogic.leagueTitle(lg), color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (lg.table) TvButton(TvStyle.Secondary, onClick = { model.openTable(lg.id, lg.name) }) { Text("📊 " + SportLogic.tableLabel(lg)) }
                }
            }
            items(lg.matches, key = { "m-${lg.id}-${it.id}" }) { m ->
                TvCard(onClick = { model.openMatch(m) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), focusedScale = 1.02f) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(80.dp)) { MatchClockText(m, 16.sp, Palette.text) }
                        Text(SportLogic.mineMark(m) + m.home.name, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            fontWeight = if (m.mine) FontWeight.SemiBold else FontWeight.Normal)
                        Spacer(Modifier.width(8.dp)); Crest(m.home, 30.dp)
                        ScoreText(m, show, 18.sp, Modifier.width(90.dp), Palette.text)
                        Crest(m.away, 30.dp); Spacer(Modifier.width(8.dp))
                        Text(m.away.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(if (m.channels.isNotEmpty()) "📺 " + SportLogic.channelLine(m) else "", color = Palette.muted, fontSize = 13.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.width(200.dp).padding(start = 12.dp))
                        (SportLogic.spoilerMark(m) ?: TodayLogic.recordMark(m.recording))?.let { Text(it, color = Palette.red, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

// --- Today: "Games of today" ------------------------------------------------------------------------------------

/** Today: "Games of today", a row per league with the table card at the end; [openSport] shows the Sport page. */
internal fun LazyListScope.tvGamesBlock(state: AppState, leagues: List<SportLeague>, show: Boolean, openSport: () -> Unit) {
    if (leagues.isEmpty()) return
    item(key = "g_head") {
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RowTitle(T("Games of today"))
            Spacer(Modifier.weight(1f))
            ScoresButton(state)
            TvButton(TvStyle.Secondary, onClick = { state.sport.openDay(); openSport() }) { Text("⚽ " + T("All sport")) }
        }
    }
    SportLogic.mineFirst(leagues).forEach { lg ->
        item(key = "g_l_${lg.id}") {
            Column {
                Row(Modifier.padding(top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (lg.logo.isNotBlank()) { CrestImage(lg.logo, lg.name, 20.dp); Spacer(Modifier.width(8.dp)) }
                    Text(SportLogic.leagueTitle(lg), color = Palette.muted, fontSize = 14.sp)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                    items(lg.matches, key = { "g-${it.id}" }) { m -> TvGameCard(m, show) { state.sport.openMatch(m); openSport() } }
                    if (lg.table) item(key = "gt-${lg.id}") {
                        TvCard(onClick = { state.sport.openTable(lg.id, lg.name); openSport() }, modifier = Modifier.width(140.dp).height(130.dp)) {
                            Column(Modifier.fillMaxSize().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Text("📊", fontSize = 30.sp)
                                Text(SportLogic.tableLabel(lg), textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvGameCard(m: SportMatch, show: Boolean, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(280.dp).height(130.dp)) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MatchClockText(m, 14.sp, Palette.text)
                Spacer(Modifier.weight(1f))
                if (m.mine) Text("★ ", color = Palette.cyan, fontSize = 12.sp)
                if (m.spoiler) Text("🎞", fontSize = 12.sp)
                else TodayLogic.recordMark(m.recording)?.let { Text("⏺", color = Palette.red, fontSize = 12.sp) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Crest(m.home, 30.dp); Text(m.home.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ScoreText(m, show, 18.sp, Modifier.width(70.dp), Palette.text)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Crest(m.away, 30.dp); Text(m.away.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(if (m.channels.isNotEmpty()) "📺 " + SportLogic.channelLine(m) else T("Not in your channels"), color = Palette.muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// --- the table ------------------------------------------------------------------------------------------------------

@Composable
private fun SportTablePage(state: AppState) {
    val model = state.sport
    val ts by model.table.collectAsState()
    val show by state.showScores.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() } }
    val s = ts ?: return
    val t = s.table
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp)) {
        item(key = "head") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.name + " · " + T("Table"), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (t?.live == true && !t.spoiler) Text("● " + T("LIVE"), color = SportColors.live, fontWeight = FontWeight.Bold)
                ScoresButton(state)
                Box(Modifier.focusRequester(focus)) { TvButton(TvStyle.Secondary, onClick = { model.back() }) { Text(T("◀ Back")) } }
            }
        }
        if (t == null) { item(key = "wait") { Text(s.error ?: T("Loading…"), color = Palette.muted) }; return@LazyColumn }
        val showLive = SportLogic.showLiveTable(t, show)
        SportLogic.tableNote(t, show)?.let { note -> item(key = "note") {
            Text(note, color = Palette.muted, modifier = Modifier.padding(vertical = 10.dp))
        } }
        t.groups.forEachIndexed { gi, g ->
            if (g.name.isNotBlank() && t.groups.size > 1) item(key = "g$gi") { RowTitle(g.name) }
            item(key = "h$gi") { TvTableLine(null, showLive, SportLogic.tableHeads(showLive)) }
            SportLogic.tableAsShown(g.rows, showLive).forEachIndexed { i, r ->
                item(key = "r$gi-$i") {
                    TvCard(onClick = {}, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), focusedScale = 1.01f) { TvTableLine(r, showLive, emptyList()) }
                }
            }
            val zones = SportLogic.zones(g.rows)
            if (zones.isNotEmpty()) item(key = "z$gi") {
                Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    zones.forEach { z ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).background(SportColors.of(z.color) ?: Color.Gray, RoundedCornerShape(2.dp)))
                            Text(" " + z.label, color = Palette.muted, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvTableLine(r: TableRow?, showLive: Boolean, heads: List<String>) {
    @Composable fun cell(text: String, w: Int, bold: Boolean = false, color: Color = Palette.text) =
        Text(text, fontSize = 15.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.width(w.dp))
    Row(Modifier.fillMaxWidth().padding(end = 10.dp, top = 4.dp, bottom = 4.dp).then(if (r?.live != null && showLive) Modifier.background(Color(0x22FF5A5F)) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(6.dp).height(24.dp).background(r?.zone?.let { SportColors.of(it.color) } ?: Color.Transparent))
        if (r == null) {
            val h = heads
            cell(h[0], 40, color = Palette.muted); Spacer(Modifier.width(30.dp))
            Text(h[2], color = Palette.muted, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 8.dp))
            listOf(h[3], h[4], h[5], h[6]).forEach { cell(it, 44, color = Palette.muted) }
            cell(h[7], 80, color = Palette.muted); cell(h[8], 56, color = Palette.muted); cell(h[9], 56, color = Palette.muted)
            if (showLive) cell(h[10], 110, color = Palette.muted)
            return@Row
        }
        cell("${r.rank}", 40)
        CrestImage(r.logo, r.short.ifBlank { r.team }, 26.dp); Spacer(Modifier.width(4.dp))
        Text(r.team, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
        listOf(r.played, r.won, r.drawn, r.lost).forEach { cell("$it", 44) }
        cell("${r.gf}:${r.ga}", 80); cell(SportLogic.goalDiff(r.gd), 56); cell("${r.points}", 56, bold = true)
        if (showLive) Row(Modifier.width(110.dp), horizontalArrangement = Arrangement.Center) {
            r.live?.let { l -> Text(l.score, fontWeight = FontWeight.Bold, color = SportColors.result(l.result), fontSize = 15.sp) }
            if (r.move != 0) Text(" " + SportLogic.moveText(r.move), fontSize = 15.sp, color = if (r.move > 0) SportColors.win else SportColors.loss)
        }
    }
}

// --- the match page -------------------------------------------------------------------------------------------------

@Composable
private fun SportMatchPage(state: AppState, close: (() -> Unit)?) {
    val model = state.sport
    val ms by model.match.collectAsState()
    val showSetting by state.showScores.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { focus.requestFocus() } }
    val s = ms ?: return
    val m = s.match
    val page = s.page
    // the page ended a spoiler (a recorded match not watched): ask first before the score shows
    var revealed by remember(s.id) { mutableStateOf(false) }
    val ask = page?.wasSpoiler == true && showSetting && !revealed
    val show = showSetting && !ask
    val d = page?.details
    val hidden = SportLogic.hidden(m, show)
    val nextSt = uk.berrie.tv.ui.common.rememberStreamsStatus(state, SportPlay.nextTo(state, m) != null)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "hero") { TvHero(m, show) }
        if (ask) item(key = "spoiler") {
            Block(T("You recorded this match")) {
                Text(T("Show the score?"), color = Palette.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                    SportLogic.watchableRecording(m)?.let { r -> TvButton(TvStyle.Primary, onClick = { SportPlay.recording(ctx, m, r) }) { Text("▶ " + T("Watch recording")) } }
                    TvButton(TvStyle.Secondary, onClick = { revealed = true }) { Text("👁 " + T("Show")) }
                }
            }
        }
        item(key = "actions") {
            Row(Modifier.focusRequester(focus), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SportLogic.watchableRecording(m)?.let { r -> TvButton(TvStyle.Primary, onClick = { SportPlay.recording(ctx, m, r) }) { Text("▶ " + T("Watch recording")) } }
                SportLogic.watchLabel(m)?.let { label -> TvButton(TvStyle.Primary, onClick = { SportPlay.watch(ctx, state, m) }) { Text("▶ $label") } }
                SportPlay.nextTo(state, m)?.let { g ->
                    val pa = SportPlay.nextToAvail(nextSt, state, m, g)
                    TvButton(TvStyle.Secondary, onClick = { SportPlay.nextToPress(ctx, state, m, g, pa) }) {
                        Column(Modifier.alpha(if (pa.ok) 1f else .5f)) {
                            Text(SportPlay.nextToLabel(g, pa))
                            if (!pa.ok && pa.reason.isNotBlank()) Text(pa.reason, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
                when (TodayLogic.recordAction(m.programId, SportLogic.endOf(m), m.recording, Fmt.now())) {
                    RecordAction.RECORD -> TvButton(TvStyle.Secondary, onClick = { scope.launch { state.say(TodayActions.record(state, m.programId!!, m.title)) } }) { Text(T("● Record")) }
                    RecordAction.CANCEL, RecordAction.STOP -> TvButton(TvStyle.Secondary, onClick = { scope.launch { state.say(TodayActions.cancel(state, m.programId!!, m.recording!!, m.title)) } }) {
                        Text(if (m.recording?.state == "recording") T("Stop recording") else T("Cancel recording"))
                    }
                    RecordAction.NONE -> {}
                }
                SportLogic.programme(m)?.takeIf { m.kickoff > Fmt.now() + 60 }?.let { RemindButton(state, it) }
                if (m.state != "pre" && !ask) ScoresButton(state)
                if (page?.hasTable == true) TvButton(TvStyle.Secondary, onClick = { model.openTable(m.league, m.leagueName) }) { Text("📊 " + T("Table")) }
                TvButton(TvStyle.Secondary, onClick = { model.back() }) { Text(T("◀ Back")) }
            }
        }
        item(key = "ch") {
            Block(T("Where to watch")) {
                Text(if (m.channels.isNotEmpty()) SportLogic.channelsWithTime(m) else T("This match is not in your channels (not in the guide)"), color = Palette.muted)
                TodayLogic.recordMark(m.recording)?.let { Text(it, color = Palette.red, fontSize = 13.sp) }
            }
        }
        if (page == null) { item(key = "wait") { Text(T("Loading…"), color = Palette.muted) }; return@LazyColumn }
        if (page.prediction != null || d?.odds != null) item(key = "pred") {
            Block(T("Who wins?")) {
                page.prediction?.let { ChancesBar(SportLogic.predictionLabel(m, it), it, Palette.muted) }
                d?.odds?.let { ChancesBar(SportLogic.oddsLabel(it), it, Palette.muted) }
            }
        }
        if (page.facts.isNotEmpty()) item(key = "facts") { Block(T("Good to know")) { page.facts.forEach { Text("• $it") } } }
        val form = d?.form
        if (form != null && (form.home.isNotEmpty() || form.away.isNotEmpty())) item(key = "form") {
            Block(T("Form: the last 5")) {
                listOf(m.home.name to form.home, m.away.name to form.away).forEach { (name, games) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(220.dp))
                        games.forEach { WdlChip(it.result) }
                        Text("  " + SportLogic.formLine(games), color = Palette.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        SportLogic.hiddenNote(m, show)?.let { note -> item(key = "hidden") { Block(T("Goals, cards and stats")) { Text(note, color = Palette.muted) } } }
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
            if (d?.stats?.isNotEmpty() == true) item(key = "stats") { Block(T("Stats")) { d.stats.forEach { StatBar(it, Palette.text) } } }
            if (d?.commentary?.isNotEmpty() == true) item(key = "comm") {
                Block(if (m.state == "in") T("Live commentary") else T("Commentary")) {
                    d.commentary.take(8).forEach { c -> Text((if (c.minute.isNotBlank()) c.minute + " " else "") + c.text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp)) }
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
                if (d.h2h.summary.isNotBlank()) Text(d.h2h.summary, color = Palette.muted)
                SportLogic.h2hGames(m, hidden).forEach { g -> Text(g.date + "    " + g.home + "  " + g.score + "  " + g.away, fontSize = 14.sp) }
            }
        }
        val info = SportLogic.infoLine(d, hidden)
        if (info.isNotBlank()) item(key = "info") { Block(T("The match")) { Text(info, color = Palette.muted) } }
    }
}

@Composable
private fun TvHero(m: SportMatch, show: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TvHeroTeam(m.home, m.tableRows.home?.rank, Modifier.weight(1f))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(SportLogic.heroLine(m), color = Palette.muted, textAlign = TextAlign.Center)
            ScoreText(m, show, 48.sp, color = Palette.text)
            MatchClockText(m, 18.sp, Palette.text)
            if (m.note.isNotBlank()) Text(m.note, color = Palette.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        TvHeroTeam(m.away, m.tableRows.away?.rank, Modifier.weight(1f))
    }
}

@Composable
private fun TvHeroTeam(t: SportTeam, rank: Int?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Crest(t, 84.dp)
        Text(t.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        rank?.let { Text("#$it", color = Palette.muted) }
    }
}

/** A block of the match page: a card the remote can stop on, so the page scrolls with it. */
@Composable
private fun Block(title: String, content: @Composable ColumnScope.() -> Unit) {
    TvCard(onClick = {}, modifier = Modifier.fillMaxWidth(), focusedScale = 1.01f) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Palette.cyan, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
            content()
        }
    }
}
