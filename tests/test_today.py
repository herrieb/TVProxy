"""Today page, Series and Continue watching (docs/TODAY-SERIES.md), and the TMDB cache on the Pi."""

import datetime as dt
import json
import re
import sqlite3
import time

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import admin as admin_mod
from app import tmdb
from app import today

API = "/api/app/v1"


def H(token):
    return {"Authorization": f"Bearer {token}"}


@pytest.fixture
async def app(full_app):
    client, stores, seed = full_app
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    r = await client.post(f"{API}/login", json={"email": "twan@x.nl", "password": "geheim1",
                                                "device_name": "TV", "platform": "tv"})
    body = await r.json()
    assert r.status == 201, body
    d = db(stores)
    d.execute("UPDATE viewers SET allowed_channels='[]'")         # the whole playlist
    d.commit()
    today._HIGHLIGHTS.clear()
    today._WEATHER.clear()
    today._MATCHES_CACHE.clear()      # the matches of the last test
    today._FILMS_CACHE.clear()
    today._SUGGESTIONS_CACHE.clear()
    return client, stores, data, body["token"]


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


def cache(d, kind, query, year, answer):
    tmdb.store(d, kind, query, year, answer)


def tv_answer(id_, name, country, year="2020", rating=8.0):
    return {"id": id_, "name": name, "year": year, "origin_country": [country],
            "poster": f"https://image.tmdb.org/t/p/w342/{id_}.jpg", "overview": f"About {name}", "rating": rating}


def movie_answer(id_, title, year, rating=6.6):
    return {"id": id_, "title": title, "original_title": title, "year": year,
            "poster": f"https://image.tmdb.org/t/p/w342/m{id_}.jpg", "overview": f"About {title}", "rating": rating}


def local(day, h, m=0):
    return today.at_local(day, h, m)


# ---- 1. series -------------------------------------------------------------------------------

def test_episode_names():
    assert today.parse_episode("Under Salt Marsh (2026) S01 E02") == ("Under Salt Marsh", "2026", 1, 2)
    assert today.parse_episode("Beyond Paradise (2023) S01 E00") == ("Beyond Paradise", "2023", 1, 0)
    assert today.parse_episode("Show S01E04") == ("Show", "", 1, 4)
    assert today.parse_episode("My Life with the Walter Boys (NE) S03 E07") == ("My Life with the Walter Boys", "", 3, 7)
    assert today.parse_episode("EN: The Simpsons S05 E03") == ("The Simpsons", "", 5, 3)
    assert today.parse_episode("Just a film (2020)") is None


def test_episodes_are_grouped_per_show_across_groups():
    rows = [{"id": 1, "display_name": "The Bear (2022) S01 E02", "description": "Series: Other"},
            {"id": 2, "display_name": "The Bear (2022) S01 E01", "description": "Series: HBO "},
            {"id": 3, "display_name": "The Bear (2022) S01 E01", "description": "Series: Netflix"},   # twice: once
            {"id": 4, "display_name": "THE BEAR S02 E01", "description": "Series: Other"},           # no year: joins
            {"id": 5, "display_name": "Shrinking (2023) S01 E01", "description": "Series: Apple TV+"}]
    shows = today.group_shows(rows)
    assert set(shows) == {("the bear", "2022"), ("shrinking", "2023")}
    bear = shows[("the bear", "2022")]["episodes"]
    assert sorted(bear) == [(1, 1), (1, 2), (2, 1)] and bear[(1, 1)]["id"] == 2


async def test_episodes_leave_channels_and_play_through_vod(app):
    client, stores, data, token = app
    body = b"episode-bytes" * 100

    async def ep(request):
        return web.Response(body=body)
    srv = web.Application()
    srv.router.add_get("/series/u/p/9.mkv", ep)
    server = TestServer(srv)
    await server.start_server()
    try:
        d = db(stores)
        before = (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]
        eid = add_channel(d, "Under Salt Marsh (2026) S01 E02", "Series: Other", str(server.make_url("/series/u/p/9.mkv")))
        names = [c["name"] for c in (await (await client.get(f"{API}/channels?limit=5000", headers=H(token))).json())["items"]]
        assert "Under Salt Marsh (2026) S01 E02" not in names and len(names) == len(before)
        films = (await (await client.get(f"{API}/films", headers=H(token))).json())["items"]
        assert not [f for f in films if f.get("vod") == eid]                 # not a film either
        r = await client.get(f"{API}/vod/{eid}", headers=H(token))
        assert r.status == 200 and await r.read() == body
        assert (await client.put(f"{API}/films/p{eid}/progress", headers=H(token),
                                 json={"position_s": 100, "duration_s": 3000})).status == 200
    finally:
        await server.close()


async def test_series_only_american_shows_with_seasons_and_progress(app):
    client, stores, data, token = app
    d = db(stores)
    ids = {}
    for name, group in [("The Simpsons (1989) S01 E02", "Series: Other"), ("The Simpsons (1989) S01 E01", "Series: Other"),
                        ("The Simpsons (1989) S02 E01", "Series: HBO "), ("Beyond Paradise (2023) S01 E00", "Series: Netflix"),
                        ("Unknown Show S01 E01", "Series: Netflix"), ("Some Turkish Show S01 E01", "Dizi: TR")]:
        ids[name] = add_channel(d, name, group, f"http://prov.example/series/u/p/{len(ids)}.mkv")
    cache(d, "tv", "the simpsons", "1989", tv_answer(456, "The Simpsons", "US", "1989", 8.7))
    cache(d, "tv", "beyond paradise", "2023", tv_answer(789, "Beyond Paradise", "GB", "2023"))   # British: out
    cache(d, "season", "456", "1", {"episodes": {"1": "Simpsons Roasting on an Open Fire", "2": "Bart the Genius"}})
    e1 = ids["The Simpsons (1989) S01 E01"]
    await client.put(f"{API}/films/p{e1}/progress", headers=H(token), json={"position_s": 60, "duration_s": 1320})
    r = await client.get(f"{API}/series", headers=H(token))
    out = await r.json()
    assert [s["title"] for s in out["items"]] == ["The Simpsons"]
    show = out["items"][0]
    assert set(show) == {"id", "title", "year", "poster", "overview", "rating", "seasons", "following", "new_episodes"}
    assert show["following"] is False and show["new_episodes"] == []
    assert show["id"] == today.show_id("The Simpsons", "1989") and show["id"].startswith("s")
    assert (show["year"], show["rating"], show["overview"]) == ("1989", 8.7, "About The Simpsons")
    assert "/api/app/v1/img/" in show["poster"]
    assert [s["season"] for s in show["seasons"]] == [1, 2]
    s1 = show["seasons"][0]["episodes"]
    assert [e["episode"] for e in s1] == [1, 2]
    first = s1[0]
    assert set(first) == {"id", "vod", "season", "episode", "title", "container", "progress"}
    assert (first["id"], first["vod"], first["title"], first["container"]) == \
        (f"p{e1}", e1, "Simpsons Roasting on an Open Fire", "mkv")
    assert first["progress"]["position_s"] == 60 and s1[1]["progress"] is None
    assert show["seasons"][1]["episodes"][0]["title"] == "Episode 1"          # name not known (yet)
    # delta list: same copy -> 304
    again = await client.get(f"{API}/series", headers={**H(token), "If-None-Match": r.headers["ETag"]})
    assert again.status == 304


