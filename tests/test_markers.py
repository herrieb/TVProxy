"""Jump points ("▶ Aftrap", "▶ 2e helft") in recordings, for the TV playlist."""

import json
import sqlite3

from aiohttp.test_utils import TestClient, TestServer

from app import markers, media

T = 1_795_887_300.0          # recording started (Sat 28-11-2026 18:35 CET)
KICKOFF = 1_795_888_006.0    # 17:46:46Z, ESPN "Kickoff"
SECOND = 1_795_891_657.0     # 18:47:37Z, ESPN "Start 2nd Half"

ESPN = {"keyEvents": [
    {"type": {"text": "Kickoff"}, "wallclock": "2026-11-28T17:46:46Z"},
    {"type": {"text": "Goal"}, "wallclock": "2026-11-28T18:16:43Z"},
    {"type": {"text": "Start 2nd Half"}, "wallclock": "2026-11-28T18:47:37Z"}]}

# 1000 bytes per second, sampled every 10 s, with a 30 s gap (stream dropped)
INDEX = [[T + s, s * 1000] for s in range(10, 3000, 10)] + \
        [[T + s, (s - 30) * 1000] for s in range(3040, 9000, 10)]


def test_byte_at_interpolates_and_aligns_to_ts_packets():
    b = markers.byte_at(INDEX, T + 1234.5)
    assert b % 188 == 0 and abs(b - 1_234_500) < 188
    assert markers.byte_at(INDEX, T - 5) is None             # before the recording
    assert markers.byte_at(INDEX, T + 99_999) is None        # after it
    assert abs(markers.byte_at(INDEX, T + 5000) - 4_970_000) < 188   # after the gap


def make_log(key, first_air):
    db = sqlite3.connect(":memory:")
    db.execute("CREATE TABLE autorecord_log (match_key TEXT, first_air_at REAL, recording_id INTEGER)")
    db.execute("INSERT INTO autorecord_log VALUES (?,?,7)", (key, first_air))
    return db


def test_football_uses_espn_wallclock_times():
    db = make_log("team:148:401875531", T + 600)
    urls = []
    moments = markers.moments_for(db, 7, fetch=lambda u: urls.append(u) or ESPN)
    assert moments == [("Aftrap", KICKOFF), ("2e helft", SECOND)]
    assert urls == ["https://site.api.espn.com/apis/site/v2/sports/soccer/all/summary?event=401875531"]


def test_football_without_espn_estimates_and_says_so():
    def down(url):
        raise OSError("no network")
    moments = markers.moments_for(make_log("team:148:401875531#2", T + 600), 7, fetch=down)
    assert moments == [("Aftrap", T + 600), ("2e helft (ca.)", T + 600 + 62 * 60)]


def test_f1_start_and_manual_recordings():
    assert markers.moments_for(make_log("f1:2026:22:race", T + 600), 7) == [("Start", T + 600)]
    assert markers.moments_for(make_log("f1:2026:22:race", T), 8) == []      # not auto-recorded


def test_write_and_read_sidecar(tmp_path):
    rec = tmp_path / "20261128-173500-PSV-AZ-148.ts"
    rec.write_bytes(b"\0" * 9_000_000)
    marks = markers.write(rec, [("Aftrap", KICKOFF), ("2e helft", SECOND), ("Later", T + 99_999)], INDEX)
    assert [m["label"] for m in marks] == ["Aftrap", "2e helft"]
    assert (tmp_path / "20261128-173500-PSV-AZ-148.markers.json").exists()
    assert markers.read(rec) == marks


async def test_playlist_entries_and_skip_route(tmp_path):
    folder = tmp_path / "rec"
    folder.mkdir()
    rec = folder / "20261128-173500-PSV-AZ-148.ts"
    data = bytes(range(256)) * 40_000              # ~10 MB, byte value tells the position
    rec.write_bytes(data)
    jump = 188 * 20_000
    (folder / "20261128-173500-PSV-AZ-148.markers.json").write_text(
        json.dumps({"markers": [{"label": "2e helft", "at": SECOND, "byte": jump}]}))
    config = media.Config.from_env({"MEDIA_TOKEN": "tok", "MEDIA_SOURCES": f"thuis:Opnames:{folder}"})

    entries = media.scan(config)
    assert [(e.title, e.skip) for e in entries] == [
        ("2026-11-28 18:35 PSV AZ", 0), ("2026-11-28 18:35 PSV AZ ▶ 2e helft", jump)]
    playlist = media.build_playlist(entries, "http://pi:8090", "tok")
    assert f"http://pi:8090/tok/skip/{jump}/thuis/20261128-173500-PSV-AZ-148.ts" in playlist

    client = TestClient(TestServer(media.create_app(config)))
    await client.start_server()
    try:
        url = f"/tok/skip/{jump}/thuis/20261128-173500-PSV-AZ-148.ts"
        r = await client.get(url)
        assert r.status == 200 and await r.read() == data[jump:]
        r = await client.get(url, headers={"Range": "bytes=1000-1999"})
        assert r.status == 206 and await r.read() == data[jump + 1000: jump + 2000]
        assert r.headers["Content-Range"] == f"bytes 1000-1999/{len(data) - jump}"
        r = await client.get(url, headers={"Range": "bytes=-10"})
        assert await r.read() == data[-10:]
        assert (await client.get(f"/tok/skip/{jump + 1}/thuis/20261128-173500-PSV-AZ-148.ts")).status == 404
        assert (await client.get(f"/bad/skip/{jump}/thuis/20261128-173500-PSV-AZ-148.ts")).status == 403
    finally:
        await client.close()
