@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.berrie.tv.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dehaze
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FilterDrama
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Umbrella
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.Continue
import uk.berrie.tv.data.ContinueItem
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.RecordAction
import uk.berrie.tv.data.Today
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.TodayFor
import uk.berrie.tv.data.T
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.Film
import androidx.compose.material.icons.filled.Close
import uk.berrie.tv.data.TonightFilm
import uk.berrie.tv.data.Weather
import uk.berrie.tv.data.WeatherKind
import uk.berrie.tv.ui.common.Fmt
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A programme of the Today page that opened the dialog (a match or a film tonight). */
private sealed interface TodayPick {
    data class M(val m: Match) : TodayPick
    data class F(val f: TonightFilm) : TodayPick
}

private val WeatherKind.icon: ImageVector
    get() = when (this) {
        WeatherKind.SUN -> Icons.Filled.WbSunny
        WeatherKind.PARTLY -> Icons.Filled.FilterDrama
        WeatherKind.CLOUD -> Icons.Filled.Cloud
        WeatherKind.FOG -> Icons.Filled.Dehaze
        WeatherKind.RAIN -> Icons.Filled.Umbrella
        WeatherKind.SNOW -> Icons.Filled.AcUnit
        WeatherKind.THUNDER -> Icons.Filled.FlashOn
    }

private val WeatherKind.tint: Color
    get() = when (this) {
        WeatherKind.SUN -> Color(0xFFFFC94D)
        WeatherKind.PARTLY -> Color(0xFFFFD98A)
        WeatherKind.CLOUD, WeatherKind.FOG -> Color(0xFFB8C4D6)
        WeatherKind.RAIN -> Color(0xFF7FD3FF)
        WeatherKind.SNOW -> Color(0xFFE8EEF7)
        WeatherKind.THUNDER -> Color(0xFFFFB300)
    }

private val dateFmt = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

/**
 * Today, the start screen, for the one watching: the greeting, last watched, continue watching, the weather and
 * the tip of the day, matches now and in the next 24 hours, the favourites on now, usually on now, the films
 * tonight, the best film of today and the next 2 days, recorded today and yesterday, new episodes of followed
 * series, because you watched and the radio. What ended since the page loaded is left out.
 * /today when it opens (when due) and every 5 minutes while it is open; /continue each time it opens.
 */
