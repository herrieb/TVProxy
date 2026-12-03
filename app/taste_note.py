"""The why-note counts (Berrie picks).

The person rates 10 films at a time (like / don't like / don't know) and may write a short
note saying why ("the pacing was too slow", "the soundtrack is great", "looks like a Wes
Anderson film"). The note is kept with the vote (app/taste.py) and Ask Berrie reads it
(app/assistant.py). Here the note steers the next rounds as well:

  * Berrie's model (the viewer's Ask Berrie key and model, the same one as Talk to Berrie)
    reads the note and turns it into steering: genres, people, decades, languages, years,
    the length (runtime) and the topics a film must be about ("heist", "revenge");
  * that steering is kept per note (table taste_note_steer), so taking the vote back takes
    the steering with it;
  * app/taste.py chooses the next 10 with the merged steering (what the person said + what
    the questions answered + what the notes say).

Without a model (or when it fails) a small word table does the obvious things: a genre that
is named in the note, and "too long" / "too short" / "too slow".

App API: the note rides along with the vote (PUT /taste/{id} {"vote": ..., "note": ...}),
so no new endpoint is needed.
"""
from __future__ import annotations

import asyncio
import json
import logging
import re
import sqlite3
import time

import aiohttp
from aiohttp import web

from . import taste

logger = logging.getLogger("tvproxy.taste_note")

MAX_TOPICS = 10
MAX_PEOPLE = 12
MAX_TOPIC_LEN = 40

