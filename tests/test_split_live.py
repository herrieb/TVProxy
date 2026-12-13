"""The TV's split screen with srv01's live compositor (app/gst_compose.py, 13 Dec): one output for the whole session,
inputs swapped on their own, the URL stays, three sound tracks. The protocol and the lifecycle with a fake worker
(tests/fake_gst_worker.py); one short real GStreamer run (test pictures) that swaps screen 2 while the output goes on."""

import asyncio
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import pytest

from app import compose
from app import partner as partner_mod
from app import split as split_mod
from tests.test_app_api import API, H
from tests.test_partner import _connect, _db, _partner_channel, pair, provider  # noqa: F401 (fixtures)

pytestmark = pytest.mark.filterwarnings("ignore")
FAKE = Path(__file__).with_name("fake_gst_worker.py")
WORKER = Path(compose.__file__).with_name("gst_compose.py")


@pytest.fixture
def fake_gst(monkeypatch, tmp_path):
    """srv01's compose runs the fake worker; its commands land in the returned log file."""
    log = tmp_path / "gst.log"
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "gst")
    monkeypatch.setenv("TVPROXY_GST_PYTHON", sys.executable)
    monkeypatch.setenv("FAKE_GST_LOG", str(log))
    monkeypatch.setattr(compose, "GST_WORKER", FAKE)
    monkeypatch.setattr(compose, "RETRY_DELAY", 0.05)
    split_mod._ACTIVE.clear()
    split_mod._CHANNELS.clear()
    split_mod._LIVE.clear()
    monkeypatch.setitem(compose._GST, "until", 0.0)
    return log


def _cmds(log: Path) -> list[dict]:
    return [json.loads(x) for x in log.read_text().splitlines()] if log.exists() else []


