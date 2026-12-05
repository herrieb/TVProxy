"""Berrie picks: learn what a person likes, 10 films at a time (docs/STATUS.md, open item 10).

Berrie chooses 10 films; the person says "like", "don't like" or "don't know" for each; Berrie chooses the
next 10 from those answers, and so on. Every card has the poster, the backdrop, the trailer (YouTube), the
synopsis in the person's language, genres, runtime, rating, age rating, director and cast, and "watch" when the
film is in the catalogue.

Where the films come from (all in the TMDB cache, app/tmdb.py): TMDB's top-rated list (500), its popular list
(POPULAR_PAGES x 20) and the provider's films that TMDB knows. The details of a film (kind "details", query = id,
year = language) are fetched when a card is first shown (at most 10 at once, rate limited); the 20 films most
likely to come next are fetched in the background right after, so the next round opens at once. The film's
"people who liked this also liked" list is kept as kind "recs" too, so recommend.py ("Because you liked ...")
uses it.

How Berrie chooses (choose):
  * a film already judged or already watched never comes back; a kids profile only gets films rated for its age;
  * per genre a score (likes - dislikes) / (judged + 2); TMDB's "also liked" of a liked film counts +1.5,
    of a disliked one -0.75; well known films first while little is known ("don't know" often = not famous);
  * the first round (fewer than 5 likes/dislikes): one well known film per genre, as many genres as possible;
  * after that 7 films that fit best (at most 3 of one main genre) and 3 from genres Berrie knows least about.

Votes: table taste_votes, per person (who = account id, or -profile id, as everywhere). A like or dislike can
carry a note: why, in the person's own words (written on the phone and the desktop, not on the TV); Ask Berrie
reads it with the film.
"""
from __future__ import annotations

import asyncio
import json
import logging
import random
import re
import sqlite3
import time

import aiohttp
from aiohttp import web

from . import tmdb

logger = logging.getLogger("tvproxy.taste")

ROUND = 10
POPULAR_PAGES = 10
READY = 20                     # likes + dislikes before Berrie "knows" someone
BACKDROPS = "https://image.tmdb.org/t/p/w780"
LANGS = {"nl": "nl-NL", "tr": "tr-TR", "en": "en-US"}
VOTES = {"like": 1, "dislike": -1, "unknown": 0, "superlike": 2}   # a super like counts twice
NOTE_MAX = 500

SCHEMA = """
CREATE TABLE IF NOT EXISTS taste_votes (
    who      INTEGER NOT NULL,
    tmdb_id  INTEGER NOT NULL,
    vote     INTEGER NOT NULL,
    at       REAL NOT NULL,
    title    TEXT NOT NULL DEFAULT '',
    year     TEXT NOT NULL DEFAULT '',
    genres   TEXT NOT NULL DEFAULT '[]',
    note     TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (who, tmdb_id)
);
CREATE TABLE IF NOT EXISTS taste_shown (
    who      INTEGER NOT NULL,
    tmdb_id  INTEGER NOT NULL,
    at       REAL NOT NULL,
    PRIMARY KEY (who, tmdb_id)
);
"""

_BUSY: set[tuple[int, str]] = set()          # (tmdb id, lang) being fetched in the background


def ensure(db) -> None:
    db.executescript(SCHEMA)
    if "note" not in {r[1] for r in db.execute("PRAGMA table_info(taste_votes)")}:      # tables of before notes
        db.execute("ALTER TABLE taste_votes ADD COLUMN note TEXT NOT NULL DEFAULT ''")
        db.commit()


def clean_note(value) -> str:
    """One note: trimmed, at most NOTE_MAX characters."""
    return " ".join(str(value or "").split())[:NOTE_MAX] if not isinstance(value, (dict, list)) else ""


def lang_of(value: str | None) -> str:
    v = (value or "en").lower()[:2]
    return v if v in LANGS else "en"


# ---- the votes -------------------------------------------------------------------------------------------------

def votes(db, who: int) -> list[dict]:
    ensure(db)
    return [{"id": r[0], "vote": r[1], "at": r[2], "title": r[3], "year": r[4], "genres": json.loads(r[5] or "[]"),
             "note": r[6] or ""}
            for r in db.execute("SELECT tmdb_id, vote, at, title, year, genres, note FROM taste_votes WHERE who=? "
                                "ORDER BY at DESC", (who,))]


def remember_shown(db, who: int, ids: list[int], now: float | None = None) -> None:
    """The films of this round: the next round brings new ones (they were not judged yet)."""
    ensure(db)
    at = now or time.time()
    db.executemany("INSERT OR REPLACE INTO taste_shown (who, tmdb_id, at) VALUES (?,?,?)",
                   [(who, int(i), at) for i in ids])
    db.execute("DELETE FROM taste_shown WHERE at < ?", (at - 7 * 86400,))
    db.commit()