SCHEMA = """
CREATE TABLE IF NOT EXISTS taste_note_steer (
    who     INTEGER NOT NULL,
    tmdb_id INTEGER NOT NULL,
    vote    INTEGER NOT NULL DEFAULT 0,
    note    TEXT NOT NULL DEFAULT '',
    patch   TEXT NOT NULL DEFAULT '{}',
    at      REAL NOT NULL,
    PRIMARY KEY (who, tmdb_id)
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


# ---- keeping the steering of the notes --------------------------------------------------------------------------------

def save(db, who: int, tmdb_id: int, vote: int, note: str, patch: dict) -> None:
    ensure(db)
    db.execute("INSERT OR REPLACE INTO taste_note_steer (who, tmdb_id, vote, note, patch, at) "
               "VALUES (?,?,?,?,?,?)",
               (who, tmdb_id, vote, note[:400], json.dumps(patch or {}), time.time()))
    db.commit()


def drop(db, who: int, tmdb_id: int) -> None:
    ensure(db)
    db.execute("DELETE FROM taste_note_steer WHERE who=? AND tmdb_id=?", (who, tmdb_id))
    db.commit()


def drop_all(db, who: int) -> None:
    """The steering of all the notes of this person goes (the notes themselves stay with the votes)."""
    ensure(db)
    db.execute("DELETE FROM taste_note_steer WHERE who=?", (who,))
    db.commit()


def patches(db, who: int) -> list[dict]:
    """The steering of every note of this person, oldest first."""
    ensure(db)
    out = []
    for r in db.execute("SELECT tmdb_id, vote, note, patch FROM taste_note_steer WHERE who=? ORDER BY at",
                        (who,)):
        try:
            p = json.loads(r[3] or "{}")
        except ValueError:
            continue
        if isinstance(p, dict):
            out.append(p)
    return out


def merge_patch(steer: dict, patch: dict) -> dict:
    """A note's steering into the steering: the genres add up (clamped), the people, topics and
    languages are added, the decades and the length are the strictest."""
    s = json.loads(json.dumps(steer))
    s.setdefault("genres", {})
    s.setdefault("years", {"from": None, "to": None})
    for key in ("people", "avoid_people", "languages", "avoid_languages", "topics", "avoid_topics"):
        s.setdefault(key, [])
    s.setdefault("decades", {})
    s.setdefault("runtime", {})

    for g, w in (patch.get("genres") or {}).items():
        try:
            g = int(g)
            w = float(w)
        except (TypeError, ValueError):
            continue
        key = str(g)
        s["genres"][key] = max(-1.0, min(1.0, float(s["genres"].get(key, 0.0)) + w))

    yrs = patch.get("years") or {}
    if isinstance(yrs, dict) and not (s["years"].get("from") or s["years"].get("to")):
        # what the person said to Berrie wins from what a note says
        s["years"] = {"from": yrs.get("from"), "to": yrs.get("to")}

    for key, limit in (("people", MAX_PEOPLE), ("avoid_people", MAX_PEOPLE),
                       ("languages", 6), ("avoid_languages", 6),
                       ("topics", MAX_TOPICS), ("avoid_topics", MAX_TOPICS)):
        for v in patch.get(key) or []:
            v = str(v).strip()
            if not v:
                continue
            if key in ("languages", "avoid_languages"):
                v = v.lower()[:2]
                if len(v) != 2 or v in s[key]:
                    continue
            else:
                v = v[:60]
                if v.casefold() in {x.casefold() for x in s[key]}:
                    continue
            s[key].append(v)
        s[key] = s[key][-limit:]

    for d, v in (patch.get("decades") or {}).items():
        try:
            v = int(v)
        except (TypeError, ValueError):
            continue
        if abs(v) >= abs(int(s["decades"].get(str(d), 0))):
            s["decades"][str(d)] = 1 if v > 0 else -1

    run = patch.get("runtime") or {}
    if isinstance(run, dict):
        for k in ("min", "max"):
            try:
                v = int(run[k]) if run.get(k) else None
            except (TypeError, ValueError):
                v = None
            if not v:
                continue
            old = s["runtime"].get(k)
            s["runtime"][k] = v if not old else (max(old, v) if k == "min" else min(old, v))
    return s


def effective(db, who: int) -> dict:
    """The steering of this person: what they said (Talk to Berrie, the questions) plus what
    their notes say."""
    from . import taste_talk
    steer, _ = taste_talk.load(db, who)
    for p in patches(db, who):
        steer = merge_patch(steer, p)
    return steer


# ---- the model ----------------------------------------------------------------------------------------------------------

def prompt(lang: str, genres: dict[int, str], film: dict, note: str, vote: int) -> str:
    """The question for the model: what does this note say about the films to come?"""
    from .assistant import LANG_NAMES
    said = ("liked a lot" if vote == 2 else "liked" if vote == 1
            else "did not like" if vote == -1 else "did not know")
    return (
        "You are Berrie, the friendly film guide of a TV app. In 'Berrie picks' the person rates films 10 at a time "
        "(like / don't like / don't know) and you choose the next 10. Now the person wrote a short note about one "
        f"film: they {said} \"{film.get('title') or ''} ({film.get('year') or ''})\" and wrote: \"{note}\".\n"
        "Turn that note into steering for the next rounds: what it says about the films to come.\n\n"
        "Answer with ONE JSON object only, no other text:\n"
        '{"genres": {"<genre id>": number from -1 (much less) to 1 (much more)}, '
        '"people": ["actor or director to prefer more"], "avoid_people": ["actor or director to avoid"], '
        '"languages": ["ISO 639-1 code of a film language they want"], "avoid_languages": ["code"], '
        '"decades": {"1990": 1 or -1}, '
        '"years": {"from": year or null, "to": year or null}, '
        '"topics": ["1-3 simple English words a film must be about, e.g. heist, revenge, small town"], '
        '"avoid_topics": ["simple English words to avoid"], '
        '"runtime": {"min": minutes or null, "max": minutes or null}, '
        '"note": "one short line in English: what you understood", '
        f'"reply": "one warm sentence in {LANG_NAMES.get(lang, "English")}"}}\n\n'
        "Rules:\n"
        "- only the genre ids below, and only when the note really says something about that kind of film (not "
        "because the film itself happens to be that genre);\n"
        "- a topic must be something that shows up in a film's description, so use simple words (heist, revenge, "
        "small town, space, he has a family, time travel);\n"
        "- the runtime is about how long the film was, in minutes;\n"
        "- leave out everything the note does not say.\n\n"
        f"Genres (id: name): {json.dumps({str(k): v for k, v in genres.items()}, ensure_ascii=False)}\n"
        f"The film: {json.dumps({k: film.get(k) for k in ('title', 'year', 'genres', 'overview')}, ensure_ascii=False)}"
    )


def normalise(out: dict, known_genres: set[int] | None = None) -> dict:
    """The model's answer, only the parts we use and only sensible values."""
    if not isinstance(out, dict):
        return {}
    p: dict = {}
    genres = {}
    for g, w in (out.get("genres") or {}).items():
        try:
            g = int(g)
            w = float(w)
        except (TypeError, ValueError):
            continue
        if known_genres and g not in known_genres:
            continue
        genres[str(g)] = max(-1.0, min(1.0, w))
    if genres:
        p["genres"] = genres
    for key in ("people", "avoid_people"):
        names = [str(x).strip()[:60] for x in (out.get(key) or []) if str(x).strip()]
        if names:
            p[key] = names[:MAX_PEOPLE]
    for key in ("languages", "avoid_languages"):
        codes = [str(x).strip().lower()[:2] for x in (out.get(key) or []) if len(str(x).strip()) == 2]
        if codes:
            p[key] = codes[:6]
    decades = {}
    for d, v in (out.get("decades") or {}).items():
        try:
            decades[str(int(d))] = 1 if int(v) > 0 else -1
        except (TypeError, ValueError):
            continue
    if decades:
        p["decades"] = decades
    yrs = out.get("years")
    if isinstance(yrs, dict) and (yrs.get("from") or yrs.get("to")):
        p["years"] = {"from": yrs.get("from"), "to": yrs.get("to")}
    for key in ("topics", "avoid_topics"):
        words = [str(x).strip().lower()[:MAX_TOPIC_LEN] for x in (out.get(key) or []) if str(x).strip()]
        if words:
            p[key] = words[:MAX_TOPICS]
    run = out.get("runtime")
    if isinstance(run, dict):
        r = {}
        for k in ("min", "max"):
            try:
                v = int(run[k]) if run.get(k) else None
            except (TypeError, ValueError):
                v = None
            if v and 30 <= v <= 400:
                r[k] = v
        if r:
            p["runtime"] = r
    return p