async def _until(cond, timeout=5.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if cond():
            return True
        await asyncio.sleep(0.05)
    return cond()


# ---- the pieces ---------------------------------------------------------------------------------------------------

def test_mix_layout_and_what_changed():
    o = compose.clean_options({"audio": "1"})
    assert compose.mix_volumes(o) == [1.0, 0.0]
    assert compose.mix_volumes(compose.clean_options({"audio": "2"})) == [0.0, 1.0]
    assert compose.mix_volumes(compose.clean_options({"audio": "both", "sel": 1})) == [0.4, 1.0]
    # the TV switches the tracks itself: track 1 is then always both screens (the selected one loud)
    t = compose.clean_options({"audio": "1", "tracks": True})
    assert t["tracks"] is True and compose.mix_volumes(t) == [1.0, 0.4]
    lc = compose.layout_command(compose.clean_options({"layout": "pip-br", "backdrop": "clubs", "colors": ["#aa0000"]}))
    assert lc["op"] == "layout" and lc["small"] == [False, True] and lc["rects"][0]["width"] == 1920
    assert all(v % 2 == 0 for r in lc["rects"] for v in r.values()) and lc["colors"] == ["#aa0000"]
    # a URL input of the Pi: the signed link changes on every call; its key does not
    a1 = {"src": "http://pi/live/x.m3u8?lk=1", "key": "pi-ch:4", "live": True}
    a2 = {"src": "http://pi/live/x.m3u8?lk=2", "key": "pi-ch:4", "live": True}
    assert not compose.input_changed(a1, a2)
    assert compose.input_changed(a1, dict(a2, key="pi-ch:5"))
    assert not compose.input_changed(a1, dict(a2, seek=True))          # a live channel is never opened again
    r1 = {"src": "http://pi/rec?skip=0", "key": "pi-rec:7", "live": False}
    assert compose.input_changed(r1, dict(r1, src="http://pi/rec?skip=99", seek=True))   # a jump: opened again
    assert compose.input_changed(None, a2)
    assert not compose.input_changed({"src": "/r.ts", "offset": 10}, {"src": "/r.ts", "offset": 10.2})


async def test_a_change_in_place_keeps_the_url_and_the_other_screen(fake_gst, tmp_path):
    comp = compose.Composer(str(tmp_path / "out"))
    ins = [{"src": "http://pi/a?lk=1", "key": "pi-rec:1", "live": False, "offset": 0.0},
           {"src": "http://pi/b?lk=1", "key": "pi-ch:2", "live": True}]
    c = await comp.start("tv", ins, compose.clean_options({"layout": "side", "audio": "1"}))
    try:
        assert c.engine == "gst"
        assert await comp.wait_ready(c, timeout=5)
        assert await _until(lambda: c.states == ["playing", "playing"])
        first = _cmds(fake_gst)
        assert [x["op"] for x in first] == ["layout", "audio", "input", "input"]
        assert first[0]["rects"][0] == {"left": 0, "top": 270, "width": 960, "height": 540}
        assert first[1]["volumes"] == [1.0, 0.0] and first[2]["src"] == "http://pi/a?lk=1"
        n = len(first)
        # another channel on screen 2, a new layout and the sound of screen 2: the same compose, only input 2
        ins2 = [dict(ins[0], src="http://pi/a?lk=2"), {"src": "http://pi/c?lk=1", "key": "pi-ch:3", "live": True}]
        same = await comp.start("tv", ins2, compose.clean_options({"layout": "pip-br", "audio": "2"}), replace=c.id,
                                inplace=True)
        assert same is c and c.same and c.changed == [1]
        await c.wait_inputs(c.changed, timeout=3)
        assert await _until(lambda: len(_cmds(fake_gst)) >= n + 3)
        later = _cmds(fake_gst)[n:]
        assert [x["op"] for x in later] == ["layout", "audio", "input"]
        assert later[1]["volumes"] == [0.0, 1.0] and later[2]["slot"] == 1 and later[2]["src"] == "http://pi/c?lk=1"
        assert c.states == ["playing", "playing"] and c.runs == 1         # the output never restarted
        # a jump in the recording of screen 1 (seek), nothing else: only input 1
        n = len(_cmds(fake_gst))
        ins3 = [dict(ins2[0], seek=True), ins2[1]]
        await comp.start("tv", ins3, compose.clean_options({"layout": "pip-br", "audio": "2"}), replace=c.id,
                         inplace=True)
        assert c.changed == [0]
        assert await _until(lambda: len(_cmds(fake_gst)) > n)
        assert [x["op"] for x in _cmds(fake_gst)[n:]] == ["input"]
        # without inplace (an older TV): a new compose, as with ffmpeg
        new = await comp.start("tv", ins3, compose.clean_options({}), replace=c.id)
        assert new is not c and not new.same
        await comp.stop(new.id)
    finally:
        await comp.close()


async def test_a_screen_that_does_not_open_is_waited_for_not_fatal(fake_gst, tmp_path):
    comp = compose.Composer(str(tmp_path / "out"))
    ins = [{"src": "http://pi/a", "key": "a", "live": True}, {"src": "http://srv/broken", "key": "b", "live": True}]
    c = await comp.start("tv", ins, compose.clean_options({}))
    try:
        assert await comp.wait_ready(c, timeout=5)                       # the output plays (the backdrop + screen 1)
        await _until(lambda: c.states[0] == "playing")
        assert c.states[1] == "loading" and c.errors[1] == "Could not connect"
        pub = c.public("https://tv2")
        assert pub["live"] and pub["tracks"] == ["both", "1", "2"]
        assert pub["inputs"][1] == {"state": "loading", "error": "Could not connect"}
    finally:
        await comp.close()
    assert c.proc.returncode is not None and not c.dir.exists()


async def test_gpu_then_software_then_ffmpeg(fake_gst, tmp_path, monkeypatch):
    # no GPU in the worker: software, the same compose and URL
    monkeypatch.setenv("FAKE_GST_NOVA", "1")
    monkeypatch.setattr(compose, "vaapi_ok", lambda: True)
    comp = compose.Composer(str(tmp_path / "out"))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    try:
        assert await comp.wait_ready(c, timeout=5)
        assert c.mode == "software" and c.engine == "gst" and c.runs == 2
    finally:
        await comp.close()
    # GStreamer makes nothing at all: ffmpeg takes over in the same compose (fake ffmpeg)
    monkeypatch.setenv("FAKE_GST_NOTHING", "1")
    monkeypatch.setattr(compose, "FIRST_SEGMENT", 0.3)
    script = tmp_path / "ffmpeg"
    script.write_text("#!/bin/sh\nfor a; do last=$a; done\nd=$(dirname $last)\n"
                      "printf '\\107' > $d/s00000.ts; printf '\\107' > $d/s00001.ts\n"
                      "printf '#EXTM3U\\n#EXTINF:2,\\ns00000.ts\\n#EXTINF:2,\\ns00001.ts\\n' > $last\nsleep 5\n")
    script.chmod(0o755)
    monkeypatch.setenv("TVPROXY_FFMPEG", str(script))
    comp = compose.Composer(str(tmp_path / "out2"))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    try:
        assert await comp.wait_ready(c, timeout=8)
        assert c.engine == "ffmpeg"
        # an in-place change on an ffmpeg compose: a new one (new URL), as before
        new = await comp.start("tv", c.inputs, compose.clean_options({"layout": "big"}), replace=c.id, inplace=True)
        assert new is not c
    finally:
        await comp.close()


async def test_a_replacement_whose_screens_do_not_play_keeps_the_old_video(fake_gst, tmp_path):
    """A new video (not in place) that has only its backdrop is not ready: the old one stays (kept)."""
    comp = compose.Composer(str(tmp_path / "out"))
    good = [{"src": "http://pi/a", "key": "a", "live": True}, {"src": "http://pi/b", "key": "b", "live": True}]
    c = await comp.start("tv", good, compose.clean_options({}))
    try:
        assert await comp.wait_ready(c, timeout=5)
        bad = [{"src": "http://srv/broken1", "key": "x", "live": True}, {"src": "http://srv/broken2", "key": "y", "live": True}]
        new = await comp.start("tv", bad, compose.clean_options({}), replace=c.id)
        assert await _until(new.video_ready)                             # segments of the backdrop come at once
        assert not new.ready() and not await comp.wait_ready(new, timeout=1.0)
        assert await comp.settle(new, False) is c and comp.current is c and not c.stopped
    finally:
        await comp.close()


def test_a_later_worker_run_goes_on_with_the_numbers():
    first = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-TARGETDURATION:2\n" \
            "#EXTINF:2.0,\ns00000.ts\n#EXTINF:2.0,\ns00001.ts\n"
    out = compose.rewrite_playlist(first, 40, 1)
    assert "#EXT-X-MEDIA-SEQUENCE:40" in out and "#EXT-X-DISCONTINUITY-SEQUENCE:0" in out
    assert out.index("#EXT-X-DISCONTINUITY\n") < out.index("s00040.ts") < out.index("s00041.ts")
    later = first.replace("SEQUENCE:0", "SEQUENCE:5").replace("s00000", "s00005").replace("s00001", "s00006") \
        + "#EXT-X-ENDLIST\n"
    out = compose.rewrite_playlist(later, 40, 1)
    assert "#EXT-X-MEDIA-SEQUENCE:45" in out and "#EXT-X-DISCONTINUITY-SEQUENCE:1" in out
    assert "#EXT-X-DISCONTINUITY\n" not in out and "ENDLIST" not in out and "s00046.ts" in out


async def test_a_restarted_worker_does_not_restart_the_tvs_numbers(fake_gst, tmp_path, monkeypatch):
    """The worker dies (a restart): the TV's playlist goes on (media sequence up, a discontinuity), not from 0."""
    monkeypatch.setenv("FAKE_GST_EXIT_AFTER", "6")
    comp = compose.Composer(str(tmp_path / "out"))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    seen = []
    try:
        end = time.monotonic() + 8
        while time.monotonic() < end and c.runs < 3:
            data = c.playlist()
            if data:
                seen.append(data.decode())
            await asyncio.sleep(0.03)
        assert c.runs >= 3, c.tail
        seqs = [int(re.search(r"#EXT-X-MEDIA-SEQUENCE:(\d+)", t).group(1)) for t in seen]
        assert seqs == sorted(seqs) and seqs[-1] >= 6, seqs
        assert not any("ENDLIST" in t for t in seen)
        names = [n for t in seen for n in re.findall(r"s\d{5}\.ts", t)]
        firsts = [n for t in seen for n in re.findall(r"#EXT-X-DISCONTINUITY\n#EXTINF[^\n]*\n(s\d{5}\.ts)", t)]
        assert firsts and min(int(n[1:6]) for n in firsts) >= 6, firsts     # the second run starts after the first
        assert len(set(names)) == max(int(n[1:6]) for n in names) + 1 - min(int(n[1:6]) for n in names)
        last = re.findall(r"s\d{5}\.ts", seen[-1])[-1]
        assert c.segment_path(last).exists()
    finally:
        await comp.close()


async def test_falling_back_to_ffmpeg_fits_the_wait_and_gstreamer_rests(fake_gst, tmp_path, monkeypatch):
    monkeypatch.setenv("FAKE_GST_NOTHING", "1")
    monkeypatch.setattr(compose, "vaapi_ok", lambda: True)
    monkeypatch.setattr(compose, "FIRST_SEGMENT", 0.6)
    script = tmp_path / "ffmpeg"
    script.write_text("#!/bin/sh\nfor a; do last=$a; done\nd=$(dirname $last)\n"
                      "printf '\\107' > $d/s00000.ts; printf '\\107' > $d/s00001.ts\n"
                      "printf '#EXTM3U\\n#EXTINF:2,\\ns00000.ts\\n#EXTINF:2,\\ns00001.ts\\n' > $last\nsleep 5\n")
    script.chmod(0o755)
    monkeypatch.setenv("TVPROXY_FFMPEG", str(script))
    comp = compose.Composer(str(tmp_path / "out"))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    try:
        # GPU 0.6 s + software 0.6 s + ffmpeg: longer than the 1 s asked, but each fallback gets its time
        assert await comp.wait_ready(c, timeout=1.0)
        assert c.engine == "ffmpeg"
        assert compose.gst_ok() is False                       # GStreamer made nothing: not asked again for a while
    finally:
        await comp.close()


async def test_the_split_channels_make_way_only_for_an_in_place_change(pair, fake_gst, monkeypatch):
    """srv01 on ffmpeg (or no inplace): the old video holds its stream until the new one plays, so a swap of the
    one partner stream is refused, not started into a 403."""
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status(monkeypatch)
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "ffmpeg")
    npo, trt, aspor = _local(pi, "nl-npo-1"), _partner_channel(pi, "tr-trt-1"), _partner_channel(pi, "tr-a-spor")
    split_mod._LIVE.clear()
    for d in range(1, 20):                                     # whatever this TV's device id is
        split_mod._CHANNELS[d] = [trt["id"]]
        split_mod._LIVE[d] = False
    busy = [{"kind": "live", "channel_id": trt["id"], "viewers": 1, "mine": False, "source": "partner"}]
    await _status(monkeypatch, partner_free=0, uses=busy)
    body = {"a": {"channel": npo["id"]}, "b": {"channel": aspor["id"]}, "inplace": True}
    r = await pi["client"].post(f"{API}/split/update", json=body, headers=H(pi["token"]))
    assert r.status == 409 and (await r.json())["error"]["code"] == "STREAMS_BUSY"
    # a live compositor that changes in place: screen 2's channel closes first, so it may
    for d in range(1, 20):
        split_mod._LIVE[d] = True
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "gst")
    r = await pi["client"].post(f"{API}/split/update", json=dict(body, inplace=False), headers=H(pi["token"]))
    assert r.status == 409, "without inplace the old video holds the stream"
    r = await pi["client"].post(f"{API}/split/update", json=body, headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    await pi["client"].post(f"{API}/split/stop", json={}, headers=H(pi["token"]))



def test_auto_engine_asks_gstreamer_once(monkeypatch):
    calls = []

    def run(cmd, **kw):
        calls.append(cmd)
        return subprocess.CompletedProcess(cmd, 2)
    monkeypatch.setattr(compose.subprocess, "run", run)
    monkeypatch.setitem(compose._GST, "ok", None)
    assert compose.gst_ok() is False and compose.gst_ok() is False
    assert len(calls) == 1 and "--probe" in calls[0]
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "nonsense")
    assert compose.engine() == "auto"


