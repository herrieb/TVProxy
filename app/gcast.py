"""Google Cast from the phone (Nest Hub, Chromecast, Nest speakers): POST /cast/google + the signed /cg/ paths.

The Cast device (Default Media Receiver) fetches the media itself, from the public https URL, without headers.
So every URL handed out is signed in its PATH (relative HLS segment URLs keep the signature) and served with
CORS "*" (the App API's on_response_prepare).

- A Nest Hub plays H.264 + AAC/MP3 only, no HEVC/AC-3, no raw MPEG-TS stream: tv-proxy remuxes to HLS with
  ffmpeg (`-c:v copy`; audio copied when AAC/MP3, else `-c:a aac -b:a 128k -ac 2`) into a tmpfs folder
  (/run/tv-proxy/cast/<session>, else /dev/shm). Codecs are probed with ffprobe once and cached.
- Live joins the channel's shared provider stream (main.join_live), like a TV, the recorder and ears-only:
  one provider connection per channel. The H.264 variant (FHD/HD, never 4K/UHD/HEVC by name) is chosen.
- One Google-cast session at a time (a new one stops the old); stopped when no file was fetched for 60 s,
  or when a recording on another channel needs the provider. ffmpeg is killed and reaped; the folder removed.
- Radio: the station's own URL when it is https MP3/AAC; else relayed through /cg/<sig>/radio/<id>.
"""
from __future__ import annotations

import asyncio
import contextlib
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import shutil
import tempfile
import time
from pathlib import Path

import aiohttp
from aiohttp import web

from . import audio as audio_mod
from . import media_libs

logger = logging.getLogger("tvproxy.gcast")

IDLE_SECONDS = 60.0
WATCH_SECONDS = 5.0
LINK_TTL = 12 * 3600
PLAYLIST_WAIT = 25.0            # the first segment (4 s) must be there before the URL goes to the Cast device
PROBE_BYTES = 1_500_000
PROBE_WAIT = 15.0
CODEC_TTL = 7 * 86400
_CODECS: dict = {}               # key -> (video codec, audio codec, time)
_NOT_CAST = re.compile(r"\b(4K|UHD|HEVC|H\.?265)\b", re.I)
_FILE = re.compile(r"^(index\.m3u8|seg\d{1,6}\.ts)$")
_COPY_AUDIO = {"aac", "mp3"}


def ffprobe_path() -> str:
    return os.environ.get("TVPROXY_FFPROBE") or shutil.which("ffprobe") or "/usr/bin/ffprobe"


def cast_root() -> Path:
    """A tmpfs folder for the HLS segments (RAM, not the SD card)."""
    cands = []
    if os.environ.get("TVPROXY_CAST_DIR"):
        cands.append(os.environ["TVPROXY_CAST_DIR"])
    if os.environ.get("RUNTIME_DIRECTORY"):                  # systemd RuntimeDirectory=tv-proxy
        cands.append(os.path.join(os.environ["RUNTIME_DIRECTORY"].split(":")[0], "cast"))
    cands += ["/run/tv-proxy/cast", "/dev/shm/tv-proxy-cast", os.path.join(tempfile.gettempdir(), "tv-proxy-cast")]
    for c in cands:
        try:
            Path(c).mkdir(parents=True, exist_ok=True)
            if os.access(c, os.W_OK):
                return Path(c)
        except OSError:
            continue
    raise RuntimeError("no writable folder for Google Cast")


# --- signed paths -------------------------------------------------------------------------------------------

def _sig(db_path: str, what: str, exp: int) -> str:
    from .admin import server_secret
    mac = hmac.new(server_secret(db_path), f"gcast|{what}|{exp}".encode(), hashlib.sha256).hexdigest()[:32]
    return f"{exp}-{mac}"


def sign(db_path: str, what: str) -> str:
    return _sig(db_path, what, int(time.time()) + LINK_TTL)


def check(db_path: str, sig: str, what: str) -> bool:
    exp, _, _ = sig.partition("-")
    if not exp.isdigit() or int(exp) < time.time():
        return False
    return hmac.compare_digest(_sig(db_path, what, int(exp)), sig)


# --- codecs ---------------------------------------------------------------------------------------------------

def _cached(key):
    got = _CODECS.get(key)
    return got[:2] if got and time.time() - got[2] < CODEC_TTL else None


def parse_probe(text: str) -> tuple[str, str]:
    """ffprobe JSON -> (first video codec, first audio codec), "" when missing."""
    try:
        streams = json.loads(text or "{}").get("streams", [])
    except ValueError:
        streams = []
    v = next((s.get("codec_name", "") for s in streams if s.get("codec_type") == "video"), "")
    a = next((s.get("codec_name", "") for s in streams if s.get("codec_type") == "audio"), "")
    return v, a


