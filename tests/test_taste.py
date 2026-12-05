"""Berrie picks (app/taste.py): 10 films a round, like / don't like / don't know, the next 10 from the answers."""

import sqlite3

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import taste, tmdb
from tests.test_today import API, H, _films_db, add_channel, app, db  # noqa: F401  (the fixture)

DRAMA, COMEDY, HORROR, ACTION, SCIFI, CRIME, ANIM, ROMANCE, WAR, DOC, FAMILY, WESTERN = \
    18, 35, 27, 28, 878, 80, 16, 10749, 10752, 99, 10751, 37
ALL_GENRES = [DRAMA, COMEDY, HORROR, ACTION, SCIFI, CRIME, ANIM, ROMANCE, WAR, DOC, FAMILY, WESTERN]


def film(i, genres, fame=None, rating=7.0, title=None, year="2000"):
    return {"id": i, "title": title or f"Film {i}", "original_title": title or f"Film {i}", "year": year,
            "poster": f"https://image.tmdb.org/t/p/w342/{i}.jpg", "overview": f"About {i}", "rating": rating,
            "genres": genres, "fame": i if fame is None else fame}


def vote(i, v, genres):
    return {"id": i, "vote": v, "genres": genres, "title": "", "year": "", "at": 0}


def test_first_round_spreads_over_genres():
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]]) for i in range(1, 200)]
    picked = taste.choose(cands, [], n=10)
    assert len(picked) == 10 and len({p["genres"][0] for p in picked}) == 10


def test_later_rounds_follow_the_likes_and_still_explore():
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]]) for i in range(100, 400)]
    vs = [vote(i, 1, [HORROR]) for i in range(1, 5)] + [vote(i, -1, [COMEDY]) for i in range(5, 9)]
    picked = taste.choose(cands, vs, n=10)
    gs = [p["genres"][0] for p in picked]
    assert len(picked) == 10
    assert gs.count(HORROR) == 3                   # the best fit, at most 3 of one genre
    assert COMEDY not in gs                        # disliked: not chosen
    assert len(set(gs)) >= 5                       # and still other genres to learn about


def test_also_liked_of_a_liked_film_comes_first():
    cands = [film(i, [DRAMA]) for i in range(100, 160)]
    vs = [vote(i, 1, [DRAMA]) for i in range(1, 6)]
    picked = taste.choose(cands, vs, boost={155: 1.5, 157: 1.5}, n=10)
    assert {155, 157} <= {p["id"] for p in picked}


def test_many_dont_knows_keep_to_famous_films():
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]], fame=i * 3) for i in range(1, 300)]
    vs = [vote(i, 0, [DRAMA]) for i in range(1000, 1008)] + [vote(i, 1, [DRAMA]) for i in range(2000, 2006)]
    picked = taste.choose(cands, vs, n=10)
    assert all(p["fame"] < 400 for p in picked)


@pytest.fixture
async def fake_tmdb(monkeypatch):
    asked = []

    async def details(request):
        i = int(request.match_info["id"])
        lang = request.query.get("language")
        asked.append((i, lang, request.query.get("append_to_response")))
        nl = lang == "nl-NL"
        return web.json_response({
            "id": i, "title": f"Film {i}" + (" NL" if nl else ""), "original_title": f"Film {i}",
            "release_date": "2000-05-01", "overview": "" if (nl and i == 2) else f"Over {i}" if nl else f"About {i}",
            "tagline": "", "genres": [{"id": DRAMA, "name": "Drama"}], "runtime": 120, "vote_average": 7.84,
            "vote_count": 1000, "poster_path": f"/{i}.jpg", "backdrop_path": f"/b{i}.jpg",
            "credits": {"cast": [{"name": "Al Pacino"}, {"name": "Robert De Niro"}],
                        "crew": [{"job": "Director", "name": "Michael Mann"}]},
            "videos": {"results": [{"site": "YouTube", "key": "teaser", "type": "Teaser", "iso_639_1": "en"},
                                   {"site": "YouTube", "key": f"tr{i}", "type": "Trailer", "iso_639_1": "en",
                                    "official": True}]},
            "release_dates": {"results": [{"iso_3166_1": "NL", "release_dates": [{"certification": "12" if i != 3 else "16"}]}]},
            "recommendations": {"results": [{"id": 500 + i, "title": f"Like {i}", "release_date": "2001-01-01",
                                             "genre_ids": [DRAMA]}]},
        })
    srv = web.Application()
    srv.router.add_get("/movie/{id}", details)
    server = TestServer(srv)
    await server.start_server()
    monkeypatch.setattr(tmdb, "TMDB_API", str(server.make_url("")).rstrip("/"))
    monkeypatch.setattr(tmdb, "MIN_INTERVAL", 0.001)
    yield asked
    await server.close()


