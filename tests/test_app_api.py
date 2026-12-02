"""App API (/api/app/v1) for the Android app."""

import asyncio
import json
import sqlite3
import time

import pytest

from app import admin as admin_mod
from app import app_api
from app import markers

API = "/api/app/v1"


async def login(client, email="twan@x.nl", password="geheim1", **extra):
    r = await client.post(f"{API}/login", json={"email": email, "password": password,
                                                "device_name": "Galaxy S21", "platform": "phone", **extra})
    return r.status, await r.json()


def H(token):
    return {"Authorization": f"Bearer {token}"}


@pytest.fixture
async def app(full_app):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    status, body = await login(client)
    assert status == 201, body
    return client, stores, data, body["token"]


def db(stores):
    c = sqlite3.connect(stores["recordings"].path)
    c.row_factory = sqlite3.Row
    return c


# ---- login, devices, roles ------------------------------------------------

async def test_login_picks_the_viewer_with_the_account_name(app):
    client, stores, data, token = app
    me = await (await client.get(f"{API}/me", headers=H(token))).json()
    assert me["viewer"]["name"] == "twan" and me["account"]["role"] == "owner"
    assert me["device"]["name"] == "Galaxy S21"


async def test_wrong_password_and_missing_token(app):
    client, *_ = app
    status, body = await login(client, password="nope")
    assert status == 401 and body["error"]["code"] == "INVALID_LOGIN"
    assert (await client.get(f"{API}/me")).status == 401
    assert (await client.get(f"{API}/me", headers=H("bogus"))).status == 401


async def test_owner_with_several_viewers_chooses(app):
    client, stores, data, _ = app
    await stores["viewers"].create("tugce", "", [], 1, None)
    await stores["admin_users"].create("boss@x.nl", "Boss", "geheim1", "owner")
    status, body = await login(client, email="boss@x.nl")
    assert status == 409 and body["error"]["code"] == "CHOOSE_VIEWER"
    tugce = next(v for v in body["error"]["viewers"] if v["name"] == "tugce")
    status, body = await login(client, email="boss@x.nl", viewer_id=tugce["id"])
    assert status == 201 and body["viewer"]["name"] == "tugce"


