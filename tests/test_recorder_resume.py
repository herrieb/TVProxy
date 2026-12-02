"""A restart of the service during a recording: the parts written so far are kept, the recording goes on
(a few seconds missing) and everything is joined at the end; one that ended meanwhile is joined, not failed."""

import json

from app import recorder as rec
from app.recorder import RecorderWorker
from tests.test_recorder_failover import ESPN, FakeStore, FakeTime


def _setup(tmp_path, monkeypatch, clock, ran):
    class FakeProcess:
        returncode = 0

        def __init__(self, args):
            self.stderr = self
            open(args[-1], "wb").write(b"N" * 50)        # the new part after the restart
            clock.ended = True

        async def read(self):
            return b""

        async def wait(self):
            return 0

    async def fake_exec(*args, **kwargs):
        ran.append(args)
        return FakeProcess(args)

    async def no_sleep(_):
        return None

    monkeypatch.setattr(rec, "time", clock)
    monkeypatch.setattr(rec, "RECORDING_DIR", tmp_path)
    monkeypatch.setattr(rec, "storage_status", lambda: {"free_bytes": 10 ** 15})
    monkeypatch.setattr(rec, "LIBRARY_UPLOAD_URL", "")
    monkeypatch.setattr(rec, "RCLONE_REMOTE", "")
    monkeypatch.setattr(rec.asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(rec.asyncio, "sleep", no_sleep)


def _worker(row):
    viewer = {"id": 1, "token": "tok", "allowed_channel_ids": []}
    recordings = FakeStore({row["id"]: row})
    return recordings, RecorderWorker({"recordings": recordings, "viewers": FakeStore({1: viewer}),
                                       "channels": FakeStore({c["id"]: c for c in ESPN})})


async def test_a_running_recording_goes_on_after_a_restart(tmp_path, monkeypatch):
    clock, ran = FakeTime(), []
    _setup(tmp_path, monkeypatch, clock, ran)
    path = tmp_path / "20261202-215100-Film-7.ts"
    path.with_suffix(".part0.ts").write_bytes(b"A" * 100)          # written before the restart
    path.with_suffix(".part1.ts").write_bytes(b"B" * 30)
    path.with_suffix(".index.json").write_text(json.dumps([[clock.now - 60, 100], [clock.now - 10, 130]]))
    row = {"id": 7, "viewer_id": 1, "channel_id": 3573, "title": "Film", "status": "recording",
           "start_at": clock.now - 3600, "end_at": clock.now + 3600, "local_path": str(path)}
    recordings, worker = _worker(row)
    worker.stopped = True                                           # only the start-up part of run()
    await worker.run()
    await worker.tasks[7]
    assert len(ran) == 1
    assert ran[0][-1].endswith(".part2.ts")                         # numbering goes on after the old parts
    assert path.read_bytes() == b"A" * 100 + b"B" * 30 + b"N" * 50   # old parts first, then the new one
    assert sorted(p.name for p in tmp_path.iterdir()) == [path.name]  # parts and index cleaned up
    final = recordings.updates[-1]
    assert final["status"] == "completed" and "the recorder restarted" in final["error"]
    assert not any(u.get("status") == "failed" for u in recordings.updates)


async def test_a_recording_that_ended_during_the_restart_is_joined(tmp_path, monkeypatch):
    clock, ran = FakeTime(), []
    _setup(tmp_path, monkeypatch, clock, ran)
    path = tmp_path / "20261202-215100-Film-8.ts"
    path.with_suffix(".part0.ts").write_bytes(b"A" * 100)
    row = {"id": 8, "viewer_id": 1, "channel_id": 3573, "title": "Film", "status": "recording",
           "start_at": clock.now - 7200, "end_at": clock.now - 60, "local_path": str(path)}
    recordings, worker = _worker(row)
    worker.stopped = True
    await worker.run()
    await worker.tasks[8]
    assert ran == []                                                # nothing left to record
    assert path.read_bytes() == b"A" * 100
    assert recordings.updates[-1]["status"] == "completed"


async def test_no_parts_and_ended_still_fails(tmp_path, monkeypatch):
    clock, ran = FakeTime(), []
    _setup(tmp_path, monkeypatch, clock, ran)
    row = {"id": 9, "viewer_id": 1, "channel_id": 3573, "title": "Film", "status": "recording",
           "start_at": clock.now - 7200, "end_at": clock.now - 60, "local_path": str(tmp_path / "x-9.ts")}
    recordings, worker = _worker(row)
    worker.stopped = True
    await worker.run()
    assert 9 not in worker.tasks
    assert recordings.updates[-1] == {"status": "failed", "error": "recorder restarted before completion"}
