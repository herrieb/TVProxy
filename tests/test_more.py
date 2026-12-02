"""More features (docs/MORE-FEATURES.md): details & trailer, subtitles, search + reminders, cast, radio history.
TMDB and OpenSubtitles are local fake servers."""

import re
import sqlite3
import time

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import admin as admin_mod
from app import more
from app import tmdb
from app import today

API = "/api/app/v1"


def H(token):
    return {"Authorization": f"Bearer {token}"}


def db(stores):
    c = sqlite3.connect(stores["recordings"].path)
    c.row_factory = sqlite3.Row
    return c


def add_channel(d, name, group="", url="http://prov.example/live/u/p/1.ts", logo=""):
    slug = re.sub(r"\W+", "-", name.lower()) + f"-{time.monotonic_ns()}"
    cur = d.execute("INSERT INTO channels (slug, display_name, description, logo_url, connection_id, upstream_path, "
                    "created_at, updated_at) VALUES (?,?,?,?,1,?,?,?)", (slug, name, group, logo, url, 1.0, 1.0))
    d.commit()
    return cur.lastrowid


def add_prog(d, channel_id, start, end, title):
    cur = d.execute("INSERT INTO epg_programs (channel_id, guide_channel_id, start_at, end_at, title, description, "
                    "updated_at) VALUES (?,?,?,?,?,?,?)", (channel_id, "x", start, end, title, "", 1.0))
    d.commit()
    return cur.lastrowid


async def login(client, stores, email="twan@x.nl", name="TV"):
    r = await client.post(f"{API}/login", json={"email": email, "password": "geheim1", "device_name": name, "platform": "tv"})
    body = await r.json()
    assert r.status == 201, body
    return body["token"]


@pytest.fixture
async def app(full_app, tmp_path, monkeypatch):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    token = await login(client, stores)
    d = db(stores)
    d.execute("UPDATE viewers SET allowed_channels='[]'")
    d.commit()
    monkeypatch.setenv("TVPROXY_SUBTITLES_DIR", str(tmp_path / "subs"))
    monkeypatch.setattr(tmdb, "MIN_INTERVAL", 0.001)
    more._DEVICES.clear()
    more._CAST.clear()
    return client, stores, data, token


async def fake(routes):
    srv = web.Application()
    for method, path, fn in routes:
        srv.router.add_route(method, path, fn)
    server = TestServer(srv)
    await server.start_server()
    return server


GODFATHER = {"id": 238, "title": "The Godfather", "original_title": "The Godfather", "release_date": "1972-03-14",
             "poster_path": "/gf.jpg", "overview": "A family.", "vote_average": 8.7}


def tmdb_routes(calls):
    async def search_movie(request):
        calls.append(("search", request.query.get("query"), request.query.get("year")))
        return web.json_response({"results": [GODFATHER] if request.query["query"] == "The Godfather" else []})

    async def movie(request):
        calls.append(("movie", request.match_info["id"], request.query.get("append_to_response")))
        return web.json_response(dict(GODFATHER, runtime=175, genres=[{"id": 1, "name": "Drama"}, {"id": 2, "name": "Crime"}],
            credits={"cast": [{"name": f"Actor {i}", "character": f"Role {i}", "profile_path": f"/a{i}.jpg" if i else None}
                              for i in range(14)],
                     "crew": [{"job": "Producer", "name": "Al"}, {"job": "Director", "name": "Francis Ford Coppola"}]},
            videos={"results": [
                {"site": "YouTube", "type": "Teaser", "key": "teaser1", "official": True, "iso_639_1": "en"},
                {"site": "YouTube", "type": "Trailer", "key": "trNL", "official": False, "iso_639_1": "nl", "name": "NL"},
                {"site": "Vimeo", "type": "Trailer", "key": "vim", "official": True, "iso_639_1": "en"},
                {"site": "YouTube", "type": "Trailer", "key": "UaVTIH8mujA", "official": True, "iso_639_1": "en", "name": "Official Trailer"}]}))

    async def search_tv(request):
        calls.append(("search_tv", request.query.get("query")))
        return web.json_response({"results": [{"id": 1396, "name": "Breaking Bad", "original_name": "Breaking Bad",
                                               "first_air_date": "2008-01-20", "origin_country": ["US"], "poster_path": "/bb.jpg",
                                               "overview": "Chemistry.", "vote_average": 8.9}]})

    async def tv(request):
        calls.append(("tv", request.match_info["id"]))
        return web.json_response({"id": 1396, "name": "Breaking Bad", "first_air_date": "2008-01-20", "episode_run_time": [47],
                                  "genres": [{"name": "Drama"}], "created_by": [{"name": "Vince Gilligan"}],
                                  "overview": "Chemistry.", "vote_average": 8.9, "poster_path": "/bb.jpg",
                                  "credits": {"cast": [{"name": "Bryan Cranston", "character": "Walter White", "profile_path": "/bc.jpg"}]},
                                  "videos": {"results": []}})
    return [("GET", "/search/movie", search_movie), ("GET", "/movie/{id}", movie),
            ("GET", "/search/tv", search_tv), ("GET", "/tv/{id}", tv)]


