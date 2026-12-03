"""Talk to Berrie (in Berrie picks): the person says in their own words what they want ("I love comedies, just not
the silly slapstick ones", "more 90s films", "anything with Jim Carrey", "I loved The Mask"). Berrie's model (the
viewer's Ask Berrie key and model, app/assistant.py) answers and turns it into steering that the next rounds use
(taste.choose):

  * genres: genre id -> -1 .. 1 ("more of this" / "less"), on top of what Berrie learned from the votes;
  * years: from / to (films outside count less);
  * people: actors and directors to prefer (matched with the cast and director of the films Berrie knows);
  * films the person names as loved or hated: looked up on TMDB and kept as a like or dislike (their "also liked"
    then pulls films like them into the next rounds);
  * notes: the wish in one line, for the next talks and for Ask Berrie.

Per person (who), table taste_steer. A kids profile can talk too (the films stay within its age).

App API:
  POST   /taste/talk {"message": "...", "lang": "nl"} -> {"reply", "steer": summary, "added": [{"id", "title", "year", "vote"}]}
  DELETE /taste/steer                                 -> {"steer": summary}  (forget the steering)
"""
from __future__ import annotations

import asyncio
import json
import logging
import sqlite3
import time

import aiohttp
from aiohttp import web

from . import taste, taste_note, tmdb

logger = logging.getLogger("tvproxy.taste_talk")

MAX_NOTES = 10
MAX_PEOPLE = 10
MAX_TALK = 8                     # the last messages kept, so Berrie remembers the conversation

SCHEMA = """
CREATE TABLE IF NOT EXISTS taste_steer (
    who        INTEGER PRIMARY KEY,
    steer      TEXT NOT NULL DEFAULT '{}',
    talk       TEXT NOT NULL DEFAULT '[]',
    updated_at REAL NOT NULL
);
"""

EMPTY = {"genres": {}, "years": {"from": None, "to": None}, "people": [], "languages": [], "notes": []}


def ensure(db) -> None:
    db.executescript(SCHEMA)


def load(db, who: int) -> tuple[dict, list]:
    """(steer, talk) of this person; an empty steer when none."""
    try:
        ensure(db)
        r = db.execute("SELECT steer, talk FROM taste_steer WHERE who=?", (who,)).fetchone()
    except sqlite3.OperationalError:
        r = None
    if not r:
        return json.loads(json.dumps(EMPTY)), []
    steer = dict(json.loads(json.dumps(EMPTY)), **json.loads(r[0] or "{}"))
    return steer, json.loads(r[1] or "[]")


def save(db, who: int, steer: dict, talk: list) -> None:
    ensure(db)
    db.execute("INSERT OR REPLACE INTO taste_steer (who, steer, talk, updated_at) VALUES (?,?,?,?)",
               (who, json.dumps(steer), json.dumps(talk[-MAX_TALK:]), time.time()))
    db.commit()


def clear(db, who: int) -> None:
    ensure(db)
    db.execute("DELETE FROM taste_steer WHERE who=?", (who,))
    db.commit()


def _year(v) -> int | None:
    try:
        y = int(v)
    except (TypeError, ValueError):
        return None
    return y if 1900 <= y <= 2100 else None


