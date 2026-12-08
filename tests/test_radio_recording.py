"""Recording a radio station (app/recorder.py, app/app_api.py)."""
import asyncio
import json
import sqlite3
import time

import pytest

from app import recorder as rec


class FakeAudit:
    async def add(self, *args, **kwargs):
        pass


class FakeStore:
    def __init__(self, rows=None, path=""):
        self.rows = rows or {}
        self.updates = []
        self.path = path

    async def get(self, key):
        return self.rows.get(key)

    async def list_all(self, viewer_id=None):
        return list(self.rows.values())

    async def update(self, rid, **fields):
        self.updates.append((rid, fields))
        for r in self.rows.values():
            if r["id"] == rid:
                r.update(fields)

    async def create(self, viewer_id, channel_id, title, start_at, end_at, timezone, radio_id=0):
        row = {"id": 99, "viewer_id": viewer_id, "channel_id": channel_id, "radio_id": radio_id,
               "title": title, "start_at": start_at, "end_at": end_at}
        self.rows[99] = row
        return row


async def test_a_radio_recording_takes_the_station_stream_and_not_a_channel(tmp_path, monkeypatch):
    """A radio recording has no channel: the recorder takes the station's own url."""
    urls = []

    class FakeProcess:
        returncode = 0

        def __init__(self, args):
            self.stderr = self
            open(args[-1], "wb").write(b"audio" * 100)

        async def read(self):
            return b""

        async def wait(self):
            return 0

    async def fake_exec(*args, **kwargs):
        urls.append(args[args.index("-i") + 1])
        return FakeProcess(args)

    async def no_sleep(_):
        return None

    monkeypatch.setattr(rec, "RECORDING_DIR", tmp_path)
    monkeypatch.setattr(rec, "storage_status", lambda: {"free_bytes": 10 ** 15})
    monkeypatch.setattr(rec.asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(rec.asyncio, "sleep", no_sleep)

    from app import radio as radio_mod
    monkeypatch.setattr(radio_mod, "get", lambda db, sid: {
        "id": sid, "name": "Radio 1", "enabled": 1,
        "stream_url": "http://streams.example/radio1.mp3", "logo_url": ""})
    async def fake_now_playing(url):
        return "Artist - Song"
    monkeypatch.setattr(radio_mod, "now_playing", fake_now_playing)

    viewer = {"id": 1, "token": "tok", "allowed_channel_ids": []}
    recordings = FakeStore(path=str(tmp_path / "m.db"))
    worker = rec.RecorderWorker({"recordings": recordings,
                                "viewers": FakeStore({1: viewer}),
                                "channels": FakeStore({})})
    row = {"id": 5, "viewer_id": 1, "channel_id": 0, "radio_id": 7, "title": "Radio 1 - Artist - Song",
           "start_at": time.time(), "end_at": time.time() + 0.05}
    await worker._record(row)

    assert urls, "ffmpeg did not run"
    assert urls[0] == "http://streams.example/radio1.mp3"
    final = recordings.updates[-1][1]
    assert final["status"] == "completed"
    # the recording is named after the song that was playing
    assert any(u.get("title") == "Radio 1 - Artist - Song" for _, u in recordings.updates)
    # the file is on the disk
    files = [p for p in tmp_path.iterdir() if p.suffix == ".ts"]
    assert files and files[0].stat().st_size > 0


async def test_the_api_records_a_radio_station(tmp_path, monkeypatch):
    """POST /radio/<id>/record makes a recording for the station (with the song in the title)."""
    from app import app_api
    from app import radio as radio_mod

    monkeypatch.setattr(radio_mod, "get", lambda db, sid: {
        "id": sid, "name": "Radio 1", "enabled": 1,
        "stream_url": "http://streams.example/radio1.mp3", "logo_url": ""})
    async def fake_now_playing(url):
        return "Artist - Song"
    monkeypatch.setattr(radio_mod, "now_playing", fake_now_playing)

    db_path = tmp_path / "m.db"
    conn = sqlite3.connect(db_path)
    conn.executescript("""
        CREATE TABLE viewers (id INTEGER PRIMARY KEY, name TEXT);
        CREATE TABLE channels (id INTEGER PRIMARY KEY, display_name TEXT);
        CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, viewer_id INTEGER, channel_id INTEGER,
            radio_id INTEGER, title TEXT, start_at REAL, end_at REAL, status TEXT);
    """)
    conn.commit()
    conn.close()

    class Req(dict):
        method = "POST"
        match_info = {"id": "7"}
        config_dict = {"recordings": FakeStore(path=str(db_path))}

        async def json(self):
            return {"start": time.time(), "end": time.time() + 600}

    request = Req(viewer={"id": 1}, account={"role": "member"})
    resp = await app_api.app_radio_record(request)
    assert resp.status == 201
    body = json.loads(resp.body)
    assert body["recording"]["radio_id"] == 7
    assert body["recording"]["title"] == "Radio 1 - Artist - Song"
    assert body["song"] == "Artist - Song"


def test_the_recordings_table_gets_a_radio_column_without_losing_the_rows(tmp_path):
    """The old table had a foreign key on channel_id: it is rebuilt so a radio recording fits."""
    from app import stores

    path = tmp_path / "old.db"
    conn = sqlite3.connect(path)
    conn.executescript(stores.SCHEMA)
    # the old table: the channel had to exist
    conn.executescript("""
        DROP TABLE recordings;
        CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, viewer_id INTEGER NOT NULL
            REFERENCES viewers(id) ON DELETE CASCADE, channel_id INTEGER NOT NULL
            REFERENCES channels(id) ON DELETE CASCADE, title TEXT NOT NULL DEFAULT '',
            start_at REAL NOT NULL, end_at REAL NOT NULL, timezone TEXT NOT NULL DEFAULT 'UTC',
            status TEXT NOT NULL DEFAULT 'scheduled', local_path TEXT NOT NULL DEFAULT '',
            remote_path TEXT NOT NULL DEFAULT '', error TEXT NOT NULL DEFAULT '',
            created_at REAL NOT NULL, updated_at REAL NOT NULL);
        INSERT INTO viewers (id, name, token, created_at, updated_at) VALUES (1, 'twan', 'tok', 1, 1);
        INSERT INTO connections (id, name, base_url, auth_header, allowed_host, created_at, updated_at)
            VALUES (1, 'c', 'https://x', '', 'x', 1, 1);
        INSERT INTO channels (id, slug, display_name, connection_id, upstream_path, created_at, updated_at)
            VALUES (1, 'npo-1', 'NPO 1', 1, 'tv/1', 1, 1);
        INSERT INTO recordings (id, viewer_id, channel_id, title, start_at, end_at, created_at, updated_at)
            VALUES (7, 1, 1, 'NPO 1', 1000, 2000, 1000, 1000);
    """)
    conn.commit()
    conn.close()

    store = stores.RecordingStore(str(path))
    store.init_schema()

    conn = sqlite3.connect(path)
    conn.row_factory = sqlite3.Row
    row = dict(conn.execute("SELECT * FROM recordings WHERE id=7").fetchone())
    assert row["title"] == "NPO 1" and row["channel_id"] == 1 and row["radio_id"] == 0
    cols = {r[1] for r in conn.execute("PRAGMA table_info(recordings)")}
    assert "radio_id" in cols
    conn.close()

    # a radio recording (no channel) can now be written
    import asyncio as _asyncio
    new = _asyncio.run(store.create(1, 0, "Radio 1 - Song", 2000, 3000, "UTC", radio_id=4))
    assert new["radio_id"] == 4


def test_a_radio_recording_does_not_take_the_stream_of_a_tv_recording(tmp_path):
    """The station has its own stream: it does not knock a TV recording off."""
    from app.conflicts import check

    path = tmp_path / "c.db"
    conn = sqlite3.connect(path)
    conn.executescript("""
        CREATE TABLE viewers (id INTEGER PRIMARY KEY, name TEXT);
        CREATE TABLE channels (id INTEGER PRIMARY KEY, display_name TEXT);
        CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, viewer_id INTEGER, channel_id INTEGER,
            radio_id INTEGER, title TEXT, start_at REAL, end_at REAL, status TEXT);
        INSERT INTO recordings (id, viewer_id, channel_id, radio_id, title, start_at, end_at, status)
            VALUES (2, 1, 0, 4, 'Radio 1', 1000, 5000, 'recording');
    """)
    conn.commit()
    conn.close()

    # a TV recording goes on while the radio is being recorded
    assert check(str(path), 1, 1000, 5000) is None
    # but two recordings of the same station do not go together
    assert check(str(path), 0, 1000, 5000, None, 4) is not None
    assert check(str(path), 0, 1000, 5000, None, 9) is None


def test_the_recording_title_does_not_repeat_the_station_name():
    """Some stations put their own name in the song title: it is not repeated."""
    from app.radio import recording_title

    assert recording_title("NPO Radio 1", "ABBA - SOS") == "NPO Radio 1 - ABBA - SOS"
    assert recording_title("NPO Radio 1", "NPO Radio 1 - ABBA - SOS") == "NPO Radio 1 - ABBA - SOS"
    assert recording_title("NPO Radio 1", "") == "NPO Radio 1"
    assert recording_title("", "ABBA - SOS") == "ABBA - SOS"


async def test_the_parts_of_a_recording_keep_their_place_on_the_timeline(tmp_path, monkeypatch):
    """Every ffmpeg run starts its clock at 0: the next part gets an offset, so the
    recording's own timestamps (and so its length) stay right."""
    runs = []

    class FakeProcess:
        returncode = 0

        def __init__(self, args):
            self.stderr = self
            open(args[-1], "wb").write(b"audio" * 100)

        async def read(self):
            return b""

        async def wait(self):
            return 0

    async def fake_exec(*args, **kwargs):
        runs.append(list(args))
        return FakeProcess(args)

    async def no_sleep(_):
        return None

    monkeypatch.setattr(rec, "RECORDING_DIR", tmp_path)
    monkeypatch.setattr(rec, "storage_status", lambda: {"free_bytes": 10 ** 15})
    monkeypatch.setattr(rec.asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(rec.asyncio, "sleep", no_sleep)
    # every part is 100 s long
    monkeypatch.setattr(rec, "_media_seconds", lambda path: 100.0)

    from app import radio as radio_mod
    monkeypatch.setattr(radio_mod, "get", lambda db, sid: {
        "id": sid, "name": "Radio 1", "enabled": 1,
        "stream_url": "http://streams.example/radio1.mp3", "logo_url": ""})
    async def fake_now_playing(url):
        return "Artist - Song"
    monkeypatch.setattr(radio_mod, "now_playing", fake_now_playing)

    viewer = {"id": 1, "token": "tok", "allowed_channel_ids": []}
    recordings = FakeStore(path=str(tmp_path / "m.db"))
    worker = rec.RecorderWorker({"recordings": recordings,
                                "viewers": FakeStore({1: viewer}),
                                "channels": FakeStore({})})
    row = {"id": 6, "viewer_id": 1, "channel_id": 0, "radio_id": 7, "title": "Radio 1",
           "start_at": time.time(), "end_at": time.time() + 0.05}
    await worker._record(row)

    assert len(runs) >= 2, "ffmpeg was not started again"
    assert "-output_ts_offset" not in runs[0], "the first part starts at the beginning"
    assert "-output_ts_offset" in runs[1], "the second part continues the timeline"
    assert runs[1][runs[1].index("-output_ts_offset") + 1] == "100.000"


async def test_a_radio_recording_goes_on_until_the_user_stops_it(tmp_path, monkeypatch):
    """Without an end time the recording has no end: the user stops it (the end time is set)."""
    from app import app_api
    from app import radio as radio_mod

    monkeypatch.setattr(radio_mod, "get", lambda db, sid: {
        "id": sid, "name": "Radio 1", "enabled": 1,
        "stream_url": "http://streams.example/radio1.mp3", "logo_url": ""})
    async def fake_now_playing(url):
        return "Artist - Song"
    monkeypatch.setattr(radio_mod, "now_playing", fake_now_playing)

    db_path = tmp_path / "m.db"
    conn = sqlite3.connect(db_path)
    conn.executescript("""
        CREATE TABLE viewers (id INTEGER PRIMARY KEY, name TEXT);
        CREATE TABLE channels (id INTEGER PRIMARY KEY, display_name TEXT);
        CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, viewer_id INTEGER, channel_id INTEGER,
            radio_id INTEGER, title TEXT, start_at REAL, end_at REAL, status TEXT);
    """)
    conn.commit()
    conn.close()

    class Req(dict):
        method = "POST"
        match_info = {"id": "7"}
        config_dict = {"recordings": FakeStore(path=str(db_path))}

        async def json(self):
            return {"start": time.time()}

    request = Req(viewer={"id": 1}, account={"role": "member"})
    resp = await app_api.app_radio_record(request)
    assert resp.status == 201
    body = json.loads(resp.body)
    assert body["until_stopped"] is True
    # the end is far away: the recording goes on until the user stops it
    assert body["recording"]["end"] - body["recording"]["start"] > 86400


async def test_stopping_a_recording_ends_it_and_keeps_the_file(tmp_path, monkeypatch):
    """POST /recordings/<id>/stop sets the end time: the recorder joins the parts and keeps them."""
    from app import app_api

    db_path = tmp_path / "m.db"
    conn = sqlite3.connect(db_path)
    conn.executescript("""
        CREATE TABLE viewers (id INTEGER PRIMARY KEY, name TEXT);
        CREATE TABLE channels (id INTEGER PRIMARY KEY, display_name TEXT);
        CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, viewer_id INTEGER, channel_id INTEGER,
            radio_id INTEGER, title TEXT, start_at REAL, end_at REAL, status TEXT, error TEXT);
        INSERT INTO recordings (id, viewer_id, channel_id, radio_id, title, start_at, end_at, status, error)
            VALUES (3, 1, 0, 7, 'Radio 1', 1000, 9999999999, 'recording', '');
    """)
    conn.commit()
    conn.close()

    class DbStore:
        """The recordings in the database (the app reads them from there)."""

        def __init__(self, path):
            self.path = path

        async def get(self, rid):
            conn = sqlite3.connect(self.path)
            try:
                conn.row_factory = sqlite3.Row
                row = conn.execute("SELECT * FROM recordings WHERE id=?", (rid,)).fetchone()
                return dict(row) if row else None
            finally:
                conn.close()

        async def update(self, rid, **fields):
            conn = sqlite3.connect(self.path)
            try:
                for k, v in fields.items():
                    conn.execute(f"UPDATE recordings SET {k}=? WHERE id=?", (v, rid))
                conn.commit()
            finally:
                conn.close()

    class Req(dict):
        method = "POST"
        match_info = {"id": "3"}
        remote = "127.0.0.1"
        config_dict = {"recordings": DbStore(str(db_path)), "audit": FakeAudit()}

    request = Req(viewer={"id": 1}, account={"id": 1, "email": "a@b.c", "role": "member"})
    resp = await app_api.app_recording_stop(request)
    assert resp.status == 200
    body = json.loads(resp.body)
    assert body["stopped"] == 3 and body["kept"] is True

    conn = sqlite3.connect(db_path)
    row = conn.execute("SELECT end_at, status FROM recordings WHERE id=3").fetchone()
    conn.close()
    assert row[1] == "recording", "the recorder stops it and keeps the file"
    assert row[0] <= time.time() + 5, "the end time is now"