async def test_follow_a_series_new_episodes_on_today_until_seen(app):
    """Follow The Simpsons: what it has now is known. The provider adds S02 E02 and E03: both new on the series list,
    the first on Today. Playing one makes it not new; opening the show page (seen) clears the rest. Unfollow: gone."""
    client, stores, data, token = app
    d = db(stores)
    for i, name in enumerate(["The Simpsons (1989) S01 E01", "The Simpsons (1989) S02 E01"]):
        add_channel(d, name, "Series: Other", f"http://prov.example/series/u/p/{i}.mkv")
    cache(d, "tv", "the simpsons", "1989", tv_answer(456, "The Simpsons", "US", "1989", 8.7))
    cache(d, "season", "456", "2", {"episodes": {"2": "Lisa's Pony"}})
    sid = today.show_id("The Simpsons", "1989")
    assert (await client.put(f"{API}/series/sabc/follow", headers=H(token))).status == 404
    assert (await client.put(f"{API}/series/s000000000000/follow", headers=H(token))).status == 404
    r = await client.put(f"{API}/series/{sid}/follow", headers=H(token))
    assert (await r.json()) == {"show_id": sid, "title": "The Simpsons", "following": True}
    show = (await (await client.get(f"{API}/series", headers=H(token))).json())["items"][0]
    assert show["following"] and show["new_episodes"] == []
    assert (await (await client.get(f"{API}/today", headers=H(token))).json())["new_episodes"] == []
    e2 = add_channel(d, "The Simpsons (1989) S02 E02", "Series: Other", "http://prov.example/series/u/p/8.mkv")
    e3 = add_channel(d, "The Simpsons (1989) S02 E03", "Series: Other", "http://prov.example/series/u/p/9.mkv")
    show = (await (await client.get(f"{API}/series", headers=H(token))).json())["items"][0]
    assert show["new_episodes"] == [f"p{e2}", f"p{e3}"]
    t = (await (await client.get(f"{API}/today", headers=H(token))).json())["new_episodes"]
    assert len(t) == 1 and t[0]["show_id"] == sid and t[0]["count"] == 2 and t[0]["title"] == "The Simpsons"
    assert t[0]["episode"] == {"id": f"p{e2}", "vod": e2, "season": 2, "episode": 2, "title": "Lisa's Pony"}
    assert "/img/" in t[0]["poster"]
    await client.put(f"{API}/films/p{e2}/progress", headers=H(token), json={"position_s": 60, "duration_s": 1320})
    f = (await (await client.get(f"{API}/series/follows", headers=H(token))).json())["items"]
    assert f[0]["new"] == [f"p{e3}"], "played: not new any more"
    assert (await client.post(f"{API}/series/{sid}/seen", headers=H(token))).status == 200
    assert (await (await client.get(f"{API}/today", headers=H(token))).json())["new_episodes"] == []
    assert (await client.delete(f"{API}/series/{sid}/follow", headers=H(token))).status == 200
    assert (await (await client.get(f"{API}/series/follows", headers=H(token))).json())["items"] == []
    assert (await client.get(f"{API}/series/follows")).status == 401


async def test_tmdb_warm_up_fills_the_cache_rate_limited(app, monkeypatch):
    client, stores, data, token = app
    calls = []

    async def search_tv(request):
        calls.append(("tv", request.query.get("query"), request.headers.get("Authorization"), request.query.get("api_key")))
        q = request.query["query"]
        if q == "The Simpsons":
            return web.json_response({"results": [{"id": 456, "name": "The Simpsons", "original_name": "The Simpsons",
                                                   "first_air_date": "1989-12-17", "origin_country": ["US"],
                                                   "poster_path": "/s.jpg", "overview": "Springfield", "vote_average": 8.66}]})
        return web.json_response({"results": []})

    async def season(request):
        calls.append(("season", request.match_info["n"]))
        return web.json_response({"episodes": [{"episode_number": 1, "name": "Pilot"}]})

    async def search_movie(request):
        calls.append(("movie", request.query.get("query")))
        if request.query["query"] == "Meg 2: The Trench":
            return web.json_response({"results": [{"id": 615656, "title": "Meg 2: The Trench", "original_title": "Meg 2: The Trench",
                                                   "release_date": "2023-08-02", "poster_path": "/meg.jpg",
                                                   "overview": "Deep", "vote_average": 6.6}]})
        return web.json_response({"results": [{"id": 1, "title": "Something else", "release_date": "2001-01-01"}]})

    async def top(request):
        calls.append(("top", request.query.get("page")))
        return web.json_response({"results": [{"id": 238, "title": "The Godfather", "original_title": "The Godfather",
                                               "release_date": "1972-03-14", "vote_average": 8.7}]
                                  if request.query.get("page") == "1" else []})
    srv = web.Application()
    srv.router.add_get("/search/tv", search_tv)
    srv.router.add_get("/tv/{id}/season/{n}", season)
    srv.router.add_get("/search/movie", search_movie)
    srv.router.add_get("/movie/top_rated", top)
    server = TestServer(srv)
    await server.start_server()
    monkeypatch.setattr(tmdb, "TMDB_API", str(server.make_url("")).rstrip("/"))
    monkeypatch.setattr(tmdb, "MIN_INTERVAL", 0.001)
    try:
        d = db(stores)
        path = stores["recordings"].path
        assert await tmdb.run_once(path) == 0                            # no key: nothing asked
        assert not calls
        await stores["settings"].set("tmdb_key", "abc123")
        add_channel(d, "The Simpsons (1989) S01 E01", "Series: Other", "http://prov.example/series/u/p/1.mkv")
        add_channel(d, "Nobody Knows S01 E01", "Series: Other", "http://prov.example/series/u/p/2.mkv")
        veronica = add_channel(d, "NL: Veronica HD", "Netherland - General")
        now = time.time()
        start, _ = today.tonight(now)
        add_prog(d, veronica, max(start, now) + 60, max(start, now) + 60 + 7200, "Meg 2: The Trench Actie")
        add_prog(d, veronica, max(start, now) + 120, max(start, now) + 120 + 6000, "Lange Talkshow")
        n = await tmdb.run_once(path)
        assert n == 2 + 25 + 2 + 1 + 1 + 10 + 3          # 2 films, 25 top-rated pages, 2 shows, 1 season, 1 age rating,
        #                                                    10 popular pages and 3 genre lists (Berrie picks)
        assert ("tv", "The Simpsons", None, "abc123") in calls              # v3 key as ?api_key=
        assert tmdb.known(d, "tv", "the simpsons", "1989")["origin_country"] == ["US"]
        assert tmdb.cached(d, "tv", "nobody knows", "") is None             # asked, not known: kept as "not found"
        assert tmdb.known(d, "movie", "meg 2 the trench")["year"] == "2023"
        assert tmdb.cached(d, "movie", "lange talkshow", "") is None        # no exact title: not a film
        assert tmdb.known(d, "season", "456", "1") == {"episodes": {"1": "Pilot"}}
        assert [t["title"] for t in tmdb.top_rated(d)] == ["The Godfather"]
        calls.clear()
        assert await tmdb.run_once(path) == 0 and not calls                # all fresh: nothing asked again
        # the series list answers from that cache: the unknown show is left out
        items = (await (await client.get(f"{API}/series", headers=H(token))).json())["items"]
        assert [s["title"] for s in items] == ["The Simpsons"]
    finally:
        await server.close()


def test_tmdb_v4_token_goes_in_the_header():
    headers, params = tmdb.headers_for("eyJhbGciOi")
    assert headers == {"Authorization": "Bearer eyJhbGciOi"} and params == {}


