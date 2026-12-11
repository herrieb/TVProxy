"""Provider films whose sound the TV cannot play (DTS, TrueHD: LG removed them): the picture passed through,
the sound converted to AC3 5.1 (Dolby Digital, which every TV plays) on the fly.

GET /vod/<id>/info               -> {"audio": "dts", "duration_s": 5913.8, "convert": true}   (probed once, kept)
GET /vod/<id>?audio=ac3&start=S  -> MPEG-TS from second S (no byte ranges: the TV seeks by asking again with
                                    another start, its clock starts at 0 there; app.js keeps the offset)
A Pi 2 does this about 4 times faster than real time (measured: 60 s of a DTS 5.1 film in 15 s).
"""
from __future__ import annotations

import asyncio
import json
import logging
import time

from aiohttp import web

from . import media_libs

logger = logging.getLogger("tvproxy.vod_audio")

# what the LG webOS TVs cannot decode (and what Android/desktop players do themselves)
CONVERT = {"dts", "truehd", "mlp"}
PROBE_TIMEOUT = 45

SCHEMA = """
CREATE TABLE IF NOT EXISTS vod_probe (
    url         TEXT PRIMARY KEY,
    audio       TEXT NOT NULL DEFAULT '',
    duration_s  REAL NOT NULL DEFAULT 0,
    probed_at   REAL NOT NULL
);
"""


def init_schema(db) -> None:
    db.executescript(SCHEMA)


def parse_probe(data: dict) -> tuple[str, float]:
    """ffprobe's JSON -> (codec of the first audio stream or "", duration in seconds or 0)."""
    audio = next((s.get("codec_name") or "" for s in data.get("streams") or [] if s.get("codec_type") == "audio"), "")
    try:
        dur = float((data.get("format") or {}).get("duration") or 0)
    except (TypeError, ValueError):
        dur = 0.0
    return audio, dur


def header_args(headers: dict) -> list[str]:
    args = []
    if headers.get("User-Agent"):
        args += ["-user_agent", headers["User-Agent"]]
    rest = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k not in ("User-Agent", "Range"))
    if rest:
        args += ["-headers", rest]
    return args


def convert_args(url: str, headers: dict, start: float) -> list[str]:
    from .audio import ffmpeg_path
    seek = ["-ss", f"{start:.3f}"] if start > 0 else []
    return [ffmpeg_path(), "-hide_banner", "-loglevel", "error", *header_args(headers), *seek, "-i", url,
            "-map", "0:v:0", "-map", "0:a:0", "-c:v", "copy", "-c:a", "ac3", "-b:a", "448k",
            # MPEG-TS, like the recordings and live channels: from a "live" Matroska stream the LG TV played
            # only the sound (11 Dec, Bio-Dome: H.264 + DTS 2.0)
            "-avoid_negative_ts", "make_zero", "-muxdelay", "0", "-muxpreload", "0",
            "-f", "mpegts", "pipe:1"]


def _cached(db, url: str):
    init_schema(db)
    r = db.execute("SELECT audio, duration_s FROM vod_probe WHERE url=?", (url,)).fetchone()
    return (r[0], r[1]) if r else None


def _store(db, url: str, audio: str, dur: float) -> None:
    init_schema(db)
    db.execute("INSERT OR REPLACE INTO vod_probe (url, audio, duration_s, probed_at) VALUES (?,?,?,?)",
               (url, audio, dur, time.time()))
    db.commit()


async def probe(db_path: str, url: str, headers: dict) -> tuple[str, float] | None:
    """(audio codec, duration) of a film, asked once (one short provider connection) and kept."""
    from .app_api import _run
    from .gcast import ffprobe_path
    hit = await _run(db_path, _cached, url)
    if hit:
        return hit
    proc = await asyncio.create_subprocess_exec(
        ffprobe_path(), "-v", "error", *header_args(headers), "-show_entries",
        "stream=codec_type,codec_name:format=duration", "-of", "json", url,
        stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL,
        env=media_libs.env())
    try:
        out, _ = await asyncio.wait_for(proc.communicate(), PROBE_TIMEOUT)
    except asyncio.TimeoutError:
        proc.kill()
        await proc.wait()
        return None
    try:
        audio, dur = parse_probe(json.loads(out or b"{}"))
    except ValueError:
        return None
    if not audio and not dur:
        return None
    await _run(db_path, _store, url, audio, dur)
    return audio, dur


async def info(request: web.Request, url: str, headers: dict, db_path: str) -> web.Response:
    got = await probe(db_path, url, headers)
    if got is None:
        return web.json_response({"audio": "", "duration_s": 0, "convert": False, "known": False})
    audio, dur = got
    return web.json_response({"audio": audio, "duration_s": round(dur, 1), "convert": audio in CONVERT, "known": True})


async def converted(request: web.Request, url: str, headers: dict) -> web.StreamResponse:
    """The film from `start` with AC3 sound, as one MPEG-TS stream (ends when the TV stops reading)."""
    from . import audio as audio_mod
    try:
        start = max(0.0, float(request.query.get("start", "0")))
    except ValueError:
        start = 0.0
    proc = await asyncio.create_subprocess_exec(
        *convert_args(url, headers, start), stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE, env=media_libs.env())
    out = web.StreamResponse(headers={"Content-Type": "video/mp2t", "Cache-Control": "no-store",
                                      "Access-Control-Allow-Origin": "*"})
    sent = 0
    try:
        first = await proc.stdout.read(64 * 1024)
        if not first:
            err = (await proc.stderr.read(2000)).decode("utf-8", "replace").replace(url, "<film>")
            logger.warning("film sound conversion did not start: %s", err.strip()[:300])
            return web.json_response({"error": {"code": "UPSTREAM", "message": "The film could not be converted"}},
                                     status=502)
        await out.prepare(request)
        await out.write(first)
        sent = len(first)
        while chunk := await proc.stdout.read(256 * 1024):
            await out.write(chunk)
            sent += len(chunk)
    except (ConnectionError, asyncio.CancelledError):
        pass
    finally:
        await audio_mod.shielded(audio_mod._stop(proc))
        logger.info("film with converted sound: from %.0f s, %.1f MB sent", start, sent / 1048576)
    return out
