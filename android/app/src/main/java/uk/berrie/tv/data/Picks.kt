package uk.berrie.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uk.berrie.tv.ui.common.Fmt
import kotlin.math.abs

// Berrie picks (app/taste.py): 10 films a round, like / don't like / don't know; the next 10 from the
// answers. Shared by the Android (phone and TV) and the desktop app; the reference is webOS app.js
// (loadPicks, pickVote, pickUndo, picksView).

/** A vote and the word the server knows it by. */
enum class PickVote(val key: String, val emoji: String) {
    LIKE("like", "👍"), DISLIKE("dislike", "👎"), UNKNOWN("unknown", "🤷");
}

/**
 * Where a round is: the cards, the one shown ([i]), the votes of this round ([done], for undo and the
 * score) and the totals the server keeps. [loading] while the cards come, [error] when they did not.
 */
data class PicksState(
    val loading: Boolean = true,
    val error: String? = null,
    val cards: List<TasteCard> = emptyList(),
    val i: Int = 0,
    val done: List<Pair<Long, PickVote>> = emptyList(),
    val counts: TasteCounts = TasteCounts(),
    val taste: TasteSummary = TasteSummary(),
    val available: Boolean = true,
    val readyAt: Int = 20,
    val notes: Map<Long, String> = emptyMap(),
    /** The why being typed for the card shown (phone, desktop): it goes with the like or dislike. */
    val draft: String = "",
    val theme: TasteTheme? = null,
    val steer: TasteSteer = TasteSteer(),
) {
    /** The card to vote on (null while loading, on an error and once the round is done). */
    val card: TasteCard? get() = if (loading || error != null || !available) null else cards.getOrNull(i)

    /** All cards of the round have a vote: the summary shows. */
    val roundDone: Boolean get() = !loading && error == null && available && i >= cards.size

    /** How many of this round got [v]. */
    fun score(v: PickVote): Int = done.count { it.second == v }

    /** [v] for the card shown, with the why typed (not for "don't know"): the next card comes, with an empty field. */
    fun vote(v: PickVote): PicksState {
        val c = card ?: return this
        val why = draft.trim().takeIf { v != PickVote.UNKNOWN && it.isNotEmpty() }
        return copy(i = i + 1, done = done + (c.id to v), notes = if (why != null) notes + (c.id to why) else notes, draft = "")
    }

    /** The why that goes with the vote on the card shown (null: none). */
    fun noteFor(v: PickVote): String? = draft.trim().takeIf { v != PickVote.UNKNOWN && it.isNotEmpty() && card?.ask.isNullOrEmpty() }

    /** The last vote taken back: its card shows again, with its why back in the field. */
    fun undo(): PicksState {
        val last = done.lastOrNull() ?: return this
        return copy(i = (i - 1).coerceAtLeast(0), done = done.dropLast(1), notes = notes - last.first, draft = notes[last.first] ?: "")
    }

    /** The why typed so far. */
    fun type(text: String): PicksState = copy(draft = text.take(Picks.NOTE_MAX))

    companion object {
        fun of(p: TastePage) = PicksState(loading = false, cards = p.cards, counts = p.counts, taste = p.taste,
            available = p.available, readyAt = p.readyAt, theme = p.theme, steer = p.steer)
    }
}

object Picks {
    /** How far (dp) a card has to be dragged before it counts as a vote. */
    const val SWIPE_DP = 110f

    /** The longest why (the server keeps 500 characters). */
    const val NOTE_MAX = 500

    /** The title of a question round, "Which actors do you like?" (null: a film round). */
    fun themeTitle(t: TasteTheme?): String? = t?.label?.ifBlank { null }

    /** "You told Berrie: more Comedy · less Horror · 1990– · Jim Carrey" (null: nothing told). */
    fun steerLine(s: TasteSteer): String? {
        if (!s.on) return null
        val parts = listOfNotNull(
            s.more.takeIf { it.isNotEmpty() }?.let { T("more ") + it.joinToString(", ") },
            s.less.takeIf { it.isNotEmpty() }?.let { T("less ") + it.joinToString(", ") },
            s.years.ifBlank { null },
            s.people.takeIf { it.isNotEmpty() }?.let { p -> if (p.size > 4) p.take(4).joinToString(", ") + " +" + (p.size - 4) else p.joinToString(", ") },
            s.languages.takeIf { it.isNotEmpty() }?.joinToString(", "),
            s.decades.takeIf { it.isNotEmpty() }?.joinToString(", "),
        )
        return T("You told Berrie: ") + parts.joinToString(" · ")
    }

