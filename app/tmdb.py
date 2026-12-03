"""TMDB on the Pi: a small cache of answers, filled in the background (docs/TODAY-SERIES.md, section 0).

The key is the settings key ``tmdb_key`` (Admin -> Media saves it here and on srv01). Answers are
kept in the table ``tmdb_cache`` (found: 30 days, not found: 7 days, top rated: a week) and the
App API only ever *reads* that table: a request never waits for TMDB. ``warm_tmdb`` (started from
main.py, like warm_posters) looks up what the Series, Today and "best film" parts need, at most
~4 requests a second, so the Pi 2 stays quiet.

Kinds in the cache (``query`` is the normalised title unless noted):
  tv        search/tv     -> {"id", "name", "year", "origin_country", "poster", "overview", "rating"} | null
  movie     search/movie  -> {"id", "title", "year", "poster", "overview", "rating"} | null
  season    tv/{id}/season/{n}: query = tv id, year = season number -> {"episodes": {"1": "Pilot", ...}}
  popular   movie/popular: query = page number (app/taste.py), same shape as top_rated
  genres    genre/movie/list: query = language -> {"names": {"18": "Drama", ...}}
  details   movie/<id> with videos, credits, age: query = id, year = language (app/taste.py)
  top_rated movie/top_rated: query = page number -> {"results": [{"id", "title", "original_title", "year",
            "poster", "overview", "rating"}]}
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import sqlite3
import time
import unicodedata

import aiohttp

logger = logging.getLogger("tvproxy.tmdb")

TMDB_API = "https://api.themoviedb.org/3"           # tests point this at a local server
TMDB_IMAGES = "https://image.tmdb.org/t/p/w342"
FOUND_TTL = 30 * 86400
MISSING_TTL = 7 * 86400
TOP_RATED_TTL = 7 * 86400
TOP_RATED_PAGES = 25
MIN_INTERVAL = 0.25                                  # at most ~4 requests a second

SCHEMA = """
CREATE TABLE IF NOT EXISTS tmdb_cache (
    kind        TEXT NOT NULL,
    query       TEXT NOT NULL,
    year        TEXT NOT NULL DEFAULT '',
    answer_json TEXT NOT NULL,
    fetched_at  REAL NOT NULL,
    PRIMARY KEY (kind, query, year)
);
"""

WAKE = asyncio.Event()          # set when the key changes: the warm-up starts again at once


def init_schema(db) -> None:
    db.executescript(SCHEMA)


def fold(text: str) -> str:
    """'Fenerbahçe' / 'FENERBAHCE' -> 'fenerbahce'; accents off, lower case, single spaces."""
    t = (text or "").replace("ı", "i").replace("İ", "I")
    t = unicodedata.normalize("NFKD", t)
    t = "".join(ch for ch in t if not unicodedata.combining(ch))
    return re.sub(r"\s+", " ", t).strip().casefold()


def norm_title(text: str) -> str:
    """For comparing titles: folded, '&' = 'and', punctuation off. "The Girl in the Spider's Web" ->
    'the girl in the spiders web'."""
    t = fold(text).replace("&", " and ")
    t = re.sub(r"['’`]", "", t)
    t = re.sub(r"[^\w\s]", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def ttl(kind: str, answer) -> float:
    if kind in ("top_rated", "popular", "genres"):
        return TOP_RATED_TTL
    return FOUND_TTL if answer is not None else MISSING_TTL


# --- reading the cache (cheap; used by the endpoints) -------------------------------------------

_MISSING = object()


def cached(db, kind: str, query: str, year: str = ""):
    """The cached answer (also when it is old: better than nothing), None for "TMDB does not know it",
    _MISSING when it was never asked."""
    try:
        row = db.execute("SELECT answer_json FROM tmdb_cache WHERE kind=? AND query=? AND year=?",
                         (kind, query, year or "")).fetchone()
    except sqlite3.OperationalError:
        return _MISSING
    if row is None:
        return _MISSING
    return json.loads(row[0])


def known(db, kind: str, query: str, year: str = ""):
    """The answer, or None when unknown or not found."""
    got = cached(db, kind, query, year)
    return None if got is _MISSING else got


def fresh(db, kind: str, query: str, year: str = "") -> bool:
    try:
        row = db.execute("SELECT answer_json, fetched_at FROM tmdb_cache WHERE kind=? AND query=? AND year=?",
                         (kind, query, year or "")).fetchone()
    except sqlite3.OperationalError:
        return False
    if row is None:
        return False
    return time.time() - row[1] < ttl(kind, json.loads(row[0]))


def store(db, kind: str, query: str, year: str, answer) -> None:
    global _VERSION
    db.execute("INSERT OR REPLACE INTO tmdb_cache (kind, query, year, answer_json, fetched_at) VALUES (?,?,?,?,?)",
               (kind, query, year or "", json.dumps(answer), time.time()))
    db.commit()
    _VERSION += 1                  # what depends on the cache (Berrie's advice) is built again


_VERSION = 0


def version() -> int:
    """How often something was put in the cache: what depends on it is built again."""
    return _VERSION


def bulk(db, kind: str) -> dict[tuple[str, str], object]:
    """All answers of one kind, {(query, year): answer} (one query instead of hundreds)."""
    try:
        return {(r[0], r[1]): json.loads(r[2]) for r in db.execute(
            "SELECT query, year, answer_json FROM tmdb_cache WHERE kind=?", (kind,))}
    except sqlite3.OperationalError:
        return {}


def top_rated(db) -> list[dict]:
    """The cached top-rated films in TMDB's order (pages 1..25)."""
    pages = bulk(db, "top_rated")
    out = []
    for n in range(1, TOP_RATED_PAGES + 1):
        page = pages.get((str(n), ""))
        if page:
            out.extend(page.get("results") or [])
    return out


