"""App API (/api/app/v1): everything the Android app (phone and TV) talks to.

See docs/ANDROID_APP.md and docs/APP_API.md. Summary:

* Login with the normal account (admin_users: email + password). Every phone
  or TV gets its own device token (stored hashed, revocable), sent as
  ``Authorization: Bearer <token>``.
* A device always acts as one *viewer* (channels, favourites, recordings).
  Accounts with role "viewer" are linked to one viewer and never reach /admin;
  owners and admins may pick any viewer.
* Owner/admin only: auto-record rules on/off and priority, plan now, system.
* Nothing here loads all channels: queries are limited to the viewer's
  allowed channels in SQL, lists carry ETags, and the event stream is one
  connection per device that only sends what changed.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import shutil
import sqlite3
import time
from collections import OrderedDict
from pathlib import Path
from urllib.parse import quote, urlsplit, parse_qs, parse_qsl

from aiohttp import web
import aiohttp

from .groups import display_group
from . import autorecord as ar
from . import adult as adult_mod
from . import family
from . import errors as errors_mod
from . import home_media
from . import radio as radio_mod
from . import adskip as adskip_mod
from . import markers as markers_mod
from . import tmdb as tmdb_mod
from . import compose as compose_mod
from . import roms as roms_mod
from . import rominfo as rominfo_mod

logger = logging.getLogger("tvproxy.app_api")

API_VERSION = "1"
TS_PACKET = 188
STARTING_SOON = 120          # seconds: a recording this close counts as "starting soon"
EVENT_INTERVAL = 3           # seconds between checks in /events
HEARTBEAT = 20               # seconds between keep-alive comments in /events
MAX_GUIDE_SPAN = 7 * 86400
LIVE_TAIL_BYTES = 8 * 1024 * 1024   # /live starts about this far behind the edge
RADIO_UNTIL_STOPPED = 30 * 86400   # a radio recording without an end: the placeholder end time
RADIO_STANDARD_SECONDS = 3600      # a radio recording lasts an hour (the user can stop it sooner)

SCHEMA = """
CREATE TABLE IF NOT EXISTS app_devices (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    account_id    INTEGER NOT NULL,
    viewer_id     INTEGER NOT NULL,
    name          TEXT NOT NULL DEFAULT '',
    platform      TEXT NOT NULL DEFAULT '',          -- phone | tv | other
    token_hash    TEXT NOT NULL UNIQUE,
    created_at    REAL NOT NULL,
    last_seen_at  REAL,
    last_ip       TEXT NOT NULL DEFAULT '',
    app_version   TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS app_progress (
    account_id    INTEGER NOT NULL,
    recording_id  INTEGER NOT NULL,
    position_s    REAL NOT NULL DEFAULT 0,
    position_byte INTEGER NOT NULL DEFAULT 0,
    duration_s    REAL NOT NULL DEFAULT 0,
    watched       INTEGER NOT NULL DEFAULT 0,
    updated_at    REAL NOT NULL,
    PRIMARY KEY (account_id, recording_id)
);
CREATE TABLE IF NOT EXISTS app_film_progress (
    account_id    INTEGER NOT NULL,
    film_id       TEXT NOT NULL,
    position_s    REAL NOT NULL DEFAULT 0,
    duration_s    REAL NOT NULL DEFAULT 0,
    watched       INTEGER NOT NULL DEFAULT 0,
    updated_at    REAL NOT NULL,
    PRIMARY KEY (account_id, film_id)
);
"""


# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------

def _error(code: str, message: str, status: int, **extra) -> web.Response:
    return web.json_response({"error": {"code": code, "message": message, **extra}}, status=status)


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def _connect(path: str) -> sqlite3.Connection:
    db = sqlite3.connect(path, timeout=10)
    db.row_factory = sqlite3.Row
    return db


async def _run(path: str, fn, *args):
    """fn(db, *args) in a worker thread with its own connection."""
    def work():
        db = _connect(path)
        try:
            return fn(db, *args)
        finally:
            db.close()
    return await asyncio.to_thread(work)


def _etag_response(request: web.Request, payload, etag: str) -> web.Response:
    tag = f'"{etag}"'
    if request.headers.get("If-None-Match") == tag:
        return web.Response(status=304, headers={"ETag": tag})
    return web.json_response(payload, headers={"ETag": tag, "Cache-Control": "private, no-cache"})


# --- "only what changed": lists the apps keep on the device ----------------------------------------
# The app sends the ETag of the copy it has (If-None-Match) and ?delta=1. Same list: 304, nothing
# sent. Changed, and this server still knows what that copy held: only the changed items, the ids
# that are gone and the new order. Otherwise (e.g. after a restart): the whole list.

_SNAPSHOTS: "OrderedDict[str, dict]" = OrderedDict()
SNAPSHOT_KEEP = 40


def _delta_response(request: web.Request, scope: str, items: list, extra: dict, etag: str,
                    idkey: str = "id") -> web.Response:
    tag = f'"{etag}"'
    sent = request.headers.get("If-None-Match", "")
    if sent == tag:
        return web.Response(status=304, headers={"ETag": tag})
    who = f"{request.path}|{scope}"
    digests = {it[idkey]: hashlib.sha1(json.dumps(it, sort_keys=True, default=str).encode()).hexdigest()[:16]
               for it in items}
    _SNAPSHOTS[f"{who}|{etag}"] = digests
    _SNAPSHOTS.move_to_end(f"{who}|{etag}")
    while len(_SNAPSHOTS) > SNAPSHOT_KEEP:
        _SNAPSHOTS.popitem(last=False)
    headers = {"ETag": tag, "Cache-Control": "private, no-cache"}
    old = _SNAPSHOTS.get(f"{who}|{sent.strip(chr(34))}") if sent and request.query.get("delta") == "1" else None
    if old is not None:
        changed = [it for it in items if old.get(it[idkey]) != digests[it[idkey]]]
        removed = [k for k in old if k not in digests]
        return web.json_response({"delta": True, "base": sent.strip('"'), "changed": changed, "removed": removed,
                                  "order": [it[idkey] for it in items], **extra}, headers=headers)
    return web.json_response({"items": items, **extra}, headers=headers)


def _scope(request: web.Request) -> str:
    """Whose list it is (the items differ per viewer and account)."""
    v = request.get("viewer") or {}
    a = request.get("account") or {}
    p = request.get("profile") or {}
    return f"{v.get('id', '')}|{a.get('id', '')}" + (f"|p{p['id']}" if p else "")


# --- channel logos, kept on this server and on the device ------------------------------------------

def _img_sig(db_path: str, url: str) -> str:
    from .admin import server_secret
    return hmac.new(server_secret(db_path), b"img|" + url.encode(), hashlib.sha256).hexdigest()[:32]


def _img_url(public: str, db_path: str, url: str) -> str:
    """The logo through this server: fetched once, then 'keep for a year' for the device.
    Signed, so the endpoint only ever fetches addresses this server handed out."""
    if not url or not url.startswith(("http://", "https://")):
        return url or ""
    return f"{public}/api/app/v1/img/{_img_sig(db_path, url)}?u={quote(url, safe='')}"


IMG_TYPES = {"image/png": ".png", "image/jpeg": ".jpg", "image/gif": ".gif", "image/webp": ".webp",
             "image/svg+xml": ".svg", "image/x-icon": ".ico", "image/vnd.microsoft.icon": ".ico"}


def _img_folder() -> Path:
    return Path(os.environ.get("TVPROXY_IMG_CACHE", "/var/lib/tv-proxy/img-cache"))


def _img_cached(sig: str) -> tuple[Path, str] | None:
    for ctype, ext in IMG_TYPES.items():
        f = _img_folder() / (sig + ext)
        if f.is_file():
            return f, ctype
    return None


def img_complete(data: bytes, ctype: str, length: str | None) -> bool:
    """The whole picture arrived: the length the server announced, and the end marker of a JPEG/PNG."""
    if not data or (length and length.isdigit() and int(length) != len(data)):
        return False
    if ctype == "image/jpeg":
        return data.rstrip(b"\0\r\n")[-2:] == b"\xff\xd9"
    if ctype == "image/png":
        return b"IEND" in data[-16:]
    return True


async def _read_all(r, limit: int) -> bytes:
    """The whole body up to [limit] bytes (content.read(n) gives only what has arrived so far)."""
    buf = bytearray()
    async for chunk in r.content.iter_chunked(64 * 1024):
        buf += chunk
        if len(buf) >= limit:
            break
    return bytes(buf)


_IMG_LOCKS: dict[str, asyncio.Lock] = {}
_IMG_FETCHES = asyncio.Semaphore(6)       # at most 6 pictures fetched from outside at once


async def fetch_img(sig: str, url: str) -> tuple[Path, str] | None:
    """The picture in the cache (fetched once, whole, two tries); None when it cannot be had.
    A failure is remembered for 30 min (a 404 for 6 h), so a missing picture is not asked for again and again."""
    import aiohttp
    got = _img_cached(sig)
    if got:
        return got
    folder = _img_folder()
    miss = folder / (sig + ".miss")
    if miss.is_file():
        age = time.time() - miss.stat().st_mtime
        if age < (6 * 3600 if miss.read_text(errors="ignore").startswith("404") else 1800):
            return None
    lock = _IMG_LOCKS.setdefault(sig, asyncio.Lock())
    async with lock:
        got = _img_cached(sig)
        if got:
            return got
        why = "error"
        async with _IMG_FETCHES:
            for attempt in range(2):
                try:
                    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=30)) as s:
                        async with s.get(url, headers={"User-Agent": "Mozilla/5.0 (Berrie TV image cache)"}) as r:
                            ctype = (r.headers.get("Content-Type") or "").split(";")[0].strip().lower()
                            data = await _read_all(r, 3 * 1024 * 1024 + 1)
                            if r.status == 404:
                                why = "404"
                                break
                            if r.status == 200 and ctype in IMG_TYPES and len(data) <= 3 * 1024 * 1024 \
                                    and img_complete(data, ctype, r.headers.get("Content-Length")):
                                folder.mkdir(parents=True, exist_ok=True)
                                f = folder / (sig + IMG_TYPES[ctype])
                                tmp = folder / (sig + ".tmp")
                                tmp.write_bytes(data)
                                tmp.replace(f)
                                miss.unlink(missing_ok=True)
                                return f, ctype
                except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError):
                    pass
                await asyncio.sleep(1)
        folder.mkdir(parents=True, exist_ok=True)
        miss.write_text(why)
        return None


async def app_img(request: web.Request) -> web.StreamResponse:
    url = request.query.get("u", "")
    sig = request.match_info["sig"]
    if not url or not hmac.compare_digest(sig, _img_sig(_db_path(request), url)):
        return _error("NOT_FOUND", "Unknown image", 404)
    got = await fetch_img(sig, url)
    if not got:
        return _error("NOT_FOUND", "The image could not be fetched", 404)
    return web.FileResponse(got[0], headers={"Cache-Control": "public, max-age=31536000, immutable",
                                             "Access-Control-Allow-Origin": "*", "Content-Type": got[1]})


async def warm_posters(db_path: str, every: float = 6 * 3600) -> None:
    """Fetches the covers of all provider films into the cache in the background (a few at a time),
    so the Films screen does not wait for TMDB. Again every 6 hours for new films."""
    await asyncio.sleep(60)
    while True:
        try:
            def urls(db):
                # only the films in a viewer's playlist (an empty list = everything, as for the channels)
                lists = [json.loads(r[0] or "[]") for r in db.execute("SELECT allowed_channels FROM viewers WHERE disabled=0")]
                q = f"SELECT DISTINCT logo_url FROM channels WHERE enabled=1 AND {_IS_FILM} AND logo_url != ''"
                if not lists or any(not ids for ids in lists):
                    return [r[0] for r in db.execute(q)]
                ids = sorted({i for ids in lists for i in ids})
                return [r[0] for r in db.execute(q + " AND id IN (SELECT value FROM json_each(?))", (json.dumps(ids),))]
            todo = [u for u in (_real_poster(x) for x in await _run(db_path, urls)) if u]
            todo = [(sig, u) for sig, u in ((_img_sig(db_path, u), u) for u in todo) if not _img_cached(sig)]
            done = 0

            async def worker():
                nonlocal done
                while todo:
                    sig, u = todo.pop()
                    if await fetch_img(sig, u):
                        done += 1
            total = len(todo)
            await asyncio.gather(*(worker() for _ in range(4)))     # 4 at a time: the TV's own requests still get through
            if done:
                logger.info("posters cached new=%d of %d", done, total)
        except asyncio.CancelledError:
            raise
        except Exception:                       # never stop the server over a picture
            logger.exception("poster warm-up failed")
        await asyncio.sleep(every)


def _int(value, default=None):
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def _float(value, default=None):
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


def _who(request: web.Request) -> int:
    """Whose progress, follows and suggestions: the signed-in account, or its family profile (app/family.py) as a
    negative number (-profile id), so the same account_id columns keep each person apart."""
    prof = request.get("profile")
    return -int(prof["id"]) if prof else int(request["account"]["id"])


def _is_manager(request: web.Request) -> bool:
    return request["account"]["role"] in ("owner", "admin")


def _allowed_ids(viewer: dict) -> list[int]:
    return list(viewer.get("allowed_channel_ids") or [])


def _db_path(request: web.Request) -> str:
    return request.config_dict["recordings"].path


def _quality(name: str) -> str:
    """The quality label of a variant: FHD, HD, 4K, SD, HEVC, with " 50" for 50 frames/s."""
    n = re.sub(r"\(.*?\)|\[.*?\]", " ", name.upper())
    label = ""
    for q in ("FHD", "UHD", "4K", "HD", "SD", "HEVC"):
        if re.search(rf"\b{q}\b", n):
            label = "4K" if q == "UHD" else q
            break
    if re.search(r"\b(P50|50FPS)\b", n):
        label = (label + " 50").strip()
    return label


def expand_favourites(old: set, new: set, channels: list) -> list[int]:
    """Favourites hold every quality of a channel. channels: [(id, display_name)] the viewer may see.
    A channel with an id added gets all its qualities; one with an id taken away (an app that
    removes one variant) loses all of them."""
    from .recorder import _base_name
    groups: dict[str, set] = {}
    for cid, name in channels:
        groups.setdefault(_base_name(name), set()).add(cid)
    out = set(new)
    for ids in groups.values():
        had = ids & old
        if had and not had <= new:
            out -= ids
        elif ids & new:
            out |= ids
    return sorted(out)


def _recording_dir() -> Path:
    return Path(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))


def _home_bases() -> list[str]:
    """srv01's media service file URLs (LAN first, then Tailscale)."""
    raw = os.environ.get("TVPROXY_HOME_FILES_URLS", "")
    return [u.strip().rstrip("/") for u in raw.split(",") if u.strip()]


async def _public_url(request: web.Request) -> str:
    return ((await request.config_dict["settings_store"].get("public_url")) or "").rstrip("/")


# ---------------------------------------------------------------------------
# authentication
# ---------------------------------------------------------------------------

PUBLIC_PATHS = {"/login", ""}


# --- signed media links ------------------------------------------------------
# A TV's <video> element cannot send "Authorization: Bearer". For the video of a
# recording the app asks for a signed link instead: valid for one path (with its
# query, e.g. ?skip=N), for MEDIA_LINK_TTL seconds, and only while the device is
# still signed in. The device token itself never appears in a URL.

MEDIA_LINK_TTL = 6 * 3600
_MEDIA_LINK_PATH = re.compile(r"^(/recordings/\d+/(file|live)|/vod/\d+(/film\.ts)?|/timeshift/\d+/stream|/adult/(stream|file)/\d+|/subtitles/\d+\.vtt"
                              r"|/audio/live/\d+)$")
_LINK_PARAMS = ("dev", "exp", "sig")


def _link_canonical(sub: str, query_pairs: list, device_id: int, exp: int) -> str:
    rest = "&".join(f"{k}={v}" for k, v in query_pairs if k not in _LINK_PARAMS)
    return f"{device_id}|{sub}|{rest}|{exp}"


def _link_sig(db_path: str, canonical: str) -> str:
    from .admin import server_secret
    return hmac.new(server_secret(db_path), b"media-link|" + canonical.encode(), hashlib.sha256).hexdigest()[:40]


def _signed_device_id(request: web.Request, sub: str) -> int | None:
    """The device a valid signed media link was made for, else None."""
    q = request.query
    if not all(k in q for k in _LINK_PARAMS) or not _MEDIA_LINK_PATH.match(sub):
        return None
    try:
        device_id, exp = int(q["dev"]), int(q["exp"])
    except ValueError:
        return None
    if exp < time.time():
        return None
    pairs = parse_qsl(request.query_string, keep_blank_values=True)
    expected = _link_sig(_db_path(request), _link_canonical(sub, pairs, device_id, exp))
    return device_id if hmac.compare_digest(expected, str(q["sig"])) else None


async def app_media_link(request: web.Request) -> web.Response:
    """GET /media-link?path=/recordings/12/file?skip=99 -> {"url": signed absolute URL, "expires": t}."""
    target = request.query.get("path", "")
    sub, _, query = target.partition("?")
    if not _MEDIA_LINK_PATH.match(sub):
        return _error("BAD_PATH", "Only /recordings/<id>/file or /live can be linked", 400)
    if sub.startswith("/adult/") and not _adult_unlocked(request):
        return _error("LOCKED", "The Adult section is locked", 403)
    pairs = [(k, v) for k, v in parse_qsl(query, keep_blank_values=True) if k not in _LINK_PARAMS]
    m = re.match(r"^/recordings/(\d+)/(file|live)$", sub)
    if m:
        rec = await request.config_dict["recordings"].get(int(m.group(1)))
        if rec and (rec["viewer_id"] == request["viewer"]["id"] or _is_manager(request)) \
                and await _partner_rec(request, rec):
            # a recording on the partner server: its own signed link, so the file goes partner -> player
            from . import partner as partner_mod
            url, why = await partner_mod.media_link(_db_path(request), rec["id"], m.group(2),
                                                   "&".join(f"{quote(k)}={quote(v)}" for k, v in pairs))
            if not url:
                return _error("PARTNER_UNREACHABLE", why, 503)
            return web.json_response({"url": url, "expires": int(time.time()) + MEDIA_LINK_TTL - 60,
                                      "source": "partner"})
    exp = int(time.time()) + MEDIA_LINK_TTL
    dev = request["device"]["id"]
    sig = _link_sig(_db_path(request), _link_canonical(sub, pairs, dev, exp))
    qs = "&".join([f"{quote(k)}={quote(v)}" for k, v in pairs] + [f"dev={dev}", f"exp={exp}", f"sig={sig}"])
    return web.json_response({"url": f"{await _public_url(request)}/api/app/v1{sub}?{qs}", "expires": exp})


# --- the partner server's side (docs/PARTNER.md) ----------------------------------------------------------------
# A leading server (the Pi) uses this server with a device token made on Admin -> Partner. Everything else it
# needs is the normal App API (/channels, /guide, /streams/status, /recordings, /media-link).

async def app_live_link(request: web.Request) -> web.Response:
    """GET /live-link/{channel id} -> {"url": signed live URL of the channel, "expires": t}. The URL holds no
    token: a player (sent here by the leading server) opens it within LIVE_LINK_TTL; the stream itself goes
    from here to the player."""
    from .main import make_live_token
    cid = _int(request.match_info["id"])
    channel = await request.config_dict["channels"].get(cid) if cid is not None else None
    allowed = _allowed_ids(request["viewer"])
    if not channel or not channel.get("enabled") or (allowed and cid not in allowed):
        return _error("CHANNEL_NOT_ALLOWED", "This channel is not available to this viewer", 403)
    value, exp = make_live_token(_db_path(request), request["viewer"]["id"], channel["slug"])
    public = await _public_url(request)
    return web.json_response({"url": f"{public}/live/{quote(channel['slug'], safe='')}.m3u8?lk={quote(value)}",
                              "expires": exp, "channel_id": cid})


async def app_recordings_state(request: web.Request) -> web.Response:
    """GET /recordings/state?ids=1,2 -> {"items": [{id, status, start, end, title, error, size}]}: the state of
    recordings (yours, or any for a manager). Ids that are not there are left out."""
    ids = [int(x) for x in request.query.get("ids", "").split(",") if x.strip().isdigit()][:500]
    me, manager = request["viewer"]["id"], _is_manager(request)
    every = request.query.get("completed") == "1" and manager     # all finished TV recordings (the leading server)

    def rows(db):
        if every:
            return [dict(r) for r in db.execute(
                "SELECT r.*, v.name AS viewer FROM recordings r LEFT JOIN viewers v ON v.id=r.viewer_id "
                "WHERE r.status='completed' AND r.channel_id > 0 ORDER BY r.id")]
        return [dict(r) for r in db.execute("SELECT * FROM recordings WHERE id IN (SELECT value FROM json_each(?))",
                                            (json.dumps(ids),))]
    root = _recording_dir().resolve()
    items = []
    for r in await _run(_db_path(request), rows):
        if r["viewer_id"] != me and not manager:
            continue
        size = 0
        local = Path(r["local_path"]) if r.get("local_path") else None
        try:
            if local and local.is_file() and local.resolve().is_relative_to(root):
                size = local.stat().st_size
        except OSError:
            pass
        if every and not size:
            continue                                  # the file is not here (any more)
        items.append({"id": r["id"], "status": r["status"], "start": r["start_at"], "end": r["end_at"],
                      "title": r["title"], "error": r.get("error") or "", "size": size,
                      "channel_id": r["channel_id"], "viewer": r.get("viewer")})
    return web.json_response({"items": items})


# --- CORS --------------------------------------------------------------------
# The webOS app is loaded from the TV's storage (origin file://), so the browser
# engine only lets it call the API when the API allows it. Allowing any origin
# is safe here: the App API takes no cookies, only a device token in a header,
# which a page that does not already have it cannot send.

_CORS = {"Access-Control-Allow-Origin": "*",
         "Access-Control-Allow-Headers": "Authorization, Content-Type, If-None-Match, X-Adult-Key",
         "Access-Control-Allow-Methods": "GET, POST, PUT, PATCH, DELETE, OPTIONS",
         # media (recordings, films, adult, audio) is read by the webOS app's Web Audio, also on 206
         "Access-Control-Expose-Headers": "ETag, Content-Length, Content-Range, Accept-Ranges, Content-Type",
         "Access-Control-Max-Age": "86400"}


@web.middleware
async def cors_middleware(request: web.Request, handler):
    if request.method == "OPTIONS":
        return web.Response(status=204, headers=_CORS)
    return await handler(request)


async def _cors_headers(request: web.Request, response: web.StreamResponse) -> None:
    for k, v in _CORS.items():
        response.headers.setdefault(k, v)


@web.middleware
async def app_auth_middleware(request: web.Request, handler):
    sub = request.path[len("/api/app/v1"):] if request.path.startswith("/api/app/v1") else request.path
    if sub.rstrip("/") in PUBLIC_PATHS or re.fullmatch(r"/radio/\d+/logo|/img/[0-9a-f]{32}|/games/\d+/cover", sub):
        return await handler(request)      # (radio logos are public pictures: a TV's <img> sends no header)
    if sub.startswith("/cg/"):
        return await handler(request)      # Google Cast: the signature is in the path (gcast.check)
    if sub.startswith("/compose/") and request.method == "GET" and compose_mod.OUTPUT_PATH.match(sub):
        return await handler(request)      # a combined split screen (app/compose.py): the random token is the key
    auth = request.headers.get("Authorization", "")
    token = auth[7:].strip() if auth.lower().startswith("bearer ") else ""
    # a valid signed link counts even with a header: a player that follows a redirect from the leading server
    # (app/partner.py) may still send that server's device token, which means nothing here
    signed_device = _signed_device_id(request, sub)
    if signed_device is not None:
        token = ""
    if not token and signed_device is None:
        return _error("AUTH_REQUIRED", "Authorization: Bearer <device token> is required", 401)
    path = _db_path(request)

    def lookup(db):
        if signed_device is not None:
            row = db.execute("SELECT * FROM app_devices WHERE id=?", (signed_device,)).fetchone()
        else:
            row = db.execute("SELECT * FROM app_devices WHERE token_hash=?", (_hash(token),)).fetchone()
        if not row:
            return None
        db.execute("UPDATE app_devices SET last_seen_at=?, last_ip=? WHERE id=?",
                   (time.time(), (request.headers.get("X-Real-IP") or request.remote or "")[:64], row["id"]))
        db.commit()
        return dict(row)
    device = await _run(path, lookup)
    if not device:
        return _error("INVALID_TOKEN", "This device is not signed in (or was signed out)", 401)
    account = await request.config_dict["admin_users"].get(device["account_id"])
    viewer = await request.config_dict["viewers"].get(device["viewer_id"])
    if not account or not viewer:
        return _error("INVALID_TOKEN", "The account or viewer of this device no longer exists", 401)
    if account["role"] == "viewer" and account.get("viewer_id") != viewer["id"]:
        return _error("INVALID_TOKEN", "This account is no longer linked to this viewer", 401)
    if viewer.get("disabled"):
        return _error("VIEWER_DISABLED", "This viewer is disabled", 403)
    if request.headers.get("X-Profile"):          # a family profile (app/family.py): its own playlist and favourites
        from . import family
        profile, viewer = await _run(path, family.apply, request.headers, account, viewer)
        request["profile"] = profile
    request["device"], request["account"], request["viewer"] = device, account, viewer
    return await handler(request)


def _require_manager(request: web.Request):
    if not _is_manager(request):
        raise web.HTTPForbidden(text=json.dumps({"error": {"code": "FORBIDDEN",
                                                           "message": "Owner or admin only"}}),
                                content_type="application/json")


async def app_login(request: web.Request) -> web.Response:
    """Normal account login -> a device token for this phone or TV."""
    from .admin import _login_blocked, _login_failed
    try:
        data = await request.json()
        email, password = str(data["email"]), str(data["password"])
    except (ValueError, KeyError, TypeError):
        return _error("VALIDATION_ERROR", "email and password are required", 422)
    ip = request.headers.get("X-Real-IP") or request.remote or ""
    if _login_blocked(ip):
        return _error("RATE_LIMITED", "Too many failed logins. Try again in 15 minutes.", 429)
    account = await request.config_dict["admin_users"].verify(email, password)
    if not account:
        _login_failed(ip)
        return _error("INVALID_LOGIN", "Invalid email or password", 401)
    account = await request.config_dict["admin_users"].get(account["id"])
    viewers = [v for v in await request.config_dict["viewers"].list_all() if not v.get("disabled")]
    wanted = _int(data.get("viewer_id"))
    if account["role"] == "viewer":
        viewer = next((v for v in viewers if v["id"] == account.get("viewer_id")), None)
        if not viewer:
            return _error("NO_VIEWER", "This account is not linked to a viewer; ask the owner", 403)
    else:
        viewer = (next((v for v in viewers if v["id"] == wanted), None)
                  or next((v for v in viewers if v["id"] == account.get("viewer_id")), None)
                  or next((v for v in viewers if (v.get("name") or "").casefold()
                           in {(account.get("display_name") or "").casefold(),
                               account["email"].split("@")[0].casefold()}), None)
                  or (viewers[0] if len(viewers) == 1 else None))
        if not viewer:
            return _error("CHOOSE_VIEWER", "Choose which viewer this device watches as", 409,
                          viewers=[{"id": v["id"], "name": v["name"]} for v in viewers])
    token = secrets.token_urlsafe(32)
    platform = str(data.get("platform") or "other")[:16]
    name = str(data.get("device_name") or platform)[:80]

    def insert(db):
        db.execute("INSERT INTO app_devices (account_id, viewer_id, name, platform, token_hash, created_at, "
                   "last_seen_at, last_ip, app_version) VALUES (?,?,?,?,?,?,?,?,?)",
                   (account["id"], viewer["id"], name, platform, _hash(token), time.time(), time.time(),
                    ip[:64], str(data.get("app_version") or "")[:32]))
        db.commit()
        return db.execute("SELECT last_insert_rowid()").fetchone()[0]
    device_id = await _run(_db_path(request), insert)
    await request.config_dict["audit"].add("app.login", account["id"], account["email"], "app_device",
                                           device_id, json.dumps({"device": name, "viewer": viewer["name"]}), ip)
    return web.json_response({"token": token, "device": {"id": device_id, "name": name, "platform": platform},
                              "account": _account_json(account), "viewer": _viewer_json(viewer)}, status=201)


def _account_json(a: dict) -> dict:
    return {"id": a["id"], "email": a["email"], "name": a.get("display_name") or "", "role": a["role"]}


def _viewer_json(v: dict) -> dict:
    return {"id": v["id"], "name": v.get("name") or "", "short_code": v.get("short_code") or "",
            "short_enabled": bool(v.get("short_enabled", 1))}


async def app_logout(request: web.Request) -> web.Response:
    await _run(_db_path(request), lambda db: (db.execute("DELETE FROM app_devices WHERE id=?",
                                                         (request["device"]["id"],)), db.commit()))
    return web.Response(status=204)


async def app_devices(request: web.Request) -> web.Response:
    if "self" in request.query or "cast" in request.query:      # the cast list (docs/MORE-FEATURES.md, 4)
        from . import more as more_mod
        return await more_mod.cast_devices(request)

    def q(db):
        sql = ("SELECT d.id, d.name, d.platform, d.created_at, d.last_seen_at, d.last_ip, d.app_version, "
               "d.account_id, a.email, v.name AS viewer FROM app_devices d "
               "LEFT JOIN admin_users a ON a.id=d.account_id LEFT JOIN viewers v ON v.id=d.viewer_id")
        if request["account"]["role"] == "owner":
            rows = db.execute(sql + " ORDER BY d.last_seen_at DESC").fetchall()
        else:
            rows = db.execute(sql + " WHERE d.account_id=? ORDER BY d.last_seen_at DESC",
                              (request["account"]["id"],)).fetchall()
        return [dict(r) | {"current": r["id"] == request["device"]["id"]} for r in rows]
    return web.json_response({"items": await _run(_db_path(request), q)})


async def app_device_delete(request: web.Request) -> web.Response:
    did = _int(request.match_info["id"])

    def rm(db):
        row = db.execute("SELECT account_id FROM app_devices WHERE id=?", (did,)).fetchone()
        if not row:
            return False
        if row["account_id"] != request["account"]["id"] and request["account"]["role"] != "owner":
            return None
        db.execute("DELETE FROM app_devices WHERE id=?", (did,))
        db.commit()
        return True
    result = await _run(_db_path(request), rm)
    if result is None:
        return _error("FORBIDDEN", "Not your device", 403)
    if not result:
        return _error("NOT_FOUND", "Device not found", 404)
    return web.Response(status=204)


# ---------------------------------------------------------------------------
# me / viewers
# ---------------------------------------------------------------------------

async def app_me(request: web.Request) -> web.Response:
    return web.json_response({
        "account": _account_json(request["account"]),
        "viewer": _viewer_json(request["viewer"]),
        "device": {k: request["device"][k] for k in ("id", "name", "platform")},
        "server": {
            "name": os.environ.get("TVPROXY_SERVER_NAME", "") or urlsplit(await _public_url(request)).hostname or "",
            "public_url": await _public_url(request),
            "api_version": API_VERSION,
            "time_zone": os.environ.get("TVPROXY_DISPLAY_TZ", "Europe/Amsterdam"),
            "recording_time_zone": "Europe/Amsterdam",
            "live_ts_relay": os.environ.get("TVPROXY_MEDIA_RELAY", "") in ("1", "true", "yes"),
            "home_copies": bool(_home_bases()),
            "max_recording_hours": 24 if _is_manager(request) else 4,
        },
    })


async def app_viewers(request: web.Request) -> web.Response:
    _require_manager(request)
    rows = await request.config_dict["viewers"].list_all()
    return web.json_response({"items": [_viewer_json(v) | {"disabled": bool(v.get("disabled"))} for v in rows]})


async def app_me_viewer(request: web.Request) -> web.Response:
    _require_manager(request)
    try:
        vid = int((await request.json())["viewer_id"])
    except (ValueError, KeyError, TypeError):
        return _error("VALIDATION_ERROR", "viewer_id is required", 422)
    viewer = await request.config_dict["viewers"].get(vid)
    if not viewer:
        return _error("NOT_FOUND", "Viewer not found", 404)
    await _run(_db_path(request), lambda db: (db.execute("UPDATE app_devices SET viewer_id=? WHERE id=?",
                                                         (vid, request["device"]["id"])), db.commit()))
    return web.json_response({"viewer": _viewer_json(viewer)})


# ---------------------------------------------------------------------------
# channels, favourites, guide
# ---------------------------------------------------------------------------

# Entries of the playlist that point to the provider's film library ("…/movie/…/123.mkv") are films,
# not channels: they are left out of Live TV and shown under Films (provider films). Series episodes
# ("…/series/…") the same: they are under Films -> Series (app/today.py).
_NOT_VOD = "upstream_path NOT LIKE '%/movie/%' AND upstream_path NOT LIKE '%/series/%'"
_IS_FILM = "upstream_path LIKE '%/movie/%'"


def _channel_rows(db, allowed: list[int], limit: int, offset: int):
    if allowed:
        rows = db.execute(f"SELECT * FROM channels WHERE enabled=1 AND {_NOT_VOD} AND id IN (SELECT value FROM json_each(?)) "
                          "ORDER BY id LIMIT ? OFFSET ?", (json.dumps(allowed), limit, offset)).fetchall()
        total = db.execute(f"SELECT COUNT(*) FROM channels WHERE enabled=1 AND {_NOT_VOD} AND id IN "
                           "(SELECT value FROM json_each(?))", (json.dumps(allowed),)).fetchone()[0]
        stamp = db.execute("SELECT COALESCE(MAX(updated_at),0) FROM channels WHERE id IN "
                           "(SELECT value FROM json_each(?))", (json.dumps(allowed),)).fetchone()[0]
    else:
        rows = db.execute(f"SELECT * FROM channels WHERE enabled=1 AND {_NOT_VOD} ORDER BY id LIMIT ? OFFSET ?",
                          (limit, offset)).fetchall()
        total = db.execute(f"SELECT COUNT(*) FROM channels WHERE enabled=1 AND {_NOT_VOD}").fetchone()[0]
        stamp = db.execute("SELECT COALESCE(MAX(updated_at),0) FROM channels").fetchone()[0]
    return [dict(r) for r in rows], total, stamp


async def app_channels(request: web.Request) -> web.Response:
    from .recorder import _base_name, _quality_rank
    viewer = request["viewer"]
    limit = min(5000, max(1, _int(request.query.get("limit"), 2000)))
    offset = max(0, _int(request.query.get("offset"), 0))
    rows, total, stamp = await _run(_db_path(request), _channel_rows, _allowed_ids(viewer), limit, offset)
    favourites = set(viewer.get("favorite_channel_ids") or [])
    public = await _public_url(request)
    relay = os.environ.get("TVPROXY_MEDIA_RELAY", "") in ("1", "true", "yes")
    code = viewer.get("short_code") if viewer.get("short_enabled", 1) else ""
    token = quote(viewer["token"], safe="")
    db_path = _db_path(request)
    from . import partner as partner_mod
    partner_cfg = await asyncio.to_thread(partner_mod.config, db_path)
    partner_name = partner_mod.label(partner_cfg) if partner_cfg else ""
    items = []
    for n, c in enumerate(rows, offset + 1):
        slug = quote(c["slug"], safe="")
        theirs = partner_mod.is_partner_channel(c)
        items.append({
            "id": c["id"], "number": n, "slug": c["slug"], "name": c["display_name"],
            "group": (f"{partner_name} · " if theirs else "") + display_group(c.get("description"), "Other"),
            "logo": _img_url(public, db_path, c.get("logo_url") or ""),
            "source": "partner" if theirs else "local", "source_name": partner_name if theirs else "",
            "base_name": _base_name(c["display_name"]), "quality": _quality(c["display_name"]),
            "quality_rank": _quality_rank(c["display_name"]), "favorite": c["id"] in favourites,
            "streams": {
                # continuous MPEG-TS; play with a progressive TS source, not HLS
                "ts": f"{public}/tv/{quote(code, safe='')}/{slug}.ts" if relay and code and not theirs else "",
                "direct": f"{public}/live/{slug}.m3u8?token={token}",
            },
        })
    etag = hashlib.sha256(f"img2|{stamp}|{total}|{offset}|{limit}|{sorted(favourites)}|{code}|{relay}|{partner_name}"
                          .encode()).hexdigest()[:20]
    return _delta_response(request, _scope(request), items, {"total": total, "offset": offset}, etag)


async def app_favorites(request: web.Request) -> web.Response:
    viewer = request["viewer"]
    if request.method == "GET":
        return web.json_response({"channel_ids": list(viewer.get("favorite_channel_ids") or [])})
    try:
        ids = [int(x) for x in (await request.json())["channel_ids"]]
    except (ValueError, KeyError, TypeError):
        return _error("VALIDATION_ERROR", "channel_ids (list of ids) is required", 422)
    allowed = set(_allowed_ids(viewer))
    ids = [i for i in ids if not allowed or i in allowed]
    old = set(viewer.get("favorite_channel_ids") or [])

    def visible(db):
        if allowed:
            return db.execute("SELECT id, display_name FROM channels WHERE enabled=1 AND id IN "
                              "(SELECT value FROM json_each(?))", (json.dumps(sorted(allowed)),)).fetchall()
        return db.execute("SELECT id, display_name FROM channels WHERE enabled=1").fetchall()
    ids = expand_favourites(old, set(ids), [tuple(r) for r in await _run(_db_path(request), visible)])
    if request.get("profile"):                    # a family profile keeps its own
        from . import family
        await _run(_db_path(request), family.save_favorites, request["profile"]["id"], ids)
        return web.json_response({"channel_ids": ids})
    await request.config_dict["viewers"].set_favorites(viewer["id"], ids)
    return web.json_response({"channel_ids": ids})


def _guide_rows(db, allowed: list[int], channel_ids: list[int] | None, start: float, end: float,
                query: str = "", limit: int = 20000):
    ids = channel_ids or allowed
    where, params = ["p.end_at > ?", "p.start_at < ?"], [start, end]
    if ids:
        where.append("p.channel_id IN (SELECT value FROM json_each(?))")
        params.append(json.dumps(ids))
    if query:
        where.append("(p.title LIKE ? OR p.description LIKE ?)")
        params += [f"%{query}%", f"%{query}%"]
    rows = db.execute(
        "SELECT p.id, p.channel_id, p.start_at, p.end_at, p.title, p.description, p.updated_at "
        "FROM epg_programs p WHERE " + " AND ".join(where) + " ORDER BY p.start_at LIMIT ?",
        (*params, limit)).fetchall()
    return [dict(r) for r in rows]


def _programme_json(r: dict) -> dict:
    return {"id": r["id"], "channel_id": r["channel_id"], "start": r["start_at"], "end": r["end_at"],
            "title": r["title"], "description": r.get("description") or ""}


async def app_guide(request: web.Request) -> web.Response:
    now = time.time()
    start = _float(request.query.get("from"), now - 3600)
    end = min(_float(request.query.get("to"), now + 86400), start + MAX_GUIDE_SPAN)
    allowed = _allowed_ids(request["viewer"])
    wanted = [int(x) for x in request.query.get("channel_ids", "").split(",") if x.strip().isdigit()]
    if allowed and wanted:
        wanted = [i for i in wanted if i in allowed] or [-1]
    try:
        rows = await _run(_db_path(request), _guide_rows, allowed, wanted or None, start, end)
    except sqlite3.OperationalError:          # no guide imported yet on this server
        rows = []
    stamp = max((r["updated_at"] for r in rows), default=0)
    etag = hashlib.sha256(f"{stamp}|{len(rows)}|{int(start) // 300}|{int(end) // 300}|{wanted}".encode()).hexdigest()[:20]
    return _etag_response(request, {"items": [_programme_json(r) for r in rows],
                                    "from": start, "to": end}, etag)


async def app_guide_now(request: web.Request) -> web.Response:
    now = time.time()
    try:
        rows = await _run(_db_path(request), _guide_rows, _allowed_ids(request["viewer"]), None, now, now + 6 * 3600)
    except sqlite3.OperationalError:
        rows = []
    out: dict[int, dict] = {}
    for r in rows:
        slot = out.setdefault(r["channel_id"], {"channel_id": r["channel_id"], "now": None, "next": None})
        if r["start_at"] <= now < r["end_at"] and slot["now"] is None:
            slot["now"] = _programme_json(r)
        elif r["start_at"] > now and slot["next"] is None:
            slot["next"] = _programme_json(r)
    items = list(out.values())
    etag = hashlib.sha256(json.dumps(items, sort_keys=True, default=str).encode()).hexdigest()[:20]
    return _delta_response(request, _scope(request), items, {"at": now}, etag, idkey="channel_id")


async def app_guide_search(request: web.Request) -> web.Response:
    q = request.query.get("q", "").strip()
    if len(q) < 2:
        return _error("VALIDATION_ERROR", "q must have at least 2 characters", 422)
    now = time.time()
    try:
        rows = await _run(_db_path(request), _guide_rows, _allowed_ids(request["viewer"]), None,
                          now - 3600, now + MAX_GUIDE_SPAN, q, 200)
    except sqlite3.OperationalError:
        rows = []
    return web.json_response({"items": [_programme_json(r) for r in rows]})


# ---------------------------------------------------------------------------
# stream status and events
# ---------------------------------------------------------------------------

def _status_db(db, now: float) -> dict:
    from .partner import CHANNELS_SQL                 # the partner's recordings do not use this server's stream
    running = db.execute("SELECT r.id, r.title, r.start_at, r.end_at, r.viewer_id, "
                         "COALESCE(c.display_name, rs.name, '') AS channel "
                         "FROM recordings r LEFT JOIN channels c ON c.id=r.channel_id "
                         "LEFT JOIN radio_stations rs ON rs.id=r.radio_id "
                         f"WHERE r.status='recording' AND r.channel_id NOT IN {CHANNELS_SQL} "
                         "ORDER BY r.start_at LIMIT 1").fetchone()
    upcoming = db.execute("SELECT r.id, r.title, r.start_at, r.end_at, r.viewer_id, "
                           "COALESCE(c.display_name, rs.name, '') AS channel "
                           "FROM recordings r LEFT JOIN channels c ON c.id=r.channel_id "
                           "LEFT JOIN radio_stations rs ON rs.id=r.radio_id "
                           f"WHERE r.status='scheduled' AND r.end_at > ? AND r.channel_id NOT IN {CHANNELS_SQL} "
                           "ORDER BY r.start_at LIMIT 1",
                          (now,)).fetchone()
    names = {r[0]: r[1] for r in db.execute("SELECT id, display_name FROM channels WHERE id IN "
                                            "(SELECT channel_id FROM recordings WHERE status IN "
                                            "('recording','scheduled'))")}
    return {"running": dict(running) if running else None, "next": dict(upcoming) if upcoming else None,
            "names": names}


async def _status(request: web.Request) -> dict:
    now = time.time()
    info = await _run(_db_path(request), _status_db, now)
    streams = request.config_dict["active_streams"].list() if "active_streams" in request.config_dict else []
    channel_names = {}
    if streams:
        rows = await _run(_db_path(request), lambda db: db.execute(
            "SELECT id, display_name FROM channels WHERE id IN (SELECT value FROM json_each(?))",
            (json.dumps([s["channel_id"] for s in streams]),)).fetchall())
        channel_names = {r[0]: r[1] for r in rows}
    stream_list = [{"kind": s["kind"], "channel_id": s["channel_id"],
                    "channel": channel_names.get(s["channel_id"], s["slug"]),
                    "since": s["since"], "client": s["user_agent"][:60],
                    "mine": s["viewer_id"] == request["viewer"]["id"]} for s in streams]
    running = info["running"]
    nxt = info["next"]
    if running or any(s["kind"] == "recorder" for s in stream_list):
        state = "recording"
    elif stream_list:
        state = "watching"
    else:
        state = "free"
    soon = bool(nxt and not running and nxt["start_at"] - now <= STARTING_SOON)

    def rec(r):
        return None if not r else {"id": r["id"], "title": r["title"], "channel": r["channel"],
                                   "start": r["start_at"], "end": r["end_at"]}
    from .recorder import storage_status
    try:
        disk = storage_status()
    except OSError:
        disk = {}
    return {"state": state, "streams": stream_list, "recording": rec(running),
            "next_recording": rec(nxt), "starting_soon": soon,
            "disk": {k: disk.get(k) for k in ("free_bytes", "reserve_bytes", "recording_space_available")},
            "at": now}


async def app_status(request: web.Request) -> web.Response:
    return web.json_response(await _status(request))


async def app_streams_status(request: web.Request) -> web.Response:
    """GET /streams/status: the provider's stream slots and what uses them (docs/API_SPLIT.md)."""
    return web.json_response(await streams_status_data(request))


async def streams_status_data(request: web.Request) -> dict:
    """The answer of GET /streams/status (also the split screen's check, app/split.py)."""
    from .stream_slots import db_total
    slots = request.config_dict.get("stream_slots")
    uses = slots.snapshot() if slots is not None else []
    ids = sorted({v for u in uses for v in u["viewer_ids"]})

    def names(db):
        return (db_total(db), {r[0]: r[1] for r in db.execute(
            "SELECT id, name FROM viewers WHERE id IN (SELECT value FROM json_each(?))", (json.dumps(ids),))})
    total, who = await _run(_db_path(request), names)
    me, manager = request["viewer"]["id"], _is_manager(request)
    out = []
    for u in uses:
        mine = me in u["viewer_ids"]
        shown = u["viewer_ids"] if manager else ([me] if mine else [])
        out.append({"kind": u["kind"], "channel_id": u["channel_id"], "channel": u["channel"], "title": u["title"],
                    "who": ", ".join(who.get(v) or f"viewer {v}" for v in shown) or None,
                    "mine": mine, "viewers": u["viewers"], "since": round(u["since"], 1), "source": "local"})
    local = {"source": "local", "name": "", "reachable": True, "total": total, "in_use": len(out),
             "free": max(0, total - len(out)), "uses": out}
    from . import partner as partner_mod
    theirs = await partner_mod.streams_status(_db_path(request))
    if theirs is None:                    # no partner: exactly as before, plus the one source
        return {"total": total, "in_use": len(out), "free": max(0, total - len(out)), "uses": out, "sources": [local]}
    sources = [local, theirs]
    return {"total": sum(x["total"] for x in sources), "in_use": sum(x["in_use"] for x in sources),
            "free": sum(x["free"] for x in sources), "uses": out + theirs["uses"], "sources": sources}


def _versions_db(db, viewer_id: int) -> dict:
    lib = db.execute("SELECT COALESCE(MAX(updated_at),0), COUNT(*) FROM recordings WHERE viewer_id=?",
                     (viewer_id,)).fetchone()
    try:
        auto = db.execute("SELECT COUNT(*), COALESCE(SUM(id * (CASE state WHEN 'skipped' THEN 3 "
                          "WHEN 'conflict' THEN 2 ELSE 1 END)),0) FROM autorecord_log").fetchone()
    except sqlite3.OperationalError:
        auto = (0, 0)
    return {"library": f"{lib[0]}:{lib[1]}", "upcoming": f"{lib[0]}:{lib[1]}:{auto[0]}:{auto[1]}"}


async def app_events(request: web.Request) -> web.StreamResponse:
    """Server-Sent Events: status, library and upcoming whenever they change."""
    resp = web.StreamResponse(headers={"Content-Type": "text/event-stream", "Cache-Control": "no-cache",
                                       "X-Accel-Buffering": "no"})
    await resp.prepare(request)
    last: dict[str, str] = {}
    last_beat = time.monotonic()
    try:
        while True:
            status = await _status(request)
            versions = await _run(_db_path(request), _versions_db, request["viewer"]["id"])
            payloads = {
                "status": json.dumps({k: v for k, v in status.items() if k not in ("at", "disk")}, sort_keys=True),
                "library": versions["library"], "upcoming": versions["upcoming"],
            }
            for event, value in payloads.items():
                if last.get(event) != value:
                    data = json.dumps(status) if event == "status" else json.dumps({"version": value})
                    await resp.write(f"event: {event}\ndata: {data}\n\n".encode())
                    last[event] = value
                    last_beat = time.monotonic()
            if time.monotonic() - last_beat >= HEARTBEAT:
                await resp.write(b": ping\n\n")
                last_beat = time.monotonic()
            await asyncio.sleep(EVENT_INTERVAL)
    except (ConnectionResetError, ConnectionError, asyncio.CancelledError):
        pass
    return resp


# ---------------------------------------------------------------------------
# recordings: library, upcoming, schedule, cancel, files
# ---------------------------------------------------------------------------

def _badges(title: str, note: str) -> list[str]:
    out = []
    if "[gedeeltelijk" in title or "[deel " in title:
        out.append("partial")
    if "[herhaling" in title:
        out.append("rerun")
    if "switched from" in (note or ""):
        out.append("channel_switched")
    return out


def _library_db(db, viewer_id: int, account_id: int):
    rows = [dict(r) for r in db.execute(
        "SELECT r.*, c.display_name AS channel FROM recordings r LEFT JOIN channels c ON c.id=r.channel_id "
        "WHERE r.viewer_id=? AND r.status='completed' ORDER BY r.start_at DESC", (viewer_id,))]
    # a radio recording has no channel: the station's name is shown instead
    names = {}
    try:
        for r in db.execute("SELECT id, name FROM radio_stations"):
            names[r["id"]] = r["name"]
    except sqlite3.OperationalError:
        pass
    for r in rows:
        if r.get("radio_id") and not r.get("channel"):
            r["channel"] = names.get(r["radio_id"], "")
    ids = [r["id"] for r in rows]
    marks = markers_mod.load_db(db, ids)
    ads = adskip_mod.load(db, ids)
    try:
        progress = {r["recording_id"]: dict(r) for r in db.execute(
            "SELECT * FROM app_progress WHERE account_id=?", (account_id,))}
    except sqlite3.OperationalError:
        progress = {}
    return rows, marks, progress, ads


async def app_library(request: web.Request) -> web.Response:
    viewer = request["viewer"]
    rows, marks, progress, ads = await _run(_db_path(request), _library_db, viewer["id"], _who(request))
    from . import partner as partner_mod
    plinks = await _run(_db_path(request), partner_mod.linked)
    public = await _public_url(request)
    homes = _home_bases()
    root = _recording_dir().resolve()
    items = []
    for r in rows:
        local = Path(r["local_path"]) if r.get("local_path") else None
        on_server = bool(local and local.is_file() and local.resolve().is_relative_to(root))
        home_name = (local.name if local else
                     r["remote_path"][5:] if str(r.get("remote_path") or "").startswith("home:") else "")
        sources = []
        if on_server:
            sources.append({"where": "server", "url": f"{public}/api/app/v1/recordings/{r['id']}/file",
                            "auth": True, "size": local.stat().st_size})
        if home_name and homes:
            # "verified": the cleanup checked srv01 has an identical copy; otherwise the
            # nightly sync has probably copied it, but the app should probe first
            verified = str(r.get("remote_path") or "").startswith("home:")
            for base in homes:
                sources.append({"where": "home", "url": f"{base}/{quote(home_name)}", "auth": False,
                                "verified": verified})
        link = plinks.get(r["id"])
        if link and link["remote_id"]:
            # on the partner server (app/partner.py): this URL (or its /media-link) sends the player there
            sources.append({"where": "partner", "url": f"{public}/api/app/v1/recordings/{r['id']}/file",
                            "auth": True, "size": link["size"]})
        if not sources:
            continue
        m = marks.get(r["id"])
        if m is None and on_server:
            m = markers_mod.read(local)
        p = progress.get(r["id"])
        items.append({
            "id": r["id"], "title": r["title"], "channel": r.get("channel") or "",
            "start": r["start_at"], "end": r["end_at"], "duration_s": r["end_at"] - r["start_at"],
            "time_zone": r.get("timezone") or "UTC", "badges": _badges(r["title"] or "", r.get("error") or ""),
            "note": r.get("error") or "", "sources": sources, "source": "partner" if link else "local",
            "markers": [{"label": x["label"], "at": x["at"], "byte": x["byte"]} for x in (m or [])],
            "ads": ads.get(r["id"], []),
            "progress": None if not p else {k: p[k] for k in ("position_s", "position_byte", "duration_s",
                                                              "watched", "updated_at")},
        })
    etag = hashlib.sha256(json.dumps(items, sort_keys=True, default=str).encode()).hexdigest()[:20]
    return _delta_response(request, _scope(request), items, {}, etag)


def _upcoming_db(db, viewer_id: int, all_viewers: bool, now: float):
    sql = ("SELECT r.id, r.title, r.channel_id, r.radio_id, r.start_at, r.end_at, r.status, r.error, r.viewer_id, "
           "c.display_name AS channel, rs.name AS radio_station, v.name AS viewer FROM recordings r "
           "LEFT JOIN channels c ON c.id=r.channel_id "
           "LEFT JOIN radio_stations rs ON rs.id=r.radio_id "
           "LEFT JOIN viewers v ON v.id=r.viewer_id "
           "WHERE r.status IN ('scheduled','recording','cancelling') AND r.end_at > ?")
    params: list = [now]
    if not all_viewers:
        sql += " AND r.viewer_id=?"
        params.append(viewer_id)
    try:
        recs = [dict(r) for r in db.execute(sql + " ORDER BY r.start_at", params)]
    except sqlite3.OperationalError:        # the radio stations table is not here (no radio on this server)
        sql = ("SELECT r.id, r.title, r.channel_id, r.radio_id, r.start_at, r.end_at, r.status, r.error, r.viewer_id, "
               "c.display_name AS channel, v.name AS viewer FROM recordings r "
               "LEFT JOIN channels c ON c.id=r.channel_id LEFT JOIN viewers v ON v.id=r.viewer_id "
               "WHERE r.status IN ('scheduled','recording','cancelling') AND r.end_at > ?")
        recs = [dict(r) for r in db.execute(sql + " ORDER BY r.start_at", params)]
    for r in recs:
        if r.get("radio_id") and not r.get("channel"):
            r["channel"] = r.get("radio_station") or ""
    try:
        logs = {r["recording_id"]: dict(r) for r in db.execute(
            "SELECT l.recording_id, l.rule_id, l.match_key, r.name AS rule FROM autorecord_log l "
            "JOIN autorecord_rules r ON r.id=l.rule_id WHERE l.recording_id IS NOT NULL")}
        rules_for_viewer = {r[0] for r in db.execute(
            "SELECT id FROM autorecord_rules WHERE viewer_id=? OR ?", (viewer_id, 1 if all_viewers else 0))}
        auto = [a for a in ar.upcoming(db, now=now)
                if not a["rec_id"] and a["rule_id"] in rules_for_viewer]
    except sqlite3.OperationalError:          # auto-record never set up on this server
        logs, auto = {}, []
    return recs, logs, auto


async def app_upcoming(request: web.Request) -> web.Response:
    now = time.time()
    all_viewers = _is_manager(request) and request.query.get("all") == "1"
    recs, logs, auto = await _run(_db_path(request), _upcoming_db, request["viewer"]["id"], all_viewers, now)
    from . import partner as partner_mod
    theirs = await asyncio.to_thread(partner_mod.channel_ids_path, _db_path(request))
    items = []
    for r in recs:
        lg = logs.get(r["id"])
        state = r["status"]
        if state == "scheduled" and (r.get("error") or "").startswith("waiting"):
            state = "waiting"
        items.append({
            "kind": "recording", "id": r["id"], "title": r["title"], "channel": r.get("channel") or "",
            "channel_id": r["channel_id"], "radio_id": r.get("radio_id") or 0,
            "start": r["start_at"], "end": r["end_at"], "state": state,
            "note": r.get("error") or "", "viewer": r.get("viewer") or "",
            "badges": _badges(r["title"] or "", r.get("error") or ""),
            "rule": {"id": lg["rule_id"], "name": lg["rule"], "key": lg["match_key"]} if lg else None,
            "can_cancel": state in ("scheduled", "waiting", "recording"),
            "can_edit": state == "scheduled",
            "source": "partner" if r["channel_id"] in theirs else "local",
        })
    for a in auto:
        items.append({
            "kind": "autorecord", "id": None, "title": a["title"], "channel": a.get("channel") or "",
            "channel_id": None, "start": a["when"], "end": a.get("end_at"), "state": a["display_status"],
            "note": a.get("note") or "", "viewer": "", "badges": [],
            "rule": {"id": a["rule_id"], "name": a["rule"], "key": a["match_key"]},
            "can_cancel": False, "can_edit": False,
        })
    items.sort(key=lambda x: x["start"] or 0)
    return web.json_response({"items": items})


async def _own_recording(request: web.Request) -> dict:
    rid = _int(request.match_info["id"])
    rec = await request.config_dict["recordings"].get(rid) if rid is not None else None
    if not rec or (rec["viewer_id"] != request["viewer"]["id"] and not _is_manager(request)):
        raise web.HTTPNotFound(text=json.dumps({"error": {"code": "NOT_FOUND", "message": "Recording not found"}}),
                               content_type="application/json")
    return rec


async def _partner_rec(request: web.Request, rec: dict) -> bool:
    """Does this recording live on the partner server (app/partner.py)?"""
    from . import partner as partner_mod
    return await asyncio.to_thread(partner_mod.is_partner_recording, _db_path(request), rec)


async def _partner_forward(request: web.Request, rec: dict, method: str, action: str = "", body=None):
    from . import partner as partner_mod
    return await partner_mod.forward(_db_path(request), rec["id"], method, action, body)


def _partner_error(status: int, answer) -> web.Response:
    """The partner's refusal as our answer (status 0: not reachable)."""
    err = answer.get("error") if isinstance(answer, dict) else None
    code = (err or {}).get("code") if isinstance(err, dict) else None
    message = (err or {}).get("message") if isinstance(err, dict) else None
    if status == 0:
        return _error(code or "PARTNER_UNREACHABLE", message or "The partner server is not reachable", 503)
    return _error(code or "PARTNER_REFUSED", message or f"The partner server said HTTP {status}",
                  status if 400 <= status < 500 else 502)


async def _partner_redirect(request: web.Request, rec: dict, kind: str) -> web.Response:
    """The player goes to the partner for the file (a signed link there): the video never passes here."""
    from . import partner as partner_mod
    query = "&".join(f"{quote(k)}={quote(v)}" for k, v in request.query.items() if k not in _LINK_PARAMS)
    url, why = await partner_mod.media_link(_db_path(request), rec["id"], kind, query)
    if not url:
        return _error("PARTNER_UNREACHABLE", why, 503)
    return web.Response(status=302, headers={"Location": url, "Cache-Control": "no-store", **_CORS})


async def app_recording_create(request: web.Request) -> web.Response:
    """Schedule: {"program_id": n} (guide entry, 5 min padding) or
    {"channel_id", "start", "end", "title"} (unix times)."""
    from .conflicts import check as check_conflict
    viewer = request["viewer"]
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    padding = 300
    if data.get("program_id") is not None:
        prog = await _run(_db_path(request), lambda db: db.execute(
            "SELECT * FROM epg_programs WHERE id=?", (_int(data["program_id"]),)).fetchone())
        if not prog:
            return _error("NOT_FOUND", "Programme not found (the guide may have changed)", 404)
        channel_id, title = prog["channel_id"], prog["title"]
        start, end = prog["start_at"] - padding, prog["end_at"] + padding
    else:
        channel_id = _int(data.get("channel_id"))
        start, end = _float(data.get("start")), _float(data.get("end"))
        title = str(data.get("title") or "")
        if channel_id is None or start is None or end is None:
            return _error("VALIDATION_ERROR", "program_id, or channel_id + start + end, is required", 422)
    allowed = _allowed_ids(viewer)
    channel = await request.config_dict["channels"].get(channel_id)
    if not channel or not channel.get("enabled") or (allowed and channel_id not in allowed):
        return _error("CHANNEL_NOT_ALLOWED", "This channel is not available to this viewer", 403)
    now = time.time()
    if end <= start or end <= now:
        return _error("VALIDATION_ERROR", "The programme has already ended", 422)
    start = max(start, now)
    limit = (24 if _is_manager(request) else 4) * 3600
    if end - start > limit:
        return _error("TOO_LONG", f"Recordings can be at most {limit // 3600} hours", 422)
    from . import partner as partner_mod
    theirs = partner_mod.is_partner_channel(channel)
    if theirs and partner_mod.get(_db_path(request)) is None:
        return _error("PARTNER_OFF", "This channel's server (the partner) is switched off", 503)
    # a partner channel is recorded by the partner: its stream, its check (below, in push)
    clash = None if theirs else await asyncio.to_thread(check_conflict, _db_path(request), channel_id, start, end)
    if clash and clash.blocking:
        return _error("RECORDING_CONFLICT", clash.message, 409)
    row = await request.config_dict["recordings"].create(viewer["id"], channel_id, title[:200], start, end,
                                                         str(data.get("time_zone") or "Europe/Amsterdam"))
    note = clash.message if clash else ""
    if theirs:
        p = partner_mod.get(_db_path(request))
        status, msg = await partner_mod.push(_db_path(request), p, row)
        if status not in (0, 201):
            await asyncio.to_thread(partner_mod.forget, _db_path(request), row["id"])
            if status == 409:
                return _error("RECORDING_CONFLICT", f"{p.name}: {msg}", 409)
            return _error("PARTNER_REFUSED", f"{p.name}: {msg}", 502)
        note = msg if status == 0 else (msg or "")
        row = await request.config_dict["recordings"].get(row["id"]) or row
    return web.json_response({"recording": {"id": row["id"], "title": row["title"], "start": row["start_at"],
                                            "end": row["end_at"], "channel_id": channel_id,
                                            "source": "partner" if theirs else "local"},
                              "note": note}, status=201)


async def app_recording_patch(request: web.Request) -> web.Response:
    from .conflicts import check as check_conflict
    rec = await _own_recording(request)
    if rec["status"] != "scheduled":
        return _error("INVALID_STATE", "Only scheduled recordings can be changed", 409)
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    start = _float(data.get("start"), rec["start_at"])
    end = _float(data.get("end"), rec["end_at"])
    limit = (24 if _is_manager(request) else 4) * 3600
    if end <= start or end - start > limit or end <= time.time():
        return _error("VALIDATION_ERROR", f"End must be after start, in the future, at most {limit // 3600} h", 422)
    if await _partner_rec(request, rec):
        status, answer = await _partner_forward(request, rec, "PATCH", "", {"start": start, "end": end,
                                                                          "title": str(data.get("title", rec["title"]))})
        if status != 200:
            return _partner_error(status, answer)
        await request.config_dict["recordings"].update(rec["id"], start_at=start, end_at=end,
                                                       title=str(data.get("title", rec["title"]))[:200])
        return web.json_response({"ok": True, "note": (answer or {}).get("note", "") if isinstance(answer, dict) else ""})
    clash = await asyncio.to_thread(check_conflict, _db_path(request), rec["channel_id"], start, end, rec["id"],
                                    rec.get("radio_id") or 0)
    if clash and clash.blocking:
        return _error("RECORDING_CONFLICT", clash.message, 409)
    await request.config_dict["recordings"].update(rec["id"], start_at=start, end_at=end,
                                                   title=str(data.get("title", rec["title"]))[:200])
    return web.json_response({"ok": True, "note": clash.message if clash else ""})


async def app_recording_cancel(request: web.Request) -> web.Response:
    """Same as the admin Cancel button: a scheduled one is removed, a running one
    is stopped by the recorder (partial file deleted); auto-record skips it.

    A radio recording is kept: it was started to keep the music, so cancelling it
    only ends it (the file is joined and stays in the library)."""
    rec = await _own_recording(request)
    if rec["status"] not in ("scheduled", "recording"):
        return _error("INVALID_STATE", "Only scheduled or running recordings can be cancelled", 409)
    store = request.config_dict["recordings"]
    if await _partner_rec(request, rec):
        status, answer = await _partner_forward(request, rec, "POST", "/cancel")
        if status not in (200, 404):
            return _partner_error(status, answer)
        skipped = await _run(_db_path(request), lambda db: ar.skip_recording(db, rec["id"], "cancelled in the app"))
        from . import partner as partner_mod
        await asyncio.to_thread(partner_mod.forget, _db_path(request), rec["id"])
        return web.json_response({"cancelled": rec["id"], "was": rec["status"], "autorecord_skipped": bool(skipped)})
    if rec.get("radio_id"):
        # a radio recording: stop it, but keep what was recorded
        return await _stop_recording(request, rec, keep=True)
    skipped = await _run(_db_path(request), lambda db: ar.skip_recording(db, rec["id"], "cancelled in the app"))
    if rec["status"] == "scheduled":
        await store.delete(rec["id"])
    else:
        await store.update(rec["id"], status="cancelling", error="cancelled in the app")
    await request.config_dict["audit"].add("recording.cancel", request["account"]["id"], request["account"]["email"],
                                           "recording", rec["id"], json.dumps({"via": "app", "skipped": skipped}),
                                           request.remote or "")
    return web.json_response({"cancelled": rec["id"], "was": rec["status"], "autorecord_skipped": bool(skipped)})


async def _stop_recording(request: web.Request, rec: dict, keep: bool = True) -> web.Response:
    """End a running recording now: the recorder joins the parts and keeps the file."""
    store = request.config_dict["recordings"]
    if rec["status"] == "scheduled":
        # it never ran: just remove it
        await store.delete(rec["id"])
        return web.json_response({"stopped": rec["id"], "was": rec["status"], "kept": False})
    await store.update(rec["id"], end_at=time.time())
    await request.config_dict["audit"].add("recording.stop", request["account"]["id"], request["account"]["email"],
                                           "recording", rec["id"], json.dumps({"via": "app", "kept": keep}),
                                           request.remote or "")
    return web.json_response({"stopped": rec["id"], "was": rec["status"], "kept": keep})


async def app_recording_stop(request: web.Request) -> web.Response:
    """POST /recordings/{id}/stop: end a running recording now and keep the file."""
    rec = await _own_recording(request)
    if rec["status"] not in ("scheduled", "recording"):
        return _error("INVALID_STATE", "Only a running recording can be stopped", 409)
    if await _partner_rec(request, rec):
        status, answer = await _partner_forward(request, rec, "POST", "/stop")
        if status not in (200, 404):
            return _partner_error(status, answer)
        from . import partner as partner_mod
        if rec["status"] == "scheduled" or status == 404:
            await asyncio.to_thread(partner_mod.forget, _db_path(request), rec["id"])
            return web.json_response({"stopped": rec["id"], "was": rec["status"], "kept": False})
        await request.config_dict["recordings"].update(rec["id"], end_at=time.time())
        return web.json_response({"stopped": rec["id"], "was": rec["status"], "kept": True})
    return await _stop_recording(request, rec, keep=True)


async def app_recording_delete(request: web.Request) -> web.Response:
    rec = await _own_recording(request)
    if rec["status"] in ("scheduled", "recording", "cancelling", "uploading"):
        return _error("INVALID_STATE", "Cancel scheduled or running recordings instead", 409)
    if await _partner_rec(request, rec):
        status, answer = await _partner_forward(request, rec, "DELETE")
        if status not in (204, 200, 404):
            return _partner_error(status, answer)
        from . import partner as partner_mod
        await asyncio.to_thread(partner_mod.forget, _db_path(request), rec["id"])
        return web.Response(status=204)
    path = Path(rec["local_path"]) if rec.get("local_path") else None
    root = _recording_dir().resolve()
    if path and path.is_file() and path.resolve().is_relative_to(root):
        path.unlink(missing_ok=True)
        markers_mod.sidecar(path).unlink(missing_ok=True)
    await request.config_dict["recordings"].delete(rec["id"])
    return web.Response(status=204)


async def app_recording_file(request: web.Request) -> web.StreamResponse:
    """The recording file, with Range; ?skip=<byte> starts it at a jump point."""
    from .media import serve_from
    rec = await _own_recording(request)
    if await _partner_rec(request, rec):
        return await _partner_redirect(request, rec, "file")
    path = Path(rec["local_path"]) if rec.get("local_path") else None
    root = _recording_dir().resolve()
    if rec["status"] != "completed" or not path or not path.is_file() or not path.resolve().is_relative_to(root):
        return _error("NOT_ON_SERVER", "This recording is not on this server (any more)", 404)
    skip = max(0, _int(request.query.get("skip"), 0))
    return await serve_from(request, path, "video/mp2t", skip)


def _range_start(header: str) -> int | None:
    """N from "bytes=N-" (open-ended ranges only; that is what players and downloaders send)."""
    m = re.fullmatch(r"\s*bytes=(\d+)-\s*", header or "")
    return int(m.group(1)) if m else None


def _current_part(local_path: str) -> Path | None:
    base = Path(local_path)
    parts = sorted(base.parent.glob(f"{base.stem}.part*.ts"),
                   key=lambda p: int(re.search(r"\.part(\d+)\.ts$", p.name).group(1)))
    return parts[-1] if parts else None


def _part_index(local_path: str) -> list:
    """The index of the recording: [[unix time, bytes], ...] (the recorder keeps it)."""
    base = Path(local_path)
    f = base.with_suffix(".index.json")
    try:
        data = json.loads(f.read_text())
        return [[float(a), int(b)] for a, b in data] if isinstance(data, list) else []
    except (OSError, ValueError, TypeError):
        return []


def _part_base(local_path: str) -> int:
    """The bytes of the parts before the current one (the index counts the whole recording)."""
    base = Path(local_path)
    parts = sorted(base.parent.glob(f"{base.stem}.part*.ts"),
                   key=lambda p: int(re.search(r"\.part(\d+)\.ts$", p.name).group(1)))
    total = 0
    for p in parts[:-1]:
        try:
            total += p.stat().st_size
        except OSError:
            pass
    return total


def _byte_at(local_path: str, at: float) -> int | None:
    """The byte of the current part at moment `at` (the index the recorder writes)."""
    index = _part_index(local_path)
    if not index:
        return None
    byte = None
    for moment, written in index:
        if moment <= at:
            byte = written
        else:
            break
    if byte is None:
        return None
    return max(0, byte - _part_base(local_path))


async def app_recording_live(request: web.Request) -> web.StreamResponse:
    """A running recording as a live stream ("tail -f"), a few seconds behind:
    watch the channel that is being recorded without a second provider stream.
    ?from=start begins at the start of the current part (rewind), ?at=<unix time>
    begins at that moment (the timeshift: a minute back).

    With ?from=start a "Range: bytes=N-" request continues at byte N (waiting
    briefly when N is just past what is written): the app downloads a running
    recording to the device and its player resumes from there, so a viewer
    can keep a buffer of everything recorded so far. The answer is 206 with an
    open-ended Content-Range (the length is not known until the recording ends)."""
    rec = await _own_recording(request)
    if await _partner_rec(request, rec):
        return await _partner_redirect(request, rec, "live")
    if rec["status"] != "recording" or not rec.get("local_path"):
        return _error("NOT_RECORDING", "This recording is not running", 409)
    store = request.config_dict["recordings"]
    part = _current_part(rec["local_path"])
    for _ in range(20):                         # ffmpeg may need a moment to create the file
        if part and part.exists():
            break
        await asyncio.sleep(0.5)
        part = _current_part(rec["local_path"])
    if not part or not part.exists():
        return _error("NOT_YET", "The recording has not written anything yet", 409)
    from_start = request.query.get("from") == "start"
    want = _range_start(request.headers.get("Range", "")) if from_start else None
    if want is None and request.query.get("at"):
        # the timeshift of a running recording: the byte at that moment (the index).
        # A moment in the future is the live edge: the file grows while we watch it.
        at = float(request.query["at"])
        want = _byte_at(rec["local_path"], at)
        if want is None or at > time.time():
            want = part.stat().st_size if part.exists() else 0
    if want:
        for _ in range(60):                     # just past the written end: wait up to 30 s
            if part.stat().st_size >= want:
                break
            await asyncio.sleep(0.5)
        else:
            return web.Response(status=416, headers={"Content-Range": "bytes */*"})
        resp = web.StreamResponse(status=206, headers={"Content-Type": "video/mp2t", "Cache-Control": "no-store",
                                                       "Accept-Ranges": "bytes", "Content-Range": f"bytes {want}-*/*"})
    else:
        resp = web.StreamResponse(headers={"Content-Type": "video/mp2t", "Cache-Control": "no-store", "Accept-Ranges": "bytes"})
    await resp.prepare(request)
    size = part.stat().st_size
    pos = want if want else 0 if from_start else max(0, size - LIVE_TAIL_BYTES) // TS_PACKET * TS_PACKET
    idle = 0.0
    try:
        f = open(part, "rb")
        try:
            f.seek(pos)
            while True:
                chunk = await asyncio.to_thread(f.read, 256 * 1024)
                if chunk:
                    await resp.write(chunk)
                    idle = 0.0
                    continue
                newer = _current_part(rec["local_path"])
                if newer and newer != part:          # recorder restarted ffmpeg: follow it
                    f.close()
                    part = newer
                    f = open(part, "rb")
                    continue
                await asyncio.sleep(0.5)
                idle += 0.5
                if idle >= 10:
                    now = await store.get(rec["id"])
                    if not now or now["status"] != "recording":
                        break
                    idle = 0.0
        finally:
            f.close()
    except (ConnectionResetError, ConnectionError, asyncio.CancelledError, FileNotFoundError):
        pass
    return resp


# ---------------------------------------------------------------------------
# watch progress
# ---------------------------------------------------------------------------

async def app_progress_put(request: web.Request) -> web.Response:
    rec = await _own_recording(request)
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    values = (_who(request), rec["id"], max(0.0, _float(data.get("position_s"), 0.0)),
              max(0, _int(data.get("position_byte"), 0)), max(0.0, _float(data.get("duration_s"), 0.0)),
              1 if data.get("watched") else 0, time.time())
    await _run(_db_path(request), lambda db: (db.execute(
        "INSERT OR REPLACE INTO app_progress (account_id, recording_id, position_s, position_byte, duration_s, "
        "watched, updated_at) VALUES (?,?,?,?,?,?,?)", values), db.commit()))
    return web.json_response({"ok": True})


async def app_progress_get(request: web.Request) -> web.Response:
    rows = await _run(_db_path(request), lambda db: [dict(r) for r in db.execute(
        "SELECT recording_id, position_s, position_byte, duration_s, watched, updated_at FROM app_progress "
        "WHERE account_id=?", (_who(request),))])
    return web.json_response({"items": rows})


# ---------------------------------------------------------------------------
# films and archived recordings on the home server (app/home_media.py)
# ---------------------------------------------------------------------------

_YEAR = re.compile(r"[\s(\-_\[]+((?:19|20)\d\d)\b\)?")
_PREFIX = re.compile(r"^[A-Z]{2,3}\s*[:|]\s*")


def vod_title(name: str) -> tuple[str, str]:
    """'NL: Coco - 2017' -> ('Coco', '2017'); 'Ne?eli Gençlik (2007) _ Türk Filmi (480p…)' -> ('Ne?eli Gençlik', '2007')."""
    t = _PREFIX.sub("", name.strip())
    if "." in t and " " not in t:                  # "Batman.Knightfall.Part.1.2026"
        t = t.replace(".", " ")
    m = ([x for x in _YEAR.finditer(t) if x.start() > 0] or [None])[-1]     # the last year: "Blade Runner 2049 (2017)"
    if m:
        return t[:m.start()].strip(" -_(|"), m.group(1)
    return t.strip(" -_|"), ""


def vod_genre(group: str) -> str:
    """'Movies: NL - Films' -> 'NL - Films'."""
    return re.sub(r"^(movies?|films?|vod)\s*[:|-]\s*", "", group or "", flags=re.I).strip() or "Films"


def _real_poster(url: str) -> str:
    """The provider's cover; a bare TMDB folder ('…/w600_and_h900_bestv2') is none. TMDB covers in
    342 px wide (78 kB instead of 150 kB: still sharp on a TV, twice as fast)."""
    if not url or not re.search(r"/[^/]+\.(jpe?g|png|webp)(\?.*)?$", url, re.I):
        return ""
    return re.sub(r"^(https://image\.tmdb\.org/t/p/)[^/]+/", r"\1w342/", url)


def provider_films(db, allowed: list[int], progress: dict, img) -> list[dict]:
    """The films of the provider in this viewer's playlist, once each (a film in two genres
    keeps the first), as Films items: kind 'provider', played via /vod/<channel id>."""
    q = (f"SELECT id, display_name, description, logo_url, upstream_path FROM channels WHERE enabled=1 "
         f"AND {_IS_FILM}")
    rows = db.execute(q + " ORDER BY id").fetchall()
    if allowed:
        # the ids are filtered here: json_each() over thousands of ids is slow on the Pi
        keep = set(allowed)
        rows = [r for r in rows if r["id"] in keep]
    out, seen = [], set()
    for r in rows:
        if r["upstream_path"] in seen:
            continue
        seen.add(r["upstream_path"])
        title, year = vod_title(r["display_name"])
        fid = f"p{r['id']}"
        p = progress.get(fid)
        poster = _real_poster(r["logo_url"] or "")
        out.append({
            "id": fid, "kind": "provider", "title": title, "year": year, "group": vod_genre(r["description"]),
            "state": "ready", "duration_s": (p or {}).get("duration_s", 0) or 0,
            "container": r["upstream_path"].rsplit(".", 1)[-1].lower() if "." in r["upstream_path"][-6:] else "",
            "vod": r["id"], "poster": img(poster) if poster else "", "sources": [], "posters": [],
            "progress": None if not p else {k: p[k] for k in ("position_s", "duration_s", "watched", "updated_at")},
        })
    return out


async def app_films(request: web.Request) -> web.Response:
    """Films and recordings from the folders set on the website (Media locations), played
    from the home server (only at home or over Tailscale), plus the provider's films that
    are in the viewer's playlist (kind 'provider', played through this server).
    "available"/"reason" are about the home server."""
    available, reason, data = True, "", None
    if not home_media.configured():
        available, reason = False, "no home server configured"
    else:
        try:
            data = await home_media.library()
        except home_media.HomeUnreachable as exc:
            available, reason = False, f"home server unreachable ({exc})"
    account = _who(request)
    public = await _public_url(request)
    db_path = _db_path(request)
    allowed = _allowed_ids(request["viewer"])

    def db_part(db):
        known = {r[0] for r in db.execute("SELECT id FROM recordings")}
        prog = {r["film_id"]: dict(r) for r in db.execute("SELECT * FROM app_film_progress WHERE account_id=?", (account,))}
        vod = provider_films(db, allowed, prog, lambda u: _img_url(public, db_path, u))
        return known, prog, vod

    known, prog, vod = await _run(db_path, db_part)
    items = (home_media.app_items(data, known, prog) if data is not None else []) + vod
    etag = hashlib.sha256(json.dumps([items, available, reason], sort_keys=True, default=str).encode()).hexdigest()[:20]
    return _delta_response(request, _scope(request), items, {"available": available, "reason": reason}, etag)


async def _vod_source(request: web.Request):
    """(provider URL, headers) of film/episode {id}, or an error response."""
    cid = _int(request.match_info["id"], 0)
    allowed = _allowed_ids(request["viewer"])
    if allowed and cid not in allowed:
        return _error("NOT_FOUND", "Unknown film", 404)

    def row(db):
        r = db.execute("SELECT c.id, c.display_name, c.connection_id, c.upstream_path, c.enabled, k.base_url, "
                       "k.auth_header FROM channels c "
                       "JOIN connections k ON k.id=c.connection_id WHERE c.id=?", (cid,)).fetchone()
        return dict(r) if r else None
    ch = await _run(_db_path(request), row)
    if not ch or not ch["enabled"] or ("/movie/" not in ch["upstream_path"] and "/series/" not in ch["upstream_path"]):
        return _error("NOT_FOUND", "Unknown film", 404)
    url = ch["upstream_path"]
    if not url.startswith(("http://", "https://")):
        url = ch["base_url"].rstrip("/") + "/" + url.lstrip("/")
    headers = {"User-Agent": request.headers.get("User-Agent", "Mozilla/5.0")}
    if ch.get("auth_header"):
        headers["Authorization"] = ch["auth_header"]
    request["vod_channel"] = ch
    return url, headers


def busy_error(exc) -> web.Response:
    """503 STREAMS_BUSY: every provider stream slot is taken (docs/API_SPLIT.md). The uses carry no names."""
    return _error("STREAMS_BUSY", exc.message, 503, total=exc.total, uses=public_uses(exc.uses))


def public_uses(uses: list[dict]) -> list[dict]:
    """StreamSlots.snapshot() without the viewer ids (for error answers)."""
    return [{"kind": u["kind"], "channel_id": u["channel_id"], "channel": u["channel"], "title": u["title"],
             "viewers": u["viewers"], "since": round(u["since"], 1)} for u in uses]


async def take_film_slot(config, ch: dict, viewer_id):
    """A provider stream slot for film/episode `ch` (one per film and viewer: the player's Range requests
    share it); None without an allocator. Raises stream_slots.StreamsBusy."""
    slots = config.get("stream_slots")
    if slots is None:
        return None
    conn = await config["connections"].get(ch["connection_id"])
    if not conn:
        return None
    return await slots.acquire(conn, kind="film", channel_id=ch["id"], channel=ch.get("display_name") or "",
                               viewer_id=viewer_id, key=("film", ch["id"], viewer_id))


async def film_slot(request: web.Request, ch: dict):
    """take_film_slot for this request, or a 503 STREAMS_BUSY response."""
    from .stream_slots import StreamsBusy
    try:
        return await take_film_slot(request.config_dict, ch, request["viewer"]["id"])
    except StreamsBusy as exc:
        return busy_error(exc)


async def app_vod_info(request: web.Request) -> web.Response:
    """GET /vod/{id}/info: the film's sound format and length; "convert": the TV needs ?audio=ac3 (vod_audio)."""
    from . import vod_audio
    src = await _vod_source(request)
    if isinstance(src, web.StreamResponse):
        return src
    slot = await film_slot(request, request["vod_channel"])
    if isinstance(slot, web.StreamResponse):      # no stream free: we cannot look now
        return web.json_response({"audio": "", "duration_s": 0, "convert": False, "known": False})
    try:
        return await vod_audio.info(request, slot.url(src[0]) if slot else src[0], src[1], _db_path(request))
    finally:
        if slot is not None:
            slot.release()


async def app_vod(request: web.Request) -> web.StreamResponse:
    """A provider film or series episode (an entry of the playlist with a …/movie/… or …/series/… link), passed through with
    Range, so the player can seek and resume. Token or signed link (/media-link). ?audio=ac3&start=S: the sound
    converted (DTS/TrueHD films on an LG TV, vod_audio)."""
    import aiohttp
    src = await _vod_source(request)
    if isinstance(src, web.StreamResponse):
        return src
    url, headers = src
    slot = await film_slot(request, request["vod_channel"])
    if isinstance(slot, web.StreamResponse):
        return slot
    if slot is None:
        return await _vod_stream(request, url, headers)
    slot.attach()
    try:
        return await _vod_stream(request, slot.url(url), headers)
    finally:
        slot.detach()
        slot.release()


async def _vod_stream(request: web.Request, url: str, headers: dict) -> web.StreamResponse:
    import aiohttp
    if request.query.get("audio") == "ac3":
        from . import vod_audio
        return await vod_audio.converted(request, url, headers)
    if request.headers.get("Range"):
        headers["Range"] = request.headers["Range"]
    session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(sock_connect=15, sock_read=60))
    try:
        up = await session.get(url, headers=headers, allow_redirects=True)
    except (aiohttp.ClientError, asyncio.TimeoutError):
        await session.close()
        return _error("UPSTREAM", "The provider does not answer", 502)
    try:
        if up.status not in (200, 206):
            return _error("UPSTREAM", f"The provider answered {up.status} (the film may be gone)", 502)
        ctype = {"mkv": "video/x-matroska", "mp4": "video/mp4", "avi": "video/x-msvideo", "ts": "video/mp2t"}.get(
            url.rsplit(".", 1)[-1].lower(), up.headers.get("Content-Type", "application/octet-stream"))
        out = web.StreamResponse(status=up.status, headers={"Content-Type": ctype, "Accept-Ranges": "bytes",
                                                             "Access-Control-Allow-Origin": "*"})
        for h in ("Content-Length", "Content-Range"):
            if h in up.headers:
                out.headers[h] = up.headers[h]
        await out.prepare(request)
        try:
            async for chunk in up.content.iter_chunked(256 * 1024):
                await out.write(chunk)
        except (ConnectionResetError, ConnectionError, asyncio.CancelledError, aiohttp.ClientError, asyncio.TimeoutError):
            pass
        return out
    finally:
        up.release()
        await session.close()