async def test_viewer_account_is_app_only_and_bound_to_its_viewer(app):
    client, stores, data, _ = app
    _, _, tugce = await stores["viewers"].create("tugce", "", [], 1, None)
    await stores["admin_users"].create("t@x.nl", "Tugce", "geheim1", "viewer", tugce["id"])
    await stores["admin_users"].create("nolink@x.nl", "X", "geheim1", "viewer")
    status, body = await login(client, email="t@x.nl", viewer_id=data["viewer"]["id"])
    assert status == 201 and body["viewer"]["name"] == "tugce"        # cannot choose another viewer
    token = body["token"]
    assert (await client.put(f"{API}/me/viewer", headers=H(token), json={"viewer_id": data["viewer"]["id"]})).status == 403
    assert (await client.get(f"{API}/system", headers=H(token))).status == 403
    status, body = await login(client, email="nolink@x.nl")
    assert status == 403 and body["error"]["code"] == "NO_VIEWER"
    # the same account on the site: only the app download page
    r = await client.post("/admin/login", data={"email": "t@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    r = await client.get("/admin/dashboard", allow_redirects=False)
    assert r.status == 302 and r.headers["Location"] == "/admin/app"
    assert (await client.get("/admin/viewers")).status == 403


async def test_devices_list_logout_and_revoke(app):
    client, stores, data, token = app
    _, second = await login(client)
    items = (await (await client.get(f"{API}/devices", headers=H(token))).json())["items"]
    assert len(items) == 2 and sum(d["current"] for d in items) == 1
    other = next(d for d in items if not d["current"])
    assert (await client.delete(f"{API}/devices/{other['id']}", headers=H(token))).status == 204
    assert (await client.get(f"{API}/me", headers=H(second["token"]))).status == 401
    assert (await client.post(f"{API}/logout", headers=H(token))).status == 204
    assert (await client.get(f"{API}/me", headers=H(token))).status == 401


# ---- channels, favourites, guide -----------------------------------------

async def test_channels_with_quality_streams_and_etag(app, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_MEDIA_RELAY", "1")
    r = await client.get(f"{API}/channels", headers=H(token))
    body = await r.json()
    espn = [c for c in body["items"] if c["base_name"] == "nl: espn 1"]
    assert [c["quality"] for c in espn] == ["FHD", "HD"]
    code = data["viewer"]["short_code"]
    assert espn[0]["streams"]["ts"].endswith(f"/tv/{code}/nl-espn-1-fhd.ts")
    assert "/live/nl-espn-1-fhd.m3u8?token=" in espn[0]["streams"]["direct"]
    r2 = await client.get(f"{API}/channels", headers={**H(token), "If-None-Match": r.headers["ETag"]})
    assert r2.status == 304


async def test_favorites_only_allowed_channels(app):
    client, stores, data, token = app
    ids = [c["id"] for c in data["channels"]]
    r = await client.put(f"{API}/favorites", headers=H(token), json={"channel_ids": [ids[0], 99999]})
    assert (await r.json())["channel_ids"] == [ids[0], ids[1]]          # ESPN 1 FHD brings ESPN 1 HD along
    assert (await (await client.get(f"{API}/favorites", headers=H(token))).json())["channel_ids"] == [ids[0], ids[1]]


def add_programmes(stores, channel_id, now):
    c = db(stores)
    rows = [(channel_id, "x", now - 1800, now + 1800, "Studio Sport", "Voetbal", now),
            (channel_id, "x", now + 1800, now + 9000, "Eredivisie: PSV - AZ", "Live", now),
            (channel_id, "x", now + 9000, now + 12600, "Journaal", "", now)]
    c.executemany("INSERT INTO epg_programs (channel_id, guide_channel_id, start_at, end_at, title, description, "
                  "updated_at) VALUES (?,?,?,?,?,?,?)", rows)
    c.commit()
    ids = {r["title"]: r["id"] for r in c.execute("SELECT id, title FROM epg_programs")}
    c.close()
    return ids


async def test_guide_now_next_and_search(app):
    client, stores, data, token = app
    now = time.time()
    add_programmes(stores, data["channels"][0]["id"], now)
    guide = await (await client.get(f"{API}/guide?from={now - 3600}&to={now + 86400}", headers=H(token))).json()
    assert [p["title"] for p in guide["items"]] == ["Studio Sport", "Eredivisie: PSV - AZ", "Journaal"]
    nn = (await (await client.get(f"{API}/guide/now", headers=H(token))).json())["items"][0]
    assert nn["now"]["title"] == "Studio Sport" and nn["next"]["title"] == "Eredivisie: PSV - AZ"
    found = (await (await client.get(f"{API}/guide/search?q=PSV", headers=H(token))).json())["items"]
    assert [p["title"] for p in found] == ["Eredivisie: PSV - AZ"]


# ---- recordings ------------------------------------------------------------

async def test_schedule_from_guide_conflict_edit_cancel(app):
    client, stores, data, token = app
    now = time.time()
    progs = add_programmes(stores, data["channels"][0]["id"], now)
    r = await client.post(f"{API}/recordings", headers=H(token), json={"program_id": progs["Eredivisie: PSV - AZ"]})
    assert r.status == 201
    rec = (await r.json())["recording"]
    assert abs(rec["start"] - (now + 1800 - 300)) < 2 and abs(rec["end"] - (now + 9000 + 300)) < 2
    # the same match again: already being recorded
    r = await client.post(f"{API}/recordings", headers=H(token), json={"program_id": progs["Eredivisie: PSV - AZ"]})
    assert r.status == 409 and "Already being recorded" in (await r.json())["error"]["message"]
    r = await client.patch(f"{API}/recordings/{rec['id']}", headers=H(token),
                           json={"start": rec["start"] + 600, "end": rec["end"], "title": "PSV - AZ"})
    assert r.status == 200
    upcoming = (await (await client.get(f"{API}/upcoming", headers=H(token))).json())["items"]
    assert upcoming[0]["title"] == "PSV - AZ" and upcoming[0]["can_cancel"]
    r = await client.post(f"{API}/recordings/{rec['id']}/cancel", headers=H(token))
    assert r.status == 200 and (await r.json())["was"] == "scheduled"
    assert await stores["recordings"].get(rec["id"]) is None


async def test_running_recording_cancel_marks_cancelling(app):
    client, stores, data, token = app
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "Live", now - 60, now + 600, "UTC")
    await stores["recordings"].update(rec["id"], status="recording")
    r = await client.post(f"{API}/recordings/{rec['id']}/cancel", headers=H(token))
    assert (await r.json())["was"] == "recording"
    assert (await stores["recordings"].get(rec["id"]))["status"] == "cancelling"


async def test_library_sources_markers_file_and_progress(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    rec_dir = tmp_path / "recordings"
    rec_dir.mkdir()
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(rec_dir))
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", "http://192.168.1.35:8090/T/files/thuis,http://100.92.103.112:8090/T/files/thuis")
    now = time.time()
    v, ch = data["viewer"]["id"], data["channels"][0]["id"]
    payload = bytes(range(256)) * 400
    f = rec_dir / "20261128-173500-PSV-AZ-1.ts"
    f.write_bytes(payload)
    a = await stores["recordings"].create(v, ch, "PSV - AZ", now - 9000, now - 600, "UTC")
    await stores["recordings"].update(a["id"], status="completed", local_path=str(f),
                                      error="Stored locally; 19:02 switched from NL: ESPN 1 FHD to NL: ESPN 1 HD")
    b = await stores["recordings"].create(v, ch, "F1 Race [herhaling Sun 29-11 00:00]", now - 99000, now - 90000, "UTC")
    await stores["recordings"].update(b["id"], status="completed", local_path="", remote_path="home:old-2.ts")
    c = db(stores)
    markers.save_db(c, a["id"], [{"label": "Aftrap", "at": now - 8000, "byte": 188 * 100}], [])
    c.close()
    lib = (await (await client.get(f"{API}/library", headers=H(token))).json())["items"]
    first, second = lib
    assert first["title"] == "PSV - AZ" and first["badges"] == ["channel_switched"]
    assert [s["where"] for s in first["sources"]] == ["server", "home", "home"]
    assert first["markers"][0]["label"] == "Aftrap"
    assert second["badges"] == ["rerun"] and [s["where"] for s in second["sources"]] == ["home", "home"]
    assert second["sources"][0]["url"] == "http://192.168.1.35:8090/T/files/thuis/old-2.ts" and second["sources"][0]["verified"]
    # the file itself, from the jump point, with a range
    r = await client.get(f"{API}/recordings/{a['id']}/file?skip={188 * 100}", headers={**H(token), "Range": "bytes=0-9"})
    assert r.status == 206 and await r.read() == payload[188 * 100: 188 * 100 + 10]
    assert (await client.get(f"{API}/recordings/{b['id']}/file", headers=H(token))).status == 404
    # progress
    assert (await client.put(f"{API}/progress/{a['id']}", headers=H(token),
                             json={"position_s": 1234.5, "position_byte": 999, "duration_s": 8400})).status == 200
    lib = (await (await client.get(f"{API}/library", headers=H(token))).json())["items"]
    assert lib[0]["progress"]["position_s"] == 1234.5
    # delete a finished one: file and markers go too
    assert (await client.delete(f"{API}/recordings/{a['id']}", headers=H(token))).status == 204
    assert not f.exists()


async def test_other_viewers_recordings_are_hidden(app):
    client, stores, data, _ = app
    _, _, tugce = await stores["viewers"].create("tugce", "", [], 1, None)
    await stores["admin_users"].create("t@x.nl", "Tugce", "geheim1", "viewer", tugce["id"])
    _, body = await login(client, email="t@x.nl")
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "Twan's", now + 600, now + 1200, "UTC")
    t = body["token"]
    assert (await client.post(f"{API}/recordings/{rec['id']}/cancel", headers=H(t))).status == 404
    assert (await (await client.get(f"{API}/upcoming", headers=H(t))).json())["items"] == []


# ---- status, events, live --------------------------------------------------

async def test_status_free_watching_recording(app):
    client, stores, data, token = app
    status = await (await client.get(f"{API}/status", headers=H(token))).json()
    assert status["state"] == "free" and status["streams"] == []
    streams = client.server.app["active_streams"]
    sid = streams.add(data["viewer"]["id"], data["channels"][0]["id"], "nl-espn-1-fhd", "SS IPTV", "1.2.3.4")
    status = await (await client.get(f"{API}/status", headers=H(token))).json()
    assert status["state"] == "watching" and status["streams"][0]["channel"] == "NL: ESPN 1 FHD"
    streams.remove(sid)
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "F1", now + 60, now + 3600, "UTC")
    status = await (await client.get(f"{API}/status", headers=H(token))).json()
    assert status["starting_soon"] and status["next_recording"]["title"] == "F1"
    await stores["recordings"].update(rec["id"], status="recording")
    status = await (await client.get(f"{API}/status", headers=H(token))).json()
    assert status["state"] == "recording" and status["recording"]["id"] == rec["id"]


