package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.TodayFor
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Continue
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.TonightFilm
import uk.berrie.tv.data.Weather
import uk.berrie.tv.data.WeatherKind
import uk.berrie.tv.player.RadioPlayer
import uk.berrie.tv.ui.common.FilmPoster
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.common.OnResume
import uk.berrie.tv.ui.common.StationLogo
import uk.berrie.tv.ui.common.TodayActions
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.icon
import uk.berrie.tv.ui.common.tint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A programme of the Today page that opened the sheet (a match or a film tonight). */
private sealed interface TodayPick {
    data class M(val m: Match) : TodayPick
    data class F(val f: TonightFilm) : TodayPick
}

/**
 * Today, the first screen, for the one watching: a greeting, Last watched, Continue watching, the tip of the
 * day, the matches, the favourites on now, Usually on now, the films tonight, the best film of the day, the
 * recordings of today and yesterday, new episodes of followed series, "Because you watched" and the radio.
 * /today when it opens and every 5 minutes while open; /continue each time it shows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(state: AppState, openPicks: () -> Unit = {}, openSport: () -> Unit = {}, openRecordings: () -> Unit) {
    val today by state.today.collectAsState()
    val cont by state.continueItems.collectAsState()
    val groups by state.groups.collectAsState()
    val watch by state.watch.collectAsState()
    val stations by state.radio.collectAsState()
    val settings by state.settings.collectAsState()
    val recent by state.recent.collectAsState()
    val hours by state.watchHours.collectAsState()
    val profile by state.profile.collectAsState()
    val profiles by state.profiles.collectAsState()
    val showScores by state.showScores.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<TodayPick?>(null) }
    var show by remember { mutableStateOf<SeriesShow?>(null) }
    var film by remember { mutableStateOf<uk.berrie.tv.data.Film?>(null) }
    var reviewYear by remember { mutableStateOf<Int?>(null) }
    val skipped by state.review.skipped.collectAsState()
    val weekly = remember(today, skipped) { state.review.pick(today?.weeklyPick) }
    // the clock: what ended since the page was loaded goes, the greeting follows the hour
    var now by remember { mutableStateOf(Fmt.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(AppState.TODAY_EVERY_MS)
            state.refreshToday(withContinue = false)
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Fmt.now() } }
    // each time Today shows (also back from the player): Today when due, Continue watching always
    OnResume { now = Fmt.now(); state.launch { if (state.todayDue()) state.refreshToday() else state.refreshContinue() } }

    show?.let { s -> ShowPage(state, s) { show = null }; androidx.activity.compose.BackHandler { show = null }; return }
    reviewYear?.let { y -> ReviewScreen(state, y) { reviewYear = null }; return }

    val live = remember(groups, watch) { Favourites.order(groups.filter { it.favorite }, watch, Fmt.now()).flatMap { it.items }.take(24) }
    val radioRow = remember(stations, settings.lastStationId) { TodayLogic.radioRow(stations.orEmpty(), settings.lastStationId) }
    val last = remember(recent, groups, stations) {
        TodayFor.lastWatched(recent) { r ->
            if (r.kind == "live") groups.firstOrNull { it.key == r.id }?.let { Recent.Live(it) }
            else stations.orEmpty().firstOrNull { it.id.toString() == r.id }?.let { Recent.Radio(it) }
        }
    }
    val usual = remember(hours, groups, now) {
        TodayFor.usualNow(hours, now).mapNotNull { k -> groups.firstOrNull { it.key == k } }.takeIf { it.size >= TodayFor.USUAL_ROW_MIN } ?: emptyList()
    }
    val hello = remember(profile, profiles, now) { TodayFor.hello(state.currentProfile().name, java.time.LocalTime.now().hour) }
    val record: (Long?, String) -> Unit = { id, title -> if (id != null) scope.launch { state.say(TodayActions.record(state, id, title)) } }
    val channelCard: @Composable (ChannelGroup) -> Unit = { g -> ChannelTile(state, g) }
    val stationCard: @Composable (RadioStation) -> Unit = { st ->
        Column(Modifier.width(96.dp).clip(RoundedCornerShape(12.dp)).clickable { RadioPlayer.play(ctx, st, background = true) }.padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            StationLogo(st, 80.dp)
            Text(st.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
        refreshing = true
        scope.launch { state.refreshToday(); refreshing = false }
    }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "head") { Header(today, hello) }
            val t = today
            if (t == null) {
                item(key = "loading") { Text(T("Loading…"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                return@LazyColumn
            }
            row(this, "recent", T("Last watched"), last) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    items(last, key = { r -> when (r) { is Recent.Live -> "rl-${r.g.key}"; is Recent.Radio -> "rr-${r.st.id}" } }) { r ->
                        when (r) { is Recent.Live -> channelCard(r.g); is Recent.Radio -> stationCard(r.st) }
                    }
                    item(key = "clear") {
                        OutlinedButton(onClick = { state.clearRecent() }) { Icon(Icons.Filled.Close, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(T("Clear")) }
                    }
                }
            }
            row(this, "continue", T("Continue watching"), cont.orEmpty()) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(cont.orEmpty(), key = { "${it.kind}-${it.id}" }) { c -> ContinueCard(c) { TodayActions.playContinue(ctx, state, c) } }
                }
            }
            if (TodayFor.tip(t, now) != null) item(key = "tip") { TipCard(state, t, record) }
            val leagues = t.leagues
            if (leagues.all.isNotEmpty()) {
                item(key = "t_leagues") { SectionTitle(T("Competitions")) }
                item(key = "r_leagues") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(leagues.all, key = { "lg-${it.id}" }) { c ->
                            val on = leagues.selected.contains(c.id)
                            FilterChip(selected = on, onClick = {
                                val sel = leagues.selected.toMutableList()
                                if (on) sel.remove(c.id) else sel.add(c.id)
                                if (sel.isNotEmpty()) scope.launch { state.setLeagues(sel) }
                            }, label = { Text(c.name) })
                        }
                    }
                }
            }
            val games = t.games
            if (games != null) gamesBlock(state, games, showScores, openSport)
            // with "games" (Sport): only the Formula 1 is left of the old matches list
            val matches = if (games != null) uk.berrie.tv.data.SportLogic.f1(t, now) else TodayFor.matches(t, now)
            if (matches.isNotEmpty()) {
                item(key = "t_matches") { SectionTitle(if (games != null) T("Formula 1") else T("Matches today")) }
                itemsIndexed(matches, key = { i, m -> "m-${m.programId ?: i}" }) { _, m ->
                    MatchCard(m) { if (m.live) TodayActions.watch(ctx, state, m.channelIds) else pick = TodayPick.M(m) }
                }
            }
            // Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md)
            weekly?.let { p -> item(key = "weekly_pick") { WeeklyPickCard(state, p) } }
            t.review?.takeIf { it.available && it.year > 0 }?.let { o -> item(key = "review") { ReviewCard(o) { reviewYear = o.year } } }
            val natHigh = t.nationalHighlights
            if (natHigh.isNotEmpty()) {
                item(key = "t_nathigh") { SectionTitle(T("Highlights: the national teams")) }
                itemsIndexed(natHigh, key = { i, m -> "nh-${m.programId ?: i}" }) { _, m ->
                    MatchCard(m) { if (m.live) TodayActions.watch(ctx, state, m.channelIds) else pick = TodayPick.M(m) }
                }
            }
            row(this, "live", T("Live now"), live) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(live, key = { it.key }) { g -> channelCard(g) }
                }
            }
            row(this, "usual", T("Usually on now"), usual) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(usual, key = { "u-" + it.key }) { g -> channelCard(g) }
                }
            }
            val films = TodayFor.films(t, now)
            row(this, "films", T("Films tonight"), films) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(films, key = { i, f -> "ft-${f.programId ?: i}" }) { _, f -> TonightCard(f) { pick = TodayPick.F(f) } }
                }
            }
            val tips = TodayFor.recordTips(t, now)
            row(this, "rtips", T("Berrie suggests recording"), tips) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(tips, key = { i, f -> "rt-${f.programId ?: i}" }) { _, f -> TonightCard(f) { pick = TodayPick.F(f) } }
                }
            }
            val best = TodayFor.highlights(t)
            row(this, "highlight", T("Best film of the day: today and the next 2 days"), best) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(best, key = { "hl-${it.id}" }) { h ->
                        // the film page: Play, and Download to watch it later (planned ahead)
                        Row(Modifier.width(320.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
                            .clickable { film = TodayLogic.highlightFilm(h, state.films.value?.items ?: emptyList()) }.padding(12.dp)) {
                            FilmPoster(TodayActions.posterFilm(h.id, h.title, h.poster), h.poster.ifBlank { null }, Modifier.width(72.dp), badges = false, titleSize = 12.sp)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                val day = TodayFor.highlightDay(h.day, now)
                                if (day.isNotEmpty()) Text(day.uppercase(), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                Text(h.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(h.year.ifBlank { null }, h.rating?.let { "★ $it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                                if (h.overview.isNotBlank()) Text(h.overview, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
            if (t.newRecordings.isNotEmpty()) {
                item(key = "t_recs") { SectionTitle(T("Recorded today and yesterday")) }
                items(t.newRecordings, key = { "nr-${it.id}" }) { n ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp)).clickable {
                            state.launch {
                                if (state.library.value?.any { it.id == n.id } != true) state.refreshLibrary()
                                if (state.library.value?.any { it.id == n.id } == true) uk.berrie.tv.player.PlayerActivity.recording(ctx, n.id, resume = true)
                                else { state.say(T("This recording is not in the library yet")); openRecordings() }
                            }
                        }.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(n.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(TodayFor.recordingLine(n, now), style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                    }
                }
            }
            row(this, "neweps", T("New episodes"), t.newEpisodes) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(t.newEpisodes, key = { "ne-" + it.showId }) { n ->
                        PosterCard(n.showId, n.title, n.poster, TodayFor.newEpisodeLine(n), TodayFor.newBadge(n)) { TodayActions.playNewEpisode(ctx, state, n) }
                    }
                }
            }
            t.suggestions.forEachIndexed { i, sr ->
                row(this, "sug$i", uk.berrie.tv.data.Picks.rowTitle(sr), sr.items) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(sr.items, key = { "sg-" + it.id }) { x ->
                            PosterCard(x.id, x.title, x.poster, TodayFor.suggestionLine(x)) {
                                TodayActions.openSuggestion(ctx, state, x, details = { film = it }, show = { show = it })
                            }
                        }
                    }
                }
            }
            // Berrie picks: help Berrie learn the taste (10 films at a time)
            item(key = "t_picks") { SectionTitle(T("Berrie picks")) }
            item(key = "r_picks") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp)).clickable(onClick = openPicks).padding(16.dp)) {
                    Text("👍 🤷 👎", fontSize = 22.sp)
                    Text(T("Help Berrie learn your taste"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
                    Text(T("10 films at a time: like it, don't like it or don't know it. Better suggestions for you."),
                        style = MaterialTheme.typography.bodySmall, color = Tone.muted)
                }
            }
            row(this, "radio", T("Radio"), radioRow) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(radioRow, key = { it.id }) { st -> stationCard(st) }
                }
            }
        }
    }
    pick?.let { p -> PickSheet(state, p) { pick = null } }
    film?.let { f -> FilmSheet(state, f) { film = null } }
}

/** A card of Last watched: a channel or a station. */
private sealed interface Recent {
    data class Live(val g: ChannelGroup) : Recent
    data class Radio(val st: RadioStation) : Recent
}

