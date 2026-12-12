"""More features for the apps (docs/MORE-FEATURES.md): film details & trailers (TMDB), subtitles
(OpenSubtitles), one search over everything, reminders, cast between devices and the radio song history.

All of it is asked for by an app; nothing here polls in the background. Tables are created with the
App API's schema (init_schema), the cast commands live in memory only.
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import sqlite3
import time
from pathlib import Path

import aiohttp
from aiohttp import web

from . import radio as radio_mod
from . import tmdb
from .tmdb import fold, norm_title

logger = logging.getLogger("tvproxy.more")

SCHEMA = """
CREATE TABLE IF NOT EXISTS app_reminders (
    viewer_id   INTEGER NOT NULL,
    program_id  INTEGER NOT NULL,
    channel_id  INTEGER NOT NULL,
    channel     TEXT NOT NULL DEFAULT '',
    title       TEXT NOT NULL DEFAULT '',
    start_at    REAL NOT NULL,
    end_at      REAL NOT NULL,
    created_at  REAL NOT NULL,
    PRIMARY KEY (viewer_id, program_id)
);
CREATE TABLE IF NOT EXISTS radio_history (
    station_id  INTEGER NOT NULL,
    title       TEXT NOT NULL,
    at          REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS radio_history_station ON radio_history (station_id, at);
CREATE TABLE IF NOT EXISTS subtitle_lists (
    query       TEXT PRIMARY KEY,
    items_json  TEXT NOT NULL,
    fetched_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS subtitle_files (
    file_id     TEXT PRIMARY KEY,
    lang        TEXT NOT NULL DEFAULT '',
    path        TEXT NOT NULL DEFAULT '',
    last_used   REAL NOT NULL
);
"""


def init_schema(db) -> None:
    db.executescript(SCHEMA)
    cols = {r[1] for r in db.execute("PRAGMA table_info(subtitle_files)")}
    if "query" not in cols:          # which title a file belongs to ("movie:<tmdb>"): no film is fetched twice
        db.execute("ALTER TABLE subtitle_files ADD COLUMN query TEXT NOT NULL DEFAULT ''")
        db.execute("CREATE INDEX IF NOT EXISTS subtitle_files_query ON subtitle_files (query, lang)")
        db.commit()


def _api():
    from . import app_api
    return app_api


def _setting(db, key: str) -> str:
    try:
        row = db.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
    except sqlite3.OperationalError:
        return ""
    return (row[0] if row else "") or ""


# =================================================================================================
# which film / show is meant: the TMDB id
# =================================================================================================

def _vod_row(db, vod: int, allowed: list[int]) -> dict | None:
    if allowed and vod not in allowed:
        return None
    r = db.execute("SELECT id, display_name, upstream_path, enabled FROM channels WHERE id=?", (vod,)).fetchone()
    if not r or not r["enabled"] or ("/movie/" not in r["upstream_path"] and "/series/" not in r["upstream_path"]):
        return None
    return dict(r)


def _show_by_id(db, show: str, allowed: list[int]) -> dict | None:
    from . import today
    for show_data in today.group_shows(today.episode_rows(db, allowed or None)).values():
        if today.show_id(show_data["title"], show_data["year"]) == show:
            return show_data
    return None


async def _find_movie(client: tmdb.Client, title: str, year: str) -> dict | None:
    params = {"query": title, "include_adult": "false"}
    results = ((await client.get("/search/movie", **params, **({"year": year} if year else {}))) or {}).get("results") or []
    if not results and year:
        results = ((await client.get("/search/movie", **params)) or {}).get("results") or []
    hit = tmdb.pick(results, title, year, ("title", "original_title"), "release_date")
    return tmdb.movie_json(hit) if hit else None


class Target:
    """What the app asked about: a film (TMDB movie) or a show / an episode (TMDB tv)."""

    def __init__(self, kind: str, title: str, year: str, season: int | None = None, episode: int | None = None):
        self.kind, self.title, self.year, self.season, self.episode = kind, title, year, season, episode
        self.tmdb_id: int | None = None


def _target(db, request: web.Request) -> Target | None:
    from . import today
    api = _api()
    allowed = api._allowed_ids(request["viewer"])
    q = request.query
    if q.get("vod"):
        r = _vod_row(db, api._int(q.get("vod"), 0), allowed)
        if not r:
            return None
        if "/series/" in r["upstream_path"]:
            p = today.parse_episode(r["display_name"])
            return Target("tv", p[0], p[1], p[2], p[3]) if p else None
        title, year = api.vod_title(r["display_name"])
        return Target("movie", title, year)
    if q.get("show"):
        s = _show_by_id(db, q["show"], allowed)
        return Target("tv", s["title"], s["year"]) if s else None
    return None


async def _home_film_target(film: str) -> Target | None:
    from . import today
    films = await today._home_films() or {}
    f = films.get(film)
    return Target("movie", f["title"], str(f.get("year") or "")) if f and f.get("title") else None


async def resolve(request: web.Request, session: aiohttp.ClientSession | None) -> tuple[Target | None, str]:
    """(target with its tmdb_id, tmdb key); tmdb_id stays None when TMDB does not know it (or no key)."""
    api = _api()
    db_path = api._db_path(request)
    if request.query.get("film"):
        target = await _home_film_target(request.query["film"])
    else:
        target = await api._run(db_path, _target, request)
    key = await api._run(db_path, tmdb.tmdb_key)
    if not target:
        return None, key
    kind = "tv" if target.kind == "tv" else "movie_y"
    q = norm_title(target.title)
    got = await api._run(db_path, tmdb.cached, kind, q, target.year)
    if got is tmdb._MISSING and kind == "movie_y" and not target.year:
        known = await api._run(db_path, tmdb.known, "movie", q, "")          # tonight's films cache
        got = known if known else got
    if got is tmdb._MISSING and key and session is not None:
        client = tmdb.Client(key, session)
        try:
            got = await (tmdb.lookup_tv(client, target.title, target.year) if kind == "tv"
                         else _find_movie(client, target.title, target.year))
            await api._run(db_path, tmdb.store, kind, q, target.year, got)
        except tmdb.KeyRefused:
            got = None
        except (aiohttp.ClientError, asyncio.TimeoutError) as exc:
            logger.info("TMDB lookup %r failed: %s", target.title, exc)
            got = None
    if isinstance(got, dict) and got.get("id"):
        target.tmdb_id = int(got["id"])
    return target, key


# =================================================================================================
# 1. details & trailer
# =================================================================================================

PROFILE_IMAGES = "https://image.tmdb.org/t/p/w185"
_LANG_RANK = {"en": 0, "nl": 1, "tr": 2}


def pick_trailer(videos: list[dict]) -> dict | None:
    """The first YouTube trailer: official ones first, then by language (en, nl, tr, others)."""
    tr = [v for v in videos if (v.get("site") or "").lower() == "youtube" and v.get("type") == "Trailer" and v.get("key")]
    if not tr:
        return None
    tr.sort(key=lambda v: (not v.get("official"), _LANG_RANK.get(v.get("iso_639_1") or "", 3)))
    v = tr[0]
    return {"youtube": v["key"], "url": f"https://www.youtube.com/watch?v={v['key']}", "name": v.get("name") or "Trailer"}


def details_json(data: dict, kind: str) -> dict:
    """TMDB movie/{id} or tv/{id} (with credits, videos) -> the cached details (photos as TMDB urls)."""
    credits = data.get("credits") or {}
    if kind == "movie":
        title, date = data.get("title") or "", data.get("release_date")
        runtime = data.get("runtime") or None
        director = next((c.get("name") for c in credits.get("crew") or [] if c.get("job") == "Director"), "")
    else:
        title, date = data.get("name") or "", data.get("first_air_date")
        rt = data.get("episode_run_time") or []
        runtime = rt[0] if rt else None
        director = ", ".join(c.get("name") or "" for c in (data.get("created_by") or [])[:2])
    cast = [{"name": c.get("name") or "", "character": c.get("character") or "",
             "photo": PROFILE_IMAGES + c["profile_path"] if c.get("profile_path") else ""}
            for c in (credits.get("cast") or [])[:10]]
    return {"tmdb_id": data.get("id"), "kind": kind, "title": title, "year": (date or "")[:4],
            "overview": data.get("overview") or "", "rating": round(float(data.get("vote_average") or 0), 1),
            "runtime_min": runtime, "genres": [g.get("name") for g in data.get("genres") or [] if g.get("name")],
            "director": director or "", "cast": cast,
            "trailer": pick_trailer((data.get("videos") or {}).get("results") or []),
            "poster": tmdb.TMDB_IMAGES + data["poster_path"] if data.get("poster_path") else ""}


async def app_details(request: web.Request) -> web.Response:
    api = _api()
    db_path = api._db_path(request)
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as session:
        target, key = await resolve(request, session)
        if not target or not target.tmdb_id:
            return api._error("NOT_FOUND", "No details known for this title", 404)
        ckind = f"details_{target.kind}"
        got = await api._run(db_path, tmdb.cached, ckind, str(target.tmdb_id), "")
        if got is tmdb._MISSING or not await api._run(db_path, tmdb.fresh, ckind, str(target.tmdb_id), ""):
            if key:
                client = tmdb.Client(key, session)
                try:
                    data = await client.get(f"/{target.kind}/{target.tmdb_id}", append_to_response="credits,videos",
                                            include_video_language="en,nl,tr,null")
                    fresh_answer = details_json(data, target.kind) if data else None
                    await api._run(db_path, tmdb.store, ckind, str(target.tmdb_id), "", fresh_answer)
                    got = fresh_answer
                except (tmdb.KeyRefused, aiohttp.ClientError, asyncio.TimeoutError) as exc:
                    logger.info("TMDB details %s failed: %s", target.tmdb_id, exc)
            if got is tmdb._MISSING:
                got = None
    if not got:
        return api._error("NOT_FOUND", "No details known for this title", 404)
    public = await api._public_url(request)
    img = lambda u: api._img_url(public, db_path, u) if u else ""     # noqa: E731
    subs_key = await api._run(db_path, _setting, "opensubtitles_key")
    out = dict(got)
    out["poster"] = img(out.get("poster") or "")
    out["cast"] = [dict(c, photo=img(c.get("photo") or "")) for c in out.get("cast") or []]
    out["subtitles"] = bool(subs_key)
    return web.json_response(out)


# =================================================================================================
# 2. subtitles (OpenSubtitles REST API v1)
# =================================================================================================

OPENSUBTITLES_API = "https://api.opensubtitles.com/api/v1"       # tests point this at a local server
USER_AGENT = "BerrieTV v1.0"
LANGS = ("nl", "en", "tr")
LANG_NAMES = {"nl": "Nederlands", "en": "English", "tr": "Türkçe"}
PER_LANG = 3
LIST_TTL = 7 * 86400
TOKEN_TTL = 20 * 3600                   # an OpenSubtitles login lasts 24 h; log in again a bit before that


def _subs_dir() -> Path:
    return Path(os.environ.get("TVPROXY_SUBTITLES_DIR", "/var/lib/tv-proxy/subtitles"))


def _os_headers(key: str) -> dict:
    return {"Api-Key": key, "User-Agent": USER_AGENT, "Accept": "application/json"}


# Downloads: with only the key OpenSubtitles allows ~5 a day; signed in with the account (opensubtitles_user /
# opensubtitles_password in the settings) ~20, VIP ~1000. The login (a token + the server to use) is kept in memory.
# Once the day's downloads are used up the server is not asked again until the reset it gave (already stored files
# keep working: they are kept forever).
_OS = {"token": "", "base": "", "at": 0.0, "who": "", "remaining": None, "reset": "", "blocked_until": 0.0,
       "login_error": ""}


def _reset_epoch(text: str) -> float:
    """OpenSubtitles' reset_time_utc ("2026-12-03T00:00:00.000Z") as a time; 0 when it cannot be read."""
    import datetime as _dt
    try:
        return _dt.datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp()
    except (ValueError, AttributeError):
        return 0.0


async def _os_login(session, key: str, user: str, password: str) -> tuple[str, dict]:
    """(download server, headers): signed in when an account is set and the login works, else with the key only."""
    headers = _os_headers(key)
    if not (user and password):
        return OPENSUBTITLES_API, headers
    who = f"{user}\0{password}\0{key}"
    if _OS["token"] and _OS["who"] == who and time.time() - _OS["at"] < TOKEN_TTL:
        return _OS["base"], {**headers, "Authorization": f"Bearer {_OS['token']}"}
    try:
        async with session.post(f"{OPENSUBTITLES_API}/login", json={"username": user, "password": password},
                                headers={**headers, "Content-Type": "application/json"}) as r:
            data = await r.json(content_type=None)
            if r.status != 200 or not data.get("token"):
                _OS.update(token="", login_error=str(data.get("message") or f"answered {r.status}")[:200])
                logger.warning("OpenSubtitles login failed: %s", _OS["login_error"])
                return OPENSUBTITLES_API, headers
    except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
        logger.info("OpenSubtitles login failed: %s", exc)
        return OPENSUBTITLES_API, headers
    host = str(data.get("base_url") or "").strip().rstrip("/")
    base = OPENSUBTITLES_API
    if host and OPENSUBTITLES_API.startswith("https://api.opensubtitles.com"):   # (a VIP account gets its own server)
        base = (host if host.startswith("http") else f"https://{host}") + ("" if host.endswith("/api/v1") else "/api/v1")
    _OS.update(token=data["token"], base=base, at=time.time(), who=who, login_error="")
    allowed = ((data.get("user") or {}).get("allowed_downloads"))
    logger.info("OpenSubtitles: signed in as %s (%s downloads a day)", user, allowed)
    return base, {**headers, "Authorization": f"Bearer {data['token']}"}


def subtitle_status() -> dict:
    """For the website: signed in?, downloads left today, when they reset, the last login problem."""
    return {"signed_in": bool(_OS["token"]), "remaining": _OS["remaining"], "reset": _OS["reset"],
            "login_error": _OS["login_error"], "blocked": _OS["blocked_until"] > time.time()}


def subtitle_items(data: dict) -> list[dict]:
    """OpenSubtitles /subtitles answer -> the best PER_LANG per language (by downloads), nl, en, tr."""
    by: dict[str, list] = {lang: [] for lang in LANGS}
    seen = set()
    for row in (data or {}).get("data") or []:
        a = row.get("attributes") or {}
        lang = (a.get("language") or "").lower()
        files = a.get("files") or []
        if lang not in by or not files or not files[0].get("file_id"):
            continue
        fid = str(files[0]["file_id"])
        if fid in seen:
            continue
        seen.add(fid)
        by[lang].append({"id": fid, "lang": lang, "name": LANG_NAMES[lang],
                         "release": a.get("release") or files[0].get("file_name") or "",
                         "downloads": int(a.get("download_count") or 0)})
    out = []
    for lang in LANGS:
        out += sorted(by[lang], key=lambda x: -x["downloads"])[:PER_LANG]
    return out


def _cached_list(db, query: str):
    row = db.execute("SELECT items_json, fetched_at FROM subtitle_lists WHERE query=?", (query,)).fetchone()
    if row and time.time() - row[1] < LIST_TTL:
        return json.loads(row[0])
    return None


def _store_list(db, query: str, items: list[dict]) -> None:
    now = time.time()
    db.execute("INSERT OR REPLACE INTO subtitle_lists (query, items_json, fetched_at) VALUES (?,?,?)",
               (query, json.dumps(items), now))
    for it in items:
        db.execute("INSERT OR IGNORE INTO subtitle_files (file_id, lang, path, last_used, query) VALUES (?,?,?,?,?)",
                   (it["id"], it["lang"], "", now, query))
        db.execute("UPDATE subtitle_files SET query=? WHERE file_id=? AND query=''", (query, it["id"]))
    db.commit()


async def find_subtitles(db_path: str, session, key: str, query: str, params: dict) -> list[dict] | None:
    """The subtitle list for a title (`query` "movie:<tmdb>" / "ep:<tmdb>:<s>:<e>"; kept LIST_TTL), None when
    OpenSubtitles does not answer. A search costs no download."""
    api = _api()
    items = await api._run(db_path, _cached_list, query)
    if items is not None:
        return items
    params = dict(params, languages=",".join(sorted(LANGS)))
    try:
        async with session.get(f"{OPENSUBTITLES_API}/subtitles", params=params, headers=_os_headers(key)) as r:
            if r.status != 200:
                logger.info("OpenSubtitles search answered %s", r.status)
                return None
            data = await r.json(content_type=None)
    except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
        logger.info("OpenSubtitles search failed: %s", exc)
        return None
    items = subtitle_items(data)
    await api._run(db_path, _store_list, query, items)
    return items


async def app_subtitles(request: web.Request) -> web.Response:
    api = _api()
    db_path = api._db_path(request)
    key = await api._run(db_path, _setting, "opensubtitles_key")
    if not key:
        return web.json_response({"available": False, "reason": "NO_KEY", "items": []})
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as session:
        target, _ = await resolve(request, session)
        if not target or not target.tmdb_id:
            return web.json_response({"available": True, "reason": "NOT_FOUND", "items": []})
        if target.kind == "tv":
            if target.season is None:
                return web.json_response({"available": True, "reason": "NOT_FOUND", "items": []})
            query = f"ep:{target.tmdb_id}:{target.season}:{target.episode}"
            params = {"parent_tmdb_id": str(target.tmdb_id), "season_number": str(target.season),
                      "episode_number": str(target.episode)}
        else:
            query = f"movie:{target.tmdb_id}"
            params = {"tmdb_id": str(target.tmdb_id)}
        items = await find_subtitles(db_path, session, key, query, params)
        if items is None:
            return web.json_response({"available": True, "reason": "UPSTREAM", "items": []})
    return web.json_response({"available": True, "items": items})


_TIME = re.compile(r"(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})")


def srt_to_vtt(text: str) -> str:
    """SRT -> WebVTT: the header, '.' in the times, no cue numbers, no {\\an8}-style tags."""
    text = text.lstrip("﻿").replace("\r\n", "\n").replace("\r", "\n")
    out = ["WEBVTT", ""]
    for block in re.split(r"\n\s*\n", text.strip()):
        lines = [ln for ln in block.split("\n")]
        if lines and lines[0].strip().isdigit() and len(lines) > 1 and "-->" in lines[1]:
            lines = lines[1:]
        if not lines or "-->" not in lines[0]:
            continue
        timing = _TIME.sub(lambda m: f"{int(m.group(1)):02d}:{m.group(2)}:{m.group(3)}.{m.group(4).ljust(3, '0')}",
                           lines[0].strip())
        body = [re.sub(r"\{\\[^}]*\}", "", ln) for ln in lines[1:]]
        body = [ln.replace("-->", "->") for ln in body if ln.strip()]
        if body:
            out += [timing] + body + [""]
    return "\n".join(out) + "\n"


def decode_subtitle(raw: bytes, lang: str) -> str:
    for enc in ("utf-8-sig",):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            pass
    return raw.decode("cp1254" if lang == "tr" else "cp1252", "replace")


def have_langs(db, query: str) -> set[str]:
    """The languages this title already has a stored subtitle in."""
    return {r[0] for r in db.execute("SELECT DISTINCT lang FROM subtitle_files WHERE query=? AND path != ''", (query,))}


def _file_row(db, fid: str):
    r = db.execute("SELECT file_id, lang, path FROM subtitle_files WHERE file_id=?", (fid,)).fetchone()
    return dict(r) if r else None


def _touch(db, fid: str, path: str | None = None) -> None:
    """Mark the file used (and where it is). Files are kept forever: a few MB a year, and no download is spent twice."""
    now = time.time()
    if path is None:
        db.execute("UPDATE subtitle_files SET last_used=? WHERE file_id=?", (now, fid))
    else:
        db.execute("UPDATE subtitle_files SET last_used=?, path=? WHERE file_id=?", (now, path, fid))
    db.commit()


_DOWNLOAD_LOCK = asyncio.Lock()


def stored_path(row: dict | None) -> str:
    return row["path"] if row and row["path"] and Path(row["path"]).is_file() else ""


async def fetch_file(db_path: str, fid: str, row: dict) -> tuple[Path | None, tuple | None]:
    """The subtitle file on this server, downloaded from OpenSubtitles the first time (one of the day's downloads):
    (path, None), or (None, (code, message, http status)). Kept forever."""
    api = _api()
    folder = _subs_dir()
    target = folder / f"{fid}.vtt"
    async with _DOWNLOAD_LOCK:
        row = await api._run(db_path, _file_row, fid) or row          # (another request may just have fetched it)
        if not stored_path(row):
            key = await api._run(db_path, _setting, "opensubtitles_key")
            if not key:
                return None, ("NOT_FOUND", "Subtitles are not set up on this server", 404)
            if _OS["blocked_until"] > time.time():
                return None, ("SUBTITLE_LIMIT", "The daily subtitle limit has been reached; try again later"
                                  + (f" (after {_OS['reset']})" if _OS["reset"] else ""), 503)
            user = await api._run(db_path, _setting, "opensubtitles_user")
            password = await api._run(db_path, _setting, "opensubtitles_password")
            try:
                async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=30)) as s:
                    link = None
                    for attempt in (1, 2):
                        base, headers = await _os_login(s, key, user, password)
                        async with s.post(f"{base}/download", json={"file_id": int(fid)},
                                          headers={**headers, "Content-Type": "application/json"}) as r:
                            if r.status == 401 and "Authorization" in headers and attempt == 1:
                                _OS["token"] = ""                # the login ran out: sign in again, once
                                continue
                            try:
                                answer = await r.json(content_type=None)
                            except (ValueError, aiohttp.ClientError):
                                answer = {}
                            if not isinstance(answer, dict):
                                answer = {}
                            if "remaining" in answer:
                                _OS["remaining"] = answer.get("remaining")
                            if answer.get("reset_time_utc"):
                                _OS["reset"] = answer["reset_time_utc"]
                            if r.status in (406, 429):
                                until = _reset_epoch(answer.get("reset_time_utc") or "")
                                _OS["blocked_until"] = until if until > time.time() else time.time() + 3600
                                _OS["remaining"] = 0
                                msg = answer.get("message") or "The daily subtitle limit has been reached; try again tomorrow"
                                return None, ("SUBTITLE_LIMIT", msg, 503)
                            if r.status != 200:
                                return None, ("UPSTREAM", f"OpenSubtitles answered {r.status}", 502)
                            link = answer.get("link")
                        break
                    if not link:
                        return None, ("UPSTREAM", "OpenSubtitles gave no download link", 502)
                    async with s.get(link, headers={"User-Agent": USER_AGENT}) as r:
                        if r.status != 200:
                            return None, ("UPSTREAM", f"The subtitle download answered {r.status}", 502)
                        raw = await r.content.read(5 * 1024 * 1024)
            except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
                return None, ("UPSTREAM", f"OpenSubtitles does not answer ({exc})", 502)
            vtt = srt_to_vtt(decode_subtitle(raw, row["lang"]))
            folder.mkdir(parents=True, exist_ok=True)
            tmp = target.with_suffix(".tmp")
            tmp.write_text(vtt, encoding="utf-8")
            tmp.replace(target)
            await api._run(db_path, _touch, fid, str(target))
        else:
            await api._run(db_path, _touch, fid)
    return target, None