    /** One line per film Berrie added from the talk: "👍 The Mask (1994)". */
    fun addedLine(a: TasteAdded): String = (if (a.vote == "like") "👍 " else "👎 ") + a.title + if (a.year.isNotBlank()) " (${a.year})" else ""

    /** The hint in the why field on the card. */
    fun noteHint(): String = T("Why do you like it or not? (optional)")

    /**
     * The vote of a swipe that ended [dx], [dy] (dp) from where it began: right = like, left = don't like,
     * up = don't know. Shorter than [threshold], or down: no vote (the card goes back).
     */
    fun swipe(dx: Float, dy: Float, threshold: Float = SWIPE_DP): PickVote? = when {
        abs(dx) >= abs(dy) && dx >= threshold -> PickVote.LIKE
        abs(dx) >= abs(dy) && dx <= -threshold -> PickVote.DISLIKE
        abs(dy) > abs(dx) && dy <= -threshold -> PickVote.UNKNOWN
        else -> null
    }

    /** The turn of a card while it is dragged (degrees): a little, with the finger. */
    fun tilt(dx: Float): Float = (dx / 20f).coerceIn(-15f, 15f)

    /** The Today row of suggestions: "Because you liked X" (a Berrie picks like) or "Because you watched X". */
    fun rowTitle(row: SuggestionRow): String = (if (row.liked) T("Because you liked ") else T("Because you watched ")) + row.because

    /** "1999 · 2 h 16 min · ★ 8.7 · 16+ · Action, Science Fiction". */
    fun facts(c: TasteCard): String = listOf(
        c.year,
        if (c.runtime > 0) Fmt.duration(c.runtime * 60.0) else "",
        if (c.rating > 0) "★ " + rating(c.rating) else "",
        c.age?.let { "$it+" } ?: "",
        c.genres.joinToString(", "),
    ).filter { it.isNotBlank() }.joinToString(" · ")

    private fun rating(r: Double): String = if (r == Math.floor(r)) r.toLong().toString() else r.toString()

    /** "3 / 10": the card shown of the round. */
    fun counter(s: PicksState): String = "${s.i + 1} / ${s.cards.size}"

    /** The totals so far: "👍 12  👎 4  🤷 3". */
    fun soFar(n: TasteCounts): String = "👍 ${n.like}  👎 ${n.dislike}  🤷 ${n.unknown}"

    /** The score of the round just done. */
    fun roundScore(s: PicksState): String =
        "👍 ${s.score(PickVote.LIKE)}   👎 ${s.score(PickVote.DISLIKE)}   🤷 ${s.score(PickVote.UNKNOWN)}"

    /** "Berrie knows your taste after 20 likes or dislikes. So far: 7", or that it knows it. */
    fun known(n: TasteCounts, readyAt: Int): String =
        if (n.ready) T("Berrie knows your taste: your suggestions on Today use it.")
        else T("Berrie knows your taste after ") + readyAt + T(" likes or dislikes. So far: ") + (n.like + n.dislike)

    /** "Berrie thinks you like: …" (null when nothing is known yet). */
    fun likesLine(t: TasteSummary): String? = t.likes.takeIf { it.isNotEmpty() }?.let { T("Berrie thinks you like: ") + it.joinToString(", ") }

    /** "…and not so much: …" (null when nothing). */
    fun dislikesLine(t: TasteSummary): String? = t.dislikes.takeIf { it.isNotEmpty() }?.let { T("…and not so much: ") + it.joinToString(", ") }

    /** The button text of a vote. */
    fun label(v: PickVote, question: Boolean = false): String = v.emoji + " " + when (v) {
        PickVote.LIKE -> if (question) T("Yes, more of this") else T("Like it")
        PickVote.UNKNOWN -> if (question) T("No opinion") else T("Don't know it")
        PickVote.DISLIKE -> if (question) T("Less of this") else T("Don't like it")
    }

    /** A card in the catalogue, playable like a provider film. */
    fun film(c: TasteCard): Film? = c.vod?.let { v ->
        Film(id = "p$v", kind = "provider", title = c.title, year = c.year, vod = v, poster = c.poster,
            overview = c.overview, rating = c.rating.takeIf { it > 0 })
    }
}

/**
 * The picks of the profile watching, kept while the app runs (like S.picks on webOS): [open] loads a round
 * when there is none, [vote] and [undo] answer the server in the background, [clear] on another profile.
 */
