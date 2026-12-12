package uk.berrie.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// The live info panel next to a playing match (score and clock, timeline, stats, the live table, the other live
// matches, the lineups). Shared by Android (phone, TV) and the desktop app (syncShared). The data is the Sport API
// (GET /sport/day, /sport/match/{id}?reveal=0, /sport/table/{league}); the hidden-score and spoiler rules are those
// of docs/API_DEC12.md C: a hidden or spoiler match shows "Show scores" (or "Show the score") first and nothing
// that gives the score away (no goals in the timeline, no stats, the table as before the matches).

/** The tabs of the panel. */
enum class PanelTab {
    LIVE, STATS, TABLE, OTHER, LINEUPS;

    val label: String get() = when (this) {
        LIVE -> T("Live"); STATS -> T("Stats"); TABLE -> T("Table"); OTHER -> T("Other matches"); LINEUPS -> T("Lineups")
    }

    companion object {
        /** The next / previous tab (◀ ▶ on a remote), wrapping around. */
        fun step(t: PanelTab, by: Int): PanelTab = entries[((t.ordinal + by) % entries.size + entries.size) % entries.size]
    }
}

/** What the panel shows first while the score is hidden. */
enum class ScoreGate {
    /** Nothing to hide (scores shown, or the match has not started). */
    OPEN,
    /** "Show scores" is off: the button switches the person's setting on. */
    SHOW_SCORES,
    /** A recorded match not watched yet (spoiler): "Show the score" reveals it (GET /sport/match/{id} without reveal=0). */
    REVEAL,
}

/** The Live tab: the score (or "? – ?"), the clock, the timeline (empty while hidden) and the note why it is empty. */
data class LiveView(val score: String, val clock: MatchClock, val hidden: Boolean, val gate: ScoreGate, val events: List<EventLine>, val note: String?)

/** The Table tab: the rows of the group(s) with the match's teams, as shown (live or as before the matches). */
data class TableView(val groups: List<TableGroup>, val live: Boolean, val note: String?, val highlight: Set<String>)

/** A line of "Other matches": the match, its score as shown, the clock, the channel to switch to (null: none). */
data class OtherLine(val match: SportMatch, val score: String, val clock: String, val channelId: Long?)

object LiveMatchLogic {
    const val REFRESH_MS = 30_000L
    /** The day list (to find the match of a channel) is fetched again after this long. */
    const val DAY_MAX_AGE_S = 60.0
    /** A match counts as on a channel from this long before kick-off … */
    const val BEFORE_S = 20 * 60.0
    /** … until this long after it (when the guide gives no programme times). */
    const val AFTER_S = 2.5 * 3600

    /** The match is on channel [c] at [now]: the guide programme's times (± 10 min), else kick-off − 20 min … + 2.5 h. */
    fun onAir(m: SportMatch, c: MatchChannel, now: Double): Boolean =
        if (c.start > 0 && c.end > c.start) now >= c.start - 600 && now <= c.end + 600
        else m.kickoff > 0 && now >= m.kickoff - BEFORE_S && now <= m.kickoff + AFTER_S

    /**
     * The match shown on the channel playing (any quality of it: [channelIds]) at [now]: a live match first, then the
     * next to start, then the one that ended last. Null when no match of [leagues] is on it.
     */
    fun findMatch(leagues: List<SportLeague>, channelIds: Collection<Long>, now: Double): SportMatch? {
        if (channelIds.isEmpty()) return null
        val ids = channelIds.toSet()
        val on = leagues.flatMap { it.matches }.filter { m -> m.channels.any { it.channelId in ids && onAir(m, it, now) } }
        return on.firstOrNull { it.state == "in" }
            ?: on.filter { it.state == "pre" }.minByOrNull { it.kickoff }
            ?: on.filter { it.state == "post" }.maxByOrNull { it.kickoff }
            ?: on.firstOrNull()
    }

    /** The match as it is now in [leagues] (null: not there). */
    fun byId(leagues: List<SportLeague>, id: String): SportMatch? = leagues.firstNotNullOfOrNull { l -> l.matches.firstOrNull { it.id == id } }

