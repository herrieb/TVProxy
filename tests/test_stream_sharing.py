"""tv-proxy shares one provider stream per channel (main.handle_playlist + sharing.py)."""
import asyncio

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import main as main_mod


@pytest.fixture
async def provider():
    """A provider that streams continuous 'TS' and counts open connections."""
    state = {"open": 0, "max": 0, "requests": 0}

    async def stream(request):
        state["requests"] += 1
        state["open"] += 1
        state["max"] = max(state["max"], state["open"])
        resp = web.StreamResponse(headers={"Content-Type": "video/mp2t"})
        await resp.prepare(request)
        try:
            for i in range(10_000):
                await resp.write(bytes([0x47]) + bytes([i % 256]) * 187)
                await asyncio.sleep(0.005)
        except (ConnectionError, asyncio.CancelledError):
            pass
        finally:
            state["open"] -= 1
        return resp

    app = web.Application()
    app.router.add_get("/u/p/{slug}", stream)
    server = TestServer(app)
    await server.start_server()
    yield server, state
    await server.close()


async def test_recorder_joins_the_stream_the_tv_is_watching(full_app, provider, monkeypatch):
    client, stores, seed = full_app
    server, state = provider
    data = await seed()
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    import sqlite3
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE channels SET upstream_path = ? || '/u/p/' || slug", (str(server.make_url("")).rstrip("/"),))
    db.commit(); db.close()
    token = data["viewer"]["token"]
    url = f"/live/nl-espn-1-fhd.m3u8?token={token}"

    tv = await client.get(url, headers={"User-Agent": "PremiumIPTV20/1.1.17"})
    assert tv.status == 200
    assert tv.headers["Access-Control-Allow-Origin"] == "*"     # webOS Web Audio needs CORS on live too
    first = await tv.content.readexactly(188 * 20)
    assert first[0] == 0x47
    # the recording starts on the same channel: ffmpeg's request joins, no second provider connection
    rec = await client.get(url, headers={"User-Agent": "Lavf/58.76.100"})
    assert rec.status == 200
    got = await rec.content.readexactly(188 * 20)
    assert got[0] == 0x47 and state["requests"] == 1 and state["max"] == 1
    kinds = sorted(s["kind"] for s in client.app["active_streams"].list())
    assert kinds == ["recorder", "viewer"]
    # the TV keeps getting data, uninterrupted
    more = await tv.content.readexactly(188 * 50)
    assert len(more) == 188 * 50
    # the TV leaves: the recorder keeps the provider stream
    tv.close()
    await asyncio.sleep(0.1)
    await rec.content.readexactly(188 * 20)
    assert state["open"] == 1
    # the recording ends: provider connection closed
    rec.close()
    for _ in range(50):
        if state["open"] == 0:
            break
        await asyncio.sleep(0.05)
    assert state["open"] == 0
    assert client.app["stream_hub"].count() == 0


async def test_other_channel_still_opens_its_own_stream(full_app, provider, monkeypatch):
    client, stores, seed = full_app
    server, state = provider
    data = await seed()
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    import sqlite3
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE channels SET upstream_path = ? || '/u/p/' || slug", (str(server.make_url("")).rstrip("/"),))
    db.commit(); db.close()
    token = data["viewer"]["token"]
    a = await client.get(f"/live/nl-espn-1-fhd.m3u8?token={token}")
    b = await client.get(f"/live/nl-npo-1.m3u8?token={token}")
    await a.content.readexactly(188); await b.content.readexactly(188)
    assert state["requests"] == 2
    a.close(); b.close()
