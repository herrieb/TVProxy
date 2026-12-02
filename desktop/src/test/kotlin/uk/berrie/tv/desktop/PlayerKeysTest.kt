package uk.berrie.tv.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/** The keys in the picture (mpv's input.conf) go to the app: pause & rewind of live TV, skip ads. */
class PlayerKeysTest {
    @Test
    fun `space, arrows and enter are the app's in the picture`() {
        val dir = Files.createTempDirectory("tvproxy-keys").toFile()
        try {
            val lines = writeInputConf(dir).readLines()
            for (l in listOf("SPACE script-message tvproxy pause", "LEFT script-message tvproxy back", "RIGHT script-message tvproxy forward",
                "ENTER script-message tvproxy enter", "DOWN script-message tvproxy down")) assertTrue(l in lines, l)
        } finally { dir.deleteRecursively() }
    }
}
