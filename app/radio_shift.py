"""Pause and rewind the radio on the TV: the relay reads the station into a buffer on disk (timeshift.Buffer), the TV
reads that buffer at its own pace.

GET /cg/<sig>/radio/<id>?viz=<id>               the station from its first byte (stream time 0, as before)
GET /cg/<sig>/radio/<id>?viz=<id>&from=<s>      the same station from stream second s (paused/rewound: a new <audio>
                                                source; the TV adds s to audio.currentTime)
GET /cg/<sig>/radio/<id>/viz?s=<id>&pos=1       {"live_s": stream seconds now, "since_s": oldest kept}

Pausing is just the TV not reading: the buffer goes on. The meter of the visualizer (radio_viz) is fed from what is
written, so its levels stay in stream time whatever the TV plays. Stream seconds <-> bytes: the station's own bit rate
(icy-br) when it says, else the bytes per second measured once the connect burst is over (radio is constant bit rate).

A buffer ends when the TV stops the radio (?stop=1), GRACE seconds after its last reader left, or when the station
hangs up. At most MAX_RADIO at a time (the oldest goes). 60 minutes are kept: ~60-140 MB on disk.
"""
from __future__ import annotations

import asyncio
import contextlib
import logging
import time

import aiohttp
from aiohttp import web

from . import timeshift

logger = logging.getLogger("tvproxy.radio_shift")

KEEP_SECONDS = 60 * 60
GRACE = 10 * 60
MAX_RADIO = 2
BURST_SECONDS = 20          # icecast sends ~10-25 s at once on connect: measure the rate after that
CHECK_EVERY = 30


class RadioBuffer(timeshift.Buffer):
    def __init__(self, vid: str, station: dict) -> None:
        super().__init__({"id": vid, "slug": f"radio-{station.get('id')}"},
                         timeshift.folder_root() / f"radio-{vid}", keep_seconds=KEEP_SECONDS)
        self.vid = vid
        self.station = station
        self.ctype = "audio/mpeg"
        self.icy_rate = 0.0
        self.started = time.time()
        self.mark: tuple[float, int] | None = None      # (time, bytes) once the burst is over
        self.readers = 0
        self.left_at = time.time()
        self.meter = None
        self.songs: list[tuple[int, str, bool]] = []    # (stream byte, "Artist - Title", exact) per title change
        self.poller: asyncio.Task | None = None
        self.write_bytes = 4096          # radio is ~16 kB/s: hand it on at once (live TV gathers 256 kB)

    def rate(self) -> float:
        if self.icy_rate:
            return self.icy_rate
        if self.mark is not None:
            t0, b0 = self.mark
            if time.time() - t0 > 3 and self.written > b0:
                return (self.written - b0) / (time.time() - t0)
        took = time.time() - self.started            # early on: the average (a little high from the connect burst)
        return self.written / took if took > 1 and self.written else 0.0

    def live_seconds(self) -> float:
        r = self.rate()
        return self.written / r if r else time.time() - self.started

    def since_seconds(self) -> float:
        r = self.rate()
        return (self.segs[0].offset / r) if (r and self.segs) else 0.0

    def offset_for(self, seconds: float) -> int:
        r = self.rate()
        return int(seconds * r) if r else 0

    def song_list(self) -> list[dict]:
        """The title changes in stream seconds (the lyrics view times its lines from these)."""
        r = self.rate()
        return [{"at_s": round(b / r, 2) if r else 0.0, "title": t, "exact": exact} for b, t, exact in self.songs]

    def _title(self, title: str, exact: bool, byte: int | None = None) -> None:
        from . import radio
        if radio._AD_MARKER.search(title or ""):
            title = ""
        if self.songs and self.songs[-1][1] == title:
            return
        if not self.songs and not title:
            return
        if byte is not None:                         # the start is known (the website said when the song began)
            if self.songs:
                byte = max(byte, self.songs[-1][0] + 1)
            self.songs.append((byte, title, True))
        else:
            # the first title: that song was already on when this buffer began (its start is not known)
            self.songs.append((self.written, title, exact and bool(self.songs)))
        del self.songs[:-200]

    async def _poll_titles(self) -> None:
        """Stations without titles in the stream: the station's website (radio.now_playing), noted when it changes
        (up to ~20 s late: not exact) - unless the website says when the song began: then from that moment, exact."""
        from . import radio
        while not self.ended:
            with contextlib.suppress(Exception):
                url = self.station["stream_url"]
                title = await radio.now_playing(url)
                self._title(title, False, self._byte_since(radio.song_start(url, title)))
            await asyncio.sleep(10)

    def _byte_since(self, start: float) -> int | None:
        """The stream byte a song that began at `start` (epoch) began at; None when not known or not believable."""
        r, ago = self.rate(), time.time() - start
        if not start or not r or not 0 <= ago <= 15 * 60:
            return None
        return int(self.written - ago * r)

    def _start_poller(self) -> None:
        if self.poller is None:
            self.poller = asyncio.create_task(self._poll_titles())

    def _seen(self, chunk: bytes) -> None:
        if self.mark is None and time.time() - self.started > BURST_SECONDS:
            self.mark = (time.time(), self.written)
        if self.meter is not None:
            self.meter.feed(chunk)

    async def icy_source(self):
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(sock_connect=10, sock_read=60)) as session:
            async with session.get(self.station["stream_url"],
                                   headers={"User-Agent": "Mozilla/5.0", "Icy-MetaData": "1"}) as up:
                if up.status != 200:
                    self.why = f"the station answered {up.status}"
                    return
                self.ctype = up.headers.get("Content-Type", "audio/mpeg").split(";")[0]
                try:
                    br = float((up.headers.get("icy-br") or "").split(",")[0])
                    if 16 <= br <= 512:
                        self.icy_rate = br * 125.0
                except ValueError:
                    pass
                try:
                    metaint = int(up.headers.get("icy-metaint") or 0)
                except ValueError:
                    metaint = 0
                if not 0 < metaint <= 256 * 1024:
                    metaint = 0
                    self._start_poller()
                left, meta, need = metaint, b"", -1     # audio bytes to the next block; the block being read
                async for chunk in up.content.iter_chunked(16 * 1024):
                    if not metaint:
                        self._seen(chunk)
                        yield chunk
                        continue
                    audio = bytearray()
                    i = 0
                    while i < len(chunk):
                        if need < 0 and left > 0:              # audio
                            take = min(left, len(chunk) - i)
                            audio += chunk[i:i + take]
                            i += take
                            left -= take
                        elif need < 0:                         # the length byte of a metadata block
                            need = chunk[i] * 16
                            i += 1
                            meta = b""
                        else:                                  # the block itself
                            take = min(need - len(meta), len(chunk) - i)
                            meta += chunk[i:i + take]
                            i += take
                        if need >= 0 and len(meta) == need:
                            if audio:
                                self._seen(bytes(audio))
                                yield bytes(audio)
                                audio = bytearray()
                            if need:
                                from . import radio
                                title = radio.parse_title(meta)
                                if title and not radio._STATION_ONLY.search(title):
                                    self._title(title, True)
                                elif radio.web_source(self.station["stream_url"]):
                                    self._start_poller()
                            need, left = -1, metaint
                    if audio:
                        self._seen(bytes(audio))
                        yield bytes(audio)

    async def hls_source(self):
        from . import audio as audio_mod
        from . import media_libs
        self.ctype = "audio/aac"
        self._start_poller()
        proc = await asyncio.create_subprocess_exec(
            audio_mod.ffmpeg_path(), "-hide_banner", "-loglevel", "error", "-i", self.station["stream_url"], "-vn",
            "-c:a", "copy", "-f", "adts", "pipe:1", stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL, env=media_libs.env())
        try:
            while chunk := await proc.stdout.read(16 * 1024):
                self._seen(chunk)
                yield chunk
        finally:
            await audio_mod.shielded(audio_mod._stop(proc))


