"""Follow a series (Films → Series → a show → "Follow"): new episodes of the shows you follow come on Today.

A follow remembers the episodes the show had then ("known"). An episode the provider adds later is new for you
until you open the show's page (POST /series/<id>/seen) or play it. Per person: account or family profile
(app_api._who).

GET    /series/follows            {"items": [{"show_id", "title", "followed_at", "new": [episode ids]}]}
PUT    /series/<show id>/follow   follow (from now on: what the show has now is known)
DELETE /series/<show id>/follow   stop following
POST   /series/<show id>/seen     the new episodes are seen
"""
from __future__ import annotations

import json
import re
import time

from aiohttp import web

from . import tmdb
from . import today

SCHEMA = """
CREATE TABLE IF NOT EXISTS series_follows (
    who          INTEGER NOT NULL,          -- account id, or -profile id
    show_id      TEXT NOT NULL,
    title        TEXT NOT NULL DEFAULT '',
    followed_at  REAL NOT NULL,
    known        TEXT NOT NULL DEFAULT '[]',  -- episode ids ("p123") the show had, or that were seen
    PRIMARY KEY (who, show_id)
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


def _shows(db, allowed: list[int] | None) -> dict[str, dict]:
    """show id -> {"title", "year", "key", "episodes": {(s, e): row}} for the shows in this playlist."""
    out = {}
    for key, show in today.group_shows(today.episode_rows(db, allowed or None)).items():
        out[today.show_id(show["title"], show["year"])] = dict(show, key=key)
    return out


def _ids(show: dict) -> list[str]:
    return [f"p{r['id']}" for r in show["episodes"].values()]


def follow(db, who: int, sid: str, allowed: list[int] | None) -> dict | None:
    ensure(db)
    show = _shows(db, allowed).get(sid)
    if show is None:
        return None
    db.execute("INSERT OR REPLACE INTO series_follows (who, show_id, title, followed_at, known) VALUES (?, ?, ?, ?, ?)",
               (who, sid, show["title"], time.time(), json.dumps(_ids(show))))
    db.commit()
    return {"show_id": sid, "title": show["title"], "following": True}


def unfollow(db, who: int, sid: str) -> None:
    ensure(db)
    db.execute("DELETE FROM series_follows WHERE who=? AND show_id=?", (who, sid))
    db.commit()


def seen(db, who: int, sid: str, allowed: list[int] | None) -> None:
    ensure(db)
    show = _shows(db, allowed).get(sid)
    row = db.execute("SELECT known FROM series_follows WHERE who=? AND show_id=?", (who, sid)).fetchone()
    if show is None or row is None:
        return
    known = set(json.loads(row[0] or "[]")) | set(_ids(show))
    db.execute("UPDATE series_follows SET known=? WHERE who=? AND show_id=?", (json.dumps(sorted(known)), who, sid))
    db.commit()


def follows(db, who: int, allowed: list[int] | None) -> list[dict]:
    """The shows this person follows, each with its new episodes (not known, not played), oldest season first."""
    ensure(db)
    rows = [dict(r) for r in db.execute("SELECT * FROM series_follows WHERE who=? ORDER BY title", (who,))]
    if not rows:
        return []
    shows = _shows(db, allowed)
    played = {r[0] for r in db.execute("SELECT film_id FROM app_film_progress WHERE account_id=?", (who,))}
    out = []
    for r in rows:
        show = shows.get(r["show_id"])
        known = set(json.loads(r["known"] or "[]"))
        new = []
        if show is not None:
            new = [f"p{row['id']}" for se, row in sorted(show["episodes"].items())
                   if f"p{row['id']}" not in known and f"p{row['id']}" not in played]
        out.append({"show_id": r["show_id"], "title": r["title"], "followed_at": r["followed_at"], "new": new})
    return out


def new_episodes(db, who: int, allowed: list[int] | None, img) -> list[dict]:
    """For Today: one card per followed show with new episodes (the first new one to play)."""
    items = [f for f in follows(db, who, allowed) if f["new"]]
    if not items:
        return []
    from .app_api import _real_poster
    shows = _shows(db, allowed)
    tv = tmdb.bulk(db, "tv")
    seasons_cache = tmdb.bulk(db, "season")
    out = []
    for f in items:
        show = shows[f["show_id"]]
        by_id = {f"p{row['id']}": (se, row) for se, row in show["episodes"].items()}
        (s, e), row = by_id[f["new"][0]]
        info = tv.get(show["key"]) or {}
        names = (seasons_cache.get((str(info.get("id")), str(s))) or {}).get("episodes") or {}
        poster = info.get("poster") or _real_poster(row.get("logo_url") or "")
        out.append({"show_id": f["show_id"], "title": info.get("name") or show["title"], "count": len(f["new"]),
                    "poster": img(poster) if poster else "",
                    "episode": {"id": f["new"][0], "vod": row["id"], "season": s, "episode": e,
                                "title": names.get(str(e)) or f"Episode {e}"}})
    return out


# ---- handlers --------------------------------------------------------------------------------------------------

def _sid(request) -> str:
    sid = request.match_info["sid"]
    return sid if re.fullmatch(r"s[0-9a-f]{12}", sid) else ""


async def app_follows(request: web.Request) -> web.Response:
    from .app_api import _allowed_ids, _db_path, _run, _who
    items = await _run(_db_path(request), follows, _who(request), _allowed_ids(request["viewer"]))
    return web.json_response({"items": items})


async def app_follow(request: web.Request) -> web.Response:
    from .app_api import _allowed_ids, _db_path, _error, _run, _who
    sid = _sid(request)
    got = await _run(_db_path(request), follow, _who(request), sid, _allowed_ids(request["viewer"])) if sid else None
    return web.json_response(got) if got else _error("NOT_FOUND", "Unknown series", 404)


async def app_unfollow(request: web.Request) -> web.Response:
    from .app_api import _db_path, _run, _who
    await _run(_db_path(request), unfollow, _who(request), _sid(request))
    return web.json_response({"show_id": _sid(request), "following": False})


async def app_seen(request: web.Request) -> web.Response:
    from .app_api import _allowed_ids, _db_path, _run, _who
    await _run(_db_path(request), seen, _who(request), _sid(request), _allowed_ids(request["viewer"]))
    return web.json_response({"ok": True})


def routes(r) -> None:
    r.add_get("/series/follows", app_follows)
    r.add_put("/series/{sid}/follow", app_follow)
    r.add_delete("/series/{sid}/follow", app_unfollow)
    r.add_post("/series/{sid}/seen", app_seen)