def shown_ago(db, who: int, days: float = 0.25, now: float | None = None) -> set[int]:
    """The films that were on the table recently and were not judged."""
    ensure(db)
    at = now or time.time()
    return {r[0] for r in db.execute("SELECT tmdb_id FROM taste_shown WHERE who=? AND at > ?",
                                     (who, at - days * 86400))}


def counts(vs: list[dict]) -> dict:
    out = {"like": 0, "superlike": 0, "dislike": 0, "unknown": 0}
    for v in vs:
        out[{1: "like", 2: "superlike", -1: "dislike"}.get(v["vote"], "unknown")] += 1
    out["total"] = len(vs)
    out["ready"] = out["like"] + out["superlike"] * 2 + out["dislike"] >= READY
    return out


def set_vote(db, who: int, tmdb_id: int, vote: int, now: float | None = None, note: str | None = None) -> None:
    """note None keeps the note there is (the same vote again); a "don't know" has no note."""
    ensure(db)
    info = pool_index(db).get(tmdb_id) or {}
    det = tmdb.known(db, "details", str(tmdb_id), "en") or {}
    title = info.get("title") or det.get("title") or ""
    year = info.get("year") or det.get("year") or ""
    genres = info.get("genres") or det.get("genre_ids") or []
    if vote == 0:
        note = ""
    db.execute("INSERT INTO taste_votes (who, tmdb_id, vote, at, title, year, genres, note) VALUES (?,?,?,?,?,?,?,?) "
               "ON CONFLICT (who, tmdb_id) DO UPDATE SET at=CASE WHEN vote=excluded.vote THEN at ELSE excluded.at END, vote=excluded.vote, title=excluded.title, "
               "year=excluded.year, genres=excluded.genres, note=COALESCE(?, note)",
               (who, tmdb_id, vote, now or time.time(), title, year, json.dumps(genres), note or "", note))
    db.commit()


def drop_vote(db, who: int, tmdb_id: int | None = None) -> None:
    ensure(db)
    if tmdb_id is None:
        db.execute("DELETE FROM taste_votes WHERE who=?", (who,))
    else:
        db.execute("DELETE FROM taste_votes WHERE who=? AND tmdb_id=?", (who, tmdb_id))
    db.commit()


def liked(db, who: int, limit: int = 10) -> list[dict]:
    """The films this person liked, newest first (for "Because you liked" and Ask Berrie). A super
    like counts twice."""
    out = []
    for v in votes(db, who):
        if v["vote"] >= 1:
            out.append(v)
            if v["vote"] == 2:
                out.append(v)
    return out[:limit]


def disliked_ids(db, who: int) -> set[int]:
    return {v["id"] for v in votes(db, who) if v["vote"] == -1}


# ---- the films to choose from ------------------------------------------------------------------------------------

def pool(db, playable_only: bool = False) -> list[dict]:
    """Every film Berrie can ask about, best known first: {"id", "title", "year", "poster", "rating",
    "genres", "overview", "fame", "row"} (fame: 0 = most famous; row: the short row of the table of
    app/films.py with the attributes the matching needs).

    The pool is the provider's own M3U (all its movies, not only the ones in your playlist): you
    can judge a film you cannot watch, and Berrie learns from it."""
    from . import films as films_mod
    genres = genre_ids(db)
    rows = _film_rows(db, playable_only)
    if not rows:
        return _pool_from_cache(db)      # the table is not filled yet (the importer runs)
    out = []
    for r in rows:
        mask = int(r.get("genre_mask") or 0)
        out.append({
            "id": r["id"], "title": r.get("name") or r.get("title") or "", "year": r.get("year") or "",
            "poster": r.get("poster") or "", "rating": float(r.get("rating") or 0),
            "genres": genres_from_mask(mask), "overview": "", "fame": int(r.get("fame") or 9999),
            "row": r, "channel_id": int(r.get("channel_id") or 0),
        })
    return sorted(out, key=lambda r: r["fame"])


_FILM_ROWS: dict[bool, tuple[float, list[dict]]] = {}    # the films of the table (a minute)


def _film_rows(db, playable_only: bool) -> list[dict]:
    """The rows of the table of app/films.py (kept for a minute: reading them takes seconds)."""
    from . import films as films_mod
    hit = _FILM_ROWS.get(playable_only)
    if hit and time.time() - hit[0] < 600:      # the table hardly changes (the importer runs every 6 h)
        return hit[1]
    rows = films_mod.rows(db, playable_only)
    if len(_FILM_ROWS) > 4:
        _FILM_ROWS.clear()
    _FILM_ROWS[playable_only] = (time.time(), rows)
    return rows