# ---- 2. continue watching ----------------------------------------------------------------------

async def test_continue_watching(app):
    client, stores, data, token = app
    d = db(stores)
    film = add_channel(d, "NL: Coco - 2017", "Movies: NL", "http://prov.example/movie/u/p/77.mkv")
    eps = {n: add_channel(d, f"The Simpsons (1989) S05 E0{n}", "Series: Other", f"http://prov.example/series/u/p/5{n}.mkv")
           for n in (1, 2, 3)}
    last = add_channel(d, "Shrinking (2023) S01 E01", "Series: Apple TV+", "http://prov.example/series/u/p/90.mkv")
    gone = add_channel(d, "NL: Gone - 2010", "Movies: NL", "http://prov.example/movie/u/p/78.mkv")
    cache(d, "tv", "the simpsons", "1989", tv_answer(456, "The Simpsons", "US", "1989"))
    cache(d, "season", "456", "5", {"episodes": {"3": "Homer Goes to College"}})
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "F1: GP Qatar",
                                            time.time() - 9000, time.time() - 1800, "Europe/Amsterdam")
    await stores["recordings"].update(rec["id"], status="completed")
    account = 1

    def progress(fid, pos, dur, watched, at):
        d.execute("INSERT OR REPLACE INTO app_film_progress VALUES (?,?,?,?,?,?)", (account, fid, pos, dur, watched, at))
        d.commit()
    progress(f"p{film}", 600, 5400, 0, 100)
    progress(f"p{eps[2]}", 1320, 1320, 1, 300)          # finished: the next one (E03) instead
    progress(f"p{last}", 1800, 1800, 1, 400)            # finished, no next episode: left out
    progress(f"p{gone}", 900, 5400, 0, 250)
    progress(f"p{eps[1]}", 20, 1320, 0, 50)             # < 30 s: not "started"
    d.execute("INSERT INTO app_progress VALUES (?,?,?,?,?,?,?)", (account, rec["id"], 812, 0, 7200, 0, 200))
    d.commit()
    d.execute("UPDATE channels SET enabled=0 WHERE id=?", (gone,))          # no longer there: skipped
    d.commit()
    items = (await (await client.get(f"{API}/continue", headers=H(token))).json())["items"]
    assert [(i["kind"], i["id"]) for i in items] == [("episode", f"p{eps[3]}"), ("recording", f"r{rec['id']}"),
                                                     ("provider", f"p{film}")]
    ep = items[0]
    assert set(ep) == {"kind", "id", "title", "subtitle", "poster", "position_s", "duration_s", "updated_at",
                       "vod", "film_id", "recording_id", "show_id"}
    assert (ep["title"], ep["subtitle"], ep["position_s"], ep["vod"], ep["updated_at"]) == \
        ("The Simpsons", "S05 E03 · Homer Goes to College", 0, eps[3], 300)
    assert ep["show_id"] == today.show_id("The Simpsons", "1989") and ep["film_id"] is None
    r = items[1]
    assert (r["title"], r["position_s"], r["recording_id"], r["vod"]) == ("F1: GP Qatar", 812, rec["id"], None)
    p = items[2]
    assert (p["title"], p["subtitle"], p["vod"], p["position_s"], p["duration_s"]) == ("Coco", "2017", film, 600, 5400)
    # at most 20, newest first
    for n in range(30):
        cid = add_channel(d, f"NL: Film {n} - 2001", "Movies: NL", f"http://prov.example/movie/u/p/{1000 + n}.mkv")
        progress(f"p{cid}", 100, 5000, 0, 1000 + n)
    items = (await (await client.get(f"{API}/continue", headers=H(token))).json())["items"]
    assert len(items) == 20 and items[0]["title"] == "NL: Film 29".replace("NL: ", "")
    assert [i["updated_at"] for i in items] == sorted((i["updated_at"] for i in items), reverse=True)


# ---- 3. matches ------------------------------------------------------------------------------

def _films_db(tmp_path):
    path = str(tmp_path / "f.db")
    from app.stores import ChannelStore, ViewerStore, RecordingStore
    for s in (ChannelStore(path), ViewerStore(path), RecordingStore(path)):
        s.init_schema()
    from app.epg import EpgStore
    EpgStore(path).init_schema()
    from app import app_api
    app_api.init_schema(path)
    d = sqlite3.connect(path)
    d.row_factory = sqlite3.Row
    return d

def test_match_titles():
    m = today.parse_match("SUPER LIG (26-27) 13. HAFTA FENERBAHCE - ERZURUMSPOR")
    assert (m["home"], m["away"], m["competition"]) == ("Fenerbahçe", "Erzurumspor", "Süper Lig")
    assert today.parse_match("SUPER LIG (26-27) 13. HAFTA FENERBAHCE - ERZURUMSPOR - BANT -") is None   # rerun
    assert today.parse_match("Eredivisie samenvatting Feyenoord - Ajax (samenvatting)") is None
    assert today.parse_match("BSL (26-27) 05.Hafta Karşıyaka - Fenerbahçe Tarfin / Bant") is None       # basketball rerun
    m = today.parse_match("Galatasaray - Aston Villa")
    assert (m["home"], m["away"], m["competition"]) == ("Galatasaray", "Aston Villa", "")   # the channel says it
    assert today.parse_match("UEFA Champions League: Ajax vs Inter")["competition"] == "Champions League"
    assert today.parse_match("Go Ahead Eagles - FC Twente")["competition"] == "Eredivisie"
    m = today.parse_match("GA Eagles - Başakşehir")
    assert (m["home"], m["away"], m["competition"]) == ("Go Ahead Eagles", "Başakşehir", "")
    assert today.parse_match("Basaksehir - Besiktas")["home"] == "Başakşehir"
    assert today.parse_match("Feyenoord - Ajax (h)") is None
    assert today.parse_match("Studio Voetbal") is None
    assert today.parse_match("Sparta Praag - Ajax")["home"] == "Sparta Praag"
    assert today.parse_match("Formule 1: Grand Prix van Qatar")["f1"] is True
    assert today.parse_match("F1: Kwalificatie Qatar")["competition"] == "F1"
    assert today.parse_match("F1 Academy: Race 1") is None
    assert today.parse_match("Formule 1 samenvatting") is None
    assert today.parse_match("Journaal") is None


def test_the_competition_of_a_match():
    """The name in the title wins, then the league of the teams, then the channel."""
    # the title says KNVB Beker, the teams are from the second division
    assert today.parse_match("Voetbal: KNVB-beker Roda JC - RKAV Volendam")["competition"] == "KNVB Beker"
    # the Turkish guide names the European competition at the end of the title
    assert today.parse_match("Galatasaray - Aston Villa , Uefa Şampiyonlar Ligi Grup Maçları")["competition"] \
        == "Champions League"
    assert today.parse_match("Beşiktaş - Hapoel Beerşeba , Uefa Avrupa Ligi Grup Maçları")["competition"] \
        == "Europa League"
    # both teams from the same league
    assert today.parse_match("Bayern München - RB Leipzig")["competition"] == "Bundesliga"
    assert today.parse_match("Brighton - Brentford")["competition"] == "Premier League"
    # the national teams
    assert today.parse_match("Voetbal - WK-kwalificatieplay-off (v): Nederland - Slovenië")["competition"] \
        == "National teams"
    # not a match: a concert, a countdown, another sport
    assert today.parse_match("Monty Alexander: D Day - Halle aux Grains, Toulouse") is None
    assert today.parse_match("ESPN live Heerenveen - Cambuur: Aftellen") is None
    assert today.parse_match("Handbal samenvatting Nederland - Tsjechië") is None
    # the channel says which competition it is
    channels = {1: {"display_name": "TR: A Spor 4K"}, 2: {"display_name": "TR: Bein Sports 1 4K"},
                3: {"display_name": "TR: TRT TabiiSpor FHD"}}
    chans = [{"channel_id": 1}, {"channel_id": 2}, {"channel_id": 3}]
    assert today.channel_competition([chans[0]], channels) == "Türkiye Kupası"
    assert today.channel_competition([chans[1]], channels) == "Süper Lig"
    assert today.channel_competition([chans[2]], channels) == "Champions League"
    assert today.channel_competition([], channels) == "Football"