# ---- 1. details ------------------------------------------------------------------------------------

def test_trailer_choice():
    vids = [{"site": "YouTube", "type": "Trailer", "key": "a", "official": False, "iso_639_1": "en"},
            {"site": "YouTube", "type": "Trailer", "key": "b", "official": True, "iso_639_1": "tr"},
            {"site": "YouTube", "type": "Trailer", "key": "c", "official": True, "iso_639_1": "nl"}]
    assert more.pick_trailer(vids)["youtube"] == "c"            # official first, then nl before tr
    assert more.pick_trailer([{"site": "YouTube", "type": "Clip", "key": "x"}]) is None


async def test_details_for_a_provider_film_and_a_show(app, monkeypatch):
    client, stores, data, token = app
    calls = []
    server = await fake(tmdb_routes(calls))
    monkeypatch.setattr(tmdb, "TMDB_API", str(server.make_url("")).rstrip("/"))
    try:
        d = db(stores)
        vod = add_channel(d, "NL: The Godfather (1972)", "Movies: Drama", "http://prov.example/movie/u/p/555.mkv")
        # without a TMDB key: nothing known
        r = await client.get(f"{API}/details?vod={vod}", headers=H(token))
        assert r.status == 404 and (await r.json())["error"]["code"] == "NOT_FOUND"
        await stores["settings"].set("tmdb_key", "abc123")
        r = await client.get(f"{API}/details?vod={vod}", headers=H(token))
        body = await r.json()
        assert r.status == 200, body
        assert body["tmdb_id"] == 238 and body["kind"] == "movie" and body["title"] == "The Godfather"
        assert body["year"] == "1972" and body["runtime_min"] == 175 and body["rating"] == 8.7
        assert body["genres"] == ["Drama", "Crime"] and body["director"] == "Francis Ford Coppola"
        assert len(body["cast"]) == 10 and body["cast"][0]["photo"] == "" and "/img/" in body["cast"][1]["photo"]
        assert body["trailer"] == {"youtube": "UaVTIH8mujA", "url": "https://www.youtube.com/watch?v=UaVTIH8mujA",
                                   "name": "Official Trailer"}
        assert body["subtitles"] is False
        assert ("search", "The Godfather", "1972") in calls
        assert ("movie", "238", "credits,videos") in calls
        # cached: TMDB is not asked again
        calls.clear()
        assert (await client.get(f"{API}/details?vod={vod}", headers=H(token))).status == 200
        assert not calls
        # a show (Films -> Series)
        add_channel(d, "Breaking Bad (2008) S01 E01", "Series: Other", "http://prov.example/series/u/p/9.mkv")
        sid = today.show_id("Breaking Bad", "2008")
        r = await client.get(f"{API}/details?show={sid}", headers=H(token))
        body = await r.json()
        assert r.status == 200 and body["kind"] == "tv" and body["director"] == "Vince Gilligan" and body["runtime_min"] == 47
        assert body["trailer"] is None
        # unknown
        assert (await client.get(f"{API}/details?vod=999999", headers=H(token))).status == 404
        assert (await client.get(f"{API}/details?show=sxxx", headers=H(token))).status == 404
    finally:
        await server.close()


# ---- 2. subtitles -----------------------------------------------------------------------------------

SRT = ("1\r\n00:00:01,000 --> 00:00:03,500\r\n{\\an8}Hallo daar\r\n<i>tweede</i> regel\r\n\r\n"
       "2\r\n00:01:02,5 --> 00:01:04,000\r\nTot ziens\r\n")


