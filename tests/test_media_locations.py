"""Media locations: set on the website (admin), kept and scanned by the home
server's media service, shown in the apps under Films (App API /films)."""
import re
import time

import pytest
from aiohttp.test_utils import TestServer

from app import admin as admin_mod
from app import home_media
from app.media import Config, Source, create_app, parse_networks

API = "/api/app/v1"
TOKEN = "media-token"
MB = 1024 * 1024


def big(path, size=21 * MB):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "wb") as f:
        f.truncate(size)


@pytest.fixture
async def home(tmp_path, monkeypatch):
    """A real media service (the home server) on a free port."""
    films = tmp_path / "mnt" / "films"
    big(films / "Hidden.Figures.2016.1080p" / "Hidden.Figures.2016.1080p.mp4")
    big(films / "Old.Film.1999.avi")
    rec = tmp_path / "mnt" / "rec"
    big(rec / "20261108-153500-Eredivisie-SC-Cambuur---PSV-110.ts")
    big(rec / "20261129-155000-Formule-1-Qatar-Grand-Prix-Race-105.ts")
    cfg = Config(token=TOKEN, sources=(Source("thuis", "Opnames", rec),), networks=parse_networks("127.0.0.0/8,::1/128"),
                 locations_file=str(tmp_path / "locations.json"), cache_dir=str(tmp_path / "cache"),
                 browse_roots=(str(tmp_path / "mnt"),), convert=False)
    server = TestServer(create_app(cfg))
    await server.start_server()
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", f"http://127.0.0.1:{server.port}/{TOKEN}/files/thuis")
    home_media.forget()
    yield server, tmp_path
    home_media.forget()
    await server.close()


@pytest.fixture
async def admin(full_app):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    return client, stores, data


async def csrf(client, path="/admin/media"):
    text = await (await client.get(path)).text()
    return re.search(r'name="_csrf" value="([^"]+)"', text).group(1), text


async def test_add_a_location_on_the_website_and_the_apps_get_the_films(admin, home):
    client, stores, data = admin
    server, tmp = home
    token, page = await csrf(client)
    assert "No locations yet" in page
    assert f"📁 {tmp}/mnt" in page                                       # the folder picker starts at its roots
    page = await (await client.get(f"/admin/media?browse={tmp}/mnt")).text()
    assert "📁 films" in page and "📁 rec" in page
    page = await (await client.get(f"/admin/media?browse={tmp}/mnt/films")).text()
    assert f'value="{tmp}/mnt/films"' in page                             # picked folder fills the form
    r = await client.post("/admin/media/locations", data={"_csrf": token, "path": f"{tmp}/mnt/films", "label": "Films",
                                                          "kind": "films"}, allow_redirects=False)
    assert r.status == 302
    await client.post("/admin/media/locations", data={"_csrf": token, "path": f"{tmp}/mnt/rec", "label": "Archive",
                                                      "kind": "recordings"})
    await client.post("/admin/media/locations", data={"_csrf": token, "path": "/nope", "label": "x", "kind": "films"})
    server.app["library"].scan()
    home_media.forget()
    page = await (await client.get("/admin/media")).text()
    assert "not a folder on the home server: /nope" in page or "Films" in page
    assert "Hidden Figures (2016)" in page and "1 of 2 playable" in page

    # the apps: films with a home source, the recording the Pi still has is left out
    import sqlite3
    db = sqlite3.connect(stores["recordings"].path)
    v, ch = data["viewer"]["id"], data["channels"][0]["id"]
    db.execute("INSERT INTO recordings (id, viewer_id, channel_id, title, start_at, end_at, status, timezone, created_at, updated_at) "
               "VALUES (105, ?, ?, 'F1', 0, 1, 'completed', 'UTC', 0, 0)", (v, ch))
    db.commit()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1", "device_name": "TV",
                                                 "platform": "tv-webos"})
    auth = {"Authorization": "Bearer " + (await r.json())["token"]}
    body = await (await client.get(f"{API}/films", headers=auth)).json()
    assert body["available"] is True
    by = {i["title"]: i for i in body["items"]}
    assert set(by) == {"Hidden Figures (2016)", "Eredivisie SC Cambuur – PSV"}      # avi unsupported here; 105 on the Pi
    hf = by["Hidden Figures (2016)"]
    assert hf["sources"][0]["url"] == (f"http://127.0.0.1:{server.port}/{TOKEN}/files/films/"
                                       "Hidden.Figures.2016.1080p/Hidden.Figures.2016.1080p.mp4")
    assert hf["container"] == "mp4" and hf["kind"] == "films" and hf["progress"] is None
    # the file really plays from that URL
    import aiohttp
    async with aiohttp.ClientSession() as s:
        async with s.get(hf["sources"][0]["url"], headers={"Range": "bytes=0-9"}) as resp:
            assert resp.status == 206
    # resume position per account
    assert (await client.put(f"{API}/films/{hf['id']}/progress", headers=auth,
                             json={"position_s": 1500, "duration_s": 7000})).status == 200
    assert (await client.put(f"{API}/films/not-an-id/progress", headers=auth, json={})).status == 404
    home_media.forget()
    body = await (await client.get(f"{API}/films", headers=auth)).json()
    assert {i["title"]: i for i in body["items"]}["Hidden Figures (2016)"]["progress"]["position_s"] == 1500

    # remove: the files stay, the films are gone from the apps
    key = re.search(r'/admin/media/locations/([a-z0-9-]+)/delete', page).group(1)
    await client.post(f"/admin/media/locations/{key}/delete", data={"_csrf": token})
    server.app["library"].scan()
    home_media.forget()
    body = await (await client.get(f"{API}/films", headers=auth)).json()
    assert "Hidden Figures (2016)" not in {i["title"] for i in body["items"]}
    assert (tmp / "mnt" / "films" / "Old.Film.1999.avi").is_file()


