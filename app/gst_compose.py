#!/usr/bin/env python3
"""The live compositor of the TV's split screen (docs/PARTNER.md "Split screen on the TV"): a GStreamer process.

app/compose.py starts one of these per combined video (`python3 app/gst_compose.py --out DIR --mode va|software`)
and talks to it over stdin/stdout, one JSON object per line. It runs on its own (no imports from the app) with
the system's python3 and PyGObject.

The output pipeline runs from start to end of the session and never restarts: live backdrop + two screen areas
(compositor, 1920x1080 50 fps H.264 on the GPU, or x264 25 fps) and three sound tracks (the mix, screen 1,
screen 2) in MPEG-TS, written as HLS (2 s segments, `index.m3u8` + `s00000.ts` …). Each input is a separate
pipeline (uridecodebin3 → appsink + interaudiosink); the output gets its pictures (appsrc; on the GPU they stay
GPU memory) and its sound (interaudiosrc: silence when there is none).
So an input can be stopped, replaced, fail or reconnect while the other screen and the output go on: its area
shows the backdrop and "Loading…" / "Reconnecting…" until its new pictures come.

Commands (stdin):
  {"op": "input", "slot": 0|1, "src": path|URL|"test:<pattern>:<freq>[:<frames>]", "live": bool, "offset": s,
   "req": n}                                     n comes back in this slot's events
  {"op": "clear", "slot": 0|1, "req": n}
  {"op": "layout", "rects": [{left, top, width, height}, {…}], "small": [bool, bool],
   "backdrop": "black"|"theme"|"clubs"|"score"|"info"|"blur", "colors": ["#rrggbb", …], "sel": 0|1}
  {"op": "audio", "volumes": [v0, v1]}           the mix track (track 1): screen 1 and screen 2 volume
  {"op": "status"}  {"op": "stop"}
Events (stdout): {"ev": "started", "encoder"}, {"ev": "input", "slot", "state": loading|playing|reconnecting|
ended|failed|empty, "gen", "req", "error"?}, {"ev": "status", …}, {"ev": "fatal", "error"}, {"ev": "stopped"}.

Nothing written to stdout or stderr contains a URL path or query (tokens, provider logins): URLs are masked.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import threading
import time

import gi

gi.require_version("Gst", "1.0")
from gi.repository import GLib, Gst  # noqa: E402

W, H = 1920, 1080
BD_W, BD_H = 192, 108                  # the backdrop is drawn small and scaled up once per change
LABEL_W, LABEL_H = 520, 100
PROG = ",interlace-mode=progressive,pixel-aspect-ratio=1/1"   # what the compositor's pads ask for (caps must match)
OPEN_WAIT = 25.0                       # an input without a first picture this long is opened again
LOST_AFTER = 1.5                       # no new picture from a playing input this long: "Reconnecting…"
RETRY = (1.0, 2.0, 3.0, 5.0, 8.0, 10.0)
SEEK_TRIES = 20                        # a recording's seek that keeps failing: it plays from where it is
LANGS = ("mul", "qaa", "mis")          # the mix, screen 1, screen 2 (ISO 639-2 codes GStreamer knows)
TRACK_NAMES = ("Both screens", "Screen 1", "Screen 2")
_URL = re.compile(r"((?:https?|rtsp|udp|file)://[^/\s'\"]*)[^\s'\"]*")


def mask(text) -> str:
    return _URL.sub(lambda m: m.group(1) + "/…", str(text or ""))


def emit(**ev) -> None:
    try:
        sys.stdout.write(json.dumps(ev) + "\n")
        sys.stdout.flush()
    except (BrokenPipeError, ValueError):
        pass


def log(msg: str) -> None:
    try:
        sys.stderr.write(mask(msg) + "\n")
        sys.stderr.flush()
    except (BrokenPipeError, ValueError):
        pass


def _hex(c: str) -> tuple[int, int, int]:
    c = c.lstrip("#")
    return int(c[0:2], 16), int(c[2:4], 16), int(c[4:6], 16)


def gradient_colors(kind: str, colors: list) -> list[str]:
    """The same colours as app/compose.py's ffmpeg backdrop."""
    if kind in ("score", "info"):
        return ["#0b1020", "#05070d"]
    if kind == "clubs":
        return [colors[0] if colors else "#0670b3", "#05070d", colors[1] if len(colors) > 1 else "#ef3b2f"]
    if kind in ("theme", "blur"):
        return [colors[0] if colors else "#ef3b2f", "#05070d", colors[1] if len(colors) > 1 else "#0670b3"]
    return ["#000000", "#000000"]