async def app_film_progress_put(request: web.Request) -> web.Response:
    film = request.match_info["id"]
    if not re.fullmatch(r"[0-9a-f]{12}|p\d+", film):
        return _error("NOT_FOUND", "Unknown film", 404)
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    values = (_who(request), film, max(0.0, _float(data.get("position_s"), 0.0)),
              max(0.0, _float(data.get("duration_s"), 0.0)), 1 if data.get("watched") else 0, time.time())
    await _run(_db_path(request), lambda db: (db.execute(
        "INSERT OR REPLACE INTO app_film_progress (account_id, film_id, position_s, duration_s, watched, updated_at) "
        "VALUES (?,?,?,?,?,?)", values), db.commit()))
    return web.json_response({"ok": True})


# ---------------------------------------------------------------------------
# radio (app/radio.py): the list from the website, now playing read here
# ---------------------------------------------------------------------------

async def app_radio(request: web.Request) -> web.Response:
    items = await _run(_db_path(request), radio_mod.stations)
    public = await _public_url(request)
    for it in items:
        it.pop("sort", None)
        it.pop("enabled", None)
        it["logo"] = f"{public}/api/app/v1/radio/{it['id']}/logo?v={radio_mod.logo_version(it)}" if it["logo_url"] else ""
    etag = hashlib.sha256(json.dumps(items, sort_keys=True).encode()).hexdigest()[:20]
    return _delta_response(request, "", items, {}, etag)