def merge(steer: dict, out: dict, known_genres: set[int]) -> dict:
    """The model's answer into the steering: genres set or cleared (null), years replaced when given, people and
    the note added; "reset" starts from nothing."""
    s = json.loads(json.dumps(EMPTY)) if out.get("reset") else json.loads(json.dumps(steer))
    for k, v in (out.get("genres") or {}).items() if isinstance(out.get("genres"), dict) else []:
        try:
            g = int(k)
        except (TypeError, ValueError):
            continue
        if g not in known_genres:
            continue
        if v is None:
            s["genres"].pop(str(g), None)
        else:
            try:
                s["genres"][str(g)] = max(-1.0, min(1.0, float(v)))
            except (TypeError, ValueError):
                pass
    yrs = out.get("years")
    if isinstance(yrs, dict) and ("from" in yrs or "to" in yrs):
        s["years"] = {"from": _year(yrs.get("from")), "to": _year(yrs.get("to"))}
    for p in out.get("people") or []:
        if isinstance(p, str) and p.strip() and p.strip() not in s["people"]:
            s["people"].append(p.strip()[:60])
    for p in out.get("drop_people") or []:
        if isinstance(p, str):
            s["people"] = [x for x in s["people"] if x.casefold() != p.strip().casefold()]
    s["people"] = s["people"][-MAX_PEOPLE:]
    for code in out.get("languages") or []:
        if isinstance(code, str) and len(code.strip()) == 2 and code.strip().lower() not in s["languages"]:
            s["languages"].append(code.strip().lower())
    for code in out.get("drop_languages") or []:
        if isinstance(code, str):
            s["languages"] = [x for x in s["languages"] if x != code.strip().lower()]
    s["languages"] = s["languages"][-6:]
    note = out.get("note")
    if isinstance(note, str) and note.strip():
        s["notes"] = (s["notes"] + [note.strip()[:200]])[-MAX_NOTES:]
    return s


def _length(steer: dict) -> str:
    """The length the person asked for: "\u2264 120 min" or "\u2265 90 min"."""
    r = (steer or {}).get("runtime") or {}
    lo, hi = r.get("min"), r.get("max")
    if hi:
        return f"\u2264 {int(hi)} min"
    if lo:
        return f"\u2265 {int(lo)} min"
    return ""


def summary(db, steer: dict, lang: str) -> dict:
    """For the apps: {"more": [genre names], "less": [...], "years": "1990–2010" | "", "people": [...], "notes": [...],
    "topics": [...], "on": bool}."""
    names = taste.genre_names(db, lang)
    more = [names.get(int(g), "") for g, w in sorted(steer["genres"].items(), key=lambda x: -x[1]) if w >= 0.25]
    less = [names.get(int(g), "") for g, w in sorted(steer["genres"].items(), key=lambda x: x[1]) if w <= -0.25]
    y = steer.get("years") or {}
    years = "" if not (y.get("from") or y.get("to")) else f"{y.get('from') or ''}–{y.get('to') or ''}"
    from .taste_ask import LANG_NAMES
    lnames = LANG_NAMES.get(lang, LANG_NAMES["en"])
    out = {"more": [x for x in more if x], "less": [x for x in less if x], "years": years,
           "people": list(steer.get("people") or []), "notes": list(steer.get("notes") or []),
           "languages": [lnames.get(c, c) for c in steer.get("languages") or []],
           "topics": list(steer.get("topics") or [])[:4],
           "avoid_topics": list(steer.get("avoid_topics") or [])[:3],
           "length": _length(steer)}
    dec = steer.get("decades") or {}
    out["decades"] = [f"{k}s" for k, v in sorted(dec.items()) if v == 1]
    out["on"] = bool(out["more"] or out["less"] or years or out["people"] or out["languages"] or out["decades"]
                     or out["topics"] or out["avoid_topics"] or out["length"])
    return out


# ---- the steering in choosing (taste.choose) -----------------------------------------------------------------------

def steer_boost(db, steer: dict, cands: list[dict]) -> dict[int, float]:
    """What the person said and answered in question rounds (app/taste_ask.py), per film: +1 / -1 for a wanted /
    unwanted actor or director (cast in the details cache), +0.6 / -0.8 for a wanted / unwanted language, +0.5 /
    -0.7 for a liked / disliked decade."""
    people = {p.casefold() for p in steer.get("people") or []}
    avoid = {p.casefold() for p in steer.get("avoid_people") or []}
    langs, no_langs = set(steer.get("languages") or []), set(steer.get("avoid_languages") or [])
    decades = {str(k): int(v) for k, v in (steer.get("decades") or {}).items()}
    if not (people or avoid or langs or no_langs or decades):
        return {}
    dets = tmdb.bulk(db, "details") if (people or avoid or langs or no_langs) else {}
    out: dict[int, float] = {}
    for c in cands:
        d = dets.get((str(c["id"]), "en")) or {}
        b = 0.0
        if people or avoid:
            names = {n.casefold() for n in (d.get("cast") or [])} | \
                {n.strip().casefold() for n in (d.get("director") or "").split(",") if n.strip()}
            b += 1.0 if names & people else 0.0
            b -= 1.0 if names & avoid else 0.0
        lang_ = c.get("language") or d.get("language") or ""
        b += 0.6 if lang_ in langs else 0.0
        b -= 0.8 if lang_ in no_langs else 0.0
        y = str(c.get("year") or "")
        if len(y) == 4 and y.isdigit():
            v = decades.get(y[:3] + "0", 0)
            b += 0.5 if v == 1 else -0.7 if v == -1 else 0.0
        if b:
            out[c["id"]] = b
    return out


