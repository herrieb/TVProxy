"""The partner server (app/partner.py, docs/PARTNER.md): two real app instances, "pi" (leading) and "srv01" (the
partner, with its own fake HLS provider whose segments come from another host)."""

import asyncio
import re
import sqlite3
import time

import aiohttp
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from app import admin as admin_mod
from app import main as main_mod
from app import partner as partner_mod
from tests.test_app_api import API, H, login

pytestmark = pytest.mark.filterwarnings("ignore")


async def _instance(path):
    from app.adult import AdultService, AdultStore
    from app.epg import EpgStore
    from app.stores import (AdminUserStore, ApiTokenStore, AuditStore, ChannelStore,
                            ConnectionStore, RecordingStore, SettingsStore, ViewerStore)
    path.mkdir(parents=True, exist_ok=True)
    db = str(path / "mappings.db")
    stores = {"viewers": ViewerStore(db), "channels": ChannelStore(db), "connections": ConnectionStore(db),
              "admin_users": AdminUserStore(db), "api_tokens": ApiTokenStore(db), "recordings": RecordingStore(db),
              "audit": AuditStore(db), "settings": SettingsStore(db), "epg": EpgStore(db)}
    for s in stores.values():
        s.init_schema()
    stores["adult_store"] = AdultStore(db)
    stores["adult_service"] = AdultService(stores["adult_store"])
    session = aiohttp.ClientSession()
    client = TestClient(TestServer(main_mod._make_app(stores, session)))
    await client.start_server()
    await stores["settings"].set("public_url", str(client.make_url("")).rstrip("/"))
    return client, stores, session


@pytest.fixture
async def provider():
    """An HLS provider (srv01's): the playlist is on 127.0.0.1, its segments on 'localhost' (another host)."""
    state = {"segments": 0}

    async def playlist(request):
        port = request.url.port
        body = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\n"
                f"http://localhost:{port}/seg/{request.match_info['ch']}_1.ts\n")
        return web.Response(text=body, content_type="application/vnd.apple.mpegurl")

    async def segment(request):
        state["segments"] += 1
        return web.Response(body=bytes([0x47]) * 188 * 4, content_type="video/mp2t")

    application = web.Application()
    application.router.add_get("/live/u/p/{ch}.m3u8", playlist)
    application.router.add_get("/seg/{name}", segment)
    server = TestServer(application)
    await server.start_server()
    yield server, state
    await server.close()


@pytest.fixture
async def pair(tmp_path, provider, monkeypatch):
    """(pi, srv01) instances: each a dict with client, stores, viewer, token (an app device of the owner)."""
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(tmp_path / "srv01" / "rec"))
    (tmp_path / "srv01" / "rec").mkdir(parents=True)
    server, _ = provider
    base = str(server.make_url("")).rstrip("/")
    out = {}
    for name in ("pi", "srv01"):
        client, stores, session = await _instance(tmp_path / name)
        if name == "pi":
            await stores["connections"].create("prov", "http://prov.example/get.php", "", "prov.example", 5, 30)
            chans = (("nl-npo-1", "NL: NPO 1", "NL: Algemeen"), ("nl-espn-1", "NL: ESPN 1", "NL: Sport"))
        else:
            await stores["connections"].create("tr", f"{base}/get.php?username=u&password=p&output=hls", "",
                                               "127.0.0.1", 5, 30)
            chans = (("tr-trt-1", "TR: TRT 1", "TR: Ulusal"), ("hd-bein-sports-1", "HD: beIN Sports 1", "TR: Spor"),
                     ("tr-a-spor", "TR: A Spor", "TR: Spor"))
        for slug, disp, group in chans:
            url = f"{base}/live/u/p/{slug}.m3u8" if name == "srv01" else f"http://prov.example/u/p/{slug}"
            await stores["channels"].create(slug, disp, group, "", 1, url)
        ids = [c["id"] for c in await stores["channels"].list_all()]
        _, _, viewer = await stores["viewers"].create("twan", "", ids if name == "pi" else [], 1, None)
        await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
        admin_mod.LOGIN_FAILURES.clear()
        status, body = await login(client)
        assert status == 201, body
        out[name] = {"client": client, "stores": stores, "session": session, "viewer": viewer,
                     "token": body["token"], "db": stores["recordings"].path}
    try:
        yield out["pi"], out["srv01"]
    finally:
        for x in out.values():
            await x["client"].close()
            await x["session"].close()
        partner_mod.STATUS.clear()
        partner_mod._LINKS.clear()
        partner_mod._STREAMS.clear()
        partner_mod._IDS_CACHE.clear()


