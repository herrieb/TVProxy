"""Berrie's recording tips: every morning at 05:00 Berrie looks at what each viewer recorded before and finds
programmes in the guide of the coming week to record:

  * the same programme again ("You recorded it before"): a show, a series, a sport the viewer records;
  * a film or series TMDB counts as like one the viewer recorded ("Because you recorded X"), from the TMDB cache
    (the warm-up looks the recorded titles up: todo_items).

Not suggested: what is already planned, what ended, what the person said they did not like after watching
(app/ratings.py: a "don't like" of a recording), and adult channels (only the viewer's own playlist is searched).
The tips are kept per viewer (table rec_tips) and come with Today as "record_tips", in the shape of Today's
"films" (title, start, end, channel, program_id, poster, recording) plus "because".
"""
from __future__ import annotations

import asyncio
import datetime as dt
import json
import logging
import sqlite3
import time

from . import tmdb
from .tmdb import norm_title

logger = logging.getLogger("tvproxy.rec_tips")

RUN_HOUR = 5                     # every day at 05:00 (local time)
PAST_DAYS = 180                  # recordings of the last half year count
AHEAD_DAYS = 7                   # the guide of the coming week
MAX_TIPS = 12
MIN_LEN = 15 * 60                # no short fillers

SCHEMA = """
CREATE TABLE IF NOT EXISTS rec_tips (
    viewer_id INTEGER PRIMARY KEY,
    made_at   REAL NOT NULL,
    tips      TEXT NOT NULL DEFAULT '[]'
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


def key_of(title: str) -> str:
    """The title a programme is known by: genre word off, normalised ('Heat Actie' -> 'heat')."""
    from .today import strip_genre
    return norm_title(strip_genre(title or "")[0])


def past(db, viewer_id: int, now: float) -> list[dict]:
    """The viewer's recordings of the last PAST_DAYS that ran: [{"id", "title", "key"}], newest first, one per title."""
    rows = db.execute("SELECT id, title FROM recordings WHERE viewer_id=? AND status IN ('completed', 'uploading') "
                      "AND start_at>? ORDER BY start_at DESC", (viewer_id, now - PAST_DAYS * 86400)).fetchall()
    out, seen = [], set()
    for r in rows:
        k = key_of(r[1])
        if k and k not in seen:
            seen.add(k)
            out.append({"id": r[0], "title": r[1], "key": k})
    return out


def _tmdb_of(db, key: str) -> tuple[str, dict] | None:
    for kind in ("movie", "tv"):
        hit = tmdb.known(db, kind, key)
        if isinstance(hit, dict) and hit.get("id"):
            return kind, hit
    return None


def _alike(db, recorded: list[dict]) -> dict[str, str]:
    """Normalised title -> the recorded title it is like (TMDB recommendations of the recorded films and series)."""
    out: dict[str, str] = {}
    for r in recorded:
        found = _tmdb_of(db, r["key"])
        if not found:
            continue
        kind, hit = found
        recs = tmdb.known(db, "recs" if kind == "movie" else "tv_recs", str(hit["id"])) or {}
        for t in (recs.get("results") or [])[:20]:
            for name in (t.get("title"), t.get("name"), t.get("original_title")):
                if name:
                    out.setdefault(norm_title(name), r["title"])
    return out


def compute(db, viewer_id: int, allowed: list[int], now: float) -> list[dict]:
    """The tips of one viewer (see the module text), soonest first, one airing per title."""
    from .today import _viewer_channels, strip_genre
    recorded = past(db, viewer_id, now)
    if not recorded:
        return []
    again = {r["key"]: r["title"] for r in recorded}
    alike = _alike(db, recorded)
    chans = _viewer_channels(db, allowed)
    if not chans:
        return []
    try:
        progs = db.execute(
            "SELECT id, channel_id, start_at, end_at, title, description FROM epg_programs WHERE channel_id IN "
            "(SELECT value FROM json_each(?)) AND start_at>=? AND start_at<? AND end_at-start_at>=? ORDER BY start_at",
            (json.dumps(sorted(chans)), now, now + AHEAD_DAYS * 86400, MIN_LEN)).fetchall()
    except sqlite3.OperationalError:
        return []
    movies = tmdb.bulk(db, "movie")
    out, seen = [], set()
    for p in progs:
        k = key_of(p[4])
        if not k or k in seen:
            continue
        if k in again:
            reason, because = "again", again[k]
        elif k in alike:
            reason, because = "alike", alike[k]
        else:
            continue
        seen.add(k)
        info = movies.get((k, "")) or {}
        out.append({"title": strip_genre(p[4])[0], "genre": strip_genre(p[4])[1], "start": p[2], "end": p[3],
                    "channel_id": p[1], "channel": chans[p[1]]["display_name"], "program_id": p[0],
                    "overview": (p[5] or info.get("overview") or "")[:400], "poster": info.get("poster") or "",
                    "year": info.get("year") or "", "rating": info.get("rating"),
                    "reason": reason, "because": because})
    # the same programme again first (surest), then the ones like it; each soonest first
    out.sort(key=lambda t: (t["reason"] != "again", t["start"]))
    return out[:MAX_TIPS * 2]