@Composable
fun TodayScreen(state: DesktopState, openPicks: () -> Unit = {}, openSport: () -> Unit = {}, openRecordings: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pick by remember { mutableStateOf<TodayPick?>(null) }
    var show by remember { mutableStateOf<SeriesShow?>(null) }
    var film by remember { mutableStateOf<Film?>(null) }
    var reviewYear by remember { mutableStateOf<Int?>(null) }
    val skipped by state.review.skipped.collectAsState()
    var now by remember { mutableStateOf(Fmt.now()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Fmt.now() } }
    LaunchedEffect(Unit) {
        if (state.todayDue() || state.today == null) state.refreshToday() else state.refreshContinue()
        while (true) {
            delay(DesktopState.TODAY_EVERY_MS)
            state.refreshToday(withContinue = false)
        }
    }
    val t = state.today
    val cont = state.continueItems.orEmpty()
    val groups = state.groups
    val watch = state.settings.watch
    val live = remember(groups, watch) { Favourites.order(groups.filter { it.favorite }, watch, Fmt.now()).flatMap { it.items }.take(24) }
    val stations = state.stations
    val radioRow = remember(stations, state.settings.lastRadio) { TodayLogic.radioRow(stations.orEmpty(), state.settings.lastRadio) }
    val date = runCatching { LocalDate.parse(t?.date) }.getOrNull() ?: LocalDate.now()
    val recent = state.settings.recent
    val last = remember(recent, groups, stations) {
        TodayFor.lastWatched(recent) { r ->
            if (r.kind == "live") groups.firstOrNull { it.key == r.id }?.let { Recent.Live(it) }
            else stations.orEmpty().firstOrNull { it.id.toString() == r.id }?.let { Recent.Radio(it) }
        }
    }
    val hours = state.settings.watchHours
    val usual = remember(hours, groups, now) {
        TodayFor.usualNow(hours, now).mapNotNull { k -> groups.firstOrNull { it.key == k } }.takeIf { it.size >= TodayFor.USUAL_ROW_MIN } ?: emptyList()
    }
    val hello = TodayFor.hello(state.currentProfile().name, java.time.LocalTime.now().hour)
    show?.let { s -> ShowPage(state, s) { show = null }; return }
    reviewYear?.let { y -> ReviewScreen(state, y) { reviewYear = null }; return }
    val weekly = remember(t, skipped) { state.review.pick(t?.weeklyPick) }

    Column(Modifier.fillMaxSize()) {
        TopBar(hello) {
            Text(dateFmt.withLocale(uk.berrie.tv.data.I18n.locale()).format(date), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp))
            IconButton(onClick = { scope.launch { state.refreshToday() } }) { Icon(Icons.Filled.Refresh, T("Refresh")) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            if (t == null) {
                item(key = "loading") { Empty(Icons.Filled.WbSunny, T("Loading…")) }
                return@LazyColumn
            }
            row(this, "recent", T("Last watched"), last) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    items(last, key = { r -> when (r) { is Recent.Live -> "rl:${r.g.key}"; is Recent.Radio -> "rr:${r.st.id}" } }) { r ->
                        when (r) { is Recent.Live -> ChannelCard(state, r.g); is Recent.Radio -> StationCard(state, r.st) }
                    }
                    item(key = "clear") {
                        OutlinedButton(onClick = { state.clearRecent() }) { Icon(Icons.Filled.Close, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(T("Clear")) }
                    }
                }
            }
            row(this, "continue", T("Continue watching"), cont) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(cont, key = { "c:${it.kind}:${it.id}" }) { c -> ContinueCard(c) { state.playContinue(c) } }
                }
            }
            val tip = TodayFor.tip(t, now)
            if (t.weather != null || tip != null) item(key = "top") {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 12.dp)) {
                    if (tip != null) TipCard(state, t, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                    t.weather?.let { WeatherCard(it) }
                }
            }
            val games = t.games
            // with "games" (Sport): only the Formula 1 is left of the old matches list
            val matches = if (games != null) uk.berrie.tv.data.SportLogic.f1(t, now) else TodayFor.matches(t, now)
            val leagues = t.leagues
            if (leagues.all.isNotEmpty()) {
                item(key = "t:leagues") { SectionTitle(T("Competitions")) }
                item(key = "r:leagues") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(leagues.all, key = { "lg:${it.id}" }) { c ->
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
            if (games != null) gamesBlock(state, games, openSport)
            if (matches.isNotEmpty()) {
                item(key = "t:matches") { SectionTitle(if (games != null) T("Formula 1") else T("Matches today"), "${matches.size}") }
                itemsIndexed(matches, key = { i, m -> "m:${m.programId ?: "i$i"}" }) { _, m ->
                    MatchRow(m, Modifier.padding(vertical = 4.dp)) { if (m.live) state.watchChannels(m.channelIds) else pick = TodayPick.M(m) }
                }
            }
            // Berrie's pick of the week and the year in review (docs/API_DEC12_PICK_REVIEW.md)
            weekly?.let { p -> item(key = "weekly_pick") { WeeklyPickCard(state, p) } }
            t.review?.takeIf { it.available && it.year > 0 }?.let { o -> item(key = "review") { ReviewCard(o) { reviewYear = o.year } } }
            val natHigh = t.nationalHighlights
            if (natHigh.isNotEmpty()) {
                item(key = "t:nathigh") { SectionTitle(T("Highlights: the national teams"), "${natHigh.size}") }
                itemsIndexed(natHigh, key = { i, m -> "nh:${m.programId ?: "i$i"}" }) { _, m ->
                    MatchRow(m, Modifier.padding(vertical = 4.dp)) { if (m.live) state.watchChannels(m.channelIds) else pick = TodayPick.M(m) }
                }
            }
            row(this, "live", T("Live now"), live) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(live, key = { "l:${it.key}" }) { g -> ChannelCard(state, g) }
                }
            }
            row(this, "usual", T("Usually on now"), usual) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(usual, key = { "u:${it.key}" }) { g -> ChannelCard(state, g) }
                }
            }
            val films = TodayFor.films(t, now)
            row(this, "films", T("Films tonight"), films) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(films, key = { i, f -> "ft:${f.programId ?: "i$i"}" }) { _, f -> TonightCard(f) { pick = TodayPick.F(f) } }
                }
            }
            val tips = TodayFor.recordTips(t, now)
            row(this, "rtips", T("Berrie suggests recording"), tips) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(tips, key = { i, f -> "rt:${f.programId ?: "i$i"}" }) { _, f -> TonightCard(f) { pick = TodayPick.F(f) } }
                }
            }
            val best = TodayFor.highlights(t)
            row(this, "highlight", T("Best film of the day: today and the next 2 days"), best) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(best, key = { "hl:${it.id}:${it.day}" }) { h ->
                        val shape = RoundedCornerShape(18.dp)
                        Row(Modifier.width(460.dp).tappable(shape) { film = TodayLogic.highlightFilm(h, state.films?.items ?: emptyList()) }.glass(shape).padding(14.dp)) {
                            FilmPoster(Posters.film(h.id, h.title, h.poster), h.poster.ifBlank { null }, Modifier.width(96.dp), badges = false)
                            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                                val day = TodayFor.highlightDay(h.day, now)
                                if (day.isNotEmpty()) Text(day.uppercase(uk.berrie.tv.data.I18n.locale()), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                Text(h.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(h.year.ifBlank { null }, rating(h.rating), h.reason.ifBlank { null }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                if (h.overview.isNotBlank()) Text(h.overview, style = MaterialTheme.typography.bodySmall, maxLines = 4,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                                if (TodayFor.highlightDay(h.day, now).let { it.isEmpty() || it == T("Today") })
                                    Button(onClick = { state.playHighlight(h) }, modifier = Modifier.padding(top = 8.dp)) { PlayIcon(); Text(T("Watch")) }
                            }
                        }
                    }
                }
            }
            if (t.newRecordings.isNotEmpty()) {
                item(key = "t:recs") { SectionTitle(T("Recorded today and yesterday"), "${t.newRecordings.size}") }
                items(t.newRecordings, key = { "nr:${it.id}" }) { n ->
                    val shape = RoundedCornerShape(16.dp)
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).tappable(shape) { state.playRecordingId(n.id, n.title) }.glass(shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(TodayFor.recordingLine(n, now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = openRecordings) { Text(T("All recordings")) }
                    }
                }
            }
            row(this, "neweps", T("New episodes"), t.newEpisodes) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(t.newEpisodes, key = { "ne:" + it.showId }) { n ->
                        PosterCard(n.showId, n.title, n.poster, TodayFor.newEpisodeLine(n), TodayFor.newBadge(n)) { state.playNewEpisode(n) }
                    }
                }
            }
            t.suggestions.forEachIndexed { i, sr ->
                row(this, "sug$i", uk.berrie.tv.data.Picks.rowTitle(sr), sr.items) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(sr.items, key = { "sg:" + it.id }) { x ->
                            PosterCard(x.id, x.title, x.poster, TodayFor.suggestionLine(x)) {
                                // a series opens its page; a film its details when the films list has it, else it plays
                                if (x.type == "series") {
                                    state.series?.items?.firstOrNull { it.id == x.id }?.let { show = it } ?: state.say(x.title + T(" is not in the series list (yet)"))
                                } else {
                                    val all = state.films?.items ?: emptyList()
                                    val f = TodayFor.suggestionFilm(x, all)
                                    if (all.any { it.id == x.id }) film = f
                                    else if (f.vod == null) state.say(T("“%s” cannot be played", x.title)) else state.playFilm(f)
                                }
                            }
                        }
                    }
                }
            }
            // Berrie picks: help Berrie learn the taste (10 films at a time)
            row(this, "picks", T("Berrie picks"), listOf(Unit)) {
                Column(Modifier.widthIn(max = 640.dp).glass(RoundedCornerShape(16.dp)).tappable(RoundedCornerShape(16.dp), openPicks).padding(16.dp)) {
                    Text("👍 🤷 👎", fontSize = 22.sp)
                    Text(T("Help Berrie learn your taste"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
                    Text(T("10 films at a time: like it, don't like it or don't know it. Better suggestions for you."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            row(this, "radio", T("Radio"), radioRow) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(radioRow, key = { "r:${it.id}" }) { st -> StationCard(state, st) }
                }
            }
        }
    }
    pick?.let { p -> PickDialog(state, p) { pick = null } }
    film?.let { f -> FilmDialog(state, f) { film = null } }
}

/** A card of Last watched: a channel or a station. */
private sealed interface Recent {
    data class Live(val g: ChannelGroup) : Recent
    data class Radio(val st: RadioStation) : Recent
}

/** A channel (favourite, usual or last watched): its logo, what is on and how far it is. */
@Composable
private fun ChannelCard(state: DesktopState, g: ChannelGroup) {
    val nn = state.nowFor(g)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.width(220.dp).tappable(shape) { state.playLive(g) }.glass(shape).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Logo(g.logo, 32.dp)
            Text(g.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp))
        }
        Text(nn?.now?.title ?: T("No guide"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp))
        Text(nn?.now?.let { T("until ") + Fmt.time(it.end) } ?: " ", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Progress(progressOf(nn), Modifier.padding(top = 6.dp))
    }
}