async def app_subtitle_file(request: web.Request) -> web.StreamResponse:
    api = _api()
    m = re.fullmatch(r"(\d{1,12})\.vtt", request.match_info["name"])
    if not m:
        return api._error("NOT_FOUND", "Unknown subtitle", 404)
    fid = m.group(1)
    db_path = api._db_path(request)
    row = await api._run(db_path, _file_row, fid)
    if not row:
        return api._error("NOT_FOUND", "Unknown subtitle (ask /subtitles first)", 404)
    target, err = await fetch_file(db_path, fid, row)
    if err:
        return api._error(*err)
    return web.FileResponse(target, headers={"Content-Type": "text/vtt; charset=utf-8",
                                             "Cache-Control": "private, max-age=86400"})


# =================================================================================================
# 3. search everything + reminders
# =================================================================================================

SEARCH_MAX = 20
_FOLDABLE = set("aeiouycsgnzrl")      # letters that may carry an accent in a title: any char in the SQL pre-filter


def words_of(q: str) -> list[str]:
    return [w for w in re.split(r"[^\w]+", fold(q)) if w]


def matches(text: str, words: list[str]) -> bool:
    t = " " + " ".join(re.split(r"[^\w]+", fold(text))) + " "
    return all(" " + w in t for w in words)          # each word: the start of a word, any order


