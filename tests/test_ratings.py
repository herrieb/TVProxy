"""Rate after watching (app/ratings.py)."""
from app import assistant, ratings, tmdb
from tests.test_today import API, H, app, db  # noqa: F401  (the fixture)


async def test_rate_a_film_and_a_recording(app):
    client, stores, data, token = app
    d = db(stores)
    tmdb.store(d, "movie", tmdb.norm_title("Heat"), "1995", {"id": 949, "title": "Heat", "year": "1995"})
    assert (await (await client.get(f"{API}/ratings", headers=H(token))).json()) == {"items": []}
    r = await client.put(f"{API}/ratings/film/p12", headers=H(token),
                         json={"vote": "like", "note": " The  shootout ", "title": "Heat", "year": "1995"})
    assert r.status == 200 and (await r.json())["tmdb"] == 949
    # a known film goes to Berrie picks too, with the why
    row = d.execute("SELECT vote, note FROM taste_votes WHERE tmdb_id=949").fetchone()
    assert tuple(row) == (1, "The shootout")
    r = await client.put(f"{API}/ratings/recording/7", headers=H(token), json={"vote": "dislike", "title": "Journaal"})
    assert r.status == 200 and (await r.json())["tmdb"] is None
    await client.put(f"{API}/ratings/recording/8", headers=H(token), json={"vote": "skip", "note": "x", "title": "Nieuws"})
    got = {(x["kind"], x["item"]): x for x in (await (await client.get(f"{API}/ratings", headers=H(token))).json())["items"]}
    assert got[("film", "p12")]["vote"] == "like" and got[("recording", "7")]["vote"] == "dislike"
    assert got[("recording", "8")]["vote"] == "skip" and got[("recording", "8")]["note"] == ""
    assert (await client.put(f"{API}/ratings/film/p12", headers=H(token), json={"vote": "meh"})).status == 400
    assert (await client.put(f"{API}/ratings/show/1", headers=H(token), json={"vote": "like"})).status == 404
    assert (await client.put(f"{API}/ratings/recording/x", headers=H(token), json={"vote": "like"})).status == 404
    who = d.execute("SELECT who FROM watch_ratings LIMIT 1").fetchone()[0]
    said = ratings.for_assistant(d, who)
    assert {"what": "film", "title": "Heat (1995)", "verdict": "like", "why": "The shootout"} in said
    assert all(x["title"] != "Nieuws" for x in said)                     # a skip is no opinion
    assert await client.delete(f"{API}/ratings/recording/7", headers=H(token))
    assert len((await (await client.get(f"{API}/ratings", headers=H(token))).json())["items"]) == 2


def test_recording_title_with_a_year():
    assert ratings.recording_title("Heat (1995)") == ("Heat", "1995")
    assert ratings.recording_title("NOS Journaal") == ("NOS Journaal", "")


def test_watch_history_has_the_ratings(tmp_path):
    import sqlite3
    path = str(tmp_path / "t.db")
    d = sqlite3.connect(path)
    ratings.rate(d, 5, "recording", "3", -1, "Too slow", "Some show", "")
    d.close()
    got = assistant.watch_history(path, 5)
    assert got["rated_after_watching"] == [{"what": "recording", "title": "Some show", "verdict": "dislike", "why": "Too slow"}]
