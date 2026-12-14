"""Game ROMs: the library of games the family plays on the TV.

The ROMs are the family's own (homebrew): the owner uploads them (Admin ->
Games, or the app API) and the TV plays them with an emulator in the webOS
app (webos/app/js/emulators.js).  Only the file lives on this server; the
emulator runs on the TV itself.

Two things are kept: the bytes on disk (TVPROXY_ROM_DIR) and the metadata in
SQLite.  The file name on disk is <id>.<ext> so a hostile upload can never
choose a path; the name as it was uploaded stays in the database for the list.
"""
from __future__ import annotations

import hashlib
import logging
import os
import re
import sqlite3
import time
from pathlib import Path

logger = logging.getLogger("tvproxy.roms")

MAX_FILE = 8 * 1024 * 1024        # 8 MB: bigger than any NES/SNES/GB ROM
MAX_TOTAL = 256 * 1024 * 1024     # 256 MB for the whole library
MAX_FILES = 200

SYSTEMS = {
    "nes": {
        "name": "NES",
        "ext": "nes",
        "exts": (".nes",),
    },
    "snes": {
        "name": "SNES",
        "ext": "sfc",
        "exts": (".sfc", ".smc", ".fig", ".sfc2"),
    },
    "gb": {
        "name": "Game Boy",
        "ext": "gb",
        "exts": (".gb", ".gbc", ".dmg"),
    },
}

SYSTEM_ORDER = ("nes", "snes", "gb")

SCHEMA = """
CREATE TABLE IF NOT EXISTS roms (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    title       TEXT NOT NULL,
    system      TEXT NOT NULL,          -- nes | snes | gb
    filename    TEXT NOT NULL,          -- the name as it was uploaded
    size        INTEGER NOT NULL,
    sha256      TEXT NOT NULL,
    account_id  INTEGER NOT NULL DEFAULT 0,
    created_at  REAL NOT NULL,
    cover       TEXT NOT NULL DEFAULT '',   -- the file name of the cover
    story       TEXT NOT NULL DEFAULT '',   -- what the game is about
    maker       TEXT NOT NULL DEFAULT '',
    genre       TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS roms_system ON roms(system, title);
"""

_SAFE = re.compile(r"[^A-Za-z0-9 ._-]+")