async def probe(key, source: str = "pipe:0", data: bytes = b"", headers: dict | None = None) -> tuple[str, str]:
    """(video, audio) codec of a URL/file, or of `data` (a piece of a live stream); cached per key."""
    hit = _cached(key)
    if hit:
        return hit
    args = [ffprobe_path(), "-v", "error", "-analyzeduration", "3000000", "-probesize", str(PROBE_BYTES)]
    if headers and source != "pipe:0":
        if headers.get("User-Agent"):
            args += ["-user_agent", headers["User-Agent"]]
        rest = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k != "User-Agent")
        if rest:
            args += ["-headers", rest]
    args += ["-show_entries", "stream=codec_type,codec_name", "-of", "json", "-i", source]
    proc = await asyncio.create_subprocess_exec(*args, stdin=asyncio.subprocess.PIPE if data else asyncio.subprocess.DEVNULL,
                                                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL,
                                                env=media_libs.env())

    async def feed():
        # ffprobe stops reading (and closes its input) as soon as it knows the codecs: that is fine,
        # the answer is on stdout (communicate() would raise BrokenPipeError and lose it)
        try:
            proc.stdin.write(data)
            await proc.stdin.drain()
        except (BrokenPipeError, ConnectionResetError, ConnectionError):
            pass
        finally:
            with contextlib.suppress(Exception):
                proc.stdin.close()

    feeder = asyncio.ensure_future(feed()) if data else None
    try:
        out = await asyncio.wait_for(proc.stdout.read(), 30)
    except asyncio.TimeoutError:
        out = b""
    finally:
        # stop ffprobe first: its stdin closes, so the feeder's drain() ends (BrokenPipe, caught there). Cancelling the
        # feeder mid-drain instead leaves asyncio's drain waiter with an unretrieved BrokenPipeError in the log.
        await audio_mod.shielded(audio_mod._stop(proc))
        if feeder is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(feeder, 5)
    codecs = parse_probe(out.decode("utf-8", "replace"))
    logger.info("google cast probe %s: video=%s audio=%s", key, codecs[0] or "?", codecs[1] or "?")
    if codecs[0] or codecs[1]:
        _CODECS[key] = (codecs[0], codecs[1], time.time())
    return codecs


def ffmpeg_hls_args(source: str, folder: Path, audio_codec: str, *, start: float = 0.0, realtime: bool = False,
                    headers: dict | None = None, resume: bool = False) -> list[str]:
    args = [audio_mod.ffmpeg_path(), "-hide_banner", "-loglevel", "error", "-fflags", "+genpts+discardcorrupt"]
    if realtime:
        args.append("-re")                          # a film is remuxed at playing speed: ~30 s in RAM, not the film
    if start > 0:
        args += ["-ss", f"{start:.1f}"]
    if headers and source != "pipe:0":
        if headers.get("User-Agent"):
            args += ["-user_agent", headers["User-Agent"]]
        rest = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k != "User-Agent")
        if rest:
            args += ["-headers", rest]
    args += ["-i", source, "-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn", "-c:v", "copy"]
    args += ["-c:a", "copy"] if audio_codec in _COPY_AUDIO else ["-c:a", "aac", "-b:a", "128k", "-ac", "2"]
    # resume: a reconnect writes on in the same playlist (append_list keeps the media sequence and segment numbers
    # going) after an EXT-X-DISCONTINUITY (the timestamps start again), so the Cast device just keeps playing
    flags = "delete_segments+omit_endlist" + ("+append_list+discont_start" if resume else "")
    args += ["-f", "hls", "-hls_time", "4", "-hls_list_size", "6", "-hls_flags", flags,
             "-hls_segment_filename", str(folder / "seg%05d.ts"), str(folder / "index.m3u8")]
    return args


# --- sessions ---------------------------------------------------------------------------------------------------

class CastSession:
    def __init__(self, sid: str, folder: Path, channel_slug: str = "") -> None:
        self.id, self.folder, self.slug = sid, folder, channel_slug
        self.proc = None
        self.feeder = None
        self.shared = self.sub = None
        self.last_fetch = time.monotonic()
        self.stopped = False
        self.errlog = None
        self.key = None                 # what was asked for: the same request again reuses this session
        self.response: dict | None = None
        self.app = None                 # live only: to reconnect when the provider stream breaks
        self.channel: dict | None = None
        self.audio = ""
        self.restarts = 0
        self.last_restart = 0.0
        self.viewer_id = None
        self.slot = None                # a provider film: its stream slot (stream_slots.py), given back on stop


