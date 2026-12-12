"""N streams at a time: check a new or changed recording against the others.

The provider allows N connections (stream_slots.py; 1 unless a second login is
configured), so more than N recordings that overlap knock each other off. Used by
every place that schedules recordings by hand (admin page, /record, the guide's
Record button, the API):

* same channel, overlapping            -> blocked: it is already being recorded
* running or manual recordings fill all N streams then -> blocked: cancel one or pick other times
* a future *automatic* recording on another channel -> allowed with a note;
  auto-record treats manual recordings as fixed and trims its own around them
"""

from __future__ import annotations

import sqlite3
import time
from dataclasses import dataclass

from .stream_slots import db_capacity

GAP = 60        # seconds between two recordings so the provider frees the stream


@dataclass
class Conflict:
    blocking: bool
    message: str


def _when(r) -> str:
    return (time.strftime("%a %d-%m %H:%M", time.localtime(r["start_at"])) + "–"
            + time.strftime("%H:%M", time.localtime(r["end_at"])))


def check(db_path: str, channel_id: int, start: float, end: float,
          exclude_id: int | None = None, radio_id: int = 0, capacity: int | None = None) -> Conflict | None:
    """The clash for a recording of [channel_id] (or the radio station [radio_id]).

    A radio recording has its own stream: it does not fight a TV recording, but two
    recordings of the same station do fight each other."""
    from .partner import channel_ids_path
    theirs = channel_ids_path(db_path)
    if channel_id in theirs:
        return None                               # the partner server records it and checks it itself
    conn = sqlite3.connect(db_path, timeout=10)
    conn.row_factory = sqlite3.Row
    try:
        try:
            rows = conn.execute(
                """SELECT r.id, r.title, r.channel_id, r.radio_id, r.start_at, r.end_at, r.status,
                          COALESCE(c.display_name, '') AS channel
                     FROM recordings r LEFT JOIN channels c ON c.id = r.channel_id
                    WHERE r.status IN ('scheduled', 'recording')
                      AND r.start_at < ? AND r.end_at > ? AND r.id != ?
                    ORDER BY r.start_at""",
                (end + GAP, start - GAP, -1 if exclude_id is None else exclude_id)).fetchall()
        except sqlite3.OperationalError:      # an older database without the radio column
            rows = conn.execute(
                """SELECT r.id, r.title, r.channel_id, 0 AS radio_id, r.start_at, r.end_at, r.status,
                          COALESCE(c.display_name, '') AS channel
                     FROM recordings r LEFT JOIN channels c ON c.id = r.channel_id
                    WHERE r.status IN ('scheduled', 'recording')
                      AND r.start_at < ? AND r.end_at > ? AND r.id != ?
                    ORDER BY r.start_at""",
                (end + GAP, start - GAP, -1 if exclude_id is None else exclude_id)).fetchall()
        try:
            auto = {x[0] for x in conn.execute(
                "SELECT recording_id FROM autorecord_log WHERE recording_id IS NOT NULL")}
        except sqlite3.OperationalError:          # auto-record never ran on this database
            auto = set()
    finally:
        conn.close()
    rows = [r for r in rows if r["channel_id"] not in theirs]     # the partner's recordings use its own stream
    if radio_id:
        # the station's own stream: only another recording of the same station is a clash
        for r in rows:
            if r["radio_id"] == radio_id:
                title = r["title"] or f"recording {r['id']}"
                return Conflict(True, f"Already being recorded: '{title}' ({_when(r)}).")
        return None
    cap = capacity if capacity is not None else db_capacity(db_path, channel_id)
    if cap <= 1:
        for r in rows:
            if r["radio_id"]:
                continue                          # a radio recording has its own stream
            title = r["title"] or f"recording {r['id']}"
            if r["channel_id"] == channel_id:
                return Conflict(True, f"Already being recorded: '{title}' ({_when(r)}).")
            if r["status"] == "recording" or r["id"] not in auto:
                return Conflict(True, f"Only one stream at a time: this overlaps '{title}' on "
                                      f"{r['channel']} ({_when(r)}). Cancel that one first or pick other times.")
        others = [r for r in rows if not r["radio_id"]]
        if others:
            r = others[0]
            return Conflict(False, f"Overlaps the automatic recording '{r['title']}' ({_when(r)}); "
                                   "auto-record will trim it around this one.")
        return None
    # N streams: the same channel is still a clash; other channels only when all N are taken then
    tv = [r for r in rows if not r["radio_id"]]
    for r in tv:
        if r["channel_id"] == channel_id:
            title = r["title"] or f"recording {r['id']}"
            return Conflict(True, f"Already being recorded: '{title}' ({_when(r)}).")
    fixed = [r for r in tv if r["status"] == "recording" or r["id"] not in auto]
    full = _full_together(fixed, start, end, cap)
    if full:
        names = " and ".join(f"'{r['title'] or 'recording ' + str(r['id'])}' on {r['channel']} ({_when(r)})"
                             for r in full[:cap])
        return Conflict(True, f"All {cap} streams are in use then: this overlaps {names}. "
                              "Cancel one of them first or pick other times.")
    fixed_ids = {r["id"] for r in fixed}
    autos = [r for r in _full_together(tv, start, end, cap) if r["id"] not in fixed_ids]
    if autos:
        r = autos[0]
        return Conflict(False, f"Overlaps the automatic recording '{r['title']}' ({_when(r)}); "
                               "auto-record will trim it around this one.")
    return None


def _full_together(rows, start: float, end: float, cap: int) -> list:
    """The recordings that, at some moment of [start, end) (with GAP around each), already take
    all `cap` streams; [] when there is always a stream left."""
    points = sorted({start} | {max(start, r["start_at"] - GAP) for r in rows})
    for t in points:
        if t >= end:
            continue
        at = [r for r in rows if r["start_at"] - GAP <= t < r["end_at"] + GAP]
        if len(at) >= cap:
            return at
    return []