def _like(word: str) -> str:
    """A cheap SQL pre-filter for a folded word: a LIKE pattern in which every letter that could be
    written with an accent ('c' for 'ç', 'i' for 'İ') matches any one character."""
    return "%" + "".join("_" if ch in _FOLDABLE or not ch.isascii() else ch for ch in word) + "%"


def _search_db(db, viewer_id: int, allowed: list[int], q: str, now: float, img_fn) -> dict:
    from . import today
    from .recorder import _base_name, _quality_rank
    api = _api()
    words = words_of(q)
    out = {"channels": [], "programmes": [], "films": [], "series": [], "radio": []}
    if not words:
        return out
    # channels: once per channel (the best quality)
    chans = today._viewer_channels(db, allowed)
    best: dict[str, tuple] = {}
    for cid, c in chans.items():
        if matches(c["display_name"], words):
            k = _base_name(c["display_name"])
            rank = _quality_rank(c["display_name"])
            rank = 0.5 if rank == 0 else rank                 # 4K only when there is nothing else
            if k not in best or rank < best[k][0] or (rank == best[k][0] and cid < best[k][1]):
                best[k] = (rank, cid, c["display_name"])
    out["channels"] = [{"channel_id": cid, "name": name} for _, cid, name in sorted(best.values(), key=lambda x: x[1])][:SEARCH_MAX]
    # programmes: now -> 7 days, title only
    where = ["p.end_at > ?", "p.start_at < ?"] + ["p.title LIKE ?"] * len(words)
    params: list = [now, now + api.MAX_GUIDE_SPAN] + [_like(w) for w in words]
    if allowed:
        where.append("p.channel_id IN (SELECT value FROM json_each(?))")
        params.append(json.dumps(allowed))
    try:
        rows = db.execute("SELECT p.id, p.channel_id, p.start_at, p.end_at, p.title, p.description FROM epg_programs p "
                          "WHERE " + " AND ".join(where) + " ORDER BY p.start_at LIMIT 3000", params).fetchall()
    except sqlite3.OperationalError:
        rows = []
    recs = today._recordings(db, viewer_id, now - 86400)
    reminded = {r[0] for r in db.execute("SELECT program_id FROM app_reminders WHERE viewer_id=?", (viewer_id,))}
    seen = set()
    for r in rows:
        r = dict(r)
        if r["channel_id"] not in chans or not matches(r["title"], words):
            continue
        k = (_base_name(chans[r["channel_id"]]["display_name"]), int(r["start_at"]), fold(r["title"]))
        if k in seen:
            continue                                       # the same programme on the HD / FHD variant
        seen.add(k)
        item = api._programme_json(r)
        item["channel"] = chans[r["channel_id"]]["display_name"]
        item["recording"] = today.recording_for(recs, [r["channel_id"]], r["start_at"], r["end_at"])
        item["reminder"] = r["id"] in reminded
        out["programmes"].append(item)
        if len(out["programmes"]) >= SEARCH_MAX:
            break
    # provider films
    for f in api.provider_films(db, allowed, {}, img_fn):
        if matches(f["title"] + " " + (f["year"] or ""), words):
            out["films"].append({"id": f["id"], "vod": f["vod"], "title": f["title"], "year": f["year"], "poster": f["poster"]})
    # series
    for s in today.build_series(db, allowed, {}, img_fn):
        if matches(s["title"] + " " + (s["year"] or ""), words):
            out["series"].append({"id": s["id"], "title": s["title"], "year": s["year"], "poster": s["poster"]})
            if len(out["series"]) >= SEARCH_MAX:
                break
    # radio
    try:
        stations = radio_mod.stations(db)
    except sqlite3.OperationalError:
        stations = []
    for st in stations:
        if matches(st["name"], words):
            out["radio"].append({"id": st["id"], "name": st["name"], "logo_url": st.get("logo_url") or "",
                                 "logo_v": radio_mod.logo_version(st)})
            if len(out["radio"]) >= SEARCH_MAX:
                break
    return out


