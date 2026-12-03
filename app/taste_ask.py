"""Berrie picks: question rounds. Every ASK_EVERY-th round Berrie does not show films but asks about one thing,
in turn:

  actor     10 actors (photo, "Known for: ...")            -> more / fewer films with them
  genre     genres (example films)                         -> more / less of the genre
  language  film languages ("Korean films", examples)      -> more / fewer films in it
  decade    the 1950s .. 2020s (examples)                  -> more / fewer films from then

Each card is answered like a film (like / don't know / don't like, buttons, swipes, colour keys); the answer goes
into the person's steering (taste_steer, app/taste_talk.py) and the film rounds use it (taste.choose):
  "people" / "avoid_people", "genres" (+0.6 / -0.6 on top of what was said), "languages" / "avoid_languages",
  "decades" ({"1990": 1 | -1}). What was asked is kept ("asked") and not asked again; undo takes it back.

The cards come in the same shape as film cards (GET /taste "cards"), with "ask" (the kind) and "key", and a made-up
negative "id"; the round has "theme": {"kind": "ask", "ask": kind, "label": "Which actors do you like?"}.
  PUT    /taste/ask/{kind}/{key} {"vote": "like" | "dislike" | "unknown"}
  DELETE /taste/ask/{kind}/{key}
"""
from __future__ import annotations

import asyncio
import logging
import sqlite3

import aiohttp
from aiohttp import web

from . import taste, taste_note, tmdb

logger = logging.getLogger("tvproxy.taste_ask")

ASK_EVERY = 3                    # rounds 3, 6, 9, ...
KINDS = ["actor", "genre", "language", "decade"]
PHOTOS = "https://image.tmdb.org/t/p/w342"
DECADES = [1950, 1960, 1970, 1980, 1990, 2000, 2010, 2020]
LANGS = ["fr", "es", "it", "ko", "ja", "de", "nl", "da", "sv", "tr", "hi", "zh", "no", "pt"]
LANG_NAMES = {
    "nl": {"nl": "Nederlandse", "fr": "Franse", "es": "Spaanse", "it": "Italiaanse", "ko": "Koreaanse", "ja": "Japanse",
           "de": "Duitse", "da": "Deense", "sv": "Zweedse", "tr": "Turkse", "hi": "Indiase", "en": "Engelstalige",
           "zh": "Chinese", "no": "Noorse", "pt": "Portugese"},
    "en": {"nl": "Dutch", "fr": "French", "es": "Spanish", "it": "Italian", "ko": "Korean", "ja": "Japanese",
           "de": "German", "da": "Danish", "sv": "Swedish", "tr": "Turkish", "hi": "Indian", "en": "English",
           "zh": "Chinese", "no": "Norwegian", "pt": "Portuguese"},
    "tr": {"nl": "Hollanda", "fr": "Fransız", "es": "İspanyol", "it": "İtalyan", "ko": "Kore", "ja": "Japon",
           "de": "Alman", "da": "Danimarka", "sv": "İsveç", "tr": "Türk", "hi": "Hint", "en": "İngilizce",
           "zh": "Çin", "no": "Norveç", "pt": "Portekiz"},
}
TEXT = {
    "actor": {"en": "Which actors do you like?", "nl": "Welke acteurs vind je goed?", "tr": "Hangi oyuncuları seversin?"},
    "genre": {"en": "Which kinds of film do you like?", "nl": "Wat voor films vind je leuk?", "tr": "Ne tür filmleri seversin?"},
    "language": {"en": "Films from which countries?", "nl": "Films uit welke landen?", "tr": "Hangi ülkelerin filmleri?"},
    "decade": {"en": "Films from which years?", "nl": "Films uit welke jaren?", "tr": "Hangi yılların filmleri?"},
    "known": {"en": "Known for: ", "nl": "Bekend van: ", "tr": "Bilinen filmleri: "},
    "eg": {"en": "For example: ", "nl": "Bijvoorbeeld: ", "tr": "Örneğin: "},
    "films": {"en": "{} films", "nl": "{} films", "tr": "{} filmleri"},
    "decade_t": {"en": "The {}s", "nl": "De jaren '{}", "tr": "{}'ler"},
}


def t(key: str, lang: str) -> str:
    return TEXT[key].get(lang, TEXT[key]["en"])


def kind_for(n_votes: int, n_questions: int) -> str | None:
    """The question of the round that starts now (None: a film round). Rounds so far: the film rounds (10 votes
    each) and the question rounds served (n_questions); every ASK_EVERY-th is a question round, the kinds in turn."""
    rounds = n_votes // taste.ROUND + n_questions
    if rounds < ASK_EVERY - 1 or rounds % ASK_EVERY != ASK_EVERY - 1:
        return None
    return KINDS[n_questions % len(KINDS)]


# ---- the cards ---------------------------------------------------------------------------------------------------

def _examples(films: list[dict], n: int = 3) -> str:
    return ", ".join(f["title"] for f in films[:n] if f.get("title"))