async def _admin_login(client):
    admin_mod.LOGIN_FAILURES.clear()
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status in (302, 303)


def _csrf(client):
    from app.admin import SESSION_COOKIE
    cookie = client.session.cookie_jar.filter_cookies(client.make_url("/admin/"))[SESSION_COOKIE].value
    return admin_mod._sign(admin_mod.server_secret(client.server.app["admin_users"].path), "csrf", cookie)[:32]


async def _partner_token(srv) -> str:
    await _admin_login(srv["client"])
    r = await srv["client"].post("/admin/partner/token", data={"_csrf": _csrf(srv["client"]), "label": "Berrie Pi"})
    assert r.status == 200
    page = await r.text()
    m = re.search(r'user-select:all;font-size:1.1em">([^<]+)</code>', page)
    assert m, page[-2000:]
    return m.group(1)


async def _connect(pi, srv, enabled=True):
    token = await _partner_token(srv)
    await _admin_login(pi["client"])
    r = await pi["client"].post("/admin/partner", data={
        "_csrf": _csrf(pi["client"]), "partner_url": str(srv["client"].make_url("")).rstrip("/"),
        "partner_name": "Turkey", "partner_token": token, "partner_enabled": "1" if enabled else ""},
        allow_redirects=False)
    assert r.status == 302
    return token


def _db(path):
    db = sqlite3.connect(path)
    db.row_factory = sqlite3.Row
    return db


def _partner_channel(pi, remote_slug):
    db = _db(pi["db"])
    try:
        return dict(db.execute("SELECT c.* FROM channels c JOIN partner_channels p ON p.channel_id=c.id "
                               "WHERE p.remote_slug=?", (remote_slug,)).fetchone())
    finally:
        db.close()


# ---- without a partner nothing changes ---------------------------------------------------------------------------

async def test_without_a_partner_everything_is_as_before(pair):
    pi, _ = pair
    c = pi["client"]
    st = await (await c.get(f"{API}/streams/status", headers=H(pi["token"]))).json()
    assert (st["total"], st["in_use"], st["free"]) == (1, 0, 1)
    assert [s["source"] for s in st["sources"]] == ["local"]
    chans = (await (await c.get(f"{API}/channels", headers=H(pi["token"]))).json())["items"]
    assert {ch["source"] for ch in chans} == {"local"} and len(chans) == 2
    assert (await partner_mod.sync_once(pi["db"]))["active"] is False


# ---- the token on the partner --------------------------------------------------------------------------------------

async def test_partner_token_is_shown_once_and_only_its_hash_is_kept(pair):
    _, srv = pair
    token = await _partner_token(srv)
    db = _db(srv["db"])
    try:
        dev = db.execute("SELECT * FROM app_devices WHERE platform='partner'").fetchone()
        viewer = db.execute("SELECT * FROM viewers WHERE id=?", (dev["viewer_id"],)).fetchone()
        audit = " ".join(str(tuple(r)) for r in db.execute("SELECT * FROM audit_log"))
        settings = " ".join(str(tuple(r)) for r in db.execute("SELECT * FROM settings"))
    finally:
        db.close()
    assert viewer["name"] == "Partner server" and viewer["allowed_channels"] in ("", "[]")
    assert token not in audit and token not in settings
    me = await (await srv["client"].get(f"{API}/me", headers=H(token))).json()
    assert me["viewer"]["name"] == "Partner server"
    page = await (await srv["client"].get("/admin/partner")).text()
    assert token not in page and "Partner: Berrie Pi" in page


async def test_the_pi_never_shows_the_partner_token(pair):
    pi, srv = pair
    token = await _connect(pi, srv)
    page = await (await pi["client"].get("/admin/partner")).text()
    assert token not in page and "set: leave empty to keep it" in page
    assert "Last sync" in page


# ---- channels and guide --------------------------------------------------------------------------------------------