async def app_search(request: web.Request) -> web.Response:
    from . import today
    api = _api()
    q = request.query.get("q", "").strip()
    if len(q) < 2:
        return api._error("VALIDATION_ERROR", "q must have at least 2 characters", 422)
    public = await api._public_url(request)
    db_path = api._db_path(request)
    img_fn = lambda u: api._img_url(public, db_path, u)      # noqa: E731
    out = await api._run(db_path, _search_db, request["viewer"]["id"], api._allowed_ids(request["viewer"]), q,
                         time.time(), img_fn)
    for st in out["radio"]:
        logo_url, v = st.pop("logo_url"), st.pop("logo_v")
        st["logo"] = f"{public}/api/app/v1/radio/{st['id']}/logo?v={v}" if logo_url else ""
    # home films (the home server's list, from its cache)
    home = await today._home_films() or {}
    words = words_of(q)
    home_hits = [{"id": fid, "vod": None, "title": f["title"], "year": str(f.get("year") or ""), "poster": f.get("poster") or ""}
                 for fid, f in home.items() if fid and matches(f["title"] + " " + str(f.get("year") or ""), words)]
    films = home_hits + out["films"]
    films.sort(key=lambda f: (norm_title(f["title"]), f["year"]))
    out["films"] = films[:SEARCH_MAX]
    return web.json_response(out)


