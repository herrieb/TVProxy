"""Ears-only: GET /api/app/v1/audio/live/<id> (app/audio.py) with a real ffmpeg."""
import asyncio
import json
import os
import shutil
import sqlite3
import subprocess

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import audio as audio_mod
from app import main as main_mod
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)

pytestmark = pytest.mark.skipif(not shutil.which("ffmpeg") or not shutil.which("ffprobe"),
                                reason="needs ffmpeg")


@pytest.fixture(scope="module")
def sample_ts(tmp_path_factory):
    """30 s of MPEG-TS with a picture and a sound track (small and quick to make)."""
    path = tmp_path_factory.mktemp("ts") / "sample.ts"
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i",
                    "testsrc=size=160x120:rate=25", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                    "-t", "30", "-c:v", "mpeg2video", "-b:v", "200k", "-c:a", "mp2", "-b:a", "128k",
                    "-f", "mpegts", str(path)], check=True)
    return path.read_bytes()


@pytest.fixture
async def provider(sample_ts):
    """A provider that streams the sample TS continuously and counts its connections."""
    state = {"open": 0, "max": 0, "requests": 0}
    step = 188 * 20

    async def stream(request):
        state["requests"] += 1
        state["open"] += 1
        state["max"] = max(state["max"], state["open"])
        resp = web.StreamResponse(headers={"Content-Type": "video/mp2t"})
        await resp.prepare(request)
        try:
            pos = 0
            while True:
                await resp.write(sample_ts[pos:pos + step])
                pos = (pos + step) % len(sample_ts)
                await asyncio.sleep(0.01)
        except (ConnectionError, asyncio.CancelledError):
            pass
        finally:
            state["open"] -= 1
        return resp

    application = web.Application()
    application.router.add_get("/u/p/{slug}", stream)
    server = TestServer(application)
    await server.start_server()
    yield server, state
    await server.close()


def _point_channels_at(stores, server, monkeypatch):
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE channels SET upstream_path = ? || '/u/p/' || slug", (str(server.make_url("")).rstrip("/"),))
    db.commit()
    db.close()


def _sessions(client) -> audio_mod.AudioSessions:
    return next(a for a in client.app._subapps if "audio_sessions" in a)["audio_sessions"]


def _gone(pid: int) -> bool:
    """True when the process no longer exists, not even as a zombie."""
    return not os.path.exists(f"/proc/{pid}")


async def _wait(cond, seconds=10.0):
    for _ in range(int(seconds / 0.05)):
        if cond():
            return True
        await asyncio.sleep(0.05)
    return cond()


async def test_audio_joins_the_tv_stream_and_is_sound_only(app, provider, monkeypatch, tmp_path):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _point_channels_at(stores, server, monkeypatch)
    channel = data["channels"][0]
    tv = await client.get(f"/live/{channel['slug']}.m3u8?token={data['viewer']['token']}")
    assert tv.status == 200
    await tv.content.readexactly(188 * 20)

    audio = await client.get(f"{API}/audio/live/{channel['id']}", headers=H(token))
    assert audio.status == 200
    assert audio.headers["Content-Type"] == "video/mp2t"
    assert audio.headers["Access-Control-Allow-Origin"] == "*"
    got = await asyncio.wait_for(audio.content.readexactly(188 * 200), 20)
    assert state["requests"] == 1 and state["max"] == 1          # one provider connection for both
    sample = tmp_path / "audio.ts"
    sample.write_bytes(got)
    probe = subprocess.run(["ffprobe", "-v", "error", "-show_streams", "-of", "json", str(sample)],
                           capture_output=True, text=True, check=True)
    kinds = sorted(s["codec_type"] for s in json.loads(probe.stdout)["streams"])
    assert kinds == ["audio"]                                     # no picture: -vn -c:a copy
    assert any(s.get("user_agent") == "TVProxy-audio" for s in client.app["active_streams"].list())

    pid = next(iter(_sessions(client).running.values()))["proc"].pid
    audio.close()                                                 # the listener leaves
    assert await _wait(lambda: not _sessions(client).running)
    assert await _wait(lambda: _gone(pid)), "ffmpeg must be killed and reaped"
    # the TV keeps its stream
    await tv.content.readexactly(188 * 50)
    assert state["open"] == 1
    tv.close()
    assert await _wait(lambda: state["open"] == 0)
    assert client.app["stream_hub"].count() == 0


