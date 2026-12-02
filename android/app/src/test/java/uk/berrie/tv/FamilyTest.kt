package uk.berrie.tv

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Api
import uk.berrie.tv.data.Family
import uk.berrie.tv.data.PROFILE_HEADER
import uk.berrie.tv.data.Profile
import uk.berrie.tv.data.ProfileBody
import uk.berrie.tv.data.ProfileList
import uk.berrie.tv.data.TimeLeft
import uk.berrie.tv.data.json
import uk.berrie.tv.data.profileCacheDir
import java.io.File

/** Family profiles (app/family.py, webOS test/profiles.test.js): the header, storage keys, time limit, JSON. */
class FamilyTest {
    // the shape of family.listing(): the main profile (id 0) first
    private val listing = """{"items": [
        {"id": 0, "name": "Twan", "kind": "adult", "lang": "nl", "max_age": null, "minutes_per_day": 0, "used_s": 0, "limit_s": 0, "left_s": null},
        {"id": 5, "name": "Noor", "kind": "kid", "lang": "", "max_age": 9, "minutes_per_day": 30, "used_s": 600, "limit_s": 1800, "left_s": 1200}
    ], "pin_set": true}"""

    private val noor = Profile(5, "Noor", "kid", maxAge = 9, minutesPerDay = 30)
    private val sam = Profile(7, "Sam", "adult", lang = "tr")

    @Test fun profilesJsonDecodes() {
        val list = json.decodeFromString(ProfileList.serializer(), listing)
        assertTrue(list.pinSet)
        assertEquals(listOf(0L, 5L), list.items.map { it.id })
        val main = list.items[0]
        assertTrue(main.main); assertFalse(main.kid); assertNull(main.maxAge); assertNull(main.leftS); assertEquals("nl", main.lang)
        val kid = list.items[1]
        assertTrue(kid.kid); assertEquals(9, kid.maxAge); assertEquals(30, kid.minutesPerDay); assertEquals(1200L, kid.leftS)
        // an older server without profiles' language, and the usage answer without a limit
        assertEquals("", json.decodeFromString(Profile.serializer(), """{"id": 3, "name": "X", "kind": "adult"}""").lang)
        assertNull(json.decodeFromString(TimeLeft.serializer(), """{"used_s": 10, "limit_s": 0, "left_s": null}""").leftS)
    }

    @Test fun xProfileHeaderOnlyForAnotherProfile() {
        val api = Api("https://tv.example", "token", File(System.getProperty("java.io.tmpdir")))
        assertNull(api.request("/today").build().header(PROFILE_HEADER))
        api.profileId = 5
        assertEquals("5", api.request("/today").build().header(PROFILE_HEADER))
        assertEquals("Bearer token", api.request("/today").build().header("Authorization"))
        api.profileId = 0
        assertNull(api.request("/channels").build().header(PROFILE_HEADER))
    }

    @Test fun listCopiesPerProfile() {
        val root = File("/cache/api")
        assertEquals(root, profileCacheDir(root, 0))
        assertEquals(File(root, "p5"), profileCacheDir(root, 5))
    }

    @Test fun personalStorageKeys() {
        assertEquals("watch_time", Family.key("watch_time", 0))
        assertEquals("p5.watch_time", Family.key("watch_time", 5))
        assertEquals("p5.subtitle_prefs", Family.key("subtitle_prefs", 5))
        assertEquals("p5.last_channel", Family.key("last_channel", 5))
        assertEquals("p5.recent", Family.key("recent", 5))
        // the device's own settings stay shared
        assertEquals("token_enc", Family.key("token_enc", 5))
        assertEquals("prefer_quality", Family.key("prefer_quality", 5))
        assertEquals("profile", Family.key("profile", 5))
    }

