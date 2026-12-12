"""Ears-only: the sound of a live channel, without the picture (GET /api/app/v1/audio/live/<id>).

The phone keeps playing with the screen off; sound only is ~0.1 GB/hour instead of 2-3 GB.

- The provider allows one connection, so the audio joins the channel's shared provider
  stream (sharing.py, via main.join_live): a TV or a recording on the same channel and an
  audio listener use one provider connection. Only when the provider answers with an HLS
  playlist (cannot be shared) does ffmpeg read the provider itself.
- ffmpeg only remuxes (`-vn -c:a copy`, no transcoding: the Pi 2 has little CPU) into
  MPEG-TS with just the audio track (Content-Type video/mp2t: every player knows it, and
  MPEG-TS carries AAC, MP2 and AC-3 alike, which ADTS does not).
- At most MAX_SESSIONS at a time. ffmpeg is killed and reaped (no zombies) as soon as the
  listener goes away, the provider stream ends, or a recording on another channel needs
  the provider connection (the same rule the TV relay follows).
"""
from __future__ import annotations

import asyncio
import contextlib
import logging
import os
import shutil
import time

from . import media_libs

from aiohttp import web

logger = logging.getLogger("tvproxy.audio")

MAX_SESSIONS = 2
PRIORITY_CHECK_SECONDS = 5.0
RECORDING_LEAD = int(os.environ.get("MEDIA_RECORDING_LEAD", "60"))
READ_SIZE = 16 * 1024


def ffmpeg_path() -> str:
    return os.environ.get("TVPROXY_FFMPEG") or shutil.which("ffmpeg") or "/usr/bin/ffmpeg"


def ffmpeg_args(source: str, headers: dict | None = None) -> list[str]:
    """ffmpeg reading `source` ("pipe:0" or a provider URL), writing audio-only MPEG-TS to stdout."""
    args = [ffmpeg_path(), "-hide_banner", "-loglevel", "error",
            "-fflags", "+genpts+discardcorrupt", "-probesize", "2000000", "-analyzeduration", "3000000"]
    if headers and source != "pipe:0":
        ua = headers.get("User-Agent")
        if ua:
            args += ["-user_agent", ua]
        rest = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k != "User-Agent")
        if rest:
            args += ["-headers", rest]
    args += ["-i", source, "-map", "0:a:0", "-vn", "-sn", "-dn", "-c:a", "copy",
             "-f", "mpegts", "-muxdelay", "0", "-flush_packets", "1", "pipe:1"]
    return args


class AudioSessions:
    """The running audio-only sessions (and their ffmpeg processes, for the tests)."""

    def __init__(self, limit: int = MAX_SESSIONS) -> None:
        self.limit = limit
        self.running: dict[int, dict] = {}
        self._next = 0

    def reserve(self, channel_id: int) -> int | None:
        if len(self.running) >= self.limit:
            return None
        self._next += 1
        self.running[self._next] = {"channel_id": channel_id, "since": time.time(), "proc": None}
        return self._next

    def release(self, sid: int) -> None:
        self.running.pop(sid, None)


async def _stop(proc: asyncio.subprocess.Process | None) -> None:
    """Kill ffmpeg and wait for it, so it never lingers as a zombie."""
    if proc is None:
        return
    if proc.stdin is not None and not proc.stdin.is_closing():
        with contextlib.suppress(Exception):
            proc.stdin.close()
    if proc.returncode is None:
        with contextlib.suppress(ProcessLookupError):
            proc.kill()
    # asyncio's wait() only returns once the pipes are closed too: a paused stdout (nobody read it) would keep it
    # waiting for ever, so read what is left up to EOF (the dead process closed its end)
    if proc.stdout is not None:
        with contextlib.suppress(Exception):
            await asyncio.wait_for(proc.stdout.read(), 5)
    with contextlib.suppress(Exception):
        await asyncio.wait_for(proc.wait(), 10)


async def shielded(coro) -> None:
    """Run clean-up to the end even when the request's task is cancelled (aiohttp cancels the handler when the
    client goes away): cancelled half-way, the process would stay a zombie and the session slot stay taken."""
    task = asyncio.ensure_future(coro)
    try:
        await asyncio.shield(task)
    except asyncio.CancelledError:
        await asyncio.wait([task])          # finish first, then let the cancellation through
        raise


async def _feed(proc: asyncio.subprocess.Process, sub) -> None:
    """Copy the shared provider stream into ffmpeg's stdin until either ends."""
    try:
        while (chunk := await sub.queue.get()) is not None:
            proc.stdin.write(chunk)
            await proc.stdin.drain()
    except (BrokenPipeError, ConnectionResetError, ConnectionError):
        pass
    finally:
        with contextlib.suppress(Exception):
            proc.stdin.close()


