"""Google Cast (app/gcast.py): POST /cast/google + the signed /cg/ paths, with a fake ffmpeg/ffprobe."""
import asyncio
import json
import os
import sqlite3
import sys
import time
from urllib.parse import urlsplit

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import gcast
from app import main as main_mod
from tests.test_app_api import API, H, app  # noqa: F401  (the signed-in app fixture)
from tests.test_stream_sharing import provider  # noqa: F401  (a provider counting its connections)

FAKE_FFMPEG = r'''
import json, os, sys, threading, time
args = sys.argv[1:]
with open(os.environ["FAKE_LOG"], "a") as f:
    f.write(json.dumps({"tool": "ffmpeg", "pid": os.getpid(), "args": args}) + "\n")
if os.environ.get("FAKE_FFMPEG_FAIL") and os.environ["FAKE_FFMPEG_FAIL"] in " ".join(args):
    sys.exit(1)
if "-i" in args and args[args.index("-i") + 1] == "pipe:0":
    threading.Thread(target=lambda: [None for _ in iter(lambda: sys.stdin.buffer.read(65536), b"")], daemon=True).start()
out = args[-1]
seg = args[args.index("-hls_segment_filename") + 1]
n = 0
while True:
    open(seg % n, "wb").write(b"G" * 188 * 10)
    lines = ["#EXTM3U", "#EXT-X-TARGETDURATION:4"] + ["#EXTINF:4.0,\n" + os.path.basename(seg % i) for i in range(max(0, n - 5), n + 1)]
    open(out + ".tmp", "w").write("\n".join(lines) + "\n")
    os.replace(out + ".tmp", out)
    n += 1
    time.sleep(0.2)
'''
FAKE_FFPROBE = r'''
import json, os, sys
args = sys.argv[1:]
with open(os.environ["FAKE_LOG"], "a") as f:
    f.write(json.dumps({"tool": "ffprobe", "pid": os.getpid(), "args": args}) + "\n")
if args[-1] == "pipe:0":
    sys.stdin.buffer.read()
v, a = os.environ.get("FAKE_PROBE", "h264,aac").split(",")
if "hevc" in args[-1]:
    v = "hevc"
print(json.dumps({"streams": [{"codec_type": "video", "codec_name": v}, {"codec_type": "audio", "codec_name": a}]}))
'''


@pytest.fixture
def fakes(tmp_path, monkeypatch):
    for name, body in (("ffmpeg", FAKE_FFMPEG), ("ffprobe", FAKE_FFPROBE)):
        p = tmp_path / f"fake-{name}"
        p.write_text(f"#!{sys.executable}\n" + body)
        p.chmod(0o755)
    log = tmp_path / "fake.log"
    log.write_text("")
    monkeypatch.setenv("TVPROXY_FFMPEG", str(tmp_path / "fake-ffmpeg"))
    monkeypatch.setenv("TVPROXY_FFPROBE", str(tmp_path / "fake-ffprobe"))
    monkeypatch.setenv("FAKE_LOG", str(log))
    monkeypatch.setenv("TVPROXY_CAST_DIR", str(tmp_path / "cast"))
    monkeypatch.setattr(gcast, "PROBE_BYTES", 188 * 200)
    gcast._CODECS.clear()

    def runs(tool=None):
        return [json.loads(x) for x in log.read_text().splitlines() if x and (tool is None or json.loads(x)["tool"] == tool)]
    yield runs
    gcast._CODECS.clear()


def _gone(pid):
    return not os.path.exists(f"/proc/{pid}")


async def _wait(cond, seconds=10.0):
    for _ in range(int(seconds / 0.05)):
        if cond():
            return True
        await asyncio.sleep(0.05)
    return cond()


async def _setup(client, stores, server, monkeypatch, extra=()):
    monkeypatch.setattr(main_mod, "validate_upstream_url_runtime", lambda url, host: (True, ""))
    await stores["settings"].set("public_url", "https://tv.example")
    for slug, name in extra:
        await stores["channels"].create(slug, name, "Netherland - Sport", "", 1, f"http://prov.example/u/p/{slug}")
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE channels SET upstream_path = ? || '/u/p/' || slug", (str(server.make_url("")).rstrip("/"),))
    db.commit()
    db.close()


def _mgr(client) -> gcast.CastManager:
    return next(a for a in client.app._subapps if "gcast" in a)["gcast"]


def _local(url):
    u = urlsplit(url)
    assert u.scheme == "https" and u.netloc == "tv.example"
    return u.path


