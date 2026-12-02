"""Song lyrics for the TV's radio "Lyrics" view, from LRCLIB (lrclib.net: free, no key), kept on the Pi.

Timed lyrics ("[01:02.34] a line") are shown line by line: each line's time counts from the moment the song began
in the stream, which the radio buffer knows (radio_shift: the station's own title change, in stream seconds).
Without timing (plainLyrics only) the TV scrolls the text along the song's length.

Found lyrics are kept for good; "not found" is asked again after NOT_FOUND_AGAIN (LRCLIB grows).
"""
from __future__ import annotations

import asyncio
import json
import re
import sqlite3
import time
import urllib.parse

import aiohttp

API = "https://lrclib.net/api/search"
UA = "TVProxy radio"
NOT_FOUND_AGAIN = 7 * 86400

SCHEMA = """
CREATE TABLE IF NOT EXISTS lyrics (
    key         TEXT PRIMARY KEY,      -- "artist\ttitle", lower case, cleaned
    found       INTEGER NOT NULL,      -- 0: nothing at LRCLIB (asked again after a week)
    synced      TEXT NOT NULL DEFAULT '',
    plain       TEXT NOT NULL DEFAULT '',
    duration_s  REAL NOT NULL DEFAULT 0,
    instrumental INTEGER NOT NULL DEFAULT 0,
    source_id   INTEGER NOT NULL DEFAULT 0,
    fetched_at  REAL NOT NULL
);
"""

_LOCKS: dict[str, asyncio.Lock] = {}


def ensure(db: sqlite3.Connection) -> None:
    db.executescript(SCHEMA)


def split_title(t: str) -> tuple[str, str]:
    """"Artist - Title" -> (artist, title); ("", t) when there is no " - "."""
    m = re.match(r"^(.+?)\s+[-–]\s+(.+)$", (t or "").strip())
    return (m.group(1).strip(), m.group(2).strip()) if m else ("", (t or "").strip())


def clean(s: str) -> str:
    """What radio titles add that the song's name does not have: (Radio Edit), [Live], feat. X, "Remastered"."""
    s = re.sub(r"\s*[\(\[][^)\]]*(edit|mix|version|remaster|live|feat|ft\.|radio|single|extended)[^)\]]*[\)\]]", "", s,
               flags=re.I)
    s = re.sub(r"\s+(feat\.?|ft\.?|featuring)\s+.*$", "", s, flags=re.I)
    return re.sub(r"\s+", " ", s).strip()


def key_of(artist: str, title: str) -> str:
    return clean(artist).lower() + "\t" + clean(title).lower()


def parse_lrc(text: str) -> list[tuple[float, str]]:
    """"[01:02.34] a line" -> [(62.34, "a line"), ...], in time order (a line may carry several times)."""
    out = []
    for line in (text or "").splitlines():
        times = re.findall(r"\[(\d+):(\d+(?:\.\d+)?)\]", line)
        words = re.sub(r"\[[^\]]*\]", "", line).strip()
        for m, s in times:
            out.append((int(m) * 60 + float(s), words))
    return sorted(out, key=lambda x: x[0])


def _best(items: list, artist: str, title: str) -> dict | None:
    """The best LRCLIB hit: the same artist and title (cleaned), timed lyrics before plain ones."""
    a, t = clean(artist).lower(), clean(title).lower()

    def score(it):
        ia, it_ = clean(it.get("artistName") or "").lower(), clean(it.get("trackName") or "").lower()
        same = (2 if it_ == t else 1 if (t and (t in it_ or it_ in t)) else 0) \
            + (2 if ia == a else 1 if (a and (a in ia or ia in a)) else 0)
        return (same, bool(it.get("syncedLyrics")), bool(it.get("plainLyrics")) or bool(it.get("instrumental")))
    good = [it for it in items if isinstance(it, dict) and score(it)[0] >= (3 if a else 2)]
    return max(good, key=score) if good else None


async def _search(session: aiohttp.ClientSession, artist: str, title: str) -> dict | None:
    q = {"artist_name": clean(artist), "track_name": clean(title)} if artist else {"q": clean(title)}
    async with session.get(API + "?" + urllib.parse.urlencode(q), headers={"User-Agent": UA}) as r:
        if r.status != 200:
            raise aiohttp.ClientError(f"LRCLIB answered {r.status}")
        items = json.loads(await r.text())
    hit = _best(items if isinstance(items, list) else [], artist, title)
    if hit is None and artist:                       # the station may have artist and title the other way round
        async with session.get(API + "?" + urllib.parse.urlencode({"q": clean(artist) + " " + clean(title)}),
                               headers={"User-Agent": UA}) as r:
            if r.status == 200:
                items = json.loads(await r.text())
                hit = _best(items if isinstance(items, list) else [], artist, title) \
                    or _best(items if isinstance(items, list) else [], title, artist)
    return hit


def _row(db_path: str, key: str):
    db = sqlite3.connect(db_path)
    db.row_factory = sqlite3.Row
    try:
        ensure(db)
        r = db.execute("SELECT * FROM lyrics WHERE key = ?", (key,)).fetchone()
        return dict(r) if r else None
    finally:
        db.close()


def _store(db_path: str, key: str, hit: dict | None) -> dict:
    row = {"key": key, "found": 1 if hit else 0, "synced": (hit or {}).get("syncedLyrics") or "",
           "plain": (hit or {}).get("plainLyrics") or "", "duration_s": float((hit or {}).get("duration") or 0),
           "instrumental": 1 if (hit or {}).get("instrumental") else 0, "source_id": int((hit or {}).get("id") or 0),
           "fetched_at": time.time()}
    db = sqlite3.connect(db_path)
    try:
        ensure(db)
        db.execute("INSERT OR REPLACE INTO lyrics (key, found, synced, plain, duration_s, instrumental, source_id, "
                   "fetched_at) VALUES (:key, :found, :synced, :plain, :duration_s, :instrumental, :source_id, "
                   ":fetched_at)", row)
        db.commit()
    finally:
        db.close()
    return row


def answer(row: dict | None, artist: str, title: str) -> dict:
    """What the TV gets: {"found", "artist", "title", "lines": [[seconds, text], ...] (timed) , "plain", ...}."""
    row = row or {}
    return {"found": bool(row.get("found")), "artist": artist, "title": title,
            "lines": [[round(t, 2), w] for t, w in parse_lrc(row.get("synced") or "")],
            "plain": row.get("plain") or "", "duration_s": row.get("duration_s") or 0,
            "instrumental": bool(row.get("instrumental"))}


async def lookup(db_path: str, full_title: str) -> dict:
    """The lyrics of "Artist - Title": from the Pi when known, else asked at LRCLIB once (and kept)."""
    artist, title = split_title(full_title)
    if not title:
        return answer(None, artist, title)
    key = key_of(artist, title)
    lock = _LOCKS.setdefault(key, asyncio.Lock())
    async with lock:
        row = await asyncio.to_thread(_row, db_path, key)
        if row and (row["found"] or time.time() - row["fetched_at"] < NOT_FOUND_AGAIN):
            return answer(row, artist, title)
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=15)) as s:
                hit = await _search(s, artist, title)
        except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError):
            return answer(row, artist, title)           # (not stored: asked again next time)
        row = await asyncio.to_thread(_store, db_path, key, hit)
    _LOCKS.pop(key, None)
    return answer(row, artist, title)