async def app_radio_logo(request: web.Request) -> web.Response:
    """The station's logo, fetched once from logo_url and kept on the server."""
    sid = _int(request.match_info["id"], 0)
    st = await _run(_db_path(request), radio_mod.get, sid)
    if not st or not st["logo_url"]:
        return _error("NOT_FOUND", "No logo", 404)
    got = await radio_mod.logo_file(st, Path(os.environ.get("TVPROXY_RADIO_LOGOS", "/var/lib/tv-proxy/radio-logos")))
    if not got:
        return _error("NOT_FOUND", "The logo could not be fetched", 404)
    path, ctype = got
    return web.FileResponse(path, headers={"Content-Type": ctype, "Cache-Control": "public, max-age=604800",
                                           "Access-Control-Allow-Origin": "*"})


async def app_radio_relay(request: web.Request) -> web.Response:
    """GET /radio/<id>/relay -> {"path": "/api/app/v1/cg/<sig>/radio/<id>"}: the station through this server, with CORS.

    For the TV's visualizer: Web Audio may only read the samples of a stream that allows it (CORS), and most
    stations do not. The relay (gcast.app_cg_radio) does; the signature is in the path because an <audio> element
    sends no Authorization header. The path is relative: the app puts its own server address in front."""
    from . import gcast as gcast_mod
    sid = _int(request.match_info["id"], 0)
    st = await _run(_db_path(request), radio_mod.get, sid)
    if not st or not st["enabled"]:
        return _error("NOT_FOUND", "Unknown station", 404)
    sig = gcast_mod.sign(_db_path(request), f"radio/{sid}")
    return web.json_response({"id": sid, "path": f"/api/app/v1/cg/{sig}/radio/{sid}"})