def _pool_from_cache(db) -> list[dict]:
    """The pool of films before the table of app/films.py is filled: the films TMDB knows (the
    popular and the top rated, and the provider's films that TMDB found)."""
    out: dict[int, dict] = {}
    popular = tmdb.bulk(db, "popular")
    lists = [[(r, i) for i, r in enumerate(tmdb.top_rated(db))]]
    pop = []
    for n in range(1, POPULAR_PAGES + 1):
        pop.extend((popular.get((str(n), "")) or {}).get("results") or [])
    lists.append([(r, i) for i, r in enumerate(pop)])
    for lst in lists:
        for r, i in lst:
            if not r.get("id") or not r.get("poster"):
                continue
            have = out.get(r["id"])
            if have is None:
                out[r["id"]] = dict(r, fame=i, row={})
            else:
                have["fame"] = min(have["fame"], i)
    for (q, year), r in tmdb.bulk(db, "movie").items():        # the provider's films that TMDB knows
        if isinstance(r, dict) and r.get("id") and r.get("poster") and r["id"] not in out:
            out[r["id"]] = dict(r, fame=600 + int(10 * (10 - float(r.get("rating") or 0))), row={})
    return sorted(out.values(), key=lambda r: r["fame"])


def genres_from_mask(mask: int) -> list[int]:
    """The genre ids in the bit mask (the bits are the places of the TMDB's genre ids)."""
    from . import films as films_mod
    return films_mod.genres_from_mask(mask)


def genre_ids(db) -> dict[int, str]:
    """The TMDB genre id -> its name (for the cards)."""
    got = tmdb.known(db, "genres", "en") or tmdb.known(db, "genres", "nl") or {}
    return {int(k): v for k, v in (got.get("names") or {}).items()}


def pool_index(db) -> dict[int, dict]:
    return {r["id"]: r for r in pool(db)}


def catalogue(db, allowed: list[int]) -> dict[tuple[str, str], int]:
    """(normalised title, year) -> the channel id of that film in this playlist."""
    from . import today
    from .app_api import _IS_FILM, vod_title
    key = hash(tuple(sorted(allowed)))
    hit = _CATALOGUE_CACHE.get(key)
    if hit and time.time() - hit[0] < CATALOGUE_TTL:
        return hit[1]
    sql, params = today._in_playlist(db, f"SELECT id, display_name FROM channels WHERE enabled=1 AND {_IS_FILM}",
                                     allowed or None)
    out = {}
    for r in db.execute(sql, params):
        title, year = vod_title(r[1])
        out.setdefault((tmdb.norm_title(title), year), r[0])
    if len(_CATALOGUE_CACHE) > 8:
        _CATALOGUE_CACHE.clear()
    _CATALOGUE_CACHE[key] = (time.time(), out)
    return out


def watched_ids(db, who: int) -> set[int]:
    """TMDB ids of the films this person watched (> 10 minutes)."""
    from . import recommend
    return {s["tmdb"]["id"] for s in recommend._sources(db, who, time.time())
            if s["kind"] == "movie" and s["tmdb"]}


# ---- choosing ----------------------------------------------------------------------------------------------------

def profile(vs: list[dict]) -> dict[int, float]:
    """Genre id -> how much this person likes it (-1 .. 1). A super like counts twice."""
    plus: dict[int, int] = {}
    seen: dict[int, int] = {}
    for v in vs:
        if v["vote"] == 0:
            continue
        weight = 2 if v["vote"] == 2 else 1
        for g in v["genres"]:
            seen[g] = seen.get(g, 0) + weight
            plus[g] = plus.get(g, 0) + v["vote"] * weight
    return {g: plus[g] / (seen[g] + 2) for g in seen}


def _rec_boost(db, vs: list[dict]) -> dict[int, float]:
    boost: dict[int, float] = {}
    for v in vs:
        if v["vote"] == 0:
            continue
        recs = tmdb.known(db, "recs", str(v["id"])) or {}
        for r in (recs.get("results") or [])[:20]:
            if r.get("id"):
                boost[r["id"]] = boost.get(r["id"], 0) + (3.0 if v["vote"] == 2 else (1.5 if v["vote"] == 1 else -0.75))
    return boost