class CastManager:
    """One Google-cast session at a time (Pi 2)."""

    def __init__(self) -> None:
        self.current: CastSession | None = None
        self.watcher: asyncio.Task | None = None
        self.lock = asyncio.Lock()

    async def stop(self, s: CastSession | None = None, why: str = "") -> None:
        await audio_mod.shielded(self._stop(s, why))

    async def _stop(self, s: CastSession | None, why: str) -> None:
        s = s or self.current
        if s is None or s.stopped:
            return
        s.stopped = True
        if self.current is s:
            self.current = None
        if s.feeder is not None:
            s.feeder.cancel()
        if s.shared is not None and s.sub is not None:
            s.shared.unsubscribe(s.sub)             # the last one out closes the provider connection
        await audio_mod._stop(s.proc)
        if s.feeder is not None:
            await asyncio.gather(s.feeder, return_exceptions=True)
        _close_errlog(s)
        _free_slot(s)
        shutil.rmtree(s.folder, ignore_errors=True)
        logger.info("google cast %s stopped (%s)", s.id, why or "stop")

    def watch(self, db_path: str) -> None:
        if self.watcher is None or self.watcher.done():
            self.watcher = asyncio.create_task(self._watch(db_path))

    async def _watch(self, db_path: str) -> None:
        while self.current is not None:
            await asyncio.sleep(WATCH_SECONDS)
            s = self.current
            if s is None:
                break
            if time.monotonic() - s.last_fetch > IDLE_SECONDS:
                await self.stop(s, "idle")
            elif s.proc is not None and s.proc.returncode is not None:
                _log_ffmpeg_error(s, "ended")
                if await _reconnect_live(s):
                    continue
                await self.stop(s, "ffmpeg ended")
            elif s.slug and await audio_mod._other_channel_has_priority(db_path, s.slug):
                await self.stop(s, "a recording needs the connection")


async def _wait_for_playlist(s: CastSession) -> bool:
    end = time.monotonic() + PLAYLIST_WAIT
    pl = s.folder / "index.m3u8"
    while time.monotonic() < end:
        if pl.is_file() and "#EXTINF" in pl.read_text(errors="replace"):
            return True
        if s.proc is not None and s.proc.returncode is not None:
            _log_ffmpeg_error(s)
            return False
        await asyncio.sleep(0.2)
    _log_ffmpeg_error(s)
    return False


def _log_ffmpeg_error(s: "CastSession", what: str = "did not start") -> None:
    try:
        tail = (s.folder / "ffmpeg.err").read_bytes()[-600:].decode("utf-8", "replace").strip()
    except OSError:
        tail = ""
    logger.warning("google cast %s: ffmpeg %s (rc=%s) %s", s.id, what,
                   s.proc.returncode if s.proc is not None else None, tail.replace("\n", " | ") or "(no output)")


async def _start_ffmpeg(s: CastSession, args: list[str], first: bytes = b"") -> None:
    s.errlog = open(s.folder / "ffmpeg.err", "wb")
    s.proc = await asyncio.create_subprocess_exec(
        *args, stdin=asyncio.subprocess.PIPE if s.sub else asyncio.subprocess.DEVNULL,
        stdout=asyncio.subprocess.DEVNULL, stderr=s.errlog, env=media_libs.env())
    if s.sub is not None:
        async def feed():
            try:
                if first:
                    s.proc.stdin.write(first)
                    await s.proc.stdin.drain()
            except (BrokenPipeError, ConnectionResetError, ConnectionError):
                return
            await audio_mod._feed(s.proc, s.sub)
        s.feeder = asyncio.create_task(feed())


def _close_errlog(s: CastSession) -> None:
    if s.errlog is not None:
        with contextlib.suppress(OSError):
            s.errlog.close()
        s.errlog = None


def _free_slot(s: CastSession) -> None:
    if s.slot is not None:
        s.slot.release()
        s.slot = None


async def _reset(s: CastSession) -> None:
    """Undo a start that did not work (same session, same folder, empty again)."""
    if s.feeder is not None:
        s.feeder.cancel()
    if s.shared is not None and s.sub is not None:
        s.shared.unsubscribe(s.sub)
    await audio_mod._stop(s.proc)
    if s.feeder is not None:
        await asyncio.gather(s.feeder, return_exceptions=True)
    _close_errlog(s)
    _free_slot(s)
    s.proc = s.feeder = s.shared = s.sub = None
    for f in s.folder.glob("*"):
        with contextlib.suppress(OSError):
            f.unlink()


MAX_RESTARTS = 3
RESTART_FETCH_WINDOW = 20.0     # only while the Cast device fetched something lately (it is still playing)
RESTART_PAUSE = 5.0


