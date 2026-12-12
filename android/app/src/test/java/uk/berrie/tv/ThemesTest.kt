package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.ProfileList
import uk.berrie.tv.data.ThemeChoice
import uk.berrie.tv.data.ThemeReply
import uk.berrie.tv.data.Themes
import uk.berrie.tv.data.json

/** The TV themes on Android and the desktop (data/Themes.kt; webOS app.js THEMES, app/family.py THEMES). */
class ThemesTest {
    @Test fun theTenThemesInTheServersOrder() {
        assertEquals(listOf("berrie", "psv", "galatasaray", "noir", "aurora", "ocean", "sunset", "emerald", "velvet", "graphite"), Themes.IDS)
        assertEquals("Berrie", Themes.name("berrie"))
        assertEquals("Galatasaray", Themes.name("galatasaray"))
        assertEquals(Themes.IDS.size, Themes.ALL.map { it.name }.toSet().size)
    }

    @Test fun unknownEmptyOrNullFallsBackToBerrie() {
        assertEquals("berrie", Themes.parse(null))
        assertEquals("berrie", Themes.parse(""))
        assertEquals("berrie", Themes.parse("rainbow"))
        assertEquals("psv", Themes.parse(" PSV "))
        assertEquals("ocean", Themes.spec("ocean").id)
        assertEquals("berrie", Themes.spec("nope").id)
    }

    @Test fun theServerShape() {
        val r = json.decodeFromString<ThemeReply>("""{"theme":"galatasaray","themes":["berrie","psv","galatasaray"]}""")
        assertEquals("galatasaray", Themes.of(r))
        // an old main profile without a theme: "" means the standard look
        assertEquals("berrie", Themes.of(json.decodeFromString<ThemeReply>("""{"theme":"","themes":[]}""")))
        assertEquals("""{"theme":"noir"}""", json.encodeToString(ThemeChoice.serializer(), Themes.body("noir")))
        assertEquals("""{"theme":"berrie"}""", json.encodeToString(ThemeChoice.serializer(), Themes.body("unknown")))
        // the profile list carries the theme too
        val list = json.decodeFromString<ProfileList>("""{"items":[{"id":0,"name":"Me","kind":"adult","theme":"velvet"}],"pin_set":false}""")
        assertEquals("velvet", list.items[0].theme)
    }

    @Test fun theServerWinsThenTheListThenTheDevice() {
        assertEquals("psv", Themes.current("psv", "noir", "ocean"))
        assertEquals("noir", Themes.current(null, "noir", "ocean"))
        assertEquals("ocean", Themes.current(null, "", "ocean"))
        assertEquals("ocean", Themes.current("bogus", "", "ocean"))
        assertEquals("berrie", Themes.current(null, null, null))
        assertTrue("tv_theme" in Family.PERSONAL)
    }

    @Test fun onlyTheClubsShowTheirCrest() {
        assertEquals("psv", Themes.crest("psv"))
        assertEquals("galatasaray", Themes.crest("galatasaray"))
        Themes.IDS.filter { it != "psv" && it != "galatasaray" }.forEach { assertNull(it, Themes.crest(it)) }
        assertNull(Themes.crest(null))
    }

    @Test fun onlyBerrieFollowsLightAndDarkAndHasNoPicture() {
        assertTrue(Themes.followsLightDark("berrie"))
        assertTrue(Themes.followsLightDark("whatever"))
        assertFalse(Themes.followsLightDark("noir"))
        assertFalse(Themes.spec("berrie").picture)
        assertTrue(Themes.ALL.drop(1).all { it.picture })
    }

    @Test fun theColoursAreTheTvs() {
        val psv = Themes.spec("psv")
        assertEquals(0xFFE3001BL, psv.activeA)
        assertEquals(0xFF120306L, psv.deep)                 // --deep-rgb: 18,3,6
        val gs = Themes.spec("galatasaray")
        assertEquals(0xFFFDB912L, gs.primary)
        assertEquals(0xFFFFD36BL, gs.titleA)
        Themes.ALL.forEach { assertEquals(it.id, 0xFF000000L, it.bg and 0xFF000000L) }   // opaque
    }

    @Test fun thePictureIsDecodedOnceAtScreenSize() {
        assertEquals(1, Themes.sampleSize(1920, 1080, 1920, 1080))
        assertEquals(1, Themes.sampleSize(1920, 1080, 1080, 2400))     // a portrait phone crops: full size
        assertEquals(2, Themes.sampleSize(1920, 1080, 960, 540))
        assertEquals(4, Themes.sampleSize(1920, 1080, 400, 200))
        assertEquals(1, Themes.sampleSize(0, 0, 100, 100))
    }

    @Test fun theLogoPerTheme() {
        // Android: the crest drawable of a club theme, 0 (Berrie's own logo) for the others
        assertEquals(R.drawable.crest_psv, uk.berrie.tv.ui.common.ThemeRes.crest("psv"))
        assertEquals(R.drawable.crest_galatasaray, uk.berrie.tv.ui.common.ThemeRes.crest("galatasaray"))
        assertEquals(0, uk.berrie.tv.ui.common.ThemeRes.crest("berrie"))
        assertEquals(0, uk.berrie.tv.ui.common.ThemeRes.crest("noir"))
        assertEquals(0, uk.berrie.tv.ui.common.ThemeRes.crest(null))
        // every theme has its card, every picture theme its picture; Berrie keeps the moving light
        Themes.ALL.forEach { t ->
            assertTrue(t.id, uk.berrie.tv.ui.common.ThemeRes.card(t.id) != 0)
            assertEquals(t.id, t.picture, uk.berrie.tv.ui.common.ThemeRes.picture(t.id) != 0)
        }
        assertEquals(Themes.IDS.size, Themes.IDS.map { uk.berrie.tv.ui.common.ThemeRes.card(it) }.toSet().size)
    }
}
