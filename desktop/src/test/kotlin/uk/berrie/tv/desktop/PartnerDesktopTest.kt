package uk.berrie.tv.desktop

import uk.berrie.tv.data.Channel
import uk.berrie.tv.data.SourceLogic
import uk.berrie.tv.data.StreamSource
import uk.berrie.tv.data.StreamUse
import uk.berrie.tv.data.StreamsStatus
import uk.berrie.tv.data.Streams
import uk.berrie.tv.data.groupChannels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A partner channel on the desktop (docs/PARTNER.md): no Cast, no pause live TV; the second screen per server. */
class PartnerDesktopTest {
    private val tr = groupChannels(listOf(Channel(905, 905, "p", "TR: TRT 1", group = "Turkey · TR: Ulusal",
        streams = Streams(direct = "https://tv/live/p.m3u8"), source = "partner", sourceName = "Turkey"))).single()
    private val nl = groupChannels(listOf(Channel(1, 1, "n", "NPO 1", group = "NL", streams = Streams(direct = "https://tv/live/n.m3u8")))).single()

    @Test
    fun `cast and pause are not there for a partner channel, with the reason`() {
        val p = Playing("live", "TR: TRT 1", group = tr, variantId = 905)
        assertNull(CastOf.playing(p))
        assertEquals("Not for Turkey channels", CastOf.partnerWhy(p))
        val l = Playing("live", "NPO 1", group = nl, variantId = 1)
        assertNotNull(CastOf.playing(l))
        assertNull(CastOf.partnerWhy(l))
        assertNull(CastOf.partnerWhy(Playing("recording", "x", recordingId = 3)))
    }

    @Test
    fun `the second screen next to a Dutch channel, Turkish yes, Dutch no`() {
        val use = StreamUse("live", 1, "NPO 1")
        val st = StreamsStatus(2, 1, 1, listOf(use), listOf(StreamSource("local", "", true, 1, 1, 0, listOf(use)), StreamSource("partner", "Turkey", true, 1, 0, 1)))
        assertTrue(SourceLogic.availability(st, tr, playingIds = nl.ids).ok)
        val other = groupChannels(listOf(Channel(2, 2, "e", "ESPN 1", group = "NL"))).single()
        assertEquals("Netherlands stream in use: NPO 1 (watching)", SourceLogic.availability(st, other).reason)
    }
}
