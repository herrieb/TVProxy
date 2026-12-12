package uk.berrie.tv.notify

import uk.berrie.tv.data.T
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
import uk.berrie.tv.data.ServerWatch
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.Upcoming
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
    const val CH_UPDATES = "updates"
    const val CH_GOALS = "goals"
    const val CH_SERVER = "server_status"


    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_RECORDINGS, T("Recordings"), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = T("Recording started, finished, failed or in conflict") },
            NotificationChannel(CH_STREAM, T("Who gets the stream"), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = T("A recording is about to take the stream you are watching") },
            NotificationChannel(CH_REMINDERS, T("Reminders"), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = T("A programme you asked to be reminded of starts soon") },
            NotificationChannel(CH_SYSTEM, T("Server"), NotificationManager.IMPORTANCE_LOW)
                .apply { description = T("Disk space and server problems (owner)") },
            NotificationChannel(CH_UPDATES, T("Updates"), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = T("A newer version of Berrie TV is available.") },
            NotificationChannel(CH_GOALS, T("Goals"), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = T("Goals in the matches of your teams (Sport → Goal alerts)") },
            NotificationChannel(CH_SERVER, T("Server status"), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = T("When the Berrie server cannot be reached, and when it is back") },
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

    /** Opens the app at [uri] in the interface of this device: the TV one on a TV box, else the phone one. */
    fun openApp(ctx: Context, uri: String, code: Int): PendingIntent {
        if (!uk.berrie.tv.data.AppState.isTv(ctx)) return open(ctx, uri, code)
        return PendingIntent.getActivity(ctx, code, Intent(Intent.ACTION_VIEW, Uri.parse(uri), ctx, uk.berrie.tv.ui.tv.TvActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** The update check in the background (phone and TV): every 3 hours while there is a network. */
    fun scheduleUpdates(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(3, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("update-check", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Every 15 minutes while there is a network (phones only). */
    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<StatusWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("status-check", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Android TV: only the server check (the phones do it in [StatusWorker]), every 15 minutes. */
    fun scheduleServerWatch(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<ServerWatchWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("server-watch", ExistingPeriodicWorkPolicy.KEEP, req)
    }
}

/**
 * "Berrie server is not reachable since HH:MM" / "Berrie server is back (down for N min)": the state machine is
 * [uk.berrie.tv.data.ServerWatch] (shared with the desktop app); the state is kept per device.
 */
object ServerAlerts {
    private const val PREFS = "server_watch"
    private const val KEY = "state"
    const val NOTIFICATION = 9600

    /** The phone has a network that reaches the internet (Android's own check). */
    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** One check: returns the probe result (DOWN: the caller skips its other requests). */
    fun check(ctx: Context, baseUrl: String, enabled: Boolean): ServerWatch.Probe {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val probe = when {
            !online(ctx) -> ServerWatch.Probe.OFFLINE
            ServerWatch.reachable(baseUrl) -> ServerWatch.Probe.UP
            !online(ctx) -> ServerWatch.Probe.OFFLINE          // the network went away during the check
            else -> ServerWatch.Probe.DOWN
        }
        if (!enabled) { prefs.edit().remove(KEY).apply(); return probe }
        val before = runCatching { json.decodeFromString(ServerWatch.State.serializer(), prefs.getString(KEY, null) ?: "{}") }.getOrDefault(ServerWatch.State())
        val (after, event) = ServerWatch.step(before, probe, Fmt.now())
        prefs.edit().putString(KEY, json.encodeToString(ServerWatch.State.serializer(), after)).apply()
        when (event) {
            is ServerWatch.Event.Down -> Notify.post(ctx, NOTIFICATION, Notify.CH_SERVER, ServerWatch.downTitle(),
                ServerWatch.downText(Fmt.time(event.since)), Notify.openApp(ctx, "tvproxy://today", NOTIFICATION))
            is ServerWatch.Event.Back -> Notify.post(ctx, NOTIFICATION, Notify.CH_SERVER, ServerWatch.backTitle(),
                ServerWatch.backText(event.minutes), Notify.openApp(ctx, "tvproxy://today", NOTIFICATION))
            null -> {}
        }
        return probe
    }
}

/** Android TV: the server check alone. */
class ServerWatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val state = applicationContext.appState
        val session = withTimeoutOrNull(20_000) { state.session.first { it !is SessionState.Loading } }
        if (session !is SessionState.SignedIn) return Result.success()
        val api = state.api ?: return Result.success()
        kotlinx.coroutines.withContext(Dispatchers.IO) { ServerAlerts.check(applicationContext, api.baseUrl, state.settings.value.notifyServer) }
        return Result.success()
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
    /** The server time of the last goal check in the background (null: the next check only takes the time). */
    val goalsSince: Double? = null,
    val goalsShown: Set<Long> = emptySet(),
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
        // the server itself first: when it is down, the rest waits for the next check (no retries)
        val probe = kotlinx.coroutines.withContext(Dispatchers.IO) { ServerAlerts.check(ctx, api.baseUrl, settings.notifyServer) }
        if (probe == uk.berrie.tv.data.ServerWatch.Probe.DOWN) return Result.success()
        return try {
            val status = api.status()
            val upcoming = api.upcoming(all = isManager).items
            RecordingAlarms.sync(ctx, upcoming, settings.notifyStream)
            val library = api.library().items
            val before = runCatching { json.decodeFromString<Seen>(state.sessions.notifyState()) }.getOrDefault(Seen())
            val now = Fmt.now()
            var after = before.copy(library = library.map { it.id }.toSet())

            if (before.started) {
                if (settings.notifyRecordings) {
                    // recording started
                    val rec = status.recording?.takeIf { status.state == "recording" }
                    if (rec != null && rec.id != before.recording) {
                        Notify.post(ctx, 1000 + (rec.id % 1000).toInt(), Notify.CH_RECORDINGS, T("● Recording: %s", rec.title),
                            listOfNotNull(rec.channel, T("until ") + Fmt.time(rec.end)).joinToString(" · "),
                            Notify.open(ctx, "tvproxy://upcoming", 1),
                            listOf(T("Watch live") to Notify.open(ctx, "tvproxy://play/reclive?id=${rec.id}&title=${Uri.encode(rec.title)}", 2000 + (rec.id % 1000).toInt())))
                    }
                    // finished (new in the library); no scores, only length and jump points
                    library.filter { it.id !in before.library }.take(3).forEach { r ->
                        val partial = "partial" in r.badges || "failed" in r.badges
                        Notify.post(ctx, 3000 + (r.id % 1000).toInt(), Notify.CH_RECORDINGS,
                            (if (partial) T("Partly recorded: %s", r.title) else T("Recorded: %s", r.title)),
                            listOf(r.channel, Fmt.duration(r.durationS), r.markers.joinToString(" ") { "▶ ${it.label}" })
                                .filter { it.isNotBlank() }.joinToString(" · "),
                            Notify.open(ctx, "tvproxy://play/recording?id=${r.id}", 3000 + (r.id % 1000).toInt()))
                    }
                    // new conflicts in the next two days
                    upcoming.filter { it.state == "conflict" && (it.start ?: 0.0) in now..(now + 2 * 86400) }.forEach { u ->
                        val key = "${u.title}|${u.start?.toLong()}"
                        if (key !in before.conflicts) Notify.post(ctx, 4000 + (key.hashCode() and 0xfff), Notify.CH_RECORDINGS,
                            T("Not recorded: %s", u.title), Fmt.range(u.start, u.end) + " · " + T(u.note.ifBlank { T("another recording has the stream") }),
                            Notify.open(ctx, "tvproxy://upcoming", 4))
                    }
                }
                // owner: no room for recordings
                val low = (status.disk?.recordingSpaceAvailable ?: 1) <= 0
                if (isManager && settings.notifySystem && low && !before.diskLow) {
                    Notify.post(ctx, 9000, Notify.CH_SYSTEM, T("No space for new recordings"),
                        T("Free on the server: %s. Delete recordings or wait for the cleanup.", Fmt.bytes(status.disk?.freeBytes)),
                        Notify.open(ctx, "tvproxy://recordings", 9))
                }
                after = after.copy(diskLow = low)
            }
            after = checkGoals(ctx, state, api, before, after)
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

/**
 * Goals while the app is in the background (docs/API_DEC12.md A), with the 15-minute check: the server keeps a goal
 * 10 minutes, so this catches the goals of the last 10 minutes only, and late. In the foreground the app shows the
 * banner itself (every 30 s), and the next background check starts from the server's time again.
 */
private suspend fun checkGoals(ctx: Context, state: uk.berrie.tv.data.AppState, api: uk.berrie.tv.data.Api, before: Seen, after: Seen): Seen {
    if (state.inForeground) return after.copy(goalsSince = null, goalsShown = emptySet())
    return runCatching {
        val r = api.sportGoals(before.goalsSince)
        if (r.goalAlerts == "off") return@runCatching after.copy(goalsSince = null, goalsShown = emptySet())
        val fresh = uk.berrie.tv.data.GoalLogic.fresh(r.goals, before.goalsShown)
        if (before.goalsSince != null) fresh.forEach { g ->
            Notify.post(ctx, 6000 + (g.id % 1000).toInt(), Notify.CH_GOALS, uk.berrie.tv.data.GoalLogic.banner(g, state.showScores.value),
                g.league, Notify.open(ctx, "tvproxy://sport?match=" + Uri.encode(g.matchId), 6000 + (g.id % 1000).toInt()))
        }
        after.copy(goalsSince = r.now, goalsShown = (before.goalsShown + fresh.map { it.id }).toList().takeLast(50).toSet())
    }.getOrDefault(after)
}

/**
 * "New version available" in the notification center, once per new version (the last code told is kept);
 * tapping it opens the app's update dialog (tvproxy://update).
 */
class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val state = ctx.appState
        val session = withTimeoutOrNull(20_000) { state.session.first { it !is SessionState.Loading } }
        if (session !is SessionState.SignedIn) return Result.success()
        val api = state.api ?: return Result.success()
        val rel = runCatching { api.latestApp() }.getOrElse { return Result.retry() }
        notifyIfNew(ctx, rel.code, rel.version)
        return Result.success()
    }

    companion object {
        private const val PREFS = "update_notice"
        private const val KEY = "notified_code"
        const val NOTIFICATION = 9500

        fun notifyIfNew(ctx: Context, code: Int, version: String) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!uk.berrie.tv.data.UpdateNotice.due(code, uk.berrie.tv.BuildConfig.VERSION_CODE, prefs.getInt(KEY, 0))) return
            if (!Notify.allowed(ctx)) return
            Notify.post(ctx, NOTIFICATION, Notify.CH_UPDATES, T("New version available"),
                T("Berrie TV %s is ready to install. Tap to update.", version), Notify.openApp(ctx, "tvproxy://update", NOTIFICATION))
            prefs.edit().putInt(KEY, code).apply()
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
                val ruleId = intent.getLongExtra(EXTRA_RULE, -1)
                val ruleKey = intent.getStringExtra(EXTRA_KEY) ?: ""
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    val state = ctx.appState
                    withTimeoutOrNull(15_000) { state.session.first { it !is SessionState.Loading } }
                    val msg = runCatching {
                        val api = state.api!!
                        if (id > 0) api.cancel(id) else api.skip(ruleId, ruleKey)
                        T("“%s” will not be recorded. Auto-record will not add it again.", title)
                    }.getOrElse { T("Could not cancel “%s”: %s", title, it.message?.let { m -> T(m) } ?: "") }
                    Notify.post(ctx, nid, Notify.CH_STREAM, T("Recording cancelled"), msg, Notify.open(ctx, "tvproxy://upcoming", 6))
                    runCatching { state.refreshUpcoming() }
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
        private const val EXTRA_RULE = "rule"
        private const val EXTRA_KEY = "key"

        fun streamId(recordingId: Long) = 5000 + (recordingId % 1000).toInt()

        /** Cancels recording [id], or skips the automatic one ([ruleId], [ruleKey]) that has no id yet. */
        fun cancelRecording(ctx: Context, notification: Int, id: Long, title: String, ruleId: Long = -1, ruleKey: String = ""): PendingIntent =
            PendingIntent.getBroadcast(ctx, notification, Intent(ctx, ActionReceiver::class.java).setAction(ACTION_CANCEL)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_NOTIFICATION, notification)
                .putExtra(EXTRA_RULE, ruleId).putExtra(EXTRA_KEY, ruleKey),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun dismiss(ctx: Context, notification: Int): PendingIntent =
            PendingIntent.getBroadcast(ctx, notification + 100_000, Intent(ctx, ActionReceiver::class.java).setAction(ACTION_DISMISS)
                .putExtra(EXTRA_NOTIFICATION, notification), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** "Remind me": a local alarm 2 minutes before the programme (exact when allowed, else inexact). */
object Reminders {
    const val LEAD_S = uk.berrie.tv.data.ReminderLogic.BEFORE_S.toInt()

    private fun pending(ctx: Context, r: Reminder, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(ctx, (r.programmeId % 100_000).toInt(),
            Intent(ctx, ReminderReceiver::class.java).putExtra("programme", r.programmeId), flags or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(ctx: Context, r: Reminder) {
        val at = ((r.start - LEAD_S) * 1000).toLong()
        if (at < System.currentTimeMillis() - 60_000) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, r, PendingIntent.FLAG_UPDATE_CURRENT)!!
        val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }.onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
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
                Notify.post(ctx, code, Notify.CH_REMINDERS, T("%s starts at %s", r.title, Fmt.time(r.start)),
                    uk.berrie.tv.data.ReminderLogic.startsText(uk.berrie.tv.data.ServerReminder(r.programmeId, 0, r.channel, r.title, r.start), Fmt.now()) +
                        (if (r.channel.isNotBlank()) " · ${r.channel}" else ""),
                    Notify.open(ctx, "tvproxy://play/live?key=${Uri.encode(r.channelKey)}", code),
                    listOf(T("Watch") to Notify.open(ctx, "tvproxy://play/live?key=${Uri.encode(r.channelKey)}", code + 1)))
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

/**
 * "Recording starts in 5 minutes" (asked for instead of in-stream subtitles):
 * the phone sets an alarm per upcoming recording from the list it already has,
 * so the Pi does no extra work. The notification offers Cancel recording and
 * Watch & record; tapping it opens the choice screen in the app.
 */
object RecordingAlarms {
    const val LEAD_S = 5 * 60
    private const val PREFS = "recording_alarms"

    /** The recordings that get an alarm: planned ones whose alarm time is not past, by a stable key. */
    fun wanted(items: List<Upcoming>, now: Double): Map<String, Upcoming> = items
        .filter { it.state in setOf("scheduled", "planned") && (it.start ?: 0.0) - LEAD_S > now - 30 }
        .associateBy { key(it) }

    internal fun key(u: Upcoming) = "${u.id ?: 0}|${u.rule?.id ?: 0}|${u.rule?.key ?: ""}|${(u.start ?: 0.0).toLong()}"

    private fun intent(ctx: Context, u: Upcoming): Intent = Intent(ctx, RecordingSoonReceiver::class.java)
        .putExtra("id", u.id ?: -1L).putExtra("title", u.title).putExtra("channel", u.channel)
        .putExtra("channel_id", u.channelId ?: -1L).putExtra("start", u.start ?: 0.0)
        .putExtra("rule_id", u.rule?.id ?: -1L).putExtra("rule_key", u.rule?.key ?: "")
        .putExtra("can_cancel", u.canCancel || (u.id == null && u.rule != null))

    fun sync(ctx: Context, items: List<Upcoming>, enabled: Boolean) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis() / 1000.0
        val wanted = if (!enabled) emptyMap() else wanted(items, now)
        val old = prefs.getStringSet("keys", emptySet()) ?: emptySet()
        for (k in old - wanted.keys) {
            PendingIntent.getBroadcast(ctx, k.hashCode(), Intent(ctx, RecordingSoonReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { am.cancel(it); it.cancel() }
        }
        for ((k, u) in wanted) {
            val at = (((u.start ?: 0.0) - LEAD_S) * 1000).toLong().coerceAtLeast(System.currentTimeMillis() + 1000)
            val pi = PendingIntent.getBroadcast(ctx, k.hashCode(), intent(ctx, u), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
        prefs.edit().putStringSet("keys", wanted.keys).apply()
    }

    /** tvproxy://soon?... : the choice screen in the app. */
    fun soonUri(i: Intent): String = Uri.Builder().scheme("tvproxy").authority("soon")
        .appendQueryParameter("id", i.getLongExtra("id", -1).toString())
        .appendQueryParameter("title", i.getStringExtra("title") ?: "")
        .appendQueryParameter("channel", i.getStringExtra("channel") ?: "")
        .appendQueryParameter("channel_id", i.getLongExtra("channel_id", -1).toString())
        .appendQueryParameter("start", i.getDoubleExtra("start", 0.0).toLong().toString())
        .appendQueryParameter("rule_id", i.getLongExtra("rule_id", -1).toString())
        .appendQueryParameter("rule_key", i.getStringExtra("rule_key") ?: "")
        .appendQueryParameter("can_cancel", i.getBooleanExtra("can_cancel", false).toString())
        .build().toString()
}

class RecordingSoonReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val state = ctx.appState
            val id = intent.getLongExtra("id", -1)
            val title = intent.getStringExtra("title") ?: ""
            val start = intent.getDoubleExtra("start", 0.0)
            // still planned? (it may have been cancelled on another device since the alarm was set)
            val still = withTimeoutOrNull(8_000) {
                state.session.first { it !is SessionState.Loading }
                runCatching { state.api?.upcoming(all = state.me?.account?.isManager == true)?.items }.getOrNull()
            }?.any { (id > 0 && it.id == id) || (it.title == title && it.start == start) } ?: true
            if (still && state.settings.value.notifyStream) {
                val code = 7000 + (title.hashCode() and 0xfff)
                val channel = intent.getStringExtra("channel") ?: ""
                val actions = mutableListOf<Pair<String, PendingIntent>>()
                if (intent.getBooleanExtra("can_cancel", false)) actions += T("Cancel recording") to ActionReceiver.cancelRecording(
                    ctx, code, id, title, intent.getLongExtra("rule_id", -1), intent.getStringExtra("rule_key") ?: "")
                val chId = intent.getLongExtra("channel_id", -1)
                if (chId > 0) actions += T("Watch & record") to Notify.open(ctx, "tvproxy://play/follow?id=$id&channel_id=$chId&title=${Uri.encode(title)}", code + 1)
                Notify.post(ctx, code, Notify.CH_STREAM, T("Recording in 5 min: %s", title),
                    listOf(channel, T("starts %s", Fmt.time(start))).filter { it.isNotBlank() }.joinToString(" · ") +
                        T(". It takes the stream then: cancel it, or watch it while it records."),
                    Notify.open(ctx, RecordingAlarms.soonUri(intent), code + 2), actions)
            }
            pending.finish()
        }
    }
}
