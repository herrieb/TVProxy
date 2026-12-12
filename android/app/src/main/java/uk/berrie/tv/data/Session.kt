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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    val notifyServer: Boolean = true,          // "Berrie server is not reachable" / "is back" (data/ServerWatch.kt)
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
    private val kNotifyServer = booleanPreferencesKey("notify_server")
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
    private val kProfile = stringPreferencesKey("profile")

    /**
     * The family profile watching (0: the main profile). Its personal settings ([Family.PERSONAL]: watch
     * counts, subtitles, last channel, …) are read and written under its own keys ("p<id>.<name>").
     */
    val profile = MutableStateFlow(0L)

    /** This key as profile [id] keeps it (personal settings of another profile: "p<id>.<name>"). */
    @JvmName("ofString") private fun Preferences.Key<String>.of(id: Long) = Family.key(name, id).let { if (it == name) this else stringPreferencesKey(it) }
    @JvmName("ofBoolean") private fun Preferences.Key<Boolean>.of(id: Long) = Family.key(name, id).let { if (it == name) this else booleanPreferencesKey(it) }
    @JvmName("ofLong") private fun Preferences.Key<Long>.of(id: Long) = Family.key(name, id).let { if (it == name) this else longPreferencesKey(it) }
    @JvmName("ofInt") private fun Preferences.Key<Int>.of(id: Long) = Family.key(name, id).let { if (it == name) this else androidx.datastore.preferences.core.intPreferencesKey(it) }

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

    /** The settings of the profile watching (again when the profile changes). */
    val settings = combine(context.store.data, profile) { p, id -> p.toSettings(id) }

    private fun Preferences.toSettings(id: Long) = Settings(
        showServerTime = this[kServerTime.of(id)] ?: false,
        preferQuality = this[kQuality.of(id)] ?: "auto",
        homeMode = this[kHome.of(id)] ?: "auto",
        tvStartOnLive = this[kTvLive.of(id)] ?: false,
        lastChannelKey = this[kLastChannel.of(id)] ?: "",
        hiddenGroups = (this[kHidden.of(id)] ?: "").split('\n').filter { it.isNotBlank() }.toSet(),
        themeMode = this[kTheme.of(id)] ?: "system",
        dynamicColor = this[kDynamic.of(id)] ?: false,
        notifyRecordings = this[kNotifyRec.of(id)] ?: true,
        notifyStream = this[kNotifyStream.of(id)] ?: true,
        notifySystem = this[kNotifySystem.of(id)] ?: true,
        notifyServer = this[kNotifyServer.of(id)] ?: true,
        audioByChannel = (this[kAudio.of(id)] ?: "").split('\n').mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(),
        guideGrid = this[kGrid.of(id)] ?: true,
        bufferSeconds = this[kBuffer.of(id)] ?: 2,
        downloadWifiOnly = this[kDlWifi.of(id)] ?: true,
        errorReports = this[kErrorReports.of(id)] ?: "",
        liveTab = this[kLiveTab.of(id)] ?: "",
        radioTab = this[kRadioTab.of(id)] ?: "",
        visMode = this[kVisMode.of(id)] ?: "SPECTRUM",
        filmTab = this[kFilmTab.of(id)] ?: "",
        filmGenre = this[kFilmGenre.of(id)] ?: "",
        lastStationId = this[kLastStation.of(id)] ?: -1,
        seriesSeasons = (this[kSeriesSeasons.of(id)] ?: "").split('\n').mapNotNull { l ->
            l.split('\t').takeIf { it.size == 2 }?.let { p -> p[1].toIntOrNull()?.let { p[0] to it } } }.toMap(),
        subtitles = this[kSubPrefs.of(id)]?.let { runCatching { json.decodeFromString(SubtitlePrefs.serializer(), it) }.getOrNull() }
            ?.let { it.copy(order = SubtitleStyle.order(it.order)) } ?: SubtitlePrefs(),
        equalVolume = EqualVolume.of(this[kEqualVolume.of(id)]),
        lastCastDevice = this[kLastCast.of(id)] ?: "",
    )

    suspend fun update(f: (Settings) -> Settings) {
        val id = profile.value
        context.store.edit { p ->
            val s = f(p.toSettings(id))
            p[kServerTime.of(id)] = s.showServerTime
            p[kQuality.of(id)] = s.preferQuality
            p[kHome.of(id)] = s.homeMode
            p[kTvLive.of(id)] = s.tvStartOnLive
            p[kLastChannel.of(id)] = s.lastChannelKey
            p[kHidden.of(id)] = s.hiddenGroups.joinToString("\n")
            p[kTheme.of(id)] = s.themeMode
            p[kDynamic.of(id)] = s.dynamicColor
            p[kNotifyRec.of(id)] = s.notifyRecordings
            p[kNotifyStream.of(id)] = s.notifyStream
            p[kNotifySystem.of(id)] = s.notifySystem
            p[kNotifyServer.of(id)] = s.notifyServer
            p[kAudio.of(id)] = s.audioByChannel.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            p[kGrid.of(id)] = s.guideGrid
            p[kBuffer.of(id)] = s.bufferSeconds
            p[kDlWifi.of(id)] = s.downloadWifiOnly
            p[kErrorReports.of(id)] = s.errorReports
            p[kLiveTab.of(id)] = s.liveTab
            p[kRadioTab.of(id)] = s.radioTab
            p[kVisMode.of(id)] = s.visMode
            p[kFilmTab.of(id)] = s.filmTab
            p[kFilmGenre.of(id)] = s.filmGenre
            p[kLastStation.of(id)] = s.lastStationId
            p[kSeriesSeasons.of(id)] = s.seriesSeasons.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            p[kSubPrefs.of(id)] = json.encodeToString(SubtitlePrefs.serializer(), s.subtitles)
            p[kEqualVolume.of(id)] = s.equalVolume
            p[kLastCast.of(id)] = s.lastCastDevice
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
        json.decodeFromString<Map<String, Watched>>(context.store.data.first()[kWatch.of(profile.value)] ?: "{}")
    }.getOrDefault(emptyMap())
    suspend fun setWatch(w: Map<String, Watched>) { val k = kWatch.of(profile.value); context.store.edit { it[k] = json.encodeToString(w) } }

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
        json.decodeFromString<Map<String, String>>(context.store.data.first()[kSubLang.of(profile.value)] ?: "{}")[account]
    }.getOrNull()
    /** The subtitle settings changed: the languages chosen in the player are forgotten (the settings decide again). */
    suspend fun clearSubtitleLangs() { val k = kSubLang.of(profile.value); context.store.edit { it.remove(k) } }
    suspend fun setSubtitleLang(account: String, lang: String) {
        val k = kSubLang.of(profile.value)
        context.store.edit { p ->
            val m = runCatching { json.decodeFromString<Map<String, String>>(p[k] ?: "{}") }.getOrDefault(emptyMap())
            p[k] = json.encodeToString(m + (account to lang))
        }
    }

    /** Progress of downloaded films/recordings watched offline, sent when online again. */
    suspend fun pendingProgress(): List<DownloadLogic.PendingProgress> = runCatching {
        json.decodeFromString<List<DownloadLogic.PendingProgress>>(context.store.data.first()[kPending] ?: "[]")
    }.getOrDefault(emptyList())
    suspend fun setPendingProgress(list: List<DownloadLogic.PendingProgress>) = context.store.edit { it[kPending] = json.encodeToString(list) }

    // --- family profiles ---

    /** The profile chosen on this device (null: the main profile), kept so the app starts as it. */
    suspend fun savedProfile(): Profile? = runCatching {
        context.store.data.first()[kProfile]?.let { json.decodeFromString(Profile.serializer(), it) }
    }.getOrNull()?.takeIf { !it.main }
    suspend fun saveProfile(p: Profile?) = context.store.edit {
        if (p == null || p.main) it.remove(kProfile) else it[kProfile] = json.encodeToString(Profile.serializer(), p)
    }

    /**
     * A personal value of the profile watching (one of [Family.PERSONAL], e.g. "recent", "ask_log",
     * "watch_hours"), as text (JSON); null when there is none. For the features that come next.
     */
    suspend fun personal(name: String): String? = context.store.data.first()[stringPreferencesKey(Family.key(name, profile.value))]
    /** Saves (or with null removes) a personal value of the profile watching. */
    suspend fun setPersonal(name: String, value: String?) {
        val k = stringPreferencesKey(Family.key(name, profile.value))
        context.store.edit { if (value == null) it.remove(k) else it[k] = value }
    }
    /** A personal value of the profile watching as it changes (again when the profile changes). */
    fun personalFlow(name: String): Flow<String?> =
        combine(context.store.data, profile) { p, id -> p[stringPreferencesKey(Family.key(name, id))] }.distinctUntilChanged()
}
