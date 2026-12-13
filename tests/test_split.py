"""The TV's split screen as one video: app/split.py (the Pi asks) and app/compose.py (srv01 combines).
Two real app instances (tests/test_partner.py); ffmpeg is faked, except one short real run with small files."""

import asyncio
import os
import shutil
import subprocess
import time
from pathlib import Path

import pytest

from app import compose
from app import main as main_mod
from app import partner as partner_mod
from app import split as split_mod
from tests.test_app_api import API, H
from tests.test_partner import _connect, _db, _partner_channel, pair, provider  # noqa: F401 (fixtures)

pytestmark = pytest.mark.filterwarnings("ignore")


# ---- the picture: the same rectangles as the TV's Logic.splitRects ----------------------------------------------

def test_rects_are_the_tvs():
    side = compose.split_rects("side", 0)
    assert side == [{"left": 0, "top": 270, "width": 960, "height": 540}, {"left": 960, "top": 270, "width": 960, "height": 540}]
    pip = compose.split_rects("pip-br", 0)
    assert pip[0] == {"left": 0, "top": 0, "width": 1920, "height": 1080}
    assert pip[1] == {"left": 1920 - 538 - 32, "top": 1080 - 303 - 32, "width": 538, "height": 303}
    # big = 1: screen 2 is the big one
    assert compose.split_rects("pip-tl", 1)[1]["width"] == 1920 and compose.split_rects("pip-tl", 1)[0]["left"] == 32
    stack = compose.split_rects("stack", 0)
    assert stack[0]["top"] == 0 and stack[1]["top"] == 540 and stack[0]["width"] == 960
    big = compose.split_rects("big", 0)
    assert big[0]["width"] == 1344 and big[1]["left"] > 1344
    assert compose.is_small("pip-br", 0, 1) and not compose.is_small("side", 0, 1)


def test_options_are_cleaned():
    o = compose.clean_options({"layout": "nope", "backdrop": "x", "audio": "loud", "colors": ["#zz0000", "00ff00", 3]})
    assert o == {"layout": "side", "big": 0, "backdrop": "theme", "audio": "1", "sel": 0, "colors": ["#00ff00"]}
    assert compose.clean_options({"audio": "2"})["sel"] == 1
    assert compose.clean_options({"audio": "b"})["audio"] == "2"
    assert compose.clean_options({"audio": "both", "sel": 1, "big": 1})["big"] == 1


def _graph(cmd):
    return cmd[cmd.index("-filter_complex") + 1]


def test_command_vaapi_and_software(tmp_path):
    ins = [{"src": "http://127.0.0.1:1/live/a.m3u8?lk=SECRET", "live": True},
           {"src": "/rec/b.ts", "live": False, "offset": 90}]
    opts = compose.clean_options({"layout": "pip-br", "backdrop": "blur", "audio": "both", "sel": 1})
    hw = compose.build_command(ins, opts, "vaapi", str(tmp_path))
    g = _graph(hw)
    assert "h264_vaapi" in hw and "scale_vaapi=w=1920:h=1080" in g and "scale_vaapi=w=538:h=302" in g
    assert "fps=50" in g and "boxblur" in g and "[v1]split" in g          # the blurred picture of the loud screen
    assert "weights=0.4 1" in g                                            # screen 2 loud, screen 1 at 40 %
    # the small one is drawn last (on top)
    assert g.index("[v0]overlay") < g.index("[v1]overlay")
    # the recording is read at its own speed from second 90; the live HLS input is not
    i = hw.index("/rec/b.ts")
    assert hw[i - 3:i - 1] == ["-ss", "90.0"] and "-re" in hw[i - 6:i]
    assert hw[-1].endswith("index.m3u8") and "omit_endlist" in " ".join(hw)
    sw = compose.build_command(ins, compose.clean_options({"audio": "2"}), "software", str(tmp_path))
    assert "libx264" in sw and "h264_vaapi" not in sw and "fps=25" in _graph(sw) and "-hwaccel" not in sw
    assert "[1:a:0]asetpts" in _graph(sw) and "[0:a:0]" not in _graph(sw)
    # a source without sound: silence in its place
    quiet = compose.build_command(ins, compose.clean_options({"audio": "1"}), "software", str(tmp_path), silent=(0,))
    assert "anullsrc" in " ".join(quiet) and "[2:a:0]asetpts" in _graph(quiet)


