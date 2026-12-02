package uk.berrie.tv.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer

/**
 * One question to Berrie and what came back. [busy] while the answer is on its way (never stored);
 * [key] tells two equal questions apart while one of them waits (not stored either).
 */
@Serializable
data class AskEntry(
    val q: String,
    val reply: String = "",
    val error: String = "",
    val actions: List<AskAction> = emptyList(),
    @Transient val busy: Boolean = false,
    @Transient val key: Long = 0,
)

/** Ask Berrie (webOS askView … askBerrie): the plain logic of the conversation and its buttons. */
object Assistant {
    /** Conversation entries kept (on screen and on the device, per profile). */
    const val KEEP = 10
    /** The last entries whose answers go along as history with a new question. */
    const val HISTORY = 4
    /** The per-profile store name (Family.PERSONAL). */
    const val STORE = "ask_log"

    val NO_ANSWER get() = T("Berrie has no answer to that")
    val FAILED get() = T("The assistant could not answer right now")

    /** The history for the next question: the last [HISTORY] entries that have an answer, as user/assistant pairs. */
    fun history(log: List<AskEntry>): List<AskTurn> =
        log.takeLast(HISTORY).filter { it.reply.isNotBlank() }
            .flatMap { listOf(AskTurn("user", it.q), AskTurn("assistant", it.reply)) }

    fun request(q: String, log: List<AskEntry>, lang: String): AskRequest =
        AskRequest(q.trim(), history(log), lang.takeIf { it in setOf("en", "nl", "tr") } ?: "en")

    /** [entry] added at the end; only the last [KEEP] stay. */
    fun push(log: List<AskEntry>, entry: AskEntry): List<AskEntry> = (log + entry).takeLast(KEEP)

    /** The entry with [key] replaced by [change] (gone already: the log as it is). */
    fun update(log: List<AskEntry>, key: Long, change: (AskEntry) -> AskEntry): List<AskEntry> =
        log.map { if (it.key == key) change(it) else it }

    /** An answer arrived. Neither words nor buttons: "no answer". */
    fun answered(e: AskEntry, a: AskAnswer): AskEntry {
        val reply = a.reply.trim()
        return e.copy(busy = false, reply = reply, actions = a.actions,
            error = if (reply.isEmpty() && a.actions.isEmpty()) NO_ANSWER else "")
    }

    /** The question failed: the server's own message (503 ASSISTANT_OFF says how to set it up), else a general one. */
    fun failed(e: AskEntry, t: Throwable): AskEntry =
        e.copy(busy = false, error = (t as? ApiException)?.message?.takeIf { it.isNotBlank() }?.let { T(it) } ?: FAILED)

    private val logSer = ListSerializer(AskEntry.serializer())

    /** What is stored per profile: the last [KEEP] answered entries (no waiting ones). */
    fun serialise(log: List<AskEntry>): String =
        json.encodeToString(logSer, log.filter { !it.busy }.takeLast(KEEP).map { it.copy(key = 0) })

    fun parse(s: String?): List<AskEntry> =
        if (s.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString(logSer, s) }.getOrDefault(emptyList()).filter { it.q.isNotBlank() }.takeLast(KEEP)

    /** Opening the screen with an earlier conversation: first "Continue" or "Start new". */
    fun mustChoose(log: List<AskEntry>, chosen: Boolean): Boolean = log.isNotEmpty() && !chosen

    fun lastQuestion(log: List<AskEntry>): String = T("Last question: ") + "“${log.lastOrNull()?.q ?: ""}”"

    /**
     * The button text: "● Record: PSV - Ajax · Today 20:00", "🔔 Remind me: …", "▶ NPO 1"; null for an action
     * this app does not know. [dayTime] formats the start (Fmt.dayTime).
     */
    fun label(a: AskAction, dayTime: (Double) -> String): String? {
        val whenText = a.start?.takeIf { it > 0 }?.let { " · " + dayTime(it) } ?: ""
        return when (a.kind) {
            "record" -> if (a.programId == null) null else T("● Record") + ": ${a.title}$whenText"
            "remind" -> if (a.programId == null) null else T("🔔 Remind me") + ": ${a.title}$whenText"
            "play" -> if (a.what in PLAYABLE) "▶ ${a.title.ifBlank { a.what }}" else null
            else -> null
        }
    }

    private val PLAYABLE = setOf("channel", "film", "series", "recording", "radio")

    /**
     * What a play button starts (webOS askPlay): channel → live, film → a provider film (vod) or a home film,
     * recording, radio. A series opens its page instead ([seriesId]); null for those and for bad ids.
     */
    fun playItem(a: AskAction): CastItem? {
        if (a.kind != "play") return null
        val n = a.id.trim().toLongOrNull()
        return when (a.what) {
            "channel" -> n?.let { CastItem("live", channelId = it) }
            "film" -> a.vod?.let { CastItem("provider", vod = it) }
                ?: a.id.trim().takeIf { it.isNotEmpty() }?.let { CastItem("film", filmId = it) }
            "recording" -> n?.let { CastItem("recording", recordingId = it) }
            "radio" -> n?.let { CastItem("radio", stationId = it) }
            else -> null
        }
    }

    /** The series a play button opens (null: not a series button). */
    fun seriesId(a: AskAction): String? =
        if (a.kind == "play" && a.what == "series") a.id.trim().takeIf { it.isNotEmpty() } else null
}