def fill_pool(d, n=40):
    tmdb.store(d, "top_rated", "1", "", {"results": [
        {k: v for k, v in film(i, [ALL_GENRES[i % len(ALL_GENRES)]]).items() if k != "fame"} for i in range(1, n + 1)]})
    tmdb.store(d, "genres", "nl", "", {"names": {str(DRAMA): "Drama", str(HORROR): "Horror", str(COMEDY): "Komedie"}})


def notes(d):
    return dict(d.execute("SELECT tmdb_id, note FROM taste_votes").fetchall())


async def test_rounds_votes_and_cards(app, fake_tmdb):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d)
    add_channel(d, "NL: Film 2 - 2000", "Movies: NL", "http://prov.example/movie/u/p/2.mkv")
    r = await client.get(f"{API}/taste?lang=nl", headers=H(token))
    body = await r.json()
    assert r.status == 200 and body["available"] and body["round"] == 10
    cards = body["cards"]
    assert len(cards) == 10 and body["counts"] == {"like": 0, "superlike": 0, "dislike": 0, "unknown": 0,
                                                   "total": 0, "ready": False}
    c = next(x for x in cards if x["id"] != 2)
    assert c["title"].endswith(" NL") and c["overview"].startswith("Over ") and c["genres"] == ["Drama"]
    assert c["runtime"] == 120 and c["rating"] == 7.8 and c["cast"] == ["Al Pacino", "Robert De Niro"]
    assert c["director"] == "Michael Mann" and c["trailer"] == f"tr{c['id']}"
    assert c["trailer_url"] == f"https://www.youtube.com/watch?v=tr{c['id']}"
    assert "/img/" in c["poster"] and "/img/" in c["backdrop"]
    by_id = {x["id"]: x for x in cards}
    if 2 in by_id:                                   # no Dutch synopsis: the English one; in the catalogue: watch
        assert by_id[2]["overview"] == "About 2" and by_id[2]["vod"]
    shown = [x["id"] for x in cards]
    for i, x in enumerate(shown):
        r = await client.put(f"{API}/taste/{x}", headers=H(token), json={"vote": ["like", "dislike", "unknown"][i % 3]})
        assert r.status == 200
    got = (await r.json())["counts"]
    assert got["like"] == 4 and got["dislike"] == 3 and got["unknown"] == 3 and got["total"] == 10
    assert got["superlike"] == 0
    assert (await client.put(f"{API}/taste/{shown[0]}", headers=H(token), json={"vote": "maybe"})).status == 400
    again = (await (await client.get(f"{API}/taste?lang=nl", headers=H(token))).json())["cards"]
    assert not set(x["id"] for x in again) & set(shown)                 # judged films never come back
    # a why with a like: kept when the same vote comes again without one, gone with "don't know"
    r = await client.put(f"{API}/taste/{shown[0]}", headers=H(token), json={"vote": "like", "note": "  Great   cast\n"})
    assert r.status == 200
    await client.put(f"{API}/taste/{shown[0]}", headers=H(token), json={"vote": "like"})
    assert notes(d)[shown[0]] == "Great cast"
    await client.put(f"{API}/taste/{shown[0]}", headers=H(token), json={"vote": "like", "note": "x" * 900})
    assert len(notes(d)[shown[0]]) == taste.NOTE_MAX
    await client.put(f"{API}/taste/{shown[1]}", headers=H(token), json={"vote": "unknown", "note": "hm"})
    assert notes(d)[shown[1]] == ""
    await client.delete(f"{API}/taste/{shown[0]}", headers=H(token))     # take one back
    assert (await (await client.get(f"{API}/taste", headers=H(token))).json())["counts"]["total"] == 9
    await client.delete(f"{API}/taste", headers=H(token))                # start again
    assert (await (await client.get(f"{API}/taste", headers=H(token))).json())["counts"]["total"] == 0


