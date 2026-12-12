"""The nightly backup of the database, made by the server itself (no systemd timer, no sudo).

Every night at 04:30 (local time) the server makes a consistent copy of mappings.db with SQLite's backup API, in a
thread of its own at the lowest priority (the Pi 2 is slow), gzips it to
<data dir>/backups/mappings-YYYYMMDD.db.gz and keeps the last 7. The small config the server owns (the guide's
channel mapping, epg/mappings.json) goes next to it as config-YYYYMMDD.tar.gz. Not backed up: the recordings,
/etc/tv-proxy.env (root's, with the secrets), setup-code.txt and the provider's channel file (fetched again).

The files are 0640 in a 0750 folder: readable by the group of the data folder (tvproxy), so srv01 can pull them
(deploy/pull-backups.sh) once twan is in that group. last.json says how the last run went (the admin System page).
"""
from __future__ import annotations

import asyncio
import datetime as dt
import gzip
import io
import json
import logging
import os
import shutil
import sqlite3
import tarfile
import threading
import time
from pathlib import Path

logger = logging.getLogger(__name__)

RUN_HOUR, RUN_MINUTE = 4, 30
KEEP = 7
STATUS_FILE = "last.json"
DB_PREFIX, DB_SUFFIX = "mappings-", ".db.gz"
CONFIG_PREFIX, CONFIG_SUFFIX = "config-", ".tar.gz"
# the small config the server owns, relative to the data folder (missing ones are skipped)
CONFIG_FILES = ("epg/mappings.json",)
CONFIG_MAX_BYTES = 2_000_000


def backup_dir(db_path: str) -> Path:
    return Path(os.environ.get("TVPROXY_BACKUP_DIR") or Path(db_path).parent / "backups")


def next_run(now: float) -> float:
    """The next 04:30 local time after [now]."""
    from .today import at_local, local_now
    day = local_now(now).date()
    at = at_local(day, RUN_HOUR, RUN_MINUTE)
    return at if at > now else at_local(day + dt.timedelta(days=1), RUN_HOUR, RUN_MINUTE)


def _stamp(now: float) -> str:
    from .today import local_now
    return local_now(now).strftime("%Y%m%d")


def _rotate(out: Path, prefix: str, suffix: str, keep: int) -> list[str]:
    files = sorted(p for p in out.glob(prefix + "*" + suffix) if p.is_file())
    gone = files[:-keep] if keep > 0 else files
    for p in gone:
        p.unlink(missing_ok=True)
    return [p.name for p in gone]


def _copy_db(db_path: str, tmp: Path) -> None:
    """A consistent copy: the backup API in one step (a few MB; in WAL mode the writers go on meanwhile)."""
    src = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=30)
    try:
        dst = sqlite3.connect(str(tmp))
        try:
            src.backup(dst)
            dst.execute("PRAGMA journal_mode=DELETE")   # one self-contained file
        finally:
            dst.close()
    finally:
        src.close()


def _gzip(src: Path, dst: Path) -> None:
    with open(src, "rb") as f, gzip.open(dst, "wb", compresslevel=6) as g:
        shutil.copyfileobj(f, g, 1 << 20)


def _config_tar(data_dir: Path, dst: Path) -> list[str]:
    taken = []
    with tarfile.open(dst, "w:gz") as tar:
        for rel in CONFIG_FILES:
            p = data_dir / rel
            if p.is_file() and p.stat().st_size <= CONFIG_MAX_BYTES:
                tar.add(str(p), arcname=rel)
                taken.append(rel)
    return taken


