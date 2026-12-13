"""Two screens in one video (docs/PARTNER.md "Split screen on the TV"): the partner server (srv01) side.

An LG TV can play only one <video> at a time, so its split screen is made here as one 1920x1080 H.264 video in HLS,
the two screens in the TV's layout on a backdrop. VAAPI (the Intel GPU) when it works, else software x264 (fewer
frames). One at a time on this server.

Two engines (TVPROXY_COMPOSE_ENGINE: auto | gst | ffmpeg):
* **gst** (13 Dec, auto when GStreamer + PyGObject are there): app/gst_compose.py, a live compositor in its own
  process. The output runs for the whole session; each screen is a separate input that is swapped, re-opened
  (provider B refuses a moment: retried with backoff) or moved to another position on its own, so the other screen
  never drops and the URL stays. A change of layout, backdrop or sound changes the running pictures and the mix.
  Three sound tracks: the mix (track 1: what `audio` says), screen 1, screen 2 (the TV switches them itself when
  it can, `tracks: true`; then track 1 is both screens).
* **ffmpeg** (12 Dec; the fallback when GStreamer is missing or makes nothing): one ffmpeg; every change is a new one.

The leading server (the Pi) calls `POST /api/app/v1/compose/start` with the partner token (or the owner does);
the inputs are a URL the Pi made (a short-lived signed live/recording link on the Pi), a channel of this server
or a recording of this server. The answer has a URL under `/compose/<token>/index.m3u8`: the token is random and
lives as long as the compose, so the TV's <video> needs no header. A change with `inplace` (TV 1.38) on a gst
compose changes that compose (same id, same URL; `same: true`); otherwise (ffmpeg, an older TV) a change (layout,
sound, backdrop, a seek in a recording) is a new compose with `replace`: a new token, the TV loads the new URL.
Nobody fetching for IDLE_STOP seconds, `POST /compose/stop`, or a newer compose ends it.

Nothing here logs a token or a provider URL: ffmpeg's output is masked before it is logged or answered.
"""

from __future__ import annotations

import asyncio
import collections
import json
import logging
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

logger = logging.getLogger("tvproxy.compose")

W, H = 1920, 1080
LAYOUTS = ("side", "pip-br", "pip-bl", "pip-tl", "pip-tr", "big", "stack")
BACKDROPS = ("black", "theme", "blur", "clubs", "score", "info")
IDLE_STOP = 30.0              # nobody fetched the playlist or a segment this long: stop
FIRST_FETCH = 60.0            # ... but give the TV this long for its first fetch
READY_WAIT = 25.0             # start waits this long for the first segments
SEGMENTS_READY = 2
MAX_FAILS = 6                 # ffmpeg runs that made nothing, in a row: give up
RETRY_DELAY = 3.0             # provider B refuses a new stream for a moment after the last one ended
IDLE_CHECK = 5.0
VAAPI_DEVICE = os.environ.get("TVPROXY_VAAPI_DEVICE", "/dev/dri/renderD128")
FFMPEG = os.environ.get("TVPROXY_FFMPEG", "ffmpeg")
GST_WORKER = Path(__file__).with_name("gst_compose.py")
FIRST_SEGMENT = 10.0          # a GStreamer output that wrote nothing this long is broken (its backdrop alone makes
                              # segments within ~3 s); GPU, software and ffmpeg each get this long
MODE_GRACE = FIRST_SEGMENT + 5.0   # start waits at least this long after each fallback (GPU → software → ffmpeg)
GST_BROKEN_FOR = 600.0        # GStreamer made nothing at runtime: new composes use ffmpeg this long
INPUT_WAIT = 12.0             # an in-place change waits this long for the new screen's pictures
HEX = re.compile(r"^#?[0-9a-fA-F]{6}$")
TOKEN = re.compile(r"^[A-Za-z0-9_-]{16,64}$")
NAME = re.compile(r"^(index\.m3u8|s\d{5}\.ts)$")
SEG = re.compile(r"^s(\d{5})\.ts$")


class ComposeError(Exception):
    def __init__(self, code: str, message: str, status: int = 400):
        super().__init__(message)
        self.code, self.message, self.status = code, message, status


# ---- geometry (the same as the TV's Logic.splitRects, webos/app/js/logic.js) ------------------------------------

def _fit(x: float, y: float, w: float, h: float) -> dict:
    vw = min(w, h * 16 / 9)
    vh = vw * 9 / 16
    return {"left": round(x + (w - vw) / 2), "top": round(y + (h - vh) / 2), "width": round(vw), "height": round(vh)}


def split_rects(layout: str, big: int = 0, w: int = W, h: int = H) -> list[dict]:
    """[rect of screen 0, rect of screen 1]; big = the big one (pip, big + small) or the left/top one."""
    m = 32
    if layout == "side":
        a, b = _fit(0, 0, w / 2, h), _fit(w / 2, 0, w / 2, h)
    elif layout == "stack":
        a, b = _fit(0, 0, w, h / 2), _fit(0, h / 2, w, h / 2)
    elif layout == "big":
        bw = round(w * 0.7)
        a, b = _fit(0, 0, bw, h), _fit(bw + 16, 0, w - bw - 16, h)
    else:
        a = _fit(0, 0, w, h)
        sw = round(w * 0.28)
        sh = round(sw * 9 / 16)
        c = layout[4:] or "br"
        b = {"left": a["left"] + m if c[1] == "l" else a["left"] + a["width"] - sw - m,
             "top": a["top"] + m if c[0] == "t" else a["top"] + a["height"] - sh - m, "width": sw, "height": sh}
    return [b, a] if big else [a, b]


def is_small(layout: str, big: int, i: int) -> bool:
    return (layout.startswith("pip") or layout == "big") and i != big