async def test_the_apps_hear_when_the_home_server_is_away(admin, monkeypatch):
    client, stores, data = admin
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", "http://127.0.0.1:9/x/files/thuis")
    home_media.forget()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1", "device_name": "TV"})
    auth = {"Authorization": "Bearer " + (await r.json())["token"]}
    body = await (await client.get(f"{API}/films", headers=auth)).json()
    assert body["available"] is False and body["items"] == [] and "unreachable" in body["reason"]
    page = await (await client.get("/admin/media")).text()
    assert "does not answer" in page


def test_app_items_and_bases(monkeypatch):
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", "http://lan:8090/T/files/thuis, http://ts:8090/T/files/thuis")
    assert home_media.api_bases() == ["http://lan:8090/T", "http://ts:8090/T"]
    data = {"items": [
        {"id": "a" * 12, "kind": "films", "title": "A b", "state": "ready", "file": "films/A b/x y.mp4", "size": 5},
        {"id": "b" * 12, "kind": "films", "title": "Conv", "state": "converting", "progress": .4, "file": None},
        {"id": "c" * 12, "kind": "films", "title": "Bad", "state": "failed", "file": None},
        {"id": "d" * 12, "kind": "recordings", "title": "Rec", "state": "ready", "file": "thuis/x-7.ts",
         "original": "20261101-100000-x-7.ts"}]}
    items = home_media.app_items(data, {7}, {})
    assert [i["title"] for i in items] == ["A b", "Conv"]
    assert [s["url"] for s in items[0]["sources"]] == ["http://lan:8090/T/files/films/A%20b/x%20y.mp4",
                                                       "http://ts:8090/T/files/films/A%20b/x%20y.mp4"]
    assert items[1]["sources"] == [] and items[1]["progress_convert"] == .4


async def test_the_address_that_answered_is_tried_first(home, monkeypatch):
    server, tmp = home
    good = f"http://127.0.0.1:{server.port}/{TOKEN}/files/thuis"
    monkeypatch.setenv("TVPROXY_HOME_FILES_URLS", f"http://10.255.255.1:8090/{TOKEN}/files/thuis,{good}")
    home_media._GOOD.clear()
    t = time.time()
    assert (await home_media.call("GET", "/locations"))[0] == 200            # the first one times out
    first = time.time() - t
    t = time.time()
    assert (await home_media.call("GET", "/locations"))[0] == 200
    assert time.time() - t < 1 < first
