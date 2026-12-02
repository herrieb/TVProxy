import asyncio
import shutil
import sqlite3
import subprocess

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import gcast, radio_viz
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)

HAVE_FFMPEG = shutil.which("ffmpeg") is not None


def test_levels_and_parsing():
    assert radio_viz.level("-inf", 0) == 0 and radio_viz.level("nan", 3) == 0 and radio_viz.level("x", 1) == 0
    assert radio_viz.level("-10", 0) == 100 and radio_viz.level("-55", 0) == 0
    assert 0 < radio_viz.level("-40", 3) < radio_viz.level("-25", 3) <= 100
    lines = ["frame:0    pts:0       pts_time:0", *[f"lavfi.astats.{c}.RMS_level=-20" for c in range(1, 9)],
             "frame:1    pts:1102    pts_time:0.0499773", "lavfi.astats.1.RMS_level=-inf", "lavfi.astats.9.RMS_level=-1"]
    got = radio_viz.parse_lines(lines)
    assert [round(t, 2) for t, _ in got] == [0, 0.05]
    assert got[0][1] == [radio_viz.level("-20", c) for c in range(8)] and got[1][1] == [0] * 8


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_the_relay_measures_what_it_sends_in_stream_time(app, tmp_path):  # noqa: F811
    """A 1 kHz tone through the relay with ?viz=: the levels come by stream time, the 720/1440 Hz bands loudest."""
    client, stores, data, token = app
    await stores["settings"].set("public_url", "https://tv.example")
    tone = tmp_path / "tone.mp3"
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "sine=frequency=1000:duration=8",
                    "-ac", "2", "-b:a", "128k", str(tone)], check=True)
    body = tone.read_bytes()

    async def station(request):
        resp = web.StreamResponse(headers={"Content-Type": "audio/mpeg"})
        await resp.prepare(request)
        try:
            for i in range(0, len(body), 8000):          # ~ real time: 128 kbit/s = 16 kB/s
                await resp.write(body[i:i + 8000])
                await asyncio.sleep(0.05)
        except (ConnectionError, asyncio.CancelledError):
            pass
        return resp
    radio_app = web.Application()
    radio_app.router.add_get("/s.mp3", station)
    srv = TestServer(radio_app)
    await srv.start_server()
    try:
        from app import radio as radio_mod
        db = sqlite3.connect(stores["recordings"].path)
        radio_mod.ensure(db)
        db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                   "VALUES ('Tone FM', 'NL', ?, '', '', 1, 0)", (str(srv.make_url("/s.mp3")),))
        sid = db.execute("SELECT MAX(id) FROM radio_stations").fetchone()[0]
        db.commit()
        db.close()
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        assert (await client.get(rel["path"] + "/viz?s=tvabc123&from=0")).status == 404, "nothing before the relay"
        audio = await client.get(rel["path"] + "?viz=tvabc123")
        assert audio.status == 200
        got = b""
        for _ in range(40):
            got += await audio.content.read(16000)
            if len(got) > 60000:
                break
        w = None
        for _ in range(100):
            r = await client.get(rel["path"] + "/viz?s=tvabc123&from=1")
            assert r.status == 200 and r.headers["Access-Control-Allow-Origin"] == "*"
            w = await r.json()
            if len([x for x in w["levels"] if x]) >= 20:
                break
            await asyncio.sleep(0.1)
        assert w["fps"] == 20 and w["bands"] == 8 and w["start"] == 20, w        # from=1 s -> frame 20
        frames = [x for x in w["levels"] if x]
        assert len(frames) >= 20, w
        avg = [sum(f[b] for f in frames) / len(frames) for b in range(8)]
        loudest = max(range(8), key=lambda b: avg[b])
        assert loudest in (3, 4), avg                                             # 720 / 1440 Hz around 1 kHz
        assert avg[0] < avg[loudest] - 30 and avg[7] < avg[loudest] - 30, avg     # bass and treble quiet
        assert (await client.get(rel["path"] + "/viz?s=other1&from=0")).status == 404
        mgr = next(a for a in client.app._subapps if "radio_viz" in a)["radio_viz"]
        proc = mgr["tvabc123"].proc
        # Dimmed on the TV: the meter stops, the sound plays on
        assert (await (await client.get(rel["path"] + "/viz?s=tvabc123&stop=1")).json()) == {"stopped": True}
        assert "tvabc123" not in mgr and proc.returncode is not None
        assert len(await audio.content.read(4000)) > 0, "the sound goes on"
        assert (await client.get(rel["path"] + "/viz?s=tvabc123&from=0")).status == 404
        audio.close()
        for _ in range(100):
            if not mgr:
                break
            await asyncio.sleep(0.05)
        assert not mgr, "the meter ends with the relay"
    finally:
        await srv.close()


