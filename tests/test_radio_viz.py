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