async def app_radio_record(request: web.Request) -> web.Response:
    """POST /radio/<id>/record {"start": unix, "end": unix} -> record the station.

    The recorder takes the station's own stream (the provider's limit of one stream at a time does
    not apply to the radio: it is a different stream). The recording is named after the song that
    was playing. Without an end time the recording goes on until the user stops it
    (POST /recordings/<id>/stop)."""
    from . import radio as radio_mod
    sid = _int(request.match_info["id"], 0)
    st = await _run(_db_path(request), radio_mod.get, sid)
    if not st or not st["enabled"]:
        return _error("NOT_FOUND", "Unknown station", 404)
    try:
        data = await request.json()
    except ValueError:
        data = {}
    now = time.time()
    start = _float(data.get("start"), now)
    end = _float(data.get("end"), 0)
    until_stopped = bool(data.get("until_stopped"))
    if until_stopped:
        # no end: the recording goes on until the user stops it. The end time here is only
        # the placeholder that the recorder looks at; the stop sets the real one.
        end = start + RADIO_UNTIL_STOPPED
    elif end <= start:
        end = start + RADIO_STANDARD_SECONDS     # the standard: an hour
    if end <= now:
        return _error("VALIDATION_ERROR", "That is in the past", 422)
    if not until_stopped:
        limit = (24 if _is_manager(request) else 4) * 3600
        if end - start > limit:
            return _error("TOO_LONG", f"Recordings can be at most {limit // 3600} hours", 422)
    from .conflicts import check as check_conflict
    clash = await asyncio.to_thread(check_conflict, _db_path(request), 0, start, end, None, sid)
    if clash and clash.blocking:
        return _error("RECORDING_CONFLICT", clash.message, 409)
    song = await radio_mod.now_playing(st["stream_url"])
    title = radio_mod.recording_title(st["name"], song)
    viewer = request["viewer"]
    row = await request.config_dict["recordings"].create(
        viewer["id"], 0, title[:200], max(start, now), end,
        str(data.get("time_zone") or "Europe/Amsterdam"), radio_id=sid)
    return web.json_response(
        {"recording": {"id": row["id"], "title": row["title"], "start": row["start_at"],
                       "end": row["end_at"], "radio_id": sid, "station": st["name"]},
         "song": song, "until_stopped": until_stopped}, status=201)


