package uk.berrie.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import uk.berrie.tv.ui.common.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// Sport (app/sport.py): the matches per league and day, the (live) table, a page per match. Shared by the
// Android (phone and TV) and the desktop app; the reference is webOS app.js (loadSport … sportMatchView) and
// logic.js (tableAsShown, formationRows). The scores are hidden until "Show scores" (per profile); so are the
// goals, the stats, the commentary and the live table: they give the score away.

// ---- the API (GET /sport/day, /sport/table/{league}, /sport/match/{id}) --------------------------------------------

@Serializable
data class SportTeam(
    val id: String = "",
    val name: String = "",
    val short: String = "",
    val logo: String = "",
    val color: String = "",
    val score: Int? = null,
    val form: String = "",
    val winner: Boolean = false,
)

@Serializable
data class SportGoal(
    val team: String = "",
    val minute: String = "",
    val player: String = "",
    @SerialName("own_goal") val ownGoal: Boolean = false,
    val penalty: Boolean = false,
)

@Serializable
data class SportDayCount(val date: String = "", val count: Int = 0)

/** A row of the table (also the match page's table_rows). */
@Serializable
data class TableZone(val color: String = "", val label: String = "")

@Serializable
data class TableLive(val score: String = "", val result: String = "", val opponent: String = "", val at: String = "", val clock: String = "")

@Serializable
data class TableRow(
    @SerialName("team_id") val teamId: String = "",
    val team: String = "",
    val short: String = "",
    val logo: String = "",
    val rank: Int = 0,
    val played: Int = 0,
    val won: Int = 0,
    val drawn: Int = 0,
    val lost: Int = 0,
    val gf: Int = 0,
    val ga: Int = 0,
    val gd: Int = 0,
    val points: Int = 0,
    val zone: TableZone? = null,
    val live: TableLive? = null,
    val move: Int = 0,
)

@Serializable
data class TableGroup(val name: String = "", val rows: List<TableRow> = emptyList())

@Serializable
data class SportTable(
    val league: String = "",
    val name: String = "",
    val season: String = "",
    val live: Boolean = false,
    @SerialName("live_matches") val liveMatches: Int = 0,
    val updated: Double = 0.0,
    val groups: List<TableGroup> = emptyList(),
)

@Serializable
data class MatchEvent(val minute: String = "", val kind: String = "", val team: String = "", val player: String = "", val other: String = "")

@Serializable
data class MatchStat(val key: String = "", val label: String = "", val home: Double = 0.0, val away: Double = 0.0, val pct: Boolean = false)

@Serializable
data class LineupPlayer(val name: String = "", val number: String = "", val pos: String = "", val place: Int = 0, val starter: Boolean = false)

@Serializable
data class Lineup(val team: String = "", val formation: String = "", val starters: List<LineupPlayer> = emptyList(), val subs: List<LineupPlayer> = emptyList())

@Serializable
data class FormGame(val result: String = "", val at: String = "", val opponent: String = "", val score: String = "", val date: String = "")

@Serializable
data class MatchForm(val home: List<FormGame> = emptyList(), val away: List<FormGame> = emptyList())

@Serializable
data class H2hGame(val date: String = "", val home: String = "", val away: String = "", val score: String = "")

@Serializable
data class H2h(val summary: String = "", val games: List<H2hGame> = emptyList())

/** Chances in percent: Berrie's prediction ([score], [goals]) or the bookmakers' ([source]). */
@Serializable
data class Chances(val home: Int = 0, val draw: Int = 0, val away: Int = 0, val score: String = "", val goals: Double = 0.0, val source: String = "")

@Serializable
data class Commentary(val minute: String = "", val text: String = "")

@Serializable
data class MatchDetails(
    val events: List<MatchEvent> = emptyList(),
    val stats: List<MatchStat> = emptyList(),
    val lineups: List<Lineup> = emptyList(),
    val form: MatchForm = MatchForm(),
    val h2h: H2h? = null,
    val odds: Chances? = null,
    val commentary: List<Commentary> = emptyList(),
    val venue: String = "",
    val city: String = "",
    val attendance: Int = 0,
    val referee: String = "",
)

