package uk.berrie.tv.data

import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * "The Berrie server is not reachable" (shared with the desktop app): the Pi cannot say it is down, so the apps
 * notice. A check is UP (the server answered), DOWN (no answer while this device is online) or OFFLINE (this device
 * has no internet: not counted). After [FAILS_FOR_ALERT] DOWN checks in a row there is one alert for the outage;
 * when the server answers again, one "back" message with how long it was down.
 */
object ServerWatch {
    const val FAILS_FOR_ALERT = 2

    enum class Probe { UP, DOWN, OFFLINE }

    @Serializable
    data class State(
        /** DOWN checks in a row. */
        val fails: Int = 0,
        /** The time (epoch seconds) of the first DOWN check of this outage. */
        val downSince: Double? = null,
        /** The "not reachable" alert of this outage has been shown. */
        val alerted: Boolean = false,
    )

    sealed class Event {
        data class Down(val since: Double) : Event()
        data class Back(val minutes: Long) : Event()
    }

    /** The next state after a check with result [p] at [now], and what to tell the user (null: nothing). */
    fun step(s: State, p: Probe, now: Double): Pair<State, Event?> = when (p) {
        Probe.OFFLINE -> s to null
        Probe.DOWN -> {
            val since = s.downSince ?: now
            val fails = s.fails + 1
            if (fails >= FAILS_FOR_ALERT && !s.alerted) State(fails, since, true) to Event.Down(since)
            else State(fails, since, s.alerted) to null
        }
        Probe.UP -> State() to (if (s.alerted) Event.Back(minutesDown(s.downSince ?: now, now)) else null)
    }

    fun minutesDown(since: Double, now: Double): Long = maxOf(1L, Math.round((now - since) / 60.0))

    /** An HTTP answer means the server is there; 5xx (Cloudflare's 502/530 when the tunnel or the Pi is gone) does not. */
    fun upByStatus(code: Int): Boolean = code in 200..499

    private val probeHttp: OkHttpClient by lazy {
        Api.defaultHttp.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }

    /** GET [baseUrl]/health (no token, a few bytes): true when the server answered. Blocking: call it off the UI thread. */
    fun reachable(baseUrl: String): Boolean = runCatching {
        probeHttp.newCall(Request.Builder().url(baseUrl.trimEnd('/') + "/health").get().build()).execute().use { upByStatus(it.code) }
    }.getOrDefault(false)

    /** The texts (the time is shown by the caller's clock format). */
    fun downTitle(): String = T("Berrie server is not reachable")
    fun downText(sinceHhMm: String): String = T("Berrie server is not reachable since %s", sinceHhMm)
    fun backTitle(): String = T("Berrie server is back")
    fun backText(minutes: Long): String = T("Berrie server is back (down for %s min)", minutes)
}
