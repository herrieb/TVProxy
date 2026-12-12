@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.berrie.tv.data.CastDevice
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.CastLogic
import uk.berrie.tv.data.Clock
import uk.berrie.tv.data.Details
import uk.berrie.tv.data.DetailsLogic
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmOrder
import uk.berrie.tv.data.ItemRecording
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.RadioSong
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.ReminderLogic
import uk.berrie.tv.data.SearchChannel
import uk.berrie.tv.data.SearchFilm
import uk.berrie.tv.data.SearchLogic
import uk.berrie.tv.data.SearchProgramme
import uk.berrie.tv.data.SearchResult
import uk.berrie.tv.data.SearchShow
import uk.berrie.tv.data.SearchStation
import uk.berrie.tv.data.SeriesShow
import uk.berrie.tv.data.SongLogic
import uk.berrie.tv.data.Subtitles
import uk.berrie.tv.data.Text as TextMatch
import uk.berrie.tv.data.search
import uk.berrie.tv.ui.common.Fmt

// Details & trailer, subtitles, search + reminders, "Play on…", the clock and the radio's song history
// (docs/MORE-FEATURES.md). Every part hides itself when the server does not have it (yet).

/** Opens [url] in the browser (the trailer, a Spotify or YouTube search). */
fun openUrl(url: String) {
    runCatching {
        if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE))
            java.awt.Desktop.getDesktop().browse(java.net.URI(url))
        else if (Mpv.isWindows) ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
        else ProcessBuilder("xdg-open", url).start()
    }
}