# ---- the Pi's API: the same calls, an update without a new URL ---------------------------------------------------

async def _status(monkeypatch, partner_free=1, uses=()):
    async def data(request):
        return {"sources": [{"source": "local", "name": "", "reachable": True, "total": 1, "free": 1, "uses": []},
                            {"source": "partner", "name": "Turkey", "reachable": True, "total": 1,
                             "free": partner_free, "uses": list(uses)}]}
    from app import app_api
    monkeypatch.setattr(app_api, "streams_status_data", data)


def _local(pi, slug):
    db = _db(pi["db"])
    try:
        return dict(db.execute("SELECT * FROM channels WHERE slug=?", (slug,)).fetchone())
    finally:
        db.close()


async def test_the_tv_changes_a_screen_without_a_new_video(pair, fake_gst, monkeypatch):
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status(monkeypatch)
    npo, trt, aspor = _local(pi, "nl-npo-1"), _partner_channel(pi, "tr-trt-1"), _partner_channel(pi, "tr-a-spor")
    body = {"a": {"channel": npo["id"]}, "b": {"channel": trt["id"]}, "layout": "side", "audio": "1", "tracks": True}
    r = await pi["client"].post(f"{API}/split/start", json=body, headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    out = await r.json()
    assert out["live"] is True and out["tracks"] == ["both", "1", "2"] and out["same"] is False
    first = _cmds(fake_gst)
    assert first[2]["src"].startswith(str(pi["client"].make_url("")).rstrip("/") + "/live/nl-npo-1.m3u8?lk=")
    assert "/live/tr-trt-1.m3u8?lk=" in first[3]["src"]
    assert first[1]["volumes"] == [1.0, 0.4]               # tracks: the mix is both screens
    n = len(first)
    # srv01's one stream is taken by its own screen 2: swapping it for another Turkish channel is allowed
    await _status(monkeypatch, partner_free=0, uses=[{"kind": "live", "channel_id": trt["id"], "viewers": 1,
                                                       "mine": False, "source": "partner"}])
    r2 = await pi["client"].post(f"{API}/split/update", json=dict(body, b={"channel": aspor["id"]}, layout="pip-tl",
                                                                  inplace=True, id=out["id"]),
                                 headers=H(pi["token"]))
    assert r2.status == 200, await r2.text()
    out2 = await r2.json()
    assert out2["same"] is True and out2["url"] == out["url"] and out2["id"] == out["id"] and out2["changed"] == [1]
    assert out2["inputs"][1]["state"] == "playing"
    assert await _until(lambda: len(_cmds(fake_gst)) >= n + 2)
    later = _cmds(fake_gst)[n:]
    assert [x["op"] for x in later] == ["layout", "input"] and "/live/tr-a-spor.m3u8?lk=" in later[1]["src"]
    # a jump in screen 1 = seek: a live channel that stays the same is not opened again; a new one is
    await _status(monkeypatch, partner_free=0, uses=[{"kind": "live", "channel_id": aspor["id"], "viewers": 1,
                                                       "mine": False, "source": "partner"}])
    n = len(_cmds(fake_gst))
    r3 = await pi["client"].post(f"{API}/split/update",
                                 json=dict(body, a={"channel": _local(pi, "nl-espn-1")["id"], "seek": True},
                                           b={"channel": aspor["id"]},
                                           layout="pip-tl", inplace=True), headers=H(pi["token"]))
    out3 = await r3.json()
    assert out3["same"] and out3["changed"] == [0]
    assert await _until(lambda: len(_cmds(fake_gst)) > n) and [x["slot"] for x in _cmds(fake_gst)[n:]] == [0]
    # the old way still works (an older TV): a new video
    # (the same channels: they are open already, no stream needs to make way)
    r4 = await pi["client"].post(f"{API}/split/update",
                                 json=dict(body, a={"channel": _local(pi, "nl-espn-1")["id"]},
                                           b={"channel": aspor["id"]}, layout="big"), headers=H(pi["token"]))
    out4 = await r4.json()
    assert out4["same"] is False and out4["url"] != out["url"]
    stop = await pi["client"].post(f"{API}/split/stop", json={}, headers=H(pi["token"]))
    assert (await stop.json())["stopped"] is True and not split_mod._CHANNELS


async def test_without_the_partners_free_stream_a_new_split_is_refused(pair, fake_gst, monkeypatch):
    """The channels of a running split make way only for that TV's own update, not for a new start."""
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    trt = _partner_channel(pi, "tr-trt-1")
    await _status(monkeypatch, partner_free=0, uses=[{"kind": "live", "channel_id": trt["id"], "viewers": 1,
                                                       "mine": False, "source": "partner"}])
    split_mod._CHANNELS.update({dev: [trt["id"]] for dev in range(1, 20)})       # whatever this TV's device id is
    body = {"a": {"channel": _local(pi, "nl-npo-1")["id"]}, "b": {"channel": _partner_channel(pi, "tr-a-spor")["id"]}}
    r = await pi["client"].post(f"{API}/split/start", json=body, headers=H(pi["token"]))
    assert r.status == 409 and (await r.json())["error"]["code"] == "STREAMS_BUSY"


# ---- a real GStreamer run --------------------------------------------------------------------------------------

def _have_gst() -> bool:
    try:
        r = subprocess.run([compose.gst_python(), str(WORKER), "--probe", "--mode", "software"], capture_output=True,
                           timeout=30)
        return r.returncode == 0
    except (OSError, subprocess.SubprocessError):
        return False


@pytest.mark.skipif(not _have_gst(), reason="no GStreamer / PyGObject")
def test_real_gstreamer_swaps_screen_two_while_the_output_goes_on(tmp_path):
    """Test pictures, software: swap screen 2 and change the layout; the playlist keeps growing without a gap and
    every segment has the picture and three sound tracks."""
    out = tmp_path / "hls"
    out.mkdir()
    p = subprocess.Popen([compose.gst_python(), "-u", str(WORKER), "--out", str(out), "--mode", "software"],
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                         env=compose.gst_env())
    events = []

    def send(**msg):
        p.stdin.write(json.dumps(msg) + "\n")
        p.stdin.flush()

    def segs():
        try:
            text = (out / "index.m3u8").read_text()
        except OSError:
            return []
        return [int(x) for x in re.findall(r"s(\d{5})\.ts", text)]

    import threading
    threading.Thread(target=lambda: events.extend(json.loads(x) for x in p.stdout), daemon=True).start()
    try:
        send(op="input", slot=0, req=1, src="test:smpte:440", live=True)
        send(op="input", slot=1, req=2, src="test:ball:880", live=True)
        end = time.monotonic() + 30
        while time.monotonic() < end and len(segs()) < 2:
            time.sleep(0.1)
        before = segs()
        assert len(before) >= 2, p.stderr.read() if p.poll() is not None else "no segments"
        send(op="input", slot=1, req=3, src="test:snow:660", live=True)
        send(op="layout", rects=[{"left": 0, "top": 0, "width": 1920, "height": 1080},
                                 {"left": 1350, "top": 744, "width": 538, "height": 302}], small=[False, True],
             backdrop="blur", colors=[], sel=0)
        send(op="audio", volumes=[0.0, 1.0])
        end = time.monotonic() + 30
        while time.monotonic() < end and (not segs() or max(segs()) < max(before) + 3):
            time.sleep(0.1)
        after = segs()
        assert max(after) >= max(before) + 3, f"the output stopped after the swap: {before} {after} {events}"
        assert after == list(range(after[0], after[-1] + 1)), f"a gap in the segments: {after}"
        swapped = [e for e in events if e.get("ev") == "input" and e.get("slot") == 1 and e.get("req") == 3]
        assert swapped and swapped[-1]["state"] == "playing", events
        assert not [e for e in events if e.get("ev") == "fatal"]
        if shutil.which("ffprobe"):
            last = out / f"s{after[-2]:05d}.ts"
            probe = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height:"
                                    "stream_tags=language", "-of", "json", str(last)],
                                   capture_output=True, text=True).stdout
            streams = json.loads(probe)["streams"]
            assert [s["codec_name"] for s in streams] == ["h264", "aac", "aac", "aac"]
            assert streams[0]["width"] == 1920 and streams[0]["height"] == 1080
            assert [s.get("tags", {}).get("language") for s in streams[1:]] == ["mul", "qaa", "mis"]
        send(op="stop")
        assert p.wait(timeout=10) == 0
    finally:
        if p.poll() is None:
            p.kill()


