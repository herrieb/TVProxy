"""The Year in review: GET /review?year=&lang= per person (docs/API_DEC12_PICK_REVIEW.md).

Only what the database really logs is counted; a section with nothing in it is null:

- films / series: app_film_progress (one row per film or episode and person: the last play only);
- recordings: app_progress (per person) and recordings (per viewer, the household line);
- tv: tv_watch (app/watch_log.py, per viewer, since 12 Dec 2026);
- radio: radio recordings only (listening is not logged, the song history is per station);
- sport: recordings whose title is a match (today.parse_match);
- berrie: taste_votes and watch_ratings.
"""

from __future__ import annotations

import datetime as dt
import json
import sqlite3
from collections import Counter

from aiohttp import web

from . import taste, tmdb

MIN_PLAYED = 600          # a film, an episode or a recording counts from 10 minutes on (or watched)
TOP = 5

TEXT = {
    "en": {
        "films": "You watched {n} films, {h} hours in all.",
        "series": "{n} episodes of series: {h} hours.",
        "top_series": "Your series of the year: {t}.",
        "channel": "Your channel: {t} ({h} hours).",
        "busiest": "Your busiest day was {d}: {h} hours.",
        "berrie": "You told Berrie about {n} films and liked {k}.",
        "genre": "Your genre: {t}.",
        "recorded": "{n} recordings were made.",
        "sport": "{n} matches recorded.",
        "months": ["January", "February", "March", "April", "May", "June", "July", "August", "September",
                   "October", "November", "December"],
    },
    "nl": {
        "films": "Je keek {n} films, samen {h} uur.",
        "series": "{n} afleveringen van series: {h} uur.",
        "top_series": "Jouw serie van het jaar: {t}.",
        "channel": "Jouw zender: {t} ({h} uur).",
        "busiest": "Je drukste dag was {d}: {h} uur.",
        "berrie": "Je vertelde Berrie over {n} films en vond er {k} leuk.",
        "genre": "Jouw genre: {t}.",
        "recorded": "Er werden {n} opnames gemaakt.",
        "sport": "{n} wedstrijden opgenomen.",
        "months": ["januari", "februari", "maart", "april", "mei", "juni", "juli", "augustus", "september",
                   "oktober", "november", "december"],
    },
    "tr": {
        "films": "{n} film izledin, toplam {h} saat.",
        "series": "Dizilerden {n} bölüm: {h} saat.",
        "top_series": "Yılın dizin: {t}.",
        "channel": "Kanalın: {t} ({h} saat).",
        "busiest": "En yoğun günün {d}: {h} saat.",
        "berrie": "Berrie'ye {n} film hakkında fikrini söyledin, {k} tanesini beğendin.",
        "genre": "Türün: {t}.",
        "recorded": "{n} kayıt yapıldı.",
        "sport": "{n} maç kaydedildi.",
        "months": ["Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim",
                   "Kasım", "Aralık"],
    },
}


def _top(c: Counter, n: int = TOP) -> list[tuple]:
    """The n biggest, the same order every time (ties by name)."""
    return sorted(c.items(), key=lambda x: (-x[1], str(x[0])))[:n]


def _h(seconds: float) -> float:
    return round(seconds / 3600.0, 1)


def _num(x: float, lang: str) -> str:
    s = f"{x:.1f}".removesuffix(".0")
    return s.replace(".", ",") if lang in ("nl", "tr") else s


def default_year(now: float) -> int:
    from .today import local_now
    d = local_now(now).date()
    return d.year - 1 if d.month == 1 else d.year


def today_flag(now: float) -> dict | None:
    """GET /today's "review": {"year", "available": true} from 1 December to 31 January, else None."""
    from .today import local_now
    d = local_now(now).date()
    if d.month == 12:
        return {"year": d.year, "available": True}
    if d.month == 1:
        return {"year": d.year - 1, "available": True}
    return None


def _bounds(year: int) -> tuple[float, float]:
    from .today import at_local
    return at_local(dt.date(year, 1, 1), 0), at_local(dt.date(year + 1, 1, 1), 0)


