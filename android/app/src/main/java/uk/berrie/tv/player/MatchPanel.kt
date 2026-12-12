package uk.berrie.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.berrie.tv.data.LiveInfo
import uk.berrie.tv.data.LiveMatchLogic
import uk.berrie.tv.data.OtherLine
import uk.berrie.tv.data.PanelTab
import uk.berrie.tv.data.ScoreGate
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.Crest
import uk.berrie.tv.ui.common.MatchClockText
import uk.berrie.tv.ui.common.Pitch
import uk.berrie.tv.ui.common.ScoreText
import uk.berrie.tv.ui.common.SportColors
import uk.berrie.tv.ui.common.StatBar

// The live info panel next to the picture (data/LiveMatch.kt): Live, Stats, Table, Other matches, Lineups. Android TV
// and a phone in landscape: on the right (~30 %), the video beside it; a phone in portrait: under the video.

private val PanelBg = Color(0xF20D1220)
private val Muted = Color(0xFFB0B8C8)
private val Focus = Color(0xFF4FC3F7)

/** A focusable, clickable line (the remote's OK presses it; the focus shows as a light border). */
@Composable
private fun Pressable(onClick: () -> Unit, modifier: Modifier = Modifier, focus: FocusRequester? = null, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Box(modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .border(2.dp, if (focused) Focus else Color.Transparent, RoundedCornerShape(10.dp))
        .clickable(interactionSource = src, indication = null, onClick = onClick)
        .padding(horizontal = 10.dp, vertical = 6.dp)) { content() }
}

/**
 * The panel. [show]: the person's "Show scores"; [onShowScores] switches it on; [onSwitch] plays a channel (Other matches);
 * [onSecond] (null: no second screen) opens a match as the second screen; [onClose]: Back / ✕.
 */
