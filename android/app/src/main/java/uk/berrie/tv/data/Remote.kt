package uk.berrie.tv.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs

// The phone as a remote control (docs/API_DEC12.md E): the phone sends key presses and text to a TV of the account
// (POST /remote/send); a TV (webOS, Android TV) long-polls GET /remote/next and presses them. Shared with the desktop.

@Serializable
data class RemoteDevice(
    @SerialName("device_id") val deviceId: String = "",
    val name: String = "",
    val kind: String = "",
    @SerialName("seen_at") val seenAt: Double = 0.0,
)

@Serializable
data class RemoteDevices(val items: List<RemoteDevice> = emptyList())

@Serializable
data class RemoteSend(
    @SerialName("device_id") val deviceId: String,
    val keys: List<String> = emptyList(),
    val text: String? = null,
    @SerialName("from_device_id") val fromDeviceId: String? = null,
)

@Serializable
data class RemoteQueued(val ok: Boolean = false, val queued: Int = 0)

/** One command for this TV: [keys] in order, then [text] (null: none; "" empties the field). */
@Serializable
data class RemoteCommand(val keys: List<String> = emptyList(), val text: String? = null, val from: String = "", val more: Boolean = false) {
    val empty get() = keys.isEmpty() && text == null
}

/** Where a swipe on the touch area of the remote goes. */
enum class Swipe { UP, DOWN, LEFT, RIGHT, TAP }

object RemoteLogic {
    /** The long poll's wait (s) and the pause after an error (ms). */
    const val WAIT_S = 25
    const val ERROR_PAUSE_MS = 5_000L
    /** The keys of one command are pressed this far apart (ms), like a real remote. */
    const val KEY_GAP_MS = 80L
    /** The text field sends what is typed after this pause (ms). */
    const val TEXT_DEBOUNCE_MS = 400L
    /** The list of TVs is asked again this often while the Remote screen is open (ms). */
    const val DEVICES_EVERY_MS = 15_000L
    /** A move shorter than this (dp) is a tap (OK). */
    const val SWIPE_MIN_DP = 24f

    /** Every key the server accepts. */
    val KEYS = listOf("up", "down", "left", "right", "ok", "back", "home", "play_pause", "stop", "rewind", "forward",
        "ch_up", "ch_down", "vol_up", "vol_down", "mute", "info", "guide", "red", "green", "yellow", "blue") + (0..9).map { "$it" }

    fun valid(key: String) = key in KEYS

    /** The key of a swipe ([dx], [dy] in dp): the longer axis wins; a short move is OK. */
    fun swipe(dx: Float, dy: Float): Swipe = when {
        abs(dx) < SWIPE_MIN_DP && abs(dy) < SWIPE_MIN_DP -> Swipe.TAP
        abs(dx) >= abs(dy) -> if (dx > 0) Swipe.RIGHT else Swipe.LEFT
        else -> if (dy > 0) Swipe.DOWN else Swipe.UP
    }

    fun key(s: Swipe): String = when (s) { Swipe.UP -> "up"; Swipe.DOWN -> "down"; Swipe.LEFT -> "left"; Swipe.RIGHT -> "right"; Swipe.TAP -> "ok" }

    /** The TV to use: the one used last when it is online, else the first (null: none online). */
    fun pick(devices: List<RemoteDevice>, last: String?): RemoteDevice? =
        devices.firstOrNull { it.deviceId == last } ?: devices.firstOrNull()

    /** The TV's line in the picker: "LG TV living room · webOS". */
    fun label(d: RemoteDevice): String = d.name.ifBlank { d.deviceId } + when (d.kind) { "webos" -> " · webOS"; "androidtv" -> " · Android TV"; else -> "" }
}
