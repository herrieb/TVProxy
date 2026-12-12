"""N provider streams (app/stream_slots.py): the allocator, the live relay with two logins,
GET /streams/status, conflicts/auto-record/recorder/media relay with 2 slots, and the admin page."""
import asyncio
import json
import logging
import re
import sqlite3
import time

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import autorecord, conflicts
from app import main as main_mod
from app import stream_slots as ss
from app.recorder import RecorderWorker
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)

MAIN = "http://prov.example/get.php?username=u&password=p&type=m3u_plus"


def conn_row(extra=(), per=1, base=MAIN, cid=1):
    return {"id": cid, "base_url": base, "streams_per_login": per,
            "extra_logins": json.dumps([{"username": u, "password": p} for u, p in extra])}


# ---- logins and URLs ------------------------------------------------------------------------------------------------

def test_capacity_and_logins():
    assert ss.capacity(conn_row()) == 1
    assert ss.capacity(conn_row([("u2", "p2")])) == 2
    assert ss.capacity(conn_row([("u2", "p2")], per=2)) == 4
    # no login in the M3U link: an extra login cannot be used, only the streams per login count
    assert ss.capacity(conn_row([("u2", "p2")], base="http://prov.example/list.m3u")) == 1
    assert ss.capacity(conn_row(per=2, base="http://prov.example/list.m3u")) == 2
    assert ss.capacity(None) == 1
    assert ss.main_login(conn_row()) == ("u", "p")


def test_rewrite_url_path_and_query():
    main, other = ("u", "p"), ("second", "s3cr/t")
    assert ss.rewrite_url("http://h:8080/live/u/p/123.ts", main, other) == "http://h:8080/live/second/s3cr%2Ft/123.ts"
    assert ss.rewrite_url("http://h/u/p/123", main, other) == "http://h/second/s3cr%2Ft/123"
    q = ss.rewrite_url("http://h/get.php?username=u&password=p&type=m3u", main, other)
    assert "username=second" in q and "password=s3cr%2Ft" in q and "type=m3u" in q
    assert ss.rewrite_url("http://h/live/u/p/1.ts", main, main) == "http://h/live/u/p/1.ts"
    assert ss.rewrite_url("http://h/live/x/y/1.ts", main, other) == "http://h/live/x/y/1.ts"   # not this login


def test_describe_login_never_shows_the_password():
    assert "s3cret" not in ss.describe_login(("someone", "s3cret"))
    assert ss.describe_login(None) == "main"


# ---- the allocator --------------------------------------------------------------------------------------------------

async def test_acquire_release_and_the_second_login():
    slots = ss.StreamSlots()
    conn = conn_row([("u2", "p2")])
    a = await slots.acquire(conn, kind="live", channel_id=1, channel="ESPN", viewer_id=1)
    b = await slots.acquire(conn, kind="live", channel_id=2, channel="NPO", viewer_id=1)
    assert (a.login_index, b.login_index) == (0, 1)
    assert a.url("http://h/live/u/p/1.ts") == "http://h/live/u/p/1.ts"
    assert b.url("http://h/live/u/p/2.ts") == "http://h/live/u2/p2/2.ts"
    with pytest.raises(ss.StreamsBusy) as busy:
        await slots.acquire(conn, kind="live", channel_id=3, channel="RTL", wait=0.2)
    assert busy.value.total == 2 and len(busy.value.uses) == 2
    assert str(busy.value).startswith("Both streams are in use: ESPN (watching), NPO (watching)")
    a.release()
    a.release()                                   # idempotent
    c = await slots.acquire(conn, kind="film", channel_id=3, channel="Film")
    assert c.login_index == 0 and len(slots.held()) == 2
    b.release(); c.release()
    assert slots.held() == []


async def test_waits_for_a_slot_that_comes_free():
    """A TV that zaps asks for the new channel a moment before it lets go of the old one."""
    slots = ss.StreamSlots()
    conn = conn_row([("u2", "p2")])
    a = await slots.acquire(conn, kind="live", channel_id=1)
    await slots.acquire(conn, kind="live", channel_id=2)
    asyncio.get_running_loop().call_later(0.3, a.release)
    c = await slots.acquire(conn, kind="live", channel_id=3, wait=2)
    assert c.login_index == 0