async def _with_guide(srv):
    now = time.time()
    db = _db(srv["db"])
    ids = {r["slug"]: r["id"] for r in db.execute("SELECT id, slug FROM channels")}
    rows = [(ids["hd-bein-sports-1"], "x", now - 600, now + 3000, "Galatasaray - Fenerbahçe", "Süper Lig"),
            (ids["tr-trt-1"], "x", now + 3600, now + 7200, "Kurtlar Vadisi", "dizi")]
    db.executemany("INSERT INTO epg_programs (channel_id, guide_channel_id, start_at, end_at, title, description, "
                   "updated_at) VALUES (?,?,?,?,?,?,?)", [(*r, now) for r in rows])
    db.commit()
    db.close()


async def test_partner_channels_and_guide_show_up_on_the_pi(pair):
    pi, srv = pair
    await _with_guide(srv)
    await _connect(pi, srv)
    c, h = pi["client"], H(pi["token"])
    chans = (await (await c.get(f"{API}/channels", headers=h)).json())["items"]
    theirs = [ch for ch in chans if ch["source"] == "partner"]
    assert len(chans) == 5 and len(theirs) == 3
    trt = next(ch for ch in theirs if ch["name"] == "TR: TRT 1")
    assert trt["group"] == "Turkey · TR: Ulusal" and trt["source_name"] == "Turkey"
    assert trt["streams"]["direct"].endswith(f"/live/{trt['slug']}.m3u8?token={pi['viewer']['token']}")
    assert trt["streams"]["ts"] == ""
    local_ids = {ch["id"] for ch in chans if ch["source"] == "local"}
    assert not local_ids & {ch["id"] for ch in theirs}            # ids never clash
    guide = (await (await c.get(f"{API}/guide", headers=h)).json())["items"]
    bein = next(ch for ch in theirs if ch["name"] == "HD: beIN Sports 1")
    match = next(g for g in guide if g["title"] == "Galatasaray - Fenerbahçe")
    assert match["channel_id"] == bein["id"]
    found = (await (await c.get(f"{API}/guide/search", params={"q": "Kurtlar"}, headers=h)).json())["items"]
    assert [g["channel_id"] for g in found] == [trt["id"]]
    now_ = (await (await c.get(f"{API}/guide/now", headers=h)).json())["items"]
    assert any(n["channel_id"] == bein["id"] and n["now"]["title"].startswith("Galatasaray") for n in now_)
    # the next sync keeps the programme ids (the apps record by programme id)
    await partner_mod.sync_once(pi["db"], force=True)
    again = (await (await c.get(f"{API}/guide", headers=h)).json())["items"]
    assert next(g for g in again if g["title"] == "Galatasaray - Fenerbahçe")["id"] == match["id"]


async def test_a_partner_channel_that_is_gone_is_hidden_and_switching_off_hides_all(pair):
    pi, srv = pair
    await _connect(pi, srv)
    db = _db(srv["db"])
    db.execute("UPDATE channels SET enabled=0 WHERE slug='tr-a-spor'")
    db.commit()
    db.close()
    await partner_mod.sync_once(pi["db"], force=True)
    names = [ch["name"] for ch in (await (await pi["client"].get(f"{API}/channels", headers=H(pi["token"]))).json())
             ["items"]]
    assert "TR: A Spor" not in names and "TR: TRT 1" in names
    await pi["stores"]["settings"].set("partner_enabled", "0")
    await partner_mod.sync_once(pi["db"])
    items = (await (await pi["client"].get(f"{API}/channels", headers=H(pi["token"]))).json())["items"]
    assert {ch["source"] for ch in items} == {"local"}


# ---- live: the player goes to the partner ------------------------------------------------------------------------

async def test_live_partner_channel_redirects_to_a_signed_link_on_the_partner(pair, provider):
    pi, srv = pair
    _, state = provider
    await _connect(pi, srv)
    trt = _partner_channel(pi, "tr-trt-1")
    r = await pi["client"].get(f"/live/{trt['slug']}.m3u8?token={pi['viewer']['token']}", allow_redirects=False)
    assert r.status == 302
    loc = r.headers["Location"]
    srv_base = str(srv["client"].make_url("")).rstrip("/")
    assert loc.startswith(f"{srv_base}/live/tr-trt-1.m3u8?lk=") and "token=" not in loc
    assert r.headers.get("Access-Control-Allow-Origin") == "*"
    path = loc[len(srv_base):]
    pl = await srv["client"].get(path)
    assert pl.status == 200
    text = await pl.text()
    seg = next(line for line in text.splitlines() if line.startswith("http"))
    assert "token=lk." in seg and srv["viewer"]["token"] not in text
    seg_path = seg[seg.index("/proxy"):]
    got = await srv["client"].get(seg_path)                         # a segment from another host than the playlist
    assert got.status == 200 and (await got.read())[:1] == b"\x47" and state["segments"] == 1
    # a link for another channel, or a changed one, does not open
    bad = path.replace("tr-trt-1.m3u8", "tr-a-spor.m3u8")
    assert (await srv["client"].get(bad)).status == 403
    assert (await srv["client"].get(path[:-3] + "000")).status == 403