def steered(taste_: dict[int, float], vs: list[dict], steer: dict | None) -> dict[int, float]:
    """The genre scores with what the person said (Talk to Berrie, app/taste_talk.py) on top: "more of this" counts
    1.5x; and a genre the person liked films of is never pushed far away by a few dislikes (-0.2 at most), unless
    they said "less"."""
    out = dict(taste_)
    said = {int(g): float(w) for g, w in ((steer or {}).get("genres") or {}).items()}
    liked_g = {g for v in vs if v["vote"] >= 1 for g in v["genres"]}
    for g in liked_g:
        if g in out and said.get(g, 0) >= 0:
            out[g] = max(out[g], -0.2)
    for g, w in said.items():
        out[g] = out.get(g, 0.0) + 1.5 * w
    return out


def year_fit(c: dict, steer: dict | None) -> float:
    """-1 for a film outside the years the person asked for, else 0."""
    y = (steer or {}).get("years") or {}
    try:
        year = int(c.get("year") or 0)
    except ValueError:
        return 0.0
    if not year:
        return 0.0
    if (y.get("from") and year < int(y["from"])) or (y.get("to") and year > int(y["to"])):
        return -1.0
    return 0.0


def _has_topic(text: str, topic: str) -> bool:
    """Is the topic in the text? ('heist' in "a heist in Paris", not in "heisting")."""
    t = (topic or "").strip().lower()
    if not t:
        return False
    if " " in t or "-" in t:
        return t in text
    return re.search(r"\b" + re.escape(t) + r"(s|en)?\b", text) is not None


def topic_fit(c: dict, steer: dict | None) -> float:
    """The topics the person named in their notes: a film whose description has one of them counts."""
    steer = steer or {}
    want = [t for t in (steer.get("topics") or []) if t]
    avoid = [t for t in (steer.get("avoid_topics") or []) if t]
    if not (want or avoid):
        return 0.0
    text = " ".join(str(c.get(k) or "") for k in ("overview", "title")).lower()
    if not text:
        return 0.0
    score = 0.0
    for t in want:
        if _has_topic(text, t):
            score += 0.5
    for t in avoid:
        if _has_topic(text, t):
            score -= 0.7
    return max(-1.0, min(1.0, score))