    /** The score gate: a spoiler always asks first, a hidden score asks for "Show scores", else open. */
    fun gate(m: SportMatch, show: Boolean): ScoreGate = when {
        m.state == "pre" -> ScoreGate.OPEN
        m.spoiler -> ScoreGate.REVEAL
        !show -> ScoreGate.SHOW_SCORES
        else -> ScoreGate.OPEN
    }

    fun live(m: SportMatch, show: Boolean): LiveView {
        val hidden = SportLogic.hidden(m, show)
        val events = if (hidden) emptyList() else SportLogic.timeline(m.details)
        val note = when {
            hidden && m.spoiler -> T("You recorded this match: the score stays hidden")
            hidden -> T("Hidden, so the score is not spoiled. Press “Show scores”.")
            m.state == "pre" -> T("Not started yet")
            events.isEmpty() -> T("No events yet")
            else -> null
        }
        return LiveView(SportLogic.scoreText(m, show), SportLogic.clock(m), hidden, gate(m, show), events, note)
    }

    /** The stats bars (none while the score is hidden: shots on target and the like give it away). */
    fun stats(m: SportMatch, show: Boolean): List<MatchStat> = if (SportLogic.hidden(m, show)) emptyList() else m.details?.stats ?: emptyList()

    fun statsNote(m: SportMatch, show: Boolean): String? = when {
        SportLogic.hidden(m, show) -> T("Hidden, so the score is not spoiled. Press “Show scores”.")
        m.details?.stats.isNullOrEmpty() -> T("No stats yet")
        else -> null
    }

    /**
     * The table as the panel shows it: only the group(s) with one of the two teams (a league with groups), the live
     * table only with "Show scores" on and no spoiler (the table's or this match's), else as before the matches.
     */
    fun table(t: SportTable?, m: SportMatch, show: Boolean): TableView? {
        t ?: return null
        val ids = setOf(m.home.id, m.away.id).filter { it.isNotBlank() }.toSet()
        val live = SportLogic.showLiveTable(t, show) && !m.spoiler
        val withTeams = t.groups.filter { g -> g.rows.any { it.teamId in ids } }
        val groups = (withTeams.ifEmpty { t.groups }).map { g -> g.copy(rows = SportLogic.tableAsShown(g.rows, live)) }
        val note = if (m.spoiler && !t.spoiler) SportLogic.tableNote(t.copy(spoiler = true), show) else SportLogic.tableNote(t, show)
        return TableView(groups, live, note, ids)
    }

    /**
     * The other live matches (not [currentId]): the followed teams' first, then in the server's order, with their
     * score as shown (each match's own spoiler counts) and a channel of the viewer's list ([has]) to switch to.
     */
    fun others(leagues: List<SportLeague>, currentId: String?, show: Boolean, has: (Long) -> Boolean): List<OtherLine> =
        leagues.flatMap { it.matches }.filter { it.state == "in" && it.id != currentId }
            .sortedBy { if (it.mine) 0 else 1 }
            .map { m -> OtherLine(m, SportLogic.scoreText(m, show), SportLogic.clock(m).text, channelOf(m, has)) }

    /** The first channel of [m] that is in the viewer's list. */
    fun channelOf(m: SportMatch, has: (Long) -> Boolean): Long? = m.channels.firstOrNull { has(it.channelId) }?.channelId

    /** The lineups (not a spoiler: who plays, not what happened). */
    fun lineups(m: SportMatch): List<Lineup> = m.details?.lineups?.filter { it.starters.isNotEmpty() || it.subs.isNotEmpty() } ?: emptyList()

    /** The panel's header: "PSV – Ajax". */
    fun title(m: SportMatch): String = (m.home.short.ifBlank { m.home.name }) + " – " + (m.away.short.ifBlank { m.away.name })

    /** The tabs that have something (the table only for a league with one). */
    fun tabs(m: SportMatch): List<PanelTab> = PanelTab.entries.filter { it != PanelTab.TABLE || m.hasTable || m.league.isNotBlank() }
}

/** The panel's data: the match page (without reveal), its table and the day (for the other matches). */
data class LiveInfoState(
    val open: Boolean = false,
    val tab: PanelTab = PanelTab.LIVE,
    val match: SportMatch? = null,
    val table: SportTable? = null,
    val day: SportDay? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * The info panel's model. [find] tells the player which match is on the channel playing (its button shows only
 * then); [open] shows the panel, which refreshes every 30 s while it is open. The video keeps playing.
 */
