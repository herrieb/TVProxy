"""Which provider streams are open right now (the provider allows one).

tv-proxy registers every continuous stream it relays (the provider's MPEG-TS
behind /live/<slug>.m3u8 and /tv/<code>/<slug>.m3u8) for as long as it runs.
The recorder's ffmpeg shows up as kind "recorder" (its User-Agent is Lavf/...),
everything else as "viewer". The app API reads this for the stream status.
"""

from __future__ import annotations

import itertools
import time


class ActiveStreams:
    def __init__(self) -> None:
        self._streams: dict[int, dict] = {}
        self._ids = itertools.count(1)

    def add(self, viewer_id: int, channel_id: int, slug: str, user_agent: str = "",
            ip: str = "") -> int:
        sid = next(self._ids)
        self._streams[sid] = {
            "id": sid, "viewer_id": viewer_id, "channel_id": channel_id, "slug": slug,
            "since": time.time(), "ip": ip, "user_agent": user_agent[:200],
            "kind": "recorder" if user_agent.startswith("Lavf") else "viewer",
        }
        return sid

    def remove(self, sid: int) -> None:
        self._streams.pop(sid, None)

    def list(self) -> list[dict]:
        return sorted(self._streams.values(), key=lambda s: s["since"])
