package uk.berrie.tv.desktop

import uk.berrie.tv.data.ServerWatch
import uk.berrie.tv.ui.common.Fmt
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * "Berrie server is not reachable" on the desktop (the state machine is the Android app's, data/ServerWatch.kt):
 * a check every [EVERY_MS] while the app runs; [downSince] drives the banner, [notify] the system notification
 * (once per outage, and once when the server is back).
 */
class DesktopServerWatch(private val notify: (String, String) -> Unit) {
    var state = ServerWatch.State(); private set
    /** The start of the outage the user was told about (null: no banner). */
    var downSince: Double? = null; private set

    /** Applies one check; returns true when the banner changed. */
    fun apply(p: ServerWatch.Probe, now: Double = Fmt.now()): Boolean {
        val (next, event) = ServerWatch.step(state, p, now)
        state = next
        val before = downSince
        when (event) {
            is ServerWatch.Event.Down -> { downSince = event.since; notify(ServerWatch.downTitle(), ServerWatch.downText(Fmt.time(event.since))) }
            is ServerWatch.Event.Back -> { downSince = null; notify(ServerWatch.backTitle(), ServerWatch.backText(event.minutes)) }
            null -> {}
        }
        return before != downSince
    }

    /** One check against [baseUrl] (blocking; call it on Dispatchers.IO). */
    fun probe(baseUrl: String): ServerWatch.Probe = when {
        !online() -> ServerWatch.Probe.OFFLINE
        ServerWatch.reachable(baseUrl) -> ServerWatch.Probe.UP
        !online() -> ServerWatch.Probe.OFFLINE
        else -> ServerWatch.Probe.DOWN
    }

    companion object {
        const val EVERY_MS = 3 * 60_000L

        /** This computer reaches the internet: a network interface is up and a public DNS server answers a TCP connect. */
        fun online(): Boolean {
            val up = runCatching {
                NetworkInterface.getNetworkInterfaces().toList().any { it.isUp && !it.isLoopback && it.inetAddresses.hasMoreElements() }
            }.getOrDefault(true)
            if (!up) return false
            return listOf("1.1.1.1" to 443, "8.8.8.8" to 53).any { (host, port) ->
                runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 3000) }; true }.getOrDefault(false)
            }
        }
    }
}
