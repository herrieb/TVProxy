"""Recording tips from past recordings, made at 05:00 (app/rec_tips.py)."""
import datetime as dt
import time

from app import rec_tips, today
from tests.test_today import API, H, add_channel, add_prog, app, cache, db, movie_answer  # noqa: F401  (the fixture)


def add_rec(d, viewer_id, channel_id, title, start, status="completed"):
    d.execute("INSERT INTO recordings (viewer_id, channel_id, title, start_at, end_at, status, created_at, updated_at) "
              "VALUES (?,?,?,?,?,?,?,?)", (viewer_id, channel_id, title, start, start + 3600, status, start, start))
    d.commit()


async def test_tips_on_today(app):
    client, stores, data, token = app
    d = db(stores)
    vid = data["viewer"]["id"]
    ch = add_channel(d, "NL: RTL 7")
    now = time.time()
    add_rec(d, vid, ch, "Formule 1: GP Bahrein", now - 10 * 86400)
    add_rec(d, vid, ch, "Heat Actie", now - 20 * 86400)
    add_rec(d, vid, ch, "Old show", now - 400 * 86400)                       # too long ago
    add_rec(d, vid, ch, "Failed one", now - 86400, status="failed")          # did not run
    cache(d, "movie", "heat", "", movie_answer(949, "Heat", "1995"))
    cache(d, "recs", "949", "", {"results": [movie_answer(1, "Collateral", "2004")]})
    add_prog(d, ch, now + 3600, now + 3 * 3600, "Formule 1: GP Bahrein")       # the same again
    add_prog(d, ch, now + 86400, now + 86400 + 7200, "Collateral Thriller")    # like Heat
    add_prog(d, ch, now + 2 * 86400, now + 2 * 86400 + 7200, "Formule 1: GP Bahrein")   # a repeat: once
    add_prog(d, ch, now + 3600, now + 7200, "Old show")
    add_prog(d, ch, now + 3600, now + 7200, "Failed one")
    add_prog(d, ch, now + 9 * 86400, now + 9 * 86400 + 7200, "Collateral")    # past the week
    body = await (await client.get(f"{API}/today", headers=H(token))).json()
    tips = body["record_tips"]
    assert [(t["title"], t["reason"], t["because"]) for t in tips] == [
        ("Formule 1: GP Bahrein", "again", "Formule 1: GP Bahrein"), ("Collateral", "alike", "Heat Actie")]
    assert tips[1]["genre"] == "Thriller" and tips[1]["program_id"] and tips[1]["channel"] == "NL: RTL 7"
    # planned now: no longer a tip
    add_rec(d, vid, ch, "Formule 1: GP Bahrein", now + 3600, status="scheduled")
    d.execute("UPDATE recordings SET end_at=? WHERE status='scheduled'", (now + 3 * 3600,))
    d.commit()
    body = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert [t["title"] for t in body["record_tips"]] == ["Collateral"]
    # "don't like" after watching Heat: nothing because of it
    await client.put(f"{API}/ratings/recording/1", headers=H(token), json={"vote": "dislike", "title": "Heat Actie"})
    body = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert body["record_tips"] == []


async def test_run_all_at_five_and_the_warm_up(app):
    client, stores, data, token = app
    d = db(stores)
    vid = data["viewer"]["id"]
    ch = add_channel(d, "NL: NPO 1 HD")
    now = time.time()
    add_rec(d, vid, ch, "Boer zoekt vrouw", now - 86400)
    add_prog(d, ch, now + 3600, now + 7200, "Boer zoekt vrouw")
    assert rec_tips.run_all(stores["recordings"].path, now) == 1
    made, tips = rec_tips.stored(d, vid)
    assert made == now and tips[0]["title"] == "Boer zoekt vrouw"
    # the TMDB warm-up looks the recorded title up as a film and as a series
    assert ("movie", "Boer zoekt vrouw", "") in rec_tips.todo_items(d, now)
    assert ("tv", "Boer zoekt vrouw", "") in rec_tips.todo_items(d, now)


def test_next_run_is_five_in_the_morning():
    day = dt.date(2026, 12, 3)
    at4 = today.at_local(day, 4)
    assert rec_tips.next_run(at4) == today.at_local(day, 5)
    assert rec_tips.next_run(today.at_local(day, 5, 1)) == today.at_local(day + dt.timedelta(days=1), 5)
