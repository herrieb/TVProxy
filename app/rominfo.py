"""The cover and the story of a game, looked up by its name.

Two sources, neither of them needs a key:

* **nesfiles.com** - the box art of an NES game (the box front, or the
  cartridge when there is no box), the maker and the genre.
* **Wikipedia** - the summary of the game: the story.

Both are best effort: a game of the family (homebrew) is in neither of them,
and then there is simply no cover and no story.  What is found is kept with
the game (see app/roms.py); nothing here is required for a game to play.
"""
from __future__ import annotations

import asyncio
import logging
import re
import time
from pathlib import Path
from urllib.parse import quote

import aiohttp

logger = logging.getLogger("tvproxy.rominfo")

NESFILES = "https://www.nesfiles.com"
WIKI = "https://en.wikipedia.org/api/rest_v1/page/summary"
USER_AGENT = "BerrieTV/1.38 (https://tv.berrie.uk)"      # Wikipedia asks for a name and an address
TIMEOUT = aiohttp.ClientTimeout(total=20)
LIST_TTL = 24 * 3600
MAX_COVER = 3 * 1024 * 1024

_names: dict = {"at": 0.0, "list": []}


def norm(title: str) -> str:
    """A name to compare with: only letters and digits, in lower case."""
    return re.sub(r"[^a-z0-9]+", "", (title or "").lower())


def title_from(filename: str) -> str:
    """The name of the game, from the name of the file:
    "super_mario_bros.nes" -> "Super Mario Bros"."""
    name = (filename or "").split("/")[-1]
    name = re.sub(r"\.(nes|sfc|smc|gb|gbc|dmg|fig)$", "", name, flags=re.I)
    name = re.sub(r"[_.\-]+", " ", name).strip()
    name = re.sub(r"\s+", " ", name)
    if not name:
        return "Game"
    return name[:1].upper() + name[1:]


async def _nesfiles_list(session) -> list[str]:
    """The games nesfiles knows (its list of NES games)."""
    if _names["list"] and time.time() - _names["at"] < LIST_TTL:
        return _names["list"]
    try:
        async with session.get(NESFILES + "/Games", headers={"User-Agent": USER_AGENT}) as r:
            text = await r.text()
    except Exception as exc:
        logger.info("the game list could not be fetched: %s", exc)
        return _names["list"]
    found = re.findall(r'href="/NES/([^"/]+)/"', text)
    _names["at"] = time.time()
    _names["list"] = found
    return found


async def _nesfiles(session, title: str) -> dict:
    """The cover, the maker and the genre of an NES game."""
    want = norm(title)
    if not want:
        return {}
    names = await _nesfiles_list(session)
    best = None
    for name in names:
        if norm(name.replace("_", " ")) == want:
            best = name
            break
    if not best:                       # a near match: the name is part of the other one
        for name in names:
            other = norm(name.replace("_", " "))
            if other and (other in want or want in other):
                best = name
                break
    if not best:
        return {}
    try:
        async with session.get(f"{NESFILES}/NES/{best}/", headers={"User-Agent": USER_AGENT}) as r:
            page = await r.text()
    except Exception as exc:
        logger.info("nesfiles: %s could not be read: %s", best, exc)
        return {}
    maker = re.search(r"Game Manufacturer:</dt>\s*<dd[^>]*>([^<]*)<", page)
    genre = re.search(r"Game Genre:</dt>\s*<dd[^>]*>([^<]*)<", page)
    cover = ""
    for kind in ("boxfront", "cart"):
        m = re.search(r'href="(/NES/' + re.escape(best) + r'/' + re.escape(best) + r"_" + kind + r'\.jpg)"', page)
        if m:
            cover = NESFILES + m.group(1)
            break
    return {
        "cover": cover,
        "maker": (maker.group(1).strip() if maker else ""),
        "genre": (genre.group(1).strip() if genre else ""),
        "page": f"{NESFILES}/NES/{best}/",
    }