async def app_radio_now(request: web.Request) -> web.Response:
    sid = _int(request.match_info["id"], 0)
    st = await _run(_db_path(request), radio_mod.get, sid)
    if not st or not st["enabled"]:
        return _error("NOT_FOUND", "Unknown station", 404)
    title = await radio_mod.now_playing(st["stream_url"])
    if title:
        from . import more as more_mod
        await _run(_db_path(request), more_mod.remember_song, sid, title, time.time())
    return web.json_response({"id": sid, "title": title, "at": time.time()})


async def app_lyrics(request: web.Request) -> web.Response:
    """GET /lyrics?title=Artist - Title -> the song's lyrics (app/lyrics.py: LRCLIB, kept on the Pi)."""
    from . import lyrics as lyrics_mod
    title = (request.query.get("title") or "").strip()[:200]
    if not title:
        return _error("BAD_REQUEST", "Which song?", 400)
    return web.json_response(await lyrics_mod.lookup(_db_path(request), title),
                             headers={"Cache-Control": "private, max-age=3600"})


# ---------------------------------------------------------------------------
# auto-record
# ---------------------------------------------------------------------------

async def app_rules(request: web.Request) -> web.Response:
    def q(db):
        db_rules = [dict(r) for r in db.execute("SELECT * FROM autorecord_rules ORDER BY priority, id")]
        return [r | {"description": ar.describe_rule(db, r)} for r in db_rules
                if _is_manager(request) or r["viewer_id"] == request["viewer"]["id"]]
    rules = await _run(_db_path(request), q)
    return web.json_response({"items": [{k: r[k] for k in ("id", "name", "kind", "priority", "enabled",
                                                           "before_min", "after_min", "viewer_id",
                                                           "description")} for r in rules]})


