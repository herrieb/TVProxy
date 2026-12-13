"""The TV's split screen as one video (docs/PARTNER.md "Split screen on the TV"): the leading server's side.

An LG TV plays one <video> at a time. So when the TV wants two screens it asks this server
(`POST /api/app/v1/split/start`); this server checks the streams (the same rules as /streams/status: a channel of
its own needs one of its own streams, a partner channel one of the partner's, a recording none), turns each screen
into an input the partner can open (a short-lived signed link to this server's channel or recording, over the
public URL; a partner channel or recording by the partner's own id) and asks the partner (srv01) to combine them
(`POST /compose/start` there, app/compose.py). The TV gets the partner's URL of the one combined video.
`/split/update` = the same with the new layout / sound / backdrop / positions, `/split/stop` ends it.
With `inplace: true` (webOS 1.38) and srv01's live compositor (app/gst_compose.py) an update changes the running
video: only a screen that changed (another channel, or `seek: true` on a jump) gets a new input, the URL stays
(`same: true`). Otherwise (srv01 with only ffmpeg, an older TV) an update is a new video with a new URL.

Without a partner (or when it does not answer): 503 SPLIT_NEEDS_PARTNER.
"""

from __future__ import annotations

import asyncio
import logging
import time
from pathlib import Path
from urllib.parse import quote

from aiohttp import web

logger = logging.getLogger("tvproxy.split")

START_TIMEOUT = 50          # the partner waits up to ~25 s for the first segments (provider B may refuse a moment)
_ACTIVE: dict[int, str] = {}    # device id -> the partner's compose id
_CHANNELS: dict[int, list[int]] = {}    # device id -> the live channels in its combined video (they make way)
_LIVE: dict[int, bool] = {}             # device id -> its combined video is srv01's live compositor (changes in place)


class SplitError(Exception):
    def __init__(self, code: str, message: str, status: int = 400):
        super().__init__(message)
        self.code, self.message, self.status = code, message, status


def _source_name(src: dict) -> str:
    return src.get("name") or ("the partner server" if src.get("source") == "partner" else "Netherlands")


def check_streams(status: dict, wanted: list[tuple[str, int]], playing: list[int] | None = None) -> tuple[str, str] | None:
    """Can these live channels play at once? wanted: [(source 'local'|'partner', channel id)], playing: the channels
    this TV plays now (it lets them go). None = yes; else (code, message)."""
    playing = set(playing or [])
    sources = {s.get("source"): s for s in (status.get("sources") or [])}
    for source in ("local", "partner"):
        ids = {cid for s, cid in wanted if s == source}
        if not ids:
            continue
        src = sources.get(source)
        if src is None or (source == "partner" and not src.get("reachable")):
            name = _source_name(src or {"source": source})
            return "SPLIT_NEEDS_PARTNER", f"{name[0].upper() + name[1:]} is not reachable."
        uses = src.get("uses") or []
        open_ids = {u.get("channel_id") for u in uses}
        need = len([c for c in ids if c not in open_ids])
        freeable = len([u for u in uses if u.get("kind") == "live" and (u.get("mine") or u.get("channel_id") in playing)
                        and (u.get("viewers") or 1) <= 1 and u.get("channel_id") not in ids])
        if need > int(src.get("free") or 0) + freeable:
            name = _source_name(src)
            total = int(src.get("total") or 1)
            if need > total:
                return "STREAMS_BUSY", (f"{name}: these channels need {need} streams at once and there "
                                        f"{'is 1' if total == 1 else f'are {total}'}.")
            what = ", ".join(f"{u.get('channel') or '?'} ({'recording' if u.get('kind') == 'recording' else 'watching'})"
                             for u in uses if u.get("channel_id") not in playing and not u.get("mine")) or "in use"
            return "STREAMS_BUSY", f"{name}: the stream is in use: {what}."
    return None


def skip_byte(t: float, dur: float, size: int) -> int:
    """The byte of second t in a TS recording (the TV's Logic.seekByte)."""
    if dur <= 0 or size <= 0 or t <= 0:
        return 0
    b = int(min(1.0, t / dur) * size / 188) * 188
    return min(b, max(0, size - 188 * 1000))


async def _side(request: web.Request, side, public: str) -> tuple[dict, tuple[str, int] | None]:
    """(the partner's input for this screen, (source, channel id) for a live channel else None)."""
    if not isinstance(side, dict):
        raise SplitError("BAD_INPUT", "Each screen needs a channel or a recording")
    out, use = await _side_input(request, side, public)
    if side.get("seek"):
        out["seek"] = True                        # a jump: srv01 opens this screen again (the other plays on)
    return out, use


