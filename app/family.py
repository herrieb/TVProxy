"""Family profiles: each person their own progress, follows, suggestions and favourites; a kids profile sees
only kids content, is locked with the parent PIN and can have a daily time limit.

A device sends "X-Profile: <id>" with each request (no header: the account itself, the main profile).
app_api's middleware calls apply(): for a kids profile the viewer's playlist is narrowed to kids content for that
request, so every list (channels, guide, films, series, Today, search) is filtered by the code that already
filters by playlist. Progress etc. are kept per person via app_api._who (-profile id).

Kids content:
  live    channels in a kids group (NL "Kinderen", UK "Kids", "Barn", ...) or of a kids brand (Nickelodeon, ...)
  films   in a kids/family group, unless TMDB's age rating is above the profile's age; other films only with a
          known TMDB age rating at or below it (ratings: the TMDB warm-up, kinds "cert" and "tv_cert")
  series  the Series list's shows with a known TMDB age rating at or below it

GET    /profiles                  {"items": [...], "pin_set"}  (id 0: the main profile)
GET    /theme                     {theme, themes}: the TV theme of whoever is watching (X-Profile, else the main profile)
PUT    /theme                     {theme}: choose it (no PIN: a kid may pick their own colours)
POST   /profiles                  {name, kind: adult|kid, max_age, minutes_per_day, lang, pin}
PUT    /profiles/<id>             the same fields (+ pin when one is set); id 0, the main profile: only {name, lang, pin}
DELETE /profiles/<id>?pin=        (pin when one is set)
PUT    /profiles/pin              {pin, old}  the parent PIN (4-8 digits)
POST   /profiles/pin-check        {pin}  -> {"ok": true} | 403 (5 wrong in 10 minutes: 429)
POST   /profiles/usage            {seconds}  (a kids profile watching) -> {"used_s", "limit_s", "left_s"}
POST   /profiles/<id>/extra       {pin, minutes}  more time today
"""
from __future__ import annotations

import datetime as dt
import hashlib
import hmac
import json
import os
import re
import sqlite3
import time

from aiohttp import web

from . import tmdb

SCHEMA = """
CREATE TABLE IF NOT EXISTS app_profiles (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id      INTEGER NOT NULL,
    name            TEXT NOT NULL,
    kind            TEXT NOT NULL DEFAULT 'adult',     -- adult | kid
    max_age         INTEGER NOT NULL DEFAULT 0,        -- kid: 6, 9, 12, ...
    minutes_per_day INTEGER NOT NULL DEFAULT 0,        -- kid: 0 = no limit
    favorites       TEXT NOT NULL DEFAULT '[]',
    created_at      REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS app_profile_usage (
    profile_id  INTEGER NOT NULL,
    day         TEXT NOT NULL,
    seconds     REAL NOT NULL DEFAULT 0,
    extra_s     REAL NOT NULL DEFAULT 0,
    PRIMARY KEY (profile_id, day)
);
CREATE TABLE IF NOT EXISTS app_main_profile (            -- the account itself as a profile: name and language
    account_id  INTEGER PRIMARY KEY,
    name        TEXT NOT NULL DEFAULT '',
    lang        TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS app_parent_pin (
    account_id  INTEGER PRIMARY KEY,
    salt        TEXT NOT NULL,
    pin_hash    TEXT NOT NULL
);
"""

AGES = (3, 6, 9, 12, 14, 16)
LANGS = ("en", "nl", "tr")                   # the TV app's languages (webos/app/js/i18n.js)
# The TV themes (webos/app/css/themes.css), per person; "" = the standard look ("berrie").
THEMES = ("berrie", "psv", "galatasaray", "noir", "aurora", "ocean", "sunset", "emerald", "velvet", "graphite")
MAX_PROFILES = 8
KIDS_GROUP = re.compile(r"\b(kids?|kinder(en)?|kinderfilms?|family|famil(ie|y)|barn|børn|lapset|enfants?|bambini|"
                        r"çocuk|cocuk|animation|animatie|tekenfilm)\b", re.I)
KIDS_BRAND = re.compile(r"cartoon ?network|cartoonito|boomerang|disney (channel|junior|jr)|\bnick(elodeon| ?jr| ?jnr|toons| hits)?\b|"
                        r"baby ?tv|jim ?jam|ketnet|\bzapp\b|npo zapp|pebble|minimax|duck ?tv|\bkika\b|toggo|cbeebies|\bcbbc\b|"
                        r"telekids|çocuk|cocuk|minika|yumurcak|sky kids|itvx kids|disney\+ barn", re.I)
