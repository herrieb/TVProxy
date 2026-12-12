"""Berrie's weekly pick (app/weekly_pick.py): one surprising film per person per week."""

import datetime as dt
import json
import time

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import assistant, films as films_mod, taste, tmdb, today, weekly_pick
from tests.test_taste import fake_tmdb  # noqa: F401  (the fixture)
from tests.test_today import API, H, add_channel, app, db, local  # noqa: F401  (the fixture)

DRAMA, HORROR, ROMANCE = 18, 27, 10749
FRIDAY = dt.date(2026, 12, 11)


def test_the_week_runs_friday_to_thursday():
    assert weekly_pick.week_of(local(dt.date(2026, 12, 10), 23))[0] == "2026-W49"      # Thursday
    assert weekly_pick.week_of(local(FRIDAY, 0, 1)) == ("2026-W50", FRIDAY)
    assert weekly_pick.week_of(local(dt.date(2026, 12, 17), 22))[0] == "2026-W50"      # the next Thursday
    assert weekly_pick.week_of(local(dt.date(2026, 12, 18), 9))[0] == "2026-W51"
    assert weekly_pick.week_of(local(dt.date(2027, 1, 1), 9))[0] == "2026-W53"         # Friday 1 Jan: ISO 2026-W53


def add_film(d, i, genres, rating, year, lang="en", fame=None):
    films_mod.init_schema(d)
    d.execute("INSERT OR REPLACE INTO films (id, title, name, year, genre_mask, people, decade, lang, runtime, words, "
              "rating, poster, fame, channel_id, playable, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
              (i, f"film {i}", f"Film {i}", str(year), films_mod.genre_bits(genres), "", year // 10 * 10,
               films_mod.lang_number(lang), 110, "", rating, "", i if fame is None else fame, 0, 1, time.time()))
    d.commit()


def seed(d):
    """Liked: three English romantic dramas; refused: two horror films; the candidates 10..14."""
    taste._FILM_ROWS.clear()
    taste._CATALOGUE_CACHE.clear()
    for i in (1, 2, 3):
        add_film(d, i, [DRAMA, ROMANCE], 7.5, 2005)
    for i in (4, 5):
        add_film(d, i, [HORROR], 7.0, 2005)
    add_film(d, 10, [DRAMA], 7.6, 2010)                 # a good fit, nothing special
    add_film(d, 11, [DRAMA, ROMANCE], 8.2, 2012, lang="fr")      # a French drama: a bit different
    add_film(d, 12, [DRAMA], 6.2, 2008)                 # rated too low
    add_film(d, 13, [DRAMA], 8.5, 2009)                 # voted on ("don't know")
    add_film(d, 14, [HORROR], 7.9, 2011)                # a genre they refuse
    taste._FILM_ROWS.clear()
    for i in (1, 2, 3):
        taste.set_vote(d, 1, i, 1)
    for i in (4, 5):
        taste.set_vote(d, 1, i, -1)
    taste.set_vote(d, 1, 13, 0)


async def test_the_pick_is_good_surprising_and_unseen(app):
    client, stores, data, token = app
    d = db(stores)
    seed(d)
    ranked = weekly_pick.rank(d, 1, [], None, "2026-W50", n=5)
    assert [x["c"]["id"] for x in ranked] == [11, 10]              # 12 too low, 13 voted, 14 refused genre
    assert ranked[0]["kind"] == "foreign" and ranked[1]["kind"] == "taste"
    assert ranked[0]["because"]["title"] in ("Film 1", "Film 2", "Film 3")
    # a film the provider has (in the playlist) comes first
    taste._CATALOGUE_CACHE.clear()
    add_channel(d, "NL: Film 10 - 2010", "Movies: NL", "http://prov.example/movie/u/p/10.mkv")
    best = weekly_pick.rank(d, 1, [], None, "2026-W50", n=1)[0]
    assert best["c"]["id"] == 10 and best["vod"]
    # watched (10+ minutes) is not picked again
    d.execute("INSERT INTO app_film_progress (account_id, film_id, position_s, duration_s, watched, updated_at) "
              "VALUES (1, ?, 3000, 6000, 0, ?)", (f"p{best['vod']}", time.time()))
    d.commit()
    tmdb.store(d, "movie", "film 10", "2010", {"id": 10, "title": "Film 10", "year": "2010"})
    assert [x["c"]["id"] for x in weekly_pick.rank(d, 1, [], None, "2026-W50")] == [11]


async def test_kids_only_get_films_with_a_known_age_within_theirs(app):
    client, stores, data, token = app
    d = db(stores)
    seed(d)
    tmdb.store(d, "cert", "10", "", {"age": 6})
    tmdb.store(d, "cert", "11", "", {"age": 16})
    assert [x["c"]["id"] for x in weekly_pick.rank(d, 1, [], 12, "2026-W50")] == [10]
    assert weekly_pick.rank(d, 1, [], 4, "2026-W50") == []


def test_the_reason_in_three_languages():
    t = weekly_pick.template
    assert t("en", "foreign", "Heat", "1995", 8.1, "", "fr") == \
        "Because you liked Heat: something different, a French film from 1995."
    assert t("en", "foreign", "Heat", "1995", 8.1, "", "it").startswith("Because you liked Heat: something different, an Italian")
    assert t("nl", "older", "Heat", "1962", 8.4, "", "") == "Omdat je Heat leuk vond: eens iets anders, een klassieker uit 1962 (cijfer 8,4)."
    assert t("tr", "genre", "Heat", "1995", 7.5, "Western", "") == \
        "Heat filmini beğendiğin için: biraz farklı, Western türünden bir film (puanı 7,5)."
    assert t("en", "taste", "", "2010", 7.6, "", "") == "Berrie's surprise for you: a highly rated film (7.6) you have not seen yet."
    assert t("nl", "foreign", "", "2001", 7.6, "", "xx") == "Berries verrassing voor jou: eens iets anders, een buitenlandse film uit 2001."


