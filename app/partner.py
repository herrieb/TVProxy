"""The partner server: a second Berrie server for another provider (docs/PARTNER.md).

Two servers, two providers, each geolocked to where its server is: the Pi (the leading server, the one the
apps talk to) and srv01 (the partner, provider B). With a partner configured (Admin -> Partner: its public URL
and a token made on the partner's own Admin -> Partner page), the leading server

* copies the partner's channels into its own `channels` table (normal local ids, one hidden, disabled
  connection `partner://<host>` holds them, `partner_channels` maps them to the partner's ids), so the channel
  list, the guide, search, Today and Sport see them like any other channel;
* copies the partner's guide for those channels into `epg_programs` (the next two days, every 30 min);
* plays a partner channel by redirecting the player to a short-lived signed URL on the partner
  (`GET /live-link/{id}` there): the video goes partner -> player, never through this server;
* adds the partner's stream slots to `GET /streams/status` (per source);
* sends recordings of partner channels to the partner (its recorder, its disk, its stream limit): the local
  row in `recordings` is a mirror (`partner_recordings` links it), its state follows the partner's, and playing
  it gives a signed URL on the partner.

The partner itself needs nothing but the token: every call is the normal App API with that device token.
Nothing here ever logs the token.
"""

from __future__ import annotations

import asyncio
import json
import logging
import sqlite3
import time
from urllib.parse import quote, urlparse

import aiohttp

logger = logging.getLogger("tvproxy.partner")

SCHEME = "partner://"
UPSTREAM = "partner:"                 # channels.upstream_path of a partner channel: partner:<remote id>
CHANNELS_EVERY = 6 * 3600
GUIDE_EVERY = 30 * 60
LOOP_EVERY = 30
GUIDE_BACK = 3 * 3600
GUIDE_AHEAD = 2 * 86400
STATUS_TTL = 5.0
TIMEOUT = 15

# the ids of the partner's channels in this database (for "NOT IN" filters)
CHANNELS_SQL = ("(SELECT pc.id FROM channels pc JOIN connections pk ON pk.id = pc.connection_id "
                "WHERE pk.base_url LIKE 'partner://%')")

SCHEMA = """
CREATE TABLE IF NOT EXISTS partner_channels (
    channel_id  INTEGER PRIMARY KEY,
    remote_id   INTEGER NOT NULL UNIQUE,
    remote_slug TEXT NOT NULL DEFAULT '',
    updated_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS partner_recordings (
    recording_id INTEGER PRIMARY KEY,
    remote_id    INTEGER NOT NULL DEFAULT 0,
    size         INTEGER NOT NULL DEFAULT 0,
    synced_at    REAL NOT NULL DEFAULT 0
);
"""

STATUS: dict = {}                      # the last sync (Admin -> Partner shows it)
_LINKS: dict = {}                      # (url, remote channel id) -> (expires, url)
_STREAMS: dict = {}                    # url -> (at, answer)


class PartnerDown(Exception):
    """The partner did not answer (or not with JSON)."""


def ensure(db) -> None:
    db.executescript(SCHEMA)


def _connect(db_path: str) -> sqlite3.Connection:
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    return db


# ---- settings --------------------------------------------------------------------------------------------------

KEYS = ("partner_url", "partner_token", "partner_name", "partner_enabled")


def settings(db) -> dict:
    try:
        rows = db.execute("SELECT key, value FROM settings WHERE key IN (?,?,?,?)", KEYS).fetchall()
    except sqlite3.OperationalError:
        return {}
    return {r[0]: r[1] for r in rows}


def label(cfg: dict) -> str:
    return (cfg.get("partner_name") or "").strip() or "Partner"


def active(cfg: dict) -> bool:
    return cfg.get("partner_enabled") == "1" and bool(cfg.get("partner_url")) and bool(cfg.get("partner_token"))


def config(db_path: str) -> dict | None:
    """The partner settings when a partner is configured and switched on, else None."""
    try:
        db = _connect(db_path)
    except sqlite3.Error:
        return None
    try:
        cfg = settings(db)
    finally:
        db.close()
    return cfg if active(cfg) else None


# ---- which channels / recordings are the partner's -------------------------------------------------------------