async def _reconnect_live(s: CastSession) -> bool:
    """The provider stream of a live cast ended (often: something else took the one provider connection).
    Join the channel again and write on in the same playlist. At most MAX_RESTARTS times per cast, so a cast
    never keeps fighting a phone or TV that plays another channel."""
    from . import main as main_mod
    if s.channel is None or s.app is None or s.restarts >= MAX_RESTARTS:
        return False
    if time.monotonic() - s.last_fetch > RESTART_FETCH_WINDOW:
        return False
    wait = RESTART_PAUSE - (time.monotonic() - s.last_restart)
    if wait > 0:
        await asyncio.sleep(wait)
    s.restarts += 1
    s.last_restart = time.monotonic()
    if s.feeder is not None:
        s.feeder.cancel()
    if s.shared is not None and s.sub is not None:
        s.shared.unsubscribe(s.sub)
    await audio_mod._stop(s.proc)
    if s.feeder is not None:
        await asyncio.gather(s.feeder, return_exceptions=True)
    _close_errlog(s)
    s.proc = s.feeder = s.shared = s.sub = None
    if s.stopped:
        return False
    c = s.channel
    kind, found = await main_mod.join_live(s.app, s.app["session"], c, "TVProxy-cast", "cast", s.viewer_id)
    if kind == "error" or s.stopped:
        logger.info("google cast %s: reconnect %d to %s failed (%s)", s.id, s.restarts, c["display_name"], found)
        if kind == "shared":
            found[0].unsubscribe(found[1])
        return s.restarts < MAX_RESTARTS and not s.stopped     # the watcher tries again in a moment
    if kind == "shared":
        s.shared, s.sub = found
        source, headers = "pipe:0", None
    else:
        source, headers = found
    await _start_ffmpeg(s, ffmpeg_hls_args(source, s.folder, s.audio, headers=headers, resume=True))
    if s.stopped:                       # stopped (a new cast) while ffmpeg was starting: undo it
        await _reset(s)
        return False
    logger.info("google cast %s: reconnected to %s (%d/%d)", s.id, c["display_name"], s.restarts, MAX_RESTARTS)
    return True


async def _read_some(sub, size: int, wait: float) -> bytes:
    """The first `size` bytes of a shared stream (for ffprobe); less when it ends or takes too long."""
    got, n = [], 0
    end = time.monotonic() + wait
    while n < size:
        left = end - time.monotonic()
        if left <= 0:
            break
        try:
            chunk = await asyncio.wait_for(sub.queue.get(), left)
        except asyncio.TimeoutError:
            break
        if chunk is None:
            break
        got.append(chunk)
        n += len(chunk)
    return b"".join(got)


# --- what to cast --------------------------------------------------------------------------------------------------

class NotCastable(Exception):
    def __init__(self, message: str, status: int = 422, code: str = "NOT_CASTABLE", **extra) -> None:
        super().__init__(message)
        self.status, self.code, self.extra = status, code, extra


def _busy(found) -> NotCastable:
    """No provider stream slot free (stream_slots.py): 503 STREAMS_BUSY."""
    from .app_api import public_uses
    return NotCastable(found.message, 503, "STREAMS_BUSY", total=found.total, uses=public_uses(found.uses))


_HIGH_FPS = re.compile(r"\b(P?50|P?60)\s*(FPS)?\b", re.I)


def live_candidates(channel: dict, all_channels: list[dict], allowed: list[int]) -> list[dict]:
    """The channel's versions a Nest Hub can play: same base name, enabled, allowed, never 4K/UHD/HEVC.
    LOWEST quality first (SD -> plain -> HD/720p -> HD 50 -> FHD): a Nest Hub's screen is 1024x600 and the
    Pi/Wi-Fi carry less; a higher one is only tried when the lower one is not H.264 or does not start."""
    from .recorder import _base_name, _quality_rank
    base = _base_name(channel["display_name"])
    out = [c for c in all_channels
           if c.get("enabled", 1) and _base_name(c["display_name"]) == base
           and (not allowed or c["id"] in allowed) and not _NOT_CAST.search(c["display_name"])
           and "/movie/" not in (c.get("upstream_path") or "") and "/series/" not in (c.get("upstream_path") or "")]
    return sorted(out, key=lambda c: (-_quality_rank(c["display_name"]), bool(_HIGH_FPS.search(c["display_name"])),
                                      c["id"] != channel["id"], c["id"]))


