"""Provider stream slots: how many streams the provider gives at a time, and who holds them.

The provider used to give one stream at a time. A connection (table `connections`) can now have
more:

* `extra_logins`: a JSON list of `{"username", "password"}`: a second line/login of the same
  provider. The channels' URLs are the provider's Xtream URLs with the main login in them
  (`http://host/live/USER/PASS/123.ts`, and `username=`/`password=` in the M3U link `base_url`);
  a stream opened with an extra login is the same URL with the other user/password put in.
* `streams_per_login`: how many streams one login may open (normally 1).

So a connection gives `streams_per_login * (1 + extra logins)` slots ("total"). Without an extra
login and with 1 stream per login that is 1: everything behaves as it did.

Every place that opens a provider stream takes a slot first (StreamSlots.acquire) and gives it
back when the stream ends (Slot.release, idempotent; called from `finally`). A live channel that
is already open is joined (sharing.py) and needs no slot: the same channel on two TVs is one slot.

With one slot (no extra login, 1 stream per login: "soft" mode) nothing is refused or ended, exactly as
before the slots existed: a stream over the limit is opened anyway (`overbooked`) and the provider
decides; the slots only count, for /streams/status and for a clear STREAMS_BUSY code when the provider
then refuses. With more than one slot ("strict" mode), when every slot is taken:
* a recording takes one anyway: the most recently opened slot that nobody records is ended
  (`preempt`), as the provider used to cut the viewer off;
* anything else waits a few seconds (a TV that zaps asks for the new channel a moment before it
  lets go of the old one) and is then refused with StreamsBusy (error code STREAMS_BUSY).

The credentials are never logged: only `describe_login` (a masked name) may go into a log line.
"""
from __future__ import annotations

import asyncio
import itertools
import json
import logging
import sqlite3
import time
from urllib.parse import parse_qsl, quote, unquote, urlencode, urlsplit, urlunsplit

logger = logging.getLogger("tvproxy.slots")

ZAP_WAIT = 5.0        # seconds a new stream waits for a slot before it is refused
PREEMPT_WAIT = 10.0   # seconds a recording waits for the stream it ended to close
POLL = 0.1

# the strongest use of a shared stream names it (a channel that is recorded and watched is "recording")
KIND_ORDER = ("recording", "live", "film", "timeshift", "cast", "audio")
KIND_WORD = {"recording": "recording", "live": "watching", "film": "film", "timeshift": "paused live TV",
             "cast": "casting", "audio": "sound only"}


# ---- the logins of a connection --------------------------------------------------------------------------------

def main_login(conn: dict) -> tuple[str, str] | None:
    """(username, password) of the connection's own login, read from its M3U link; None when it has none."""
    q = dict(parse_qsl(urlsplit(conn.get("base_url") or "").query))
    user, pw = q.get("username") or "", q.get("password") or ""
    return (user, pw) if user and pw else None


def extra_logins(conn: dict) -> list[dict]:
    try:
        rows = json.loads(conn.get("extra_logins") or "[]")
    except (TypeError, ValueError):
        return []
    return [{"username": str(r.get("username") or ""), "password": str(r.get("password") or "")}
            for r in rows if isinstance(r, dict) and r.get("username") and r.get("password")]


def logins(conn: dict) -> list[tuple[str, str] | None]:
    """Index 0 is the main login (None when the URLs carry no login); the extra ones follow, but only when
    the main login is known (otherwise the URLs cannot be rewritten)."""
    main = main_login(conn)
    if main is None:
        return [None]
    return [main] + [(x["username"], x["password"]) for x in extra_logins(conn)]


def per_login(conn: dict) -> int:
    try:
        return max(1, int(conn.get("streams_per_login") or 1))
    except (TypeError, ValueError):
        return 1


def capacity(conn: dict | None) -> int:
    if not conn:
        return 1
    return per_login(conn) * len(logins(conn))


def describe_login(login: tuple[str, str] | None) -> str:
    """For logs and the admin page: the user name with the middle masked, never the password."""
    if not login:
        return "main"
    u = login[0]
    return (u[:2] + "…" + u[-1:]) if len(u) > 3 else "…"


