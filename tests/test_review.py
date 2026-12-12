"""The Year in review (app/review.py) and the light live-TV log it reads (app/watch_log.py)."""

import datetime as dt
import time

from app import review, taste, today, watch_log
from app.streams import ActiveStreams
from tests.test_today import API, H, add_channel, app, db, local  # noqa: F401  (the fixture)

DRAMA, THRILLER = 18, 53


def test_the_review_is_on_today_in_december_and_january():
    assert review.today_flag(local(dt.date(2026, 12, 1), 0, 5)) == {"year": 2026, "available": True}
    assert review.today_flag(local(dt.date(2027, 1, 31), 23)) == {"year": 2026, "available": True}
    assert review.today_flag(local(dt.date(2026, 11, 30), 23)) is None
    assert review.today_flag(local(dt.date(2027, 2, 1), 0, 5)) is None
    assert review.default_year(local(dt.date(2027, 1, 5), 12)) == 2026
    assert review.default_year(local(dt.date(2026, 12, 12), 12)) == 2026


def test_the_tv_log_splits_at_midnight_and_skips_zapping(tmp_path):
    import sqlite3
    d = sqlite3.connect(str(tmp_path / "x.db"))
    start = local(dt.date(2026, 12, 12), 23, 30)
    watch_log.add(d, 3, 7, start, start + 3600)                 # 23:30 - 00:30
    watch_log.add(d, 3, 7, start, start + 30)                   # zapping: not counted
    watch_log.add(d, 3, 7, start + 7200, start + 7200 + 600)    # 01:30 - 01:40
    rows = d.execute("SELECT day, channel_id, seconds FROM tv_watch ORDER BY day").fetchall()
    assert rows == [("2026-12-12", 7, 1800.0), ("2026-12-13", 7, 2400.0)]
    # the live streams write it when they end (the recorder's own ffmpeg does not count)
    streams = ActiveStreams(on_end=watch_log.recorder(str(tmp_path / "x.db")))
    sid = streams.add(3, 8, "npo1", "Mozilla")
    rec = streams.add(3, 9, "espn", "Lavf/60")
    for s in streams.list():
        s["since"] -= 300
    streams.remove(sid)
    streams.remove(rec)
    streams.remove(12345)                                       # unknown: nothing
    got = d.execute("SELECT channel_id, seconds FROM tv_watch WHERE channel_id IN (8, 9)").fetchall()
    assert len(got) == 1 and got[0][0] == 8 and 299 < got[0][1] < 302