async def app_rule_patch(request: web.Request) -> web.Response:
    _require_manager(request)
    rid = _int(request.match_info["id"])
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)

    def work():
        db = ar.connect(_db_path(request))
        try:
            if not db.execute("SELECT 1 FROM autorecord_rules WHERE id=?", (rid,)).fetchone():
                return None
            report = []
            if "priority" in data:
                db.execute("UPDATE autorecord_rules SET priority=? WHERE id=?", (int(data["priority"]), rid))
                db.commit()
            if "enabled" in data:
                report = ar.set_rule_enabled(db, rid, bool(data["enabled"]))
            return report
        finally:
            db.close()
    try:
        report = await asyncio.to_thread(work)
    except (TypeError, ValueError):
        return _error("VALIDATION_ERROR", "enabled (bool) and/or priority (int)", 422)
    if report is None:
        return _error("NOT_FOUND", "Rule not found", 404)
    return web.json_response({"ok": True, "report": report})


async def app_skip(request: web.Request) -> web.Response:
    """{"rule_id", "key"}: never record this programme (like `autorecord skip`)."""
    try:
        data = await request.json()
        rule_id, key = int(data["rule_id"]), str(data["key"])
    except (ValueError, KeyError, TypeError):
        return _error("VALIDATION_ERROR", "rule_id and key are required", 422)
    skip = request.path.endswith("/skip")

    def work():
        db = ar.connect(_db_path(request))
        try:
            rule = db.execute("SELECT viewer_id FROM autorecord_rules WHERE id=?", (rule_id,)).fetchone()
            if not rule:
                return "missing"
            if rule["viewer_id"] != request["viewer"]["id"] and not _is_manager(request):
                return "forbidden"
            log = db.execute("SELECT id, recording_id FROM autorecord_log WHERE rule_id=? AND match_key=?",
                             (rule_id, key)).fetchone()
            if skip:
                if log:
                    if log["recording_id"]:
                        db.execute("DELETE FROM recordings WHERE id=? AND status='scheduled'", (log["recording_id"],))
                    db.execute("UPDATE autorecord_log SET state='skipped', recording_id=NULL, note=? WHERE id=?",
                               ("skipped in the app", log["id"]))
                else:
                    db.execute("INSERT INTO autorecord_log (rule_id, match_key, first_air_at, state, note, created_at) "
                               "VALUES (?,?,?,?,?,?)", (rule_id, key, time.time(), "skipped", "skipped in the app",
                                                        time.time()))
            elif log:
                # back to "not planned": the next planner run schedules it again
                db.execute("UPDATE autorecord_log SET state='conflict', note='un-skipped' WHERE id=?", (log["id"],))
            db.commit()
            return "ok"
        finally:
            db.close()
    result = await asyncio.to_thread(work)
    if result == "missing":
        return _error("NOT_FOUND", "Rule not found", 404)
    if result == "forbidden":
        return _error("FORBIDDEN", "Not your rule", 403)
    return web.json_response({"ok": True, "skipped": skip})


