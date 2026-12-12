"""Pause and rewind live TV: the Pi keeps the last part of the channel a TV watches on disk.

The provider keeps no archive (none of its live channels has catch-up), so the Pi makes its own: while a TV
watches a channel it asks POST /timeshift/<channel> about once a minute (a lease). The Pi then joins that
channel's shared provider stream (main.join_live: the same one connection the TV, the recorder and casting use)
and writes it into SEGMENT_SECONDS-long files, keeping the last KEEP_SECONDS. The TV plays from any moment with
GET /timeshift/<channel>/stream?at=<unix time> (a signed link): the stream from the file holding that moment,
then on and on as it is written, so playing from the buffer can also catch up with live.

- One buffer at a time (the provider allows one connection anyway); a lease for another channel ends the old one.
- Ended when the lease runs out (the TV left), the provider stream ends, or a recording on another channel needs
  the connection (checked before starting and every CHECK_EVERY seconds).
- Files are removed when a buffer ends, and anything left over when the server starts.
"""
from __future__ import annotations

import asyncio
import collections
import logging
import os
import shutil
import time
from pathlib import Path

from aiohttp import web

logger = logging.getLogger("tvproxy.timeshift")

SEGMENT_SECONDS = 10
KEEP_SECONDS = int(os.environ.get("TVPROXY_TIMESHIFT_SECONDS", str(90 * 60)))
# Lives inside the recorder's disk reserve (TVPROXY_RECORDING_RESERVE_BYTES, 10 GB): recordings never lose space to
# it (recorder.storage_status and cleanup.py count these files as free), and it stops short of a full disk.
MAX_BYTES = int(float(os.environ.get("TVPROXY_TIMESHIFT_GB", "8")) * 1e9)
MIN_FREE = int(float(os.environ.get("TVPROXY_TIMESHIFT_MIN_FREE_GB", "1")) * 1e9)
LEASE = 180                 # seconds a TV's "I am watching this" lasts
CHECK_EVERY = 30
WRITE_BYTES = 256 * 1024    # gather chunks before writing (an SD card likes bigger writes)


def folder_root() -> Path:
    return Path(os.environ.get("TVPROXY_TIMESHIFT_DIR", "/var/lib/tv-proxy/timeshift"))


class Segment:
    __slots__ = ("n", "start", "path", "size", "done", "offset")

    def __init__(self, n: int, start: float, path: Path, offset: int = 0) -> None:
        self.n, self.start, self.path, self.size, self.done = n, start, path, 0, False
        self.offset = offset            # stream bytes before this segment


