package uk.berrie.tv.notify

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import uk.berrie.tv.R
import uk.berrie.tv.appState
import uk.berrie.tv.data.Reminder
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.json
import uk.berrie.tv.ui.common.Fmt
import uk.berrie.tv.ui.phone.PhoneActivity
import java.util.concurrent.TimeUnit

/**
 * Notifications without Google services (§12 of the design document): a
 * WorkManager check every 15 minutes, local reminders with AlarmManager, and
 * action buttons handled by [ActionReceiver]. Texts never contain scores.
 */
object Notify {
    const val CH_RECORDINGS = "recordings"
    const val CH_STREAM = "stream"
    const val CH_REMINDERS = "reminders"
    const val CH_SYSTEM = "system"

    /** A recording this close while someone watches: ask "who gets the stream?" (#4). */
    const val STREAM_WARNING_S = 20 * 60

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_RECORDINGS, "Recordings", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Recording started, finished, failed or in conflict" },
            NotificationChannel(CH_STREAM, "Who gets the stream", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "A recording is about to take the stream you are watching" },
            NotificationChannel(CH_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "A programme you asked to be reminded of starts soon" },
            NotificationChannel(CH_SYSTEM, "Server", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Disk space and server problems (owner)" },
        ))
    }

    fun allowed(ctx: Context): Boolean =
        NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** Opens the app at [uri] (tvproxy://play/..., tvproxy://upcoming); the app waits for its data, then plays. */
    fun open(ctx: Context, uri: String, code: Int): PendingIntent =
        PendingIntent.getActivity(ctx, code, Intent(Intent.ACTION_VIEW, Uri.parse(uri), ctx, PhoneActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun post(
        ctx: Context, id: Int, channel: String, title: String, text: String, tap: PendingIntent?,
        actions: List<Pair<String, PendingIntent>> = emptyList(),
    ) {
        if (!allowed(ctx)) return
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(tap)
            .setCategory(if (channel == CH_REMINDERS) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
        actions.forEach { (label, pi) -> n.addAction(0, label, pi) }
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(id, n.build())
    }

    fun cancel(ctx: Context, id: Int) = NotificationManagerCompat.from(ctx).cancel(id)

    /** Every 15 minutes while there is a network (phones only). */
    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<StatusWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("status-check", ExistingPeriodicWorkPolicy.KEEP, req)
    }
}

/** What the background check has already told the user about. */
@Serializable
data class Seen(
    val started: Boolean = false,
    val library: Set<Long> = emptySet(),
    val recording: Long? = null,
    val streamWarned: Set<Long> = emptySet(),
    val conflicts: Set<String> = emptySet(),
    val diskLow: Boolean = false,
)

/** The 15-minute check: compares the server's state with what was seen last time. */
class StatusWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val state = ctx.appState
        // a cold start restores the session first
        val session = withTimeoutOrNull(20_000) { state.session.first { it !is SessionState.Loading } }
        if (session !is SessionState.SignedIn) return Result.success()
        val api = state.api ?: return Result.success()
        val settings = state.settings.value
        if (!Notify.allowed(ctx)) return Result.success()
        val isManager = session.me.account.isManager
        return try {
            val status = api.status()
            val upcoming = api.upcoming(all = isManager).items
            val library = api.library().items
            val before = runCatching { json.decodeFromString<Seen>(state.sessions.notifyState()) }.getOrDefault(Seen())
            val now = Fmt.now()
            var after = before.copy(library = library.map { it.id }.toSet())

            if (before.started) {
                if (settings.notifyRecordings) {
                    // recording started
                    val rec = status.recording?.takeIf { status.state == "recording" }
                    if (rec != null && rec.id != before.recording) {
                        Notify.post(ctx, 1000 + (rec.id % 1000).toInt(), Notify.CH_RECORDINGS, "● Recording: ${rec.title}",
                            listOfNotNull(rec.channel, "until ${Fmt.time(rec.end)}").joinToString(" · "),
                            Notify.open(ctx, "tvproxy://upcoming", 1),
                            listOf("Watch live" to Notify.open(ctx, "tvproxy://play/reclive?id=${rec.id}&title=${Uri.encode(rec.title)}", 2000 + (rec.id % 1000).toInt())))
                    }
                    // finished (new in the library); no scores, only length and jump points
                    library.filter { it.id !in before.library }.take(3).forEach { r ->
                        val partial = "partial" in r.badges || "failed" in r.badges
                        Notify.post(ctx, 3000 + (r.id % 1000).toInt(), Notify.CH_RECORDINGS,
                            (if (partial) "Partly recorded: " else "Recorded: ") + r.title,
                            listOf(r.channel, Fmt.duration(r.durationS), r.markers.joinToString(" ") { "▶ ${it.label}" })
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            Notify.open(ctx, "tvproxy://play/recording?id=${r.id}", 3000 + (r.id % 1000).toInt()))
                    }
                    // new conflicts in the next two days
                    upcoming.filter { it.state == "conflict" && (it.start ?: 0.0) in now..(now + 2 * 86400) }.forEach { u ->
                        val key = "${u.title}|${u.start?.toLong()}"
                        if (key !in before.conflicts) Notify.post(ctx, 4000 + (key.hashCode() and 0xfff), Notify.CH_RECORDINGS,
                            "Not recorded: ${u.title}", "${Fmt.range(u.start, u.end)} · ${u.note.ifBlank { "another recording has the stream" }}",
                            Notify.open(ctx, "tvproxy://upcoming", 4))
                    }
                }
                // #4: someone is watching and a recording will take the stream soon
                val next = status.nextRecording
                val watching = status.streams.any { it.kind == "viewer" }
                if (settings.notifyStream && next != null && watching && status.state != "recording" &&
                    next.start - now in 0.0..Notify.STREAM_WARNING_S.toDouble() && next.id !in before.streamWarned) {
                    val item = upcoming.firstOrNull { it.id == next.id }
                    val viewer = status.streams.first { it.kind == "viewer" }
                    val actions = mutableListOf<Pair<String, PendingIntent>>()
                    if (item?.canCancel == true) actions += "Keep watching" to ActionReceiver.cancelRecording(ctx, next.id, next.title)
                    actions += "Let it record" to ActionReceiver.dismiss(ctx, ActionReceiver.streamId(next.id))
                    Notify.post(ctx, ActionReceiver.streamId(next.id), Notify.CH_STREAM,
                        "${next.title} wants the stream at ${Fmt.time(next.start)}",
                        "${viewer.channel} is being watched${viewer.client.takeIf { it.isNotBlank() }?.let { " on $it" } ?: ""}. " +
                            "Keep watching cancels this recording; Let it record stops the viewer at ${Fmt.time(next.start)}.",
                        Notify.open(ctx, "tvproxy://upcoming", 5), actions)
                    after = after.copy(streamWarned = (before.streamWarned + next.id).toList().takeLast(20).toSet())
                }
                // owner: no room for recordings
                val low = (status.disk?.recordingSpaceAvailable ?: 1) <= 0
                if (isManager && settings.notifySystem && low && !before.diskLow) {
                    Notify.post(ctx, 9000, Notify.CH_SYSTEM, "No space for new recordings",
                        "Free on the server: ${Fmt.bytes(status.disk?.freeBytes)}. Delete recordings or wait for the cleanup.",
                        Notify.open(ctx, "tvproxy://recordings", 9))
                }
                after = after.copy(diskLow = low)
            }
            after = after.copy(
                started = true,
                recording = status.recording?.takeIf { status.state == "recording" }?.id,
                conflicts = upcoming.filter { it.state == "conflict" }.map { "${it.title}|${it.start?.toLong()}" }.toSet(),
            )
            state.sessions.setNotifyState(json.encodeToString(Seen.serializer(), after))
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

/** Notification buttons: "Keep watching" (cancel the recording) and dismiss. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val nid = intent.getIntExtra(EXTRA_NOTIFICATION, 0)
        when (intent.action) {
            ACTION_DISMISS -> Notify.cancel(ctx, nid)
            ACTION_CANCEL -> {
                val id = intent.getLongExtra(EXTRA_ID, -1)
                val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    val state = ctx.appState
                    withTimeoutOrNull(15_000) { state.session.first { it !is SessionState.Loading } }
                    val msg = runCatching { state.api!!.cancel(id); "Cancelled “$title”; you keep the stream. Auto-record will not add it again." }
                        .getOrElse { "Could not cancel “$title”: ${it.message}" }
                    Notify.post(ctx, nid, Notify.CH_STREAM, "Keep watching", msg, Notify.open(ctx, "tvproxy://upcoming", 6))
                    pending.finish()
                }
            }
        }
    }

    companion object {
        private const val ACTION_CANCEL = "uk.berrie.tv.CANCEL_RECORDING"
        private const val ACTION_DISMISS = "uk.berrie.tv.DISMISS"
        private const val EXTRA_ID = "id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_NOTIFICATION = "notification"

        fun streamId(recordingId: Long) = 5000 + (recordingId % 1000).toInt()

        fun cancelRecording(ctx: Context, id: Long, title: String): PendingIntent =
            PendingIntent.getBroadcast(ctx, streamId(id), Intent(ctx, ActionReceiver::class.java).setAction(ACTION_CANCEL)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_NOTIFICATION, streamId(id)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun dismiss(ctx: Context, notification: Int): PendingIntent =
            PendingIntent.getBroadcast(ctx, notification + 100_000, Intent(ctx, ActionReceiver::class.java).setAction(ACTION_DISMISS)
                .putExtra(EXTRA_NOTIFICATION, notification), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** "Remind me" (G5): a local alarm 5 minutes before the programme. */
object Reminders {
    const val LEAD_S = 5 * 60

    private fun pending(ctx: Context, r: Reminder, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(ctx, (r.programmeId % 100_000).toInt(),
            Intent(ctx, ReminderReceiver::class.java).putExtra("programme", r.programmeId), flags or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(ctx: Context, r: Reminder) {
        val at = ((r.start - LEAD_S) * 1000).toLong()
        if (at < System.currentTimeMillis() - 60_000) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx, r, PendingIntent.FLAG_UPDATE_CURRENT)!!)
    }

    fun unschedule(ctx: Context, r: Reminder) {
        pending(ctx, r, PendingIntent.FLAG_NO_CREATE)?.let { ctx.getSystemService(AlarmManager::class.java).cancel(it) }
    }

    /** After a reboot or app update the alarms are gone: set them again. */
    suspend fun rescheduleAll(ctx: Context) {
        val store = ctx.appState.sessions
        val now = Fmt.now()
        val list = store.reminders.first()
        val keep = list.filter { it.start > now - 600 }
        if (keep.size != list.size) store.setReminders(keep)
        keep.forEach { schedule(ctx, it) }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("programme", -1)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val store = ctx.appState.sessions
            val list = store.reminders.first()
            list.firstOrNull { it.programmeId == id }?.let { r ->
                val code = 6000 + (r.programmeId % 1000).toInt()
                Notify.post(ctx, code, Notify.CH_REMINDERS, "${r.title} starts at ${Fmt.time(r.start)}", r.channel,
                    Notify.open(ctx, "tvproxy://play/live?key=${Uri.encode(r.channelKey)}", code),
                    listOf("Watch" to Notify.open(ctx, "tvproxy://play/live?key=${Uri.encode(r.channelKey)}", code + 1)))
                store.setReminders(list - r)
            }
            pending.finish()
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { runCatching { Reminders.rescheduleAll(ctx) }; pending.finish() }
    }
}