@Composable
fun MatchPanel(
    info: LiveInfo,
    show: Boolean,
    isTv: Boolean,
    has: (Long) -> Boolean,
    onShowScores: () -> Unit,
    onSwitch: (Long) -> Unit,
    onSecond: ((SportMatch, Long) -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Can a channel open as the second screen now (per source, data/Sources.kt); null: not known. */
    avail: (Long) -> uk.berrie.tv.data.Playable? = { null },
) {
    val st by info.state.collectAsState()
    val m = st.match ?: return
    val firstTab = remember { FocusRequester() }
    LaunchedEffect(isTv) { if (isTv) runCatching { firstTab.requestFocus() } }
    Column(modifier.background(PanelBg).padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.leagueName.ifBlank { T("Live") }, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Pressable(onClose) { Text("✕", color = Color.White, fontSize = 16.sp) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(LiveMatchLogic.tabs(m)) { t ->
                val on = t == st.tab
                Pressable({ info.setTab(t) }, Modifier.background(if (on) Color(0x334FC3F7) else Color.Transparent, RoundedCornerShape(10.dp)),
                    focus = if (t == PanelTab.LIVE) firstTab else null) {
                    Text(t.label, color = if (on) Color.White else Muted, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp, maxLines = 1)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
            // the score first, on every tab; "Show scores" (or "Show the score" of a recorded match) before anything else
            item(key = "head") { Head(m, show) }
            val gate = LiveMatchLogic.gate(m, show)
            if (gate != ScoreGate.OPEN) item(key = "gate") {
                Pressable({ if (gate == ScoreGate.REVEAL) info.reveal() else onShowScores() }, Modifier.padding(vertical = 6.dp)
                    .background(Color(0x22FFFFFF), RoundedCornerShape(10.dp))) {
                    Text(if (gate == ScoreGate.REVEAL) "👁 " + T("Show the score") else "👁 " + T("Show scores"), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            st.error?.takeIf { st.match?.details == null }?.let { e -> item(key = "err") { Text(e, color = Muted, fontSize = 13.sp) } }
            when (st.tab) {
                PanelTab.LIVE -> {
                    val v = LiveMatchLogic.live(m, show)
                    v.note?.let { n -> item(key = "note") { Text(n, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp)) } }
                    items(v.events, key = { it.minute + it.icon + it.text }) { e ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = if (e.team == "away") Arrangement.End else Arrangement.Start) {
                            Text(e.minute, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(end = 6.dp))
                            Text(e.icon + " " + e.text, color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
                PanelTab.STATS -> {
                    LiveMatchLogic.statsNote(m, show)?.let { n -> item(key = "note") { Text(n, color = Muted, fontSize = 13.sp) } }
                    items(LiveMatchLogic.stats(m, show), key = { it.key + it.label }) { StatBar(it, Color.White) }
                }
                PanelTab.TABLE -> {
                    val tv = LiveMatchLogic.table(st.table, m, show)
                    if (tv == null) item(key = "wait") { Text(T("Loading…"), color = Muted) }
                    else {
                        tv.note?.let { n -> item(key = "note") { Text(n, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp)) } }
                        tv.groups.forEachIndexed { gi, g ->
                            if (g.name.isNotBlank()) item(key = "g$gi") { Text(g.name, color = Muted, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                            items(g.rows, key = { "r$gi-" + it.teamId + it.team }) { r ->
                                val mark = r.teamId in tv.highlight
                                Row(Modifier.fillMaxWidth().background(if (mark) Color(0x334FC3F7) else Color.Transparent, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 4.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${r.rank}", color = Muted, fontSize = 13.sp, modifier = Modifier.width(24.dp))
                                    Text(r.short.ifBlank { r.team }, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (mark) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                                    Text("${r.played}", color = Muted, fontSize = 13.sp, modifier = Modifier.width(26.dp))
                                    Text(SportLogic.goalDiff(r.gd), color = Muted, fontSize = 13.sp, modifier = Modifier.width(34.dp))
                                    Text("${r.points}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(28.dp))
                                    if (tv.live) Text(r.live?.score ?: "", color = SportColors.live, fontSize = 12.sp, modifier = Modifier.width(34.dp))
                                }
                            }
                        }
                    }
                }
                PanelTab.OTHER -> {
                    val lines = LiveMatchLogic.others(st.day?.leagues ?: emptyList(), m.id, show, has)
                    if (lines.isEmpty()) item(key = "none") { Text(T("No other live matches"), color = Muted, fontSize = 13.sp) }
                    items(lines, key = { "o" + it.match.id }) { o -> OtherRow(o, onSwitch, onSecond, o.channelId?.let(avail)) }
                }
                PanelTab.LINEUPS -> {
                    val lus = LiveMatchLogic.lineups(m)
                    if (lus.isEmpty()) item(key = "none") { Text(T("No lineups yet"), color = Muted, fontSize = 13.sp) }
                    listOf("home", "away").mapNotNull { sd -> lus.firstOrNull { it.team == sd } }.forEach { lu ->
                        item(key = "lu-" + lu.team) {
                            Column {
                                Text(if (lu.team == "home") m.home.name else m.away.name, color = Color.White, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                                Pitch(lu, Modifier.fillMaxWidth())
                                if (lu.subs.isNotEmpty()) Text(T("Bench: ") + lu.subs.joinToString(", ") { SportLogic.surname(it.name) }, color = Muted, fontSize = 12.sp,
                                    modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Crests, the score (or "? – ?") and the clock. */
@Composable
private fun Head(m: SportMatch, show: Boolean) {
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Crest(m.home, 30.dp)
            Text(m.home.short.ifBlank { m.home.name }, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp), maxLines = 1)
            ScoreText(m, show, 22.sp, color = Color.White)
            Text(m.away.short.ifBlank { m.away.name }, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp), maxLines = 1)
            Crest(m.away, 30.dp)
        }
        MatchClockText(m, 14.sp, Color.White)
        SportLogic.spoilerMark(m)?.let { Text(it, color = Muted, fontSize = 12.sp) }
    }
}

/** A live match elsewhere: OK / tap switches to its channel; "Add as second screen" when that is possible. */
@Composable
private fun OtherRow(o: OtherLine, onSwitch: (Long) -> Unit, onSecond: ((SportMatch, Long) -> Unit)?, p: uk.berrie.tv.data.Playable?) {
    val m = o.match
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Pressable({ o.channelId?.let(onSwitch) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(SportLogic.mineMark(m) + m.home.short.ifBlank { m.home.name }, color = Color.White, fontSize = 13.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(o.score, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
                Text(m.away.short.ifBlank { m.away.name }, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                Text(o.clock, color = SportColors.live, fontSize = 12.sp)
            }
        }
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            p?.let { uk.berrie.tv.ui.common.SourceBadge(it.badge, Modifier.padding(end = 4.dp), 10) }
            Text(if (o.channelId != null) SportLogic.channelLine(m) else T("Not in your channels"), color = Muted, fontSize = 11.sp)
        }
        // the second screen: normal with a green "Free", or dimmed with the reason (selecting it says why)
        if (onSecond != null && o.channelId != null) Pressable({ onSecond(m, o.channelId) }) {
            val ok = p?.ok != false
            Column(Modifier.alpha(if (ok) 1f else .5f)) {
                Text("⧉ " + T("Add as second screen") + (if (p?.avail == uk.berrie.tv.data.Avail.FREE) " · ● " + T("Free") else ""),
                    color = if (ok) Focus else Muted, fontSize = 12.sp)
                if (!ok && p != null && p.reason.isNotBlank()) Text(p.reason, color = Color(0xFFFFB74D), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
