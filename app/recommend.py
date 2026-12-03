"""'Because you watched …' on Today: films and series like the ones a person watched lately, that are in the
catalogue (the provider's films in the playlist, the Series list).

TMDB's recommendations (/movie/<id>/recommendations, /tv/<id>/recommendations) are asked by the TMDB warm-up
(tmdb.todo -> todo_items) for what anyone watched in the last WATCH_DAYS, and kept in the TMDB cache (kinds
"recs" and "tv_recs"). Building the rows needs no TMDB at all.
"""
from __future__ import annotations

import re
import time

from aiohttp import web

from . import tmdb
from .tmdb import norm_title

WATCH_DAYS = 90
MIN_SECONDS = 600            # a film or episode counts as watched after 10 minutes (or when finished)
SOURCES = 4                  # rows: the last 4 different titles watched
PER_ROW = 12
LIKED_SOURCES = 3            # plus rows for the last 3 films liked in Berrie picks (app/taste.py)


def _watched(db, who: int | None, now: float) -> list[dict]:
    """[{film_id, vod, updated_at}] newest first (who None: everyone, for the warm-up)."""
    sql = ("SELECT account_id, film_id, updated_at FROM app_film_progress WHERE film_id LIKE 'p%' "
           "AND (watched=1 OR position_s>=?) AND updated_at>?")
    params: list = [MIN_SECONDS, now - WATCH_DAYS * 86400]
    if who is not None:
        sql += " AND account_id=?"
        params.append(who)
    out = []
    for r in db.execute(sql + " ORDER BY updated_at DESC", params):
        if re.fullmatch(r"p\d+", r["film_id"]):
            out.append({"film_id": r["film_id"], "vod": int(r["film_id"][1:]), "updated_at": r["updated_at"]})
    return out


def _what(db, vods: list[int]) -> dict[int, tuple]:
    """vod -> ("movie", title, year) or ("tv", title, year) (an episode of a show)."""
    from . import today
    from .app_api import vod_title
    if not vods:
        return {}
    out = {}
    marks = ",".join("?" * len(vods))
    for r in db.execute(f"SELECT id, display_name, upstream_path FROM channels WHERE id IN ({marks})", vods):
        if "/series/" in (r["upstream_path"] or ""):
            ep = today.parse_episode(r["display_name"])
            if ep:
                out[r["id"]] = ("tv", ep[0], ep[1])
        elif "/movie/" in (r["upstream_path"] or ""):
            title, year = vod_title(r["display_name"])
            out[r["id"]] = ("movie", title, year)
    return out


def _sources(db, who: int | None, now: float) -> list[dict]:
    """The different titles watched, newest first: {"kind", "title", "year", "tmdb": cached answer or None}."""
    rows = _watched(db, who, now)
    what = _what(db, sorted({r["vod"] for r in rows}))
    out, seen = [], set()
    for r in rows:
        w = what.get(r["vod"])
        if not w or (w[0], norm_title(w[1]), w[2]) in seen:
            continue
        seen.add((w[0], norm_title(w[1]), w[2]))
        kind, title, year = w
        hit = tmdb.known(db, kind, norm_title(title), year) or (tmdb.known(db, kind, norm_title(title)) if kind == "movie" else None)
        out.append({"kind": kind, "title": title, "year": year, "tmdb": hit if isinstance(hit, dict) else None})
    return out


def todo_items(db, now: float | None = None) -> list[tuple]:
    """For the TMDB warm-up: the watched titles to look up, then their recommendations."""
    now = now or time.time()
    out = []
    for s in _sources(db, None, now)[:40]:
        if s["tmdb"] is None:
            if not tmdb.fresh(db, s["kind"], norm_title(s["title"]), s["year"]):
                out.append((s["kind"], s["title"], s["year"]))
            continue
        kind = "recs" if s["kind"] == "movie" else "tv_recs"
        if not tmdb.fresh(db, kind, str(s["tmdb"]["id"])):
            out.append((kind, str(s["tmdb"]["id"]), ""))
    return out