def _connect(db_path: str) -> sqlite3.Connection:
    conn = sqlite3.connect(db_path, timeout=10.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    return conn


def init_schema(db_path: str) -> None:
    db = _connect(db_path)
    try:
        db.executescript(SCHEMA)
        columns = {r[1] for r in db.execute("PRAGMA table_info(roms)")}
        for name in ("cover", "story", "maker", "genre"):     # a database from before
            if name not in columns:
                db.execute(f"ALTER TABLE roms ADD COLUMN {name} TEXT NOT NULL DEFAULT ''")
        db.commit()
    finally:
        db.close()


def safe_title(value: str, fallback: str = "Game") -> str:
    """A title for the list: no control characters, not too long."""
    text = _SAFE.sub("", str(value or "")).strip()
    text = re.sub(r"\s+", " ", text)
    return text[:120] or fallback


def detect_system(filename: str, data: bytes) -> str:
    """Which system a file is for: by its name, then by what is in it.

    Raises ValueError with a message for the admin page when it cannot tell.
    """
    name = (filename or "").lower()
    for system in SYSTEM_ORDER:
        if name.endswith(SYSTEMS[system]["exts"]):
            return system
    # no known extension: look at the file itself
    if data[:4] == b"NES\x1a":
        return "nes"
    if len(data) > 0x7FC0 + 5 and data[0x7FC0:0x7FC5] == b"SNES":
        return "snes"
    if len(data) > 0xFFC0 + 5 and data[0xFFC0:0xFFC5] == b"SNES":
        return "snes"
    if len(data) > 0x0104 + 4 and data[0x0104:0x0108] == b"\xce\xed\x66\x66":
        return "gb"
    raise ValueError(
        "Not a game file I know: a NES (.nes), a SNES (.sfc) or a Game Boy (.gb) ROM.")


def check_system(data: bytes, system: str) -> None:
    """The file must look like the system it claims to be.

    Raises ValueError when it does not (a .nes that is a text file, say).
    """
    if system == "nes":
        if data[:4] != b"NES\x1a":
            raise ValueError("That is not a NES ROM (the iNES header is missing).")
    elif system == "snes":
        lo = len(data) > 0x7FC0 + 5 and data[0x7FC0:0x7FC5] == b"SNES"
        hi = len(data) > 0xFFC0 + 5 and data[0xFFC0:0xFFC5] == b"SNES"
        if not (lo or hi):
            raise ValueError("That is not a SNES ROM (the SNES header is missing).")
    elif system == "gb":
        if len(data) < 0x0150 or data[0x0104:0x0108] != b"\xce\xed\x66\x66":
            raise ValueError("That is not a Game Boy ROM (the Nintendo logo is missing).")
    else:
        raise ValueError("Unknown system.")


def rom_dir() -> Path:
    """Where the ROMs live (the env var is read every time, so a test can move it)."""
    return Path(os.environ.get("TVPROXY_ROM_DIR", "/var/lib/tv-proxy/roms"))


def file_for(row: dict, base: Path | None = None) -> Path:
    """Where the bytes of a ROM are (the caller checks that it is inside the folder)."""
    base = base or rom_dir()
    return base / f"{int(row['id'])}.{SYSTEMS.get(row.get('system', ''), {}).get('ext', 'rom')}"


def json_of(row: dict) -> dict:
    """What the apps get: no path, no account, just what they need."""
    return {
        "id": int(row["id"]),
        "title": row["title"],
        "system": row["system"],
        "system_name": SYSTEMS.get(row["system"], {}).get("name", row["system"]),
        "filename": row["filename"],
        "size": int(row["size"]),
        "created_at": float(row["created_at"]),
        "story": row["story"] or "",
        "maker": row["maker"] or "",
        "genre": row["genre"] or "",
        "has_cover": bool(row["cover"]),
    }


def set_info(db_path: str, rom_id: int, info: dict) -> bool:
    """Keeps what the lookup found with the game (the cover stays a file)."""
    db = _connect(db_path)
    try:
        db.executescript(SCHEMA)
        cur = db.execute(
            """UPDATE roms SET cover=?, story=?, maker=?, genre=? WHERE id=?""",
            (str(info.get("cover") or ""), str(info.get("story") or "")[:2000],
             str(info.get("maker") or ""), str(info.get("genre") or ""), rom_id))
        db.commit()
        return cur.rowcount > 0
    finally:
        db.close()


def cover_file(row: dict, base: Path | None = None) -> Path:
    """The file of the cover of a game (it is in the folder with the ROMs)."""
    base = base or rom_dir()
    name = str(row.get("cover") or "")
    return base / name if name else base / ""


def cover_bytes(row: dict, base: Path | None = None) -> tuple[bytes, str]:
    """The cover of a game and its type (empty when there is none)."""
    name = str(row.get("cover") or "")
    if not name:
        return b"", ""
    path = cover_file(row, base)
    try:
        if not path.is_file() or not path.resolve().is_relative_to((base or rom_dir()).resolve()):
            return b"", ""
        ctype = "image/png" if path.suffix.lower() == ".png" else "image/jpeg"
        return path.read_bytes(), ctype
    except OSError:
        return b"", ""


def list_all(db_path: str) -> list[dict]:
    db = _connect(db_path)
    try:
        db.executescript(SCHEMA)
        rows = db.execute("SELECT * FROM roms ORDER BY system, title COLLATE NOCASE").fetchall()
        return [dict(r) for r in rows]
    finally:
        db.close()


def get(db_path: str, rom_id: int) -> dict | None:
    db = _connect(db_path)
    try:
        db.executescript(SCHEMA)
        row = db.execute("SELECT * FROM roms WHERE id=?", (rom_id,)).fetchone()
        return dict(row) if row else None
    finally:
        db.close()


def add(db_path: str, data: bytes, filename: str, title: str = "", account_id: int = 0,
        base: Path | None = None) -> dict:
    """Stores a ROM: checks it, writes the file, keeps the metadata.

    Raises ValueError (a message for the page) when the file is not a ROM,
    too big, or the library is full.
    """
    base = base or rom_dir()
    if not data:
        raise ValueError("The file is empty.")
    if len(data) > MAX_FILE:
        raise ValueError(f"The file is too big ({len(data) // 1024} KB; the limit is {MAX_FILE // 1024 // 1024} MB).")
    system = detect_system(filename, data)
    check_system(data, system)

    db = _connect(db_path)
    try:
        db.executescript(SCHEMA)
        count = db.execute("SELECT COUNT(*) FROM roms").fetchone()[0]
        total = db.execute("SELECT COALESCE(SUM(size), 0) FROM roms").fetchone()[0]
        if count >= MAX_FILES:
            raise ValueError(f"The library holds {MAX_FILES} games; delete one first.")
        if total + len(data) > MAX_TOTAL:
            raise ValueError("The library is full (256 MB).")
        now = time.time()
        name = safe_title(os.path.basename(str(filename or "")), "Game")
        if name.lower().endswith(SYSTEMS[system]["exts"]):
            name = name[: -len(SYSTEMS[system]["exts"][0])].strip() or "Game"
        cur = db.execute(
            """INSERT INTO roms (title, system, filename, size, sha256, account_id, created_at)
               VALUES (?, ?, ?, ?, ?, ?, ?)""",
            (safe_title(title) or name, system, os.path.basename(str(filename or "")), len(data),
             hashlib.sha256(data).hexdigest(), int(account_id or 0), now))
        rom_id = cur.lastrowid
        db.commit()
    finally:
        db.close()

    base.mkdir(parents=True, exist_ok=True)
    row = get(db_path, rom_id)
    path = file_for(row, base)
    path.write_bytes(data)
    logger.info("rom added id=%s system=%s size=%d title=%s", rom_id, system, len(data), row["title"])
    return row


def remove(db_path: str, rom_id: int, base: Path | None = None) -> bool:
    """Removes a ROM: the row and the file."""
    base = base or rom_dir()
    row = get(db_path, rom_id)
    if not row:
        return False
    db = _connect(db_path)
    try:
        db.execute("DELETE FROM roms WHERE id=?", (rom_id,))
        db.commit()
    finally:
        db.close()
    path = file_for(row, base)
    try:
        if path.is_file():
            path.unlink()
    except OSError as exc:
        logger.warning("rom %s: could not remove the file: %s", rom_id, exc)
    return True