async def _other_channel_has_priority(db_path: str, slug: str) -> bool:
    from .media import recording_has_priority
    try:
        rec = await asyncio.to_thread(recording_has_priority, db_path, RECORDING_LEAD)
    except Exception:   # never cut the sound because the check itself failed
        logger.exception("audio: recording priority check failed")
        return False
    from .media import priority_blocks
    return priority_blocks(rec, slug)


async def app_audio_live(request: web.Request) -> web.StreamResponse:
    """GET /audio/live/<channel_id>: the channel's sound only (MPEG-TS), streamed until the client leaves."""
    from . import app_api as api
    from . import main as main_mod
    channel_id = api._int(request.match_info["id"])
    allowed = api._allowed_ids(request["viewer"])
    channel = await request.config_dict["channels"].get(channel_id) if channel_id else None
    if not channel or not channel.get("enabled", 1) or (allowed and channel_id not in allowed):
        return api._error("NOT_FOUND", "No such channel", 404)
    db_path = api._db_path(request)
    if await _other_channel_has_priority(db_path, channel["slug"]):
        return api._error("RECORDING", "A recording on another channel needs the connection now", 409)
    sessions: AudioSessions = request.config_dict["audio_sessions"]
    sid = sessions.reserve(channel_id)
    if sid is None:
        return api._error("BUSY", f"At most {sessions.limit} sound-only listeners at a time", 503)
    proc = feeder = None
    shared = sub = None
    streams = request.config_dict.get("active_streams")
    stream_id = None
    out = None
    try:
        kind, found = await main_mod.join_live(request.config_dict, request.config_dict["session"], channel,
                                               "TVProxy-audio", "audio", request["viewer"]["id"])
        if kind == "error" and found == "streams-busy":
            return api.busy_error(found)
        if kind == "error":
            return api._error("UPSTREAM", "The provider does not give this channel now (%s)" % found, 502)
        if kind == "shared":
            shared, sub = found
            args = ffmpeg_args("pipe:0")
        else:
            args = ffmpeg_args(found[0], found[1])
        try:
            proc = await asyncio.create_subprocess_exec(
                *args, stdin=asyncio.subprocess.PIPE if sub else asyncio.subprocess.DEVNULL,
                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL, env=media_libs.env())
        except OSError as exc:
            logger.error("audio: cannot start ffmpeg: %s", exc)
            return api._error("UNAVAILABLE", "Sound only is not available on this server", 503)
        sessions.running[sid]["proc"] = proc
        if sub is not None:
            feeder = asyncio.create_task(_feed(proc, sub))
        out = web.StreamResponse(headers={"Content-Type": "video/mp2t", "Cache-Control": "no-store"})
        await out.prepare(request)
        if streams is not None:
            stream_id = streams.add(request["viewer"]["id"], channel_id, channel["slug"], "TVProxy-audio",
                                    request.headers.get("X-Real-IP") or request.remote or "")
        logger.info("audio start slug=%s shared=%s sessions=%d", channel["slug"], sub is not None,
                    len(sessions.running))
        next_check = time.monotonic() + PRIORITY_CHECK_SECONDS
        while True:
            try:
                chunk = await asyncio.wait_for(proc.stdout.read(READ_SIZE), 2.0)
            except asyncio.TimeoutError:            # no sound for a moment: is the listener still there?
                if request.transport is None or request.transport.is_closing():
                    logger.info("audio listener left slug=%s", channel["slug"])
                    break
                continue
            if not chunk:
                break
            await out.write(chunk)
            if time.monotonic() >= next_check:
                next_check = time.monotonic() + PRIORITY_CHECK_SECONDS
                if await _other_channel_has_priority(db_path, channel["slug"]):
                    logger.info("audio %s stopped: a recording needs the connection", channel["slug"])
                    break
        return out
    except ConnectionError:              # (ConnectionResetError too) the listener left
        logger.info("audio listener left slug=%s", channel["slug"])
        return out
    finally:
        if feeder is not None:
            feeder.cancel()
        if shared is not None and sub is not None:
            shared.unsubscribe(sub)      # the last one out closes the provider connection

        async def cleanup():
            try:
                await _stop(proc)
                if feeder is not None:
                    await asyncio.gather(feeder, return_exceptions=True)
            finally:
                if stream_id is not None:
                    streams.remove(stream_id)
                sessions.release(sid)
        await shielded(cleanup())
