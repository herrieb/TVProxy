package uk.berrie.tv.desktop

import uk.berrie.tv.data.Api
import uk.berrie.tv.data.ErrorReport
import uk.berrie.tv.data.json
import java.io.File

/**
 * Error reports the user agreed to share.
 *
 * A report is written to the computer first (a crash happens before the app
 * can send anything) and the pending ones go to the server in one batch.
 * Nothing leaves the computer unless the user said yes.
 */
object Reports {
    private const val FILE = "reports.jsonl"
    private const val MAX_PENDING = 50

    private fun file(dir: File) = File(dir, FILE)

    /** The kind of computer this is, as the server knows it. */
    val platform get() = if (Mpv.isWindows) "windows" else "linux"

    /** Adds a report to the pending list on the computer. */
    fun queue(dir: File, kind: String, message: String, details: String = "", where: String = "", version: String = "") {
        val report = ErrorReport(
            kind = kind,
            message = message.take(500),
            details = details.take(12_000),
            context = where.take(500),
            at = System.currentTimeMillis() / 1000.0,
            platform = platform,
            os = "${System.getProperty("os.name")} ${System.getProperty("os.version")}".take(60),
            appVersion = version,
        )
        runCatching {
            val f = file(dir)
            val kept = (if (f.exists()) f.readLines().filter { it.isNotBlank() } else emptyList()) +
                json.encodeToString(ErrorReport.serializer(), report)
            f.writeText(kept.takeLast(MAX_PENDING).joinToString("\n"))
        }
    }

    /** Sends the pending reports to the server; they are gone when it worked. */
    suspend fun send(dir: File, api: Api): Int {
        val f = file(dir)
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
