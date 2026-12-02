import asyncio

from app import radio

NOW = 1796215500.0

TRITON = """<?xml version="1.0" encoding="UTF-8"?><nowplaying-info-list><nowplaying-info mountName="TLPSTR11" timestamp="1796215473" type="track">
<property name="cue_time_duration"><![CDATA[209414]]></property><property name="cue_time_start"><![CDATA[1796215473119 ]]></property>
<property name="cue_title"><![CDATA[PERFECT MAN]]></property><property name="track_artist_name"><![CDATA[TEDDY SWIMS]]></property>
</nowplaying-info></nowplaying-info-list>"""

def test_which_streams_have_a_website_source():
    assert radio.web_source("https://playerservices.streamtheworld.com/api/livestream-redirect/TLPSTR18.mp3") == ("triton", "TLPSTR18")
    assert radio.web_source("https://listen.powerapp.com.tr/powerfmadver/mpeg/icecast.audio") == ("power", "powerfm")
    assert radio.web_source("https://icecast.vrtcdn.be/ra2ant-high.mp3") == ("vrt", "radio2-antwerpen")
    assert radio.web_source("https://ssl4.radyotvonline.com/radyohome/palfmhome.stream/playlist.m3u") == ("pal", "3")
    assert radio.web_source("https://dygedge2.radyotvonline.net/kralfm/playlist.m3u8") is None          # its source stands still
    assert radio.web_source("https://28033.live.streamtheworld.com/RADIODECIBEL.mp3")[0] == "triton"
    assert radio.web_source("https://stream.qmusic.nl/qmusic/mp3") is None       # DPG blocks unknown clients
    assert radio.web_source("https://icecast-qmusicnl-cdp.triple-it.nl/Qmusic_nl_nonstop_96.mp3") is None   # has ICY titles
    assert radio.web_source("https://icecast.omroep.nl/radio1-bb-mp3") is None


def test_triton_now_and_over():
    assert radio.parse_triton(TRITON, NOW) == "TEDDY SWIMS - PERFECT MAN"
    assert radio.parse_triton(TRITON, 1796215473 + 209 + 300) == "", "the song ended 5 minutes ago"
    assert radio.parse_triton("<nowplaying-info-list/>", NOW) == "" and radio.parse_triton("not xml", NOW) == ""


def test_now_playing_uses_the_website_when_the_stream_has_no_title(monkeypatch):
    url = "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURK.mp3"
    radio._NOW.clear()
    calls = []

    async def no_icy(u, timeout=8.0):
        return ""

    async def web(u, timeout=8.0):
        calls.append(u)
        return "" if len(calls) > 1 else "Bryan Adams - (Everything I Do) I Do It For You"
    monkeypatch.setattr(radio, "read_now", no_icy)
    monkeypatch.setattr(radio, "read_web", web)
    assert asyncio.run(radio.now_playing(url)) == "Bryan Adams - (Everything I Do) I Do It For You"
    radio._NOW[url] = (0.0, radio._NOW[url][1])                     # the cache ran out; now between songs
    assert asyncio.run(radio.now_playing(url)) == "", "a website source's empty answer is not kept as the old title"
    radio._NOW.clear()


