"""The TV's radio visualizer: the sound measured on the server, in sync with what the TV plays.

The LG TV decodes audio in hardware: Web Audio's analyser on the <audio> element only ever sees silence, even
with CORS. So the relay (gcast.app_cg_radio, opened with ?viz=<id>) also feeds every byte it sends to an ffmpeg
that splits the sound into BANDS bands and measures each FPS times a second (astats). The levels are kept by
stream time: the TV's audio.currentTime counts from the same first byte, so frame round(currentTime * FPS) is
exactly what it plays now. The TV fetches them ahead (GET .../radio/<id>/viz?s=<id>&from=<seconds>).

One ffmpeg per listening TV (~25% of one Pi 2 core), at most MAX_METERS; it ends with the relay.
"""
from __future__ import annotations

import asyncio
import collections
import contextlib
import logging
import re

from . import media_libs

logger = logging.getLogger("tvproxy.radio_viz")

BANDS = 8
FPS = 20
RATE = 22050
KEEP_FRAMES = 60 * FPS                  # a minute back is plenty (the TV buffers a few seconds)
MAX_METERS = 2
MAX_PENDING = 1 << 20                   # bytes waiting for ffmpeg before the meter gives up (it fell behind)
VIZ_ID = re.compile(r"^[a-z0-9]{6,32}$")

_CENTRES = [180, 360, 720, 1440, 2880, 5760]
GRAPH = (
    f"aresample={RATE},aformat=channel_layouts=mono,asetnsamples=n={RATE // FPS}:p=0,"
    f"asplit={BANDS}" + "".join(f"[b{i}]" for i in range(BANDS)) + ";"
    "[b0]lowpass=f=90[l0];"
    + "".join(f"[b{i + 1}]bandpass=f={f}:width_type=o:w=1[l{i + 1}];" for i, f in enumerate(_CENTRES))
    + "[b7]highpass=f=8000[l7];"
    + "".join(f"[l{i}]" for i in range(BANDS)) + f"amerge=inputs={BANDS},"
    "astats=metadata=1:reset=1:measure_perchannel=RMS_level:measure_overall=none,"
    "ametadata=mode=print:file=-:direct=1"
)


def level(db: str, band: int) -> int:
    """An RMS level in dB ("-23.9", "-inf") as 0..100. The band-pass copies carry less energy: a lower floor."""
    try:
        d = float(db)
    except ValueError:
        return 0
    if d != d:                           # NaN
        return 0
    floor = -55.0 if band == 0 else -62.0
    return int(round(max(0.0, min(1.0, (d - floor) / 45.0)) * 100))


def parse_lines(lines):
    """ametadata's print output -> [(seconds, [BANDS levels 0..100]), ...] (for the tests; the meter streams)."""
    out, t, cur = [], None, None
    for line in lines:
        t, cur, done = _line(line, t, cur)
        if done is not None:
            out.append(done)
    if t is not None:
        out.append((t, cur))
    return out


def _line(s: str, t, cur):
    """One line; returns (t, cur, finished frame or None)."""
    s = s.strip()
    if s.startswith("frame:"):
        done = (t, cur) if t is not None else None
        m = re.search(r"pts_time:(-?[\d.]+)", s)
        return (float(m.group(1)) if m else None), [0] * BANDS, done
    if t is not None and s.startswith("lavfi.astats.") and ".RMS_level=" in s:
        try:
            ch = int(s.split(".")[2]) - 1
        except (IndexError, ValueError):
            return t, cur, None
        if 0 <= ch < BANDS:
            cur[ch] = level(s.split("=", 1)[1], ch)
    return t, cur, None


class Meter:
    """One ffmpeg measuring the bytes one relay sends to one TV."""

    def __init__(self, vid: str) -> None:
        self.id = vid
        self.proc: asyncio.subprocess.Process | None = None
        self.reader: asyncio.Task | None = None
        self.frames: collections.OrderedDict[int, list[int]] = collections.OrderedDict()
        self.ended = False

    async def start(self) -> bool:
        from .audio import ffmpeg_path
        try:
            self.proc = await asyncio.create_subprocess_exec(
                ffmpeg_path(), "-hide_banner", "-loglevel", "error", "-i", "pipe:0", "-filter_complex", GRAPH,
                "-f", "null", "-", stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.DEVNULL, env=media_libs.env())
        except OSError as exc:
            logger.warning("radio viz: cannot start ffmpeg: %s", exc)
            return False
        self.reader = asyncio.create_task(self._read())
        return True

    async def _read(self) -> None:
        t = cur = None
        try:
            while line := await self.proc.stdout.readline():
                t, cur, done = _line(line.decode("utf-8", "replace"), t, cur)
                if done is not None:
                    self._put(*done)
            if t is not None:
                self._put(t, cur)
        finally:
            self.ended = True

    def _put(self, t: float, levels: list[int]) -> None:
        self.frames[int(round(t * FPS))] = levels
        while len(self.frames) > KEEP_FRAMES:
            self.frames.popitem(last=False)

    def feed(self, chunk: bytes) -> None:
        """The bytes just sent to the TV (never waits: the relay must not slow down for the meter)."""
        p = self.proc
        if p is None or p.stdin is None or p.stdin.is_closing() or p.returncode is not None or self.ended:
            return
        if p.stdin.transport.get_write_buffer_size() > MAX_PENDING:
            logger.warning("radio viz %s: ffmpeg fell behind, stopped measuring", self.id)
            p.stdin.close()
            return
        with contextlib.suppress(ConnectionError, RuntimeError):
            p.stdin.write(chunk)

    def window(self, start_s: float, seconds: float = 4.0) -> dict:
        """The levels from `start_s` on: {"fps", "start" (frame index), "levels": [[..], null, ..], "ended"}."""
        first = max(0, int(start_s * FPS))
        levels = [self.frames.get(i) for i in range(first, first + int(seconds * FPS))]
        while levels and levels[-1] is None:
            levels.pop()
        return {"fps": FPS, "bands": BANDS, "start": first, "levels": levels, "ended": self.ended}

    async def close(self) -> None:
        from . import audio as audio_mod
        self.ended = True
        await audio_mod.shielded(audio_mod._stop(self.proc))
        if self.reader is not None:
            self.reader.cancel()
            await asyncio.gather(self.reader, return_exceptions=True)


async def open_meter(app, vid: str) -> Meter | None:
    """A meter for relay request `vid` (None: not asked for, a bad id, too many, or ffmpeg missing)."""
    if not vid or not VIZ_ID.match(vid):
        return None
    reg = app["radio_viz"]
    old = reg.pop(vid, None)
    if old is not None:
        await old.close()
    if len(reg) >= MAX_METERS:
        logger.info("radio viz: %d meters already running, %s gets the made-up visualizer", len(reg), vid)
        return None
    m = Meter(vid)
    if not await m.start():
        return None
    reg[vid] = m
    return m


async def close_meter(app, m: Meter | None) -> None:
    if m is None:
        return
    reg = app["radio_viz"]
    if reg.get(m.id) is m:
        del reg[m.id]
    await m.close()


async def close_all(app) -> None:
    reg = app.get("radio_viz") or {}
    for m in list(reg.values()):
        await m.close()
    reg.clear()