def test_srt_to_vtt():
    vtt = more.srt_to_vtt("﻿" + SRT)
    assert vtt.startswith("WEBVTT\n\n")
    assert "00:00:01.000 --> 00:00:03.500\nHallo daar\n<i>tweede</i> regel\n" in vtt
    assert "00:01:02.500 --> 00:01:04.000\nTot ziens" in vtt
    assert "\n1\n" not in vtt and "{" not in vtt
    assert more.decode_subtitle("Türkçe".encode("cp1254"), "tr") == "Türkçe"


async def test_subtitles_without_key_and_with_a_mocked_opensubtitles(app, monkeypatch):
    client, stores, data, token = app
    calls, state = [], {"limit": False}

    def sub(fid, lang, n, release):
        return {"id": str(fid), "attributes": {"language": lang, "download_count": n, "release": release,
                                               "files": [{"file_id": fid, "file_name": release + ".srt"}]}}

    async def search(request):
        calls.append(("os", dict(request.query), request.headers.get("Api-Key"), request.headers.get("User-Agent")))
        return web.json_response({"data": [sub(1, "en", 10, "en-a"), sub(2, "en", 500, "en-b"), sub(3, "en", 40, "en-c"),
                                           sub(4, "en", 30, "en-d"), sub(5, "nl", 7, "nl-a"), sub(6, "tr", 9, "tr-a"),
                                           sub(7, "de", 999, "de-a")]})

    async def download(request):
        body = await request.json()
        calls.append(("download", body))
        if state["limit"]:
            return web.json_response({"message": "You have downloaded your allowed 5 subtitles for 24h"}, status=406)
        return web.json_response({"link": str(request.url.with_path(f"/file/{body['file_id']}.srt"))})

    async def file(request):
        calls.append(("file",))
        return web.Response(body=SRT.encode())
    server = await fake(tmdb_routes(calls) + [("GET", "/subtitles", search), ("POST", "/download", download),
                                             ("GET", "/file/{name}", file)])
    base = str(server.make_url("")).rstrip("/")
    monkeypatch.setattr(tmdb, "TMDB_API", base)
    monkeypatch.setattr(more, "OPENSUBTITLES_API", base)
    try:
        d = db(stores)
        vod = add_channel(d, "NL: The Godfather (1972)", "Movies: Drama", "http://prov.example/movie/u/p/555.mkv")
        await stores["settings"].set("tmdb_key", "abc123")
        r = await client.get(f"{API}/subtitles?vod={vod}", headers=H(token))
        assert await r.json() == {"available": False, "reason": "NO_KEY", "items": []}
        assert (await client.get(f"{API}/subtitles/2.vtt", headers=H(token))).status == 404
        await stores["settings"].set("opensubtitles_key", "oskey")
        body = await (await client.get(f"{API}/subtitles?vod={vod}", headers=H(token))).json()
        assert body["available"] is True
        assert [(i["lang"], i["id"]) for i in body["items"]] == [("nl", "5"), ("en", "2"), ("en", "3"), ("en", "4"), ("tr", "6")]
        assert body["items"][0] == {"id": "5", "lang": "nl", "name": "Nederlands", "release": "nl-a", "downloads": 7}
        s = [c for c in calls if c[0] == "os"][0]
        assert s[1] == {"tmdb_id": "238", "languages": "en,nl,tr"} and s[2] == "oskey" and s[3] == "BerrieTV v1.0"
        calls.clear()
        await client.get(f"{API}/subtitles?vod={vod}", headers=H(token))
        assert not calls                                         # the list is cached
        # the file: a signed link (a <track> sends no header)
        link = (await (await client.get(f"{API}/media-link?path=/subtitles/2.vtt", headers=H(token))).json())["url"]
        r = await client.get(link[link.index("/api/"):])
        assert r.status == 200 and r.headers["Content-Type"].startswith("text/vtt")
        text = await r.text()
        assert text.startswith("WEBVTT") and "00:00:01.000 --> 00:00:03.500" in text
        assert [c[0] for c in calls] == ["download", "file"] and calls[0][1] == {"file_id": 2}
        calls.clear()
        assert (await client.get(f"{API}/subtitles/2.vtt", headers=H(token))).status == 200
        assert not calls                                         # kept on disk
        # an id that was never listed is not downloaded
        assert (await client.get(f"{API}/subtitles/99.vtt", headers=H(token))).status == 404
        # the daily limit
        state["limit"] = True
        r = await client.get(f"{API}/subtitles/3.vtt", headers=H(token))
        body = await r.json()
        assert r.status == 503 and body["error"]["code"] == "SUBTITLE_LIMIT" and "24h" in body["error"]["message"]
        # an episode: by the show's TMDB id + season + episode
        calls.clear()
        ep = add_channel(d, "Breaking Bad (2008) S02 E03", "Series: Other", "http://prov.example/series/u/p/9.mkv")
        await client.get(f"{API}/subtitles?vod={ep}", headers=H(token))
        s = [c for c in calls if c[0] == "os"][0]
        assert s[1] == {"parent_tmdb_id": "1396", "season_number": "2", "episode_number": "3", "languages": "en,nl,tr"}
    finally:
        await server.close()


