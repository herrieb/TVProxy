"""Skipping ads in recordings: at night the Pi looks for the ad breaks of new recordings; the TV then offers
"⏭ Skip ads" while one plays (one press jumps to its end). The recording itself is not changed.

How a break is found (like Comskip, much simpler; fast enough for a Pi 2: ~15 minutes for 2 hours of TV):
  * the cuts: moments with a black picture and silence at the same time (channels put those between spots);
    the picture is only looked at on key frames, scaled down (ffmpeg -skip_frame nokey, blackdetect);
  * a break: 3 or more cuts in a row at most GAP_MAX apart whose gaps mostly have spot lengths (multiples of 5 s),
    together 45 s to 15 minutes long.
Positions come from the key frames (ffprobe's packet list: time and byte), so the TV starts the file at the right byte.

Kept per recording in the database (recording_ads; the file may move to srv01 later).
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import sqlite3
import time
from pathlib import Path

logger = logging.getLogger("tvproxy.adskip")

TS_PACKET = 188
GAP_MAX = 65.0
MIN_BREAK, MAX_BREAK = 45.0, 900.0
NIGHT = (1, 7)                       # local hours the analysis runs in
SCHEMA = """CREATE TABLE IF NOT EXISTS recording_ads (
    recording_id INTEGER PRIMARY KEY,
    status       TEXT NOT NULL,          -- done | failed | gone
    ads          TEXT NOT NULL DEFAULT '[]',
    analysed_at  REAL NOT NULL,
    took_s       REAL NOT NULL DEFAULT 0
)"""

_BLACK = re.compile(r"black_start:\s*(-?[\d.]+)\s+black_end:\s*(-?[\d.]+)")
_SIL_START = re.compile(r"silence_start:\s*(-?[\d.]+)")
_SIL_END = re.compile(r"silence_end:\s*(-?[\d.]+)")
_PACKET = re.compile(r"pts_time=(-?[\d.]+)\|pos=(\d+)\|flags=K")


def parse_black(lines) -> list[tuple[float, float]]:
    return [(float(m.group(1)), float(m.group(2))) for m in (_BLACK.search(x) for x in lines) if m]


def parse_silence(lines) -> list[tuple[float, float]]:
    out, start = [], None
    for x in lines:
        m = _SIL_START.search(x)
        if m:
            start = float(m.group(1))
            continue
        m = _SIL_END.search(x)
        if m and start is not None:
            out.append((start, float(m.group(1))))
            start = None
    return out


def parse_keyframes(lines) -> list[tuple[float, int]]:
    """ffprobe packet lines -> [(seconds from the first key frame, byte)] (the times ffmpeg's filters use start at 0
    too: they are the stream times minus its start)."""
    out = []
    for x in lines:
        m = _PACKET.search(x)
        if m:
            out.append((float(m.group(1)), int(m.group(2))))
    out.sort()
    t0 = out[0][0] if out else 0.0
    return [(round(t - t0, 3), pos) for t, pos in out]


def cuts(black: list, silence: list, slack: float = 0.6) -> list[float]:
    """The moments black and silent at once (the middle of the overlap)."""
    out = []
    for b0, b1 in black:
        for s0, s1 in silence:
            lo, hi = max(b0 - slack, s0), min(b1 + slack, s1)
            if lo <= hi:
                out.append(round((lo + hi) / 2, 2))
                break
    out.sort()
    merged = []
    for t in out:                            # one cut per second
        if not merged or t - merged[-1] > 1.0:
            merged.append(t)
    return merged


def _spot_like(gap: float) -> bool:
    return 5.0 <= gap <= GAP_MAX and abs(gap - round(gap / 5.0) * 5.0) <= 0.8


def breaks(cut_times: list[float]) -> list[tuple[float, float]]:
    """Runs of cuts that look like a row of spots -> [(start, end)]."""
    out: list[tuple[float, float]] = []
    run: list[float] = []

    def close():
        r = list(run)
        while len(r) >= 2 and not _spot_like(r[1] - r[0]):        # a cut in the programme before or after
            r.pop(0)
        while len(r) >= 2 and not _spot_like(r[-1] - r[-2]):
            r.pop()
        if len(r) >= 3:
            gaps = [b - a for a, b in zip(r, r[1:])]
            span = r[-1] - r[0]
            if MIN_BREAK <= span <= MAX_BREAK and sum(map(_spot_like, gaps)) >= 0.6 * len(gaps):
                if out and r[0] - out[-1][1] <= 20:
                    out[-1] = (out[-1][0], r[-1])
                else:
                    out.append((r[0], r[-1]))
    for t in cut_times:
        if run and t - run[-1] > GAP_MAX:
            close()
            run = []
        run.append(t)
    close()
    return out


def byte_at(keyframes: list[tuple[float, int]], t: float) -> int:
    """The byte of the last key frame at or before time t (TS packet aligned)."""
    best = keyframes[0][1] if keyframes else 0
    for kt, pos in keyframes:
        if kt <= t:
            best = pos
        else:
            break
    return best // TS_PACKET * TS_PACKET


def ads_for(black, silence, keyframes) -> list[dict]:
    if not keyframes:
        return []
    out = []
    for a, b in breaks(cuts(black, silence)):
        out.append({"start_s": round(a, 1), "end_s": round(b, 1),
                    "start_byte": byte_at(keyframes, a), "end_byte": byte_at(keyframes, b + 0.5)})
    return out


async def _lines(args: list[str], stdout: bool = False) -> list[str]:
    """Run (niced) and keep the lines that matter: ffmpeg's detections on stderr, ffprobe's key frames on stdout."""
    from . import audio as audio_mod
    from . import media_libs
    proc = await asyncio.create_subprocess_exec(
        "nice", "-n", "19", *args, stdin=asyncio.subprocess.DEVNULL,
        stdout=asyncio.subprocess.PIPE if stdout else asyncio.subprocess.DEVNULL,
        stderr=asyncio.subprocess.DEVNULL if stdout else asyncio.subprocess.PIPE, env=media_libs.env())
    stream = proc.stdout if stdout else proc.stderr
    lines = []
    try:
        while line := await stream.readline():
            s = line.decode("utf-8", "replace")
            if "black_start" in s or "silence_" in s or "flags=K" in s:
                lines.append(s)
        await proc.wait()
    finally:
        if proc.returncode is None:
            await audio_mod.shielded(audio_mod._stop(proc))
    return lines


async def analyse(path: Path) -> list[dict]:
    """The ad breaks of one recording file."""
    from . import audio as audio_mod
    from .gcast import ffprobe_path
    ff = [audio_mod.ffmpeg_path(), "-hide_banner", "-nostats"]
    video = await _lines(ff + ["-skip_frame", "nokey", "-i", str(path), "-map", "0:v:0", "-an", "-sn",
                               "-vf", "scale=160:-2,blackdetect=d=0:pix_th=0.12", "-f", "null", "-"])
    black = parse_black(video)
    if not black:
        return []
    sound = await _lines(ff + ["-vn", "-sn", "-i", str(path), "-map", "0:a:0",
                               "-af", "silencedetect=n=-45dB:d=0.25", "-f", "null", "-"])
    found = breaks(cuts(black, parse_silence(sound)))
    if not found:
        return []
    keys = await _lines([ffprobe_path(), "-v", "error", "-select_streams", "v:0", "-show_entries",
                         "packet=pts_time,pos,flags", "-of", "compact=p=0", str(path)], stdout=True)
    return ads_for(black, parse_silence(sound), parse_keyframes(keys))


def ensure(db) -> None:
    db.execute(SCHEMA)


def load(db, recording_ids: list[int]) -> dict[int, list[dict]]:
    try:
        rows = db.execute("SELECT recording_id, ads FROM recording_ads WHERE status='done' AND recording_id IN "
                          "(SELECT value FROM json_each(?))", (json.dumps(recording_ids),)).fetchall()
    except sqlite3.OperationalError:
        return {}
    return {r[0]: json.loads(r[1] or "[]") for r in rows}


def _todo(db_path: str) -> list[tuple[int, str]]:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        ensure(db)
        return [(r[0], r[1]) for r in db.execute(
            "SELECT id, local_path FROM recordings WHERE status='completed' AND local_path != '' AND end_at < ? "
            "AND id NOT IN (SELECT recording_id FROM recording_ads) ORDER BY end_at DESC LIMIT 20", (time.time() - 300,))]
    finally:
        db.close()


def _save(db_path: str, rid: int, status: str, ads: list, took: float) -> None:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        ensure(db)
        db.execute("INSERT OR REPLACE INTO recording_ads (recording_id, status, ads, analysed_at, took_s) VALUES (?,?,?,?,?)",
                   (rid, status, json.dumps(ads), time.time(), took))
        db.commit()
    finally:
        db.close()


async def run_once(db_path: str) -> int:
    """Analyse the new recordings still on the Pi; returns how many were done."""
    done = 0
    for rid, local in await asyncio.to_thread(_todo, db_path):
        path = Path(local or "")
        if not path.is_file():
            await asyncio.to_thread(_save, db_path, rid, "gone", [], 0.0)
            continue
        t = time.monotonic()
        try:
            ads = await analyse(path)
            status = "done"
        except (OSError, ValueError) as exc:
            logger.warning("adskip %s: %s", rid, exc)
            ads, status = [], "failed"
        took = time.monotonic() - t
        await asyncio.to_thread(_save, db_path, rid, status, ads, took)
        logger.warning("adskip recording=%s breaks=%d took=%.0fs %s", rid, len(ads), took,
                       ", ".join(f"{a['start_s']:.0f}-{a['end_s']:.0f}s" for a in ads))
        done += 1
    return done


async def run_nightly(db_path: str) -> None:
    """Background task (main.py): in the night window, the new recordings one by one."""
    from .today import local_now
    await asyncio.sleep(300)
    while True:
        try:
            if NIGHT[0] <= local_now(time.time()).hour < NIGHT[1]:
                await run_once(db_path)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("adskip failed")
        await asyncio.sleep(1800)