class Buffer:
    def __init__(self, channel: dict, folder: Path, keep_seconds: float | None = None) -> None:
        self.channel = channel
        self.cid = channel["id"]
        self.folder = folder
        self.keep_seconds = keep_seconds
        self.written = 0                 # stream bytes written so far
        self.write_bytes = 0             # flush size (0: WRITE_BYTES)
        self.first_chunk = asyncio.Event()
        self.segs: collections.deque[Segment] = collections.deque()
        self.lease_until = time.time() + LEASE
        self.ended = False
        self.why = ""
        self.changed = asyncio.Condition()
        self.task: asyncio.Task | None = None
        self.shared = self.sub = None
        self.total = 0

    # ---- what is kept ----------------------------------------------------------------------------------------
    def since(self) -> float:
        return self.segs[0].start if self.segs else time.time()

    def find(self, at: float) -> Segment | None:
        """The segment holding moment `at` (the oldest when `at` is before the buffer, the newest when after)."""
        if not self.segs:
            return None
        best = self.segs[0]
        for s in self.segs:
            if s.start <= at:
                best = s
            else:
                break
        return best

    def after(self, n: int) -> Segment | None:
        for s in self.segs:
            if s.n > n:
                return s
        return None

    def _trim(self) -> None:
        now = time.time()
        try:
            low = shutil.disk_usage(self.folder).free < MIN_FREE
        except OSError:
            low = False
        keep = self.keep_seconds or KEEP_SECONDS
        while len(self.segs) > 2 and (now - self.segs[1].start > keep or self.total > MAX_BYTES or low):
            low = False                      # (one segment per new segment while the disk is nearly full)
            old = self.segs.popleft()
            self.total -= old.size
            try:
                old.path.unlink()
            except OSError:
                pass

    # ---- writing ---------------------------------------------------------------------------------------------
    async def run(self, app, session) -> None:
        """Live TV: the channel's shared provider stream (one connection with the TV, the recorder and casting)."""
        await self.write(self._hub_source(app, session))

    async def _hub_source(self, app, session):
        from . import main as main_mod
        kind, found = await main_mod.join_live(app, session, self.channel, "TVProxy-timeshift")
        if kind != "shared":
            self.why = ("this channel cannot be buffered" if kind == "url"
                        else getattr(found, "message", "") or f"no stream ({found})")
            return
        self.shared, self.sub = found
        while True:
            chunk = await self.sub.queue.get()
            if chunk is None:
                self.why = "the provider stream ended"
                return
            yield chunk

    async def write(self, source) -> None:
        """Write `source` (async iterator of bytes) into SEGMENT_SECONDS-long files until it ends or is stopped."""
        n, pending, cur, fh = 0, [], None, None

        def flush():
            data = b"".join(pending)
            pending.clear()
            fh.write(data)
            fh.flush()
            return len(data)

        try:
            self.folder.mkdir(parents=True, exist_ok=True)
            async for chunk in source:
                now = time.time()
                if cur is None or now - cur.start >= SEGMENT_SECONDS:
                    if cur is not None:
                        if pending:
                            got = await asyncio.to_thread(flush)
                            cur.size += got
                            self.total += got
                        await asyncio.to_thread(fh.close)
                        cur.done = True
                    n += 1
                    cur = Segment(n, now, self.folder / f"{n:07d}.ts", self.written)
                    fh = await asyncio.to_thread(open, cur.path, "wb")
                    self.segs.append(cur)
                    self._trim()
                    async with self.changed:          # readers waiting for the next segment
                        self.changed.notify_all()
                pending.append(chunk)
                self.written += len(chunk)
                self.first_chunk.set()
                if sum(len(c) for c in pending) >= (self.write_bytes or WRITE_BYTES):
                    got = await asyncio.to_thread(flush)
                    cur.size += got
                    self.total += got
                    async with self.changed:
                        self.changed.notify_all()
            self.why = self.why or "the source ended"
        except asyncio.CancelledError:
            pass
        except OSError as exc:
            self.why = f"disk: {exc}"
            logger.warning("timeshift %s: %s", self.channel.get("slug"), exc)
        except Exception as exc:          # the source failed (a station that hangs up): readers end
            self.why = self.why or f"source: {type(exc).__name__}"
        finally:
            if fh is not None:
                try:
                    if pending:
                        got = flush()
                        cur.size += got
                        self.total += got
                    fh.close()
                except OSError:
                    pass
            if cur is not None:
                cur.done = True
            if self.shared is not None and self.sub is not None:
                self.shared.unsubscribe(self.sub)
            self.ended = True
            self.first_chunk.set()
            async with self.changed:
                self.changed.notify_all()

    async def stop(self, why: str) -> None:
        self.why = self.why or why
        if self.task is not None and not self.task.done():
            self.task.cancel()
            await asyncio.gather(self.task, return_exceptions=True)
        self.ended = True
        await asyncio.to_thread(shutil.rmtree, self.folder, True)
        logger.info("timeshift %s stopped: %s", self.channel.get("slug"), self.why)

    # ---- reading ---------------------------------------------------------------------------------------------
    def find_offset(self, off: int) -> Segment | None:
        """The segment holding stream byte `off` (the oldest kept when it is gone already)."""
        best = self.segs[0] if self.segs else None
        for s in self.segs:
            if s.offset <= off:
                best = s
            else:
                break
        return best

    async def read_from(self, at: float = 0.0, offset: int | None = None):
        """The bytes from moment `at` (or stream byte `offset`) on, following the writing (async generator)."""
        seg = self.find(at) if offset is None else self.find_offset(offset)
        skip = max(0, offset - seg.offset) if (offset is not None and seg is not None) else 0
        while seg is not None:
            try:
                fh = open(seg.path, "rb")
            except OSError:                          # removed (too old): go on with the oldest kept
                seg = self.segs[0] if self.segs else None
                continue
            with fh:
                if skip:
                    await asyncio.to_thread(fh.seek, min(skip, seg.size))
                    skip = 0
                while True:
                    data = await asyncio.to_thread(fh.read, 256 * 1024)
                    if data:
                        yield data
                        continue
                    if seg.done:
                        break
                    if self.ended:
                        return
                    async with self.changed:          # wait for more of the segment being written
                        try:
                            await asyncio.wait_for(self.changed.wait(), 15)
                        except asyncio.TimeoutError:
                            pass
            nxt = self.after(seg.n)
            while nxt is None and not self.ended:
                async with self.changed:
                    try:
                        await asyncio.wait_for(self.changed.wait(), 15)
                    except asyncio.TimeoutError:
                        pass
                nxt = self.after(seg.n)
            seg = nxt


