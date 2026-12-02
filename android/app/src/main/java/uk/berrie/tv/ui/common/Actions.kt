package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import uk.berrie.tv.BuildConfig
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.ApiException
import uk.berrie.tv.data.AppRelease
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.ChannelGroup
import uk.berrie.tv.data.CreateRecording
import uk.berrie.tv.data.Programme
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Upcoming
import java.io.File
import java.security.MessageDigest

/** Shared actions for the phone and TV screens. Each returns the text to show. */
object Actions {

    suspend fun record(state: AppState, p: Programme): String =
        state.attempt { it.record(CreateRecording(programId = p.id, timeZone = Fmt.zone().id)) }.fold(
            onSuccess = { r -> state.refreshUpcoming(); listOf(T("Scheduled: ") + p.title, r.note.let { T(it) }).filter { it.isNotBlank() }.joinToString("\n") },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not schedule") },
        )

    /** "Record now" from the channel list: until the end of the current programme (or 2 hours). */
    suspend fun recordNow(state: AppState, g: ChannelGroup): String {
        val now = Fmt.now()
        val prog = state.nowFor(g)?.now
        val end = (prog?.end ?: (now + 7200)) + 300
        val ch = g.pick(state.settings.value.preferQuality)
        return state.attempt {
            it.record(CreateRecording(channelId = ch.id, start = now, end = end, title = prog?.title ?: g.name, timeZone = Fmt.zone().id))
        }.fold(
            onSuccess = { r -> state.refreshUpcoming(); listOf(T("Recording %s until %s", g.name, Fmt.time(end)), r.note.let { T(it) }).filter { it.isNotBlank() }.joinToString("\n") },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not record") },
        )
    }

    suspend fun cancel(state: AppState, u: Upcoming): String {
        val id = u.id ?: return T("Nothing to cancel")
        return state.attempt { it.cancel(id) }.fold(
            onSuccess = { state.refreshUpcoming(); state.refreshStatus(); T("Cancelled: %s. Auto-record will not add it again.", u.title) },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not cancel") },
        )
    }

    suspend fun skip(state: AppState, u: Upcoming, undo: Boolean = false): String {
        val rule = u.rule ?: return T("Not an automatic recording")
        return state.attempt { it.skip(rule.id, rule.key, undo) }.fold(
            onSuccess = { state.refreshUpcoming(); if (undo) T("Will be planned again: %s", u.title) else T("Skipped: %s", u.title) },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not skip") },
        )
    }

    suspend fun delete(state: AppState, r: Recording): String =
        state.attempt { it.deleteRecording(r.id) }.fold(
            onSuccess = { state.refreshLibrary(); T("Deleted ") + r.title },
            onFailure = { it.message?.let { m -> T(m) } ?: T("Could not delete") },
        )

    /** Upcoming items that cover programme [p] (for the red "planned" dot in the guide). */
    fun plannedFor(upcoming: List<Upcoming>?, groupIds: List<Long>, p: Programme): Upcoming? =
        upcoming?.firstOrNull { u ->
            val s = u.start ?: return@firstOrNull false
            val e = u.end ?: (s + 3600)
            (u.channelId == null || u.channelId in groupIds) && s < p.end && e > p.start &&
                (u.channelId != null || u.title.contains(p.title, true) || p.title.contains(u.title.substringBefore(" [").trim(), true))
        }

    enum class Kind {
        ALL, UNWATCHED, FOOTBALL, F1, OTHER;
        val label: String get() = when (this) { ALL -> T("All"); UNWATCHED -> T("Not watched"); FOOTBALL -> T("Football"); F1 -> "F1"; OTHER -> T("Other") }
    }

    private val f1 = Regex("""\b(F1|Formule 1|Formula 1|Grand Prix|GP)\b""", RegexOption.IGNORE_CASE)
    private val football = Regex("""(Eredivisie|Champions League|Europa League|Conference League|KNVB|Süper Lig|Super Lig|Premier League|La ?Liga|Bundesliga|Serie A|Keuken Kampioen|UEFA|FIFA|EK|WK|Oranje|\w+ [-–] \w+)""", RegexOption.IGNORE_CASE)

    fun kindOf(r: Recording): Kind = when {
        f1.containsMatchIn(r.title) -> Kind.F1
        r.markers.any { it.label.contains("helft") || it.label.contains("Aftrap") } || football.containsMatchIn(r.title) -> Kind.FOOTBALL
        else -> Kind.OTHER
    }

    fun filter(list: List<Recording>, k: Kind): List<Recording> = when (k) {
        Kind.ALL -> list
        Kind.UNWATCHED -> list.filter { !it.watched }
        else -> list.filter { kindOf(it) == k }
    }

    fun stateText(u: Upcoming): String = when (u.state) {
        "recording" -> T("Recording now")
        "waiting" -> T("Waiting for the stream")
        "cancelling" -> T("Stopping…")
        "conflict" -> T("Not recorded (conflict)")
        "skipped" -> T("Skipped")
        "planned" -> T("Will be planned")
        else -> T("Scheduled")
    }

    // --- self-update (§15): the server serves the APK; Android shows the install dialog ---

    suspend fun checkUpdate(state: AppState): AppRelease? =
        state.attempt { it.latestApp() }.getOrNull()?.takeIf { it.code > BuildConfig.VERSION_CODE }

    /** Downloads the APK, checks its SHA-256 and opens the system installer. */
    suspend fun installUpdate(context: Context, api: Api, rel: AppRelease): String {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return T("Allow Berrie TV to install updates, then try again")
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, "tvproxy-${rel.version}.apk")
        val ok = withContext(Dispatchers.IO) {
            api.http.newCall(Request.Builder().url(rel.url).header("Authorization", "Bearer ${api.token}").build()).execute().use { resp ->
                if (!resp.isSuccessful) throw ApiException(resp.code, "DOWNLOAD", T("Download failed (%s)", resp.code))
                val md = MessageDigest.getInstance("SHA-256")
                file.outputStream().use { out ->
                    resp.body!!.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            md.update(buf, 0, n); out.write(buf, 0, n)
                        }
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }.equals(rel.sha256, ignoreCase = true)
            }
        }
        if (!ok) { file.delete(); return T("The download was damaged (checksum mismatch); not installed") }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return T("Opening the installer for %s", rel.version)
    }
}