def test_backdrops():
    for kind, want in (("black", "color=c=black"), ("theme", "gradients="), ("clubs", "c0=0xaa0000"),
                       ("score", "c0=0x0b1020")):
        g = _graph(compose.build_command([{"src": "a", "live": True}, {"src": "b", "live": True}],
                                         compose.clean_options({"backdrop": kind, "colors": ["#aa0000", "#0000bb"]}),
                                         "software", "/tmp/x"))
        assert want in g, kind


def test_mask_hides_tokens():
    text = "Input #0, hls, from 'http://127.0.0.1:8082/live/x.m3u8?lk=7.123.x.abcdef': http://u:p@h/USER/PASS/1"
    out = compose.mask(text)
    assert "abcdef" not in out and "PASS" not in out and "http://127.0.0.1:8082/…" in out


# ---- the Pi's check: the same rules as /streams/status ---------------------------------------------------------

def _st(local_free=1, local_uses=(), partner=None):
    src = [{"source": "local", "name": "", "reachable": True, "total": 1, "free": local_free, "uses": list(local_uses)}]
    if partner is not None:
        src.append(partner)
    return {"sources": src}


def test_check_streams():
    busy = {"kind": "recording", "channel_id": 5, "channel": "ESPN 1", "mine": False, "viewers": 1}
    mine = {"kind": "live", "channel_id": 6, "channel": "NPO 1", "mine": True, "viewers": 1}
    tr_free = {"source": "partner", "name": "Turkey", "reachable": True, "total": 1, "free": 1, "uses": []}
    assert split_mod.check_streams(_st(1), [("local", 7)]) is None
    assert split_mod.check_streams(_st(0, [busy]), [("local", 5)]) is None, "the same channel: shared"
    code, msg = split_mod.check_streams(_st(0, [busy]), [("local", 7)])
    assert code == "STREAMS_BUSY" and "ESPN 1 (recording)" in msg and msg.startswith("Netherlands")
    assert split_mod.check_streams(_st(0, [mine]), [("local", 7)]) is None, "the TV's own channel makes way"
    other = dict(mine, mine=False)
    assert split_mod.check_streams(_st(0, [other]), [("local", 7)], playing=[6]) is None
    code, msg = split_mod.check_streams(_st(1), [("local", 7), ("local", 8)])
    assert code == "STREAMS_BUSY" and "need 2 streams" in msg
    assert split_mod.check_streams(_st(1, partner=tr_free), [("local", 7), ("partner", 20)]) is None
    down = dict(tr_free, reachable=False)
    assert split_mod.check_streams(_st(1, partner=down), [("partner", 20)])[0] == "SPLIT_NEEDS_PARTNER"
    assert split_mod.check_streams(_st(1), [("partner", 20)])[0] == "SPLIT_NEEDS_PARTNER"
    tr_busy = dict(tr_free, free=0, uses=[{"kind": "live", "channel_id": 21, "channel": "TRT 1", "viewers": 1}])
    assert split_mod.check_streams(_st(1, partner=tr_busy), [("partner", 20)])[1].startswith("Turkey: the stream")
    assert split_mod.check_streams(_st(1, partner=tr_busy), [("partner", 21)]) is None


def test_skip_byte():
    assert split_mod.skip_byte(0, 100, 10 ** 6) == 0
    assert split_mod.skip_byte(50, 100, 188 * 10000) == 188 * 5000
    assert split_mod.skip_byte(500, 100, 188 * 10000) == 188 * 9000          # not the last 1000 packets


# ---- the two servers -------------------------------------------------------------------------------------------