/** "20:05", updated on the minute. */
@Composable
fun ClockText(modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(Clock.text()) }
    LaunchedEffect(Unit) { while (true) { delay(Clock.msToNextMinute() + 50); now = Clock.text() } }
    Text(now, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

// --- details --------------------------------------------------------------------------------------------

/** TMDB details of a film ([film]) or a show ([show]); null while loading or when unknown. */
@Composable
fun rememberDetails(state: DesktopState, film: Film? = null, show: SeriesShow? = null): Details? {
    val key = film?.id ?: show?.id
    val d by produceState<Details?>(null, key) {
        value = state.guard(quiet = true) { a ->
            when {
                show != null -> a.details(show = show.id)
                film != null && film.vod != null -> a.details(vod = film.vod)
                film != null && DetailsLogic.canAsk(film) -> a.details(film = film.id)
                else -> null
            }
        }
    }
    return d
}

/** The facts, director, cast row and the Trailer button under a film's or show's overview. */
@Composable
fun DetailsPart(d: Details?, showOverview: Boolean) {
    if (d == null) return
    val facts = DetailsLogic.facts(d)
    if (facts.isNotBlank()) Text(facts, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    if (d.director.isNotBlank()) Text(T("Director: %s", d.director), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    if (showOverview && d.overview.isNotBlank()) Text(d.overview, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
    if (d.cast.isNotEmpty()) {
        Text(T("Cast"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(d.cast, key = { it.name + "|" + it.character }) { c ->
                Column(Modifier.width(84.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                        if (c.photo.isNotBlank()) AsyncImage(c.photo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Text(c.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""))
                    }
                    Text(c.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    if (c.character.isNotBlank()) Text(c.character, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Trailer (browser), Subtitles (the language to use) and Play on… for a film's or a show's page. */
@Composable
fun DetailsButtons(state: DesktopState, d: Details?, cast: CastItem?, castPos: Double = 0.0) {
    var castOpen by remember { mutableStateOf(false) }
    var subsOpen by remember { mutableStateOf(false) }
    DetailsLogic.trailerUrl(d)?.let { url -> OutlinedButton(onClick = { openUrl(url) }) { Icon(Icons.Filled.Movie, null); Text(" " + T("Trailer")) } }
    if (d?.subtitles == true) Box {
        val pref = state.preferredSubtitle()
        OutlinedButton(onClick = { subsOpen = true }) {
            Icon(Icons.Filled.ClosedCaption, null)
            Text(" " + T("Subtitles:") + " " + if (pref.isBlank() || pref == Subtitles.OFF) T("Off") else Subtitles.label(pref))
        }
        DropdownMenu(subsOpen, { subsOpen = false }) {
            DropdownMenuItem({ Text(T("Off")) }, { subsOpen = false; state.preferSubtitle(Subtitles.OFF) })
            Subtitles.ORDER.forEach { l -> DropdownMenuItem({ Text(Subtitles.label(l)) }, { subsOpen = false; state.preferSubtitle(l) }) }
        }
    }
    if (cast != null && state.castAvailable) OutlinedButton(onClick = { castOpen = true }) { Icon(Icons.Filled.Cast, null); Text(" " + T("Play on…")) }
    if (castOpen && cast != null) CastDialog(state, cast, castPos) { castOpen = false }
}

// --- play on another device -------------------------------------------------------------------------------

@Composable
fun CastDialog(state: DesktopState, item: CastItem, positionS: Double, onDismiss: () -> Unit) {
    val devices by produceState<List<CastDevice>?>(null) { value = state.castDevices() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(T("Play on…")) },
        text = {
            Column(Modifier.widthIn(min = 360.dp, max = 480.dp)) {
                val list = devices
                when {
                    list == null -> Text(T("Looking for your devices…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.isEmpty() -> Text(T("No other Berrie TV app is open on this account right now."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> list.forEach { d ->
                        ListItem(
                            headlineContent = { Text(d.name.ifBlank { CastLogic.kindLabel(d.kind) }) },
                            supportingContent = { Text(listOf(CastLogic.kindLabel(d.kind), d.playing).filter { it.isNotBlank() }.joinToString(" · ")) },
                            leadingContent = { Icon(Icons.Filled.Cast, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onDismiss(); state.castTo(d, item, positionS) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(T("Close")) } },
    )
}

/** The cast button of the player bar (hidden when the server has no cast). */
@Composable
fun CastButton(state: DesktopState, p: Playing) {
    // a partner channel: no Cast, the dimmed button says why
    CastOf.partnerWhy(p)?.let { why ->
        IconButton(onClick = { state.say(why) }) { Icon(Icons.Filled.Cast, T("Play on…") + " · " + why, tint = androidx.compose.ui.graphics.Color.Gray) }
        return
    }
    val item = CastOf.playing(p) ?: return
    if (!state.castAvailable) return
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.Filled.Cast, T("Play on…")) }
    if (open) CastDialog(state, item, CastOf.position(p)) { open = false }
}

/** The subtitle menu of the player bar: Off / NL / EN / TR (only the languages this film has). */
@Composable
fun SubtitleButton(state: DesktopState) {
    val subs = state.subtitles
    if (subs.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.ClosedCaption, T("Subtitles"), tint = if (state.subtitleOn.isNotBlank()) MaterialTheme.colorScheme.primary else LocalContentColorOrDefault())
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text((if (state.subtitleOn.isBlank()) "● " else "") + T("Off")) }, { open = false; state.chooseSubtitle(null) })
            subs.forEach { s ->
                DropdownMenuItem({ Text((if (state.subtitleOn.equals(s.lang, true)) "● " else "") + Subtitles.label(s.lang) + (s.name.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")) },
                    { open = false; state.chooseSubtitle(s) })
            }
            DropdownMenuItem({ Text(T("Subtitle settings…")) }, { open = false; settings = true })
        }
    }
    if (settings) AlertDialog(
        onDismissRequest = { settings = false },
        title = { Text(T("Subtitle settings")) },
        text = { Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { SubtitleSettingsPanel(state) } },
        confirmButton = { TextButton(onClick = { settings = false }) { Text(T("Close")) } },
    )
}

/** Settings → Subtitles (§10): language order, off by default, size, style, position (kept on this computer). */
@Composable
fun SubtitleSettingsPanel(state: DesktopState) {
    val p = state.settings.subtitleStyle
    @Composable
    fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
    @Composable
    fun Chips(options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) =
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (k, l) -> FilterChip(selected = k == value, onClick = { onPick(k) }, label = { Text(l) }) }
        }
    Column {
        Label(T("Languages · the first one a film has is used (click to move up)"))
        val order = uk.berrie.tv.data.SubtitleStyle.order(p.order)
        Chips(order.mapIndexed { i, l -> l to "${i + 1}. ${Subtitles.label(l)}" + if (i > 0) "  ↑" else "" }, order.first()) { l ->
            state.setSubtitlePrefs { it.copy(order = uk.berrie.tv.data.SubtitleStyle.moveUp(it.order, l)) }
        }
        Label(T("By default"))
        Chips(listOf("off" to T("Off (unless I choose)"), "on" to T("On, first language")), if (p.offByDefault) "off" else "on") { v ->
            state.setSubtitlePrefs { it.copy(offByDefault = v == "off") }
        }
        Label(T("Size"))
        Chips(uk.berrie.tv.data.SubtitleStyle.SIZES, p.size) { v -> state.setSubtitlePrefs { it.copy(size = v) } }
        Label(T("Style"))
        Chips(uk.berrie.tv.data.SubtitleStyle.STYLES, p.style) { v -> state.setSubtitlePrefs { it.copy(style = v) } }
        Label(T("Position"))
        Chips(uk.berrie.tv.data.SubtitleStyle.POSITIONS, p.position) { v -> state.setSubtitlePrefs { it.copy(position = v) } }
    }
}

@Composable
private fun LocalContentColorOrDefault(): Color = androidx.compose.material3.LocalContentColor.current

// --- reminders -----------------------------------------------------------------------------------------------

/** "Starts in 2 min — Watch / Close". */
@Composable
fun ReminderDialog(state: DesktopState) {
    val r = state.reminderDue ?: return
    val g = state.groupOf(r.channelId)
    AlertDialog(
        onDismissRequest = { state.reminderDue = null },
        title = { Text(ReminderLogic.startsText(r, Fmt.now())) },
        text = {
            Column {
                Text(r.title, style = MaterialTheme.typography.titleMedium)
                Text(listOf(r.channel.ifBlank { g?.name ?: "" }, Fmt.time(r.start)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            if (g != null) Button(onClick = { state.reminderDue = null; state.playLive(g, g.variants.firstOrNull { it.id == r.channelId }) }) {
                Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Watch"))
            }
        },
        dismissButton = { TextButton(onClick = { state.reminderDue = null }) { Text(T("Close")) } },
    )
}

/** Remind me / reminder set, for a programme that has not started yet (hidden without /reminders). */
@Composable
fun RemindButton(state: DesktopState, p: Programme, channel: String = "") {
    if (!state.remindersAvailable || p.start <= Fmt.now()) return
    val scope = rememberCoroutineScope()
    val on = state.hasReminder(p.id)
    OutlinedButton(onClick = { scope.launch { state.toggleReminder(p.id, p.title, p.start, p.end, p.channelId, channel) } }) {
        Icon(if (on) Icons.Filled.NotificationsActive else Icons.Filled.Notifications, null)
        Text(if (on) " " + T("Reminder set") else " " + T("Remind me"))
    }
}

// --- search everything ------------------------------------------------------------------------------------------

/** One search over channels, the guide (7 days), films, series and radio (GET /search). */
@Composable
fun SearchScreen(state: DesktopState) {
    var q by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<SearchResult?>(null) }
    var film by remember { mutableStateOf<Film?>(null) }
    var show by remember { mutableStateOf<SeriesShow?>(null) }
    var programme by remember { mutableStateOf<Programme?>(null) }
    LaunchedEffect(q) {
        if (!SearchLogic.valid(q)) { result = null; return@LaunchedEffect }
        delay(350)
        result = searchAll(state, q.trim())
    }
    show?.let { s -> ShowPage(state, s) { show = null }; return }
    Column(Modifier.fillMaxSize()) {
        TopBar(T("Search")) { SearchField(q, { q = it }, T("Channel, programme, film, series, station…"), Modifier.width(480.dp)) }
        val r = result
        when {
            !SearchLogic.valid(q) -> Empty(Icons.Filled.Search, T("Search channels, the guide of the coming 7 days, films, series and radio"))
            r == null -> Empty(Icons.Filled.Search, T("Searching…"))
            r.empty -> Empty(Icons.Filled.SearchOff, T("Nothing found for “%s”", q.trim()))
            else -> LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                if (r.channels.isNotEmpty()) {
                    item(key = "hc") { SectionTitle(T("Channels"), "${r.channels.size}") }
                    items(r.channels, key = { "c${it.channelId}" }) { c -> ChannelHit(state, c) }
                }
                if (r.programmes.isNotEmpty()) {
                    item(key = "hp") { SectionTitle(T("Guide"), "${r.programmes.size}") }
                    items(r.programmes, key = { "p${it.id}" }) { p ->
                        ProgrammeHit(state, p, { programme = p.programme() }) { upd -> result = upd(result ?: r) }
                    }
                }
                if (r.films.isNotEmpty()) {
                    item(key = "hf") { SectionTitle(T("Films"), "${r.films.size}") }
                    item(key = "f") { PosterRow(r.films.map { Triple(it.id, it.title + (it.year.takeIf { y -> y.isNotBlank() }?.let { y -> " ($y)" } ?: ""), it.poster) }) { id ->
                        r.films.firstOrNull { it.id == id }?.let { sf -> filmOf(state, sf)?.let { film = it } ?: state.say(T("“%s” is not reachable from here", sf.title)) }
                    } }
                }
                if (r.series.isNotEmpty()) {
                    item(key = "hs") { SectionTitle(T("Series"), "${r.series.size}") }
                    item(key = "s") { PosterRow(r.series.map { Triple(it.id, it.title + (it.year.takeIf { y -> y.isNotBlank() }?.let { y -> " ($y)" } ?: ""), it.poster) }) { id ->
                        state.series?.items?.firstOrNull { it.id == id }?.let { show = it } ?: state.say(T("This series is not in your list (yet)"))
                    } }
                }
                if (r.radio.isNotEmpty()) {
                    item(key = "hr") { SectionTitle(T("Radio"), "${r.radio.size}") }
                    items(r.radio, key = { "r${it.id}" }) { st -> StationHit(state, st) }
                }
            }
        }
    }
    film?.let { f -> FilmDialog(state, state.films?.items?.firstOrNull { it.id == f.id } ?: f) { film = null } }
    programme?.let { p -> ProgrammeDialog(state, p) { programme = null } }
}

/** GET /search; a server without it: the guide search and the lists on this computer. */
private suspend fun searchAll(state: DesktopState, q: String): SearchResult {
    val a = state.api ?: return SearchResult()
    runCatching { a.searchAll(q) }.getOrNull()?.let { return it }
    val guide = state.guard(quiet = true) { it.search(q) }?.items ?: emptyList()
    return SearchResult(
        channels = state.groups.search(q).take(20).map { SearchChannel(it.pick().id, it.name) },
        programmes = guide.take(50).map { SearchProgramme(it.id, it.channelId, it.start, it.end, it.title, it.description) },
        films = (state.films?.items ?: emptyList()).filter { !it.archive && FilmOrder.matches(it, q) }.take(20)
            .map { SearchFilm(it.id, it.vod, it.title, it.year, it.poster) },
        series = (state.series?.items ?: emptyList()).filter { TextMatch.matches(it.title + " " + it.year, q) }.take(20)
            .map { SearchShow(it.id, it.title, it.year, it.poster) },
        radio = (state.stations ?: emptyList()).filter { TextMatch.matches(it.name, q) }.take(20).map { SearchStation(it.id, it.name, it.logo) },
    )
}

/** The film of a search hit: from the films list, else a provider film by its vod. */
private fun filmOf(state: DesktopState, sf: SearchFilm): Film? =
    state.films?.items?.firstOrNull { it.id == sf.id }
        ?: sf.vod?.let { Film(id = sf.id, kind = "provider", title = sf.title, year = sf.year, poster = sf.poster, vod = it) }

@Composable
private fun ChannelHit(state: DesktopState, c: SearchChannel) {
    val g = state.groupOf(c.channelId)
    ListItem(
        leadingContent = { Logo(g?.logo ?: "", 36.dp) },
        headlineContent = { Text(g?.name ?: c.name) },
        supportingContent = { g?.let { state.nowFor(it) }?.now?.let { Text("${Fmt.time(it.start)} ${it.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.tappable(RoundedCornerShape(12.dp)) {
            if (g != null) state.playLive(g, g.variants.firstOrNull { it.id == c.channelId }) else state.say(T("This channel is not in your channel list"))
        },
    )
}

@Composable
private fun ProgrammeHit(state: DesktopState, p: SearchProgramme, open: () -> Unit, update: ((SearchResult) -> SearchResult) -> Unit) {
    val scope = rememberCoroutineScope()
    val g = state.groupOf(p.channelId)
    val now = Fmt.now()
    val onAir = p.start <= now && p.end > now
    ListItem(
        leadingContent = { Text(Fmt.dayTime(p.start), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(130.dp)) },
        headlineContent = { Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(listOfNotNull(g?.name ?: p.channel.ifBlank { null }, if (onAir) T("● on now") else null,
            p.recording?.let { r -> uk.berrie.tv.data.TodayLogic.recordMark(r) }).joinToString(" · ")) },
        trailingContent = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onAir && g != null) FilledTonalButton(onClick = { state.playLive(g, g.variants.firstOrNull { it.id == p.channelId }) }) { Icon(Icons.Filled.PlayArrow, null); Text(" " + T("Watch")) }
                if (!onAir && p.start > now && state.remindersAvailable) {
                    val on = p.reminder || state.hasReminder(p.id)
                    OutlinedButton(onClick = {
                        scope.launch {
                            state.toggleReminder(p.id, p.title, p.start, p.end, p.channelId, g?.name ?: p.channel)?.let { v -> update { SearchLogic.withReminder(it, p.id, v) } }
                        }
                    }) { Icon(if (on) Icons.Filled.NotificationsActive else Icons.Filled.Notifications, null); Text(if (on) " " + T("Reminder set") else " " + T("Remind me")) }
                }
                if (p.end > now && p.recording == null) OutlinedButton(onClick = {
                    state.recordProgrammeId(p.id, p.title) { id -> update { SearchLogic.withRecording(it, p.id, ItemRecording(id, "planned")) } }
                }) { Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(16.dp), tint = Tone.live); Text(" " + T("Record")) }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.tappable(RoundedCornerShape(12.dp), open),
    )
}

@Composable
private fun StationHit(state: DesktopState, s: SearchStation) {
    val st: RadioStation? = state.stations?.firstOrNull { it.id == s.id }
    ListItem(
        leadingContent = { Logo(s.logo.ifBlank { st?.logo ?: "" }, 36.dp) },
        headlineContent = { Text(s.name) },
        supportingContent = { st?.country?.takeIf { it.isNotBlank() }?.let { Text(it) } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.tappable(RoundedCornerShape(12.dp)) { st?.let { state.playRadio(it) } ?: state.say(T("This station is not in your list")) },
    )
}

/** A row of posters (films, series): id, title, poster. */
@Composable
private fun PosterRow(items: List<Triple<String, String, String>>, onClick: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(items, key = { it.first }) { (id, title, poster) ->
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.width(140.dp).tappable(shape) { onClick(id) }.glass(shape).padding(6.dp)) {
                FilmPoster(Posters.film(id, title, poster), poster.ifBlank { null }, Modifier.fillMaxWidth(), badges = false)
                Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

// --- radio: played before ------------------------------------------------------------------------------------------

/** What the station played before (time, artist – song); a click searches it on Spotify, the note icon on YouTube. */
@Composable
fun PlayedBefore(state: DesktopState, stationId: Long, now: String, modifier: Modifier = Modifier) {
    var items by remember(stationId) { mutableStateOf<List<RadioSong>>(emptyList()) }
    LaunchedEffect(stationId, now) { items = state.radioHistory(stationId) }
    if (items.isEmpty()) return
    Column(modifier.widthIn(max = 380.dp).fillMaxHeight().background(VDark.copy(alpha = 0.72f), RoundedCornerShape(24.dp)).padding(16.dp)) {
        Text(T("Played before"), color = VBlueLight, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        LazyColumn(Modifier.heightIn(max = 2000.dp)) {
            items(items, key = { "${it.at}|${it.raw}" }) { s ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { openUrl(SongLogic.spotifyUrl(s)) }.padding(vertical = 4.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(Fmt.time(s.at), color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(48.dp))
                    Text(SongLogic.line(s), color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { openUrl(SongLogic.youtubeUrl(s)) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.MusicNote, T("Search on YouTube"), tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Text(T("Click: Spotify · ♪ YouTube"), color = Color.White.copy(alpha = 0.4f), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
    }
}
