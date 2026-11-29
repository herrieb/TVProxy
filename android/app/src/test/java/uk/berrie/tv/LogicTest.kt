package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.berrie.tv.data.Channel
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.groupChannels
import uk.berrie.tv.data.search
import uk.berrie.tv.player.Players

class LogicTest {
    private fun ch(id: Long, n: Int, name: String, q: String, rank: Int, base: String = "nl: espn 1") =
        Channel(id, n, "s$id", name, "Netherland - Sport", "", base, q, rank)

    @Test fun variantsAreGroupedAndFhdIsDefault() {
        val g = groupChannels(listOf(ch(1, 1, "NL: ESPN 1 HD", "HD", 1), ch(2, 2, "NL: ESPN 1 FHD", "FHD", 0),
            ch(3, 3, "NL: ESPN 1 4K", "4K", 3), ch(4, 4, "NL: ESPN 2 HD", "HD", 1, "nl: espn 2")))
        assertEquals(2, g.size)
        assertEquals("NL: ESPN 1", g[0].name)
        assertEquals(2L, g[0].pick().id)                      // FHD
        assertEquals(1L, g[0].pick(metered = true).id)        // HD on mobile data
        assertEquals(1L, g[0].pick("HD").id)
        assertEquals(1, g.search("2").size)
    }

    @Test fun skipUrls() {
        assertEquals("https://tv.berrie.uk/api/app/v1/recordings/5/file?skip=99",
            Players.skipUrl(Source("server", "https://tv.berrie.uk/api/app/v1/recordings/5/file"), 99))
        assertEquals("http://192.168.1.35:8090/T/skip/99/thuis/a.ts",
            Players.skipUrl(Source("home", "http://192.168.1.35:8090/T/files/thuis/a.ts"), 99))
        assertEquals("http://h/T/files/thuis/a.ts", Players.skipUrl(Source("home", "http://h/T/files/thuis/a.ts"), 0))
    }
}