/** A favourite (or usual, or last watched) channel: its logo, what is on and how far it is. */
@Composable
private fun ChannelTile(state: AppState, g: ChannelGroup) {
    val ctx = LocalContext.current
    val nn = state.nowFor(g)
    Column(Modifier.width(170.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
        .clickable { uk.berrie.tv.player.PlayerActivity.live(ctx, g.key) }.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Logo(g.logo, 32)
            Text(uk.berrie.tv.data.SourceLogic.withBadge(uk.berrie.tv.data.SourceLogic.rowBadge(g), g.name), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp))
        }
        Text(nn?.now?.title ?: T("No guide"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp))
        nn?.now?.let { Text(T("until ") + Fmt.time(it.end), style = MaterialTheme.typography.labelSmall, color = Tone.muted) }
        progressOf(nn)?.let { f -> Bar(f, Modifier.padding(top = 6.dp)) }
    }
}

/** A poster with a title, a line and an optional badge (new episodes, suggestions). */
@Composable
private fun PosterCard(id: String, title: String, poster: String, sub: String, badge: String? = null, onClick: () -> Unit) {
    Column(Modifier.width(120.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        Box {
            FilmPoster(TodayActions.posterFilm(id, title, poster), poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false, titleSize = 13.sp)
            badge?.let {
                Text(it, color = androidx.compose.ui.graphics.Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Tone.live, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A title and a sideways row, only when there is something in it. */
private fun <T> row(scope: LazyListScope, key: String, title: String, items: List<T>, content: @Composable () -> Unit) {
    if (items.isEmpty()) return
    scope.item(key = "t_$key") { SectionTitle(title) }
    scope.item(key = "r_$key") { content() }
}

@Composable
private fun Bar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(MaterialTheme.colorScheme.primary))
    }
}

private val dateFmt get() = DateTimeFormatter.ofPattern("EEEE d MMMM", uk.berrie.tv.data.I18n.locale())

@Composable
private fun Header(t: Today?, hello: String) {
    val date = runCatching { LocalDate.parse(t?.date) }.getOrNull() ?: LocalDate.now()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(hello, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(dateFmt.format(date), style = MaterialTheme.typography.bodyMedium, color = Tone.muted)
        }
        t?.weather?.let { WeatherCard(it) }
    }
}

@Composable
private fun WeatherCard(w: Weather) {
    val kind = WeatherKind.of(w.code)
    Row(Modifier.glass(RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(kind.icon, w.text, tint = kind.tint, modifier = Modifier.size(36.dp))
        Column(Modifier.padding(start = 8.dp)) {
            Text(TodayLogic.degrees(w.tempC) + if (w.place.isNotBlank()) " ${w.place}" else "", style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull(
                if (w.minC != null && w.maxC != null) "${TodayLogic.degrees(w.minC)} / ${TodayLogic.degrees(w.maxC)}" else null,
                w.rainMm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f mm", it) },
            ).joinToString(" · ").ifBlank { w.text }, style = MaterialTheme.typography.labelSmall, color = Tone.muted)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TipCard(state: AppState, t: Today, record: (Long?, String) -> Unit) {
    val tip = t.tip ?: return
    val ctx = LocalContext.current
    val m = TodayLogic.tipMatch(t)
    val f = TodayLogic.tipFilm(t)
    val h = TodayLogic.tipHighlight(t)
    val now = Fmt.now()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).glass(RoundedCornerShape(20.dp)).padding(16.dp)) {
        Row {
            if (tip.poster.isNotBlank()) FilmPoster(TodayActions.posterFilm("tip", tip.title, tip.poster), tip.poster, Modifier.width(72.dp).padding(end = 12.dp), badges = false, titleSize = 11.sp)
            Column(Modifier.weight(1f)) {
                Text(T("Tip of the day") + if (tip.reason.isNotBlank()) " · ${tip.reason}" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(tip.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (tip.subtitle.isNotBlank()) Text(tip.subtitle, style = MaterialTheme.typography.bodySmall, color = Tone.muted)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            when {
                h != null -> Button(onClick = { TodayActions.playHighlight(ctx, state, h) }) { PlayIcon(); Text(T("Watch")) }
                m != null || f != null -> {
                    val on = m?.live ?: (f != null && TodayLogic.isOn(f.start, f.end, now))
                    val ids = m?.channelIds ?: listOfNotNull(f?.channelId)
                    val programId = m?.programId ?: f?.programId
                    val rec = m?.recording ?: f?.recording
                    val end = m?.end ?: f?.end ?: 0.0
                    if (on) Button(onClick = { TodayActions.watch(ctx, state, ids) }) { PlayIcon(); Text(T("Watch")) }
                    when (TodayLogic.recordAction(programId, end, rec, now)) {
                        RecordAction.RECORD ->
                            if (on) OutlinedButton(onClick = { record(programId, tip.title) }) { RecIcon(); Text(T("Record")) }
                            else Button(onClick = { record(programId, tip.title) }) { RecIcon(); Text(T("Record")) }
                        else -> TodayLogic.recordMark(rec)?.let { Text(it, color = Tone.live, modifier = Modifier.padding(top = 10.dp)) }
                    }
                }
            }
        }
    }
}

@Composable private fun PlayIcon() { Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
@Composable private fun RecIcon() { Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }

@Composable
private fun ContinueCard(c: ContinueItem, onClick: () -> Unit) {
    Column(Modifier.width(120.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        val f = TodayActions.posterFilm(c)
        FilmPoster(f, c.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = c.fraction > 0, titleSize = 13.sp)
        Text(c.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(Continue.subtitle(c), style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MatchCard(m: Match, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(56.dp)) {
            Text(Fmt.time(m.start), style = MaterialTheme.typography.titleSmall)
            if (m.live) Text(T("● LIVE"), color = Tone.live, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(m.competition, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Text(m.teams, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            m.channels.firstOrNull()?.let { Text(TodayLogic.matchChannels(m), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1) }
        }
        TodayLogic.recordMark(m.recording)?.let { Text("⏺", color = Tone.live, modifier = Modifier.padding(start = 8.dp)) }
    }
}

@Composable
private fun TonightCard(f: TonightFilm, onClick: () -> Unit) {
    Column(Modifier.width(120.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        Box {
            FilmPoster(TodayActions.posterFilm("ft", f.title, f.poster), f.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false, titleSize = 13.sp)
            val mark = when {
                f.recording != null -> "⏺"
                TodayLogic.isOn(f.start, f.end, Fmt.now()) -> T("● now")
                else -> null
            }
            mark?.let {
                Text(it, color = androidx.compose.ui.graphics.Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).background(androidx.compose.ui.graphics.Color(0xD90D1220), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(f.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        val why = TodayFor.tipWhy(f)
        Text("${if (why != null) Fmt.dayTime(f.start) else Fmt.time(f.start)} · ${TodayLogic.channelLabel(f.channel)}", style = MaterialTheme.typography.labelSmall, color = Tone.muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        val info = why ?: listOfNotNull(f.year.ifBlank { null }, f.rating?.let { "★ $it" }).joinToString(" · ")
        if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A match (not live) or a film tonight: Watch (when on) / Record / Cancel recording. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PickSheet(state: AppState, pick: TodayPick, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val today by state.today.collectAsState()
    // the item as it is now (its recording mark changes after Record / Cancel)
    val now = Fmt.now()
    data class P(val title: String, val sub: String, val overview: String, val poster: String, val ids: List<Long>, val on: Boolean,
                 val programId: Long?, val end: Double, val rec: ItemRecording?, val start: Double = 0.0)
    val p = when (pick) {
        is TodayPick.M -> {
            val m = today?.matches?.firstOrNull { it.programId != null && it.programId == pick.m.programId } ?: pick.m
            P(m.title, listOf(m.competition, Fmt.dayTime(m.start) + "–" + Fmt.time(m.end), m.channels.joinToString(", ") { it.name })
                .filter { it.isNotBlank() }.joinToString(" · "), "", "", m.channelIds, m.live, m.programId, m.end, m.recording, m.start)
        }
        is TodayPick.F -> {
            val f = TodayFor.programme(today, pick.f)
            P(f.title + if (f.year.isNotBlank()) " (${f.year})" else "",
                listOfNotNull(f.channel, (if (f.reason.isNotBlank()) Fmt.dayTime(f.start) else Fmt.time(f.start)) + "–" + Fmt.time(f.end), f.genre.ifBlank { null }, f.rating?.let { "★ $it" }).joinToString(" · "),
                listOfNotNull(TodayFor.tipWhy(f), f.overview.ifBlank { null }).joinToString("\n\n"), f.poster, listOfNotNull(f.channelId), TodayLogic.isOn(f.start, f.end, now), f.programId, f.end, f.recording, f.start)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(p.title, style = MaterialTheme.typography.headlineSmall)
                    Text(p.sub, style = MaterialTheme.typography.bodyMedium, color = Tone.muted, modifier = Modifier.padding(top = 4.dp))
                    TodayLogic.recordMark(p.rec)?.let { Text(it, color = Tone.live, modifier = Modifier.padding(top = 4.dp)) }
                }
                if (p.poster.isNotBlank()) FilmPoster(TodayActions.posterFilm("pick", p.title, p.poster), p.poster, Modifier.padding(start = 16.dp).width(100.dp), badges = false)
            }
            if (p.overview.isNotBlank()) Text(p.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp, bottom = 24.dp)) {
                if (p.on || pick is TodayPick.M) Button(onClick = { onDismiss(); TodayActions.watch(ctx, state, p.ids) }) { PlayIcon(); Text(T("Watch")) }
                when (TodayLogic.recordAction(p.programId, p.end, p.rec, now)) {
                    RecordAction.RECORD -> OutlinedButton(onClick = { scope.launch { state.say(TodayActions.record(state, p.programId!!, p.title)) } }) { RecIcon(); Text(T("Record")) }
                    RecordAction.CANCEL, RecordAction.STOP -> OutlinedButton(onClick = {
                        scope.launch { state.say(TodayActions.cancel(state, p.programId!!, p.rec!!, p.title)) }
                    }) { Text(if (p.rec?.state == "recording") T("Stop recording") else T("Cancel recording"), color = Tone.live) }
                    RecordAction.NONE -> {}
                }
                // Remind me: 2 minutes before the start
                val reminders by state.reminders.collectAsState()
                val pid = p.programId
                val ch = p.ids.firstOrNull()
                if (pid != null && ch != null && p.start > now + 60) {
                    val on = reminders.any { it.programmeId == pid }
                    OutlinedButton(onClick = { scope.launch { state.say(state.toggleReminder(uk.berrie.tv.data.Programme(pid, ch, p.start, p.end, p.title))) } }) {
                        Text(if (on) T("Reminder on") else T("Remind me"))
                    }
                }
                OutlinedButton(onClick = onDismiss) { Text(T("Close")) }
            }
        }
    }
}
