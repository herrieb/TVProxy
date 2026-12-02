package uk.berrie.tv.desktop

import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.serialization.Serializable
import uk.berrie.tv.data.Watched
import uk.berrie.tv.data.json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64

/** User settings, saved as JSON in the app's folder. */
@Serializable
data class DesktopSettings(
    val server: String = "",
    val email: String = "",
    val theme: String = "system",          // system | light | dark
    val quality: String = "auto",          // auto | FHD | HD | SD
    val homeMode: String = "auto",         // auto | home | server
    val bufferS: Int = 10,                 // live TV: seconds buffered (how far behind live)
    val notifySoon: Boolean = true,        // "recording in 5 minutes"
    val playerFullscreen: Boolean = false, // open the player full screen
    val hiddenGroups: Set<String> = emptySet(),
    val lastChannel: String = "",
    val window: WindowSave = WindowSave(),
    val notified: List<String> = emptyList(),
    val errorReports: String = "",           // "" = not asked yet, "yes" or "no"
    val liveTab: String = "",                // the chosen tab of Live TV ("★" = favourites, else a group)
    val watch: Map<String, Watched> = emptyMap(),   // watch time per channel (for "Most watched")
    val radioTab: String = "",               // the chosen country of Radio
    val visMode: String = "SPECTRUM",        // the radio visualizer (VisMode name)
    val filmTab: String = "",                // the chosen tab of Films (films | provider | series | archive; "" = the default)
    val filmGenre: String = "",              // the chosen genre of the Provider tab ("*" or "" = all)
    val lastRadio: Long? = null,             // the last radio station played (first in Today's radio row)
    val seriesSeasons: Map<String, Int> = emptyMap(),   // the season chosen per show (Films → Series)
    val deviceId: String = "",               // this computer for "Play on…" (random, kept here)
    val subtitleLang: Map<String, String> = emptyMap(), // per account (AccountKey): the subtitle language used last, "off"
    val subtitleStyle: uk.berrie.tv.data.SubtitlePrefs = uk.berrie.tv.data.SubtitlePrefs(),   // §10: order, off by default, size, style, position
)

@Serializable
data class WindowSave(val x: Int = -1, val y: Int = -1, val width: Int = 1280, val height: Int = 820,
                      val maximized: Boolean = false, val fullscreen: Boolean = false)

/**
 * Settings and the device token. The token is encrypted with Windows' DPAPI
 * (tied to the Windows account); on Ubuntu it is a file only the user can read.
 */
class Store(val dir: File) {
    private val file = File(dir, "settings.json")
    private val tokenFile = File(dir, "token")

    var settings: DesktopSettings = runCatching { json.decodeFromString<DesktopSettings>(file.readText()) }.getOrDefault(DesktopSettings())
        private set

    fun update(f: (DesktopSettings) -> DesktopSettings): DesktopSettings {
        settings = f(settings)
        dir.mkdirs()
        val tmp = File(dir, "settings.json.tmp")
        tmp.writeText(json.encodeToString(DesktopSettings.serializer(), settings))
        privateFile(tmp)
        tmp.renameTo(file) || run { file.delete(); tmp.renameTo(file) }
        return settings
    }

    var token: String?
        get() = runCatching {
            val raw = tokenFile.readBytes()
            if (Mpv.isWindows) String(Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(raw)), Charsets.UTF_8)
            else String(raw, Charsets.UTF_8).trim()
        }.getOrNull()?.takeIf { it.isNotBlank() }
        set(value) {
            if (value == null) { tokenFile.delete(); return }
            dir.mkdirs()
            val bytes = if (Mpv.isWindows) Base64.getEncoder().encode(Crypt32Util.cryptProtectData(value.toByteArray(Charsets.UTF_8)))
                else value.toByteArray(Charsets.UTF_8)
            tokenFile.writeBytes(bytes)
            privateFile(tokenFile)
        }

    private fun privateFile(f: File) {
        if (!Mpv.isWindows) runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) }
    }

    companion object {
        /** %APPDATA%\TVProxy on Windows, ~/.config/tvproxy on Ubuntu. */
        fun defaultDir(): File = System.getProperty("tvproxy.home")?.let { File(it) } ?: if (Mpv.isWindows)
            File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "TVProxy")
        else File(System.getenv("XDG_CONFIG_HOME") ?: (System.getProperty("user.home") + "/.config"), "tvproxy")
    }
}
