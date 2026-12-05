package uk.berrie.tv.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import uk.berrie.tv.R
import uk.berrie.tv.appState
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.T
import uk.berrie.tv.data.json
import uk.berrie.tv.notify.Notify
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Recordings downloaded to the device (R11), with Media3's download framework:
 * a background download with a progress notification, resumed after a drop-out;
 * the player reads what is already on the device and fetches the rest from the
 * network, so you can watch while it downloads (a buffer that keeps growing).
 */
@OptIn(UnstableApi::class)
object Downloads {
    private const val CHANNEL = "downloads"
    const val NOTIFICATION_ID = 8800
    private const val JOB_ID = 8801

    @Serializable
    data class Meta(val title: String, val server: String, val recordingId: Long, val where: String,
                    val size: Long? = null, val channel: String = "", val start: Double = 0.0,
                    /** "recording" or "film" (films and episodes: [film] is the Film as JSON, [showId] its show). */
                    val kind: String = "recording", val film: String = "", val showId: String? = null) {
        val isFilm get() = kind == "film"
        fun film(): uk.berrie.tv.data.Film? = if (isFilm) runCatching { json.decodeFromString(uk.berrie.tv.data.Film.serializer(), film) }.getOrNull() else null
        /** One notification per download. */
        val notifyCode get() = NOTIFICATION_ID + 1 + (if (isFilm) (film.hashCode() and 0x7fffffff) % 500 else (recordingId % 500).toInt())
    }

    data class Info(val id: String, val meta: Meta, val state: Int, val percent: Float, val bytes: Long, val total: Long,
                    val uri: String = "", val key: String = "") {
        val done get() = state == Download.STATE_COMPLETED
        val active get() = state == Download.STATE_DOWNLOADING || state == Download.STATE_QUEUED || state == Download.STATE_RESTARTING
        val failed get() = state == Download.STATE_FAILED
        /** "45%", or the amount so far while the size is not known (a running recording). */
        val progress get() = if (total > 0 && percent > 0 && meta.where != "live") "${percent.toInt()}%" else uk.berrie.tv.ui.common.Fmt.bytes(bytes)
    }

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _items = MutableStateFlow<Map<String, Info>>(emptyMap())
    /** All downloads on this device, by id. */
    val items: StateFlow<Map<String, Info>> = _items.asStateFlow()
    private var ticker: Job? = null

    fun init(context: Context) { app = context.applicationContext }