# ---- the model -----------------------------------------------------------------------------------------------------

def prompt(lang: str, genres: dict[int, str], steer: dict, vs: list[dict]) -> str:
    from .assistant import LANG_NAMES
    liked = [f"{v['title']} ({v['year']})" + (f" - {v['note']}" if v.get("note") else "") for v in vs if v["vote"] == 1][:20]
    disliked = [f"{v['title']} ({v['year']})" + (f" - {v['note']}" if v.get("note") else "") for v in vs if v["vote"] == -1][:20]
    return (
        "You are Berrie, the friendly film guide of a TV app. In 'Berrie picks' the person rates films 10 at a time "
        "(like / don't like / don't know) and you choose the next 10. Now the person tells you, in their own words, "
        "what they want. Turn that into steering for the next rounds, and answer briefly and warmly in "
        f"{LANG_NAMES.get(lang, 'English')} (1-3 sentences: what you understood and what you will do).\n\n"
        "Answer with ONE JSON object only, no other text:\n"
        '{"reply": "...", "genres": {"<genre id>": number from -1 (much less) to 1 (much more), or null to forget it}, '
        '"years": {"from": year or null, "to": year or null} (only when they talk about years/decades), '
        '"people": ["actor or director to prefer"], "drop_people": ["no longer prefer"], '
        '"languages": ["ISO 639-1 code of a film language they want, e.g. fr, ko"], "drop_languages": ["code"], '
        '"liked_films": [{"title": "...", "year": "..."}], "disliked_films": [{"title": "...", "year": "..."}], '
        '"note": "their wish in one short line (English), or empty", "reset": true only if they want to start over}\n\n'
        "Rules: only the genre ids below. A few disliked films of a genre do NOT mean the genre is disliked: when they "
        "say they like a genre, give it a positive number even if they disliked some of it. 'liked_films' only for "
        "films they name as liked or loved, 'disliked_films' only for films they name as disliked. Leave out what "
        "they did not talk about.\n\n"
        f"Genres (id: name): {json.dumps({str(k): v for k, v in genres.items()}, ensure_ascii=False)}\n"
        f"Steering so far: {json.dumps(steer, ensure_ascii=False)}\n"
        f"Films they liked: {json.dumps(liked, ensure_ascii=False)}\n"
        f"Films they did not like: {json.dumps(disliked, ensure_ascii=False)}"
    )


async def ask_model(key: str, model: str, system: str, talk: list, message: str) -> dict:
    from . import assistant
    messages = [{"role": "system", "content": system}] + talk[-MAX_TALK:] + [{"role": "user", "content": message}]
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=assistant.TIMEOUT)) as http:
        async with http.post(assistant.OLLAMA + "/api/chat", headers={"Authorization": f"Bearer {key}"},
                             json={"model": model, "messages": messages, "stream": False, "format": "json"}) as r:
            text = await r.text()
            if r.status != 200:
                raise RuntimeError(f"Ollama answered {r.status}: {text[:200]}")
    content = ((json.loads(text).get("message") or {}).get("content") or "").strip()
    if content.startswith("```"):
        content = content.strip("`").removeprefix("json").strip()
    out = json.loads(content)
    if not isinstance(out, dict):
        raise ValueError("not an object")
    return out


