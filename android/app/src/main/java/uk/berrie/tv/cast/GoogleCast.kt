package uk.berrie.tv.cast

import uk.berrie.tv.data.T
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.cast.framework.media.widget.ExpandedControllerActivity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.berrie.tv.data.ApiException
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.GoogleCastAnswer
import uk.berrie.tv.data.GoogleCastLogic

/** The Cast SDK's options: the Default Media Receiver, the media notification and the expanded controller. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val expanded = ExpandedControllerActivity::class.java.name
        val notification = NotificationOptions.Builder().setTargetActivityClassName(expanded).build()
        val media = CastMediaOptions.Builder().setNotificationOptions(notification).setExpandedControllerActivityClassName(expanded).build()
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(media)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * §12 Google Cast from the phone (Nest Hub, Chromecast, Nest speakers). Only on phones with Google Play
 * services ([available]); without them the Cast button is hidden and nothing here runs.
 *
 * Picking a device ([CastPicker]) selects its media route; the Cast SDK connects; then [cast] asks the
 * server for a signed https url (`POST /cast/google`) and loads it into the receiver. The phone's own player
 * stops ([onCast]) once the receiver has it.
 */
object GoogleCast {
    private var ctx: CastContext? = null
    private var checked = false

    /** What the Cast device plays now (null: no session). */
    data class Now(val device: String, val title: String = "", val playing: Boolean = false, val loading: Boolean = false)
    private val _now = MutableStateFlow<Now?>(null)
    val now = _now.asStateFlow()

    /** Waiting for the session to connect: what to cast then. */
    private class Pending(val app: AppState, val item: CastItem, val positionS: Double, val onCast: () -> Unit)
    private var pending: Pending? = null
    private var appCtx: Context? = null

    /** The Cast context, or null (Android TV, no Google Play services, or the SDK fails). Main thread. */
    fun context(c: Context): CastContext? {
        if (checked) return ctx
        checked = true
        if (AppState.isTv(c)) return null
        appCtx = c.applicationContext
        ctx = runCatching {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) != ConnectionResult.SUCCESS) return@runCatching null
            @Suppress("DEPRECATION")
            CastContext.getSharedInstance(c.applicationContext).also { cc ->
                cc.sessionManager.addSessionManagerListener(listener, CastSession::class.java)
                cc.sessionManager.currentCastSession?.let { attach(it) }
            }
        }.getOrNull()
        return ctx
    }

    fun available(c: Context): Boolean = context(c) != null

    fun session(): CastSession? = runCatching { ctx?.sessionManager?.currentCastSession }.getOrNull()?.takeIf { it.isConnected }

    /** The media router and what it can find (Cast devices for the Default Media Receiver). */
    fun router(c: Context): MediaRouter = MediaRouter.getInstance(c.applicationContext)
    fun selector() = ctx?.mergedSelector

    /** [item] (at [positionS]) to the connected device now, or to [route] once it is connected. */
    fun castTo(c: Context, route: MediaRouter.RouteInfo?, app: AppState, item: CastItem, positionS: Double, onCast: () -> Unit) {
        context(c) ?: return
        val s = session()
        if (route == null || (s != null && route.isSelected)) {
            if (s != null) load(s, app, item, positionS, onCast)
            return
        }
        pending = Pending(app, item, positionS, onCast)
        _now.value = Now(route.name, loading = true)
        router(c).selectRoute(route)
    }

    fun disconnect() { runCatching { ctx?.sessionManager?.endCurrentSession(true) }; pending = null }

    fun togglePlay() { session()?.remoteMediaClient?.togglePlayback() }

    /** The Cast SDK's full-screen remote (play/pause, seek, volume, stop). */
    fun openController(c: Context) {
        runCatching { c.startActivity(Intent(c, ExpandedControllerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun say(msg: String) { appCtx?.let { Toast.makeText(it, msg, Toast.LENGTH_LONG).show() } }

    private fun load(s: CastSession, app: AppState, item: CastItem, positionS: Double, onCast: () -> Unit) {
        val client = s.remoteMediaClient ?: return say(T("The Cast device is not ready"))
        _now.value = Now(s.castDevice?.friendlyName ?: T("Cast device"), loading = true)
        app.launch {
            val r = app.attempt { it.castGoogle(GoogleCastLogic.request(item, positionS)) }
            val a = r.getOrElse { e ->
                val ae = e as? ApiException
                say(GoogleCastLogic.error(ae?.code, e.message))
                refresh()
                return@launch
            }
            runCatching {
                client.load(MediaLoadRequestData.Builder().setMediaInfo(info(a)).setAutoplay(true)
                    .setCurrentTime((GoogleCastLogic.startAt(a, positionS) * 1000).toLong()).build())
                    .setResultCallback { res ->
                        if (res.status.isSuccess) { onCast(); openController(appCtx ?: return@setResultCallback) }
                        else say(T("The Cast device could not play it (%s)", res.status.statusCode))
                        refresh()
                    }
            }.onFailure { say(T("Could not cast: %s", it.message ?: "")); refresh() }
        }
    }

    private fun info(a: GoogleCastAnswer): MediaInfo {
        val meta = MediaMetadata(if (GoogleCastLogic.audio(a)) MediaMetadata.MEDIA_TYPE_MUSIC_TRACK else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, a.title)
            if (a.subtitle.isNotBlank()) putString(MediaMetadata.KEY_SUBTITLE, a.subtitle)
            if (a.image.startsWith("http")) addImage(WebImage(Uri.parse(a.image)))
        }
        return MediaInfo.Builder(a.url)
            .setContentType(a.contentType.ifBlank { "application/x-mpegURL" })
            .setStreamType(if (GoogleCastLogic.live(a)) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setMetadata(meta)
            .apply {
                // the Pi's HLS has MPEG-TS segments
                if (GoogleCastLogic.hls(a)) {
                    if (GoogleCastLogic.audio(a)) setHlsSegmentFormat(HlsSegmentFormat.TS)
                    else setHlsVideoSegmentFormat(HlsVideoSegmentFormat.MPEG2_TS)
                }
            }
            .build()
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = refresh()
        override fun onMetadataUpdated() = refresh()
    }

    private fun attach(s: CastSession) {
        runCatching { s.remoteMediaClient?.registerCallback(mediaCallback) }
        refresh()
    }

    private fun refresh() {
        val s = session() ?: run { _now.value = null; return }
        val c = s.remoteMediaClient
        val title = c?.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE) ?: ""
        val state = c?.playerState ?: MediaStatus.PLAYER_STATE_UNKNOWN
        _now.value = Now(s.castDevice?.friendlyName ?: T("Cast device"), title,
            playing = state == MediaStatus.PLAYER_STATE_PLAYING || state == MediaStatus.PLAYER_STATE_BUFFERING,
            loading = state == MediaStatus.PLAYER_STATE_LOADING || state == MediaStatus.PLAYER_STATE_BUFFERING)
    }

    private val listener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attach(session)
            pending?.let { p -> pending = null; load(session, p.app, p.item, p.positionS, p.onCast) }
        }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            attach(session)
            pending?.let { p -> pending = null; load(session, p.app, p.item, p.positionS, p.onCast) }
        }
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            pending = null; _now.value = null
            say(T("Could not connect to the Cast device"))
        }
        override fun onSessionEnded(session: CastSession, error: Int) { pending = null; _now.value = null }
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) { _now.value = null }
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }
}
