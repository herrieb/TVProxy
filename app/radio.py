"""Radio stations: a list kept on the website (Admin → Radio), played by the
apps straight from the station (no proxy), with "now playing" read here.

Most stations send the current song inside the stream (ICY metadata:
"StreamTitle='Artist - Title';" every icy-metaint bytes when the player asks
with "Icy-MetaData: 1"). Players on a TV cannot read that, so the App API's
/radio/{id}/now opens the stream briefly, reads one metadata block and closes
it; the answer is kept for 20 seconds, so many listeners cost one read.
"""
from __future__ import annotations

import asyncio
import hashlib
import re
from pathlib import Path
import sqlite3
import time

import aiohttp

SCHEMA = """
CREATE TABLE IF NOT EXISTS radio_stations (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    name        TEXT NOT NULL,
    country     TEXT NOT NULL DEFAULT '',        -- shown as the group: "Nederland", "Türkiye"
    stream_url  TEXT NOT NULL,
    logo_url    TEXT NOT NULL DEFAULT '',
    homepage    TEXT NOT NULL DEFAULT '',
    sort        INTEGER NOT NULL DEFAULT 0,
    enabled     INTEGER NOT NULL DEFAULT 1,
    created_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS radio_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
"""

# Checked on 2026-11-30: each answers with audio and allows other sites to read
# it (Access-Control-Allow-Origin), which the TV's visualizer needs.
DEFAULT_STATIONS = [
    ("NPO Radio 1", "Nederland", "https://icecast.omroep.nl/radio1-bb-mp3", "https://www.nporadio1.nl"),
    ("NPO Radio 2", "Nederland", "https://icecast.omroep.nl/radio2-bb-mp3", "https://www.nporadio2.nl"),
    ("NPO 3FM", "Nederland", "https://icecast.omroep.nl/3fm-bb-mp3", "https://www.npo3fm.nl"),
    ("Radio 538", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/RADIO538.mp3", "https://www.538.nl"),
    ("Qmusic", "Nederland", "https://stream.qmusic.nl/qmusic/mp3", "https://qmusic.nl"),
    ("Radio Veronica", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/VERONICA.mp3", "https://www.radioveronica.nl"),
    ("Sky Radio", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/SKYRADIO.mp3", "https://www.skyradio.nl"),
    ("Radio 10", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/RADIO10.mp3", "https://www.radio10.nl"),
    ("100% NL", "Nederland", "https://stream.100p.nl/100pctnl.mp3", "https://100p.nl"),
    ("SLAM!", "Nederland", "https://stream.slam.nl/slam", "https://www.slam.nl"),
    ("Sublime", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/SUBLIME.mp3", "https://www.sublime.nl"),
    ("Kempen FM", "Nederland", "https://mediacp.audiostreamen.nl:2000/stream/8136", "https://www.kempenfm.nl"),
    ("BNR Nieuwsradio", "Nederland", "https://stream.bnr.nl/bnr_mp3_128_20", "https://www.bnr.nl"),
    ("Power FM", "Türkiye", "https://listen.powerapp.com.tr/powerfmadver/mpeg/icecast.audio", "https://www.powerapp.com.tr/radios/powerfm"),
    ("Power Pop", "Türkiye", "https://listen.powerapp.com.tr/powerpop/mpeg/icecast.audio", "https://www.powerapp.com.tr"),
    ("Süper FM", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FM.mp3", "https://www.superfm.com.tr"),
    ("Metro FM", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FM.mp3", "https://www.metrofm.com.tr"),
    ("Joy Türk", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURK.mp3", "https://www.joyturk.com.tr"),
    ("Virgin Radio Türkiye", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIO.mp3", "https://www.virginradio.com.tr"),
    ("Kral FM", "Türkiye", "https://dygedge2.radyotvonline.net/kralfm/playlist.m3u8", "https://www.kralmuzik.com.tr"),
    ("Kral Pop", "Türkiye", "https://ssldyg.radyotvonline.com/smil/smil:kralpop.smil/playlist.m3u8", "https://www.kralmuzik.com.tr"),
    ("Radyo Fenomen", "Türkiye", "https://live.radyofenomen.com/fenomen/128/icecast.audio", "https://www.radyofenomen.com"),
    ("Radyo D", "Türkiye", "https://moondigitaledge2.radyotvonline.net/radyod/playlist.m3u8", "https://www.radyod.com"),
    ("TRT FM", "Türkiye", "https://trt.radyotvonline.net/trtfm", "https://www.trtdinle.com"),
]


# Logos checked by eye on 2026-12-01; stations without one show their initials until a
# logo address is filled in on the website.
DEFAULT_LOGOS = {
    "NPO Radio 1": "https://www.nporadio1.nl/svg/npo_radio1_logo.svg",
    "NPO Radio 2": "https://www.nporadio2.nl/apple-touch-icon.png",
    "NPO 3FM": "https://www.npo3fm.nl/apple-touch-icon.png",
    "Qmusic": "https://upload.wikimedia.org/wikipedia/commons/7/70/Qmusic_logo.svg",
    "Radio Veronica": "https://cmde4gpbhib.b-cdn.net/w_320,h_320,q_85/4k3hucsw1kfn-radio-veronica-programma-thumbnail.jpg",
    "Sky Radio": "https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Sky_Radio_logo_2019.svg/250px-Sky_Radio_logo_2019.svg.png",
    "Radio 10": "https://upload.wikimedia.org/wikipedia/commons/thumb/1/19/Radio_10_logo_2019.svg/250px-Radio_10_logo_2019.svg.png",
    "Kempen FM": "https://www.kempenfm.nl/wp-content/uploads/2018/08/cropped-Logo-copy-192x192.png",
    "BNR Nieuwsradio": "https://static.bnr.nl/assets/bnr-next/logo.png",
    "Power FM": "https://cdn.powergroup.com.tr/image/500x500/powerapp/channels/v3/logo_37.png?v=20",
    "Süper FM": "https://mediacdns.karnaval.com/media/station_media/1/default_images/meta_image.png?v=1.1",
    "Metro FM": "https://mediacdns.karnaval.com/media/station_media/2/logos/meta_image.png",
    "Virgin Radio Türkiye": "https://mediacdns.karnaval.com/media/station_media/15/logos/meta_image.png?v=110924010456",
    "Kral FM": "https://cdn1.kralmuzik.com.tr/media/content/19-05/17/kralfm.png",
    "Kral Pop": "https://upload.wikimedia.org/wikipedia/tr/9/9f/Kral_Pop_logosu.png",
    "Radyo Fenomen": "https://cdn.radyofenomen.com/artwork/logo20.png",
}


def ensure(db: sqlite3.Connection) -> None:
    """The tables, and the default list once (removing stations later is kept)."""
    db.executescript(SCHEMA)
    if db.execute("SELECT 1 FROM radio_meta WHERE k='seeded'").fetchone():
        return
    now = time.time()
    for i, (name, country, url, home) in enumerate(DEFAULT_STATIONS):
        db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                   "VALUES (?,?,?,?,?,?,?)", (name, country, url, DEFAULT_LOGOS.get(name, ""), home, (i + 1) * 10, now))
    db.execute("INSERT INTO radio_meta (k, v) VALUES ('seeded', ?)", (str(now),))
    db.commit()


def _row(r) -> dict:
    return {"id": r["id"], "name": r["name"], "country": r["country"], "stream_url": r["stream_url"],
            "logo_url": r["logo_url"], "homepage": r["homepage"], "sort": r["sort"], "enabled": bool(r["enabled"]),
            "hls": ".m3u8" in r["stream_url"]}


def stations(db: sqlite3.Connection, only_enabled: bool = True) -> list[dict]:
    ensure(db)
    db.row_factory = sqlite3.Row
    sql = "SELECT * FROM radio_stations" + (" WHERE enabled=1" if only_enabled else "") + " ORDER BY sort, id"
    return [_row(r) for r in db.execute(sql)]


def get(db: sqlite3.Connection, sid: int) -> dict | None:
    ensure(db)
    db.row_factory = sqlite3.Row
    r = db.execute("SELECT * FROM radio_stations WHERE id=?", (sid,)).fetchone()
    return _row(r) if r else None


def _clean(data: dict) -> dict:
    name = str(data.get("name", "")).strip()[:80]
    url = str(data.get("stream_url", "")).strip()
    if not name:
        raise ValueError("a name is needed")
    if not re.match(r"^https?://\S+$", url):
        raise ValueError("the stream address must start with http:// or https://")
    logo, home = str(data.get("logo_url", "")).strip(), str(data.get("homepage", "")).strip()
    for v in (logo, home):
        if v and not re.match(r"^https?://\S+$", v):
            raise ValueError("logo and website must be http(s) addresses")
    return {"name": name, "country": str(data.get("country", "")).strip()[:40], "stream_url": url,
            "logo_url": logo, "homepage": home}


def add(db: sqlite3.Connection, data: dict) -> int:
    ensure(db)
    d = _clean(data)
    top = db.execute("SELECT COALESCE(MAX(sort), 0) FROM radio_stations").fetchone()[0]
    cur = db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                     "VALUES (?,?,?,?,?,?,?)", (d["name"], d["country"], d["stream_url"], d["logo_url"], d["homepage"],
                                                top + 10, time.time()))
    db.commit()
    return cur.lastrowid


def update(db: sqlite3.Connection, sid: int, data: dict) -> None:
    ensure(db)
    d = _clean(data)
    db.execute("UPDATE radio_stations SET name=?, country=?, stream_url=?, logo_url=?, homepage=? WHERE id=?",
               (d["name"], d["country"], d["stream_url"], d["logo_url"], d["homepage"], sid))
    db.commit()


def set_enabled(db: sqlite3.Connection, sid: int, on: bool) -> None:
    ensure(db)
    db.execute("UPDATE radio_stations SET enabled=? WHERE id=?", (1 if on else 0, sid))
    db.commit()


def delete(db: sqlite3.Connection, sid: int) -> None:
    ensure(db)
    db.execute("DELETE FROM radio_stations WHERE id=?", (sid,))
    db.commit()


def move(db: sqlite3.Connection, sid: int, step: int) -> None:
    """One place up (-1) or down (+1) in the list."""
    rows = [r["id"] for r in stations(db, only_enabled=False)]
    if sid not in rows:
        return
    i = rows.index(sid)
    j = max(0, min(len(rows) - 1, i + step))
    rows.insert(j, rows.pop(i))
    for n, rid in enumerate(rows):
        db.execute("UPDATE radio_stations SET sort=? WHERE id=?", ((n + 1) * 10, rid))
    db.commit()


# --- now playing -------------------------------------------------------------------------------

_NOW: dict[str, tuple[float, str]] = {}
_LOCKS: dict[str, asyncio.Lock] = {}
NOW_TTL = 20.0


def parse_title(meta: bytes) -> str:
    """"StreamTitle='Artist - Title';StreamUrl='';" -> "Artist - Title"."""
    text = meta.rstrip(b"\0").decode("utf-8", "replace")
    if "�" in text:
        text = meta.rstrip(b"\0").decode("latin-1")
    m = re.search(r"StreamTitle='(.*?)';", text, re.S)
    title = (m.group(1) if m else "").strip()
    # stations put adverts and their own name in it now and then; keep it short
    return re.sub(r"\s+", " ", title)[:200]


async def read_now(url: str, timeout: float = 8.0) -> str:
    """One metadata block from the stream ("" when the station sends none)."""
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout)) as s:
        async with s.get(url, headers={"Icy-MetaData": "1", "User-Agent": "TVProxy radio"}) as r:
            metaint = int(r.headers.get("icy-metaint") or 0)
            if r.status != 200 or not metaint or metaint > 256 * 1024:
                return ""
            await r.content.readexactly(metaint)
            n = (await r.content.readexactly(1))[0] * 16
            return parse_title(await r.content.readexactly(n)) if n else ""


async def now_playing(url: str) -> str:
    """read_now, kept NOW_TTL seconds per stream (one read for all listeners)."""
    hit = _NOW.get(url)
    if hit and time.time() - hit[0] < NOW_TTL:
        return hit[1]
    lock = _LOCKS.setdefault(url, asyncio.Lock())
    async with lock:
        hit = _NOW.get(url)
        if hit and time.time() - hit[0] < NOW_TTL:
            return hit[1]
        try:
            title = "" if ".m3u8" in url else await read_now(url)
        except (aiohttp.ClientError, asyncio.TimeoutError, asyncio.IncompleteReadError, OSError, ValueError):
            title = ""
        # an empty block means "unchanged" on some servers: keep the last title then
        if not title and hit:
            title = hit[1]
        _NOW[url] = (time.time(), title)
        return title


# --- logos: fetched once from the address on the website, kept on the server ----------------------

IMAGE_TYPES = {"image/png": ".png", "image/jpeg": ".jpg", "image/svg+xml": ".svg", "image/webp": ".webp",
               "image/gif": ".gif", "image/x-icon": ".ico", "image/vnd.microsoft.icon": ".ico"}


def logo_version(st: dict) -> str:
    """Changes when the logo address changes (so the apps fetch the new picture)."""
    return hashlib.sha1(st.get("logo_url", "").encode()).hexdigest()[:8]


async def logo_file(st: dict, folder: Path) -> tuple[Path, str] | None:
    """(file, content type) of the station's logo; downloaded the first time (max 2 MB)."""
    base = f"{st['id']}-{logo_version(st)}"
    for ctype, ext in IMAGE_TYPES.items():
        f = folder / (base + ext)
        if f.is_file():
            return f, ctype
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=15)) as s:
            async with s.get(st["logo_url"], allow_redirects=True, headers={"User-Agent": "TVProxy/1.0 (radio logos)"}) as r:
                ctype = (r.headers.get("Content-Type") or "").split(";")[0].strip().lower()
                data = await r.content.read(2 * 1024 * 1024 + 1)
                if r.status != 200 or ctype not in IMAGE_TYPES or not data or len(data) > 2 * 1024 * 1024:
                    return None
    except (aiohttp.ClientError, asyncio.TimeoutError, OSError):
        return None
    folder.mkdir(parents=True, exist_ok=True)
    for old in folder.glob(f"{st['id']}-*"):
        old.unlink(missing_ok=True)
    f = folder / (base + IMAGE_TYPES[ctype])
    tmp = f.with_suffix(".tmp")
    tmp.write_bytes(data)
    tmp.replace(f)
    return f, ctype


def set_logo(db, sid: int, url: str) -> None:
    ensure(db)
    db.execute("UPDATE radio_stations SET logo_url=? WHERE id=?", (url, sid))
    db.commit()
