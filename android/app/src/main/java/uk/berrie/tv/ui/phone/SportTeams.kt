package uk.berrie.tv.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.GoalAlerts
import uk.berrie.tv.data.GoalLogic
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TeamHit
import uk.berrie.tv.ui.common.CrestImage
import uk.berrie.tv.ui.common.Tone
import uk.berrie.tv.ui.common.glass

// Sport on the phone: the goal alert setting and "My teams" (docs/API_DEC12.md A, B).

/** "🔔 Goal alerts: Off · My teams · All matches". */
@Composable
internal fun GoalAlertChips(state: AppState) {
    val prefs by state.follow.prefs.collectAsState()
    val mode = GoalAlerts.of(prefs?.goalAlerts)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        item(key = "label") { Text("🔔 " + T("Goal alerts"), style = MaterialTheme.typography.labelLarge, color = Tone.muted) }
        items(GoalAlerts.entries, key = { it.key }) { m ->
            FilterChip(selected = m == mode, onClick = { state.follow.setMode(m) }, label = { Text(m.label) })
        }
    }
}

/** My teams: the order is the recording priority; add (search), remove, move up/down, Record per team. */
@Composable
internal fun MyTeamsPage(state: AppState, back: () -> Unit) {
    val prefs by state.follow.prefs.collectAsState()
    val teams = prefs?.teams ?: emptyList()
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<TeamHit>?>(null) }
    LaunchedEffect(Unit) { if (prefs == null) state.follow.loadPrefs() }
    LaunchedEffect(q) { delay(300); hits = state.follow.search(q.trim()) }
    Column(Modifier.fillMaxSize()) {
        AppBar(T("My teams"), navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, T("Back")) } })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item(key = "alerts") { Column(Modifier.padding(vertical = 4.dp)) { GoalAlertChips(state) } }
            item(key = "about") {
                Text(T("Higher in the list wins when two matches clash"), style = MaterialTheme.typography.bodySmall, color = Tone.muted,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
            if (prefs == null) item(key = "wait") { Text(T("Loading…"), color = Tone.muted) }
            else if (teams.isEmpty()) item(key = "none") { Text(T("You follow no teams yet. Search for one below."), color = Tone.muted) }
            itemsIndexed(teams, key = { _, t -> "t-" + t.teamId }) { i, t ->
                val shape = RoundedCornerShape(14.dp)
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).glass(shape).padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(GoalLogic.priorityLabel(i), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(22.dp))
                    CrestImage(t.logo, t.short.ifBlank { t.name }, 26.dp)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (t.leagueName.isNotBlank()) Text(t.leagueName, style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1)
                    }
                    if (prefs?.canRecord == true) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Switch(checked = t.record, onCheckedChange = { on -> state.follow.setTeams(GoalLogic.setRecord(teams, t.teamId, on)) })
                        Text(T("Record"), style = MaterialTheme.typography.labelSmall, color = Tone.muted)
                    }
                    Column {
                        IconButton(onClick = { state.follow.setTeams(GoalLogic.move(teams, i, i - 1)) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, T("Up")) }
                        IconButton(onClick = { state.follow.setTeams(GoalLogic.move(teams, i, i + 1)) }, enabled = i < teams.lastIndex) { Icon(Icons.Filled.KeyboardArrowDown, T("Down")) }
                    }
                    IconButton(onClick = { state.follow.setTeams(GoalLogic.remove(teams, t.teamId)) }) { Icon(Icons.Filled.Close, T("Remove")) }
                }
            }
            item(key = "add") {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text(T("Add a team")) }, placeholder = { Text(T("Search a team")) },
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp))
            }
            val followed = teams.map { it.teamId }.toSet()
            val list = hits?.filter { it.teamId !in followed } ?: emptyList()
            if (hits != null && list.isEmpty()) item(key = "nohits") { Text(T("No teams found"), color = Tone.muted, modifier = Modifier.padding(8.dp)) }
            items(list, key = { "h-" + it.teamId }) { h ->
                val full = teams.size >= GoalLogic.MAX_TEAMS
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = !full) { state.follow.setTeams(GoalLogic.add(teams, h)) }
                    .padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrestImage(h.logo, h.short.ifBlank { h.name }, 24.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (h.leagueName.isNotBlank()) Text(h.leagueName, style = MaterialTheme.typography.labelSmall, color = Tone.muted, maxLines = 1)
                    }
                    Text(if (full) T("Full") else "＋ " + T("Follow"), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