@Serializable
data class TableRows(val home: TableRow? = null, val away: TableRow? = null)

/**
 * A match of a day (or of Today's "games"). The match page (GET /sport/match/{id}) is the same with the
 * extras: [leagueName], [hasTable], [tableRows], [prediction], [facts] and [details].
 */
@Serializable
data class SportMatch(
    val id: String = "",
    val kickoff: Double = 0.0,
    val state: String = "pre",                       // pre | in | post
    val status: String = "",
    val clock: String = "",
    val completed: Boolean = false,
    val home: SportTeam = SportTeam(),
    val away: SportTeam = SportTeam(),
    val venue: String = "",
    val note: String = "",
    val goals: List<SportGoal> = emptyList(),
    val league: String = "",
    val slug: String = "",
    val channels: List<MatchChannel> = emptyList(),
    @SerialName("program_id") val programId: Long? = null,
    val recording: ItemRecording? = null,
    // the match page only
    @SerialName("league_name") val leagueName: String = "",
    @SerialName("has_table") val hasTable: Boolean = false,
    @SerialName("table_rows") val tableRows: TableRows = TableRows(),
    val prediction: Chances? = null,
    val facts: List<String> = emptyList(),
    val details: MatchDetails? = null,
) {
    val live get() = state == "in"
    val channelIds get() = channels.map { it.channelId }
    /** "Ajax – PSV" (the title of a recording or a reminder). */
    val title get() = "${home.name} – ${away.name}"
}

@Serializable
data class SportLeague(
    val id: String = "",
    val name: String = "",
    val slug: String = "",
    val table: Boolean = false,
    val live: Int = 0,
    val logo: String = "",
    val matches: List<SportMatch> = emptyList(),
)

@Serializable
data class SportDay(
    val date: String = "",
    val today: String = "",
    val all: Boolean = false,
    val days: List<SportDayCount> = emptyList(),
    val leagues: List<SportLeague> = emptyList(),
)

// ---- the rules ------------------------------------------------------------------------------------------------------

/** How the time of a match shows: the kick-off, the live clock (pulsing), full time, or postponed/cancelled. */
enum class ClockKind { KICKOFF, LIVE, OVER }

data class MatchClock(val kind: ClockKind, val text: String)

/** The shown bits of a timeline event: icon, minute, text. */
data class EventLine(val minute: String, val icon: String, val text: String, val team: String)

object SportLogic {
    /** The match card's score: "vs" before kick-off, "? – ?" while the scores are hidden, else "2 – 0". */
    fun scoreText(m: SportMatch, show: Boolean): String =
        if (m.state == "pre" || m.home.score == null || m.away.score == null) T("vs")
        else if (show) "${m.home.score} – ${m.away.score}" else "? – ?"

    /** True when the match has a score that is not shown (dimmed "? – ?", spoilers hidden). */
    fun hidden(m: SportMatch, show: Boolean): Boolean = m.state != "pre" && !show

    private val offStatus = Regex("postp|cancel|susp", RegexOption.IGNORE_CASE)

    /** "20:45", "● 67'" or "FT" (the clock is no spoiler, the score is). */
    fun clock(m: SportMatch): MatchClock = when {
        m.state == "in" -> MatchClock(ClockKind.LIVE, "● " + m.clock.ifBlank { T("LIVE") })
        m.state == "post" -> MatchClock(ClockKind.OVER, m.status.ifBlank { T("FT") })
        offStatus.containsMatchIn(m.status) -> MatchClock(ClockKind.OVER, m.status)
        else -> MatchClock(ClockKind.KICKOFF, Fmt.time(m.kickoff))
    }

