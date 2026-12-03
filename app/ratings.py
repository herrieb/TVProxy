"""Rate after watching: when a film or a recording has been watched to the end, the apps ask "did you like it?"
(like / don't like, and on the phone and the desktop a why in the person's own words); "not now" is kept too,
so the question comes only once per film or recording, on every device.

Per person (who = account id, or -profile id, as everywhere). A film or recording that TMDB knows as a film also
gets the vote and the why in Berrie picks (app/taste.py): "Because you liked ...", the next rounds, and films
like a disliked one left out of the suggestions. Ask Berrie reads all of them (assistant.watch_history).

App API:
  GET    /ratings                                  -> {"items": [{"kind", "item", "vote", "note", "title", "year", "at"}]}
  PUT    /ratings/{film|recording}/{id}  {"vote": "like" | "dislike" | "skip", "note": "...", "title": "...", "year": "..."}
  DELETE /ratings/{film|recording}/{id}
"""
from __future__ import annotations

import re
import sqlite3
import time

from aiohttp import web

from . import taste, tmdb

VOTES = {"like": 1, "dislike": -1, "skip": 0}
NAMES = {1: "like", -1: "dislike", 0: "skip"}
KINDS = ("film", "recording")

SCHEMA = """
CREATE TABLE IF NOT EXISTS watch_ratings (
    who      INTEGER NOT NULL,
    kind     TEXT NOT NULL,
    item     TEXT NOT NULL,
    vote     INTEGER NOT NULL,
    note     TEXT NOT NULL DEFAULT '',
    title    TEXT NOT NULL DEFAULT '',
    year     TEXT NOT NULL DEFAULT '',
    tmdb_id  INTEGER,
    at       REAL NOT NULL,
    PRIMARY KEY (who, kind, item)
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


def items(db, who: int) -> list[dict]:
    ensure(db)
    return [{"kind": r[0], "item": r[1], "vote": NAMES.get(r[2], "skip"), "note": r[3], "title": r[4], "year": r[5],
             "at": r[6]}
            for r in db.execute("SELECT kind, item, vote, note, title, year, at FROM watch_ratings WHERE who=? "
                                "ORDER BY at DESC", (who,))]


def film_id(db, title: str, year: str) -> int | None:
    """The TMDB id of a film by title (and year), from the TMDB cache only."""
    key = tmdb.norm_title(title or "")
    if not key:
        return None
    hit = tmdb.known(db, "movie", key, year or "") if year else None
    if not isinstance(hit, dict):
        hit = tmdb.known(db, "movie", key)
    return int(hit["id"]) if isinstance(hit, dict) and hit.get("id") else None


def recording_title(title: str) -> tuple[str, str]:
    """'Heat (1995)' -> ('Heat', '1995'); a guide title without a year stays as it is."""
    m = re.search(r"\s*\((19|20)\d\d\)\s*$", title or "")
    return (title[:m.start()].strip(), m.group(0).strip(" ()")) if m else ((title or "").strip(), "")


def rate(db, who: int, kind: str, item: str, vote: int, note: str, title: str, year: str,
         now: float | None = None) -> int | None:
    """Keep the rating; a like or dislike of a known film goes to Berrie picks too. Returns that TMDB id."""
    ensure(db)
    if vote == 0:
        note = ""
    if kind == "recording" and not year:
        title, year = recording_title(title)
    tid = film_id(db, title, year) if vote != 0 else None
    db.execute("INSERT OR REPLACE INTO watch_ratings (who, kind, item, vote, note, title, year, tmdb_id, at) "
               "VALUES (?,?,?,?,?,?,?,?,?)", (who, kind, item, vote, note, title, year, tid, now or time.time()))
    db.commit()
    if tid:
        taste.set_vote(db, who, tid, vote, now=now, note=note)
    return tid


def forget(db, who: int, kind: str, item: str) -> None:
    ensure(db)
    db.execute("DELETE FROM watch_ratings WHERE who=? AND kind=? AND item=?", (who, kind, item))
    db.commit()


def for_assistant(db, who: int, limit: int = 30) -> list[dict]:
    """The likes and dislikes (no skips) for Ask Berrie, newest first."""
    try:
        got = items(db, who)
    except sqlite3.OperationalError:
        return []
    return [{"what": r["kind"], "title": r["title"] + (f" ({r['year']})" if r["year"] else ""), "verdict": r["vote"],
             **({"why": r["note"]} if r["note"] else {})} for r in got if r["vote"] != "skip"][:limit]


# ---- the App API -------------------------------------------------------------------------------------------------

def _item(request) -> tuple[str, str] | None:
    kind, item = request.match_info["kind"], request.match_info["item"]
    if kind == "film" and re.fullmatch(r"[0-9a-f]{12}|p\d+", item):
        return kind, item
    if kind == "recording" and re.fullmatch(r"\d+", item):
        return kind, item
    return None


async def app_ratings(request: web.Request) -> web.Response:
    from .app_api import _db_path, _run, _who
    who = _who(request)
    return web.json_response({"items": await _run(_db_path(request), items, who)})


async def app_rating_put(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _run, _who
    it = _item(request)
    if not it:
        return _error("NOT_FOUND", "Unknown film or recording", 404)
    try:
        body = await request.json()
    except (ValueError, UnicodeDecodeError):
        body = {}
    body = body if isinstance(body, dict) else {}
    vote = VOTES.get(str(body.get("vote") or ""))
    if vote is None:
        return _error("BAD_REQUEST", "vote must be like, dislike or skip", 400)
    note = taste.clean_note(body.get("note"))
    title = " ".join(str(body.get("title") or "").split())[:200]
    year = str(body.get("year") or "")[:4]
    who = _who(request)
    tid = await _run(_db_path(request), rate, who, it[0], it[1], vote, note, title, year)
    return web.json_response({"ok": True, "tmdb": tid})


async def app_rating_delete(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _run, _who
    it = _item(request)
    if not it:
        return _error("NOT_FOUND", "Unknown film or recording", 404)
    await _run(_db_path(request), forget, _who(request), it[0], it[1])
    return web.json_response({"ok": True})


def routes(r) -> None:
    r.add_get("/ratings", app_ratings)
    r.add_put("/ratings/{kind}/{item}", app_rating_put)
    r.add_delete("/ratings/{kind}/{item}", app_rating_delete)