class Timeshift:
    """The app's buffers (one at a time), app["timeshift"]."""

    def __init__(self) -> None:
        self.buffers: dict[int, Buffer] = {}
        self.lock = asyncio.Lock()
        self.watcher: asyncio.Task | None = None
        self.db_path = ""

    def get(self, cid: int) -> Buffer | None:
        b = self.buffers.get(cid)
        return b if b is not None and not b.ended else None

    async def keep(self, app, channel: dict, db_path: str) -> Buffer:
        """`app`: the request's config_dict (the main app's stream hub, connections and session)."""
        self.db_path = db_path
        async with self.lock:
            for other in [b for c, b in self.buffers.items() if c != channel["id"]]:
                await other.stop("the TV watches another channel")
                self.buffers.pop(other.cid, None)
            b = self.get(channel["id"])
            if b is None:
                old = self.buffers.pop(channel["id"], None)
                if old is not None:
                    await old.stop("restarted")
                b = Buffer(channel, folder_root() / str(channel["id"]))
                await asyncio.to_thread(shutil.rmtree, b.folder, True)
                b.task = asyncio.create_task(b.run(app, app["session"]))
                self.buffers[channel["id"]] = b
                logger.info("timeshift %s started", channel.get("slug"))
            b.lease_until = time.time() + LEASE
            if self.watcher is None or self.watcher.done():
                self.watcher = asyncio.create_task(self._watch(app))
            return b

    async def drop(self, cid: int, why: str) -> None:
        async with self.lock:
            b = self.buffers.pop(cid, None)
            if b is not None:
                await b.stop(why)

    async def _watch(self, app) -> None:
        from . import audio as audio_mod
        while self.buffers:
            await asyncio.sleep(CHECK_EVERY)
            for cid, b in list(self.buffers.items()):
                why = ""
                if b.ended:
                    why = b.why or "ended"
                elif time.time() > b.lease_until:
                    why = "the TV left"
                elif await audio_mod._other_channel_has_priority(self.db_path, b.channel["slug"]):
                    why = "a recording on another channel needs the connection"
                if why:
                    await self.drop(cid, why)

    async def close(self) -> None:
        for cid in list(self.buffers):
            await self.drop(cid, "server stops")
        if self.watcher is not None:
            self.watcher.cancel()


def disk_bytes(root: Path | None = None) -> int:
    """What the timeshift files take now (other processes count it as free: it is the reserve's)."""
    total = 0
    for f in (root or folder_root()).rglob("*.ts"):
        try:
            total += f.stat().st_size
        except OSError:
            pass
    return total


def clean_leftovers() -> None:
    shutil.rmtree(folder_root(), ignore_errors=True)


# ---- the App API ---------------------------------------------------------------------------------------------

async def _channel(request: web.Request):
    from . import app_api as api
    cid = api._int(request.match_info["id"])
    allowed = api._allowed_ids(request["viewer"])
    channel = await request.config_dict["channels"].get(cid) if cid else None
    if not channel or not channel.get("enabled", 1) or (allowed and cid not in allowed):
        return None
    return channel


def _state(b: Buffer | None) -> dict:
    now = time.time()
    if b is None:
        return {"buffering": False, "since": now, "now": now, "seconds": 0}
    return {"buffering": not b.ended, "since": b.since(), "now": now, "seconds": round(now - b.since(), 1),
            "keep_seconds": KEEP_SECONDS, "why": b.why}


async def app_timeshift_keep(request: web.Request) -> web.Response:
    """POST /timeshift/<channel>: this TV watches the channel (again within LEASE): keep buffering it."""
    from . import app_api as api
    from . import audio as audio_mod
    channel = await _channel(request)
    if channel is None:
        return api._error("NOT_FOUND", "No such channel", 404)
    if await audio_mod._other_channel_has_priority(api._db_path(request), channel["slug"]):
        return api._error("RECORDING", "A recording on another channel needs the connection now", 409)
    b = await request.config_dict["timeshift"].keep(request.config_dict, channel, api._db_path(request))
    return web.json_response(_state(b))


async def app_timeshift_drop(request: web.Request) -> web.Response:
    """DELETE /timeshift/<channel>: the TV left the channel (the buffer ends at once, freeing the connection)."""
    from . import app_api as api
    channel = await _channel(request)
    if channel is None:
        return api._error("NOT_FOUND", "No such channel", 404)
    await request.config_dict["timeshift"].drop(channel["id"], "the TV left")
    return web.json_response({"buffering": False})


async def app_timeshift_stream(request: web.Request) -> web.StreamResponse:
    """GET /timeshift/<channel>/stream?at=<unix time>: MPEG-TS from that moment, on into what is being written."""
    from . import app_api as api
    channel = await _channel(request)
    if channel is None:
        return api._error("NOT_FOUND", "No such channel", 404)
    b = request.config_dict["timeshift"].get(channel["id"])
    if b is None or not b.segs:
        return api._error("NOT_FOUND", "This channel is not being kept", 404)
    try:
        at = float(request.query.get("at", "0"))
    except ValueError:
        at = 0.0
    out = web.StreamResponse(headers={"Content-Type": "video/mp2t", "Cache-Control": "no-store",
                                      "Access-Control-Allow-Origin": "*"})
    await out.prepare(request)
    try:
        async for data in b.read_from(at):
            await out.write(data)
    except (ConnectionError, asyncio.CancelledError):
        pass
    return out