    /** The day chip: "Today", "Yesterday", "Tomorrow" or "Mon 15" (in the profile's language). */
    fun dayName(iso: String, todayIso: String): String {
        val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
        val t = runCatching { LocalDate.parse(todayIso) }.getOrNull() ?: LocalDate.now()
        return when (ChronoUnit.DAYS.between(t, d)) {
            0L -> T("Today")
            -1L -> T("Yesterday")
            1L -> T("Tomorrow")
            else -> DateTimeFormatter.ofPattern("EEE d", I18n.locale()).format(d)
        }
    }

    /** "Today · 4" (no count when there are none). */
    fun dayChip(d: SportDayCount, todayIso: String): String = dayName(d.date, todayIso) + if (d.count > 0) " · ${d.count}" else ""

    /** The league line: "Eredivisie  ·  ● 2 live". */
    fun leagueTitle(l: SportLeague): String = l.name + if (l.live > 0) "  ·  ● ${l.live} " + T("live") else ""

    /** The table button: "Live table" while matches of the league are played, else "Table". */
    fun tableLabel(l: SportLeague): String = if (l.live > 0) T("Live table") else T("Table")

    /** The channel line of a card: "NL: ESPN 1 +1", or "Not in your channels". */
    fun channelLine(m: SportMatch, empty: String = T("Not in your channels")): String {
        val cs = m.channels
        if (cs.isEmpty()) return empty
        return if (cs.size > 1) "${cs.first().name} +${cs.size - 1}" else cs.first().name
    }

    /** "ESPN 1 20:00, ESPN 3 21:00" (Where to watch). */
    fun channelsWithTime(m: SportMatch): String =
        m.channels.joinToString(", ") { c -> if (c.start > 0) "${c.name} ${Fmt.time(c.start)}" else c.name }

    /** "Watch · ESPN 1": the first channel, without the country. */
    fun watchLabel(m: SportMatch): String? = m.channels.firstOrNull()?.let { T("Watch") + " · " + it.name.replace(Regex("^[A-Z]{2}:\\s*"), "") }

    /** The match as a guide programme (Record, Remind me): two hours from the kick-off on its first channel. */
    fun programme(m: SportMatch): Programme? {
        val id = m.programId ?: return null
        val ch = m.channels.firstOrNull() ?: return null
        return Programme(id, ch.channelId, m.kickoff, m.kickoff + 2 * 3600, m.title)
    }
    fun endOf(m: SportMatch): Double = m.kickoff + 2 * 3600

    /** Today: the Formula 1 items of the old matches list (the football is in "games"). */
    fun f1(t: Today, now: Double): List<Match> = TodayFor.matches(t, now).filter { it.competitionId == "f1" }

    // the refresh every 30 s, only while something is live
    fun dayLive(d: SportDay?): Boolean = d?.leagues?.any { it.live > 0 } == true
    fun matchLive(m: SportMatch?): Boolean = m?.state == "in"
    fun tableLive(t: SportTable?): Boolean = (t?.liveMatches ?: 0) > 0

    /**
     * The table as it is shown. With the live matches ([live] true): as the server sends it. Without (the scores
     * are hidden): the live results taken out again, the places as they were (rank + move). The zones go with
     * the place, as on the server.
     */
    fun tableAsShown(rows: List<TableRow>, live: Boolean): List<TableRow> {
        if (live) return rows
        val zones = rows.sortedBy { it.rank }.map { it.zone }
        val changed = rows.any { it.move != 0 || it.live != null }
        val out = rows.map { r ->
            var o = r
            r.live?.let { l ->
                val g = l.score.split('-')
                val gf = g.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
                val ga = g.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                o = o.copy(played = o.played - 1, gf = o.gf - gf, ga = o.ga - ga)
                o = when (l.result) {
                    "W" -> o.copy(won = o.won - 1, points = o.points - 3)
                    "D" -> o.copy(drawn = o.drawn - 1, points = o.points - 1)
                    else -> o.copy(lost = o.lost - 1)
                }
            }
            o.copy(rank = r.rank + r.move, move = 0, live = null, gd = o.gf - o.ga)
        }.sortedBy { it.rank }
        return if (changed) out.mapIndexed { i, r -> r.copy(zone = zones.getOrNull(i)) } else out
    }