def connection_id(db) -> int | None:
    try:
        row = db.execute("SELECT id FROM connections WHERE base_url LIKE 'partner://%' ORDER BY id LIMIT 1").fetchone()
    except sqlite3.OperationalError:
        return None
    return row[0] if row else None


def channel_ids(db) -> set[int]:
    try:
        return {r[0] for r in db.execute(CHANNELS_SQL[1:-1])}
    except sqlite3.OperationalError:
        return set()


_IDS_CACHE: dict = {}


def channel_ids_path(db_path: str, ttl: float = 10.0) -> set[int]:
    hit = _IDS_CACHE.get(db_path)
    if hit and time.time() - hit[0] < ttl:
        return hit[1]
    try:
        db = sqlite3.connect(db_path, timeout=10)
        try:
            ids = channel_ids(db)
        finally:
            db.close()
    except sqlite3.Error:
        ids = set()
    _IDS_CACHE[db_path] = (time.time(), ids)
    return ids


def is_partner_channel(channel: dict | None) -> bool:
    return bool(channel) and str(channel.get("upstream_path") or "").startswith(UPSTREAM)


def remote_channel_id(channel: dict) -> int | None:
    try:
        return int(str(channel["upstream_path"])[len(UPSTREAM):])
    except (KeyError, ValueError):
        return None


def linked(db) -> dict[int, dict]:
    """recording id -> {"remote_id", "size"} of the recordings that live on the partner."""
    try:
        return {r[0]: {"remote_id": r[1], "size": r[2]}
                for r in db.execute("SELECT recording_id, remote_id, size FROM partner_recordings")}
    except sqlite3.OperationalError:
        return {}


def link_of(db_path: str, recording_id: int) -> dict | None:
    db = _connect(db_path)
    ensure(db)
    try:
        return linked(db).get(recording_id)
    finally:
        db.close()


def is_partner_recording(db_path: str, rec: dict) -> bool:
    return bool(rec) and rec.get("channel_id") in channel_ids_path(db_path)


# ---- the HTTP client -------------------------------------------------------------------------------------------

class Partner:
    def __init__(self, cfg: dict):
        self.url = str(cfg.get("partner_url") or "").rstrip("/")
        self._token = str(cfg.get("partner_token") or "")
        self.name = label(cfg)

    def __repr__(self) -> str:                       # never the token
        return f"Partner({self.url!r})"

    async def call(self, method: str, path: str, params: dict | None = None, body=None,
                   timeout: float = TIMEOUT) -> tuple[int, object]:
        headers = {"Authorization": f"Bearer {self._token}", "User-Agent": "Berrie-partner/1"}
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout)) as s:
                async with s.request(method, f"{self.url}/api/app/v1{path}", params=params, json=body,
                                     headers=headers, allow_redirects=False) as r:
                    text = await r.text()
                    try:
                        data = json.loads(text) if text else None
                    except ValueError:
                        data = None
                    if r.status >= 500 and data is None:
                        raise PartnerDown(f"HTTP {r.status}")
                    return r.status, data
        except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as exc:
            raise PartnerDown(type(exc).__name__) from None


def get(db_path: str) -> Partner | None:
    cfg = config(db_path)
    return Partner(cfg) if cfg else None


def _message(data, default: str) -> str:
    if isinstance(data, dict):
        err = data.get("error")
        if isinstance(err, dict):
            return str(err.get("message") or err.get("code") or default)
        if err:
            return str(data.get("message") or err)
    return default


# ---- channels --------------------------------------------------------------------------------------------------

def ensure_connection(db, url: str, name: str) -> int:
    host = urlparse(url).hostname or "partner"
    cid = connection_id(db)
    now = time.time()
    if cid is None:
        cur = db.execute("INSERT INTO connections (name, base_url, auth_header, allowed_host, enabled, created_at, "
                         "updated_at) VALUES (?,?,?,?,0,?,?)",
                         (f"Partner: {name} ({host})", SCHEME + host, "", host, now, now))
        return cur.lastrowid
    db.execute("UPDATE connections SET base_url=?, allowed_host=?, enabled=0 WHERE id=?", (SCHEME + host, host, cid))
    return cid