def tmdb_key(db) -> str:
    try:
        row = db.execute("SELECT value FROM settings WHERE key='tmdb_key'").fetchone()
    except sqlite3.OperationalError:
        return ""
    return (row[0] if row else "") or ""


# --- talking to TMDB (only from the warm-up) ----------------------------------------------------

def headers_for(key: str) -> tuple[dict, dict]:
    """The read access token (eyJ...) as a Bearer header, the short v3 API key as ?api_key=
    (the same rule as app/library.py)."""
    from .library import tmdb_headers
    return tmdb_headers(key)


class KeyRefused(Exception):
    pass


class Client:
    """Rate-limited TMDB requests (one at a time, at least MIN_INTERVAL apart)."""

    def __init__(self, key: str, session: aiohttp.ClientSession):
        self.headers, self.auth = headers_for(key)
        self.session = session
        self.last = 0.0

    async def get(self, path: str, **params) -> dict | None:
        for attempt in range(3):
            wait = self.last + MIN_INTERVAL - time.monotonic()
            if wait > 0:
                await asyncio.sleep(wait)
            self.last = time.monotonic()
            try:
                async with self.session.get(f"{TMDB_API}{path}", params={**params, **self.auth},
                                            headers=self.headers) as r:
                    if r.status == 401:
                        raise KeyRefused()
                    if r.status == 429:
                        await asyncio.sleep(min(10, int(r.headers.get("Retry-After", "2") or 2)))
                        continue
                    if r.status == 404:
                        return None
                    if r.status != 200:
                        raise aiohttp.ClientError(f"HTTP {r.status}")
                    return await r.json(content_type=None)
            except (aiohttp.ClientError, asyncio.TimeoutError) as exc:
                if attempt == 2:
                    raise
                logger.debug("tmdb %s: %s", path, exc)
                await asyncio.sleep(2)
        return None


def _poster(path: str | None) -> str:
    return TMDB_IMAGES + path if path else ""


def _year(date: str | None) -> str:
    return (date or "")[:4]


def pick(results: list[dict], title: str, year: str, name_keys: tuple[str, ...], date_key: str) -> dict | None:
    """The result that is this title: the same name (title or original title) with the same year
    first, then the same name, then (with a year given) the first one of that year."""
    want = norm_title(title)
    same = [r for r in results if any(norm_title(r.get(k) or "") == want for k in name_keys)]
    if year:
        for r in same:
            if _year(r.get(date_key)) == year:
                return r
    if same:
        return same[0]
    if year:
        for r in results[:3]:
            if _year(r.get(date_key)) == year:
                return r
    return None


