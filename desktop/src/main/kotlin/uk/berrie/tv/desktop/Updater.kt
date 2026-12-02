package uk.berrie.tv.desktop

import uk.berrie.tv.data.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.awt.Desktop
import java.io.File
import java.security.MessageDigest
import kotlin.system.exitProcess

/** Downloads the new installer (checksum checked) and starts it. */
object Updater {
    suspend fun install(state: DesktopState, rel: DesktopRelease): String = withContext(Dispatchers.IO) {
        val api = state.api ?: error(T("Not signed in"))
        val dir = File(System.getProperty("java.io.tmpdir"), "tvproxy-update").apply { mkdirs() }
        val file = File(dir, rel.file.substringAfterLast('/').substringAfterLast('\\'))
        val req = Request.Builder().url(rel.url).header("Authorization", "Bearer ${api.token}").build()
        val md = MessageDigest.getInstance("SHA-256")
        api.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error(T("Download failed (%s)", resp.code))
            file.outputStream().use { out ->
                resp.body!!.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
                }
            }
        }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (!sha.equals(rel.sha256, ignoreCase = true)) { file.delete(); error(T("The download was damaged (checksum mismatch); not installed")) }
        if (Mpv.isWindows) {
            ProcessBuilder(file.path).start()          // the installer replaces this version
            state.shutdown()
            exitProcess(0)
        }
        // Ubuntu: open the package in the software installer
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(file) else ProcessBuilder("xdg-open", file.path).start()
        T("Opened the package: install it there, then restart Berrie TV")
    }
}