async def _start_live(request, s: CastSession, channel: dict) -> dict:
    from . import app_api as api
    from . import main as main_mod
    allowed = api._allowed_ids(request["viewer"])
    every = await request.config_dict["channels"].list_all()
    tried_hevc = False
    hub = request.config_dict.get("stream_hub")
    candidates = live_candidates(channel, every, allowed)
    # a version that already streams (the phone that is casting, a TV, a recording) goes first: the provider
    # gives one connection, so a second version would cut the first one off (or be refused: 407)
    candidates.sort(key=lambda c: hub is None or hub.get(c["id"]) is None)
    s.viewer_id = request["viewer"]["id"]
    busy = None
    for c in candidates:
        hit = _cached(("ch", c["id"]))
        if hit and hit[0] != "h264":
            tried_hevc = True
            continue
        kind, found = await main_mod.join_live(request.config_dict, request.config_dict["session"], c, "TVProxy-cast",
                                               "cast", s.viewer_id)
        if kind == "error":
            if found == "streams-busy":
                busy = found
            continue
        first = b""
        if kind == "shared":
            s.shared, s.sub = found
            if hit is None:
                first = await _read_some(s.sub, PROBE_BYTES, PROBE_WAIT)
                hit = await probe(("ch", c["id"]), data=first) if first else ("", "")
            source, headers = "pipe:0", None
        else:
            source, headers = found
            hit = hit or await probe(("ch", c["id"]), source, headers=headers)
        if hit[0] != "h264":
            tried_hevc = tried_hevc or hit[0] in ("hevc", "h265")
            if s.sub is not None:
                s.shared.unsubscribe(s.sub)
                s.shared = s.sub = None
            continue
        s.slug = c["slug"]
        await _start_ffmpeg(s, ffmpeg_hls_args(source, s.folder, hit[1], headers=headers), first)
        if await _wait_for_playlist(s):
            s.app, s.channel, s.audio = request.config_dict, c, hit[1]
            return {"title": c["display_name"], "channel": c}
        logger.info("google cast: %s did not start, trying the next quality", c["display_name"])
        await _reset(s)                              # does not start: the next (higher) quality
    if tried_hevc:
        raise NotCastable("This channel is only available in HEVC/4K; a Nest Hub cannot play it")
    if busy is not None:
        raise _busy(busy)
    raise NotCastable("This channel cannot be cast right now (the provider does not give it)", 502, "UPSTREAM")


async def _vod_source(request, vod: int) -> tuple[str, dict, dict]:
    from . import app_api as api
    allowed = api._allowed_ids(request["viewer"])
    if allowed and vod not in allowed:
        raise NotCastable("Unknown film", 404, "NOT_FOUND")

    def row(db):
        r = db.execute("SELECT c.id, c.connection_id, c.display_name, c.logo_url, c.upstream_path, c.enabled, "
                       "k.base_url, k.auth_header "
                       "FROM channels c JOIN connections k ON k.id=c.connection_id WHERE c.id=?", (vod,)).fetchone()
        return dict(r) if r else None
    ch = await api._run(api._db_path(request), row)
    if not ch or not ch["enabled"] or ("/movie/" not in ch["upstream_path"] and "/series/" not in ch["upstream_path"]):
        raise NotCastable("Unknown film", 404, "NOT_FOUND")
    url = ch["upstream_path"]
    if not url.startswith(("http://", "https://")):
        url = ch["base_url"].rstrip("/") + "/" + url.lstrip("/")
    headers = {"User-Agent": "Mozilla/5.0"}
    if ch.get("auth_header"):
        headers["Authorization"] = ch["auth_header"]
    return url, headers, ch


async def _start_file(s: CastSession, key, source: str, headers: dict | None, position: float) -> None:
    v, a = await probe(key, source, headers=headers)
    if v in ("hevc", "h265"):
        raise NotCastable("This film is HEVC; a Nest Hub cannot play it")
    if v != "h264":
        raise NotCastable(f"This video cannot be cast ({v or 'unknown format'})")
    await _start_ffmpeg(s, ffmpeg_hls_args(source, s.folder, a, start=position, realtime=True, headers=headers))


def radio_direct(url: str, content_type: str) -> str:
    """The content type to hand the station URL itself to Cast ("" = relay it through the Pi)."""
    ct = (content_type or "").split(";")[0].strip().lower()
    if not url.lower().startswith("https://"):
        return ""
    if ct in ("audio/mpeg", "audio/mp3"):
        return "audio/mpeg"
    if ct in ("audio/aac", "audio/aacp", "audio/x-aac"):
        return "audio/aac"
    return ""


