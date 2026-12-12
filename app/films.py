"""The films of the provider, in one compact table (app/films.py).

The provider's own M3U has 58 716 movies; the provider's channels table here knows 40 506 of
them and the viewer's playlist has 6 231. This module keeps them all in one short row per
film, so Berrie can match fast:

  films          one row per film: the TMDB id, the title, the year, the genres as a bit
                 mask, the people (the director and the cast) as ids, the decade, the
                 language, the length, the topic words, the rating, how famous it is and
                 the channel it is on (0 = the provider has it, but not for this viewer).
  film_attr      the names that would otherwise be repeated in every row: the genres, the
                 people and the topic words.

The attributes that only TMDB knows (the people, the length, the words) are filled in the
background; the M3U gives the title, the year, the genre and the TMDB id (the poster path
holds it).
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import sqlite3
import time
from pathlib import Path

import aiohttp

logger = logging.getLogger("tvproxy.films")

SCHEMA = """
CREATE TABLE IF NOT EXISTS provider_movies (
    pid        INTEGER PRIMARY KEY,   -- the provider's own id (the number in the url)
    title      TEXT NOT NULL,         -- the normalised title
    name       TEXT NOT NULL DEFAULT '',
    year       TEXT NOT NULL DEFAULT '',
    genre      TEXT NOT NULL DEFAULT '',   -- the group of the M3U ('Drama')
    poster     TEXT NOT NULL DEFAULT '',
    channel_id INTEGER NOT NULL DEFAULT 0,  -- our channel (0 = none)
    playable   INTEGER NOT NULL DEFAULT 0,  -- the viewer's subscription has it
    tmdb_id    INTEGER NOT NULL DEFAULT 0,  -- the TMDB id (0 = we do not know it yet)
    updated_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS provider_movies_tmdb ON provider_movies(tmdb_id);
CREATE TABLE IF NOT EXISTS films (
    id         INTEGER PRIMARY KEY,      -- the TMDB id
    title      TEXT NOT NULL,            -- the normalised title
    name       TEXT NOT NULL DEFAULT '', -- the name as the provider has it
    year       TEXT NOT NULL DEFAULT '',
    genre_mask INTEGER NOT NULL DEFAULT 0,   -- the genres as bits (TMDB's genre ids)
    people     TEXT NOT NULL DEFAULT '',     -- the person ids (the director and the cast)
    decade     INTEGER NOT NULL DEFAULT 0,
    lang       INTEGER NOT NULL DEFAULT 0,   -- the language as a number
    runtime    INTEGER NOT NULL DEFAULT 0,
    words      TEXT NOT NULL DEFAULT '',     -- the ids of the topic words
    rating     REAL NOT NULL DEFAULT 0,
    poster     TEXT NOT NULL DEFAULT '',     -- the TMDB poster path
    fame       INTEGER NOT NULL DEFAULT 9999, -- 0 = the most famous
    channel_id INTEGER NOT NULL DEFAULT 0,   -- our channel (0 = none)
    playable   INTEGER NOT NULL DEFAULT 0,   -- the viewer's subscription has it
    updated_at REAL NOT NULL
);
CREATE INDEX IF NOT EXISTS films_title ON films(title);
CREATE INDEX IF NOT EXISTS films_channel ON films(channel_id);
CREATE TABLE IF NOT EXISTS film_attr (
    kind TEXT NOT NULL,                  -- 'genre', 'person', 'word'
    id   INTEGER NOT NULL,
    name TEXT NOT NULL,
    PRIMARY KEY (kind, id)
);
"""

# the TMDB's own genre ids (the bit in the mask is the place in this list)
GENRE_IDS = [28, 12, 16, 35, 80, 99, 18, 10751, 14, 36, 27, 9648, 10749, 878, 10770, 53, 10752, 37,
             10759, 10765, 9649, 10767]
GENRE_NAMES = {28: "Action", 12: "Adventure", 16: "Animation", 35: "Comedy", 80: "Crime",
               99: "Documentary", 18: "Drama", 10751: "Family", 14: "Fantasy", 36: "History",
               27: "Horror", 9648: "Reality", 10749: "Romance", 878: "Science Fiction",
               10770: "TV Movie", 53: "Thriller", 10752: "War", 37: "Western",
               10759: "Action & Adventure", 10765: "Sci-Fi & Fantasy", 9649: "Documentary",
               10767: "Drama"}
# the TMDB genre id -> the bit in the mask (the ids are the TMDB's own)
GENRE_BITS: dict[int, int] = {}
# the word -> the id (the vocabulary of the topic words)
WORDS: dict[str, int] = {}
_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
_WORD_RE = re.compile(r"[a-z][a-z'-]{2,}")
MAX_WORDS = 4000                     # the size of the vocabulary of the topic words


def init_schema(db) -> None:
    db.executescript(SCHEMA)


def normalise(title: str) -> str:
    """'Fenerbahçe (2004)' -> 'fenerbahce 2004' (the same key as the catalogue)."""
    text = re.sub(r"[^a-z0-9 ]+", " ", (title or "").casefold())
    return re.sub(r"\s+", " ", text).strip()


def provider_id(url: str) -> int:
    """The provider's own id of a movie ('.../movie/xxx/yyy/360416.mkv' -> 360416)."""
    name = url.rsplit("/", 1)[-1].split(".")[0]     # '360416.mkv' -> '360416'
    return int(name) if name.isdigit() else 0


def poster_key(url: str) -> str:
    """The name of the poster file ('3BrcqOLQDp8W.jpg' -> '3BrcqOLQDp8W'): the same film has the
    same poster in the provider's list and in TMDB."""
    if not url:
        return ""
    return url.rsplit("/", 1)[-1].split(".")[0]


def ids_by_poster(db) -> dict[str, int]:
    """The poster of every film TMDB knows -> its TMDB id (the provider's list has the same posters)."""
    out: dict[str, int] = {}
    for kind in ("movie", "popular", "top_rated"):
        for key, answer in tmdb_bulk(db, kind).items():
            items = []
            if isinstance(answer, dict):
                items = answer.get("results") or ([answer] if answer.get("id") else [])
            for r in items:
                if not isinstance(r, dict) or not r.get("id"):
                    continue
                poster = poster_key(r.get("poster") or "")
                if poster:
                    out.setdefault(poster, int(r["id"]))
    return out


def tmdb_bulk(db, kind: str) -> dict:
    """The cached answers of one kind of TMDB query."""
    try:
        return {(r[0], r[1]): json.loads(r[2]) for r in db.execute(
            "SELECT query, year, answer_json FROM tmdb_cache WHERE kind=?", (kind,))}
    except sqlite3.OperationalError:
        return {}


def genre_bit(gid: int) -> int:
    """The bit of a genre (the TMDB ids are sparse, so they get a place in a list)."""
    try:
        gid = int(gid)
    except (TypeError, ValueError):
        return -1
    if gid in GENRE_IDS:
        return GENRE_IDS.index(gid)
    return -1


def genre_id(name: str) -> int:
    """The TMDB genre id of a name ('Drama' -> 18)."""
    key = (name or "").strip().casefold()
    for gid, gname in GENRE_NAMES.items():
        if gname.casefold() == key:
            return gid
    return 0


def genre_bits(genres: list) -> int:
    """The genres as a bit mask (one bit per genre)."""
    mask = 0
    for g in genres or []:
        bit = genre_bit(g)
        if bit >= 0:
            mask |= 1 << bit
    return mask


def genres_from_mask(mask: int) -> list[int]:
    """The genre ids in the mask."""
    return [GENRE_IDS[bit] for bit in range(len(GENRE_IDS)) if mask & (1 << bit)]


def bit_count(mask: int) -> int:
    """The number of genres in the mask (Python 3.10+ has int.bit_count)."""
    return bin(mask).count("1")


def overlap(a: int, b: int) -> int:
    """The genres two films have in common."""
    return bit_count(a & b)


def jaccard(a: int, b: int) -> float:
    """How much of the genres two films share (0..1)."""
    both = bit_count(a & b)
    either = bit_count(a | b)
    return both / either if either else 0.0


def word_ids(text: str) -> list[int]:
    """The ids of the words of a description (the vocabulary of film_attr)."""
    out = []
    for w in _WORD_RE.findall((text or "").casefold()):
        wid = WORDS.get(w)
        if wid:
            out.append(wid)
    return sorted(set(out))


def add_word(word: str) -> int:
    """The id of a word (a new one when it is not in the vocabulary yet)."""
    wid = WORDS.get(word)
    if wid is None:
        wid = len(WORDS) + 1
        WORDS[word] = wid
    return wid


def load_attrs(db) -> None:
    """The names and the vocabulary (they live in the database, not in the code)."""
    GENRE_BITS.clear()
    WORDS.clear()
    try:
        for r in db.execute("SELECT id, name FROM film_attr WHERE kind='word'"):
            WORDS[r["name"]] = r["id"]
    except sqlite3.OperationalError:
        pass


def save_word(db, word: str) -> int:
    """The id of a word, and it is remembered (the vocabulary grows)."""
    wid = add_word(word)
    db.execute("INSERT OR REPLACE INTO film_attr (kind, id, name) VALUES ('word', ?, ?)", (wid, word))
    return wid


# --- the M3U of the provider ------------------------------------------------------------------

def parse_provider_movies(entries: list[dict], channels: dict[str, int], playable: set[int],
                          ids: dict[str, int] | None = None) -> list[dict]:
    """The movies of the provider's M3U as rows: the title, the year, the genre and the TMDB id.

    entries: the parsed M3U; channels: the upstream path -> our channel id; playable: our
    channel ids the viewer has."""
    out = []
    ids = ids or {}
    for e in entries:
        url = e.get("url") or ""
        if "/movie/" not in url:
            continue
        name = e.get("display_name") or ""
        group = (e.get("group") or "").split(":")[-1].strip() or ""   # 'Movies: Drama' -> 'Drama' 
        title, year = _title_year(name)
        ch = channels.get(provider_id(url), 0)
        poster = e.get("logo_url") or ""
        pid = provider_id(url)
        out.append({
            "pid": pid,
            "channel_id": channels.get(pid, 0),
            "id": ids.get(poster_key(poster), 0),
            "title": normalise(name),
            "name": name,
            "year": year,
            "genre": group,
            "poster": poster,
            "fame": 0,
            "playable": 1 if ch and ch in playable else 0,
        })
    return out


def _title_year(name: str) -> tuple[str, str]:
    """'Vitória - 2025' -> ('Vitória', '2025')."""
    m = re.search(r"[\s\-–—(\[]*((?:19|20)\d{2})\s*[\])\-–—]*\s*$", name)
    if m:
        year = m.group(1)
        return name[:m.start()].strip(" -–—([") or name, year
    return name.strip(), ""


def store_movies(db, rows: list[dict]) -> int:
    """The movies of the M3U in the tables: the provider's list (provider_movies) and the films we
    know the TMDB id of (films).

    What is already there stays as it is: the attributes TMDB filled in (the people, the words,
    the length) must not be lost, and the list hardly changes."""
    now = time.time()
    known = {r[0]: r[1] for r in db.execute("SELECT tmdb_id, pid FROM provider_movies WHERE tmdb_id>0")}
    have = {r[0] for r in db.execute("SELECT id FROM films")}
    provider_batch, film_batch = [], []
    for fame, r in enumerate(rows):
        pid = r["pid"]
        if not pid:
            continue
        tmdb = r["id"] or known.get(pid, 0)
        provider_batch.append((pid, r["title"], r["name"], r["year"], r["genre"], r["poster"],
                               r["channel_id"], r["playable"], tmdb, now))
        if not tmdb or tmdb in have:
            continue                      # no TMDB id, or we know it already
        film_batch.append((tmdb, r["title"], r["name"], r["year"],
                           genre_bits([genre_id(r["genre"])]) if r["genre"] else 0, r["poster"], fame,
                           r["channel_id"], r["playable"], now))
    db.executemany(
        "INSERT INTO provider_movies (pid, title, name, year, genre, poster, channel_id, playable, "
        "tmdb_id, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT(pid) DO UPDATE SET "
        "title=excluded.title, name=excluded.name, year=excluded.year, genre=excluded.genre, "
        "poster=excluded.poster, channel_id=excluded.channel_id, playable=excluded.playable, "
        "tmdb_id=CASE WHEN provider_movies.tmdb_id=0 THEN excluded.tmdb_id ELSE provider_movies.tmdb_id END, "
        "updated_at=excluded.updated_at", provider_batch)
    db.executemany(
        "INSERT OR IGNORE INTO films (id, title, name, year, genre_mask, poster, fame, channel_id, "
        "playable, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)", film_batch)
    # the genre of the provider's group for the films TMDB has no genres for
    genres = [(genre_bits([genre_id(r["genre"])]), r["id"]) for r in rows if r["id"] and r["genre"]]
    db.executemany("UPDATE films SET genre_mask=? WHERE id=? AND genre_mask=0", genres)
    db.commit()
    return len(film_batch)


M3U_FILE = "provider.m3u"                 # the provider's file, kept next to the database


async def import_m3u(db_path: str, base_url: str, auth_header: str, allowed_host: str,
                     local: str = "") -> int:
    """Read the provider's M3U and put its movies in the table.

    The file is big (76 MB); when there is a copy on disk (local) it is read from there, so the
    server does not fetch 76 MB every time."""
    path = Path(local) if local else Path(db_path).parent / M3U_FILE
    if path.exists() and path.stat().st_size > 1_000_000:
        logger.info("films: reading %s (%.1f MB)", path, path.stat().st_size / 1e6)
        body = None                       # read in the worker thread below
    else:
        timeout = aiohttp.ClientTimeout(sock_connect=10, sock_read=300)
        headers = {"Authorization": auth_header} if auth_header else {}
        async with aiohttp.ClientSession(timeout=timeout) as s:
            async with s.get(base_url, headers=headers) as r:
                r.raise_for_status()
                body = await r.text()
    # The rest is plain CPU and SQLite work on 76 MB: in a thread, so the server keeps answering
    # (on the Pi 2 it took 10+ minutes in the event loop and nothing else was served).
    return await asyncio.to_thread(_import_m3u_sync, db_path, base_url, path, body)


def _import_m3u_sync(db_path: str, base_url: str, path: Path, body: str | None) -> int:
    from .streaming import parse_m3u_entries
    if body is None:
        body = path.read_text(errors="replace")
        logger.info("films: the file is read")
    else:
        try:
            path.write_text(body)          # keep it: the next time it is read from here
        except OSError:
            pass
    entries = parse_m3u_entries(body, base_url)
    del body
    logger.info("films: %d entries in the file", len(entries))
    db = sqlite3.connect(db_path, timeout=30)
    db.row_factory = sqlite3.Row
    try:
        init_schema(db)
        load_attrs(db)
        # the channels are matched by the provider's own id (the urls of the provider's file and
        # of our channels differ in the port and the extension)
        channels = {}
        for c in db.execute("SELECT id, upstream_path FROM channels WHERE enabled=1"):
            pid = provider_id(c["upstream_path"] or "")
            if pid:
                channels[pid] = c["id"]
        playable = set()
        for row in db.execute("SELECT allowed_channels FROM viewers"):
            try:
                playable |= {int(x) for x in json.loads(row[0] or "[]")}
            except (TypeError, ValueError):
                pass
        rows = parse_provider_movies(entries, channels, playable, ids_by_poster(db))
        logger.info("films: %d movies to add", len(rows))
        n = store_movies(db, rows)
        logger.info("films: %d movies from the provider's M3U", n)
        return n
    finally:
        db.close()


# --- the attributes TMDB knows ---------------------------------------------------------------

async def run_searcher(db_path: str, every: float = 300.0) -> None:
    """Look up the films of the provider that we do not know the TMDB id of yet.

    Every film that TMDB knows joins the table of app/films.py, so the pool Berrie judges grows:
    first the films of your own playlist, then the rest of the provider's list."""
    from . import tmdb
    await asyncio.sleep(400)                   # the server starts first
    while True:
        try:
            db = sqlite3.connect(db_path, timeout=30)
            db.row_factory = sqlite3.Row
            try:
                init_schema(db)
                key = tmdb.tmdb_key(db)
                if key:
                    rows = db.execute(
                        "SELECT pid, name, year, poster, channel_id, playable FROM provider_movies "
                        "WHERE tmdb_id=0 AND name!='' ORDER BY pid LIMIT 60").fetchall()
                    timeout = aiohttp.ClientTimeout(total=15)
                    async with aiohttp.ClientSession(timeout=timeout) as session:
                        client = tmdb.Client(key, session)
                        for r in rows:
                            hit = await tmdb.lookup_movie(client, r["name"], r["year"] or "")
                            if not hit or not hit.get("id"):
                                continue
                            poster = tmdb._poster((hit.get("poster_path") or "")) or r["poster"]
                            db.execute("UPDATE provider_movies SET tmdb_id=? WHERE pid=?",
                                       (int(hit["id"]), r["pid"]))
                            db.execute(
                                "INSERT OR IGNORE INTO films (id, title, name, year, genre_mask, poster, "
                                "fame, channel_id, playable, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                                (int(hit["id"]), normalise(r["name"]), r["name"], r["year"] or "", 0,
                                 poster, 9000, r["channel_id"], r["playable"], time.time()))
                            await asyncio.sleep(0.5)      # the TMDB is not built for a burst
                    db.commit()
            finally:
                db.close()
        except Exception:
            logger.exception("the film search failed")
        await asyncio.sleep(every)


async def run_importer(db_path: str, every: float = 6 * 3600) -> None:
    """Keep the table of films up to date: the provider's M3U (all its movies) every few hours."""
    await asyncio.sleep(150)                   # the server starts first
    marker = Path(db_path).parent / ".films_imported"
    try:                                       # after a restart: wait for the rest of the period
        wait = every - (time.time() - marker.stat().st_mtime)
        if wait > 0:
            logger.info("films: imported %.1f h ago, next in %.1f h", (every - wait) / 3600, wait / 3600)
            await asyncio.sleep(wait)
    except OSError:
        pass
    while True:
        try:
            db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=10)
            db.row_factory = sqlite3.Row
            try:
                conns = [dict(r) for r in db.execute("SELECT * FROM connections WHERE enabled=1")]
            finally:
                db.close()
            for c in conns:
                try:
                    await import_m3u(db_path, c["base_url"], c.get("auth_header") or "", c.get("allowed_host") or "")
                except Exception as exc:
                    logger.warning("the films of %s could not be read: %s", c.get("name"), exc)
            try:
                marker.touch()
            except OSError:
                pass
        except Exception:
            logger.exception("the film import failed")
        await asyncio.sleep(every)