def apply_channels(db, items: list[dict], url: str, name: str) -> dict:
    """The partner's channel list into the channels table. Returns {"added", "updated", "gone"}."""
    ensure(db)
    conn_id = ensure_connection(db, url, name)
    now = time.time()
    known = {r[0]: r[1] for r in db.execute("SELECT remote_id, channel_id FROM partner_channels")}
    rows = {r["id"]: dict(r) for r in db.execute("SELECT * FROM channels WHERE connection_id=?", (conn_id,))}
    slugs = {r[0] for r in db.execute("SELECT slug FROM channels")}
    seen, added, updated = set(), [], 0
    for it in items:
        try:
            rid = int(it["id"])
        except (KeyError, TypeError, ValueError):
            continue
        name_ = str(it.get("name") or it.get("slug") or rid)[:200]
        group = str(it.get("group") or "")[:200]
        logo = str(it.get("logo") or "")[:1000]
        cid = known.get(rid)
        row = rows.get(cid) if cid else None
        if row:
            seen.add(cid)
            if (row["display_name"], row["description"], row["logo_url"], row["enabled"]) != (name_, group, logo, 1):
                db.execute("UPDATE channels SET display_name=?, description=?, logo_url=?, enabled=1, updated_at=? "
                           "WHERE id=?", (name_, group, logo, now, cid))
                updated += 1
            continue
        base = "partner-" + (str(it.get("slug") or rid))[:60]
        slug, n = base, 2
        while slug in slugs:
            slug, n = f"{base}-{n}", n + 1
        slugs.add(slug)
        cur = db.execute("INSERT INTO channels (slug, display_name, description, logo_url, connection_id, "
                         "upstream_path, enabled, created_at, updated_at) VALUES (?,?,?,?,?,?,1,?,?)",
                         (slug, name_, group, logo, conn_id, f"{UPSTREAM}{rid}", now, now))
        cid = cur.lastrowid
        db.execute("INSERT OR REPLACE INTO partner_channels (channel_id, remote_id, remote_slug, updated_at) "
                   "VALUES (?,?,?,?)", (cid, rid, str(it.get("slug") or ""), now))
        seen.add(cid)
        added.append(cid)
    gone = [cid for cid, r in rows.items() if cid not in seen and r["enabled"]]
    for cid in gone:
        db.execute("UPDATE channels SET enabled=0, updated_at=? WHERE id=?", (now, cid))
    if added:
        _offer_to_viewers(db, added)
    db.commit()
    _IDS_CACHE.clear()
    return {"added": len(added), "updated": updated, "gone": len(gone)}


def _offer_to_viewers(db, ids: list[int]) -> None:
    """New partner channels go into every viewer's playlist that is a list (an empty list = everything already).
    The owner can take them out per viewer in Admin -> Viewers like any channel."""
    for vid, raw in db.execute("SELECT id, allowed_channels FROM viewers").fetchall():
        try:
            have = [int(i) for i in json.loads(raw or "[]")]
        except (TypeError, ValueError):
            continue
        if have:
            db.execute("UPDATE viewers SET allowed_channels=? WHERE id=?",
                       (json.dumps(sorted(set(have) | set(ids))), vid))


def switch_off(db) -> None:
    """The partner is switched off: its channels leave the lists (they come back on the next sync)."""
    cid = connection_id(db)
    if cid is not None:
        db.execute("UPDATE channels SET enabled=0, updated_at=? WHERE connection_id=? AND enabled=1", (time.time(), cid))
        db.commit()
    _IDS_CACHE.clear()


# ---- guide -----------------------------------------------------------------------------------------------------