    @Test fun timeLimit() {
        assertTrue(Family.limited(noor))
        assertFalse(Family.limited(noor.copy(minutesPerDay = 0)))
        assertFalse(Family.limited(sam))
        // nothing starts when a kids profile's time is up; unknown or no limit: it plays
        assertTrue(Family.blocked(noor, 0))
        assertFalse(Family.blocked(noor, null))
        assertFalse(Family.blocked(noor, 60))
        assertFalse(Family.blocked(sam, 0))
        assertFalse(Family.blocked(null, 0))
        // the usage answer while playing: warn once at 5 minutes, stop at 0
        assertEquals(Family.Usage.TIME_UP, Family.usage(0, watching = true, warned = true))
        assertEquals(Family.Usage.NONE, Family.usage(0, watching = false, warned = false))
        assertEquals(Family.Usage.WARN, Family.usage(300, watching = true, warned = false))
        assertEquals(Family.Usage.NONE, Family.usage(300, watching = true, warned = true))
        assertEquals(Family.Usage.NONE, Family.usage(1200, watching = true, warned = false))
        assertEquals(Family.Usage.NONE, Family.usage(null, watching = true, warned = false))
        assertEquals(60, Family.reportSeconds(true))
        assertEquals(0, Family.reportSeconds(false))
    }

    @Test fun whoIsWatchingAndThePin() {
        val list = json.decodeFromString(ProfileList.serializer(), listing)
        assertTrue(Family.askAtStart(null, list))
        assertFalse("a kids TV starts without the question", Family.askAtStart(noor, list))
        assertFalse(Family.askAtStart(null, ProfileList(listOf(Profile(0, "Twan")))))
        assertTrue(Family.pinToLeave(noor, pinSet = true))
        assertFalse(Family.pinToLeave(noor, pinSet = false))
        assertFalse(Family.pinToLeave(sam, pinSet = true))
        assertFalse(Family.pinToLeave(null, pinSet = true))
        // the chosen profile after a new list: its new copy, or the main profile when it was deleted
        assertEquals(1200L, Family.refreshed(noor, list)?.leftS)
        assertNull(Family.refreshed(sam, list))
        assertNull(Family.refreshed(null, list))
        assertEquals("Twan", Family.current(null, list).name)
        assertEquals("Noor", Family.current(noor, list).name)
        assertEquals("Me", Family.current(null, null).name)
    }

    @Test fun languageOfTheProfile() {
        val list = json.decodeFromString(ProfileList.serializer(), listing)
        assertEquals("nl", Family.lang(null, list))                 // the main profile's
        assertEquals("tr", Family.lang(sam, list))                  // not in the list (yet): its own
        assertEquals("en", Family.lang(Family.refreshed(noor, list), list))   // none chosen
        assertEquals("nl", Family.lang(noor, null, stored = "nl"))  // before the server answers: kept on the device
        assertEquals("en", Family.lang(noor, null, stored = "xx"))
    }

    private fun encoded(b: ProfileBody): JsonObject = json.parseToJsonElement(json.encodeToString(ProfileBody.serializer(), b)).jsonObject

    @Test fun saveBodies() {
        // as webOS sends it: {name, kind, max_age, minutes_per_day, lang, pin}
        val kid = encoded(Family.body(null, " Noor ", "kid", 9, 60, "en", ""))
        assertEquals(setOf("name", "kind", "max_age", "minutes_per_day", "lang", "pin"), kid.keys)
        assertEquals("\"Noor\"", kid["name"].toString())
        assertEquals("9", kid["max_age"].toString())
        assertEquals("60", kid["minutes_per_day"].toString())
        val adult = encoded(Family.body(null, "Sam", "adult", 9, 60, "tr", "4321"))
        assertEquals("0", adult["max_age"].toString())
        assertEquals("0", adult["minutes_per_day"].toString())
        // the main profile (PUT /profiles/0): only name, lang and pin
        val main = encoded(Family.body(Profile(0, "Twan"), "Twan", "adult", 6, 0, "nl", "4321"))
        assertEquals(setOf("name", "lang", "pin"), main.keys)
    }

    @Test fun describing() {
        assertEquals("Noor (kids, 9+, 30 min a day)", Family.describe(noor))
        assertEquals("Sam", Family.describe(sam))
        assertEquals("🧸", Family.face(noor))
        assertEquals("S", Family.face(sam))
        val list = json.decodeFromString(ProfileList.serializer(), listing)
        assertEquals("Noor (kids, 9+, 30 min a day) · parent PIN set", Family.summary(list))
        assertEquals("Only you · no parent PIN yet", Family.summary(ProfileList(listOf(Profile(0, "Twan")))))
    }
}
