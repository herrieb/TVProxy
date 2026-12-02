import asyncio

from app import radio

NOW = 1796215500.0

TRITON = """<?xml version="1.0" encoding="UTF-8"?><nowplaying-info-list><nowplaying-info mountName="TLPSTR11" timestamp="1796215473" type="track">
<property name="cue_time_duration"><![CDATA[209414]]></property><property name="cue_time_start"><![CDATA[1796215473119 ]]></property>
<property name="cue_title"><![CDATA[PERFECT MAN]]></property><property name="track_artist_name"><![CDATA[TEDDY SWIMS]]></property>
</nowplaying-info></nowplaying-info-list>"""

def test_which_streams_have_a_website_source():
    assert radio.web_source("https://playerservices.streamtheworld.com/api/livestream-redirect/TLPSTR18.mp3") == (
        "triton", "https://np.tritondigital.com/public/nowplaying?mountName=TLPSTR18&numberToFetch=1&eventType=track")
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
