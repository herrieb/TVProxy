"""The locked Adult section: the categories, the videos in them, and the stream.

The TV cannot reach the site itself: the Pi fetches the catalogue and the
video, and the app plays it through this server (the same way the provider's
films are played).

Everything is kept in SQLite: the categories the website allows, 100 videos
per category, and the address of the stream (it expires, so it is fetched
again when it gets old).

The lock: a PIN set on the website (Admin -> Adult). The app asks for it once
and gets a signed key; every adult request needs that key.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import html
import json
import logging
import re
import sqlite3
import ssl
import time
from pathlib import Path
from typing import Optional

import aiohttp

from .stores import hash_password, verify_password


SOURCE = "pornhub"
ADULT_KEY_HEADER = "X-Adult-Key"
BASE = "https://www.pornhub.com"
PER_CATEGORY = 100
REQUEST_GAP = 3.0
REQUEST_TIMEOUT = 30
STREAM_TTL = 3600
logger = logging.getLogger("tvproxy.adult")

USER_AGENT = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
UNLOCK_TTL = 12 * 3600
PIN_LENGTH = 4


SCHEMA = """
CREATE TABLE IF NOT EXISTS adult_categories (
    id          TEXT PRIMARY KEY,
    source      TEXT NOT NULL,
    name        TEXT NOT NULL,
    poster_url  TEXT NOT NULL DEFAULT '',
    enabled     INTEGER NOT NULL DEFAULT 0,
    sort_order  INTEGER NOT NULL DEFAULT 0,
    updated_at  REAL NOT NULL
);

CREATE TABLE IF NOT EXISTS adult_items (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    source       TEXT NOT NULL,
    source_id    TEXT NOT NULL,
    category_id  TEXT NOT NULL,
    title        TEXT NOT NULL,
    duration_s   INTEGER NOT NULL DEFAULT 0,
    poster_url   TEXT NOT NULL DEFAULT '',
    position     INTEGER NOT NULL DEFAULT 0,
    stream_url   TEXT NOT NULL DEFAULT '',
    stream_at    REAL NOT NULL DEFAULT 0,
    download_state TEXT NOT NULL DEFAULT '',
    download_bytes INTEGER NOT NULL DEFAULT 0,
    download_total INTEGER NOT NULL DEFAULT 0,
    created_at   REAL NOT NULL,
    updated_at   REAL NOT NULL,
    UNIQUE(source, source_id)
);
CREATE INDEX IF NOT EXISTS adult_items_category_idx ON adult_items(category_id, position);

