package uk.berrie.tv.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sun.jna.Native
import uk.berrie.tv.data.Backdrop
import uk.berrie.tv.data.LiveMatchLogic
import uk.berrie.tv.data.PanelTab
import uk.berrie.tv.data.Place
import uk.berrie.tv.data.ScoreGate
import uk.berrie.tv.data.SplitLayout
import uk.berrie.tv.data.SplitLogic
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.T
import java.awt.Canvas
import javax.swing.SwingUtilities

// The live info panel beside the picture (key I) and the split screen (a second mpv in a second video area). Compose
// cannot draw over mpv's native windows, so the panel, the backdrop and the split screen's buttons sit around them.

private fun Modifier.place(p: Place, w: Dp, h: Dp) = offset(w * p.x, h * p.y).size(w * p.w, h * p.h)

/**
 * The video area: the first picture ([first], always the first child, so mpv's window is never rebuilt) and, with the
 * split screen on, the backdrop and the second picture. Each picture is made 16:9 inside its place, so the backdrop
 * shows in the free space.
 */
@Composable
fun VideoArea(state: DesktopState, modifier: Modifier, first: @Composable (Modifier) -> Unit) {
    val sp = state.split
    val on = sp.active && sp.allowed()
    BoxWithConstraints(modifier) {
        val w = maxWidth; val h = maxHeight
        val s = sp.state
        val layout = SplitLogic.shown(s, portraitPhone = false)
        val pa = SplitLogic.fit(SplitLogic.placeOf(s, layout, 0), w.value, h.value)
        val pb = SplitLogic.fit(SplitLogic.placeOf(s, layout, 1), w.value, h.value)
        if (on) {
            val info by state.liveInfo.state.collectAsState()
            val current by state.liveInfo.current.collectAsState()
            val show = state.settings.showScores
            val (mm, om) = if (s.main == 0) current to sp.match else sp.match to current
            val others = LiveMatchLogic.others(info.day?.leagues ?: emptyList(), current?.id, show) { state.groupOf(it) != null }
            val mainLogo = (if (s.main == 0) state.playing?.group else sp.group)?.logo ?: ""
            val data = SplitLogic.backdropData(mm, om, blurSupported = true, hasPicture = mainLogo.isNotBlank(), hasInfo = true)
            DesktopBackdrop(SplitLogic.backdrop(s.backdrop, data), layout, show, mm, om, others, mainLogo, Modifier.fillMaxSize())
        }
        // one call site: mpv's window stays when the split screen opens or closes
        first(if (on) Modifier.place(pa, w, h) else Modifier.fillMaxSize())
        if (on) {
            SwingPanel(
                background = Color.Black, modifier = Modifier.place(pb, w, h),
                factory = {
                    object : Canvas() {
                        override fun addNotify() {
                            super.addNotify()
                            val canvas = this
                            SwingUtilities.invokeLater { runCatching { sp.attach(Native.getComponentID(canvas)) } }
                        }
                    }.apply { background = java.awt.Color.BLACK }
                },
            )
            // which picture has the sound: a thin line under it (Compose cannot draw over mpv)
            val main = if (s.main == 0) pa else pb
            Box(Modifier.offset(w * main.x, h * (main.y + main.h)).size(w * main.w, 3.dp).background(Color(0xFF7FD3FF)))
        }
    }
}

