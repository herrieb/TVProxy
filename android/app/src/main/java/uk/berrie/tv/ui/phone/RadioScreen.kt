package uk.berrie.tv.ui.phone

import uk.berrie.tv.data.T
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioShift
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.player.RadioPlayer
import uk.berrie.tv.ui.common.StationLogo
import uk.berrie.tv.ui.common.glass
import uk.berrie.tv.ui.common.glassBar
import uk.berrie.tv.ui.common.selectedFill

/** The radio stations (Admin → Radio on the website): a tab per country, a tile per station. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioScreen(state: AppState, back: () -> Unit) {
    val stations by state.radio.collectAsState()
    val settings by state.settings.collectAsState()
    val playing by RadioPlayer.station.collectAsState()
    val upcoming by state.upcoming.collectAsState()
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { state.refreshRadio() }
    val list = stations
    val countries = remember(list) { Radio.countries(list ?: emptyList()) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    val country = countries.firstOrNull { it == (chosen ?: settings.radioTab) } ?: countries.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        val nowTitle by RadioPlayer.now.collectAsState()
        val history = uk.berrie.tv.ui.common.rememberSongHistory(state, playing?.id, nowTitle)
        AppBar(T("Radio"), subtitle = list?.let { T("%s stations", it.size) },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } },
            actions = {
                if (history.isNotEmpty()) IconButton(onClick = { showHistory = true }) { Icon(Icons.Filled.History, T("Played before")) }
                // §12 Google Cast: the station on a Nest Hub / speaker; the phone stops playing it
                playing?.let { st ->
                    uk.berrie.tv.cast.GoogleCastButton(state, { uk.berrie.tv.data.CastLogic.radio(st.id) }, { 0.0 }) { RadioPlayer.stop(ctx) }
                }
            })
        if (showHistory) SongHistorySheet(playing?.name ?: "", history) { showHistory = false }
        if (list == null) { EmptyState(Icons.Filled.Radio, T("Loading…")); return@Column }
        if (list.isEmpty() || country == null) { EmptyState(Icons.Filled.Radio, T("No stations. Add them on the website: Admin → Radio.")); return@Column }
        if (countries.size > 1) {
            val index = countries.indexOf(country)
            PrimaryScrollableTabRow(selectedTabIndex = index, containerColor = Color.Transparent, edgePadding = 16.dp,
                modifier = Modifier.glassBar(edgeAtTop = false),
                indicator = {
                    Box(Modifier.tabIndicatorOffset(index, matchContentSize = true).padding(horizontal = 8.dp).height(3.dp).fillMaxWidth()
                        .selectedFill(true, 2.dp))
                }) {
                countries.forEach { c ->
                    Tab(selected = c == country, onClick = {
                        chosen = c
                        state.launch { state.sessions.update { it.copy(radioTab = c) } }
                    }, text = { Text(c, maxLines = 1) })
                }
            }
        }
        val shown = remember(list, country) { Radio.inCountry(list, country) }
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, key = { it.id }) { st ->
                val on = playing?.id == st.id
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).glass(RoundedCornerShape(16.dp))
                        .selectedFill(on, 16.dp)
                        .clickable { if (!on) RadioPlayer.play(ctx, st, background = true) else RadioPlayer.toggle() }
                        .padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    StationLogo(st, 72.dp)
                    Text(st.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
                        color = if (on) Color.White else MaterialTheme.colorScheme.onSurface)
                    // record the station: the Pi takes the stream, the recording stops after an hour
                    // (the user can stop it sooner)
                    val recording = Radio.recording(upcoming, st.id)
                    val stopAt = recording?.end
                    androidx.compose.material3.IconButton(
                        onClick = {
                            state.launch {
                                val api = state.api
                                if (api == null) return@launch
                                val running = recording?.id
                                runCatching {
                                    if (running != null) { api.stopRecording(running); null }
                                    else api.radioRecord(st.id, System.currentTimeMillis() / 1000.0).recording.end
                                }
                                    .onSuccess { end ->
                                        state.say(if (running != null) T("Stopped recording %s", st.name)
                                            else T("Recording %s until %s", st.name,
                                                uk.berrie.tv.ui.common.Fmt.time(end ?: 0.0)))
                                        state.refreshUpcoming()
                                    }
                                    .onFailure { state.say(T("Could not record: %s", it.message ?: "?")) }
                            }
                        },
                        modifier = Modifier.size(28.dp)) {
                        androidx.compose.material3.Icon(
                            if (recording != null) Icons.Filled.Stop else Icons.Filled.RadioButtonChecked,
                            if (recording != null) T("Stop recording") else T("Record this station (1 hour)"),
                            tint = if (recording != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp))
                    }
                    // when it is recording: the time it stops
                    if (stopAt != null) Text(T("until %s", uk.berrie.tv.ui.common.Fmt.time(stopAt)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1)
                }
            }
        }
    }
}

/** "Played before": time, artist – song; Spotify or YouTube finds the song. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongHistorySheet(station: String, items: List<uk.berrie.tv.data.RadioSong>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(T("Played before on %s", station), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        androidx.compose.foundation.lazy.LazyColumn(Modifier.padding(bottom = 24.dp)) {
            items(items.size) { i ->
                val s = items[i]
                androidx.compose.material3.ListItem(
                    leadingContent = { Text(uk.berrie.tv.ui.common.Fmt.time(s.at), style = MaterialTheme.typography.labelLarge) },
                    headlineContent = { Text(uk.berrie.tv.data.SongLogic.line(s), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        Row {
                            androidx.compose.material3.TextButton(onClick = { uk.berrie.tv.ui.common.openUrl(ctx, uk.berrie.tv.data.SongLogic.spotifyUrl(s)) }) { Text("Spotify") }
                            androidx.compose.material3.TextButton(onClick = { uk.berrie.tv.ui.common.openUrl(ctx, uk.berrie.tv.data.SongLogic.youtubeUrl(s)) }) { Text("YouTube") }
                        }
                    },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}

/**
 * The play bar while the radio plays: station (and "⏸ Paused · −01:23 behind live"), what it plays (title and artist),
 * 30 s back, pause/play and stop. A tap on the song opens the player sheet: ±30 s, Live, and the synced lyrics.
 */