async def _side_input(request: web.Request, side: dict, public: str) -> tuple[dict, tuple[str, int] | None]:
    from . import app_api, partner as partner_mod
    from .main import make_live_token
    db_path = app_api._db_path(request)
    if side.get("channel") is not None:
        cid = app_api._int(side.get("channel"))
        channel = await request.config_dict["channels"].get(cid) if cid is not None else None
        allowed = app_api._allowed_ids(request["viewer"])
        if not channel or (allowed and cid not in allowed):
            raise SplitError("CHANNEL_NOT_ALLOWED", "This channel is not in your channel list", 403)
        if partner_mod.is_partner_channel(channel):
            rid = partner_mod.remote_channel_id(channel)
            return {"channel": rid}, ("partner", cid)
        if not channel.get("enabled"):
            raise SplitError("CHANNEL_NOT_ALLOWED", "This channel is switched off", 403)
        if not public:
            raise SplitError("SPLIT_NO_PUBLIC_URL", "This server has no public URL (Admin → Settings)", 503)
        value, _ = make_live_token(db_path, request["viewer"]["id"], channel["slug"])
        from .compose import looks_hls
        conn = await request.config_dict["connections"].get(channel["connection_id"])
        return ({"url": f"{public}/live/{quote(channel['slug'], safe='')}.m3u8?lk={quote(value)}", "live": True,
                 "hls": looks_hls(channel, conn), "key": f"pi-ch:{cid}"}, ("local", cid))
    if side.get("recording") is not None:
        rid = app_api._int(side.get("recording"))
        rec = await request.config_dict["recordings"].get(rid) if rid is not None else None
        if not rec or (rec["viewer_id"] != request["viewer"]["id"] and not app_api._is_manager(request)):
            raise SplitError("NOT_FOUND", "Recording not found", 404)
        offset = max(0.0, app_api._float(side.get("offset"), 0.0) or 0.0)
        at = app_api._float(side.get("at"), 0.0) or 0.0
        link = await asyncio.to_thread(partner_mod.link_of, db_path, rec["id"])
        if link:                                  # it lives on the partner: its own id there
            return {"recording": link["remote_id"], "offset": offset, "at": at, "start": bool(side.get("start"))}, None
        if rec["status"] == "recording":
            sub = f"/recordings/{rec['id']}/live"
            pairs = [("from", "start")] if side.get("start") else [("at", f"{at:.1f}")] if at > 0 else []
            offset = 0.0
        else:
            path = Path(rec["local_path"]) if rec.get("local_path") else None
            if rec["status"] != "completed" or not path or not path.is_file():
                raise SplitError("NOT_ON_SERVER", "This recording is not on the server (any more)", 404)
            size = path.stat().st_size
            byte = skip_byte(offset, float(rec["end_at"]) - float(rec["start_at"]), size)
            sub, pairs = f"/recordings/{rec['id']}/file", ([("skip", str(byte))] if byte else [])
            if byte:
                offset = 0.0                      # the file starts there
        if not public:
            raise SplitError("SPLIT_NO_PUBLIC_URL", "This server has no public URL (Admin → Settings)", 503)
        exp = int(time.time()) + app_api.MEDIA_LINK_TTL
        dev = request["device"]["id"]
        sig = app_api._link_sig(db_path, app_api._link_canonical(sub, pairs, dev, exp))
        qs = "&".join([f"{k}={quote(v)}" for k, v in pairs] + [f"dev={dev}", f"exp={exp}", f"sig={sig}"])
        key = f"pi-rec:{rec['id']}" if rec["status"] != "recording" else f"pi-reclive:{rec['id']}"
        return {"url": f"{public}/api/app/v1{sub}?{qs}", "live": False, "offset": offset, "key": key}, None
    raise SplitError("BAD_INPUT", "Each screen needs a channel or a recording")


def _partner_message(data, default: str) -> tuple[str, str]:
    if isinstance(data, dict) and isinstance(data.get("error"), dict):
        return str(data["error"].get("code") or "SPLIT_FAILED"), str(data["error"].get("message") or default)
    return "SPLIT_FAILED", default


