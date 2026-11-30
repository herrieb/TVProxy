package uk.berrie.tv.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.json
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The desktop app's logic without a screen (the screens need a real PC). */
class DesktopLogicTest {
    private val dir: File = Files.createTempDirectory("tvproxy-test").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    @Test
    fun `updates compare version numbers as numbers`() {
        assertTrue(DesktopState.newer("2026.12.10", "2026.12.8"))      // 10 > 8, not "1" < "8"
        assertTrue(DesktopState.newer("2027.1.1", "2026.12.10"))
        assertFalse(DesktopState.newer("2026.12.8", "2026.12.10"))
        assertFalse(DesktopState.newer("2026.12.10", "2026.12.10"))
        assertTrue(DesktopState.newer("2026.12.10.1", "2026.12.10"))
        assertFalse(DesktopState.newer("dev", "2026.12.10"))
    }

    @Test
    fun `jump points become skip URLs`() {
        assertEquals("http://192.168.1.35:8090/T/skip/376/thuis/a.ts",
            DesktopState.skipUrl(Source("home", "http://192.168.1.35:8090/T/files/thuis/a.ts"), 376))
        assertEquals("https://tv/api/app/v1/recordings/5/file?skip=188",
            DesktopState.skipUrl(Source("server", "https://tv/api/app/v1/recordings/5/file"), 188))
        assertEquals("https://tv/x?a=1&skip=188", DesktopState.skipUrl(Source("server", "https://tv/x?a=1"), 188))
        assertEquals("http://h/T/files/a.ts", DesktopState.skipUrl(Source("home", "http://h/T/files/a.ts"), 0))
    }

    @Test
    fun `settings are saved and read back, a damaged file gives the defaults`() {
        val store = Store(dir)
        store.update { it.copy(theme = "dark", bufferS = 30, playerFullscreen = true, hiddenGroups = setOf("Türkiye"), errorReports = "yes",
            window = WindowSave(10, 20, 1600, 900, maximized = true)) }
        val again = Store(dir).settings
        assertEquals("dark", again.theme)
        assertEquals(30, again.bufferS)
        assertTrue(again.playerFullscreen)
        assertEquals(setOf("Türkiye"), again.hiddenGroups)
        assertEquals("yes", again.errorReports)
        assertEquals(WindowSave(10, 20, 1600, 900, maximized = true), again.window)
        File(dir, "settings.json").writeText("{ not json")
        assertEquals(DesktopSettings(), Store(dir).settings)
    }

    @Test
    fun `the token is stored only readable for the user, and can be removed`() {
        if (Mpv.isWindows) return                      // Windows: DPAPI, tested on Windows
        val store = Store(dir)
        assertNull(store.token)
        store.token = "secret-device-token"
        assertEquals("secret-device-token", Store(dir).token)
        val perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(File(dir, "token").toPath()))
        assertEquals("rw-------", perms)
        store.token = null
        assertNull(Store(dir).token)
        assertFalse(File(dir, "token").exists())
    }

    @Test
    fun `the keys in the video are sent back to the app`() {
        val conf = writeInputConf(dir).readText()
        for (line in listOf("PGUP script-message tvproxy next", "PGDWN script-message tvproxy prev",
                            "f script-message tvproxy fullscreen", "ESC script-message tvproxy escape",
                            "MBTN_LEFT_DBL script-message tvproxy fullscreen")) {
            assertTrue(line in conf, line)
        }
        val msg = json.parseToJsonElement("""{"event":"client-message","args":["tvproxy","next"]}""").jsonObject
        assertEquals(listOf("tvproxy", "next"), Mpv.args(msg))
        assertEquals(12.5, Mpv.double(json.parseToJsonElement("12.5")))
        assertEquals(true, Mpv.bool(json.parseToJsonElement("true")))
    }

    // --- error reports --------------------------------------------------------------------------

    private class FakeServer(private val status: Int) : AutoCloseable {
        val bodies = mutableListOf<String>()
        val auth = mutableListOf<String?>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/app/v1/errors") { ex ->
                bodies += ex.requestBody.readBytes().decodeToString()
                auth += ex.requestHeaders.getFirst("Authorization")
                val out = if (status < 300) """{"ok":true}""" else """{"error":{"code":"X","message":"down"}}"""
                ex.sendResponseHeaders(status, out.length.toLong()); ex.responseBody.use { it.write(out.toByteArray()) }
            }
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}"
        override fun close() = server.stop(0)
    }

    @Test
    fun `reports wait on the computer and go to the server in one batch`() = runBlocking {
        Reports.queue(dir, "player", "Cannot play NL: ESPN 1", "details", "live nl-espn-1", "2026.12.10")
        Reports.queue(dir, "crash", "IllegalStateException: x", "at a.b(C.kt:1)", "", "2026.12.10")
        FakeServer(200).use { srv ->
            val sent = Reports.send(dir, Api(srv.url, "tok", File(dir, "cache")))
            assertEquals(2, sent)
            val items = json.parseToJsonElement(srv.bodies.single()).jsonObject["items"]!!.jsonArray
            assertEquals(listOf("player", "crash"), items.map { it.jsonObject["kind"]!!.jsonPrimitive.content })
            val first = items[0].jsonObject
            assertEquals(Reports.platform, first["platform"]!!.jsonPrimitive.content)
            assertEquals("2026.12.10", first["app_version"]!!.jsonPrimitive.content)
            assertEquals("Bearer tok", srv.auth.single())
        }
        assertFalse(File(dir, "reports.jsonl").exists())               // sent: gone
        assertEquals(0, Reports.send(dir, Api("http://127.0.0.1:9", "tok", File(dir, "cache"))))
    }

    @Test
    fun `reports stay when the server cannot take them, and at most 50 are kept`() = runBlocking {
        repeat(60) { Reports.queue(dir, "app", "error $it") }
        assertEquals(50, File(dir, "reports.jsonl").readLines().size)
        assertTrue(File(dir, "reports.jsonl").readText().contains("error 59"))
        assertFalse(File(dir, "reports.jsonl").readText().contains("\"error 9\""))
        FakeServer(500).use { srv ->
            assertFailsWith<Exception> { Reports.send(dir, Api(srv.url, "tok", File(dir, "cache"))) }
        }
        assertEquals(50, File(dir, "reports.jsonl").readLines().size)    // still there for the next try
    }
}