def _day(ts: float) -> str:
    from .today import local_now
    return local_now(ts).date().isoformat()


def _played(position: float, duration: float, watched: int) -> float:
    """The seconds a play counts for: the whole length when watched, else how far it got."""
    if watched and duration > 0:
        return max(duration, position)
    return position


def _rows(db, sql: str, params: tuple) -> list[sqlite3.Row]:
    try:
        return db.execute(sql, params).fetchall()
    except sqlite3.OperationalError:          # a table that does not exist yet
        return []


def build(db, who: int, viewer_id: int, year: int, lang: str, img) -> dict:
    from . import recommend, today, watch_log
    db.row_factory = sqlite3.Row
    start, end = _bounds(year)
    days: Counter = Counter()                 # day -> seconds
    out: dict = {"year": year, "lang": lang}

    # ---- films and series (the app's film progress) --------------------------------------------------
    prog = _rows(db, "SELECT film_id, position_s, duration_s, watched, updated_at FROM app_film_progress "
                     "WHERE account_id=? AND updated_at>=? AND updated_at<? AND (watched=1 OR position_s>=?)",
                 (who, start, end, MIN_PLAYED))
    vods = sorted({int(r["film_id"][1:]) for r in prog if r["film_id"].startswith("p") and r["film_id"][1:].isdigit()})
    what = recommend._what(db, vods) if vods else {}
    film_n, film_s, film_top = 0, 0.0, Counter()
    show_eps, show_s, show_year = Counter(), Counter(), {}
    ep_n, ep_s = 0, 0.0
    for r in prog:
        secs = _played(r["position_s"], r["duration_s"], r["watched"])
        days[_day(r["updated_at"])] += secs
        w = what.get(int(r["film_id"][1:])) if r["film_id"][1:].isdigit() else None
        if w and w[0] == "tv":
            ep_n += 1
            ep_s += secs
            show_eps[w[1]] += 1
            show_s[w[1]] += secs
            show_year.setdefault(w[1], w[2])
        else:                                  # a provider film, or a film of the home library (no title here)
            film_n += 1
            film_s += secs
            if w:
                film_top[(w[1], w[2])] += secs

    def poster(kind: str, title: str, year_: str) -> str:
        hit = tmdb.known(db, kind, tmdb.norm_title(title), year_) or tmdb.known(db, kind, tmdb.norm_title(title))
        p = hit.get("poster") if isinstance(hit, dict) else ""
        return img(p) if p else ""
    out["films"] = {
        "count": film_n, "hours": _h(film_s),
        "top": [{"title": t, "year": y, "poster": poster("movie", t, y), "hours": _h(s)}
                for (t, y), s in _top(film_top)],
    } if film_n else None
    out["series"] = {
        "episodes": ep_n, "hours": _h(ep_s),
        "top": [{"title": t, "year": show_year.get(t, ""), "poster": poster("tv", t, show_year.get(t, "")),
                 "episodes": show_eps[t], "hours": _h(s)} for t, s in _top(show_s)],
    } if ep_n else None

    # ---- recordings (played by this person; made for this viewer) -------------------------------------
    rprog = _rows(db, "SELECT p.recording_id, p.position_s, p.duration_s, p.watched, p.updated_at, r.title, r.radio_id "
                      "FROM app_progress p LEFT JOIN recordings r ON r.id=p.recording_id "
                      "WHERE p.account_id=? AND p.updated_at>=? AND p.updated_at<? AND (p.watched=1 OR p.position_s>=?)",
                  (who, start, end, MIN_PLAYED))
    rec_s = 0.0
    watched_titles = []
    for r in rprog:
        secs = _played(r["position_s"], r["duration_s"], r["watched"])
        rec_s += secs
        days[_day(r["updated_at"])] += secs
        watched_titles.append((r["title"] or "", secs))
    made = _rows(db, "SELECT id, title, channel_id, radio_id FROM recordings WHERE viewer_id=? AND start_at>=? "
                     "AND start_at<? AND status='completed'", (viewer_id, start, end))
    tv_made = [r for r in made if not r["radio_id"]]
    rec_top = Counter(r["title"] for r in tv_made if r["title"])
    out["recordings"] = {
        "watched": len(rprog), "hours": _h(rec_s), "recorded": len(tv_made),
        "top": [{"title": t, "count": n} for t, n in _top(rec_top)],
    } if rprog or tv_made else None

    # ---- radio: only the radio recordings ------------------------------------------------------------------
    radio_made = Counter(r["radio_id"] for r in made if r["radio_id"])
    if radio_made:
        names = {r["id"]: r for r in _rows(db, "SELECT id, name, logo_url FROM radio_stations", ())}
        out["radio"] = {"recordings": sum(radio_made.values()),
                        "top_stations": [{"id": sid, "name": (names.get(sid) or {"name": ""})["name"],
                                          "logo": img(names[sid]["logo_url"]) if sid in names and names[sid]["logo_url"] else "",
                                          "recordings": n} for sid, n in _top(radio_made)]}
    else:
        out["radio"] = None

    # ---- sport: recordings of matches ------------------------------------------------------------------------
    teams: Counter = Counter()
    m_rec = 0
    for r in tv_made:
        m = today.parse_match(r["title"] or "")
        if m:
            m_rec += 1
            for k in ("home", "away"):
                if m.get(k):
                    teams[m[k]] += 1
    m_watch, m_s = 0, 0.0
    for title, secs in watched_titles:
        if title and today.parse_match(title):
            m_watch += 1
            m_s += secs
    out["sport"] = {"matches_recorded": m_rec, "matches_watched": m_watch, "hours": _h(m_s),
                    "top_teams": [t for t, _ in _top(teams, 3)]} if m_rec or m_watch else None

    # ---- live TV (the light log, per viewer) ---------------------------------------------------------------------
    y0, y1 = f"{year:04d}-01-01", f"{year + 1:04d}-01-01"
    try:
        watch_log.ensure(db)
    except sqlite3.OperationalError:
        pass
    tv = _rows(db, "SELECT day, channel_id, seconds FROM tv_watch WHERE viewer_id=? AND day>=? AND day<?",
               (viewer_id, y0, y1))
    if tv:
        per_ch: Counter = Counter()
        for r in tv:
            per_ch[r["channel_id"]] += r["seconds"]
            days[r["day"]] += r["seconds"]
        ids = [c for c, _ in _top(per_ch)]
        chans = {r["id"]: r for r in _rows(db, f"SELECT id, display_name, logo_url FROM channels WHERE id IN "
                                               f"({','.join('?' * len(ids))})", tuple(ids))}
        since = _rows(db, "SELECT MIN(day) FROM tv_watch WHERE viewer_id=?", (viewer_id,))[0][0]
        out["tv"] = {"hours": _h(sum(per_ch.values())), "since": since, "shared": True,
                     "top_channels": [{"id": c, "name": chans[c]["display_name"] if c in chans else "",
                                       "logo": img(chans[c]["logo_url"]) if c in chans and chans[c]["logo_url"] else "",
                                       "hours": _h(s)} for c, s in _top(per_ch)]}
    else:
        out["tv"] = None

    # ---- Berrie (votes and ratings) ---------------------------------------------------------------------------------
    votes = _rows(db, "SELECT vote, genres FROM taste_votes WHERE who=? AND at>=? AND at<?", (who, start, end))
    ratings = _rows(db, "SELECT COUNT(*) FROM watch_ratings WHERE who=? AND at>=? AND at<?", (who, start, end))
    n_ratings = ratings[0][0] if ratings else 0
    if votes or n_ratings:
        genre_c: Counter = Counter()
        for v in votes:
            if v["vote"] >= 1:
                try:
                    for g in json.loads(v["genres"] or "[]"):
                        genre_c[int(g)] += v["vote"]
                except (ValueError, TypeError):
                    pass
        names = taste.genre_names(db, lang)
        top = _top(genre_c, 1)
        out["berrie"] = {"votes": len(votes), "liked": sum(1 for v in votes if v["vote"] >= 1),
                         "superliked": sum(1 for v in votes if v["vote"] == 2),
                         "disliked": sum(1 for v in votes if v["vote"] == -1), "ratings": n_ratings,
                         "top_genre": names.get(top[0][0]) if top else None}
    else:
        out["berrie"] = None

    # ---- the totals --------------------------------------------------------------------------------------------------
    months = [0.0] * 12
    for d, s in days.items():
        months[int(d[5:7]) - 1] += s
    out["hours_total"] = _h(sum(days.values()))
    out["by_month"] = [_h(s) for s in months]
    if days:
        d, s = max(days.items(), key=lambda x: (x[1], x[0]))
        out["busiest_day"] = {"date": d, "hours": _h(s)}
    else:
        out["busiest_day"] = None
    out["facts"] = facts(out, lang)
    order = ["year", "lang", "hours_total", "by_month", "busiest_day", "tv", "films", "series", "recordings", "radio",
             "sport", "berrie", "facts"]
    return {k: out[k] for k in order}