def said_fit(c: dict, steer: dict | None, det: dict | None = None) -> float:
    """What the person said (the notes, the Talk to Berrie): the genres, the decade, the language,
    the people, the topics and the length. This weighs more than the votes: a note is an
    instruction, an upvote is only a hint."""
    steer = steer or {}
    score = 0.0
    said = {}
    for g, w in (steer.get("genres") or {}).items():
        try:
            said[int(g)] = float(w)
        except (TypeError, ValueError):
            pass
    gs = [g for g in (c.get("genres") or []) if g in said]
    if gs:
        score += sum(said[g] for g in gs) / len(gs)
    dec = {}
    for k, v in (steer.get("decades") or {}).items():
        try:
            dec[int(k)] = float(v)
        except (TypeError, ValueError):
            pass
    if dec and c.get("year"):
        try:
            decade = (int(c["year"]) // 10) * 10
        except (TypeError, ValueError):
            decade = 0
        if decade in dec:
            score += dec[decade]
    lang = c.get("language") or (det or {}).get("language") or ""
    if lang:
        if lang in {str(x) for x in (steer.get("languages") or [])}:
            score += 0.8
        if lang in {str(x) for x in (steer.get("avoid_languages") or [])}:
            score -= 0.8
    people = {str(p).strip().casefold() for p in ((det or {}).get("cast") or [])}
    if (det or {}).get("director"):
        people |= {p.strip().casefold() for p in str(det["director"]).split(",") if p.strip()}
    if people:
        if people & {str(p).strip().casefold() for p in (steer.get("people") or [])}:
            score += 0.8
        if people & {str(p).strip().casefold() for p in (steer.get("avoid_people") or [])}:
            score -= 0.9
    return max(-2.0, min(2.0, score))


def runtime_fit(c: dict, steer: dict | None) -> float:
    """The length the person asked for (from a note): a film outside it counts less."""
    r = (steer or {}).get("runtime") or {}
    lo, hi = r.get("min"), r.get("max")
    if not lo and not hi:
        return 0.0
    try:
        m = int(c.get("runtime") or 0)
    except (TypeError, ValueError):
        return 0.0
    if not m:
        return 0.0
    if lo and m < int(lo):
        return -0.8
    if hi and m > int(hi):
        return -0.8
    return 0.3


# how much every part counts in the score of a candidate
SAID_W = 3.0            # what they said (the notes, the Talk to Berrie): the most important
LEARNED_W = 2.0         # the films like the ones they liked (and unlike the ones they refused)
VOTE_W = 0.8            # the genres of the votes: a hint, less than what they said
SCORED = 200             # the films whose similarity with the liked ones is worked out (the Pi is slow)
# the films of the playlist (the Pi needs seconds for it) and the pool of films
_CATALOGUE_CACHE: dict[int, tuple[float, dict]] = {}
CATALOGUE_TTL = 600


def choose(candidates: list[dict], vs: list[dict], boost: dict[int, float] | None = None, n: int = ROUND,
           seed: int = 0, steer: dict | None = None, learned_: dict | None = None,
           details: dict | None = None) -> list[dict]:
    """The next n films (see the module text). candidates: pool films not judged or watched, best known first.
    steer: what the person said (genres, years, people, decades, languages) and what their notes said
    (topics, length). learned_: the films they liked and the films they refused (app/taste_match.py).
    details: the TMDB details of the candidates (the director, the cast, the length)."""
    rnd = random.Random(seed)
    boost = boost or {}
    said = {int(g): float(w) for g, w in ((steer or {}).get("genres") or {}).items()}
    decided = [v for v in vs if v["vote"] != 0]
    unknown_share = (len(vs) - len(decided)) / len(vs) if vs else 0.0
    fame_cap = 150 if unknown_share > 0.4 else 400           # many "don't know": stay with famous films
    if len(decided) < 5 and not said and not boost:
        picked, genres = [], set()
        famous = [c for c in candidates if c["fame"] < fame_cap] or candidates
        top = famous[:120]
        rnd.shuffle(top)
        for c in top:                                  # one film per new main genre
            g = (c.get("genres") or [0])[0]
            if g not in genres:
                genres.add(g)
                picked.append(c)
            if len(picked) == n:
                return picked
        for c in top:
            if c not in picked:
                picked.append(c)
            if len(picked) == n:
                break
        return picked
    taste = steered(profile(vs), vs, steer)

    from . import taste_match

    def cheap(c):
        """The score that costs nothing: the votes, the recommendations and the fame."""
        gs = c.get("genres") or []
        g = sum(taste.get(x, 0.0) for x in gs) / max(1, len(gs))
        return VOTE_W * g + boost.get(c["id"], 0.0) \
            + 0.05 * float(c.get("rating") or 0) - c["fame"] / 1000

    def base(c):
        """The cheap score and the fits (what they said about the length, the topics, the year)."""
        det = (details or {}).get(c["id"])
        return cheap(c) + year_fit(c, steer) + topic_fit(c, steer) \
            + runtime_fit(c, steer) + SAID_W * said_fit(c, steer, det)

    # the fits and the similarity with the films they liked (and refused) cost much more, so they
    # are worked out for the best films of the cheap score only: the pool can be 58 000 films
    noise = {id(c): rnd.random() * 0.15 for c in candidates}
    order = sorted(candidates, key=lambda c: cheap(c) + noise[id(c)], reverse=True)
    scores = {}
    for c in order[:SCORED]:
        row = c.get("row") or {}
        scores[id(c)] = base(c) + noise[id(c)] + LEARNED_W * taste_match.fit(c, learned_, row)

    def fit(c):
        return scores.get(id(c), cheap(c) + noise.get(id(c), 0.0))
    best = sorted(candidates, key=fit, reverse=True)
    picked, per = [], {}
    exploit = n - n * 3 // 10
    for c in best:
        g = (c.get("genres") or [0])[0]
        if per.get(g, 0) >= 3 or fit(c) < -0.5:
            continue
        per[g] = per.get(g, 0) + 1
        picked.append(c)
        if len(picked) == exploit:
            break
    seen_g: dict[int, int] = {}
    for v in decided:
        for g in v["genres"]:
            seen_g[g] = seen_g.get(g, 0) + 1
    rest = [c for c in candidates if c not in picked and c["fame"] < fame_cap
            and not any(said.get(g, 0) <= -0.25 for g in (c.get("genres") or []))   # "less of this": not to explore
            and year_fit(c, steer) == 0]
    rest.sort(key=lambda c: (min((seen_g.get(g, 0) for g in (c.get("genres") or [0])), default=0), c["fame"]))
    for c in rest:
        if len(picked) >= n:
            break
        picked.append(c)
    for c in best:                                       # a small pool: fill up
        if len(picked) >= n:
            break
        if c not in picked:
            picked.append(c)
    rnd.shuffle(picked)
    return picked


def ranked_next(db, who: int, allowed_age: int | None, n: int) -> list[dict]:
    """The films to show next for this person (judged and watched ones left out)."""
    from . import taste_note, taste_talk
    vs = votes(db, who)
    steer = taste_note.effective(db, who)          # what they said + what their notes said
    gone = {v["id"] for v in vs} | watched_ids(db, who) | shown_ago(db, who)
    cands = [c for c in pool(db) if c["id"] not in gone]
    if allowed_age is not None:
        certs = tmdb.bulk(db, "cert")
        dets = tmdb.bulk(db, "details")

        def age(c):
            a = (certs.get((str(c["id"]), "")) or {}).get("age")
            if a is None:
                a = (dets.get((str(c["id"]), "en")) or {}).get("age")
            return a
        cands = [c for c in cands if age(c) is not None and age(c) <= allowed_age]
    if steer.get("runtime"):                       # the length they asked for: the runtime of the films
        dets = tmdb.bulk(db, "details")
        for c in cands:
            d = dets.get((str(c["id"]), "en")) or {}
            if d.get("runtime"):
                c["runtime"] = d["runtime"]
    boost = _rec_boost(db, vs)
    for i, b in taste_talk.steer_boost(db, steer, cands).items():
        boost[i] = boost.get(i, 0.0) + b
    # what it learned: the films they liked and the films they refused (the rows of app/films.py)
    from . import taste_match
    learned_ = taste_match.learned(db, vs)
    details = {}
    out = choose(cands, vs, boost, n, seed=who * 7919 + len(vs), steer=steer, learned_=learned_,
                 details=details)
    return out


# ---- the details of one film (TMDB, cached) ----------------------------------------------------------------------

def _trailer(videos: list[dict], lang: str) -> str:
    """The YouTube key of the best trailer: official trailer in the language, then English, then any."""
    yt = [v for v in videos if v.get("site") == "YouTube" and v.get("key")]
    order = lambda v: (v.get("type") != "Trailer", v.get("iso_639_1") not in (lang, None),   # noqa: E731
                       v.get("iso_639_1") != "en", not v.get("official"))
    yt.sort(key=order)
    return yt[0]["key"] if yt else ""


async def fetch_details(client: tmdb.Client, tmdb_id: int, lang: str) -> tuple[dict | None, dict | None]:
    """(details, recs) of one film from TMDB."""
    from . import family
    data = await client.get(f"/movie/{tmdb_id}", language=LANGS[lang], include_video_language=f"{lang},en,null",
                            append_to_response="videos,credits,release_dates,recommendations")
    if not data:
        return None, None
    crew = (data.get("credits") or {}).get("crew") or []
    det = {
        "id": tmdb_id, "title": data.get("title") or "", "original_title": data.get("original_title") or "",
        "year": (data.get("release_date") or "")[:4], "overview": data.get("overview") or "",
        "tagline": data.get("tagline") or "", "genres": [g.get("name") for g in data.get("genres") or [] if g.get("name")],
        "genre_ids": [g.get("id") for g in data.get("genres") or [] if g.get("id")],
        "runtime": int(data.get("runtime") or 0), "rating": round(float(data.get("vote_average") or 0), 1),
        "votes": int(data.get("vote_count") or 0),
        "poster": tmdb._poster(data.get("poster_path")),
        "backdrop": BACKDROPS + data["backdrop_path"] if data.get("backdrop_path") else "",
        "director": ", ".join(c.get("name") for c in crew if c.get("job") == "Director" and c.get("name"))[:80],
        "cast": [c.get("name") for c in ((data.get("credits") or {}).get("cast") or [])[:6] if c.get("name")],
        "trailer": _trailer((data.get("videos") or {}).get("results") or [], lang),
        "age": family.movie_age(data.get("release_dates") or {}),
        "language": data.get("original_language") or "",
    }
    recs = {"results": [tmdb.movie_json(r) for r in (data.get("recommendations") or {}).get("results") or []]}
    return det, recs


async def ensure_details(db_path: str, ids: list[int], lang: str, session: aiohttp.ClientSession | None = None,
                         budget: float = 8.0) -> None:
    """Fetch the details that are not in the cache yet (also English, for the synopsis when the language has none).
    Stops after `budget` seconds: a card without details still shows the poster and the short text."""
    from .app_api import _run

    def missing(db):
        want = []
        for i in ids:
            for lg in dict.fromkeys([lang, "en"]):
                if not tmdb.fresh(db, "details", str(i), lg) and (i, lg) not in _BUSY:
                    want.append((i, lg))
        return want, tmdb.tmdb_key(db)
    want, key = await _run(db_path, missing)
    if not want or not key:
        return
    own = session is None
    session = session or aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10))
    client = tmdb.Client(key, session)
    _BUSY.update(want)
    try:
        end = time.monotonic() + budget
        for i, lg in want:
            if time.monotonic() > end:
                break
            try:
                det, recs = await fetch_details(client, i, lg)
            except tmdb.KeyRefused:
                logger.warning("TMDB refused the key (401)")
                break
            except (aiohttp.ClientError, asyncio.TimeoutError) as exc:
                logger.info("TMDB details %s failed: %s", i, exc)
                continue
            await _run(db_path, tmdb.store, "details", str(i), lg, det)
            if recs is not None and lg == "en":
                await _run(db_path, tmdb.store, "recs", str(i), "", recs)
    finally:
        _BUSY.difference_update(want)
        if own:
            await session.close()