@pytest.fixture
def fake_ffmpeg(monkeypatch):
    """No ffmpeg: a 'run' writes a playlist with two segments and remembers the command."""
    runs = []

    async def supervise(self, c):
        c.mode = "vaapi"
        runs.append({"inputs": c.inputs, "opts": c.opts, "cmd": compose.build_command(c.inputs, c.opts, "vaapi", str(c.dir))})
        (c.dir / "s00000.ts").write_bytes(b"\x47" * 188)
        (c.dir / "s00001.ts").write_bytes(b"\x47" * 376)
        (c.dir / "index.m3u8").write_text("#EXTM3U\n#EXTINF:2.0,\ns00000.ts\n#EXTINF:2.0,\ns00001.ts\n")
        while not c.stopped:
            await asyncio.sleep(0.05)

    monkeypatch.setattr(compose.Composer, "_supervise", supervise)
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "ffmpeg")      # the ffmpeg way (tests/test_split_live.py: GStreamer)
    split_mod._ACTIVE.clear()
    return runs


def _local(pi, slug):
    db = _db(pi["db"])
    try:
        return dict(db.execute("SELECT * FROM channels WHERE slug=?", (slug,)).fetchone())
    finally:
        db.close()


async def _status_free(monkeypatch, free=1):
    async def data(request):
        return {"sources": [{"source": "local", "name": "", "reachable": True, "total": 1, "free": free, "uses": []},
                            {"source": "partner", "name": "Turkey", "reachable": True, "total": 1, "free": 1, "uses": []}]}
    from app import app_api
    monkeypatch.setattr(app_api, "streams_status_data", data)


async def test_without_a_partner_the_tv_hears_why(pair, fake_ffmpeg):
    pi, _ = pair
    npo = _local(pi, "nl-npo-1")
    r = await pi["client"].post(f"{API}/split/start", json={"a": {"channel": npo["id"]}, "b": {"channel": npo["id"]}},
                                headers=H(pi["token"]))
    assert r.status == 503 and (await r.json())["error"]["code"] == "SPLIT_NEEDS_PARTNER"