async def _radio(request, station_id: int, public: str) -> dict:
    from . import app_api as api
    from . import radio as radio_mod
    st = await api._run(api._db_path(request), lambda db: radio_mod.get(db, station_id))
    if not st or not st.get("enabled", True):
        raise NotCastable("Unknown radio station", 404, "NOT_FOUND")
    logo = f"{public}/api/app/v1/radio/{station_id}/logo"
    base = {"title": st["name"], "subtitle": st.get("country") or "Radio", "image": logo, "stream_type": "LIVE"}
    ctype = ""
    if not st.get("hls"):
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as c:
                async with c.get(st["stream_url"], headers={"User-Agent": "Mozilla/5.0", "Icy-MetaData": "0"}) as r:
                    ctype = r.headers.get("Content-Type", "")
        except (aiohttp.ClientError, asyncio.TimeoutError):
            ctype = ""
        direct = radio_direct(st["stream_url"], ctype)
        if direct:
            return {**base, "url": st["stream_url"], "content_type": direct}
    sig = sign(api._db_path(request), f"radio/{station_id}")
    relayed = "audio/aac" if st.get("hls") or "aac" in ctype.lower() else "audio/mpeg"
    return {**base, "url": f"{public}/api/app/v1/cg/{sig}/radio/{station_id}", "content_type": relayed}


async def app_cast_google(request: web.Request) -> web.Response:
    """POST /cast/google {"item": {...}, "position_s": 0} -> what the phone hands to the Cast device."""
    from . import app_api as api
    from .more import ITEM_KINDS
    try:
        data = await request.json()
    except ValueError:
        return api._error("INVALID_JSON", "Request body must be JSON", 400)
    item = data.get("item") if isinstance(data, dict) else None
    if not isinstance(item, dict) or item.get("kind") not in ITEM_KINDS:
        return api._error("VALIDATION_ERROR", "an item with a known kind is required", 422)
    kind = item["kind"]
    position = max(0.0, api._float(data.get("position_s"), 0.0) or 0.0)
    public = await api._public_url(request)
    if not public.startswith("https://"):
        return api._error("NOT_CASTABLE", "The server has no public https address (setting public_url)", 422)
    db_path = api._db_path(request)
    try:
        if kind == "radio":
            sid = api._int(item.get("station_id"))
            if not sid:
                return api._error("VALIDATION_ERROR", "station_id is required for radio", 422)
            return web.json_response(await _radio(request, sid, public))
        return await _cast_video(request, kind, item, position, public, db_path)
    except NotCastable as exc:
        return api._error(exc.code, str(exc), exc.status, **exc.extra)


async def _cast_video(request, kind, item, position, public, db_path) -> web.Response:
    from . import app_api as api
    manager: CastManager = request.config_dict["gcast"]
    key = (kind, json.dumps(item, sort_keys=True, default=str), round(position))
    async with manager.lock:
        cur = manager.current
        if (cur is not None and not cur.stopped and cur.key == key and cur.response is not None
                and cur.proc is not None and cur.proc.returncode is None):
            cur.last_fetch = time.monotonic()
            logger.info("google cast %s: same request again, reusing it", cur.id)
            return web.json_response(cur.response)
        await manager.stop(why="a new cast")               # one at a time: the new one wins
        sid = secrets.token_hex(8)
        folder = cast_root() / sid
        folder.mkdir(parents=True, exist_ok=True)
        s = CastSession(sid, folder)
        manager.current = s
        try:
            meta = await _start_kind(request, s, kind, item, position, public, db_path)
            if not await _wait_for_playlist(s):
                raise NotCastable("The stream did not start", 502, "UPSTREAM")
        except BaseException:
            await manager.stop(s, "failed to start")
            raise
        s.last_fetch = time.monotonic()
        manager.watch(db_path)
    sig = sign(db_path, f"session/{sid}")
    logger.info("google cast %s started: %s %s", sid, kind, meta.get("title"))
    s.key = key
    s.response = {"url": f"{public}/api/app/v1/cg/{sig}/{sid}/index.m3u8",
                  "content_type": "application/x-mpegURL", "stream_type": "LIVE",
                  "title": meta.get("title", ""), "subtitle": meta.get("subtitle", ""),
                  "image": meta.get("image", ""), "seekable": False}
    return web.json_response(s.response)