async def app_autorecord_run(request: web.Request) -> web.Response:
    _require_manager(request)
    try:
        report = await asyncio.wait_for(asyncio.to_thread(ar.run, _db_path(request)), timeout=90)
    except Exception as exc:
        return _error("PLANNER_FAILED", f"{type(exc).__name__}: {exc}", 502)
    return web.json_response({"report": report})


# ---------------------------------------------------------------------------
# system (owner/admin)
# ---------------------------------------------------------------------------

_PROVIDER_CACHE: dict = {"at": 0.0, "data": None}


def _read(path: str) -> str:
    try:
        with open(path) as fh:
            return fh.read()
    except OSError:
        return ""


async def _service_state(name: str) -> str:
    try:
        proc = await asyncio.create_subprocess_exec("systemctl", "is-active", name,
                                                    stdout=asyncio.subprocess.PIPE,
                                                    stderr=asyncio.subprocess.DEVNULL)
        out, _ = await asyncio.wait_for(proc.communicate(), 5)
        return out.decode().strip() or "unknown"
    except (OSError, asyncio.TimeoutError):
        return "unknown"


def _provider_account(db_path: str) -> list[dict]:
    """Xtream account info per connection (status, expiry, connections), cached 1 h."""
    import urllib.request
    if time.time() - _PROVIDER_CACHE["at"] < 3600 and _PROVIDER_CACHE["data"] is not None:
        return _PROVIDER_CACHE["data"]
    out = []
    db = _connect(db_path)
    try:
        conns = [dict(r) for r in db.execute("SELECT name, base_url FROM connections WHERE enabled=1")]
    finally:
        db.close()
    for c in conns:
        u = urlsplit(c["base_url"])
        q = parse_qs(u.query)
        if "username" not in q or "password" not in q:
            continue
        api = (f"{u.scheme}://{u.netloc}/player_api.php?username={quote(q['username'][0])}"
               f"&password={quote(q['password'][0])}")
        try:
            req = urllib.request.Request(api, headers={"User-Agent": "VLC/3.0"})
            with urllib.request.urlopen(req, timeout=15) as resp:
                ui = json.load(resp).get("user_info", {})
            out.append({"connection": c["name"], "status": ui.get("status"),
                        "expires": _float(ui.get("exp_date")), "max_connections": _int(ui.get("max_connections")),
                        "active_connections": _int(ui.get("active_cons"))})
        except Exception as exc:
            out.append({"connection": c["name"], "status": f"unreachable ({type(exc).__name__})"})
    _PROVIDER_CACHE.update(at=time.time(), data=out)
    return out


async def app_system(request: web.Request) -> web.Response:
    _require_manager(request)
    load = _read("/proc/loadavg").split()[:3]
    temp = _int(_read("/sys/class/thermal/thermal_zone0/temp").strip())
    mem = {k: int(v.split()[0]) * 1024 for k, v in
           (line.split(":", 1) for line in _read("/proc/meminfo").splitlines() if ":" in line)
           if k in ("MemTotal", "MemAvailable")}
    disk = shutil.disk_usage(_recording_dir() if _recording_dir().exists() else "/")
    names = [n.strip() for n in os.environ.get(
        "TVPROXY_SERVICES", "tv-proxy,tv-proxy-recorder,tv-proxy-media,nginx,cloudflared").split(",") if n.strip()]
    services = dict(zip(names, await asyncio.gather(*(_service_state(n) for n in names))))
    homes = []
    for base in _home_bases():
        homes.append({"url": urlsplit(base).netloc, "reachable": await _reachable(base)})
    provider = await asyncio.to_thread(_provider_account, _db_path(request))
    return web.json_response({
        "load": [float(x) for x in load] if load else [], "cpu_temp_c": temp / 1000 if temp else None,
        "memory": {"total": mem.get("MemTotal"), "available": mem.get("MemAvailable")},
        "disk": {"total": disk.total, "free": disk.free, "used": disk.used},
        "services": services, "home": homes, "provider": provider,
        "uptime_s": _float(_read("/proc/uptime").split(" ")[0] if _read("/proc/uptime") else None),
    })


async def _reachable(base: str) -> bool:
    import aiohttp
    try:
        timeout = aiohttp.ClientTimeout(total=3)
        async with aiohttp.ClientSession(timeout=timeout) as s:
            async with s.get(f"{urlsplit(base).scheme}://{urlsplit(base).netloc}/health") as r:
                return r.status == 200
    except Exception:
        return False


# ---------------------------------------------------------------------------
# app updates (APK served by this server)
# ---------------------------------------------------------------------------

def _app_dir() -> Path:
    return Path(os.environ.get("TVPROXY_APP_DIR", "/var/lib/tv-proxy/app"))


async def app_latest(request: web.Request) -> web.Response:
    """latest.json in TVPROXY_APP_DIR: {"version": "2026.12.1", "code": 1, "file": "tvproxy-2026.12.1.apk",
    "sha256": "...", "min_code": 1, "notes": "..."}"""
    try:
        info = json.loads((_app_dir() / "latest.json").read_text())
    except (OSError, ValueError):
        return _error("NO_RELEASE", "No app release published on this server", 404)
    info["url"] = f"{await _public_url(request)}/api/app/v1/app/download/{quote(str(info.get('file', '')))}"
    return web.json_response(info)


async def app_download(request: web.Request) -> web.StreamResponse:
    name = request.match_info["file"]
    if not re.fullmatch(r"[A-Za-z0-9._-]+\.apk", name):
        raise web.HTTPNotFound()
    path = _app_dir() / name
    if not path.is_file():
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers={"Content-Type": "application/vnd.android.package-archive",
                                           "Content-Disposition": f'attachment; filename="{name}"'})


# ---------------------------------------------------------------------------
# desktop apps (Windows installer, Ubuntu .deb), published with android/../desktop/packaging/publish.sh
# ---------------------------------------------------------------------------

DESKTOP_PLATFORMS = ("windows", "linux")


def desktop_release(platform: str) -> tuple[dict | None, Path | None]:
    """latest-<platform>.json in TVPROXY_APP_DIR/desktop and the file it names."""
    if platform not in DESKTOP_PLATFORMS:
        return None, None
    base = _app_dir() / "desktop"
    try:
        info = json.loads((base / f"latest-{platform}.json").read_text())
    except (OSError, ValueError):
        return None, None
    name = str(info.get("file", ""))
    if not re.fullmatch(r"[A-Za-z0-9._-]+\.(exe|deb)", name) or not (base / name).is_file():
        return info, None
    return info, base / name


async def desktop_latest(request: web.Request) -> web.Response:
    info, path = desktop_release(request.query.get("platform", ""))
    if not info or not path:
        return _error("NO_RELEASE", "No desktop release for this platform", 404)
    info = dict(info)
    info["url"] = f"{await _public_url(request)}/api/app/v1/desktop/download/{quote(path.name)}"
    return web.json_response(info)


async def desktop_download(request: web.Request) -> web.StreamResponse:
    name = request.match_info["file"]
    for platform in DESKTOP_PLATFORMS:
        info, path = desktop_release(platform)
        if path is not None and path.name == name:
            ctype = "application/vnd.microsoft.portable-executable" if name.endswith(".exe") else "application/vnd.debian.binary-package"
            return web.FileResponse(path, headers={"Content-Type": ctype, "Content-Disposition": f'attachment; filename="{name}"'})
    raise web.HTTPNotFound()


# ---------------------------------------------------------------------------
# games: the family's own ROMs (the TV plays them with the emulator in the app)
# ---------------------------------------------------------------------------

async def app_games(request: web.Request) -> web.Response:
    """The games: the list the apps show (title, system, size, the cover)."""
    rows = await asyncio.to_thread(roms_mod.list_all, _db_path(request))
    base = await _public_url(request)
    items = []
    for row in rows:
        item = roms_mod.json_of(row)
        if item["has_cover"]:
            item["cover"] = f"{base}/api/app/v1/games/{item['id']}/cover"
        items.append(item)
    return web.json_response({"items": items})


async def _upload_bytes(field) -> bytes:
    """The bytes of an uploaded file part (aiohttp keeps them in a temp file)."""
    read = getattr(field, "read", None)
    if read is not None:
        out = read()
        if hasattr(out, "__await__"):
            return await out
        return out
    return await asyncio.to_thread(field.file.read)


async def app_games_upload(request: web.Request) -> web.Response:
    """Uploads a ROM.  Owner/admin only.  Either a multipart form (the file part
    "rom") or the raw file as the body with ?filename=<name>."""
    _require_manager(request)
    filename = str(request.query.get("filename") or "")
    title = str(request.query.get("title") or "")
    data = None
    ctype = (request.headers.get("Content-Type") or "").lower()
    if ctype.startswith("multipart/"):
        form = await request.post()
        field = form.get("rom")
        if isinstance(field, web.FileField):
            filename = filename or str(field.filename or "")
            data = await _upload_bytes(field)
        title = title or str(form.get("title") or "")
    else:
        data = await request.read()
    if not data:
        return _error("NO_FILE", "No file in the request", 400)
    try:
        row = await asyncio.to_thread(roms_mod.add, _db_path(request), data, filename, title,
                                      request["account"]["id"])
    except ValueError as exc:
        return _error("NOT_A_ROM", str(exc), 400)
    rominfo_mod.start(_db_path(request), int(row["id"]))     # the cover and the story
    return web.json_response({"game": roms_mod.json_of(row)}, status=201)


async def app_games_rom(request: web.Request) -> web.StreamResponse:
    """The ROM itself: the TV fetches it and runs it in the emulator."""
    rom_id = _int(request.match_info["id"])
    row = await asyncio.to_thread(roms_mod.get, _db_path(request), rom_id)
    if not row:
        return _error("NOT_FOUND", "Game not found", 404)
    path = roms_mod.file_for(row)
    root = roms_mod.rom_dir().resolve()
    try:
        if not path.is_file() or not path.resolve().is_relative_to(root):
            return _error("NOT_FOUND", "The game file is not on this server (any more)", 404)
    except OSError:
        return _error("NOT_FOUND", "The game file is not on this server (any more)", 404)
    return web.FileResponse(path, headers={"Content-Type": "application/octet-stream",
                                           "Cache-Control": "private, max-age=3600"})


async def app_games_cover(request: web.Request) -> web.StreamResponse:
    """The cover of a game (the picture of the box).  Public: the TV shows it
    in an <img>, which cannot send a token."""
    rom_id = _int(request.match_info["id"])
    row = await asyncio.to_thread(roms_mod.get, _db_path(request), rom_id)
    if not row:
        return _error("NOT_FOUND", "Game not found", 404)
    data, ctype = await asyncio.to_thread(roms_mod.cover_bytes, row)
    if not data:
        return _error("NOT_FOUND", "This game has no cover", 404)
    return web.Response(body=data, headers={"Content-Type": ctype,
                                           "Cache-Control": "public, max-age=86400"})


async def app_games_delete(request: web.Request) -> web.Response:
    """Removes a game.  Owner/admin only."""
    _require_manager(request)
    rom_id = _int(request.match_info["id"])
    row = await asyncio.to_thread(roms_mod.get, _db_path(request), rom_id)
    if not row:
        return _error("NOT_FOUND", "Game not found", 404)
    await asyncio.to_thread(roms_mod.remove, _db_path(request), rom_id)
    return web.json_response({"ok": True})


# ---------------------------------------------------------------------------
# sub-application
# ---------------------------------------------------------------------------

async def app_crash(request: web.Request) -> web.Response:
    """A crash report from the app (stack trace): service log and the error list."""
    try:
        report = str((await request.json()).get("report", ""))[:12000]
    except (ValueError, AttributeError):
        return _error("BAD_REQUEST", "JSON body with report expected", 400)
    dev = request["device"]
    logger.warning("app crash on device %s (%s, %s):\n%s", dev["id"], dev.get("name", ""),
                   dev.get("app_version") or "?", report)
    lines = report.splitlines()
    head = lines[0] if lines else ""
    message = next((l for l in lines[1:] if l.strip()), "crash")
    await asyncio.to_thread(errors_mod.record, _db_path(request), [{"kind": "crash", "message": message, "details": "\n".join(lines[1:]), "context": head}],
               dev, request["account"].get("email", ""))
    return web.json_response({"ok": True})


async def app_errors(request: web.Request) -> web.Response:
    """Error reports the user agreed to share (opt-in in the apps); see app/errors.py.

    {"items": [{"kind": "crash|player|network|server|app", "message", "details", "context",
                "at", "platform", "os", "app_version"}]}"""
    try:
        items = (await request.json()).get("items")
        if not isinstance(items, list):
            raise ValueError
    except (ValueError, AttributeError):
        return _error("BAD_REQUEST", "JSON body with items expected", 400)
    n = await asyncio.to_thread(errors_mod.record, _db_path(request), items, request["device"], request["account"].get("email", ""))
    return web.json_response({"ok": True, "accepted": n})


async def app_info(request: web.Request) -> web.Response:
    return web.json_response({"name": "Berrie TV App API", "version": API_VERSION,
                              "login": "/api/app/v1/login", "docs": "docs/APP_API.md"})


# ---------------------------------------------------------------------------
# the locked Adult section
# ---------------------------------------------------------------------------
# A separate part of the app, behind a PIN that is set on the website
# (Admin -> Adult). The catalogue comes from the site, but the TV never talks
# to it: this server fetches the videos and hands them to the app.

def _adult_store(request: web.Request) -> adult_mod.AdultStore:
    return request.config_dict["adult_store"]


def _adult_service(request: web.Request) -> adult_mod.AdultService:
    return request.config_dict["adult_service"]


def _adult_unlocked(request: web.Request) -> bool:
    """This device has the PIN (the key it got when it unlocked)."""
    key = request.headers.get(adult_mod.ADULT_KEY_HEADER, "")
    if not key:
        return False
    return adult_mod.unlock_valid(_db_path(request), request["device"]["id"], key)


def _adult_item_json(row: dict, public: str, db_path: str) -> dict:
    poster = row.get("poster_url") or ""
    return {
        "id": row["id"],
        "title": row.get("title") or "",
        "duration_s": row.get("duration_s") or 0,
        "category": row.get("category_id") or "",
        "poster": _img_url(public, db_path, poster) if poster else "",
    }


async def app_adult(request: web.Request) -> web.Response:
    """GET /adult: is the section there, is this device unlocked, and the categories."""
    store = _adult_store(request)
    categories = await store.categories(enabled_only=True)
    unlocked = _adult_unlocked(request)
    return web.json_response({
        "available": bool(categories) and await store.pin_set(),
        "unlocked": unlocked,
        "categories": [{"id": c["id"], "name": c["name"], "count": c["item_count"]}
                       for c in categories] if unlocked else [],
    })


# Wrong adult PINs, across all devices: the PIN is one setting for the whole server, so a
# per-device limit would let an attacker spread guesses over devices. 5 per 10 minutes.
_ADULT_WRONG: list[float] = []
ADULT_WRONG_MAX, ADULT_WRONG_WINDOW = 5, 600


async def _adult_check_pin(request: web.Request, pin: str, message: str) -> web.Response | None:
    """None when the PIN is right; else the error answer (WRONG_PIN, or PIN_LOCKED when rate limited)."""
    now = time.time()
    _ADULT_WRONG[:] = [t for t in _ADULT_WRONG if now - t < ADULT_WRONG_WINDOW]
    if len(_ADULT_WRONG) >= ADULT_WRONG_MAX:
        return _error("PIN_LOCKED", "Too many wrong PINs: try again in 10 minutes", 429)
    if await _adult_store(request).check_pin(pin):
        return None
    _ADULT_WRONG.append(time.time())
    return _error("WRONG_PIN", message, 403)