async def test_a_dutch_and_a_turkish_channel_become_one_video(pair, fake_ffmpeg, monkeypatch):
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status_free(monkeypatch)
    npo, trt = _local(pi, "nl-npo-1"), _partner_channel(pi, "tr-trt-1")
    body = {"a": {"channel": npo["id"]}, "b": {"channel": trt["id"]}, "layout": "pip-br", "backdrop": "blur",
            "audio": "both", "sel": 0}
    r = await pi["client"].post(f"{API}/split/start", json=body, headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    out = await r.json()
    srv_base = str(srv["client"].make_url("")).rstrip("/")
    assert out["url"].startswith(f"{srv_base}/api/app/v1/compose/") and out["url"].endswith("/index.m3u8")
    assert out["server"] == "Turkey" and out["ready"] and out["layout"] == "pip-br"
    run = fake_ffmpeg[-1]
    a, b = run["inputs"]
    # the Dutch channel: a signed live link on the Pi (no viewer token in it), srv01 pulls it
    pi_base = str(pi["client"].make_url("")).rstrip("/")
    assert a["live"] and a["src"].startswith(f"{pi_base}/live/nl-npo-1.m3u8?lk=")
    assert pi["viewer"]["token"] not in a["src"] and pi["token"] not in a["src"]
    lk = a["src"].split("lk=")[1].replace("%2F", "/")
    assert main_mod.check_live_token(pi["db"], lk) == (pi["viewer"]["id"], "nl-npo-1")
    # the Turkish channel: srv01's own, over its loopback with its own live link
    assert b["live"] and "/live/tr-trt-1.m3u8?lk=" in b["src"] and b["src"].startswith("http://127.0.0.1:")
    assert b["hls"] is True and a["hls"] is False           # provider B: HLS (its segments are /proxy URLs)
    hls_args = run["cmd"][run["cmd"].index(b["src"]) - 7:run["cmd"].index(b["src"])]
    assert hls_args[:3] == ["-f", "hls", "-allowed_extensions"]
    assert run["opts"]["layout"] == "pip-br" and run["opts"]["audio"] == "both"
    # the TV plays it without a header; CORS for webOS
    path = out["url"][len(srv_base):]
    got = await srv["client"].get(path)
    assert got.status == 200 and "mpegurl" in got.headers["Content-Type"]
    assert got.headers.get("Access-Control-Allow-Origin") == "*"
    seg = await srv["client"].get(path.replace("index.m3u8", "s00001.ts"))
    assert seg.status == 200 and len(await seg.read()) == 376
    assert (await srv["client"].get(path.replace("index.m3u8", "s0001.ts"))).status in (401, 404)
    assert (await srv["client"].get(path.replace("index.m3u8", "s00009.ts"))).status == 404
    # srv01's status says what runs
    st = await (await srv["client"].get(f"{API}/compose/status", headers=H(srv["token"]))).json()
    assert st["active"] and st["layout"] == "pip-br"
    # an update: a new video (a new URL). The old one keeps answering until the TV has the new one.
    r2 = await pi["client"].post(f"{API}/split/update", json=dict(body, layout="side", audio="2"), headers=H(pi["token"]))
    assert r2.status == 200
    out2 = await r2.json()
    assert out2["url"] != out["url"] and fake_ffmpeg[-1]["opts"]["audio"] == "2"
    assert (await srv["client"].get(path)).status == 200, "the old URL still plays until the TV changes over"
    # stop
    r3 = await pi["client"].post(f"{API}/split/stop", json={}, headers=H(pi["token"]))
    assert (await r3.json())["stopped"] is True
    assert (await srv["client"].get(out2["url"][len(srv_base):])).status == 404
    assert (await srv["client"].get(path)).status == 404


async def test_one_at_a_time_on_srv01(pair, fake_ffmpeg, monkeypatch):
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status_free(monkeypatch)
    # srv01's owner combines two of srv01's own channels first
    ids = [c["id"] for c in await srv["stores"]["channels"].list_all()]
    r = await srv["client"].post(f"{API}/compose/start", json={"inputs": [{"channel": ids[0]}, {"channel": ids[1]}]},
                                 headers=H(srv["token"]))
    assert r.status == 200, await r.text()
    trt = _partner_channel(pi, "tr-trt-1")
    r = await pi["client"].post(f"{API}/split/start", json={"a": {"channel": trt["id"]}, "b": {"channel": trt["id"]}},
                                headers=H(pi["token"]))
    assert r.status == 409
    err = (await r.json())["error"]
    assert err["code"] == "COMPOSE_BUSY" and err["message"].startswith("Turkey: ") and "Only one at a time" in err["message"]
    assert (await srv["client"].post(f"{API}/compose/stop", json={}, headers=H(srv["token"]))).status == 200


async def test_an_update_keeps_the_old_video_until_the_new_one_plays(pair, fake_ffmpeg, monkeypatch):
    """The TV's video must not go black while a change (the layout, the sound) is being made: the old combined video
    keeps answering its URL until the new one has pictures (12 Dec: the old one was stopped at once, so the TV got a
    404 and fell back to one channel)."""
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status_free(monkeypatch)
    npo, trt = _local(pi, "nl-npo-1"), _partner_channel(pi, "tr-trt-1")
    body = {"a": {"channel": npo["id"]}, "b": {"channel": trt["id"]}, "layout": "side", "audio": "1"}
    r = await pi["client"].post(f"{API}/split/start", json=body, headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    out = await r.json()
    srv_base = str(srv["client"].make_url("")).rstrip("/")
    old_path = out["url"][len(srv_base):]

    # the new video is not ready yet: the old one still answers
    real_wait = compose.Composer.wait_ready

    async def not_ready(self, c, timeout=compose.READY_WAIT):
        await asyncio.sleep(0.05)
        return False
    monkeypatch.setattr(compose.Composer, "wait_ready", not_ready)
    r2 = await pi["client"].post(f"{API}/split/update", json=dict(body, layout="big", audio="2"), headers=H(pi["token"]))
    assert r2.status == 200
    out2 = await r2.json()
    assert out2["kept"] is True and out2["url"] == out["url"], "the old video stays"
    assert (await srv["client"].get(old_path)).status == 200, "the old URL still plays"

    # the new video works: it takes over
    monkeypatch.setattr(compose.Composer, "wait_ready", real_wait)
    r3 = await pi["client"].post(f"{API}/split/update", json=dict(body, layout="big", audio="2"), headers=H(pi["token"]))
    assert r3.status == 200
    out3 = await r3.json()
    assert out3.get("kept") is not True and out3["url"] != out["url"], "a new video"
    assert fake_ffmpeg[-1]["opts"]["layout"] == "big" and fake_ffmpeg[-1]["opts"]["audio"] == "2"


async def test_a_new_video_that_fails_keeps_the_old_one(pair, fake_ffmpeg, monkeypatch):
    """When the new video does not come, the one that plays now keeps playing (the TV keeps its picture)."""
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    await _status_free(monkeypatch)
    npo, trt = _local(pi, "nl-npo-1"), _partner_channel(pi, "tr-trt-1")
    body = {"a": {"channel": npo["id"]}, "b": {"channel": trt["id"]}, "layout": "side", "audio": "1"}
    r = await pi["client"].post(f"{API}/split/start", json=body, headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    out = await r.json()
    srv_base = str(srv["client"].make_url("")).rstrip("/")
    old_path = out["url"][len(srv_base):]

    # the new ffmpeg makes nothing: the old video stays
    async def broken(self, c):
        c.mode = "vaapi"
        c.error = "ffmpeg made nothing"
        while not c.stopped:
            await asyncio.sleep(0.05)
    monkeypatch.setattr(compose.Composer, "_supervise", broken)
    r2 = await pi["client"].post(f"{API}/split/update", json=dict(body, layout="big"), headers=H(pi["token"]))
    assert r2.status == 200
    out2 = await r2.json()
    assert out2["kept"] is True and out2["url"] == out["url"]
    assert out2["failed"], "why it did not work"
    assert (await srv["client"].get(old_path)).status == 200, "the old URL still plays"
    # the Pi keeps the id of the compose that plays
    st = await (await srv["client"].get(f"{API}/compose/status", headers=H(srv["token"]))).json()
    assert st["active"] and st["id"] == out["id"]


async def test_busy_streams_and_a_partner_that_is_down(pair, fake_ffmpeg, monkeypatch):
    pi, srv = pair
    await _connect(pi, srv)
    await partner_mod.sync_once(pi["db"], force=True)
    npo, espn = _local(pi, "nl-npo-1"), _local(pi, "nl-espn-1")
    await _status_free(monkeypatch, free=1)
    r = await pi["client"].post(f"{API}/split/start", json={"a": {"channel": npo["id"]}, "b": {"channel": espn["id"]}},
                                headers=H(pi["token"]))
    assert r.status == 409 and (await r.json())["error"]["code"] == "STREAMS_BUSY"
    assert not fake_ffmpeg

    async def down(self, *a, **k):
        raise partner_mod.PartnerDown("ClientConnectorError")
    monkeypatch.setattr(partner_mod.Partner, "call", down)
    r = await pi["client"].post(f"{API}/split/start", json={"a": {"channel": npo["id"]}, "b": {"channel": npo["id"]}},
                                headers=H(pi["token"]))
    err = (await r.json())["error"]
    assert r.status == 503 and err["code"] == "SPLIT_NEEDS_PARTNER" and "Turkey is not reachable" in err["message"]


async def test_recordings_need_no_stream_and_keep_their_place(pair, fake_ffmpeg, monkeypatch):
    pi, srv = pair
    await _connect(pi, srv)
    rec_dir = Path(main_mod.os.environ["TVPROXY_RECORDING_DIR"])
    now = time.time()
    # a finished recording on the Pi
    pi_file = rec_dir / "pi-match.ts"
    pi_file.write_bytes(bytes([0x47]) * 188 * 20000)
    rid = await pi["stores"]["recordings"].create(pi["viewer"]["id"], _local(pi, "nl-espn-1")["id"], "PSV - Ajax",
                                                   now - 7200, now - 3600, "UTC")
    rid = rid["id"] if isinstance(rid, dict) else rid
    db = _db(pi["db"])
    db.execute("UPDATE recordings SET status='completed', local_path=? WHERE id=?", (str(pi_file), rid))
    db.commit()
    db.close()
    # a finished recording on srv01, mirrored on the Pi
    srv_file = rec_dir / "srv-match.ts"
    srv_file.write_bytes(bytes([0x47]) * 188 * 100)
    sid = await srv["stores"]["recordings"].create(srv["viewer"]["id"], 1, "GS - FB", now - 7200, now - 3600, "UTC")
    sid = sid["id"] if isinstance(sid, dict) else sid
    db = _db(srv["db"])
    db.execute("UPDATE recordings SET status='completed', local_path=? WHERE id=?", (str(srv_file), sid))
    db.commit()
    db.close()
    await partner_mod.sync_once(pi["db"], force=True)
    mirror = await pi["stores"]["recordings"].create(pi["viewer"]["id"], _partner_channel(pi, "tr-trt-1")["id"],
                                                     "GS - FB", now - 7200, now - 3600, "UTC")
    mirror = mirror["id"] if isinstance(mirror, dict) else mirror
    partner_mod._save_link(pi["db"], mirror, sid)

    async def no_status(request):
        raise AssertionError("recordings need no stream check")
    from app import app_api
    monkeypatch.setattr(app_api, "streams_status_data", no_status)
    r = await pi["client"].post(f"{API}/split/start", json={"a": {"recording": rid, "offset": 1800},
                                                            "b": {"recording": mirror, "offset": 600}},
                                headers=H(pi["token"]))
    assert r.status == 200, await r.text()
    a, b = fake_ffmpeg[-1]["inputs"]
    pi_base = str(pi["client"].make_url("")).rstrip("/")
    # the Pi's recording: a signed link that starts at the right byte (half of 3600 s), read at its own pace
    assert a["src"].startswith(f"{pi_base}/api/app/v1/recordings/{rid}/file?skip={188 * 10000}&dev=")
    assert not a["live"] and a["offset"] == 0
    got = await pi["client"].get(a["src"][len(pi_base):])
    assert got.status == 200 and len(await got.read()) == 188 * 10000
    assert a["key"] == f"pi-rec:{rid}" and not a["seek"]
    # srv01's recording: its own file, from second 600 (ffmpeg); GStreamer reads it over srv01's own signed file
    # link (from the byte of second 600; this file is too small for a jump, so from the second)
    assert {k: b[k] for k in ("src", "live", "offset", "key")} == {"src": str(srv_file), "live": False,
                                                                    "offset": 600.0, "key": f"rec:{sid}"}
    assert "/api/app/v1/recordings/" in b["alt"]["src"] and "sig=" in b["alt"]["src"] and b["alt"]["offset"] == 600.0
    await pi["client"].post(f"{API}/split/stop", json={}, headers=H(pi["token"]))


async def test_nobody_watching_stops_it(tmp_path, monkeypatch):
    monkeypatch.setattr(compose, "IDLE_CHECK", 0.05)
    monkeypatch.setattr(compose, "FIRST_FETCH", 0.3)
    monkeypatch.setattr(compose, "IDLE_STOP", 0.3)

    async def supervise(self, c):
        while not c.stopped:
            await asyncio.sleep(0.05)
    monkeypatch.setattr(compose.Composer, "_supervise", supervise)
    comp = compose.Composer(str(tmp_path))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    assert comp.by_token(c.token) is c and c.dir.is_dir()
    with pytest.raises(compose.ComposeError) as exc:
        await comp.start("other tv", [], compose.clean_options({}))
    assert exc.value.code == "COMPOSE_BUSY"
    await asyncio.sleep(0.6)
    assert c.stopped and comp.by_token(c.token) is None and not c.dir.exists()
    await comp.close()


async def test_stopping_a_replaced_compose_does_not_crash(tmp_path, monkeypatch):
    """The idle loop takes a replaced compose off the retired list; stopping it at the same time must not raise
    (12 Dec: ValueError: list.remove(x): x not in list, the TV's /split/stop got a 500)."""
    async def supervise(self, c):
        while not c.stopped:
            await asyncio.sleep(0.05)
    monkeypatch.setattr(compose.Composer, "_supervise", supervise)
    comp = compose.Composer(str(tmp_path))
    old = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}),
                      replace=old.id)
    assert comp.by_token(old.token) is old, "the old video still plays"

    real_stop = compose.Composer._stop

    async def stop_with_the_idle_loop(self, c):
        # the idle loop takes the compose off the list while it is being stopped
        if c in comp.retiring:
            comp.retiring.remove(c)
        await real_stop(self, c)
    monkeypatch.setattr(compose.Composer, "_stop", stop_with_the_idle_loop)
    assert await comp.stop(old.id) is True, "no crash"
    await comp.close()