def seed_year(d, viewer_id):
    """A year of one person (account 1): films, episodes, recordings, live TV, Berrie."""
    t = lambda m, day, h=20: local(dt.date(2026, m, day), h)       # noqa: E731
    taste.ensure(d)
    heat = add_channel(d, "NL: Heat - 1995", "Movies: NL", "http://prov.example/movie/u/p/1.mkv")
    old = add_channel(d, "NL: Old - 1990", "Movies: NL", "http://prov.example/movie/u/p/2.mkv")
    eps = [add_channel(d, f"Severance (2022) S01 E0{i}", "Series: Apple TV+", f"http://prov.example/series/u/p/{i}.mkv")
           for i in (1, 2, 3)]
    npo = add_channel(d, "NL: NPO 1 HD", "NL", logo="http://logo.example/npo1.png")
    rtl = add_channel(d, "NL: RTL 4 HD", "NL")
    prog = [(f"p{heat}", 3000, 6000, 1, t(3, 14)),             # watched: the whole 6000 s
            (f"p{old}", 1200, 5400, 0, t(3, 15)),              # 20 minutes
            ("0123456789ab", 4000, 5000, 0, t(5, 1)),          # a film of the home library
            (f"p{eps[0]}", 3000, 3000, 1, t(6, 1)),
            (f"p{eps[1]}", 3000, 3000, 1, t(6, 2)),
            (f"p{eps[2]}", 100, 3000, 0, t(6, 3)),              # 100 s: not counted
            (f"p{heat}x", 0, 0, 0, t(6, 3))]                    # nonsense id: ignored by the 10 minutes
    for f, pos, dur, w, at in prog:
        d.execute("INSERT INTO app_film_progress (account_id, film_id, position_s, duration_s, watched, updated_at) "
                  "VALUES (1,?,?,?,?,?)", (f, pos, dur, w, at))
    d.execute("INSERT INTO app_film_progress (account_id, film_id, position_s, duration_s, watched, updated_at) "
              "VALUES (1, 'p999', 9000, 9000, 1, ?)", (local(dt.date(2025, 12, 30), 20),))      # last year
    d.execute("INSERT INTO app_film_progress (account_id, film_id, position_s, duration_s, watched, updated_at) "
              "VALUES (2, ?, 9000, 9000, 1, ?)", (f"p{heat}", t(3, 14)))                       # someone else

    def rec(title, at, radio=0, status="completed"):
        return d.execute("INSERT INTO recordings (viewer_id, channel_id, radio_id, title, start_at, end_at, status, "
                         "created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                         (viewer_id, 0 if radio else npo, radio, title, at, at + 3600, status, at, at)).lastrowid
    r1 = rec("Eredivisie: Ajax - PSV", t(4, 5))
    rec("Eredivisie: Feyenoord - Ajax", t(4, 12))
    r3 = rec("Studio Voetbal", t(4, 13))
    rec("Studio Voetbal", t(4, 20))
    rec("Gepland", t(12, 30), status="scheduled")                  # not made (yet)
    d.execute("INSERT OR REPLACE INTO radio_stations (id, name, stream_url, logo_url, created_at) VALUES (4, 'Radio 538', 'x', '', 0)")
    rec("Radio song", t(7, 1), radio=4)
    for rid, pos, w, at in ((r1, 3600, 1, t(4, 6)), (r3, 1800, 0, t(4, 14)), (99999, 1200, 0, t(4, 14))):
        d.execute("INSERT INTO app_progress (account_id, recording_id, position_s, position_byte, duration_s, watched, "
                  "updated_at) VALUES (1,?,?,0,3600,?,?)", (rid, pos, w, at))
    watch_log.add(d, viewer_id, npo, t(12, 12, 18), t(12, 12, 18) + 3 * 3600)
    watch_log.add(d, viewer_id, rtl, t(12, 12, 21), t(12, 12, 21) + 1800)
    watch_log.add(d, viewer_id + 1, rtl, t(12, 12, 21), t(12, 12, 21) + 9000)     # another viewer
    for i, v, g in ((1, 1, [THRILLER]), (2, 2, [THRILLER, DRAMA]), (3, 1, [THRILLER]), (4, -1, [DRAMA]), (5, 0, [])):
        d.execute("INSERT INTO taste_votes (who, tmdb_id, vote, at, genres) VALUES (1,?,?,?,?)",
                  (i, v, t(8, i), str(g).replace(" ", "")))
    d.execute("INSERT INTO taste_votes (who, tmdb_id, vote, at, genres) VALUES (1, 9, 1, ?, '[18]')",
              (local(dt.date(2025, 5, 1), 12),))
    d.execute("INSERT INTO taste_votes (who, tmdb_id, vote, at, genres) VALUES (-3, 10, 1, ?, '[18]')", (t(8, 1),))
    d.execute("CREATE TABLE IF NOT EXISTS watch_ratings (who INTEGER, kind TEXT, item TEXT, vote INTEGER, note TEXT, "
              "title TEXT, year TEXT, tmdb_id INTEGER, at REAL, PRIMARY KEY (who, kind, item))")
    d.execute("INSERT INTO watch_ratings VALUES (1, 'film', 'p1', 1, '', 'Heat', '1995', 949, ?)", (t(3, 14),))
    d.execute("INSERT INTO tmdb_cache (kind, query, year, answer_json, fetched_at) VALUES "
              "('genres', 'nl', '', '{\"names\": {\"53\": \"Thriller\", \"18\": \"Drama\"}}', 0)")
    d.execute("INSERT INTO tmdb_cache (kind, query, year, answer_json, fetched_at) VALUES "
              "('movie', 'heat', '1995', '{\"id\": 949, \"poster\": \"https://image.tmdb.org/t/p/w342/heat.jpg\"}', 0)")
    d.commit()
    return {"npo": npo, "rtl": rtl}


async def test_the_year_of_one_person(app):
    client, stores, data, token = app
    d = db(stores)
    taste.ensure(d)
    viewer = data["viewer"]["id"]
    ids = seed_year(d, viewer)
    out = review.build(d, 1, viewer, 2026, "nl", lambda u: "IMG:" + u)
    assert list(out) == ["year", "lang", "hours_total", "by_month", "busiest_day", "tv", "films", "series",
                         "recordings", "radio", "sport", "berrie", "facts"]
    assert out["films"] == {"count": 3, "hours": round((6000 + 1200 + 4000) / 3600, 1),
                            "top": [{"title": "Heat", "year": "1995", "poster": "IMG:https://image.tmdb.org/t/p/w342/heat.jpg",
                                     "hours": 1.7},
                                    {"title": "Old", "year": "1990", "poster": "", "hours": 0.3}]}
    assert out["series"] == {"episodes": 2, "hours": 1.7, "top": [{"title": "Severance", "year": "2022", "poster": "",
                                                                     "episodes": 2, "hours": 1.7}]}
    assert out["recordings"] == {"watched": 3, "hours": round((3600 + 1800 + 1200) / 3600, 1), "recorded": 4,
                                 "top": [{"title": "Studio Voetbal", "count": 2},
                                         {"title": "Eredivisie: Ajax - PSV", "count": 1},
                                         {"title": "Eredivisie: Feyenoord - Ajax", "count": 1}]}
    assert out["radio"] == {"recordings": 1, "top_stations": [{"id": 4, "name": "Radio 538", "logo": "", "recordings": 1}]}
    assert out["sport"] == {"matches_recorded": 2, "matches_watched": 1, "hours": 1.0, "top_teams": ["Ajax", "Feyenoord", "PSV"]}
    assert out["tv"] == {"hours": 3.5, "since": "2026-12-12", "shared": True,
                         "top_channels": [{"id": ids["npo"], "name": "NL: NPO 1 HD", "logo": "IMG:http://logo.example/npo1.png",
                                           "hours": 3.0},
                                          {"id": ids["rtl"], "name": "NL: RTL 4 HD", "logo": "", "hours": 0.5}]}
    assert out["berrie"] == {"votes": 5, "liked": 3, "superliked": 1, "disliked": 1, "ratings": 1, "top_genre": "Thriller"}
    total = 6000 + 1200 + 4000 + 6000 + 3600 + 1800 + 1200 + 3.5 * 3600
    assert out["hours_total"] == round(total / 3600, 1)
    assert out["by_month"][2] == 2.0 and out["by_month"][3] == 1.8 and out["by_month"][11] == 3.5
    assert out["by_month"][0] == 0.0 and len(out["by_month"]) == 12
    assert out["busiest_day"] == {"date": "2026-12-12", "hours": 3.5}
    assert out["facts"][0] == "Je keek 3 films, samen 3,1 uur."
    assert "Jouw zender: NL: NPO 1 HD (3 uur)." in out["facts"]
    assert "Je drukste dag was 12 december: 3,5 uur." in out["facts"]
    assert len(out["facts"]) <= 6


async def test_an_empty_year_and_the_endpoint(app, monkeypatch):
    client, stores, data, token = app
    d = db(stores)
    seed_year(d, data["viewer"]["id"])
    monkeypatch.setattr(today, "_clock", lambda: local(dt.date(2027, 1, 10), 12))
    r = await client.get(f"{API}/review?year=2024&lang=en", headers=H(token))
    out = await r.json()
    assert r.status == 200 and out["year"] == 2024 and out["hours_total"] == 0 and out["busiest_day"] is None
    assert all(out[k] is None for k in ("tv", "films", "series", "recordings", "radio", "sport", "berrie"))
    assert out["facts"] == [] and out["by_month"] == [0.0] * 12
    r = await client.get(f"{API}/review?lang=tr", headers=H(token))       # January: last year
    out = await r.json()
    assert out["year"] == 2026 and out["films"]["count"] == 3 and out["facts"][0] == "3 film izledin, toplam 3,1 saat."
    assert (await client.get(f"{API}/review?year=abc", headers=H(token))).status == 400
    out = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert out["review"] == {"year": 2026, "available": True}
    # a family profile is its own person
    out = review.build(d, -3, data["viewer"]["id"], 2026, "en", lambda u: u)
    assert out["films"] is None and out["berrie"]["votes"] == 1 and out["tv"]["shared"] is True
    assert time.time() > 0