def _reminder_json(r) -> dict:
    return {"program_id": r["program_id"], "channel_id": r["channel_id"], "channel": r["channel"],
            "title": r["title"], "start": r["start_at"], "end": r["end_at"]}


async def app_reminders(request: web.Request) -> web.Response:
    api = _api()
    viewer = request["viewer"]["id"]

    def q(db):
        now = time.time()
        db.execute("DELETE FROM app_reminders WHERE start_at < ?", (now,))
        db.commit()
        return [_reminder_json(r) for r in db.execute(
            "SELECT * FROM app_reminders WHERE viewer_id=? ORDER BY start_at", (viewer,))]
    return web.json_response({"items": await api._run(api._db_path(request), q)})


async def app_reminder_add(request: web.Request) -> web.Response:
    api = _api()
    try:
        pid = int((await request.json())["program_id"])
    except (ValueError, KeyError, TypeError):
        return api._error("VALIDATION_ERROR", "program_id is required", 422)
    viewer = request["viewer"]
    allowed = api._allowed_ids(viewer)

    def add(db):
        try:
            p = db.execute("SELECT p.id, p.channel_id, p.start_at, p.end_at, p.title, c.display_name FROM epg_programs p "
                           "LEFT JOIN channels c ON c.id=p.channel_id WHERE p.id=?", (pid,)).fetchone()
        except sqlite3.OperationalError:
            p = None
        if not p or (allowed and p["channel_id"] not in allowed):
            return None
        if p["start_at"] < time.time():
            return "PAST"
        db.execute("INSERT OR REPLACE INTO app_reminders (viewer_id, program_id, channel_id, channel, title, start_at, "
                   "end_at, created_at) VALUES (?,?,?,?,?,?,?,?)",
                   (viewer["id"], pid, p["channel_id"], p["display_name"] or "", p["title"] or "", p["start_at"],
                    p["end_at"], time.time()))
        db.commit()
        return _reminder_json(db.execute("SELECT * FROM app_reminders WHERE viewer_id=? AND program_id=?",
                                         (viewer["id"], pid)).fetchone())
    got = await api._run(api._db_path(request), add)
    if got is None:
        return api._error("NOT_FOUND", "Unknown programme", 404)
    if got == "PAST":
        return api._error("VALIDATION_ERROR", "This programme has already started", 422)
    return web.json_response({"item": got}, status=201)