_EVENT = re.compile(r"^\s*\[")            # "[DisneySE] (4/9) 02:00 Louisiana vs. ..." : a sports event entry
_WRONG: dict[int, list[float]] = {}       # account -> times of wrong PINs
WRONG_MAX, WRONG_WINDOW = 5, 600
_KIDS_CACHE: dict[tuple, tuple[float, list[int]]] = {}
KIDS_TTL = 600


def ensure(db) -> None:
    db.executescript(SCHEMA)
    cols = {r[1] for r in db.execute("PRAGMA table_info(app_profiles)")}
    if "lang" not in cols:
        db.execute("ALTER TABLE app_profiles ADD COLUMN lang TEXT NOT NULL DEFAULT ''")
    if "theme" not in cols:
        db.execute("ALTER TABLE app_profiles ADD COLUMN theme TEXT NOT NULL DEFAULT ''")
    if "theme" not in {r[1] for r in db.execute("PRAGMA table_info(app_main_profile)")}:
        db.execute("ALTER TABLE app_main_profile ADD COLUMN theme TEXT NOT NULL DEFAULT ''")


def today_key(now: float | None = None) -> str:
    from .today import local_now
    return local_now(now or time.time()).date().isoformat()


# ---- age ratings (TMDB) ------------------------------------------------------------------------------------------

_MOVIE_AGE = {"NL": {"AL": 0, "6": 6, "9": 9, "12": 12, "14": 14, "16": 16, "18": 18},
              "DE": {"0": 0, "6": 6, "12": 12, "16": 16, "18": 18},
              "US": {"G": 0, "PG": 8, "PG-13": 13, "R": 17, "NC-17": 18}}
_TV_AGE = {"NL": {"AL": 0, "6": 6, "9": 9, "12": 12, "14": 14, "16": 16, "18": 18},
           "US": {"TV-Y": 0, "TV-Y7": 7, "TV-G": 0, "TV-PG": 10, "TV-14": 14, "TV-MA": 17}}


def movie_age(release_dates: dict) -> int | None:
    """TMDB /movie/<id>/release_dates -> the age it is rated for (Dutch Kijkwijzer first, then German, American)."""
    by = {}
    for c in (release_dates or {}).get("results") or []:
        certs = [d.get("certification") for d in c.get("release_dates") or [] if d.get("certification")]
        if certs:
            by[c.get("iso_3166_1")] = certs
    for country in ("NL", "DE", "US"):
        for cert in by.get(country, []):
            age = _MOVIE_AGE[country].get(cert.strip().upper() if country == "US" else cert.strip().upper().replace("+", ""))
            if age is not None:
                return age
    return None


def tv_age(content_ratings: dict) -> int | None:
    by = {r.get("iso_3166_1"): (r.get("rating") or "").strip().upper() for r in (content_ratings or {}).get("results") or []}
    for country in ("NL", "US"):
        age = _TV_AGE[country].get(by.get(country, ""))
        if age is not None:
            return age
    return None


def todo_items(db, limit: int = 400) -> list[tuple]:
    """For the TMDB warm-up: the age ratings of the playlists' films (kids groups first) and of the series.
    At most `limit` a round (all films take a few rounds the first time; then kept 30 days)."""
    from . import today
    from .app_api import _IS_FILM, vod_title
    out = []
    shows = today.series_shows(db)
    for (title, year) in shows:
        show = tmdb.known(db, "tv", tmdb.norm_title(title), year)
        if show and "US" in (show.get("origin_country") or []) and not tmdb.fresh(db, "tv_cert", str(show["id"])):
            out.append(("tv_cert", str(show["id"]), ""))
    allowed = today.all_playlists(db)
    sql, params = today._in_playlist(db, f"SELECT display_name, description FROM channels WHERE enabled=1 AND {_IS_FILM}",
                                     allowed)
    rows = db.execute(sql, params).fetchall()
    rows.sort(key=lambda r: 0 if KIDS_GROUP.search(r[1] or "") else 1)
    seen = set()
    for r in rows:
        if len(out) >= limit:
            break
        title, year = vod_title(r[0])
        if not year or (tmdb.norm_title(title), year) in seen:
            continue
        seen.add((tmdb.norm_title(title), year))
        hit = tmdb.cached(db, "movie", tmdb.norm_title(title), year)
        if hit is tmdb._MISSING or (hit is None and not tmdb.fresh(db, "movie", tmdb.norm_title(title), year)):
            out.append(("movie", title, year))
        elif isinstance(hit, dict) and not tmdb.fresh(db, "cert", str(hit["id"])):
            out.append(("cert", str(hit["id"]), ""))
    return out