/** A radio station: its logo and name. */
@Composable
private fun StationCard(state: DesktopState, st: RadioStation) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.width(120.dp).tappable(shape) { state.playRadio(st) }.glass(shape).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        StationLogo(st, 84.dp)
        Text(st.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

/** A poster with a title, a line and an optional badge (new episodes, suggestions). */
@Composable
private fun PosterCard(id: String, title: String, poster: String, sub: String, badge: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.width(150.dp).tappable(shape, onClick).glass(shape).padding(8.dp)) {
        Box {
            FilmPoster(Posters.film(id, title, poster), poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false)
            badge?.let {
                Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Tone.live, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(sub.ifBlank { " " }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A title and a sideways row, only when there is something in it. */
private fun <T> row(scope: LazyListScope, key: String, title: String, items: List<T>, content: @Composable () -> Unit) {
    if (items.isEmpty()) return
    scope.item(key = "t:$key") { SectionTitle(title) }
    scope.item(key = "r:$key") { content() }
}

private fun rating(r: Double?): String? = r?.takeIf { it > 0 }?.let { "★ " + String.format(Locale.US, "%.1f", it) }

@Composable private fun PlayIcon() { Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
@Composable private fun RecIcon() { Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(16.dp), tint = Tone.live); Spacer(Modifier.width(6.dp)) }

@Composable
private fun WeatherCard(w: Weather) {
    val kind = WeatherKind.of(w.code)
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.glass(shape).padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(kind.icon, w.text, tint = kind.tint, modifier = Modifier.size(48.dp))
        Column(Modifier.padding(start = 12.dp)) {
            Text(TodayLogic.degrees(w.tempC) + if (w.place.isNotBlank()) "  ${w.place}" else "", style = MaterialTheme.typography.titleLarge)
            if (w.text.isNotBlank()) Text(w.text, style = MaterialTheme.typography.bodyMedium)
            Text(listOfNotNull(
                if (w.minC != null && w.maxC != null) "${TodayLogic.degrees(w.minC)} / ${TodayLogic.degrees(w.maxC)}" else null,
                w.rainMm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f mm", it) },
                w.windKmh?.takeIf { it > 0 }?.let { T("wind %s km/h", Math.round(it)) },
            ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What Watch / Record / Cancel do for a programme (a match or a film tonight). */
private data class ProgrammeActions(
    val title: String, val ids: List<Long>, val on: Boolean, val programId: Long?, val end: Double, val rec: ItemRecording?,
    val start: Double = 0.0,
)

/** Watch (when on), Record / Cancel recording / Stop recording, or the recording mark. */
@Composable
private fun ActionButtons(state: DesktopState, a: ProgrammeActions, after: () -> Unit = {}) {
    val now = Fmt.now()
    if (a.on) Button(onClick = { after(); state.watchChannels(a.ids) }) { PlayIcon(); Text(T("Watch")) }
    when (TodayLogic.recordAction(a.programId, a.end, a.rec, now)) {
        RecordAction.RECORD -> OutlinedButton(onClick = { state.recordProgramme(a.programId!!, a.title) }) { RecIcon(); Text(T("Record")) }
        RecordAction.CANCEL, RecordAction.STOP -> OutlinedButton(onClick = { state.cancelProgramme(a.programId!!, a.rec!!, a.title) }) {
            Text(if (a.rec?.state == "recording") T("Stop recording") else T("Cancel recording"), color = Tone.live)
        }
        RecordAction.NONE -> TodayLogic.recordMark(a.rec)?.let { Text(it, color = Tone.live, modifier = Modifier.padding(top = 10.dp)) }
    }
    if (!a.on && a.programId != null && a.start > now)
        RemindButton(state, uk.berrie.tv.data.Programme(a.programId, a.ids.firstOrNull() ?: 0, a.start, a.end, a.title))
}

@Composable
private fun TipCard(state: DesktopState, t: Today, modifier: Modifier) {
    val tip = t.tip ?: return
    val m = TodayLogic.tipMatch(t)
    val f = TodayLogic.tipFilm(t)
    val h = TodayLogic.tipHighlight(t)
    val shape = RoundedCornerShape(20.dp)
    Row(modifier.glass(shape, strong = true).padding(18.dp)) {
        if (tip.poster.isNotBlank()) FilmPoster(Posters.film("tip", tip.title, tip.poster), tip.poster, Modifier.width(96.dp).padding(end = 16.dp), badges = false)
        Column(Modifier.weight(1f)) {
            Text(T("Tip of the day") + if (tip.reason.isNotBlank()) " · ${tip.reason}" else "", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(tip.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            if (tip.subtitle.isNotBlank()) Text(tip.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (m?.live == true) Text(T("● LIVE"), color = Tone.live, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                when {
                    h != null -> Button(onClick = { state.playHighlight(h) }) { PlayIcon(); Text(T("Watch")) }
                    m != null -> ActionButtons(state, ProgrammeActions(m.teams, m.channelIds, m.live, m.programId, m.end, m.recording, m.start))
                    f != null -> ActionButtons(state, ProgrammeActions(f.title, listOfNotNull(f.channelId), TodayLogic.isOn(f.start, f.end, Fmt.now()),
                        f.programId, f.end, f.recording, f.start))
                }
            }
        }
    }
}

@Composable
private fun ContinueCard(c: ContinueItem, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.width(150.dp).tappable(shape, onClick).glass(shape).padding(8.dp)) {
        FilmPoster(Posters.film(c), c.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = c.fraction > 0)
        Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(Continue.subtitle(c).ifBlank { " " }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MatchRow(m: Match, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(modifier.fillMaxWidth().tappable(shape, onClick).glass(shape).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(72.dp)) {
            Text(Fmt.time(m.start), style = MaterialTheme.typography.titleMedium)
            if (m.live) Text(T("● LIVE"), color = Tone.live, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(m.competition, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Text(m.teams, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        m.channels.firstOrNull()?.let {
            Text(TodayLogic.channelLabel(TodayLogic.matchChannels(m)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp).padding(start = 12.dp))
        }
        TodayLogic.recordMark(m.recording)?.let { Text(it, color = Tone.live, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 12.dp)) }
    }
}

@Composable
private fun TonightCard(f: TonightFilm, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.width(150.dp).tappable(shape, onClick).glass(shape).padding(8.dp)) {
        Box {
            FilmPoster(Posters.film("ft", f.title, f.poster), f.poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false)
            val mark = when {
                f.recording != null -> "⏺"
                TodayLogic.isOn(f.start, f.end, Fmt.now()) -> T("● now")
                else -> null
            }
            mark?.let {
                Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0xD90D1220), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp))
            }
        }
        Text(f.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        val why = TodayFor.tipWhy(f)
        Text("${if (why != null) Fmt.dayTime(f.start) else Fmt.time(f.start)} · ${TodayLogic.channelLabel(f.channel)}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(why ?: listOfNotNull(f.year.ifBlank { null }, rating(f.rating)).joinToString(" · ").ifBlank { " " }, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (why != null) 2 else 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A match or a film tonight: Watch (live / on now) / Record / Cancel recording. */
@Composable
private fun PickDialog(state: DesktopState, pick: TodayPick, onDismiss: () -> Unit) {
    // the item as it is now: its recording mark changes after Record / Cancel
    val t = state.today
    val now = Fmt.now()
    data class P(val sub: String, val overview: String, val poster: String, val a: ProgrammeActions)
    val p = when (pick) {
        is TodayPick.M -> {
            val m = t?.matches?.firstOrNull { it.programId != null && it.programId == pick.m.programId } ?: pick.m
            P(listOf(m.competition, Fmt.dayTime(m.start) + "–" + Fmt.time(m.end), TodayLogic.matchChannelsWithTime(m))
                .filter { it.isNotBlank() }.joinToString(" · "), "", "",
                ProgrammeActions(m.teams, m.channelIds, m.live || TodayLogic.isOn(m.start, m.end, now), m.programId, m.end, m.recording, m.start))
        }
        is TodayPick.F -> {
            val f = TodayFor.programme(t, pick.f)
            P(listOfNotNull(f.channel, (if (f.reason.isNotBlank()) Fmt.dayTime(f.start) else Fmt.time(f.start)) + "–" + Fmt.time(f.end), f.genre.ifBlank { null }, rating(f.rating)).joinToString(" · "),
                listOfNotNull(TodayFor.tipWhy(f), f.overview.ifBlank { null }).joinToString("\n\n"), f.poster,
                ProgrammeActions(f.title + if (f.year.isNotBlank()) " (${f.year})" else "", listOfNotNull(f.channelId),
                    TodayLogic.isOn(f.start, f.end, now), f.programId, f.end, f.recording, f.start))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.a.title) },
        text = {
            Row(Modifier.widthIn(max = 720.dp)) {
                Column(Modifier.weight(1f, fill = false).widthIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                    Text(p.sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p.a.on) Text(T("● LIVE"), color = Tone.live, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                    if (p.overview.isNotBlank()) Text(p.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                        ActionButtons(state, p.a, after = onDismiss)
                    }
                }
                if (p.poster.isNotBlank()) FilmPoster(Posters.film("pick", p.a.title, p.poster), p.poster, Modifier.padding(start = 24.dp).width(160.dp), badges = false)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}