async def test_details_fetched_once_and_recs_kept(app, fake_tmdb):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d, 10)
    await client.get(f"{API}/taste?lang=en", headers=H(token))
    n = len(fake_tmdb)
    assert n == 10 and all("videos" in a[2] and "recommendations" in a[2] for a in fake_tmdb)
    await client.get(f"{API}/taste?lang=en", headers=H(token))
    assert len(fake_tmdb) == n                                           # cached
    assert tmdb.known(d, "recs", "1")["results"][0]["title"] == "Like 1"
    assert tmdb.known(d, "details", "3", "en")["age"] == 16


async def test_kids_only_get_films_for_their_age(app, fake_tmdb):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d, 6)
    for i in range(1, 7):
        tmdb.store(d, "cert", str(i), "", {"age": 6 if i <= 2 else 16})
    r = await client.post(f"{API}/profiles", headers=H(token), json={"name": "Kid", "kind": "kid", "max_age": 9})
    pid = (await r.json())["id"]
    cards = (await (await client.get(f"{API}/taste", headers={**H(token), "X-Profile": str(pid)})).json())["cards"]
    assert sorted(c["id"] for c in cards) == [1, 2]


async def test_liked_films_give_suggestions_and_go_to_ask_berrie(app, fake_tmdb):
    from app import assistant
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d, 10)
    add_channel(d, "NL: Like 1 - 2001", "Movies: NL", "http://prov.example/movie/u/p/11.mkv")
    add_channel(d, "NL: Like 4 - 2001", "Movies: NL", "http://prov.example/movie/u/p/12.mkv")
    tmdb.store(d, "recs", "1", "", {"results": [tmdb.movie_json({"id": 501, "title": "Like 1", "release_date": "2001-01-01"}),
                                                tmdb.movie_json({"id": 504, "title": "Like 4", "release_date": "2001-01-01"})]})
    await client.put(f"{API}/taste/1", headers=H(token), json={"vote": "like"})
    await client.put(f"{API}/taste/2", headers=H(token), json={"vote": "dislike"})
    rows = (await (await client.get(f"{API}/today", headers=H(token))).json())["suggestions"]
    assert rows and rows[0]["because"] == ""            # one row: Berrie's advice
    assert [i["title"] for i in rows[0]["items"]] == ["Like 1", "Like 4"]
    me = (await (await client.get(f"{API}/me", headers=H(token))).json())
    hist = assistant.watch_history(stores["recordings"].path, me["account"]["id"] if "account" in me else me["id"])
    assert hist["liked_films"] == ["Film 1 (2000)"] and hist["disliked_films"] == ["Film 2 (2000)"]


def test_note_column_added_to_an_old_table():
    d = sqlite3.connect(":memory:")
    d.execute("CREATE TABLE taste_votes (who INTEGER NOT NULL, tmdb_id INTEGER NOT NULL, vote INTEGER NOT NULL, "
              "at REAL NOT NULL, title TEXT NOT NULL DEFAULT '', year TEXT NOT NULL DEFAULT '', "
              "genres TEXT NOT NULL DEFAULT '[]', PRIMARY KEY (who, tmdb_id))")
    d.execute("INSERT INTO taste_votes VALUES (1, 5, 1, 1.0, 'Heat', '1995', '[80]')")
    assert taste.votes(d, 1)[0]["note"] == ""


# ---- what Berrie learned (app/taste_match.py) -----------------------------------------------------------------------

def test_two_films_with_the_same_parts_are_similar():
    """The films are compared with the short rows of the table (app/films.py): the genres are a
    bit mask, the people and the words are ids."""
    from app import taste_match, films
    a = taste_match.attrs({"genre_mask": films.genre_bits([878, 28]), "people": "1,2", "decade": 2010,
                           "lang": 1, "words": "10,11", "runtime": 120})
    b = taste_match.attrs({"genre_mask": films.genre_bits([878, 28]), "people": "1,2", "decade": 2010,
                           "lang": 1, "words": "10,11", "runtime": 125})
    c = taste_match.attrs({"genre_mask": films.genre_bits([27]), "people": "3", "decade": 1990,
                           "lang": 5, "words": "12", "runtime": 90})
    assert taste_match.similarity(a, b) > 0.6
    assert taste_match.similarity(a, c) < 0.3


