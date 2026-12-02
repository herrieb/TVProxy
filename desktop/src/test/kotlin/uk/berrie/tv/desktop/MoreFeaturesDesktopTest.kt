package uk.berrie.tv.desktop

import uk.berrie.tv.data.CastItem
import uk.berrie.tv.data.Film
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The desktop side of docs/MORE-FEATURES.md: the mini player's place, the cast item of the player, the account key. */
class MoreFeaturesDesktopTest {
    @Test
    fun `the mini player sits 24 px from the bottom-right corner`() {
        assertEquals(1920 - 480 - 24 to 1040 - (270 + MiniPlayer.BAR) - 24, MiniPlayer.position(0, 0, 1920, 1040))
        assertEquals(100 + 1280 - 480 - 24 to 0 + 800 - 314 - 24, MiniPlayer.position(100, 0, 1280, 800))
        assertEquals(0 to 0, MiniPlayer.position(0, 0, 300, 200))       // a tiny screen: never off the top-left
    }

    @Test
    fun `play on another device sends what plays now`() {
        assertEquals(CastItem("live", channelId = 12), CastOf.playing(Playing("live", "x", variantId = 12)))
        val f = Film(id = "p5", title = "x", kind = "provider", vod = 5)
        assertEquals(CastItem("episode", vod = 5, showId = "s1"), CastOf.playing(Playing("film", "x", film = f, showId = "s1")))
        assertEquals(CastItem("film", filmId = "abc"), CastOf.playing(Playing("film", "x", film = Film(id = "abc", title = "x"))))
        assertEquals(CastItem("recording", recordingId = 45), CastOf.playing(Playing("recording", "x", recordingId = 45)))
        assertNull(CastOf.playing(Playing("adult", "x")))
        assertNull(CastOf.playing(null))
        assertEquals(812.0, CastOf.position(Playing("film", "x", pos = 812.0)))
        assertEquals(100.0 + 50.0, CastOf.position(Playing("recording", "x", offset = 100.0, pos = 50.0)))
        assertEquals(0.0, CastOf.position(Playing("live", "x", pos = 50.0)))
    }

    @Test
    fun `subtitle language is kept per account`() {
        assertEquals("https://tv.berrie.uk|3", AccountKey.of("https://tv.berrie.uk/", 3))
        assertEquals("https://tv.berrie.uk|0", AccountKey.of("https://tv.berrie.uk", null))
    }

    @Test
    fun `subtitle settings are kept with the other settings`() {
        val old = uk.berrie.tv.data.json.decodeFromString(DesktopSettings.serializer(), """{"server": "https://tv.berrie.uk"}""")
        assertEquals(uk.berrie.tv.data.SubtitlePrefs(), old.subtitleStyle)
        val s = old.copy(subtitleStyle = uk.berrie.tv.data.SubtitlePrefs(order = listOf("en", "nl", "tr"), offByDefault = false, size = "large"))
        val back = uk.berrie.tv.data.json.decodeFromString(DesktopSettings.serializer(), uk.berrie.tv.data.json.encodeToString(DesktopSettings.serializer(), s))
        assertEquals(s.subtitleStyle, back.subtitleStyle)
        assertEquals(72, uk.berrie.tv.data.SubtitleStyle.mpv(back.subtitleStyle).toMap()["sub-font-size"])
    }
}
