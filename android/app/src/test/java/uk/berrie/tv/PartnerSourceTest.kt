package uk.berrie.tv

import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.berrie.tv.data.Avail
import uk.berrie.tv.data.Channel
import uk.berrie.tv.data.I18n
import uk.berrie.tv.data.Match
import uk.berrie.tv.data.MatchChannel
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.SourceLogic
import uk.berrie.tv.data.SplitCheck
import uk.berrie.tv.data.SportMatch
import uk.berrie.tv.data.SportLogic
import uk.berrie.tv.data.StreamSource
import uk.berrie.tv.data.StreamUse
import uk.berrie.tv.data.StreamsLogic
import uk.berrie.tv.data.StreamsStatus
import uk.berrie.tv.data.Streams
import uk.berrie.tv.data.TodayLogic
import uk.berrie.tv.data.Upcoming
import uk.berrie.tv.data.groupChannels

/** Two servers (docs/PARTNER.md, docs/API_SPLIT.md 7): per source availability, the picker's states, badges, features. */
class PartnerSourceTest {
    @After fun english() { I18n.lang = "en"; SourceLogic.partnerName = "" }

    private val json = Json { ignoreUnknownKeys = true }

    private fun ch(id: Long, name: String, partner: Boolean = false) = Channel(id, id.toInt(), "s$id", name,
        group = if (partner) "Turkey · TR: Spor" else "NL: Sport", streams = Streams(direct = "https://tv/live/s$id.m3u8?token=x"),
        source = if (partner) "partner" else "local", sourceName = if (partner) "Turkey" else "")

    private val npo = groupChannels(listOf(ch(1, "NPO 1"))).single()
    private val espn = groupChannels(listOf(ch(2, "ESPN 1"))).single()
    private val bein = groupChannels(listOf(ch(905, "TR: beIN Sports 1", partner = true))).single()
    private val trt = groupChannels(listOf(ch(906, "TR: TRT 1", partner = true))).single()

    private fun use(id: Long, name: String, kind: String = "live", source: String = "local", title: String? = null) =
        StreamUse(kind, id, name, title = title, source = source)

    /** The Pi's own stream and srv01's: one each. */
    private fun status(local: List<StreamUse> = emptyList(), partner: List<StreamUse> = emptyList(), reachable: Boolean = true): StreamsStatus {
        val l = StreamSource("local", "", true, 1, local.size, maxOf(0, 1 - local.size), local)
        val p = StreamSource("partner", "Turkey", reachable, if (reachable) 1 else 0, partner.size, if (reachable) maxOf(0, 1 - partner.size) else 0, partner)
        return StreamsStatus(l.total + p.total, local.size + partner.size, l.free + p.free, local + partner, listOf(l, p))
    }

    @Test fun `the server's json with sources and source per use and channel`() {
        val st = json.decodeFromString(StreamsStatus.serializer(), """{"total": 2, "in_use": 1, "free": 1,
            "uses": [{"kind": "live", "channel_id": 905, "channel": "TR: TRT 1", "title": null, "who": null, "mine": false, "viewers": 1, "since": 1.0, "source": "partner"}],
            "sources": [{"source": "local", "name": "", "reachable": true, "total": 1, "in_use": 0, "free": 1, "uses": []},
              {"source": "partner", "name": "Turkey", "reachable": true, "total": 1, "in_use": 1, "free": 0, "uses": [{"kind": "live", "channel_id": 905, "channel": "TR: TRT 1", "source": "partner"}]}]}""")
        assertEquals(2, st.sources.size)
        assertEquals("partner", st.uses.single().source)
        assertEquals(0, SourceLogic.sourceOf(st, "partner")!!.free)
        val c = json.decodeFromString(Channel.serializer(), """{"id": 905, "number": 905, "slug": "partner-905", "name": "TR: TRT 1",
            "group": "Turkey · TR: Ulusal", "source": "partner", "source_name": "Turkey", "streams": {"ts": "", "direct": "https://tv/live/partner-905.m3u8?token=x"}}""")
        assertTrue(SourceLogic.isPartner(c.source)); assertEquals("Turkey", c.sourceName)
        // an older server: no source fields at all
        val old = json.decodeFromString(Channel.serializer(), """{"id": 1, "number": 1, "slug": "a", "name": "NPO 1"}""")
        assertEquals("local", old.source)
        assertEquals("partner", json.decodeFromString(Recording.serializer(), """{"id": 3, "title": "x", "start": 1, "end": 2, "source": "partner"}""").source)
        assertEquals("partner", json.decodeFromString(Upcoming.serializer(), """{"kind": "recording", "title": "x", "source": "partner"}""").source)
        assertEquals("partner", json.decodeFromString(MatchChannel.serializer(), """{"channel_id": 905, "name": "x", "source": "partner"}""").source)
    }

