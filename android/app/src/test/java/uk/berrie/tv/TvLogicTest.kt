package uk.berrie.tv

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Channel
import uk.berrie.tv.data.Delta
import uk.berrie.tv.data.Favourites
import uk.berrie.tv.data.Film
import uk.berrie.tv.data.FilmOrder
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioStation
import uk.berrie.tv.data.StartWatch
import uk.berrie.tv.data.Tabs
import uk.berrie.tv.data.Text
import uk.berrie.tv.data.Watched
import uk.berrie.tv.data.groupChannels
import uk.berrie.tv.data.json

class TvLogicTest {
    private fun ch(id: Long, n: Int, name: String, group: String, q: String = "", rank: Int = 3, fav: Boolean = false) =
        Channel(id, n, "s$id", name, group, "", "", q, rank, fav)

    @Test fun deltaMergesByOrder() {
        val old = """{"items":[{"id":1,"n":"a"},{"id":2,"n":"b"}],"total":2}"""
        val ans = """{"delta":true,"base":"x","changed":[{"id":2,"n":"B"},{"id":3,"n":"c"}],"removed":[1],"order":[3,2],"total":2}"""
        val out = json.parseToJsonElement(Delta.apply(old, ans)!!).jsonObject
        assertEquals(listOf("c", "B"), out["items"]!!.jsonArray.map { it.jsonObject["n"]!!.jsonPrimitive.content })
        assertEquals("2", out["total"]!!.jsonPrimitive.content)
        assertTrue("delta" !in out)
    }

    @Test fun deltaMissingItemAsksForTheWholeList() {
        val old = """{"items":[{"id":1}]}"""
        assertNull(Delta.apply(old, """{"delta":true,"changed":[],"removed":[],"order":[1,9]}"""))
        assertNull(Delta.apply(null, """{"delta":true,"changed":[],"removed":[],"order":[]}"""))
        val whole = """{"items":[{"id":5}]}"""
        assertEquals(whole, Delta.apply(old, whole))
    }

    @Test fun deltaWithOtherIdKey() {
        val old = """{"items":[{"channel_id":1,"t":"x"}],"at":1}"""
        val out = Delta.apply(old, """{"delta":true,"changed":[],"removed":[],"order":[1],"at":2}""", "channel_id")!!
        assertTrue(out.contains("\"at\":2"))
    }

    @Test fun pickMatchesTheFirstWordAndAutoIsBest() {
        val g = groupChannels(listOf(ch(1, 1, "NL: ESPN 1 HD 50", "Netherland - Sport", "HD 50", 2),
            ch(2, 2, "NL: ESPN 1 4K", "Netherland - Sport", "4K", 0), ch(3, 3, "NL: ESPN 1 FHD", "Netherland - Sport", "FHD", 1)))
        assertEquals(1, g.size)
        assertEquals(2L, g[0].pick().id)
        assertEquals(1L, g[0].pick("HD").id)
        assertEquals(1L, g[0].pick(metered = true).id)            // HD on mobile data
    }

    @Test fun tabsOrderFavouritesThenNlTr() {
        val g = groupChannels(listOf(
            ch(1, 1, "UK: BBC One", "United Kingdom"), ch(2, 2, "TR: TRT Spor", "Türkiye - Sport"),
            ch(3, 3, "NL: ESPN 1", "Netherland - Sport", fav = true), ch(4, 4, "NL: NPO 1", "Netherland - Algemeen", fav = true),
            ch(5, 5, "TR: ATV", "Türkiye - Algemeen")))
        val tabs = Tabs.channelTabs(g, emptyMap(), 0.0)
        assertEquals(listOf("★", "Netherland - Algemeen", "Netherland - Sport", "Türkiye - Sport", "United Kingdom", "Türkiye - Algemeen"),
            tabs.map { it.key })
        // NPO 1 before ESPN in the NL order
        assertEquals(listOf("NL: NPO 1", "NL: ESPN 1"), tabs[0].channels.map { it.name })
        assertEquals("Netherland - Sport", Tabs.pick(tabs, "Netherland - Sport"))
        assertEquals("★", Tabs.pick(tabs, "gone"))
        assertEquals(listOf("United Kingdom"), Tabs.channelTabs(g, emptyMap(), 0.0, hidden = g.map { it.group }.toSet() - "United Kingdom")
            .filter { it.key != "★" }.map { it.key })
    }