def apply_guide(db, items: list[dict], start: float, end: float, now: float | None = None) -> int:
    """The partner's programmes into epg_programs (the ids of unchanged programmes stay the same: the apps record
    by programme id). Future programmes that are no longer in the partner's guide go."""
    now = time.time() if now is None else now
    local = {r[0]: r[1] for r in db.execute("SELECT remote_id, channel_id FROM partner_channels")}
    seen: set = set()
    n = 0
    for it in items:
        cid = local.get(it.get("channel_id"))
        if cid is None or it.get("start") is None or it.get("end") is None:
            continue
        title = str(it.get("title") or "")[:300]
        desc = str(it.get("description") or "")[:4000]
        s, e = float(it["start"]), float(it["end"])
        db.execute("INSERT INTO epg_programs (channel_id, guide_channel_id, start_at, end_at, title, description, "
                   "updated_at) VALUES (?, 'partner', ?, ?, ?, ?, ?) ON CONFLICT(channel_id, start_at, title) DO UPDATE "
                   "SET end_at=excluded.end_at, description=excluded.description, updated_at=CASE WHEN "
                   "epg_programs.end_at != excluded.end_at OR epg_programs.description != excluded.description "
                   "THEN excluded.updated_at ELSE epg_programs.updated_at END",
                   (cid, s, e, title, desc, now))
        seen.add((cid, s, title))
        n += 1
    if local:
        rows = db.execute("SELECT id, channel_id, start_at, title FROM epg_programs WHERE guide_channel_id='partner' "
                          "AND start_at > ? AND start_at < ?", (max(start, now), end)).fetchall()
        stale = [r[0] for r in rows if (r[1], r[2], r[3]) not in seen]
        for pid in stale:
            db.execute("DELETE FROM epg_programs WHERE id=?", (pid,))
    db.commit()
    return n


# ---- live ------------------------------------------------------------------------------------------------------

async def live_url(db_path: str, channel: dict) -> tuple[str | None, str]:
    """(signed URL of the channel on the partner, "") or (None, why)."""
    p = get(db_path)
    rid = remote_channel_id(channel)
    if p is None or rid is None:
        return None, "The partner server is switched off."
    key = (p.url, rid)
    hit = _LINKS.get(key)
    if hit and hit[0] - time.time() > 3600:
        return hit[1], ""
    try:
        status, data = await p.call("GET", f"/live-link/{rid}")
    except PartnerDown:
        return None, f"{p.name} is not reachable."
    if status != 200 or not isinstance(data, dict) or not data.get("url"):
        return None, _message(data, f"{p.name} refused the channel (HTTP {status}).")
    _LINKS[key] = (float(data.get("expires") or time.time() + 3600), str(data["url"]))
    return str(data["url"]), ""


# ---- streams ---------------------------------------------------------------------------------------------------

async def streams_status(db_path: str) -> dict | None:
    """The partner's /streams/status with our channel ids, None without a partner. Cached for a few seconds."""
    p = get(db_path)
    if p is None:
        return None
    hit = _STREAMS.get(p.url)
    if hit and time.time() - hit[0] < STATUS_TTL:
        return hit[1]
    out = {"source": "partner", "name": p.name, "reachable": False, "total": 0, "in_use": 0, "free": 0, "uses": []}
    try:
        status, data = await p.call("GET", "/streams/status", timeout=6)
    except PartnerDown:
        data, status = None, 0
    if status == 200 and isinstance(data, dict):
        db = _connect(db_path)
        try:
            ids = {r[0]: r[1] for r in db.execute("SELECT remote_id, channel_id FROM partner_channels")}
        except sqlite3.OperationalError:
            ids = {}
        finally:
            db.close()
        uses = []
        for u in data.get("uses") or []:
            uses.append({"kind": u.get("kind"), "channel_id": ids.get(u.get("channel_id")),
                         "channel": u.get("channel"), "title": u.get("title"), "who": None, "mine": False,
                         "viewers": u.get("viewers") or 1, "since": u.get("since"), "source": "partner"})
        total = int(data.get("total") or 1)
        out.update(reachable=True, total=total, in_use=len(uses), free=max(0, total - len(uses)), uses=uses)
    _STREAMS[p.url] = (time.time(), out)
    return out


# ---- recordings ------------------------------------------------------------------------------------------------

_STATE = {"scheduled": "scheduled", "recording": "recording", "processing": "processing",
          "uploading": "processing", "completed": "completed", "failed": "failed"}