async def test_events_stream_sends_status_library_upcoming(app, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setattr(app_api, "EVENT_INTERVAL", 0.05)
    r = await client.get(f"{API}/events", headers=H(token))
    assert r.headers["Content-Type"].startswith("text/event-stream")
    seen, buf = set(), b""
    while len(seen) < 3:
        buf += await asyncio.wait_for(r.content.readany(), 5)
        seen |= {line[7:] for line in buf.decode().splitlines() if line.startswith("event: ")}
    assert seen == {"status", "library", "upcoming"}
    now = time.time()
    await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "New", now + 600, now + 900, "UTC")
    buf = b""
    while b"event: upcoming" not in buf:
        buf += await asyncio.wait_for(r.content.readany(), 5)
    r.close()


async def test_live_tail_of_a_running_recording(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setattr(app_api, "LIVE_TAIL_BYTES", 188 * 10)
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "Live", now - 60, now + 600, "UTC")
    final = tmp_path / "x-1.ts"
    part = tmp_path / "x-1.part0.ts"
    part.write_bytes(b"A" * 188 * 50)
    await stores["recordings"].update(rec["id"], status="recording", local_path=str(final))
    r = await client.get(f"{API}/recordings/{rec['id']}/live", headers=H(token))
    first = await asyncio.wait_for(r.content.readexactly(188 * 10), 5)
    assert first == b"A" * 188 * 10                      # 10 packets behind the edge
    with open(part, "ab") as fh:                         # the recorder writes more
        fh.write(b"B" * 188)
    assert await asyncio.wait_for(r.content.readexactly(188), 5) == b"B" * 188
    (tmp_path / "x-1.part1.ts").write_bytes(b"C" * 188)  # ffmpeg restarted: next part
    assert await asyncio.wait_for(r.content.readexactly(188), 5) == b"C" * 188
    r.close()


async def test_running_recording_download_resumes_with_range(app, tmp_path):
    """The app downloads a running recording (from=start) and resumes it with Range."""
    client, stores, data, token = app
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "Live", now - 60, now + 600, "UTC")
    final = tmp_path / "y-1.ts"
    part = tmp_path / "y-1.part0.ts"
    part.write_bytes(bytes(range(188)) * 20)
    await stores["recordings"].update(rec["id"], status="recording", local_path=str(final))
    url = f"{API}/recordings/{rec['id']}/live?from=start"
    r = await client.get(url, headers=H(token))
    assert r.status == 200 and r.headers["Accept-Ranges"] == "bytes"
    assert await asyncio.wait_for(r.content.readexactly(188 * 20), 5) == bytes(range(188)) * 20
    r.close()
    r = await client.get(url, headers={**H(token), "Range": "bytes=376-"})
    assert r.status == 206 and r.headers["Content-Range"] == "bytes 376-*/*"
    assert await asyncio.wait_for(r.content.readexactly(188), 5) == bytes(range(188))
    with open(part, "ab") as fh:                          # it follows the recording
        fh.write(b"N" * 188)
    await asyncio.wait_for(r.content.readexactly(188 * 17), 5)
    assert await asyncio.wait_for(r.content.readexactly(188), 5) == b"N" * 188
    r.close()
    # just past the end: waits for the recorder; far past: 416 after a while is fine but slow, so not tested here


