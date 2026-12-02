package uk.berrie.tv.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Stop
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
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Radio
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
        AppBar("Radio", subtitle = list?.let { "${it.size} stations" },
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (history.isNotEmpty()) IconButton(onClick = { showHistory = true }) { Icon(Icons.Filled.History, "Played before") }
                // §12 Google Cast: the station on a Nest Hub / speaker; the phone stops playing it
                playing?.let { st ->
                    uk.berrie.tv.cast.GoogleCastButton(state, { uk.berrie.tv.data.CastLogic.radio(st.id) }, { 0.0 }) { RadioPlayer.stop(ctx) }
                }
            })
        if (showHistory) SongHistorySheet(playing?.name ?: "", history) { showHistory = false }
        if (list == null) { EmptyState(Icons.Filled.Radio, "Loading…"); return@Column }
        if (list.isEmpty() || country == null) { EmptyState(Icons.Filled.Radio, "No stations. Add them on the website: Admin → Radio."); return@Column }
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
        Text("Played before on $station", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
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

/** The play bar while the radio plays: station, what it plays (title and artist), pause and stop. */
@Composable
fun RadioBar() {
    val st by RadioPlayer.station.collectAsState()
    val now by RadioPlayer.now.collectAsState()
    val isPlaying by RadioPlayer.playing.collectAsState()
    val loading by RadioPlayer.loading.collectAsState()
    val error by RadioPlayer.error.collectAsState()
    val ctx = LocalContext.current
    val station = st ?: return
    val (title, artist) = Radio.split(now)
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).glass(RoundedCornerShape(20.dp)),
        color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StationLogo(station, 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(station.name + if (loading) "  ·  tuning in…" else "", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(error ?: title.ifBlank { "Live" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                val sub = artist.ifBlank { station.country }
                if (sub.isNotBlank() && error == null) Text(sub, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { RadioPlayer.toggle() }) {
                Icon(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (isPlaying) "Pause" else "Play")
            }
            IconButton(onClick = { RadioPlayer.stop(ctx) }) { Icon(Icons.Filled.Stop, "Stop") }
        }
    }
}