def backdrop_rgb(kind: str, colors: list, w: int = BD_W, h: int = BD_H) -> bytes:
    """A small RGB picture of the backdrop: diagonal (theme), left-right (clubs), top-bottom (score/info)."""
    stops = [_hex(c) for c in gradient_colors(kind, colors)]
    n = len(stops) - 1
    out = bytearray(w * h * 3)
    for y in range(h):
        for x in range(w):
            if kind == "clubs":
                t = x / (w - 1)
            elif kind in ("score", "info"):
                t = y / (h - 1)
            else:
                t = (x / (w - 1) + y / (h - 1)) / 2
            k = min(int(t * n), n - 1)
            f = t * n - k
            a, b = stops[k], stops[k + 1]
            i = (y * w + x) * 3
            out[i] = int(a[0] + (b[0] - a[0]) * f)
            out[i + 1] = int(a[1] + (b[1] - a[1]) * f)
            out[i + 2] = int(a[2] + (b[2] - a[2]) * f)
    return bytes(out)


def _make(factory: str, name: str | None = None, **props):
    el = Gst.ElementFactory.make(factory, name)
    if el is None:
        raise RuntimeError(f"GStreamer element {factory} is missing")
    for k, v in props.items():
        el.set_property(k.rstrip("_").replace("_", "-"), v)
    return el


def _caps(s: str):
    return _make("capsfilter", caps=Gst.Caps.from_string(s))


def _chain(bin_, *els):
    for e in els:
        bin_.add(e)
    for a, b in zip(els, els[1:]):
        if not a.link(b):
            raise RuntimeError(f"cannot link {a.get_name()} to {b.get_name()}")
    return els


# ---- one input: its own pipeline -------------------------------------------------------------------------------

