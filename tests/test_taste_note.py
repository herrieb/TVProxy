"""The why-note counts (app/taste_note.py): a note steers the next rounds."""
import asyncio
import json
import sqlite3

import pytest
from aiohttp import web

from app import assistant, taste, taste_note, taste_talk
from tests.test_assistant import _fake_ollama
from tests.test_taste import COMEDY, DRAMA, film, vote
from tests.test_today import API, H, app, db  # noqa: F401  (the fixture)


def _wait_for(fn, tries=40):
    """The note is read in the background: wait until it is there."""
    for _ in range(tries):
        if fn():
            return True
        asyncio.get_event_loop().run_until_complete(asyncio.sleep(0.02))
    return False


def test_the_obvious_words_in_a_note_need_no_model():
    assert taste_note.fallback("een thriller, maar niet te lang")["genres"] == {"53": 0.5}
    assert taste_note.fallback("te lang")["runtime"] == {"max": 120}
    assert taste_note.fallback("te kort")["runtime"] == {"min": 90}
    assert taste_note.fallback("te traag")["runtime"] == {"max": 130}
    assert taste_note.fallback("m'n moeder") == {}


def test_the_note_steering_goes_into_the_steering():
    steer = taste_note.merge_patch(taste_talk.EMPTY, {"genres": {"35": 0.6}, "topics": ["heist"],
                                                       "avoid_topics": ["documentaire"], "people": ["Jim Carrey"],
                                                       "runtime": {"max": 120}, "decades": {"1990": 1}})
    assert steer["genres"]["35"] == 0.6 and steer["topics"] == ["heist"] and steer["avoid_topics"] == ["documentaire"]
    assert steer["people"] == ["Jim Carrey"] and steer["runtime"] == {"max": 120} and steer["decades"] == {"1990": 1}
    twice = taste_note.merge_patch(steer, {"genres": {"35": 0.3}, "topics": ["heist"]})
    assert twice["genres"]["35"] == pytest.approx(0.9) and twice["topics"] == ["heist"]   # the genres add up
    assert taste_note.merge_patch(steer, {"genres": {"35": 1.0}})["genres"]["35"] == 1.0   # and stay in range


def test_a_film_with_the_topic_comes_in_the_round():
    cands = [dict(film(i, [DRAMA]), overview="A quiet story about a family") for i in range(100, 200)]
    cands.append(dict(film(999, [DRAMA], fame=200), overview="A heist in Paris, the police are after them"))
    vs = [vote(i, 1, [DRAMA]) for i in range(1, 6)]
    steer = taste_note.merge_patch(taste_talk.EMPTY, {"topics": ["heist"]})
    picked = taste.choose(cands, vs, n=10, steer=steer)
    assert 999 in [p["id"] for p in picked], "the film with the topic is in the round"
    without = taste.choose(cands, vs, n=10, steer=taste_talk.EMPTY)
    assert 999 not in [p["id"] for p in without], "without the topic it is not there"
    assert taste.topic_fit(cands[-1], steer) > 0 and taste.topic_fit(cands[0], steer) == 0


def test_the_length_the_person_wanted():
    cands = [dict(film(1, [DRAMA]), runtime=90), dict(film(2, [DRAMA]), runtime=200)]
    vs = [vote(i, 1, [DRAMA]) for i in range(1, 6)]
    steer = taste_note.merge_patch(taste_talk.EMPTY, {"runtime": {"max": 120}})
    assert taste.runtime_fit(cands[0], steer) > 0 and taste.runtime_fit(cands[1], steer) < 0
    picked = taste.choose(cands, vs, n=1, steer=steer)
    assert picked[0]["id"] == 1


async def test_the_model_reads_the_note_and_the_next_round_follows_it(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    answer = {"topics": ["heist", "revenge"], "genres": {"53": 0.6}, "note": "Heists with a twist"}
    server, seen = await _fake_ollama([{"content": json.dumps(answer)}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        r = await client.put(f"{API}/taste/4242", headers=H(token),
                             json={"vote": "like", "note": "heel goed, maar dan deze truc"})
        assert r.status == 200, await r.text()
        # the note is read in the background
        for _ in range(50):
            if seen:
                break
            await asyncio.sleep(0.02)
        assert seen and "heist" in seen[0]["messages"][0]["content"]
        for _ in range(50):
            page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
            if page.get("steer", {}).get("topics"):
                break
            await asyncio.sleep(0.02)
        assert page["steer"]["topics"] == ["heist", "revenge"], page["steer"]
        assert page["steer"]["on"] is True
        # taking the vote back takes the steering with it
        await client.delete(f"{API}/taste/4242", headers=H(token))
        page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
        assert not page["steer"].get("topics"), page["steer"]
    finally:
        await server.close()


async def test_without_a_model_the_note_still_steers(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    monkeypatch.setattr(assistant, "OLLAMA", "http://127.0.0.1:1/api/chat")     # no key: no model
    r = await client.put(f"{API}/taste/4242", headers=H(token), json={"vote": "like", "note": "te traag"})
    assert r.status == 200, await r.text()
    page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
    assert page["steer"]["on"] is True


async def test_a_failing_model_does_not_break_the_vote(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    await stores["settings"].set("tmdb_key", "abc123")
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    monkeypatch.setattr(assistant, "OLLAMA", "http://127.0.0.1:1/api/chat")     # the model is not there
    r = await client.put(f"{API}/taste/4242", headers=H(token), json={"vote": "like", "note": "heist"})
    assert r.status == 200, await r.text()
    page = await (await client.get(f"{API}/taste?lang=en", headers=H(token))).json()
    assert page["counts"]["like"] == 1                      # the vote is kept
