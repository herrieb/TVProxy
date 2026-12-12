"""A health check for the channels (app/channel_check.py).

At night, when nobody is watching, every channel the app offers is tested: does the provider
answer, how long did it take and how many qualities does it have. The channels that failed are
tested again during the day, at a moment when nothing is playing — the provider allows one
stream at a time, so a check while the TV watches would take the channel away from it.

The results go into the channels table (last_check_at, last_check_ok, last_check_ms,
last_check_msg) and the admin page shows them.
"""
from __future__ import annotations

import asyncio
import json
import logging
import sqlite3
import time

import aiohttp

logger = logging.getLogger("tvproxy.channelcheck")

NIGHT_FROM = 1                     # 01:00 local: the full sweep
NIGHT_TO = 5                       # 05:00 local
FULL_EVERY = 24 * 3600             # the full sweep once a day
RETEST_EVERY = 2 * 3600            # the channels that failed, every two hours
RETEST_BATCH = 10                  # how many of them per run
PAUSE = 0.4                        # the pause between two checks (the provider is a person too)
TIMEOUT = 12
# the provider wants a browser
USER_AGENT = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")


def _now() -> float:
    return time.time()


def local_hour() -> int:
    from .today import local_now
    return local_now(_now()).hour


def is_night() -> bool:
    return NIGHT_FROM <= local_hour() < NIGHT_TO


def channels_to_check(db_path: str, failed_only: bool, limit: int = 0) -> list[dict]:
    """The channels of the app's list: the ones in the playlist of the household, not the
    tens of thousands the provider has.

    failed_only: the ones whose last check failed and that were not checked for a while."""
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        # the playlist of the viewers goes in a temporary table (json_each over thousands of
        # ids takes seconds on the Pi)
        db.execute("CREATE TEMP TABLE IF NOT EXISTS want(id INTEGER PRIMARY KEY)")
        db.execute("DELETE FROM want")
        allowed: set[int] = set()
        for row in db.execute("SELECT allowed_channels FROM viewers"):
            try:
                allowed |= {int(i) for i in json.loads(row[0] or "[]")}
            except (TypeError, ValueError):
                pass
        db.executemany("INSERT OR IGNORE INTO want (id) VALUES (?)", [(i,) for i in allowed])
        sql = ("SELECT c.id, c.slug, c.display_name, c.upstream_path, c.connection_id, c.last_check_at, "
               "c.last_check_ok, c.last_check_msg, c.last_check_ms FROM channels c "
               "JOIN connections k ON k.id = c.connection_id "
               "WHERE c.enabled=1 AND k.enabled=1 AND c.upstream_path != '' "
               "AND c.id IN (SELECT id FROM want)")
        params: list = []
        if failed_only:
            sql += " AND c.last_check_ok=0 AND (c.last_check_at IS NULL OR c.last_check_at < ?)"
            params.append(_now() - RETEST_EVERY)
        sql += " ORDER BY c.id"
        if limit:
            sql += " LIMIT ?"
            params.append(limit)
        return [dict(r) for r in db.execute(sql, params)]
    finally:
        db.close()


def connection_of(db_path: str, conn_id: int) -> dict:
    db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        row = db.execute("SELECT * FROM connections WHERE id=?", (conn_id,)).fetchone()
        return dict(row) if row else {}
    finally:
        db.close()


def record(db_path: str, chid: int, ok: bool, ms: int, msg: str, variants: int) -> None:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.execute("UPDATE channels SET last_check_at=?, last_check_ok=?, last_check_ms=?, last_check_msg=?, "
                   "last_check_variants=? WHERE id=?",
                   (time.time(), 1 if ok else 0, ms, msg[:200], variants, chid))
        db.commit()
    finally:
        db.close()


def recording_running(db_path: str) -> bool:
    """Is a recording running? Then the provider's stream is in use."""
    db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=10)
    try:
        from .partner import CHANNELS_SQL
        try:
            row = db.execute(f"SELECT COUNT(*) FROM recordings WHERE status='recording' AND channel_id NOT IN {CHANNELS_SQL}").fetchone()
        except sqlite3.OperationalError:
            row = db.execute("SELECT COUNT(*) FROM recordings WHERE status='recording'").fetchone()
        return bool(row and row[0])
    except sqlite3.Error:
        return False
    finally:
        db.close()