def test_matches_of_today_merge_the_variants_and_the_reruns(tmp_path):
    d = _films_db(tmp_path)
    day = dt.date(2026, 12, 1)
    now = local(day, 20, 30)
    ch = {n: add_channel(d, n) for n in ("NL: ESPN 1", "NL: ESPN 1 FHD", "NL: ESPN 1 4K", "TR: TRT TabiiSpor FHD",
                                         "TR: beIN Sports 1 HD", "NL: Ziggo Sport", "NL: ESPN 3")}
    p_hd = add_prog(d, ch["NL: ESPN 1"], local(day, 20), local(day, 22), "Eredivisie: Ajax - PSV")
    p_fhd = add_prog(d, ch["NL: ESPN 1 FHD"], local(day, 20), local(day, 22), "Eredivisie: Ajax - PSV")
    p_4k = add_prog(d, ch["NL: ESPN 1 4K"], local(day, 20, 5), local(day, 22), "Ajax - PSV")     # 5 min apart
    add_prog(d, ch["TR: TRT TabiiSpor FHD"], local(day, 21), local(day, 23), "Galatasaray - Aston Villa")
    add_prog(d, ch["TR: beIN Sports 1 HD"], local(day, 19), local(day, 21),
             "SUPER LIG (26-27) 13. HAFTA FENERBAHCE - ERZURUMSPOR - BANT -")
    add_prog(d, ch["TR: beIN Sports 1 HD"], local(day, 22), local(day, 23, 59), "BSL (26-27) 05.Hafta Karşıyaka - Fenerbahçe Tarfin / Bant")
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 22), local(day, 23), "Eredivisie samenvatting Feyenoord - Ajax (samenvatting)")
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 23), local(day, 23, 30), "Feyenoord - AZ")          # < 45 min
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 15), local(day, 17), "PSV - AZ")                    # > 2 h ago
    add_prog(d, ch["NL: ESPN 3"], local(day, 21), local(day, 23), "Ajax - PSV")                     # the same match, later
    add_prog(d, ch["NL: Ziggo Sport"], local(day + dt.timedelta(days=1), 1), local(day + dt.timedelta(days=1), 3),
             "Formule 1: Grand Prix van Las Vegas")                                                   # tomorrow 01:00
    add_prog(d, ch["NL: Ziggo Sport"], local(day + dt.timedelta(days=1), 3), local(day + dt.timedelta(days=1), 5),
             "Twente - Utrecht")                                                                      # tomorrow
    add_prog(d, ch["NL: Ziggo Sport"], local(day + dt.timedelta(days=1), 21), local(day + dt.timedelta(days=1), 23),
             "Ajax - Twente")                                                                         # tomorrow
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 18, 45), local(day, 20, 25), "Heracles - NEC")      # just ended
    recs = [{"id": 5, "channel_id": ch["NL: ESPN 1 4K"], "start_at": local(day, 19, 55), "end_at": local(day, 22, 5),
             "status": "scheduled"}]
    out = today.build_matches(d, [], recs, now)
    # only today, and one entry per match: no tomorrow, no second entry for the rerun and
    # no match that is over (PSV - AZ ended at 17:00, Heracles - NEC at 20:25)
    assert [m["title"] for m in out] == ["Ajax – PSV", "Feyenoord – AZ", "Galatasaray – Aston Villa"]
    ajax = out[0]
    assert ajax["competition"] == "Eredivisie" and (ajax["home"], ajax["away"]) == ("Ajax", "PSV")
    assert [c["name"] for c in ajax["channels"]] == ["NL: ESPN 1 4K", "NL: ESPN 3"]     # the variants of one channel together
    assert [c["start"] for c in ajax["channels"]] == [local(day, 20), local(day, 21)]  # and when it is on there
    assert ajax["program_id"] == p_4k and ajax["live"] is True
    assert ajax["recording"] == {"id": 5, "state": "planned", "watchable": False}
    assert set(ajax) == {"competition", "competition_id", "title", "home", "away", "start", "end", "live", "channels",
                         "program_id", "home_goals", "away_goals", "recording"}
    assert ajax["competition_id"] == "eredivisie"
    gs = out[2]
    assert gs["competition"] == "Champions League" and gs["live"] is False and gs["recording"] is None
    assert gs["channels"] == [{"channel_id": ch["TR: TRT TabiiSpor FHD"], "name": "TR: TRT TabiiSpor FHD",
                               "start": local(day, 21), "end": local(day, 23), "source": "local"}]
    assert p_hd and p_fhd
    # only the viewer's channels
    assert [m["title"] for m in today.build_matches(d, [ch["TR: TRT TabiiSpor FHD"]], [], now)] == ["Galatasaray – Aston Villa"]


def test_the_matches_of_the_leagues_the_person_picks(tmp_path):
    d = _films_db(tmp_path)
    day = dt.date(2026, 12, 1)
    now = local(day, 20, 30)
    ch = {n: add_channel(d, n) for n in ("NL: ESPN 1", "TR: beIN Sports 1 HD", "TR: A Spor 4K")}
    add_prog(d, ch["NL: ESPN 1"], local(day, 20), local(day, 22), "Eredivisie: Ajax - PSV")
    add_prog(d, ch["TR: beIN Sports 1 HD"], local(day, 20), local(day, 22), "Galatasaray - Fenerbahçe")
    add_prog(d, ch["TR: A Spor 4K"], local(day, 21), local(day, 23), "Gemlik Sümerbey - Ç.Rizespor")
    # by default only the competitions the person wanted: the Eredivisie and the Turkish ones
    assert [m["competition"] for m in today.build_matches(d, [], [], now)] == ["Eredivisie", "Süper Lig", "Türkiye Kupası"]
    # the Turkish cup is on A Spor, the league on beIN Sports 1
    assert [m["competition_id"] for m in today.build_matches(d, [], [], now)] == \
        ["eredivisie", "super lig", "turkiye kupasi"]
    # the person only wants the Turkish competitions
    today.save_leagues(d, 1, ["super lig", "turkiye kupasi"])
    assert [m["competition_id"] for m in today.build_matches(d, [], [], now, 1)] == ["super lig", "turkiye kupasi"]
    # and now the Premier League as well
    today.save_leagues(d, 1, ["super lig", "premier league"])
    assert [m["competition_id"] for m in today.build_matches(d, [], [], now, 1)] == ["super lig"]
    # what another person picks does not change this one
    assert [m["competition_id"] for m in today.build_matches(d, [], [], now, 2)] == \
        ["eredivisie", "super lig", "turkiye kupasi"]