async def test_live_cast_lowest_h264_variant_signed_hls_with_cors(app, provider, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch, extra=[("nl-espn-1-4k", "NL: ESPN 1 4K")])
    fhd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 FHD")
    # a TV already watches ESPN 1 HD: the cast joins that provider stream
    tv = await client.get(f"/live/nl-espn-1-hd.m3u8?token={data['viewer']['token']}")
    await tv.content.readexactly(188 * 5)
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": fhd["id"]}})
    body = await r.json()
    assert r.status == 200, body
    assert body["content_type"] == "application/x-mpegURL" and body["stream_type"] == "LIVE"
    assert body["title"] == "NL: ESPN 1 HD", "the lowest H.264 quality, not the one asked for"
    assert state["requests"] == 1, "one provider connection, shared with the TV"
    run = fakes("ffmpeg")[-1]["args"]
    assert run[run.index("-c:v") + 1] == "copy" and run[run.index("-c:a") + 1] == "copy"   # AAC stays
    assert "-i" in run and run[run.index("-i") + 1] == "pipe:0"
    # the Cast device: no header, signature in the path, CORS everywhere
    path = _local(body["url"])
    pl = await client.get(path)
    assert pl.status == 200 and pl.headers["Access-Control-Allow-Origin"] == "*"
    seg = [x for x in (await pl.text()).splitlines() if x.endswith(".ts")][-1]
    got = await client.get(path.rsplit("/", 1)[0] + "/" + seg)
    assert got.status == 200 and got.headers["Access-Control-Allow-Origin"] == "*"
    assert (await got.read()).startswith(b"G")
    bad = path.split("/cg/")[0] + "/cg/" + str(int(time.time()) + 99) + "-" + "0" * 32 + "/" + path.split("/")[-2] + "/index.m3u8"
    assert (await client.get(bad)).status == 403
    assert (await client.get(path.replace("index.m3u8", "../x"))).status in (403, 404)
    tv.close()
    await _mgr(client).stop()


async def test_hevc_variants_skipped_and_cached_then_422(app, provider, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    fhd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 FHD")
    gcast._CODECS[("ch", hd["id"])] = ("hevc", "aac", time.time())          # known: HD is HEVC
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": hd["id"]}})
    assert r.status == 200 and (await r.json())["title"] == "NL: ESPN 1 FHD", "only then a higher quality"
    await _mgr(client).stop()
    gcast._CODECS[("ch", fhd["id"])] = ("hevc", "ac3", time.time())
    probes = len(fakes("ffprobe"))
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": hd["id"]}})
    assert r.status == 422 and (await r.json())["error"]["code"] == "NOT_CASTABLE"
    assert len(fakes("ffprobe")) == probes, "the codec check is cached"
    assert state["requests"] == 1


async def test_a_variant_that_does_not_start_goes_one_up_and_ac3_becomes_aac(app, provider, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    monkeypatch.setattr(gcast, "PLAYLIST_WAIT", 2.0)
    monkeypatch.setenv("FAKE_PROBE", "h264,ac3")
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    gcast._CODECS[("ch", hd["id"])] = ("h264", "aac", time.time())
    monkeypatch.setenv("FAKE_FFMPEG_FAIL", "-c:a copy")                    # HD's ffmpeg dies at once
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": hd["id"]}})
    assert r.status == 200 and (await r.json())["title"] == "NL: ESPN 1 FHD"
    run = fakes("ffmpeg")[-1]["args"]
    assert run[run.index("-c:a") + 1 : run.index("-c:a") + 7] == ["aac", "-b:a", "128k", "-ac", "2", "-f"]
    await _mgr(client).stop()


async def test_one_session_at_a_time_idle_stop_no_processes_left(app, provider, fakes, monkeypatch, tmp_path):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    monkeypatch.setattr(gcast, "WATCH_SECONDS", 0.1)
    npo = next(c for c in data["channels"] if c["display_name"] == "NL: NPO 1")
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    a = await (await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": npo["id"]}})).json()
    first = _mgr(client).current
    pid1, dir1 = first.proc.pid, first.folder
    b = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": hd["id"]}})
    assert b.status == 200
    assert await _wait(lambda: _gone(pid1)) and not dir1.exists(), "the new cast stops the old one"
    assert (await client.get(_local(a["url"]))).status == 404
    assert await _wait(lambda: state["open"] == 1)                          # NPO's provider stream closed
    s = _mgr(client).current
    monkeypatch.setattr(gcast, "IDLE_SECONDS", 0.3)                         # nobody fetches: stopped
    assert await _wait(lambda: _mgr(client).current is None)
    assert await _wait(lambda: _gone(s.proc.pid)) and not s.folder.exists()
    assert await _wait(lambda: state["open"] == 0)
    assert all(_gone(x["pid"]) for x in fakes()), "no fake ffmpeg/ffprobe left running"


async def test_film_and_recording_remux_from_position_hevc_refused(app, fakes, monkeypatch, tmp_path):  # noqa: F811
    client, stores, data, token = app
    await stores["settings"].set("public_url", "https://tv.example")
    rec_dir = tmp_path / "recordings"
    rec_dir.mkdir()
    monkeypatch.setenv("TVPROXY_RECORDING_DIR", str(rec_dir))
    f = rec_dir / "x-1.ts"
    f.write_bytes(b"G" * 188 * 100)
    now = time.time()
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "PSV - AZ", now - 9000, now - 600, "UTC")
    await stores["recordings"].update(rec["id"], status="completed", local_path=str(f))
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "recording", "recording_id": rec["id"]}, "position_s": 600})
    assert r.status == 200, await r.text()
    run = fakes("ffmpeg")[-1]["args"]
    assert "-re" in run and run[run.index("-ss") + 1] == "600.0" and run[run.index("-i") + 1] == str(f)
    # a provider film in HEVC
    await stores["channels"].create("film-x", "Some Film hevc", "Films", "", 1, "http://prov.example/movie/u/p/77-hevc.mkv")
    vod = next(c for c in await stores["channels"].list_all() if c["slug"] == "film-x")
    db = sqlite3.connect(stores["channels"].path)
    db.execute("UPDATE viewers SET allowed_channels = ''")                 # this viewer may see everything
    db.commit()
    db.close()
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "provider", "vod": vod["id"]}})
    body = await r.json()
    assert r.status == 422 and body["error"]["code"] == "NOT_CASTABLE" and "HEVC" in body["error"]["message"]
    assert _mgr(client).current is None, "the failed start replaced (stopped) the old cast and left nothing"