async def app_reminder_delete(request: web.Request) -> web.Response:
    api = _api()
    pid = api._int(request.match_info["id"], 0)
    viewer = request["viewer"]["id"]
    await api._run(api._db_path(request), lambda db: (db.execute(
        "DELETE FROM app_reminders WHERE viewer_id=? AND program_id=?", (viewer, pid)), db.commit()))
    return web.Response(status=204)


# =================================================================================================
# 4. cast: devices say hello, commands wait in memory
# =================================================================================================

SEEN_WINDOW = 180
CAST_TTL = 60
KINDS = ("webos", "androidtv", "phone", "desktop")
ITEM_KINDS = {"live": ("channel_id",), "film": ("film_id",), "provider": ("vod",), "episode": ("vod",),
              "recording": ("recording_id",), "radio": ("station_id",)}

_DEVICES: dict[tuple[int, str], dict] = {}       # (account id, device_id) -> hello
_CAST: dict[tuple[int, str], dict] = {}          # (account id, device_id) -> waiting command


def _prune(now: float) -> None:
    for k in [k for k, d in _DEVICES.items() if now - d["seen_at"] > SEEN_WINDOW]:
        _DEVICES.pop(k, None)
    for k in [k for k, c in _CAST.items() if now - c["at"] > CAST_TTL]:
        _CAST.pop(k, None)


