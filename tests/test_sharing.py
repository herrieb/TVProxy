"""One provider stream per channel, shared (app/sharing.py)."""
import asyncio

from app import sharing


class FakeContent:
    def __init__(self, feed: asyncio.Queue):
        self.feed = feed

    async def iter_chunked(self, n):
        while (chunk := await self.feed.get()) is not None:
            yield chunk


class FakeResp:
    def __init__(self):
        self.feed = asyncio.Queue()
        self.content = FakeContent(self.feed)
        self.released = False

    def release(self):
        self.released = True


async def _drain(sub, n):
    return [await asyncio.wait_for(sub.queue.get(), 1) for _ in range(n)]


async def test_two_subscribers_share_one_upstream_and_a_joiner_gets_the_backlog():
    hub = sharing.StreamHub()
    resp = FakeResp()
    s = hub.start(7, resp, {}, 16)
    tv = s.subscribe(joiner=False)
    for c in (b"a", b"b"):
        resp.feed.put_nowait(c)
    assert await _drain(tv, 2) == [b"a", b"b"]
    assert hub.get(7) is s
    recorder = s.subscribe(joiner=True)             # the recording starts on the same channel
    assert await _drain(recorder, 2) == [b"a", b"b"]
    resp.feed.put_nowait(b"c")
    assert await _drain(tv, 1) == [b"c"] and await _drain(recorder, 1) == [b"c"]
    s.unsubscribe(tv)                               # the TV zaps away: recorder keeps going
    resp.feed.put_nowait(b"d")
    assert await _drain(recorder, 1) == [b"d"]
    assert not resp.released
    s.unsubscribe(recorder)                         # last one: provider connection closed
    await asyncio.sleep(0.01)
    assert resp.released and hub.get(7) is None


async def test_a_stalled_viewer_is_dropped_and_never_blocks_the_recorder(monkeypatch):
    monkeypatch.setattr(sharing, "QUEUE_CHUNKS", 3)
    hub = sharing.StreamHub()
    resp = FakeResp()
    s = hub.start(1, resp, {}, 16)
    stalled = s.subscribe(joiner=False)
    recorder = s.subscribe(joiner=False)
    got = []
    for i in range(10):
        resp.feed.put_nowait(bytes([i]))
        await asyncio.sleep(0)
        await asyncio.sleep(0)
        got += [recorder.queue.get_nowait()] if not recorder.queue.empty() else []
    while not recorder.queue.empty():
        got.append(recorder.queue.get_nowait())
    assert got == [bytes([i]) for i in range(10)]
    assert stalled.dropped and stalled not in s.subscribers
    # the stalled one is told to stop: the end marker is in its queue
    items = []
    while not stalled.queue.empty():
        items.append(stalled.queue.get_nowait())
    assert items[-1] is None


async def test_upstream_end_ends_everyone():
    hub = sharing.StreamHub()
    resp = FakeResp()
    s = hub.start(2, resp, {}, 16)
    a, b = s.subscribe(joiner=False), s.subscribe(joiner=False)
    resp.feed.put_nowait(None)                       # provider closes
    assert await _drain(a, 1) == [None] and await _drain(b, 1) == [None]
    assert resp.released and hub.get(2) is None