def build(db, who: int, allowed: list[int], img, now: float | None = None) -> list[dict]:
    """[{"because": title, "items": [film or series cards]}] for this person (rows with at least 2 items)."""
    from . import today
    from .app_api import provider_films
    now = now or time.time()
    from . import taste
    sources = [s for s in _sources(db, who, now) if s["tmdb"]][:SOURCES]
    seen_ids = {s["tmdb"]["id"] for s in sources if s["kind"] == "movie"}
    for v in taste.liked(db, who, LIKED_SOURCES):          # Berrie picks: "Because you liked ..."
        if v["id"] not in seen_ids:
            sources.append({"kind": "movie", "title": v["title"], "year": v["year"], "liked": True,
                            "tmdb": {"id": v["id"], "title": v["title"]}})
    disliked = taste.disliked_ids(db, who)
    if not sources:
        return []
    # the films that are like the ones they refused do not come either
    from . import taste_match
    dets = tmdb.bulk(db, "details")
    learned_ = taste_match.learned(db, taste.votes(db, who))
    mine = {r["film_id"] for r in db.execute("SELECT film_id FROM app_film_progress WHERE account_id=?", (who,))}
    films: dict[tuple[str, str], dict] = {}
    for f in provider_films(db, allowed, {}, img):
        if f["year"] and f["id"] not in mine:
            films.setdefault((norm_title(f["title"]), f["year"]), f)
    shows = {}
    for s in today.build_series(db, allowed, {}, img):
        played = any(e["id"] in mine for season in s["seasons"] for e in season["episodes"])
        if not played:
            shows[(norm_title(s["title"]), s["year"])] = s
    rows, used = [], set()
    for src in sources:
        recs = tmdb.known(db, "recs" if src["kind"] == "movie" else "tv_recs", str(src["tmdb"]["id"])) or {}
        items = []
        for t in recs.get("results") or []:
            if t.get("id") in disliked:
                continue
            if src["kind"] == "movie" and taste_match.refused(
                    {"genres": t.get("genres") or [], "year": t.get("year") or "",
                     "overview": t.get("overview") or "", "language": t.get("language") or ""},
                    learned_, taste_match.details_of(dets, t.get("id"))):
                continue                        # too much like the films they refused
            if src["kind"] == "movie":
                f = films.get((norm_title(t.get("title") or ""), t.get("year") or "")) or \
                    films.get((norm_title(t.get("original_title") or ""), t.get("year") or ""))
                if f and f["id"] not in used:
                    used.add(f["id"])
                    items.append({"type": "film", "id": f["id"], "vod": f["vod"], "title": t.get("title") or f["title"],
                                  "year": f["year"], "poster": f["poster"] or (img(t["poster"]) if t.get("poster") else ""),
                                  "rating": t.get("rating"), "overview": t.get("overview") or ""})
            else:
                s = shows.get((norm_title(t.get("name") or ""), t.get("year") or ""))
                if s and s["id"] not in used:
                    used.add(s["id"])
                    items.append({"type": "series", "id": s["id"], "title": s["title"], "year": s["year"],
                                  "poster": s["poster"], "rating": s["rating"], "overview": s["overview"]})
            if len(items) >= PER_ROW:
                break
        if len(items) >= 2:
            rows.append({"because": (src["tmdb"].get("title") or src["tmdb"].get("name") or src["title"]),
                         "liked": bool(src.get("liked")), "items": items})
    if not rows:
        return []
    # one row: Berrie's advice (the films come from the ones liked and the ones watched)
    items = [it for row in rows for it in row["items"]][:PER_ROW]
    return [{"because": "", "liked": False, "items": items}]


def similar(db, who: int, allowed: list[int], img, title: str, year: str, limit: int = 6) -> list[dict]:
    """The films that go with this one (shown when a film ends): TMDB says they are like it and they are in
    our list. Without a known film: the person's own suggestions."""
    from . import ratings, taste
    from .app_api import provider_films
    tid = ratings.film_id(db, title, year)
    disliked = taste.disliked_ids(db, who)
    from . import taste_match
    dets = tmdb.bulk(db, "details")
    learned_ = taste_match.learned(db, taste.votes(db, who))
    mine = {r["film_id"] for r in db.execute("SELECT film_id FROM app_film_progress WHERE account_id=?", (who,))}
    films: dict[tuple[str, str], dict] = {}
    for f in provider_films(db, allowed, {}, img):
        if f["year"] and f["id"] not in mine:
            films.setdefault((norm_title(f["title"]), f["year"]), f)
    out: list[dict] = []
    if tid:
        recs = tmdb.known(db, "recs", str(tid)) or {}
        for t in recs.get("results") or []:
            if t.get("id") in disliked:
                continue
            if taste_match.refused({"genres": t.get("genres") or [], "year": t.get("year") or "",
                                    "overview": t.get("overview") or "", "language": t.get("language") or ""},
                                   learned_, taste_match.details_of(dets, t.get("id"))):
                continue                        # too much like the films they refused
            f = films.get((norm_title(t.get("title") or ""), t.get("year") or "")) or \
                films.get((norm_title(t.get("original_title") or ""), t.get("year") or ""))
            if f:
                out.append({"type": "film", "id": f["id"], "vod": f["vod"], "title": t.get("title") or f["title"],
                            "year": f["year"], "poster": f["poster"] or (img(t["poster"]) if t.get("poster") else ""),
                            "rating": t.get("rating"), "overview": t.get("overview") or ""})
            if len(out) >= limit:
                break
    if not out:                                  # nothing known: the person's own suggestions
        for row in build(db, who, allowed, img)[:2]:
            out.extend(row["items"])
            if len(out) >= limit:
                break
        out = out[:limit]
    return out


# ---- the App API ----------------------------------------------------------------------------------------------------

async def app_suggestions(request: web.Request) -> web.Response:
    """GET /suggestions?title=...&year=... -> the films that fit with this one (at the end of a film)."""
    from .app_api import _allowed_ids, _db_path, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    title = str(request.query.get("title") or "")[:200]
    year = str(request.query.get("year") or "")[:4]
    who = _who(request)
    public = await _public_url(request)
    img = lambda u: _img_url(public, db_path, u) if u else ""      # noqa: E731

    def go(db):
        return similar(db, who, _allowed_ids(request["viewer"]), img, title, year)
    return web.json_response({"items": await _run(db_path, go)})


def routes(r) -> None:
    r.add_get("/suggestions", app_suggestions)