async def test_audio_alone_opens_and_frees_the_provider(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _point_channels_at(stores, server, monkeypatch)
    channel = data["channels"][2]
    audio = await client.get(f"{API}/audio/live/{channel['id']}", headers=H(token))
    assert audio.status == 200
    await asyncio.wait_for(audio.content.readexactly(188 * 50), 20)
    # a TV that starts the same channel joins the audio's provider stream
    tv = await client.get(f"/live/{channel['slug']}.m3u8?token={data['viewer']['token']}")
    await tv.content.readexactly(188 * 10)
    assert state["requests"] == 1
    tv.close()
    pid = next(iter(_sessions(client).running.values()))["proc"].pid
    audio.close()
    assert await _wait(lambda: state["open"] == 0)               # last one out: provider closed
    assert await _wait(lambda: _gone(pid))
    assert client.app["stream_hub"].count() == 0


async def test_at_most_two_sound_only_listeners(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _point_channels_at(stores, server, monkeypatch)
    ids = [c["id"] for c in data["channels"]]
    a = await client.get(f"{API}/audio/live/{ids[0]}", headers=H(token))
    b = await client.get(f"{API}/audio/live/{ids[2]}", headers=H(token))
    assert a.status == 200 and b.status == 200
    c = await client.get(f"{API}/audio/live/{ids[1]}", headers=H(token))
    assert c.status == 503 and (await c.json())["error"]["code"] == "BUSY"
    pids = [s["proc"].pid for s in _sessions(client).running.values()]
    a.close()
    b.close()
    assert await _wait(lambda: not _sessions(client).running)
    assert await _wait(lambda: all(_gone(p) for p in pids))
    assert await _wait(lambda: state["open"] == 0)
    again = await client.get(f"{API}/audio/live/{ids[1]}", headers=H(token))   # a slot is free again
    assert again.status == 200
    again.close()


async def test_signed_link_unknown_channel_and_recording_priority(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _point_channels_at(stores, server, monkeypatch)
    channel = data["channels"][0]
    assert (await client.get(f"{API}/audio/live/{channel['id']}")).status == 401
    assert (await client.get(f"{API}/audio/live/99999", headers=H(token))).status == 404
    r = await client.get(f"{API}/media-link", headers=H(token), params={"path": f"/audio/live/{channel['id']}"})
    assert r.status == 200
    from urllib.parse import urlsplit
    u = urlsplit((await r.json())["url"])
    audio = await client.get(f"{u.path}?{u.query}")               # Media3 / <audio> without a header
    assert audio.status == 200
    await asyncio.wait_for(audio.content.readexactly(188 * 20), 20)
    audio.close()
    assert await _wait(lambda: not _sessions(client).running)
    # a recording on another channel takes the provider connection: no sound-only now
    monkeypatch.setattr(audio_mod, "_other_channel_has_priority", lambda db, slug: asyncio.sleep(0, True))
    r = await client.get(f"{API}/audio/live/{channel['id']}", headers=H(token))
    assert r.status == 409 and (await r.json())["error"]["code"] == "RECORDING"
    assert not _sessions(client).running


def test_ffmpeg_only_copies_the_sound():
    args = audio_mod.ffmpeg_args("pipe:0")
    assert args[args.index("-c:a") + 1] == "copy" and "-vn" in args and "-c:v" not in args
    url = audio_mod.ffmpeg_args("http://prov/x", {"User-Agent": "UA", "Authorization": "Basic x"})
    assert url[url.index("-user_agent") + 1] == "UA" and "Authorization: Basic x\r\n" in url
