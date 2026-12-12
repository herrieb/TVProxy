package uk.berrie.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.T
import uk.berrie.tv.data.AdultItem
import uk.berrie.tv.data.AdultPin
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Continue
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.Series
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TodayFor
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.TonightFilm
import uk.berrie.tv.data.WeatherKind
import uk.berrie.tv.player.PlayerActivity
import uk.berrie.tv.ui.common.AdultBrowser
import uk.berrie.tv.ui.common.AdultSearchEffect
import uk.berrie.tv.ui.common.ChangePinDialog
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.OnResume
import uk.berrie.tv.ui.common.Palette
import uk.berrie.tv.ui.common.PosterGradient
import uk.berrie.tv.ui.common.StationLogo
import uk.berrie.tv.ui.common.TodayActions
import uk.berrie.tv.ui.common.UnlockDialog
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.icon
import uk.berrie.tv.ui.common.tint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// Android TV: Today (the first tab, rows that scroll sideways), Films → Series with a show page,
// and the locked Adult tab. The phone has the same in ui/phone (TodayScreen, SeriesScreen, AdultScreen).

// the day in the profile's language (G6)
private val dateFmt get() = DateTimeFormatter.ofPattern("EEEE d MMMM", uk.berrie.tv.data.I18n.locale())

/** A poster with a title and a line under it (continue watching, films tonight, series). */
@Composable
private fun PosterTile(f: Film, poster: String?, title: String, sub: String, badge: String? = null, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(150.dp), focusedScale = 1.06f) {
        Column(Modifier.padding(8.dp)) {
            Box {
                FilmPoster(f, poster, Modifier.fillMaxWidth(), corner = 10.dp, titleSize = 15.sp, badges = f.progress != null)
                badge?.let {
                    Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(Color(0xD90D1220), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            Text(sub, color = Palette.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** One row of Today: its title and the cards sideways (only when there is something in it). */
private fun <T> LazyListScope.todayRow(key: String, title: String, items: List<T>, itemKey: (Int, T) -> Any, card: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    item(key = "row_$key") {
        Column {
            RowTitle(title)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                itemsIndexed(items, key = { i, x -> itemKey(i, x) }) { _, x -> card(x) }
            }
        }
    }
}

/** A card of Last watched: a channel or a station; or the Clear card. */
private sealed interface RecentCard {
    data class Live(val g: uk.berrie.tv.data.ChannelGroup) : RecentCard
    data class Radio(val st: uk.berrie.tv.data.RadioStation) : RecentCard
    data object Clear : RecentCard
}

@Composable
internal fun TodayTab(state: AppState, open: (TvPage) -> Unit) {
    val today by state.today.collectAsState()
    val showScores by state.showScores.collectAsState()
    val cont by state.continueItems.collectAsState()
    val groups by state.groups.collectAsState()
    val watch by state.watch.collectAsState()
    val stations by state.radio.collectAsState()
    val settings by state.settings.collectAsState()
    val library by state.library.collectAsState()
    val recent by state.recent.collectAsState()
    val hours by state.watchHours.collectAsState()
    val profile by state.profile.collectAsState()
    val profiles by state.profiles.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // the clock: what ended since the page was loaded goes, the greeting follows the hour
    var now by remember { mutableStateOf(Fmt.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(AppState.TODAY_EVERY_MS)
            state.refreshToday(withContinue = false)
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Fmt.now() } }
    OnResume { now = Fmt.now(); state.launch { if (state.todayDue()) state.refreshToday() else state.refreshContinue() } }
    val live = remember(groups, watch) { Favourites.order(groups.filter { it.favorite }, watch, Fmt.now()).flatMap { it.items }.take(24) }
    val radioRow = remember(stations, settings.lastStationId) { TodayLogic.radioRow(stations.orEmpty(), settings.lastStationId) }
    val last = remember(recent, groups, stations) {
        val items = TodayFor.lastWatched(recent) { r ->
            if (r.kind == "live") groups.firstOrNull { it.key == r.id }?.let { RecentCard.Live(it) }
            else stations.orEmpty().firstOrNull { it.id.toString() == r.id }?.let { RecentCard.Radio(it) }
        }
        if (items.isEmpty()) emptyList() else items + RecentCard.Clear
    }
    val usual = remember(hours, groups, now) {
        TodayFor.usualNow(hours, now).mapNotNull { k -> groups.firstOrNull { it.key == k } }.takeIf { it.size >= TodayFor.USUAL_ROW_MIN } ?: emptyList()
    }
    val hello = remember(profile, profiles, now) { TodayFor.hello(state.currentProfile().name, java.time.LocalTime.now().hour) }
    val stationCard: @Composable (uk.berrie.tv.data.RadioStation) -> Unit = { st ->
        TvCard(onClick = { RadioActivity.start(ctx, st.id) }, modifier = Modifier.width(140.dp)) {
            Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                StationLogo(st, 80.dp)
                Text(st.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
    val skipped by state.review.skipped.collectAsState()
    val weekly = remember(today, skipped) { state.review.pick(today?.weeklyPick) }
    val t = today
    LazyColumn {
        item(key = "head") { Head(t, hello) }
        if (t == null) { item(key = "loading") { Text(T("Loading…"), color = Palette.muted) }; return@LazyColumn }
        todayRow("recent", T("Last watched"), last, { _, r ->
            when (r) { is RecentCard.Live -> "rl-${r.g.key}"; is RecentCard.Radio -> "rr-${r.st.id}"; RecentCard.Clear -> "r-clear" }
        }) { r ->
            when (r) {
                is RecentCard.Live -> ChannelCard(state, r.g)
                is RecentCard.Radio -> stationCard(r.st)
                RecentCard.Clear -> TvCard(onClick = { state.clearRecent() }, modifier = Modifier.width(120.dp).height(118.dp)) {
                    Column(Modifier.fillMaxSize().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text("✕", fontSize = 30.sp)
                        Text(T("Clear"), color = Palette.muted, fontSize = 13.sp)
                    }
                }
            }
        }
        todayRow("continue", T("Continue watching"), cont.orEmpty(), { _, c -> "c-${c.kind}-${c.id}" }) { c -> ContinueTile(c) { TodayActions.playContinue(ctx, state, c) } }
        if (TodayFor.tip(t, now) != null) item(key = "tip") { Tip(state, t, open) }
        val leagues = t.leagues
        if (leagues.all.isNotEmpty()) {
            item(key = "row_leagues") {
                Column {
                    RowTitle(T("Competitions"))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(6.dp)) {
                        items(leagues.all, key = { "lg-${it.id}" }) { c ->
                            val on = leagues.selected.contains(c.id)
                            LeagueChip(c.name, on) {
                                val sel = leagues.selected.toMutableList()
                                if (on) sel.remove(c.id) else sel.add(c.id)
                                if (sel.isNotEmpty()) scope.launch { state.setLeagues(sel) }
                            }
                        }
                    }
                }
            }
        }
        val games = t.games
        if (games != null) tvGamesBlock(state, games, showScores) { open(TvPage.SportP) }
        // with "games" (Sport): only the Formula 1 is left of the old matches list
        todayRow("matches", if (games != null) T("Formula 1") else T("Matches today"),
            if (games != null) uk.berrie.tv.data.SportLogic.f1(t, now) else TodayFor.matches(t, now), { i, m -> "m-${m.programId ?: i}" }) { m ->
            MatchCard(m) { if (m.live) TodayActions.watch(ctx, state, m.channelIds) else open(TvPage.MatchP(m)) }
        }
        // Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md)
        weekly?.let { p -> item(key = "weekly_pick") { TvWeeklyPick(state, p) } }
        t.review?.takeIf { it.available && it.year > 0 }?.let { o -> item(key = "review") { TvReviewCard(o) { open(TvPage.ReviewP(o.year)) } } }
        todayRow("nathigh", T("Highlights: the national teams"), t.nationalHighlights, { i, m -> "nh-${m.programId ?: i}" }) { m ->
            MatchCard(m) { if (m.live) TodayActions.watch(ctx, state, m.channelIds) else open(TvPage.MatchP(m)) }
        }
        todayRow("live", T("Live now"), live, { _, g -> g.key }) { g -> ChannelCard(state, g) }
        todayRow("usual", T("Usually on now"), usual, { _, g -> "u-" + g.key }) { g -> ChannelCard(state, g) }
        todayRow("films", T("Films tonight"), TodayFor.films(t, now), { i, f -> "ft-${f.programId ?: i}" }) { f ->
            val mark = when {
                f.recording != null -> "⏺"
                TodayLogic.isOn(f.start, f.end, Fmt.now()) -> T("● now")
                else -> null
            }
            PosterTile(TodayActions.posterFilm("ft", f.title, f.poster), f.poster.ifBlank { null }, f.title,
                "${Fmt.time(f.start)} · ${TodayLogic.channelLabel(f.channel)}" + (f.rating?.let { " · ★ $it" } ?: ""), mark) { open(TvPage.TonightP(f)) }
        }
        todayRow("rtips", T("Berrie suggests recording"), TodayFor.recordTips(t, now), { i, f -> "rt-${f.programId ?: i}" }) { f ->
            val mark = when {
                f.recording != null -> "⏺"
                TodayLogic.isOn(f.start, f.end, Fmt.now()) -> T("● now")
                else -> null
            }
            PosterTile(TodayActions.posterFilm("rt", f.title, f.poster), f.poster.ifBlank { null }, f.title,
                "${Fmt.dayTime(f.start)} · ${TodayLogic.channelLabel(f.channel)}\n" + (TodayFor.tipWhy(f) ?: ""), mark) { open(TvPage.TonightP(f)) }
        }
        todayRow("highlight", T("Best film of the day: today and the next 2 days"), TodayFor.highlights(t), { _, h -> "hl-${h.id}" }) { h ->
            TvCard(onClick = { TodayActions.playHighlight(ctx, state, h) }, modifier = Modifier.width(560.dp), focusedScale = 1.02f) {
                Row(Modifier.padding(12.dp)) {
                    FilmPoster(TodayActions.posterFilm(h.id, h.title, h.poster), h.poster.ifBlank { null }, Modifier.width(96.dp), badges = false, titleSize = 13.sp)
                    Column(Modifier.padding(start = 16.dp)) {
                        val day = TodayFor.highlightDay(h.day, Fmt.now())
                        if (day.isNotEmpty()) Text(day.uppercase(), color = Palette.cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(h.title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(h.year.ifBlank { null }, h.rating?.let { "★ $it" }).joinToString(" · "), color = Palette.muted, fontSize = 13.sp)
                        if (h.overview.isNotBlank()) Text(h.overview, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        todayRow("recs", T("Recorded today and yesterday"), t.newRecordings, { _, n -> "nr-${n.id}" }) { n ->
            TvCard(onClick = {
                state.launch {
                    if (library?.any { it.id == n.id } != true) state.refreshLibrary()
                    state.library.value?.firstOrNull { it.id == n.id }?.let { open(TvPage.Rec(it)) } ?: state.say(T("This recording is not in the library yet"))
                }
            }, modifier = Modifier.width(300.dp).height(100.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(n.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                    Text(TodayFor.recordingLine(n, now), color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        todayRow("neweps", T("New episodes"), t.newEpisodes, { _, n -> "ne-" + n.showId }) { n ->
            PosterTile(TodayActions.posterFilm(n.showId, n.title, n.poster), n.poster.ifBlank { null }, n.title, TodayFor.newEpisodeLine(n),
                TodayFor.newBadge(n)) { TodayActions.playNewEpisode(ctx, state, n) }
        }
        t.suggestions.forEachIndexed { i, sr ->
            todayRow("sug$i", uk.berrie.tv.data.Picks.rowTitle(sr), sr.items, { _, x -> "sg-" + x.id }) { x ->
                PosterTile(TodayActions.posterFilm(x.id, x.title, x.poster), x.poster.ifBlank { null }, x.title, TodayFor.suggestionLine(x)) {
                    TodayActions.openSuggestion(ctx, state, x, details = { open(TvPage.FilmP(it)) }, show = { open(TvPage.ShowP(it.id)) })
                }
            }
        }
        // Berrie picks: help Berrie learn the taste (10 films at a time)
        todayRow("picks", T("Berrie picks"), listOf(Unit), { _, _ -> "pk-entry" }) {
            TvCard(onClick = { open(TvPage.PicksP) }, modifier = Modifier.width(520.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("👍 🤷 👎", fontSize = 26.sp)
                    Text(T("Help Berrie learn your taste"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    Text(T("10 films at a time: like it, don't like it or don't know it. Better suggestions for you."), color = Palette.muted, fontSize = 14.sp)
                }
            }
        }
        todayRow("radio", T("Radio"), radioRow, { _, st -> st.id }) { st -> stationCard(st) }
    }
}

@Composable
private fun Head(t: Today?, hello: String) {
    val date = runCatching { LocalDate.parse(t?.date) }.getOrNull() ?: LocalDate.now()
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(hello, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(dateFmt.format(date), color = Palette.muted, fontSize = 15.sp)
        }
        t?.weather?.let { w ->
            val kind = WeatherKind.of(w.code)
            Row(Modifier.glass(RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(kind.icon, w.text, tint = kind.tint, modifier = Modifier.size(44.dp))
                Column(Modifier.padding(start = 10.dp)) {
                    Text(TodayLogic.degrees(w.tempC) + if (w.place.isNotBlank()) " ${w.place}" else "", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(w.text.ifBlank { null },
                        if (w.minC != null && w.maxC != null) "${TodayLogic.degrees(w.minC)} / ${TodayLogic.degrees(w.maxC)}" else null,
                        w.rainMm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f mm", it) }).joinToString(" · "),
                        color = Palette.muted, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun Tip(state: AppState, t: Today, open: (TvPage) -> Unit) {
    val tip = t.tip ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val m = TodayLogic.tipMatch(t)
    val f = TodayLogic.tipFilm(t)
    val h = TodayLogic.tipHighlight(t)
    val now = Fmt.now()
    val first = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).glass(RoundedCornerShape(20.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tip.poster.isNotBlank()) FilmPoster(TodayActions.posterFilm("tip", tip.title, tip.poster), tip.poster, Modifier.width(90.dp).padding(end = 16.dp), badges = false)
        Column(Modifier.weight(1f)) {
            Text(T("Tip of the day") + if (tip.reason.isNotBlank()) " · ${tip.reason}" else "", color = Palette.cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(tip.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (tip.subtitle.isNotBlank()) Text(tip.subtitle, color = Palette.muted, fontSize = 14.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.focusRequester(first)) {
            when {
                h != null -> TvButton(TvStyle.Primary, onClick = { TodayActions.playHighlight(ctx, state, h) }) { Text(T("▶ Watch")) }
                m != null || f != null -> {
                    val on = m?.live ?: (f != null && TodayLogic.isOn(f.start, f.end, now))
                    val programId = m?.programId ?: f?.programId
                    val rec = m?.recording ?: f?.recording
                    if (on) TvButton(TvStyle.Primary, onClick = { TodayActions.watch(ctx, state, m?.channelIds ?: listOfNotNull(f?.channelId)) }) { Text(T("▶ Watch")) }
                    when (TodayLogic.recordAction(programId, m?.end ?: f?.end ?: 0.0, rec, now)) {
                        RecordAction.RECORD -> TvButton(if (on) TvStyle.Secondary else TvStyle.Primary,
                            onClick = { scope.launch { state.say(TodayActions.record(state, programId!!, tip.title)) } }) { Text(T("● Record")) }
                        else -> TodayLogic.recordMark(rec)?.let { Text(it, color = Palette.red) }
                    }
                    if (m != null && !m.live) TvButton(TvStyle.Secondary, onClick = { open(TvPage.MatchP(m)) }) { Text(T("More")) }
                }
            }
        }
    }
}

@Composable
private fun ContinueTile(c: ContinueItem, onClick: () -> Unit) =
    PosterTile(TodayActions.posterFilm(c), c.poster.ifBlank { null }, c.title, Continue.subtitle(c), onClick = onClick)

/** One competition of the matches: a chip you switch on and off (the competitions you want to see). */
@Composable
private fun LeagueChip(name: String, on: Boolean, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(200.dp).height(56.dp), focusedScale = 1.06f) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (on) "✓ " else "", color = Palette.cyan, fontSize = 15.sp)
            Text(name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (on) Palette.cyan else Palette.muted)
        }
    }
}

@Composable
private fun MatchCard(m: Match, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(280.dp).height(124.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Fmt.time(m.start), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                if (m.live) Text("  " + T("● LIVE"), color = Palette.red, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                TodayLogic.recordMark(m.recording)?.let { Text(it, color = Palette.red, fontSize = 11.sp) }
            }
            Text(m.competition, color = Palette.cyan, fontSize = 12.sp, maxLines = 1)
            Text(m.teams, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            m.channels.firstOrNull()?.let { Text(TodayLogic.matchChannels(m), color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** Record / Cancel recording for a programme of Today ([rec] as it is now). */
@Composable
private fun RecordButtons(state: AppState, programId: Long?, end: Double, rec: ItemRecording?, title: String, primary: Boolean) {
    val scope = rememberCoroutineScope()
    when (TodayLogic.recordAction(programId, end, rec, Fmt.now())) {
        RecordAction.RECORD -> TvButton(if (primary) TvStyle.Primary else TvStyle.Secondary,
            onClick = { scope.launch { state.say(TodayActions.record(state, programId!!, title)) } }) { Text(T("● Record")) }
        RecordAction.CANCEL, RecordAction.STOP -> TvButton(TvStyle.Secondary,
            onClick = { scope.launch { state.say(TodayActions.cancel(state, programId!!, rec!!, title)) } }) {
            Text(if (rec?.state == "recording") T("Stop recording") else T("Cancel recording"))
        }
        RecordAction.NONE -> {}
    }
}

/** A match that is not on yet: Watch / Record / Cancel recording. */
@Composable
internal fun MatchPage(state: AppState, match: Match, back: () -> Unit) {
    val ctx = LocalContext.current
    val today by state.today.collectAsState()
    val m = today?.matches?.firstOrNull { it.programId != null && it.programId == match.programId } ?: match
    DetailFrame(m.title, listOf(m.competition, Fmt.dayTime(m.start) + "–" + Fmt.time(m.end), TodayLogic.matchChannelsWithTime(m))
        .filter { it.isNotBlank() }.joinToString(" · "), TodayLogic.recordMark(m.recording) ?: "") {
        TvButton(TvStyle.Primary, onClick = { TodayActions.watch(ctx, state, m.channelIds) }) { Text(T("▶ Watch")) }
        RecordButtons(state, m.programId, m.end, m.recording, m.title, primary = false)
        m.programId?.let { id -> m.channels.firstOrNull()?.let { c -> RemindButton(state, uk.berrie.tv.data.Programme(id, c.channelId, m.start, m.end, m.title)) } }
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
}

/** A film tonight: Watch (when on) / Record. */
@Composable
internal fun TonightPage(state: AppState, film: TonightFilm, back: () -> Unit) {
    val ctx = LocalContext.current
    val today by state.today.collectAsState()
    val f = TodayFor.programme(today, film)
    val on = TodayLogic.isOn(f.start, f.end, Fmt.now())
    val side: (@Composable () -> Unit)? = if (f.poster.isBlank()) null else ({
        FilmPoster(TodayActions.posterFilm("ft", f.title, f.poster), f.poster, Modifier.width(220.dp), corner = 14.dp, titleSize = 20.sp, badges = false)
    })
    DetailFrame(f.title + if (f.year.isNotBlank()) " (${f.year})" else "",
        listOfNotNull(f.channel, (if (f.reason.isNotBlank()) Fmt.dayTime(f.start) else Fmt.time(f.start)) + "–" + Fmt.time(f.end), f.genre.ifBlank { null }, f.rating?.let { "★ $it" }).joinToString(" · "),
        listOfNotNull(TodayLogic.recordMark(f.recording), TodayFor.tipWhy(f), f.overview.ifBlank { null }).joinToString("\n\n"), side = side, bodyLines = 9) {
        if (on) TvButton(TvStyle.Primary, onClick = { TodayActions.watch(ctx, state, listOfNotNull(f.channelId)) }) { Text(T("▶ Watch")) }
        RecordButtons(state, f.programId, f.end, f.recording, f.title, primary = !on)
        f.programId?.let { id -> f.channelId?.let { c -> RemindButton(state, uk.berrie.tv.data.Programme(id, c, f.start, f.end, f.title)) } }
        TvButton(TvStyle.Secondary, onClick = back) { Text(T("Back")) }
    }
}

// --- series ------------------------------------------------------------------------------------

/** Films → Series: the shows A–Z, a row of posters per first letter. */
internal fun LazyListScope.seriesRows(shows: List<SeriesShow>, query: String, open: (SeriesShow) -> Unit) {
    val sections = Series.aToZ(shows, query)
    if (sections.isEmpty()) item(key = "series_empty") {
        Text(if (query.isNotBlank()) T("Nothing matches “%s”", query) else T("No series"), color = Palette.muted, modifier = Modifier.padding(vertical = 12.dp))
    }
    items(sections, key = { "sl_" + it.title }) { sec ->
        Column {
            RowTitle("${sec.title} (${sec.items.size})")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(6.dp)) {
                items(sec.items, key = { it.id }) { s ->
                    PosterTile(TodayActions.posterFilm(s.id, s.title, s.poster), s.poster.ifBlank { null }, s.title, Series.infoLine(s)) { open(s) }
                }
            }
        }
    }
}

/** A show: poster, title, year, rating, overview, the season buttons (remembered per show), its episodes. */
@Composable
internal fun ShowPage(state: AppState, id: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val series by state.series.collectAsState()
    val settings by state.settings.collectAsState()
    val show = series?.items?.firstOrNull { it.id == id } ?: return Text(T("This show is gone"), color = Palette.muted)
    val season = Series.seasonFor(show, settings.seriesSeasons[show.id])
    val eps = remember(show, season) { Series.episodesOf(show, season) }
    val next = Series.firstUnwatched(eps) ?: eps.firstOrNull()
    val focus = remember { FocusRequester() }
    val trailer = uk.berrie.tv.data.DetailsLogic.trailerUrl(uk.berrie.tv.ui.common.rememberDetails(state, showId = show.id))
    val scope = rememberCoroutineScope()
    // opened: the new episodes of a followed show are seen
    LaunchedEffect(show.id) { state.seriesOpened(show) }
    Row(Modifier.fillMaxSize().padding(12.dp)) {
        Column(Modifier.width(260.dp)) {
            FilmPoster(TodayActions.posterFilm(show.id, show.title, show.poster), show.poster.ifBlank { null }, Modifier.width(220.dp), corner = 14.dp, badges = false)
            Text(show.title + if (show.year.isNotBlank()) " (${show.year})" else "", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
            Text(Series.infoLine(show), color = Palette.muted, fontSize = 13.sp)
            if (show.overview.isNotBlank()) Text(show.overview, fontSize = 13.sp, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        }
        Column(Modifier.weight(1f).padding(start = 24.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
                item(key = "back") { TvButton(TvStyle.Secondary, onClick = back) { Text(T("◀ Back")) } }
                item(key = "follow") {
                    TvButton(if (show.following) TvStyle.Primary else TvStyle.Secondary, onClick = { scope.launch { state.say(state.toggleFollow(show)) } }) {
                        Text(if (show.following) T("★ Following") else T("☆ Follow"))
                    }
                }
                trailer?.let { url -> item(key = "trailer") { TvButton(TvStyle.Secondary, onClick = { uk.berrie.tv.ui.common.openUrl(ctx, url) }) { Text(T("Trailer")) } } }
                items(show.seasons, key = { it.season }) { s -> TvChoice(s.season == season, T("Season ") + s.season) { state.rememberSeason(show.id, s.season) } }
            }
            if (eps.isEmpty()) Text(T("No episodes in this season"), color = Palette.muted, modifier = Modifier.padding(12.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(6.dp)) {
                items(eps, key = { it.id }) { ep ->
                    val pos = Series.resumeAt(ep)
                    TvCard(onClick = { PlayerActivity.episode(ctx, show, ep) }, focusedScale = 1.02f,
                        modifier = Modifier.fillMaxWidth().let { if (ep == next) it.focusRequester(focus) else it }) {
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(Series.episodeCode(ep), color = Palette.cyan, modifier = Modifier.width(110.dp))
                                Text(ep.title.ifBlank { T("Episode ") + ep.episode }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                when {
                                    ep.watched -> Text(T("✓ watched"), color = Palette.green, fontSize = 13.sp)
                                    pos != null -> Text(Fmt.duration(pos) + T(" watched"), color = Palette.cyan, fontSize = 13.sp)
                                    ep.id in show.newEpisodes -> Text(T("new"), color = Palette.red, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (pos != null) Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(Palette.surface2)) {
                                Box(Modifier.fillMaxWidth(Series.fraction(ep)).height(3.dp).background(Palette.cyan))
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(show.id, season) { delay(50); runCatching { focus.requestFocus() } }
}

// --- the locked Adult section --------------------------------------------------------------------

@Composable
internal fun AdultTab(state: AppState) {
    val info by state.adult.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val b = remember { AdultBrowser(state) }
    var unlock by remember { mutableStateOf(false) }
    var changePin by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.refreshAdult() }
    val cats = info.categories
    LaunchedEffect(cats) { if (b.category == null || cats.none { it.id == b.category }) cats.firstOrNull()?.let { b.load(it.id) } }
    AdultSearchEffect(b)
    if (!info.unlocked) {
        Column(Modifier.padding(24.dp)) {
            Text("🔒 " + T("Locked"), fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(T("Enter the PIN to open this section (until the app closes)."), color = Palette.muted, modifier = Modifier.padding(vertical = 12.dp))
            TvButton(TvStyle.Primary, onClick = { unlock = true }) { Text(T("Enter the PIN")) }
        }
    } else Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
            androidx.compose.material3.OutlinedTextField(value = b.query, onValueChange = { b.query = it }, singleLine = true, modifier = Modifier.width(380.dp),
                placeholder = { androidx.compose.material3.Text(T("Search the videos")) })
            TvButton(TvStyle.Secondary, onClick = { scope.launch { b.refresh() } }, enabled = !b.busy) { Text(if (b.busy) T("Refreshing…") else T("Refresh")) }
            TvButton(TvStyle.Secondary, onClick = { changePin = true }) { Text(T("Change PIN")) }
        }
        if (cats.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
            items(cats, key = { it.id }) { c -> TvChoice(c.id == b.category && b.query.length < 2, c.name) { b.query = ""; scope.launch { b.load(c.id) } } }
        }
        val items = b.items
        when {
            items == null -> Text(T("Loading…"), color = Palette.muted)
            items.isEmpty() -> Text(if (b.query.length >= 2) T("Nothing matches “%s”", b.query) else T("No videos yet: Refresh fills this category"), color = Palette.muted)
            else -> LazyVerticalGrid(GridCells.Adaptive(260.dp), contentPadding = PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                gridItems(items, key = { it.id }) { item -> AdultTile(item) { PlayerActivity.adult(ctx, item) } }
            }
        }
    }
    if (unlock) UnlockDialog(state, onUnlocked = { unlock = false }, onDismiss = { unlock = false })
    if (changePin) ChangePinDialog(state) { changePin = false }
}

@Composable
private fun AdultTile(item: AdultItem, onClick: () -> Unit) {
    TvCard(onClick = onClick, modifier = Modifier.width(250.dp), focusedScale = 1.05f) {
        Column(Modifier.padding(8.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(PosterGradient)) {
                if (item.poster.isNotBlank()) AsyncImage(item.poster, item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                val d = AdultPin.duration(item.durationS)
                if (d.isNotEmpty()) Text(d, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color(0xD90D1220), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
            Text(item.title, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
