package uk.berrie.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

// Rate after watching (app/ratings.py): a film or a recording watched to the end gets one question, "did you
// like it?": like / don't like, and on the phone and the desktop a why in the person's own words. "Not now"
// is kept too, so it is asked once per film or recording on every device. Shared by Android and the desktop.

/** One answer the server keeps; [vote]: "like", "dislike" or "skip". */
@Serializable
data class RatingItem(
    val kind: String,
    val item: String,
    val vote: String = "skip",
    val note: String = "",
    val title: String = "",
    val year: String = "",
)

/** GET /ratings. */
@Serializable
data class RatingList(val items: List<RatingItem> = emptyList())

/** PUT /ratings/{kind}/{item}. */
@Serializable
data class RatingBody(val vote: String, val note: String = "", val title: String = "", val year: String = "")

@Serializable
data class RatingAnswer(val ok: Boolean = true, val tmdb: Long? = null)

/** What to ask about: [kind] "film" or "recording", [item] the film id ("p123", home film id) or recording id. */
data class RateAsk(val kind: String, val item: String, val title: String, val year: String = "") {
    val key: String get() = "$kind:$item"
}

object Rate {
    /** A film (not an episode of a series: those are not asked about), or null. */
    fun ofFilm(f: Film, episode: Boolean): RateAsk? =
        if (episode) null else RateAsk("film", f.id, f.title, f.year)

    /** A recording (an archived one plays as a film of kind "recordings": asked about as that film). */
    fun ofRecording(r: Recording): RateAsk = RateAsk("recording", r.id.toString(), r.title)

    /** Watched to the end: the player ended, or 95 % of it. */
    fun finished(posS: Double, durS: Double, ended: Boolean): Boolean = ended || (durS > 0 && posS >= durS * 0.95)

    fun title(): String = T("Did you like it?")
    fun hint(like: Boolean?): String = when (like) {
        true -> T("Why do you like it? (optional)")
        false -> T("Why don't you like it? (optional)")
        null -> T("Why? (optional)")
    }
    fun note(): String = T("Berrie uses this for your suggestions and in Ask Berrie.")
    fun like(): String = "👍 " + T("Like it")
    fun dislike(): String = "👎 " + T("Don't like it")
    fun notNow(): String = T("Not now")
}

/**
 * The answers of the profile watching: [load] after sign-in and on another profile, [shouldAsk] once a film or
 * recording is watched to the end, [answer] when the viewer chose (also "skip": not asked again).
 */
class RatingsModel(
    private val scope: CoroutineScope,
    private val api: () -> Api?,
    private val toast: (String) -> Unit,
) {
    private val answered = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var loaded = false

    fun load() {
        val a = api() ?: return
        scope.launch {
            runCatching { a.ratings() }.onSuccess { r ->
                answered.clear(); answered.addAll(r.items.map { it.kind + ":" + it.item }); loaded = true
            }
        }
    }

    /** Ask now? Not when it was answered (here or on another device), and not before the answers are known. */
    fun shouldAsk(a: RateAsk?): Boolean = a != null && loaded && a.key !in answered

    /** [vote]: "like", "dislike" or "skip". */
    fun answer(a: RateAsk, vote: String, note: String = "") {
        answered.add(a.key)
        val api = api() ?: return
        scope.launch {
            runCatching { api.rate(a.kind, a.item, RatingBody(vote, note.trim().take(Picks.NOTE_MAX), a.title, a.year)) }
                .onSuccess { if (vote != "skip") toast(T("Thanks! Berrie will remember that.")) }
                .onFailure { answered.remove(a.key); toast(it.message ?: it.toString()) }
        }
    }

    fun clear() {
        answered.clear(); loaded = false
    }
}