# ---- without a model ----------------------------------------------------------------------------------------------------

WORD_GENRES = {
    "thriller": 53, "spannend": 53, "gerissen": 53, "actie": 28, "action": 28,
    "komisch": 35, "komedie": 35, "comedy": 35, "komik": 35, "romantisch": 10749, "romance": 10749,
    "aşk": 10749, "ask": 10749, "horror": 27, "spooky": 27, "misdaad": 80, "crime": 80,
    "suç": 80, "suc": 80, "science fiction": 878, "sciencefiction": 878, "sci-fi": 878, "scifi": 878,
    "bilimkurgu": 878, "avontuur": 12, "adventure": 12, "animatie": 16, "animation": 16,
    "animasyon": 16, "familie": 10751, "family": 10751, "aile": 10751, "oorlog": 10752, "war": 10752,
    "savaş": 10752, "savas": 10752, "western": 37, "documentaire": 9648, "drama": 18, "fantasie": 14,
    "fantasy": 14, "fantazi": 14, "muziek": 10402, "musical": 10402, "müzik": 10402, "muzik": 10402,
}

LONG_WORDS = ("te lang", "too long", "çok uzun", "coğun", "cok uzun", "langdurig")
SHORT_WORDS = ("te kort", "too short", "çok kısa", "cok kisa", "kısa", "kisa")
SLOW_WORDS = ("te traag", "too slow", "çok yavaş", "cok yavas", "traag", "yavaş", "yavas")


def fallback(note: str) -> dict:
    """The obvious things in a note, without a model: a genre that is named, and the length."""
    text = (note or "").lower()
    p: dict = {}
    genres = {}
    for word, gid in WORD_GENRES.items():
        if re.search(r"\b" + re.escape(word), text):
            genres[str(gid)] = 0.5
    if genres:
        p["genres"] = genres
    run = {}
    if any(w in text for w in LONG_WORDS):
        run["max"] = 120
    if any(w in text for w in SHORT_WORDS):
        run["min"] = 90
    if any(w in text for w in SLOW_WORDS):
        run["max"] = 130
    if run:
        p["runtime"] = run
    return p


def fill_gaps(model_patch: dict, gap_patch: dict) -> dict:
    """What the model did not say, the word table says (a genre or the length)."""
    out = dict(model_patch)
    genres = dict(out.get("genres") or {})
    for g, w in (gap_patch.get("genres") or {}).items():
        genres.setdefault(g, w)
    if genres:
        out["genres"] = genres
    run = dict(out.get("runtime") or {})
    for k, v in (gap_patch.get("runtime") or {}).items():
        run.setdefault(k, v)
    if run:
        out["runtime"] = run
    return out


# ---- the work -------------------------------------------------------------------------------------------------------------

async def apply_note(db_path: str, who: int, viewer_id: int, tmdb_id: int, vote: int, note: str,
                     lang: str = "en") -> None:
    """A note into the steering of this person: the model reads it (in the background, so the
    vote is never held up), the word table fills the gaps."""
    from . import assistant
    from .app_api import _run
    from . import taste_talk
    note = (note or "").strip()
    if not note:
        return

    def film_of(db):
        db.row_factory = sqlite3.Row
        for v in taste.votes(db, who):
            if v["id"] == tmdb_id:
                return v
        return {}

    film = await _run(db_path, film_of)
    key, model = await asyncio.to_thread(assistant.get_config, db_path, viewer_id)
    patch: dict = {}
    if key:
        try:
            genres = await _run(db_path, lambda db: taste.genre_names(db, "en"))
            out = await taste_talk.ask_model(key, model or assistant.DEFAULT_MODEL,
                                            prompt(lang, genres, film, note, vote), [], note)
            patch = normalise(out, set(genres) or None)
        except (aiohttp.ClientError, asyncio.TimeoutError, RuntimeError, ValueError) as exc:
            logger.warning("taste note: the model did not answer: %s", exc)
    patch = fill_gaps(patch, fallback(note))
    if not patch:
        return

    def go(db):
        save(db, who, tmdb_id, vote, note, patch)
    await _run(db_path, go)


def routes(r) -> None:
    pass
