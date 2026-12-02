package uk.berrie.tv.desktop

import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.T
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The desktop texts come in English, Dutch and Turkish (android/scripts/i18n/desktop-ui.tsv, through I18nRows.kt). */
class DesktopI18nTest {
    @AfterTest fun back() { I18n.lang = "en" }

    @Test
    fun `desktop texts follow the language`() {
        I18n.lang = "nl"
        assertEquals("Volledig scherm", T("Full screen"))
        assertEquals("Seizoen 3", T("Season %s", 3))
        I18n.lang = "tr"
        assertEquals("Takip et", T("Follow"))
        I18n.lang = "en"
        assertEquals("Full screen", T("Full screen"))
    }
}