    fun dir(): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "downloads").apply { mkdirs() }
    fun freeBytes(): Long = runCatching { StatFs(dir().path).availableBytes }.getOrDefault(0L)

    private val database by lazy { StandaloneDatabaseProvider(app) }
    val cache: SimpleCache by lazy { SimpleCache(dir(), NoOpCacheEvictor(), database) }

    /** OkHttp that adds the device token only for this server's App API (checked per request). */
    private val okHttp: OkHttpClient by lazy {
        Api.defaultHttp.newBuilder().readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val api = app.appState.api
                val token = api?.token
                if (api != null && token != null && api.ownsUrl(req.url.toString()))
                    chain.proceed(req.newBuilder().header("Authorization", "Bearer $token").build())
                else chain.proceed(req)
            }.build()
    }
    val http: DataSource.Factory by lazy { OkHttpDataSource.Factory(okHttp).setUserAgent("TVProxy-Android") }

    private var managerInstance: DownloadManager? = null

    /** The download manager (created on the main thread, on first use). */
    fun manager(context: Context = app): DownloadManager {
        managerInstance?.let { return it }
        init(context)
        val m = DownloadManager(app, database, cache, http, Executors.newFixedThreadPool(2))
        m.maxParallelDownloads = 1
        m.requirements = requirements(app.appState.settings.value.downloadWifiOnly)
        m.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                refresh()
                val meta = meta(download) ?: return
                when (download.state) {
                    Download.STATE_COMPLETED -> Notify.post(app, meta.notifyCode, Notify.CH_RECORDINGS,
                        T("Downloaded: %s", meta.title), T("On this device (%s); plays without a connection.", uk.berrie.tv.ui.common.Fmt.bytes(download.bytesDownloaded)), openApp())
                    Download.STATE_FAILED -> Notify.post(app, meta.notifyCode, Notify.CH_RECORDINGS,
                        T("Download failed: %s", meta.title), T("Try again from More → Downloads."), openApp())
                }
            }
            override fun onDownloadRemoved(manager: DownloadManager, download: Download) = refresh()
            override fun onInitialized(manager: DownloadManager) = refresh()
        })
        managerInstance = m
        return m
    }

    fun requirements(wifiOnly: Boolean) = Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    fun setWifiOnly(on: Boolean) { managerInstance?.requirements = requirements(on) }

    private fun openApp(): PendingIntent = Notify.open(app, "tvproxy://recordings", NOTIFICATION_ID)

    fun meta(d: Download): Meta? = runCatching { json.decodeFromString<Meta>(String(d.request.data)) }.getOrNull()

    fun idFor(server: String, recordingId: Long) = "rec|${server.trimEnd('/')}|$recordingId"

    /** The download of [r] on the current server, if any. */
    fun of(state: AppState, r: Recording): Info? {
        val server = state.api?.baseUrl ?: return null
        return _items.value[idFor(server, r.id)]
    }

    /** Refreshes [items] from the download index (and keeps doing so every second while downloading). */
    fun refresh() {
        val m = managerInstance ?: return
        scope.launch {
            val list = kotlinx.coroutines.withContext(Dispatchers.IO) {
                val out = mutableListOf<Download>()
                m.downloadIndex.getDownloads().use { c -> while (c.moveToNext()) out.add(c.download) }
                out
            }
            val live = m.currentDownloads.associateBy { it.request.id }
            _items.value = list.mapNotNull { d0 ->
                val d = live[d0.request.id] ?: d0
                val meta = meta(d) ?: return@mapNotNull null
                d.request.id to Info(d.request.id, meta, d.state, d.percentDownloaded.coerceAtLeast(0f), d.bytesDownloaded,
                    d.contentLength.takeIf { it > 0 } ?: meta.size ?: 0L, d.request.uri.toString(), d.request.customCacheKey ?: d.request.id)
            }.toMap()
            if (_items.value.values.any { it.active } && ticker?.isActive != true) {
                ticker = scope.launch { while (isActive && _items.value.values.any { it.active }) { delay(1000); refresh() } }
            }
        }
    }

    /** Starts downloading [r] from the best source (srv01 at home first). Returns a message. */
    fun start(context: Context, state: AppState, r: Recording): String {
        val server = state.api?.baseUrl ?: return T("Not signed in")
        val src = state.orderedSources(r).firstOrNull() ?: return T("This recording is not reachable from here")
        val size = src.size ?: r.sources.firstNotNullOfOrNull { it.size }
        if (size != null && size + 500_000_000L > freeBytes())
            return T("Not enough space on this device: %s needed, %s free", uk.berrie.tv.ui.common.Fmt.bytes(size), uk.berrie.tv.ui.common.Fmt.bytes(freeBytes()))
        val id = idFor(server, r.id)
        val meta = Meta(r.title, server, r.id, src.where, size, r.channel, r.start)
        val request = DownloadRequest.Builder(id, Uri.parse(src.url))
            .setMimeType("video/mp2t")
            .setCustomCacheKey("$id|${src.where}")
            .setData(json.encodeToString(Meta.serializer(), meta).toByteArray())
            .build()
        manager(context)
        DownloadService.sendAddDownload(context, RecordingDownloadService::class.java, request, false)
        refresh()
        val wifi = state.settings.value.downloadWifiOnly && state.isMetered()
        return if (wifi) T("Download waits for Wi-Fi (setting: download only on Wi-Fi)")
        else if (src.where == "home") T("Downloading from srv01 (home); you can start watching right away")
        else T("Downloading from the server; you can start watching right away")
    }

    /**
     * A video of the Adult section: the Pi fetched it already (the address of the site is short
     * lived and the device does not have the key of the section), so the device takes it from
     * the Pi with [url] (a signed link).
     */
    fun startAdult(context: Context, state: AppState, id: Long, title: String, url: String, size: Long?): String {
        val server = state.api?.baseUrl ?: return T("Not signed in")
        if (size != null && size + 500_000_000L > freeBytes())
            return T("Not enough space on this device: %s needed, %s free", uk.berrie.tv.ui.common.Fmt.bytes(size), uk.berrie.tv.ui.common.Fmt.bytes(freeBytes()))
        val key = idFor(server, id)
        val meta = Meta(title, server, id, "adult", size, "", 0.0)
        val request = DownloadRequest.Builder(key, Uri.parse(url))
            .setMimeType("video/mp4")
            .setCustomCacheKey(key)
            .setData(json.encodeToString(Meta.serializer(), meta).toByteArray())
            .build()
        manager(context)
        DownloadService.sendAddDownload(context, RecordingDownloadService::class.java, request, false)
        refresh()
        return T("Downloading from the server; you can start watching right away")
    }

    /**
     * Downloads a running recording from its start while it records (the server
     * follows the file and resumes with Range): watching from the device then
     * gives a buffer of everything recorded so far. Complete when it ends.
     */
    fun startLive(context: Context, state: AppState, recordingId: Long, title: String, channel: String, start: Double): String {
        val api = state.api ?: return T("Not signed in")
        val id = idFor(api.baseUrl, recordingId)
        val meta = Meta(title, api.baseUrl, recordingId, "live", null, channel, start)
        val request = DownloadRequest.Builder(id, Uri.parse(api.liveUrl(recordingId, fromStart = true)))
            .setMimeType("video/mp2t")
            .setCustomCacheKey("$id|live")
            .setData(json.encodeToString(Meta.serializer(), meta).toByteArray())
            .build()
        manager(context)
        DownloadService.sendAddDownload(context, RecordingDownloadService::class.java, request, false)
        refresh()
        return T("Downloading while it records; watch it from the start with a growing buffer")
    }

    fun filmIdFor(server: String, filmId: String) = "film|${server.trimEnd('/')}|$filmId"

    /** The download of film/episode [f] on the current server, if any. */
    fun ofFilm(state: AppState, f: uk.berrie.tv.data.Film): Info? {
        val server = state.api?.baseUrl ?: return null
        return _items.value[filmIdFor(server, f.id)]
    }

    /**
     * Downloads a film or an episode (with Range/resume, one at a time, Wi-Fi only by default): a
     * provider film through this server (/vod, the token as a header), a home film from srv01.
     * Refused when the device has less than the size + 500 MB free. Returns a message.
     */
    suspend fun startFilm(context: Context, state: AppState, f: uk.berrie.tv.data.Film, showId: String? = null): String {
        val api = state.api ?: return T("Not signed in")
        val src = state.orderedSources(f).firstOrNull() ?: return T("This film is not reachable from here")
        val size = kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val req = okhttp3.Request.Builder().url(src.url).head().apply { api.mediaHeaders(src.url).forEach { (k, v) -> header(k, v) } }.build()
                okHttp.newCall(req).execute().use { r -> r.header("Content-Length")?.toLongOrNull()?.takeIf { r.isSuccessful && it > 0 } }
            }.getOrNull()
        } ?: src.size
        if (!uk.berrie.tv.data.DownloadLogic.enoughSpace(freeBytes(), size))
            return T("Not enough space on this device: %s needed, %s free", size?.let { uk.berrie.tv.ui.common.Fmt.bytes(it) + " + 500 MB" } ?: "500 MB", uk.berrie.tv.ui.common.Fmt.bytes(freeBytes()))
        val id = filmIdFor(api.baseUrl, f.id)
        val meta = Meta(f.title, api.baseUrl, 0, src.where, size, f.group, System.currentTimeMillis() / 1000.0, kind = "film",
            film = json.encodeToString(uk.berrie.tv.data.Film.serializer(), f), showId = showId)
        val request = DownloadRequest.Builder(id, Uri.parse(src.url))
            .setCustomCacheKey(id)
            .setData(json.encodeToString(Meta.serializer(), meta).toByteArray())
            .build()
        manager(context)
        DownloadService.sendAddDownload(context, RecordingDownloadService::class.java, request, false)
        refresh()
        val wifi = state.settings.value.downloadWifiOnly && state.isMetered()
        return if (wifi) T("Download waits for Wi-Fi (setting: download only on Wi-Fi)") else T("Downloading “%s”; see More → Downloads", f.title)
    }

    fun ofId(state: AppState, recordingId: Long): Info? = state.api?.baseUrl?.let { _items.value[idFor(it, recordingId)] }

    fun remove(context: Context, id: String) {
        manager(context)
        DownloadService.sendRemoveDownload(context, RecordingDownloadService::class.java, id, false)
        refresh()
    }

    /** Data source for playing a (partly) downloaded recording: the device first, the network for the rest. */
    fun dataSourceFactory(): DataSource.Factory = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(http)
        .setCacheWriteDataSinkFactory(null)          // the downloader writes; the player only reads

    fun request(id: String): DownloadRequest? = managerInstance?.downloadIndex?.getDownload(id)?.request
}

