package uk.berrie.tv.data

import android.content.Context
import android.os.Build
import uk.berrie.tv.BuildConfig
import java.io.File

/**
 * Error reports the user agreed to share.
 *
 * A report is written to the device first (a crash happens before the app can
 * send anything) and the pending ones go to the server in one batch later.
 * Nothing leaves the device unless the user said yes.
 */
object Reports {
    private const val FILE = "reports.jsonl"
    private const val MAX_PENDING = 50

    private fun file(context: Context) = File(context.filesDir, FILE)

    /** True when the user agreed to share error reports. */
    fun allowed(settings: Settings) = settings.errorReports == "yes"

    /** Adds a report to the pending list on the device. */
    fun queue(context: Context, kind: String, message: String, details: String = "", where: String = "") {
        val report = ErrorReport(
            kind = kind,
            message = message.take(500),
            details = details.take(12_000),
            context = where.take(500),
            at = System.currentTimeMillis() / 1000.0,
            platform = if (AppState.isTv(context)) "tv" else "phone",
            os = "Android ${Build.VERSION.RELEASE}",
            appVersion = BuildConfig.VERSION_NAME,
        )
        runCatching {
            val f = file(context)
            val kept = (if (f.exists()) f.readLines().filter { it.isNotBlank() } else emptyList()) +
                json.encodeToString(ErrorReport.serializer(), report)
            f.writeText(kept.takeLast(MAX_PENDING).joinToString("\n"))
        }
    }

    /** A saved crash split into (message, trace, where): the first line says where, the next one what. */
    fun crashParts(text: String): Triple<String, String, String> {
        val lines = text.lines()
        val head = lines.firstOrNull { it.isNotBlank() } ?: ""
        val message = lines.drop(1).firstOrNull { it.isNotBlank() } ?: "crash"
        return Triple(message, lines.drop(1).joinToString("\n"), head)
    }

    /** The stack trace a crash handler saved: the first line says where, the rest is the trace. */
    fun queueCrash(context: Context, text: String) {
        val (message, details, head) = crashParts(text)
        queue(context, "crash", message, details, head)
    }

    /** Sends the pending reports to the server; they are gone when it worked. */
    suspend fun send(context: Context, api: Api): Int {
        val f = file(context)
        if (!f.exists()) return 0
        val items = runCatching {
            f.readLines().filter { it.isNotBlank() }.mapNotNull {
                runCatching { json.decodeFromString(ErrorReport.serializer(), it) }.getOrNull()
            }
        }.getOrNull() ?: return 0
        if (items.isEmpty()) {
            f.delete()
            return 0
        }
        api.reportErrors(items)
        f.delete()
        return items.size
    }
}
