"""Lyrics for the radio (app/lyrics.py) and the song marks of the radio buffer (app/radio_shift.py)."""
import asyncio
import shutil
import sqlite3

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import lyrics, radio_shift
from tests.test_app_api import API, H, app  # noqa: F401
from tests.test_radio_viz import _station_row

HAVE_FFMPEG = shutil.which("ffmpeg") is not None


def test_parsing_and_cleaning():
    assert lyrics.split_title("Queen - Bohemian Rhapsody") == ("Queen", "Bohemian Rhapsody")
    assert lyrics.split_title("Tarkan – Şımarık") == ("Tarkan", "Şımarık")
    assert lyrics.split_title("Just a jingle") == ("", "Just a jingle")
    assert lyrics.clean("Levitating (Radio Edit)") == "Levitating"
    assert lyrics.clean("Stay feat. Justin Bieber") == "Stay"
    assert lyrics.clean("Yellow [Remastered 2009]") == "Yellow"
    assert lyrics.parse_lrc("[00:12.50] Is this the real life?\n[00:17.00][01:30.00] Chorus\nno time\n[00:20.1]") == [
        (12.5, "Is this the real life?"), (17.0, "Chorus"), (20.1, ""), (90.0, "Chorus")]
    items = [{"id": 1, "artistName": "Queen", "trackName": "Bohemian Rhapsody", "plainLyrics": "x"},
             {"id": 2, "artistName": "Queen", "trackName": "Bohemian Rhapsody", "syncedLyrics": "[00:01.00] x"},
             {"id": 3, "artistName": "Someone", "trackName": "Other", "syncedLyrics": "[00:01.00] y"}]
    assert lyrics._best(items, "Queen", "Bohemian Rhapsody (Remastered 2011)")["id"] == 2, "timed first"
    assert lyrics._best(items, "ABBA", "Waterloo") is None, "nothing like it: no lyrics rather than wrong ones"


async def test_lookup_asks_lrclib_once_and_keeps_it(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    asked = []

    async def search(request):
        asked.append(dict(request.query))
        if request.query.get("track_name") == "Bohemian Rhapsody":
            return web.json_response([{"id": 7, "artistName": "Queen", "trackName": "Bohemian Rhapsody", "duration": 355,
                                       "syncedLyrics": "[00:00.50] Is this the real life?\n[00:04.00] Is this just fantasy?",
                                       "plainLyrics": "Is this the real life?\nIs this just fantasy?"}])
        return web.json_response([])
    fake = web.Application()
    fake.router.add_get("/api/search", search)
    srv = TestServer(fake)
    await srv.start_server()
    monkeypatch.setattr(lyrics, "API", str(srv.make_url("/api/search")))
    try:
        r = await (await client.get(f"{API}/lyrics?title=Queen - Bohemian Rhapsody", headers=H(token))).json()
        assert r["found"] and r["lines"] == [[0.5, "Is this the real life?"], [4.0, "Is this just fantasy?"]], r
        assert r["duration_s"] == 355 and r["artist"] == "Queen"
        again = await (await client.get(f"{API}/lyrics?title=Queen - Bohemian Rhapsody (Radio Edit)", headers=H(token))).json()
        assert again["lines"] == r["lines"] and len(asked) == 1, "kept on the Pi: LRCLIB asked once"
        none = await (await client.get(f"{API}/lyrics?title=Nobody - Nothing", headers=H(token))).json()
        assert not none["found"] and none["lines"] == []
        n = len(asked)
        await client.get(f"{API}/lyrics?title=Nobody - Nothing", headers=H(token))
        assert len(asked) == n, "not found: not asked again within the week"
        assert (await client.get(f"{API}/lyrics?title=", headers=H(token))).status == 400
        assert (await client.get(f"{API}/lyrics?title=x")).status == 401
        db = sqlite3.connect(stores["recordings"].path)
        assert db.execute("SELECT COUNT(*) FROM lyrics WHERE found = 1").fetchone()[0] == 1
        db.close()
    finally:
        await srv.close()


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_the_buffer_notes_title_changes_in_stream_time_and_strips_them(app, monkeypatch):  # noqa: F811
    """An ICY station (metadata every 1600 bytes) with a title change after 8000 audio bytes: the TV gets pure audio,
    and the song list says where in the stream each title began."""
    client, stores, data, token = app
    monkeypatch.setattr(radio_shift, "BURST_SECONDS", 0.1)
    metaint = 1600
    audio = bytes(range(256)) * 100                     # 25600 bytes "audio"

    def block(title):
        m = f"StreamTitle='{title}';".encode()
        m += b"\0" * (-len(m) % 16)
        return bytes([len(m) // 16]) + m

    async def station(request):
        assert request.headers.get("Icy-MetaData") == "1"
        resp = web.StreamResponse(headers={"Content-Type": "audio/mpeg", "icy-metaint": str(metaint), "icy-br": "128"})
        await resp.prepare(request)
        for i in range(0, len(audio), metaint):
            await resp.write(audio[i:i + metaint])
            title = "Queen - Bohemian Rhapsody" if i + metaint <= 8000 else "ABBA - Waterloo"
            await resp.write(block(title) if i % (metaint * 2) == 0 or i + metaint == 8000 else b"\0")
            await asyncio.sleep(0.02)
        await asyncio.sleep(5)
        return resp
    st = web.Application()
    st.router.add_get("/s.mp3", station)
    srv = TestServer(st)
    await srv.start_server()
    try:
        sid = await _station_row(stores, str(srv.make_url("/s.mp3")))
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        resp = await client.get(rel["path"] + "?viz=tvlyr001")
        got = b""
        while len(got) < len(audio):
            chunk = await resp.content.read(4096)
            if not chunk:
                break
            got += chunk
        assert got == audio, "the metadata blocks are taken out of the sound"
        pos = await (await client.get(rel["path"] + "/viz?s=tvlyr001&pos=1")).json()
        assert [(s["title"], s["at_s"], s["exact"]) for s in pos["songs"]] == [
            ("Queen - Bohemian Rhapsody", 0.1, False), ("ABBA - Waterloo", 0.7, True)], pos   # after 1600 / 11200 B at 16 kB/s
        resp.close()
        await client.get(rel["path"] + "/viz?s=tvlyr001&stop=1&end=1")
    finally:
        await srv.close()
