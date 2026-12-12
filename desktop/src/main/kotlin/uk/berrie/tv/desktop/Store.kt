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
    val updateNotified: String = "",         // the newest version told about in a notification (once per version)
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
    // Today for the one watching, Ask Berrie, the language (personal: per profile, see Personal)
    val watchHours: Map<String, uk.berrie.tv.data.HourWatch> = emptyMap(),   // viewing per channel per hour of the day ("Usually on now")
    val recent: List<uk.berrie.tv.data.RecentItem> = emptyList(),            // channels and stations played last (Today: Last watched)
    val toldEpisodes: List<String> = emptyList(),                             // new episodes already told about
    val askLog: List<uk.berrie.tv.data.AskEntry> = emptyList(),               // the conversation with Berrie
    val lang: String = "",                                                    // the UI language (en | nl | tr), as the server last said
    val showScores: Boolean = false,                                          // Sport: the scores shown (hidden by default)
    val split: uk.berrie.tv.data.SplitPrefs = uk.berrie.tv.data.SplitPrefs(),  // split screen: layout, backdrop, sound (per profile)
    val tvTheme: String = "",                                                 // the TV theme (data/Themes.kt) as the server last said, per profile
    val cannotPlayTwo: Boolean = false,                                       // this computer failed to play two videos (split screen off)
    // family profiles (app/family.py): the one watching on this computer (null: the main profile) and the others' own settings
    val profile: uk.berrie.tv.data.Profile? = null,
    val personal: Map<String, Personal> = emptyMap(),
)

/**
 * The settings each family profile has for itself (webOS PERSONAL, Family.PERSONAL): the main profile's are
 * the fields of [DesktopSettings] itself, another profile's are kept in [DesktopSettings.personal] under its id.
 * The app sees one [DesktopSettings] with the personal fields of the profile watching ([view]); a change is put
 * back where it belongs ([merge]).
 */
@Serializable
data class Personal(
    val hiddenGroups: Set<String> = emptySet(),
    val lastChannel: String = "",
    val liveTab: String = "",
    val watch: Map<String, Watched> = emptyMap(),
    val radioTab: String = "",
    val visMode: String = "SPECTRUM",
    val filmGenre: String = "",
    val lastRadio: Long? = null,
    val seriesSeasons: Map<String, Int> = emptyMap(),
    val subtitleLang: Map<String, String> = emptyMap(),
    val subtitleStyle: uk.berrie.tv.data.SubtitlePrefs = uk.berrie.tv.data.SubtitlePrefs(),
    val watchHours: Map<String, uk.berrie.tv.data.HourWatch> = emptyMap(),
    val recent: List<uk.berrie.tv.data.RecentItem> = emptyList(),
    val toldEpisodes: List<String> = emptyList(),
    val askLog: List<uk.berrie.tv.data.AskEntry> = emptyList(),
    val lang: String = "",
    val showScores: Boolean = false,
    val split: uk.berrie.tv.data.SplitPrefs = uk.berrie.tv.data.SplitPrefs(),
    val tvTheme: String = "",
) {
    /** [s] with these personal values. */
    fun applyTo(s: DesktopSettings) = s.copy(
        hiddenGroups = hiddenGroups, lastChannel = lastChannel, liveTab = liveTab, watch = watch, radioTab = radioTab,
        visMode = visMode, filmGenre = filmGenre, lastRadio = lastRadio, seriesSeasons = seriesSeasons,
        subtitleLang = subtitleLang, subtitleStyle = subtitleStyle, watchHours = watchHours, recent = recent,
        toldEpisodes = toldEpisodes, askLog = askLog, lang = lang, showScores = showScores, split = split, tvTheme = tvTheme,
    )

    companion object {
        /** The personal values of [s]. */
        fun of(s: DesktopSettings) = Personal(
            s.hiddenGroups, s.lastChannel, s.liveTab, s.watch, s.radioTab, s.visMode, s.filmGenre, s.lastRadio,
            s.seriesSeasons, s.subtitleLang, s.subtitleStyle, s.watchHours, s.recent, s.toldEpisodes, s.askLog, s.lang, s.showScores, s.split, s.tvTheme,
        )

        /** What profile [id] sees of the stored settings [stored] (the main profile, id 0: them as they are). */
        fun view(stored: DesktopSettings, id: Long): DesktopSettings =
            if (id <= 0) stored else (stored.personal[id.toString()] ?: Personal()).applyTo(stored)

        /** The settings to store after profile [id] changed its view into [changed]. */
        fun merge(stored: DesktopSettings, id: Long, changed: DesktopSettings): DesktopSettings =
            if (id <= 0) changed
            else of(stored).applyTo(changed).copy(personal = stored.personal + (id.toString() to of(changed)))

        /** The stored settings without profile [id]'s own values (it was deleted). */
        fun forget(stored: DesktopSettings, id: Long): DesktopSettings = stored.copy(personal = stored.personal - id.toString())
    }
}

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