async def app_adult_unlock(request: web.Request) -> web.Response:
    """POST /adult/unlock {"pin": "1234"} -> the key this device keeps."""
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "The request body must be JSON", 400)
    if family._from_kid(request):
        return _error("FORBIDDEN", "Not from a kids profile", 403)
    if bad := await _adult_check_pin(request, str(data.get("pin") or ""), "That PIN is not right"):
        return bad
    key = adult_mod.make_unlock_key(_db_path(request), request["device"]["id"])
    return web.json_response({"key": key, "expires": int(key.split(".")[0])})


async def app_adult_pin(request: web.Request) -> web.Response:
    """POST /adult/pin {"old": "1234", "new": "5678"}: change the PIN from the app (the old one is needed)."""
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "The request body must be JSON", 400)
    if not _is_manager(request) or family._from_kid(request):
        return _error("FORBIDDEN", "Only an owner or admin can change the PIN", 403)
    store = _adult_store(request)
    if await store.pin_set():
        if bad := await _adult_check_pin(request, str(data.get("old") or ""), "The current PIN is not right"):
            return bad
    if not await store.set_pin(str(data.get("new") or "")):
        return _error("BAD_PIN", "The new PIN must be %d digits" % adult_mod.PIN_LENGTH, 400)
    return web.json_response({"ok": True})


async def app_adult_items(request: web.Request) -> web.Response:
    """GET /adult/items?category=<id>&page=1: the videos in a category."""
    if not _adult_unlocked(request):
        return _error("LOCKED", "The Adult section is locked", 403)
    category_id = request.query.get("category") or ""
    try:
        page = max(1, int(request.query.get("page") or 1))
    except ValueError:
        page = 1
    store = _adult_store(request)
    category = await store.category(category_id)
    if not category or not category.get("enabled"):
        return _error("NOT_FOUND", "Unknown category", 404)
    rows = await store.items(category_id, adult_mod.PER_CATEGORY, (page - 1) * adult_mod.PER_CATEGORY)
    if not rows and page == 1:
        asyncio.create_task(_adult_service(request).preload([category_id]))
    public = await _public_url(request)
    db_path = _db_path(request)
    return web.json_response({"category": {"id": category["id"], "name": category["name"]},
                              "items": [_adult_item_json(r, public, db_path) for r in rows],
                              "total": category.get("item_count") or len(rows)})


async def app_adult_search(request: web.Request) -> web.Response:
    """GET /adult/search?q=...: the videos whose title matches."""
    if not _adult_unlocked(request):
        return _error("LOCKED", "The Adult section is locked", 403)
    query = (request.query.get("q") or "").strip()
    if len(query) < 2:
        return web.json_response({"items": []})
    rows = await _adult_store(request).search(query)
    public = await _public_url(request)
    db_path = _db_path(request)
    return web.json_response({"items": [_adult_item_json(r, public, db_path) for r in rows]})


async def app_adult_refresh(request: web.Request) -> web.Response:
    """POST /adult/refresh {"category": "<id>"}: fill a category with 100 videos again."""
    if not _adult_unlocked(request):
        return _error("LOCKED", "The Adult section is locked", 403)
    try:
        data = await request.json()
    except ValueError:
        data = {}
    category_id = str(data.get("category") or "")
    store = _adult_store(request)
    if category_id:
        category = await store.category(category_id)
        if not category or not category.get("enabled"):
            return _error("NOT_FOUND", "Unknown category", 404)
        ids = [category_id]
    else:
        if not _is_manager(request):
            return _error("FORBIDDEN", "Only an owner or admin can refresh everything", 403)
        ids = [c["id"] for c in await store.categories(enabled_only=True)]
    service = _adult_service(request)
    report = {"categories": 0, "videos": 0, "failed": []}
    try:
        await service.refresh_categories()
    except Exception as exc:
        report["failed"].append("categories (%s)" % type(exc).__name__)
    report.update(await service.preload(ids))
    return web.json_response(report, status=200)


async def app_adult_stream(request: web.Request) -> web.StreamResponse:
    """GET /adult/stream/<id>: the video itself, with Range so the TV can seek."""
    item_id = int(request.match_info["id"])
    if not _adult_unlocked(request) and _signed_device_id(request, "/adult/stream/%d" % item_id) is None:
        return _error("LOCKED", "The Adult section is locked", 403)
    service = _adult_service(request)
    url = await service.stream_url(item_id)
    if not url:
        return _error("NOT_FOUND", "This video cannot be played (it may be gone)", 404)
    headers = {"User-Agent": "Mozilla/5.0", "Referer": adult_mod.BASE + "/"}
    if request.headers.get("Range"):
        headers["Range"] = request.headers["Range"]
    session = await _adult_service(request).site.session()
    try:
        up = await session.get(url, headers=headers, allow_redirects=True)
    except Exception:
        return _error("UPSTREAM", "The site does not answer", 502)
    if up.status not in (200, 206):
        up.release()
        return _error("UPSTREAM", "The site answered %s" % up.status, 502)
    out = web.StreamResponse(status=up.status, headers={
        "Content-Type": up.headers.get("Content-Type", "video/mp4"),
        "Accept-Ranges": "bytes",
        "Access-Control-Allow-Origin": "*",
    })
    for h in ("Content-Length", "Content-Range"):
        if h in up.headers:
            out.headers[h] = up.headers[h]
    await out.prepare(request)
    try:
        async for chunk in up.content.iter_chunked(256 * 1024):
            await out.write(chunk)
    except (ConnectionResetError, ConnectionError, asyncio.CancelledError, aiohttp.ClientError):
        pass
    finally:
        up.release()
    return out


async def app_adult_download(request: web.Request) -> web.Response:
    """POST /adult/download/<id>: fetch the video to the Pi. GET: how far it is.

    The device downloads the file from the Pi afterwards (the address of the site is short
    lived and the device does not have the key of the section)."""
    if not _adult_unlocked(request):
        return _error("LOCKED", "The Adult section is locked", 403)
    item_id = int(request.match_info["id"])
    service = _adult_service(request)
    state = await service.download_state(item_id)
    if request.method == "POST":
        if state.get("state") == "done":
            return web.json_response(state)         # it is on the server already
        asyncio.create_task(service.start_download(item_id))
        return web.json_response({"state": "downloading"})
    return web.json_response(state)


async def app_adult_file(request: web.Request) -> web.StreamResponse:
    """GET /adult/file/<id>: the video that was downloaded to the Pi (with Range)."""
    item_id = int(request.match_info["id"])
    service = _adult_service(request)
    path = service.download_path(item_id)
    if not path.exists() or path.stat().st_size == 0:
        return _error("NOT_FOUND", "This video is not on the server (yet)", 404)
    if not _adult_unlocked(request) and _signed_device_id(request, "/adult/file/%d" % item_id) is None:
        return _error("LOCKED", "The Adult section is locked", 403)
    size = path.stat().st_size
    start, end = None, size - 1
    rng = request.headers.get("Range") or ""
    m = re.match(r"\s*bytes=(\d+)-(\d*)", rng)
    if m:
        start = min(int(m.group(1)), max(0, size - 1))
        if m.group(2):
            end = min(int(m.group(2)), size - 1)
    headers = {"Accept-Ranges": "bytes", "Access-Control-Allow-Origin": "*"}
    if start is not None:
        headers["Content-Range"] = "bytes %d-%d/%d" % (start, end, size)
    resp = web.StreamResponse(status=206 if start is not None else 200, headers=headers)
    resp.content_type = "video/mp4"
    resp.content_length = end - (start or 0) + 1
    await resp.prepare(request)
    try:
        with open(path, "rb") as f:
            f.seek(start or 0)
            while True:
                chunk = f.read(256 * 1024)
                if not chunk:
                    break
                await resp.write(chunk)
                if end < size - 1 and f.tell() > end:
                    break
    except (ConnectionResetError, ConnectionError, asyncio.CancelledError):
        pass
    return resp


def init_schema(db_path: str) -> None:
    ar.connect(db_path).close()                 # auto-record tables (also on servers without rules)
    adult_mod.init_schema(db_path)              # the Adult section
    from . import radio as radio_mod
    rdb = sqlite3.connect(db_path, timeout=10)
    try:
        radio_mod.ensure(rdb)                   # the radio stations (and their table)
    finally:
        rdb.close()
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.executescript(SCHEMA)
        db.execute(markers_mod.DB_SCHEMA)
        db.executescript(errors_mod.SCHEMA)
        tmdb_mod.init_schema(db)
        from . import sport as sport_mod
        sport_mod.ensure(db)
        from . import more as more_mod
        more_mod.init_schema(db)
        db.commit()
    finally:
        db.close()


def make_app_api(stores: dict) -> web.Application:
    init_schema(stores["recordings"].path)
    roms_mod.init_schema(stores["recordings"].path)
    app = web.Application(middlewares=[cors_middleware, app_auth_middleware],
                          client_max_size=16 * 1024 * 1024)   # a ROM upload (up to 8 MB)
    app.on_response_prepare.append(_cors_headers)
    from . import audio as audio_mod
    app["audio_sessions"] = audio_mod.AudioSessions()
    r = app.router
    r.add_get("/audio/live/{id}", audio_mod.app_audio_live)
    from . import gcast as gcast_mod
    app["gcast"] = gcast_mod.CastManager()
    app["radio_viz"] = {}                       # the TV radio visualizer's meters (radio_viz)
    app["radio_shift"] = {}                     # the TV radio's buffers (pause & rewind, radio_shift)
    from . import timeshift as timeshift_mod
    app["timeshift"] = timeshift_mod.Timeshift()   # pause & rewind live TV (timeshift)

    async def _close_timeshift(a):
        await a["timeshift"].close()
    app.on_cleanup.append(_close_timeshift)
    app.on_cleanup.append(gcast_mod.on_cleanup)
    r.add_post("/cast/google", gcast_mod.app_cast_google)
    r.add_get(r"/cg/{sig:\d+-[0-9a-f]{32}}/radio/{id:\d+}", gcast_mod.app_cg_radio)
    r.add_get(r"/cg/{sig:\d+-[0-9a-f]{32}}/radio/{id:\d+}/viz", gcast_mod.app_cg_radio_viz)
    r.add_get(r"/cg/{sig:\d+-[0-9a-f]{32}}/{session:[0-9a-f]{16}}/{name}", gcast_mod.app_cg_file)
    r.add_get("", app_info)
    r.add_get("/", app_info)
    r.add_post("/login", app_login)
    r.add_post("/logout", app_logout)
    r.add_get("/devices", app_devices)
    r.add_delete("/devices/{id}", app_device_delete)
    r.add_get("/me", app_me)
    r.add_put("/me/viewer", app_me_viewer)
    r.add_get("/viewers", app_viewers)
    r.add_get("/channels", app_channels)
    r.add_get("/favorites", app_favorites)
    r.add_put("/favorites", app_favorites)
    r.add_get("/guide", app_guide)
    r.add_get("/guide/now", app_guide_now)
    r.add_get("/guide/search", app_guide_search)
    r.add_get("/status", app_status)
    r.add_get("/streams/status", app_streams_status)
    r.add_get("/events", app_events)
    r.add_get("/library", app_library)
    r.add_get("/upcoming", app_upcoming)
    r.add_post("/recordings", app_recording_create)
    r.add_patch("/recordings/{id}", app_recording_patch)
    r.add_delete("/recordings/{id}", app_recording_delete)
    r.add_post("/recordings/{id}/cancel", app_recording_cancel)
    r.add_post("/recordings/{id}/stop", app_recording_stop)
    r.add_get("/recordings/{id}/file", app_recording_file)
    r.add_get("/recordings/{id}/live", app_recording_live)
    r.add_put("/progress/{id}", app_progress_put)
    r.add_get("/progress", app_progress_get)
    r.add_get("/films", app_films)
    r.add_get("/radio", app_radio)
    r.add_get("/radio/{id}/now", app_radio_now)
    r.add_post("/radio/{id}/record", app_radio_record)
    r.add_get("/lyrics", app_lyrics)
    from . import follow as follow_mod
    follow_mod.routes(r)
    from . import family as family_mod
    family_mod.routes(r)
    from . import assistant as assistant_mod
    assistant_mod.routes(r)
    from . import taste as taste_mod
    taste_mod.routes(r)
    from . import sport as sport_mod
    sport_mod.routes(r)
    from . import ratings as ratings_mod
    ratings_mod.routes(r)
    from . import taste_talk as taste_talk_mod
    taste_talk_mod.routes(r)
    from . import taste_ask as taste_ask_mod
    taste_ask_mod.routes(r)
    from . import recommend as recommend_mod
    recommend_mod.routes(r)
    from . import weekly_pick as weekly_pick_mod, review as review_mod
    weekly_pick_mod.routes(r)
    review_mod.routes(r)
    r.add_get("/radio/{id}/relay", app_radio_relay)
    r.add_get("/radio/{id}/logo", app_radio_logo)
    r.add_get("/img/{sig}", app_img)
    r.add_put("/films/{id}/progress", app_film_progress_put)
    r.add_get("/vod/{id}", app_vod)
    # the converted film (AC3) as MPEG-TS: the LG picks its demuxer by the extension ("Format error" without it)
    r.add_get("/vod/{id}/film.ts", app_vod)
    r.add_get("/vod/{id}/info", app_vod_info)
    from .timeshift import app_timeshift_keep, app_timeshift_drop, app_timeshift_stream
    r.add_post("/timeshift/{id}", app_timeshift_keep)
    r.add_delete("/timeshift/{id}", app_timeshift_drop)
    r.add_get("/timeshift/{id}/stream", app_timeshift_stream)
    from . import today as today_mod
    r.add_get("/series", today_mod.app_series)
    r.add_get("/continue", today_mod.app_continue)
    r.add_get("/today", today_mod.app_today)
    today_mod.routes(r)
    r.add_get("/autorecord/rules", app_rules)
    r.add_patch("/autorecord/rules/{id}", app_rule_patch)
    r.add_post("/autorecord/skip", app_skip)
    r.add_post("/autorecord/unskip", app_skip)
    r.add_post("/autorecord/run", app_autorecord_run)
    r.add_get("/system", app_system)
    r.add_post("/crash", app_crash)
    r.add_post("/errors", app_errors)
    r.add_get("/app/latest", app_latest)
    r.add_get("/app/download/{file}", app_download)
    r.add_get("/media-link", app_media_link)
    r.add_get("/live-link/{id}", app_live_link)            # docs/PARTNER.md
    from . import split as split_mod
    app["composer"] = compose_mod.Composer()                # two screens in one video (the partner's side)

    async def _close_composer(a):
        await a["composer"].close()
    app.on_cleanup.append(_close_composer)
    compose_mod.routes(r)
    split_mod.routes(r)                                     # the TV's split screen (the leading server's side)
    r.add_get("/recordings/state", app_recordings_state)
    r.add_get("/adult", app_adult)
    r.add_post("/adult/unlock", app_adult_unlock)
    r.add_post("/adult/pin", app_adult_pin)
    r.add_get("/adult/items", app_adult_items)
    r.add_get("/adult/search", app_adult_search)
    r.add_post("/adult/refresh", app_adult_refresh)
    r.add_get("/adult/stream/{id}", app_adult_stream)
    r.add_route("*", "/adult/download/{id}", app_adult_download)
    r.add_get("/adult/file/{id}", app_adult_file)
    from . import more as more_mod
    more_mod.routes(r)
    r.add_get("/desktop/latest", desktop_latest)
    r.add_get("/desktop/download/{file}", desktop_download)
    r.add_get("/games", app_games)
    r.add_post("/games", app_games_upload)
    r.add_get("/games/{id}/rom", app_games_rom)
    r.add_get("/games/{id}/cover", app_games_cover)
    r.add_delete("/games/{id}", app_games_delete)
    return app