# ---- auto-record, system, app updates ---------------------------------------

async def test_autorecord_rules_skip_unskip(app):
    client, stores, data, token = app
    c = db(stores)
    c.execute("INSERT INTO autorecord_rules (name, include_re, exclude_re, before_min, after_min, priority, viewer_id, "
              "created_at, kind, params) VALUES ('PSV', '', '', 10, 20, 20, ?, 0, 'team', '{}')", (data["viewer"]["id"],))
    c.commit()
    rules = (await (await client.get(f"{API}/autorecord/rules", headers=H(token))).json())["items"]
    assert rules[0]["name"] == "PSV" and rules[0]["description"].startswith("All ")
    r = await client.post(f"{API}/autorecord/skip", headers=H(token), json={"rule_id": rules[0]["id"], "key": "team:148:1"})
    assert r.status == 200
    assert c.execute("SELECT state FROM autorecord_log WHERE match_key='team:148:1'").fetchone()[0] == "skipped"
    await client.post(f"{API}/autorecord/unskip", headers=H(token), json={"rule_id": rules[0]["id"], "key": "team:148:1"})
    assert c.execute("SELECT state FROM autorecord_log WHERE match_key='team:148:1'").fetchone()[0] == "conflict"
    r = await client.patch(f"{API}/autorecord/rules/{rules[0]['id']}", headers=H(token), json={"enabled": False, "priority": 5})
    assert r.status == 200
    assert tuple(c.execute("SELECT enabled, priority FROM autorecord_rules").fetchone()) == (0, 5)
    c.close()