async def fill_details(db_path: str, ids: list[int], lang: str = "en", budget: float = 8.0) -> int:
    """Fetch the details of these films from TMDB and keep them in the table."""
    from . import taste, tmdb
    db = sqlite3.connect(db_path, timeout=30)
    db.row_factory = sqlite3.Row
    try:
        init_schema(db)
        load_attrs(db)
        key = tmdb.tmdb_key(db)
        if not key:
            return 0
        timeout = aiohttp.ClientTimeout(total=15)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            client = tmdb.Client(key, session)
            end = time.monotonic() + budget
            n = 0
            for i in ids:
                if time.monotonic() > end:
                    break
                det, _ = await taste.fetch_details(client, i, lang)
                if not det:
                    continue
                save_details(db, det)
                n += 1
            db.commit()
            return n
    finally:
        db.close()


def save_details(db, det: dict) -> None:
    """The details of one film in the table (short: the ids, not the names)."""
    load_attrs(db)
    mask = genre_bits(det.get("genre_ids") or [])
    people = []
    for name in ([det.get("director") or ""] + list(det.get("cast") or [])):
        name = str(name).strip()
        if name:
            pid = person_id(db, name)
            if pid:
                people.append(pid)
    text = " ".join(str(x) for x in (det.get("overview") or "", det.get("tagline") or "") if x)
    words = []
    for w in _WORD_RE.findall(text.casefold()):
        wid = save_word(db, w)
        words.append(wid)
    year = det.get("year") or ""
    decade = 0
    if year.isdigit():
        decade = (int(year) // 10) * 10
    lang_id = lang_number(det.get("language") or "")
    db.execute(
        "UPDATE films SET genre_mask=?, people=?, decade=?, lang=?, runtime=?, words=?, rating=?, updated_at=? "
        "WHERE id=?",
        (mask, ",".join(str(p) for p in sorted(set(people))), decade, lang_id,
         int(det.get("runtime") or 0), ",".join(str(w) for w in sorted(set(words))),
         float(det.get("rating") or 0), time.time(), int(det["id"])))


_LANGS = {"en": 1, "nl": 2, "tr": 3, "de": 4, "fr": 5, "es": 6, "it": 7, "pt": 8, "ru": 9, "sv": 10,
          "da": 11, "fi": 12, "no": 13, "pl": 14, "ar": 15, "zh": 16, "ja": 17, "ko": 18, "hi": 19}


def lang_number(code: str) -> int:
    """The language as a number (so the matching compares numbers, not strings)."""
    return _LANGS.get((code or "").casefold(), 0)


def person_id(db, name: str) -> int:
    """The id of a person (the name is stored once, in film_attr)."""
    row = db.execute("SELECT id FROM film_attr WHERE kind='person' AND name=?", (name,)).fetchone()
    if row:
        return int(row[0])
    nxt = db.execute("SELECT COALESCE(MAX(id), 0) + 1 FROM film_attr WHERE kind='person'").fetchone()[0]
    db.execute("INSERT INTO film_attr (kind, id, name) VALUES ('person', ?, ?)", (nxt, name))
    return int(nxt)


# --- reading it ------------------------------------------------------------------------------

def rows(db, playable_only: bool = False) -> list[dict]:
    """All the films as rows (the matching works on these)."""
    sql = ("SELECT id, title, name, year, genre_mask, people, decade, lang, runtime, words, rating, "
           "fame, channel_id, playable FROM films")
    if playable_only:
        sql += " WHERE playable=1"
    try:
        return [dict(r) for r in db.execute(sql)]
    except sqlite3.OperationalError:
        return []


def row(db, film_id: int) -> dict | None:
    try:
        r = db.execute("SELECT * FROM films WHERE id=?", (film_id,)).fetchone()
        return dict(r) if r else None
    except sqlite3.OperationalError:
        return None