async def test_live_link_expires(pair):
    _, srv = pair
    value, _ = main_mod.make_live_token(srv["db"], srv["viewer"]["id"], "tr-trt-1", now=time.time() - 7 * 3600)
    assert main_mod.check_live_token(srv["db"], value) is None
    assert main_mod.check_live_token(srv["db"], value, grace=main_mod.LIVE_LINK_GRACE) == (srv["viewer"]["id"],
                                                                                         "tr-trt-1")
    assert (await srv["client"].get(f"/live/tr-trt-1.m3u8?lk={value}")).status == 403


async def test_partner_down_gives_a_clear_answer(pair):
    pi, srv = pair
    await _connect(pi, srv)
    await pi["stores"]["settings"].set("partner_url", "http://127.0.0.1:9")    # nothing listens there
    partner_mod._LINKS.clear()
    partner_mod._STREAMS.clear()
    trt = _partner_channel(pi, "tr-trt-1")
    r = await pi["client"].get(f"/live/{trt['slug']}.m3u8?token={pi['viewer']['token']}", allow_redirects=False)
    assert r.status == 502 and (await r.json())["code"] == "PARTNER_UNREACHABLE"
    st = await (await pi["client"].get(f"{API}/streams/status", headers=H(pi["token"]))).json()
    theirs = st["sources"][1]
    assert theirs["reachable"] is False and theirs["total"] == 0 and st["total"] == 1


# ---- streams status: both sources -----------------------------------------------------------------------------------

async def test_streams_status_has_both_sources(pair):
    pi, srv = pair
    await _connect(pi, srv)
    trt = _partner_channel(pi, "tr-trt-1")
    remote_trt = next(c for c in await srv["stores"]["channels"].list_all() if c["slug"] == "tr-trt-1")
    # something holds srv01's slot
    slots = srv["client"].server.app["stream_slots"]
    conn = await srv["stores"]["connections"].get(1)
    held = await slots.acquire(conn, kind="live", channel_id=remote_trt["id"], channel="TR: TRT 1", viewer_id=1)
    try:
        st = await (await pi["client"].get(f"{API}/streams/status", headers=H(pi["token"]))).json()
    finally:
        held.release()
    assert (st["total"], st["in_use"], st["free"]) == (2, 1, 1)
    local, theirs = st["sources"]
    assert local["source"] == "local" and (local["total"], local["free"]) == (1, 1)
    assert theirs["source"] == "partner" and theirs["name"] == "Turkey" and theirs["reachable"] is True
    assert (theirs["total"], theirs["in_use"], theirs["free"]) == (1, 1, 0)
    use = st["uses"][0]
    assert use["source"] == "partner" and use["channel_id"] == trt["id"] and use["who"] is None


# ---- recordings on the partner -------------------------------------------------------------------------------------

async def _record(pi, channel, start, end, title):
    r = await pi["client"].post(f"{API}/recordings", headers=H(pi["token"]),
                                json={"channel_id": channel["id"], "start": start, "end": end, "title": title})
    return r.status, await r.json()


def _remote_recordings(srv):
    db = _db(srv["db"])
    try:
        return [dict(r) for r in db.execute("SELECT * FROM recordings ORDER BY id")]
    finally:
        db.close()


