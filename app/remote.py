"""The phone as remote control of a TV (docs/API_DEC12.md, section E).

The phone sends keys (and text) for a TV of the same account; the TV long-polls for them. Everything lives in
memory (like the cast commands in app/more.py): a small queue per TV, commands older than 10 s are dropped.
A waiting long poll is an asyncio.Event wait with a timeout: it holds no thread, no database connection and
no lock, and a cancelled request (the TV went away) just ends the wait.
"""
from __future__ import annotations

import asyncio
import time
from collections import deque

from aiohttp import web

from . import more

KEYS = frozenset(["up", "down", "left", "right", "ok", "back", "home", "play_pause", "stop", "rewind", "forward",
                  "ch_up", "ch_down", "vol_up", "vol_down", "mute", "info", "guide", "red", "green", "yellow", "blue",
                  *"0123456789"])
TV_KINDS = ("webos", "androidtv")
ONLINE = 60                 # a TV seen this recently is a remote target
COMMAND_TTL = 10            # a key press that waited longer is dropped
QUEUE_MAX = 20
MAX_KEYS = 20
MAX_TEXT = 200
MAX_WAIT = 30

_QUEUES: dict[tuple[int, str], deque] = {}
_EVENTS: dict[tuple[int, str], asyncio.Event] = {}
_WAITING: dict[tuple[int, str], int] = {}          # long polls open per TV (the event goes with the last one)


def _fresh(q: deque, now: float) -> None:
    while q and now - q[0]["at"] > COMMAND_TTL:
        q.popleft()


def _pop(key, now: float) -> tuple[dict | None, bool]:
    q = _QUEUES.get(key)
    if not q:
        return None, False
    _fresh(q, now)
    cmd = q.popleft() if q else None
    more_waiting = bool(q)
    if not q:
        _QUEUES.pop(key, None)
    return cmd, more_waiting


def _seen(account: int, did: str, now: float, name: str = "", kind: str = "") -> None:
    d = more._DEVICES.get((account, did))
    if d:
        d["seen_at"] = now
        if kind in TV_KINDS and d.get("kind") not in TV_KINDS:
            d["kind"] = kind
        return
    more._DEVICES[(account, did)] = {"device_id": did, "name": (name or "TV")[:60],
                                     "kind": kind if kind in more.KINDS else "other", "can_play": True,
                                     "seen_at": now, "playing": ""}


def push(account: int, did: str, keys: list[str], text: str | None, sender: str, now: float | None = None) -> int:
    now = now or time.time()
    key = (account, did)
    q = _QUEUES.setdefault(key, deque(maxlen=QUEUE_MAX))
    _fresh(q, now)
    q.append({"keys": keys, "text": text, "from": sender, "at": now})
    ev = _EVENTS.get(key)
    if ev is not None:
        ev.set()
    return len(q)


def _answer(cmd: dict | None, more_waiting: bool) -> web.Response:
    if not cmd:
        return web.json_response({"keys": [], "text": None, "from": "", "more": False})
    return web.json_response({"keys": cmd["keys"], "text": cmd["text"], "from": cmd["from"], "more": more_waiting})


async def app_remote_next(request: web.Request) -> web.Response:
    """GET /remote/next?device_id=&wait=25 (the TV): the next command, or an empty one after `wait` seconds."""
    api = more._api()
    did = more._device_id(request.query.get("device_id"))
    if not did:
        return api._error("VALIDATION_ERROR", "device_id is required", 422)
    account = request["account"]["id"]
    wait = max(0.0, min(float(MAX_WAIT), api._float(request.query.get("wait"), 25.0) or 0.0))
    key = (account, did)
    now = time.time()
    more._prune(now)
    _seen(account, did, now, str(request.query.get("name") or request["device"].get("name") or ""),
          str(request.query.get("kind") or ""))
    cmd, more_waiting = _pop(key, now)
    if cmd is None and wait > 0:
        ev = _EVENTS.get(key)
        if ev is None:
            ev = _EVENTS[key] = asyncio.Event()
        ev.clear()
        _WAITING[key] = _WAITING.get(key, 0) + 1
        end = now + wait
        try:
            while cmd is None:
                left = end - time.time()
                if left <= 0:
                    break
                try:
                    await asyncio.wait_for(ev.wait(), timeout=left)
                except asyncio.TimeoutError:
                    break
                ev.clear()
                cmd, more_waiting = _pop(key, time.time())
        finally:
            _WAITING[key] -= 1
            if _WAITING[key] <= 0:
                _WAITING.pop(key, None)
                _EVENTS.pop(key, None)
            _seen(account, did, time.time())
    return _answer(cmd, more_waiting)


async def app_remote_devices(request: web.Request) -> web.Response:
    """GET /remote/devices (the phone): the account's TVs that are online now."""
    now = time.time()
    more._prune(now)
    account = request["account"]["id"]
    items = [{k: d[k] for k in ("device_id", "name", "kind", "seen_at")}
             for (acc, _), d in more._DEVICES.items()
             if acc == account and d["kind"] in TV_KINDS and now - d["seen_at"] < ONLINE]
    items.sort(key=lambda d: d["name"].casefold())
    return web.json_response({"items": items})


async def app_remote_send(request: web.Request) -> web.Response:
    """POST /remote/send {"device_id", "keys": [...], "text"} (the phone)."""
    api = more._api()
    try:
        data = await request.json()
    except ValueError:
        return api._error("INVALID_JSON", "Request body must be JSON", 400)
    if not isinstance(data, dict):
        return api._error("VALIDATION_ERROR", "An object is required", 422)
    did = more._device_id(data.get("device_id"))
    keys = data.get("keys") if data.get("keys") is not None else []
    text = data.get("text")
    if not did:
        return api._error("VALIDATION_ERROR", "device_id is required", 422)
    if not isinstance(keys, list) or len(keys) > MAX_KEYS:
        return api._error("VALIDATION_ERROR", f"keys must be a list of at most {MAX_KEYS}", 422)
    bad = [k for k in keys if not isinstance(k, str) or k not in KEYS]
    if bad:
        return api._error("VALIDATION_ERROR", f"Unknown key: {str(bad[0])[:20]}", 422)
    if text is not None and (not isinstance(text, str) or len(text) > MAX_TEXT):
        return api._error("VALIDATION_ERROR", f"text must be a string of at most {MAX_TEXT} characters", 422)
    if not keys and text is None:
        return api._error("VALIDATION_ERROR", "keys or text is required", 422)
    now = time.time()
    account = request["account"]["id"]
    d = more._DEVICES.get((account, did))
    if not d or d["kind"] not in TV_KINDS or now - d["seen_at"] >= ONLINE:
        return api._error("NOT_FOUND", "That TV is not open right now", 404)
    sender = more._DEVICES.get((account, more._device_id(data.get("from_device_id"))))
    n = push(account, did, list(keys), text, (sender or {}).get("name") or request["device"].get("name") or "Phone", now)
    return web.json_response({"ok": True, "queued": n}, status=202)


def routes(r) -> None:
    r.add_get("/remote/next", app_remote_next)
    r.add_get("/remote/devices", app_remote_devices)
    r.add_post("/remote/send", app_remote_send)