async def test_upstream(upstream: str, allowed_host: str, auth_header: str) -> dict:
    """Ask the provider for the channel: does it answer, how fast and with how many qualities."""
    from .security import validate_upstream_url_runtime
    from .streaming import classify_hls
    ok, reason = validate_upstream_url_runtime(upstream, allowed_host)
    if not ok:
        return {"ok": False, "ms": 0, "msg": f"blocked: {reason}", "variants": 0}
    headers = {"User-Agent": USER_AGENT}
    if auth_header:
        headers["Authorization"] = auth_header
    timeout = aiohttp.ClientTimeout(total=25, sock_connect=5, sock_read=10)
    t0 = time.time()
    try:
        async with aiohttp.ClientSession(timeout=timeout) as s:
            async with s.get(upstream, headers=headers, allow_redirects=True, auto_decompress=False) as r:
                body = (await r.content.read(65536)).decode("utf-8", "replace")   # small: a live stream never ends
                ms = int((time.time() - t0) * 1000)
                if r.status != 200:
                    return {"ok": False, "ms": ms, "msg": f"HTTP {r.status}", "variants": 0}
                ctype = (r.headers.get("Content-Type") or "").lower()
                if "mpegts" in ctype or "mp2t" in ctype or body[:1] == "\x47":
                    return {"ok": True, "ms": ms, "msg": "MPEG-TS stream", "variants": 1}
                info = classify_hls(body)
                if info["kind"] == "unknown":
                    return {"ok": False, "ms": ms, "msg": f"not a stream ({ctype or 'unknown'})", "variants": 0}
                variants = len(info.get("variants") or []) or 1
                kind = {"master": "master playlist", "media": "media playlist"}.get(info["kind"], info["kind"])
                return {"ok": True, "ms": ms, "msg": f"{kind}, {variants} variant(s)", "variants": variants}
    except asyncio.TimeoutError:
        return {"ok": False, "ms": int((time.time() - t0) * 1000), "msg": "timeout", "variants": 0}
    except aiohttp.ClientError as exc:
        return {"ok": False, "ms": int((time.time() - t0) * 1000), "msg": type(exc).__name__, "variants": 0}


def upstream_of(ch: dict, conn: dict) -> str:
    """The provider URL of the channel (the path can be absolute)."""
    from urllib.parse import urljoin
    url = ch.get("upstream_path") or ""
    if not url.startswith(("http://", "https://")):
        url = urljoin((conn.get("base_url") or "").rstrip("/") + "/", url.lstrip("/"))
    return url


async def check(db_path: str, ch: dict, conn: dict) -> dict:
    upstream = upstream_of(ch, conn)
    return await test_upstream(upstream, conn.get("allowed_host") or "", conn.get("auth_header") or "")


async def sweep(db_path: str, failed_only: bool, limit: int = 0, busy=None) -> tuple[int, int]:
    """Test the channels; returns (tested, failed).

    busy: says whether someone is watching (the TV or a recording). The sweep stops at once
    when that happens: the provider allows one stream at a time."""
    rows = channels_to_check(db_path, failed_only, limit)
    if not rows:
        return (0, 0)
    conns: dict[int, dict] = {}
    tested = failed = 0
    for ch in rows:
        if busy is not None and busy():
            logger.info("channel-check stopped: someone is watching")
            break
        cid = ch["connection_id"]
        if cid not in conns:
            conns[cid] = connection_of(db_path, cid)
        conn = conns[cid]
        if not conn:
            continue
        result = await check(db_path, ch, conn)
        record(db_path, ch["id"], result["ok"], result["ms"], result["msg"], result.get("variants", 0))
        tested += 1
        if not result["ok"]:
            failed += 1
            logger.info("channel-check-fail id=%s slug=%s %s", ch["id"], ch["slug"], result["msg"])
        await asyncio.sleep(PAUSE)
    return (tested, failed)


async def run(db_path: str, hub=None, slots=None) -> None:
    """Keep the channel list healthy: the full sweep at night, the failed ones during the day."""
    await asyncio.sleep(180)                   # the server starts first
    last_full = 0.0
    last_retest = 0.0

    def busy() -> bool:
        """Is someone watching? Then the provider's stream is in use and we must not test."""
        return bool(hub and hub.count()) or bool(slots and slots.held()) or recording_running(db_path)

    while True:
        try:
            night = is_night()
            now = _now()
            if not busy() and night and now - last_full > FULL_EVERY:
                tested, failed = await sweep(db_path, failed_only=False, busy=busy)
                last_full = now
                logger.info("channel-check full tested=%s failed=%s", tested, failed)
            elif not busy() and now - last_retest > RETEST_EVERY:
                tested, failed = await sweep(db_path, failed_only=True, limit=RETEST_BATCH, busy=busy)
                last_retest = now
                if tested:
                    logger.info("channel-check retest tested=%s failed=%s", tested, failed)
        except Exception:
            logger.exception("channel-check-failed")
        await asyncio.sleep(300)