def _pending(db, now: float) -> list[dict]:
    ensure(db)
    return [dict(r) for r in db.execute(
        "SELECT r.*, pc.remote_id AS remote_channel FROM recordings r "
        "JOIN partner_channels pc ON pc.channel_id = r.channel_id "
        "LEFT JOIN partner_recordings pr ON pr.recording_id = r.id "
        "WHERE r.status = 'scheduled' AND pr.recording_id IS NULL AND r.end_at > ?", (now,))]


def _save_link(db_path: str, rec_id: int, remote_id: int) -> None:
    db = _connect(db_path)
    try:
        ensure(db)
        db.execute("INSERT OR REPLACE INTO partner_recordings (recording_id, remote_id, synced_at) VALUES (?,?,?)",
                   (rec_id, remote_id, time.time()))
        db.execute("UPDATE recordings SET error='' WHERE id=? AND error LIKE 'waiting%'", (rec_id,))
        db.commit()
    finally:
        db.close()


def _set(db_path: str, rec_id: int, **fields) -> None:
    db = _connect(db_path)
    try:
        cols = ", ".join(f"{k}=?" for k in fields)
        db.execute(f"UPDATE recordings SET {cols}, updated_at=? WHERE id=?", (*fields.values(), time.time(), rec_id))
        db.commit()
    finally:
        db.close()


_PUSH_LOCKS: dict = {}


async def push(db_path: str, p: Partner, rec: dict) -> tuple[int, str]:
    """Schedule a local mirror row on the partner. (HTTP status, message): 201 = done; 0 = not reachable (try
    again later); else the partner refused it (the row is marked failed with the partner's reason).
    One push at a time (the app's Record button and the background round may meet)."""
    loop = asyncio.get_running_loop()
    lock = _PUSH_LOCKS.get(loop)
    if lock is None:
        _PUSH_LOCKS.clear()                          # (a loop of an earlier test run)
        lock = _PUSH_LOCKS[loop] = asyncio.Lock()
    async with lock:
        if link_of(db_path, rec["id"]):
            return 201, ""
        return await _push(db_path, p, rec)


async def _push(db_path: str, p: Partner, rec: dict) -> tuple[int, str]:
    rid = rec.get("remote_channel")
    if rid is None:
        db = _connect(db_path)
        try:
            row = db.execute("SELECT remote_id FROM partner_channels WHERE channel_id=?", (rec["channel_id"],)).fetchone()
        finally:
            db.close()
        rid = row[0] if row else None
    if rid is None:
        return 404, "This channel is no longer on the partner server."
    body = {"channel_id": rid, "start": rec["start_at"], "end": rec["end_at"], "title": rec.get("title") or "",
            "time_zone": rec.get("timezone") or "Europe/Amsterdam"}
    try:
        status, data = await p.call("POST", "/recordings", body=body)
    except PartnerDown:
        _set(db_path, rec["id"], error=f"waiting: {p.name} is not reachable; it is sent when it answers")
        return 0, f"{p.name} is not reachable."
    if status == 201 and isinstance(data, dict) and data.get("recording"):
        _save_link(db_path, rec["id"], int(data["recording"]["id"]))
        return 201, str(data.get("note") or "")
    msg = _message(data, f"HTTP {status}")
    _set(db_path, rec["id"], status="failed", error=f"{p.name}: {msg}"[:500])
    return status or 502, msg