async def test_get_skip_and_today(app, fake_tmdb, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    seed(d)
    chan = add_channel(d, "NL: Film 10 - 2010", "Movies: NL", "http://prov.example/movie/u/p/10.mkv")
    now = local(FRIDAY, 20)
    monkeypatch.setattr(today, "_clock", lambda: now)
    # Today only reads: nothing yet (the background thread is off in the tests)
    out = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert out["weekly_pick"] is None and out["review"] == {"year": 2026, "available": True}

    r = await client.get(f"{API}/weekly-pick?lang=nl", headers=H(token))
    body = await r.json()
    assert r.status == 200 and body["week"] == "2026-W50" and body["kind"] == "taste"
    f = body["film"]
    assert set(f) == {"tmdb_id", "title", "year", "overview", "poster", "backdrop", "rating", "runtime", "genres",
                      "trailer", "vod_id"}
    assert (f["tmdb_id"], f["title"], f["year"], f["vod_id"]) == (10, "Film 10 NL", "2010", chan)
    assert (f["trailer"], f["runtime"], f["rating"], f["genres"]) == ("tr10", 120, 7.8, ["Drama"])
    assert f["overview"] == "Over 10" and "/img/" in f["poster"] and "/img/" in f["backdrop"]
    assert body["reason"].startswith("Omdat je Film ") and body["reason"] == body["reasons"]["nl"]
    assert body["reasons"]["en"].startswith("Because you liked Film ")
    # the same all week; Today now has it too (the profile's language: English)
    again = await (await client.get(f"{API}/weekly-pick?lang=nl", headers=H(token))).json()
    assert again == body
    out = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert out["weekly_pick"]["film"]["tmdb_id"] == 10 and out["weekly_pick"]["reason"] == body["reasons"]["en"]

    # "not for me": a dislike in Berrie picks and another film
    r = await client.post(f"{API}/weekly-pick/skip?lang=en", headers=H(token))
    body = await r.json()
    assert r.status == 200 and body["film"]["tmdb_id"] == 11 and body["film"]["vod_id"] is None
    assert body["kind"] == "foreign" and "French film from 2012" in body["reason"]
    assert d.execute("SELECT vote FROM taste_votes WHERE who=1 AND tmdb_id=10").fetchone()[0] == -1
    body = await (await client.post(f"{API}/weekly-pick/skip", headers=H(token))).json()
    assert body == {"week": "2026-W50", "film": None}
    # next week: nothing was kept for it yet, earlier picks never come back
    assert weekly_pick.stored(d, 1, "2026-W51") is None


async def test_berrie_writes_the_reason_and_the_template_stays_when_the_model_fails(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    seed(d)
    path = stores["recordings"].path
    now = local(FRIDAY, 20)
    row = weekly_pick.pick_now(d, 1, [], None, now)
    assert row["tmdb_id"] == 11
    answers = [web.Response(status=500, text="busy"),
               web.json_response({"message": {"content": json.dumps({"sentence": "Een Franse parel, net als je drama's."})}})]

    async def chat(request):
        return answers.pop(0)
    srv = web.Application()
    srv.router.add_post("/api/chat", chat)
    server = TestServer(srv)
    await server.start_server()
    try:
        monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
        viewer = data["viewer"]["id"]
        weekly_pick._MODEL_TRIED.clear()
        await weekly_pick.model_sentence(path, viewer, 1, "2026-W50", "nl")      # no key: nothing asked
        assert len(answers) == 2
        assistant.set_config(path, viewer, "k", "m")
        weekly_pick._MODEL_TRIED.clear()
        await weekly_pick.model_sentence(path, viewer, 1, "2026-W50", "nl")      # 500: the template stays
        row = weekly_pick.stored(d, 1, "2026-W50")
        assert row["model"] == {} and weekly_pick.reasons(d, row)["nl"].startswith("Omdat je Film ")
        weekly_pick._MODEL_TRIED.clear()
        await weekly_pick.model_sentence(path, viewer, 1, "2026-W50", "nl")
        row = weekly_pick.stored(d, 1, "2026-W50")
        rs = weekly_pick.reasons(d, row)
        assert rs["nl"] == "Een Franse parel, net als je drama's." and rs["en"].startswith("Because you liked")
    finally:
        await server.close()


@pytest.mark.parametrize("who", [1, -7])
async def test_today_makes_a_missing_pick_in_the_background(app, monkeypatch, who):
    client, stores, data, token = app
    d = db(stores)
    seed(d)
    if who < 0:
        taste.set_vote(d, who, 1, 1)
    monkeypatch.setattr(weekly_pick, "BACKGROUND", True)
    weekly_pick._TRIED.clear()
    now = local(FRIDAY, 20)
    assert weekly_pick.for_today(d, who, data["viewer"]["id"], [], now, lambda u: u) is None
    for _ in range(100):                       # the thread
        if not weekly_pick._BUSY:
            break
        time.sleep(0.05)
    got = weekly_pick.for_today(d, who, data["viewer"]["id"], [], now, lambda u: u)
    weekly_pick._TRIED.clear()
    assert got["week"] == "2026-W50" and got["film"]["tmdb_id"] in ((10, 11) if who > 0 else (10, 11, 13))
