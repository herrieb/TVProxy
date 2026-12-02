package uk.berrie.tv.data

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

private val Context.store by preferencesDataStore("tvproxy")

/** What the app remembers about the signed-in server. The token is encrypted. */
data class SavedSession(val server: String, val token: String, val email: String)

/** User settings (§14 of the design document). */
data class Settings(
    val showServerTime: Boolean = false,       // also show the household's time zone
    val preferQuality: String = "auto",        // auto | FHD | HD | SD
    val homeMode: String = "auto",             // auto | server | home
    val tvStartOnLive: Boolean = false,
    val lastChannelKey: String = "",
    val hiddenGroups: Set<String> = emptySet(),
    val themeMode: String = "system",          // system | light | dark
    val dynamicColor: Boolean = false,         // wallpaper colours (Android 12+)
    val notifyRecordings: Boolean = true,      // started / finished / failed
    val notifyStream: Boolean = true,          // "a recording wants the stream you are watching"
    val notifySystem: Boolean = true,          // owner: disk full, services down
    val audioByChannel: Map<String, String> = emptyMap(),   // channel key -> audio language
    val guideGrid: Boolean = true,
    val bufferSeconds: Int = 2,                // live: seconds buffered before playing / after a stall
    val downloadWifiOnly: Boolean = true,      // downloads wait for Wi-Fi (or another unmetered network)
    val errorReports: String = "",             // "" = not asked yet, "yes" or "no"
    val liveTab: String = "",                  // the chosen group tab of Live TV ("★" = favourites)
    val radioTab: String = "",                 // the chosen country tab of Radio
    val visMode: String = "SPECTRUM",          // the radio visualizer (VisMode name, Android TV)
    val filmTab: String = "",                  // the chosen tab of Films (FilmTab name, "" = the default)
    val filmGenre: String = "",                // the chosen genre of the Provider tab ("" / "*" = All)
    val lastStationId: Long = -1,              // the radio station played last (Today's radio row starts with it)
    val seriesSeasons: Map<String, Int> = emptyMap(),   // show id -> the season chosen on its page
    val subtitles: SubtitlePrefs = SubtitlePrefs(),     // §10: language order, off by default, size, style, position
    val equalVolume: String = EqualVolume.OFF,          // §9 (Android TV): off | even | night
    val lastCastDevice: String = "",                    // §11: the device_id cast to last (voice plays there)
)

/** Choices for [Settings.bufferSeconds]. */
val BUFFER_CHOICES = listOf(2, 5, 10, 20, 30, 60)

/** A "remind me" for a guide programme (G5). */
data class Reminder(val programmeId: Long, val channelKey: String, val start: Double, val title: String, val channel: String) {
    fun encode() = listOf(programmeId, channelKey, start.toLong(), title.replace('\t', ' '), channel.replace('\t', ' ')).joinToString("\t")
    companion object {
        fun decode(s: String): Reminder? = s.split('\t').takeIf { it.size == 5 }?.let {
            Reminder(it[0].toLongOrNull() ?: return null, it[1], it[2].toDoubleOrNull() ?: return null, it[3], it[4])
        }
    }
}

class SessionStore(private val context: Context) {
    private val kServer = stringPreferencesKey("server")
    private val kToken = stringPreferencesKey("token_enc")
    private val kEmail = stringPreferencesKey("email")
    private val kServerTime = booleanPreferencesKey("show_server_time")
    private val kQuality = stringPreferencesKey("prefer_quality")
    private val kHome = stringPreferencesKey("home_mode")
    private val kTvLive = booleanPreferencesKey("tv_start_live")
    private val kLastChannel = stringPreferencesKey("last_channel")
    private val kHidden = stringPreferencesKey("hidden_groups")
    private val kUpdateCheck = longPreferencesKey("update_checked")
    private val kTheme = stringPreferencesKey("theme_mode")
    private val kDynamic = booleanPreferencesKey("dynamic_color")
    private val kNotifyRec = booleanPreferencesKey("notify_recordings")
    private val kNotifyStream = booleanPreferencesKey("notify_stream")
    private val kNotifySystem = booleanPreferencesKey("notify_system")
    private val kAudio = stringPreferencesKey("audio_by_channel")
    private val kGrid = booleanPreferencesKey("guide_grid")
    private val kBuffer = androidx.datastore.preferences.core.intPreferencesKey("buffer_seconds")
    private val kDlWifi = booleanPreferencesKey("download_wifi_only")
    private val kReminders = stringPreferencesKey("reminders")
    private val kNotifyState = stringPreferencesKey("notify_state")
    private val kErrorReports = stringPreferencesKey("error_reports")
    private val kLiveTab = stringPreferencesKey("live_tab")
    private val kRadioTab = stringPreferencesKey("radio_tab")
    private val kVisMode = stringPreferencesKey("vis_mode")
    private val kFilmTab = stringPreferencesKey("film_tab")
    private val kFilmGenre = stringPreferencesKey("film_genre")
    private val kWatch = stringPreferencesKey("watch_time")
    private val kLastStation = longPreferencesKey("last_station")
    private val kSeriesSeasons = stringPreferencesKey("series_seasons")
    private val kDeviceId = stringPreferencesKey("cast_device_id")
    private val kSubLang = stringPreferencesKey("subtitle_lang")
    private val kPending = stringPreferencesKey("pending_progress")
    private val kSubPrefs = stringPreferencesKey("subtitle_prefs")
    private val kEqualVolume = stringPreferencesKey("equal_volume")
    private val kLastCast = stringPreferencesKey("last_cast_device")