async def test_ffmpeg_that_fails_falls_back_and_gives_up(tmp_path, monkeypatch):
    script = tmp_path / "ffmpeg"
    log = tmp_path / "calls"
    script.write_text(f"#!/bin/sh\necho \"$@\" >> {log}\necho 'Impossible to convert: hwupload http://h/USER/PASS/1' >&2\nexit 1\n")
    script.chmod(0o755)
    monkeypatch.setenv("TVPROXY_FFMPEG", str(script))
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "ffmpeg")
    monkeypatch.setattr(compose, "RETRY_DELAY", 0.01)
    monkeypatch.setattr(compose, "vaapi_ok", lambda: True)
    comp = compose.Composer(str(tmp_path / "out"))
    c = await comp.start("tv", [{"src": "a", "live": True}, {"src": "b", "live": True}], compose.clean_options({}))
    assert not await comp.wait_ready(c, timeout=5)
    calls = log.read_text().splitlines()
    assert "h264_vaapi" in calls[0] and all("libx264" in x for x in calls[1:])
    assert len(calls) == compose.MAX_FAILS
    assert c.error and "PASS" not in c.error and "USER" not in c.error
    await comp.close()


@pytest.mark.skipif(not shutil.which("ffmpeg"), reason="no ffmpeg")
async def test_a_real_short_compose(tmp_path, monkeypatch):
    """Two tiny files, software (fast everywhere): the HLS has H.264 1920x1080 and AAC."""
    monkeypatch.setenv("TVPROXY_COMPOSE_VAAPI", "0")
    monkeypatch.setenv("TVPROXY_COMPOSE_ENGINE", "ffmpeg")
    for name, src in (("a.ts", "testsrc2"), ("b.ts", "smptebars")):
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", f"{src}=size=320x180:rate=25", "-f", "lavfi",
                        "-i", "sine=f=440", "-t", "8", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                        "-c:a", "aac", "-f", "mpegts", str(tmp_path / name)], check=True)
    comp = compose.Composer(str(tmp_path / "out"))
    c = await comp.start("tv", [{"src": str(tmp_path / "a.ts"), "live": False, "offset": 1},
                                {"src": str(tmp_path / "b.ts"), "live": False}],
                         compose.clean_options({"layout": "side", "backdrop": "theme", "audio": "both"}))
    try:
        assert await comp.wait_ready(c, timeout=20), "\n".join(c.tail)
        seg = sorted(c.dir.glob("s*.ts"))[0]
        probe = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height",
                                "-of", "csv=p=0", str(seg)], capture_output=True, text=True).stdout
        assert "h264,1920,1080" in probe and "aac" in probe
        assert c.mode == "software"
    finally:
        await comp.close()
    assert not c.dir.exists()