    @Test fun mostWatchedFirstAndFades() {
        val g = groupChannels(listOf(ch(1, 1, "NL: NPO 1", "Netherland - Algemeen", fav = true),
            ch(2, 2, "TR: Show TV", "Türkiye - Algemeen", fav = true), ch(3, 3, "Eurosport", "Sport", fav = true)))
        var w = emptyMap<String, Watched>()
        w = Favourites.addWatch(w, g[1].key, 600.0, 0.0)
        val parts = Favourites.order(g, w, 0.0)
        assertEquals(listOf("Most watched", "Nederland", "Other"), parts.map { it.title })
        assertEquals("TR: Show TV", parts[0].items[0].name)
        // 14 days later it counts half: 300 s, still in; 28 days: 150 s, out
        assertEquals(300.0, Favourites.score(w, g[1].key, 14 * 86400.0), 0.01)
        assertEquals(listOf("Nederland", "Türkiye", "Other"), Favourites.order(g, w, 28 * 86400.0).map { it.title })
        assertEquals("npo1", Favourites.orderKey("NL: NPO 1 HD"))
    }

    @Test fun filmSearchAndLetters() {
        fun f(t: String, y: String = "") = Film(id = t, title = t, year = y)
        val films = listOf(f("Rocky", "1976"), f("Pirates of the Caribbean"), f("Die Hard", "1988"), f("Één"), f("2012"), f("'Allo"))
        assertEquals(listOf("Rocky"), films.filter { FilmOrder.matches(it, "ro") }.map { it.title })
        assertEquals(listOf("Die Hard"), films.filter { FilmOrder.matches(it, "hard die") }.map { it.title })
        assertEquals(listOf("Één"), films.filter { FilmOrder.matches(it, "een") }.map { it.title })
        assertEquals(listOf("Rocky"), films.filter { FilmOrder.matches(it, "1976") }.map { it.title })
        assertEquals(listOf("2012", "'Allo", "Die Hard", "Één", "Pirates of the Caribbean", "Rocky"),
            FilmOrder.aToZ(films).flatMap { it.items }.map { it.title })
        assertEquals(listOf("0–9", "A", "D", "E", "P", "R"), FilmOrder.aToZ(films).map { it.title })
        assertEquals("A", Text.letterOf("'Allo"))
        assertEquals("0–9", Text.letterOf("2012"))
        assertEquals("E", Text.letterOf("Één"))
        assertEquals("#", Text.letterOf("…"))
    }

    @Test fun startWatchFallsBack() {
        var t = 0L
        val g = groupChannels(listOf(ch(1, 1, "X 4K", "G", "4K", 0), ch(2, 2, "X FHD", "G", "FHD", 1)))[0]
        val w = StartWatch(g, g.variants[0], listOf(1L)) { t }
        t = 11_000; assertNull(w.verdict())
        w.data(); t = 22_000; assertNull(w.verdict())
        t = 23_500; assertEquals("no data", w.verdict())
        assertEquals(2L, w.next()!!.id)
        assertEquals("4K does not run now · FHD instead", w.message(w.next()!!))
        w.started = true
        assertNull(w.verdict()); assertNull(w.next())
    }

    @Test fun radioHelpers() {
        assertEquals("Song" to "Artist", Radio.split("Artist - Song"))
        assertEquals("Just text" to "", Radio.split("Just text"))
        assertEquals("R5", Radio.initials("Radio 538"))
        val s = listOf(RadioStation(1, "A", "Nederland", "u"), RadioStation(2, "B", "België", "u"), RadioStation(3, "C", "Nederland", "u"))
        assertEquals(listOf("Nederland", "België"), Radio.countries(s))
        assertEquals(1L, Radio.step(s, s[2], 1).id)
        assertEquals(3L, Radio.step(s, s[0], -1).id)
    }

    @Test fun radioThatDoesNotPlayJumpsToLiveThenTriesTheServersRelay() {
        val r = uk.berrie.tv.data.Radio
        val LIVE = uk.berrie.tv.data.Radio.Recover.LIVE
        val RELAY = uk.berrie.tv.data.Radio.Recover.RELAY
        val FAIL = uk.berrie.tv.data.Radio.Recover.FAIL
        // a short live window (Slow Türk: 9 s) the player fell out of: back to live, three times
        assertEquals(LIVE, r.recover(behindLiveWindow = true, liveRetries = 0, viaRelay = false))
        assertEquals(LIVE, r.recover(behindLiveWindow = true, liveRetries = 2, viaRelay = false))
        assertEquals(RELAY, r.recover(behindLiveWindow = true, liveRetries = 3, viaRelay = false))
        // any other problem: through the server's relay, once
        assertEquals(RELAY, r.recover(behindLiveWindow = false, liveRetries = 0, viaRelay = false))
        assertEquals(FAIL, r.recover(behindLiveWindow = false, liveRetries = 0, viaRelay = true))
        assertEquals(LIVE, r.recover(behindLiveWindow = true, liveRetries = 0, viaRelay = true))
    }
}
