"""Talk to Berrie (app/taste_talk.py) and the actor rounds (app/taste_actors.py) of Berrie picks."""
import json
import sqlite3

from aiohttp import web
from aiohttp.test_utils import TestServer

from app import assistant, taste, taste_ask, taste_talk, tmdb
from tests.test_assistant import _fake_ollama
from tests.test_taste import ALL_GENRES, COMEDY, DRAMA, HORROR, fill_pool, film, vote
from tests.test_today import API, H, app, db  # noqa: F401  (the fixture)


def test_said_more_comedy_wins_over_a_few_disliked_comedies():
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]]) for i in range(100, 400)]
    vs = [vote(i, 1, [HORROR]) for i in range(1, 5)] + [vote(i, -1, [COMEDY]) for i in range(5, 9)] + \
        [vote(9, 1, [COMEDY])]
    plain = [p["genres"][0] for p in taste.choose(cands, vs, n=10)]
    steer = {"genres": {str(COMEDY): 1.0}, "years": {}, "people": []}
    said = [p["genres"][0] for p in taste.choose(cands, vs, n=10, steer=steer)]
    assert said.count(COMEDY) == 3 and said.count(COMEDY) > plain.count(COMEDY)


def test_liked_a_genre_once_it_is_never_far_away():
    t = taste.steered({COMEDY: -0.6}, [vote(1, 1, [COMEDY])], None)
    assert t[COMEDY] == -0.2
    assert taste.steered({COMEDY: -0.6}, [vote(1, 1, [COMEDY])], {"genres": {str(COMEDY): -1}})[COMEDY] < -1


def test_years_and_less_of_a_genre():
    cands = [film(i, [ALL_GENRES[i % len(ALL_GENRES)]], year="1985" if i % 2 else "2015") for i in range(100, 400)]
    vs = [vote(i, 1, [DRAMA]) for i in range(1, 8)]
    steer = {"genres": {str(HORROR): -1.0}, "years": {"from": 2000, "to": None}, "people": []}
    picked = taste.choose(cands, vs, n=10, steer=steer)
    assert all(p["year"] == "2015" for p in picked)
    assert HORROR not in [p["genres"][0] for p in picked]


def test_merge_the_answer():
    s = taste_talk.merge(taste_talk.EMPTY, {"genres": {"35": 0.9, "999": 1, "27": -2}, "years": {"from": "1990"},
                                           "people": ["Jim Carrey"], "note": "Comedies yes, slapstick no"}, {35, 27})
    assert s["genres"] == {"35": 0.9, "27": -1.0} and s["years"] == {"from": 1990, "to": None}
    assert s["people"] == ["Jim Carrey"] and s["notes"] == ["Comedies yes, slapstick no"]
    s = taste_talk.merge(s, {"genres": {"27": None}, "drop_people": ["jim carrey"]}, {35, 27})
    assert s["genres"] == {"35": 0.9} and s["people"] == [] and s["years"]["from"] == 1990
    assert taste_talk.merge(s, {"reset": True}, {35})["genres"] == {}