class Input:
    def __init__(self, worker: "Worker", slot: int, spec: dict, gen: int):
        self.w, self.slot, self.spec, self.gen = worker, slot, spec, gen
        self.pipe = Gst.Pipeline.new(f"in{slot}g{gen}")
        if worker.va_context is not None:      # the output's GPU display: its pictures stay on the GPU
            self.pipe.set_context(worker.va_context)
        self.aname = worker.channel(slot, "a")
        self.first_frame = 0.0
        self.last_frame = 0.0
        self.started = time.monotonic()
        off = float(spec.get("offset") or 0)
        self.seeked = not (off > 0 and not spec.get("live"))    # True: no seek needed
        self.seek_busy = False                 # a seek is asked of the main loop
        self.seek_tries = 0
        self.pos = -1.0                        # the stream time of its first picture shown (s; -1: none yet)
        self.dead = False
        self.has_video = self.has_audio = False
        self._build()

    # the two ends that are always the same
    def _video_end(self):
        # every input reaches the output in the same format (a change of size there stalls the GPU compositor):
        # deinterlaced, scaled with borders; each picture is handed to the output as it comes (appsink → appsrc)
        els = [_make("queue", max_size_buffers=8, max_size_time=0, max_size_bytes=0)]
        if self.w.mode == "va":
            # on the GPU, and it stays there; clocksync plays it at its own speed
            els += [_make("vadeinterlace"), _make("vapostproc", add_borders=True), _caps(self.w.input_caps),
                    _make("clocksync")]
        else:
            els += [_make("deinterlace", method=4), _make("videoscale", add_borders=True), _make("videoconvert"),
                    _caps(self.w.input_caps)]
        sink = _make("appsink", sync=self.w.mode != "va", max_buffers=2, drop=True, emit_signals=True,
                     enable_last_sample=False, qos=False, async_=False)
        sink.set_property("max-lateness", -1)
        sink.connect("new-sample", self._on_sample)
        els.append(sink)
        _chain(self.pipe, *els)
        for e in els:
            e.sync_state_with_parent()
        return els[0]

    def _audio_end(self):
        els = [_make("queue", max_size_buffers=0, max_size_time=2 * Gst.SECOND, max_size_bytes=0),
               _make("audioconvert"), _make("audioresample"),
               _caps("audio/x-raw,format=S16LE,rate=48000,channels=2,layout=interleaved"),
               _make("interaudiosink", channel=self.aname, sync=True, async_=False)]
        _chain(self.pipe, *els)
        for e in els:
            e.sync_state_with_parent()
        return els[0]

    def _build(self):
        src = str(self.spec.get("src") or "")
        if src.startswith("test:"):             # tests and checks: a live test picture and tone
            parts = (src.split(":") + ["", "", ""])[1:4]
            v = _make("videotestsrc", is_live=True, pattern=parts[0] or "smpte")
            num = int(parts[2]) if parts[2].isdigit() else -1
            if num > 0:
                v.set_property("num-buffers", num)
            vc = _caps("video/x-raw,width=1280,height=720,framerate=25/1")
            a = _make("audiotestsrc", is_live=True, freq=float(parts[1] or 440), volume=0.2)
            _chain(self.pipe, v, vc)
            self.pipe.add(a)
            vc.link(self._video_end())
            a.link(self._audio_end())
            self.has_video = self.has_audio = True
            self.live = True
        else:
            uri = src if "://" in src else Gst.filename_to_uri(os.path.abspath(src))
            dec = _make("uridecodebin3", uri=uri)
            try:
                dec.set_property("buffer-duration", 3 * Gst.SECOND)
            except TypeError:
                pass
            dec.connect("pad-added", self._on_pad)
            self.pipe.connect("deep-element-added", self._on_element)
            self.pipe.add(dec)
            self.live = bool(self.spec.get("live"))
        bus = self.pipe.get_bus()
        bus.add_signal_watch()
        bus.connect("message", self._on_message)

    @staticmethod
    def _on_element(_bin, _sub, el):
        """Provider B answers a playlist refresh with 403 now and then (and 200 a second later): the HLS demuxer
        retries a few times on its own (its segments keep playing) before the screen counts as dropped."""
        f = el.get_factory()
        if f is not None and f.get_name() in ("hlsdemux2", "dashdemux2"):
            for k, v in (("max-retries", 6), ("retry-backoff-factor", 0.5), ("retry-backoff-max", 4.0)):
                try:
                    el.set_property(k, v)
                except TypeError:
                    pass

    def _on_pad(self, _dec, pad):
        caps = pad.get_current_caps() or pad.query_caps(None)
        name = caps.get_structure(0).get_name() if caps and caps.get_size() else ""
        if name.startswith("video/") and not self.has_video:
            self.has_video = True
            sink = self._video_end()
        elif name.startswith("audio/") and not self.has_audio:
            self.has_audio = True
            sink = self._audio_end()
        else:                                   # a second sound, subtitles, data: not used
            sink = _make("fakesink", sync=False)
            self.pipe.add(sink)
            sink.sync_state_with_parent()
        target = sink.get_static_pad("sink")
        if pad.link(target) != Gst.PadLinkReturn.OK:
            log(f"input {self.slot}: cannot link {name}")

    def _on_sample(self, sink):
        sample = sink.emit("pull-sample")
        if sample is None or self.dead:
            return Gst.FlowReturn.OK
        if not self.seeked:
            # a recording from its position: the seek works once the video branch is linked and has data (this
            # picture proves it); the pictures before the seek are not shown
            if not self.seek_busy:
                self.seek_busy = True
                GLib.idle_add(self._seek)
            return Gst.FlowReturn.OK
        now = time.monotonic()
        self.last_frame = now
        if not self.first_frame:
            self.first_frame = now
            buf, seg = sample.get_buffer(), sample.get_segment()
            if buf is not None and seg is not None and buf.pts != Gst.CLOCK_TIME_NONE:
                st = seg.to_stream_time(Gst.Format.TIME, buf.pts)
                if st != Gst.CLOCK_TIME_NONE and st >= 0:
                    self.pos = st / Gst.SECOND
            GLib.idle_add(self.w.input_playing, self)
        self.w.push_picture(self, sample.get_buffer())
        return Gst.FlowReturn.OK

    def _on_message(self, _bus, msg):
        if self.dead:
            return
        t = msg.type
        if t == Gst.MessageType.ERROR:
            err, _dbg = msg.parse_error()
            self.w.input_failed(self, mask(err.message))
        elif t == Gst.MessageType.EOS:
            self.w.input_ended(self)

    def _seek(self):
        """(main loop) Seek to the recording's position; only a seek that worked counts, else the next picture tries
        again (a few times, then it plays from where it is rather than not at all)."""
        if self.dead or self.seeked:
            return False
        off = float(self.spec.get("offset") or 0)
        ok = self.pipe.seek_simple(Gst.Format.TIME, Gst.SeekFlags.FLUSH | Gst.SeekFlags.KEY_UNIT,
                                   int(off * Gst.SECOND))
        self.seek_tries += 1
        if ok:
            self.seeked = True
        elif self.seek_tries >= SEEK_TRIES:
            log(f"input {self.slot}: the seek to {off:.0f} s did not work; it plays from where it is")
            self.seeked = True
        self.seek_busy = False
        return False

    def start(self):
        # the sinks do not wait for a first picture (async off): PLAYING at once, the seek at the first picture
        if self.pipe.set_state(Gst.State.PLAYING) == Gst.StateChangeReturn.FAILURE:
            GLib.idle_add(self.w.input_failed, self, "the input did not open")

    def stop(self):
        self.dead = True
        pipe = self.pipe
        try:
            pipe.get_bus().remove_signal_watch()
        except Exception:
            pass
        # NULL can block on a stuck HTTP read: do it off the main loop
        threading.Thread(target=lambda: pipe.set_state(Gst.State.NULL), daemon=True).start()

    def played(self) -> float:
        """Seconds of this input shown so far (for a retry from the same point of a recording)."""
        return max(0.0, time.monotonic() - self.first_frame) if self.first_frame else 0.0