async def _films(db_path: str, wanted: list, lang: str) -> list[dict]:
    """The films named, found on TMDB (with their details and "also liked" fetched): [{"id", "title", "year"}]."""
    from .app_api import _run
    key = await _run(db_path, tmdb.tmdb_key)
    if not key or not wanted:
        return []
    out = []
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=15)) as http:
        client = tmdb.Client(key, http)
        for w in wanted[:5]:
            if not isinstance(w, dict) or not str(w.get("title") or "").strip():
                continue
            title, year = str(w["title"]).strip()[:120], str(w.get("year") or "")[:4]
            try:
                hit = await tmdb.lookup_movie(client, title, year) or (await tmdb.lookup_movie(client, title) if year else None)
            except (aiohttp.ClientError, asyncio.TimeoutError, tmdb.KeyRefused):
                hit = None
            if hit and hit.get("id"):
                await _run(db_path, tmdb.store, "movie", tmdb.norm_title(title), year, hit)
                out.append({"id": int(hit["id"]), "title": hit.get("title") or title, "year": hit.get("year") or year})
        if out:
            await taste.ensure_details(db_path, [f["id"] for f in out], lang, session=http, budget=10)
    return out


# ---- the App API -----------------------------------------------------------------------------------------------------

async def app_talk(request: web.Request) -> web.Response:
    from . import assistant
    from .app_api import _db_path, _error, _run, _who
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    message = str((data or {}).get("message") or "").strip()[:800]
    if not message:
        return _error("VALIDATION_ERROR", "message is required", 422)
    db_path = _db_path(request)
    key, model = await asyncio.to_thread(assistant.get_config, db_path, int(request["viewer"]["id"]))
    if not key:
        return _error("ASSISTANT_OFF", "Berrie cannot talk yet: the assistant is not set up (website: Admin → Viewers, "
                                       "Ollama Cloud key)", 503)
    who = _who(request)
    lang = taste.lang_of(data.get("lang") or (request.get("profile") or {}).get("lang"))

    def before(db):
        db.row_factory = sqlite3.Row
        steer, talk = load(db, who)
        return steer, talk, taste.genre_names(db, "en"), taste.votes(db, who)
    steer, talk, genres, vs = await _run(db_path, before)
    try:
        out = await ask_model(key, model or assistant.DEFAULT_MODEL, prompt(lang, genres, steer, vs), talk, message)
    except (aiohttp.ClientError, asyncio.TimeoutError, RuntimeError, ValueError) as exc:
        logger.warning("taste talk failed: %s", exc)
        return _error("ASSISTANT_FAILED", "Berrie could not answer right now", 502)
    liked = await _films(db_path, out.get("liked_films") or [], lang)
    disliked = await _films(db_path, out.get("disliked_films") or [], lang)

    def after(db):
        db.row_factory = sqlite3.Row
        new = merge(steer, out, set(genres) or set())
        reply = str(out.get("reply") or "").strip()[:1000]
        save(db, who, new, talk + [{"role": "user", "content": message},
                                   {"role": "assistant", "content": reply or "OK"}])
        added = []
        for f, v in [(f, 1) for f in liked] + [(f, -1) for f in disliked]:
            taste.set_vote(db, who, f["id"], v, note=taste.clean_note(message))
            added.append(dict(f, vote="like" if v == 1 else "dislike"))
        return {"reply": reply, "steer": summary(db, taste_note.effective(db, who), lang), "added": added,
                "counts": taste.counts(taste.votes(db, who))}
    return web.json_response(await _run(db_path, after))


async def app_steer_clear(request: web.Request) -> web.Response:
    from .app_api import _db_path, _run, _who
    who = _who(request)
    lang = taste.lang_of(request.query.get("lang") or (request.get("profile") or {}).get("lang"))

    def go(db):
        db.row_factory = sqlite3.Row
        clear(db, who)
        taste_note.drop_all(db, who)             # the notes steer no longer either
        return {"steer": summary(db, taste_note.effective(db, who), lang)}
    return web.json_response(await _run(_db_path(request), go))


def routes(r) -> None:
    r.add_post("/taste/talk", app_talk)
    r.add_delete("/taste/steer", app_steer_clear)
