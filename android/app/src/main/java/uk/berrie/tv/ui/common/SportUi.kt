package uk.berrie.tv.ui.common

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import uk.berrie.tv.data.Chances
import uk.berrie.tv.data.ClockKind
import uk.berrie.tv.data.Lineup
import uk.berrie.tv.data.MatchStat
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportModel
import uk.berrie.tv.data.SportTeam
import uk.berrie.tv.data.T

// The pieces of the Sport screens the phone and the Android TV share (crests, the clock, bars, the pitch).

object SportColors {
    val live = Color(0xFFFF5A5F)
    val home = Color(0xFF4FC3F7)
    val away = Color(0xFFFFB74D)
    val draw = Color(0xFF9E9E9E)
    val win = Color(0xFF43A047)
    val loss = Color(0xFFE53935)
    val pitch = Color(0xFF2E7D32)
    val pitchLine = Color(0x55FFFFFF)

    fun result(r: String): Color = when (r) { "W" -> win; "D" -> draw; "L" -> loss; else -> draw }
    fun of(hex: String?): Color? = hex?.let { SportLogic.argb(it) }?.let { Color(it) }
}

/** A team's crest, or its short name in a circle. */
@Composable
fun Crest(t: SportTeam, size: Dp = 28.dp) = CrestImage(t.logo, t.short.ifBlank { t.name }, size)

@Composable
fun CrestImage(logo: String, name: String, size: Dp = 28.dp) {
    if (logo.isNotBlank()) AsyncImage(logo, contentDescription = name, contentScale = ContentScale.Fit, modifier = Modifier.size(size))
    else Box(Modifier.size(size).background(Color(0x33FFFFFF), CircleShape), contentAlignment = Alignment.Center) {
        Text3(name.take(3), (size.value / 3).sp)
    }
}

@Composable
private fun Text3(s: String, size: TextUnit) = androidx.compose.material3.Text(s, fontSize = size, fontWeight = FontWeight.Bold, maxLines = 1)

/** "20:45", a pulsing "● 67'" or "FT". */
@Composable
fun MatchClockText(m: SportMatch, fontSize: TextUnit = 14.sp, color: Color = Color.Unspecified) {
    val c = SportLogic.clock(m)
    if (c.kind == ClockKind.LIVE) {
        val pulse = rememberInfiniteTransition(label = "live")
        val a by pulse.animateFloat(1f, .45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "liveA")
        androidx.compose.material3.Text(c.text, color = SportColors.live, fontWeight = FontWeight.Bold, fontSize = fontSize, modifier = Modifier.alpha(a), maxLines = 1)
    } else androidx.compose.material3.Text(c.text, fontSize = fontSize, color = if (c.kind == ClockKind.OVER) Color(0xFF9E9E9E) else color, maxLines = 1,
        fontWeight = if (c.kind == ClockKind.KICKOFF) FontWeight.SemiBold else FontWeight.Normal)
}

/** The score, "vs" or the dimmed "? – ?". */
@Composable
fun ScoreText(m: SportMatch, show: Boolean, fontSize: TextUnit = 16.sp, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val hidden = SportLogic.hidden(m, show)
    androidx.compose.material3.Text(SportLogic.scoreText(m, show), fontSize = fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, color = color,
        maxLines = 1, modifier = modifier.alpha(if (hidden) .55f else 1f))
}

/** A stat: the two numbers with the label between, and a two-colour bar. */
@Composable
fun StatBar(s: MatchStat, textColor: Color = Color.Unspecified) {
    val hp = SportLogic.statHomePct(s)
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Text(SportLogic.statValue(s.home, s.pct), fontWeight = FontWeight.Bold, color = textColor)
            androidx.compose.material3.Text(T(s.label), textAlign = TextAlign.Center, color = textColor, modifier = Modifier.weight(1f), maxLines = 1)
            androidx.compose.material3.Text(SportLogic.statValue(s.away, s.pct), fontWeight = FontWeight.Bold, color = textColor)
        }
        Row(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
            if (hp > 0) Box(Modifier.weight(hp.toFloat()).height(6.dp).background(SportColors.home))
            if (hp < 100) Box(Modifier.weight((100 - hp).toFloat()).height(6.dp).background(SportColors.away))
        }
    }
}

