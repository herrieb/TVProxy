"""A light log of live TV for the Year in review (app/review.py): seconds per viewer, channel and day.

The live stream (/live/<slug>.m3u8, /tv/<code>/<slug>.m3u8) is registered in streams.ActiveStreams
while it runs; when it ends, ActiveStreams calls the recorder made here, which adds the seconds to
the table `tv_watch` (one upsert per stream that ends, in a worker thread: almost nothing for the
Pi). The recorder's own ffmpeg (kind "recorder") and streams under a minute (zapping) are not
counted. A stream that runs past midnight is split over the two days (local time).

Per viewer (the household line), not per person: the live stream does not know the account or
the family profile.
"""

from __future__ import annotations

import asyncio
import datetime as dt
import logging
import sqlite3
import time

logger = logging.getLogger("tvproxy.watch_log")

MIN_SECONDS = 60
MAX_SECONDS = 24 * 3600            # a stream "open" longer than a day: counted as a day at most

SCHEMA = """
CREATE TABLE IF NOT EXISTS tv_watch (
    viewer_id   INTEGER NOT NULL,
    day         TEXT NOT NULL,          -- YYYY-MM-DD, local time
    channel_id  INTEGER NOT NULL,
    seconds     REAL NOT NULL DEFAULT 0,
    PRIMARY KEY (viewer_id, day, channel_id)
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


def split_days(start: float, end: float) -> list[tuple[str, float]]:
    """[(local day, seconds)] of the time between start and end."""
    from .today import TZ
    out = []
    t = start
    while t < end:
        d = dt.datetime.fromtimestamp(t, TZ).date()
        midnight = dt.datetime.combine(d + dt.timedelta(days=1), dt.time(0), TZ).timestamp()
        stop = min(end, midnight)
        out.append((d.isoformat(), stop - t))
        t = stop
    return out


def add(db, viewer_id: int, channel_id: int, start: float, end: float) -> None:
    if end - start < MIN_SECONDS:
        return
    start = max(start, end - MAX_SECONDS)
    ensure(db)
    db.executemany("INSERT INTO tv_watch (viewer_id, day, channel_id, seconds) VALUES (?,?,?,?) "
                   "ON CONFLICT(viewer_id, day, channel_id) DO UPDATE SET seconds=seconds+excluded.seconds",
                   [(int(viewer_id), day, int(channel_id), secs) for day, secs in split_days(start, end)])
    db.commit()


def _write(db_path: str, viewer_id: int, channel_id: int, start: float, end: float) -> None:
    try:
        db = sqlite3.connect(db_path, timeout=10)
        try:
            add(db, viewer_id, channel_id, start, end)
        finally:
            db.close()
    except sqlite3.Error as exc:
        logger.warning("tv-watch log failed: %s", exc)


def recorder(db_path: str):
    """on_end(stream, end time) for streams.ActiveStreams: the write runs in a worker thread."""
    def on_end(stream: dict, end: float | None = None) -> None:
        if stream.get("kind") != "viewer" or not stream.get("viewer_id"):
            return
        end = end or time.time()
        if end - stream["since"] < MIN_SECONDS:
            return
        args = (db_path, stream["viewer_id"], stream["channel_id"], stream["since"], end)
        try:
            asyncio.get_running_loop().run_in_executor(None, _write, *args)
        except RuntimeError:                  # no event loop (a test): write now
            _write(*args)
    return on_end