def card(c: dict, det: dict | None, en: dict | None, vod: int | None, img) -> dict:
    det = det or {}
    en = en or {}
    poster = det.get("poster") or c.get("poster") or ""
    trailer = det.get("trailer") or en.get("trailer") or ""
    return {
        "id": c["id"], "title": det.get("title") or c.get("title") or "", "year": c.get("year") or det.get("year") or "",
        "original_title": det.get("original_title") or c.get("original_title") or "",
        "overview": det.get("overview") or en.get("overview") or c.get("overview") or "",
        "tagline": det.get("tagline") or "",
        "genres": det.get("genres") or en.get("genres") or [],
        "runtime": det.get("runtime") or en.get("runtime") or 0,
        "rating": det.get("rating") or c.get("rating") or 0, "age": det.get("age", en.get("age")),
        "director": det.get("director") or en.get("director") or "", "cast": det.get("cast") or en.get("cast") or [],
        "poster": img(poster) if poster else "",
        "backdrop": img(det.get("backdrop") or en.get("backdrop")) if (det.get("backdrop") or en.get("backdrop")) else "",
        "trailer": trailer, "trailer_url": f"https://www.youtube.com/watch?v={trailer}" if trailer else "",
        "vod": vod,
    }


def genre_names(db, lang: str) -> dict[int, str]:
    got = tmdb.known(db, "genres", lang) or tmdb.known(db, "genres", "en") or {}
    return {int(k): v for k, v in (got.get("names") or {}).items()}