def _card(i: int, kind: str, key: str, title: str, sub: str, image: str) -> dict:
    return {"id": -(i + 1), "ask": kind, "key": key, "title": title, "overview": sub, "poster": image, "year": "",
            "original_title": "", "tagline": "", "genres": [], "runtime": 0, "rating": 0, "age": None, "director": "",
            "cast": [], "backdrop": "", "trailer": "", "trailer_url": "", "vod": None}


def asked(steer: dict) -> set[str]:
    return set(steer.get("asked") or [])


async def _people(client: tmdb.Client, db_path: str) -> list[dict]:
    """TMDB's popular actors (3 pages, cached): {"id", "name", "photo", "known"}."""
    from .app_api import _run
    out = []
    for page in ("1", "2", "3"):
        got = await _run(db_path, tmdb.known, "people_popular", page)
        if got is None or not await _run(db_path, tmdb.fresh, "people_popular", page):
            data = await client.get("/person/popular", page=int(page))
            got = {"results": [{"id": r["id"], "name": r.get("name") or "",
                                "photo": PHOTOS + r["profile_path"] if r.get("profile_path") else "",
                                "known": [k.get("title") or k.get("name") or "" for k in r.get("known_for") or []][:3]}
                               for r in (data or {}).get("results") or []
                               if r.get("known_for_department") == "Acting" and r.get("id") and r.get("profile_path")]}
            await _run(db_path, tmdb.store, "people_popular", page, "", got)
        out += got.get("results") or []
    return out


async def _language_films(client: tmdb.Client, db_path: str, code: str) -> list[dict]:
    from .app_api import _run
    got = await _run(db_path, tmdb.known, "theme_films", f"language:{code}")
    if got is None:
        data = await client.get("/discover/movie", sort_by="vote_count.desc", include_adult="false",
                                with_original_language=code, page=1)
        got = {"results": [tmdb.movie_json(r) for r in (data or {}).get("results") or [] if r.get("poster_path")]}
        await _run(db_path, tmdb.store, "theme_films", f"language:{code}", "", got)
    return got.get("results") or []


async def cards_for(db_path: str, who: int, kind: str, lang: str, steer: dict, img) -> list[dict]:
    """Up to 10 cards of this kind that were not asked yet."""
    from .app_api import _run
    done = asked(steer)
    out: list[dict] = []
    if kind in ("genre", "decade"):
        def build(db):
            db.row_factory = sqlite3.Row
            pool = taste.pool(db)
            if kind == "genre":
                names = taste.genre_names(db, lang)
                for g, name in sorted(names.items(), key=lambda x: x[1]):
                    if f"genre:{g}" in done:
                        continue
                    films = [f for f in pool if g in (f.get("genres") or [])]
                    if len(films) >= 3:
                        out.append(_card(len(out), "genre", str(g), name, t("eg", lang) + _examples(films),
                                         img(films[0]["poster"]) if films[0].get("poster") else ""))
            else:
                for d in DECADES:
                    if f"decade:{d}" in done:
                        continue
                    films = [f for f in pool if str(f.get("year") or "")[:3] == str(d)[:3]]
                    if len(films) >= 3:
                        out.append(_card(len(out), "decade", str(d), t("decade_t", lang).format(d if lang != "nl" else str(d)[2:]),
                                         t("eg", lang) + _examples(films), img(films[0]["poster"]) if films[0].get("poster") else ""))
            return out[:taste.ROUND]
        return await _run(db_path, build)
    key = await _run(db_path, tmdb.tmdb_key)
    if not key:
        return []
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=20)) as http:
            client = tmdb.Client(key, http)
            if kind == "actor":
                for p in await _people(client, db_path):
                    if f"actor:{p['id']}" in done or any(c["key"] == str(p["id"]) for c in out):
                        continue
                    out.append(_card(len(out), "actor", str(p["id"]), p["name"],
                                     t("known", lang) + ", ".join(x for x in p.get("known") or [] if x), img(p["photo"])))
                    if len(out) == taste.ROUND:
                        break
            else:
                names = LANG_NAMES.get(lang, LANG_NAMES["en"])
                for code in [lang] + LANGS if lang in ("nl", "tr") else LANGS:
                    if f"language:{code}" in done or any(c["key"] == code for c in out):
                        continue
                    films = await _language_films(client, db_path, code)
                    if len(films) >= 3:
                        out.append(_card(len(out), "language", code, t("films", lang).format(names.get(code, code)),
                                         t("eg", lang) + _examples(films), img(films[0]["poster"]) if films[0].get("poster") else ""))
                    if len(out) == taste.ROUND:
                        break
    except (aiohttp.ClientError, asyncio.TimeoutError, tmdb.KeyRefused) as exc:
        logger.info("question round: TMDB failed: %s", exc)
    return out