def facts(r: dict, lang: str) -> list[str]:
    t = TEXT.get(lang) or TEXT["en"]
    out = []
    if r["films"]:
        out.append(t["films"].format(n=r["films"]["count"], h=_num(r["films"]["hours"], lang)))
    if r["series"]:
        out.append(t["series"].format(n=r["series"]["episodes"], h=_num(r["series"]["hours"], lang)))
        if r["series"]["top"]:
            out.append(t["top_series"].format(t=r["series"]["top"][0]["title"]))
    if r["tv"] and r["tv"]["top_channels"] and r["tv"]["top_channels"][0]["name"]:
        ch = r["tv"]["top_channels"][0]
        out.append(t["channel"].format(t=ch["name"], h=_num(ch["hours"], lang)))
    if r["busiest_day"] and r["busiest_day"]["hours"] > 0:
        d = dt.date.fromisoformat(r["busiest_day"]["date"])
        day = f"{t['months'][d.month - 1]} {d.day}" if lang == "en" else f"{d.day} {t['months'][d.month - 1]}"
        out.append(t["busiest"].format(d=day, h=_num(r["busiest_day"]["hours"], lang)))
    if r["sport"] and r["sport"]["matches_recorded"]:
        out.append(t["sport"].format(n=r["sport"]["matches_recorded"]))
    elif r["recordings"] and r["recordings"]["recorded"]:
        out.append(t["recorded"].format(n=r["recordings"]["recorded"]))
    if r["berrie"] and r["berrie"]["votes"]:
        out.append(t["berrie"].format(n=r["berrie"]["votes"], k=r["berrie"]["liked"]))
        if r["berrie"]["top_genre"]:
            out.append(t["genre"].format(t=r["berrie"]["top_genre"]))
    return out[:6]


# ---- the App API -----------------------------------------------------------------------------------------------

async def app_review(request: web.Request) -> web.Response:
    """GET /review?year=2026&lang=nl -> the year of this person (see the module docstring)."""
    from .app_api import _db_path, _error, _img_url, _int, _public_url, _run, _who
    from .today import _clock
    now = _clock()
    year = _int(request.query.get("year"), None) if request.query.get("year") else default_year(now)
    if year is None or not 2000 <= year <= 2100:
        return _error("BAD_REQUEST", "year must be a year, e.g. 2026", 400)
    lang = taste.lang_of(request.query.get("lang") or (request.get("profile") or {}).get("lang"))
    db_path = _db_path(request)
    public = await _public_url(request)
    out = await _run(db_path, build, _who(request), int(request["viewer"]["id"]), year, lang,
                     lambda u: _img_url(public, db_path, u))
    return web.json_response(out)


def routes(r) -> None:
    r.add_get("/review", app_review)
