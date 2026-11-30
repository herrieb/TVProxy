"""tv-proxy's side of the home server's film library (app/library.py on srv01).

The media service on srv01 keeps the folders ("locations"), scans them and
converts what needs it. tv-proxy talks to it over the LAN (or Tailscale) with
the media token that is already in TVPROXY_HOME_FILES_URLS
("http://192.168.1.35:8090/<token>/files/thuis,..."), for:

- the admin page Media locations (admin.py), and
- the App API's /films (app_api.py): what the apps show and play.
"""
from __future__ import annotations

import os
import re
import time
from urllib.parse import quote

import aiohttp

_CACHE: dict[str, tuple[float, dict]] = {}
_GOOD: dict[str, str] = {}


def api_bases() -> list[str]:
    """http://host:8090/<token> for each home files URL (LAN first)."""
    out = []
    for u in os.environ.get("TVPROXY_HOME_FILES_URLS", "").split(","):
        u = u.strip().rstrip("/")
        if "/files/" in u:
            out.append(u.split("/files/", 1)[0])
    return out


def configured() -> bool:
    return bool(api_bases())


class HomeUnreachable(Exception):
    pass


async def call(method: str, path: str, *, params: dict | None = None, json_body: dict | None = None,
               timeout: float = 6.0) -> tuple[int, dict]:
    """One request to the home server's media service; the first base that answers."""
    last = "the home server is not configured (TVPROXY_HOME_FILES_URLS)"
    bases = api_bases()
    # the address that answered last time first (the Pi reaches srv01 only over Tailscale,
    # so the LAN address would cost a connect timeout on every call)
    if _GOOD.get("base") in bases:
        bases.remove(_GOOD["base"])
        bases.insert(0, _GOOD["base"])
    for base in bases:
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout, connect=3)) as s:
                async with s.request(method, base + path, params=params, json=json_body) as r:
                    try:
                        data = await r.json(content_type=None)
                    except Exception:
                        data = {}
                    _GOOD["base"] = base
                    return r.status, data if isinstance(data, dict) else {}
        except (aiohttp.ClientError, TimeoutError, OSError) as exc:
            last = f"{type(exc).__name__}: {exc}"
    raise HomeUnreachable(last)


async def library(max_age: float = 20.0) -> dict:
    """The home server's library.json, kept for a few seconds (the apps poll)."""
    hit = _CACHE.get("library")
    if hit and time.time() - hit[0] < max_age:
        return hit[1]
    status, data = await call("GET", "/library.json")
    if status != 200:
        raise HomeUnreachable(f"HTTP {status}")
    _CACHE["library"] = (time.time(), data)
    return data


def forget() -> None:
    _CACHE.clear()


_REC_ID = re.compile(r"-(\d+)\.(ts|m2ts|mp4)$")


def recording_id(original: str) -> int | None:
    m = _REC_ID.search(original or "")
    return int(m.group(1)) if m else None


def app_items(data: dict, known_recordings: set[int], progress: dict[str, dict]) -> list[dict]:
    """library.json items as the apps get them: playable ones with a home source
    per base, converting ones with their state. Recordings tv-proxy still lists
    itself (Recordings tab) are left out, so nothing shows twice."""
    bases = api_bases()
    out = []
    for it in data.get("items", []):
        if it.get("kind") == "recordings" and recording_id(it.get("original", "")) in known_recordings:
            continue
        if it.get("state") not in ("ready", "queued", "converting"):
            continue
        sources = []
        if it.get("state") == "ready" and it.get("file"):
            path = "/".join(quote(p) for p in it["file"].split("/"))
            sources = [{"where": "home", "url": f"{b}/files/{path}", "auth": False, "size": it.get("size", 0)}
                       for b in bases]
        posters = [f"{b}/{it['poster']}" for b in bases] if it.get("poster") else []
        p = progress.get(it["id"])
        out.append({
            "id": it["id"], "kind": it.get("kind", "films"), "title": it.get("title", ""), "group": it.get("group", ""),
            "state": it.get("state"), "progress_convert": it.get("progress", 0), "duration_s": it.get("duration_s", 0),
            "container": it.get("container", ""), "start": it.get("start"), "dvd": bool(it.get("dvd")),
            "sources": sources, "posters": posters,
            "overview": it.get("overview", ""), "year": it.get("year", ""), "rating": it.get("rating"),
            "progress": None if not p else {k: p[k] for k in ("position_s", "duration_s", "watched", "updated_at")},
        })
    return out
