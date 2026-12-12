"""Films with DTS sound on an LG TV: the sound converted to AC3 on the fly, from any start (seeking)."""
import json
import shutil
import sqlite3
import subprocess

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import vod_audio
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)

HAVE_FFMPEG = shutil.which("ffmpeg") is not None and shutil.which("ffprobe") is not None


def test_probe_parsing_and_the_ffmpeg_command():
    data = {"streams": [{"codec_type": "video", "codec_name": "h264"}, {"codec_type": "audio", "codec_name": "dts"},
                        {"codec_type": "audio", "codec_name": "ac3"}], "format": {"duration": "5913.77"}}
    assert vod_audio.parse_probe(data) == ("dts", 5913.77)
    assert vod_audio.parse_probe({}) == ("", 0.0)
    args = vod_audio.convert_args("http://p/movie/u/p/1.mkv", {"User-Agent": "TV", "Authorization": "Basic x"}, 600)
    assert args[args.index("-ss") + 1] == "600.000" and args.index("-ss") < args.index("-i")      # jumps in the file
    assert args[args.index("-c:v") + 1] == "copy" and args[args.index("-c:a") + 1] == "ac3"
    assert args[args.index("-headers") + 1] == "Authorization: Basic x\r\n"
    assert "-ss" not in vod_audio.convert_args("u", {}, 0)
    assert args[args.index("-f") + 1] == "mpegts"          # the LG TV showed no picture from a live Matroska stream
    assert vod_audio.CONVERT >= {"dts", "truehd"} and "ac3" not in vod_audio.CONVERT and "aac" not in vod_audio.CONVERT


@pytest.mark.skipif(not HAVE_FFMPEG, reason="needs ffmpeg")
async def test_a_dts_film_plays_with_ac3_sound_from_any_point(app, tmp_path):  # noqa: F811
    client, stores, data, token = app
    film = tmp_path / "film.mkv"
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=10",
                    "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "12", "-c:v", "mpeg4",
                    "-c:a", "dca", "-strict", "-2", "-ac", "2", str(film)], check=True)
    asked = []

    async def serve(request):
        asked.append(request.headers.get("Range", ""))
        return web.FileResponse(film)
    srv = web.Application(); srv.router.add_get("/movie/u/p/9.mkv", serve)
    server = TestServer(srv); await server.start_server()
    try:
        first = (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]
        ch = next(c for c in first if c["name"] == "NL: ESPN 1 HD")
        d = sqlite3.connect(stores["recordings"].path)
        d.execute("UPDATE channels SET display_name='NL: Dts Film - 2001', description='Movies: NL', upstream_path=? "
                  "WHERE id=?", (str(server.make_url("/movie/u/p/9.mkv")), ch["id"]))
        d.commit()
        info = await (await client.get(f"{API}/vod/{ch['id']}/info", headers=H(token))).json()
        assert info["audio"] == "dts" and info["convert"] is True and 11 < info["duration_s"] < 13
        n = len(asked)
        assert (await (await client.get(f"{API}/vod/{ch['id']}/info", headers=H(token))).json()) == info
        assert len(asked) == n                                    # asked once, then kept
        # a jump to second 7 (signed link, as the TV's <video> plays it)
        link = await (await client.get(f"{API}/media-link?path=" + f"/vod/{ch['id']}/film.ts%3Faudio%3Dac3%26start%3D7",
                                       headers=H(token))).json()
        r = await client.get(API + link["url"].split("/api/app/v1", 1)[1])
        assert r.status == 200 and r.headers["Content-Type"] == "video/mp2t"
        out = tmp_path / "out.mkv"
        out.write_bytes(await r.read())
        p = json.loads(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,codec_name",
                                       "-show_entries", "packet=pts_time", "-select_streams", "v", "-of", "json", str(out)],
                                      capture_output=True, text=True, check=True).stdout)
        assert [(s["codec_type"], s["codec_name"]) for s in p["streams"]] == [("video", "mpeg4")]
        times = [float(x["pts_time"]) for x in p["packets"] if x.get("pts_time") not in (None, "N/A")]
        assert min(times) < 0.5 and 4 < max(times) < 6.5            # the film from second 7 on, its clock from 0
        a = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "stream=codec_name",
                            "-of", "csv=p=0", str(out)], capture_output=True, text=True, check=True).stdout.strip()
        assert set(a.split()) == {"ac3"}
        # without ?audio: passed through as before
        r = await client.get(f"{API}/vod/{ch['id']}", headers=H(token))
        assert r.status == 200 and await r.read() == film.read_bytes()
    finally:
        await server.close()