def rewrite_url(url: str, main: tuple[str, str] | None, login: tuple[str, str] | None) -> str:
    """The same provider URL with `login` in place of `main` (path segments USER/PASS and the
    username=/password= query)."""
    if not main or not login or tuple(main) == tuple(login):
        return url
    parts = urlsplit(url)
    segs = parts.path.split("/")
    dec = [unquote(s) for s in segs]
    for i in range(len(segs) - 1):
        if dec[i] == main[0] and dec[i + 1] == main[1]:
            segs[i], segs[i + 1] = quote(login[0], safe=""), quote(login[1], safe="")
            break
    query = parts.query
    if query:
        pairs = parse_qsl(query, keep_blank_values=True)
        if any(k in ("username", "password") for k, _ in pairs):
            sub = {"username": login[0], "password": login[1]}
            query = urlencode([(k, sub[k] if k in sub else v) for k, v in pairs])
    return urlunsplit((parts.scheme, parts.netloc, "/".join(segs), query, parts.fragment))


# ---- capacity from the database (the recorder, conflicts, auto-record and the media relay) ---------------------

def _rows(db, sql: str, params: tuple = ()) -> list[dict]:
    if not hasattr(db, "execute"):               # a path (str or Path)
        conn = sqlite3.connect(db, timeout=10)
        try:
            conn.row_factory = sqlite3.Row
            return [dict(r) for r in conn.execute(sql, params)]
        finally:
            conn.close()
    cur = db.execute(sql, params)
    names = [d[0] for d in cur.description]
    return [dict(zip(names, r)) for r in cur.fetchall()]


def db_capacity(db, channel_id: int | None = None) -> int:
    """Slots of the channel's connection; without a channel the biggest enabled connection. 1 when unknown.

    `db` is a database path or an open sqlite3 connection."""
    try:
        if channel_id:
            rows = _rows(db, "SELECT k.* FROM channels c JOIN connections k ON k.id = c.connection_id "
                             "WHERE c.id = ?", (channel_id,))
            if rows:
                return capacity(rows[0])
        rows = _rows(db, "SELECT * FROM connections WHERE enabled = 1")
    except sqlite3.Error:
        return 1
    return max([capacity(r) for r in rows] or [1])


def db_total(db) -> int:
    """All slots of the enabled connections (at least 1)."""
    try:
        rows = _rows(db, "SELECT * FROM connections WHERE enabled = 1")
    except sqlite3.Error:
        return 1
    return max(1, sum(capacity(r) for r in rows))


# ---- the allocator -----------------------------------------------------------------------------------------------

class StreamsBusy(Exception):
    """No slot is free. `uses` is StreamSlots.snapshot() of the connection."""

    def __init__(self, total: int, uses: list[dict]) -> None:
        self.total, self.uses = total, uses
        super().__init__(busy_message(total, uses))

    @property
    def message(self) -> str:
        return str(self)


def busy_message(total: int, uses: list[dict]) -> str:
    head = ("The stream is in use" if total <= 1 else "Both streams are in use" if total == 2
            else f"All {total} streams are in use")
    parts = []
    for u in uses:
        what = KIND_WORD.get(u["kind"], u["kind"])
        if u["kind"] == "recording" and u.get("title"):
            what = f"recording '{u['title']}'"
        parts.append(f"{u.get('channel') or 'a channel'} ({what})")
    return head + (": " + ", ".join(parts) if parts else "") + "."


class Slot:
    _ids = itertools.count(1)

    def __init__(self, owner: "StreamSlots", conn_id: int, login_index: int, main, login, *, kind: str,
                 channel_id, channel: str, viewer_id, title) -> None:
        self.id = next(Slot._ids)
        self.owner, self.conn_id, self.login_index = owner, conn_id, login_index
        self._main, self._login = main, login
        self.kind, self.channel_id, self.channel, self.title = kind, channel_id, channel, title
        self.viewer_id = viewer_id
        self.since = time.time()
        self.shared = None            # the SharedStream that owns this slot (its subscribers are the users)
        self.preempt = None           # callable that ends the stream (a recording needs the slot)
        self.released = False
        self.overbooked = False       # soft mode: opened although the one slot was taken (the provider decides)
        self.key = None               # acquire(key=...): the same key again shares this slot (a film's Range requests)
        self.refs = 1
        self.tasks: set = set()       # request tasks streaming on it: cancelled when a recording needs the slot

    def attach(self) -> None:
        """The running task streams on this slot: a recording that needs it cancels the task."""
        task = asyncio.current_task()
        if task is not None:
            self.tasks.add(task)
            if self.preempt is None:
                self.preempt = self._cancel_tasks

    def detach(self) -> None:
        self.tasks.discard(asyncio.current_task())

    def _cancel_tasks(self) -> None:
        for t in list(self.tasks):
            t.cancel()

    def url(self, url: str) -> str:
        """The provider URL for this slot's login."""
        return rewrite_url(url, self._main, self._login)

    def users(self) -> list[dict]:
        if self.shared is not None:
            got = [s.info for s in list(self.shared.subscribers) if getattr(s, "info", None)]
            if got:
                return got
        return [{"kind": self.kind, "viewer_id": self.viewer_id, "title": self.title}]

    def effective_kind(self) -> str:
        kinds = {u.get("kind") for u in self.users()} | ({self.kind} if self.kind == "recording" else set())
        for k in KIND_ORDER:
            if k in kinds:
                return k
        return self.kind

    def recorded(self) -> bool:
        return self.effective_kind() == "recording"

    def release(self) -> None:
        if self.released:
            return
        self.refs -= 1
        if self.refs <= 0:
            self.released = True
            self.owner._drop(self)