class LiveInfo(
    private val scope: CoroutineScope,
    private val api: () -> Api?,
    private val lang: () -> String,
    private val now: () -> Double = { System.currentTimeMillis() / 1000.0 },
) {
    private val _state = MutableStateFlow(LiveInfoState())
    val state: StateFlow<LiveInfoState> = _state.asStateFlow()
    private val _current = MutableStateFlow<SportMatch?>(null)
    /** The match on the channel playing (null: none, no panel button). */
    val current: StateFlow<SportMatch?> = _current.asStateFlow()
    private var dayAt = 0.0
    private var loopJob: Job? = null
    private var findJob: Job? = null

    private suspend fun day(force: Boolean = false): SportDay? {
        val d = _state.value.day
        if (!force && d != null && now() - dayAt < LiveMatchLogic.DAY_MAX_AGE_S) return d
        val a = api() ?: return d
        return runCatching { a.sportDay(null, all = true) }.getOrNull()?.also { dayAt = now(); _state.value = _state.value.copy(day = it) } ?: d
    }

    /** A channel started ([channelIds]: its qualities): look up its match. [matchId]: known already (the match page's Watch). */
    fun find(channelIds: Collection<Long>, matchId: String? = null) {
        findJob?.cancel()
        findJob = scope.launch {
            val d = day()
            val leagues = d?.leagues ?: emptyList()
            val m = matchId?.let { LiveMatchLogic.byId(leagues, it) ?: SportMatch(id = it) }
                ?: LiveMatchLogic.findMatch(leagues, channelIds, now())
            _current.value = m
            // the panel is open and the channel changed to another match: follow it
            if (_state.value.open && m != null && m.id != _state.value.match?.id) show(m)
        }
    }

    /** Not a live channel any more (a recording, the player closed). */
    fun forget() { findJob?.cancel(); _current.value = null; close() }

    /** Opens the panel for the current match (or [m]). */
    fun open(m: SportMatch? = _current.value) {
        m ?: return
        show(m)
    }

    private fun show(m: SportMatch) {
        val keepTab = _state.value.tab.takeIf { _state.value.open } ?: PanelTab.LIVE
        _state.value = _state.value.copy(open = true, tab = keepTab, match = if (_state.value.match?.id == m.id) _state.value.match else m,
            table = if (_state.value.match?.id == m.id) _state.value.table else null, loading = true, error = null)
        loopJob?.cancel()
        loopJob = scope.launch {
            while (true) {
                refresh()
                delay(LiveMatchLogic.REFRESH_MS)
            }
        }
    }

    fun close() { loopJob?.cancel(); loopJob = null; _state.value = _state.value.copy(open = false) }

    fun toggle() { if (_state.value.open) close() else open() }

    fun setTab(t: PanelTab) { _state.value = _state.value.copy(tab = t) }

    /** Everything of the panel again (also the 30 s refresh); never reveals a spoiler. */
    suspend fun refresh(reveal: Boolean = false) {
        val id = _state.value.match?.id ?: return
        val a = api() ?: run { _state.value = _state.value.copy(loading = false, error = T("Not signed in")); return }
        val page = runCatching { a.sportMatch(id, lang(), reveal) }
        page.onSuccess { p ->
            if (_state.value.match?.id == id) _state.value = _state.value.copy(match = p, loading = false, error = null)
            if (_current.value?.id == id) _current.value = p
        }.onFailure { e -> _state.value = _state.value.copy(loading = false, error = e.message ?: e.toString()) }
        val m = _state.value.match ?: return
        if (m.league.isNotBlank() && (m.hasTable || page.isFailure)) {
            runCatching { a.sportTable(m.league) }.onSuccess { t -> if (_state.value.match?.id == id) _state.value = _state.value.copy(table = t) }
        }
        day(force = true)
    }

    /** "Show the score" of a recorded match: the match page call that ends the spoiler (docs/API_DEC12.md C). */
    fun reveal() = scope.launch { refresh(reveal = true) }

    /** Another profile or a sign-out. */
    fun clear() { forget(); _state.value = LiveInfoState(); dayAt = 0.0 }
}
