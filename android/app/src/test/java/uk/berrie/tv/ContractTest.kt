package uk.berrie.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.ApiErrorBody
import uk.berrie.tv.data.AppRelease
import uk.berrie.tv.data.ChannelPage
import uk.berrie.tv.data.CreatedRecording
import uk.berrie.tv.data.DeviceList
import uk.berrie.tv.data.GuidePage
import uk.berrie.tv.data.Library
import uk.berrie.tv.data.LoginResponse
import uk.berrie.tv.data.Me
import uk.berrie.tv.data.NowNextPage
import uk.berrie.tv.data.ProgrammeList
import uk.berrie.tv.data.RuleList
import uk.berrie.tv.data.StreamStatus
import uk.berrie.tv.data.SystemInfo
import uk.berrie.tv.data.UpcomingList
import uk.berrie.tv.data.ViewerList
import uk.berrie.tv.data.groupChannels
import uk.berrie.tv.data.json

/**
 * Real server responses (written by tests/test_app_contract.py) must decode
 * with the app's models. Refresh: DUMP_APP_FIXTURES=1 pytest tests/test_app_contract.py
 */
class ContractTest {
    private fun read(name: String) = javaClass.getResource("/api/$name.json")!!.readText()

    @Test fun everyResponseDecodes() {
        val me = json.decodeFromString<Me>(read("me"))
        assertEquals("owner", me.account.role)
        assertTrue(me.server.liveTsRelay)
        val channels = json.decodeFromString<ChannelPage>(read("channels"))
        assertEquals(3, channels.total)
        assertEquals(2, groupChannels(channels.items).size)            // ESPN 1 FHD + HD fold into one
        assertTrue(channels.items.first().streams.ts.endsWith(".ts"))
        assertEquals(3, json.decodeFromString<GuidePage>(read("guide")).items.size)
        assertTrue(json.decodeFromString<NowNextPage>(read("guide_now")).items.first().now != null)
        assertEquals("Eredivisie: PSV - AZ", json.decodeFromString<ProgrammeList>(read("search")).items.first().title)
        json.decodeFromString<StreamStatus>(read("status"))
        val lib = json.decodeFromString<Library>(read("library")).items.first()
        assertEquals(1880L, lib.markers.first().byte)
        assertEquals(listOf("server", "home"), lib.sources.map { it.where })
        assertEquals(600.0, lib.resumeAt!!, 0.1)
        assertEquals(listOf("channel_switched"), lib.badges)
        assertTrue(json.decodeFromString<UpcomingList>(read("upcoming")).items.isNotEmpty())
        assertEquals("PSV", json.decodeFromString<RuleList>(read("rules")).items.first().name)
        assertTrue(json.decodeFromString<DeviceList>(read("devices")).items.any { it.current })
        assertEquals("twan", json.decodeFromString<ViewerList>(read("viewers")).items.first().name)
        assertTrue(json.decodeFromString<SystemInfo>(read("system")).services.containsKey("tv-proxy"))
        assertEquals(2, json.decodeFromString<AppRelease>(read("app_latest")).code)
        json.decodeFromString<CreatedRecording>(read("recording_created"))
        assertEquals("tv", json.decodeFromString<LoginResponse>(read("login")).device.platform)
        assertEquals("VALIDATION_ERROR", json.decodeFromString<ApiErrorBody>(read("error")).error.code)
    }
}

/** The key of the Adult section goes with every request of that section. */
class AdultKeyTest {
    private fun api() = uk.berrie.tv.data.Api("https://tv.berrie.uk", "tok", java.io.File("/tmp"))

    @org.junit.Test fun theKeyGoesWithEveryRequestOfTheAdultSection() {
        val api = api()
        api.adultKey = "thekey"
        assertEquals("thekey", api.request("/adult/items").build().header("X-Adult-Key"))
        // the media link for a file of that section goes through another path
        assertEquals("thekey", api.request("/media-link?path=%2Fadult%2Ffile%2F7").build().header("X-Adult-Key"))
        // and nowhere else
        assertEquals(null, api.request("/today").build().header("X-Adult-Key"))
        assertEquals(null, api.request("/media-link?path=%2Ffilms").build().header("X-Adult-Key"))
    }
}
