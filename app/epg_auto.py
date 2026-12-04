"""More guide: the live channels without a guide matched automatically to EPGShare's free XMLTV files per country.

After the daily guide refresh (epg.EpgRefresher: tvgids.nl and the Turkish sites, which stay first), this
downloads the country files (https://epgshare01.online/epgshare01/epg_ripper_<CC>.xml.gz, a few MB each) of the
countries in use: the countries of anyone's favourite channels, and always NL and TR. Each live channel of such a
country in a playlist, without a guide yet, gets the guide channel whose name is the same once quality marks and
the country prefix are left out ("NL: RTL Z FHD" = "RTL Z"). Programmes go into epg_programs like the others.
"""
from __future__ import annotations

import gzip
import io
import json
import logging
import re
import sqlite3
import time
import unicodedata
import xml.etree.ElementTree as ET
from datetime import datetime

import aiohttp

logger = logging.getLogger("tvproxy.epg_auto")

BASE = "https://epgshare01.online/epgshare01/epg_ripper_{cc}.xml.gz"     # tests point this at a local server
UA = "TVProxy EPG"
DAYS = 4
MAX_BYTES = 40 * 1024 * 1024
FILES = {"NL": "NL1", "BE": "BE2", "UK": "UK1", "GB": "UK1", "TR": "TR1", "DE": "DE1", "FR": "FR1", "SE": "SE1",
         "DK": "DK1", "NO": "NO1", "FI": "FI1", "IT": "IT1", "ES": "ES1", "PT": "PT1", "PL": "PL1", "US": "US1",
         "CA": "CA1", "AL": "AL1"}
ALWAYS = ("NL", "TR")
GROUP_COUNTRY = {"netherland": "NL", "nederland": "NL", "belgium": "BE", "belgië": "BE", "united kingdom": "UK",
                 "turkey": "TR", "türkiye": "TR", "turkiye": "TR", "germany": "DE", "deutschland": "DE",
                 "france": "FR", "sweden": "SE", "denmark": "DK", "norway": "NO", "finland": "FI", "italy": "IT",
                 "spain": "ES", "portugal": "PT", "poland": "PL", "usa": "US", "canada": "CA", "albania": "AL"}
_PREFIX = re.compile(r"^\s*([A-Z]{2,3})\s*[:|]\s*")
_QUALITY = re.compile(r"\b(fhd|uhd|hd|sd|4k|8k|hevc|h\.?265|h\.?264|50 ?fps|60 ?fps|fps|raw|backup|vip|lq|hq|multi[- ]?audio|"
                      r"multi[- ]?sub|nl|tr|uk|be|de|ᴴᴰ|ᵁᴴᴰ)\b", re.I)
_TURKISH = str.maketrans({"İ": "i", "I": "i", "ı": "i", "Ş": "s", "ş": "s", "Ğ": "g", "ğ": "g", "Ü": "u", "ü": "u",
                          "Ö": "o", "ö": "o", "Ç": "c", "ç": "c"})


def name_key(name: str) -> str:
    """'NL: RTL Z FHD' -> 'rtlz'; 'TR: SİNEMA AİLE HD [Multi-Audio]' -> 'sinemaaile'; '+1' stays ('bbconeplus1')."""
    t = _PREFIX.sub("", name or "")
    t = re.sub(r"\[[^\]]*\]|\([^)]*\)", " ", t)
    t = t.translate(_TURKISH)
    t = unicodedata.normalize("NFKD", t)
    t = "".join(c for c in t if not unicodedata.combining(c)).lower().replace("&", " and ").replace("+1", " plus1 ")
    t = re.sub(r"\b[48] ?k\b|\b1080 ?p\b|\b720 ?p\b", " ", t)
    t = re.sub(r"(?<=\d)(?=[a-z])|(?<=[a-z])(?=\d)", " ", t)          # "1HD" -> "1 HD", "FHD1" -> "FHD 1"
    t = re.sub(r"\b(p ?50|p ?60|\d{3,4} ?p)\b", " ", t)              # P50, 1080P
    t = _QUALITY.sub(" ", t)
    t = t.replace("sports", "sport")
    return re.sub(r"[^a-z0-9]+", "", t).replace("plus 1", "plus1")


def country_of(name: str, group: str) -> str:
    m = _PREFIX.match(name or "")
    if m and m.group(1).upper() in FILES:
        return m.group(1).upper()
    g = (group or "").split(" - ")[0].strip().casefold()
    return GROUP_COUNTRY.get(g, "")


def parse_xmltv(data: bytes, since: float, until: float) -> tuple[dict[str, list[str]], dict[str, list[dict]]]:
    """(guide channel id -> its display names, guide channel id -> programmes [{start, stop, title, description}])."""
    names: dict[str, list[str]] = {}
    progs: dict[str, list[dict]] = {}
    for _, el in ET.iterparse(io.BytesIO(data), events=("end",)):
        if el.tag == "channel":
            names[el.get("id") or ""] = [d.text or "" for d in el.findall("display-name")]
            el.clear()
        elif el.tag == "programme":
            start, stop = _time(el.get("start")), _time(el.get("stop"))
            if start and stop and stop > since and start < until:
                progs.setdefault(el.get("channel") or "", []).append({
                    "start": start, "stop": stop, "title": (el.findtext("title") or "").strip()[:300],
                    "description": (el.findtext("desc") or "").strip()[:2000]})
            el.clear()
    return names, progs