def test_the_website_answers():
    now = 1796216300.0
    assert radio.parse_web("kral", "113", {"CurrentSong": {"SongName": "\ufeffCAN KOÇ", "ArtistName": "GÖKYÜZÜNÜ TUTAMAM"}}, now) == "CAN KOÇ - GÖKYÜZÜNÜ TUTAMAM"
    assert radio.parse_web("kral", "113", {"CurrentSong": {"SongName": "REKLAM", "ArtistName": ""}}, now) == ""
    assert radio.parse_web("eksen", "", {"NowPlayingArtist": "SONIC YOUTH - DIRTY BOOTS", "NowPlayingTrack": ""}, now) == "SONIC YOUTH - DIRTY BOOTS"
    assert radio.parse_web("pal", "2", {"data": [{"station_id": "3", "artist_name": "A", "song_title": "B"},
                                                 {"station_id": "2", "artist_name": "KENAN DOĞULU", "song_title": "BEN"}]}, now) == "KENAN DOĞULU - BEN"
    assert radio.parse_web("power", "powerfm", {"data": {"timeline": [{"artistTitle": "", "songTitle": "Chat Zone"}]}}, now) == "", "a jingle"
    assert radio.parse_web("fenomen", "40", {"response": [{"channel_id": "40", "timeline": [{"artistTitle": "Derya Uluğ", "songTitle": "Şımarık"}]}]}, now) == "Derya Uluğ - Şımarık"
    rp = {"results": {"1": [{"type": "PE_E", "song": True, "artistName": "Slimane", "name": "Première fois",
                             "startTime": "1796216276", "stopTime": "1796216456"}]}}
    assert radio.parse_web("radioplayer", "056/1", rp, now) == "Slimane - Première fois"
    assert radio.parse_web("radioplayer", "056/1", rp, 1796216456 + 600) == "", "that song is long over"
    assert radio.parse_web("ntv", "", {"data": [{"program_name": "A", "is_on_air": False}, {"program_name": "HAVA DURUMU ", "is_on_air": True}]}, now) == "HAVA DURUMU"
    vrt = lambda title, sub, page: {"data": {"page": {"title": page, "player": {"title": title, "subtitle": sub}}}}
    assert radio.parse_web("vrt", "klara", vrt("Strijkkwartet In F", "Maurice Ravel", "Klara"), now) == "Maurice Ravel - Strijkkwartet In F"
    assert radio.parse_web("vrt", "radio1", vrt("Ilse Liebens", "Radio 1", "Radio 1"), now) == "", "the presenter, not a song"
    assert radio.parse_web("vrt", "mnm", vrt("MNM", None, "MNM"), now) == ""
    assert radio.parse_web("kral", "113", None, now) == "" and radio.parse_web("pal", "3", "oops", now) == ""
    assert radio.last_extinf("#EXTM3U\n#EXTINF:10,Murat Boz - Özledim,https://x/c.jpg\nseg1.aac\n") == "Murat Boz - Özledim"
    assert radio.last_extinf("#EXTINF:10,- ZEKIRDEK - PROMO,https://x/c.jpg\n") == "ZEKIRDEK - PROMO"


def test_ad_markers_and_the_station_name_are_not_songs(monkeypatch):
    radio._NOW.clear()
    icy = {}

    async def fake_icy(u, timeout=8.0):
        return icy[u]

    async def no_song(u, timeout=8.0):
        return ""
    monkeypatch.setattr(radio, "read_now", fake_icy)
    monkeypatch.setattr(radio, "read_web", no_song)
    icy["https://icecast-qmusicbe-cdp.triple-it.nl/willy.mp3"] = "adbreak"
    icy["https://icecast-qmusicbe-cdp.triple-it.nl/joe.mp3"] = "ad_start_29885"
    icy["https://icecast.vrtcdn.be/mnm-high.mp3"] = "VRT MNM"
    for u in icy:
        assert asyncio.run(radio.now_playing(u)) == "", u
    radio._NOW.clear()


def test_when_the_song_began_from_the_website():
    assert abs(radio.web_started("triton", "", TRITON, NOW) - 1796215473.119) < 0.01
    power = {"data": {"timeline": [{"artistTitle": "The Cars", "songTitle": "Drive", "duration": 234, "remainingSeconds": 95}]}}
    assert radio.web_started("power", "powerfm", power, NOW) == NOW - 139
    fen = {"response": [{"channel_id": 40, "timeline": []}, {"channel_id": 20, "timeline": [{"elapsedTime": 112}]}]}
    assert radio.web_started("fenomen", "20", fen, NOW) == NOW - 112
    rp = {"results": {"1": [{"type": "PE_E", "song": True, "startTime": "1796215400", "name": "X"}]}}
    assert radio.web_started("radioplayer", "056/1", rp, NOW) == 1796215400
    assert radio.web_started("pal", "3", {"data": []}, NOW) == 0, "Pal does not say"
    assert radio.web_started("triton", "", "not xml", NOW) == 0
    radio._noted("http://s/x", "A - B", 123.0)
    assert radio.song_start("http://s/x", "A - B") == 123.0 and radio.song_start("http://s/x", "C - D") == 0


def test_the_buffer_places_a_song_at_its_known_start(tmp_path, monkeypatch):
    import time as _time

    from app import radio_shift
    b = radio_shift.RadioBuffer("v1", {"id": 1, "stream_url": "http://s/x"})
    monkeypatch.setattr(b, "rate", lambda: 16000.0)
    b.written = 16000 * 100
    b._title("Old - Song", False)                                  # the first: start unknown
    b.written = 16000 * 600                                        # 10 minutes in
    b._title("A - B", False, b._byte_since(_time.time() - 30))     # began 30 s ago (the website)
    songs = b.song_list()
    assert songs[0]["exact"] is False and songs[1]["exact"] is True
    assert abs(songs[1]["at_s"] - 570) < 1
    assert b._byte_since(_time.time() - 3600) is None, "an hour ago: not believable"
    assert b._byte_since(0) is None
    b._title("C - D", False, b._byte_since(_time.time() - 500))   # "began" before A - B: kept after it
    assert b.songs[2][0] > b.songs[1][0]