# ---- what a kids profile may see ---------------------------------------------------------------------------------

def kid_channel_ids(db, allowed: list[int], max_age: int) -> list[int]:
    """The ids in this playlist (allowed; [] = everything) a kids profile of max_age may see."""
    from . import today
    from .app_api import vod_title
    key = (tuple(allowed), max_age)
    hit = _KIDS_CACHE.get(key)
    if hit and time.time() - hit[0] < KIDS_TTL:
        return hit[1]
    sql, params = today._in_playlist(db, "SELECT id, display_name, description, upstream_path FROM channels WHERE enabled=1",
                                     allowed or None)
    certs = tmdb.bulk(db, "cert")
    movies = tmdb.bulk(db, "movie")
    tv_certs = tmdb.bulk(db, "tv_cert")
    tv = tmdb.bulk(db, "tv")
    ok: list[int] = []
    episodes = []
    for r in db.execute(sql, params):
        path, group, name = r["upstream_path"] or "", r["description"] or "", r["display_name"] or ""
        if "/series/" in path:
            episodes.append(dict(r))
        elif "/movie/" in path:
            title, year = vod_title(name)
            m = movies.get((tmdb.norm_title(title), year))
            age = (certs.get((str(m["id"]), "")) or {}).get("age") if isinstance(m, dict) else None
            if KIDS_GROUP.search(group):
                if age is None or age <= max_age:
                    ok.append(r["id"])
            elif age is not None and age <= max_age:
                ok.append(r["id"])
        elif not _EVENT.search(name) and (KIDS_GROUP.search(group) or KIDS_BRAND.search(name)):
            ok.append(r["id"])
    for key_, show in today.group_shows(episodes).items():
        info = tv.get(key_)
        if isinstance(info, dict):
            age = (tv_certs.get((str(info["id"]), "")) or {}).get("age")
            if age is not None and age <= max_age:
                ok.extend(row["id"] for row in show["episodes"].values())
    ok = sorted(set(ok)) or [-1]                  # never [] (that means "everything")
    if len(_KIDS_CACHE) > 20:
        _KIDS_CACHE.clear()
    _KIDS_CACHE[key] = (time.time(), ok)
    return ok


# ---- profiles and the PIN ----------------------------------------------------------------------------------------

def _profile(db, account_id: int, pid: int) -> dict | None:
    ensure(db)
    db.row_factory = sqlite3.Row
    r = db.execute("SELECT * FROM app_profiles WHERE id=? AND account_id=?", (pid, account_id)).fetchone()
    return dict(r) if r else None


def _hash(pin: str, salt: str) -> str:
    return hashlib.pbkdf2_hmac("sha256", pin.encode(), salt.encode(), 100_000).hex()


def pin_set(db, account_id: int) -> bool:
    ensure(db)
    return db.execute("SELECT 1 FROM app_parent_pin WHERE account_id=?", (account_id,)).fetchone() is not None


def pin_ok(db, account_id: int, pin: str) -> bool:
    ensure(db)
    row = db.execute("SELECT salt, pin_hash FROM app_parent_pin WHERE account_id=?", (account_id,)).fetchone()
    return row is None or hmac.compare_digest(_hash(str(pin or ""), row[0]), row[1])


def set_pin(db, account_id: int, pin: str) -> None:
    ensure(db)
    salt = os.urandom(16).hex()
    db.execute("INSERT OR REPLACE INTO app_parent_pin (account_id, salt, pin_hash) VALUES (?,?,?)",
               (account_id, salt, _hash(pin, salt)))
    db.commit()


def usage(db, pid: int, now: float | None = None) -> tuple[float, float]:
    """(seconds watched today, extra seconds given today)."""
    ensure(db)
    r = db.execute("SELECT seconds, extra_s FROM app_profile_usage WHERE profile_id=? AND day=?",
                   (pid, today_key(now))).fetchone()
    return (r[0], r[1]) if r else (0.0, 0.0)