async def pull(db_path: str, p: Partner) -> int:
    """The state of the mirrored recordings from the partner. Returns how many changed."""
    db = _connect(db_path)
    try:
        ensure(db)
        rows = [dict(r) for r in db.execute(
            "SELECT r.id, r.status, r.start_at, r.end_at, r.error, pr.remote_id, pr.size FROM recordings r "
            "JOIN partner_recordings pr ON pr.recording_id = r.id")]
    finally:
        db.close()
    if not rows:
        return 0
    by_remote = {r["remote_id"]: r for r in rows}
    found: dict = {}
    ids = sorted(by_remote)
    for i in range(0, len(ids), 200):
        status, data = await p.call("GET", "/recordings/state", params={"ids": ",".join(map(str, ids[i:i + 200]))})
        if status != 200 or not isinstance(data, dict):
            raise PartnerDown(f"HTTP {status}")
        for it in data.get("items") or []:
            found[it.get("id")] = it
    changed = 0
    db = _connect(db_path)
    try:
        now = time.time()
        for rid, local in by_remote.items():
            it = found.get(rid)
            if it is None:
                if local["status"] != "failed":
                    db.execute("UPDATE recordings SET status='failed', error=?, updated_at=? WHERE id=?",
                               (f"gone from {p.name}", now, local["id"]))
                    changed += 1
                continue
            state = _STATE.get(str(it.get("status")), local["status"])
            new = (state, float(it.get("start") or local["start_at"]), float(it.get("end") or local["end_at"]),
                   str(it.get("error") or "")[:500])
            if new != (local["status"], local["start_at"], local["end_at"], local["error"] or ""):
                db.execute("UPDATE recordings SET status=?, start_at=?, end_at=?, error=?, updated_at=? WHERE id=?",
                           (*new, now, local["id"]))
                changed += 1
            size = int(it.get("size") or 0)
            db.execute("UPDATE partner_recordings SET size=?, synced_at=? WHERE recording_id=?", (size, now, local["id"]))
        db.commit()
    finally:
        db.close()
    return changed


def _adopt(db_path: str, items: list[dict], name: str) -> int:
    """The partner's own finished recordings (made there, not through us) into our library: for the viewer with
    the same name here, on our copy of the channel. Returns how many are new."""
    db = _connect(db_path)
    try:
        ensure(db)
        known = {r[0] for r in db.execute("SELECT remote_id FROM partner_recordings")}
        chans = {r[0]: r[1] for r in db.execute("SELECT remote_id, channel_id FROM partner_channels")}
        viewers = {str(r[1] or "").casefold(): r[0] for r in db.execute("SELECT id, name FROM viewers")}
        now, n = time.time(), 0
        for it in items:
            vid = viewers.get(str(it.get("viewer") or "").casefold())
            cid = chans.get(it.get("channel_id"))
            if it.get("id") in known or vid is None or cid is None:
                continue
            cur = db.execute("INSERT INTO recordings (viewer_id, channel_id, title, start_at, end_at, timezone, status, "
                             "error, created_at, updated_at) VALUES (?,?,?,?,?,'Europe/Amsterdam','completed',?,?,?)",
                             (vid, cid, str(it.get("title") or "")[:200], float(it["start"]), float(it["end"]),
                              f"recorded on {name}", now, now))
            db.execute("INSERT OR REPLACE INTO partner_recordings (recording_id, remote_id, size, synced_at) "
                       "VALUES (?,?,?,?)", (cur.lastrowid, it["id"], int(it.get("size") or 0), now))
            n += 1
        db.commit()
        return n
    finally:
        db.close()


async def adopt(db_path: str, p: Partner) -> int:
    status, data = await p.call("GET", "/recordings/state", params={"completed": "1"}, timeout=30)
    if status != 200 or not isinstance(data, dict):
        return 0
    return await asyncio.to_thread(_adopt, db_path, data.get("items") or [], p.name)


async def forward(db_path: str, rec_id: int, method: str, action: str = "", body=None) -> tuple[int, object]:
    """A cancel / stop / delete / change of a mirrored recording, sent to the partner. (status, answer);
    status 0 = the partner is not reachable."""
    p = get(db_path)
    link = link_of(db_path, rec_id)
    if p is None:
        return 0, {"error": {"code": "PARTNER_OFF", "message": "The partner server is switched off."}}
    if not link:
        return 404, None                             # never sent: nothing to do there
    try:
        return await p.call(method, f"/recordings/{link['remote_id']}{action}", body=body)
    except PartnerDown:
        return 0, {"error": {"code": "PARTNER_UNREACHABLE", "message": f"{p.name} is not reachable."}}


def forget(db_path: str, rec_id: int) -> None:
    db = _connect(db_path)
    try:
        db.execute("DELETE FROM recordings WHERE id=?", (rec_id,))
        try:
            db.execute("DELETE FROM partner_recordings WHERE recording_id=?", (rec_id,))
        except sqlite3.OperationalError:
            pass
        db.commit()
    finally:
        db.close()