class PicksModel(
    private val scope: CoroutineScope,
    private val api: () -> Api?,
    private val lang: () -> String,
    private val toast: (String) -> Unit,
) {
    private val _state = MutableStateFlow<PicksState?>(null)
    val state: StateFlow<PicksState?> = _state.asStateFlow()
    private var job: Job? = null

    /** The screen opens: a round when there is none yet (or the last one failed). */
    fun open() {
        val s = _state.value
        if (s == null || s.error != null) load()
    }

    /** The next 10. */
    fun load() {
        job?.cancel()
        _state.value = PicksState()
        job = scope.launch {
            val a = api()
            _state.value = if (a == null) PicksState(loading = false, error = T("Not signed in"))
            else runCatching { a.taste(lang()) }.fold(
                { PicksState.of(it) },
                { PicksState(loading = false, error = it.message ?: it.toString()) },
            )
        }
    }

    fun vote(v: PickVote) {
        val s = _state.value ?: return
        val c = s.card ?: return
        val why = s.noteFor(v)
        _state.value = s.vote(v)
        if (c.ask.isNotEmpty()) {                       // a question card: into the steering
            scope.launch {
                runCatching { api()?.tasteAsk(c.ask, c.key, v.key, c.title) }.fold(
                    { r -> if (r != null) _state.value = _state.value?.copy(steer = r.steer) },
                    { toast(it.message ?: it.toString()) },
                )
            }
            return
        }
        scope.launch {
            runCatching { api()?.tasteVote(c.id, v.key, why) }.fold(
                { r -> if (r != null) _state.value = _state.value?.copy(counts = r.counts) },
                { toast(it.message ?: it.toString()) },
            )
        }
    }

    /** The why typed on the card shown. */
    fun type(text: String) { _state.value = _state.value?.type(text) }

    fun undo() {
        val s = _state.value ?: return
        val last = s.done.lastOrNull() ?: return
        val card = s.cards.firstOrNull { it.id == last.first }
        _state.value = s.undo()
        scope.launch {
            if (card != null && card.ask.isNotEmpty())
                runCatching { api()?.tasteAskUndo(card.ask, card.key) }.getOrNull()?.let { r -> _state.value = _state.value?.copy(steer = r.steer) }
            else runCatching { api()?.tasteUndo(last.first) }.getOrNull()?.let { r -> _state.value = _state.value?.copy(counts = r.counts) }
        }
    }

    /** The talk with Berrie in this screen: (who, text), "me" or "berrie". */
    private val _talk = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val talk: StateFlow<List<Pair<String, String>>> = _talk.asStateFlow()
    private val _talking = MutableStateFlow(false)
    val talking: StateFlow<Boolean> = _talking.asStateFlow()

    /** Tell Berrie what you want: the answer joins the talk, the steering is kept for the next rounds. */
    fun say(message: String) {
        val m = message.trim().take(800)
        if (m.isEmpty() || _talking.value) return
        _talk.value = _talk.value + ("me" to m)
        _talking.value = true
        scope.launch {
            runCatching { api()?.tasteTalk(m, lang()) ?: throw IllegalStateException(T("Not signed in")) }.fold(
                { r ->
                    val extra = r.added.joinToString("\n") { Picks.addedLine(it) }
                    _talk.value = _talk.value + ("berrie" to (r.reply + if (extra.isNotEmpty()) "\n\n$extra" else ""))
                    _state.value = _state.value?.copy(steer = r.steer, counts = r.counts)
                },
                { _talk.value = _talk.value + ("berrie" to (it.message ?: it.toString())) },
            )
            _talking.value = false
        }
    }

    /** Forget what was told to Berrie (the answers on films stay). */
    fun forgetSteer() {
        scope.launch {
            runCatching { api()?.tasteSteerClear(lang()) }.fold(
                { r -> if (r != null) _state.value = _state.value?.copy(steer = r.steer); _talk.value = emptyList() },
                { toast(it.message ?: it.toString()) },
            )
        }
    }

    /** Forget every answer, then a new round. */
    fun reset() {
        scope.launch {
            runCatching { api()?.tasteReset() }.fold({ load() }, { toast(it.message ?: it.toString()) })
        }
    }

    /** Another profile or a sign-out: the next open loads again. */
    fun clear() {
        job?.cancel()
        _state.value = null
        _talk.value = emptyList()
    }
}