async def test_radio_direct_https_or_relayed_with_cors(app, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    await stores["settings"].set("public_url", "https://tv.example")
    assert gcast.radio_direct("https://x/live.mp3", "audio/mpeg") == "audio/mpeg"
    assert gcast.radio_direct("https://x/live", "audio/aacp; charset=x") == "audio/aac"
    assert gcast.radio_direct("http://x/live.mp3", "audio/mpeg") == ""
    assert gcast.radio_direct("https://x/live.ogg", "application/ogg") == ""

    async def station(request):
        resp = web.StreamResponse(headers={"Content-Type": "audio/mpeg"})
        await resp.prepare(request)
        try:
            for _ in range(200):
                await resp.write(b"\xff\xfb" + b"m" * 400)
                await asyncio.sleep(0.01)
        except (ConnectionError, asyncio.CancelledError):
            pass
        return resp
    radio_app = web.Application()
    radio_app.router.add_get("/s.mp3", station)
    srv = TestServer(radio_app)
    await srv.start_server()
    try:
        from app import radio as radio_mod
        db = sqlite3.connect(stores["recordings"].path)
        radio_mod.ensure(db)
        db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                   "VALUES ('Test FM', 'NL', ?, '', '', 1, 0)", (str(srv.make_url("/s.mp3")),))
        sid = db.execute("SELECT MAX(id) FROM radio_stations").fetchone()[0]
        db.commit()
        db.close()
        r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "radio", "station_id": sid}})
        body = await r.json()
        assert r.status == 200 and body["content_type"] == "audio/mpeg" and "/cg/" in body["url"]   # http: relayed
        got = await client.get(_local(body["url"]))
        assert got.status == 200 and got.headers["Access-Control-Allow-Origin"] == "*"
        assert (await got.content.readexactly(402)).startswith(b"\xff\xfb")
        got.close()
        assert (await client.get(_local(body["url"]).replace(f"/radio/{sid}", f"/radio/{sid + 1}"))).status == 403
        # the TV's visualizer: the same relay, asked for with the token, played without it (an <audio> element)
        assert (await client.get(f"{API}/radio/{sid}/relay")).status == 401
        rel = await (await client.get(f"{API}/radio/{sid}/relay", headers=H(token))).json()
        assert rel["path"].startswith("/api/app/v1/cg/") and rel["path"].endswith(f"/radio/{sid}")
        got = await client.get(rel["path"])
        assert got.status == 200 and got.headers["Access-Control-Allow-Origin"] == "*"
        assert (await got.content.readexactly(402)).startswith(b"\xff\xfb")
        got.close()
        assert (await client.get(f"{API}/radio/999999/relay", headers=H(token))).status == 404
    finally:
        await srv.close()


async def test_needs_https_public_url_and_a_token(app, fakes):  # noqa: F811
    client, stores, data, token = app
    item = {"item": {"kind": "live", "channel_id": data["channels"][0]["id"]}}
    assert (await client.post(f"{API}/cast/google", json=item)).status == 401
    await stores["settings"].set("public_url", "http://192.168.1.35:8081")
    r = await client.post(f"{API}/cast/google", headers=H(token), json=item)
    assert r.status == 422 and (await r.json())["error"]["code"] == "NOT_CASTABLE"   # no https public_url