async def _start(request: web.Request, update: bool) -> web.Response:
    from . import app_api, partner as partner_mod
    try:
        body = await request.json()
    except ValueError:
        body = None
    if not isinstance(body, dict):
        return app_api._error("BAD_INPUT", "JSON body expected", 400)
    p = partner_mod.get(app_api._db_path(request))
    if p is None:
        return app_api._error("SPLIT_NEEDS_PARTNER", "Two screens on the TV are combined by the partner server, "
                              "and none is switched on (Admin → Partner).", 503)
    try:
        public = await app_api._public_url(request)
        a, wa = await _side(request, body.get("a"), public)
        b, wb = await _side(request, body.get("b"), public)
        wanted = [w for w in (wa, wb) if w]
        if wanted:
            playing = [x for x in (app_api._int(v) for v in (body.get("playing") or [])) if x is not None]
            # the channels of this TV's combined video make way only when it changes in place (srv01's live
            # compositor closes the old screen first); a replacement holds them until the new video has pictures
            if update and body.get("inplace") and _LIVE.get(request["device"]["id"]):
                playing += _CHANNELS.get(request["device"]["id"], [])
            why = check_streams(await app_api.streams_status_data(request), wanted, playing)
            if why:
                status = 503 if why[0] == "SPLIT_NEEDS_PARTNER" else 409
                return app_api._error(why[0], why[1], status)
    except SplitError as exc:
        return app_api._error(exc.code, exc.message, exc.status)
    dev = request["device"]["id"]
    payload = {k: body.get(k) for k in ("layout", "big", "backdrop", "audio", "sel", "colors", "tracks") if k in body}
    if update and body.get("inplace"):
        payload["inplace"] = True
    payload.update(inputs=[a, b], who=str(dev), label=str(request["viewer"].get("name") or "")[:40],
                   replace=str(body.get("id") or _ACTIVE.get(dev) or ""))
    try:
        status, data = await p.call("POST", "/compose/start", body=payload, timeout=START_TIMEOUT)
    except partner_mod.PartnerDown:
        return app_api._error("SPLIT_NEEDS_PARTNER", f"{p.name} is not reachable: it combines the two screens.", 503)
    if status != 200 or not isinstance(data, dict) or not data.get("url"):
        code, msg = _partner_message(data, f"HTTP {status}")
        if status == 404 and code in ("SPLIT_FAILED", "NOT_FOUND") and not (isinstance(data, dict) and data.get("error")):
            code, msg = "SPLIT_NEEDS_PARTNER", "The partner server's software is too old for this."
        logger.warning("split-refused status=%s code=%s", status, code)
        return app_api._error(code, f"{p.name}: {msg}", status if status in (400, 403, 404, 409) else 502)
    kept = bool(data.get("kept"))
    if not kept:
        _ACTIVE[dev] = str(data.get("id") or "")
        _CHANNELS[dev] = [cid for _src, cid in wanted]
        _LIVE[dev] = bool(data.get("live"))
    logger.info("split-%s device=%s id=%s encoder=%s kept=%s", "update" if update else "start", dev, data.get("id"),
                data.get("encoder"), kept)
    return web.json_response({"id": data.get("id"), "url": data["url"], "encoder": data.get("encoder"),
                              "ready": bool(data.get("ready")), "server": p.name,
                              "layout": data.get("layout"), "backdrop": data.get("backdrop"),
                              "audio": data.get("audio"),
                              "kept": kept, "failed": data.get("failed") or "",
                              "same": bool(data.get("same")), "live": bool(data.get("live")),
                              "changed": data.get("changed") or [], "inputs": data.get("inputs") or [],
                              "tracks": data.get("tracks") or []})


async def app_split_start(request: web.Request) -> web.Response:
    """POST /split/start {"a": {"channel": id} | {"recording": id, "offset": s, "at": unix}, "b": {...},
    "layout", "big", "backdrop", "audio" ('1'|'2'|'both'), "sel", "colors", "playing": [channel ids]}
    -> {"id", "url", "encoder", "ready", "server"}."""
    return await _start(request, False)


async def app_split_update(request: web.Request) -> web.Response:
    """POST /split/update: as start. With "inplace": true and a live compositor on the partner: the running video
    changes (same id and URL, "same": true; a screen with "seek": true or another channel/recording gets a new
    input, the other plays on). Else it replaces the running one (a new URL)."""
    return await _start(request, True)


async def app_split_stop(request: web.Request) -> web.Response:
    from . import app_api, partner as partner_mod
    try:
        body = await request.json()
    except ValueError:
        body = {}
    dev = request["device"]["id"]
    cid = str((body or {}).get("id") or _ACTIVE.get(dev) or "") if isinstance(body, dict) else _ACTIVE.get(dev, "")
    _ACTIVE.pop(dev, None)
    _CHANNELS.pop(dev, None)
    _LIVE.pop(dev, None)
    p = partner_mod.get(app_api._db_path(request))
    if p is None or not cid:
        return web.json_response({"stopped": False})
    try:
        status, data = await p.call("POST", "/compose/stop", body={"id": cid}, timeout=10)
    except partner_mod.PartnerDown:
        return web.json_response({"stopped": False, "reachable": False})
    return web.json_response({"stopped": bool(isinstance(data, dict) and data.get("stopped"))})


def routes(r) -> None:
    r.add_post("/split/start", app_split_start)
    r.add_post("/split/update", app_split_update)
    r.add_post("/split/stop", app_split_stop)