async def _start_kind(request, s, kind, item, position, public, db_path) -> dict:
    from . import app_api as api
    if kind == "live":
        cid = api._int(item.get("channel_id"))
        channel = await request.config_dict["channels"].get(cid) if cid else None
        allowed = api._allowed_ids(request["viewer"])
        if not channel or not channel.get("enabled", 1) or (allowed and cid not in allowed):
            raise NotCastable("No such channel", 404, "NOT_FOUND")
        if await audio_mod._other_channel_has_priority(db_path, channel["slug"]):
            raise NotCastable("A recording on another channel needs the connection now", 409, "RECORDING")
        got = await _start_live(request, s, channel)
        c = got["channel"]
        return {"title": c["display_name"], "subtitle": c.get("description") or "Live TV",
                "image": api._img_url(public, db_path, c.get("logo_url") or "")}
    if kind in ("provider", "episode") or (kind == "film" and str(item.get("film_id", "")).startswith("p")):
        vod = api._int(item.get("vod")) or api._int(str(item.get("film_id", ""))[1:])
        if not vod:
            raise NotCastable("vod is required", 422, "VALIDATION_ERROR")
        url, headers, ch = await _vod_source(request, vod)
        from .stream_slots import StreamsBusy
        try:
            s.slot = await api.take_film_slot(request.config_dict, ch, request["viewer"]["id"])
        except StreamsBusy as exc:
            raise _busy(exc)
        if s.slot is not None:
            url = s.slot.url(url)
            manager = request.config_dict["gcast"]
            s.slot.preempt = lambda: asyncio.ensure_future(manager.stop(s, "a recording needs the provider stream"))
        await _start_file(s, ("vod", vod), url, headers, position)
        return {"title": item.get("title") or ch["display_name"], "subtitle": "Film" if kind != "episode" else "Series",
                "image": api._img_url(public, db_path, ch.get("logo_url") or "")}
    if kind == "recording":
        rid = api._int(item.get("recording_id"))
        rec = await request.config_dict["recordings"].get(rid) if rid else None
        if not rec or (rec.get("viewer_id") != request["viewer"]["id"] and not api._is_manager(request)):
            raise NotCastable("Unknown recording", 404, "NOT_FOUND")
        path = Path(rec["local_path"]) if rec.get("local_path") else None
        root = api._recording_dir().resolve()
        if rec["status"] != "completed" or not path or not path.is_file() or not path.resolve().is_relative_to(root):
            raise NotCastable("This recording is not on this server (any more)", 404, "NOT_ON_SERVER")
        await _start_file(s, ("rec", rid, path.stat().st_size), str(path), None, position)
        return {"title": rec.get("title") or "Recording", "subtitle": "Recording", "image": ""}
    if kind == "film":
        from . import home_media
        fid = str(item.get("film_id", ""))
        try:
            data = await home_media.library()
        except home_media.HomeUnreachable:
            raise NotCastable("The home server cannot be reached", 502, "UPSTREAM")
        it = next((x for x in home_media.app_items(data, set(), {}) if x["id"] == fid and x["sources"]), None)
        if not it:
            raise NotCastable("Unknown film", 404, "NOT_FOUND")
        await _start_file(s, ("film", fid), it["sources"][0]["url"], None, position)
        return {"title": it.get("title", ""), "subtitle": it.get("year", "") or "Film", "image": ""}
    raise NotCastable("This cannot be cast")


# --- the signed files the Cast device fetches -------------------------------------------------------------------

async def app_cg_file(request: web.Request) -> web.StreamResponse:
    """GET /cg/<sig>/<session>/index.m3u8 | segNNNNN.ts (no token: the signature is in the path)."""
    from . import app_api as api
    sig, sid, name = request.match_info["sig"], request.match_info["session"], request.match_info["name"]
    if not check(api._db_path(request), sig, f"session/{sid}"):
        return api._error("FORBIDDEN", "This cast link is not valid (any more)", 403)
    s: CastSession | None = request.config_dict["gcast"].current
    if s is None or s.id != sid or not _FILE.match(name):
        return api._error("NOT_FOUND", "This cast has ended", 404)
    s.last_fetch = time.monotonic()
    path = s.folder / name
    if not path.is_file():
        return api._error("NOT_FOUND", "Not there (yet)", 404)
    if name.endswith(".m3u8"):
        return web.Response(body=path.read_bytes(), headers={"Content-Type": "application/vnd.apple.mpegurl",
                                                             "Cache-Control": "no-cache"})
    return web.FileResponse(path, headers={"Content-Type": "video/mp2t", "Cache-Control": "max-age=60"})


async def app_cg_radio(request: web.Request) -> web.StreamResponse:
    """GET /cg/<sig>/radio/<id>: a station that is not https MP3/AAC, relayed (HLS stations: ffmpeg -> ADTS)."""
    from . import app_api as api
    from . import radio as radio_mod
    sig, station_id = request.match_info["sig"], api._int(request.match_info["id"])
    if not station_id or not check(api._db_path(request), sig, f"radio/{station_id}"):
        return api._error("FORBIDDEN", "This cast link is not valid (any more)", 403)
    st = await api._run(api._db_path(request), lambda db: radio_mod.get(db, station_id))
    if not st:
        return api._error("NOT_FOUND", "Unknown radio station", 404)
    from . import radio_viz
    vid = request.query.get("viz", "")
    if vid and radio_viz.VIZ_ID.match(vid):              # the TV: through a buffer (pause & rewind, radio_shift)
        from . import radio_shift
        b = await radio_shift.get_or_start(request, vid, st, dim=request.query.get("dim") == "1")
        return await radio_shift.serve(request, b)
    meter = None
    try:
        if st.get("hls"):
            return await _radio_hls(request, st["stream_url"], meter)
        return await _radio_relay(request, st, meter)
    finally:
        await radio_viz.close_meter(request.config_dict, meter)