async def test_recording_a_partner_channel_is_made_on_the_partner(pair):
    pi, srv = pair
    await _connect(pi, srv)
    now = time.time()
    trt, aspor = _partner_channel(pi, "tr-trt-1"), _partner_channel(pi, "tr-a-spor")
    status, body = await _record(pi, trt, now + 3600, now + 7200, "Kurtlar Vadisi")
    assert status == 201 and body["recording"]["source"] == "partner"
    remote = _remote_recordings(srv)
    assert len(remote) == 1 and remote[0]["title"] == "Kurtlar Vadisi" and remote[0]["status"] == "scheduled"
    srv_viewer = (await (await srv["client"].get(f"{API}/me", headers=H(await _partner_token(srv)))).json())["viewer"]
    assert remote[0]["viewer_id"] == srv_viewer["id"]
    # srv01's own one-stream check refuses an overlapping one on another of its channels
    status, body = await _record(pi, aspor, now + 4000, now + 6000, "Maç")
    assert status == 409 and body["error"]["code"] == "RECORDING_CONFLICT"
    assert body["error"]["message"].startswith("Turkey: Only one stream at a time")
    assert len(_remote_recordings(srv)) == 1
    # ... but a recording on the Pi at the same time is fine (another server, another stream)
    npo = next(c for c in await pi["stores"]["channels"].list_all() if c["slug"] == "nl-npo-1")
    status, body = await _record(pi, npo, now + 3600, now + 7200, "Journaal")
    assert status == 201 and body["recording"]["source"] == "local" and body["note"] == ""
    up = (await (await pi["client"].get(f"{API}/upcoming", headers=H(pi["token"]))).json())["items"]
    assert {(u["title"], u["source"]) for u in up} == {("Kurtlar Vadisi", "partner"), ("Journaal", "local")}
    # the Pi's own stream is not taken by the partner's recording (status, media relay, recorder)
    from app import conflicts, media
    assert conflicts.check(pi["db"], npo["id"], now + 3600, now + 7200).message.startswith("Already being recorded")
    assert conflicts.check(pi["db"], trt["id"], now + 3600, now + 7200) is None
    rows = media._recordings_query(pi["db"], media._REC_COLUMNS + " WHERE status='scheduled'", ())
    assert [r["title"] for r in rows] == ["Journaal"]


async def test_recordings_made_elsewhere_on_the_pi_are_sent_by_the_sync(pair):
    pi, srv = pair
    await _connect(pi, srv)
    now = time.time()
    trt = _partner_channel(pi, "tr-trt-1")
    # auto-record / Ask Berrie / the guide page write the row directly
    row = await pi["stores"]["recordings"].create(pi["viewer"]["id"], trt["id"], "Auto", now + 600, now + 1200,
                                                  "Europe/Amsterdam")
    from app.recorder import RecorderWorker
    worker = RecorderWorker(pi["stores"])
    assert row["channel_id"] in worker._theirs()
    await partner_mod.sync_once(pi["db"])
    assert [r["title"] for r in _remote_recordings(srv)] == ["Auto"]
    await partner_mod.sync_once(pi["db"])                         # not twice
    assert len(_remote_recordings(srv)) == 1


async def test_partner_recording_state_library_play_and_delete(pair):
    pi, srv = pair
    await _connect(pi, srv)
    now = time.time()
    trt = _partner_channel(pi, "tr-trt-1")
    status, body = await _record(pi, trt, now + 60, now + 3600, "Film")
    rid = body["recording"]["id"]
    remote = _remote_recordings(srv)[0]
    # srv01 records it; the Pi follows
    f = srv["client"].server.app["recordings"].path
    from pathlib import Path
    file = Path(main_mod.os.environ["TVPROXY_RECORDING_DIR"]) / "film.ts"
    file.write_bytes(bytes([0x47]) * 188 * 100)
    db = _db(f)
    db.execute("UPDATE recordings SET status='completed', local_path=? WHERE id=?", (str(file), remote["id"]))
    db.commit()
    db.close()
    await partner_mod.sync_once(pi["db"])
    lib = (await (await pi["client"].get(f"{API}/library", headers=H(pi["token"]))).json())["items"]
    item = next(i for i in lib if i["id"] == rid)
    assert item["source"] == "partner" and item["sources"][0]["where"] == "partner"
    assert item["sources"][0]["size"] == 188 * 100
    # a signed link: straight to srv01
    link = await (await pi["client"].get(f"{API}/media-link", params={"path": f"/recordings/{rid}/file"},
                                         headers=H(pi["token"]))).json()
    srv_base = str(srv["client"].make_url("")).rstrip("/")
    assert link["url"].startswith(f"{srv_base}/api/app/v1/recordings/{remote['id']}/file?")
    got = await srv["client"].get(link["url"][len(srv_base):])
    assert got.status == 200 and len(await got.read()) == 188 * 100
    # the file URL with the Pi's header: a redirect, and srv01 takes the link even with the Pi's header
    r = await pi["client"].get(f"{API}/recordings/{rid}/file", headers=H(pi["token"]), allow_redirects=False)
    assert r.status == 302
    again = await srv["client"].get(r.headers["Location"][len(srv_base):], headers=H(pi["token"]))
    assert again.status == 200
    # delete on the Pi = delete on srv01
    assert (await pi["client"].delete(f"{API}/recordings/{rid}", headers=H(pi["token"]))).status == 204
    assert _remote_recordings(srv) == []
    assert await pi["stores"]["recordings"].get(rid) is None