/** A data source that starts [offset] bytes into the file: jump points on a downloaded recording. */
@OptIn(UnstableApi::class)
class OffsetDataSource(private val upstream: DataSource, private val offset: Long) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun open(dataSpec: DataSpec): Long = upstream.open(dataSpec.subrange(offset))
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()

    class Factory(private val upstream: DataSource.Factory, private val offset: Long) : DataSource.Factory {
        override fun createDataSource(): DataSource = OffsetDataSource(upstream.createDataSource(), offset)
    }
}

/** Runs the downloads in the background with a progress notification. */
@OptIn(UnstableApi::class)
class RecordingDownloadService : DownloadService(
    Downloads.NOTIFICATION_ID, 1000L, "downloads", R.string.downloads_channel, R.string.downloads_channel_description,
) {
    private val helper by lazy { DownloadNotificationHelper(this, "downloads") }

    override fun getDownloadManager(): DownloadManager = Downloads.manager(this)

    override fun getScheduler(): Scheduler = PlatformScheduler(this, 8801)

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val title = downloads.firstOrNull()?.let { Downloads.meta(it)?.title }
        return helper.buildProgressNotification(this, R.drawable.ic_notify,
            Notify.open(this, "tvproxy://recordings", Downloads.NOTIFICATION_ID),
            title?.let { T("Downloading %s", it) }
, downloads, notMetRequirements)
    }

    /** Android 15 limits data-sync services to 6 h a day: pause, the app resumes them later. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.manager(this).pauseDownloads()
        stopSelf()
    }
}