async def media_link(db_path: str, rec_id: int, kind: str, query: str = "") -> tuple[str | None, str]:
    """A signed URL of a mirrored recording's file (kind 'file') or running recording ('live') on the partner."""
    p = get(db_path)
    link = link_of(db_path, rec_id)
    if p is None or not link:
        return None, "This recording is not on the partner server."
    path = f"/recordings/{link['remote_id']}/{kind}" + (f"?{query}" if query else "")
    try:
        status, data = await p.call("GET", "/media-link", params={"path": path})
    except PartnerDown:
        return None, f"{p.name} is not reachable."
    if status != 200 or not isinstance(data, dict) or not data.get("url"):
        return None, _message(data, f"HTTP {status}")
    return str(data["url"]), ""


# ---- the loop --------------------------------------------------------------------------------------------------

def _store_channels(db_path: str, items, url, name):
    db = _connect(db_path)
    try:
        return apply_channels(db, items, url, name)
    finally:
        db.close()


def _store_guide(db_path: str, items, start, end):
    db = _connect(db_path)
    try:
        return apply_guide(db, items, start, end)
    finally:
        db.close()


def _switch_off(db_path: str) -> None:
    db = _connect(db_path)
    try:
        switch_off(db)
    finally:
        db.close()


async def sync_once(db_path: str, force: bool = False) -> dict:
    """One round: channels (6 h), guide (30 min), recordings (every round). Returns STATUS."""
    cfg = await asyncio.to_thread(lambda: settings_of(db_path))
    if not active(cfg):
        if STATUS.get("active"):
            await asyncio.to_thread(_switch_off, db_path)
        STATUS.clear()
        STATUS["active"] = False
        return STATUS
    p = Partner(cfg)
    now = time.time()
    if STATUS.get("url") != p.url:
        STATUS.clear()
    STATUS.update(active=True, url=p.url, name=p.name, checked_at=now)
    try:
        if force or now - STATUS.get("channels_at", 0) > CHANNELS_EVERY:
            status, data = await p.call("GET", "/channels", params={"limit": "5000"}, timeout=60)
            if status != 200 or not isinstance(data, dict):
                raise PartnerDown(_message(data, f"channels: HTTP {status}"))
            got = await asyncio.to_thread(_store_channels, db_path, data.get("items") or [], p.url, p.name)
            STATUS.update(channels_at=now, channels=len(data.get("items") or []), channels_change=got)
        if force or now - STATUS.get("guide_at", 0) > GUIDE_EVERY:
            start, end = now - GUIDE_BACK, now + GUIDE_AHEAD
            status, data = await p.call("GET", "/guide", params={"from": str(int(start)), "to": str(int(end))},
                                        timeout=120)
            if status != 200 or not isinstance(data, dict):
                raise PartnerDown(_message(data, f"guide: HTTP {status}"))
            n = await asyncio.to_thread(_store_guide, db_path, data.get("items") or [], start, end)
            STATUS.update(guide_at=now, programmes=n)
        db = _connect(db_path)
        try:
            pending = _pending(db, now)
        finally:
            db.close()
        for rec in pending:
            await push(db_path, p, rec)
        STATUS["recordings_changed"] = await pull(db_path, p)
        if force or now - STATUS.get("adopt_at", 0) > GUIDE_EVERY:
            STATUS.update(adopt_at=now, adopted=await adopt(db_path, p))
        STATUS.update(ok=True, error="", ok_at=now)
    except PartnerDown as exc:
        STATUS.update(ok=False, error=f"{p.name} is not reachable ({exc})")
        logger.warning("partner-sync-failed url=%s why=%s", p.url, exc)
    return STATUS


def settings_of(db_path: str) -> dict:
    db = _connect(db_path)
    try:
        return settings(db)
    finally:
        db.close()


async def run(db_path: str, every: float = LOOP_EVERY) -> None:
    """The background sync (app/main.py). Does nothing while no partner is configured."""
    await asyncio.sleep(20)
    while True:
        try:
            await sync_once(db_path)
        except asyncio.CancelledError:
            raise
        except Exception:                            # pragma: no cover - keep the loop alive
            logger.exception("partner-sync-error")
        await asyncio.sleep(every)


def live_link_path(slug: str) -> str:
    return f"/live/{quote(slug, safe='')}.m3u8"