def _device_id(value) -> str:
    v = str(value or "").strip()
    return v if re.fullmatch(r"[\w.:-]{4,80}", v) else ""


async def app_hello(request: web.Request) -> web.Response:
    api = _api()
    try:
        data = await request.json()
    except ValueError:
        return api._error("INVALID_JSON", "Request body must be JSON", 400)
    did = _device_id(data.get("device_id"))
    if not did:
        return api._error("VALIDATION_ERROR", "device_id is required", 422)
    now = time.time()
    _prune(now)
    kind = str(data.get("kind") or "")
    _DEVICES[(request["account"]["id"], did)] = {
        "device_id": did, "name": str(data.get("name") or request["device"].get("name") or "Device")[:60],
        "kind": kind if kind in KINDS else "other", "can_play": bool(data.get("can_play", True)),
        "seen_at": now, "playing": str(data.get("playing") or "")[:120]}
    return web.json_response({"ok": True})


async def cast_devices(request: web.Request) -> web.Response:
    """The devices of this account seen in the last 3 minutes (without the asking one: ?self=)."""
    now = time.time()
    _prune(now)
    account, me = request["account"]["id"], request.query.get("self", "")
    items = [{k: d[k] for k in ("device_id", "name", "kind", "seen_at", "playing")}
             for (acc, did), d in _DEVICES.items() if acc == account and did != me and d["can_play"]]
    items.sort(key=lambda d: d["name"].casefold())
    return web.json_response({"items": items})


