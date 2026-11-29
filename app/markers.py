"""Jump points in a recording ("▶ Aftrap", "▶ 2e helft", "▶ Start") for the TV.

While recording, the recorder notes every few seconds how many bytes it has
written (the *index*: [[unix time, bytes], ...]). That maps wall-clock time to a
position in the file exactly, whatever the stream's own timestamps do (they jump
where the recording was resumed after a drop).

When the recording is done, the moments are looked up:
  * football (auto-record team rules): ESPN's match summary has the real
    wall-clock time of "Kickoff" and "Start 2nd Half"; without it the scheduled
    kick-off is used and the second half is estimated (marked "ca.");
  * F1 (auto-record F1 rule): the session start from the calendar.
They are saved next to the recording as <name>.markers.json, which the media
service turns into extra playlist entries that start the file at that byte.
Labels never contain scores or other events, so nothing is spoiled.
"""

from __future__ import annotations

import json
import sqlite3
import urllib.request
from datetime import datetime
from pathlib import Path

TS_PACKET = 188
ESPN_SUMMARY = "https://site.api.espn.com/apis/site/v2/sports/soccer/all/summary?event={event}"
SECOND_HALF_GUESS = 62 * 60      # kick-off -> second half: 45 min + stoppage + 15 min break


def sidecar(path: Path) -> Path:
    """recordings/x-12.ts -> recordings/x-12.markers.json"""
    return path.with_name(path.stem + ".markers.json")


def byte_at(index: list, when: float) -> int | None:
    """Byte position (TS packet aligned) that was being written at `when`,
    or None when the recording did not cover that moment."""
    if not index or when < index[0][0] or when > index[-1][0]:
        return None
    for (t0, b0), (t1, b1) in zip(index, index[1:]):
        if t0 <= when <= t1:
            b = b0 + (b1 - b0) * ((when - t0) / (t1 - t0) if t1 > t0 else 0)
            return int(b) // TS_PACKET * TS_PACKET
    return int(index[-1][1]) // TS_PACKET * TS_PACKET


def fetch_json(url: str) -> dict:
    req = urllib.request.Request(url, headers={"User-Agent": "TVProxy-markers/1.0"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.load(resp)


def _wallclock(value: str) -> float:
    return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()


def football_moments(event_id: str, scheduled_kickoff: float, fetch=fetch_json) -> list[tuple[str, float]]:
    try:
        events = fetch(ESPN_SUMMARY.format(event=event_id)).get("keyEvents") or []
        found = {e["type"]["text"]: _wallclock(e["wallclock"])
                 for e in events if e.get("wallclock") and e.get("type", {}).get("text")}
    except Exception:                       # no network, API changed, ...: estimate
        found = {}
    kickoff = found.get("Kickoff")
    second = found.get("Start 2nd Half")
    out = [("Aftrap", kickoff) if kickoff else ("Aftrap", scheduled_kickoff)]
    out.append(("2e helft", second) if second else ("2e helft (ca.)", out[0][1] + SECOND_HALF_GUESS))
    return out


def moments_for(db: sqlite3.Connection, recording_id: int, fetch=fetch_json) -> list[tuple[str, float]]:
    """(label, unix time) jump points for a recording made by an auto-record rule."""
    try:
        row = db.execute("SELECT match_key, first_air_at FROM autorecord_log WHERE recording_id=?",
                         (recording_id,)).fetchone()
    except sqlite3.OperationalError:
        return []
    if not row:
        return []
    key, first_air = row[0], row[1]
    if key.startswith("team:"):
        event_id = key.split(":")[2].split("#")[0]
        return football_moments(event_id, first_air, fetch)
    if key.startswith("f1:"):
        return [("Start", first_air)]
    return []


def write(path: Path, moments: list[tuple[str, float]], index: list) -> list[dict]:
    """Save the jump points that fall inside the recording; returns them."""
    marks = []
    for label, when in moments:
        b = byte_at(index, when)
        if b is not None and b > 0:
            marks.append({"label": label, "at": when, "byte": b})
    if marks:
        sidecar(path).write_text(json.dumps({"markers": marks, "index": index}))
    return marks


DB_SCHEMA = """CREATE TABLE IF NOT EXISTS recording_markers (
    recording_id INTEGER PRIMARY KEY,
    data         TEXT NOT NULL            -- {"markers": [...], "index": [...]}
)"""


def save_db(db: sqlite3.Connection, recording_id: int, marks: list[dict], index: list) -> None:
    """Keep the jump points in the database too: the file can move to srv01."""
    db.execute(DB_SCHEMA)
    db.execute("INSERT OR REPLACE INTO recording_markers (recording_id, data) VALUES (?, ?)",
               (recording_id, json.dumps({"markers": marks, "index": index})))
    db.commit()


def load_db(db: sqlite3.Connection, recording_ids: list[int]) -> dict[int, list[dict]]:
    """{recording id: markers} for those that have any."""
    try:
        rows = db.execute("SELECT recording_id, data FROM recording_markers WHERE recording_id IN "
                          "(SELECT value FROM json_each(?))", (json.dumps(recording_ids),)).fetchall()
    except sqlite3.OperationalError:          # table not created yet
        return {}
    out = {}
    for rid, data in rows:
        try:
            out[rid] = json.loads(data).get("markers", [])
        except ValueError:
            continue
    return out


def read(path: Path) -> list[dict]:
    """Jump points saved for a recording file ([] when there are none)."""
    try:
        data = json.loads(sidecar(path).read_text())
        size = path.stat().st_size
        return [m for m in data.get("markers", [])
                if isinstance(m.get("byte"), int) and 0 < m["byte"] < size
                and m["byte"] % TS_PACKET == 0 and isinstance(m.get("label"), str)]
    except (OSError, ValueError):
        return []
