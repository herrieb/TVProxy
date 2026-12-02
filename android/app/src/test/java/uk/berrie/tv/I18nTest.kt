package uk.berrie.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.I18nRows
import uk.berrie.tv.data.T
import uk.berrie.tv.ui.common.Fmt
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** G6 (webOS test/i18n.test.js): every T("…") text in the app has a Dutch and a Turkish row. */
class I18nTest {
    @After fun english() { I18n.lang = "en" }

    private val placeholder = Regex("""%(?:\d+\$)?s""")
    private fun values(s: String): List<String> {
        val found = placeholder.findAll(s).map { it.value }.toList()
        return if (found.any { '$' in it }) found.sorted() else found.indices.map { "%${it + 1}\$s" }
    }

    @Test fun `every row has three languages, no English text twice, the same values`() {
        val seen = HashSet<String>()
        for (r in I18nRows.ROWS) {
            assertEquals(r[0], 3, r.size)
            assertTrue("twice: ${r[0]}", seen.add(r[0]))
            if (r[0] != " any more") assertTrue("a language is missing: ${r[0]}", r[1].isNotEmpty() && r[2].isNotEmpty())
            assertEquals("values in Dutch: ${r[0]}", values(r[0]), values(r[1]))
            assertEquals("values in Turkish: ${r[0]}", values(r[0]), values(r[2]))
        }
        assertTrue(I18nRows.ROWS.size > 400)
    }

    private fun sources(): File =
        listOf(File("src/main/java"), File("app/src/main/java"), File("android/app/src/main/java")).first { it.isDirectory }

    private val call = Regex("""(?<![\w])T\(\s*"((?:[^"\\\n]|\\.)*)"""")

    private fun unescape(s: String): String = Regex("""\\(u[0-9a-fA-F]{4}|.)""").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.length == 5 -> e.substring(1).toInt(16).toChar().toString()
            e == "n" -> "\n"; e == "t" -> "\t"
            else -> e
        }
    }

    @Test fun `every T() text in the Android sources has a row`() {
        val known = I18nRows.ROWS.map { it[0] }.toSet()
        val missing = ArrayList<String>()
        var count = 0
        sources().walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "I18nRows.kt" }.forEach { f ->
            // comments may show T("…") as an example
            val code = f.readLines().joinToString("\n") { l -> l.trimStart().let { if (it.startsWith("*") || it.startsWith("/*") || it.startsWith("//")) "" else l } }
            call.findAll(code).forEach { m ->
                val raw = m.groupValues[1]
                count++
                if (Regex("""(?<!\\)\$[\w{]""").containsMatchIn(raw)) missing += "${f.name}: a \$template in T(\"$raw\") (use %s)"
                else if (unescape(raw) !in known) missing += "${f.name}: T(\"$raw\")"
            }
        }
        assertEquals("texts without a row (add them to android/scripts/i18n/android-*.tsv, run gen.py)", emptyList<String>(), missing)
        assertTrue("T() texts found: $count", count > 300)
    }

    @Test fun `the language switches, unknown texts stay English, values fill in`() {
        assertEquals("Today", T("Today"))
        I18n.lang = "nl"
        assertEquals("Vandaag", T("Today"))
        assertEquals("Not a known text", T("Not a known text"))
        I18n.lang = "tr"
        assertEquals("Bugün", T("Today"))
        assertEquals("1 sa 5 dk", T("%s h %s min", 1, 5))
        I18n.lang = "xx"
        assertEquals("en", I18n.lang)
        assertEquals("b a", I18n.fill("%2\$s %1\$s", arrayOf("a", "b")))
        assertEquals("100% a", I18n.fill("100% %s", arrayOf("a")))
    }

    @Test fun `days and months in the profile's language`() {
        val zone = ZoneId.of("Europe/Amsterdam")
        val t = LocalDate.now(zone).plusDays(10).atTime(20, 0).atZone(zone).toEpochSecond().toDouble()
        I18n.lang = "nl"
        val nl = Fmt.dayTime(t, zone)
        I18n.lang = "tr"
        val tr = Fmt.dayTime(t, zone)
        val d = LocalDate.now(zone).plusDays(10)
        assertTrue(nl, nl.startsWith(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, I18n.locale("nl"))))
        assertTrue(tr, tr.startsWith(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, I18n.locale("tr"))))
        I18n.lang = "nl"
        assertTrue(Fmt.dayTime(LocalDate.now(zone).atTime(12, 0).atZone(zone).toEpochSecond().toDouble(), zone).startsWith("Vandaag "))
    }
}
