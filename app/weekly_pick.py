"""Berrie's weekly pick: one surprising film per person per week (docs/API_DEC12_PICK_REVIEW.md).

The week runs Friday to Thursday (local time, today.local_now); its id is the ISO week of that
Friday. The film is rated highly, fits the person's taste (the Berrie picks votes, the liked films,
what they watched) but is a bit outside the usual (a genre they rarely watch, an older film, a
film in another language). Never a film they voted on, watched or got as an earlier pick. Films in
the viewer's playlist (playable) come first. A kids profile only gets films with a known age rating
within its age (as app/taste.py does).

The pick is kept in the table `weekly_picks` (one row per person and week). GET /today only reads
that row (for_today): when it is missing, the pick is made in a background thread, so Today is not
slower. The reason is a template in en/nl/tr; with Ollama configured, Berrie writes the sentence
for the person's language afterwards (in the background; the template stays when the model fails).
"""

from __future__ import annotations

import asyncio
import datetime as dt
import hashlib
import json
import logging
import sqlite3
import threading
import time

import aiohttp
from aiohttp import web

from . import taste, tmdb

logger = logging.getLogger("tvproxy.weekly_pick")

MIN_RATING = 7.0          # "high rating" (TMDB)
FAMOUS = 4000             # only the best known films of the pool (the pool has tens of thousands)
SHORTLIST = 150           # the films whose similarity with the liked ones is worked out (the Pi is slow)
LANGS = ("en", "nl", "tr")

SCHEMA = """
CREATE TABLE IF NOT EXISTS weekly_picks (
    who        INTEGER NOT NULL,
    week       TEXT NOT NULL,
    tmdb_id    INTEGER NOT NULL,
    vod_id     INTEGER,
    kind       TEXT NOT NULL DEFAULT 'taste',   -- genre | older | foreign | taste
    info       TEXT NOT NULL DEFAULT '{}',      -- title, year, rating, poster, because, genre_id, language
    model      TEXT NOT NULL DEFAULT '{}',      -- {lang: the sentence Berrie's model wrote}
    made_at    REAL NOT NULL,
    PRIMARY KEY (who, week)
);
"""

BACKGROUND = True                               # tests switch the background thread off
_BUSY: set[tuple[int, str]] = set()             # (who, week) being picked
_MODEL_TRIED: set[tuple[int, str, str]] = set()  # (who, week, lang) the model was asked for
_LOCK = threading.Lock()
_ONE_AT_A_TIME = threading.Lock()               # the background picks run one after the other (the Pi is slow)
_TRIED: dict[tuple[int, str], float] = {}       # (who, week) -> when the background last tried
RETRY_S = 6 * 3600                              # nothing to pick (no films, no key): try again after 6 hours


def ensure(db) -> None:
    db.executescript(SCHEMA)


def week_of(now: float) -> tuple[str, dt.date]:
    """("2026-W50", the Friday the week started on) for a time."""
    from .today import local_now
    d = local_now(now).date()
    friday = d - dt.timedelta(days=(d.weekday() - 4) % 7)
    y, w, _ = friday.isocalendar()
    return f"{y}-W{w:02d}", friday


# ---- the person ------------------------------------------------------------------------------------------------

def person(db, who: int) -> dict:
    """{"lang", "max_age"} of an account (who > 0) or a family profile (who < 0)."""
    lang, max_age = "", None
    try:
        if who < 0:
            r = db.execute("SELECT kind, max_age, lang FROM app_profiles WHERE id=?", (-who,)).fetchone()
            if r:
                lang = r[2] or ""
                if r[0] == "kid":
                    max_age = int(r[1] or 0)
        else:
            r = db.execute("SELECT lang FROM app_main_profile WHERE account_id=?", (who,)).fetchone()
            lang = (r[0] if r else "") or ""
    except sqlite3.OperationalError:
        pass
    return {"lang": lang if lang in LANGS else "en", "max_age": max_age}


# ---- choosing --------------------------------------------------------------------------------------------------

def _jitter(who: int, week: str, tmdb_id: int) -> float:
    """0..1, the same for a person, week and film (so two people do not get the same pick)."""
    h = hashlib.sha1(f"{who}|{week}|{tmdb_id}".encode()).digest()
    return h[0] / 255.0