def _worker(out: Path):
    """A real worker (software); returns (process, events, send)."""
    import threading
    p = subprocess.Popen([compose.gst_python(), "-u", str(WORKER), "--out", str(out), "--mode", "software"],
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                         env=compose.gst_env())
    events: list[dict] = []
    threading.Thread(target=lambda: events.extend(json.loads(x) for x in p.stdout), daemon=True).start()

    def send(**msg):
        p.stdin.write(json.dumps(msg) + "\n")
        p.stdin.flush()
    return p, events, send


def _wait_for(events, cond, timeout=30.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        hit = [e for e in list(events) if cond(e)]
        if hit:
            return hit[-1]
        time.sleep(0.1)
    return None


@pytest.mark.skipif(not _have_gst(), reason="no GStreamer / PyGObject")
def test_real_gstreamer_backdrop_is_there_from_the_start(tmp_path):
    """The default backdrop (theme) is pushed once the output runs, not into the stopped appsrc while it is built."""
    out = tmp_path / "hls"
    out.mkdir()
    p, events, send = _worker(out)
    try:
        assert _wait_for(events, lambda e: e.get("ev") == "started"), events
        send(op="layout", rects=[{"left": 0, "top": 270, "width": 960, "height": 540},
                                 {"left": 960, "top": 270, "width": 960, "height": 540}], small=[False, False],
             backdrop="theme", colors=[], sel=0)
        send(op="status")
        st = _wait_for(events, lambda e: e.get("ev") == "status")
        assert st and st["backdrop_ok"] is True, events
        if shutil.which("ffmpeg"):                      # and it is in the picture (the theme: not black)
            end = time.monotonic() + 30
            while time.monotonic() < end and not (out / "s00002.ts").exists():
                time.sleep(0.2)
            raw = subprocess.run(["ffmpeg", "-v", "error", "-i", str(out / "s00001.ts"), "-frames:v", "1", "-vf",
                                  "scale=4:4", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True).stdout
            assert len(raw) == 48 and max(raw) > 60, list(raw)
        send(op="stop")
        assert p.wait(timeout=10) == 0
    finally:
        if p.poll() is None:
            p.kill()


@pytest.mark.skipif(not _have_gst(), reason="no GStreamer / PyGObject")
def test_real_gstreamer_recording_starts_at_its_position(tmp_path):
    """A recording with an offset: the seek waits until its pictures flow, and the first one shown is there."""
    rec = tmp_path / "rec.ts"
    make = ("import sys, gi; gi.require_version('Gst', '1.0'); from gi.repository import Gst; Gst.init(None); "
            "p = Gst.parse_launch('videotestsrc num-buffers=375 ! video/x-raw,width=640,height=360,framerate=25/1 ! "
            "x264enc key-int-max=25 speed-preset=1 ! h264parse ! mpegtsmux ! filesink location=' + sys.argv[1]); "
            "p.set_state(Gst.State.PLAYING); "
            "m = p.get_bus().timed_pop_filtered(60 * Gst.SECOND, Gst.MessageType.EOS | Gst.MessageType.ERROR); "
            "p.set_state(Gst.State.NULL); sys.exit(0 if m and m.type == Gst.MessageType.EOS else 1)")
    assert subprocess.run([compose.gst_python(), "-c", make, str(rec)], env=compose.gst_env(),
                          timeout=90).returncode == 0
    out = tmp_path / "hls"
    out.mkdir()
    p, events, send = _worker(out)
    try:
        send(op="input", slot=0, req=1, src=str(rec), live=False, offset=10)
        ev = _wait_for(events, lambda e: e.get("ev") == "input" and e.get("slot") == 0 and e.get("state") == "playing")
        assert ev, events
        assert ev["pos"] >= 5.0, ev                     # not from the start (0 s): near 10 s (a key frame)
        send(op="stop")
        assert p.wait(timeout=10) == 0
    finally:
        if p.poll() is None:
            p.kill()