@Composable
fun RadioBar() {
    val st by RadioPlayer.station.collectAsState()
    val now by RadioPlayer.now.collectAsState()
    val isPlaying by RadioPlayer.playing.collectAsState()
    val loading by RadioPlayer.loading.collectAsState()
    val error by RadioPlayer.error.collectAsState()
    val shift by RadioPlayer.shift.collectAsState()
    val ctx = LocalContext.current
    var sheet by remember { mutableStateOf(false) }
    val station = st ?: return
    val (title, artist) = Radio.split(now)
    val playingNow = isPlaying || (loading && !shift.paused)
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).glass(RoundedCornerShape(20.dp)),
        color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StationLogo(station, 44.dp)
            Column(Modifier.weight(1f).clickable { sheet = true }.padding(horizontal = 12.dp)) {
                Text(station.name + stateLine(loading, shift), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(error ?: title.ifBlank { T("Live") }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                val sub = artist.ifBlank { station.country }
                if (sub.isNotBlank() && error == null) Text(sub, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (shift.can) IconButton(onClick = { RadioPlayer.seek(-RadioShift.STEP) }) { Icon(Icons.Filled.Replay30, T("30 seconds back")) }
            IconButton(onClick = { RadioPlayer.toggle() }) {
                Icon(if (playingNow) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playingNow) T("Pause") else T("Play"))
            }
            IconButton(onClick = { RadioPlayer.stop(ctx) }) { Icon(Icons.Filled.Stop, T("Stop")) }
        }
    }
    if (sheet) RadioSheet(station, title, artist, playingNow, shift) { sheet = false }
}

private fun stateLine(loading: Boolean, shift: RadioPlayer.Shift): String {
    val state = shift.text
    return (if (loading && !shift.paused) T("  ·  tuning in…") else "") + (if (state.isNotEmpty()) "  ·  $state" else "")
}

/** The radio player sheet: the song, pause & rewind (±30 s, Live) and the synced lyrics of the moment playing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadioSheet(station: RadioStation, title: String, artist: String, playingNow: Boolean, shift: RadioPlayer.Shift,
                       onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StationLogo(station, 64.dp)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(station.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(title.ifBlank { T("Live") }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(shift.text.ifEmpty { if (shift.can) T("Live") else "" }, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp))
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (shift.can) IconButton(onClick = { RadioPlayer.seek(-RadioShift.STEP) }) { Icon(Icons.Filled.Replay30, T("30 seconds back")) }
                androidx.compose.material3.FilledIconButton(onClick = { RadioPlayer.toggle() }, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Icon(if (playingNow) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playingNow) T("Pause") else T("Play"))
                }
                if (shift.can) IconButton(onClick = { RadioPlayer.seek(RadioShift.STEP) }, enabled = shift.behind >= RadioShift.LIVE_SLACK || shift.seekBehind != null) {
                    Icon(Icons.Filled.Forward30, T("30 seconds forward"))
                }
                if (shift.can) androidx.compose.material3.TextButton(onClick = { RadioPlayer.live() },
                    enabled = shift.paused || shift.behind >= RadioShift.LIVE_SLACK) { Text(T("Live")) }
                IconButton(onClick = { RadioPlayer.stop(ctx); onDismiss() }) { Icon(Icons.Filled.Stop, T("Stop")) }
            }
            Text(T("Lyrics"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp))
            uk.berrie.tv.ui.common.LyricsView(Modifier.fillMaxWidth().height(340.dp), size = 18.sp,
                now = MaterialTheme.colorScheme.onSurface, other = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
                before = 3, after = 4)
        }
    }
}
