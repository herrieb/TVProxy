"""Skipping ads in recordings (app/adskip.py): breaks found from black + silent cuts, kept in the database, in /library."""
import shutil
import subprocess
import time

import pytest

from app import adskip
from tests.test_app_api import API, H, app, db  # noqa: F401


def test_cuts_and_breaks():
    black = [(30, 31.2), (60, 60.8), (75.2, 76), (95.2, 96), (125.2, 126), (140, 141.2), (230, 231.2), (500, 500.5)]
    silence = [(30.0, 30.8), (60.0, 60.8), (75.0, 75.8), (95.0, 95.8), (125.0, 125.8), (140.0, 140.8), (230.0, 230.8)]
    c = adskip.cuts(black, silence)
    assert len(c) == 7 and 30 <= c[0] <= 31, "black without silence (500 s) is no cut"
    assert adskip.breaks(c) == [(c[0], c[5])], "30..140: spots of 30/15/20/30/15 s; 230 s is the programme again"
    assert adskip.breaks([10, 20, 33.3, 47.1]) == [], "too short"
    assert adskip.breaks([0, 17.3, 41.2, 63.9, 88.1]) == [], "gaps that are not spot lengths"
    assert adskip.breaks([0, 30, 60, 90, 105, 120, 150]) == [(0, 150)]
    assert adskip.breaks([-41.3, 0, 30, 60, 90]) == [(0, 90)], "a programme cut just before is left out"


def test_parsing_and_bytes():
    lines = ["[blackdetect @ 0x1] black_start:30 black_end:31.2 black_duration:1.2\n",
             "[silencedetect @ 0x2] silence_start: 30.0234\n",
             "[silencedetect @ 0x2] silence_end: 30.836 | silence_duration: 0.81\n",
             "pts_time=1.423222|pos=564|flags=K__|\n", "pts_time=31.423222|pos=188000|flags=K_\n"]
    assert adskip.parse_black(lines) == [(30.0, 31.2)]
    assert adskip.parse_silence(lines) == [(30.0234, 30.836)]
    keys = adskip.parse_keyframes(lines)
    assert keys == [(0.0, 564), (30.0, 188000)], "times from the first key frame, as the filters count"
    assert adskip.byte_at(keys, 29.9) == 564 // 188 * 188 and adskip.byte_at(keys, 30) == 188000


@pytest.mark.skipif(not shutil.which("ffmpeg") or not shutil.which("ffprobe"), reason="needs ffmpeg")
async def test_a_recording_with_an_ad_break(app, tmp_path, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(tmp_path))
    f = tmp_path / "rec.ts"
    en = "+".join(f"between(t,{c},{c}.8)" for c in (30, 60, 75, 95, 125, 140, 225))
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=25:d=240",
                    "-f", "lavfi", "-i", "sine=f=440:d=240", "-vf", f"drawbox=c=black:t=fill:enable='{en}'",
                    "-af", f"volume=0:enable='{en}'", "-c:v", "libx264", "-preset", "ultrafast", "-g", "10",
                    "-c:a", "aac", "-f", "mpegts", str(f)], check=True)
    v, ch = data["viewer"]["id"], data["channels"][0]["id"]
    now = time.time()
    a = await stores["recordings"].create(v, ch, "Film", now - 9000, now - 600, "UTC")
    await stores["recordings"].update(a["id"], status="completed", local_path=str(f))
    gone = await stores["recordings"].create(v, ch, "Weg", now - 99000, now - 90000, "UTC")
    await stores["recordings"].update(gone["id"], status="completed", local_path=str(tmp_path / "gone.ts"))
    assert await adskip.run_once(stores["recordings"].path) == 1
    assert await adskip.run_once(stores["recordings"].path) == 0, "once per recording"
    c = db(stores)
    st = {r[0]: r[1] for r in c.execute("SELECT recording_id, status FROM recording_ads")}
    assert st == {a["id"]: "done", gone["id"]: "gone"}
    ads = adskip.load(c, [a["id"]])[a["id"]]
    c.close()
    assert len(ads) == 1
    ad = ads[0]
    assert 29.5 <= ad["start_s"] <= 31.5 and 139.5 <= ad["end_s"] <= 141.5, ad
    assert ad["end_byte"] % 188 == 0 and 0 < ad["start_byte"] < ad["end_byte"] < f.stat().st_size
    lib = (await (await client.get(f"{API}/library", headers=H(token))).json())["items"]
    assert [x["ads"] for x in lib if x["id"] == a["id"]] == [ads]