# ---- the output: one pipeline for the whole session ------------------------------------------------------------

class Worker:
    def __init__(self, out_dir: str, mode: str):
        self.out, self.mode = out_dir, mode
        self.fps = 50 if mode == "va" else 25
        # the inputs' pictures as the output gets them
        self.input_caps = (f"video/x-raw(memory:VAMemory),format=NV12,width={W},height={H}" if mode == "va" else
                           "video/x-raw,format=NV12,width=1280,height=720")
        self.va_context = None
        self.loop = GLib.MainLoop()
        self.inputs: list[Input | None] = [None, None]
        self.specs: list[dict | None] = [None, None]
        self.state = ["empty", "empty"]
        self.gens = [0, 0]
        self.fails = [0, 0]
        self.played = [False, False]           # this input showed pictures (a drop is "Reconnecting…")
        self.retry_ids = [0, 0]
        self.reqs = [0, 0]                     # the app's number of the last input command per slot (in events)
        self.layout = {"rects": [{"left": 0, "top": 270, "width": 960, "height": 540},
                                 {"left": 960, "top": 270, "width": 960, "height": 540}],
                       "small": [False, False], "backdrop": "theme", "colors": [], "sel": 0}
        self.volumes = [1.0, 0.0]
        self.bd_ok = False                     # the backdrop picture was taken by its appsrc
        self.tag = f"bt{os.getpid()}"
        self.started = False
        self._build()

    def channel(self, slot: int, kind: str) -> str:
        return f"{self.tag}{kind}{slot}"

    # -- building
    def _build(self):
        p = self.pipe = Gst.Pipeline.new("out")
        va = self.mode == "va"
        comp = self.comp = _make("vacompositor" if va else "compositor", "comp", latency=40 * Gst.MSECOND)
        if not va:
            comp.set_property("background", 1)                # black
            comp.set_property("ignore-inactive-pads", True)
        p.add(comp)
        fmt = "NV12" if va else "I420"
        # the backdrop: a small picture, repeated live; the GPU scales it up (software: scaled once per change)
        self.bd_src = _make("appsrc", "bd", is_live=False, format=Gst.Format.TIME, block=False,
                            caps=Gst.Caps.from_string(f"video/x-raw,format=RGB,width={BD_W},height={BD_H},framerate=5/1{PROG}"))
        bw, bh = (BD_W, BD_H) if va else (W, H)
        bd = _chain(p, self.bd_src, _make("videoconvert"), _make("videoscale", method=1),
                    _caps(f"video/x-raw,format={fmt},width={bw},height={bh}{PROG}"),
                    _make("imagefreeze", is_live=True, allow_replace=True), _caps("video/x-raw,framerate=5/1"))
        self.bd_pad = self._comp_pad(bd[-1], 0, {"left": 0, "top": 0, "width": W, "height": H})
        # the blurred picture of the selected screen (backdrop "blur"): a few tiny frames a second, scaled up and
        # darker (va: on the GPU, see-through over the black backdrop; software: videobalance)
        self.blur_sel = _make("input-selector", "blursel", sync_streams=False)
        last = [0]

        def few(_pad, info):                   # 5 pictures a second are enough for a blur
            pts = info.get_buffer().pts
            if last[0] and 0 <= pts - last[0] < Gst.SECOND // 5:
                return Gst.PadProbeReturn.DROP
            last[0] = pts
            return Gst.PadProbeReturn.OK
        self.blur_sel.get_static_pad("src").add_probe(Gst.PadProbeType.BUFFER, few)
        if va:
            blur = _chain(p, self.blur_sel, _make("vapostproc"),
                          _caps("video/x-raw(memory:VAMemory),format=NV12,width=48,height=27"),
                          _make("queue", max_size_buffers=2, leaky=2))
        else:
            blur = _chain(p, self.blur_sel, _make("videoscale"),
                          _make("videoconvert"), _caps("video/x-raw,format=I420,width=48,height=27"),
                          _make("videobalance", brightness=-0.25), _make("videoscale", method=1),
                          _make("videoconvert"), _caps(f"video/x-raw,format={fmt},width={W},height={H}{PROG}"),
                          _make("queue", max_size_buffers=2, leaky=2))
        self.blur_alpha = 0.7 if va else 1.0
        self.blur_pad = self._comp_pad(blur[-1], 1, {"left": 0, "top": 0, "width": W, "height": H}, alpha=0.0)
        # the two screens (fed by the inputs' pipelines) and their "Loading…" boxes
        self.vpads, self.labels, self.lpads, self.blur_in, self.vsrcs = [], [], [], [], []
        for i in range(2):
            src = _make("appsrc", f"v{i}", is_live=True, format=Gst.Format.TIME, block=False, max_buffers=3,
                        leaky_type=2, caps=Gst.Caps.from_string(self.input_caps))
            self.vsrcs.append(src)
            tee = _make("tee", allow_not_linked=True)
            q = _make("queue", max_size_buffers=3, max_size_time=0, max_size_bytes=0, leaky=2)
            _chain(p, src, tee)
            p.add(q)
            tee.link(q)
            self.vpads.append(self._comp_pad(q, 2 + i, self.layout["rects"][i], alpha=0.0))
            bq = _make("queue", max_size_buffers=2, leaky=2)
            p.add(bq)
            tee.link(bq)
            sp = self.blur_sel.request_pad_simple("sink_%u")
            bq.get_static_pad("src").link(sp)
            self.blur_in.append(sp)
            lab = _chain(p, _make("videotestsrc", is_live=True, pattern=2),        # black
                         _caps(f"video/x-raw,width={LABEL_W},height={LABEL_H},framerate=5/1{PROG}"),
                         _make("textoverlay", text="", font_desc="Sans Bold 30", valignment=4, halignment=1,
                               shaded_background=False),
                         _make("videoconvert"), _caps(f"video/x-raw,format={fmt}"))
            self.labels.append(lab[2])
            self.lpads.append(self._comp_pad(lab[-1], 6 + i, self._label_rect(i), alpha=0.0))
        self.blur_sel.set_property("active-pad", self.blur_in[0])
        # video out
        if va:
            enc = [_caps(f"video/x-raw(memory:VAMemory),format=NV12,width={W},height={H},framerate={self.fps}/1"),
                   _make("vah264enc", bitrate=6000, key_int_max=self.fps * 2, b_frames=0, rate_control=2)]
        else:
            enc = [_caps(f"video/x-raw,format=I420,width={W},height={H},framerate={self.fps}/1"),
                   _make("x264enc", speed_preset=3, tune=4, bitrate=5000, key_int_max=self.fps * 2)]
        venc = _chain(p, *enc, _make("h264parse", config_interval=-1),
                      _make("queue", max_size_buffers=0, max_size_time=3 * Gst.SECOND, max_size_bytes=0))
        comp.link(venc[0])
        self.mux = _make("mpegtsmux", "mux")
        sink = _make("hlssink", location=os.path.join(self.out, "s%05d.ts"),
                     playlist_location=os.path.join(self.out, "index.m3u8"), target_duration=2,
                     max_files=14, playlist_length=8)
        _chain(p, self.mux, sink)
        venc[-1].get_static_pad("src").link(self.mux.request_pad_simple("sink_256"))
        # the sound: each screen's sound, and the mix of both
        self.amix = _make("audiomixer", "amix", latency=40 * Gst.MSECOND, ignore_inactive_pads=True)
        p.add(self.amix)
        self.mix_pads = []
        tees = []
        for i in range(2):
            src = _make("interaudiosrc", channel=self.channel(i, "a"))
            tee = _make("tee")
            _chain(p, src, _caps("audio/x-raw,format=S16LE,rate=48000,channels=2,layout=interleaved"), tee)
            tees.append(tee)
            q = _make("queue", max_size_time=Gst.SECOND, max_size_buffers=0, max_size_bytes=0)
            p.add(q)
            tee.link(q)
            mp = self.amix.request_pad_simple("sink_%u")
            q.get_static_pad("src").link(mp)
            mp.set_property("volume", self.volumes[i])
            self.mix_pads.append(mp)
        self._track(self.amix, 0, 257)
        for i in range(2):
            q = _make("queue", max_size_time=Gst.SECOND, max_size_buffers=0, max_size_bytes=0)
            p.add(q)
            tees[i].link(q)
            self._track(q, i + 1, 258 + i)
        bus = p.get_bus()
        bus.add_signal_watch()
        bus.connect("message", self._on_message)

    def _track(self, upstream, n: int, pid: int):
        """One AAC sound track in the TS (its language in the PMT: the TV lists the tracks)."""
        enc = "avenc_aac" if Gst.ElementFactory.find("avenc_aac") else "voaacenc"
        els = [_make("audioconvert"), _make(enc, bitrate=128000), _make("aacparse")]
        if Gst.ElementFactory.find("taginject"):
            els.append(_make("taginject", tags=f'language-code={LANGS[n]},title="{TRACK_NAMES[n]}"'))
        els.append(_make("queue", max_size_buffers=0, max_size_time=3 * Gst.SECOND, max_size_bytes=0))
        _chain(self.pipe, *els)
        upstream.link(els[0])
        els[-1].get_static_pad("src").link(self.mux.request_pad_simple(f"sink_{pid}"))

    def _comp_pad(self, upstream, z: int, rect: dict, alpha: float = 1.0):
        pad = self.comp.request_pad_simple("sink_%u")
        upstream.get_static_pad("src").link(pad)
        pad.set_property("zorder", z)
        pad.set_property("alpha", alpha)
        self._place(pad, rect)
        return pad

    @staticmethod
    def _place(pad, r: dict):
        pad.set_property("xpos", int(r["left"]) // 2 * 2)
        pad.set_property("ypos", int(r["top"]) // 2 * 2)
        pad.set_property("width", max(2, int(r["width"]) // 2 * 2))
        pad.set_property("height", max(2, int(r["height"]) // 2 * 2))

    def _label_rect(self, i: int) -> dict:
        r = self.layout["rects"][i]
        w = min(LABEL_W, int(r["width"]) - 8)
        h = min(LABEL_H, max(40, int(r["height"]) // 4))
        return {"left": r["left"] + (r["width"] - w) / 2, "top": r["top"] + (r["height"] - h) / 2, "width": w,
                "height": h}

    # -- live changes
    def push_backdrop(self):
        """The backdrop picture (imagefreeze repeats it). An appsrc drops what it gets before it runs (NULL): it is
        pushed when the output plays, and again until one was taken."""
        kind, colors = self.layout["backdrop"], self.layout["colors"]
        data = backdrop_rgb(kind if kind != "blur" else "black", colors)
        buf = Gst.Buffer.new_wrapped(data)
        buf.pts = 0
        buf.duration = Gst.CLOCK_TIME_NONE
        self.bd_ok = self.bd_src.emit("push-buffer", buf) == Gst.FlowReturn.OK
        return self.bd_ok

    def apply_layout(self, msg: dict):
        rects = msg.get("rects")
        if isinstance(rects, list) and len(rects) == 2:
            self.layout["rects"] = [{k: float(r.get(k, 0)) for k in ("left", "top", "width", "height")}
                                    for r in rects]
        if isinstance(msg.get("small"), list):
            self.layout["small"] = [bool(x) for x in msg["small"]][:2]
        old_bd = (self.layout["backdrop"], tuple(self.layout["colors"]))
        if msg.get("backdrop"):
            self.layout["backdrop"] = str(msg["backdrop"])
        if isinstance(msg.get("colors"), list):
            self.layout["colors"] = [c for c in msg["colors"] if isinstance(c, str) and re.match(r"^#[0-9a-f]{6}$", c)]
        if msg.get("sel") in (0, 1):
            self.layout["sel"] = msg["sel"]
        for i in range(2):
            self._place(self.vpads[i], self.layout["rects"][i])
            self.vpads[i].set_property("zorder", 3 + i if self.layout["small"][i] else 2)
            self._place(self.lpads[i], self._label_rect(i))
        if self.layout["small"][0] and not self.layout["small"][1]:
            self.vpads[0].set_property("zorder", 4)
            self.vpads[1].set_property("zorder", 2)
        if (self.layout["backdrop"], tuple(self.layout["colors"])) != old_bd or not self.bd_ok:
            self.push_backdrop()
        self.blur_pad.set_property("alpha", self.blur_alpha if self.layout["backdrop"] == "blur" else 0.0)
        self.blur_sel.set_property("active-pad", self.blur_in[self.layout["sel"]])

    def apply_audio(self, msg: dict):
        vols = msg.get("volumes")
        if isinstance(vols, list) and len(vols) == 2:
            self.volumes = [max(0.0, min(2.0, float(v))) for v in vols]
            for i in range(2):
                self.mix_pads[i].set_property("volume", self.volumes[i])

    def push_picture(self, inp: Input, buf) -> None:
        """A picture of an input (its streaming thread): into the output now, stamped with the output's clock."""
        if self.inputs[inp.slot] is not inp:
            return
        clock = self.pipe.get_clock()
        if clock is None:
            return
        b = buf.copy()                         # the same picture (no copy of its memory), our own timestamps
        b.make_writable()
        b.pts = max(0, clock.get_time() - self.pipe.get_base_time())
        b.dts = Gst.CLOCK_TIME_NONE
        b.duration = Gst.CLOCK_TIME_NONE
        self.vsrcs[inp.slot].emit("push-buffer", b)

    def _show(self, slot: int, state: str, error: str = "", **extra):
        self.state[slot] = state
        playing = state == "playing"
        self.vpads[slot].set_property("alpha", 1.0 if playing else 0.0)
        text = {"loading": "Loading…", "reconnecting": "Reconnecting…", "failed": "Not available"}.get(state, "")
        self.labels[slot].set_property("text", text)
        self.lpads[slot].set_property("alpha", 1.0 if text else 0.0)
        ev = {"ev": "input", "slot": slot, "state": state, "gen": self.gens[slot], "req": self.reqs[slot]}
        if error:
            ev["error"] = error[:300]
        ev.update(extra)
        emit(**ev)

    def set_input(self, slot: int, spec: dict | None, keep_state: bool = False):
        old = self.inputs[slot]
        if old is not None:
            old.stop()
            self.inputs[slot] = None
        if self.retry_ids[slot]:
            GLib.source_remove(self.retry_ids[slot])
            self.retry_ids[slot] = 0
        if not keep_state:
            self.fails[slot] = 0
            self.played[slot] = False
        self.specs[slot] = spec
        if spec is None:
            self._show(slot, "empty")
            return
        self.gens[slot] += 1
        if not keep_state:
            self._show(slot, "loading")
        try:
            inp = Input(self, slot, spec, self.gens[slot])
        except Exception as exc:                               # noqa: BLE001: a broken input never stops the output
            self._show(slot, "failed", mask(exc))
            return
        self.inputs[slot] = inp
        inp.start()

    def input_playing(self, inp: Input):
        if self.inputs[inp.slot] is inp:
            self.fails[inp.slot] = 0
            self.played[inp.slot] = True
            self._show(inp.slot, "playing", pos=round(inp.pos, 2))
        return False

    def _retry(self, inp: Input, why: str, state: str):
        slot = inp.slot
        if self.inputs[slot] is not inp:
            return False
        spec = dict(self.specs[slot] or {})
        if not spec.get("live"):                               # a recording: on from where it was
            spec["offset"] = float(spec.get("offset") or 0) + inp.played()
            self.specs[slot] = spec
        inp.stop()
        self.inputs[slot] = None
        self.fails[slot] += 1
        delay = RETRY[min(self.fails[slot] - 1, len(RETRY) - 1)]
        self._show(slot, state, why)

        def again():
            self.retry_ids[slot] = 0
            if self.specs[slot] is not None and self.inputs[slot] is None:
                self.set_input(slot, self.specs[slot], keep_state=True)
            return False
        self.retry_ids[slot] = GLib.timeout_add(int(delay * 1000), again)
        return False

    def input_failed(self, inp: Input, why: str):
        log(f"input {inp.slot} gen {inp.gen}: {why}")
        return self._retry(inp, why, "reconnecting" if self.played[inp.slot] else "loading")

    def input_ended(self, inp: Input):
        if self.inputs[inp.slot] is not inp:
            return False
        if inp.live:                                           # a live channel does not end: it dropped
            return self._retry(inp, "the stream ended", "reconnecting")
        inp.stop()
        self.inputs[inp.slot] = None
        self._show(inp.slot, "ended")
        return False

    def _watch(self):
        now = time.monotonic()
        for i, inp in enumerate(self.inputs):
            if inp is None:
                continue
            if not inp.first_frame:
                if now - inp.started > OPEN_WAIT:              # it hangs without an error: open it again
                    self._retry(inp, "no pictures", "reconnecting" if self.played[i] else "loading")
                continue
            if self.state[i] == "playing" and now - inp.last_frame > LOST_AFTER:
                self._show(i, "reconnecting")
            elif self.state[i] == "reconnecting" and now - inp.last_frame < 0.5:
                self._show(i, "playing")
            if self.state[i] == "reconnecting" and now - inp.last_frame > 12:
                self._retry(inp, "no pictures", "reconnecting")
        return True

    def status(self) -> dict:
        return {"ev": "status", "states": list(self.state), "gens": list(self.gens), "encoder": self.mode,
                "volumes": self.volumes, "layout": self.layout["backdrop"], "backdrop_ok": self.bd_ok}

    # -- control
    def on_command(self, msg: dict):
        op = msg.get("op")
        try:
            if op in ("input", "clear"):
                slot = int(msg.get("slot", 0))
                if slot in (0, 1):
                    self.reqs[slot] = int(msg.get("req") or 0)
                    self.set_input(slot, {k: msg.get(k) for k in ("src", "live", "offset")} if op == "input" else None)
            elif op == "layout":
                self.apply_layout(msg)
            elif op == "audio":
                self.apply_audio(msg)
            elif op == "status":
                emit(**self.status())
            elif op == "stop":
                self.quit()
        except Exception as exc:                               # noqa: BLE001
            log(f"command {op}: {exc}")
            emit(ev="error", op=op, error=mask(exc)[:300])
        return False

    def _on_message(self, _bus, msg):
        t = msg.type
        if t == Gst.MessageType.ERROR:
            err, dbg = msg.parse_error()
            log(f"output error: {err.message} ({dbg})")
            emit(ev="fatal", error=mask(err.message)[:300])
            self.quit(3)
        elif t == Gst.MessageType.STATE_CHANGED and msg.src == self.pipe and not self.started:
            _old, new, _pend = msg.parse_state_changed()
            if new == Gst.State.PLAYING:
                self.started = True
                emit(ev="started", encoder=self.mode)

    def _stdin(self):
        for line in sys.stdin:
            line = line.strip()
            if not line:
                continue
            try:
                msg = json.loads(line)
            except ValueError:
                continue
            if isinstance(msg, dict):
                GLib.idle_add(self.on_command, msg)
        GLib.idle_add(self.quit)                               # the app went away

    def quit(self, code: int = 0):
        self.code = getattr(self, "code", 0) or code
        for i in range(2):
            if self.inputs[i] is not None:
                self.inputs[i].stop()
                self.inputs[i] = None
        self.loop.quit()
        return False

    def run(self) -> int:
        self.code = 0
        if self.pipe.set_state(Gst.State.PLAYING) == Gst.StateChangeReturn.FAILURE:
            emit(ev="fatal", error="the output pipeline did not start")
            return 3
        if self.mode == "va":
            self.va_context = self.comp.get_context("gst.va.display.handle")
        if not self.push_backdrop():           # (it runs now; a layout command pushes again if this was early)
            log("the backdrop was not taken yet")
        threading.Thread(target=self._stdin, daemon=True).start()
        GLib.timeout_add(250, self._watch)
        self.loop.run()
        self.pipe.set_state(Gst.State.NULL)
        emit(ev="stopped")
        return self.code


def probe(mode: str) -> bool:
    """Can this machine make the output in this mode (the elements are there)?"""
    need = ["compositor", "x264enc"] if mode == "software" else ["vacompositor", "vah264enc", "vadeinterlace"]
    need += ["appsrc", "appsink", "clocksync", "interaudiosrc", "audiomixer", "mpegtsmux", "hlssink", "uridecodebin3", "imagefreeze",
             "textoverlay", "input-selector"]
    return all(Gst.ElementFactory.find(n) for n in need) and bool(
        Gst.ElementFactory.find("avenc_aac") or Gst.ElementFactory.find("voaacenc"))


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=False)
    ap.add_argument("--mode", default="va", choices=("va", "software"))
    ap.add_argument("--probe", action="store_true")
    a = ap.parse_args(argv)
    Gst.init(None)
    if a.mode == "software":                       # no GPU decoding either
        reg = Gst.Registry.get()
        for name in ("vah264dec", "vah265dec", "vampeg2dec", "vavp9dec", "vavp8dec", "vaapih264dec"):
            f = reg.lookup_feature(name)
            if f is not None:
                f.set_rank(0)
    if a.probe:
        ok = probe(a.mode)
        emit(ev="probe", ok=ok)
        return 0 if ok else 2
    if not a.out:
        ap.error("--out is needed")
    try:
        w = Worker(a.out, a.mode)
    except Exception as exc:                                   # noqa: BLE001
        emit(ev="fatal", error=mask(exc)[:300])
        return 3
    return w.run()


if __name__ == "__main__":
    sys.exit(main())