    // Tink AEAD; its keyset is wrapped by a key in the Android Keystore.
    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "tvproxy_keyset", "tvproxy_keys")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://tvproxy_master")
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private val ad = "tvproxy-token".toByteArray()

    suspend fun load(): SavedSession? {
        val p = context.store.data.first()
        val server = p[kServer] ?: return null
        val enc = p[kToken] ?: return null
        val token = runCatching {
            String(aead.decrypt(Base64.decode(enc, Base64.NO_WRAP), ad))
        }.getOrNull() ?: return null
        return SavedSession(server, token, p[kEmail] ?: "")
    }

    suspend fun save(s: SavedSession) {
        val enc = Base64.encodeToString(aead.encrypt(s.token.toByteArray(), ad), Base64.NO_WRAP)
        context.store.edit {
            it[kServer] = s.server
            it[kToken] = enc
            it[kEmail] = s.email
        }
    }

    suspend fun clearToken() = context.store.edit { it.remove(kToken) }

    suspend fun lastServer(): String? = context.store.data.first()[kServer]
    suspend fun lastEmail(): String? = context.store.data.first()[kEmail]

    val settings = context.store.data.map { it.toSettings() }

    private fun Preferences.toSettings() = Settings(
        showServerTime = this[kServerTime] ?: false,
        preferQuality = this[kQuality] ?: "auto",
        homeMode = this[kHome] ?: "auto",
        tvStartOnLive = this[kTvLive] ?: false,
        lastChannelKey = this[kLastChannel] ?: "",
        hiddenGroups = (this[kHidden] ?: "").split('\n').filter { it.isNotBlank() }.toSet(),
        themeMode = this[kTheme] ?: "system",
        dynamicColor = this[kDynamic] ?: false,
        notifyRecordings = this[kNotifyRec] ?: true,
        notifyStream = this[kNotifyStream] ?: true,
        notifySystem = this[kNotifySystem] ?: true,
        audioByChannel = (this[kAudio] ?: "").split('\n').mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(),
        guideGrid = this[kGrid] ?: true,
        bufferSeconds = this[kBuffer] ?: 2,
        downloadWifiOnly = this[kDlWifi] ?: true,
        errorReports = this[kErrorReports] ?: "",
        liveTab = this[kLiveTab] ?: "",
        radioTab = this[kRadioTab] ?: "",
        visMode = this[kVisMode] ?: "SPECTRUM",
        filmTab = this[kFilmTab] ?: "",
        filmGenre = this[kFilmGenre] ?: "",
        lastStationId = this[kLastStation] ?: -1,
        seriesSeasons = (this[kSeriesSeasons] ?: "").split('\n').mapNotNull { l ->
            l.split('\t').takeIf { it.size == 2 }?.let { p -> p[1].toIntOrNull()?.let { p[0] to it } } }.toMap(),
        subtitles = this[kSubPrefs]?.let { runCatching { json.decodeFromString(SubtitlePrefs.serializer(), it) }.getOrNull() }
            ?.let { it.copy(order = SubtitleStyle.order(it.order)) } ?: SubtitlePrefs(),
        equalVolume = EqualVolume.of(this[kEqualVolume]),
        lastCastDevice = this[kLastCast] ?: "",
    )

    suspend fun update(f: (Settings) -> Settings) {
        context.store.edit { p ->
            val s = f(p.toSettings())
            p[kServerTime] = s.showServerTime
            p[kQuality] = s.preferQuality
            p[kHome] = s.homeMode
            p[kTvLive] = s.tvStartOnLive
            p[kLastChannel] = s.lastChannelKey
            p[kHidden] = s.hiddenGroups.joinToString("\n")
            p[kTheme] = s.themeMode
            p[kDynamic] = s.dynamicColor
            p[kNotifyRec] = s.notifyRecordings
            p[kNotifyStream] = s.notifyStream
            p[kNotifySystem] = s.notifySystem
            p[kAudio] = s.audioByChannel.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            p[kGrid] = s.guideGrid
            p[kBuffer] = s.bufferSeconds
            p[kDlWifi] = s.downloadWifiOnly
            p[kErrorReports] = s.errorReports
            p[kLiveTab] = s.liveTab
            p[kRadioTab] = s.radioTab
            p[kVisMode] = s.visMode
            p[kFilmTab] = s.filmTab
            p[kFilmGenre] = s.filmGenre
            p[kLastStation] = s.lastStationId
            p[kSeriesSeasons] = s.seriesSeasons.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            p[kSubPrefs] = json.encodeToString(SubtitlePrefs.serializer(), s.subtitles)
            p[kEqualVolume] = s.equalVolume
            p[kLastCast] = s.lastCastDevice
        }
    }

    /** What the user answered about sharing error reports: "" (not asked), "yes" or "no". */
    suspend fun errorReports(): String = context.store.data.first()[kErrorReports] ?: ""

    suspend fun updateCheckedAt(): Long = context.store.data.first()[kUpdateCheck] ?: 0L
    suspend fun setUpdateCheckedAt(t: Long) = context.store.edit { it[kUpdateCheck] = t }

    val reminders = context.store.data.map { p -> (p[kReminders] ?: "").split('\n').mapNotNull { Reminder.decode(it) } }
    suspend fun setReminders(list: List<Reminder>) = context.store.edit { it[kReminders] = list.joinToString("\n") { r -> r.encode() } }

    /** Watch time per channel (Favourites "Most watched"), as JSON {key: {s, at}}. */
    suspend fun watch(): Map<String, Watched> = runCatching {
        json.decodeFromString<Map<String, Watched>>(context.store.data.first()[kWatch] ?: "{}")
    }.getOrDefault(emptyMap())
    suspend fun setWatch(w: Map<String, Watched>) = context.store.edit { it[kWatch] = json.encodeToString(w) }

    /** What the background check already notified about (ids and flags), as text. */
    suspend fun notifyState(): String = context.store.data.first()[kNotifyState] ?: ""
    suspend fun setNotifyState(s: String) = context.store.edit { it[kNotifyState] = s }

    /** A random id of this device for Play on… (POST /devices/hello), made once and kept. */
    suspend fun deviceId(): String {
        context.store.data.first()[kDeviceId]?.let { return it }
        val id = CastLogic.newDeviceId()
        context.store.edit { it[kDeviceId] = id }
        return id
    }

    /** The subtitle language used last, per account ("server|account id"): "nl", "en", "tr", "off" or null. */
    suspend fun subtitleLang(account: String): String? = runCatching {
        json.decodeFromString<Map<String, String>>(context.store.data.first()[kSubLang] ?: "{}")[account]
    }.getOrNull()
    /** The subtitle settings changed: the languages chosen in the player are forgotten (the settings decide again). */
    suspend fun clearSubtitleLangs() = context.store.edit { it.remove(kSubLang) }
    suspend fun setSubtitleLang(account: String, lang: String) = context.store.edit { p ->
        val m = runCatching { json.decodeFromString<Map<String, String>>(p[kSubLang] ?: "{}") }.getOrDefault(emptyMap())
        p[kSubLang] = json.encodeToString(m + (account to lang))
    }

    /** Progress of downloaded films/recordings watched offline, sent when online again. */
    suspend fun pendingProgress(): List<DownloadLogic.PendingProgress> = runCatching {
        json.decodeFromString<List<DownloadLogic.PendingProgress>>(context.store.data.first()[kPending] ?: "[]")
    }.getOrDefault(emptyList())
    suspend fun setPendingProgress(list: List<DownloadLogic.PendingProgress>) = context.store.edit { it[kPending] = json.encodeToString(list) }
}
