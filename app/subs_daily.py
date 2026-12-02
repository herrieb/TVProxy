"""Subtitles fetched ahead, so none of OpenSubtitles' daily downloads go to waste.

OpenSubtitles allows a number of downloads a day (about 20 signed in). What the apps do not use is spent shortly
before the allowance resets: first the film highlighted today on Today, then the next days' highlights (the best
films of the catalogue, in the order they will come), then other films of the catalogue at random. Per film the
most downloaded subtitle in each language (nl, en, tr). Stored files are kept forever, and a film never gets a
second file in a language it already has (by its TMDB id, so a film that is in the catalogue twice counts once).
"""
from __future__ import annotations

import asyncio
import datetime as dt
import logging
import random
import time

import aiohttp

from . import more, tmdb
from .tmdb import norm_title

logger = logging.getLogger("tvproxy.subs_daily")

RUN_BEFORE = 40 * 60        # start this long before the allowance resets
DEFAULT_RESET_UTC = 0       # OpenSubtitles resets at midnight UTC (its answers say when, exactly)
MAX_SEARCHES = 120          # per night: searches cost no download, but be polite
MAX_LOOKUPS = 60            # TMDB lookups for random films without a known TMDB id, per night
WAKE = asyncio.Event()      # (tests)


def next_run(now: float, reset_text: str) -> float:
    """When to spend the leftover downloads: RUN_BEFORE before the next reset."""
    reset = more._reset_epoch(reset_text) if reset_text else 0.0
    if reset <= now:
        d = dt.datetime.fromtimestamp(now, dt.timezone.utc)
        reset = d.replace(hour=DEFAULT_RESET_UTC, minute=0, second=0, microsecond=0).timestamp()
        while reset <= now:
            reset += 86400
    at = reset - RUN_BEFORE
    return at if at > now else now


def _plan(db, now: float) -> tuple[list[dict], list[dict]]:
    """(the best films in highlight order from today on, the other films of the catalogue at random)."""
    from . import today
    from .app_api import provider_films
    best = today.best_films(db, [], lambda u: u)
    ordered = []
    if best:
        start = today.local_now(now).date().toordinal() % len(best)
        ordered = best[start:] + best[:start]
    taken = {f["vod"] for f in best}
    rest = [f for f in provider_films(db, [], {}, lambda u: u) if f["vod"] not in taken and f["year"]]
    random.shuffle(rest)
    return ordered, rest


def _tmdb_id(db, film: dict):
    if film.get("tmdb_id"):
        return film["tmdb_id"]
    got = tmdb.cached(db, "movie_y", norm_title(film["title"]), film["year"])
    if got is tmdb._MISSING:
        return None                  # never looked up
    return got.get("id") if isinstance(got, dict) else 0


async def run_once(db_path: str, now: float | None = None) -> dict:
    """Spend the downloads that are left today. Returns {"downloaded", "films", "stopped"} (for the log/tests)."""
    from .app_api import _run
    now = time.time() if now is None else now
    out = {"downloaded": 0, "films": [], "stopped": ""}
    key = await _run(db_path, more._setting, "opensubtitles_key")
    if not key:
        out["stopped"] = "no key"
        return out
    if more._OS["reset"] and more._reset_epoch(more._OS["reset"]) <= time.time():
        more._OS.update(remaining=None, reset="")             # a new day: yesterday's count says nothing
    if more._OS["blocked_until"] > time.time() or more._OS["remaining"] == 0:
        out["stopped"] = "none left"
        return out
    best, rest = await _run(db_path, _plan, now)
    tmdb_key = await _run(db_path, tmdb.tmdb_key)
    searches = lookups = 0
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as session:
        for film in best + rest:
            if searches >= MAX_SEARCHES:
                out["stopped"] = "searches"
                break
            tid = await _run(db_path, _tmdb_id, film)
            if tid is None and tmdb_key and lookups < MAX_LOOKUPS:      # not looked up yet: ask TMDB once
                lookups += 1
                try:
                    got = await more._find_movie(tmdb.Client(tmdb_key, session), film["title"], film["year"])
                    await _run(db_path, tmdb.store, "movie_y", norm_title(film["title"]), film["year"], got)
                    tid = got.get("id") if isinstance(got, dict) else 0
                except (tmdb.KeyRefused, aiohttp.ClientError, asyncio.TimeoutError):
                    tid = 0
            if not tid:
                continue
            query = f"movie:{tid}"
            have = await _run(db_path, more.have_langs, query)
            if have >= set(more.LANGS):
                continue                                       # this film is complete
            cached = await _run(db_path, more._cached_list, query)
            if cached is None:
                searches += 1
            items = await more.find_subtitles(db_path, session, key, query, {"tmdb_id": str(tid)})
            if not items:
                continue
            for lang in more.LANGS:                            # the most downloaded one per missing language
                if lang in have:
                    continue
                it = next((i for i in items if i["lang"] == lang), None)
                if not it:
                    continue
                row = await _run(db_path, more._file_row, it["id"])
                if not row or more.stored_path(row):
                    continue
                path, err = await more.fetch_file(db_path, it["id"], row)
                if err:
                    out["stopped"] = err[0]
                    if err[0] == "SUBTITLE_LIMIT":
                        logger.info("subtitles ahead: %d downloaded, the day's allowance is used up", out["downloaded"])
                        return out
                    continue
                have.add(lang)
                out["downloaded"] += 1
                if film["title"] not in out["films"]:
                    out["films"].append(film["title"])
                if more._OS["remaining"] == 0:
                    out["stopped"] = "none left"
                    logger.info("subtitles ahead: %d downloaded (%s)", out["downloaded"], ", ".join(out["films"][:5]))
                    return out
    logger.info("subtitles ahead: %d downloaded (%s)", out["downloaded"], ", ".join(out["films"][:5]))
    return out


async def run_daily(db_path: str) -> None:
    """Background task (main.py): every day shortly before the downloads reset. Never stops the server."""
    while True:
        wait = max(60.0, next_run(time.time(), more._OS["reset"]) - time.time())
        WAKE.clear()
        try:
            await asyncio.wait_for(WAKE.wait(), timeout=wait)
        except asyncio.TimeoutError:
            pass
        try:
            await run_once(db_path)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("subtitles ahead failed")
        await asyncio.sleep(RUN_BEFORE + 120)                 # past the reset before planning the next night