async def test_same_key_shares_one_slot():
    slots = ss.StreamSlots()
    conn = conn_row([("u2", "p2")])
    a = await slots.acquire(conn, kind="film", channel_id=9, key=("film", 9, 1))
    b = await slots.acquire(conn, kind="film", channel_id=9, key=("film", 9, 1))
    assert a is b and len(slots.held()) == 1
    a.release()
    assert len(slots.held()) == 1                 # one Range request still streams
    b.release()
    assert slots.held() == []


async def test_soft_mode_with_one_slot_never_refuses():
    """One slot: as before the slots, the second stream is opened anyway (the provider decides)."""
    slots = ss.StreamSlots()
    conn = conn_row()
    a = await slots.acquire(conn, kind="live", channel_id=1)
    b = await slots.acquire(conn, kind="live", channel_id=2, wait=0)
    assert not a.overbooked and b.overbooked
    assert len(slots.snapshot()) == 2


async def test_a_recording_ends_the_newest_viewer_stream():
    slots = ss.StreamSlots()
    conn = conn_row([("u2", "p2")])
    old = await slots.acquire(conn, kind="live", channel_id=1)
    new = await slots.acquire(conn, kind="live", channel_id=2)
    ended = []
    old.preempt = lambda: ended.append("old")
    new.preempt = lambda: (ended.append("new"), asyncio.get_running_loop().call_soon(new.release))
    rec = await slots.acquire(conn, kind="recording", channel_id=3, title="PSV - Ajax", wait=0)
    assert ended == ["new"] and rec.login_index == 1
    # recordings are never ended for anything
    with pytest.raises(ss.StreamsBusy):
        await slots.acquire(conn, kind="recording", channel_id=4, wait=0.1)
    assert ended == ["new", "old"]


async def test_cancelled_stream_task_gives_its_slot_back():
    slots = ss.StreamSlots()
    conn = conn_row([("u2", "p2")])
    started = asyncio.Event()

    async def stream():
        slot = await slots.acquire(conn, kind="film", channel_id=5)
        slot.attach()
        try:
            started.set()
            await asyncio.sleep(60)
        finally:
            slot.detach()
            slot.release()

    task = asyncio.create_task(stream())
    await started.wait()
    assert len(slots.held()) == 1
    held = slots.held()[0]
    held.preempt()                               # what a recording does: cancels the request task
    with pytest.raises(asyncio.CancelledError):
        await task
    assert slots.held() == []


# ---- the live relay with two logins ---------------------------------------------------------------------------------

@pytest.fixture
async def provider():
    """A provider that streams 'TS' and remembers which login each connection used."""
    state = {"open": 0, "logins": [], "max": 0}

    async def stream(request):
        state["logins"].append(request.match_info["user"])
        state["open"] += 1
        state["max"] = max(state["max"], state["open"])
        resp = web.StreamResponse(headers={"Content-Type": "video/mp2t"})
        await resp.prepare(request)
        try:
            for i in range(100_000):
                await resp.write(bytes([0x47]) + bytes([i % 256]) * 187)
                await asyncio.sleep(0.005)
        except (ConnectionError, asyncio.CancelledError):
            pass
        finally:
            state["open"] -= 1
        return resp

    application = web.Application()
    application.router.add_get("/{user}/{pw}/{slug}", stream)
    server = TestServer(application)
    await server.start_server()
    yield server, state
    await server.close()


async def _wait(cond, seconds=5.0):
    for _ in range(int(seconds / 0.05)):
        if cond():
            return True
        await asyncio.sleep(0.05)
    return cond()