def test_the_films_like_the_ones_they_liked_count_up_and_the_refused_count_down(tmp_path):
    from app import taste_match, films
    d = _films_db(tmp_path)
    films.init_schema(d)
    d.execute("INSERT INTO films (id, title, name, year, genre_mask, people, decade, lang, runtime, words, "
              "updated_at) VALUES (1, 'x', 'X', '2001', ?, '1', 2000, 1, 120, '5', 1.0)",
              (films.genre_bits([878, 28]),))
    d.execute("INSERT INTO films (id, title, name, year, genre_mask, people, decade, lang, runtime, words, "
              "updated_at) VALUES (2, 'y', 'Y', '2019', ?, '', 2010, 1, 100, '', 1.0)",
              (films.genre_bits([10749]),))
    d.commit()
    vs = [vote(1, 1, [878, 28]), vote(2, -1, [10749])]
    learned_ = taste_match.learned(d, vs)
    sci_fi = {"id": 1, "genres": [878, 28], "year": "2001", "language": "en"}
    romance = {"id": 2, "genres": [10749], "year": "2019", "language": "en"}
    assert taste_match.fit(sci_fi, learned_, films.row(d, 1)) > 0.4
    assert taste_match.fit(romance, learned_, films.row(d, 2)) < 0


def test_what_they_said_counts_more_than_the_votes():
    """A note about a film is an instruction; an upvote is only a hint."""
    vs = [vote(1, 1, [HORROR]), vote(2, 1, [HORROR]), vote(3, 1, [HORROR])]
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]]) for i in range(100, 300)]
    # the note says: more of the drama, nothing to do with the horror they liked
    steer = {"genres": {str(DRAMA): 1.0}}
    drama = [c for c in cands if c["genres"][0] == DRAMA]
    picked = taste.choose(cands, vs, n=10, steer=steer)
    gs = [p["genres"][0] for p in picked]
    assert gs.count(DRAMA) >= 2, "what they said comes first: %s" % gs
    assert gs.count(DRAMA) >= gs.count(HORROR), "the votes matter less than what they said: %s" % gs


async def test_the_films_of_the_last_round_do_not_come_back(app, fake_tmdb):
    """The 10 films of a round are new: the ones that were on the table come back only later."""
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d)
    first = [x["id"] for x in (await (await client.get(f"{API}/taste?lang=nl", headers=H(token))).json())["cards"]]
    second = [x["id"] for x in (await (await client.get(f"{API}/taste?lang=nl", headers=H(token))).json())["cards"]]
    assert first and second
    assert not set(first) & set(second), "the films of the round before are not shown again"
    # judged films never come back either
    await client.put(f"{API}/taste/{first[0]}", headers=H(token), json={"vote": "like"})
    third = [x["id"] for x in (await (await client.get(f"{API}/taste?lang=nl", headers=H(token))).json())["cards"]]
    assert first[0] not in third


async def test_a_super_like_counts_twice(app, fake_tmdb):
    """A super like is a very important one: it counts twice (the genres, the recommendations and
    the similarity to the films they liked)."""
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d)
    r = await client.put(f"{API}/taste/1", headers=H(token), json={"vote": "superlike"})
    assert r.status == 200
    counts = (await r.json())["counts"]
    assert counts["superlike"] == 1 and counts["like"] == 0 and counts["total"] == 1
    assert (await client.put(f"{API}/taste/2", headers=H(token), json={"vote": "nonsense"})).status == 400
    # the genre of a super like counts twice
    vs = taste.votes(d, 1)
    assert vs[0]["vote"] == 2
    p1 = taste.profile([{"vote": 2, "genres": [HORROR]}])
    p2 = taste.profile([{"vote": 1, "genres": [HORROR]}])
    assert p1[HORROR] > p2[HORROR]
    # and it counts twice in what it learned
    from app import taste_match
    liked = taste_match.learned(d, vs)
    assert len(liked["like"]) == 2