    @Test fun `Dutch next to Turkish works, two Dutch need two Pi streams`() {
        val st = status(local = listOf(use(1, "NPO 1")))                 // NPO 1 plays in the first screen
        assertEquals(Avail.FREE, SourceLogic.availability(st, bein, playingIds = npo.ids).avail)
        assertEquals(SplitCheck.Ok, StreamsLogic.check(st, bein.ids, false, bein.source))
        val e = SourceLogic.availability(st, espn, playingIds = npo.ids)
        assertEquals(Avail.BUSY, e.avail); assertFalse(e.ok)
        assertEquals("Netherlands stream in use: NPO 1 (watching)", e.reason)
        assertTrue(StreamsLogic.check(st, espn.ids, false, espn.source) is SplitCheck.Busy)
        // the top-level free (1) would have said yes: the per source answer is what counts
        assertEquals(1, st.free)
    }

    @Test fun `picker states and reasons`() {
        val st = status(local = listOf(use(2, "ESPN 1", "recording")), partner = listOf(use(906, "TR: TRT 1", source = "partner")))
        assertEquals(Avail.PLAYING, SourceLogic.availability(st, npo, playingIds = npo.ids).avail)
        assertEquals("Netherlands stream in use: ESPN 1 (recording)", SourceLogic.availability(st, npo).reason)
        val shared = SourceLogic.availability(st, trt)
        assertEquals(Avail.SHARED, shared.avail); assertTrue(shared.ok)
        assertEquals("Turkey stream in use: TR: TRT 1 (watching)", SourceLogic.availability(st, bein).reason)
        val down = SourceLogic.availability(status(reachable = false), bein)
        assertEquals(Avail.UNREACHABLE, down.avail); assertEquals("Turkey is not reachable", down.reason)
        assertEquals(Avail.DEVICE, SourceLogic.availability(st, bein, deviceCannot = true).avail)
        assertEquals(Avail.UNKNOWN, SourceLogic.availability(null, bein).avail)
        assertTrue(SourceLogic.availability(null, bein).ok)
        // no partner (an older server or none set up): one stream = no split screen, the old messages
        val one = StreamsStatus(total = 1, inUse = 1, free = 0, uses = listOf(use(1, "NPO 1")))
        assertEquals(Avail.ONE_STREAM, SourceLogic.availability(one, espn).avail)
        val two = StreamsStatus(total = 2, inUse = 2, free = 0, uses = listOf(use(1, "NPO 1"), use(3, "RTL 4")))
        assertEquals("Both streams are in use: NPO 1 (watching), RTL 4 (watching).", SourceLogic.availability(two, espn).reason)
        // partner channel while the partner is off: its source is missing
        assertEquals(Avail.UNREACHABLE, SourceLogic.availability(two, bein).avail)
        // the playable ones first, each part in its order
        val rows = SourceLogic.playableFirst(listOf(npo, espn, bein, trt)) { SourceLogic.availability(st, it) }
        assertEquals(listOf(espn, trt, npo, bein), rows.map { it.first })     // ESPN 1 records: shared
    }

    @Test fun `zapping a screen of the split frees its own stream`() {
        val st = status(local = listOf(use(1, "NPO 1")), partner = listOf(use(905, "TR: beIN Sports 1", source = "partner")))
        assertEquals(Avail.BUSY, SourceLogic.availability(st, espn).avail)
        assertEquals(Avail.FREE, SourceLogic.availability(st, espn, freeing = "local").avail)
        assertEquals(Avail.BUSY, SourceLogic.availability(st, trt, freeing = "local").avail)
    }

