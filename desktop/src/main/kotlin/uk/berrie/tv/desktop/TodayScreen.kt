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
 * Today, the start screen: the weather, the tip of the day, continue watching, today's matches,
 * the favourites on now, the films tonight, the best film of the day, new recordings and the radio.
 * /today when it opens (when due) and every 5 minutes while it is open; /continue each time it opens.
 */
@Composable
fun TodayScreen(state: DesktopState, openRecordings: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pick by remember { mutableStateOf<TodayPick?>(null) }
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

    Column(Modifier.fillMaxSize()) {
        TopBar("Today") {
            Text(dateFmt.format(date), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp))
            IconButton(onClick = { scope.launch { state.refreshToday() } }) { Icon(Icons.Filled.Refresh, "Refresh") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            if (t == null) {
                item(key = "loading") { Empty(Icons.Filled.WbSunny, "Loading…") }
                return@LazyColumn
            }
            if (t.weather != null || t.tip != null) item(key = "top") {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                    t.tip?.let { TipCard(state, t, Modifier.weight(1f)) } ?: Spacer(Modifier.weight(1f))
                    t.weather?.let { WeatherCard(it) }
                }
            }
            row(this, "continue", "Continue watching", cont) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(cont, key = { "c:${it.kind}:${it.id}" }) { c -> ContinueCard(c) { state.playContinue(c) } }
                }
            }
            if (t.matches.isNotEmpty()) {
                item(key = "t:matches") { SectionTitle("Matches today", "${t.matches.size}") }
                itemsIndexed(t.matches, key = { i, m -> "m:${m.programId ?: "i$i"}" }) { _, m ->
                    MatchRow(m, Modifier.padding(vertical = 4.dp)) { if (m.live) state.watchChannels(m.channelIds) else pick = TodayPick.M(m) }
                }
            }
            row(this, "live", "Live now", live) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(live, key = { "l:${it.key}" }) { g ->
                        val nn = state.nowFor(g)
                        val shape = RoundedCornerShape(16.dp)
                        Column(Modifier.width(220.dp).tappable(shape) { state.playLive(g) }.glass(shape).padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Logo(g.logo, 32.dp)
                                Text(g.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 8.dp))
                            }
                            Text(nn?.now?.title ?: "No guide", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp))
                            Text(nn?.now?.let { "until ${Fmt.time(it.end)}" } ?: " ", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Progress(progressOf(nn), Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            if (t.films.isNotEmpty()) row(this, "films", "Films tonight", t.films) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(t.films, key = { i, f -> "ft:${f.programId ?: "i$i"}" }) { _, f -> TonightCard(f) { pick = TodayPick.F(f) } }
                }
            }
            t.highlight?.let { h ->
                item(key = "t:highlight") { SectionTitle("Best film of the day") }
                item(key = "highlight") {
                    val shape = RoundedCornerShape(18.dp)
                    Row(Modifier.fillMaxWidth().tappable(shape) { state.playHighlight(h) }.glass(shape).padding(14.dp)) {
                        FilmPoster(Posters.film(h.id, h.title, h.poster), h.poster.ifBlank { null }, Modifier.width(110.dp), badges = false)
                        Column(Modifier.padding(start = 16.dp).weight(1f)) {
                            Text(h.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(h.year.ifBlank { null }, rating(h.rating), h.reason.ifBlank { null }).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (h.overview.isNotBlank()) Text(h.overview, style = MaterialTheme.typography.bodyMedium, maxLines = 5,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                            Button(onClick = { state.playHighlight(h) }, modifier = Modifier.padding(top = 12.dp)) { PlayIcon(); Text("Watch") }
                        }
                    }
                }
            }
            if (t.newRecordings.isNotEmpty()) {
                item(key = "t:recs") { SectionTitle("New recordings", "${t.newRecordings.size}") }
                items(t.newRecordings, key = { "nr:${it.id}" }) { n ->
                    val shape = RoundedCornerShape(16.dp)
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).tappable(shape) { state.playRecordingId(n.id, n.title) }.glass(shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Recorded ${Fmt.dayTime(n.end).lowercase()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = openRecordings) { Text("All recordings") }
                    }
                }
            }
            row(this, "radio", "Radio", radioRow) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(radioRow, key = { "r:${it.id}" }) { st ->
                        val shape = RoundedCornerShape(16.dp)
                        Column(Modifier.width(120.dp).tappable(shape) { state.playRadio(st) }.glass(shape).padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            StationLogo(st, 84.dp)
                            Text(st.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
    }
    pick?.let { p -> PickDialog(state, p) { pick = null } }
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
                w.rainMm?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f mm rain", it) },
                w.windKmh?.takeIf { it > 0 }?.let { "wind ${Math.round(it)} km/h" },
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
    if (a.on) Button(onClick = { after(); state.watchChannels(a.ids) }) { PlayIcon(); Text("Watch") }
    when (TodayLogic.recordAction(a.programId, a.end, a.rec, now)) {
        RecordAction.RECORD -> OutlinedButton(onClick = { state.recordProgramme(a.programId!!, a.title) }) { RecIcon(); Text("Record") }
        RecordAction.CANCEL, RecordAction.STOP -> OutlinedButton(onClick = { state.cancelProgramme(a.programId!!, a.rec!!, a.title) }) {
            Text(if (a.rec?.state == "recording") "Stop recording" else "Cancel recording", color = Tone.live)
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
            Text("Tip of the day" + if (tip.reason.isNotBlank()) " · ${tip.reason}" else "", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(tip.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            if (tip.subtitle.isNotBlank()) Text(tip.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (m?.live == true) Text("● LIVE", color = Tone.live, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                when {
                    h != null -> Button(onClick = { state.playHighlight(h) }) { PlayIcon(); Text("Watch") }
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
            if (m.live) Text("● LIVE", color = Tone.live, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(m.competition, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Text(m.teams, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        m.channels.firstOrNull()?.let {
            Text(TodayLogic.channelLabel(it.name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                TodayLogic.isOn(f.start, f.end, Fmt.now()) -> "● now"
                else -> null
            }
            mark?.let {
                Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0xD90D1220), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp))
            }
        }
        Text(f.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text("${Fmt.time(f.start)} · ${TodayLogic.channelLabel(f.channel)}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(f.year.ifBlank { null }, rating(f.rating)).joinToString(" · ").ifBlank { " " }, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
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
            P(listOf(m.competition, Fmt.dayTime(m.start) + "–" + Fmt.time(m.end), m.channels.joinToString(", ") { it.name })
                .filter { it.isNotBlank() }.joinToString(" · "), "", "",
                ProgrammeActions(m.teams, m.channelIds, m.live || TodayLogic.isOn(m.start, m.end, now), m.programId, m.end, m.recording, m.start))
        }
        is TodayPick.F -> {
            val f = t?.films?.firstOrNull { it.programId != null && it.programId == pick.f.programId } ?: pick.f
            P(listOfNotNull(f.channel, Fmt.time(f.start) + "–" + Fmt.time(f.end), f.genre.ifBlank { null }, rating(f.rating)).joinToString(" · "),
                f.overview, f.poster,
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
                    if (p.a.on) Text("● LIVE", color = Tone.live, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                    if (p.overview.isNotBlank()) Text(p.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                        ActionButtons(state, p.a, after = onDismiss)
                    }
                }
                if (p.poster.isNotBlank()) FilmPoster(Posters.film("pick", p.a.title, p.poster), p.poster, Modifier.padding(start = 24.dp).width(160.dp), badges = false)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