async def lookup_tv(client: Client, title: str, year: str) -> dict | None:
    params = {"query": title, "include_adult": "false"}
    data = await client.get("/search/tv", **params, **({"first_air_date_year": year} if year else {}))
    results = (data or {}).get("results") or []
    if not results and year:
        results = ((await client.get("/search/tv", **params)) or {}).get("results") or []
    hit = pick(results, title, year, ("name", "original_name"), "first_air_date")
    if not hit:
        return None
    return {"id": hit.get("id"), "name": hit.get("name") or title, "year": _year(hit.get("first_air_date")),
            "origin_country": hit.get("origin_country") or [], "poster": _poster(hit.get("poster_path")),
            "overview": hit.get("overview") or "", "rating": round(float(hit.get("vote_average") or 0), 1)}


async def lookup_movie(client: Client, title: str, year: str = "") -> dict | None:
    params = {"query": title, "include_adult": "false"}
    data = await client.get("/search/movie", **params, **({"year": year} if year else {}))
    results = (data or {}).get("results") or []
    want = norm_title(title)
    # tonight's films: only an exact title is a match (a guide programme is not always a film)
    hit = next((r for r in results if norm_title(r.get("title") or "") == want
                or norm_title(r.get("original_title") or "") == want), None)
    if not hit:
        return None
    return movie_json(hit)


def movie_json(hit: dict) -> dict:
    return {"id": hit.get("id"), "title": hit.get("title") or "", "original_title": hit.get("original_title") or "",
            "year": _year(hit.get("release_date")), "poster": _poster(hit.get("poster_path")),
            "overview": hit.get("overview") or "", "rating": round(float(hit.get("vote_average") or 0), 1),
            "genres": list(hit.get("genre_ids") or [g.get("id") for g in hit.get("genres") or [] if g.get("id")]),
            "language": hit.get("original_language") or ""}


async def lookup_season(client: Client, tv_id: int, season: int) -> dict | None:
    data = await client.get(f"/tv/{tv_id}/season/{season}")
    if not data:
        return None
    return {"episodes": {str(e.get("episode_number")): e.get("name") or ""
                         for e in data.get("episodes") or [] if e.get("episode_number") is not None}}


async def lookup_recs(client: Client, kind: str, tmdb_id: int) -> dict:
    """TMDB's "people who liked this also liked" for a film ("recs") or a series ("tv_recs")."""
    if kind == "recs":
        data = await client.get(f"/movie/{tmdb_id}/recommendations")
        return {"results": [movie_json(r) for r in (data or {}).get("results") or []]}
    data = await client.get(f"/tv/{tmdb_id}/recommendations")
    return {"results": [{"id": r.get("id"), "name": r.get("name") or "", "year": _year(r.get("first_air_date")),
                         "origin_country": r.get("origin_country") or [], "poster": _poster(r.get("poster_path")),
                         "rating": round(float(r.get("vote_average") or 0), 1)}
                        for r in (data or {}).get("results") or []]}


async def lookup_cert(client: Client, kind: str, tmdb_id: int) -> dict:
    """The age a film ("cert") or series ("tv_cert") is rated for: {"age": n or None} (app/family.py)."""
    from . import family
    if kind == "cert":
        return {"age": family.movie_age(await client.get(f"/movie/{tmdb_id}/release_dates") or {})}
    return {"age": family.tv_age(await client.get(f"/tv/{tmdb_id}/content_ratings") or {})}


async def lookup_top_rated(client: Client, page: int) -> dict:
    data = await client.get("/movie/top_rated", page=page)
    return {"results": [movie_json(r) for r in (data or {}).get("results") or []]}


# --- the warm-up --------------------------------------------------------------------------------