def _even(rect: dict) -> dict:
    """yuv420 wants even sizes and positions."""
    return {k: int(v) // 2 * 2 for k, v in rect.items()}


# ---- the request ------------------------------------------------------------------------------------------------

def clean_options(body: dict) -> dict:
    """layout, big, backdrop, audio ('1', '2', 'both'), sel (the loud / selected screen), colors."""
    layout = body.get("layout") if body.get("layout") in LAYOUTS else "side"
    backdrop = body.get("backdrop") if body.get("backdrop") in BACKDROPS else "theme"
    audio = str(body.get("audio") or "1")
    audio = {"a": "1", "b": "2", "A": "1", "B": "2"}.get(audio, audio)
    if audio not in ("1", "2", "both"):
        audio = "1"
    sel = 1 if str(body.get("sel", "")) == "1" else (1 if audio == "2" else 0)
    big = 1 if str(body.get("big", "0")) == "1" else 0
    colors = []
    for c in (body.get("colors") or [])[:3]:
        if isinstance(c, str) and HEX.match(c):
            colors.append("#" + c.lstrip("#").lower())
    out = {"layout": layout, "big": big, "backdrop": backdrop, "audio": audio, "sel": sel, "colors": colors}
    if body.get("tracks"):
        out["tracks"] = True          # the TV picks the sound track itself (gst): track 1 is then both screens
    return out


def mix_volumes(opts: dict) -> list[float]:
    """The mix track's volume of screen 1 and screen 2: the chosen screen, or both (the selected one loud)."""
    both = [1.0, 0.4] if opts.get("sel", 0) == 0 else [0.4, 1.0]
    if opts.get("tracks") or opts["audio"] == "both":
        return both
    return [1.0, 0.0] if opts["audio"] == "1" else [0.0, 1.0]


def layout_command(opts: dict) -> dict:
    """The gst worker's layout: where each screen goes, which is on top, the backdrop."""
    rects = [_even(r) for r in split_rects(opts["layout"], opts["big"])]
    return {"op": "layout", "rects": rects, "small": [is_small(opts["layout"], opts["big"], i) for i in (0, 1)],
            "backdrop": opts["backdrop"], "colors": opts["colors"], "sel": opts.get("sel", 0)}


def input_changed(old: dict | None, new: dict) -> bool:
    """Does this screen need a new input (another channel/recording, or a jump), or does it play on?"""
    if old is None:
        return True
    if new.get("seek"):
        # a jump: open it again, but never a live channel that stays the same (provider B would refuse it for a
        # minute after the old stream ends; a live channel has nothing to jump to while combined)
        return not (new.get("live") and old.get("live") and new.get("key") and new.get("key") == old.get("key"))
    if new.get("key") or old.get("key"):
        return new.get("key") != old.get("key")
    return (new.get("src"), round(float(new.get("offset") or 0))) != (old.get("src"), round(float(old.get("offset") or 0)))


def _gradient_colors(opts: dict) -> list[str]:
    cols = opts["colors"]
    if opts["backdrop"] in ("score", "info"):
        return ["#0b1020", "#05070d"]
    if opts["backdrop"] == "clubs":
        return [cols[0] if cols else "#0670b3", "#05070d", cols[1] if len(cols) > 1 else "#ef3b2f"]
    return [cols[0] if cols else "#ef3b2f", "#05070d", cols[1] if len(cols) > 1 else "#0670b3"]      # theme


# ---- the ffmpeg command -----------------------------------------------------------------------------------------

def build_command(inputs: list[dict], opts: dict, mode: str, out_dir: str, silent: tuple = ()) -> list[str]:
    """The ffmpeg command for two inputs. inputs: [{"src": path or URL, "live": bool, "offset": s}, ...];
    mode 'vaapi' or 'software'; silent: the inputs whose sound is missing (a silent source instead)."""
    fps = 50 if mode == "vaapi" else 25
    cmd = [os.environ.get("TVPROXY_FFMPEG", FFMPEG), "-hide_banner", "-nostats", "-loglevel", "warning", "-nostdin"]
    if mode == "vaapi":
        cmd += ["-init_hw_device", f"vaapi=va:{VAAPI_DEVICE}", "-filter_hw_device", "va"]
    for inp in inputs:
        src = str(inp["src"])
        http = src.startswith(("http://", "https://"))
        cmd += ["-thread_queue_size", "1024"]
        if mode == "vaapi":
            cmd += ["-hwaccel", "vaapi", "-hwaccel_device", "va", "-hwaccel_output_format", "vaapi"]
        if http:
            cmd += ["-rw_timeout", "20000000"]
        if not inp.get("live"):
            cmd += ["-re"]                       # a recording: as fast as it plays, not as fast as it reads
            if float(inp.get("offset") or 0) > 0:
                cmd += ["-ss", f"{float(inp['offset']):.1f}"]
        elif inp.get("hls"):
            # an HLS playlist whose segments are /proxy?… URLs (no .ts): the demuxer must take them
            cmd += ["-f", "hls", "-allowed_extensions", "ALL", "-extension_picky", "0"]
        elif http:
            cmd += ["-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "4"]
        cmd += ["-i", src]
    n = len(inputs)
    if silent:
        cmd += ["-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo"]
    rects = [_even(r) for r in split_rects(opts["layout"], opts["big"])]
    parts = []
    # the backdrop: drawn once and repeated (cheap), or black, or the blurred picture of the selected screen
    if opts["backdrop"] in ("theme", "clubs", "score", "info"):
        cols = _gradient_colors(opts)
        if opts["backdrop"] == "clubs":
            pos = f"x0=0:y0={H // 2}:x1={W}:y1={H // 2}"
        elif opts["backdrop"] in ("score", "info"):
            pos = f"x0={W // 2}:y0=0:x1={W // 2}:y1={H}"
        else:
            pos = f"x0=0:y0=0:x1={W}:y1={H}"
        cs = ":".join(f"c{i}={c.replace('#', '0x')}" for i, c in enumerate(cols))
        parts.append(f"gradients=s={W}x{H}:{cs}:nb_colors={len(cols)}:{pos}:speed=0:r={fps}:d={1 / fps:.3f},"
                     f"format=yuv420p,loop=loop=-1:size=1,setpts=N/{fps}/TB,fps={fps}[bg]")
    else:
        parts.append(f"color=c=black:s={W}x{H}:r={fps},format=yuv420p[bg]")
    for i in range(n):
        r = rects[i]
        if mode == "vaapi":
            parts.append(f"[{i}:v:0]format=nv12|vaapi,hwupload,deinterlace_vaapi=auto=1,scale_vaapi=w={r['width']}:h={r['height']}:format=nv12,"
                         f"hwdownload,format=nv12,setpts=PTS-STARTPTS,fps={fps},setsar=1[v{i}]")
        else:
            parts.append(f"[{i}:v:0]yadif=deint=interlaced,scale={r['width']}:{r['height']}:flags=bilinear,"
                         f"setpts=PTS-STARTPTS,fps={fps},setsar=1,format=yuv420p[v{i}]")
    base = "bg"
    if opts["backdrop"] == "blur" and n:
        s = min(opts["sel"], n - 1)
        parts.append(f"[v{s}]split[v{s}][bs]")
        parts.append(f"[bs]scale=64:36,boxblur=2:1,eq=brightness=-0.25,scale={W}:{H}:flags=bilinear,setsar=1[bl]")
        parts.append("[bg][bl]overlay=eof_action=pass:format=yuv420[bgb]")
        base = "bgb"
    order = sorted(range(n), key=lambda i: 1 if is_small(opts["layout"], opts["big"], i) else 0)
    for k, i in enumerate(order):
        out = f"o{k}"
        parts.append(f"[{base}][v{i}]overlay=x={rects[i]['left']}:y={rects[i]['top']}:eof_action=pass:format=yuv420[{out}]")
        base = out
    if mode == "vaapi":
        parts.append(f"[{base}]format=nv12,hwupload[vout]")
    else:
        parts.append(f"[{base}]format=yuv420p[vout]")
    # the sound: screen 1, screen 2, or both (the selected one loud, the other at 40 %)
    def a_in(i: int) -> str:
        return f"[{n}:a:0]" if i in silent else f"[{i}:a:0]"
    want = [0] if opts["audio"] == "1" else [1] if opts["audio"] == "2" else [0, 1]
    want = [i for i in want if i < n] or [0]
    for i in want:
        parts.append(f"{a_in(i)}asetpts=PTS-STARTPTS,aresample=48000:async=1000,"
                     f"aformat=sample_fmts=fltp:channel_layouts=stereo[a{i}]")
    if len(want) == 2:
        w0, w1 = (1, 0.4) if opts["sel"] == 0 else (0.4, 1)
        parts.append(f"[a0][a1]amix=inputs=2:duration=longest:normalize=0:weights={w0} {w1}[aout]")
    else:
        parts.append(f"[a{want[0]}]anull[aout]")
    cmd += ["-filter_complex", ";".join(parts), "-map", "[vout]", "-map", "[aout]"]
    if mode == "vaapi":
        cmd += ["-c:v", "h264_vaapi", "-b:v", "6M", "-maxrate", "8M", "-bufsize", "12M", "-g", str(fps * 2)]
    else:
        cmd += ["-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-b:v", "5M", "-maxrate", "6M",
                "-bufsize", "10M", "-g", str(fps * 2), "-pix_fmt", "yuv420p"]
    cmd += ["-c:a", "aac", "-b:a", "160k", "-ac", "2",
            "-f", "hls", "-hls_time", "2", "-hls_list_size", "10", "-hls_delete_threshold", "4",
            "-hls_flags", "delete_segments+append_list+discont_start+independent_segments+omit_endlist",
            "-hls_segment_filename", os.path.join(out_dir, "s%05d.ts"), os.path.join(out_dir, "index.m3u8")]
    return cmd


_URL = re.compile(r"(https?://[^/\s'\"]+)[^\s'\"]*")


def mask(text: str) -> str:
    """ffmpeg's output without tokens: every URL becomes its scheme and host."""
    return _URL.sub(lambda m: m.group(1) + "/…", text or "")


def looks_hls(channel: dict, conn: dict | None) -> bool:
    """Does this channel's provider answer an HLS playlist (else an MPEG-TS stream)? From its URL only."""
    path = str(channel.get("upstream_path") or "")
    base = str((conn or {}).get("base_url") or "")
    return path.split("?")[0].endswith(".m3u8") or "output=hls" in path or "output=hls" in base \
        or "output=m3u8" in path or "output=m3u8" in base


_GST = {"ok": None, "at": 0.0, "until": 0.0}


def gst_python() -> str:
    return os.environ.get("TVPROXY_GST_PYTHON") or ("/usr/bin/python3" if os.path.exists("/usr/bin/python3")
                                                     else sys.executable)


def engine() -> str:
    e = os.environ.get("TVPROXY_COMPOSE_ENGINE", "auto").strip().lower()
    return e if e in ("gst", "ffmpeg") else "auto"


def gst_ok() -> bool:
    """Can GStreamer make the combined video here (the worker's elements are there)? Asked once (again after 10 min
    when it could not)."""
    now = time.time()
    if now < _GST.get("until", 0.0):        # it made nothing at runtime a moment ago (the probe may still say yes)
        return False
    if _GST["ok"] is True or (_GST["ok"] is False and now - _GST["at"] < 600):
        return bool(_GST["ok"])
    try:
        r = subprocess.run([gst_python(), str(GST_WORKER), "--probe", "--mode", "software"], capture_output=True,
                           timeout=30, env=gst_env())
        ok = r.returncode == 0
    except (OSError, subprocess.SubprocessError):
        ok = False
    _GST.update(ok=ok, at=now)
    logger.info("compose-gst available=%s", ok)
    return ok


def gst_env() -> dict:
    env = dict(os.environ)
    # the service's home is read-only: GStreamer's plugin list and the GPU driver's cache go in the temp folder
    env.setdefault("XDG_CACHE_HOME", os.path.join(tempfile.gettempdir(), "berrie-compose-cache"))
    env.pop("PYTHONPATH", None)
    env.pop("PYTHONHOME", None)
    return env


def rewrite_playlist(text: str, base: int, k: int) -> str:
    """A GStreamer run's playlist as the TV gets it. Every worker run (hlssink) counts its segments from s00000 and
    media sequence 0; the TV must see one stream: the numbers go on from the run before (`base`), and the first
    segment of a later run (`k` > 0: the k-th new run) comes after EXT-X-DISCONTINUITY (the timestamps restart)."""
    head, items, tags = [], [], []
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith(("#EXT-X-MEDIA-SEQUENCE", "#EXT-X-ENDLIST", "#EXT-X-DISCONTINUITY")):
            continue                       # a worker that stopped writes ENDLIST: the video goes on with the next run
        if line.startswith("#"):
            if line.startswith("#EXTINF") or items or tags:
                tags.append(line)
            else:
                head.append(line)
            continue
        m = SEG.match(line.rsplit("/", 1)[-1])
        if m:
            items.append((tags, int(m.group(1))))
        tags = []
    first = items[0][1] if items else 0
    out = head or ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2"]
    out.append(f"#EXT-X-MEDIA-SEQUENCE:{base + first}")
    if k:
        out.append(f"#EXT-X-DISCONTINUITY-SEQUENCE:{k - 1 if first == 0 else k}")
    for t, n in items:
        if n == 0 and k:
            out.append("#EXT-X-DISCONTINUITY")
        out += t
        out.append(f"s{base + n:05d}.ts")
    return "\n".join(out) + "\n"


def vaapi_ok() -> bool:
    if os.environ.get("TVPROXY_COMPOSE_VAAPI", "1") == "0":
        return False
    return os.access(VAAPI_DEVICE, os.R_OK | os.W_OK)


# ---- the running compose ----------------------------------------------------------------------------------------

class Compose:
    def __init__(self, who: str, inputs: list[dict], opts: dict, base: Path, label: str = ""):
        self.id = secrets.token_hex(8)
        self.token = secrets.token_urlsafe(18)
        self.who, self.inputs, self.opts, self.label = who, inputs, opts, label
        self.dir = base / self.token
        self.dir.mkdir(parents=True, exist_ok=True)
        self.started = time.time()
        self.last_fetch = 0.0
        self.stopped = False
        self.mode = ""
        self.error = ""
        self.runs = 0
        self.proc: asyncio.subprocess.Process | None = None
        self.task: asyncio.Task | None = None
        self.tail: collections.deque = collections.deque(maxlen=40)
        self.engine = "ffmpeg"
        self.states = ["loading", "loading"]   # gst: each screen's state (loading/playing/reconnecting/ended/failed)
        self.errors = ["", ""]
        self.reqs = [0, 0]                     # gst: the number of the last input command per screen
        self._req = 0
        self._send_lock = asyncio.Lock()
        self.need = [0, 1]                     # gst: the screens that must play before a new video counts as ready
        self.out = self.dir                    # where the encoder writes now (gst: a folder per worker run)
        self.parts: list[tuple[int, Path, int]] = []   # gst: (first number, folder, new runs before it) per run
        self.attempt_at = time.monotonic()     # the last start of an encoder mode (a fallback restarts the wait)

    async def send(self, msg: dict) -> bool:
        """One command to the gst worker (False: it is not running)."""
        proc = self.proc
        if self.engine != "gst" or proc is None or proc.returncode is not None or proc.stdin is None:
            return False
        async with self._send_lock:
            try:
                proc.stdin.write((json.dumps(msg) + "\n").encode())
                await proc.stdin.drain()
                return True
            except (BrokenPipeError, ConnectionResetError, RuntimeError):
                return False

    def worker_input(self, i: int) -> dict:
        inp = self.inputs[i]
        alt = inp.get("alt")                   # a recording of this server: its file from a byte, over HTTP
        src = alt or inp
        return {"src": str(src["src"]), "live": bool(src.get("live")), "offset": float(src.get("offset") or 0)}

    async def send_input(self, i: int) -> None:
        self._req += 1
        self.reqs[i] = self._req
        self.states[i], self.errors[i] = "loading", ""
        await self.send({"op": "input", "slot": i, "req": self._req, **self.worker_input(i)})

    async def send_all(self) -> None:
        await self.send(layout_command(self.opts))
        await self.send({"op": "audio", "volumes": mix_volumes(self.opts)})
        for i in range(len(self.inputs)):
            await self.send_input(i)

    def on_event(self, ev: dict) -> None:
        if ev.get("ev") == "input" and ev.get("slot") in (0, 1):
            i = ev["slot"]
            if int(ev.get("req") or 0) == self.reqs[i]:
                self.states[i] = str(ev.get("state") or "")
                self.errors[i] = mask(str(ev.get("error") or ""))[:200]
        elif ev.get("ev") == "fatal":
            self.tail.append(mask(str(ev.get("error") or "")))

    async def apply(self, inputs: list[dict], opts: dict) -> list[int]:
        """An in-place change (gst): the screens that changed get a new input, the rest plays on; the layout,
        backdrop and sound change live. Returns the screens that changed."""
        changed = [i for i in range(len(inputs)) if input_changed(self.inputs[i] if i < len(self.inputs) else None,
                                                                    inputs[i])]
        look = layout_command(self.opts) != layout_command(opts)
        sound = mix_volumes(self.opts) != mix_volumes(opts)
        self.inputs, self.opts = inputs, opts
        if look:
            await self.send(layout_command(opts))
        if sound:
            await self.send({"op": "audio", "volumes": mix_volumes(opts)})
        for i in changed:
            await self.send_input(i)
        return changed

    async def wait_inputs(self, slots: list[int], timeout: float = INPUT_WAIT) -> None:
        end = time.monotonic() + timeout
        while time.monotonic() < end and not self.stopped:
            if all(self.states[i] in ("playing", "ended", "failed") for i in slots):
                return
            await asyncio.sleep(0.2)

    def _part(self) -> tuple[int, Path, int] | None:
        """gst: the newest run that wrote a playlist (the one before while a restarted worker has none yet)."""
        for part in reversed(self.parts):
            if (part[1] / "index.m3u8").exists():
                return part
        return None

    def playlist(self) -> bytes | None:
        try:
            if not self.parts:
                return (self.dir / "index.m3u8").read_bytes()
            part = self._part()
            if part is None:
                return None
            return rewrite_playlist((part[1] / "index.m3u8").read_text(), part[0], part[2]).encode()
        except OSError:
            return None

    def segment_path(self, name: str) -> Path:
        m = SEG.match(name)
        if not self.parts or not m:
            return self.dir / name
        n = int(m.group(1))
        for base, folder, _k in reversed(self.parts):
            if n >= base:
                return folder / f"s{n - base:05d}.ts"
        return self.dir / name

    def new_part(self) -> Path:
        """gst: a folder for the next worker run; its numbers go on from the last run that made segments."""
        base, k = 0, 0
        if self.parts:
            pbase, pdir, pk = self.parts[-1]
            # the last number the TV may have seen: in the playlist (a segment the killed worker was still writing
            # is on disk but was never listed; counting it would leave a hole in the TV's numbers)
            try:
                nums = [int(x) for x in re.findall(r"s(\d{5})\.ts", (pdir / "index.m3u8").read_text())]
            except OSError:
                nums = []
            if nums:
                base, k = pbase + max(nums) + 1, pk + 1
            else:                              # it made nothing: the next one takes its place
                base, k = pbase, pk
                self.parts.pop()
                shutil.rmtree(pdir, ignore_errors=True)
        folder = self.dir / f"r{self.runs + 1}"
        shutil.rmtree(folder, ignore_errors=True)
        folder.mkdir(parents=True)
        self.parts.append((base, folder, k))
        for _b, old, _k in self.parts[:-2]:   # the TV may still fetch the last segments of the run before
            shutil.rmtree(old, ignore_errors=True)
        self.parts = self.parts[-2:]
        self.out = folder
        return folder

    def segments(self) -> int:
        data = self.playlist()
        return data.decode("utf-8", "replace").count("#EXTINF") if data else 0

    def made_since(self, t: float) -> bool:
        try:
            return any(p.stat().st_mtime >= t for p in self.out.glob("s*.ts"))
        except OSError:
            return False

    def video_ready(self) -> bool:
        return self.segments() >= SEGMENTS_READY

    def inputs_ready(self) -> bool:
        """gst: the screens asked for show pictures (the worker says so); the backdrop alone is no new video."""
        return self.engine != "gst" or all(self.states[i] in ("playing", "ended") for i in self.need
                                           if i < len(self.states))

    def ready(self) -> bool:
        return self.video_ready() and self.inputs_ready()

    def public(self, base_url: str) -> dict:
        out = {"id": self.id, "url": f"{base_url}/api/app/v1/compose/{self.token}/index.m3u8", "encoder": self.mode,
               "ready": self.ready(), "since": round(self.started, 1), "error": self.error,
               "layout": self.opts["layout"], "backdrop": self.opts["backdrop"], "audio": self.opts["audio"],
               "engine": self.engine, "live": self.engine == "gst"}
        if self.engine == "gst":
            out["tracks"] = ["both", "1", "2"]      # the sound tracks in the video, in order
            out["inputs"] = [{"state": self.states[i], "error": self.errors[i]} for i in range(len(self.inputs))]
        return out


class Composer:
    """At most one compose at a time; owns the ffmpeg and its folder.

    A change (the layout, the sound, another channel) is a *new* compose with a new URL. The old one keeps running
    and keeps answering its URL until the new one has pictures: the TV plays the old video the whole time and only
    changes over when the new one is ready. If the new one fails, the old one stays (nothing changes on the TV).
    """

    def __init__(self, base: str | None = None):
        self.base = Path(base or os.path.join(tempfile.gettempdir(), "berrie-compose"))
        self.current: Compose | None = None
        self.retiring: list[Compose] = []      # the replaced ones: they still answer their URL for a while
        self._lock = asyncio.Lock()
        self._watch: asyncio.Task | None = None

    def by_token(self, token: str) -> Compose | None:
        for c in [self.current] + self.retiring:
            if c and not c.stopped and secrets.compare_digest(c.token, token):
                return c
        return None

    async def start(self, who: str, inputs: list[dict], opts: dict, replace: str = "", label: str = "",
                    inplace: bool = False) -> Compose:
        """A new compose, or (inplace, a running gst one of the same TV) the same one changed: then `c.same` is
        True and `c.changed` the screens that got a new input."""
        async with self._lock:
            c = self.current
            if (inplace and c and not c.stopped and c.engine == "gst" and (replace == c.id or who == c.who)
                    and c.proc is not None and c.proc.returncode is None):
                c.changed = await c.apply(inputs, opts)
                c.same = True
                return c
            if c and not c.stopped:
                if replace != c.id and who != c.who:
                    since = time.strftime("%H:%M", time.localtime(c.started))
                    raise ComposeError("COMPOSE_BUSY", f"This server already combines two screens (since {since}"
                                       f"{', for ' + c.label if c.label else ''}). Only one at a time.", 409)
                # the old one keeps playing: it is stopped when the new one works (or the idle loop finds it)
                self.retiring.append(c)
            c = Compose(who, inputs, opts, self.base, label)
            c.same, c.changed = False, [0, 1]
            want = engine()
            if want == "gst" or (want == "auto" and await asyncio.to_thread(gst_ok)):
                c.engine = "gst"
            self.current = c
            c.task = asyncio.create_task(self._supervise(c))
            if self._watch is None or self._watch.done():
                self._watch = asyncio.create_task(self._idle_loop())
            return c

    async def settle(self, c: Compose, ok: bool) -> Compose | None:
        """The new video works: the old one stops (the TV has changed over). It does not: the old one takes over again
        and the new one goes, so the TV keeps the picture it had. Returns the one that keeps playing."""
        async with self._lock:
            if ok:
                return None
            kept = None
            if self.current is c:
                self.current = None
                for old in reversed(self.retiring):      # the one the TV was watching is the last one
                    self.current = old
                    self._forget(old)
                    kept = old
                    break
            await self._stop(c)
            return kept

    async def wait_ready(self, c: Compose, timeout: float = READY_WAIT) -> bool:
        """True when the new video has segments and (gst) its screens play. A fallback to another encoder mode gives
        it up to MODE_GRACE more (within the Pi's 50 s). With no old video to keep, a video whose screen is still loading
        counts when the time is up (the TV shows "Loading…" on that half)."""
        t0 = time.monotonic()
        while not c.stopped:
            now = time.monotonic()
            end = min(t0 + timeout + MODE_GRACE, max(t0 + timeout, c.attempt_at + min(timeout, MODE_GRACE)))
            if now >= end:
                break
            if c.ready():
                return True
            if c.task is not None and c.task.done():
                break                                # it gave up
            await asyncio.sleep(0.1)
        if c.ready():
            return True
        old = self.current is c and any(not o.stopped for o in self.retiring)
        return not old and not c.stopped and c.video_ready()

    async def stop(self, cid: str = "") -> bool:
        async with self._lock:
            c = self.current
            if not c or c.stopped or (cid and cid != c.id):
                # it may be a replaced one (the TV still has its old URL)
                for old in list(self.retiring):
                    if not old.stopped and (not cid or cid == old.id):
                        await self._stop(old)
                        self._forget(old)
                        return True
                return False
            await self._stop(c)
            for old in list(self.retiring):
                await self._stop(old)
                self._forget(old)
            return True

    def _forget(self, c: Compose) -> None:
        """Take a compose off the retired list (the idle loop may have taken it off already)."""
        if c in self.retiring:
            self.retiring.remove(c)

    async def close(self) -> None:
        if self._watch:
            self._watch.cancel()
        for c in [self.current] + list(self.retiring):
            if c:
                await self._stop(c)
        self.retiring.clear()

    async def _stop(self, c: Compose) -> None:
        if c.engine == "gst" and not c.stopped and c.proc is not None and c.proc.returncode is None:
            if await c.send({"op": "stop"}):
                try:
                    await asyncio.wait_for(c.proc.wait(), 3)
                except asyncio.TimeoutError:
                    pass
        c.stopped = True
        if c.proc and c.proc.returncode is None:
            try:
                c.proc.terminate()
                await asyncio.wait_for(c.proc.wait(), 5)
            except (ProcessLookupError, asyncio.TimeoutError):
                try:
                    c.proc.kill()
                except ProcessLookupError:
                    pass
        if c.task and not c.task.done() and c.task is not asyncio.current_task():
            c.task.cancel()
        shutil.rmtree(c.dir, ignore_errors=True)
        logger.info("compose-stop id=%s runs=%d encoder=%s", c.id, c.runs, c.mode)

    async def _idle_loop(self) -> None:
        while True:
            await asyncio.sleep(IDLE_CHECK)
            now = time.time()
            # a replaced compose: the TV still fetches its URL until it has the new one; after that it stops
            for old in list(self.retiring):
                if old.stopped:
                    async with self._lock:
                        self._forget(old)
                    continue
                seen = old.last_fetch or 0
                if (seen and now - seen > IDLE_STOP) or (not seen and now - old.started > FIRST_FETCH):
                    logger.info("compose-idle-old id=%s", old.id)
                    async with self._lock:
                        self._forget(old)
                    await self._stop(old)
            c = self.current
            if not c or c.stopped:
                continue
            seen = c.last_fetch or 0
            if (seen and now - seen > IDLE_STOP) or (not seen and now - c.started > FIRST_FETCH):
                logger.info("compose-idle id=%s", c.id)
                await self.stop(c.id)

    async def _supervise(self, c: Compose) -> None:
        if c.engine == "gst":
            if await self._supervise_gst(c) or c.stopped:
                return
            # it made nothing at all: ffmpeg in the same compose (same URL), and new ones use it for a while
            logger.warning("compose-gst-fallback id=%s to ffmpeg", c.id)
            _GST["until"] = time.time() + GST_BROKEN_FOR
            for _b, folder, _k in c.parts:
                shutil.rmtree(folder, ignore_errors=True)
            c.parts, c.out = [], c.dir
            c.engine, c.error = "ffmpeg", ""
            c.attempt_at = time.monotonic()
        await self._supervise_ffmpeg(c)

    async def _supervise_gst(self, c: Compose) -> bool:
        """The GStreamer worker (app/gst_compose.py): GPU first, then software. A worker that ends after it made
        video is started again (the same folder, the same URL). False: GStreamer made nothing (use ffmpeg)."""
        modes = ["va", "software"] if vaapi_ok() else ["software"]
        mode_i, fails, ever = 0, 0, False
        while not c.stopped:
            mode = modes[mode_i]
            c.mode = "vaapi" if mode == "va" else "software"
            out = c.new_part()                 # its own folder: the TV's numbers go on (rewrite_playlist)
            wall0, t0 = time.time(), time.monotonic()
            c.runs += 1
            logger.info("compose-run id=%s run=%d engine=gst encoder=%s layout=%s audio=%s", c.id, c.runs, c.mode,
                        c.opts["layout"], c.opts["audio"])
            try:
                c.proc = await asyncio.create_subprocess_exec(
                    gst_python(), "-u", str(GST_WORKER), "--out", str(out), "--mode", mode,
                    stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
                    env=gst_env())
            except OSError as exc:
                c.error = f"GStreamer did not start ({type(exc).__name__})"
                return ever
            await c.send_all()

            async def errs(proc=c.proc):
                assert proc.stderr is not None
                async for raw in proc.stderr:
                    line = mask(raw.decode("utf-8", "replace").rstrip())
                    if line:
                        c.tail.append(line)

            async def watchdog(proc=c.proc, wall0=wall0):
                await asyncio.sleep(FIRST_SEGMENT)
                if proc.returncode is None and not c.made_since(wall0):
                    c.tail.append("no video after %.0f s" % FIRST_SEGMENT)
                    proc.kill()

            side = [asyncio.create_task(errs()), asyncio.create_task(watchdog())]
            assert c.proc.stdout is not None
            async for raw in c.proc.stdout:
                try:
                    ev = json.loads(raw)
                except ValueError:
                    continue
                if isinstance(ev, dict):
                    c.on_event(ev)
            rc = await c.proc.wait()
            for t in side:
                t.cancel()
            if c.stopped:
                break
            made = c.made_since(wall0)
            ever = ever or made
            logger.warning("compose-exit id=%s rc=%s engine=gst encoder=%s after=%.0fs made=%s last=%s", c.id, rc,
                           c.mode, time.monotonic() - t0, made, (c.tail[-1] if c.tail else "")[:200])
            fails = 0 if made and time.monotonic() - t0 > 30 else fails + 1
            if not made and mode_i + 1 < len(modes):
                mode_i += 1
                c.attempt_at = time.monotonic()
                continue
            if not ever:
                return False
            if fails >= MAX_FAILS:
                c.error = (c.tail[-1] if c.tail else f"GStreamer ended ({rc})")[:300]
                break
            await asyncio.sleep(RETRY_DELAY)
        if not c.stopped and c.error:
            logger.warning("compose-gave-up id=%s why=%s", c.id, c.error)
        return True

    async def _supervise_ffmpeg(self, c: Compose) -> None:
        modes = ["vaapi", "software"] if vaapi_ok() else ["software"]
        mode_i, fails, silent = 0, 0, set()
        while not c.stopped:
            c.mode = modes[mode_i]
            cmd = build_command(c.inputs, c.opts, c.mode, str(c.dir), tuple(sorted(silent)))
            wall0 = time.time()
            c.runs += 1
            t0 = time.monotonic()
            logger.info("compose-run id=%s run=%d encoder=%s layout=%s audio=%s", c.id, c.runs, c.mode,
                        c.opts["layout"], c.opts["audio"])
            try:
                c.proc = await asyncio.create_subprocess_exec(*cmd, stdin=asyncio.subprocess.DEVNULL,
                                                              stdout=asyncio.subprocess.DEVNULL,
                                                              stderr=asyncio.subprocess.PIPE)
            except OSError as exc:
                c.error = f"ffmpeg did not start ({type(exc).__name__})"
                break
            assert c.proc.stderr is not None
            async for raw in c.proc.stderr:
                line = mask(raw.decode("utf-8", "replace").rstrip())
                if line:
                    c.tail.append(line)
            rc = await c.proc.wait()
            if c.stopped:
                break
            text = "\n".join(c.tail)
            made = c.made_since(wall0)
            logger.warning("compose-exit id=%s rc=%s encoder=%s after=%.0fs made=%s last=%s", c.id, rc, c.mode,
                           time.monotonic() - t0, made, (c.tail[-1] if c.tail else "")[:200])
            missing = re.findall(r"Stream specifier ':a:0' in filtergraph description .*?\[(\d+):a:0\]", text) \
                or re.findall(r"\[(\d+):a:0\].*matches no streams", text)
            if missing:
                silent |= {int(x) for x in missing}
                continue
            if made and time.monotonic() - t0 > 30:
                fails = 0
            else:
                fails += 1
            hw = re.search(r"vaapi|VAAPI|hwaccel|hwupload|hwdownload|Impossible to convert|Failed to (create|init)", text)
            opening = re.search(r"Error opening input|Server returned|Connection refused|timed out", text)
            if c.mode == "vaapi" and (hw or (fails >= 3 and not opening)) and mode_i + 1 < len(modes):
                mode_i += 1
                logger.warning("compose-fallback id=%s to software", c.id)
                continue
            if fails >= MAX_FAILS:
                c.error = (c.tail[-1] if c.tail else f"ffmpeg ended ({rc})")[:300]
                break
            await asyncio.sleep(RETRY_DELAY)
        if not c.stopped and c.error:
            logger.warning("compose-gave-up id=%s why=%s", c.id, c.error)


# ---- the App API (this server as the partner; the owner may use it too) --------------------------------------------

def _loopback() -> str:
    from .main import LISTEN_HOST, LISTEN_PORT
    host = LISTEN_HOST if LISTEN_HOST not in ("", "0.0.0.0", "::") else "127.0.0.1"
    return f"http://{host}:{LISTEN_PORT}"


async def resolve_input(request, side: dict) -> dict:
    """One input of a compose: {"url": ..., "live": bool, "offset": s} (made by the leading server),
    {"channel": id} (a channel of this server) or {"recording": id, "offset": s, "at": unix} (a recording here)."""
    if not isinstance(side, dict):
        raise ComposeError("BAD_INPUT", "Each screen needs a channel, a recording or a URL")
    out = await _resolve(request, side)
    out["seek"] = bool(side.get("seek"))         # a jump in this screen: a new input even when it is the same
    return out


async def _resolve(request, side: dict) -> dict:
    from urllib.parse import quote
    from . import app_api
    offset = max(0.0, app_api._float(side.get("offset"), 0.0))
    if side.get("url"):
        url = str(side["url"])
        if not url.startswith(("http://", "https://")) or len(url) > 4000:
            raise ComposeError("BAD_INPUT", "Only http(s) URLs can be combined")
        key = str(side.get("key") or "")[:80] or url   # the leading server's name for it (its links change)
        return {"src": url, "live": bool(side.get("live")), "offset": 0.0 if side.get("live") else offset,
                "hls": bool(side.get("hls")), "key": key}
    db_path = app_api._db_path(request)
    if side.get("channel") is not None:
        from .main import make_live_token
        cid = app_api._int(side.get("channel"))
        channel = await request.config_dict["channels"].get(cid) if cid is not None else None
        allowed = app_api._allowed_ids(request["viewer"])
        if not channel or not channel.get("enabled") or (allowed and cid not in allowed):
            raise ComposeError("CHANNEL_NOT_ALLOWED", "This channel is not available here", 403)
        value, _ = make_live_token(db_path, request["viewer"]["id"], channel["slug"])
        conn = await request.config_dict["connections"].get(channel["connection_id"])
        return {"src": f"{_loopback()}/live/{quote(channel['slug'], safe='')}.m3u8?lk={quote(value)}", "live": True,
                "offset": 0.0, "hls": looks_hls(channel, conn), "key": f"ch:{cid}"}
    if side.get("recording") is not None:
        rid = app_api._int(side.get("recording"))
        rec = await request.config_dict["recordings"].get(rid) if rid is not None else None
        if not rec or not (rec["viewer_id"] == request["viewer"]["id"] or app_api._is_manager(request)):
            raise ComposeError("NOT_FOUND", "No such recording here", 404)
        path = Path(rec["local_path"]) if rec.get("local_path") else None
        dev = request["device"]["id"]
        if rec["status"] == "completed" and path and path.is_file():
            # ffmpeg reads the file from the second; GStreamer from the byte of that second over HTTP (a recording's
            # timestamps are not always usable for a seek; the apps jump by byte too, split.skip_byte)
            from .split import skip_byte
            byte = skip_byte(offset, float(rec.get("end_at") or 0) - float(rec.get("start_at") or 0),
                             path.stat().st_size)
            pairs = [("skip", str(byte))] if byte else []
            sub = f"/recordings/{rec['id']}/file"
            exp = int(time.time()) + app_api.MEDIA_LINK_TTL
            sig = app_api._link_sig(db_path, app_api._link_canonical(sub, pairs, dev, exp))
            qs = "&".join([f"{k}={quote(v)}" for k, v in pairs] + [f"dev={dev}", f"exp={exp}", f"sig={sig}"])
            alt = {"src": f"{_loopback()}/api/app/v1{sub}?{qs}", "live": False, "offset": 0.0 if byte else offset}
            return {"src": str(path), "live": False, "offset": offset, "key": f"rec:{rec['id']}", "alt": alt}
        if rec["status"] == "recording":
            at = app_api._float(side.get("at"), 0.0)
            sub = f"/recordings/{rec['id']}/live"
            pairs = [("from", "start")] if side.get("start") else [("at", f"{at:.1f}")] if at > 0 else []
            exp = int(time.time()) + app_api.MEDIA_LINK_TTL
            sig = app_api._link_sig(db_path, app_api._link_canonical(sub, pairs, dev, exp))
            qs = "&".join([f"{k}={quote(v)}" for k, v in pairs] + [f"dev={dev}", f"exp={exp}", f"sig={sig}"])
            return {"src": f"{_loopback()}/api/app/v1{sub}?{qs}", "live": False, "offset": 0.0,
                    "key": f"reclive:{rec['id']}"}
        raise ComposeError("NOT_ON_SERVER", "This recording is not on this server (any more)", 404)
    raise ComposeError("BAD_INPUT", "Each screen needs a channel, a recording or a URL")


def _composer(request) -> Composer:
    return request.config_dict["composer"]


async def _base_url(request) -> str:
    from . import app_api
    public = await app_api._public_url(request)
    if public:
        return public
    scheme = (request.headers.get("X-Forwarded-Proto") or request.scheme or "http").split(",")[0].strip()
    return f"{scheme}://{request.host}"


async def app_compose_start(request):
    """POST /compose/start {"inputs": [a, b], "layout", "big", "backdrop", "audio", "sel", "colors", "who",
    "label", "replace", "wait", "inplace", "tracks"} -> {"id", "url", "encoder", "ready", "engine", "live",
    "inputs"?, "tracks"?, "same"?, "changed"?}. Owner / partner token only. An input may say "seek": true (a jump)
    and "key" (the leading server's stable name for a URL input)."""
    from aiohttp import web
    from . import app_api
    if not app_api._is_manager(request):
        return app_api._error("FORBIDDEN", "Only the owner or the partner server can combine screens", 403)
    try:
        body = await request.json()
    except ValueError:
        body = None
    if not isinstance(body, dict) or not isinstance(body.get("inputs"), list) or len(body["inputs"]) != 2:
        return app_api._error("BAD_INPUT", "Two inputs are needed", 400)
    try:
        inputs = [await resolve_input(request, x) for x in body["inputs"]]
        who = f"dev{request['device']['id']}:{str(body.get('who') or '')[:60]}"
        c = await _composer(request).start(who, inputs, clean_options(body), str(body.get("replace") or ""),
                                           str(body.get("label") or "")[:60], inplace=bool(body.get("inplace")))
    except ComposeError as exc:
        return app_api._error(exc.code, exc.message, exc.status)
    if getattr(c, "same", False):
        # the same video, changed while it plays: wait a moment for a new screen's first pictures
        logger.info("compose-change id=%s layout=%s backdrop=%s audio=%s changed=%s", c.id, c.opts["layout"],
                    c.opts["backdrop"], c.opts["audio"], ",".join(str(i) for i in c.changed) or "-")
        if c.changed and body.get("wait", True):
            await c.wait_inputs(c.changed)
        out = c.public(await _base_url(request))
        out.update(same=True, changed=c.changed)
        return web.json_response(out)
    logger.info("compose-start id=%s who=%s layout=%s backdrop=%s audio=%s kinds=%s", c.id, who, c.opts["layout"],
                c.opts["backdrop"], c.opts["audio"],
                ",".join("live" if i["live"] else "file" for i in inputs))
    if body.get("wait", True):
        ready = await _composer(request).wait_ready(c)
        if not ready:
            # the new video did not come: the one that was playing stays (the TV keeps its picture)
            kept = await _composer(request).settle(c, False)
            if kept is not None:
                out = kept.public(await _base_url(request))
                out.update(kept=True, failed=c.error or "the new video did not come")
                logger.warning("compose-failed id=%s why=%s keeping=%s", c.id, c.error or "no picture", kept.id)
                return web.json_response(out)
            return app_api._error("COMPOSE_FAILED",
                                  f"Combining did not start: {c.error or 'no picture from the combined video'}", 502)
    return web.json_response(c.public(await _base_url(request)))


async def app_compose_stop(request):
    """POST /compose/stop {"id"?}: stop it (the id given, or whatever runs)."""
    from aiohttp import web
    from . import app_api
    if not app_api._is_manager(request):
        return app_api._error("FORBIDDEN", "Only the owner or the partner server can stop it", 403)
    try:
        body = await request.json()
    except ValueError:
        body = {}
    cid = str((body or {}).get("id") or "") if isinstance(body, dict) else ""
    return web.json_response({"stopped": await _composer(request).stop(cid)})


async def app_compose_status(request):
    from aiohttp import web
    from . import app_api
    if not app_api._is_manager(request):
        return app_api._error("FORBIDDEN", "Owner or partner only", 403)
    c = _composer(request).current
    if not c or c.stopped:
        return web.json_response({"active": False, "vaapi": vaapi_ok()})
    out = c.public(await _base_url(request))
    out.update(active=True, who=c.who, runs=c.runs, vaapi=vaapi_ok(), gst=_GST["ok"])
    return web.json_response(out)


async def app_compose_output(request):
    """GET /compose/<token>/index.m3u8 and its segments: no header (a TV's <video>); the token is the key."""
    from aiohttp import web
    token, name = request.match_info["token"], request.match_info["name"]
    c = _composer(request).by_token(token) if TOKEN.match(token) and NAME.match(name) else None
    if c is None:
        return web.json_response({"error": {"code": "NOT_FOUND", "message": "This combined video has ended"}},
                                 status=404)
    c.last_fetch = time.time()
    data = None
    if name == "index.m3u8":
        end = time.monotonic() + 20
        while not c.video_ready() and time.monotonic() < end and not c.stopped and not c.error:
            await asyncio.sleep(0.3)
            c.last_fetch = time.time()
        data = await asyncio.to_thread(c.playlist)
    else:
        try:
            data = await asyncio.to_thread(c.segment_path(name).read_bytes)
        except OSError:
            data = None
    if data is None:
        return web.json_response({"error": {"code": "NOT_FOUND", "message": "Not (yet) there"}}, status=404)
    kind = "application/vnd.apple.mpegurl" if name.endswith(".m3u8") else "video/mp2t"
    return web.Response(body=data, headers={"Content-Type": kind, "Cache-Control": "no-cache, no-store"})


OUTPUT_PATH = re.compile(r"^/compose/[A-Za-z0-9_-]{16,64}/(index\.m3u8|s\d{5}\.ts)$")


def routes(r) -> None:
    r.add_post("/compose/start", app_compose_start)
    r.add_post("/compose/stop", app_compose_stop)
    r.add_get("/compose/status", app_compose_status)
    r.add_get(r"/compose/{token:[A-Za-z0-9_-]{16,64}}/{name}", app_compose_output)