class StreamSlots:
    def __init__(self) -> None:
        self._slots: dict[int, Slot] = {}

    def held(self, conn_id: int | None = None) -> list[Slot]:
        return sorted((s for s in self._slots.values() if conn_id is None or s.conn_id == conn_id),
                      key=lambda s: s.since)

    def _try(self, conn: dict, **info) -> Slot | None:
        per = per_login(conn)
        logs = logins(conn)
        used = [0] * len(logs)
        for s in self.held(conn["id"]):
            if s.login_index < len(used):
                used[s.login_index] += 1
        for i, n in enumerate(used):
            if n < per:
                slot = Slot(self, conn["id"], i, logs[0], logs[i], **info)
                self._slots[slot.id] = slot
                logger.info("slot-acquire id=%s kind=%s channel=%s login=%s in_use=%d/%d", slot.id, slot.kind,
                            slot.channel_id, describe_login(logs[i]) if i else "main",
                            len(self.held(conn["id"])), capacity(conn))
                return slot
        return None

    async def acquire(self, conn: dict, *, kind: str, channel_id=None, channel: str = "", viewer_id=None,
                      title=None, wait: float = ZAP_WAIT, key=None) -> Slot:
        """A slot of `conn` for a new provider stream, or StreamsBusy. With `key`, a slot held under the
        same key is shared (one more reference; every acquire needs its own release)."""
        info = dict(kind=kind, channel_id=channel_id, channel=channel, viewer_id=viewer_id, title=title)
        deadline = time.monotonic() + wait
        preempted = False
        while True:
            if key is not None:
                same = next((s for s in self.held(conn["id"]) if s.key == key and not s.released), None)
                if same is not None:
                    same.refs += 1
                    return same
            slot = self._try(conn, **info)
            if slot is None and capacity(conn) <= 1:     # soft mode: as before, the provider decides
                slot = Slot(self, conn["id"], 0, None, None, **info)
                slot.overbooked = True
                self._slots[slot.id] = slot
                logger.info("slot-overbooked id=%s kind=%s channel=%s", slot.id, kind, channel_id)
            if slot is not None:
                slot.key = key
                return slot
            if kind == "recording" and not preempted:
                victims = [s for s in self.held(conn["id"]) if not s.recorded() and s.preempt is not None]
                if victims:
                    victim = victims[-1]                     # the most recently opened one
                    logger.warning("slot-preempt id=%s kind=%s channel=%s: a recording needs the stream",
                                   victim.id, victim.effective_kind(), victim.channel_id)
                    try:
                        victim.preempt()
                    except Exception:                        # never let a broken stream block the recording
                        logger.exception("slot preempt failed")
                        victim.release()
                    preempted = True
                    deadline = max(deadline, time.monotonic() + PREEMPT_WAIT)
            if time.monotonic() >= deadline:
                uses = self.snapshot(conn["id"])
                logger.warning("slot-busy kind=%s channel=%s in_use=%d/%d", kind, channel_id, len(uses),
                               capacity(conn))
                raise StreamsBusy(capacity(conn), uses)
            await asyncio.sleep(POLL)

    def _drop(self, slot: Slot) -> None:
        if self._slots.pop(slot.id, None) is not None:
            logger.info("slot-release id=%s kind=%s channel=%s held=%.0fs", slot.id, slot.kind, slot.channel_id,
                        time.time() - slot.since)

    def snapshot(self, conn_id: int | None = None, but=None) -> list[dict]:
        """The open provider streams, oldest first: kind, channel, title, viewer ids, since (without slot `but`)."""
        out = []
        for s in self.held(conn_id):
            if s is but:
                continue
            users = s.users()
            kind = s.effective_kind()
            title = s.title if s.kind == "recording" else None
            if kind == "recording" and not title:
                title = next((u.get("title") for u in users if u.get("kind") == "recording" and u.get("title")), None)
            vids = []
            for u in users:
                v = u.get("viewer_id")
                if v is not None and v not in vids:
                    vids.append(v)
            out.append({"kind": kind, "channel_id": s.channel_id, "channel": s.channel, "title": title,
                        "viewer_ids": vids, "viewers": max(1, len(users)), "since": s.since})
        return out


