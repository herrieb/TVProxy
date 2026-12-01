package uk.berrie.tv.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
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
 * session on [RadioPlayer]'s player, so media3 shows the media notification (play/pause and
 * a stop button) and keeps the service in the foreground while it plays.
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
        val stop = CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName("Stop").setSessionCommand(STOP).build()
        session = MediaSession.Builder(this, RadioPlayer.player(this))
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
                    if (customCommand.customAction == STOP.customAction) RadioPlayer.stop(this@RadioService)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
            // the notification follows the player without a controller of the app's own
            .also { addSession(it) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.release(); session = null
        super.onDestroy()
    }

    companion object {
        private val STOP = SessionCommand("uk.berrie.tv.RADIO_STOP", Bundle.EMPTY)
    }
}