def todo(db, now: float | None = None) -> list[tuple]:
    """What is missing or old in the cache, most urgent first: tonight's films, the top-rated list,
    the series, then the episode names of the American series."""
    from . import today
    now = now or time.time()
    out: list[tuple] = []
    for title in today.film_candidates(db, now):
        if not fresh(db, "movie", norm_title(title)):
            out.append(("movie", title, ""))
    for page in range(1, TOP_RATED_PAGES + 1):
        if not fresh(db, "top_rated", str(page)):
            out.append(("top_rated", str(page), ""))
    shows = today.series_shows(db)
    for (title, year) in shows:
        if not fresh(db, "tv", norm_title(title), year):
            out.append(("tv", title, year))
    for (title, year), seasons in shows.items():
        show = known(db, "tv", norm_title(title), year)
        if show and "US" in (show.get("origin_country") or []):
            for s in sorted(seasons):
                if not fresh(db, "season", str(show["id"]), str(s)):
                    out.append(("season", str(show["id"]), str(s)))
    from . import recommend                 # what people watched, and what is like it ("Because you watched")
    out.extend(w for w in recommend.todo_items(db, now) if w not in out)
    from . import rec_tips                  # what people recorded, and what is like it (recording tips at 05:00)
    out.extend(w for w in rec_tips.todo_items(db, now) if w not in out)
    from . import taste                     # Berrie picks: the popular list and the genre names
    out.extend(w for w in taste.todo_items(db) if w not in out)
    from . import family                    # age ratings for the kids profiles (a few hundred a round, last)
    out.extend(w for w in family.todo_items(db) if w not in out)
    return out


async def run_once(db_path: str, session: aiohttp.ClientSession | None = None) -> int:
    """One round: asks TMDB what the cache misses. Returns the number of answers stored."""
    from .app_api import _run
    key = await _run(db_path, tmdb_key)
    if not key:
        return 0
    own = session is None
    session = session or aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20))
    client = Client(key, session)
    done = 0
    asked: set[tuple] = set()
    try:
        # two passes: the episode names of a series can only be asked once the series is known
        for _ in range(2):
            work = [w for w in await _run(db_path, todo) if w not in asked]
            if not work:
                break
            for item in work:
                asked.add(item)
                kind, query, year = item
                try:
                    if kind == "movie":
                        answer, q = await lookup_movie(client, query, year), norm_title(query)
                    elif kind in ("cert", "tv_cert"):
                        answer, q = await lookup_cert(client, kind, int(query)), query
                    elif kind in ("recs", "tv_recs"):
                        answer, q = await lookup_recs(client, kind, int(query)), query
                    elif kind == "tv":
                        answer, q = await lookup_tv(client, query, year), norm_title(query)
                    elif kind in ("popular", "genres"):
                        from . import taste
                        answer, q, year = await taste.lookup(client, kind, query)
                    elif kind == "season":
                        answer, q = await lookup_season(client, int(query), int(year)), query
                    else:
                        answer, q = await lookup_top_rated(client, int(query)), query
                except KeyRefused:
                    logger.warning("TMDB refused the key (401); set it again under Admin -> Media")
                    return done
                except (aiohttp.ClientError, asyncio.TimeoutError) as exc:
                    logger.info("TMDB lookup %s %r failed: %s", kind, query, exc)
                    continue
                await _run(db_path, store, kind, q, year, answer)
                done += 1
    finally:
        if own:
            await session.close()
    return done


async def warm_tmdb(db_path: str, every: float = 1800) -> None:
    """Background task (main.py): fills the cache, again every 30 minutes (the guide changes) or at
    once when the key is set. Never stops the server."""
    await asyncio.sleep(90)
    while True:
        WAKE.clear()
        try:
            n = await run_once(db_path)
            if n:
                logger.info("tmdb cache: %d new answers", n)
            await warm_series_posters(db_path)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("tmdb warm-up failed")
        try:
            await asyncio.wait_for(WAKE.wait(), timeout=every)
        except asyncio.TimeoutError:
            pass


async def warm_series_posters(db_path: str) -> None:
    """The covers of the American series into the picture cache (two at a time)."""
    from .app_api import _img_sig, _img_cached, _run, fetch_img
    from . import today

    def urls(db):
        tv = bulk(db, "tv")
        out = []
        for (title, year) in today.series_shows(db):
            show = tv.get((norm_title(title), year))
            if show and "US" in (show.get("origin_country") or []) and show.get("poster"):
                out.append(show["poster"])
        return sorted(set(out))
    todo_ = [(s, u) for s, u in ((_img_sig(db_path, u), u) for u in await _run(db_path, urls)) if not _img_cached(s)]

    async def worker():
        while todo_:
            sig, u = todo_.pop()
            await fetch_img(sig, u)
    await asyncio.gather(worker(), worker())