async def test_cancel_a_partner_recording(pair):
    pi, srv = pair
    await _connect(pi, srv)
    now = time.time()
    trt = _partner_channel(pi, "tr-trt-1")
    _, body = await _record(pi, trt, now + 3600, now + 7200, "Later")
    rid = body["recording"]["id"]
    r = await pi["client"].post(f"{API}/recordings/{rid}/cancel", headers=H(pi["token"]))
    assert r.status == 200
    assert _remote_recordings(srv) == [] and await pi["stores"]["recordings"].get(rid) is None


async def test_a_recording_removed_on_the_partner_is_marked(pair):
    pi, srv = pair
    await _connect(pi, srv)
    now = time.time()
    trt = _partner_channel(pi, "tr-trt-1")
    _, body = await _record(pi, trt, now + 3600, now + 7200, "Gone")
    db = _db(srv["db"])
    db.execute("DELETE FROM recordings")
    db.commit()
    db.close()
    await partner_mod.sync_once(pi["db"])
    rec = await pi["stores"]["recordings"].get(body["recording"]["id"])
    assert rec["status"] == "failed" and rec["error"] == "gone from Turkey"


# ---- sport: the partner's channel is its own entry -----------------------------------------------------------------

def test_match_channels_keep_the_partner_apart():
    from app import today
    channels = {1: {"display_name": "TR: beIN Sports 1 HD", "partner": 0},
                2: {"display_name": "HD: beIN Sports 1", "partner": 1}}
    progs = [{"channel_id": 1, "start_at": 100, "end_at": 200}, {"channel_id": 2, "start_at": 100, "end_at": 200}]
    out = today._match_channels(progs, channels)
    assert sorted((c["channel_id"], c["source"]) for c in out) == [(1, "local"), (2, "partner")]


async def test_sport_links_a_match_to_the_partner_channel(pair):
    pi, srv = pair
    await _with_guide(srv)
    await _connect(pi, srv)
    from app import sport
    bein = _partner_channel(pi, "hd-bein-sports-1")
    db = _db(pi["db"])
    try:
        ids = [r[0] for r in db.execute("SELECT id FROM channels WHERE enabled=1")]
        match = {"kickoff": time.time() - 300, "home": {"name": "Galatasaray"}, "away": {"name": "Fenerbahçe"}}
        sport.link_channels(db, ids, [match])
    finally:
        db.close()
    assert [(c["channel_id"], c["source"]) for c in match["channels"]] == [(bein["id"], "partner")]
    assert match["program_id"] is not None


async def test_the_partners_own_recordings_join_the_library_of_the_same_viewer(pair):
    pi, srv = pair
    await _connect(pi, srv)
    from pathlib import Path
    file = Path(main_mod.os.environ["TVPROXY_RECORDING_DIR"]) / "own.ts"
    file.write_bytes(bytes([0x47]) * 188 * 10)
    trt_remote = next(c for c in await srv["stores"]["channels"].list_all() if c["slug"] == "tr-trt-1")
    row = await srv["stores"]["recordings"].create(srv["viewer"]["id"], trt_remote["id"], "Haberler",
                                                   time.time() - 7200, time.time() - 3600, "Europe/Istanbul")
    await srv["stores"]["recordings"].update(row["id"], status="completed", local_path=str(file))
    await partner_mod.sync_once(pi["db"], force=True)
    lib = (await (await pi["client"].get(f"{API}/library", headers=H(pi["token"]))).json())["items"]
    item = next(i for i in lib if i["title"] == "Haberler")
    assert item["source"] == "partner" and item["note"] == "recorded on Turkey"
    await partner_mod.sync_once(pi["db"], force=True)                 # once
    lib = (await (await pi["client"].get(f"{API}/library", headers=H(pi["token"]))).json())["items"]
    assert [i["title"] for i in lib].count("Haberler") == 1