async def round_for(db_path: str, who: int, lang: str, img) -> tuple[dict, list[dict]] | None:
    """(the theme, the cards) when this round asks a question; None for a film round. Opening the screen again during
    a question round shows its cards not answered yet. A kind with fewer than 3 cards left is skipped for the next."""
    from . import taste_talk
    from .app_api import _run

    def state(db):
        db.row_factory = sqlite3.Row
        return len(taste.votes(db, who)), taste_talk.load(db, who)
    n, (steer, talk) = await _run(db_path, state)
    rounds = steer.get("ask_rounds") or []
    last = rounds[-1] if rounds else None
    if last and last.get("at") == n:               # this question round: what is not answered yet, else films
        cards = await cards_for(db_path, who, last["kind"], lang, steer, img)
        cards = [c for c in cards if c["key"] in last.get("keys", [])]
        return (theme(last["kind"], lang), cards) if cards else None
    first = kind_for(n, len(rounds))
    if not first:
        return None
    i = KINDS.index(first)
    for kind in KINDS[i:] + KINDS[:i]:
        cards = await cards_for(db_path, who, kind, lang, steer, img)
        if len(cards) >= 3:
            steer["ask_rounds"] = (rounds + [{"at": n, "kind": kind, "keys": [c["key"] for c in cards]}])[-50:]
            await _run(db_path, taste_talk.save, who, steer, talk)
            return theme(kind, lang), cards
    return None


def theme(kind: str, lang: str) -> dict:
    return {"kind": "ask", "ask": kind, "name": kind, "label": t(kind, lang), "photo": ""}


# ---- the answers -------------------------------------------------------------------------------------------------

def apply(steer: dict, kind: str, key: str, vote: int | None, name: str = "") -> dict:
    """The answer into the steering (vote None: taken back)."""
    s = dict(steer)
    tag = f"{kind}:{key}"
    s["asked"] = [x for x in s.get("asked") or [] if x != tag] + ([tag] if vote is not None else [])
    if kind == "actor":
        names = dict(s.get("actor_names") or {})
        who = name or names.get(key) or key
        if vote is not None:
            names[key] = who
        s["actor_names"] = names
        s["people"] = [x for x in s.get("people") or [] if x != who]
        s["avoid_people"] = [x for x in s.get("avoid_people") or [] if x != who]
        if vote is not None and vote >= 1:
            s["people"].append(who)
        elif vote == -1:
            s["avoid_people"].append(who)
        s["people"], s["avoid_people"] = s["people"][-30:], s["avoid_people"][-30:]
    elif kind == "genre":
        g = dict(s.get("genres") or {})
        asked_g = dict(s.get("asked_genres") or {})
        old = asked_g.pop(key, 0.0)
        cur = g.get(key, 0.0) - old
        if vote in (1, 2, -1):
            asked_g[key] = 0.6 * vote
            cur += 0.6 * vote
        if abs(cur) < 1e-9:
            g.pop(key, None)
        else:
            g[key] = max(-1.0, min(1.0, cur))
        s["genres"], s["asked_genres"] = g, asked_g
    elif kind == "language":
        s["languages"] = [x for x in s.get("languages") or [] if x != key]
        s["avoid_languages"] = [x for x in s.get("avoid_languages") or [] if x != key]
        if vote is not None and vote >= 1:
            s["languages"].append(key)
        elif vote == -1:
            s["avoid_languages"].append(key)
    elif kind == "decade":
        d = dict(s.get("decades") or {})
        d.pop(key, None)
        if vote in (1, 2, -1):
            d[key] = vote
        s["decades"] = d
    return s


async def app_ask_vote(request: web.Request) -> web.Response:
    """PUT /taste/ask/{kind}/{key} {"vote", "title"}; DELETE takes it back."""
    from . import taste_talk
    from .app_api import _db_path, _error, _run, _who
    kind, key = request.match_info["kind"], request.match_info["key"][:20]
    if kind not in KINDS:
        return _error("BAD_REQUEST", "Unknown question", 400)
    vote, name = None, ""
    if request.method == "PUT":
        try:
            body = await request.json()
        except (ValueError, UnicodeDecodeError):
            body = {}
        body = body if isinstance(body, dict) else {}
        vote = taste.VOTES.get(str(body.get("vote") or ""))
        if vote is None:
            return _error("BAD_REQUEST", "vote must be like, dislike or unknown", 400)
        name = " ".join(str(body.get("title") or "").split())[:80]
    who = _who(request)
    lang = taste.lang_of(request.query.get("lang") or (request.get("profile") or {}).get("lang"))

    def go(db):
        db.row_factory = sqlite3.Row
        steer, talk = taste_talk.load(db, who)
        steer = apply(steer, kind, key, vote, name)
        taste_talk.save(db, who, steer, talk)
        return {"steer": taste_talk.summary(db, taste_note.effective(db, who), lang),
                "counts": taste.counts(taste.votes(db, who))}
    return web.json_response(await _run(_db_path(request), go))


def routes(r) -> None:
    r.add_put("/taste/ask/{kind}/{key}", app_ask_vote)
    r.add_delete("/taste/ask/{kind}/{key}", app_ask_vote)