async def _tone_station(tmp_path, spec, seconds):
    """An mp3 station (`spec`: a lavfi source) sent at playing speed (128 kbit/s)."""
    tone = tmp_path / "tone.mp3"
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", spec, "-t", str(seconds),
                    "-ac", "2", "-b:a", "128k", str(tone)], check=True)
    body = tone.read_bytes()

    async def station(request):
        resp = web.StreamResponse(headers={"Content-Type": "audio/mpeg"})
        await resp.prepare(request)
        try:
            for i in range(0, len(body), 1600):
                await resp.write(body[i:i + 1600])
                await asyncio.sleep(0.1)
        except (ConnectionError, asyncio.CancelledError):
            pass
        return resp
    radio_app = web.Application()
    radio_app.router.add_get("/s.mp3", station)
    srv = TestServer(radio_app)
    await srv.start_server()
    return srv


async def _station_row(stores, url):
    from app import radio as radio_mod
    db = sqlite3.connect(stores["recordings"].path)
    radio_mod.ensure(db)
    db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
               "VALUES ('Tone FM', 'NL', ?, '', '', 1, 0)", (url,))
    sid = db.execute("SELECT MAX(id) FROM radio_stations").fetchone()[0]
    db.commit()
    db.close()
    return sid


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_pause_and_resume_keep_stream_time_without_reloading(app, tmp_path):  # noqa: F811
    """200 Hz for 5 s, then 3000 Hz. Measuring paused at ~2 s and resumed at ~6 s (Dimmed and back): the
    resumed levels sit at their stream time (the high tone), nothing in between, and the sound never restarts."""
    client, stores, data, token = app
    srv = await _tone_station(tmp_path, "sine=frequency=200:duration=5,apad=pad_dur=0[a];sine=frequency=3000:duration=6[b];"
                              "[a][b]concat=n=2:v=0:a=1", 11)
    try:
        sid = await _station_row(stores, str(srv.make_url("/s.mp3")))
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        audio = await client.get(rel["path"] + "?viz=tvpause1")
        got = bytearray()

        async def listen():
            while chunk := await audio.content.read(4096):
                got.extend(chunk)
        listener = asyncio.create_task(listen())
        viz = rel["path"] + "/viz?s=tvpause1"
        while len(got) < 2 * 16000:
            await asyncio.sleep(0.05)
        assert (await (await client.get(viz + "&pause=1")).json()) == {"measuring": False}
        mgr = next(a for a in client.app._subapps if "radio_viz" in a)["radio_viz"]
        m = mgr["tvpause1"]
        assert 15000 < m.rate < 17000, m.rate                                     # 128 kbit/s = 16000 B/s
        while len(got) < 6 * 16000:
            await asyncio.sleep(0.05)
        assert (await (await client.get(viz + "&resume=1")).json()) == {"measuring": True}
        while len(got) < 9 * 16000:
            await asyncio.sleep(0.05)
        await asyncio.sleep(0.5)
        w = await (await client.get(viz + "&from=0&")).json()
        lv = {w["start"] + i: x for i, x in enumerate(w["levels"])}
        w2 = await (await client.get(viz + "&from=4")).json()
        lv.update({w2["start"] + i: x for i, x in enumerate(w2["levels"])})
        w3 = await (await client.get(viz + "&from=7")).json()
        lv.update({w3["start"] + i: x for i, x in enumerate(w3["levels"])})
        loudest = lambda f: max(range(8), key=lambda b: f[b])                     # noqa: E731
        assert all(lv.get(i) and loudest(lv[i]) in (1, 2) for i in range(5, 30)), "200 Hz at the start"
        assert not any(lv.get(i) for i in range(70, 110)), "nothing measured while paused (Dimmed)"
        after = [lv[i] for i in range(140, 160) if lv.get(i)]
        assert len(after) >= 15, (sorted(k for k, v in lv.items() if v)[-5:], list(m.frames)[-5:], m.active, m.seg_pts,
                                  m.seg_offset, m.seg_bytes, m.total, m.proc.returncode, m.ended)
        assert all(loudest(f) in (5, 6) for f in after), after[:3]                 # 3000 Hz, at its stream time
        listener.cancel()
        audio.close()
    finally:
        await srv.close()


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_started_in_dimmed_measures_only_the_first_seconds(app, tmp_path, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    monkeypatch.setattr(radio_viz.Meter, "CALIBRATE_BYTES", 24 * 1024)
    srv = await _tone_station(tmp_path, "sine=frequency=1000", 8)
    try:
        sid = await _station_row(stores, str(srv.make_url("/s.mp3")))
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        audio = await client.get(rel["path"] + "?viz=tvdim1&dim=1")
        mgr = next(a for a in client.app._subapps if "radio_viz" in a)["radio_viz"]
        for _ in range(40):
            await audio.content.read(4096)
        m = mgr["tvdim1"]
        for _ in range(100):
            if not m.active and m.rate:
                break
            await asyncio.sleep(0.05)
        assert not m.active and 15000 < m.rate < 17000, (m.active, m.rate)
        assert m.proc.returncode is not None, "no ffmpeg running in Dimmed"
        audio.close()
    finally:
        await srv.close()


def test_sniff_tells_the_container_for_a_segment_that_starts_mid_stream():
    from app.radio_viz import sniff
    assert sniff(b"\xff\xfb\x90\x64" + b"\0" * 100) == "mp3"
    assert sniff(b"\xff\xf1\x50\x80" + b"\0" * 100) == "adts"
    assert sniff(b"OggS\0\x02") == "ogg"
    assert sniff((b"\x47" + b"\0" * 187) * 2) == "mpegts"
    tag = b"ID3\x04\x00\x00\x00\x00\x00\x3f" + b"\0" * 63                   # HLS AAC: a small timestamp tag first
    assert sniff(tag + b"\xff\xf1\x50\x80") == "adts"
    assert sniff(b"ID3\x04\x00\x00\x00\x10\x00\x00") == "mp3"               # big tag: an mp3 station
    assert sniff(b"<html>") == ""


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_radio_pause_and_rewind_read_the_buffer(app, tmp_path, monkeypatch):  # noqa: F811
    """The station goes into a buffer once: a second request with &from=<s> starts s seconds into the stream
    (bytes = s x icy-br or measured rate), ?pos=1 tells where live is, &end=1 closes the buffer."""
    from app import radio_shift
    client, stores, data, token = app
    monkeypatch.setattr(radio_shift, "BURST_SECONDS", 0.5)
    srv = await _tone_station(tmp_path, "sine=frequency=1000", 10)
    try:
        sid = await _station_row(stores, str(srv.make_url("/s.mp3")))
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        audio = await client.get(rel["path"] + "?viz=tvshift1")
        assert audio.status == 200
        got = bytearray()
        while len(got) < 4 * 16000:
            got.extend(await audio.content.read(4096))
        reg = next(a for a in client.app._subapps if "radio_shift" in a)["radio_shift"]
        b = reg["tvshift1"]
        pos = await (await client.get(rel["path"] + "/viz?s=tvshift1&pos=1")).json()
        assert 3 < pos["live_s"] < 6 and pos["since_s"] == 0 and not pos["ended"], pos
        assert 15000 < b.rate() < 17000, b.rate()
        back = await client.get(rel["path"] + "?viz=tvshift1&from=2")     # rewound: the same buffer, from 2 s on
        first = await back.content.read(2000)
        assert reg["tvshift1"] is b and b.readers == 2
        at = bytes(got).find(first[:500])
        assert 30000 < at < 34000, at                                    # 2 s x 16000 B/s into the stream
        back.close()
        assert (await (await client.get(rel["path"] + "/viz?s=tvshift1&stop=1&end=1")).json()) == {"stopped": True}
        assert "tvshift1" not in reg and b.ended and not b.folder.exists()
        assert (await client.get(rel["path"] + "/viz?s=tvshift1&pos=1")).status == 404
        audio.close()
    finally:
        await srv.close()