def test_the_fixtures_say_which_competition_it_is_and_if_it_is_live(tmp_path):
    d = _films_db(tmp_path)
    from app import fixtures
    day = dt.date(2026, 12, 1)
    now = local(day, 20, 30)
    ch = {n: add_channel(d, n) for n in ("NL: ESPN 1", "TR: beIN Sports 1 HD")}
    add_prog(d, ch["NL: ESPN 1"], local(day, 20), local(day, 22), "Voetbal: Ajax - PSV")
    add_prog(d, ch["TR: beIN Sports 1 HD"], local(day, 21), local(day, 23), "Galatasaray - Fenerbahçe")
    fixtures.store(d, [{"competition": "conference league", "competition_name": "Conference League",
                        "home": "Ajax", "away": "PSV", "kickoff": local(day, 20), "state": "in",
                        "home_goals": 1, "away_goals": 0}])
    out = today.build_matches(d, [], [], now)
    ajax = [m for m in out if m["home"] == "Ajax"][0]
    assert ajax["competition"] == "Conference League" and ajax["competition_id"] == "conference league"
    assert ajax["live"] is True and (ajax["home_goals"], ajax["away_goals"]) == (1, 0)
    # a match that is over is not shown
    fixtures.store(d, [{"competition": "conference league", "competition_name": "Conference League",
                        "home": "Ajax", "away": "PSV", "kickoff": local(day, 20), "state": "post",
                        "home_goals": 2, "away_goals": 1}])
    assert [m["title"] for m in today.build_matches(d, [], [], now)] == ["Galatasaray – Fenerbahçe"]


def test_the_highlights_of_the_national_teams(tmp_path):
    d = _films_db(tmp_path)
    day = dt.date(2026, 12, 1)
    now = local(day, 20, 30)
    ch = {n: add_channel(d, n) for n in ("NL: NPO 1", "NL: Ziggo Sport")}
    add_prog(d, ch["NL: NPO 1"], local(day, 20), local(day, 22), "Voetbal samenvatting Nederland - Slovenië")
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 21), local(day, 22), "Handbal samenvatting Nederland - Oostenrijk")
    add_prog(d, ch["NL: Ziggo Sport"], local(day, 21), local(day, 22), "Voetbal samenvatting Türkiye - Almanya")
    out = today.build_highlights(d, [], now)
    assert [(m["home"], m["away"]) for m in out] == [("Nederland", "Slovenië"), ("Türkiye", "Almanya")]
    assert out[0]["competition"] == "National teams"


async def test_the_films_that_go_with_the_one_that_just_ended(app):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    c1 = add_channel(d, "Collateral (2004)", "Movies: NL", "http://prov.example/movie/u/p/901.mkv")
    add_channel(d, "The Insider (1999)", "Movies: NL", "http://prov.example/movie/u/p/902.mkv")
    tmdb.store(d, "movie", tmdb.norm_title("Heat"), "1995", {"id": 949, "title": "Heat", "year": "1995"})
    tmdb.store(d, "recs", "949", "", {"results": [
        tmdb.movie_json({"id": 950, "title": "Collateral", "release_date": "2004-01-01"}),
        tmdb.movie_json({"id": 951, "title": "The Insider", "release_date": "1999-01-01"})]})
    r = await client.get(f"{API}/suggestions?title=Heat&year=1995", headers=H(token))
    assert r.status == 200, await r.text()
    out = await r.json()
    assert [i["title"] for i in out["items"]] == ["Collateral", "The Insider"]
    assert out["items"][0]["id"] == f"p{c1}" and out["items"][0]["vod"] == c1
    assert out["items"][0]["type"] == "film"
    # an unknown film: the person's own suggestions (none here)
    out = await (await client.get(f"{API}/suggestions?title=Nothing&year=2000", headers=H(token))).json()
    assert out["items"] == []


def test_the_channel_of_a_match_is_one_name_and_not_its_qualities():
    assert today._channel_base("TR: Bein Sports 1 4K") == today._channel_base("TR: Bein Sports 1 FHD P50")
    assert today._channel_base("TR: Bein Sport 1HD") == today._channel_base("TR: Bein Sports 1 SD")
    assert today._channel_base("TR: Bein Sports UHD 4K (Only During Games)") == "beinsport"
    assert today._channel_base("NL: ESPN 2") == today._channel_base("NL: ESPN 2 4K")
    assert today._channel_base("NL: Viaplay TV") != today._channel_base("NL: Viaplay +TV")


# ---- 3. films tonight, highlight, tip ---------------------------------------------------------

def test_genre_word_is_stripped():
    assert today.strip_genre("Meg 2: The Trench Actie") == ("Meg 2: The Trench", "Actie")
    assert today.strip_genre("The Girl in the Spider's Web Thriller") == ("The Girl in the Spider's Web", "Thriller")
    assert today.strip_genre("Deep Blue Sea Thriller") == ("Deep Blue Sea", "Thriller")
    assert today.strip_genre("Notting Hill Romantische komedie") == ("Notting Hill", "Romantische komedie")
    assert today.strip_genre("Journaal") == ("Journaal", "")


def test_free_channels():
    assert today.fta_key("NL: RTL 7 FHD") == "rtl7" and today.fta_key("NL: Veronica HD") == "veronica"
    assert today.fta_key("TR: SHOW TV") == "showtv" and today.fta_key("TR: Kanal D HD") == "kanald"
    assert today.fta_key("NL: ESPN 1") is None and today.fta_key("DE: RTL") is None


def test_films_tonight(tmp_path):
    d = _films_db(tmp_path)
    day = dt.date(2026, 12, 1)
    now = local(day, 19)
    npo = add_channel(d, "NL: NPO 1 HD")
    rtl7 = add_channel(d, "NL: RTL 7 HD")
    rtl7fhd = add_channel(d, "NL: RTL 7 FHD")
    ver = add_channel(d, "NL: Veronica HD")
    espn = add_channel(d, "NL: ESPN 1")
    add_prog(d, npo, local(day, 20), local(day, 22), "Deep Blue Sea Thriller")
    add_prog(d, ver, local(day, 21), local(day, 23), "Meg 2: The Trench Actie")
    p_spider = add_prog(d, rtl7fhd, local(day, 22, 30), local(day, 0, 30) + 86400, "The Girl in the Spider's Web Thriller")
    add_prog(d, rtl7, local(day, 22, 30), local(day, 0, 30) + 86400, "The Girl in the Spider's Web Thriller")
    add_prog(d, ver, local(day, 23, 5), local(day, 23, 59), "Meg 2: The Trench Actie")       # < 80 min
    add_prog(d, npo, local(day, 22, 30), local(day, 0, 30) + 86400, "Deep Blue Sea Thriller")  # the same film again
    add_prog(d, espn, local(day, 20), local(day, 22), "Deep Blue Sea Thriller")             # not a free channel
    add_prog(d, npo, local(day, 17), local(day, 19, 30), "Earlier Film")                     # before 18:00
    add_prog(d, npo, local(day, 21), local(day, 23), "Unknown Thing Drama")                  # TMDB does not know it
    cache(d, "movie", "deep blue sea", "", movie_answer(8914, "Deep Blue Sea", "1999", 5.9))
    cache(d, "movie", "meg 2 the trench", "", movie_answer(615656, "Meg 2: The Trench", "2023", 6.6))
    cache(d, "movie", "the girl in the spiders web", "", movie_answer(446807, "The Girl in the Spider's Web", "2018", 6.1))
    cache(d, "movie", "earlier film", "", movie_answer(1, "Earlier Film", "2000"))
    cache(d, "movie", "unknown thing", "", None)
    recs = [{"id": 9, "channel_id": ver, "start_at": local(day, 20, 55), "end_at": local(day, 23, 5), "status": "completed"}]
    films = today.build_films(d, [], recs, now, lambda u: "IMG:" + u)
    assert [(f["title"], f["channel"]) for f in films] == [
        ("Meg 2: The Trench", "NL: Veronica HD"), ("The Girl in the Spider's Web", "NL: RTL 7 FHD"),
        ("Deep Blue Sea", "NL: NPO 1 HD")]
    meg = films[0]
    assert set(meg) == {"title", "year", "genre", "start", "end", "channel_id", "channel", "program_id", "poster",
                        "rating", "overview", "recording"}
    assert (meg["year"], meg["genre"], meg["rating"], meg["poster"]) == \
        ("2023", "Actie", 6.6, "IMG:https://image.tmdb.org/t/p/w342/m615656.jpg")
    assert meg["recording"] == {"id": 9, "state": "completed", "watchable": True}
    assert films[1]["program_id"] == p_spider and films[1]["recording"] is None
    # what the warm-up asks TMDB about
    cands = today.film_candidates(d, now)
    assert "Meg 2: The Trench" in cands and "Deep Blue Sea" in cands and "Earlier Film" not in cands