/** Home / draw / away in percent, as one bar with the numbers in it. */
@Composable
fun ChancesBar(label: String, p: Chances, labelColor: Color = Color.Unspecified) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        androidx.compose.material3.Text(label, fontSize = 13.sp, color = labelColor, modifier = Modifier.padding(bottom = 4.dp))
        Row(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(6.dp))) {
            listOf(p.home to SportColors.home, p.draw to SportColors.draw, p.away to SportColors.away).forEach { (v, c) ->
                if (v > 0) Box(Modifier.weight(v.toFloat()).height(22.dp).background(c), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Text("$v%", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

/** A W/D/L chip of the form. */
@Composable
fun WdlChip(r: String) {
    Box(Modifier.padding(end = 4.dp).size(22.dp).background(SportColors.result(r), RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text(r, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** A team's starting eleven on a green pitch, keeper at the bottom: the shirt number and the surname. */
@Composable
fun Pitch(lu: Lineup, modifier: Modifier = Modifier) {
    val rows = SportLogic.formationRows(lu.formation, lu.starters)
    val shirt = if (lu.team == "away") SportColors.away else SportColors.home
    Column(modifier.background(SportColors.pitch, RoundedCornerShape(12.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (lu.formation.isNotBlank()) androidx.compose.material3.Text(lu.formation, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        rows.reversed().forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                line.forEach { p ->
                    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(26.dp).background(shirt, CircleShape), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.Text(p.number, color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        androidx.compose.material3.Text(SportLogic.surname(p.name), color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Every 30 s while the Sport page shows: whatever is live on it (the day, the match, the table). */
@Composable
fun SportLiveRefresh(model: SportModel) {
    LaunchedEffect(model) { while (true) { delay(30_000); model.refreshLive() } }
}

/**
 * The goal banner (docs/API_DEC12.md A): "⚽ Goal in Ajax – PSV" or, with the scores shown, "⚽ 2–1 · 63' Player · Ajax – PSV",
 * ~8 s, one at a time. [onOpen] (a tap): the match page; null: a tap only closes it (the player).
 */
@Composable
fun GoalBannerBar(follow: uk.berrie.tv.data.SportFollow, modifier: Modifier = Modifier, big: Boolean = false, onOpen: ((SportMatch) -> Unit)? = null) {
    val b by follow.banner.collectAsState()
    androidx.compose.animation.AnimatedVisibility(b != null, modifier = modifier,
        enter = androidx.compose.animation.slideInVertically { -it } + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.slideOutVertically { -it } + androidx.compose.animation.fadeOut()) {
        val g = b ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(if (big) 18.dp else 14.dp)
        Row(Modifier.padding(if (big) 16.dp else 8.dp).background(Color(0xF0101828), shape)
            .clip(shape)
            // a tap without taking the focus (the TV keeps its focus where it is)
            .pointerInput(g) { detectTapGestures { follow.dismiss(); onOpen?.invoke(uk.berrie.tv.data.GoalLogic.stub(g.goal)) } }
            .padding(horizontal = if (big) 22.dp else 14.dp, vertical = if (big) 14.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!g.goal.spoiler) {
                CrestImage(g.goal.home.logo, g.goal.home.short.ifBlank { g.goal.home.name }, if (big) 30.dp else 22.dp)
                androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                CrestImage(g.goal.away.logo, g.goal.away.short.ifBlank { g.goal.away.name }, if (big) 30.dp else 22.dp)
                androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
            }
            androidx.compose.material3.Text(g.text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (big) 22.sp else 15.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}


/** /streams/status while [on] (the match page with "Watch next to …"): now and every 15 s. */
@Composable
fun rememberStreamsStatus(state: uk.berrie.tv.data.AppState, on: Boolean): uk.berrie.tv.data.StreamsStatus? {
    var st by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<uk.berrie.tv.data.StreamsStatus?>(null) }
    androidx.compose.runtime.LaunchedEffect(on) {
        while (on) {
            state.api?.let { a -> runCatching { a.streamsStatus() }.onSuccess { st = it } }
            kotlinx.coroutines.delay(uk.berrie.tv.data.SourceLogic.REFRESH_MS)
        }
    }
    return st
}

/** "Watch recording" of a match (docs/API_DEC12.md C): a finished one from the start, a running one from its start too. */
object SportPlay {
    /** The match page's Watch: the first of its channels in the viewer's list, with the match known (the info panel). */
    fun watch(ctx: android.content.Context, state: uk.berrie.tv.data.AppState, m: SportMatch) {
        for (id in m.channelIds) {
            val g = state.groupOf(id) ?: continue
            uk.berrie.tv.player.PlayerActivity.live(ctx, g.key, id, match = m.id)
            return
        }
        state.say(T("This channel is not in your channel list"))
    }

    /** "Watch next to …": the channel watched last, when [m] is live, has a channel and is not on that channel. */
    fun nextTo(state: uk.berrie.tv.data.AppState, m: SportMatch): uk.berrie.tv.data.ChannelGroup? {
        if (!m.live) return null
        val g = state.groupByKey(state.settings.value.lastChannelKey) ?: return null
        val cid = uk.berrie.tv.data.LiveMatchLogic.channelOf(m) { state.groupOf(it) != null } ?: return null
        return g.takeIf { !it.contains(cid) && m.channelIds.none { id -> it.contains(id) } }
    }

    /** Can [first] and the match's channel open side by side now (per source, data/Sources.kt)? */
    fun nextToAvail(st: uk.berrie.tv.data.StreamsStatus?, state: uk.berrie.tv.data.AppState, m: SportMatch,
                    first: uk.berrie.tv.data.ChannelGroup): uk.berrie.tv.data.Playable {
        val g = uk.berrie.tv.data.LiveMatchLogic.channelOf(m) { state.groupOf(it) != null }?.let { state.groupOf(it) }
            ?: return uk.berrie.tv.data.Playable(uk.berrie.tv.data.Avail.UNKNOWN)
        return uk.berrie.tv.data.SourceLogic.pair(st, first.ids, first.source, g.ids, g.source, false, g.sourceName)
    }

    /** "⧉ Watch next to NPO 1 · ● Free" (or the label alone; the reason goes under it, data/Sources.kt). */
    fun nextToLabel(first: uk.berrie.tv.data.ChannelGroup, p: uk.berrie.tv.data.Playable): String =
        uk.berrie.tv.data.SourceLogic.withBadge(if (p.avail == uk.berrie.tv.data.Avail.UNKNOWN) "" else p.badge, "⧉ " + T("Watch next to %s", first.name)) +
            if (p.avail == uk.berrie.tv.data.Avail.FREE) " · ● " + T("Free") else ""

    /** The match page's "Watch next to …": opens both, or (not possible now) says why. */
    fun nextToPress(ctx: android.content.Context, state: uk.berrie.tv.data.AppState, m: SportMatch,
                    first: uk.berrie.tv.data.ChannelGroup, p: uk.berrie.tv.data.Playable) {
        if (p.ok) watchNextTo(ctx, state, m, first) else state.say(p.reason)
    }

    /** Plays [first] with [m] as the second screen next to it. */
    fun watchNextTo(ctx: android.content.Context, state: uk.berrie.tv.data.AppState, m: SportMatch, first: uk.berrie.tv.data.ChannelGroup) {
        val cid = uk.berrie.tv.data.LiveMatchLogic.channelOf(m) { state.groupOf(it) != null } ?: return
        uk.berrie.tv.player.PlayerActivity.live(ctx, first.key, second = cid)
    }

    fun recording(ctx: android.content.Context, m: SportMatch, r: uk.berrie.tv.data.ItemRecording) {
        val id = r.id ?: return
        if (r.state == "recording") uk.berrie.tv.player.PlayerActivity.recordingLive(ctx, id, m.title, fromStart = true)
        else uk.berrie.tv.player.PlayerActivity.recording(ctx, id)
    }
}