def add_usage(db, pid: int, seconds: float, extra: float = 0.0, now: float | None = None) -> None:
    ensure(db)
    db.execute("INSERT INTO app_profile_usage (profile_id, day, seconds, extra_s) VALUES (?,?,?,?) "
               "ON CONFLICT(profile_id, day) DO UPDATE SET seconds=seconds+excluded.seconds, extra_s=extra_s+excluded.extra_s",
               (pid, today_key(now), seconds, extra))
    db.execute("DELETE FROM app_profile_usage WHERE day < ?", ((dt.date.today() - dt.timedelta(days=60)).isoformat(),))
    db.commit()


def time_json(p: dict, used: float, extra: float) -> dict:
    limit = p["minutes_per_day"] * 60 + extra if p["kind"] == "kid" and p["minutes_per_day"] else 0
    return {"used_s": round(used), "limit_s": round(limit), "left_s": round(max(0.0, limit - used)) if limit else None}


def profile_json(p: dict, used: float = 0.0, extra: float = 0.0) -> dict:
    return {"id": p["id"], "name": p["name"], "kind": p["kind"], "lang": p.get("lang") or "", "theme": p.get("theme") or "",
            "max_age": p["max_age"] if p["kind"] == "kid" else None,
            "minutes_per_day": p["minutes_per_day"] if p["kind"] == "kid" else 0, **time_json(p, used, extra)}


def main_profile(db, account_id: int) -> tuple[str, str]:
    """(name, lang) set for the main profile ("" = the account's name / no language)."""
    r = db.execute("SELECT name, lang FROM app_main_profile WHERE account_id=?", (account_id,)).fetchone()
    return (r[0], r[1]) if r else ("", "")


def main_theme(db, account_id: int) -> str:
    r = db.execute("SELECT theme FROM app_main_profile WHERE account_id=?", (account_id,)).fetchone()
    return (r[0] or "") if r else ""


def listing(db, account: dict) -> dict:
    ensure(db)
    db.row_factory = sqlite3.Row
    main_name, main_lang = main_profile(db, account["id"])
    items = [{"id": 0, "name": main_name or account.get("display_name") or account.get("email", "").split("@")[0] or "Me",
              "kind": "adult", "lang": main_lang, "theme": main_theme(db, account["id"]), "max_age": None, "minutes_per_day": 0, "used_s": 0, "limit_s": 0, "left_s": None}]
    for r in db.execute("SELECT * FROM app_profiles WHERE account_id=? ORDER BY id", (account["id"],)):
        p = dict(r)
        items.append(profile_json(p, *usage(db, p["id"])))
    return {"items": items, "pin_set": pin_set(db, account["id"])}


def _clean(data: dict) -> dict | str:
    name = str(data.get("name") or "").strip()[:30]
    if not name:
        return "A name is needed"
    kind = "kid" if data.get("kind") == "kid" else "adult"
    try:
        age = int(data.get("max_age") or 0)
        minutes = max(0, min(24 * 60, int(data.get("minutes_per_day") or 0)))
    except (TypeError, ValueError):
        return "max_age and minutes_per_day are numbers"
    if kind == "kid" and age not in AGES:
        return f"max_age is one of {', '.join(map(str, AGES))}"
    lang = str(data.get("lang") or "")
    if lang and lang not in LANGS:
        return f"lang is one of {', '.join(LANGS)}"
    return {"name": name, "kind": kind, "max_age": age if kind == "kid" else 0,
            "minutes_per_day": minutes if kind == "kid" else 0, "lang": lang}


# ---- the middleware hook -----------------------------------------------------------------------------------------

def apply(db, request_headers, account: dict, viewer: dict) -> tuple[dict | None, dict]:
    """(the profile or None, the viewer as this profile sees it)."""
    try:
        pid = int(request_headers.get("X-Profile") or 0)
    except ValueError:
        pid = 0
    if pid <= 0:
        return None, viewer
    p = _profile(db, account["id"], pid)
    if p is None:
        return None, viewer
    v = dict(viewer)
    v["favorite_channel_ids"] = json.loads(p["favorites"] or "[]")
    if p["kind"] == "kid":
        v["allowed_channel_ids"] = kid_channel_ids(db, list(viewer.get("allowed_channel_ids") or []), p["max_age"])
    return p, v


def save_favorites(db, pid: int, ids: list[int]) -> None:
    db.execute("UPDATE app_profiles SET favorites=? WHERE id=?", (json.dumps(ids), pid))
    db.commit()


# ---- handlers ------------------------------------------------------------------------------------------------------

def _wrong(account_id: int) -> bool:
    """Too many wrong PINs lately?"""
    now = time.time()
    _WRONG[account_id] = [t for t in _WRONG.get(account_id, []) if now - t < WRONG_WINDOW]
    return len(_WRONG[account_id]) >= WRONG_MAX


