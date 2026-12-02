package uk.berrie.tv.notify

import uk.berrie.tv.data.T
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uk.berrie.tv.appState
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.phone.PhoneActivity

/** Quick Settings tile (X2): "Stream free" / "Recording PSV – AZ until 22:05"; tap opens the app. */
class StreamTile : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val state = appState
        show(state.status.value, stale = true)
        job?.cancel()
        job = scope.launch {
            withTimeoutOrNull(10_000) { state.session.first { it !is SessionState.Loading } }
            if (state.session.value !is SessionState.SignedIn) { label("Berrie TV", T("Not signed in"), Tile.STATE_UNAVAILABLE); return@launch }
            state.refreshStatus()
            show(state.status.value, stale = false)
        }
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(s: StreamStatus, stale: Boolean) {
        if (stale && s.at == 0.0) { label("Berrie TV", "…", Tile.STATE_INACTIVE); return }
        when {
            s.state == "recording" -> label(T("● Recording"), s.recording?.let { T("%s until %s", it.title, Fmt.time(it.end)) } ?: T("Stream in use"), Tile.STATE_ACTIVE)
            s.state == "watching" -> label(T("Watching"), s.streams.firstOrNull { it.kind == "viewer" }?.channel ?: T("Stream in use"), Tile.STATE_ACTIVE)
            else -> label(T("Stream free"), s.nextRecording?.let { T("Next: ") + it.title + " " + Fmt.dayTime(it.start) } ?: T("Nothing planned"), Tile.STATE_INACTIVE)
        }
    }

    private fun label(title: String, sub: String, tileState: Int) {
        val t = qsTile ?: return
        t.label = title
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = sub
        t.contentDescription = "$title, $sub"
        t.state = tileState
        t.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tvproxy://upcoming"), this, PhoneActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, intent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