async def test_talk_steers_and_adds_the_films_named(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d)
    tmdb.store(d, "genres", "en", "", {"names": {str(COMEDY): "Comedy", str(HORROR): "Horror", str(DRAMA): "Drama"}})

    async def search(request):
        return web.json_response({"results": [{"id": 854, "title": "The Mask", "original_title": "The Mask",
                                               "release_date": "1994-07-29", "genre_ids": [COMEDY], "poster_path": "/m.jpg"}]})

    async def details(request):
        i = int(request.match_info["id"])
        return web.json_response({"id": i, "title": "The Mask", "release_date": "1994-07-29", "genres": [{"id": COMEDY}],
                                  "credits": {"cast": [{"name": "Jim Carrey"}], "crew": []}, "videos": {"results": []},
                                  "recommendations": {"results": [{"id": 9001, "title": "Ace Ventura", "genre_ids": [COMEDY]}]}})
    srv = web.Application()
    srv.router.add_get("/search/movie", search)
    srv.router.add_get("/movie/{id}", details)
    fake = TestServer(srv)
    await fake.start_server()
    monkeypatch.setattr(tmdb, "TMDB_API", str(fake.make_url("")).rstrip("/"))
    monkeypatch.setattr(tmdb, "MIN_INTERVAL", 0.001)
    assert (await client.post(f"{API}/taste/talk", headers=H(token), json={"message": "hoi"})).status == 503
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    answer = {"reply": "Komedies dus, maar geen slapstick. Ik zoek er meer bij!", "genres": {str(COMEDY): 0.8},
              "people": ["Jim Carrey"], "liked_films": [{"title": "The Mask", "year": "1994"}], "note": "comedies, no slapstick"}
    server, seen = await _fake_ollama([{"content": json.dumps(answer)}, {"content": "```json\n{\"reply\": \"Oké\", \"reset\": true}\n```"}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        r = await client.post(f"{API}/taste/talk", headers=H(token), json={"message": "Ik hou van komedies, alleen niet de flauwe", "lang": "nl"})
        assert r.status == 200, await r.text()
        out = await r.json()
        assert seen[0]["format"] == "json" and "Dutch" in seen[0]["messages"][0]["content"]
        assert out["reply"].startswith("Komedies") and out["steer"]["more"] == ["Komedie"] and out["steer"]["people"] == ["Jim Carrey"]
        assert out["added"] == [{"id": 854, "title": "The Mask", "year": "1994", "vote": "like"}]
        assert taste.liked(d, d.execute("SELECT who FROM taste_votes").fetchone()[0])[0]["title"] == "The Mask"
        page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
        assert page["steer"]["on"] and page["steer"]["more"] == ["Comedy"]
        # the conversation goes on: what was said before goes along
        r = await client.post(f"{API}/taste/talk", headers=H(token), json={"message": "begin opnieuw"})
        assert (await r.json())["steer"]["on"] is False
        assert [m["role"] for m in seen[1]["messages"][1:]] == ["user", "assistant", "user"]
    finally:
        await server.close()
        await fake.close()
    assert (await (await client.delete(f"{API}/taste/steer", headers=H(token))).json())["steer"]["on"] is False


def test_question_rounds_come_every_third_round_in_turn():
    k = taste_ask.kind_for
    assert [k(v, 0) for v in (0, 10, 20)] == [None, None, "actor"]
    assert k(20, 1) is None and k(30, 1) is None and k(40, 1) == "genre"      # after the actors: 2 film rounds
    assert k(60, 2) == "language" and k(80, 3) == "decade" and k(100, 4) == "actor"


def test_answers_steer_the_films():
    s = taste_ask.apply(taste_talk.EMPTY, "actor", "31", 1, "Tom Hanks")
    s = taste_ask.apply(s, "genre", str(COMEDY), 1)
    s = taste_ask.apply(s, "language", "ko", 1)
    s = taste_ask.apply(s, "language", "hi", -1)
    s = taste_ask.apply(s, "decade", "1990", 1)
    s = taste_ask.apply(s, "decade", "1960", -1)
    assert s["people"] == ["Tom Hanks"] and s["genres"] == {str(COMEDY): 0.6} and s["languages"] == ["ko"]
    assert s["avoid_languages"] == ["hi"] and s["decades"] == {"1990": 1, "1960": -1}
    assert set(s["asked"]) == {"actor:31", f"genre:{COMEDY}", "language:ko", "language:hi", "decade:1990", "decade:1960"}
    back = taste_ask.apply(s, "genre", str(COMEDY), None)                    # undo
    assert back["genres"] == {} and f"genre:{COMEDY}" not in back["asked"]
    back = taste_ask.apply(s, "actor", "31", None)
    assert back["people"] == [] and "actor:31" not in back["asked"]
    cands = [dict(film(1, [DRAMA], year="1995"), language="ko"), dict(film(2, [DRAMA], year="1965"), language="hi")]
    b = taste_talk.steer_boost(sqlite3.connect(":memory:"), dict(s, people=[], avoid_people=[]), cands)
    assert b == {1: 0.6 + 0.5, 2: -0.8 - 0.7}


async def test_a_question_round_of_genres_and_decades(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    fill_pool(d)
    tmdb.store(d, "genres", "en", "", {"names": {str(COMEDY): "Comedy", str(HORROR): "Horror", str(DRAMA): "Drama"}})
    monkeypatch.setattr(taste_ask, "KINDS", ["genre", "decade", "actor", "language"])
    for i in range(1, 21):                                                  # two film rounds
        await client.put(f"{API}/taste/{i}", headers=H(token), json={"vote": "unknown"})
    page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
    assert page["theme"]["kind"] == "ask" and page["theme"]["ask"] == "genre"
    assert page["theme"]["label"] == "Which kinds of film do you like?"
    cards = page["cards"]
    assert {c["ask"] for c in cards} == {"genre"} and all(c["id"] < 0 for c in cards)
    comedy = next(c for c in cards if c["key"] == str(COMEDY))
    assert comedy["title"] == "Comedy" and comedy["overview"].startswith("For example: ")
    r = await client.put(f"{API}/taste/ask/genre/{COMEDY}", headers=H(token), json={"vote": "like"})
    assert (await r.json())["steer"]["more"] == ["Comedy"]
    again = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
    assert again["theme"]["ask"] == "genre" and str(COMEDY) not in [c["key"] for c in again["cards"]], "the rest of the round"
    for c in again["cards"]:
        await client.put(f"{API}/taste/ask/genre/{c['key']}", headers=H(token), json={"vote": "unknown"})
    films = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
    assert films["theme"] is None and films["cards"][0]["id"] > 0, "then films again"
    assert (await client.put(f"{API}/taste/ask/colour/1", headers=H(token), json={"vote": "like"})).status == 400
    await client.delete(f"{API}/taste/ask/genre/{COMEDY}", headers=H(token))
    assert (await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json())["steer"]["more"] == []