CREATE TABLE IF NOT EXISTS adult_settings (
    key        TEXT PRIMARY KEY,
    value      TEXT NOT NULL,
    updated_at REAL NOT NULL
);
"""


def connect(db_path: str) -> sqlite3.Connection:
    conn = sqlite3.connect(db_path, timeout=10.0, isolation_level=None)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA foreign_keys=ON")
    return conn


def init_schema(db_path: str) -> None:
    conn = connect(db_path)
    try:
        conn.executescript(SCHEMA)
        cols = {r[1] for r in conn.execute("PRAGMA table_info(adult_items)")}
        if "download_state" not in cols:      # the downloads (the video on the Pi)
            conn.execute("ALTER TABLE adult_items ADD COLUMN download_state TEXT NOT NULL DEFAULT ''")
        for col, ddl in (("download_bytes", "INTEGER NOT NULL DEFAULT 0"),
                          ("download_total", "INTEGER NOT NULL DEFAULT 0")):
            if col not in cols:
                conn.execute("ALTER TABLE adult_items ADD COLUMN %s %s" % (col, ddl))
        conn.commit()
    finally:
        conn.close()


# ---------------------------------------------------------------------------
# the site: what is on it
# ---------------------------------------------------------------------------


def parse_categories(text: str) -> list[dict]:
    """The category list: <li class="catPic" data-category="98"> <a href="/video?c=98" alt="Arab">."""
    out = []
    for m in re.finditer(r"<li([^>]*)>", text):
        attrs = m.group(1)
        if "catPic" not in attrs:
            continue
        cid = re.search(r'data-category="(\d+)"', attrs)
        if not cid:
            continue
        rest = text[m.end():m.end() + 2500]
        name = re.search(r'<a[^>]*alt="([^"]+)"', rest)
        poster = re.search(r'<img[^>]*src="(https://[^"]+)"', rest)
        if not name:
            continue
        out.append({"id": cid.group(1), "name": html.unescape(name.group(1)).strip(),
                    "poster_url": poster.group(1) if poster else ""})
    return out


def parse_videos(text: str) -> list[dict]:
    """The videos on a listing page: the vkey, the title, the picture and the length."""
    out = []
    for m in re.finditer(r'data-video-vkey="([a-f0-9]+)"', text):
        vkey = m.group(1)
        block = text[m.start():m.start() + 6000]
        title = re.search(r'title="([^"]{2,240})"', block)
        poster = re.search(r'<img[^>]+src="(https://[^"]+)"', block)
        duration = re.search(r'class="duration">([^<]{1,10})<', block)
        if not title:
            continue
        out.append({"source_id": vkey, "title": html.unescape(title.group(1)).strip(),
                    "poster_url": poster.group(1) if poster else "",
                    "duration_s": parse_duration(duration.group(1) if duration else "")})
    return out


def parse_duration(text: str) -> int:
    """'12:34' or '1:02:03' -> seconds."""
    parts = [int(p) for p in re.findall(r"\d+", text or "")[:3]]
    if not parts:
        return 0
    while len(parts) < 3:
        parts.insert(0, 0)
    return parts[0] * 3600 + parts[1] * 60 + parts[2]


def _json_array(text: str, key: str) -> list:
    """The JSON array after "key": [...] (string-aware, so brackets in it do not confuse)."""
    at = text.find('"%s"' % key)
    if at < 0:
        return []
    start = text.find("[", at)
    if start < 0:
        return []
    depth = 0
    in_string = False
    escaped = False
    for i in range(start, len(text)):
        c = text[i]
        if in_string:
            if escaped:
                escaped = False
            elif c == "\\":
                escaped = True
            elif c == '"':
                in_string = False
            continue
        if c == '"':
            in_string = True
        elif c == "[":
            depth += 1
        elif c == "]":
            depth -= 1
            if depth == 0:
                try:
                    return json.loads(text[start:i + 1])
                except ValueError:
                    return []
    return []


def parse_media_token(text: str) -> str:
    """The address that hands out the real video files (the progressive mp4s)."""
    for d in _json_array(text, "mediaDefinitions"):
        if str(d.get("format", "")).lower() == "mp4" and d.get("videoUrl"):
            return str(d["videoUrl"]).replace("\\/", "/")
    return ""


def parse_media_files(payload: str) -> list[dict]:
    """The files behind the token: the mp4s with their size."""
    try:
        data = json.loads(payload)
    except ValueError:
        return []
    if not isinstance(data, list):
        return []
    return [d for d in data if isinstance(d, dict) and d.get("videoUrl")]


def pick_best_mp4(definitions: list[dict]) -> str:
    """The largest progressive mp4: the TV's own player cannot do HLS."""
    mp4s = [d for d in definitions if str(d.get("format", "")).lower() == "mp4"]
    if not mp4s:
        return ""
    best = max(mp4s, key=lambda d: d.get("height") or 0)
    return str(best.get("videoUrl") or "").replace("\\/", "/")