    @Test fun `watch next to needs a stream per server, two of one server need two`() {
        assertEquals(Avail.FREE, SourceLogic.pair(status(), npo.ids, "local", bein.ids, "partner").avail)
        val p = SourceLogic.pair(status(), npo.ids, "local", espn.ids, "local")
        assertEquals(Avail.BUSY, p.avail)
        // the first one open already (shared): only the second needs a stream
        assertEquals(Avail.FREE, SourceLogic.pair(status(local = listOf(use(1, "NPO 1"))), npo.ids, "local", bein.ids, "partner").avail)
        assertEquals(Avail.UNREACHABLE, SourceLogic.pair(status(reachable = false), npo.ids, "local", bein.ids, "partner").avail)
        assertEquals(Avail.SHARED, SourceLogic.pair(status(local = listOf(use(1, "NPO 1")), partner = listOf(use(905, "b", source = "partner"))),
            npo.ids, "local", bein.ids, "partner").avail)
    }

    @Test fun `free now header, refused per source`() {
        val st = status(local = listOf(use(1, "NPO 1")))
        assertEquals("Free now: Turkey (1) · Netherlands (0)", SourceLogic.freeLine(st))
        assertEquals("Free now: Netherlands (1) · Turkey (–)", SourceLogic.freeLine(status(reachable = false)))
        assertTrue(StreamsLogic.refused(st, espn.ids, "local"))
        assertFalse(StreamsLogic.refused(st, bein.ids, "partner"))
        assertFalse(StreamsLogic.refused(st, npo.ids, "local"))
        assertEquals("Netherlands stream in use: NPO 1 (watching).", StreamsLogic.refusedMessage(st, "local"))
        assertEquals("Turkey is not reachable", StreamsLogic.refusedMessage(status(reachable = false), "partner"))
        I18n.lang = "nl"
        assertTrue(SourceLogic.freeLine(st).startsWith("Nu vrij: "))
    }

    @Test fun `badges`() {
        assertEquals("🇹🇷", SourceLogic.badge("partner", "Turkey"))
        assertEquals("🇳🇱", SourceLogic.badge("local", ""))
        assertEquals("Kuzey", SourceLogic.badge("partner", "Kuzey"))
        assertEquals("", SourceLogic.rowBadge(npo))
        assertEquals("🇹🇷", SourceLogic.rowBadge(bein))
        assertEquals("🇹🇷 TR: TRT 1", SourceLogic.withBadge(SourceLogic.rowBadge(trt), "TR: TRT 1"))
        assertEquals("", SourceLogic.recordingBadge("local"))
        // match channels and recordings carry only "partner": the name the channel list gave
        SourceLogic.partnerName = ""
        assertEquals("Partner server", SourceLogic.recordingBadge("partner"))
        groupChannels(listOf(ch(905, "TR: beIN Sports 1", partner = true)))
        assertEquals("🇹🇷", SourceLogic.recordingBadge("partner"))
        val m = SportMatch(id = "x", channels = listOf(MatchChannel(905, "TR: beIN Sports 1", source = "partner"), MatchChannel(2, "ESPN 1")))
        assertEquals("🇹🇷 TR: beIN Sports 1 +1", SportLogic.channelLine(m))
        assertEquals("🇹🇷 TR: beIN Sports 1, ESPN 1", SportLogic.channelsWithTime(m))
        assertEquals("🇹🇷 TR: beIN Sports 1", TodayLogic.matchChannels(Match(title = "t", channels = listOf(MatchChannel(905, "TR: beIN Sports 1", source = "partner")))))
        // the partner's channels never join a Dutch channel of the same name (their group starts with the name)
        assertEquals(2, groupChannels(listOf(ch(1, "beIN Sports 1"), ch(905, "beIN Sports 1", partner = true))).size)
    }

    @Test fun `features a partner channel does not have, HLS, its recordings`() {
        assertEquals("Not for Turkey channels", SourceLogic.unsupported(bein.variants.single()))
        assertNull(SourceLogic.unsupported(npo.variants.single()))
        assertNull(SourceLogic.unsupported(null))
        assertTrue(SourceLogic.liveHls(bein.variants.single()))
        assertFalse(SourceLogic.liveHls(npo.variants.single()))
        assertTrue(SourceLogic.onServer("partner")); assertTrue(SourceLogic.onServer("server")); assertFalse(SourceLogic.onServer("home"))
        I18n.lang = "tr"
        assertFalse(SourceLogic.unsupported(bein.variants.single())!!.startsWith("Not for"))
    }
}