def test_highlight_changes_every_day(tmp_path):
    d = _films_db(tmp_path)
    g = add_channel(d, "NL: The Godfather - 1972", "Movies: NL", "http://p/movie/u/p/1.mkv",
                    logo="https://image.tmdb.org/t/p/w600_and_h900_bestv2/gf.jpg")
    add_channel(d, "NL: Pulp Fiction (1994)", "Movies: NL", "http://p/movie/u/p/2.mkv")
    add_channel(d, "NL: Pulp Fiction (1994)", "Movies: EN", "http://p/movie/u/p/3.mkv")         # same film twice
    add_channel(d, "NL: Some Film - 2001", "Movies: NL", "http://p/movie/u/p/4.mkv")             # not top rated
    add_channel(d, "NL: The Godfather - 1990", "Movies: NL", "http://p/movie/u/p/5.mkv")         # other year
    cache(d, "top_rated", "1", "", {"results": [movie_answer(238, "The Godfather", "1972", 8.7),
                                                movie_answer(680, "Pulp Fiction", "1994", 8.5)]})
    cache(d, "top_rated", "2", "", {"results": [movie_answer(9, "Nothing Here", "1950")]})
    best = today.best_films(d, [], lambda u: "IMG:" + u)
    assert [(b["title"], b["year"]) for b in best] == [("The Godfather", "1972"), ("Pulp Fiction", "1994")]
    gf = best[0]
    assert set(gf) == {"id", "vod", "title", "year", "poster", "rating", "overview", "reason", "tmdb_id"}
    assert gf["tmdb_id"] == 238
    assert (gf["id"], gf["vod"], gf["rating"], gf["reason"]) == (f"p{g}", g, 8.7, "Best films: one every day")
    assert gf["poster"] == "IMG:https://image.tmdb.org/t/p/w342/gf.jpg"
    day = dt.date(2026, 12, 1)
    a = today.pick_highlight(best, day)
    b = today.pick_highlight(best, day + dt.timedelta(days=1))
    assert a != b and a == best[day.toordinal() % 2]
    assert today.pick_highlight([], day) is None
    # today and the next 2 days, each with its date, to download ahead
    coming = today.coming_highlights(best, day)
    assert [c["day"] for c in coming] == [day.isoformat(), (day + dt.timedelta(days=1)).isoformat(),
                                          (day + dt.timedelta(days=2)).isoformat()][:len(coming)]
    assert coming[0]["id"] == a["id"] and len({c["id"] for c in coming}) == len(coming)
    assert today.coming_highlights([], day) == []


def test_tip_of_the_day():
    now = 1_000_000.0
    match = lambda t, h, a, comp="Eredivisie", start=now + 3600: {
        "competition": comp, "title": t, "home": h, "away": a, "start": start, "end": start + 7200,
        "live": start <= now < start + 7200, "channels": [{"channel_id": 1, "name": "NL: ESPN 1 FHD"}],
        "program_id": 1, "recording": None}
    small = match("Heracles Almelo – NAC Breda", "Heracles Almelo", "NAC Breda")
    big = match("Ajax – PSV", "Ajax", "PSV")
    film = {"title": "Meg 2: The Trench", "genre": "Actie", "start": now, "channel": "NL: Veronica HD",
            "poster": "P", "rating": 7.2}
    hl = {"title": "The Godfather", "year": "1972", "rating": 8.7, "poster": "G", "reason": "Best films: one every day"}
    tip = today.choose_tip([small, big], [film], hl, now)
    assert tip["kind"] == "match" and tip["ref"] == {"match": 1} and tip["title"] == "Ajax – PSV"
    assert tip["subtitle"].startswith("Eredivisie · ") and tip["subtitle"].endswith(" · ESPN 1")
    assert tip["reason"] == "Top match today" and tip["poster"] == ""
    f1 = match("Formule 1: Grand Prix van Qatar", "", "", "F1")
    assert today.choose_tip([small, f1], [], None, now)["reason"] == "F1 today"
    tip = today.choose_tip([small], [dict(film, rating=6.0), film], hl, now)
    assert tip["kind"] == "film" and tip["ref"] == {"film": 1} and tip["poster"] == "P"
    tip = today.choose_tip([small], [dict(film, rating=6.0)], hl, now)
    assert tip == {"kind": "highlight", "title": "The Godfather", "subtitle": "1972 · ★ 8.7",
                   "reason": "Best films: one every day", "poster": "G", "ref": {"highlight": True}}
    assert today.choose_tip([], [], None, now) is None
    ended = match("Ajax – PSV", "Ajax", "PSV", start=now - 9000)
    assert today.choose_tip([ended], [], None, now) is None


# ---- 3. weather ----------------------------------------------------------------------------------

OPEN_METEO = {
    "current": {"time": "2026-12-01T12:00", "temperature_2m": 6.14, "weather_code": 61, "wind_speed_10m": 17.6},
    "daily": {"time": ["2026-12-01"], "temperature_2m_min": [2.0], "temperature_2m_max": [8.4],
              "precipitation_sum": [3.2], "weather_code": [61]},
    "hourly": {"time": ["2026-12-01T00:00", "2026-12-01T01:00"], "temperature_2m": [5.6, 5.2], "weather_code": [3, 61]},
}


def test_weather_parsing():
    w = today.parse_weather(OPEN_METEO, "Weert")
    assert w == {"place": "Weert", "temp_c": 6.1, "min_c": 2.0, "max_c": 8.4, "code": 61, "text": "Light rain",
                 "rain_mm": 3.2, "wind_kmh": 18,
                 "hours": [{"t": int(local(dt.date(2026, 12, 1), 0)), "temp_c": 6, "code": 3},
                           {"t": int(local(dt.date(2026, 12, 1), 1)), "temp_c": 5, "code": 61}]}
    assert today.parse_weather({"error": True}, "Weert") is None