def test_subtitle_files_are_kept_forever(tmp_path):
    d = sqlite3.connect(str(tmp_path / "x.db"))
    more.init_schema(d)
    old = tmp_path / "1.vtt"
    old.write_text("WEBVTT\n")
    d.execute("INSERT INTO subtitle_files (file_id, lang, path, last_used) VALUES ('1','en',?,?)", (str(old), time.time() - 400 * 86400))
    d.execute("INSERT INTO subtitle_files (file_id, lang, path, last_used) VALUES ('2','en','',?)", (time.time(),))
    more._touch(d, "2", str(tmp_path / "2.vtt"))
    assert old.exists() and d.execute("SELECT path FROM subtitle_files WHERE file_id='1'").fetchone()[0] == str(old)


@pytest.fixture(autouse=True)
def _fresh_opensubtitles_login():
    saved = dict(more._OS)
    more._OS.update(token="", base="", at=0.0, who="", remaining=None, reset="", blocked_until=0.0, login_error="")
    yield
    more._OS.clear()
    more._OS.update(saved)


async def test_subtitles_signed_in_with_the_account_and_the_daily_limit(app, monkeypatch):
    """With an account the downloads are signed in (more a day); a login that ran out is renewed once; when the day's
    downloads are used up OpenSubtitles is not asked again until its reset, and stored files keep working."""
    client, stores, data, token = app
    calls, state = [], {"remaining": 19, "expire": False, "logins": 0}

    async def login(request):
        body = await request.json()
        calls.append(("login", body))
        if body["password"] != "pw":
            return web.json_response({"message": "Error, invalid username/password", "status": 400}, status=400)
        state["logins"] += 1
        return web.json_response({"token": f"tok{state['logins']}",
                                  "base_url": "vip-api.opensubtitles.com", "user": {"allowed_downloads": 20}})

    async def search(request):
        return web.json_response({"data": [
            {"id": str(f), "attributes": {"language": "en", "download_count": 10 - f, "release": f"r{f}",
                                          "files": [{"file_id": f, "file_name": "x.srt"}]}} for f in (1, 2, 3)]})

    async def download(request):
        auth = request.headers.get("Authorization", "")
        calls.append(("download", auth))
        if state["expire"]:
            state["expire"] = False
            return web.json_response({"message": "token expired"}, status=401)
        if state["remaining"] <= 0:
            return web.json_response({"message": "You have downloaded your allowed 20 subtitles for 24h",
                                      "remaining": 0, "reset_time_utc": "2999-01-01T00:00:00.000Z"}, status=406)
        state["remaining"] -= 1
        return web.json_response({"link": str(request.url.with_path("/file/x.srt")), "remaining": state["remaining"],
                                  "reset_time_utc": "2999-01-01T00:00:00.000Z"})

    async def file(request):
        return web.Response(body=SRT.encode())
    server = await fake(tmdb_routes(calls) + [("POST", "/login", login), ("GET", "/subtitles", search),
                                             ("POST", "/download", download), ("GET", "/file/{name}", file)])
    base = str(server.make_url("")).rstrip("/")
    monkeypatch.setattr(tmdb, "TMDB_API", base)
    monkeypatch.setattr(more, "OPENSUBTITLES_API", base)
    try:
        d = db(stores)
        vod = add_channel(d, "NL: The Godfather (1972)", "Movies: Drama", "http://prov.example/movie/u/p/555.mkv")
        for k, v in (("tmdb_key", "abc123"), ("opensubtitles_key", "oskey"), ("opensubtitles_user", "twan"),
                     ("opensubtitles_password", "pw")):
            await stores["settings"].set(k, v)
        await client.get(f"{API}/subtitles?vod={vod}", headers=H(token))
        assert (await client.get(f"{API}/subtitles/1.vtt", headers=H(token))).status == 200
        assert [c for c in calls if c[0] in ("login", "download")] == [
            ("login", {"username": "twan", "password": "pw"}), ("download", "Bearer tok1")]
        assert more.subtitle_status()["signed_in"] and more.subtitle_status()["remaining"] == 18
        # the login ran out: signed in again, once, and the download goes through
        calls.clear(); state["expire"] = True
        assert (await client.get(f"{API}/subtitles/2.vtt", headers=H(token))).status == 200
        assert [c[0] for c in calls if c[0] in ("login", "download")] == ["download", "login", "download"]
        assert calls[-1] == ("download", "Bearer tok2")
        # the day's downloads used up: asked once, then not again until the reset
        state["remaining"] = 0; calls.clear()
        r = await client.get(f"{API}/subtitles/3.vtt", headers=H(token))
        assert r.status == 503 and (await r.json())["error"]["code"] == "SUBTITLE_LIMIT"
        r = await client.get(f"{API}/subtitles/3.vtt", headers=H(token))
        assert r.status == 503 and len([c for c in calls if c[0] == "download"]) == 1
        assert (await client.get(f"{API}/subtitles/1.vtt", headers=H(token))).status == 200     # stored: still fine
        # a wrong password: downloads with the key only (and the website says why)
        more._OS.update(token="", blocked_until=0.0)
        await stores["settings"].set("opensubtitles_password", "wrong")
        state["remaining"] = 5; calls.clear()
        assert (await client.get(f"{API}/subtitles/3.vtt", headers=H(token))).status == 200
        assert calls[-1] == ("download", "") and "invalid" in more.subtitle_status()["login_error"]
    finally:
        await server.close()


