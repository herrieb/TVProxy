package uk.berrie.tv.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.GoalAlerts
import uk.berrie.tv.data.GoalLogic
import uk.berrie.tv.data.T
import uk.berrie.tv.data.TeamHit
import uk.berrie.tv.ui.common.CrestImage
import uk.berrie.tv.ui.common.Palette

// Sport on Android TV: the goal alert setting and "My teams" (docs/API_DEC12.md A, B), all reachable with the D-pad.

/** "🔔 Goal alerts: Off · My teams · All matches". */
@Composable
internal fun TvGoalAlerts(state: AppState) {
    val prefs by state.follow.prefs.collectAsState()
    val mode = GoalAlerts.of(prefs?.goalAlerts)
    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("🔔 " + T("Goal alerts"), color = Palette.muted)
        GoalAlerts.entries.forEach { m -> TvChoice(m == mode, m.label) { state.follow.setMode(m) } }
    }
}

/** My teams: the order is the recording priority; move up/down, Record, remove; add from the list or a search. */
@Composable
internal fun TvMyTeams(state: AppState, back: () -> Unit) {
    val prefs by state.follow.prefs.collectAsState()
    val teams = prefs?.teams ?: emptyList()
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<TeamHit>?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (prefs == null) state.follow.loadPrefs(); delay(50); runCatching { focus.requestFocus() } }
    LaunchedEffect(q) { delay(300); hits = state.follow.search(q.trim()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "head") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("★ " + T("My teams"), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(Modifier.focusRequester(focus)) { TvButton(TvStyle.Secondary, onClick = back) { Text(T("◀ Back")) } }
            }
        }
        item(key = "alerts") { TvGoalAlerts(state) }
        item(key = "about") { Text(T("Higher in the list wins when two matches clash"), color = Palette.muted, modifier = Modifier.padding(vertical = 6.dp)) }
        if (prefs == null) item(key = "wait") { Text(T("Loading…"), color = Palette.muted) }
        else if (teams.isEmpty()) item(key = "none") { Text(T("You follow no teams yet. Search for one below."), color = Palette.muted) }
        itemsIndexed(teams, key = { _, t -> "t-" + t.teamId }) { i, t ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(GoalLogic.priorityLabel(i), color = Palette.cyan, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                CrestImage(t.logo, t.short.ifBlank { t.name }, 30.dp)
                Column(Modifier.weight(1f)) {
                    Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (t.leagueName.isNotBlank()) Text(t.leagueName, color = Palette.muted, fontSize = 13.sp, maxLines = 1)
                }
                if (prefs?.canRecord == true) TvChoice(t.record, if (t.record) "⏺ " + T("Record") + " ✓" else "⏺ " + T("Record")) {
                    state.follow.setTeams(GoalLogic.setRecord(teams, t.teamId, !t.record))
                }
                TvButton(TvStyle.Secondary, enabled = i > 0, onClick = { state.follow.setTeams(GoalLogic.move(teams, i, i - 1)) }) { Text("▲") }
                TvButton(TvStyle.Secondary, enabled = i < teams.lastIndex, onClick = { state.follow.setTeams(GoalLogic.move(teams, i, i + 1)) }) { Text("▼") }
                TvButton(TvStyle.Secondary, onClick = { state.follow.setTeams(GoalLogic.remove(teams, t.teamId)) }) { Text("✕") }
            }
        }
        item(key = "add") {
            Column(Modifier.padding(top = 16.dp)) {
                RowTitle(T("Add a team"))
                androidx.compose.material3.OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, modifier = Modifier.width(560.dp),
                    placeholder = { androidx.compose.material3.Text(T("Search a team")) })
            }
        }
        val followed = teams.map { it.teamId }.toSet()
        val list = hits?.filter { it.teamId !in followed } ?: emptyList()
        if (hits != null && list.isEmpty()) item(key = "nohits") { Text(T("No teams found"), color = Palette.muted) }
        items(list, key = { "h-" + it.teamId }) { h ->
            val full = teams.size >= GoalLogic.MAX_TEAMS
            TvCard(onClick = { if (!full) state.follow.setTeams(GoalLogic.add(teams, h)) }, modifier = Modifier.fillMaxWidth(), focusedScale = 1.02f) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CrestImage(h.logo, h.short.ifBlank { h.name }, 28.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (h.leagueName.isNotBlank()) Text(h.leagueName, color = Palette.muted, fontSize = 13.sp, maxLines = 1)
                    }
                    Text(if (full) T("Full") else "＋ " + T("Follow"), color = Palette.cyan)
                }
            }
        }
    }
}