@Composable
private fun DesktopBackdrop(b: Backdrop, layout: SplitLayout, show: Boolean, mm: SportMatch?, om: SportMatch?,
                            others: List<uk.berrie.tv.data.OtherLine>, logo: String, modifier: Modifier) {
    val theme = Brush.linearGradient(listOf(Color(0xFF0D1220), Color(0xFF1B2A4A), Color(0xFF3A1F45)))
    Box(modifier) {
        when (b) {
            Backdrop.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
            Backdrop.THEME, Backdrop.SCOREBOARD, Backdrop.INFO -> Box(Modifier.fillMaxSize().background(theme))
            // the channel's logo, blurred and dark (a still: mpv's picture cannot be copied cheaply here)
            Backdrop.BLUR -> {
                Box(Modifier.fillMaxSize().background(Color.Black))
                AsyncImage(logo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(40.dp).alpha(.45f))
            }
            Backdrop.CLUBS -> {
                val (home, away) = SplitLogic.clubColours(mm)
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(home), Color(home).copy(alpha = .35f)))))
                    Box(Modifier.weight(1f).fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(away).copy(alpha = .35f), Color(away)))))
                }
                Box(Modifier.fillMaxSize().background(Color(0x99000000)))
                mm?.let { m ->
                    Box(Modifier.align(Alignment.TopStart).padding(16.dp).alpha(.6f)) { Crest(m.home, 56.dp) }
                    Box(Modifier.align(Alignment.TopEnd).padding(16.dp).alpha(.6f)) { Crest(m.away, 56.dp) }
                }
            }
        }
        val lines = when (b) {
            Backdrop.SCOREBOARD -> SplitLogic.scoreboard(mm, om, show)
            Backdrop.INFO -> SplitLogic.ticker(mm, om, others, show)
            else -> emptyList()
        }
        if (lines.isNotEmpty()) {
            val where = if (layout == SplitLayout.BIG) Modifier.align(Alignment.BottomEnd).fillMaxWidth(.3f) else Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            Column(where.padding(12.dp).background(Color(0xCC0D1220), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                lines.forEach { Text(it, color = Color.White, fontSize = if (b == Backdrop.SCOREBOARD) 16.sp else 13.sp,
                    fontWeight = if (b == Backdrop.SCOREBOARD) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** The split screen's buttons, under the pictures: layout (L), sound (A), the other picture (Tab), settings, close (Esc). */
@Composable
fun SplitBar(state: DesktopState) {
    val sp = state.split
    val s = sp.state
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { sp.cycle() }) { Text("▦ " + SplitLogic.shown(s, false).label + "  (L)") }
        OutlinedButton(onClick = { sp.switchSound() }) { Text("🔊 " + SplitLogic.sound(s).label + "  (A)") }
        OutlinedButton(onClick = { sp.selectOther() }) { Text("⇄ " + T("Swap") + "  (Tab)") }
        OutlinedButton(onClick = { sp.showSettings = true }) { Text("⚙ " + T("Split screen…")) }
        if (state.liveInfo.current.value != null) OutlinedButton(onClick = { state.togglePanel() }) { Text("ℹ " + T("Match info") + "  (I)") }
        // the selected screen is a recording: seek it (← → too)
        val pm = state.playing?.mode
        if ((s.main == 1 && sp.rec != null) || (s.main == 0 && (pm == "recording" || pm == "reclive"))) {
            OutlinedButton(onClick = { sp.seekSelected(-10.0) }) { Text("⏪ 10 s") }
            OutlinedButton(onClick = { sp.seekSelected(30.0) }) { Text("30 s ⏩") }
        }
        Box(Modifier.weight(1f))
        TextButton(onClick = { sp.closeSecond() }) { Text("✕ " + T("Close second screen") + "  (Esc)") }
    }
    // a recording screen at its end (under the picture: Compose cannot draw over mpv): Replay / Close
    if (sp.recState?.ended == true) EndedRow(T("Ended") + ": " + (sp.rec?.title ?: ""), { sp.replay() }) { sp.update(s.copy(main = 0)); sp.closeSecond() }
    if (sp.firstEnded) EndedRow(T("Ended") + ": " + (state.playing?.title ?: ""), {
        sp.firstEnded = false; state.scope.launch { runCatching { state.mpv?.command("seek", 0, "absolute"); state.mpv?.set("pause", false) } }
    }) { sp.firstEnded = false; sp.update(s.copy(main = 1)); sp.closeSecond() }
}

@Composable
private fun EndedRow(text: String, onReplay: () -> Unit, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Button(onClick = onReplay) { Text("↺ " + T("Replay")) }
        OutlinedButton(onClick = onClose) { Text("✕ " + T("Close")) }
    }
}

/** The info panel beside the picture (~30 %). */
@Composable
fun LivePanel(state: DesktopState, modifier: Modifier) {
    val info = state.liveInfo
    val st by info.state.collectAsState()
    val m = st.match ?: return
    val show = state.settings.showScores
    val look = LocalLook.current
    Column(modifier.background(MaterialTheme.colorScheme.background).background(look.glass).padding(top = 8.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.leagueName.ifBlank { T("Live") }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = { info.close() }) { Icon(Icons.Filled.Close, T("Close")) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(LiveMatchLogic.tabs(m)) { t -> FilterChip(selected = t == st.tab, onClick = { info.setTab(t) }, label = { Text(t.label) }) }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp)) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Crest(m.home, 30.dp)
                        Text(m.home.short.ifBlank { m.home.name }, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                        Score(m, show, 22.sp)
                        Text(m.away.short.ifBlank { m.away.name }, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                        Crest(m.away, 30.dp)
                    }
                    ClockText(m)
                    SportLogic.spoilerMark(m)?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
            }
            val gate = LiveMatchLogic.gate(m, show)
            if (gate != ScoreGate.OPEN) item(key = "gate") {
                Button(onClick = { if (gate == ScoreGate.REVEAL) info.reveal() else state.toggleScores() }) {
                    Text("👁 " + if (gate == ScoreGate.REVEAL) T("Show the score") else T("Show scores"))
                }
            }
            val muted = @Composable { t: String -> Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp)) }
            when (st.tab) {
                PanelTab.LIVE -> {
                    val v = LiveMatchLogic.live(m, show)
                    v.note?.let { n -> item(key = "note") { muted(n) } }
                    items(v.events, key = { it.minute + it.icon + it.text }) { e ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = if (e.team == "away") Arrangement.End else Arrangement.Start) {
                            Text(e.minute, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 6.dp))
                            Text(e.icon + " " + e.text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                PanelTab.STATS -> {
                    LiveMatchLogic.statsNote(m, show)?.let { n -> item(key = "note") { muted(n) } }
                    items(LiveMatchLogic.stats(m, show), key = { it.key + it.label }) { StatRow(it) }
                }
                PanelTab.TABLE -> {
                    val tv = LiveMatchLogic.table(st.table, m, show)
                    if (tv == null) item(key = "wait") { muted(T("Loading…")) } else {
                        tv.note?.let { n -> item(key = "note") { muted(n) } }
                        tv.groups.forEachIndexed { gi, g ->
                            if (g.name.isNotBlank()) item(key = "g$gi") { Text(g.name, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                            items(g.rows, key = { "r$gi-" + it.teamId + it.team }) { r ->
                                val mark = r.teamId in tv.highlight
                                Row(Modifier.fillMaxWidth().background(if (mark) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 4.dp, vertical = 3.dp)) {
                                    Text("${r.rank}", modifier = Modifier.width(26.dp), style = MaterialTheme.typography.bodySmall)
                                    Text(r.short.ifBlank { r.team }, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (mark) FontWeight.Bold else FontWeight.Normal, style = MaterialTheme.typography.bodySmall)
                                    Text("${r.played}", modifier = Modifier.width(28.dp), style = MaterialTheme.typography.bodySmall)
                                    Text(SportLogic.goalDiff(r.gd), modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
                                    Text("${r.points}", modifier = Modifier.width(30.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                                    if (tv.live) Text(r.live?.score ?: "", color = SportColors.live, modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                PanelTab.OTHER -> {
                    item(key = "status-loop") { if (!state.split.active) SplitStatusLoop(state) }
                    val lines = LiveMatchLogic.others(st.day?.leagues ?: emptyList(), m.id, show) { state.groupOf(it) != null }
                    if (lines.isEmpty()) item(key = "none") { muted(T("No other live matches")) }
                    items(lines, key = { "o" + it.match.id }) { o ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Row(Modifier.fillMaxWidth().clickable(enabled = o.channelId != null) {
                                o.channelId?.let { cid -> state.groupOf(cid)?.let { g -> state.playLive(g, g.variants.firstOrNull { it.id == cid }) } }
                            }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(SportLogic.mineMark(o.match) + o.match.home.short.ifBlank { o.match.home.name }, modifier = Modifier.weight(1f), maxLines = 1)
                                Text(o.score, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                                Text(o.match.away.short.ifBlank { o.match.away.name }, modifier = Modifier.weight(1f), maxLines = 1)
                                Text(o.clock, color = SportColors.live, style = MaterialTheme.typography.labelSmall)
                            }
                            val pg = o.channelId?.let { state.groupOf(it) }
                            val pa = if (!state.split.active && pg != null) state.split.avail(pg) else null
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                pa?.let { uk.berrie.tv.ui.common.SourceBadge(it.badge, Modifier.padding(end = 4.dp), 10) }
                                Text(if (o.channelId != null) SportLogic.channelLine(o.match) else T("Not in your channels"),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            // the second screen: normal with a green "Free", or dimmed with the reason (selecting it says why)
                            if (pa != null && pg != null) TextButton(onClick = { state.split.pick(pg, o.channelId, o.match, pa) }, modifier = Modifier.alpha(if (pa.ok) 1f else .5f)) {
                                Column {
                                    Text("⧉ " + T("Add as second screen") + (if (pa.avail == uk.berrie.tv.data.Avail.FREE) " · ● " + T("Free") else ""))
                                    if (!pa.ok && pa.reason.isNotBlank()) Text(pa.reason, style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFB74D), maxLines = 1)
                                }
                            }
                        }
                    }
                }
                PanelTab.LINEUPS -> {
                    val lus = LiveMatchLogic.lineups(m)
                    if (lus.isEmpty()) item(key = "none") { muted(T("No lineups yet")) }
                    listOf("home", "away").mapNotNull { sd -> lus.firstOrNull { it.team == sd } }.forEach { lu ->
                        item(key = "lu-" + lu.team) {
                            Column {
                                Text(if (lu.team == "home") m.home.name else m.away.name, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                                Pitch(lu, Modifier.fillMaxWidth())
                                if (lu.subs.isNotEmpty()) muted(T("Bench: ") + lu.subs.joinToString(", ") { SportLogic.surname(it.name) })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keeps the split screen's /streams/status fresh while shown: now and every 15 s. */
@Composable
fun SplitStatusLoop(state: DesktopState) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) { state.split.refreshStatus(); kotlinx.coroutines.delay(uk.berrie.tv.data.SourceLogic.REFRESH_MS) }
    }
}

/** The dialogs of the split screen: why there is none, the second screen picker, the settings. */
@Composable
fun SplitDialogs(state: DesktopState) {
    val sp = state.split
    sp.message?.let { msg ->
        AlertDialog(
            onDismissRequest = { sp.message = null },
            title = { Text(T("Second screen")) },
            text = { Text(msg) },
            confirmButton = {
                if (state.liveInfo.current.value != null) Button(onClick = { sp.message = null; if (!state.liveInfo.state.value.open) state.liveInfo.open() }) { Text("ℹ " + T("Match info")) }
                else TextButton(onClick = { sp.message = null }) { Text(T("OK")) }
            },
            dismissButton = { if (state.liveInfo.current.value != null) TextButton(onClick = { sp.message = null }) { Text(T("OK")) } },
        )
    }
    if (sp.picker) {
        SplitStatusLoop(state)
        val info by state.liveInfo.state.collectAsState()
        val current by state.liveInfo.current.collectAsState()
        val stt = sp.pickStatus
        val pl = state.playing
        val recs = androidx.compose.runtime.remember(state.library, state.upcoming, info.day) {
            uk.berrie.tv.data.SplitRec.picks(state.library ?: emptyList(), state.upcoming ?: emptyList(), uk.berrie.tv.ui.common.Fmt.now(),
                info.day?.leagues?.flatMap { it.matches }?.map { it.title } ?: emptyList(),
                excludeId = pl?.takeIf { it.mode != "live" }?.recordingId?.takeIf { it > 0 })
        }
        val hasRecs = recs.isNotEmpty()
        fun avail(g: uk.berrie.tv.data.ChannelGroup) = uk.berrie.tv.data.SplitRec.hint(sp.avail(g), hasRecs)
        val lines = LiveMatchLogic.others(info.day?.leagues ?: emptyList(), current?.id, state.settings.showScores) { state.groupOf(it) != null }
            .filter { it.channelId != null }
            .mapNotNull { o -> state.groupOf(o.channelId!!)?.let { g -> Triple(o, g, avail(g)) } }
            .sortedBy { if (it.third.ok) 0 else 1 }
        val hidden = state.settings.hiddenGroups
        val channels = uk.berrie.tv.data.SourceLogic.playableFirst(state.groups.filter { it.group !in hidden }.sortedBy { if (it.favorite) 0 else 1 }) { avail(it) }
        var chosenTab by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<uk.berrie.tv.data.PickTab?>(null) }
        val tab = chosenTab ?: if (stt == null) uk.berrie.tv.data.PickTab.LIVE else uk.berrie.tv.data.SplitRec.firstTab(channels.map { it.second }, hasRecs)
        val live = tab == uk.berrie.tv.data.PickTab.LIVE
        fun choose(g: uk.berrie.tv.data.ChannelGroup, cid: Long?, m: uk.berrie.tv.data.SportMatch?, pa: uk.berrie.tv.data.Playable) {
            if (pa.toRecordings) chosenTab = uk.berrie.tv.data.PickTab.RECORDINGS else sp.pick(g, cid, m, pa)
        }
        AlertDialog(
            onDismissRequest = { sp.picker = false },
            title = { Text(T("Second screen")) },
            text = {
                // live channels (playable with a green "Free", or dimmed with the reason, with the source badge) and recordings (always free)
                LazyColumn(Modifier.width(520.dp).height(460.dp)) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = live, onClick = { chosenTab = uk.berrie.tv.data.PickTab.LIVE }, label = { Text(T("Live channels")) })
                            FilterChip(selected = !live, onClick = { chosenTab = uk.berrie.tv.data.PickTab.RECORDINGS }, label = { Text(T("Recordings") + " (${recs.size})") })
                        }
                        uk.berrie.tv.ui.common.FreeNowLine(if (!live) T("From the recording: no stream needed")
                            else stt?.let { uk.berrie.tv.data.SourceLogic.freeLine(it) } ?: T("Checking the streams…"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (live) {
                        if (lines.isEmpty() && pl?.mode == "live") item { Text(T("No other live matches on your channels"), modifier = Modifier.padding(vertical = 6.dp)) }
                        items(lines, key = { it.first.match.id }) { (o, g, pa) ->
                            uk.berrie.tv.ui.common.PickRow(o.match.home.name + " " + o.score + " " + o.match.away.name + " · " + o.clock, g.name, pa,
                                { choose(g, o.channelId, o.match, pa) }, textColor = MaterialTheme.colorScheme.onSurface)
                        }
                        item { Text(T("Channels"), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                        items(channels, key = { "c" + it.first.key }) { (g, pa) ->
                            uk.berrie.tv.ui.common.PickRow("${g.number}  ${g.name}", null, pa, { choose(g, null, null, pa) },
                                textColor = MaterialTheme.colorScheme.onSurface)
                        }
                    } else {
                        if (recs.isEmpty()) item { Text(T("No recordings yet"), modifier = Modifier.padding(vertical = 6.dp)) }
                        items(recs, key = { "r" + it.id }) { r ->
                            uk.berrie.tv.ui.common.PickRow((if (r.live) "● " else "") + r.title,
                                listOf(uk.berrie.tv.ui.common.Fmt.dayTime(r.start), r.channel).filter { it.isNotBlank() }.joinToString(" · "),
                                uk.berrie.tv.data.SplitRec.playable(r), { sp.picker = false; sp.openRecording(r) }, textColor = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sp.picker = false; sp.showSettings = true }) { Text("⚙ " + T("Split screen…")) } },
            dismissButton = { TextButton(onClick = { sp.picker = false }) { Text(T("Close")) } },
        )
    }
    if (sp.showSettings) AlertDialog(
        onDismissRequest = { sp.showSettings = false },
        title = { Text(T("Split screen")) },
        text = { SplitSettingsBlock(state, Modifier.width(620.dp).height(460.dp)) },
        confirmButton = { TextButton(onClick = { sp.showSettings = false }) { Text(T("Close")) } },
    )
}

/** The split screen settings (the dialog and Settings), with "Try again" when this computer failed before. */
@Composable
fun SplitSettingsBlock(state: DesktopState, modifier: Modifier = Modifier) {
    Column(modifier) {
        uk.berrie.tv.ui.common.SplitSettings(state.settings.split, { state.split.prefsChanged(it) }, Modifier.weight(1f, fill = false),
            textColor = MaterialTheme.colorScheme.onSurface)
        if (state.settings.cannotPlayTwo) TextButton(onClick = { state.updateSettings { it.copy(cannotPlayTwo = false) } }) {
            Text(T("Try split screen again on this device"))
        }
    }
}