def summary(db, vs: list[dict], lang: str) -> dict:
    """{"likes": [genre names], "dislikes": [...]} for "Berrie thinks you like ..."."""
    names = genre_names(db, lang)
    taste = profile(vs)
    good = [names.get(g, "") for g, s in sorted(taste.items(), key=lambda x: -x[1]) if s >= 0.25]
    bad = [names.get(g, "") for g, s in sorted(taste.items(), key=lambda x: x[1]) if s <= -0.25]
    return {"likes": [x for x in good if x][:4], "dislikes": [x for x in bad if x][:3]}


# ---- the warm-up (tmdb.todo) -------------------------------------------------------------------------------------

def todo_items(db) -> list[tuple]:
    out = []
    for n in range(1, POPULAR_PAGES + 1):
        if not tmdb.fresh(db, "popular", str(n)):
            out.append(("popular", str(n), ""))
    for lg in LANGS:
        if not tmdb.fresh(db, "genres", lg):
            out.append(("genres", lg, ""))
    # the top-rated pages of before genres were kept: once again
    first = (tmdb.known(db, "top_rated", "1") or {}).get("results") or []
    if first and "genres" not in first[0]:
        out.extend(("top_rated", str(n), "") for n in range(1, tmdb.TOP_RATED_PAGES + 1))
    return out


async def lookup(client: tmdb.Client, kind: str, query: str) -> tuple[object, str, str]:
    """For tmdb.run_once: (answer, query, year) of kinds "popular" and "genres"."""
    if kind == "popular":
        data = await client.get("/movie/popular", page=int(query))
        return {"results": [tmdb.movie_json(r) for r in (data or {}).get("results") or []]}, query, ""
    data = await client.get("/genre/movie/list", language=LANGS.get(query, "en-US"))
    return {"names": {str(g["id"]): g.get("name") or "" for g in (data or {}).get("genres") or [] if g.get("id")}}, \
        query, ""


# ---- the App API -------------------------------------------------------------------------------------------------

def _max_age(request) -> int | None:
    p = request.get("profile")
    return int(p["max_age"]) if p and p["kind"] == "kid" else None