# ---- 3. search + reminders ---------------------------------------------------------------------------

async def test_search_everything(app):
    client, stores, data, token = app
    d = db(stores)
    now = time.time()
    espn = [c["id"] for c in data["channels"] if c["display_name"] == "NL: ESPN 1 FHD"][0]
    espn_hd = [c["id"] for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD"][0]
    p1 = add_prog(d, espn, now + 3600, now + 9000, "Fenerbahçe - Galatasaray")
    add_prog(d, espn_hd, now + 3600, now + 9000, "Fenerbahçe - Galatasaray")       # the HD variant: once
    add_prog(d, espn, now + 10 * 86400, now + 10 * 86400 + 60, "Fenerbahce - Later")  # beyond 7 days
    add_prog(d, espn, now - 7200, now - 3600, "Fenerbahce - Earlier")                 # over
    add_channel(d, "TR: Fenerbahçe TV", "Türkiye - Sport")
    vod = add_channel(d, "NL: Fenerbahçe Story (2020)", "Movies: Docu", "http://prov.example/movie/u/p/7.mkv")
    more.radio_mod.ensure(d)
    d.execute("INSERT INTO radio_stations (name, country, stream_url, created_at) VALUES ('Radyo Fenerbahçe','Türkiye','http://r',0)")
    d.commit()
    for q in ("galatasaray FENERBAHCE", "fener"):
        r = await client.get(f"{API}/search", params={"q": q}, headers=H(token))
        body = await r.json()
        assert r.status == 200, body
        assert [p["title"] for p in body["programmes"]] == ["Fenerbahçe - Galatasaray"], q
    assert body["programmes"][0]["id"] == p1 and body["programmes"][0]["recording"] is None
    assert body["programmes"][0]["reminder"] is False
    assert [c["name"] for c in body["channels"]] == ["TR: Fenerbahçe TV"]
    assert [(f["id"], f["vod"], f["title"], f["year"]) for f in body["films"]] == [(f"p{vod}", vod, "Fenerbahçe Story", "2020")]
    assert [s["name"] for s in body["radio"]] == ["Radyo Fenerbahçe"] and body["series"] == []
    # the channel once, at its best quality
    body = await (await client.get(f"{API}/search?q=espn", headers=H(token))).json()
    assert body["channels"] == [{"channel_id": espn, "name": "NL: ESPN 1 FHD"}]
    # word starts only, at least 2 letters
    assert (await (await client.get(f"{API}/search?q=nerbah", headers=H(token))).json())["programmes"] == []
    assert (await client.get(f"{API}/search?q=f", headers=H(token))).status == 422
    # a reminder shows in the search
    assert (await client.post(f"{API}/reminders", json={"program_id": p1}, headers=H(token))).status == 201
    body = await (await client.get(f"{API}/search?q=fener", headers=H(token))).json()
    assert body["programmes"][0]["reminder"] is True


async def test_reminders(app):
    client, stores, data, token = app
    d = db(stores)
    now = time.time()
    npo = [c["id"] for c in data["channels"] if c["display_name"] == "NL: NPO 1"][0]
    later = add_prog(d, npo, now + 3600, now + 5400, "Journaal")
    soon = add_prog(d, npo, now + 600, now + 1200, "Weer")
    started = add_prog(d, npo, now - 60, now + 1200, "Nu")
    for pid in (later, soon):
        r = await client.post(f"{API}/reminders", json={"program_id": pid}, headers=H(token))
        assert r.status == 201
    assert (await client.post(f"{API}/reminders", json={"program_id": started}, headers=H(token))).status == 422
    assert (await client.post(f"{API}/reminders", json={"program_id": 99999}, headers=H(token))).status == 404
    items = (await (await client.get(f"{API}/reminders", headers=H(token))).json())["items"]
    assert [i["title"] for i in items] == ["Weer", "Journaal"]
    assert items[0] == {"program_id": soon, "channel_id": npo, "channel": "NL: NPO 1", "title": "Weer",
                        "start": pytest.approx(now + 600), "end": pytest.approx(now + 1200)}
    assert (await client.delete(f"{API}/reminders/{soon}", headers=H(token))).status == 204
    # past ones are deleted
    d.execute("UPDATE app_reminders SET start_at=? WHERE program_id=?", (now - 10, later))
    d.commit()
    assert (await (await client.get(f"{API}/reminders", headers=H(token))).json())["items"] == []
    assert d.execute("SELECT COUNT(*) FROM app_reminders").fetchone()[0] == 0


# ---- 4. cast -----------------------------------------------------------------------------------------

async def test_cast_between_two_devices(app):
    client, stores, data, token = app
    phone = await login(client, stores, name="Phone")
    r = await client.post(f"{API}/devices/hello", json={"device_id": "tv-1234", "name": "Living room TV", "kind": "webos",
                                                         "can_play": True}, headers=H(token))
    assert r.status == 200
    await client.post(f"{API}/devices/hello", json={"device_id": "ph-5678", "name": "Twan's phone", "kind": "phone"},
                      headers=H(phone))
    # the old device list stays as it was (no ?self=)
    old = (await (await client.get(f"{API}/devices", headers=H(phone))).json())["items"]
    assert "platform" in old[0] and "device_id" not in old[0]
    items = (await (await client.get(f"{API}/devices?self=ph-5678", headers=H(phone))).json())["items"]
    assert [(i["device_id"], i["name"], i["kind"], i["playing"]) for i in items] == [("tv-1234", "Living room TV", "webos", "")]
    assert [i["device_id"] for i in (await (await client.get(f"{API}/cast/devices", headers=H(phone))).json())["items"]] == \
        ["tv-1234", "ph-5678"]
    # nothing waiting
    assert await (await client.get(f"{API}/cast/next?device_id=tv-1234", headers=H(token))).json() == \
        {"item": None, "position_s": 0, "from": ""}
    r = await client.post(f"{API}/cast", json={"device_id": "tv-1234", "from_device_id": "ph-5678",
                                               "item": {"kind": "provider", "vod": 555}, "position_s": 812}, headers=H(phone))
    assert r.status == 202
    got = await (await client.get(f"{API}/cast/next?device_id=tv-1234", headers=H(token))).json()
    assert got == {"item": {"kind": "provider", "vod": 555}, "position_s": 812, "from": "Twan's phone"}
    # taken once
    assert (await (await client.get(f"{API}/cast/next?device_id=tv-1234", headers=H(token))).json())["item"] is None
    # bad items, unknown devices
    assert (await client.post(f"{API}/cast", json={"device_id": "tv-1234", "item": {"kind": "film"}}, headers=H(phone))).status == 422
    assert (await client.post(f"{API}/cast", json={"device_id": "nope-0000", "item": {"kind": "live", "channel_id": 1}},
                              headers=H(phone))).status == 404
    # expires after 60 s; devices not seen for 3 min drop off
    await client.post(f"{API}/cast", json={"device_id": "tv-1234", "item": {"kind": "live", "channel_id": 1}}, headers=H(phone))
    for c in more._CAST.values():
        c["at"] -= 61
    assert (await (await client.get(f"{API}/cast/next?device_id=tv-1234", headers=H(token))).json())["item"] is None
    for dev in more._DEVICES.values():
        dev["seen_at"] -= 200
    assert (await (await client.get(f"{API}/devices?self=x", headers=H(phone))).json())["items"] == []


async def test_cast_is_per_account(app):
    client, stores, data, token = app
    await stores["admin_users"].create("other@x.nl", "Other", "geheim1", "owner")
    other = await login(client, stores, email="other@x.nl", name="Other TV")
    await client.post(f"{API}/devices/hello", json={"device_id": "tv-1234", "name": "TV", "kind": "webos"}, headers=H(token))
    assert (await (await client.get(f"{API}/devices?self=z", headers=H(other))).json())["items"] == []
    assert (await client.post(f"{API}/cast", json={"device_id": "tv-1234", "item": {"kind": "live", "channel_id": 1}},
                              headers=H(other))).status == 404


# ---- 7. radio history ---------------------------------------------------------------------------------

async def test_radio_history(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    more.radio_mod.ensure(d)
    sid = d.execute("INSERT INTO radio_stations (name, country, stream_url, created_at) VALUES ('X','NL','http://r',0)").lastrowid
    d.commit()
    songs = iter(["Queen - Bohemian Rhapsody", "Queen - Bohemian Rhapsody", "", "ABBA - SOS", "Jingle"])

    async def now_playing(url):
        return next(songs)
    monkeypatch.setattr(more.radio_mod, "now_playing", now_playing)
    for _ in range(5):
        assert (await client.get(f"{API}/radio/{sid}/now", headers=H(token))).status == 200
    items = (await (await client.get(f"{API}/radio/{sid}/history", headers=H(token))).json())["items"]
    assert [(i["artist"], i["title"], i["raw"]) for i in items] == [("", "Jingle", "Jingle"), ("ABBA", "SOS", "ABBA - SOS"),
                                                                    ("Queen", "Bohemian Rhapsody", "Queen - Bohemian Rhapsody")]
    assert items[0]["at"] >= items[1]["at"]
    for n in range(60):
        more.remember_song(d, sid, f"Song {n}", time.time() + n)
    assert d.execute("SELECT COUNT(*) FROM radio_history WHERE station_id=?", (sid,)).fetchone()[0] == 50
    items = (await (await client.get(f"{API}/radio/{sid}/history", headers=H(token))).json())["items"]
    assert len(items) == 30 and items[0]["raw"] == "Song 59"
    assert (await client.get(f"{API}/radio/99999/history", headers=H(token))).status == 404


# ---- admin ------------------------------------------------------------------------------------------

async def test_opensubtitles_key_on_the_website(app, monkeypatch):
    client, stores, data, token = app
    monkeypatch.delenv("TVPROXY_HOME_FILES_URLS", raising=False)
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    page = await (await client.get("/admin/media")).text()
    assert "OpenSubtitles API key" in page and "off (no key)" in page
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', page).group(1)
    r = await client.post("/admin/media/opensubtitles", data={"_csrf": csrf, "key": "oskey"}, allow_redirects=False)
    assert r.status == 302 and await stores["settings"].get("opensubtitles_key") == "oskey"
    page = await (await client.get("/admin/media")).text()
    assert "Subtitles in the apps: on" in page and "without an account" in page and "kept forever" in page
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', page).group(1)
    r = await client.post("/admin/media/opensubtitles", data={"_csrf": csrf, "key": "", "user": "twan", "password": "pw"},
                          allow_redirects=False)
    assert r.status == 302
    assert (await stores["settings"].get("opensubtitles_user"), await stores["settings"].get("opensubtitles_password"),
            await stores["settings"].get("opensubtitles_key")) == ("twan", "pw", "oskey")
    page = await (await client.get("/admin/media")).text()
    assert "account twan" in page and 'value="twan"' in page and "pw" not in re.findall(r'value="([^"]*)"', page)