    /** The zones of a group for the legend (one per label, in table order). */
    fun zones(rows: List<TableRow>): List<TableZone> =
        rows.mapNotNull { it.zone }.filter { it.label.isNotBlank() }.distinctBy { it.label }

    /** "+5", "0", "-3". */
    fun goalDiff(gd: Int): String = if (gd > 0) "+$gd" else "$gd"

    /** "▲1" / "▼2", "" when the team keeps its place. */
    fun moveText(move: Int): String = when { move > 0 -> "▲$move"; move < 0 -> "▼${abs(move)}"; else -> "" }

    /** A colour "#81D6AC" as 0xAARRGGBB, null when it is none. */
    fun argb(hex: String): Long? {
        val h = hex.trim().removePrefix("#")
        if (h.length != 6) return null
        return h.toLongOrNull(16)?.let { 0xFF000000L or it }
    }

    /**
     * The starting eleven in lines, from the keeper to the attack: '4-3-3' -> [[GK], [4], [3], [3]]. A formation
     * that does not add up to the players falls back to 4-4-2.
     */
    fun formationRows(formation: String, starters: List<LineupPlayer>): List<List<LineupPlayer>> {
        val ps = starters.sortedBy { if (it.place > 0) it.place else 99 }
        if (ps.isEmpty()) return emptyList()
        var nums = formation.split('-').mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
        if (nums.sum() != ps.size - 1) nums = listOf(4, 4, 2)
        val out = mutableListOf(listOf(ps[0]))
        var i = 1
        for (n in nums) {
            if (i >= ps.size) break
            out += ps.subList(i, minOf(i + n, ps.size))
            i += n
        }
        if (i < ps.size) out += ps.subList(i, ps.size)
        return out
    }

    /** The shirt's name: the surname. */
    fun surname(name: String): String = name.trim().split(Regex("\\s+")).last()

    private val ICONS = mapOf("goal" to "⚽", "own_goal" to "⚽", "penalty" to "⚽", "penalty_missed" to "✖", "yellow" to "🟨",
        "red" to "🟥", "sub" to "🔁", "halftime" to "⏸", "fulltime" to "🏁")

    /** The timeline (no half time and full time lines): "39'", "⚽", "Tolu Arokodare (Youri Baas)". */
    fun timeline(d: MatchDetails?): List<EventLine> =
        (d?.events ?: emptyList()).filter { it.kind != "halftime" && it.kind != "fulltime" }.map { e ->
            val extra = when {
                e.kind == "sub" && e.other.isNotBlank() -> " ⇄ " + e.other
                e.kind != "sub" && e.other.isNotBlank() -> " (" + e.other + ")"
                else -> ""
            }
            val how = when (e.kind) { "own_goal" -> " (" + T("own goal") + ")"; "penalty" -> " (" + T("penalty") + ")"; else -> "" }
            EventLine(e.minute, ICONS[e.kind] ?: "•", e.player + extra + how, e.team)
        }

    /** A stat's number: "62%", "4", "1.5". */
    fun statValue(v: Double, pct: Boolean): String {
        val n = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        return n + if (pct) "%" else ""
    }

    /** The home part of a stat bar in percent (50 when both are 0). */
    fun statHomePct(s: MatchStat): Int {
        val tot = s.home + s.away
        return if (tot <= 0) 50 else (100 * s.home / tot).roundToInt()
    }

    /** "Berrie thinks: 2-1 · AJA / draw / UTR". */
    fun predictionLabel(m: SportMatch, p: Chances): String =
        T("Berrie thinks: ") + p.score + " · " + m.home.short + " / " + T("draw") + " / " + m.away.short

    /** "The bookmakers (DraftKings)". */
    fun oddsLabel(o: Chances): String = T("The bookmakers") + if (o.source.isNotBlank()) " (${o.source})" else ""

