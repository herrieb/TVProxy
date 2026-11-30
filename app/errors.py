"""Error reports from the apps (Android phone/TV, Windows, Ubuntu), opt-in.

Each report is grouped with earlier ones of the same kind (a fingerprint of the
kind, the message without numbers, and the first line of the stack trace), so
the admin page shows a short list: what, how often, since when, on which
devices and app versions, with the latest details. "Solved" removes a group.
Nothing personal is stored beyond the account e-mail and the device name.
"""
from __future__ import annotations

import hashlib
import json
import re
import sqlite3
import time

KINDS = ("crash", "player", "network", "server", "app")
MAX_ITEMS = 50
MAX_MESSAGE = 500
MAX_DETAILS = 12000

SCHEMA = """
CREATE TABLE IF NOT EXISTS app_errors (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    fingerprint  TEXT NOT NULL UNIQUE,
    kind         TEXT NOT NULL,
    message      TEXT NOT NULL,
    details      TEXT NOT NULL DEFAULT '',
    context      TEXT NOT NULL DEFAULT '',
    count        INTEGER NOT NULL DEFAULT 1,
    first_at     REAL NOT NULL,
    last_at      REAL NOT NULL,
    platforms    TEXT NOT NULL DEFAULT '[]',
    versions     TEXT NOT NULL DEFAULT '[]',
    devices      TEXT NOT NULL DEFAULT '[]'
);
CREATE INDEX IF NOT EXISTS app_errors_last ON app_errors(last_at);
"""

_NUMBERS = re.compile(r"(0x[0-9a-fA-F]+|\b\d+\b)")


_EXCEPTION = re.compile(r"([A-Za-z_$][\w$]*(?:Exception|Error|Throwable))\b")


def fingerprint(kind: str, message: str, details: str) -> str:
    """Same error = same kind and place: with a stack trace, the exception type and
    the first frame (the message text may differ); without one, the message
    with its numbers taken out."""
    first_frame = next((l.strip() for l in details.splitlines() if l.strip().startswith("at ")), "")
    if first_frame:
        m = _EXCEPTION.search(details) or _EXCEPTION.search(message)
        key = f"{kind}|{m.group(1) if m else ''}|{first_frame[:200]}"
    else:
        key = f"{kind}|{_NUMBERS.sub('#', message.strip())[:300]}"
    return hashlib.sha256(key.encode()).hexdigest()[:24]


def _merge(raw: str, value: str, limit: int = 12) -> str:
    items = json.loads(raw or "[]")
    if value and value not in items:
        items = (items + [value])[-limit:]
    return json.dumps(items)


def record(db_path: str, items: list, device: dict, account_email: str) -> int:
    """Stores up to MAX_ITEMS reports; returns how many were accepted."""
    now = time.time()
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.executescript(SCHEMA)
        n = 0
        for it in items[:MAX_ITEMS]:
            if not isinstance(it, dict):
                continue
            kind = str(it.get("kind") or "app")
            kind = kind if kind in KINDS else "app"
            message = str(it.get("message") or "").strip()[:MAX_MESSAGE] or "(no message)"
            details = str(it.get("details") or "")[:MAX_DETAILS]
            context = str(it.get("context") or "")[:500]
            at = float(it.get("at") or now)
            at = at if now - 30 * 86400 < at <= now + 60 else now
            platform = str(it.get("platform") or device.get("platform") or "")[:40]
            version = str(it.get("app_version") or device.get("app_version") or "")[:40]
            os_name = str(it.get("os") or "")[:60]
            dev = f"{device.get('name', '')} · {account_email}".strip(" ·")[:120]
            fp = fingerprint(kind, message, details)
            row = db.execute("SELECT id, platforms, versions, devices FROM app_errors WHERE fingerprint=?", (fp,)).fetchone()
            plat = f"{platform} {os_name}".strip()
            if row:
                db.execute("UPDATE app_errors SET count=count+1, last_at=max(last_at, ?), details=?, context=?, message=?, "
                           "platforms=?, versions=?, devices=? WHERE id=?",
                           (at, details, context, message, _merge(row[1], plat), _merge(row[2], version), _merge(row[3], dev), row[0]))
            else:
                db.execute("INSERT INTO app_errors (fingerprint, kind, message, details, context, first_at, last_at, platforms, versions, devices) "
                           "VALUES (?,?,?,?,?,?,?,?,?,?)",
                           (fp, kind, message, details, context, at, at, json.dumps([plat] if plat else []),
                            json.dumps([version] if version else []), json.dumps([dev] if dev else [])))
            n += 1
        db.commit()
        return n
    finally:
        db.close()


def list_errors(db_path: str, limit: int = 200) -> list[dict]:
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        db.executescript(SCHEMA)
        rows = db.execute("SELECT * FROM app_errors ORDER BY last_at DESC LIMIT ?", (limit,)).fetchall()
        out = []
        for r in rows:
            d = dict(r)
            for k in ("platforms", "versions", "devices"):
                d[k] = json.loads(d[k] or "[]")
            out.append(d)
        return out
    finally:
        db.close()


def delete(db_path: str, error_id: int | None) -> None:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.executescript(SCHEMA)
        if error_id is None:
            db.execute("DELETE FROM app_errors")
        else:
            db.execute("DELETE FROM app_errors WHERE id=?", (error_id,))
        db.commit()
    finally:
        db.close()
