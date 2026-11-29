"""One stream at a time: check a new or changed recording against the others.

The provider allows a single connection, so two recordings that overlap knock
each other off. Used by every place that schedules recordings by hand (admin
page, /record, the guide's Record button, the API):

* same channel, overlapping            -> blocked: it is already being recorded
* running, or a manual recording        -> blocked: cancel that one or pick other times
* a future *automatic* recording on another channel -> allowed with a note;
  auto-record treats manual recordings as fixed and trims its own around them
"""

from __future__ import annotations

import sqlite3
import time
from dataclasses import dataclass

GAP = 60        # seconds between two recordings so the provider frees the stream


@dataclass
class Conflict:
    blocking: bool
    message: str


def _when(r) -> str:
    return (time.strftime("%a %d-%m %H:%M", time.localtime(r["start_at"])) + "–"
            + time.strftime("%H:%M", time.localtime(r["end_at"])))


def check(db_path: str, channel_id: int, start: float, end: float,
          exclude_id: int | None = None) -> Conflict | None:
    conn = sqlite3.connect(db_path, timeout=10)
    conn.row_factory = sqlite3.Row
    try:
        rows = conn.execute(
            """SELECT r.id, r.title, r.channel_id, r.start_at, r.end_at, r.status,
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
    for r in rows:
        title = r["title"] or f"recording {r['id']}"
        if r["channel_id"] == channel_id:
            return Conflict(True, f"Already being recorded: '{title}' ({_when(r)}).")
        if r["status"] == "recording" or r["id"] not in auto:
            return Conflict(True, f"Only one stream at a time: this overlaps '{title}' on "
                                  f"{r['channel']} ({_when(r)}). Cancel that one first or pick other times.")
    if rows:
        r = rows[0]
        return Conflict(False, f"Overlaps the automatic recording '{r['title']}' ({_when(r)}); "
                               "auto-record will trim it around this one.")
    return None
