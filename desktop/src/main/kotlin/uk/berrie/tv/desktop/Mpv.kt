package uk.berrie.tv.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import uk.berrie.tv.data.json
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel

/**
 * mpv as the player, drawn inside the app window (--wid): it plays every stream
 * the provider sends (TS with H.264/HEVC, AAC/AC-3/MP2 sound, 4K) and buffers
 * far ahead, on disk for recordings. The app controls it over mpv's JSON IPC:
 * a named pipe on Windows, a Unix socket on Linux. Two connections: one for
 * commands (request, then answer) and one that only reads events, so a
 * Windows pipe never has a read and a write waiting at the same time.
 */
class Mpv(private val binary: String, private val onEvent: (String, JsonObject) -> Unit, tag: String = "mpv") {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ipc = if (isWindows) "\\\\.\\pipe\\tvproxy-$tag-${ProcessHandle.current().pid()}"
        else File(System.getProperty("java.io.tmpdir"), "tvproxy-$tag-${ProcessHandle.current().pid()}.sock").path
    private var process: Process? = null
    private var commands: Conn? = null
    private var reqId = 1L
    private val lock = Mutex()
    @Volatile var lastError: String = ""
        private set

    val running get() = process?.isAlive == true

    private class Conn(val input: InputStream, val output: OutputStream, val close: () -> Unit) {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
    }

    private fun open(): Conn = if (isWindows) {
        val f = RandomAccessFile(ipc, "rw")
        Conn(Channels.newInputStream(f.channel), Channels.newOutputStream(f.channel)) { f.close() }
    } else {
        val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
        ch.connect(UnixDomainSocketAddress.of(ipc))
        Conn(Channels.newInputStream(ch), Channels.newOutputStream(ch)) { ch.close() }
    }

    /** Starts mpv in the window [wid] (idle: files are loaded with [load]). */
    suspend fun start(wid: Long, cacheDir: File, inputConf: File) = spawn(listOf(
        "--wid=$wid", "--force-window=yes", "--input-conf=${inputConf.path}", "--input-vo-keyboard=yes",
        "--osc=yes", "--hwdec=auto-safe", "--demuxer-lavf-o=fflags=+discardcorrupt",
        "--demuxer-max-back-bytes=512MiB", "--demuxer-cache-dir=${cacheDir.path}", "--background-color=#000000",
    ))

    /** Starts mpv for sound only (the radio): no window, no video; files are loaded with [loadRadio]. */
    suspend fun startAudio() = spawn(listOf("--vid=no", "--force-window=no", "--audio-display=no", "--input-default-bindings=no"))

    private suspend fun spawn(extra: List<String>) = withContext(Dispatchers.IO) {
        stop()
        if (!isWindows) File(ipc).delete()
        val args = listOf(binary, "--idle=yes", "--keep-open=no", "--input-ipc-server=$ipc", "--ytdl=no", "--msg-level=all=warn",
            "--terminal=no", "--cache=yes", "--network-timeout=30", "--user-agent=TVProxy-Desktop") + extra
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        process = p
        // whatever way the app ends (closed, crashed, killed by the system): mpv goes too
        Runtime.getRuntime().addShutdownHook(Thread { if (p.isAlive) p.destroyForcibly() })
        scope.launch {
            p.inputStream.bufferedReader().useLines { lines -> lines.forEach { lastError = it.takeLast(300) } }
        }
        for (i in 0 until 60) {
            try {
                commands = open()
                break
            } catch (e: Exception) {
                if (!p.isAlive) throw IllegalStateException("mpv did not start: $lastError")
                delay(100)
            }
        }
        val events = open()
        scope.launch { readEvents(events) }
        for ((i, name) in listOf("time-pos", "pause", "paused-for-cache", "demuxer-cache-duration", "duration", "idle-active", "video-params").withIndex()) {
            events.output.write("""{"command":["observe_property",${i + 1},"$name"]}""".toByteArray() + '\n'.code.toByte())
        }
        events.output.flush()
    }