    /** The last games after the W/D/L chips: "@ NEC 3-0 · PSV 1-1" (the last three). */
    fun formLine(games: List<FormGame>): String =
        games.map { (if (it.at == "@") "@ " else "") + it.opponent + " " + it.score }.takeLast(3).joinToString(" · ")

    /** Head to head: with the scores hidden, not the game of the match's own day (that is this match). */
    fun h2hGames(m: SportMatch, hidden: Boolean): List<H2hGame> {
        val games = m.details?.h2h?.games ?: return emptyList()
        if (!hidden) return games
        val day = Instant.ofEpochSecond(m.kickoff.toLong()).atZone(ZoneOffset.UTC).toLocalDate().toString()
        return games.filter { it.date != day }
    }

    /** The match line: "🏟 Johan Cruijff Arena, Amsterdam · Referee: Danny Makkelie · 👥 53426" (the crowd only when shown). */
    fun infoLine(d: MatchDetails?, hidden: Boolean): String {
        if (d == null) return ""
        return listOf(
            if (d.venue.isNotBlank()) "🏟 " + d.venue + (if (d.city.isNotBlank()) ", " + d.city else "") else "",
            if (d.referee.isNotBlank()) T("Referee: ") + d.referee else "",
            if (d.attendance > 0 && !hidden) "👥 " + d.attendance else "",
        ).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /** The goals, cards and stats are left out: say why (only when there is something to hide). */
    fun hiddenNote(m: SportMatch, show: Boolean): String? =
        if (hidden(m, show) && (m.details?.events?.isNotEmpty() == true)) T("Hidden, so the score is not spoiled. Press “Show scores”.") else null

    /** The table's column heads (with "Now" when the live scores are shown). */
    fun tableHeads(showLive: Boolean): List<String> =
        listOf("#", "", T("Team"), T("P"), T("W"), T("D"), T("L"), T("Goals"), "+/-", T("Pts"), if (showLive) T("Now") else "")

    /** "League · Day 20:45" under the hero's score. */
    fun heroLine(m: SportMatch): String = listOf(m.leagueName, Fmt.dayTime(m.kickoff)).filter { it.isNotBlank() }.joinToString(" · ")

    /** The leagues with programme [programId] marked as planned (or not recorded: [rec] null). */
    fun markGames(leagues: List<SportLeague>, programId: Long, rec: ItemRecording?): List<SportLeague> =
        leagues.map { l -> l.copy(matches = l.matches.map { if (it.programId == programId) it.copy(recording = rec) else it }) }

    /** The match as it is now in [d] (the page keeps its own copy, the day may be newer). */
    fun find(d: SportDay?, id: String): SportMatch? = d?.leagues?.firstNotNullOfOrNull { l -> l.matches.firstOrNull { it.id == id } }
}

// ---- the screen's state (kept while the app runs, like S.sport on webOS) -------------------------------------------

enum class SportSub { DAY, TABLE, MATCH }

data class SportDayState(val date: String? = null, val all: Boolean = false, val day: SportDay? = null, val loading: Boolean = false, val error: String? = null)

data class SportTableState(val league: String, val name: String, val table: SportTable? = null, val error: String? = null)

/** The match page: [stub] from the list until [page] (GET /sport/match/{id}) is there. */
data class SportMatchState(val id: String, val stub: SportMatch, val page: SportMatch? = null) {
    val match get() = page ?: stub
}

class SportModel(
    private val scope: CoroutineScope,
    private val api: () -> Api?,
    private val lang: () -> String,
    private val toast: (String) -> Unit,
) {
    private val _sub = MutableStateFlow(SportSub.DAY)
    /** Which page of Sport shows: the day, a table or a match. */
    val sub: StateFlow<SportSub> = _sub.asStateFlow()
    private val _day = MutableStateFlow(SportDayState())
    val day: StateFlow<SportDayState> = _day.asStateFlow()
    private val _table = MutableStateFlow<SportTableState?>(null)
    val table: StateFlow<SportTableState?> = _table.asStateFlow()
    private val _match = MutableStateFlow<SportMatchState?>(null)
    val match: StateFlow<SportMatchState?> = _match.asStateFlow()
    private var dayJob: Job? = null

    /** The matches of [date] (null: today); [quiet]: the 30 s refresh, nothing shows "Loading…". */
    fun loadDay(date: String? = _day.value.date, quiet: Boolean = false) {
        val all = _day.value.all
        if (!quiet) { dayJob?.cancel(); _day.value = _day.value.copy(loading = true) }
        dayJob = scope.launch {
            val a = api() ?: run { _day.value = _day.value.copy(loading = false, error = T("Not signed in")); return@launch }
            runCatching { a.sportDay(date, all) }.fold(
                { r -> if (_day.value.all == all) _day.value = SportDayState(r.date, all, r, false, null) },
                { e -> if (!quiet) _day.value = _day.value.copy(loading = false, error = e.message ?: e.toString()) },
            )
        }
    }

    /** The Sport screen opens (the menu, "All sport"): the day list of the day shown before (or today). */
    fun openDay() { _sub.value = SportSub.DAY; loadDay(_day.value.date) }

    /** "All competitions" / "My competitions". */
    fun toggleAll() { _day.value = _day.value.copy(all = !_day.value.all); loadDay(_day.value.date) }

    fun openMatch(m: SportMatch) {
        _match.value = SportMatchState(m.id, m)
        _sub.value = SportSub.MATCH
        reloadMatch(quiet = false)
    }

    fun reloadMatch(quiet: Boolean = true) {
        val id = _match.value?.id ?: return
        scope.launch {
            val a = api() ?: return@launch
            runCatching { a.sportMatch(id, lang()) }.fold(
                { r -> _match.value?.takeIf { it.id == id }?.let { _match.value = it.copy(page = r) } },
                { e -> if (!quiet) toast(e.message ?: e.toString()) },
            )
        }
    }

    fun openTable(league: String, name: String) {
        _table.value = SportTableState(league, name)
        _sub.value = SportSub.TABLE
        reloadTable(quiet = false)
    }

    fun reloadTable(quiet: Boolean = true) {
        val league = _table.value?.league ?: return
        scope.launch {
            val a = api() ?: return@launch
            runCatching { a.sportTable(league) }.fold(
                { r -> _table.value?.takeIf { it.league == league }?.let { _table.value = it.copy(table = r, error = null) } },
                { e -> if (!quiet) { _table.value?.takeIf { it.league == league }?.let { _table.value = it.copy(error = e.message) }; toast(e.message ?: e.toString()) } },
            )
        }
    }

    /** Back to the day list. */
    fun back() { _sub.value = SportSub.DAY }

    /** Every 30 s while the page shows: whatever is live on it. */
    fun refreshLive() {
        when (_sub.value) {
            SportSub.DAY -> if (SportLogic.dayLive(_day.value.day)) loadDay(_day.value.date, quiet = true)
            SportSub.MATCH -> if (SportLogic.matchLive(_match.value?.match)) reloadMatch(quiet = true)
            SportSub.TABLE -> if (SportLogic.tableLive(_table.value?.table)) reloadTable(quiet = true)
        }
    }

    /** Record / Cancel: the mark shows at once on the match page and in the day list. */
    fun markRecording(programId: Long, rec: ItemRecording?) {
        _match.value?.let { s ->
            fun fix(m: SportMatch) = if (m.programId == programId) m.copy(recording = rec) else m
            _match.value = s.copy(stub = fix(s.stub), page = s.page?.let(::fix))
        }
        _day.value.day?.let { d ->
            _day.value = _day.value.copy(day = d.copy(leagues = SportLogic.markGames(d.leagues, programId, rec)))
        }
    }

    /** Another profile or a sign-out. */
    fun clear() {
        dayJob?.cancel()
        _sub.value = SportSub.DAY
        _day.value = SportDayState()
        _table.value = null
        _match.value = null
    }
}