async def test_weather_from_open_meteo_cached_and_place_lookup(monkeypatch):
    calls = []

    async def forecast(request):
        calls.append(dict(request.query))
        return web.json_response(OPEN_METEO)

    async def search(request):
        calls.append(dict(request.query))
        if request.query["name"] == "Weert":
            return web.json_response({"results": [{"name": "Weert", "latitude": 51.25, "longitude": 5.70694}]})
        return web.json_response({})
    srv = web.Application()
    srv.router.add_get("/v1/forecast", forecast)
    srv.router.add_get("/v1/search", search)
    server = TestServer(srv)
    await server.start_server()
    monkeypatch.setattr(today, "FORECAST_URL", str(server.make_url("/v1/forecast")))
    monkeypatch.setattr(today, "GEOCODE_URL", str(server.make_url("/v1/search")))
    today._WEATHER.clear()
    try:
        place = await today.geocode("Weert")
        assert place == {"name": "Weert", "lat": "51.25", "lon": "5.70694"}
        assert calls[-1] == {"name": "Weert", "count": "1", "language": "nl"}
        assert await today.geocode("Nergenshuizen") is None
        w = await today.weather("Weert", "51.25", "5.70694")
        assert w["temp_c"] == 6.1 and w["place"] == "Weert"
        q = calls[-1]
        assert q["latitude"] == "51.25" and q["timezone"] == "auto" and q["forecast_days"] == "1"
        assert q["current"] == "temperature_2m,weather_code,wind_speed_10m"
        n = len(calls)
        assert await today.weather("Weert", "51.25", "5.70694") == w and len(calls) == n     # cached 30 min
        assert await today.weather("", "", "") is None
    finally:
        await server.close()
        today._WEATHER.clear()


async def test_weather_place_and_tmdb_key_on_the_website(app, monkeypatch):
    client, stores, data, token = app

    async def fake_geocode(name):
        return {"name": "Weert", "lat": "51.25", "lon": "5.7"} if name == "Weert" else None
    monkeypatch.setattr(today, "geocode", fake_geocode)
    r = await client.post("/admin/login", data={"email": "twan@x.nl", "password": "geheim1"}, allow_redirects=False)
    assert r.status == 302
    page = await (await client.get("/admin/settings")).text()
    assert "Weather place" in page
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', page).group(1)
    form = {"_csrf": csrf, "public_url": "https://tv.berrie.uk", "default_max_connections": "1",
            "default_expires_days": "0", "session_timeout_seconds": "0", "upstream_connect_timeout": "5",
            "upstream_read_timeout": "30", "log_retention_days": "30", "weather_place": "Weert"}
    r = await client.post("/admin/settings", data=form, allow_redirects=False)
    assert r.status == 302
    s = stores["settings"]
    assert (await s.get("weather_name"), await s.get("weather_lat"), await s.get("weather_lon")) == ("Weert", "51.25", "5.7")
    # the TMDB key: kept on this server too (no home server configured in tests)
    monkeypatch.delenv("TVPROXY_HOME_FILES_URLS", raising=False)
    page = await (await client.get("/admin/media")).text()
    assert "on this server (Series, Today in the apps): not set" in page
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', page).group(1)
    r = await client.post("/admin/media/tmdb", data={"_csrf": csrf, "tmdb": "eyJkey"}, allow_redirects=False)
    assert r.status == 302 and await s.get("tmdb_key") == "eyJkey" and tmdb.WAKE.is_set()


# ---- 3. /today -------------------------------------------------------------------------------------