def _age_ok(db, ids: list[int], max_age: int) -> set[int]:
    certs = tmdb.bulk(db, "cert")
    dets = tmdb.bulk(db, "details")
    ok = set()
    for i in ids:
        a = (certs.get((str(i), "")) or {}).get("age")
        if a is None:
            a = (dets.get((str(i), "en")) or {}).get("age")
        if a is not None and a <= max_age:
            ok.add(i)
    return ok


def earlier_picks(db, who: int) -> set[int]:
    ensure(db)
    return {r[0] for r in db.execute("SELECT tmdb_id FROM weekly_picks WHERE who=?", (who,))}


def rank(db, who: int, allowed: list[int], max_age: int | None, week: str, n: int = 5) -> list[dict]:
    """The best surprising films for this person: [{"c": pool film, "kind", "score", "vod",
    "because": {"id", "title"} or None, "genre_id"}], best first."""
    from . import films as films_mod
    from . import taste_match
    vs = taste.votes(db, who)
    watched = taste.watched_ids(db, who)
    gone = {v["id"] for v in vs} | watched | earlier_picks(db, who)
    liked_ids = [v["id"] for v in vs if v["vote"] >= 1]
    likes = taste.profile(vs)                                  # genre -> -1..1

    # what is usual for this person: the genres, the languages and the years of the films they
    # liked and watched
    usual_rows = [r for r in (films_mod.row(db, i) for i in list(dict.fromkeys(liked_ids + sorted(watched)))[:300]) if r]
    genre_count: dict[int, int] = {}
    lang_count: dict[int, int] = {}
    years: list[int] = []
    for r in usual_rows:
        for g in taste.genres_from_mask(int(r.get("genre_mask") or 0)):
            genre_count[g] = genre_count.get(g, 0) + 1
        if r.get("lang"):
            lang_count[int(r["lang"])] = lang_count.get(int(r["lang"]), 0) + 1
        if str(r.get("year") or "").isdigit():
            years.append(int(r["year"]))
    known_enough = len(usual_rows) >= 3
    usual_langs = {lg for lg, k in lang_count.items() if k >= max(1, len(usual_rows) * 0.15)}
    years.sort()
    median_year = years[len(years) // 2] if years else 0

    cands = [c for c in taste.pool(db)[:FAMOUS]
             if c["id"] not in gone and float(c.get("rating") or 0) >= MIN_RATING]
    if max_age is not None:
        ok = _age_ok(db, [c["id"] for c in cands], max_age)
        cands = [c for c in cands if c["id"] in ok]
    if not cands:
        return []
    cat = taste.catalogue(db, allowed)
    in_playlist = set(cat.values())

    def vod_of(c: dict) -> int | None:
        v = cat.get((tmdb.norm_title(c.get("title") or ""), c.get("year") or ""))
        if not v:
            ch = int((c.get("row") or {}).get("channel_id") or 0)
            v = ch if ch in in_playlist else None
        return v

    first = []
    for c in cands:
        gs = c.get("genres") or []
        if any(likes.get(g, 0) <= -0.4 for g in gs):          # a genre they refuse: never
            continue
        fit = sum(likes.get(g, 0) for g in gs) / len(gs) if gs else 0.0
        row = c.get("row") or {}
        kind, bonus, genre_id = "taste", 0.0, None
        if known_enough:
            rare = [g for g in gs if genre_count.get(g, 0) <= 1 and likes.get(g, 0) > -0.2]
            year = int(c["year"]) if str(c.get("year") or "").isdigit() else 0
            if rare:
                kind, bonus, genre_id = "genre", 0.6, rare[0]
            elif row.get("lang") and usual_langs and int(row["lang"]) not in usual_langs:
                kind, bonus = "foreign", 0.5
            elif year and median_year >= 1995 and year < 1985:
                kind, bonus = "older", 0.5
        vod = vod_of(c)
        score = fit + 0.4 * (float(c["rating"]) - MIN_RATING) + bonus + (1.5 if vod else 0.0) \
            + 0.3 * _jitter(who, week, c["id"])
        first.append({"c": c, "kind": kind, "score": score, "vod": vod, "genre_id": genre_id})
    first.sort(key=lambda x: -x["score"])
    short = first[:SHORTLIST]

    learned_ = taste_match.learned(db, vs) if vs else None
    liked_rows = {i: films_mod.row(db, i) for i in liked_ids[:60]}
    liked_titles = {v["id"]: v["title"] for v in vs if v["vote"] >= 1}
    out = []
    for x in short:
        row = x["c"].get("row") or {}
        if learned_ and row:
            if taste_match.refused(x["c"], learned_, row):
                continue
            x["score"] += 1.5 * taste_match.fit(x["c"], learned_, row)
        out.append(x)
    out.sort(key=lambda x: -x["score"])
    out = out[:n]
    for x in out:                                  # "because you liked ...": the most alike liked film
        row = x["c"].get("row") or {}
        best, best_s = None, 0.0
        if row:
            a = taste_match.attrs(row)
            for i, r in liked_rows.items():
                if r:
                    s = taste_match.similarity(a, taste_match.attrs(r))
                    if s > best_s:
                        best, best_s = i, s
        if best is None:                           # no table rows: a liked film with a shared genre
            gs = set(x["c"].get("genres") or [])
            for v in vs:
                if v["vote"] >= 1 and gs & set(v.get("genres") or []):
                    best = v["id"]
                    break
        if best is None and liked_ids:
            best = liked_ids[0]
        x["because"] = {"id": best, "title": liked_titles.get(best, "")} if best else None
    return out


def save(db, who: int, week: str, x: dict, now: float | None = None) -> None:
    ensure(db)
    c = x["c"]
    row = c.get("row") or {}
    from . import films as films_mod
    lang_code = next((k for k, v in films_mod._LANGS.items() if v == int(row.get("lang") or 0)), "")
    info = {"title": c.get("title") or "", "year": c.get("year") or "", "rating": float(c.get("rating") or 0),
            "poster": c.get("poster") or "", "overview": c.get("overview") or "",
            "because": x.get("because"), "genre_id": x.get("genre_id"), "language": lang_code}
    db.execute("INSERT OR REPLACE INTO weekly_picks (who, week, tmdb_id, vod_id, kind, info, model, made_at) "
               "VALUES (?,?,?,?,?,?,?,?)",
               (who, week, int(c["id"]), x.get("vod"), x["kind"], json.dumps(info), "{}", now or time.time()))
    db.commit()


def stored(db, who: int, week: str) -> dict | None:
    ensure(db)
    db.row_factory = sqlite3.Row
    r = db.execute("SELECT * FROM weekly_picks WHERE who=? AND week=?", (who, week)).fetchone()
    if not r:
        return None
    out = dict(r)
    out["info"] = json.loads(out["info"] or "{}")
    out["model"] = json.loads(out["model"] or "{}")
    return out


def pick_now(db, who: int, allowed: list[int], max_age: int | None, now: float) -> dict | None:
    """Make (and keep) the pick of this week for this person; the stored row, or None."""
    week, _ = week_of(now)
    best = rank(db, who, allowed, max_age, week, n=1)
    if not best:
        return None
    save(db, who, week, best[0], now)
    return stored(db, who, week)


# ---- the reason ------------------------------------------------------------------------------------------------

LANG_ADJ = {
    "en": {"fr": "French", "it": "Italian", "es": "Spanish", "de": "German", "ja": "Japanese", "ko": "Korean",
           "zh": "Chinese", "sv": "Swedish", "da": "Danish", "no": "Norwegian", "fi": "Finnish", "ru": "Russian",
           "pt": "Portuguese", "pl": "Polish", "hi": "Hindi", "ar": "Arabic", "tr": "Turkish", "nl": "Dutch",
           "en": "English"},
    "nl": {"fr": "Franse", "it": "Italiaanse", "es": "Spaanse", "de": "Duitse", "ja": "Japanse", "ko": "Koreaanse",
           "zh": "Chinese", "sv": "Zweedse", "da": "Deense", "no": "Noorse", "fi": "Finse", "ru": "Russische",
           "pt": "Portugese", "pl": "Poolse", "hi": "Indiase", "ar": "Arabische", "tr": "Turkse", "nl": "Nederlandse",
           "en": "Engelstalige"},
    "tr": {"fr": "Fransız", "it": "İtalyan", "es": "İspanyol", "de": "Alman", "ja": "Japon", "ko": "Kore",
           "zh": "Çin", "sv": "İsveç", "da": "Danimarka", "no": "Norveç", "fi": "Fin", "ru": "Rus",
           "pt": "Portekiz", "pl": "Polonya", "hi": "Hint", "ar": "Arap", "tr": "Türk", "nl": "Hollanda",
           "en": "İngilizce"},
}


def _num(x: float, lang: str) -> str:
    s = f"{x:.1f}"
    return s.replace(".", ",") if lang in ("nl", "tr") else s


def template(lang: str, kind: str, because: str, year: str, rating: float, genre: str, language: str) -> str:
    """The reason in one sentence, without the model."""
    r = _num(rating, lang)
    if lang == "nl":
        twist = {
            "genre": f"eens iets anders, uit het genre {genre.lower()} (cijfer {r})" if genre else "",
            "older": f"eens iets anders, een klassieker uit {year} (cijfer {r})" if year else "",
            "foreign": f"eens iets anders, een {LANG_ADJ['nl'][language]} film uit {year}" if language in LANG_ADJ["nl"] else
                       f"eens iets anders, een buitenlandse film uit {year}",
        }.get(kind) or f"een hoog gewaardeerde film (cijfer {r}) die je nog niet zag"
        return f"Omdat je {because} leuk vond: {twist}." if because else f"Berries verrassing voor jou: {twist}."
    if lang == "tr":
        twist = {
            "genre": f"biraz farklı, {genre} türünden bir film (puanı {r})" if genre else "",
            "older": f"biraz farklı, {year} yapımı bir klasik (puanı {r})" if year else "",
            "foreign": f"biraz farklı, {year} yapımı {LANG_ADJ['tr'][language]} bir film" if language in LANG_ADJ["tr"] else
                       f"biraz farklı, {year} yapımı yabancı bir film",
        }.get(kind) or f"henüz izlemediğin yüksek puanlı bir film (puanı {r})"
        return f"{because} filmini beğendiğin için: {twist}." if because else f"Berrie'nin sana sürprizi: {twist}."
    adj = LANG_ADJ["en"].get(language, "")
    twist = {
        "genre": f"something different, a {genre.lower()} film rated {r}" if genre else "",
        "older": f"something different, a classic from {year} rated {r}" if year else "",
        "foreign": (f"something different, a{'n' if adj[:1] in 'AEIOU' else ''} {adj} film from {year}" if adj else
                    f"something different, a film from abroad from {year}"),
    }.get(kind) or f"a highly rated film ({r}) you have not seen yet"
    return f"Because you liked {because}: {twist}." if because else f"Berrie's surprise for you: {twist}."


def reasons(db, row: dict) -> dict[str, str]:
    info = row["info"]
    out = {}
    for lg in LANGS:
        names = taste.genre_names(db, lg)
        g = names.get(int(info["genre_id"])) if info.get("genre_id") else ""
        out[lg] = row["model"].get(lg) or template(lg, row["kind"], (info.get("because") or {}).get("title") or "",
                                                  str(info.get("year") or ""), float(info.get("rating") or 0),
                                                  g or "", info.get("language") or "")
    return out


def film_json(db, row: dict, lang: str, img) -> dict:
    """The film of a stored pick, with the details TMDB gave (from the cache)."""
    tid = int(row["tmdb_id"])
    det = tmdb.known(db, "details", str(tid), lang) or {}
    en = tmdb.known(db, "details", str(tid), "en") or {}
    info = row["info"]
    poster = det.get("poster") or en.get("poster") or info.get("poster") or ""
    backdrop = det.get("backdrop") or en.get("backdrop") or ""
    trailer = det.get("trailer") or en.get("trailer") or ""
    return {
        "tmdb_id": tid, "title": det.get("title") or info.get("title") or en.get("title") or "",
        "year": info.get("year") or det.get("year") or en.get("year") or "",
        "overview": det.get("overview") or en.get("overview") or info.get("overview") or "",
        "poster": img(poster) if poster else "", "backdrop": img(backdrop) if backdrop else "",
        "rating": round(float(det.get("rating") or en.get("rating") or info.get("rating") or 0), 1),
        "runtime": int(det.get("runtime") or en.get("runtime") or 0),
        "genres": det.get("genres") or en.get("genres") or [],
        "trailer": trailer or None, "vod_id": row.get("vod_id"),
    }


def as_json(db, row: dict | None, week: str, lang: str, img) -> dict:
    if not row:
        return {"week": week, "film": None}
    rs = reasons(db, row)
    return {"week": week, "film": film_json(db, row, lang, img), "reason": rs.get(lang) or rs["en"],
            "reasons": rs, "kind": row["kind"]}


# ---- making it (TMDB details, the model) -----------------------------------------------------------------------

def _lang_name(lang: str) -> str:
    return {"en": "English", "nl": "Dutch", "tr": "Turkish"}.get(lang, "English")


async def model_sentence(db_path: str, viewer_id: int, who: int, week: str, lang: str) -> None:
    """Let Berrie's model write the reason (Ollama, when configured); the template stays when it fails."""
    from . import assistant, taste_talk
    from .app_api import _run
    if (who, week, lang) in _MODEL_TRIED:
        return
    _MODEL_TRIED.add((who, week, lang))
    if len(_MODEL_TRIED) > 2000:
        _MODEL_TRIED.clear()
    key, model = await asyncio.to_thread(assistant.get_config, db_path, viewer_id)
    if not key:
        return
    row = await _run(db_path, stored, who, week)
    if not row:
        return
    info = row["info"]
    fallback = (await _run(db_path, reasons, row))[lang]
    system = ("You are Berrie, the friendly film guide of a family TV app. Write ONE short sentence (at most 25 "
              f"words) in {_lang_name(lang)} that tells the viewer why this film is their surprise pick of the week. "
              'Answer JSON: {"sentence": "..."}. No spoilers, no quotes around film titles.')
    message = json.dumps({"film": info.get("title"), "year": info.get("year"),
                          "because_they_liked": (info.get("because") or {}).get("title") or None,
                          "different_because": row["kind"], "template": fallback}, ensure_ascii=False)
    try:
        out = await taste_talk.ask_model(key, model or assistant.DEFAULT_MODEL, system, [], message)
    except (aiohttp.ClientError, asyncio.TimeoutError, RuntimeError, ValueError) as exc:
        logger.warning("weekly pick: the model did not answer: %s", exc)
        return
    sentence = str(out.get("sentence") or "").strip().strip('"')
    if not (10 <= len(sentence) <= 240) or "\n" in sentence:
        return

    def put(db):
        r = stored(db, who, week)
        if r and r["tmdb_id"] == row["tmdb_id"]:
            r["model"][lang] = sentence
            db.execute("UPDATE weekly_picks SET model=? WHERE who=? AND week=?", (json.dumps(r["model"]), who, week))
            db.commit()
    await _run(db_path, put)


async def make(db_path: str, who: int, viewer_id: int, allowed: list[int], now: float,
               lang: str | None = None, budget: float = 8.0) -> dict | None:
    """Make this week's pick (when there is none yet) with its TMDB details; the stored row."""
    from .app_api import _run
    week, _ = week_of(now)

    def go(db):
        db.row_factory = sqlite3.Row
        have = stored(db, who, week)
        if have:
            return have, None
        p = person(db, who)
        return pick_now(db, who, allowed, p["max_age"], now), p["lang"]
    row, plang = await _run(db_path, go)
    if row:
        lg = lang or plang or "en"
        await taste.ensure_details(db_path, [int(row["tmdb_id"])], lg if lg in LANGS else "en", budget=budget)
    return row


def _background(db_path: str, who: int, viewer_id: int, allowed: list[int], now: float) -> None:
    week, _ = week_of(now)
    with _LOCK:
        if (who, week) in _BUSY or time.time() - _TRIED.get((who, week), 0) < RETRY_S:
            return
        _BUSY.add((who, week))
        _TRIED[(who, week)] = time.time()
        if len(_TRIED) > 5000:
            _TRIED.clear()

    def work():
        _ONE_AT_A_TIME.acquire()
        try:
            async def both():
                row = await make(db_path, who, viewer_id, allowed, now, budget=20)
                if row:
                    db = sqlite3.connect(db_path, timeout=10)
                    try:
                        lg = person(db, who)["lang"]
                    finally:
                        db.close()
                    await model_sentence(db_path, viewer_id, who, week, lg)
            asyncio.run(both())
        except Exception:
            logger.exception("weekly pick failed who=%s", who)
        finally:
            _ONE_AT_A_TIME.release()
            with _LOCK:
                _BUSY.discard((who, week))
    threading.Thread(target=work, name="weekly-pick", daemon=True).start()


def for_today(db, who: int | None, viewer_id: int, allowed: list[int], now: float, img, db_path: str | None = None):
    """The weekly pick for GET /today (only what is ready), or None. A missing pick is made in the
    background (the Today warm-up asks every two minutes, so it is ready soon)."""
    if who is None:
        return None
    week, _ = week_of(now)
    try:
        row = stored(db, who, week)
    except sqlite3.OperationalError:
        return None
    if row is None:
        if BACKGROUND and db_path is None:
            db_path = _db_file(db)
        if BACKGROUND and db_path:
            _background(db_path, who, viewer_id, list(allowed or []), now)
        return None
    return as_json(db, row, week, person(db, who)["lang"], img)


def _db_file(db) -> str | None:
    try:
        for _, name, path in db.execute("PRAGMA database_list"):
            if name == "main" and path:
                return path
    except sqlite3.Error:
        pass
    return None


# ---- the App API -----------------------------------------------------------------------------------------------

async def _answer(request: web.Request, skip: bool) -> web.Response:
    from .app_api import _allowed_ids, _db_path, _img_url, _public_url, _run, _who
    from .today import _clock
    who = _who(request)
    viewer = request["viewer"]
    db_path = _db_path(request)
    now = _clock()
    week, _ = week_of(now)
    q = request.query.get("lang") or (request.get("profile") or {}).get("lang")
    if skip:
        def drop(db):
            db.row_factory = sqlite3.Row
            row = stored(db, who, week)
            if row:
                taste.set_vote(db, who, int(row["tmdb_id"]), taste.VOTES["dislike"])   # "not for me"
                db.execute("DELETE FROM weekly_picks WHERE who=? AND week=?", (who, week))
                db.commit()
        await _run(db_path, drop)
    if (who, week) in _BUSY:
        return web.json_response({"week": week, "film": None, "pending": True})
    _BUSY.add((who, week))
    try:
        row = await make(db_path, who, int(viewer["id"]), _allowed_ids(viewer), now, lang=taste.lang_of(q) if q else None)
    finally:
        _BUSY.discard((who, week))
    public = await _public_url(request)

    def build(db):
        lang = taste.lang_of(q) if q else person(db, who)["lang"]
        return as_json(db, row and stored(db, who, week), week, lang, lambda u: _img_url(public, db_path, u)), lang
    out, lang = await _run(db_path, build)
    if out["film"] and BACKGROUND:
        asyncio.get_running_loop().create_task(model_sentence(db_path, int(viewer["id"]), who, week, lang))
    return web.json_response(out)


async def app_weekly_pick(request: web.Request) -> web.Response:
    """GET /weekly-pick?lang= -> {"week", "film", "reason", "reasons", "kind"} or {"week", "film": null}."""
    return await _answer(request, skip=False)


async def app_weekly_pick_skip(request: web.Request) -> web.Response:
    """POST /weekly-pick/skip?lang= : "not for me" (a dislike in Berrie picks) and a new pick for this week."""
    return await _answer(request, skip=True)


def routes(r) -> None:
    r.add_get("/weekly-pick", app_weekly_pick)
    r.add_post("/weekly-pick/skip", app_weekly_pick_skip)
