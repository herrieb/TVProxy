"""Pause & rewind live TV (app/timeshift.py): the Pi keeps the watched channel on disk, one provider connection."""
import asyncio
import time

import pytest

from app import audio as audio_mod
from app import timeshift
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)
from tests.test_gcast import _setup
from tests.test_stream_sharing import provider  # noqa: F401  (a provider counting its connections)


@pytest.fixture
def quick(tmp_path, monkeypatch):
    monkeypatch.setenv("TVPROXY_TIMESHIFT_DIR", str(tmp_path / "ts"))
    monkeypatch.setattr(timeshift, "SEGMENT_SECONDS", 0.25)
    monkeypatch.setattr(timeshift, "WRITE_BYTES", 4096)
    return tmp_path / "ts"


def _mgr(client) -> timeshift.Timeshift:
    return next(a for a in client.app._subapps if "timeshift" in a)["timeshift"]


async def _until(cond, seconds=8.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if cond():
            return True
        await asyncio.sleep(0.05)
    return False


async def test_keeps_the_watched_channel_and_plays_from_any_moment_on_one_connection(app, provider, quick, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    # the TV watches the channel, and asks the Pi to keep it
    tv = await client.get(f"/live/nl-espn-1-hd.m3u8?token={data['viewer']['token']}")
    await tv.content.readexactly(188 * 5)
    r = await client.post(f"{API}/timeshift/{hd['id']}", headers=H(token))
    body = await r.json()
    assert r.status == 200 and body["buffering"] is True, body
    b = _mgr(client).get(hd["id"])
    assert await _until(lambda: len(b.segs) >= 5), "segments are written"
    assert state["requests"] == 1, "the buffer joins the TV's provider stream"
    # the TV pauses: it leaves the live stream; the Pi keeps writing
    tv.close()
    t_pause = time.time()
    n = len(b.segs)
    assert await _until(lambda: len(b.segs) >= n + 3)
    # play from the pause: a signed link (the TV's <video> sends no header), TS from that moment and on
    link = await (await client.get(f"{API}/media-link?path=" + f"/timeshift/{hd['id']}/stream%3Fat%3D{t_pause:.2f}",
                                   headers=H(token))).json()
    s = await client.get(API + link["url"].split("/api/app/v1", 1)[1])
    assert s.status == 200 and s.headers["Content-Type"] == "video/mp2t"
    seg = b.find(t_pause)
    assert seg.start <= t_pause + 0.01 and seg.start > t_pause - 1
    written_then = sum(x.size for x in b.segs if x.n >= seg.n)
    got = await s.content.readexactly(written_then + 188 * 200)      # more than there was: it follows the writing
    assert got[:1] == b"\x47" or b"\x47" in got[:188]
    s.close()
    # before the buffer: from the oldest kept moment
    assert b.find(0).n == b.segs[0].n
    # the TV leaves: the buffer ends at once, files removed, the provider connection freed
    r = await client.delete(f"{API}/timeshift/{hd['id']}", headers=H(token))
    assert (await r.json()) == {"buffering": False}
    assert not (quick / str(hd["id"])).exists()
    assert await _until(lambda: state["open"] == 0), "nobody needs the provider any more"


async def test_one_buffer_at_a_time_old_parts_dropped_lease_and_recordings(app, provider, quick, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    fhd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 FHD")
    monkeypatch.setattr(timeshift, "KEEP_SECONDS", 1.0)
    assert (await client.post(f"{API}/timeshift/{hd['id']}", headers=H(token))).status == 200
    b = _mgr(client).get(hd["id"])
    assert await _until(lambda: b.segs and b.segs[0].n > 4), "older than KEEP_SECONDS is removed"
    assert len(b.segs) <= 7
    assert len(list((quick / str(hd["id"])).glob("*.ts"))) == len(b.segs)
    # zapping: a lease for another channel ends the first (the provider allows one connection)
    assert (await client.post(f"{API}/timeshift/{fhd['id']}", headers=H(token))).status == 200
    assert _mgr(client).get(hd["id"]) is None and not (quick / str(hd["id"])).exists()
    assert await _until(lambda: state["open"] <= 1)
    # nobody asks any more: the lease runs out
    monkeypatch.setattr(timeshift, "CHECK_EVERY", 0.1)
    b2 = _mgr(client).get(fhd["id"])
    b2.lease_until = time.time() - 1
    _mgr(client).watcher.cancel()
    _mgr(client).watcher = asyncio.create_task(_mgr(client)._watch(None))
    assert await _until(lambda: _mgr(client).get(fhd["id"]) is None)
    assert await _until(lambda: state["open"] == 0)
    # a recording on another channel needs the connection: no buffer
    async def busy(db, slug):
        return True
    monkeypatch.setattr(audio_mod, "_other_channel_has_priority", busy)
    r = await client.post(f"{API}/timeshift/{hd['id']}", headers=H(token))
    assert r.status == 409 and (await r.json())["error"]["code"] == "RECORDING"
    assert (await client.get(f"{API}/timeshift/{hd['id']}/stream?at=0", headers=H(token))).status == 404


def test_timeshift_files_are_the_reserves_not_the_recordings(tmp_path, monkeypatch):
    from app import recorder
    monkeypatch.setenv("TVPROXY_TIMESHIFT_DIR", str(tmp_path / "ts"))
    (tmp_path / "ts" / "7").mkdir(parents=True)
    (tmp_path / "ts" / "7" / "0000001.ts").write_bytes(b"G" * 5000)
    assert timeshift.disk_bytes() == 5000
    plain = recorder.storage_status()
    assert plain["timeshift_bytes"] == 5000
    assert plain["recording_space_available"] == max(0, plain["free_bytes"] + 5000 - plain["reserve_bytes"])
    assert timeshift.MAX_BYTES == 8e9 and timeshift.MAX_BYTES < recorder.DISK_RESERVE
