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
KEEP_FRAMES = 60 * 60 * FPS             # the hour the radio buffer keeps (rewound on the TV): 8 bytes a frame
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


def sniff(head: bytes) -> str:
    """The container of a stream from its first bytes (for a segment that starts mid-stream, where ffmpeg would
    otherwise wait seconds to guess it): "mp3", "adts", "ogg", "mpegts" or "" (unknown: let ffmpeg guess)."""
    if head.startswith(b"OggS"):
        return "ogg"
    if head.startswith(b"ID3") and len(head) >= 10:     # a tag (HLS AAC segments carry one too): look past it
        size = 10 + ((head[6] & 0x7F) << 21 | (head[7] & 0x7F) << 14 | (head[8] & 0x7F) << 7 | head[9] & 0x7F)
        return sniff(head[size:]) if len(head) > size + 1 else "mp3"
    if len(head) > 188 and head[0] == 0x47 and head[188] == 0x47:
        return "mpegts"
    if len(head) > 1 and head[0] == 0xFF and head[1] & 0xF0 == 0xF0 and head[1] & 0x06 == 0:
        return "adts"
    if len(head) > 1 and head[0] == 0xFF and head[1] & 0xE0 == 0xE0:
        return "mp3"
    return ""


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
    """Measures the bytes one relay sends to one TV, by stream time; can pause (Dimmed) and resume without the
    TV reloading the stream.

    Each measuring stretch ("segment") is its own ffmpeg, started at a byte position of the stream. The first
    starts at byte 0, so its frame times are stream times. A later one starts mid-stream: its times are shifted by
    the stream time of its first byte = position / byte rate, the rate measured exactly on an earlier segment
    (all its bytes decoded: bytes / duration). Radio streams are (nearly) constant bit rate, so that holds.
    A TV that starts in Dimmed still gets a short first segment (CALIBRATE_BYTES) to learn the rate."""

    CALIBRATE_BYTES = 96 * 1024

    def __init__(self, vid: str) -> None:
        self.id = vid
        self.proc: asyncio.subprocess.Process | None = None
        self.reader: asyncio.Task | None = None
        self.frames: collections.OrderedDict[int, bytes] = collections.OrderedDict()
        self.ended = False
        self.total = 0                   # bytes of the stream sent so far
        self.seg_start = 0               # stream byte where the running segment began
        self.seg_bytes = 0               # bytes fed to the running segment
        self.seg_offset = 0.0            # stream time of the running segment's first byte
        self.seg_pts = 0.0               # the running segment's last frame time (its own clock)
        self.rate = 0.0                  # stream bytes per second (0: not known yet)
        self.pause_after = 0             # pause by itself after this many bytes (started in Dimmed)
        self.active = False
        self._pausing: asyncio.Task | None = None
        self.head = b""                  # the stream's first bytes, to tell later segments its container

    async def start(self, dim: bool = False) -> bool:
        if dim:
            self.pause_after = self.CALIBRATE_BYTES
        return await self._segment()

    async def _segment(self) -> bool:
        from .audio import ffmpeg_path
        fmt = sniff(self.head) if self.total else ""
        try:
            self.proc = await asyncio.create_subprocess_exec(
                # mid-stream there is no header: look at little before starting (else ffmpeg waits ~5 s of sound)
                ffmpeg_path(), "-hide_banner", "-loglevel", "error", "-probesize", "32768", "-analyzeduration", "500000",
                *(["-f", fmt] if fmt else []), "-i", "pipe:0", "-filter_complex", GRAPH,
                "-f", "null", "-", stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.DEVNULL, env=media_libs.env())
        except OSError as exc:
            logger.warning("radio viz: cannot start ffmpeg: %s", exc)
            return False
        self.seg_start, self.seg_bytes, self.seg_pts = self.total, 0, 0.0
        self.seg_offset = 0.0 if self.total == 0 else (self.total / self.rate if self.rate else -1.0)
        self.active = True
        self.reader = asyncio.create_task(self._read(self.proc, self.seg_offset))
        return True

    async def _read(self, proc, offset: float) -> None:
        t = cur = None
        try:
            while line := await proc.stdout.readline():
                t, cur, done = _line(line.decode("utf-8", "replace"), t, cur)
                if done is not None:
                    self._put(done[0], done[1], offset, proc)
            if t is not None:
                self._put(t, cur, offset, proc)
        finally:
            if proc is self.proc and not self._pausing:
                self.ended = True        # ffmpeg ended by itself (not paused): nothing more to measure

    def _put(self, t: float, levels: list[int], offset: float, proc) -> None:
        if proc is self.proc:
            self.seg_pts = max(self.seg_pts, t)
        if offset < 0:                   # (no rate known: cannot place this segment in stream time)
            return
        self.frames[int(round((t + offset) * FPS))] = bytes(levels)
        while len(self.frames) > KEEP_FRAMES:
            self.frames.popitem(last=False)

    def feed(self, chunk: bytes) -> None:
        """The bytes just sent to the TV (never waits: the relay must not slow down for the meter)."""
        if len(self.head) < 512:
            self.head += chunk[:512 - len(self.head)]
        self.total += len(chunk)
        if not self.active or self.ended:
            return
        p = self.proc
        if p is None or p.stdin is None or p.stdin.is_closing() or p.returncode is not None:
            return
        if p.stdin.transport.get_write_buffer_size() > MAX_PENDING:
            logger.warning("radio viz %s: ffmpeg fell behind, stopped measuring", self.id)
            self.ended = True
            p.stdin.close()
            return
        with contextlib.suppress(ConnectionError, RuntimeError):
            p.stdin.write(chunk)
        self.seg_bytes += len(chunk)
        if self.pause_after and self.seg_bytes >= self.pause_after and self._pausing is None:
            self.pause_after = 0
            self._pausing = asyncio.ensure_future(self.pause())

    async def pause(self) -> None:
        """Stop measuring (the TV shows no picture): ffmpeg decodes what it has, which gives the byte rate."""
        if not self.active:
            return
        self.active = False
        proc, reader, fed = self.proc, self.reader, self.seg_bytes
        self._pausing = self._pausing or asyncio.current_task()
        try:
            if proc is not None and proc.stdin is not None and not proc.stdin.is_closing():
                proc.stdin.close()
            if reader is not None:
                with contextlib.suppress(asyncio.TimeoutError, asyncio.CancelledError):
                    await asyncio.wait_for(asyncio.shield(reader), 10)
            # all `fed` bytes decoded: they last seg_pts + one frame
            dur = self.seg_pts + 1.0 / FPS
            if fed > 16 * 1024 and dur > 1.0:
                self.rate = fed / dur
            from . import audio as audio_mod
            await audio_mod.shielded(audio_mod._stop(proc))
        finally:
            self._pausing = None

    async def resume(self) -> bool:
        """Measure again from where the stream is now (frames placed by stream time via the byte rate)."""
        if self._pausing is not None:
            await asyncio.gather(self._pausing, return_exceptions=True)
        if self.active or self.ended:
            return self.active
        return await self._segment()

    def window(self, start_s: float, seconds: float = 4.0) -> dict:
        """The levels from `start_s` on: {"fps", "start" (frame index), "levels": [[..], null, ..], "ended"}."""
        first = max(0, int(start_s * FPS))
        levels = [list(f) if f is not None else None for f in (self.frames.get(i) for i in range(first, first + int(seconds * FPS)))]
        while levels and levels[-1] is None:
            levels.pop()
        return {"fps": FPS, "bands": BANDS, "start": first, "levels": levels, "ended": self.ended,
                "measuring": self.active}

    async def close(self) -> None:
        from . import audio as audio_mod
        self.ended = True
        self.active = False
        if self._pausing is not None:
            await asyncio.gather(self._pausing, return_exceptions=True)
        await audio_mod.shielded(audio_mod._stop(self.proc))
        if self.reader is not None:
            self.reader.cancel()
            await asyncio.gather(self.reader, return_exceptions=True)


async def open_meter(app, vid: str, dim: bool = False) -> Meter | None:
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
    if not await m.start(dim):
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