async def _wikipedia(session, title: str) -> dict:
    """The summary of the game: the story (and its own picture, as a second choice)."""
    name = re.sub(r"\s+", "_", (title or "").strip())
    if not name:
        return {}
    try:
        async with session.get(f"{WIKI}/{quote(name)}", headers={"User-Agent": USER_AGENT}) as r:
            if r.status != 200:
                return {}
            try:
                data = await r.json()
            except Exception:
                return {}
    except Exception as exc:
        logger.info("wikipedia: %s could not be read: %s", name, exc)
        return {}
    extract = (data.get("extract") or "").strip()
    thumb = ((data.get("thumbnail") or {}).get("source") or "").split("?")[0]
    return {"story": extract, "cover": thumb, "page": (data.get("content_urls") or {}).get("desktop", {}).get("page", "")}


async def _cover_bytes(session, url: str) -> tuple[bytes, str]:
    """The picture itself: the bytes and its type."""
    async with session.get(url, headers={"User-Agent": USER_AGENT}) as r:
        if r.status != 200:
            return b"", ""
        ctype = (r.headers.get("Content-Type") or "").split(";")[0].strip().lower()
        data = await r.read()
        if len(data) > MAX_COVER:
            return b"", ""
        return data, ctype


async def lookup(system: str, title: str) -> dict:
    """What can be found about a game: the cover, the story, the maker, the genre.

    Returns {} when nothing is found (a game of the family, most likely).
    """
    out: dict = {"story": "", "maker": "", "genre": "", "cover": "", "cover_type": "", "page": ""}
    try:
        async with aiohttp.ClientSession(timeout=TIMEOUT) as session:
            if system == "nes":
                found = await _nesfiles(session, title)
                out.update({k: v for k, v in found.items() if v})
            if not out["story"]:
                wiki = await _wikipedia(session, title)
                if wiki.get("story"):
                    out["story"] = wiki["story"]
                    out["page"] = wiki.get("page") or out["page"]
                if not out["cover"] and wiki.get("cover"):
                    out["cover"] = wiki["cover"]
            if out["cover"]:
                try:
                    data, ctype = await _cover_bytes(session, out["cover"])
                except Exception as exc:
                    logger.info("the cover of %s could not be fetched: %s", title, exc)
                    data, ctype = b"", ""
                if data:
                    out["cover_bytes"] = data
                    out["cover_type"] = ctype or "image/jpeg"
                else:
                    out["cover"] = ""
    except Exception as exc:
        logger.warning("the lookup for %s failed: %s", title, exc)
    if not (out["cover_bytes"] or out["story"]):
        return {}
    return out


def start(db_path: str, rom_id: int) -> None:
    """Looks a game up in the background: the upload does not wait for it."""
    async def go():
        try:
            await fill(db_path, rom_id)
        except Exception as exc:
            logger.warning("the lookup of game %s failed: %s", rom_id, exc)
    try:
        asyncio.get_running_loop().create_task(go())
    except RuntimeError:
        logger.info("no running loop: game %s has to be looked up later", rom_id)


async def fill(db_path: str, rom_id: int, base: Path | None = None) -> dict:
    """Looks a game up and keeps what is found with it (the cover as a file)."""
    from . import roms as roms_mod
    row = roms_mod.get(db_path, rom_id)
    if not row:
        return {}
    title = row["title"]
    found = await lookup(row["system"], title)
    if not found:
        roms_mod.set_info(db_path, rom_id, {})
        return {}
    data = found.pop("cover_bytes", b"")
    ctype = found.pop("cover_type", "")
    if data:
        ext = ".png" if "png" in (ctype or "") else ".jpg"
        path = (base or roms_mod.rom_dir()) / f"cover-{rom_id}{ext}"
        try:
            path.write_bytes(data)
            found["cover"] = path.name
        except OSError as exc:
            logger.warning("the cover of %s could not be written: %s", title, exc)
            found.pop("cover", None)
    roms_mod.set_info(db_path, rom_id, found)
    logger.info("game %s (%s): cover=%s story=%s", rom_id, title, bool(found.get("cover")),
                len(found.get("story") or ""))
    return found
