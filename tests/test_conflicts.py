"""One stream at a time: overlapping recordings are refused, and the recorder
never runs two at once (PSV - Club Brugge was recorded twice on 4 Nov 2026 and
the two recordings knocked each other off 865 times)."""

import asyncio
import re
import sqlite3
import time

from app import conflicts
from app import recorder as rec
from app.recorder import RecorderWorker

from test_admin import client, stores, tmp_db_path  # noqa: F401  (fixtures)

T = 1_800_000_000.0
H = 3600


def make_db(path, rows, auto_ids=()):
    db = sqlite3.connect(path)
    db.executescript("""
      CREATE TABLE IF NOT EXISTS channels (id INTEGER PRIMARY KEY, display_name TEXT);
      CREATE TABLE IF NOT EXISTS recordings (id INTEGER PRIMARY KEY, viewer_id INTEGER, channel_id INTEGER,
        title TEXT, start_at REAL, end_at REAL, status TEXT);
      CREATE TABLE IF NOT EXISTS autorecord_log (id INTEGER PRIMARY KEY, recording_id INTEGER);""")
    db.executemany("INSERT OR IGNORE INTO channels VALUES (?,?)", [(1, "NL: ESPN 1 FHD"), (2, "NL: Viaplay TV")])
    db.executemany("INSERT INTO recordings (id, viewer_id, channel_id, title, start_at, end_at, status) "
                   "VALUES (?,1,?,?,?,?,?)", rows)
    db.executemany("INSERT INTO autorecord_log (recording_id) VALUES (?)", [(i,) for i in auto_ids])
    db.commit()
    db.close()


def test_same_channel_overlap_is_a_duplicate(tmp_path):
    p = str(tmp_path / "db")
    make_db(p, [(111, 1, "PSV - Club Brugge", T, T + 2 * H, "scheduled")], auto_ids=[111])
    c = conflicts.check(p, 1, T + 600, T + H)
    assert c.blocking and "Already being recorded: 'PSV - Club Brugge'" in c.message


def test_other_channel_manual_or_running_blocks(tmp_path):
    p = str(tmp_path / "db")
    make_db(p, [(5, 1, "Manual", T, T + H, "scheduled"), (6, 1, "Auto running", T + 3 * H, T + 4 * H, "recording")],
            auto_ids=[6])
    assert conflicts.check(p, 2, T + 600, T + 1200).blocking
    assert conflicts.check(p, 2, T + 3 * H, T + 3 * H + 60).blocking


def test_other_channel_future_automatic_recording_only_warns(tmp_path):
    p = str(tmp_path / "db")
    make_db(p, [(7, 1, "F1 race", T, T + 2 * H, "scheduled")], auto_ids=[7])
    c = conflicts.check(p, 2, T + H, T + 3 * H)
    assert not c.blocking and "auto-record will trim it" in c.message


def test_no_overlap_back_to_back_with_gap_and_ignoring_itself(tmp_path):
    p = str(tmp_path / "db")
    make_db(p, [(8, 1, "A", T, T + H, "scheduled"), (9, 1, "B", T - H, T - 1, "completed")])
    assert conflicts.check(p, 2, T + H + 61, T + 2 * H) is None          # after the 60 s gap
    assert conflicts.check(p, 2, T + H + 30, T + 2 * H) is not None      # inside the gap
    assert conflicts.check(p, 1, T, T + H, exclude_id=8) is None         # editing itself
    assert conflicts.check(p, 1, T - H, T - 120) is None                 # finished ones do not count


async def test_admin_form_refuses_a_duplicate(client, stores, tmp_db_path):
    db = sqlite3.connect(tmp_db_path)
    now = time.time()
    db.execute("INSERT INTO connections (name, base_url, allowed_host, created_at, updated_at) "
               "VALUES ('c', 'http://x', 'x', 0, 0)")
    db.execute("INSERT INTO channels (slug, display_name, connection_id, upstream_path, created_at, updated_at) "
               "VALUES ('espn', 'NL: ESPN 1', 1, 'p', 0, 0)")
    db.execute("INSERT INTO viewers (name, token, created_at, updated_at) VALUES ('twan', 'tok', 0, 0)")
    db.execute("INSERT INTO recordings (viewer_id, channel_id, title, start_at, end_at, status, created_at, updated_at) "
               "VALUES (1, 1, 'PSV - Club Brugge', ?, ?, 'scheduled', 0, 0)", (now + H, now + 3 * H))
    db.commit()
    db.close()
    await stores["admin_users"].create("a@x.com", "A", "secret", "owner")
    await client.post("/admin/login", data={"email": "a@x.com", "password": "secret"}, allow_redirects=False)
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', await (await client.get("/admin/recordings")).text()).group(1)
    start = time.strftime("%Y-%m-%dT%H:%M", time.gmtime(now + 1.5 * H))
    end = time.strftime("%Y-%m-%dT%H:%M", time.gmtime(now + 2.5 * H))
    await client.post("/admin/recordings", allow_redirects=False, data={
        "_csrf": csrf, "viewer_id": "1", "channel_id": "1", "title": "psv-brugge",
        "start_at": start, "end_at": end, "timezone": "UTC"})
    assert len(await stores["recordings"].list_all()) == 1
    page = await (await client.get("/admin/recordings")).text()
    assert "Already being recorded" in page


class FakeRecordings:
    def __init__(self, rows):
        self.rows = rows
        self.updates = []

    async def due(self, now):
        return [r for r in self.rows if r["status"] == "scheduled" and r["start_at"] <= now]

    async def by_status(self, status):
        return [r for r in self.rows if r["status"] == status]

    async def update(self, rid, **fields):
        self.updates.append((rid, fields))
        for r in self.rows:
            if r["id"] == rid:
                r.update(fields)


async def test_recorder_runs_one_recording_at_a_time(monkeypatch):
    now = time.time()
    rows = [{"id": 111, "start_at": now - 60, "end_at": now + H, "status": "scheduled"},
            {"id": 112, "start_at": now - 30, "end_at": now + H, "status": "scheduled"},
            {"id": 113, "start_at": now - 2 * H, "end_at": now - 1, "status": "scheduled"}]
    store = FakeRecordings(rows)
    worker = RecorderWorker({"recordings": store})
    started = []
    release = asyncio.Event()

    async def fake_record_inner(row):
        started.append(row["id"])
        row["status"] = "recording"
        await release.wait()
        row["status"] = "completed"

    monkeypatch.setattr(worker, "_record_inner", fake_record_inner)
    await worker._start_due()
    await asyncio.sleep(0)
    assert started == [111]                                  # only one stream
    assert (112, {"error": "waiting: the stream is in use by another recording"}) in store.updates
    assert rows[2]["status"] == "failed"                     # its time is over
    await worker._start_due()
    await asyncio.sleep(0)
    assert started == [111]                                  # still waiting
    release.set()
    await asyncio.gather(*worker.tasks.values())
    assert worker.streaming == set()
    await worker._start_due()                                # stream free: 112 records the rest
    await asyncio.sleep(0)
    assert started == [111, 112]
    await asyncio.gather(*worker.tasks.values())
