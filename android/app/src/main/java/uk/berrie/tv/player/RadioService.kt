package uk.berrie.tv.player

import uk.berrie.tv.data.T
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import uk.berrie.tv.ui.phone.PhoneActivity

/**
 * Keeps the radio playing with the screen off or the app in the background (phone): a media
 * session on [RadioPlayer]'s player (play/pause pause into the relay's buffer: [RadioPlayer.sessionPlayer]), so media3 shows the media notification (play/pause and
 * a stop button) and keeps the service in the foreground while it plays.
 *
 * Ears only (§8, phone): the same service carries the video player's sound while the screen is
 * off ([startEars]); the session then follows that player and Stop ends it.
 */
@OptIn(UnstableApi::class)
class RadioService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, PhoneActivity::class.java).setData(Uri.parse("tvproxy://radio"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName(T("Stop")).setSessionCommand(STOP).build()
        instance = this
        session = MediaSession.Builder(this, ears?.let { titled(it) } ?: RadioPlayer.sessionPlayer(this))
            .setId("berrie-radio")
            .setSessionActivity(open)
            .setCustomLayout(listOf(stop))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(STOP).build())
                        .build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                             customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == STOP.customAction) {
                        val stopEars = earsStop
                        if (ears != null && stopEars != null) stopEars() else RadioPlayer.stop(this@RadioService)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
            // the notification follows the player without a controller of the app's own
            .also { addSession(it) }
        if (ears != null) useEars()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val r = super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_EARS -> useEars()
            ACTION_RADIO -> useRadio()  // RadioPlayer.play: the radio takes over (ears only ends)
        }
        return r
    }

    private fun titled(p: Player): Player = object : ForwardingPlayer(p) {
        override fun getMediaMetadata(): MediaMetadata =
            MediaMetadata.Builder().setTitle(earsTitle().ifBlank { "Berrie TV" }).setArtist(T("Ears only") + " · Berrie TV").build()
    }

    private fun useEars() {
        val p = ears ?: return
        val s = session ?: return
        runCatching { s.player = titled(p) }
        earsOpen?.let { runCatching { s.setSessionActivity(it) } }
    }

    private fun useRadio() {
        val s = session ?: return
        if (ears != null) earsStop?.invoke()
        if (s.player !== RadioPlayer.sessionPlayer(this)) runCatching { s.player = RadioPlayer.sessionPlayer(this) }
        runCatching { s.setSessionActivity(radioOpen()) }
    }

    private fun radioOpen() = PendingIntent.getActivity(this, 0,
        Intent(this, PhoneActivity::class.java).setData(Uri.parse("tvproxy://radio"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        if (instance === this) instance = null
        session?.release(); session = null
        super.onDestroy()
    }

    companion object {
        private val STOP = SessionCommand("uk.berrie.tv.RADIO_STOP", Bundle.EMPTY)
        private const val ACTION_EARS = "uk.berrie.tv.EARS_ONLY"
        const val ACTION_RADIO = "uk.berrie.tv.RADIO"
        private var instance: RadioService? = null
        private var ears: Player? = null
        private var earsStop: (() -> Unit)? = null
        private var earsTitle: () -> String = { "" }
        private var earsOpen: PendingIntent? = null

        /**
         * Ears only: [player] (the video player) keeps playing in the background with a media notification
         * titled [title]; [open] brings the player back; [onStop] runs for the notification's Stop (and when the
         * radio starts). Called again when the player is replaced.
         */
        fun startEars(ctx: android.content.Context, player: Player, title: () -> String, open: PendingIntent, onStop: () -> Unit) {
            ears = player; earsTitle = title; earsOpen = open; earsStop = onStop
            runCatching { ctx.startService(Intent(ctx, RadioService::class.java).setAction(ACTION_EARS)) }
        }

        /** Ears only ends: the service goes unless the radio still plays. */
        fun stopEars(ctx: android.content.Context) {
            if (ears == null) return
            ears = null; earsStop = null; earsOpen = null; earsTitle = { "" }
            val radioOn = RadioPlayer.station.value != null
            if (radioOn) instance?.useRadio()
            else runCatching { ctx.stopService(Intent(ctx, RadioService::class.java)) }
        }
    }
}