async def app_taste(request: web.Request) -> web.Response:
    """GET /taste?lang=nl -> the next 10 films and what Berrie knows so far."""
    from .app_api import _allowed_ids, _db_path, _img_url, _public_url, _run, _who
    who = _who(request)
    lang = lang_of(request.query.get("lang") or (request.get("profile") or {}).get("lang"))
    db_path = _db_path(request)
    max_age = _max_age(request)

    def pick(db):
        db.row_factory = sqlite3.Row
        nxt = ranked_next(db, who, max_age, ROUND * 3)
        return nxt, bool(tmdb.tmdb_key(db))
    from . import taste_ask, taste_note, taste_talk
    public = await _public_url(request)
    ask = await taste_ask.round_for(db_path, who, lang, lambda u: _img_url(public, db_path, u) if u else "")
    if ask:                                         # a question round: actors, genres, languages or decades

        def asked(db):
            db.row_factory = sqlite3.Row
            vs = votes(db, who)
            return {"cards": ask[1], "counts": counts(vs), "taste": summary(db, vs, lang), "round": ROUND,
                    "ready_at": READY, "available": True, "theme": ask[0],
                    "steer": taste_talk.summary(db, taste_note.effective(db, who), lang)}
        return web.json_response(await _run(db_path, asked))
    nxt, has_key = await _run(db_path, pick)
    now, later = nxt[:ROUND], nxt[ROUND:]
    await ensure_details(db_path, [c["id"] for c in now], lang, budget=1.0)   # the cards can do without them
    if later:                                       # the likely next round, in the background
        asyncio.get_running_loop().create_task(ensure_details(db_path, [c["id"] for c in later], lang, budget=60))

    def build(db):
        db.row_factory = sqlite3.Row
        cat = catalogue(db, _allowed_ids(request["viewer"]))
        img = lambda u: _img_url(public, db_path, u)      # noqa: E731
        cards = []
        for c in now:
            det = tmdb.known(db, "details", str(c["id"]), lang)
            en = tmdb.known(db, "details", str(c["id"]), "en")
            vod = cat.get((tmdb.norm_title(c.get("title") or ""), c.get("year") or "")) or \
                cat.get((tmdb.norm_title(c.get("original_title") or ""), c.get("year") or ""))
            if not vod:
                # the row of app/films.py knows the channel too (the M3U of the provider)
                ch = int((c.get("row") or {}).get("channel_id") or 0)
                vod = ch if ch in cat.values() else None
            if not c.get("poster") and (det or {}).get("poster"):
                c["poster"] = det["poster"]
            cards.append(card(c, det, en, vod, img))
        vs = votes(db, who)
        remember_shown(db, who, [c["id"] for c in now])
        return {"cards": cards, "counts": counts(vs), "taste": summary(db, vs, lang), "round": ROUND,
                "ready_at": READY, "available": has_key and bool(cards), "theme": None,
                "steer": taste_talk.summary(db, taste_note.effective(db, who), lang)}
    return web.json_response(await _run(db_path, build))


async def app_taste_vote(request: web.Request) -> web.Response:
    """PUT /taste/{id} {"vote": "like" | "dislike" | "unknown", "note": "why (optional)"}; DELETE /taste/{id} takes
    it back. Without "note" a note there is stays."""
    from .app_api import _db_path, _error, _int, _run, _who
    tid = _int(request.match_info["id"], 0)
    if tid <= 0:
        return _error("BAD_REQUEST", "Unknown film", 400)
    who = _who(request)
    note = None
    if request.method == "DELETE":
        vote = None
    else:
        try:
            body = await request.json()
        except (ValueError, UnicodeDecodeError):
            body = {}
        body = body if isinstance(body, dict) else {}
        vote = VOTES.get(str(body.get("vote") or ""))
        if vote is None:
            return _error("BAD_REQUEST", "vote must be like, superlike, dislike or unknown", 400)
        note = clean_note(body["note"]) if "note" in body else None

    db_path = _db_path(request)

    def go(db):
        db.row_factory = sqlite3.Row
        if vote is None:
            drop_vote(db, who, tid)
        else:
            set_vote(db, who, tid, vote, note=note)
        return {"counts": counts(votes(db, who))}
    out = await _run(db_path, go)
    from . import taste_note
    if note:
        # the note steers the next rounds: Berrie's model reads it (in the background, the vote is not held up)
        asyncio.get_running_loop().create_task(taste_note.apply_note(
            db_path, who, int(request["viewer"]["id"]), tid, vote, note,
            lang_of(request.query.get("lang") or (request.get("profile") or {}).get("lang"))))
    elif vote is None:
        # the vote is taken back: the steering that came with it goes too
        await _run(db_path, lambda db: taste_note.drop(db, who, tid))
    return web.json_response(out)


async def app_taste_reset(request: web.Request) -> web.Response:
    """DELETE /taste: start again."""
    from .app_api import _db_path, _run, _who
    who = _who(request)

    def go(db):
        drop_vote(db, who)
        return {"counts": counts([])}
    return web.json_response(await _run(_db_path(request), go))


def routes(r) -> None:
    r.add_get("/taste", app_taste)
    r.add_delete("/taste", app_taste_reset)
    r.add_put("/taste/{id}", app_taste_vote)
    r.add_delete("/taste/{id}", app_taste_vote)