def test_cast_folder_falls_back_when_run_is_not_writable(monkeypatch, tmp_path):
    monkeypatch.delenv("TVPROXY_CAST_DIR", raising=False)
    monkeypatch.setenv("RUNTIME_DIRECTORY", str(tmp_path / "rt"))
    assert gcast.cast_root() == tmp_path / "rt" / "cast"
    monkeypatch.setenv("RUNTIME_DIRECTORY", "/proc/not-here")
    assert gcast.cast_root() in (__import__("pathlib").Path("/run/tv-proxy/cast"), __import__("pathlib").Path("/dev/shm/tv-proxy-cast"),
                                 __import__("pathlib").Path(__import__("tempfile").gettempdir()) / "tv-proxy-cast")


def test_probe_keeps_the_answer_when_ffprobe_stops_reading_early(tmp_path):
    """Real ffprobe on a piece of a live stream: it closes its input once it knows the codecs;
    the answer must not be lost (it was: BrokenPipeError -> "" -> "cannot be cast")."""
    import shutil, subprocess
    if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
        pytest.skip("no ffmpeg")
    ts = tmp_path / "a.ts"
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=size=1280x720:rate=25", "-f", "lavfi",
                    "-i", "sine", "-t", "30", "-c:v", "libx264", "-preset", "ultrafast", "-b:v", "2M", "-c:a", "aac", "-f", "mpegts",
                    str(ts)], check=True)
    data = ts.read_bytes()
    assert len(data) > 3 * gcast.PROBE_BYTES        # far more than ffprobe reads
    gcast._CODECS.clear()
    v, a = asyncio.run(gcast.probe(("ch", 987654), data=data))
    assert (v, a) == ("h264", "aac")


async def test_cast_joins_the_version_that_already_streams(app, provider, fakes, monkeypatch):  # noqa: F811
    """The phone plays ESPN 1 FHD and casts: the cast takes FHD too (one provider connection), not HD."""
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    hd = next(c for c in data["channels"] if c["display_name"] == "NL: ESPN 1 HD")
    phone = await client.get(f"/live/nl-espn-1-fhd.m3u8?token={data['viewer']['token']}")
    await phone.content.readexactly(188 * 5)
    r = await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": hd["id"]}})
    body = await r.json()
    assert r.status == 200 and body["title"] == "NL: ESPN 1 FHD", body
    assert state["requests"] == 1, "no second provider connection"
    phone.close()
    await _mgr(client).stop()


async def test_the_same_request_twice_reuses_the_running_cast(app, provider, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    npo = next(c for c in data["channels"] if c["display_name"] == "NL: NPO 1")
    ask = {"item": {"kind": "live", "channel_id": npo["id"]}}
    a = await (await client.post(f"{API}/cast/google", headers=H(token), json=ask)).json()
    pid = _mgr(client).current.proc.pid
    b = await (await client.post(f"{API}/cast/google", headers=H(token), json=ask)).json()
    assert a["url"] == b["url"] and _mgr(client).current.proc.pid == pid
    assert len(fakes("ffmpeg")) == 1 and state["requests"] == 1
    await _mgr(client).stop()


async def test_a_broken_live_source_reconnects_in_the_same_playlist(app, provider, fakes, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    server, state = provider
    await _setup(client, stores, server, monkeypatch)
    monkeypatch.setattr(gcast, "WATCH_SECONDS", 0.1)
    monkeypatch.setattr(gcast, "RESTART_PAUSE", 0.0)
    npo = next(c for c in data["channels"] if c["display_name"] == "NL: NPO 1")
    a = await (await client.post(f"{API}/cast/google", headers=H(token), json={"item": {"kind": "live", "channel_id": npo["id"]}})).json()
    s = _mgr(client).current
    for n in range(1, gcast.MAX_RESTARTS + 1):
        old = s.proc.pid
        await client.get(_local(a["url"]))                  # the Cast device is still playing
        os.kill(old, 9)                                     # the provider stream broke
        assert await _wait(lambda: s.proc is not None and s.proc.pid != old and s.proc.returncode is None)
        assert _mgr(client).current is s and s.restarts == n
        assert await _wait(lambda: len(fakes("ffmpeg")) == n + 1)
        run = fakes("ffmpeg")[-1]["args"]
        assert "append_list" in run[run.index("-hls_flags") + 1] and "discont_start" in run[run.index("-hls_flags") + 1]
        assert await _wait(lambda: _gone(old))
    assert (await client.get(_local(a["url"]))).status == 200, "the same URL keeps working"
    os.kill(s.proc.pid, 9)                                  # once more: given up, stopped and cleaned
    assert await _wait(lambda: _mgr(client).current is None)
    assert await _wait(lambda: state["open"] == 0)
    assert all(_gone(x["pid"]) for x in fakes())
