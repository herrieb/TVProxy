package uk.berrie.tv.remote

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import uk.berrie.tv.data.RemoteCommand
import uk.berrie.tv.data.RemoteLogic
import uk.berrie.tv.ui.tv.TvActivity
import java.lang.ref.WeakReference

/** What a key of the phone's remote does on Android TV. */
sealed interface RemoteAction {
    /** Pressed as this key code in the activity on screen (the same focus handling as the real remote). */
    data class Key(val code: Int) : RemoteAction
    /** The volume of the box: AudioManager.ADJUST_RAISE / ADJUST_LOWER / ADJUST_TOGGLE_MUTE. */
    data class Volume(val direction: Int) : RemoteAction
    /** The app's home screen (Today); an app cannot press the system's Home. */
    data object Home : RemoteAction
}

object RemoteKeys {
    /** The server's key name as an Android key (null: a key this app does not know). */
    fun action(key: String): RemoteAction? = when (key) {
        "up" -> RemoteAction.Key(KeyEvent.KEYCODE_DPAD_UP)
        "down" -> RemoteAction.Key(KeyEvent.KEYCODE_DPAD_DOWN)
        "left" -> RemoteAction.Key(KeyEvent.KEYCODE_DPAD_LEFT)
        "right" -> RemoteAction.Key(KeyEvent.KEYCODE_DPAD_RIGHT)
        "ok" -> RemoteAction.Key(KeyEvent.KEYCODE_DPAD_CENTER)
        "back" -> RemoteAction.Key(KeyEvent.KEYCODE_BACK)
        "home" -> RemoteAction.Home
        "play_pause" -> RemoteAction.Key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        "stop" -> RemoteAction.Key(KeyEvent.KEYCODE_MEDIA_STOP)
        "rewind" -> RemoteAction.Key(KeyEvent.KEYCODE_MEDIA_REWIND)
        "forward" -> RemoteAction.Key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        "ch_up" -> RemoteAction.Key(KeyEvent.KEYCODE_CHANNEL_UP)
        "ch_down" -> RemoteAction.Key(KeyEvent.KEYCODE_CHANNEL_DOWN)
        "vol_up" -> RemoteAction.Volume(AudioManager.ADJUST_RAISE)
        "vol_down" -> RemoteAction.Volume(AudioManager.ADJUST_LOWER)
        "mute" -> RemoteAction.Volume(AudioManager.ADJUST_TOGGLE_MUTE)
        "info" -> RemoteAction.Key(KeyEvent.KEYCODE_INFO)
        "guide" -> RemoteAction.Key(KeyEvent.KEYCODE_GUIDE)
        "red" -> RemoteAction.Key(KeyEvent.KEYCODE_PROG_RED)
        "green" -> RemoteAction.Key(KeyEvent.KEYCODE_PROG_GREEN)
        "yellow" -> RemoteAction.Key(KeyEvent.KEYCODE_PROG_YELLOW)
        "blue" -> RemoteAction.Key(KeyEvent.KEYCODE_PROG_BLUE)
        else -> key.singleOrNull()?.takeIf { it in '0'..'9' }?.let { RemoteAction.Key(KeyEvent.KEYCODE_0 + (it - '0')) }
    }
}

/**
 * Android TV as the target of a phone's remote (docs/API_DEC12.md E). The keys go to the activity on screen as
 * real key presses (through the input pipeline, so focus moves as with the box's own remote); the text goes to
 * the TV's Search ([text]), which opens with it.
 */
object RemoteTarget {
    private var current: WeakReference<Activity>? = null
    /** Text from the phone: the TV's Search shows it (and searches) and sets it back to null. */
    val text = MutableStateFlow<String?>(null)
    /** "home" from the phone: the TV's main screen goes to Today (a counter, every press counts). */
    val home = MutableStateFlow(0)

    /** Keeps the activity on screen (registered in TvApp). */
    val tracker = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { current = WeakReference(a) }
        override fun onActivityDestroyed(a: Activity) { if (current?.get() === a) current = null }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    }

    /** One command: the keys in order, ~80 ms apart, then the text. */
    suspend fun run(ctx: Context, cmd: RemoteCommand) {
        for (k in cmd.keys) {
            when (val a = RemoteKeys.action(k)) {
                is RemoteAction.Key -> press(a.code)
                is RemoteAction.Volume -> runCatching {
                    (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                        .adjustStreamVolume(AudioManager.STREAM_MUSIC, a.direction, AudioManager.FLAG_SHOW_UI)
                }
                RemoteAction.Home -> { home.value++; openTv(ctx) }
                null -> {}
            }
            delay(RemoteLogic.KEY_GAP_MS)
        }
        cmd.text?.let { t ->
            text.value = t
            if (current?.get() !is TvActivity) openTv(ctx)
        }
    }

    private fun openTv(ctx: Context) {
        val a = current?.get()
        if (a is TvActivity) return
        ctx.startActivity(Intent(ctx, TvActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /**
     * A key press as the box's remote makes it: through the input pipeline (Instrumentation, off the main thread),
     * so the focus moves and text fields get it as from a real remote. When that is refused (another app's window
     * is on top), the activity on screen gets the key directly.
     */
    private suspend fun press(code: Int) {
        val ok = withContext(Dispatchers.IO) { runCatching { Instrumentation().sendKeyDownUpSync(code) }.isSuccess }
        if (ok) return
        val a = current?.get() ?: return
        val now = SystemClock.uptimeMillis()
        fun ev(action: Int) = KeyEvent(now, SystemClock.uptimeMillis(), action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD)
        if (code == KeyEvent.KEYCODE_BACK && a is ComponentActivity) { a.onBackPressedDispatcher.onBackPressed(); return }
        a.dispatchKeyEvent(ev(KeyEvent.ACTION_DOWN))
        a.dispatchKeyEvent(ev(KeyEvent.ACTION_UP))
    }
}