async def _radio_relay(request: web.Request, st: dict, meter=None) -> web.StreamResponse:
    from . import app_api as api
    try:
        session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(sock_connect=10, sock_read=60))
        up = await session.get(st["stream_url"], headers={"User-Agent": "Mozilla/5.0", "Icy-MetaData": "0"})
    except (aiohttp.ClientError, asyncio.TimeoutError):
        await session.close()
        return api._error("UPSTREAM", "The station does not answer", 502)
    try:
        if up.status != 200:
            return api._error("UPSTREAM", f"The station answered {up.status}", 502)
        ctype = up.headers.get("Content-Type", "audio/mpeg").split(";")[0]
        out = web.StreamResponse(headers={"Content-Type": ctype, "Cache-Control": "no-store"})
        await out.prepare(request)
        with contextlib.suppress(ConnectionError, aiohttp.ClientError, asyncio.TimeoutError):
            async for chunk in up.content.iter_chunked(16 * 1024):
                await out.write(chunk)
                if meter is not None:
                    meter.feed(chunk)
        return out
    finally:
        up.release()
        await session.close()


async def _radio_hls(request: web.Request, url: str, meter=None) -> web.StreamResponse:
    proc = await asyncio.create_subprocess_exec(
        audio_mod.ffmpeg_path(), "-hide_banner", "-loglevel", "error", "-i", url, "-vn", "-c:a", "copy",
        "-f", "adts", "pipe:1", stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.DEVNULL, env=media_libs.env())
    out = web.StreamResponse(headers={"Content-Type": "audio/aac", "Cache-Control": "no-store"})
    try:
        await out.prepare(request)
        while chunk := await proc.stdout.read(16 * 1024):
            await out.write(chunk)
            if meter is not None:
                meter.feed(chunk)
    except ConnectionError:
        pass
    finally:
        await audio_mod.shielded(audio_mod._stop(proc))
    return out


async def app_cg_radio_viz(request: web.Request) -> web.Response:
    """GET /cg/<sig>/radio/<id>/viz?s=<viz id>&from=<seconds>: the measured levels of that TV's relay (radio_viz)."""
    from . import app_api as api
    from . import radio_viz
    sig, station_id = request.match_info["sig"], api._int(request.match_info["id"])
    if not station_id or not check(api._db_path(request), sig, f"radio/{station_id}"):
        return api._error("FORBIDDEN", "This link is not valid (any more)", 403)
    from . import radio_shift
    vid = request.query.get("s", "")
    if request.query.get("pos") == "1":           # where live is now in this TV's buffer (pause & rewind)
        got = radio_shift.position(request.config_dict, vid)
        return web.json_response(got or {"live_s": 0, "since_s": 0, "ended": True},
                                 status=200 if got else 404, headers={"Cache-Control": "no-store"})
    if request.query.get("stop") == "1" or request.query.get("end") == "1":
        # stop=1: the meter goes (the sound may play on); end=1, or nobody listening any more: the buffer too
        b = request.config_dict["radio_shift"].get(vid)
        if b is not None and (request.query.get("end") == "1" or b.readers == 0):
            await radio_shift.close(request.config_dict, b)
        m = request.config_dict["radio_viz"].get(vid)
        if m is not None:
            await radio_viz.close_meter(request.config_dict, m)
        return web.json_response({"stopped": True})
    m = request.config_dict["radio_viz"].get(vid)
    if m is None:
        return api._error("NOT_FOUND", "No measured sound for this stream", 404)
    if request.query.get("pause") == "1":         # Dimmed: no picture, nothing to measure; the sound plays on
        await m.pause()
        return web.json_response({"measuring": False})
    if request.query.get("resume") == "1":        # a picture again: measuring from here, in stream time
        return web.json_response({"measuring": await m.resume()})
    try:
        start = max(0.0, float(request.query.get("from", "0")))
    except ValueError:
        start = 0.0
    return web.json_response(m.window(start), headers={"Cache-Control": "no-store"})


async def on_cleanup(app: web.Application) -> None:
    from . import radio_viz, radio_shift
    await radio_shift.close_all(app)
    await radio_viz.close_all(app)
    manager: CastManager = app["gcast"]
    await manager.stop(why="server stops")
    if manager.watcher is not None:
        manager.watcher.cancel()
        await asyncio.gather(manager.watcher, return_exceptions=True)