async def test_today_shape(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    day = dt.date(2026, 12, 1)
    now = local(day, 20, 30)
    monkeypatch.setattr(today, "_clock", lambda: now)
    espn = data["channels"][0]["id"]                                   # NL: ESPN 1 FHD
    ver = add_channel(d, "NL: Veronica HD")
    prog = add_prog(d, espn, local(day, 20), local(day, 22), "Eredivisie: Ajax - PSV")
    add_prog(d, ver, local(day, 21), local(day, 23), "Meg 2: The Trench Actie")
    cache(d, "movie", "meg 2 the trench", "", movie_answer(615656, "Meg 2: The Trench", "2023", 6.6))
    rec = await stores["recordings"].create(data["viewer"]["id"], espn, "F1: GP Qatar", now - 20000, now - 3600, "UTC")
    await stores["recordings"].update(rec["id"], status="completed")
    yday = await stores["recordings"].create(data["viewer"]["id"], espn, "Yesterday's film", local(day, 0) - 7200,
                                             local(day, 0) - 600, "UTC")
    await stores["recordings"].update(yday["id"], status="completed")
    old = await stores["recordings"].create(data["viewer"]["id"], espn, "Old", now - 200000, now - 190000, "UTC")
    await stores["recordings"].update(old["id"], status="completed")
    today._WEATHER["51.25,5.7"] = (time.time(), today.parse_weather(OPEN_METEO, "Weert"))
    await stores["settings"].set_many({"weather_name": "Weert", "weather_lat": "51.25", "weather_lon": "5.7"})
    out = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert set(out) == {"date", "generated_at", "weather", "tip", "matches", "films", "highlight", "highlights", "new_recordings",
                        "new_episodes", "suggestions", "record_tips", "national_highlights", "leagues", "games",
                        "weekly_pick", "review"}
    assert out["weekly_pick"] is None and out["review"] == {"year": 2026, "available": True}
    assert out["date"] == "2026-12-01" and out["generated_at"] == int(now)
    assert out["weather"]["place"] == "Weert" and out["weather"]["code"] == 61
    assert [m["title"] for m in out["matches"]] == ["Ajax – PSV"]
    assert out["matches"][0]["program_id"] == prog and out["matches"][0]["live"] is True
    assert out["tip"]["kind"] == "match" and out["tip"]["ref"] == {"match": 0}
    assert [f["title"] for f in out["films"]] == ["Meg 2: The Trench"]
    assert out["highlight"] is None
    # today's and yesterday's recordings (not older), with the channel
    assert out["new_recordings"] == [
        {"id": rec["id"], "title": "F1: GP Qatar", "start": now - 20000, "end": now - 3600, "channel": "NL: ESPN 1 FHD"},
        {"id": yday["id"], "title": "Yesterday's film", "start": local(day, 0) - 7200, "end": local(day, 0) - 600,
         "channel": "NL: ESPN 1 FHD"}]
    assert today.new_recordings(d, data["viewer"]["id"], now, [ver]) == []      # a kids profile: its channels only
    # no weather place -> null
    await stores["settings"].set_many({"weather_name": "", "weather_lat": "", "weather_lon": ""})
    out = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert out["weather"] is None


async def test_because_you_watched_films_and_series_in_the_catalogue(app, monkeypatch):
    """Heat watched (> 10 min) and an episode of The Simpsons: the warm-up looks both up and asks TMDB what is like
    them; Today shows the ones in the catalogue, not what was watched already, rows of 2 or more."""
    client, stores, data, token = app
    asked = []

    async def search_movie(request):
        asked.append(("search", request.query.get("query"), request.query.get("year")))
        if request.query["query"] == "Heat":
            return web.json_response({"results": [{"id": 949, "title": "Heat", "original_title": "Heat", "release_date": "1995-12-15"}]})
        return web.json_response({"results": []})

    async def recs(request):
        asked.append(("recs", request.match_info["id"]))
        mk = lambda i, t, y: {"id": i, "title": t, "original_title": t, "release_date": f"{y}-01-01", "vote_average": 7.5}  # noqa: E731
        return web.json_response({"results": [mk(1, "Collateral", 2004), mk(2, "Not In Catalogue", 2000),
                                              mk(3, "The Insider", 1999), mk(4, "Heat", 1995)]})

    async def tv_recs(request):
        asked.append(("tv_recs", request.match_info["id"]))
        return web.json_response({"results": [{"id": 1433, "name": "American Dad!", "first_air_date": "2005-02-06"},
                                              {"id": 1434, "name": "Family Guy", "first_air_date": "1999-01-31"}]})
    srv = web.Application()
    srv.router.add_get("/search/movie", search_movie)
    srv.router.add_get("/movie/{id}/recommendations", recs)
    srv.router.add_get("/tv/{id}/recommendations", tv_recs)
    srv.router.add_get("/movie/top_rated", lambda r: web.json_response({"results": []}))
    server = TestServer(srv)
    await server.start_server()
    monkeypatch.setattr(tmdb, "TMDB_API", str(server.make_url("")).rstrip("/"))
    monkeypatch.setattr(tmdb, "MIN_INTERVAL", 0.001)
    try:
        d = db(stores)
        await stores["settings"].set("tmdb_key", "abc123")
        heat = add_channel(d, "NL: Heat - 1995", "Movies: NL", "http://prov.example/movie/u/p/1.mkv")
        add_channel(d, "NL: Collateral - 2004", "Movies: NL", "http://prov.example/movie/u/p/2.mkv")
        add_channel(d, "NL: The Insider - 1999", "Movies: NL", "http://prov.example/movie/u/p/3.mkv")
        ep = add_channel(d, "The Simpsons (1989) S01 E01", "Series: Other", "http://prov.example/series/u/p/4.mkv")
        add_channel(d, "American Dad! (2005) S01 E01", "Series: Other", "http://prov.example/series/u/p/5.mkv")
        add_channel(d, "Family Guy (1999) S01 E01", "Series: Other", "http://prov.example/series/u/p/6.mkv")
        for q, y, i in [("the simpsons", "1989", 456), ("american dad", "2005", 1433), ("family guy", "1999", 1434)]:
            cache(d, "tv", q, y, tv_answer(i, {"the simpsons": "The Simpsons", "american dad": "American Dad!",
                                               "family guy": "Family Guy"}[q], "US", y))
            for s in ("1",):
                cache(d, "season", str(i), s, {"episodes": {}})
        await client.put(f"{API}/films/p{heat}/progress", headers=H(token), json={"position_s": 2000, "duration_s": 10000})
        await client.put(f"{API}/films/p{ep}/progress", headers=H(token), json={"position_s": 1300, "duration_s": 1320})
        assert (await (await client.get(f"{API}/today", headers=H(token))).json())["suggestions"] == []
        await tmdb.run_once(stores["recordings"].path)
        assert ("search", "Heat", "1995") in asked and ("recs", "949") in asked and ("tv_recs", "456") in asked
        rows = (await (await client.get(f"{API}/today", headers=H(token))).json())["suggestions"]
        assert len(rows) == 1, rows                                  # one row: Berrie's advice
        assert rows[0]["because"] == "" and rows[0]["liked"] is False
        items = rows[0]["items"]
        assert [(i["type"], i["title"]) for i in items[:2]] == [("series", "American Dad!"), ("series", "Family Guy")]
        films = items[2:]
        assert [(i["type"], i["title"], i["year"]) for i in films] == [("film", "Collateral", "2004"), ("film", "The Insider", "1999")]
        assert films[0]["vod"] and films[0]["id"].startswith("p")
        asked.clear()
        await tmdb.run_once(stores["recordings"].path)
        assert not [a for a in asked if a[0] != "search"], "kept: not asked again"
    finally:
        await server.close()


# ---- the channel health check (app/channel_check.py) ------------------------------------------------

def test_the_channel_health_check(tmp_path):
    """The channels of the app's list are tested at night; the ones that failed are tested again."""
    from app import channel_check
    d = _films_db(tmp_path)
    path = str(tmp_path / "f.db")
    d.execute("INSERT OR IGNORE INTO connections (id, name, base_url, allowed_host, created_at, updated_at) "
              "VALUES (1, 'test', 'http://prov.example', 'prov.example', 1.0, 1.0)")
    d.execute("INSERT OR IGNORE INTO viewers (id, name, token, token_prefix, short_enabled, allowed_channels, "
              "favorite_channels, max_connections, disabled, last_ip, last_user_agent, total_bytes, created_at, "
              "updated_at) VALUES (1, 'twan', 'tok', 'tok', 1, '[]', '[]', 3, 0, '', '', 0, 1.0, 1.0)")
    d.commit()
    ch = add_channel(d, "NL: ESPN 1")
    d.execute("UPDATE channels SET enabled=1 WHERE id=?", (ch,))
    d.execute("UPDATE viewers SET allowed_channels=? WHERE id=1", (json.dumps([ch]),))
    d.commit()
    # the channel is in the list and it has never been checked
    rows = channel_check.channels_to_check(path, failed_only=False)
    assert ch in [r["id"] for r in rows]
    # it failed: it comes up in the retest (but not in the same moment)
    channel_check.record(path, ch, False, 120, "HTTP 407", 0)
    assert channel_check.channels_to_check(path, failed_only=True) == []
    d.execute("UPDATE channels SET last_check_at=? WHERE id=?", (time.time() - 3 * 3600, ch))
    d.commit()
    rows = channel_check.channels_to_check(path, failed_only=True)
    assert [r["id"] for r in rows] == [ch]
    assert rows[0]["last_check_ok"] == 0 and "407" in rows[0]["last_check_msg"]
    # it works now: it is not retested any more
    channel_check.record(path, ch, True, 90, "master playlist, 2 variant(s)", 2)
    assert channel_check.channels_to_check(path, failed_only=True) == []
    # a recording that runs means the provider's stream is in use: no checks then
    assert channel_check.recording_running(path) is False
    d.execute("INSERT INTO recordings (viewer_id, channel_id, title, start_at, end_at, status, created_at, "
              "updated_at, timezone, local_path, remote_path, error) "
              "VALUES (1, ?, 'x', 1.0, 99999999999.0, 'recording', 1.0, 1.0, 'Europe/Amsterdam', '', '', '')",
              (ch,))
    d.commit()
    assert channel_check.recording_running(path) is True


def test_the_timeshift_of_a_running_recording(tmp_path):
    """?at=<moment> gives the bytes at that moment (the index the recorder writes)."""
    from app import app_api
    base = tmp_path / "20261204-200000-Test-170.ts"
    base.write_bytes(b"")
    part = tmp_path / "20261204-200000-Test-170.part0.ts"
    part.write_bytes(b"x" * 1000)
    index = tmp_path / "20261204-200000-Test-170.index.json"
    index.write_text(json.dumps([[1000.0, 0], [1010.0, 500], [1020.0, 1000]]))
    # the byte at 1010 is 500 (in the part)
    assert app_api._byte_at(str(base), 1010.0) == 500
    assert app_api._byte_at(str(base), 1015.0) == 500
    assert app_api._byte_at(str(base), 999.0) is None
    # a second part: the index counts the whole recording, the part starts at 0 again
    part2 = tmp_path / "20261204-200000-Test-170.part1.ts"
    part2.write_bytes(b"y" * 400)
    index.write_text(json.dumps([[1000.0, 0], [1010.0, 500], [1020.0, 1000], [1030.0, 1400]]))
    assert app_api._byte_at(str(base), 1030.0) == 400      # 1400 - 1000 (the first part)