class Site:
    """The site itself. One request at a time, with a gap between them.

    The site is not built for this: it blocks a burst of requests, so every
    call waits for the one before it and the pictures are kept for a while.
    """

    def __init__(self, base: str = BASE):
        self.base = base
        self._session: Optional[aiohttp.ClientSession] = None
        self._lock = asyncio.Lock()
        self._last = 0.0

    async def session(self) -> aiohttp.ClientSession:
        if self._session is None or self._session.closed:
            # the site answers 410 to aiohttp's own ssl context, so it gets one of ours
            connector = aiohttp.TCPConnector(ssl=ssl.create_default_context(), limit=4)
            self._session = aiohttp.ClientSession(
                timeout=aiohttp.ClientTimeout(total=REQUEST_TIMEOUT),
                headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                                         "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                         "Accept-Language": "en-US,en;q=0.9",
                         "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"},
                cookie_jar=aiohttp.CookieJar(unsafe=True),
                connector=connector,
            )
        return self._session

    async def close(self) -> None:
        if self._session and not self._session.closed:
            await self._session.close()
        self._session = None

    async def get(self, path: str, referer: str = "") -> str:
        async with self._lock:
            wait = REQUEST_GAP - (time.time() - self._last)
            if wait > 0:
                await asyncio.sleep(wait)
            session = await self.session()
            headers = {"Referer": referer} if referer else {}
            url = path if path.startswith("http") else self.base + path
            try:
                async with session.get(url, headers=headers) as resp:
                    self._last = time.time()
                    if resp.status != 200:
                        raise RuntimeError("the site answered %s" % resp.status)
                    return await resp.text()
            except aiohttp.ClientError as exc:
                self._last = time.time()
                raise RuntimeError("the site did not answer: %s" % type(exc).__name__) from exc

    async def categories(self) -> list[dict]:
        return parse_categories(await self.get("/categories"))

    async def videos(self, category_id: str, limit: int = PER_CATEGORY) -> list[dict]:
        out: list[dict] = []
        seen = set()
        for page in range(1, 6):
            path = "/video?c=%s" % category_id
            if page > 1:
                path += "&page=%d" % page
            try:
                text = await self.get(path, referer=self.base + "/categories")
            except RuntimeError:
                break
            items = parse_videos(text)
            if not items:
                break
            for item in items:
                if item["source_id"] in seen:
                    continue
                seen.add(item["source_id"])
                out.append(item)
            if len(out) >= limit:
                break
        return out[:limit]

    async def resolve(self, source_id: str) -> str:
        """Where the video is now: the biggest progressive mp4."""
        text = await self.get("/view_video.php?viewkey=%s" % source_id, referer=self.base + "/")
        token = parse_media_token(text)
        if not token:
            return ""
        payload = await self.get(token, referer=self.base + "/")
        return pick_best_mp4(parse_media_files(payload))


# ---------------------------------------------------------------------------
# the store
# ---------------------------------------------------------------------------