# ---- the admin page's Test button ----------------------------------------------------------------------------------

async def test_login(conn: dict, login: tuple[str, str], sample_url: str = "", seconds: float = 3.0,
                     stream: bool = True) -> dict:
    """Try a login: the provider's account info (Xtream player_api.php: is the login valid, how many
    connections, when it expires), then a few seconds of a live channel with it. {"ok", "msg"}; the
    message never holds the password (nor the URL)."""
    import aiohttp
    from .security import validate_upstream_url_runtime
    main = main_login(conn)
    if not main:
        return {"ok": False, "msg": "The connection's M3U link has no username/password, so a second login "
                                    "cannot be used with it."}
    base = urlsplit(conn.get("base_url") or "")
    api = urlunsplit((base.scheme, base.netloc, "/player_api.php",
                      urlencode({"username": login[0], "password": login[1]}), ""))
    ok, _ = validate_upstream_url_runtime(api, conn.get("allowed_host") or "")
    if not ok:
        return {"ok": False, "msg": "The provider's address is not allowed (allowed host)."}
    notes, good = [], True
    timeout = aiohttp.ClientTimeout(total=seconds + 12, sock_connect=6, sock_read=8)
    try:
        async with aiohttp.ClientSession(timeout=timeout) as s:
            try:
                async with s.get(api, allow_redirects=False) as r:
                    data = await r.json(content_type=None) if r.status == 200 else None
                info = (data or {}).get("user_info") if isinstance(data, dict) else None
                if isinstance(info, dict):
                    if str(info.get("auth")) != "1":
                        return {"ok": False, "msg": "The provider does not accept this login."}
                    exp = info.get("exp_date")
                    when = time.strftime("%Y-%m-%d", time.localtime(int(exp))) if str(exp or "").isdigit() else "?"
                    notes.append(f"login OK ({info.get('status') or '?'}): at most {info.get('max_connections', '?')} "
                                 f"stream(s), {info.get('active_cons', '?')} in use now, ends {when}")
                else:
                    notes.append("the provider gave no account info (not an Xtream provider?)")
            except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
                notes.append(f"account info failed ({type(exc).__name__})")
            if stream and sample_url:
                url = rewrite_url(sample_url, main, login)
                if not validate_upstream_url_runtime(url, conn.get("allowed_host") or "")[0]:
                    notes.append("the test channel's address is not allowed")
                    good = False
                else:
                    t0, got = time.monotonic(), 0
                    try:
                        async with s.get(url, allow_redirects=True) as r:
                            if r.status != 200:
                                notes.append(f"the test channel answered HTTP {r.status}")
                                good = False
                            else:
                                async for chunk in r.content.iter_chunked(16 * 1024):
                                    got += len(chunk)
                                    if time.monotonic() - t0 >= seconds or got >= 4 * 1024 * 1024:
                                        break
                                good = got > 0
                                notes.append(f"stream test: {got // 1024} KB in {time.monotonic() - t0:.1f} s")
                    except (aiohttp.ClientError, asyncio.TimeoutError) as exc:
                        notes.append(f"stream test failed ({type(exc).__name__})")
                        good = False
            elif stream:
                notes.append("no live channel to test the stream with")
    except Exception as exc:                       # never show the URL (it holds the login)
        return {"ok": False, "msg": f"test failed ({type(exc).__name__})"}
    return {"ok": good, "msg": "; ".join(notes)}