def make_backup(db_path: str, out: Path | None = None, now: float | None = None, keep: int = KEEP) -> dict:
    """Makes tonight's backup (database + config), removes the old ones, writes last.json; returns what it did."""
    now = time.time() if now is None else now
    out = out or backup_dir(db_path)
    out.mkdir(parents=True, exist_ok=True)
    os.chmod(out, 0o750)
    stamp = _stamp(now)
    started = time.monotonic()
    final = out / f"{DB_PREFIX}{stamp}{DB_SUFFIX}"
    tmp_db = out / f".{DB_PREFIX}{stamp}.db.tmp"
    tmp_gz = out / f".{DB_PREFIX}{stamp}{DB_SUFFIX}.tmp"
    try:
        _copy_db(db_path, tmp_db)
        _gzip(tmp_db, tmp_gz)
        os.chmod(tmp_gz, 0o640)
        os.replace(tmp_gz, final)
    finally:
        tmp_db.unlink(missing_ok=True)
        tmp_gz.unlink(missing_ok=True)
    config = out / f"{CONFIG_PREFIX}{stamp}{CONFIG_SUFFIX}"
    tmp_cfg = out / f".{config.name}.tmp"
    try:
        config_files = _config_tar(Path(db_path).parent, tmp_cfg)
        os.chmod(tmp_cfg, 0o640)
        os.replace(tmp_cfg, config)
    finally:
        tmp_cfg.unlink(missing_ok=True)
    removed = _rotate(out, DB_PREFIX, DB_SUFFIX, keep) + _rotate(out, CONFIG_PREFIX, CONFIG_SUFFIX, keep)
    result = {
        "ok": True, "at": now, "file": final.name, "size": final.stat().st_size,
        "db_size": os.path.getsize(db_path), "config": config_files, "removed": removed,
        "seconds": round(time.monotonic() - started, 1),
    }
    _write_status(out, result)
    return result


def _write_status(out: Path, result: dict) -> None:
    tmp = out / (STATUS_FILE + ".tmp")
    tmp.write_text(json.dumps(result))
    os.chmod(tmp, 0o640)
    os.replace(tmp, out / STATUS_FILE)


def status(db_path: str) -> dict:
    """For the admin System page: the last run (last.json) and the backups there are."""
    out = backup_dir(db_path)
    last = {}
    try:
        last = json.loads((out / STATUS_FILE).read_text())
    except (OSError, ValueError):
        pass
    try:
        files = sorted(((p.name, p.stat().st_size) for p in out.glob(DB_PREFIX + "*" + DB_SUFFIX)), reverse=True)
    except OSError:
        files = []
    try:
        db_size = os.path.getsize(db_path)
    except OSError:
        db_size = None
    return {"dir": str(out), "last": last, "files": files, "db_size": db_size, "next": next_run(time.time())}


def _low_priority_run(db_path: str) -> dict:
    """Runs make_backup in a new thread at nice 19 (only that thread: Linux nices per thread)."""
    box: dict = {}

    def work():
        try:
            os.setpriority(os.PRIO_PROCESS, threading.get_native_id(), 19)
        except (OSError, AttributeError):
            pass
        try:
            box["result"] = make_backup(db_path)
        except BaseException as e:   # noqa: BLE001  (reported in last.json and the log)
            box["error"] = e

    t = threading.Thread(target=work, name="nightly-backup", daemon=True)
    t.start()
    t.join()
    if "error" in box:
        raise box["error"]
    return box["result"]


async def run_nightly(db_path: str) -> None:
    """Background task (main.py): the backup every night at 04:30."""
    while True:
        await asyncio.sleep(max(60.0, next_run(time.time()) - time.time()))
        try:
            r = await asyncio.to_thread(_low_priority_run, db_path)
            logger.warning("backup: %s, %d bytes (db %d bytes) in %.1f s", r["file"], r["size"], r["db_size"], r["seconds"])
        except asyncio.CancelledError:
            raise
        except Exception as e:
            logger.exception("backup failed")
            try:
                out = backup_dir(db_path)
                out.mkdir(parents=True, exist_ok=True)
                _write_status(out, {"ok": False, "at": time.time(), "error": f"{type(e).__name__}: {e}"[:300]})
            except OSError:
                pass
