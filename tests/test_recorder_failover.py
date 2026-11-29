"""Recorder failover: a channel that keeps dropping is recorded from the same
channel in another quality (FHD -> HD -> plain -> ...)."""

import asyncio
import time as real_time

from app import recorder as rec
from app.recorder import RecorderWorker, channel_variants


def ch(cid, name, enabled=1):
    return {"id": cid, "slug": name.lower().replace(": ", "-").replace(" ", "-"),
            "display_name": name, "enabled": enabled}


ESPN = [ch(3573, "NL: ESPN 1 FHD"), ch(3574, "NL: ESPN 1 HD"), ch(3575, "NL: ESPN 1"),
        ch(3576, "NL: ESPN 1 SD"), ch(3578, "NL: ESPN 2 FHD"), ch(3572, "NL: ESPN 4K"),
        ch(9999, "NL: ESPN 1 HD backup", enabled=0)]


def test_variants_same_channel_best_quality_first():
    names = [c["display_name"] for c in channel_variants(ESPN[0], ESPN, [])]
    assert names == ["NL: ESPN 1 FHD", "NL: ESPN 1 HD", "NL: ESPN 1", "NL: ESPN 1 SD"]


def test_variants_start_with_the_requested_channel_and_respect_allowed_list():
    names = [c["display_name"] for c in channel_variants(ESPN[3], ESPN, [3576, 3575])]
    assert names == ["NL: ESPN 1 SD", "NL: ESPN 1"]


def test_channel_without_variants():
    assert channel_variants(ESPN[4], ESPN, []) == [ESPN[4]]


class FakeStore:
    def __init__(self, rows):
        self.rows = rows
        self.updates = []

    async def get(self, key):
        return self.rows.get(key)

    async def list_all(self):
        return list(self.rows.values())

    async def update(self, rid, **fields):
        self.updates.append(fields)
        return True


class FakeTime:
    """time.time() stands still until the recording is told to end."""
    def __init__(self):
        self.now, self.mono, self.ended = 1_000_000.0, 0.0, False

    def time(self):
        return self.now + (10_000 if self.ended else 0)

    def monotonic(self):
        self.mono += 1          # every ffmpeg run "lasts" a second: a short failure
        return self.mono

    def strftime(self, fmt, *args):
        return real_time.strftime(fmt, *args)


async def test_switches_quality_after_three_quick_failures(tmp_path, monkeypatch):
    clock = FakeTime()
    urls, all_args = [], []

    class FakeProcess:
        returncode = 0

        def __init__(self, args):
            self.stderr = self
            out = args[-1]
            if len(urls) == 7:           # the 7th run works and ends the recording
                open(out, "wb").write(b"x" * 100)
                clock.ended = True

        async def read(self):
            return b""

        async def wait(self):
            return 0

    async def fake_exec(*args, **kwargs):
        urls.append(args[args.index("-i") + 1])
        all_args.append(args)
        return FakeProcess(args)

    async def no_sleep(_):
        return None

    monkeypatch.setattr(rec, "time", clock)
    monkeypatch.setattr(rec, "RECORDING_DIR", tmp_path)
    monkeypatch.setattr(rec, "storage_status", lambda: {"free_bytes": 10 ** 15})
    monkeypatch.setattr(rec.asyncio, "create_subprocess_exec", fake_exec)
    monkeypatch.setattr(rec.asyncio, "sleep", no_sleep)

    viewer = {"id": 1, "token": "tok", "allowed_channel_ids": []}
    recordings = FakeStore({})
    worker = RecorderWorker({"recordings": recordings,
                             "viewers": FakeStore({1: viewer}),
                             "channels": FakeStore({c["id"]: c for c in ESPN})})
    row = {"id": 5, "viewer_id": 1, "channel_id": 3573, "title": "PSV - AZ",
           "start_at": clock.now, "end_at": clock.now + 3600}
    await worker._record(row)

    slugs = [u.split("/live/")[1].split(".m3u8")[0] for u in urls]
    assert slugs[:3] == ["nl-espn-1-fhd"] * 3          # three quick failures on FHD
    assert slugs[3:6] == ["nl-espn-1-hd"] * 3          # then HD
    assert slugs[6:] == ["nl-espn-1"]                  # then the plain channel, which works
    final = recordings.updates[-1]
    assert final["status"] == "completed"
    assert "switched from NL: ESPN 1 FHD to NL: ESPN 1 HD" in final["error"]
    assert "switched from NL: ESPN 1 HD to NL: ESPN 1" in final["error"]
    assert all(a[a.index("-rw_timeout") + 1] == "20000000" for a in all_args)
    names = [p.name for p in tmp_path.iterdir()]     # parts joined into one file
    assert len(names) == 1 and names[0].endswith("-PSV---AZ-5.ts"), names