async def test_system_for_owner(app, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_SERVICES", "tv-proxy")
    monkeypatch.setattr(app_api, "_provider_account", lambda path: [{"connection": "prov", "status": "Active"}])
    body = await (await client.get(f"{API}/system", headers=H(token))).json()
    assert set(body) >= {"load", "memory", "disk", "services", "provider"} and "tv-proxy" in body["services"]


async def test_app_release_and_download(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    assert (await client.get(f"{API}/app/latest", headers=H(token))).status == 404
    (tmp_path / "tvproxy-2026.12.1.apk").write_bytes(b"PK apk")
    (tmp_path / "latest.json").write_text(json.dumps({"version": "2026.12.1", "code": 1, "file": "tvproxy-2026.12.1.apk"}))
    info = await (await client.get(f"{API}/app/latest", headers=H(token))).json()
    assert info["url"].endswith("/api/app/v1/app/download/tvproxy-2026.12.1.apk")
    r = await client.get(f"{API}/app/download/tvproxy-2026.12.1.apk", headers=H(token))
    assert await r.read() == b"PK apk"
    assert (await client.get(f"{API}/app/download/..%2Flatest.json", headers=H(token))).status == 404


async def test_admin_page_lists_and_signs_out_devices(app):
    import re
    client, stores, data, token = app
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    page = await (await client.get("/admin/admins")).text()
    assert "Galaxy S21" in page
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', page).group(1)
    did = re.search(r'/admin/devices/(\d+)/revoke', page).group(1)
    await client.post(f"/admin/devices/{did}/revoke", data={"_csrf": csrf}, allow_redirects=False)
    assert (await client.get(f"{API}/me", headers=H(token))).status == 401


# ---- APK download on the web site ----------------------------------------

async def web_login(client, email, password="geheim1"):
    r = await client.post("/admin/login", data={"email": email, "password": password, "next": "/admin/"},
                          allow_redirects=False)
    assert r.status == 302, await r.text()
    return r


async def test_site_offers_the_apk_to_admins_and_app_only_accounts(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    await web_login(client, "twan@x.nl")
    page = await client.get("/admin/app")
    assert page.status == 200 and "No app has been published" in await page.text()
    assert (await client.get("/admin/app/download")).status == 404

    (tmp_path / "tvproxy-2026.12.1.apk").write_bytes(b"PK apk")
    (tmp_path / "latest.json").write_text(json.dumps({"version": "2026.12.1", "code": 1, "file": "tvproxy-2026.12.1.apk",
                                                      "sha256": "ab" * 32, "notes": "First <release>"}))
    html = await (await client.get("/admin/app")).text()
    assert "Download version 2026.12.1" in html and "First &lt;release&gt;" in html and 'href="/admin/app"' in html
    r = await client.get("/admin/app/download")
    assert r.status == 200 and await r.read() == b"PK apk"
    assert r.headers["Content-Type"] == "application/vnd.android.package-archive"
    assert 'filename="tvproxy-2026.12.1.apk"' in r.headers["Content-Disposition"]

    # a viewer-role account may only use the app page
    client.session.cookie_jar.clear()
    _, _, tugce = await stores["viewers"].create("tugce", "", [], 1, None)
    await stores["admin_users"].create("t@x.nl", "Tugce", "geheim1", "viewer", tugce["id"])
    await web_login(client, "t@x.nl")
    r = await client.get("/admin/", allow_redirects=False)
    assert r.status == 302 and r.headers["Location"] == "/admin/app"
    html = await (await client.get("/admin/app")).text()
    assert "Download version" in html and "/admin/viewers" not in html
    assert (await client.get("/admin/app/download")).status == 200
    assert (await client.get("/admin/recordings")).status == 403

    # a bad file name in latest.json is never served
    (tmp_path / "latest.json").write_text(json.dumps({"version": "x", "code": 2, "file": "../secret.apk"}))
    assert (await client.get("/admin/app/download")).status == 404


async def test_crash_report_goes_to_the_log(app, caplog):
    client, stores, data, token = app
    r = await client.post(f"{API}/crash", headers=H(token), json={"report": "java.lang.SecurityException: WAKE_LOCK"})
    assert r.status == 200
    assert any("WAKE_LOCK" in rec.getMessage() and "Galaxy S21" in rec.getMessage() for rec in caplog.records)
    assert (await client.post(f"{API}/crash", json={"report": "x"})).status == 401
    assert (await client.post(f"{API}/crash", headers=H(token), data="nope")).status == 400


async def test_dl_shortlink_gives_the_apk_without_login(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    assert (await client.get("/dl")).status == 404                 # nothing published yet
    (tmp_path / "tvproxy-2026.12.5.apk").write_bytes(b"PK apk")
    (tmp_path / "latest.json").write_text(json.dumps({"version": "2026.12.5", "code": 5, "file": "tvproxy-2026.12.5.apk"}))
    r = await client.get("/dl")
    assert r.status == 200 and await r.read() == b"PK apk"
    assert r.headers["Content-Type"] == "application/vnd.android.package-archive"
    assert 'filename="tvproxy-2026.12.5.apk"' in r.headers["Content-Disposition"]
    assert (await client.get("/dl/")).status == 200


async def test_desktop_releases_on_the_site_and_for_the_updater(app, tmp_path, monkeypatch):
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_APP_DIR", str(tmp_path))
    assert (await client.get(f"{API}/desktop/latest?platform=windows", headers=H(token))).status == 404
    d = tmp_path / "desktop"; d.mkdir()
    (d / "TVProxy-Setup-2026.12.1.exe").write_bytes(b"MZ setup")
    (d / "latest-windows.json").write_text(json.dumps({"version": "2026.12.1", "file": "TVProxy-Setup-2026.12.1.exe", "sha256": "ab"}))
    info = await (await client.get(f"{API}/desktop/latest?platform=windows", headers=H(token))).json()
    assert info["version"] == "2026.12.1" and info["url"].endswith("/api/app/v1/desktop/download/TVProxy-Setup-2026.12.1.exe")
    r = await client.get(f"{API}/desktop/download/TVProxy-Setup-2026.12.1.exe", headers=H(token))
    assert r.status == 200 and await r.read() == b"MZ setup"
    assert (await client.get(f"{API}/desktop/download/TVProxy-Setup-2026.12.1.exe")).status == 401     # app route: device token
    assert (await client.get(f"{API}/desktop/latest?platform=mac", headers=H(token))).status == 404
    # the site, behind the login
    assert (await client.get("/admin/app/download/windows", allow_redirects=False)).status in (302, 401)
    await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1", "next": "/admin/app"}, allow_redirects=False)
    html = await (await client.get("/admin/app")).text()
    assert "Download for Windows · 2026.12.1" in html and "Ubuntu: no version published yet." in html
    r = await client.get("/admin/app/download/windows")
    assert r.status == 200 and await r.read() == b"MZ setup"
    assert (await client.get("/admin/app/download/linux")).status == 404


async def test_error_reports_are_grouped_and_listed_for_the_admin(app):
    client, stores, data, token = app
    stack = "java.lang.IllegalStateException: boom 42\n\tat uk.berrie.tv.player.PlayerActivity.play(PlayerActivity.kt:120)"
    items = [{"kind": "player", "message": "Cannot play NL: ESPN 1 (source error 404)", "details": "", "context": "live nl-espn-1",
              "platform": "phone", "os": "Android 14", "app_version": "2026.12.7"},
             {"kind": "crash", "message": "IllegalStateException: boom 42", "details": stack, "app_version": "2026.12.7"},
             {"kind": "crash", "message": "IllegalStateException: boom 43", "details": stack, "app_version": "2026.12.8"},
             {"kind": "weird", "message": "x" * 2000}]
    r = await client.post(f"{API}/errors", headers=H(token), json={"items": items})
    assert r.status == 200 and (await r.json())["accepted"] == 4
    assert (await client.post(f"{API}/errors", json={"items": items})).status == 401
    assert (await client.post(f"{API}/errors", headers=H(token), json={"nope": 1})).status == 400
    # the old crash endpoint lands in the same list
    await client.post(f"{API}/crash", headers=H(token), json={"report": "2026.12.6 (6) Samsung SM-G991B Android 14, thread main\n" + stack})
    from app import errors as errors_mod
    rows = errors_mod.list_errors(stores["recordings"].path)
    crash = [x for x in rows if x["kind"] == "crash"]
    assert len(crash) == 1 and crash[0]["count"] == 3                       # "boom 42/43" and the old endpoint: one group
    assert set(crash[0]["versions"]) >= {"2026.12.7", "2026.12.8"}
    assert any(x["kind"] == "app" and len(x["message"]) == 500 for x in rows)  # unknown kind, long message cut
    # the admin page
    await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1", "next": "/admin/errors"}, allow_redirects=False)
    html = await (await client.get("/admin/errors")).text()
    assert "Cannot play NL: ESPN 1" in html and "3×" in html and "Galaxy S21" in html
    import re
    csrf = re.search(r'name="_csrf" value="([^"]+)"', html).group(1)
    r = await client.post(f"/admin/errors/{crash[0]['id']}/delete", data={"_csrf": csrf}, allow_redirects=False)
    assert r.status == 302
    assert not [x for x in errors_mod.list_errors(stores["recordings"].path) if x["kind"] == "crash"]


async def test_signed_media_links_for_players_that_cannot_send_a_header(app, tmp_path, monkeypatch):
    """webOS: <video> cannot send Authorization; a signed link for one recording works instead."""
    client, stores, data, token = app
    rec_dir = tmp_path / "recordings"; rec_dir.mkdir()
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(rec_dir))
    now = time.time()
    payload = bytes(range(256)) * 100
    f = rec_dir / "x-1.ts"; f.write_bytes(payload)
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "PSV - AZ", now - 9000, now - 600, "UTC")
    await stores["recordings"].update(rec["id"], status="completed", local_path=str(f))
    from urllib.parse import urlsplit
    r = await client.get(f"{API}/media-link", headers=H(token), params={"path": f"/recordings/{rec['id']}/file?skip=376"})
    assert r.status == 200
    link = (await r.json())["url"]
    u = urlsplit(link)
    local = f"{u.path}?{u.query}"
    assert "token" not in link and token not in link
    got = await client.get(local)                                    # no header at all
    assert got.status == 200 and await got.read() == payload[376:]
    got = await client.get(local, headers={"Range": "bytes=10-19"})  # seeking still works
    assert got.status == 206 and await got.read() == payload[386:396]
    assert got.headers["Access-Control-Allow-Origin"] == "*"                  # webOS Web Audio, also on 206
    assert "Content-Range" in got.headers["Access-Control-Expose-Headers"]
    assert (await client.get(local.replace("skip=376", "skip=0"))).status == 401          # another start: refused
    assert (await client.get(local.replace(f"/recordings/{rec['id']}/", "/recordings/999/"))).status == 401
    assert (await client.get(f"{API}/library?{u.query}")).status == 401                    # only for media paths
    assert (await client.get(f"{API}/media-link", headers=H(token), params={"path": "/library"})).status == 400
    monkeypatch.setattr(app_api, "time", type("T", (), {"time": staticmethod(lambda: now + app_api.MEDIA_LINK_TTL + 60)}))
    assert (await client.get(local)).status == 401                                          # expired
    monkeypatch.undo()
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(rec_dir))
    await client.post(f"{API}/logout", headers=H(token))
    assert (await client.get(local)).status == 401                                          # device signed out


async def test_cors_for_the_webos_app(app):
    """The webOS app runs from file://: preflight and answers carry CORS headers (token auth, no cookies)."""
    client, stores, data, token = app
    r = await client.options(f"{API}/channels", headers={"Origin": "null", "Access-Control-Request-Method": "GET",
                                                          "Access-Control-Request-Headers": "authorization"})
    assert r.status == 204 and r.headers["Access-Control-Allow-Origin"] == "*"
    assert "Authorization" in r.headers["Access-Control-Allow-Headers"]
    r = await client.get(f"{API}/me", headers={**H(token), "Origin": "null"})
    assert r.status == 200 and r.headers["Access-Control-Allow-Origin"] == "*"
    r = await client.get(f"{API}/me", headers={"Origin": "null"})                 # errors too, so the app can read them
    assert r.status == 401 and r.headers["Access-Control-Allow-Origin"] == "*"
    assert "Access-Control-Allow-Origin" not in (await client.get("/admin/login")).headers   # only the App API


# ---- lists kept on the device: only what changed -----------------------------------------------

async def test_channels_send_only_what_changed(app):
    client, stores, data, token = app
    r = await client.get(f"{API}/channels?limit=5000&delta=1", headers=H(token))
    first = await r.json()
    assert "delta" not in first and len(first["items"]) == 3
    tag = r.headers["ETag"]
    assert (await client.get(f"{API}/channels?limit=5000&delta=1", headers={**H(token), "If-None-Match": tag})).status == 304
    npo = next(c for c in first["items"] if c["name"] == "NL: NPO 1")
    espn_hd = next(c for c in first["items"] if c["name"] == "NL: ESPN 1 HD")
    d = db(stores)
    d.execute("UPDATE channels SET display_name='NL: NPO 1 HD', updated_at=updated_at+100 WHERE id=?", (npo["id"],))
    d.execute("UPDATE channels SET enabled=0, updated_at=updated_at+100 WHERE id=?", (espn_hd["id"],))
    d.commit()
    r = await client.get(f"{API}/channels?limit=5000&delta=1", headers={**H(token), "If-None-Match": tag})
    body = await r.json()
    assert body["delta"] is True and body["base"] == tag.strip('"')
    assert [c["name"] for c in body["changed"]] == ["NL: NPO 1 HD"]
    assert body["removed"] == [espn_hd["id"]]
    assert len(body["order"]) == 2 and body["total"] == 2
    # an unknown copy (e.g. after a restart of the server): the whole list
    r = await client.get(f"{API}/channels?limit=5000&delta=1", headers={**H(token), "If-None-Match": '"abc"'})
    assert len((await r.json())["items"]) == 2


async def test_channel_logos_go_through_the_server_cache(app, tmp_path, monkeypatch):
    from aiohttp import web
    from aiohttp.test_utils import TestServer
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_IMG_CACHE", str(tmp_path))
    hits = []
    async def logo(request):
        hits.append(1)
        return web.Response(body=b"\x89PNG....IEND\xaeB`\x82", content_type="image/png")
    srv = web.Application(); srv.router.add_get("/l.png", logo)
    server = TestServer(srv); await server.start_server()
    try:
        d = db(stores)
        d.execute("UPDATE channels SET logo_url=?", (f"http://127.0.0.1:{server.port}/l.png",))
        d.commit()
        items = (await (await client.get(f"{API}/channels", headers=H(token))).json())["items"]
        url = items[0]["logo"]
        assert "/api/app/v1/img/" in url
        path = "/" + url.split("/", 3)[3]
        for _ in range(2):
            r = await client.get(path)                         # no token: an <img> sends none
            assert r.status == 200 and "immutable" in r.headers["Cache-Control"]
        assert len(hits) == 1
        assert (await client.get(path.split("?")[0] + "?u=http%3A%2F%2Fevil.example%2Fx.png")).status == 404
    finally:
        await server.close()


def test_favourites_hold_every_quality_of_a_channel():
    ch = [(1, "TR: Bein Sports 1 FHD P50"), (2, "TR: Bein Sports 1 HD P50"), (3, "TR: Bein Sports 1 HEVC"),
          (4, "TR: Bein Sports 1 UHD 4K (Only During Games)"), (5, "NL: RTL 4 FHD"), (6, "NL: RTL 4"), (7, "NL: NPO 1")]
    assert app_api.expand_favourites(set(), {1}, ch) == [1, 2, 3, 4]                 # one added: all qualities
    assert app_api.expand_favourites({5}, {5}, ch) == [5, 6]                           # the old ones made whole
    assert app_api.expand_favourites({1, 2, 3, 4, 7}, {1, 3, 4, 7}, ch) == [7]         # one taken away: all go
    assert app_api._quality("TR: Bein Sports 1 FHD P50") == "FHD 50"
    assert app_api._quality("TR: Bein Sports 1 HEVC") == "HEVC"
    from app.recorder import _base_name
    assert _base_name("TR: Bein Sports UHD 4K (Only During Games)") == _base_name("TR: Bein Sports") == "tr: bein sports"


def test_the_highest_quality_comes_first():
    from app.recorder import _quality_rank
    names = ["NL: ESPN 1 SD", "NL: ESPN 1", "NL: ESPN 1 HD", "NL: ESPN 1 FHD", "NL: ESPN 1 UHD 4K", "TR: X HEVC"]
    assert sorted(names, key=_quality_rank)[:4] == ["NL: ESPN 1 UHD 4K", "NL: ESPN 1 FHD", "NL: ESPN 1 HD", "NL: ESPN 1"]
    assert sorted(names, key=_quality_rank)[-1] == "NL: ESPN 1 SD"


async def test_the_berrie_tv_logo_and_favicon_are_served(app):
    client = app[0]
    r = await client.get("/favicon.ico")
    assert r.status == 200 and r.headers["Content-Type"] == "image/x-icon"
    r = await client.get("/brand/berrie-icon.svg")
    assert r.status == 200 and "<svg" in await r.text()
    assert (await client.get("/brand/../main.py")).status == 404
    assert (await client.get("/brand/secret.txt")).status == 404


# ---- provider films (playlist entries with a …/movie/… link) ---------------

async def test_provider_films_leave_live_tv_and_play_with_range(app):
    from aiohttp import web
    from aiohttp.test_utils import TestServer
    client, stores, data, token = app
    body = bytes(range(256)) * 40
    async def film(request):
        rng = request.headers.get("Range", "")
        if rng:
            start = int(rng.split("=")[1].split("-")[0])
            return web.Response(status=206, body=body[start:], headers={
                "Content-Range": f"bytes {start}-{len(body) - 1}/{len(body)}"})
        return web.Response(body=body)
    srv = web.Application(); srv.router.add_get("/movie/u/p/77.mkv", film)
    server = TestServer(srv); await server.start_server()
    try:
        first = (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]
        espn = next(c for c in first if c["name"] == "NL: ESPN 1 HD")
        d = db(stores)
        d.execute("UPDATE channels SET display_name='NL: Coco - 2017', description='Movies: NL - Kids', "
                  "logo_url='https://image.tmdb.org/t/p/w600_and_h900_bestv2', upstream_path=?, updated_at=updated_at+1 "
                  "WHERE id=?", (str(server.make_url("/movie/u/p/77.mkv")), espn["id"]))
        d.commit()
        names = [c["name"] for c in (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]]
        assert "NL: Coco - 2017" not in names and len(names) == len(first) - 1
        films = await (await client.get(f"{API}/films", headers=H(token))).json()
        f = next(x for x in films["items"] if x["kind"] == "provider")
        assert (f["id"], f["title"], f["year"], f["group"], f["vod"], f["container"], f["poster"]) == \
            (f"p{espn['id']}", "Coco", "2017", "NL - Kids", espn["id"], "mkv", "")
        # played from a signed link (a TV's <video> sends no header), with seeking
        link = await (await client.get(f"{API}/media-link?path=/vod/{espn['id']}", headers=H(token))).json()
        url = link["url"].split("/api/app/v1", 1)[1]
        r = await client.get(API + url, headers={"Range": "bytes=1000-"})
        assert r.status == 206 and r.headers["Content-Range"] == f"bytes 1000-{len(body) - 1}/{len(body)}"
        assert await r.read() == body[1000:]
        assert (await client.get(f"{API}/vod/{espn['id']}")).status == 401
        other = next(c for c in first if c["name"] == "NL: NPO 1")
        assert (await client.get(f"{API}/vod/{other['id']}", headers=H(token))).status == 404   # not a film
        # resume
        assert (await client.put(f"{API}/films/p{espn['id']}/progress", headers=H(token),
                                 json={"position_s": 600, "duration_s": 5400, "watched": False})).status == 200
        films = await (await client.get(f"{API}/films", headers=H(token))).json()
        f = next(x for x in films["items"] if x["kind"] == "provider")
        assert f["progress"]["position_s"] == 600 and f["duration_s"] == 5400
    finally:
        await server.close()


def test_vod_titles():
    assert app_api.vod_title("NL: Coco - 2017") == ("Coco", "2017")
    assert app_api.vod_title("Blade Runner 2049 (2017)") == ("Blade Runner 2049", "2017")
    assert app_api.vod_title("Hannibal Rising 2007") == ("Hannibal Rising", "2007")
    assert app_api.vod_title("2012") == ("2012", "")
    assert app_api.vod_title("Unhinged") == ("Unhinged", "")
    assert app_api.vod_title("Batman.Knightfall.Part.1.Knightfall.2026") == ("Batman Knightfall Part 1 Knightfall", "2026")
    assert app_api.vod_genre("Movies: Turkish") == "Turkish"


def test_images_are_only_kept_when_whole():
    jpg = b"\xff\xd8" + b"x" * 100 + b"\xff\xd9"
    assert app_api.img_complete(jpg, "image/jpeg", str(len(jpg)))
    assert not app_api.img_complete(jpg[:60], "image/jpeg", None)               # cut off
    assert not app_api.img_complete(jpg, "image/jpeg", str(len(jpg) + 10))     # shorter than announced
    assert app_api.img_complete(b"\x89PNG....IEND\xaeB`\x82", "image/png", None)
    assert app_api._real_poster("https://image.tmdb.org/t/p/w600_and_h900_bestv2/abc.jpg") == \
        "https://image.tmdb.org/t/p/w342/abc.jpg"
    assert app_api._real_poster("https://image.tmdb.org/t/p/w600_and_h900_bestv2") == ""


async def test_a_cut_off_picture_is_not_cached(tmp_path, monkeypatch):
    from aiohttp import web
    from aiohttp.test_utils import TestServer
    monkeypatch.setenv("TVPROXY_IMG_CACHE", str(tmp_path))
    jpg = b"\xff\xd8" + b"x" * 100 + b"\xff\xd9"
    hits = []
    async def cut(request):
        hits.append(1)
        body = jpg[:50] if len(hits) < 3 else jpg       # the first two tries cut off
        return web.Response(body=body, content_type="image/jpeg")
    srv = web.Application(); srv.router.add_get("/p.jpg", cut)
    server = TestServer(srv); await server.start_server()
    try:
        url = str(server.make_url("/p.jpg"))
        assert await app_api.fetch_img("a" * 32, url) is None
        assert not list(tmp_path.glob("*.jpg"))
        (tmp_path / ("a" * 32 + ".miss")).unlink()
        got = await app_api.fetch_img("a" * 32, url)
        assert got and got[0].read_bytes() == jpg
    finally:
        await server.close()


async def test_a_picture_that_arrives_in_pieces_is_read_whole(tmp_path, monkeypatch):
    from aiohttp import web
    from aiohttp.test_utils import TestServer
    monkeypatch.setenv("TVPROXY_IMG_CACHE", str(tmp_path))
    jpg = b"\xff\xd8" + b"x" * 300_000 + b"\xff\xd9"
    async def slow(request):
        resp = web.StreamResponse(headers={"Content-Type": "image/jpeg", "Content-Length": str(len(jpg))})
        await resp.prepare(request)
        for i in range(0, len(jpg), 50_000):
            await resp.write(jpg[i:i + 50_000])
            await asyncio.sleep(0.05)
        return resp
    srv = web.Application(); srv.router.add_get("/p.jpg", slow)
    server = TestServer(srv); await server.start_server()
    try:
        got = await app_api.fetch_img("b" * 32, str(server.make_url("/p.jpg")))
        assert got and got[0].read_bytes() == jpg
    finally:
        await server.close()