class AdultStore:
    """The catalogue in SQLite: the categories, the videos and the PIN."""

    def __init__(self, db_path: str):
        self.db_path = db_path
        init_schema(db_path)

    def _run(self, fn, *args):
        def work():
            conn = connect(self.db_path)
            try:
                return fn(conn, *args)
            finally:
                conn.close()
        return asyncio.to_thread(work)

    async def categories(self, enabled_only: bool = False) -> list[dict]:
        def _do(conn):
            sql = ("SELECT c.*, (SELECT COUNT(*) FROM adult_items i WHERE i.category_id=c.id) AS item_count "
                   "FROM adult_categories c")
            if enabled_only:
                sql += " WHERE c.enabled=1"
            sql += " ORDER BY c.sort_order, c.name"
            return [dict(r) for r in conn.execute(sql).fetchall()]
        return await self._run(_do)

    async def category(self, category_id: str) -> Optional[dict]:
        def _do(conn):
            row = conn.execute("SELECT * FROM adult_categories WHERE id=?", (category_id,)).fetchone()
            return dict(row) if row else None
        return await self._run(_do)

    async def set_enabled(self, category_ids: list[str], enabled: bool) -> int:
        def _do(conn):
            now = time.time()
            n = 0
            for cid in category_ids:
                n += conn.execute("UPDATE adult_categories SET enabled=?, updated_at=? WHERE id=?",
                                  (1 if enabled else 0, now, cid)).rowcount
            return n
        return await self._run(_do)

    async def upsert_categories(self, categories: list[dict]) -> int:
        def _do(conn):
            now = time.time()
            n = 0
            for index, cat in enumerate(categories):
                row = conn.execute("SELECT enabled FROM adult_categories WHERE id=?", (cat["id"],)).fetchone()
                enabled = row["enabled"] if row else 0
                conn.execute(
                    "INSERT INTO adult_categories (id, source, name, poster_url, enabled, sort_order, updated_at) "
                    "VALUES (?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET name=excluded.name, "
                    "poster_url=excluded.poster_url, sort_order=excluded.sort_order, updated_at=excluded.updated_at",
                    (cat["id"], SOURCE, cat["name"], cat.get("poster_url", ""), enabled, index, now))
                n += 1
            return n
        return await self._run(_do)

    async def upsert_items(self, category_id: str, items: list[dict]) -> int:
        def _do(conn):
            now = time.time()
            n = 0
            for position, item in enumerate(items):
                conn.execute(
                    "INSERT INTO adult_items (source, source_id, category_id, title, duration_s, poster_url, "
                    "position, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?) "
                    "ON CONFLICT(source, source_id) DO UPDATE SET title=excluded.title, "
                    "duration_s=excluded.duration_s, poster_url=excluded.poster_url, "
                    "position=excluded.position, updated_at=excluded.updated_at",
                    (SOURCE, item["source_id"], category_id, item.get("title", ""),
                     item.get("duration_s", 0), item.get("poster_url", ""), position, now, now))
                n += 1
            return n
        return await self._run(_do)

    async def items(self, category_id: str, limit: int = PER_CATEGORY, offset: int = 0) -> list[dict]:
        def _do(conn):
            rows = conn.execute(
                "SELECT * FROM adult_items WHERE category_id=? ORDER BY position, id LIMIT ? OFFSET ?",
                (category_id, limit, offset)).fetchall()
            return [dict(r) for r in rows]
        return await self._run(_do)

    async def count(self, category_id: str) -> int:
        def _do(conn):
            return conn.execute("SELECT COUNT(*) FROM adult_items WHERE category_id=?",
                                (category_id,)).fetchone()[0]
        return await self._run(_do)

    async def item(self, item_id: int) -> Optional[dict]:
        def _do(conn):
            row = conn.execute("SELECT * FROM adult_items WHERE id=?", (item_id,)).fetchone()
            return dict(row) if row else None
        return await self._run(_do)

    async def search(self, query: str, limit: int = PER_CATEGORY) -> list[dict]:
        def _do(conn):
            like = "%" + query.replace("%", r"\%").replace("_", r"\_") + "%"
            rows = conn.execute(
                "SELECT * FROM adult_items WHERE title LIKE ? ESCAPE '\\' ORDER BY id DESC LIMIT ?",
                (like, limit)).fetchall()
            return [dict(r) for r in rows]
        return await self._run(_do)

    async def setting(self, key: str, default: str = "") -> str:
        def _do(conn):
            row = conn.execute("SELECT value FROM adult_settings WHERE key=?", (key,)).fetchone()
            return row["value"] if row else default
        return await self._run(_do)

    async def set_setting(self, key: str, value: str) -> None:
        def _do(conn):
            conn.execute("INSERT INTO adult_settings (key, value, updated_at) VALUES (?,?,?) "
                         "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                         (key, value, time.time()))
        await self._run(_do)

    async def set_pin(self, pin: str) -> bool:
        if not re.fullmatch(r"\d{%d}" % PIN_LENGTH, pin or ""):
            return False
        salt = hashlib.sha256(("adult-pin%f" % time.time()).encode()).hexdigest()[:16]
        await self.set_setting("pin_hash", hash_password(pin, salt))
        await self.set_setting("pin_salt", salt)
        return True

    async def check_pin(self, pin: str) -> bool:
        stored = await self.setting("pin_hash")
        salt = await self.setting("pin_salt")
        if not stored or not salt:
            return False
        return await asyncio.to_thread(verify_password, pin, stored, salt)   # bcrypt: off the event loop

    async def pin_set(self) -> bool:
        return bool(await self.setting("pin_hash"))


# ---------------------------------------------------------------------------
# the service: the catalogue, the site and the lock
# ---------------------------------------------------------------------------


def unlock_key(db_path: str, device_id: int, exp: int) -> str:
    from .admin import server_secret
    canonical = f"adult|{device_id}|{exp}"
    return hmac.new(server_secret(db_path), canonical.encode(), hashlib.sha256).hexdigest()[:32]


def make_unlock_key(db_path: str, device_id: int, ttl: int = UNLOCK_TTL) -> str:
    """The key the app keeps after the PIN: the moment it expires and the signature."""
    exp = int(time.time()) + ttl
    return f"{exp}.{unlock_key(db_path, device_id, exp)}"


def unlock_valid(db_path: str, device_id: int, key: str) -> bool:
    """The key belongs to this device and has not expired."""
    parts = str(key or "").split(".")
    if len(parts) != 2:
        return False
    try:
        exp = int(parts[0])
    except ValueError:
        return False
    if exp < time.time():
        return False
    return hmac.compare_digest(unlock_key(db_path, device_id, exp), parts[1])


class AdultService:
    """The catalogue: what the website allows, and where the videos are."""

    def __init__(self, store: AdultStore, site: Optional[Site] = None):
        self.store = store
        self.site = site or Site()

    async def refresh_categories(self) -> int:
        categories = await self.site.categories()
        if categories:
            await self.store.upsert_categories(categories)
        return len(categories)

    async def preload(self, category_ids: Optional[list[str]] = None,
                      limit: int = PER_CATEGORY) -> dict:
        """Fill the categories with videos: 100 each, from the site."""
        if category_ids is None:
            categories = await self.store.categories(enabled_only=True)
            category_ids = [c["id"] for c in categories]
        report = {"categories": 0, "videos": 0, "failed": []}
        for cid in category_ids:
            try:
                items = await self.site.videos(cid, limit)
            except RuntimeError as exc:
                report["failed"].append("%s (%s)" % (cid, exc))
                continue
            if items:
                await self.store.upsert_items(cid, items)
                report["categories"] += 1
                report["videos"] += len(items)
        return report

    # --- downloads: the video is fetched to the Pi first, the device gets it from here ---

    def download_dir(self) -> Path:
        """Where the downloaded videos are (next to the database)."""
        d = Path(self.store.db_path).parent / "adult"
        d.mkdir(parents=True, exist_ok=True)
        return d

    def download_path(self, item_id: int) -> Path:
        return self.download_dir() / ("%d.mp4" % item_id)

    async def download_state(self, item_id: int) -> dict:
        """What is the state of the download of this video (the file, the size, the progress)."""
        item = await self.store.item(item_id)
        if not item:
            return {"state": "unknown"}
        path = self.download_path(item_id)
        if path.exists() and path.stat().st_size > 0:
            return {"state": "done", "size": path.stat().st_size,
                    "bytes": path.stat().st_size, "total": path.stat().st_size,
                    "title": item.get("title") or "", "duration_s": item.get("duration_s") or 0}
        state = item.get("download_state") or ""
        if state in ("downloading", "failed"):
            return {"state": state, "title": item.get("title") or "",
                    "bytes": int(item.get("download_bytes") or 0),
                    "total": int(item.get("download_total") or 0)}
        return {"state": "", "title": item.get("title") or "", "bytes": 0, "total": 0}

    async def start_download(self, item_id: int) -> dict:
        """Fetch the video to the Pi (the device downloads it from here later)."""
        item = await self.store.item(item_id)
        if not item:
            return {"state": "unknown"}
        path = self.download_path(item_id)
        if path.exists() and path.stat().st_size > 0:
            return {"state": "done", "size": path.stat().st_size}
        url = await self.stream_url(item_id)
        if not url:
            return {"state": "failed", "error": "no stream"}
        def _mark(state: str):
            def _do(conn):
                conn.execute("UPDATE adult_items SET download_state=? WHERE id=?", (state, item_id))
                conn.commit()
            return self.store._run(_do)
        async def _progress(state: str):
            def _do(conn):
                conn.execute("UPDATE adult_items SET download_state=?, download_bytes=0, download_total=0 "
                             "WHERE id=?", (state, item_id))
                conn.commit()
            await self.store._run(_do)

        await _progress("downloading")
        try:
            await self._fetch(url, path, item_id)
        except Exception as exc:
            await _progress("failed")
            logger.warning("adult-download-failed id=%s %s: %s", item_id, type(exc).__name__, exc)
            return {"state": "failed", "error": "%s: %s" % (type(exc).__name__, exc)}
        await _mark("done")
        return {"state": "done", "size": path.stat().st_size if path.exists() else 0}

    async def _fetch(self, url: str, path: Path, item_id: int = 0) -> None:
        """The video itself, to the disk (a few hundred MB). The site wants the same headers as
        the stream, or it answers 404. The progress goes into the table, so the phone can show it."""
        timeout = aiohttp.ClientTimeout(total=3600, sock_connect=20, sock_read=120)
        tmp = path.with_suffix(".part")
        headers = {"User-Agent": USER_AGENT, "Referer": BASE + "/"}
        async with aiohttp.ClientSession(timeout=timeout) as s:
            async with s.get(url, headers=headers, allow_redirects=True) as r:
                if r.status != 200:
                    raise RuntimeError("HTTP %s" % r.status)
                total = int(r.headers.get("Content-Length") or 0)
                await self._progress(item_id, 0, total)
                written = 0
                last = 0.0
                with open(tmp, "wb") as f:
                    async for chunk in r.content.iter_chunked(256 * 1024):
                        f.write(chunk)
                        written += len(chunk)
                        now = time.time()
                        if now - last > 1.0:       # the phone asks every second or so
                            last = now
                            await self._progress(item_id, written, total)
                await self._progress(item_id, written, total or written)
        tmp.replace(path)

    async def _progress(self, item_id: int, written: int, total: int) -> None:
        """How far the Pi is with the video (the phone shows it)."""
        if not item_id:
            return
        def _do(conn):
            conn.execute("UPDATE adult_items SET download_bytes=?, download_total=? WHERE id=?",
                         (written, total, item_id))
        try:
            await self.store._run(_do)          # the store runs it in a thread: it must be awaited
        except Exception:
            pass

    async def stream_url(self, item_id: int) -> str:
        """Where the video is now. The address expires, so it is fetched again when it is old."""
        item = await self.store.item(item_id)
        if not item:
            return ""
        if item.get("stream_url") and time.time() - (item.get("stream_at") or 0) < STREAM_TTL:
            return item["stream_url"]
        try:
            url = await self.site.resolve(item["source_id"])
        except RuntimeError:
            return item.get("stream_url") or ""
        if url:
            def _save(conn):
                conn.execute("UPDATE adult_items SET stream_url=?, stream_at=? WHERE id=?",
                             (url, time.time(), item_id))
            await self.store._run(_save)
        return url

    async def warm_up(self, every: float = 6 * 3600) -> None:
        """Keep the catalogue fresh: the categories and 100 videos in each of them."""
        await asyncio.sleep(120)
        while True:
            try:
                await self.refresh_categories()
                await self.preload()
                self.clean_downloads()
            except Exception:
                pass
            await asyncio.sleep(every)

    def clean_downloads(self, keep: int = 6) -> int:
        """The downloaded videos on the Pi: only the newest few stay (they are big)."""
        try:
            files = sorted(self.download_dir().glob("*.mp4"), key=lambda p: p.stat().st_mtime, reverse=True)
        except OSError:
            return 0
        gone = 0
        for p in files[keep:]:
            try:
                p.unlink()
                gone += 1
            except OSError:
                pass
        return gone