async def app_cast(request: web.Request) -> web.Response:
    api = _api()
    try:
        data = await request.json()
    except ValueError:
        return api._error("INVALID_JSON", "Request body must be JSON", 400)
    did = _device_id(data.get("device_id"))
    item = data.get("item")
    if not did or not isinstance(item, dict) or item.get("kind") not in ITEM_KINDS:
        return api._error("VALIDATION_ERROR", "device_id and an item with a known kind are required", 422)
    clean = {"kind": item["kind"]}
    for k in ("channel_id", "film_id", "vod", "show_id", "recording_id", "station_id", "title"):
        if item.get(k) is not None:
            clean[k] = item[k]
    if any(clean.get(k) in (None, "") for k in ITEM_KINDS[item["kind"]]):
        return api._error("VALIDATION_ERROR", f"{'/'.join(ITEM_KINDS[item['kind']])} is required for {item['kind']}", 422)
    now = time.time()
    _prune(now)
    account = request["account"]["id"]
    if (account, did) not in _DEVICES:
        return api._error("NOT_FOUND", "That device is not open right now", 404)
    sender = _DEVICES.get((account, _device_id(data.get("from_device_id"))))
    _CAST[(account, did)] = {"item": clean, "position_s": max(0.0, api._float(data.get("position_s"), 0.0) or 0.0),
                             "from": (sender or {}).get("name") or request["device"].get("name") or "Another device",
                             "at": now}
    return web.json_response({"ok": True}, status=202)


async def app_cast_next(request: web.Request) -> web.Response:
    now = time.time()
    _prune(now)
    account, did = request["account"]["id"], _device_id(request.query.get("device_id"))
    d = _DEVICES.get((account, did))
    if d:
        d["seen_at"] = now
    c = _CAST.pop((account, did), None) if did else None
    if not c:
        return web.json_response({"item": None, "position_s": 0, "from": ""})
    return web.json_response({"item": c["item"], "position_s": c["position_s"], "from": c["from"]})


# =================================================================================================
# 7. radio song history
# =================================================================================================

HISTORY_KEEP = 50
HISTORY_SHOW = 30


def remember_song(db, station_id: int, title: str, at: float) -> bool:
    """Adds the title when it differs from the last one of that station (keeps HISTORY_KEEP)."""
    title = (title or "").strip()
    if not title:
        return False
    last = db.execute("SELECT title FROM radio_history WHERE station_id=? ORDER BY at DESC, rowid DESC LIMIT 1",
                      (station_id,)).fetchone()
    if last and last[0] == title:
        return False
    db.execute("INSERT INTO radio_history (station_id, title, at) VALUES (?,?,?)", (station_id, title, at))
    db.execute("DELETE FROM radio_history WHERE station_id=? AND rowid NOT IN (SELECT rowid FROM radio_history "
               "WHERE station_id=? ORDER BY at DESC, rowid DESC LIMIT ?)", (station_id, station_id, HISTORY_KEEP))
    db.commit()
    return True


def split_song(raw: str) -> tuple[str, str]:
    m = re.match(r"^(.+?)\s+-\s+(.+)$", raw or "")
    return (m.group(1).strip(), m.group(2).strip()) if m else ("", (raw or "").strip())


def history(db, station_id: int) -> list[dict]:
    out = []
    for r in db.execute("SELECT title, at FROM radio_history WHERE station_id=? ORDER BY at DESC, rowid DESC LIMIT ?",
                        (station_id, HISTORY_SHOW)):
        artist, song = split_song(r[0])
        out.append({"title": song, "artist": artist, "raw": r[0], "at": r[1]})
    return out


async def app_radio_history(request: web.Request) -> web.Response:
    api = _api()
    sid = api._int(request.match_info["id"], 0)
    db_path = api._db_path(request)
    st = await api._run(db_path, radio_mod.get, sid)
    if not st or not st["enabled"]:
        return api._error("NOT_FOUND", "Unknown station", 404)
    return web.json_response({"items": await api._run(db_path, history, sid)})


def routes(r) -> None:
    r.add_get("/details", app_details)
    r.add_get("/subtitles", app_subtitles)
    r.add_get("/subtitles/{name}", app_subtitle_file)
    r.add_get("/search", app_search)
    r.add_get("/reminders", app_reminders)
    r.add_post("/reminders", app_reminder_add)
    r.add_delete("/reminders/{id}", app_reminder_delete)
    r.add_post("/devices/hello", app_hello)
    r.add_get("/cast/devices", cast_devices)
    r.add_post("/cast", app_cast)
    r.add_get("/cast/next", app_cast_next)
    from . import remote                       # the phone as remote control (app/remote.py)
    remote.routes(r)
    r.add_get("/radio/{id}/history", app_radio_history)
