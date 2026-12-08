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
import json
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
    ("NPO Klassiek", "Nederland", "https://icecast.omroep.nl/radio4-bb-mp3", "https://www.nporadio4.nl"),
    ("NPO Radio 5", "Nederland", "https://icecast.omroep.nl/radio5-bb-mp3", "https://www.nporadio5.nl"),
    ("NPO FunX", "Nederland", "https://icecast.omroep.nl/funx-bb-mp3", "https://www.funx.nl"),
    ("Radio 538", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/RADIO538.mp3", "https://www.538.nl"),
    ("Qmusic", "Nederland", "https://stream.qmusic.nl/qmusic/mp3", "https://qmusic.nl"),
    ("Qmusic Non-Stop", "Nederland", "https://icecast-qmusicnl-cdp.triple-it.nl/Qmusic_nl_nonstop_96.mp3", "https://qmusic.nl"),
    ("Joe", "Nederland", "https://stream.joe.nl/joe/mp3", "https://www.joe.nl"),
    ("Radio Veronica", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/VERONICA.mp3", "https://www.radioveronica.nl"),
    ("Sky Radio", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/SKYRADIO.mp3", "https://www.skyradio.nl"),
    ("Radio 10", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/RADIO10.mp3", "https://www.radio10.nl"),
    ("Radio 10 80's Hits", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/TLPSTR18.mp3", "https://www.radio10.nl"),
    ("Sky Radio 80's Hits", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/SRGSTR04.mp3", "https://www.skyradio.nl"),
    ("538 Dance Department", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/TLPSTR01.mp3", "https://www.538.nl"),
    ("KINK", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/KINK.mp3", "https://kink.nl"),
    ("Radio Decibel", "Nederland", "https://28033.live.streamtheworld.com/RADIODECIBEL.mp3", "https://www.decibel.nl"),
    ("100% NL", "Nederland", "https://stream.100p.nl/100pctnl.mp3", "https://100p.nl"),
    ("SLAM!", "Nederland", "https://stream.slam.nl/slam", "https://www.slam.nl"),
    ("Sublime", "Nederland", "https://playerservices.streamtheworld.com/api/livestream-redirect/SUBLIME.mp3", "https://www.sublime.nl"),
    ("Arrow Classic Rock", "Nederland", "https://stream.gal.io/arrow", "https://www.arrow.nl"),
    ("Kempen FM", "Nederland", "https://mediacp.audiostreamen.nl:2000/stream/8136", "https://www.kempenfm.nl"),
    ("Roslo Radio", "Nederland", "https://mediacp.audiostreamen.nl:2000/stream/8236", "https://www.rosloradio.nl"),
    ("BNR Nieuwsradio", "Nederland", "https://stream.bnr.nl/bnr_mp3_128_20", "https://www.bnr.nl"),
    ("MNM", "België", "https://icecast.vrtcdn.be/mnm-high.mp3", "https://www.mnm.be"),
    ("Studio Brussel", "België", "https://icecast.vrtcdn.be/stubru-high.mp3", "https://www.stubru.be"),
    ("Radio 1", "België", "https://icecast.vrtcdn.be/radio1-high.mp3", "https://www.radio1.be"),
    ("Radio 2", "België", "https://icecast.vrtcdn.be/ra2ant-high.mp3", "https://www.radio2.be"),
    ("Klara", "België", "https://icecast.vrtcdn.be/klara-high.mp3", "https://www.klara.be"),
    ("Qmusic België", "België", "https://icecast-qmusicbe-cdp.triple-it.nl/qmusic.mp3", "https://qmusic.be"),
    ("Joe België", "België", "https://icecast-qmusicbe-cdp.triple-it.nl/joe.mp3", "https://joe.be"),
    ("Willy", "België", "https://icecast-qmusicbe-cdp.triple-it.nl/willy.mp3", "https://willy.radio"),
    ("Nostalgie", "België", "https://stream.rcs.revma.com/5gd04cwptg0uv", "https://www.nostalgie.be"),
    ("Radio Contact", "België", "https://radiocontact.ice.infomaniak.ch/radiocontact-mp3-192.mp3", "https://www.radiocontact.be"),
    ("Slow Türk", "Türkiye", "https://stream.radyotvonline.net/hls/play/slowturk.m3u8", "https://www.slowturk.com.tr"),
    ("Kafa Radyo", "Türkiye", "https://moondigitaledge.radyotvonline.net/kafaradyo/playlist.m3u8", "https://kafaradyo.com"),
    ("Power FM", "Türkiye", "https://listen.powerapp.com.tr/powerfmadver/mpeg/icecast.audio", "https://www.powerapp.com.tr/radios/powerfm"),
    ("PowerTürk", "Türkiye", "https://listen.powerapp.com.tr/powerturk/mpeg/icecast.audio", "https://www.powerapp.com.tr/radios/powerturk"),
    ("Pal FM", "Türkiye", "https://ssl4.radyotvonline.com/radyohome/palfmhome.stream/playlist.m3u8", "https://www.palfm.com.tr"),
    ("Pal Nostalji", "Türkiye", "https://moondigitaledge.radyotvonline.net/palnostalji/playlist.m3u8", "https://www.palnostalji.com.tr"),
    ("Radyo 45'lik", "Türkiye", "https://stream.radyo45lik.com:4545/", "https://www.radyo45lik.com"),
    ("Fenomen Türk", "Türkiye", "https://live.radyofenomen.com/fenomenturk/128/icecast.audio", "https://www.radyofenomen.com"),
    ("Power Pop", "Türkiye", "https://listen.powerapp.com.tr/powerpop/mpeg/icecast.audio", "https://www.powerapp.com.tr"),
    ("Süper FM", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FM.mp3", "https://www.superfm.com.tr"),
    ("Metro FM", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FM.mp3", "https://www.metrofm.com.tr"),
    ("Joy Türk", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURK.mp3", "https://www.joyturk.com.tr"),
    ("Virgin Radio Türkiye", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIO.mp3", "https://www.virginradio.com.tr"),
    ("Kral FM", "Türkiye", "https://dygedge2.radyotvonline.net/kralfm/playlist.m3u8", "https://www.kralmuzik.com.tr"),
    ("Kral Pop", "Türkiye", "https://ssldyg.radyotvonline.com/smil/smil:kralpop.smil/playlist.m3u8", "https://www.kralmuzik.com.tr"),
    ("Radyo Fenomen", "Türkiye", "https://live.radyofenomen.com/fenomen/128/icecast.audio", "https://www.radyofenomen.com"),
    ("Radyo D", "Türkiye", "https://moondigitaledge2.radyotvonline.net/radyod/playlist.m3u8", "https://www.radyod.com"),
    ("Radyo Eksen", "Türkiye", "http://eksenwmp.radyotvonline.com/;stream.mp3", "https://www.radioeksen.com"),
    ("Alem FM", "Türkiye", "https://turkmedya.radyotvonline.net/alemfmaac", "https://www.alemfm.com"),
    ("Radyo Viva", "Türkiye", "https://radyoviva.radyotvonline.net/radyovivaaac", "https://www.radyoviva.com.tr"),
    ("Radyo Mydonose", "Türkiye", "https://playerservices.streamtheworld.com/api/livestream-redirect/RADIO_MYDONOSE.mp3", "https://www.mydonose.com"),
    ("NTV Radyo", "Türkiye", "http://ntvrdwmp.radyotvonline.com/", "https://www.ntvradyo.com.tr"),
    ("TRT FM", "Türkiye", "https://trt.radyotvonline.net/trtfm", "https://www.trtdinle.com"),
]


# The logos ship with TVProxy (app/radio_logos/, checked by eye on 2026-12-01), so they
# never depend on the station's site being reachable from the server. Radyo D has none
# yet (its site only carries the Kanal D logo) and shows its initials.
LOGO_DIR = Path(__file__).with_name("radio_logos")


def _slug(name: str) -> str:
    import unicodedata
    folded = unicodedata.normalize("NFKD", name.replace("ı", "i").replace("İ", "I").lower())
    folded = "".join(c for c in folded if not unicodedata.combining(c))
    return re.sub(r"[^a-z0-9]+", "-", folded).strip("-")


# spin-off channels and sister stations use the logo of the main station
LOGO_ALIASES = {"qmusic-non-stop": "qmusic", "qmusic-belgie": "qmusic", "joe-belgie": "joe",
                "radio-10-80-s-hits": "radio-10", "sky-radio-80-s-hits": "sky-radio", "538-dance-department": "radio-538"}


def builtin_logo(name: str) -> str:
    """'builtin:<slug>' when TVProxy has a logo for this station name, else ''."""
    slug = _slug(name)
    slug = LOGO_ALIASES.get(slug, slug)
    return f"builtin:{slug}" if any((LOGO_DIR / (slug + e)).is_file() for e in (".png", ".svg")) else ""


# the addresses the first version seeded: replaced by the built-in logo when still unchanged
_OLD_LOGOS = {'https://static.bnr.nl/assets/bnr-next/logo.png', 'https://mediacdns.karnaval.com/media/station_media/2/logos/meta_image.png', 'https://mediacdns.karnaval.com/media/station_media/1/default_images/meta_image.png?v=1.1', 'https://cdn.powergroup.com.tr/image/500x500/powerapp/channels/v3/logo_37.png?v=20', 'https://cdn1.kralmuzik.com.tr/media/content/19-05/17/kralfm.png', 'https://www.nporadio2.nl/apple-touch-icon.png', 'https://upload.wikimedia.org/wikipedia/commons/7/70/Qmusic_logo.svg', 'https://upload.wikimedia.org/wikipedia/commons/thumb/1/19/Radio_10_logo_2019.svg/250px-Radio_10_logo_2019.svg.png', 'https://mediacdns.karnaval.com/media/station_media/15/logos/meta_image.png?v=110924010456', 'https://www.kempenfm.nl/wp-content/uploads/2018/08/cropped-Logo-copy-192x192.png', 'https://cdn.radyofenomen.com/artwork/logo20.png', 'https://www.nporadio1.nl/svg/npo_radio1_logo.svg', 'https://upload.wikimedia.org/wikipedia/tr/9/9f/Kral_Pop_logosu.png', 'https://www.npo3fm.nl/apple-touch-icon.png', 'https://cmde4gpbhib.b-cdn.net/w_320,h_320,q_85/4k3hucsw1kfn-radio-veronica-programma-thumbnail.jpg', 'https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Sky_Radio_logo_2019.svg/250px-Sky_Radio_logo_2019.svg.png'}


_READY: set[str] = set()


def ensure(db: sqlite3.Connection) -> None:
    """The tables, the default list once (stations removed later stay removed), and
    the upgrades: v2 = built-in logos and the stations added since (Arrow Classic Rock)."""
    db.executescript(SCHEMA)
    done = {r[0] for r in db.execute("SELECT k FROM radio_meta")}
    now = time.time()
    if "seeded" not in done:
        for i, (name, country, url, home) in enumerate(DEFAULT_STATIONS):
            db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                       "VALUES (?,?,?,?,?,?,?)", (name, country, url, builtin_logo(name), home, (i + 1) * 10, now))
        db.executemany("INSERT INTO radio_meta (k, v) VALUES (?, ?)", [("seeded", str(now))] + [(v, str(now)) for v, _ in ADDED])
        db.commit()
        return
    _added(db, done, now)


# stations added to the default list later: given to existing lists once, per upgrade
ADDED = [("v2", ["Arrow Classic Rock"]), ("v3", ["Roslo Radio", "MNM", "Studio Brussel"]),
         ("v4", ["NPO Klassiek", "NPO Radio 5", "NPO FunX", "Qmusic Non-Stop", "Joe", "Radio 10 80's Hits",
                 "Sky Radio 80's Hits", "538 Dance Department", "KINK", "Radio Decibel", "Radio 1", "Radio 2", "Klara",
                 "Qmusic België", "Joe België", "Willy", "Nostalgie", "Radio Contact", "Radyo Eksen", "Alem FM",
                 "Radyo Viva", "Radyo Mydonose", "NTV Radyo"]),
         ("v5", ["Slow Türk", "Kafa Radyo", "PowerTürk", "Pal FM", "Pal Nostalji", "Radyo 45'lik", "Fenomen Türk"])]

# v5 also puts these Turkish stations first, in this order (the user's choice, 2026-12-01)
V5_TR_FIRST = ["Slow Türk", "Kafa Radyo", "Virgin Radio Türkiye", "Power FM", "PowerTürk", "Pal FM", "Pal Nostalji",
               "Radyo 45'lik", "Fenomen Türk"]


def _added(db: sqlite3.Connection, done: set, now: float) -> None:
    order = [d[0] for d in DEFAULT_STATIONS]
    by_name = {d[0]: d for d in DEFAULT_STATIONS}
    for version, new in ADDED:
        if version in done:
            continue
        if version == "v2":
            for sid, name, logo in db.execute("SELECT id, name, logo_url FROM radio_stations").fetchall():
                if (not logo or logo in _OLD_LOGOS) and builtin_logo(name):
                    db.execute("UPDATE radio_stations SET logo_url=? WHERE id=?", (builtin_logo(name), sid))
        names = {r[0] for r in db.execute("SELECT name FROM radio_stations")}
        for name in new:
            if name in names:
                continue
            _, country, url, home = by_name[name]
            # just after the station it follows in the default list (or the last one before it)
            sort = 100000
            for prev in reversed(order[:order.index(name)]):
                row = db.execute("SELECT sort FROM radio_stations WHERE name=?", (prev,)).fetchone()
                if row:
                    sort = row[0] + 1
                    break
            db.execute("INSERT INTO radio_stations (name, country, stream_url, logo_url, homepage, sort, created_at) "
                       "VALUES (?,?,?,?,?,?,?)", (name, country, url, builtin_logo(name), home, sort, now))
            names.add(name)
        if version == "v5":
            _put_first(db, "Türkiye", V5_TR_FIRST)
        db.execute("INSERT INTO radio_meta (k, v) VALUES (?, ?)", (version, str(now)))
        db.commit()


def _put_first(db: sqlite3.Connection, country: str, names: list[str]) -> None:
    """The stations of [country] in [names] first (in that order), the others after them as they were;
    they keep the places (sort values) the country already had."""
    rows = db.execute("SELECT id, name, sort FROM radio_stations WHERE country=? ORDER BY sort, id", (country,)).fetchall()
    rank = {n: i for i, n in enumerate(names)}
    ordered = sorted(rows, key=lambda r: (rank.get(r[1], len(names)), r[2], r[0]))
    slots = sorted(r[2] for r in rows)
    for i in range(1, len(slots)):          # equal sort values: make room so the order holds
        if slots[i] <= slots[i - 1]:
            slots[i] = slots[i - 1] + 1
    for r, sort in zip(ordered, slots):
        db.execute("UPDATE radio_stations SET sort=? WHERE id=?", (sort, r[0]))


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
        if v and not re.match(r"^https?://\S+$", v) and not (v is logo and re.fullmatch(r"builtin:[a-z0-9-]+", v)):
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


# --- now playing from the station's own website (streams that carry no ICY titles) ---------------------
#
# A table of stream address -> where the station's website/player gets the current song. Only used when the
# stream itself gives no title (or only the station's name). Each answer says when the song started and how long
# it is: a song that ended a while ago (news, adverts) gives "" instead of a stale title.
# Only sources that answer tv-proxy under its own name ("TVProxy radio"): a site that blocks unknown clients
# (DPG Media's Qmusic/Joe/Willy API) is left alone, not fooled with a browser's name.

WEB_SLACK = 45.0                   # seconds after the song's end that it still counts as playing

_TRITON = re.compile(r"streamtheworld\.com/(?:api/livestream-redirect/)?([A-Za-z0-9_]+?)\.(?:mp3|aac)\b", re.I)
_STATION_ONLY = re.compile(r"^VRT\b", re.I)          # an ICY "title" that is just the station's name
_AD_MARKER = re.compile(r"^(ad_?break|ad_start|ad_end|dynamic_break)\w*$", re.I)

_VRT_GQL = "https://www.vrt.be/vrtnu-api/graphql/public/v1"
_VRT_QUERY = "query($id:ID!){page(id:$id){...on PlaybackPage{title player{title subtitle secondaryMeta{value}}}}}"

# stream address (regex) -> (kind, argument). Found on the stations' own websites/players (2026-12); each answers
# tv-proxy under its own name.
_WEB = [
    # Kral FM (radio_id=112) is left out: its rds/mobile answer stood still for 20+ minutes on 2026-12-02
    (r"radyotvonline\.com/smil/smil:kralpop", "kral", "113"),
    (r"radyotvonline\.net/radyod/", "radyod", ""),
    (r"trt\.radyotvonline\.net/trtfm", "trt", "/channel/trt-fm-turkce-pop"),
    (r"eksenwmp\.radyotvonline\.com", "eksen", ""),
    (r"radyoviva\.radyotvonline\.net", "hls", "https://listen.radyotvonline.net/hls/play/adsonline_radyoviva.m3u8"),
    (r"ntvrdwmp\.radyotvonline\.com", "ntv", ""),
    (r"radyotvonline\.net/hls/play/slowturk", "slowturk", ""),
    (r"radyotvonline\.net/kafaradyo/", "hls", "https://listen.radyotvonline.net/hls/play/kafaradyo.m3u8"),
    (r"palfmhome\.stream", "pal", "3"),
    (r"radyotvonline\.net/palnostalji/", "pal", "2"),
    (r"listen\.powerapp\.com\.tr/powerfm", "power", "powerfm"),
    (r"listen\.powerapp\.com\.tr/powerpop/", "power", "powerpop"),
    (r"listen\.powerapp\.com\.tr/powerturk/", "power", "powerturk"),
    (r"radyofenomen\.com/fenomen/", "fenomen", "20"),
    (r"radyofenomen\.com/fenomenturk/", "fenomen", "40"),
    (r"icecast\.vrtcdn\.be/mnm-", "vrt", "mnm"),
    (r"icecast\.vrtcdn\.be/stubru-", "vrt", "studio-brussel"),
    (r"icecast\.vrtcdn\.be/radio1-", "vrt", "radio1"),
    (r"icecast\.vrtcdn\.be/ra2ant-", "vrt", "radio2-antwerpen"),
    (r"icecast\.vrtcdn\.be/klara-", "vrt", "klara"),
    (r"radiocontact\.ice\.infomaniak\.ch", "radioplayer", "056/1"),          # Radioplayer Belgium
    (r"stream\.bnr\.nl/", "radioplayer", "528/501"),                         # Radioplayer NL (programme)
]


def web_source(url: str) -> tuple[str, str] | None:
    """(kind, argument) of the website's now-playing for this stream, or None."""
    m = _TRITON.search(url)
    if m:
        return "triton", m.group(1)
    for pattern, kind, arg in _WEB:
        if re.search(pattern, url, re.I):
            return kind, arg
    return None


def _fresh(start: float, duration: float, now: float) -> bool:
    return start > 0 and (duration <= 0 or start + duration + WEB_SLACK >= now)


def _join(artist, title) -> str:
    artist, title = str(artist or "").strip().lstrip("﻿"), str(title or "").strip().lstrip("﻿")
    text = f"{artist} - {title}" if artist and title else (title or artist)
    return re.sub(r"\s+", " ", text)[:200]


def parse_triton(xml_text: str, now: float) -> str:
    """Triton's nowplaying XML -> "Artist - Title" ("" when the last song is over)."""
    import xml.etree.ElementTree as ET
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return ""
    info = root.find("nowplaying-info")
    if info is None:
        return ""
    props = {p.get("name"): (p.text or "").strip() for p in info.findall("property")}
    try:
        start = float(props.get("cue_time_start") or info.get("timestamp") or 0)
        start = start / 1000 if start > 1e11 else start
        duration = float(props.get("cue_time_duration") or 0) / 1000
    except ValueError:
        return ""
    if not _fresh(start, duration, now):
        return ""
    return _join(props.get("track_artist_name", ""), props.get("cue_title", ""))


_START: dict[str, tuple[str, float]] = {}    # stream -> (title, when it started) as the website said


def web_started(kind: str, arg: str, data, now: float) -> float:
    """When the song now on began (epoch seconds), for the websites that say so (directly or as elapsed /
    remaining seconds); 0 when not known."""
    try:
        if kind == "triton":
            import xml.etree.ElementTree as ET
            info = ET.fromstring(data).find("nowplaying-info")
            props = {p.get("name"): (p.text or "").strip() for p in info.findall("property")}
            start = float(props.get("cue_time_start") or info.get("timestamp") or 0)
            return start / 1000 if start > 1e11 else start
        if kind == "power":
            tl = ((data.get("data") or {}).get("timeline") or [{}])[0]
            if tl.get("duration") is not None and tl.get("remainingSeconds") is not None:
                return now - (float(tl["duration"]) - float(tl["remainingSeconds"]))
        if kind == "fenomen":
            tl = (_first(data.get("response"), channel_id=arg).get("timeline") or [{}])[0]
            if tl.get("elapsedTime") is not None:
                return now - float(tl["elapsedTime"])
        if kind == "radioplayer":
            it = _first((data.get("results") or {}).get(arg.split("/")[1]), type="PE_E")
            if it.get("startTime") and it.get("song"):
                return float(it["startTime"])
    except Exception:                                  # noqa: BLE001 (any odd answer: not known)
        return 0.0
    return 0.0


def song_start(url: str, title: str) -> float:
    """When this title began on this stream, if its website said so (0: not known)."""
    hit = _START.get(url)
    return hit[1] if hit and title and hit[0] == title else 0.0


def _first(items, **match):
    for it in items or []:
        if isinstance(it, dict) and all(str(it.get(k)) == str(v) for k, v in match.items()):
            return it
    return {}


def last_extinf(m3u8: str) -> str:
    """The title of the newest segment: "#EXTINF:<dur>,Artist - Title,<cover>" -> "Artist - Title"."""
    for line in reversed(m3u8.replace("\r", "").splitlines()):
        if line.startswith("#EXTINF:"):
            rest = line.split(",", 1)[1] if "," in line else ""
            title = re.sub(r",\s*https?://\S*$", "", rest).strip().strip("-").strip()     # "- PROMO" (no artist)
            return "" if not title or title.upper() in ("SLOWTURK",) else re.sub(r"\s+", " ", title)[:200]
    return ""


def parse_web(kind: str, arg: str, data, now: float) -> str:
    """One website answer (already decoded: dict/list/str) -> "Artist - Title" or the programme, "" when none."""
    try:
        if kind == "kral":                       # their fields are swapped: SongName holds the artist
            cur = data.get("CurrentSong") or {}
            text = _join(cur.get("SongName"), cur.get("ArtistName"))
            return "" if text.upper() in ("REKLAM", "") else text
        if kind == "radyod":
            return _join(data.get("ArtistName"), data.get("SongName"))
        if kind == "trt":
            cur = data.get("current") or {}
            return _join("", cur.get("name"))                      # the programme (no song is published)
        if kind == "eksen":
            return _join("", data.get("NowPlayingArtist")) if not data.get("NowPlayingTrack") else \
                _join(data.get("NowPlayingArtist"), data.get("NowPlayingTrack"))
        if kind == "ntv":
            return _join("", _first(data.get("data"), is_on_air=True).get("program_name"))
        if kind == "slowturk":
            return _join(data.get("artist"), data.get("title")) if data.get("status", "happening") == "happening" else ""
        if kind == "pal":
            it = _first(data.get("data"), station_id=arg)
            return _join(it.get("artist_name"), it.get("song_title"))
        if kind == "power":
            tl = ((data.get("data") or {}).get("timeline") or [{}])[0]
            if not tl.get("artistTitle"):                           # a jingle or an advert
                return ""
            return _join(tl.get("artistTitle"), tl.get("songTitle"))
        if kind == "fenomen":
            tl = (_first(data.get("response"), channel_id=arg).get("timeline") or [{}])[0]
            artist = " ".join(x for x in (tl.get("artistTitle"), tl.get("artistVisibleExtra")) if x)
            return _join(artist, tl.get("songTitle"))
        if kind == "vrt":
            page = (data.get("data") or {}).get("page") or {}
            pl = page.get("player") or {}
            norm = lambda s: re.sub(r"\W+", "", str(s or "").lower())
            station = norm(page.get("title"))[:6]
            # between songs VRT gives the station (in subtitle or title) and the presenter: no song now
            if not pl.get("subtitle") or not station or norm(pl.get("subtitle")).startswith(station) \
                    or norm(pl.get("title")) == norm(page.get("title")):
                return ""
            return _join(pl.get("subtitle"), pl.get("title"))
        if kind == "radioplayer":
            rp = arg.split("/")[1]
            it = _first((data.get("results") or {}).get(rp), type="PE_E")
            try:
                start, stop = float(it.get("startTime") or 0), float(it.get("stopTime") or 0)
            except ValueError:
                start = stop = 0
            if stop and stop + WEB_SLACK < now:
                return ""
            if rp == "501":                                         # BNR: talk radio, the programme
                return _join("", it.get("name"))
            return _join(it.get("artistName"), it.get("name")) if it.get("song") else ""
    except (AttributeError, IndexError, TypeError, ValueError):
        return ""
    return ""


async def read_web(url: str, timeout: float = 8.0) -> str:
    """The song (or programme) from the station's website for this stream ("" when unknown or between songs)."""
    src = web_source(url)
    if src is None:
        return ""
    kind, arg = src
    headers = {"User-Agent": "TVProxy radio", "Accept": "application/json, text/xml, */*"}
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout), headers=headers) as s:
        async def get_text(u, **kw):
            async with s.request(kw.pop("method", "GET"), u, **kw) as r:
                return (await r.text(encoding="utf-8")).lstrip("﻿") if r.status == 200 else None

        async def get_json(u, **kw):
            text = await get_text(u, **kw)
            return json.loads(text) if text else None

        if kind == "triton":
            text = await get_text("https://np.tritondigital.com/public/nowplaying?mountName=%s&numberToFetch=1&eventType=track" % arg)
            return _noted(url, parse_triton(text, time.time()), web_started(kind, arg, text, time.time())) if text else ""
        if kind == "hls":                       # the station's web-player HLS: master -> variant -> last #EXTINF
            master = await get_text(arg) or ""
            variant = next((x.strip() for x in master.replace("\r", "").splitlines() if x.strip() and not x.startswith("#")), "")
            if variant:
                from urllib.parse import urljoin
                return last_extinf(await get_text(urljoin(arg, variant)) or "")
            return last_extinf(master)
        if kind == "kral":
            data = await get_json(f"https://www.kralmuzik.com.tr/rds/mobile?radio_id={arg}")
        elif kind == "radyod":
            data = await get_json("https://api.radyod.com/broadcast")
        elif kind == "trt":
            data = await get_json("https://www.trtdinle.com/api/detail?path=" + arg)
        elif kind == "eksen":
            data = await get_json("https://www.radioeksen.com/umbraco/surface/Player/EksenPlayerSong")
        elif kind == "ntv":
            data = await get_json("https://api.ntvradyo.com.tr/api/broadcastSchedule/GetTodayScheduleLite")
        elif kind == "slowturk":
            data = await get_json("https://www.slowturk.com.tr/api/contents/player")
        elif kind == "pal":
            data = await get_json("https://api.paldigital.com.tr/app/get_current_track/all")
        elif kind == "power":
            data = await get_json(f"https://api.powergroup.com.tr/v3/Route/get?url=/radios/{arg}", method="POST",
                                  data={"client": "web"})
        elif kind == "fenomen":
            data = await get_json("https://api.radyofenomen.com/Channels/?appRef=FenomenWebV2")
        elif kind == "vrt":
            data = await get_json(_VRT_GQL, method="POST", json={"query": _VRT_QUERY,
                                  "variables": {"id": f"/vrtmax/livestream/audio/{arg}/"}},
                                  headers={"X-VRT-CLIENT-NAME": "tvproxy", "X-VRT-CLIENT-VERSION": "1.0"})
        elif kind == "radioplayer":
            country, rp = arg.split("/")
            data = await get_json(f"https://core-search.radioplayer.cloud/{country}/qp/v4/onair?rpIds={rp}")
        else:
            return ""
        if data is None:
            return ""
        return _noted(url, parse_web(kind, arg, data, time.time()), web_started(kind, arg, data, time.time()))


def _noted(url: str, title: str, start: float) -> str:
    _START[url] = (title, start)
    return title


def recording_title(station: str, song: str) -> str:
    """The title of a recording of [station]: the song that was playing.

    Some stations put their own name in the song title ("NPO Radio 1 - Song"),
    so the name is only added when it is not there yet."""
    station = (station or "").strip()
    song = (song or "").strip()
    if not song:
        return station
    if station and song.casefold().startswith(station.casefold()):
        return song
    return f"{station} - {song}" if station else song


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
        if _AD_MARKER.search(title):                 # "adbreak", "ad_start_29885", "dynamic_break_3": not a song
            title = ""
        if (not title or _STATION_ONLY.search(title)) and web_source(url):
            try:
                title = await read_web(url)          # "" there: between songs (not the station's name instead)
            except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError):
                title = "" if _STATION_ONLY.search(title) else title
        # an empty block means "unchanged" on some servers: keep the last title then (not for a website source:
        # there "" means the song is over)
        if not title and hit and not web_source(url):
            title = hit[1]
        _NOW[url] = (time.time(), title)
        return title


# --- logos: fetched once from the address on the website, kept on the server ----------------------

IMAGE_TYPES = {"image/png": ".png", "image/jpeg": ".jpg", "image/svg+xml": ".svg", "image/webp": ".webp",
               "image/gif": ".gif", "image/x-icon": ".ico", "image/vnd.microsoft.icon": ".ico"}


def _builtin_file(logo_url: str) -> Path | None:
    if not logo_url.startswith("builtin:"):
        return None
    slug = logo_url[8:]
    if not re.fullmatch(r"[a-z0-9-]+", slug):
        return None
    for e in (".png", ".svg"):
        if (LOGO_DIR / (slug + e)).is_file():
            return LOGO_DIR / (slug + e)
    return None


def logo_version(st: dict) -> str:
    """Changes when the logo (address, or the built-in file) changes, so the apps fetch the new picture."""
    url = st.get("logo_url", "")
    f = _builtin_file(url)
    data = url.encode() + (f.read_bytes() if f else b"")
    return hashlib.sha1(data).hexdigest()[:8]


async def logo_file(st: dict, folder: Path) -> tuple[Path, str] | None:
    """(file, content type) of the station's logo; downloaded the first time (max 2 MB)."""
    f = _builtin_file(st["logo_url"])
    if f:
        return f, "image/svg+xml" if f.suffix == ".svg" else "image/png"
    if st["logo_url"].startswith("builtin:"):
        return None
    base = f"{st['id']}-{logo_version(st)}"
    for ctype, ext in IMAGE_TYPES.items():
        f = folder / (base + ext)
        if f.is_file():
            return f, ctype
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=15)) as s:
            async with s.get(st["logo_url"], allow_redirects=True, headers={"User-Agent": "TVProxy/1.0 (radio logos)"}) as r:
                ctype = (r.headers.get("Content-Type") or "").split(";")[0].strip().lower()
                data = bytearray()          # the whole body (content.read(n) gives only what has arrived)
                async for chunk in r.content.iter_chunked(64 * 1024):
                    data += chunk
                    if len(data) > 2 * 1024 * 1024:
                        break
                data = bytes(data)
                length = r.headers.get("Content-Length")
                if r.status != 200 or ctype not in IMAGE_TYPES or not data or len(data) > 2 * 1024 * 1024 \
                        or (length and length.isdigit() and int(length) != len(data)):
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