    private fun readEvents(c: Conn) {
        try {
            while (true) {
                val line = c.reader.readLine() ?: break
                val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val event = (obj["event"] as? JsonPrimitive)?.content ?: continue
                onEvent(event, obj)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { c.close() }
            onEvent("mpv-exit", JsonObject(emptyMap()))
        }
    }

    /** Sends a command and waits for its answer (events on this connection are skipped). */
    suspend fun command(vararg args: Any?): JsonElement? = lock.withLock {
        withContext(Dispatchers.IO) {
            val c = commands ?: throw IllegalStateException("mpv is not running")
            val id = reqId++
            val arr = JsonArray(args.map { a ->
                when (a) {
                    null -> JsonNull
                    is Number -> JsonPrimitive(a)
                    is Boolean -> JsonPrimitive(a)
                    else -> JsonPrimitive(a.toString())
                }
            })
            val msg = JsonObject(mapOf("command" to arr, "request_id" to JsonPrimitive(id)))
            c.output.write((msg.toString() + "\n").toByteArray())
            c.output.flush()
            while (true) {
                val line = c.reader.readLine() ?: throw IllegalStateException("mpv closed")
                val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                if ((obj["request_id"] as? JsonPrimitive)?.longOrNull != id) continue
                val err = (obj["error"] as? JsonPrimitive)?.content
                if (err != null && err != "success") throw IllegalStateException("mpv: $err")
                return@withContext obj["data"]
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    }

    suspend fun set(name: String, value: Any) = command("set_property", name, value)

    /**
     * Plays [url]. Options are set as properties first (works on old and new mpv):
     * [headers] for this server's API, [startS] to resume, [live] picks the buffer.
     */
    suspend fun load(url: String, headers: List<String>, startS: Double, live: Boolean, bufferS: Int) {
        set("http-header-fields", headers.joinToString(","))
        set("start", if (startS > 0) "${startS.toLong()}" else "none")
        if (live) {
            set("cache-secs", bufferS.coerceAtLeast(2).toDouble())
            set("demuxer-readahead-secs", bufferS.coerceAtLeast(2).toDouble())
            set("demuxer-max-bytes", "256MiB")
            set("cache-pause-wait", bufferS.coerceIn(1, 60).toDouble())
            set("cache-on-disk", false)
        } else {
            // recordings: read far ahead, on disk: a buffer of many minutes
            set("cache-secs", 3600.0)
            set("demuxer-readahead-secs", 3600.0)
            set("demuxer-max-bytes", "4GiB")
            set("cache-pause-wait", 3.0)
            set("cache-on-disk", true)
        }
        command("loadfile", url, "replace")
        set("pause", false)
    }

    /**
     * Plays a radio stream (mp3/aac, or HLS) with a short buffer. The visualizer's meter
     * ([Viz.afOption]) is added once the sound runs, see [meter].
     */
    suspend fun loadRadio(url: String, headers: List<String> = emptyList()) {
        set("http-header-fields", headers.joinToString(","))
        set("cache-secs", 10.0)
        set("demuxer-readahead-secs", 10.0)
        set("cache-pause-wait", 2.0)
        set("cache-on-disk", false)
        command("loadfile", url, "replace")
        set("pause", false)
    }

    /**
     * Adds the audio filter that measures the sound in bands (it does not change it). Set while
     * the sound runs: when this mpv/FFmpeg cannot build it, mpv keeps the old chain and the sound
     * plays on (the visualizer then makes up its movement). True when it was taken.
     */
    suspend fun meter(): Boolean = runCatching { set("af", Viz.afOption()); true }.getOrDefault(false)

    fun stopPlayback() { scope.launch { runCatching { command("stop") } } }

    fun stop() {
        runCatching { commands?.output?.write("""{"command":["quit"]}""".toByteArray() + '\n'.code.toByte()); commands?.output?.flush() }
        runCatching { commands?.close?.invoke() }
        commands = null
        process?.let { p -> Thread { Thread.sleep(1500); if (p.isAlive) p.destroyForcibly() }.apply { isDaemon = false }.start() }
        process = null
    }

    companion object {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")

        fun double(e: JsonElement?): Double? = (e as? JsonPrimitive)?.doubleOrNull
        fun bool(e: JsonElement?): Boolean? = (e as? JsonPrimitive)?.booleanOrNull
        fun args(o: JsonObject): List<String> = (o["args"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()

        /** mpv next to the app on Windows; on Ubuntu the mpv package. */
        fun findBinary(): String {
            if (isWindows) {
                val appDir = File(System.getProperty("compose.application.resources.dir") ?: "")
                val candidates = listOfNotNull(
                    System.getProperty("tvproxy.mpv"),
                    File(System.getProperty("user.dir"), "mpv/mpv.exe").path,
                    appDir.resolve("mpv/mpv.exe").path,
                    File(Mpv::class.java.protectionDomain.codeSource.location.toURI()).parentFile?.resolve("mpv/mpv.exe")?.path,
                )
                return candidates.firstOrNull { File(it).exists() } ?: "mpv.exe"
            }
            return System.getProperty("tvproxy.mpv") ?: "mpv"
        }
    }
}

/** Keys in the video (mpv has the keyboard there): sent back to the app as script messages. */
fun writeInputConf(dir: File): File = File(dir, "input.conf").apply {
    parentFile.mkdirs()
    writeText(
        listOf(
            "PGUP script-message tvproxy next", "PGDWN script-message tvproxy prev",
            "Ctrl+UP script-message tvproxy next", "Ctrl+DOWN script-message tvproxy prev",
            "BS script-message tvproxy last", "f script-message tvproxy fullscreen",
            "MBTN_LEFT_DBL script-message tvproxy fullscreen", "ESC script-message tvproxy escape",
            "F11 script-message tvproxy fullscreen", "q script-message tvproxy close",
            "c script-message tvproxy channels",
            // live TV pauses and rewinds in the Pi's buffer; Enter skips ads in a recording (the app decides)
            "SPACE script-message tvproxy pause", "p script-message tvproxy pause",
            "LEFT script-message tvproxy back", "RIGHT script-message tvproxy forward",
            "ENTER script-message tvproxy enter", "KP_ENTER script-message tvproxy enter",
            "DOWN script-message tvproxy down", "UP script-message tvproxy up",
            // the info panel, the split screen's layout / sound / other picture
            "i script-message tvproxy info", "I script-message tvproxy info",
            "l script-message tvproxy layout", "a script-message tvproxy audio", "TAB script-message tvproxy select",
        ).joinToString("\n") + "\n",
    )
}

/** Whether a live channel gets data before its picture starts, from mpv's `demuxer-cache-state`. */
object StartData {
    /** The bytes in the buffer (grows while data arrives); null before the stream is open. */
    fun bytes(state: JsonElement?): Long? {
        val o = state as? JsonObject ?: return null
        return ((o["total-bytes"] ?: o["fw-bytes"]) as? JsonPrimitive)?.longOrNull
    }

    /** mpv says bytes are coming in now (`raw-input-rate` > 0). */
    fun receiving(state: JsonElement?): Boolean =
        (((state as? JsonObject)?.get("raw-input-rate") as? JsonPrimitive)?.doubleOrNull ?: 0.0) > 0
}

@Suppress("unused")
private fun JsonElement.objOrNull(): JsonObject? = this as? JsonObject
