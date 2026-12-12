package uk.berrie.tv.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import uk.berrie.tv.data.ThemeChoice
import uk.berrie.tv.data.ThemeReply
import uk.berrie.tv.data.Themes
import uk.berrie.tv.data.json

/** The TV themes on the desktop: per profile on this computer, the server's shape, the pictures and crests in the app. */
class ThemesDesktopTest {
    @Test fun theThemeIsKeptPerProfile() {
        val main = DesktopSettings(tvTheme = "psv")
        val kid = Personal.merge(main, 7, Personal.view(main, 7).copy(tvTheme = "aurora"))
        assertEquals("psv", Personal.view(kid, 0).tvTheme)
        assertEquals("aurora", Personal.view(kid, 7).tvTheme)
        assertEquals("", Personal.view(kid, 8).tvTheme)                  // a new profile: not chosen yet → berrie
        assertEquals("berrie", Themes.parse(Personal.view(kid, 8).tvTheme))
    }

    @Test fun theServerShape() {
        assertEquals("noir", Themes.of(json.decodeFromString<ThemeReply>("""{"theme":"noir","themes":["berrie","noir"]}""")))
        assertEquals("""{"theme":"galatasaray"}""", json.encodeToString(ThemeChoice.serializer(), Themes.body("galatasaray")))
        assertEquals("berrie", Themes.of(ThemeReply("old-theme")))
    }

    @Test fun everyThemeHasItsPicturesInTheApp() {
        Themes.ALL.forEach { t ->
            assertNotNull(javaClass.getResource("/themes/${t.id}-card.jpg"), t.id)
            if (t.picture) assertNotNull(javaClass.getResource("/themes/${t.id}.jpg"), t.id)
        }
    }

    @Test fun onlyTheClubsHaveACrest() {
        assertNotNull(javaClass.getResource("/themes/psv-logo.png"))
        assertNotNull(javaClass.getResource("/themes/galatasaray-logo.png"))
        assertEquals(listOf("psv", "galatasaray"), Themes.IDS.mapNotNull { Themes.crest(it) })
        assertNull(Themes.crest("berrie"))
    }
}