def _time(v: str | None) -> float | None:
    if not v:
        return None
    try:
        return datetime.strptime(v.strip(), "%Y%m%d%H%M%S %z").timestamp()
    except ValueError:
        try:
            return datetime.strptime(v.strip()[:14], "%Y%m%d%H%M%S").timestamp()
        except ValueError:
            return None


def match(channels: list[dict], names: dict[str, list[str]], progs: dict[str, list[dict]]) -> dict[int, str]:
    """provider channel id -> guide channel id, by the same name key (the guide channel with the most programmes
    when several have it)."""
    by_key: dict[str, str] = {}
    for gid, ns in names.items():
        if not progs.get(gid):
            continue
        for n in ns:
            k = name_key(n)
            for kk in (k, k[:-2] if k.endswith("tv") and len(k) > 4 else ""):     # "360 TV" = "360"
                if kk and (kk not in by_key or len(progs[gid]) > len(progs[by_key[kk]])):
                    by_key[kk] = gid
    out = {}
    for c in channels:
        k = name_key(c["display_name"])
        gid = by_key.get(k) or (by_key.get(k[:-1]) if k.endswith("1") and not k.endswith("plus1") else None) or \
            (by_key.get(k[:-2]) if k.endswith("tv") and len(k) > 4 else None)
        if gid:                                    # ("Bein Sports 1" is the guide's "Beinsports")
            out[c["id"]] = gid
    return out


def _wanted(db) -> tuple[set[str], dict[str, list[dict]]]:
    """(countries to fetch, country -> live channels in a playlist without a guide)."""
    from . import today
    allowed = today.all_playlists(db)
    sql, params = today._in_playlist(db, "SELECT id, display_name, description FROM channels WHERE enabled=1 "
                                     "AND upstream_path NOT LIKE '%/movie/%' AND upstream_path NOT LIKE '%/series/%'",
                                     allowed)
    mapped = {r[0] for r in db.execute("SELECT channel_id FROM epg_mappings")}
    favs: set[int] = set()
    for r in db.execute("SELECT favorite_channels FROM viewers WHERE disabled=0"):
        favs.update(json.loads(r[0] or "[]"))
    try:
        for r in db.execute("SELECT favorites FROM app_profiles"):
            favs.update(json.loads(r[0] or "[]"))
    except sqlite3.OperationalError:
        pass
    countries = set(ALWAYS)
    todo: dict[str, list[dict]] = {}
    for r in db.execute(sql, params):
        cc = country_of(r[1], r[2])
        if not cc:
            continue
        if r[0] in favs:
            countries.add(cc)
        if r[0] not in mapped:
            todo.setdefault(cc, []).append({"id": r[0], "display_name": r[1]})
    return countries, todo


async def _download(session: aiohttp.ClientSession, cc: str) -> bytes | None:
    url = BASE.format(cc=FILES[cc])
    async with session.get(url, headers={"User-Agent": UA}) as r:
        if r.status != 200:
            logger.info("epg-auto %s: HTTP %s", cc, r.status)
            return None
        raw = bytearray()
        async for chunk in r.content.iter_chunked(256 * 1024):
            raw += chunk
            if len(raw) > MAX_BYTES:
                return None
    return gzip.decompress(bytes(raw)) if raw[:2] == b"\x1f\x8b" else bytes(raw)


def _store(db_path: str, cc: str, mapping: dict[int, str], names: dict, progs: dict) -> int:
    db = sqlite3.connect(db_path)
    try:
        now = time.time()
        n = 0
        for cid, gid in mapping.items():
            guide_id = f"epgshare:{gid}"
            gname = (names.get(gid) or [gid])[0]
            db.execute("INSERT OR REPLACE INTO epg_mappings VALUES (?,?,?,?,?,?,?)",
                       (cid, f"epgshare01:{FILES[cc]}", gid, guide_id, gname, 0.9, now))
            for p in progs.get(gid, []):
                db.execute("INSERT OR REPLACE INTO epg_programs(channel_id,guide_channel_id,start_at,end_at,title,"
                           "description,updated_at) VALUES(?,?,?,?,?,?,?)",
                           (cid, guide_id, p["start"], p["stop"], p["title"], p["description"], now))
                n += 1
        db.commit()
        return n
    finally:
        db.close()


async def run(db_path: str) -> dict:
    """One round: {"countries": {cc: matched channels}, "programmes": n}."""
    import asyncio

    def wanted():
        db = sqlite3.connect(db_path)
        try:
            from . import epg
            epg._schema(db)
            return _wanted(db)
        finally:
            db.close()
    countries, todo = await asyncio.to_thread(wanted)
    out = {"countries": {}, "programmes": 0}
    since, until = time.time() - 6 * 3600, time.time() + DAYS * 86400
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=120)) as session:
        for cc in sorted(countries):
            if not todo.get(cc) or cc not in FILES:
                continue
            try:
                data = await _download(session, cc)
            except (aiohttp.ClientError, asyncio.TimeoutError, OSError, EOFError) as exc:
                logger.info("epg-auto %s: %s", cc, exc)
                continue
            if not data:
                continue
            try:
                names, progs = await asyncio.to_thread(parse_xmltv, data, since, until)
            except ET.ParseError as exc:
                logger.info("epg-auto %s: not XMLTV (%s)", cc, exc)
                continue
            mapping = match(todo[cc], names, progs)
            out["countries"][cc] = len(mapping)
            out["programmes"] += await asyncio.to_thread(_store, db_path, cc, mapping, names, progs)
    logger.info("epg-auto matched=%s programmes=%d", out["countries"], out["programmes"])
    return out