async def _check_pin(request, pin) -> web.Response | None:
    """None when the PIN is right (or none is set); else the error answer."""
    from .app_api import _db_path, _error, _run
    aid = request["account"]["id"]
    if _wrong(aid):
        return _error("PIN_LOCKED", "Too many wrong PINs: try again in 10 minutes", 429)
    if await _run(_db_path(request), pin_ok, aid, str(pin or "")):
        return None
    _WRONG.setdefault(aid, []).append(time.time())
    return _error("PIN_WRONG", "Wrong PIN", 403)


def _from_kid(request) -> bool:
    p = request.get("profile")
    return bool(p and p["kind"] == "kid")


async def app_profiles(request: web.Request) -> web.Response:
    from .app_api import _db_path, _run
    return web.json_response(await _run(_db_path(request), listing, request["account"]))


async def app_profile_create(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _run
    data = await request.json()
    if _from_kid(request):
        return _error("FORBIDDEN", "Not from a kids profile", 403)
    if bad := await _check_pin(request, data.get("pin")):
        return bad
    clean = _clean(data)
    if isinstance(clean, str):
        return _error("VALIDATION_ERROR", clean, 422)

    def add(db):
        ensure(db)
        if db.execute("SELECT COUNT(*) FROM app_profiles WHERE account_id=?", (request["account"]["id"],)).fetchone()[0] >= MAX_PROFILES:
            return None
        cur = db.execute("INSERT INTO app_profiles (account_id, name, kind, max_age, minutes_per_day, lang, created_at) "
                         "VALUES (?,?,?,?,?,?,?)", (request["account"]["id"], clean["name"], clean["kind"], clean["max_age"],
                                                    clean["minutes_per_day"], clean["lang"], time.time()))
        db.commit()
        return profile_json(_profile(db, request["account"]["id"], cur.lastrowid))
    got = await _run(_db_path(request), add)
    return web.json_response(got, status=201) if got else _error("TOO_MANY", f"At most {MAX_PROFILES} profiles", 409)


async def app_profile_update(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _int, _run
    data = await request.json()
    if _from_kid(request):
        return _error("FORBIDDEN", "Not from a kids profile", 403)
    if bad := await _check_pin(request, data.get("pin")):
        return bad
    pid = _int(request.match_info["pid"], 0)
    if pid == 0:                                   # the main profile (the account itself): name and language
        lang = str(data.get("lang") or "")
        if lang and lang not in LANGS:
            return _error("VALIDATION_ERROR", f"lang is one of {', '.join(LANGS)}", 422)

        def main(db):
            ensure(db)
            name = str(data["name"]).strip()[:30] if data.get("name") is not None else main_profile(db, request["account"]["id"])[0]
            db.execute("INSERT INTO app_main_profile (account_id, name, lang) VALUES (?,?,?) "
                       "ON CONFLICT(account_id) DO UPDATE SET name=excluded.name, lang=excluded.lang",   # keeps the theme
                       (request["account"]["id"], name, lang))
            db.commit()
            return listing(db, request["account"])["items"][0]
        return web.json_response(await _run(_db_path(request), main))
    clean = _clean(data)
    if isinstance(clean, str):
        return _error("VALIDATION_ERROR", clean, 422)

    def upd(db):
        if not _profile(db, request["account"]["id"], pid):
            return None
        db.execute("UPDATE app_profiles SET name=?, kind=?, max_age=?, minutes_per_day=?, lang=? WHERE id=?",
                   (clean["name"], clean["kind"], clean["max_age"], clean["minutes_per_day"], clean["lang"], pid))
        db.commit()
        return profile_json(_profile(db, request["account"]["id"], pid), *usage(db, pid))
    got = await _run(_db_path(request), upd)
    return web.json_response(got) if got else _error("NOT_FOUND", "Unknown profile", 404)


async def app_profile_delete(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _int, _run
    if _from_kid(request):
        return _error("FORBIDDEN", "Not from a kids profile", 403)
    if bad := await _check_pin(request, request.query.get("pin")):
        return bad
    pid = _int(request.match_info["pid"], 0)

    def rm(db):
        if not _profile(db, request["account"]["id"], pid):
            return False
        db.execute("DELETE FROM app_profiles WHERE id=?", (pid,))
        db.execute("DELETE FROM app_profile_usage WHERE profile_id=?", (pid,))
        for table in ("app_film_progress", "app_progress", "series_follows"):
            col = "who" if table == "series_follows" else "account_id"
            try:
                db.execute(f"DELETE FROM {table} WHERE {col}=?", (-pid,))
            except sqlite3.OperationalError:
                pass
        db.commit()
        return True
    return web.json_response({"deleted": pid}) if await _run(_db_path(request), rm) else _error("NOT_FOUND", "Unknown profile", 404)


async def app_pin(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _run
    data = await request.json()
    if _from_kid(request):
        return _error("FORBIDDEN", "Not from a kids profile", 403)
    if bad := await _check_pin(request, data.get("old")):
        return bad
    pin = str(data.get("pin") or "")
    if not re.fullmatch(r"\d{4,8}", pin):
        return _error("VALIDATION_ERROR", "The PIN is 4 to 8 digits", 422)
    await _run(_db_path(request), set_pin, request["account"]["id"], pin)
    return web.json_response({"pin_set": True})


async def app_pin_check(request: web.Request) -> web.Response:
    data = await request.json()
    return await _check_pin(request, data.get("pin")) or web.json_response({"ok": True})


async def app_usage(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _float, _run
    p = request.get("profile")
    if not p:
        return _error("NOT_FOUND", "No profile", 404)
    secs = max(0.0, min(180.0, _float((await request.json()).get("seconds"), 0.0) or 0.0))

    def go(db):
        if secs:
            add_usage(db, p["id"], secs)
        return time_json(p, *usage(db, p["id"]))
    return web.json_response(await _run(_db_path(request), go))


async def app_extra(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _int, _run
    data = await request.json()
    if bad := await _check_pin(request, data.get("pin")):
        return bad
    pid = _int(request.match_info["pid"], 0)
    minutes = max(5, min(240, _int(data.get("minutes"), 30) or 30))

    def go(db):
        p = _profile(db, request["account"]["id"], pid)
        if not p:
            return None
        add_usage(db, pid, 0.0, minutes * 60.0)
        return time_json(p, *usage(db, pid))
    got = await _run(_db_path(request), go)
    return web.json_response(got) if got else _error("NOT_FOUND", "Unknown profile", 404)


def theme_of(db, account_id: int, profile_id: int | None) -> str:
    ensure(db)
    if profile_id:
        r = db.execute("SELECT theme FROM app_profiles WHERE id=? AND account_id=?", (profile_id, account_id)).fetchone()
        return (r[0] or "") if r else ""
    return main_theme(db, account_id)


def set_theme(db, account_id: int, profile_id: int | None, theme: str) -> None:
    ensure(db)
    if profile_id:
        db.execute("UPDATE app_profiles SET theme=? WHERE id=? AND account_id=?", (theme, profile_id, account_id))
    else:
        db.execute("INSERT INTO app_main_profile (account_id, theme) VALUES (?,?) "
                   "ON CONFLICT(account_id) DO UPDATE SET theme=excluded.theme", (account_id, theme))
    db.commit()


def _profile_id(request) -> int | None:
    p = request.get("profile")
    return p["id"] if p else None


async def app_theme(request: web.Request) -> web.Response:
    from .app_api import _db_path, _run
    theme = await _run(_db_path(request), theme_of, request["account"]["id"], _profile_id(request))
    return web.json_response({"theme": theme or THEMES[0], "themes": list(THEMES)})


async def app_theme_set(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _run
    try:
        theme = str((await request.json()).get("theme") or "")
    except (ValueError, AttributeError):
        return _error("INVALID_JSON", "The request body must be JSON", 400)
    if theme not in THEMES:
        return _error("VALIDATION_ERROR", f"theme is one of {', '.join(THEMES)}", 422)
    await _run(_db_path(request), set_theme, request["account"]["id"], _profile_id(request), theme)
    return web.json_response({"theme": theme, "themes": list(THEMES)})


def routes(r) -> None:
    r.add_get("/theme", app_theme)
    r.add_put("/theme", app_theme_set)
    r.add_get("/profiles", app_profiles)
    r.add_post("/profiles", app_profile_create)
    r.add_put("/profiles/pin", app_pin)
    r.add_post("/profiles/pin-check", app_pin_check)
    r.add_post("/profiles/usage", app_usage)
    r.add_put("/profiles/{pid:\\d+}", app_profile_update)
    r.add_delete("/profiles/{pid:\\d+}", app_profile_delete)
    r.add_post("/profiles/{pid:\\d+}/extra", app_extra)