def _two_logins(stores, server, monkeypatch, extra=(("u2", "p2"),)):
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    monkeypatch.setattr(ss, "ZAP_WAIT", 0.3)
    db = sqlite3.connect(stores["channels"].path)
    base = str(server.make_url("")).rstrip("/")
    db.execute("UPDATE channels SET upstream_path = ? || '/u/p/' || slug", (base,))
    db.execute("UPDATE connections SET base_url = ? || '/get.php?username=u&password=p', extra_logins = ?",
               (base, json.dumps([{"username": u, "password": p} for u, p in extra])))
    db.commit()
    db.close()


async def test_two_channels_use_both_logins_and_a_third_is_refused(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _two_logins(stores, server, monkeypatch)
    vt = data["viewer"]["token"]
    espn, npo = f"/live/nl-espn-1-fhd.m3u8?token={vt}", f"/live/nl-npo-1.m3u8?token={vt}"
    a = await client.get(espn)
    b = await client.get(npo)
    assert a.status == 200 and b.status == 200
    await a.content.readexactly(188 * 10)
    await b.content.readexactly(188 * 10)
    assert sorted(state["logins"]) == ["u", "u2"]
    same = await client.get(espn)                       # the same channel again: shared, no slot
    assert same.status == 200
    await same.content.readexactly(188 * 10)
    assert state["max"] == 2
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    assert (st["total"], st["in_use"], st["free"]) == (2, 2, 0)
    assert [u["kind"] for u in st["uses"]] == ["live", "live"]
    assert st["uses"][0]["channel"] == "NL: ESPN 1 FHD" and st["uses"][0]["viewers"] == 2
    assert st["uses"][0]["who"] == "twan" and st["uses"][0]["mine"] is True
    third = await client.get(f"/live/nl-espn-1-hd.m3u8?token={vt}")
    assert third.status == 503
    body = await third.json()
    assert body["code"] == "STREAMS_BUSY" and body["message"].startswith("Both streams are in use: NL: ESPN 1 FHD")
    assert state["max"] == 2                            # the provider never saw a third connection
    b.close()                                           # one player stops: its slot is free at once
    assert await _wait(lambda: len(client.app["stream_slots"].held()) == 1)
    again = await client.get(f"/live/nl-espn-1-hd.m3u8?token={vt}")
    assert again.status == 200
    for r in (a, same, again):
        r.close()
    assert await _wait(lambda: state["open"] == 0 and not client.app["stream_slots"].held())


async def test_one_slot_behaves_as_before(app, provider, monkeypatch):  # noqa: F811
    """No extra login: a second channel still goes to the provider (it decides), as before."""
    client, stores, data, token = app
    server, state = provider
    _two_logins(stores, server, monkeypatch, extra=())
    vt = data["viewer"]["token"]
    a = await client.get(f"/live/nl-espn-1-fhd.m3u8?token={vt}")
    b = await client.get(f"/live/nl-npo-1.m3u8?token={vt}")
    assert a.status == 200 and b.status == 200
    assert state["logins"] == ["u", "u"]
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    assert st["total"] == 1 and st["in_use"] == 2 and st["free"] == 0
    a.close(); b.close()
    assert await _wait(lambda: state["open"] == 0 and not client.app["stream_slots"].held())


async def test_a_recording_takes_a_slot_from_a_viewer(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _two_logins(stores, server, monkeypatch)
    vt = data["viewer"]["token"]
    a = await client.get(f"/live/nl-espn-1-fhd.m3u8?token={vt}")
    b = await client.get(f"/live/nl-npo-1.m3u8?token={vt}")
    await a.content.readexactly(188 * 10)
    await b.content.readexactly(188 * 10)
    now = time.time()
    rid = (await stores["recordings"].create(data["viewer"]["id"], data["channels"][1]["id"], "PSV - Ajax",
                                             now - 10, now + 3600, "Europe/Amsterdam"))["id"]
    await stores["recordings"].update(rid, status="recording")
    rec = await client.get(f"/live/nl-espn-1-hd.m3u8?token={vt}&rec={rid}", headers={"User-Agent": "Lavf/60"})
    assert rec.status == 200
    await rec.content.readexactly(188 * 10)
    # the newest viewer stream (NPO) was ended; ESPN FHD plays on
    await asyncio.wait_for(b.content.read(), 10)        # read to the end: the stream was closed
    await a.content.readexactly(188 * 10)
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    kinds = sorted((u["kind"], u["channel"]) for u in st["uses"])
    assert kinds == [("live", "NL: ESPN 1 FHD"), ("recording", "NL: ESPN 1 HD")]
    assert next(u for u in st["uses"] if u["kind"] == "recording")["title"] == "PSV - Ajax"
    # a viewer cannot push the recording off
    c = await client.get(f"/live/nl-npo-1.m3u8?token={vt}")
    assert c.status == 503
    for r in (a, b, rec):
        r.close()
    assert await _wait(lambda: state["open"] == 0 and not client.app["stream_slots"].held())


async def test_streams_status_hides_names_from_non_managers(app, provider, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    _two_logins(stores, server, monkeypatch)
    _, _, other = await stores["viewers"].create("guest", "", [c["id"] for c in data["channels"]], 1, None)
    g = await client.get(f"/live/nl-npo-1.m3u8?token={other['token']}")
    await g.content.readexactly(188 * 10)
    from app import app_api
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    assert st["uses"][0]["who"] == "guest" and st["uses"][0]["mine"] is False       # owner: sees who
    monkeypatch.setattr(app_api, "_is_manager", lambda request: False)
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    assert st["uses"][0]["who"] is None and st["uses"][0]["channel"] == "NL: NPO 1"
    assert set(st) == {"total", "in_use", "free", "uses", "sources"}
    assert set(st["uses"][0]) == {"kind", "channel_id", "channel", "title", "who", "mine", "viewers", "since",
                                  "source"}
    g.close()
    assert await _wait(lambda: state["open"] == 0)


async def test_streams_status_when_nothing_plays(app):  # noqa: F811
    client, stores, data, token = app
    st = await (await client.get(f"{API}/streams/status", headers=H(token))).json()
    assert st == {"total": 1, "in_use": 0, "free": 1, "uses": [],
                  "sources": [{"source": "local", "name": "", "reachable": True, "total": 1, "in_use": 0, "free": 1,
                               "uses": []}]}


# ---- conflicts, auto-record, the recorder and the media relay with 2 slots -----------------------------------------

T = 1_800_000_000.0
HOUR = 3600


def _rec_db(path, rows, auto_ids=()):
    from tests.test_conflicts import make_db
    make_db(path, rows, auto_ids)
    db = sqlite3.connect(path)
    db.execute("INSERT OR IGNORE INTO channels VALUES (3, 'NL: NPO 1')")
    db.commit()
    db.close()


def test_conflicts_two_slots(tmp_path):
    p = str(tmp_path / "db")
    _rec_db(p, [(1, 1, "Match A", T, T + 2 * HOUR, "scheduled")])
    assert conflicts.check(p, 2, T + 600, T + HOUR, capacity=2) is None          # 2 overlapping: fine
    one = conflicts.check(p, 2, T + 600, T + HOUR, capacity=1)                  # as before with one stream
    assert one.blocking and one.message.startswith("Only one stream at a time")
    _rec_db(p, [(2, 2, "Match B", T + HOUR, T + 3 * HOUR, "scheduled")])
    third = conflicts.check(p, 3, T + 1.5 * HOUR, T + 2.5 * HOUR, capacity=2)
    assert third.blocking and "All 2 streams are in use then" in third.message
    assert "'Match A'" in third.message and "'Match B'" in third.message
    # where only one of them runs there is room
    assert conflicts.check(p, 3, T + 2 * HOUR + 120, T + 2.5 * HOUR, capacity=2) is None
    # the same channel is still a duplicate
    assert conflicts.check(p, 1, T + 600, T + 1200, capacity=2).blocking


def test_conflicts_two_slots_automatic_only_warns(tmp_path):
    p = str(tmp_path / "db")
    _rec_db(p, [(1, 1, "Manual", T, T + 2 * HOUR, "scheduled"), (2, 2, "Auto", T, T + 2 * HOUR, "scheduled")],
            auto_ids=[2])
    c = conflicts.check(p, 3, T + 600, T + HOUR, capacity=2)
    assert not c.blocking and "automatic recording 'Auto'" in c.message


def test_conflicts_capacity_from_the_connection(tmp_path, monkeypatch):
    p = str(tmp_path / "db")
    _rec_db(p, [(1, 1, "Match A", T, T + 2 * HOUR, "scheduled")])
    assert conflicts.check(p, 2, T + 600, T + HOUR).blocking                     # no connections table: 1
    monkeypatch.setattr(conflicts, "db_capacity", lambda db, channel_id=None: 2)
    assert conflicts.check(p, 2, T + 600, T + HOUR) is None


def test_free_parts_with_two_slots():
    busy = [{"start_at": T, "end_at": T + 2 * HOUR}, {"start_at": T + HOUR, "end_at": T + 3 * HOUR}]
    # with one stream everything from T-60 to T+3h+60 is taken
    assert autorecord.free_parts(T - 2 * HOUR, T + 4 * HOUR, busy) == [
        (T - 2 * HOUR, T - 60), (T + 3 * HOUR + 60, T + 4 * HOUR)]
    # with two only where both run (T+1h-60 .. T+2h+60)
    assert autorecord.free_parts(T - 2 * HOUR, T + 4 * HOUR, busy, 2) == [
        (T - 2 * HOUR, T + HOUR - 60), (T + 2 * HOUR + 60, T + 4 * HOUR)]
    assert autorecord.free_parts(T, T + 2 * HOUR, busy[:1], 2) == [(T, T + 2 * HOUR)]


def test_free_parts_one_slot_unchanged():
    import random
    rnd = random.Random(7)
    for _ in range(200):
        busy = []
        for _ in range(rnd.randint(0, 4)):
            a = T + rnd.randint(0, 20) * 600
            busy.append({"start_at": a, "end_at": a + rnd.randint(1, 12) * 600})
        s = T + rnd.randint(0, 10) * 600
        e = s + rnd.randint(1, 20) * 600
        # the N-stream sweep gives the same answer as the one-stream code when N=1
        assert autorecord._free_parts_n(s, e, busy, 1) == autorecord.free_parts(s, e, busy, 1)


async def test_recorder_runs_two_recordings_with_two_slots(monkeypatch):
    from tests.test_conflicts import FakeRecordings
    now = time.time()
    rows = [{"id": i, "start_at": now - 60, "end_at": now + HOUR, "status": "scheduled"} for i in (1, 2, 3)]
    store = FakeRecordings(rows)
    worker = RecorderWorker({"recordings": store})
    monkeypatch.setattr(worker, "_capacity", lambda: 2)
    started, release = [], asyncio.Event()

    async def fake_record_inner(row):
        started.append(row["id"])
        await release.wait()

    monkeypatch.setattr(worker, "_record_inner", fake_record_inner)
    await worker._start_due()
    await asyncio.sleep(0)
    assert started == [1, 2]
    assert (3, {"error": "waiting: the stream is in use by another recording"}) in store.updates
    release.set()
    await asyncio.gather(*worker.tasks.values())


def test_media_relay_priority_with_two_slots(tmp_path):
    from app.media import priority_blocks, recording_has_priority
    from tests.test_media import _add_recording, _db
    db = _db(tmp_path)
    now = 1_000_000.0
    _add_recording(db, 1, "recording", now - 60, now + 600, "Now")
    c = sqlite3.connect(db); c.execute("UPDATE recordings SET channel_id = 3 WHERE id = 1"); c.commit(); c.close()
    assert recording_has_priority(db, 60, now, capacity=2) is None               # one recording leaves a stream
    one = recording_has_priority(db, 60, now, capacity=1)
    assert one["slug"] == "espn" and priority_blocks(one, "other") and not priority_blocks(one, "espn")
    _add_recording(db, 2, "recording", now - 60, now + 600, "Other")
    two = recording_has_priority(db, 60, now, capacity=2)
    assert two is not None and priority_blocks(two, "x") and not priority_blocks(two, "espn")


# ---- the admin page ------------------------------------------------------------------------------------------------

async def _admin(client, stores):
    await stores["admin_users"].create("owner@x.nl", "Owner", "pw-owner-1", "owner")
    from app import admin as admin_mod
    admin_mod.LOGIN_FAILURES.clear()
    await client.post("/admin/login", data={"email": "owner@x.nl", "password": "pw-owner-1"}, allow_redirects=False)


async def test_admin_adds_tests_and_removes_a_login_without_logging_it(full_app, monkeypatch, caplog):
    client, stores, seed = full_app
    await seed()
    await _admin(client, stores)
    secret = "Zq-very-secret-9"
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE connections SET base_url = ?", (MAIN,))
    db.commit(); db.close()
    cid = (await stores["connections"].list_all())[0]["id"]
    tried = []

    async def fake_test(conn, login, sample_url="", seconds=3.0, stream=True):
        tried.append((login, sample_url, stream))
        return {"ok": True, "msg": "login OK (Active): at most 1 stream(s)"}
    monkeypatch.setattr(ss, "test_login", fake_test)
    caplog.set_level(logging.DEBUG)
    page = await (await client.get(f"/admin/connections/{cid}/edit")).text()
    assert "Streams" in page and "<strong>1</strong> stream(s)" in page
    csrf = re.search(r'name="_csrf" value="([^"]+)"', page).group(1)
    url = f"/admin/connections/{cid}/streams"
    r = await client.post(url, data={"_csrf": csrf, "do": "test", "username": "second", "password": secret},
                          allow_redirects=False)
    assert r.status == 302 and tried[0][0] == ("second", secret) and tried[0][1].endswith("/u/p/nl-espn-1-fhd")
    assert ss.extra_logins(await stores["connections"].get(cid)) == []           # Test saves nothing
    r = await client.post(url, data={"_csrf": csrf, "do": "add", "username": "second", "password": secret},
                          allow_redirects=False)
    assert r.status == 302
    conn = await stores["connections"].get(cid)
    assert ss.extra_logins(conn) == [{"username": "second", "password": secret}] and ss.capacity(conn) == 2
    page = await (await client.get(f"/admin/connections/{cid}/edit")).text()
    assert "<strong>2</strong> stream(s)" in page and "second" in page and secret not in page
    await client.post(url, data={"_csrf": csrf, "do": "test_saved", "index": "1"}, allow_redirects=False)
    assert tried[-1][0] == ("second", secret) and tried[-1][2] is True
    await client.post(url, data={"_csrf": csrf, "do": "per", "streams_per_login": "2"}, allow_redirects=False)
    assert ss.capacity(await stores["connections"].get(cid)) == 4
    # saving the connection form keeps the logins
    await client.post(f"/admin/connections/{cid}", data={
        "_csrf": csrf, "name": "prov", "base_url": MAIN, "allowed_host": "prov.example", "enabled": "1"},
        allow_redirects=False)
    assert ss.extra_logins(await stores["connections"].get(cid))[0]["username"] == "second"
    await client.post(url, data={"_csrf": csrf, "do": "remove", "index": "1"}, allow_redirects=False)
    assert ss.extra_logins(await stores["connections"].get(cid)) == []
    # the password is in no log line and no audit entry
    assert secret not in caplog.text
    adb = sqlite3.connect(stores["audit"].path)
    audit = json.dumps(adb.execute("SELECT * FROM audit_log").fetchall()) if adb.execute(
        "SELECT name FROM sqlite_master WHERE name='audit_log'").fetchone() else ""
    adb.close()
    assert secret not in audit


async def test_management_api_never_returns_the_extra_login(full_app):
    from app.api import _public_connection
    row = {**conn_row([("second", "pw-x")]), "auth_header": "", "name": "prov"}
    out = _public_connection(row)
    assert "extra_logins" not in out and "pw-x" not in json.dumps(out)
    assert out["streams_total"] == 2 and out["extra_logins_count"] == 1
