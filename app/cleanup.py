"""Keep the Pi's SD card tidy: remove recordings that are safely on the home server.

    python -m app.cleanup            report only (nothing is deleted)
    python -m app.cleanup --apply    delete

Runs from tv-proxy-cleanup.timer. A file is only ever deleted when one of these holds:

1. it is a finished recording (status completed) and the home server (srv01) has a
   file with the same name and the same size, and it is older than
   CLEANUP_KEEP_DAYS (default 3, so it can still be watched away from home for a
   few days). The recording row stays, without local file, for history;
2. it has no recording row any more (the recording was deleted) and srv01 has an
   identical copy;
3. it is a leftover part file (``*.partN.ts`` / ``*-partNN.ts``) of a recording
   that no longer exists or has finished, older than CLEANUP_PART_DAYS (default 2).
   The recorder joins the parts when a recording ends, so these are only left by
   deleted or crashed recordings; srv01's sync skips them on purpose.

When free space drops below the recorder reserve plus CLEANUP_EXTRA_FREE_GB
(default 5), files of rule 1 are removed oldest first regardless of their age.
Anything that belongs to a scheduled, running or uploading recording is never
touched, and nothing is deleted when srv01 cannot be reached (rules 1 and 2).

Configuration (environment): CLEANUP_HOME_URL = srv01 media service file URL for
the copies, e.g. http://100.92.103.112:8090/<MEDIA_TOKEN>/files/thuis
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import quote

DB_PATH = os.environ.get("TVPROXY_DB_PATH", "/var/lib/tv-proxy/mappings.db")
RECORDING_DIR = Path(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
HOME_URL = os.environ.get("CLEANUP_HOME_URL", "").rstrip("/")
KEEP_DAYS = float(os.environ.get("CLEANUP_KEEP_DAYS", "3"))
PART_DAYS = float(os.environ.get("CLEANUP_PART_DAYS", "2"))
RESERVE = int(os.environ.get("TVPROXY_RECORDING_RESERVE_BYTES", str(10 * 1024 ** 3)))
EXTRA_FREE = float(os.environ.get("CLEANUP_EXTRA_FREE_GB", "5")) * 1024 ** 3
ACTIVE = ("scheduled", "recording", "cancelling", "uploading")

_ID_RE = re.compile(r"-(\d+)(?:\.part\d+|-part\d+)?\.ts$")
_PART_RE = re.compile(r"[.-]part\d+\.ts$")


@dataclass
class Action:
    path: Path
    size: int
    reason: str
    recording_id: int | None = None      # row whose local_path is cleared


def home_size(name: str, base: str = HOME_URL, timeout: float = 10) -> int | None:
    """Size of srv01's copy of `name`, or None when it has none (or is unreachable)."""
    if not base:
        return None
    req = urllib.request.Request(f"{base}/{quote(name)}", method="HEAD",
                                 headers={"User-Agent": "tvproxy-cleanup/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return int(resp.headers.get("Content-Length", "-1"))
    except (urllib.error.URLError, OSError, ValueError):
        return None


def plan(db: sqlite3.Connection, now: float | None = None, free_bytes: int | None = None,
         root: Path = RECORDING_DIR, home=home_size) -> tuple[list[Action], list[str]]:
    """What to delete, and notes about what is kept for now."""
    now = time.time() if now is None else now
    if free_bytes is None:
        from .timeshift import disk_bytes      # pause-live-TV files live in the reserve: never a reason to delete
        free_bytes = shutil.disk_usage(root).free + disk_bytes()
    rows = {r["id"]: dict(r) for r in db.execute("SELECT id, status, local_path, end_at FROM recordings")}
    by_file = {os.path.basename(r["local_path"]): r for r in rows.values() if r["local_path"]}
    actions: list[Action] = []
    copied_young: list[Action] = []       # rule 1 files kept only because they are recent
    notes: list[str] = []

    for path in sorted(p for p in root.iterdir() if p.is_file() and p.suffix == ".ts"):
        st = path.stat()
        age_days = (now - st.st_mtime) / 86400
        m = _ID_RE.search(path.name)
        owner = rows.get(int(m.group(1))) if m else None
        if owner and owner["status"] in ACTIVE:
            continue                                  # never touch a live recording
        row = by_file.get(path.name)
        if _PART_RE.search(path.name) and row is None:
            if age_days >= PART_DAYS:
                actions.append(Action(path, st.st_size, "leftover part of a deleted or finished recording"))
            continue
        if row is not None and row["status"] != "completed":
            notes.append(f"kept {path.name}: recording status {row['status']}")
            continue
        copy = home(path.name)
        if copy != st.st_size:
            if row is None:
                notes.append(f"kept {path.name}: no recording row and no identical copy on srv01")
            continue
        if row is None:
            if age_days >= 1:
                actions.append(Action(path, st.st_size, "deleted recording, identical copy on srv01"))
            continue
        action = Action(path, st.st_size, "copied to srv01", row["id"])
        if age_days >= KEEP_DAYS:
            actions.append(action)
        else:
            copied_young.append(action)

    # jump points (app/markers.py) whose recording is gone
    for side in sorted(root.glob("*.markers.json")):
        if not side.with_name(side.name[:-len(".markers.json")] + ".ts").exists():
            actions.append(Action(side, side.stat().st_size, "jump points of a removed recording"))

    # low on space: also remove recent recordings that are safely on srv01, oldest first
    free = free_bytes + sum(a.size for a in actions)
    for action in sorted(copied_young, key=lambda a: a.path.stat().st_mtime):
        if free >= RESERVE + EXTRA_FREE:
            break
        action.reason = "copied to srv01 (low disk space)"
        actions.append(action)
        free += action.size
    return actions, notes


def apply(db: sqlite3.Connection, actions: list[Action]) -> None:
    for a in actions:
        a.path.unlink(missing_ok=True)
        if a.path.suffix == ".ts":      # its jump points (app/markers.py) go with it
            a.path.with_name(a.path.stem + ".markers.json").unlink(missing_ok=True)
        if a.recording_id is not None:
            # remote_path keeps the file name of the copy (the app library links to it)
            db.execute("UPDATE recordings SET local_path='', remote_path=?, error=?, updated_at=? WHERE id=?",
                       (f"home:{a.path.name}", "Copied to the home server (srv01); removed from the Pi",
                        time.time(), a.recording_id))
    db.commit()


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="python -m app.cleanup")
    ap.add_argument("--apply", action="store_true", help="delete (default: report only)")
    args = ap.parse_args(argv)
    if not HOME_URL:
        print("warning: CLEANUP_HOME_URL is not set; only leftover part files are considered",
              file=sys.stderr)
    db = sqlite3.connect(DB_PATH, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        actions, notes = plan(db)
        total = sum(a.size for a in actions)
        print(f"{'deleting' if args.apply else 'would delete'} {len(actions)} files, "
              f"{total / 1024 ** 3:.1f} GB")
        for a in actions:
            print(f"  {a.size / 1024 ** 3:6.2f} GB  {a.path.name}  ({a.reason})")
        for n in notes:
            print(f"  {n}")
        if args.apply and actions:
            apply(db, actions)
    finally:
        db.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
