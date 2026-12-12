"""One provider stream per channel, shared by everyone who wants that channel.

The provider allows a single connection. Without sharing, a recording on the
channel the TV is watching needs a second connection, so the viewer had to be
cut off a minute before the start. With sharing, the recorder's request simply
joins the stream that is already open: the TV notices nothing. Two TVs on the
same channel, or a viewer who starts watching the channel being recorded, also
use one connection.

- One reader task per channel reads the provider and copies each chunk into a
  queue per subscriber. A subscriber that falls too far behind (a stalled TV)
  is dropped, so it can never hold up the others (the recorder in particular).
- Someone who joins a running stream first gets the last ~1 MB, so the player
  or ffmpeg finds a PAT/PMT and a key frame quickly.
- When the last subscriber leaves, the provider connection is closed at once
  (the next channel may need it), and its slot (stream_slots.py) is given back.
"""
from __future__ import annotations

import asyncio
import collections
import inspect
import logging

logger = logging.getLogger("tvproxy.sharing")

QUEUE_CHUNKS = 1024          # per subscriber; 16 KiB chunks = 16 MiB, ~15 s of HD
BACKLOG_BYTES = 1024 * 1024  # what a joiner gets from before it joined


class Subscriber:
    def __init__(self, info: dict | None = None) -> None:
        self.queue: asyncio.Queue = asyncio.Queue(maxsize=QUEUE_CHUNKS)
        self.dropped = False
        self.info = info          # {"kind", "viewer_id", "title"}: who uses the stream (/streams/status)

    def offer(self, chunk) -> bool:
        try:
            self.queue.put_nowait(chunk)
            return True
        except asyncio.QueueFull:
            return False

    def end(self) -> None:
        """Wake the writer with the end marker even when its queue is full."""
        while not self.offer(None):
            try:
                self.queue.get_nowait()
            except asyncio.QueueEmpty:
                pass


class SharedStream:
    def __init__(self, hub: "StreamHub", key, resp, headers: dict, chunk_size: int, slot=None) -> None:
        self.hub, self.key, self.resp, self.headers = hub, key, resp, headers
        self.slot = slot              # the provider stream slot this stream holds (stream_slots.Slot)
        if slot is not None:
            slot.shared = self
            slot.preempt = self.close
        self.subscribers: set[Subscriber] = set()
        self.backlog: collections.deque = collections.deque()
        self.backlog_bytes = 0
        self.closed = False
        self.task = asyncio.create_task(self._read(chunk_size))
        self.task.add_done_callback(self._done)     # also when cancelled before it ever ran

    def _done(self, _task) -> None:
        self.closed = True
        self.hub._forget(self)
        if self.slot is not None:
            self.slot.release()

    async def _read(self, chunk_size: int) -> None:
        try:
            async for chunk in self.resp.content.iter_chunked(chunk_size):
                self.backlog.append(chunk)
                self.backlog_bytes += len(chunk)
                while self.backlog_bytes > BACKLOG_BYTES and len(self.backlog) > 1:
                    self.backlog_bytes -= len(self.backlog.popleft())
                for sub in list(self.subscribers):
                    if not sub.offer(chunk):
                        logger.warning("stream-share: subscriber too slow, dropped key=%s", self.key)
                        sub.dropped = True
                        self.subscribers.discard(sub)
                        sub.end()
        except asyncio.CancelledError:
            pass
        except Exception as exc:   # provider closed or failed: everyone ends, as without sharing
            logger.info("stream-share: upstream ended key=%s err=%s", self.key, type(exc).__name__)
        finally:
            self.closed = True
            self.hub._forget(self)
            for sub in list(self.subscribers):
                sub.end()
            self.subscribers.clear()
            try:
                released = self.resp.release()
                if inspect.isawaitable(released):
                    await released
            finally:
                if self.slot is not None:
                    self.slot.release()

    def close(self) -> None:
        """End the stream for everyone (a recording needs the provider connection)."""
        if not self.closed:
            self.task.cancel()

    def subscribe(self, joiner: bool, info: dict | None = None) -> Subscriber:
        sub = Subscriber(info)
        if joiner:
            for chunk in self.backlog:
                sub.offer(chunk)
        self.subscribers.add(sub)
        return sub

    def unsubscribe(self, sub: Subscriber) -> None:
        self.subscribers.discard(sub)
        if not self.subscribers and not self.closed:
            self.task.cancel()          # last one gone: free the provider connection now


class StreamHub:
    def __init__(self) -> None:
        self._streams: dict = {}
        self._locks: dict = collections.defaultdict(asyncio.Lock)

    def lock(self, key) -> asyncio.Lock:
        return self._locks[key]

    def get(self, key) -> SharedStream | None:
        s = self._streams.get(key)
        return s if s is not None and not s.closed else None

    def start(self, key, resp, headers: dict, chunk_size: int, slot=None) -> SharedStream:
        s = SharedStream(self, key, resp, headers, chunk_size, slot)
        self._streams[key] = s
        return s

    def _forget(self, s: SharedStream) -> None:
        if self._streams.get(s.key) is s:
            del self._streams[s.key]

    def count(self) -> int:
        return len(self._streams)
