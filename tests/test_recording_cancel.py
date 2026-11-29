"""Cancelling a scheduled or running recording from /admin/recordings.

The recording is stopped, its partial file deleted, and an automatic
recording rule does not schedule the same programme again."""

import asyncio
import re
import sqlite3
import time

import pytest

from app import autorecord as ar
from app import recorder as recorder_mod
from app.recorder import RecorderWorker

from test_admin import client, stores, tmp_db_path  # noqa: F401  (fixtures)


def _add_recording(path, status, local_path=""):
    now = time.time()
    db = sqlite3.connect(path)
    cur = db.execute(
        "INSERT INTO recordings (viewer_id, channel_id, title, start_at, end_at, timezone, status, "
        "local_path, created_at, updated_at) VALUES (1, 1, 'PSV - Ajax', ?, ?, 'UTC', ?, ?, ?, ?)",
        (now - 60, now + 3600, status, local_path, now, now))
    rid = cur.lastrowid
    db.commit(); db.close()
    return rid


def _add_autorecord_entry(path, recording_id):
    db = ar.connect(path)
    db.execute("INSERT INTO autorecord_rules (name, include_re, exclude_re, before_min, after_min, priority, "
               "viewer_id, created_at, kind, params) VALUES ('PSV', '', '', 10, 20, 20, 1, 0, 'team', '{}')")
    db.execute("INSERT INTO autorecord_log (rule_id, match_key, first_air_at, state, recording_id, note, created_at) "
               "VALUES (1, 'team:148:1', ?, 'scheduled', ?, '', 0)", (time.time(), recording_id))
    db.commit(); db.close()


def _log_entry(path):
    db = ar.connect(path)
    row = dict(db.execute("SELECT state, recording_id, note FROM autorecord_log").fetchone())
    db.close()
    return row


async def _login(client, stores):
    await stores["admin_users"].create("a@x.com", "Alice", "secret", "owner")
    await client.post("/admin/login", data={"email": "a@x.com", "password": "secret"}, allow_redirects=False)
    body = await (await client.get("/admin/recordings")).text()
    return re.search(r'_csrf" value="([a-f0-9]+)"', body).group(1)


async def test_running_recording_has_cancel_button_and_is_marked_cancelling(client, stores, tmp_db_path):
    rid = _add_recording(tmp_db_path, "recording")
    _add_autorecord_entry(tmp_db_path, rid)
    csrf = await _login(client, stores)
    assert f'/admin/recordings/{rid}/cancel' in await (await client.get("/admin/recordings")).text()

    resp = await client.post(f"/admin/recordings/{rid}/cancel", data={"_csrf": csrf}, allow_redirects=False)
    assert resp.status == 302
    assert (await stores["recordings"].get(rid))["status"] == "cancelling"
    assert _log_entry(tmp_db_path) == {"state": "skipped", "recording_id": None, "note": "cancelled by user"}


async def test_scheduled_recording_is_removed_and_skipped(client, stores, tmp_db_path):
    rid = _add_recording(tmp_db_path, "scheduled")
    _add_autorecord_entry(tmp_db_path, rid)
    csrf = await _login(client, stores)
    await client.post(f"/admin/recordings/{rid}/cancel", data={"_csrf": csrf}, allow_redirects=False)
    assert await stores["recordings"].get(rid) is None
    assert _log_entry(tmp_db_path)["state"] == "skipped"


async def test_completed_recording_cannot_be_cancelled(client, stores, tmp_db_path):
    rid = _add_recording(tmp_db_path, "completed")
    csrf = await _login(client, stores)
    assert f'/admin/recordings/{rid}/cancel' not in await (await client.get("/admin/recordings")).text()
    await client.post(f"/admin/recordings/{rid}/cancel", data={"_csrf": csrf}, allow_redirects=False)
    assert (await stores["recordings"].get(rid))["status"] == "completed"


async def test_recorder_stops_task_and_deletes_partial_files(stores, tmp_db_path, tmp_path, monkeypatch):
    monkeypatch.setattr(recorder_mod, "RECORDING_DIR", tmp_path)
    final = tmp_path / "20261128-173500-PSV---Ajax-1.ts"
    part0, part1 = tmp_path / f"{final.stem}.part0.ts", tmp_path / f"{final.stem}.part1.ts"
    other = tmp_path / "other-2.part0.ts"
    for f in (part0, part1, other):
        f.write_bytes(b"x")
    rid = _add_recording(tmp_db_path, "cancelling", str(final))

    worker = RecorderWorker(stores)
    stopped = asyncio.Event()

    async def fake_record():
        try:
            await asyncio.sleep(3600)
        finally:
            stopped.set()
    worker.tasks[rid] = asyncio.create_task(fake_record())
    await asyncio.sleep(0)

    await worker._cancel_requested()
    assert stopped.is_set()
    assert rid not in worker.tasks
    assert not part0.exists() and not part1.exists()
    assert other.exists()
    assert await stores["recordings"].get(rid) is None