def _reg(app) -> dict:
    return app["radio_shift"]


async def get_or_start(request: web.Request, vid: str, station: dict, dim: bool) -> RadioBuffer:
    from . import radio_viz
    reg = _reg(request.config_dict)
    b = reg.get(vid)
    if b is not None and not b.ended:
        return b
    if b is not None:
        await close(request.config_dict, b)
    while len(reg) >= MAX_RADIO:                           # the oldest goes (another TV, or one left behind)
        oldest = min(reg.values(), key=lambda x: x.started)
        await close(request.config_dict, oldest)
    b = RadioBuffer(vid, station)
    b.meter = await radio_viz.open_meter(request.config_dict, vid, dim=dim)
    src = b.hls_source() if station.get("hls") else b.icy_source()
    b.task = asyncio.create_task(b.write(src))
    reg[vid] = b
    _watch(request.config_dict)
    return b


async def close(app, b: RadioBuffer) -> None:
    from . import radio_viz
    reg = _reg(app)
    if reg.get(b.vid) is b:
        del reg[b.vid]
    if b.poller is not None:
        b.poller.cancel()
    await b.stop("closed")
    await radio_viz.close_meter(app, b.meter)
    b.meter = None


_watchers: dict[int, asyncio.Task] = {}


def _watch(app) -> None:
    t = _watchers.get(id(app))
    if t is None or t.done():
        _watchers[id(app)] = asyncio.create_task(_expire(app))


async def _expire(app) -> None:
    while _reg(app):
        await asyncio.sleep(CHECK_EVERY)
        for b in list(_reg(app).values()):
            if b.ended or (b.readers == 0 and time.time() - b.left_at > GRACE):
                await close(app, b)


async def close_all(app) -> None:
    for b in list(_reg(app).values()):
        await close(app, b)


async def serve(request: web.Request, b: RadioBuffer) -> web.StreamResponse:
    """The buffer to this TV, from ?from=<stream seconds> (else from the start), following the writing."""
    from . import app_api as api
    with contextlib.suppress(asyncio.TimeoutError):
        await asyncio.wait_for(b.first_chunk.wait(), 20)
    if not b.segs:
        await close(request.config_dict, b)
        return api._error("UPSTREAM", f"The station does not answer ({b.why or 'nothing came'})", 502)
    offset = 0
    if request.query.get("from"):
        try:
            offset = b.offset_for(max(0.0, float(request.query["from"])))
        except ValueError:
            offset = 0
    out = web.StreamResponse(headers={"Content-Type": b.ctype, "Cache-Control": "no-store"})
    b.readers += 1
    try:
        await out.prepare(request)
        async for data in b.read_from(offset=offset):
            await out.write(data)
    except (ConnectionError, asyncio.CancelledError):
        pass
    finally:
        b.readers -= 1
        b.left_at = time.time()
    return out


def position(app, vid: str) -> dict | None:
    b = _reg(app).get(vid)
    if b is None:
        return None
    return {"live_s": round(b.live_seconds(), 2), "since_s": round(b.since_seconds(), 2), "ended": b.ended,
            "songs": b.song_list()}