def save(db, viewer_id: int, tips: list[dict], now: float) -> None:
    ensure(db)
    db.execute("INSERT OR REPLACE INTO rec_tips (viewer_id, made_at, tips) VALUES (?,?,?)",
               (viewer_id, now, json.dumps(tips)))
    db.commit()


def stored(db, viewer_id: int) -> tuple[float, list[dict]] | None:
    ensure(db)
    r = db.execute("SELECT made_at, tips FROM rec_tips WHERE viewer_id=?", (viewer_id,)).fetchone()
    return (r[0], json.loads(r[1] or "[]")) if r else None


def disliked_titles(db, who: int | None) -> set[str]:
    if who is None:
        return set()
    try:
        return {key_of(r[0]) for r in db.execute(
            "SELECT title FROM watch_ratings WHERE who=? AND kind='recording' AND vote=-1", (who,))}
    except sqlite3.OperationalError:
        return set()


def for_today(db, viewer_id: int, allowed: list[int], who: int | None, recs: list[dict], now: float, img) -> list[dict]:
    """Today's "record_tips": the stored tips (made now when there are none yet), without what ended, is planned
    already or was disliked."""
    from .today import recording_for
    got = stored(db, viewer_id)
    if got is None:
        tips = compute(db, viewer_id, allowed, now)
        save(db, viewer_id, tips, now)
    else:
        tips = got[1]
    bad = disliked_titles(db, who)
    out = []
    for t in tips:
        if t["end"] <= now or key_of(t["title"]) in bad or key_of(t["because"]) in bad:
            continue
        rec = recording_for(recs, [t["channel_id"]], t["start"], t["end"])
        if rec:
            continue
        out.append(dict(t, poster=img(t["poster"]) if t["poster"] else "", recording=None))
        if len(out) >= MAX_TIPS:
            break
    return out


def run_all(db_path: str, now: float | None = None) -> int:
    """The tips of every viewer with recordings (05:00). Returns how many viewers got tips."""
    from .stores import _parse_allowed_channels
    now = now or time.time()
    db = sqlite3.connect(db_path, timeout=30)
    db.row_factory = sqlite3.Row
    try:
        ensure(db)
        n = 0
        for v in db.execute("SELECT * FROM viewers").fetchall():
            v = dict(v)
            if v.get("disabled"):
                continue
            tips = compute(db, v["id"], _parse_allowed_channels(v.get("allowed_channels") or ""), now)
            save(db, v["id"], tips, now)
            n += bool(tips)
        return n
    finally:
        db.close()


def next_run(now: float) -> float:
    from .today import at_local, local_now
    day = local_now(now).date()
    at = at_local(day, RUN_HOUR)
    return at if at > now else at_local(day + dt.timedelta(days=1), RUN_HOUR)


async def run_daily(db_path: str) -> None:
    """Background task (main.py): the tips of every viewer, every day at 05:00."""
    while True:
        await asyncio.sleep(max(60.0, next_run(time.time()) - time.time()))
        try:
            n = await asyncio.to_thread(run_all, db_path)
            logger.warning("rec_tips: tips for %d viewer(s)", n)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("rec_tips failed")


def todo_items(db, now: float | None = None) -> list[tuple]:
    """For the TMDB warm-up: the recorded titles (as film and as series), then their recommendations."""
    from .today import strip_genre
    now = now or time.time()
    out = []
    try:
        viewers = [r[0] for r in db.execute("SELECT DISTINCT viewer_id FROM recordings")]
    except sqlite3.OperationalError:
        return []
    for vid in viewers:
        for r in past(db, vid, now)[:30]:
            title = strip_genre(r["title"])[0]
            found = _tmdb_of(db, r["key"])
            if found is None:
                if not tmdb.fresh(db, "movie", r["key"]):
                    out.append(("movie", title, ""))
                if not tmdb.fresh(db, "tv", r["key"]):
                    out.append(("tv", title, ""))
                continue
            kind, hit = found
            recs = "recs" if kind == "movie" else "tv_recs"
            if not tmdb.fresh(db, recs, str(hit["id"])):
                out.append((recs, str(hit["id"]), ""))
    return out
