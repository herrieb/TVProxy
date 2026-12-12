"""Today page, Series and Continue watching (docs/TODAY-SERIES.md, sections 1-3).

Endpoints (registered in app_api.make_app_api): GET /series, GET /continue, GET /today.
Everything here answers from the database and the TMDB cache (app/tmdb.py); nothing waits for
TMDB. Only the weather is fetched on a request (Open-Meteo, cached 30 min, short timeout).
"""
from __future__ import annotations

import asyncio
import datetime as dt
import hashlib
import json
import logging
import re
import sqlite3
import time
import unicodedata

import aiohttp
from aiohttp import web

from . import tmdb
from .tmdb import fold, norm_title

logger = logging.getLogger("tvproxy.today")

try:
    from zoneinfo import ZoneInfo
    TZ = ZoneInfo("Europe/Amsterdam")
except Exception:                                    # no tz database: Dutch winter time
    TZ = dt.timezone(dt.timedelta(hours=1))

_PREFIX = re.compile(r"^[A-Z]{2,3}\s*[:|]\s*")


def _clock() -> float:            # tests set the time of day here
    return time.time()


def local_now(now: float) -> dt.datetime:
    return dt.datetime.fromtimestamp(now, TZ)


def at_local(day: dt.date, hour: int, minute: int = 0) -> float:
    return dt.datetime.combine(day, dt.time(hour, minute), TZ).timestamp()


def hhmm(ts: float) -> str:
    return local_now(ts).strftime("%H:%M")


def short_channel(name: str) -> str:
    """'NL: ESPN 1 FHD' -> 'ESPN 1'."""
    from .recorder import _NOTE, _QUALITY
    t = _PREFIX.sub("", name or "")
    return re.sub(r"\s+", " ", _QUALITY.sub(" ", _NOTE.sub(" ", t))).strip() or (name or "")


def all_playlists(db) -> list[int] | None:
    """The channels in any viewer's playlist (None = everything: someone has an empty list)."""
    try:
        lists = [json.loads(r[0] or "[]") for r in db.execute("SELECT allowed_channels FROM viewers WHERE disabled=0")]
    except sqlite3.OperationalError:
        return None
    if not lists or any(not ids for ids in lists):
        return None
    return sorted({i for ids in lists for i in ids})


def _in_playlist(db, sql: str, allowed: list[int] | None) -> tuple[str, tuple]:
    """The query with the viewer's playlist. The ids go into a temporary table: json_each() over
    thousands of ids takes sixteen seconds on the Pi."""
    if allowed:
        db.execute("CREATE TEMP TABLE IF NOT EXISTS playlist(id INTEGER PRIMARY KEY)")
        db.execute("DELETE FROM playlist")
        db.executemany("INSERT OR IGNORE INTO playlist (id) VALUES (?)", [(int(i),) for i in allowed])
        return sql + " AND id IN (SELECT id FROM playlist)", ()
    return sql, ()


# =================================================================================================
# 1. Series
# =================================================================================================

# Groups of the playlist with the series we show now (only the episodes in a viewer's playlist count).
SERIES_GROUPS = {"series: netflix", "series: hbo", "series: apple tv+", "series: other"}
_EPISODE = re.compile(r"\bS(\d{1,3})\s*E(\d{1,4})\b", re.I)


def parse_episode(name: str) -> tuple[str, str, int, int] | None:
    """'Under Salt Marsh (2026) S01 E02' -> ('Under Salt Marsh', '2026', 1, 2);
    'My Life with the Walter Boys (NE) S03 E07' -> ('My Life with the Walter Boys', '', 3, 7)."""
    t = _PREFIX.sub("", (name or "").strip())
    m = _EPISODE.search(t)
    if not m:
        return None
    show = t[:m.start()]
    y = re.search(r"\(((?:19|20)\d\d)\)", show)
    year = y.group(1) if y else ""
    show = re.sub(r"\s*[(\[][^)\]]*[)\]]", " ", show)
    show = re.sub(r"\s+", " ", show).strip(" -_|.:")
    if not show:
        return None
    return show, year, int(m.group(1)), int(m.group(2))


def show_id(title: str, year: str) -> str:
    return "s" + hashlib.sha1(f"{norm_title(title)}|{year}".encode()).hexdigest()[:12]


def episode_rows(db, allowed: list[int] | None) -> list[dict]:
    sql, params = _in_playlist(db, "SELECT id, display_name, description, logo_url, upstream_path FROM channels "
                               "WHERE enabled=1 AND upstream_path LIKE '%/series/%'", allowed)
    return [dict(r) for r in db.execute(sql + " ORDER BY id", params)
            if (r["description"] or "").strip().casefold() in SERIES_GROUPS]


def group_shows(rows: list[dict]) -> dict[tuple[str, str], dict]:
    """{(normalised title, year): {"title", "year", "episodes": {(season, episode): row}}}: all episodes
    of a show across groups, once per season+episode (the first entry). An entry without a year
    joins the show with a year when there is exactly one."""
    by_title: dict[str, dict[str, dict]] = {}
    for r in rows:
        p = parse_episode(r["display_name"])
        if not p:
            continue
        title, year, s, e = p
        show = by_title.setdefault(norm_title(title), {}).setdefault(year, {"title": title, "year": year, "episodes": {}})
        show["episodes"].setdefault((s, e), r)
    out = {}
    for key, years in by_title.items():
        if "" in years and len(years) == 2:
            bare = years.pop("")
            other = next(iter(years.values()))
            for se, r in bare["episodes"].items():
                other["episodes"].setdefault(se, r)
        for year, show in years.items():
            out[(key, year)] = show
    return out


def series_shows(db) -> dict[tuple[str, str], set[int]]:
    """For the warm-up: every show in any playlist, {(title, year): {seasons}}."""
    out: dict[tuple[str, str], set[int]] = {}
    for show in group_shows(episode_rows(db, all_playlists(db))).values():
        out.setdefault((show["title"], show["year"]), set()).update(s for s, _ in show["episodes"])
    return out


def _container(path: str) -> str:
    return path.rsplit(".", 1)[-1].lower() if "." in path[-6:] else ""


def _progress_json(p: dict | None) -> dict | None:
    return None if not p else {k: p[k] for k in ("position_s", "duration_s", "watched", "updated_at")}


def us_show(tv: dict, key: tuple[str, str]) -> dict | None:
    show = tv.get(key)
    return show if show and "US" in (show.get("origin_country") or []) else None


def build_series(db, allowed: list[int], progress: dict, img) -> list[dict]:
    """GET /series items: the American shows (TMDB) in this viewer's playlist, A-Z."""
    from .app_api import _real_poster
    tv = tmdb.bulk(db, "tv")
    seasons_cache = tmdb.bulk(db, "season")
    items = []
    for key, show in group_shows(episode_rows(db, allowed or None)).items():
        info = us_show(tv, key)
        if not info:
            continue                    # not American, or TMDB has not answered yet
        seasons: dict[int, list] = {}
        for (s, e), r in sorted(show["episodes"].items()):
            names = (seasons_cache.get((str(info["id"]), str(s))) or {}).get("episodes") or {}
            seasons.setdefault(s, []).append({
                "id": f"p{r['id']}", "vod": r["id"], "season": s, "episode": e,
                "title": names.get(str(e)) or f"Episode {e}", "container": _container(r["upstream_path"]),
                "progress": _progress_json(progress.get(f"p{r['id']}")),
            })
        first = next(iter(show["episodes"].values()))
        poster = info.get("poster") or _real_poster(first.get("logo_url") or "")
        items.append({
            "id": show_id(show["title"], show["year"]), "title": info.get("name") or show["title"],
            "year": info.get("year") or show["year"], "poster": img(poster) if poster else "",
            "overview": info.get("overview") or "", "rating": info.get("rating"),
            "seasons": [{"season": s, "episodes": eps} for s, eps in sorted(seasons.items())],
        })
    items.sort(key=lambda x: (norm_title(re.sub(r"^the\s+", "", x["title"], flags=re.I)), x["year"]))
    return items


async def app_series(request: web.Request) -> web.Response:
    from .app_api import _db_path, _delta_response, _img_url, _public_url, _run, _scope, _allowed_ids, _who
    account = _who(request)
    public = await _public_url(request)
    db_path = _db_path(request)
    allowed = _allowed_ids(request["viewer"])

    def work(db):
        prog = {r["film_id"]: dict(r) for r in db.execute(
            "SELECT * FROM app_film_progress WHERE account_id=? AND film_id LIKE 'p%'", (account,))}
        items = build_series(db, allowed, prog, lambda u: _img_url(public, db_path, u))
        from . import follow
        mine = {f["show_id"]: f for f in follow.follows(db, account, allowed)}
        for it in items:
            f = mine.get(it["id"])
            it["following"] = f is not None
            it["new_episodes"] = f["new"] if f else []
        return items
    items = await _run(db_path, work)
    etag = hashlib.sha256(json.dumps(items, sort_keys=True, default=str).encode()).hexdigest()[:20]
    return _delta_response(request, _scope(request), items, {}, etag)


# =================================================================================================
# 2. Continue watching
# =================================================================================================

CONTINUE_LIMIT = 20
MIN_POSITION = 30


def _continue_item(kind, id_, title, subtitle, poster, position, duration, updated, vod=None, film_id=None,
                   recording_id=None, show=None) -> dict:
    return {"kind": kind, "id": id_, "title": title, "subtitle": subtitle, "poster": poster,
            "position_s": position, "duration_s": duration, "updated_at": updated,
            "vod": vod, "film_id": film_id, "recording_id": recording_id, "show_id": show}


def build_continue(db, viewer_id: int, account_id: int, allowed: list[int], img, home_items: dict | None) -> list[dict]:
    from .app_api import _real_poster, vod_title
    film_rows = [dict(r) for r in db.execute(
        "SELECT * FROM app_film_progress WHERE account_id=? AND (watched=1 OR position_s>?) "
        "ORDER BY updated_at DESC", (account_id, MIN_POSITION))]
    progress = {r["film_id"]: r for r in db.execute(
        "SELECT * FROM app_film_progress WHERE account_id=?", (account_id,))}
    # the series of this viewer: to name episodes and find the next one
    tv = tmdb.bulk(db, "tv")
    seasons_cache = tmdb.bulk(db, "season")
    shows = group_shows(episode_rows(db, allowed or None))
    where_ep: dict[int, tuple] = {}
    for key, show in shows.items():
        order = sorted(show["episodes"])
        for i, se in enumerate(order):
            nxt = show["episodes"][order[i + 1]] if i + 1 < len(order) else None
            where_ep[show["episodes"][se]["id"]] = (key, show, se, nxt, order[i + 1] if nxt else None)
    allowed_set = set(allowed)
    ids = [int(r["film_id"][1:]) for r in film_rows if re.fullmatch(r"p\d+", r["film_id"])]
    chans = {r["id"]: dict(r) for r in db.execute(
        "SELECT id, display_name, logo_url, upstream_path, enabled FROM channels WHERE id IN "
        "(SELECT value FROM json_each(?))", (json.dumps(ids),))}

    def episode_item(row: dict, ch_id: int, key, show, se, position, duration, updated):
        info = tv.get(key) or {}
        names = (seasons_cache.get((str(info.get("id")), str(se[0]))) or {}).get("episodes") or {}
        name = names.get(str(se[1])) or ""
        sub = f"S{se[0]:02d} E{se[1]:02d}" + (f" · {name}" if name else "")
        poster = info.get("poster") or _real_poster(row.get("logo_url") or "")
        return _continue_item("episode", f"p{ch_id}", info.get("name") or show["title"], sub,
                              img(poster) if poster else "", position, duration, updated, vod=ch_id,
                              show=show_id(show["title"], show["year"]))

    items: list[dict] = []
    seen_shows: set[str] = set()
    for r in film_rows:
        fid = r["film_id"]
        if re.fullmatch(r"p\d+", fid):
            cid = int(fid[1:])
            ch = chans.get(cid)
            if not ch or not ch["enabled"] or (allowed_set and cid not in allowed_set):
                continue
            if "/series/" in ch["upstream_path"]:
                hit = where_ep.get(cid)
                if not hit:
                    continue
                key, show, se, nxt, nxt_se = hit
                sid = show_id(show["title"], show["year"])
                if sid in seen_shows:
                    continue
                if r["watched"]:
                    own = progress.get(f"p{nxt['id']}") if nxt else None
                    if not nxt or (own and (own["watched"] or own["position_s"] > MIN_POSITION)):
                        continue                         # nothing next, or the next one has its own entry
                    item = episode_item(nxt, nxt["id"], key, show, nxt_se, 0, 0, r["updated_at"])
                else:
                    item = episode_item(ch, cid, key, show, se, r["position_s"], r["duration_s"], r["updated_at"])
                seen_shows.add(sid)
                items.append(item)
            elif "/movie/" in ch["upstream_path"] and not r["watched"]:
                title, year = vod_title(ch["display_name"])
                poster = _real_poster(ch.get("logo_url") or "")
                items.append(_continue_item("provider", fid, title, year, img(poster) if poster else "",
                                            r["position_s"], r["duration_s"], r["updated_at"], vod=cid))
        elif re.fullmatch(r"[0-9a-f]{12}", fid) and not r["watched"]:
            it = (home_items or {}).get(fid)
            if not it:
                continue                                     # gone, or the home server is not known now
            items.append(_continue_item("film", fid, it.get("title", ""), str(it.get("year") or ""),
                                        it.get("poster", ""), r["position_s"], r["duration_s"], r["updated_at"],
                                        film_id=fid))
    # recordings
    try:
        recs = [dict(r) for r in db.execute(
            "SELECT p.recording_id, p.position_s, p.duration_s, p.updated_at, r.title, r.end_at, r.start_at, "
            "c.display_name AS channel FROM app_progress p JOIN recordings r ON r.id=p.recording_id "
            "LEFT JOIN channels c ON c.id=r.channel_id WHERE p.account_id=? AND p.watched=0 AND p.position_s>? "
            "AND r.viewer_id=? AND r.status='completed'", (account_id, MIN_POSITION, viewer_id))]
    except sqlite3.OperationalError:
        recs = []
    for r in recs:
        sub = " · ".join(x for x in (short_channel(r.get("channel") or ""),
                                     local_now(r["start_at"]).strftime("%d-%m %H:%M")) if x)
        items.append(_continue_item("recording", f"r{r['recording_id']}", r["title"] or "", sub, "",
                                    r["position_s"], r["duration_s"] or (r["end_at"] - r["start_at"]),
                                    r["updated_at"], recording_id=r["recording_id"]))
    items.sort(key=lambda x: -x["updated_at"])
    return items[:CONTINUE_LIMIT]


async def _home_films() -> dict | None:
    """The home server's films by id, from home_media's cache (or one quick try)."""
    from . import home_media
    if not home_media.configured():
        return None
    hit = home_media._CACHE.get("library")
    data = hit[1] if hit else None
    if data is None:
        try:
            data = await asyncio.wait_for(home_media.library(), timeout=3)
        except (home_media.HomeUnreachable, asyncio.TimeoutError, Exception):
            return None
    bases = home_media.api_bases()
    out = {}
    for it in data.get("items", []):
        poster = f"{bases[0]}/{it['poster']}" if it.get("poster") and bases else ""
        out[it.get("id")] = {"title": it.get("title", ""), "year": it.get("year", ""), "poster": poster}
    return out


async def app_continue(request: web.Request) -> web.Response:
    from .app_api import _db_path, _img_url, _public_url, _run, _allowed_ids, _who
    public = await _public_url(request)
    db_path = _db_path(request)
    home = await _home_films()
    items = await _run(db_path, build_continue, request["viewer"]["id"], _who(request),
                       _allowed_ids(request["viewer"]), lambda u: _img_url(public, db_path, u), home)
    return web.json_response({"items": items})


# =================================================================================================
# 3. Today: matches
# =================================================================================================

# Teams of the Eredivisie 2026-27 and the Süper Lig 2026-27, with the spellings seen in guides.
# !! CHECK EVERY SEASON (promotion/relegation): this list was made in December 2026 from the
# 2025-26 line-ups plus the clubs promoted for 2026-27 as far as known (Erzurumspor is confirmed
# by the guide: 'SUPER LIG (26-27) ... FENERBAHCE - ERZURUMSPOR'). Accents and case do not matter
# (fold()), so 'Fenerbahçe' covers 'FENERBAHCE' too; only other words/abbreviations need a variant.
EREDIVISIE = {
    "Ajax": ["Ajax", "AFC Ajax", "Ajax Amsterdam"],
    "PSV": ["PSV", "PSV Eindhoven"],
    "Feyenoord": ["Feyenoord", "Feyenoord Rotterdam"],
    "AZ": ["AZ", "AZ Alkmaar"],
    "FC Twente": ["Twente", "FC Twente"],
    "FC Utrecht": ["Utrecht", "FC Utrecht"],
    "NEC": ["NEC", "N.E.C.", "NEC Nijmegen"],
    "Go Ahead Eagles": ["Go Ahead Eagles", "GA Eagles", "Go Ahead", "G.A. Eagles"],
    "sc Heerenveen": ["Heerenveen", "sc Heerenveen", "SC Heerenveen"],
    "FC Groningen": ["Groningen", "FC Groningen"],
    "Sparta Rotterdam": ["Sparta Rotterdam", "Sparta"],          # not 'Sparta Praag' (see _NOT_FOLLOWED)
    "Fortuna Sittard": ["Fortuna Sittard"],
    "PEC Zwolle": ["PEC Zwolle", "PEC", "Zwolle"],
    "Heracles Almelo": ["Heracles", "Heracles Almelo"],
    "NAC Breda": ["NAC", "NAC Breda"],
    "Excelsior": ["Excelsior", "Excelsior Rotterdam", "sbv Excelsior"],
    "Telstar": ["Telstar", "SC Telstar"],
    "FC Volendam": ["Volendam", "FC Volendam"],
    # probably promoted for 2026-27 (check!)
    "ADO Den Haag": ["ADO Den Haag", "ADO"],
    "SC Cambuur": ["Cambuur", "SC Cambuur"],
    "Willem II": ["Willem II", "Willem 2"],
}
SUPER_LIG = {
    "Galatasaray": ["Galatasaray", "Galatasaray SK", "GS"],
    "Fenerbahçe": ["Fenerbahçe", "Fenerbahce SK", "FB"],
    "Beşiktaş": ["Beşiktaş", "Besiktas JK", "BJK"],
    "Trabzonspor": ["Trabzonspor", "TS"],
    "Başakşehir": ["Başakşehir", "Istanbul Başakşehir", "İstanbul Başakşehir", "RAMS Başakşehir", "Basaksehir FK"],
    "Samsunspor": ["Samsunspor", "Reeder Samsunspor"],
    "Göztepe": ["Göztepe"],
    "Eyüpspor": ["Eyüpspor", "Ikas Eyüpspor"],
    "Kasımpaşa": ["Kasımpaşa", "Kasimpasa"],
    "Konyaspor": ["Konyaspor", "Tümosan Konyaspor"],
    "Alanyaspor": ["Alanyaspor", "Corendon Alanyaspor"],
    "Antalyaspor": ["Antalyaspor", "Hesap.com Antalyaspor"],
    "Kayserispor": ["Kayserispor", "Zecorner Kayserispor"],
    "Gaziantep FK": ["Gaziantep FK", "Gaziantep", "Gazişehir", "Gaziantep F.K."],
    "Kocaelispor": ["Kocaelispor"],
    "Gençlerbirliği": ["Gençlerbirliği", "Genclerbirligi"],
    "Fatih Karagümrük": ["Fatih Karagümrük", "Karagümrük"],
    "Çaykur Rizespor": ["Çaykur Rizespor", "Rizespor"],
    # promoted for 2026-27 (Erzurumspor seen in the guide; the rest: check!)
    "Erzurumspor": ["Erzurumspor", "Erzurumspor FK", "Erzurum BB"],
    "Amedspor": ["Amedspor", "Amed SK", "Amed SF", "Amed S.F.", "Amed Sportif"],
    "Pendikspor": ["Pendikspor"],
    "Bodrum FK": ["Bodrum FK", "Bodrumspor", "Sipay Bodrum"],
    "Sivasspor": ["Sivasspor"],
}
# the biggest clubs: a match between two of these is the "Tip of the day"
TOP_TEAMS = {"Ajax", "PSV", "Feyenoord", "AZ", "FC Twente", "Fenerbahçe", "Galatasaray", "Beşiktaş", "Trabzonspor"}

# very short abbreviations only count in capitals in the original title ('GS', 'FB', 'TS', 'ADO', 'AZ', 'PEC')
_CAPS_ONLY = {"gs", "fb", "ts", "bjk", "ado", "az", "pec", "nec", "nac", "psv"}

# a spelling that is another club when these words follow ('Sparta Praag')
_NOT_FOLLOWED = {"sparta": r"(?!\s+(?:praag|praha|prague|prag)(?!\w))"}

# the Eerste Divisie (the Dutch second league: the KNVB-beker) and the European top leagues,
# with the spellings seen in the guides (the teams come from the EPGShare files).
EERSTE_DIVISIE = {
    "Jong Ajax": ["Jong Ajax"],
    "Jong AZ": ["Jong AZ"],
    "Jong PSV": ["Jong PSV"],
    "Jong Utrecht": ["Jong Utrecht"],
    "Jong Heerenveen": ["Jong Heerenveen"],
    "Jong FC Twente": ["Jong Twente", "Jong FC Twente"],
    "Jong Groningen": ["Jong Groningen"],
    "Jong Sparta Rotterdam": ["Jong Sparta"],
    "Jong NEC": ["Jong NEC"],
    "De Treffers": ["De Treffers"],
    "Vitesse": ["Vitesse"],
    "MVV Maastricht": ["MVV", "MVV Maastricht"],
    "Helmond Sport": ["Helmond Sport"],
    "TOP Oss": ["TOP Oss"],
    "FC Eindhoven": ["FC Eindhoven", "Eindhoven"],
    "VVV-Venlo": ["VVV", "VVV-Venlo"],
    "De Graafschap": ["De Graafschap", "SC De Graafschap"],
    "FC Den Bosch": ["FC Den Bosch", "Den Bosch"],
    "SC Emmen": ["FC Emmen", "Emmen", "SC Emmen"],
    "Roda JC": ["Roda JC", "Roda"],
    "FC Volendam": ["Volendam", "FC Volendam", "RKAV Volendam"],
    "Almere City": ["Almere City", "Almere"],
    "NAC Breda": ["NAC Breda", "NAC"],
    "SC Cambuur": ["Cambuur", "SC Cambuur"],
    "Willem II": ["Willem II", "Willem 2"],
    "ADO Den Haag": ["ADO Den Haag", "ADO"],
    "SBV Excelsior": ["Excelsior", "Excelsior Rotterdam", "sbv Excelsior"],
    "Telstar": ["Telstar", "SC Telstar"],
    "FC Dordrecht": ["FC Dordrecht", "Dordrecht"],
    "Quick Boys": ["Quick Boys"],
}
PREMIER_LEAGUE = {
    "Arsenal": ["Arsenal"],
    "Aston Villa": ["Aston Villa"],
    "Bournemouth": ["Bournemouth"],
    "Brentford": ["Brentford"],
    "Brighton": ["Brighton", "Brighton & Hove Albion"],
    "Chelsea": ["Chelsea"],
    "Coventry City": ["Coventry", "Coventry City"],
    "Crystal Palace": ["Crystal Palace", "C. Palace", "C.Palace"],
    "Everton": ["Everton"],
    "Fulham": ["Fulham"],
    "Hull City": ["Hull City"],
    "Ipswich Town": ["Ipswich", "Ipswich Town"],
    "Leeds United": ["Leeds", "Leeds United"],
    "Liverpool": ["Liverpool"],
    "Manchester City": ["Man City", "Manchester City"],
    "Manchester United": ["Man Utd", "Manchester United", "Man United"],
    "Newcastle United": ["Newcastle", "Newcastle United"],
    "Nottingham Forest": ["Nott'm Forest", "Nottingham Forest"],
    "Sunderland": ["Sunderland"],
    "Tottenham Hotspur": ["Tottenham", "Tottenham Hotspur"],
    "West Ham United": ["West Ham", "West Ham United"],
    "Wolverhampton Wanderers": ["Wolves", "Wolverhampton", "Wolverhampton Wanderers"],
}
LA_LIGA = {
    "Atlético Madrid": ["Atlético Madrid", "Atletico Madrid"],
    "Athletic Club": ["Athletic Club", "Athletic Bilbao"],
    "Barcelona": ["FC Barcelona", "Barcelona"],
    "Celta de Vigo": ["Celta de Vigo"],
    "Elche": ["Elche"],
    "Getafe": ["Getafe", "Getafe CF"],
    "Levante": ["Levante"],
    "Málaga": ["Málaga CF", "Málaga", "Malaga CF", "Malaga"],
    "Osasuna": ["Osasuna"],
    "Rayo Vallecano": ["Rayo Vallecano"],
    "Real Betis": ["Real Betis"],
    "Real Madrid": ["Real Madrid"],
    "Real Sociedad": ["Real Sociedad"],
    "Sevilla": ["Sevilla"],
    "Valencia": ["Valencia", "Valencia CF"],
    "Villarreal": ["Villarreal", "Villarreal CF"],
}
SERIE_A = {
    "Atalanta": ["Atalanta"],
    "Bologna": ["Bologna"],
    "Como": ["Como"],
    "Cremonese": ["Cremonese"],
    "Fiorentina": ["Fiorentina"],
    "Frosinone": ["Frosinone", "Frosinone Calcio"],
    "Genoa": ["Genoa"],
    "Inter": ["Inter", "Internazionale"],
    "Juventus": ["Juventus"],
    "Lazio": ["Lazio"],
    "Lecce": ["Lecce", "US Lecce"],
    "AC Milan": ["AC Milan", "Milan"],
    "Monza": ["Monza"],
    "Napoli": ["Napoli"],
    "Parma": ["Parma", "Parma Calcio"],
    "Roma": ["AS Roma", "Roma"],
    "Sassuolo": ["Sassuolo"],
    "Torino": ["Torino"],
    "Udinese": ["Udinese"],
    "Venezia": ["Venezia", "Venezia FC"],
}
BUNDESLIGA = {
    "Bayern München": ["Bayern München", "Bayern Munchen", "Bayern"],
    "Bayer Leverkusen": ["Bayer Leverkusen", "Leverkusen"],
    "Borussia Dortmund": ["Borussia Dortmund", "Dortmund"],
    "Borussia Mönchengladbach": ["Borussia Mönchengladbach", "Gladbach"],
    "Eintracht Frankfurt": ["Eintracht Frankfurt", "Frankfurt"],
    "RB Leipzig": ["RB Leipzig", "Leipzig"],
    "Hertha BSC": ["Hertha BSC", "Herta BSC", "Hertha"],
    "SV Elversberg": ["SV Elversberg", "Elversberg"],
    "SC Paderborn": ["SC Paderborn", "Paderborn"],
    "VfB Stuttgart": ["Stuttgart", "VfB Stuttgart"],
    "Werder Bremen": ["Werder Bremen", "Werder"],
}
LIGUE_1 = {
    "Angers": ["Angers", "Angers SCO"],
    "Auxerre": ["Auxerre"],
    "Brest": ["Brest"],
    "Le Havre": ["Le Havre"],
    "Le Mans": ["Le Mans"],
    "Lens": ["Lens", "RC Lens"],
    "Lille": ["Lille"],
    "Lorient": ["Lorient"],
    "Lyon": ["Lyon"],
    "Marseille": ["Marseille", "Olympique de Marseille"],
    "Monaco": ["Monaco", "AS Monaco"],
    "Montpellier": ["Montpellier"],
    "Nantes": ["Nantes"],
    "Nice": ["Nice", "OGC Nice"],
    "Paris FC": ["Paris FC"],
    "Paris Saint-Germain": ["PSG", "Paris Saint-Germain"],
    "Rennes": ["Rennes"],
    "Strasbourg": ["Strasbourg"],
    "Toulouse": ["Toulouse"],
    "Troyes": ["Troyes"],
}
LEAGUE = {**{k: "Eredivisie" for k in EREDIVISIE}, **{k: "Süper Lig" for k in SUPER_LIG},
          **{k: "Keuken Kampioen Divisie" for k in EERSTE_DIVISIE},
          **{k: "Premier League" for k in PREMIER_LEAGUE}, **{k: "La Liga" for k in LA_LIGA},
          **{k: "Serie A" for k in SERIE_A}, **{k: "Bundesliga" for k in BUNDESLIGA},
          **{k: "Ligue 1" for k in LIGUE_1}}

# the competitions of the matches, with the order they are shown in (the leagues first, then the cups)
COMPETITIONS = [
    ("eredivisie", "Eredivisie", 10),
    ("keuken kampioen divisie", "Keuken Kampioen Divisie", 20),
    ("super lig", "Süper Lig", 30),
    ("knvb beker", "KNVB Beker", 40),
    ("turkiye kupasi", "Türkiye Kupası", 50),
    ("super kupa", "Süper Kupa", 60),
    ("johan cruijff schaal", "Johan Cruijff Schaal", 70),
    ("champions league", "Champions League", 80),
    ("europa league", "Europa League", 90),
    ("conference league", "Conference League", 100),
    ("premier league", "Premier League", 110),
    ("la liga", "La Liga", 120),
    ("serie a", "Serie A", 130),
    ("bundesliga", "Bundesliga", 140),
    ("ligue 1", "Ligue 1", 150),
    ("dfb pokal", "DFB-Pokal", 160),
    ("coppa italia", "Coppa Italia", 170),
    ("liga portugal", "Liga Portugal", 180),
    ("nations league", "Nations League", 190),
]
COMPETITION_NAMES = {i: n for i, n, _ in COMPETITIONS}
COMPETITION_NAMES.update({"national teams": "National teams", "football": "Football", "f1": "F1"})
COMPETITION_ORDER = {i: o for i, _, o in COMPETITIONS}
COMPETITION_ORDER.update({"national teams": 205, "football": 210, "f1": 200})
# what is shown until the person picks something else: the Turkish and Dutch competitions
# and the three European ones (the big European leagues are a choice)
DEFAULT_LEAGUES = ["super lig", "turkiye kupasi", "super kupa", "eredivisie", "knvb beker",
                   "johan cruijff schaal", "champions league", "europa league", "conference league"]
# the competitions that are always there: the matches we could not put in a competition,
# the matches of the Dutch and Turkish national teams and the F1
ALWAYS_SHOWN = {"football", "national teams", "f1"}

# the national teams (their matches and highlights are wanted separately)
NATIONAL = {
    "Nederland": ["Nederland", "Oranje", "Nederlandse", "Oranjelionen"],
    "Türkiye": ["Türkiye", "Turkiye", "Milli Takım", "Milli Takim", "Milli Takımı", "Ay Yıldızlılar", "Ay Yıldızlı"],
}
_NAT_PATTERNS = sorted(((re.compile(r"(?<!\w)" + re.escape(fold(n)) + r"(?!\w)"), fold(n), canon)
                         for canon, names in NATIONAL.items() for n in names), key=lambda x: -len(x[1]))
# the national teams as teams of a match: 'Nederland - Slovenië'
NATIONAL_TEAM_NAMES = {
    "Nederland": ["Nederland", "Oranje"],
    "Türkiye": ["Türkiye", "Turkiye", "Milli Takım", "Milli Takim", "Ay Yıldızlılar"],
}



def _team_patterns():
    pats = []
    for canon, names in [*EREDIVISIE.items(), *SUPER_LIG.items(), *EERSTE_DIVISIE.items(),
                         *PREMIER_LEAGUE.items(), *LA_LIGA.items(), *SERIE_A.items(),
                         *BUNDESLIGA.items(), *LIGUE_1.items(), *NATIONAL_TEAM_NAMES.items()]:
        for n in names:
            pats.append((fold(n), canon))
    pats.sort(key=lambda x: -len(x[0]))         # longest first: 'Sparta Rotterdam' before 'Sparta'
    return [(re.compile(r"(?<!\w)" + re.escape(f) + r"(?!\w)" + _NOT_FOLLOWED.get(f, "")), f, canon)
            for f, canon in pats]



def _fold_char(ch: str) -> str:
    if ch in "ıİ":
        return "i"
    d = "".join(c for c in unicodedata.normalize("NFKD", ch) if not unicodedata.combining(c)).casefold()
    return d[:1] or ch


def fold_same_length(text: str) -> str:
    """fold() character by character, so positions stay those of the original text."""
    return "".join(_fold_char(ch) for ch in text)


_TEAMS = _team_patterns()
# one regex for all the club names: the Pi parses thousands of guide titles and
# two hundred separate patterns per title take ten seconds
_TEAM_CANON: dict[str, str] = {}
for _canon, _names in [*EREDIVISIE.items(), *SUPER_LIG.items(), *EERSTE_DIVISIE.items(),
                       *PREMIER_LEAGUE.items(), *LA_LIGA.items(), *SERIE_A.items(),
                       *BUNDESLIGA.items(), *LIGUE_1.items(), *NATIONAL_TEAM_NAMES.items()]:
    for _n in _names:
        _TEAM_CANON.setdefault(fold(_n), _canon)
_TEAM_ALTS = sorted(_TEAM_CANON, key=len, reverse=True)      # the longest name first
_TEAM_RE = re.compile(r"(?<!\w)(?:" + "|".join(re.escape(w) + _NOT_FOLLOWED.get(w, "") for w in _TEAM_ALTS) + r")(?!\w)")
# the guide titles we already read (the Pi parses thousands of them again and again)
_PARSE_CACHE: dict[str, tuple] = {}

_SEP = re.compile(r"\s+(?:-|–|—|vs\.?|v\.?)\s+", re.I)
_EXCLUDE = re.compile(
    r"(?<!\w)(samenvatting|samenvattingen|highlights?|bant|tekrar|ozet|herhaling|magazine|voorbeschouwing|"
    r"nabeschouwing|replay|basketbol|basketball|basket|bsl|euroleague|eurocup|voleybol|volleyball|volleybal|"
    r"basketbal|hentbol|handbal|handball|futsal|kadin|kadinlar|vrouwen|women|u\d\d|o\d\d|jong|efootball|esports|"
    r"aftellen)(?!\w)"
    r"|\(h\)")
# the sports that are not football (the highlights of the national teams are football)
_OTHER_SPORT = re.compile(
    r"(?<!\w)(basketbol|basketball|basket|bsl|euroleague|eurocup|voleybol|volleyball|volleybal|basketbal|"
    r"hentbol|handbal|handball|futsal|hockey|tennis|badminton|korfbal|rugby|curling|schaatsen)(?!\w)")
_STUDIO = re.compile(r"(?<!\w)studio(?!\w)")
# the competition in the title: the guide names it ('Voetbal: KNVB-beker ...',
# 'LaLiga: ...', 'Galatasaray - Aston Villa , Uefa Şampiyonlar Ligi Grup Maçları').
# The Turkish guide does not name it, so there the channel says which competition it is.
_COMPETITIONS = [
    ("champions league", "Champions League"), ("sampiyonlar ligi", "Champions League"),
    ("europa league", "Europa League"), ("avrupa ligi", "Europa League"),
    ("conference league", "Conference League"), ("konferans ligi", "Conference League"),
    ("nations league", "Nations League"),
    ("knvb beker", "KNVB Beker"), ("knvb-beker", "KNVB Beker"), ("johan cruijff schaal", "Johan Cruijff Schaal"),
    ("turkiye kupa", "Türkiye Kupası"), ("turkiye'nin kupasi", "Türkiye Kupası"), ("ziraat", "Türkiye Kupası"),
    ("super kupa", "Süper Kupa"), ("super lig", "Süper Lig"), ("superlig", "Süper Lig"),
    ("keuken kampioen", "Keuken Kampioen Divisie"), ("eredivisie", "Eredivisie"),
    ("premier league", "Premier League"), ("la liga", "La Liga"), ("laliga", "La Liga"),
    ("serie a", "Serie A"), ("bundesliga", "Bundesliga"),
    ("dfb-pokal", "DFB-Pokal"), ("dfb pokal", "DFB-Pokal"),
    ("coppa italia", "Coppa Italia"), ("italya kupasi", "Coppa Italia"),
    ("liga portugal", "Liga Portugal"),
]
# the channel that carries a competition without naming it in the title
CHANNEL_COMPETITIONS = [
    (r"(?<!\w)a spor(?!\w)", "Türkiye Kupası"),
    (r"bein sports? 1(?!\d)", "Süper Lig"),
    (r"bein sports? 2(?!\d)", "Süper Lig"),
    (r"bein sports? 3(?!\d)", "Premier League"),
    (r"bein sports? 4(?!\d)", "Ligue 1"),
    (r"bein sports(?!\s*\d)", "Süper Lig"),
    (r"tabiispor", "Champions League"),
]
_F1 = re.compile(r"(?<!\w)(formule 1|formula 1|formula one|f1)(?!\w)")
# the sessions we show: the race, the practices, the sprint and the qualifying
_F1_SESSION = re.compile(r"(?<!\w)(race|racing|kwalific\w*|qualifying|qualification|sprint|grand prix|gp|"
                         r"grote prijs|training|practice|practices)(?!\w)")
_F1_NOT = re.compile(r"(?<!\w)(academy|f2|f3|kids|insights|preview)(?!\w)")
MIN_MATCH = 45 * 60
HISTORY_DAYS = 21          # the guide history we keep to tell a live match from a rerun
_NAT_HIGHLIGHT = re.compile(r"(?<!\w)(samenvatting|samenvattingen|highlights?|hoogtepunten)(?!\w)", re.I)
# the order of the matches: the leagues first, then the cups, then the international ones
COMPETITIONS_ORDER = ["Eredivisie", "Süper Lig", "Keuken Kampioen Divisie", "KNVB Beker", "Türkiye Kupası",
                       "Süper Kupa", "Johan Cruijff Schaal", "Champions League", "Europa League",
                       "Conference League", "Nations League", "F1", "Football"]



LEAGUES_SCHEMA = """
CREATE TABLE IF NOT EXISTS app_leagues (
    who     INTEGER PRIMARY KEY,
    leagues TEXT NOT NULL DEFAULT '[]',
    at      REAL NOT NULL
);
"""


def ensure_leagues(db) -> None:
    db.executescript(LEAGUES_SCHEMA)


def leagues_of(db, who: int) -> list[str]:
    """The competitions this person wants to see (the default until they pick something)."""
    try:
        ensure_leagues(db)
        r = db.execute("SELECT leagues FROM app_leagues WHERE who=?", (who,)).fetchone()
    except sqlite3.OperationalError:
        r = None
    if not r:
        return list(DEFAULT_LEAGUES)
    try:
        got = [str(x) for x in (json.loads(r[0] or "[]") or [])]
    except ValueError:
        got = []
    return [g for g in got if g in COMPETITION_NAMES] or list(DEFAULT_LEAGUES)


def save_leagues(db, who: int, leagues: list[str]) -> list[str]:
    """The competitions this person wants to see."""
    ensure_leagues(db)
    got = [str(x) for x in leagues or [] if str(x) in COMPETITION_NAMES]
    if not got:
        got = list(DEFAULT_LEAGUES)
    db.execute("INSERT OR REPLACE INTO app_leagues (who, leagues, at) VALUES (?,?,?)",
               (who, json.dumps(got), time.time()))
    db.commit()
    _MATCHES_CACHE.clear()          # the matches of the other competitions go at once
    return got


def leagues_json(db, who: int) -> dict:
    """What the apps need: the competitions there are and the ones this person picked."""
    return {"selected": leagues_of(db, who),
            "all": [{"id": i, "name": n} for i, n, _ in sorted(COMPETITIONS, key=lambda x: x[2])]}


def competition_id(name: str) -> str:
    """The id of a competition: 'Eredivisie' -> 'eredivisie'."""
    f = fold(name or "")
    for i, n, _ in COMPETITIONS:
        if fold(n) == f:
            return i
    if f in ("national teams", "football", "f1"):
        return f
    return re.sub(r"[^a-z0-9]+", "-", (name or "").casefold()).strip("-")


def competition_rank(cid: str) -> int:
    """The order of the competitions: the leagues first, then the cups."""
    return COMPETITION_ORDER.get(cid, 500)


def competition_name(cid: str) -> str:
    return COMPETITION_NAMES.get(cid, cid)


def national_team(text: str) -> str | None:
    """The national team in this text: 'Nederland' or 'Türkiye'."""
    f = fold(text or "")
    for pat, _, canon in _NAT_PATTERNS:
        if pat.search(f):
            return canon
    return None


def parse_national_highlight(title: str) -> dict | None:
    """A highlight of a match of the Dutch or Turkish national team: {'home', 'away', 'national'}."""
    t = re.sub(r"\s+", " ", title or "").strip()
    if not t:
        return None
    nat = national_team(t)
    if not nat or not _NAT_HIGHLIGHT.search(fold(t)):
        return None
    parts = _SEP.split(t)
    other = ""
    for i, part in enumerate(parts):
        if national_team(part) != nat:
            continue
        for j in (i + 1, i - 1):                       # the other side of the match
            if 0 <= j < len(parts):
                cand = _side_text(parts[j], left=(j < i))
                if _plausible_team(cand):
                    other = cand
                    break
        if not other:                                  # the other side is in the same part
            rest = re.sub(r"(?<!\w)" + re.escape(fold(nat)) + r"(?!\w)", " ", fold(part))
            rest = re.split(r"[:|]", rest)[-1].strip(" -–.,")
            if _plausible_team(rest) and len(rest) > 3:
                other = rest
        break
    if not other:
        return None
    if other == nat:
        return None
    return {"home": nat, "away": other, "national": nat}


def excluded(title: str) -> bool:
    f = fold(title)
    if _EXCLUDE.search(f):
        return True
    return bool(_STUDIO.search(f)) and "live" not in f


def find_teams(part: str, last: bool) -> tuple[str, int, int] | None:
    """A known team in one side of the title: (canonical name, start, end in the folded text);
    the one nearest the separator (last=True: the last one)."""
    f = fold_same_length(part)
    hits = []
    for m in _TEAM_RE.finditer(f):
        word = m.group(0)
        canon = _TEAM_CANON.get(word)
        if canon is None:
            continue
        if word in _CAPS_ONLY and part[m.start():m.end()] != part[m.start():m.end()].upper():
            continue
        hits.append((canon, m.start(), m.end()))
    if not hits:
        return None
    return max(hits, key=lambda h: h[1]) if last else min(hits, key=lambda h: h[1])


def _side_text(text: str, left: bool) -> str:
    """The unknown team: the end of the left side ('Champions League: Galatasaray' -> ...) or the
    beginning of the right side ('Aston Villa (UEFA)' -> 'Aston Villa')."""
    if left:
        text = re.split(r"[:|]", text)[-1]
    else:
        text = re.split(r"[(\[|,:/]", text)[0]
    text = re.sub(r"\s+", " ", text).strip(" -–.")
    if text.isupper():
        text = text.title()
    return text


def _plausible_team(name: str) -> bool:
    """A team name we did not know: 'Serik Spor' yes, 'Scarlatti, Albéniz' or 'D Day' no."""
    if not name or len(name) > 30 or len(name.split()) > 4 or not re.search(r"[A-Za-zÀ-ÿ]", name):
        return False
    if re.search(r"\b(19|20)\d{2}\b", name) or "," in name or ":" in name:
        return False
    if re.search(r"(?<!\w)(live|aftellen|programma|programme|uitzending)(?!\w)", name, re.I):
        return False
    if name.casefold() in ("voetbal", "futbol", "football", "live", "sport", "nieuws", "samenvatting"):
        return False
    for w in name.split():
        if len(w.rstrip(".")) < 2 and not w.endswith("."):      # 'D Day' is not a club
            return False
    return True


def parse_match(title: str) -> dict | None:
    """{'home', 'away', 'competition', 'labelled'} for a football match of our teams, {'f1': True}
    for an F1 session, None otherwise (also for reruns, summaries, other sports)."""
    title = re.sub(r"\s+", " ", title or "").strip()
    title = re.sub(r"\s+[12]e\s+helft\b.*$", "", title, flags=re.I)     # the same match, in two parts
    if not title or excluded(title):
        return None
    hit = _PARSE_CACHE.get(title)
    if hit is not None:
        return hit[0]
    f = fold(title)
    if _F1.search(f):
        if _F1_SESSION.search(f) and not _F1_NOT.search(f):
            return {"f1": True, "competition": "F1", "labelled": True}
        return None
    parts = _SEP.split(title)
    for i in range(len(parts) - 1):
        left, right = parts[i], parts[i + 1]
        a = find_teams(left, last=True)
        b = find_teams(right, last=False)
        if a and b:
            if a[0] == b[0]:
                continue
            home, away = a[0], b[0]
        elif a and not b:
            home, away = a[0], _side_text(right, left=False)
            if not _plausible_team(away):
                continue
        elif b and not a:
            if ":" in left:                       # 'Ravel: L'Heure ...': a concert, not a match
                continue
            home, away = _side_text(left, left=True), b[0]
            if not _plausible_team(home):
                continue
        else:
            continue
        # the competition: the name in the title wins, else the league of the two teams
        comp = next((name for word, name in _COMPETITIONS if word in f), "")
        labelled = bool(comp)
        if not comp:
            la, lb = LEAGUE.get(home), LEAGUE.get(away)
            if la and la == lb:
                comp = la
            elif home in NATIONAL_TEAM_NAMES or away in NATIONAL_TEAM_NAMES:
                comp = "National teams"
        out = {"home": home, "away": away, "competition": comp, "labelled": labelled}
        if len(_PARSE_CACHE) > 30000:
            _PARSE_CACHE.clear()
        _PARSE_CACHE[title] = (out,)
        return out
    if len(_PARSE_CACHE) > 30000:
        _PARSE_CACHE.clear()
    _PARSE_CACHE[title] = (None,)
    return None


def _day_bounds(now: float) -> tuple[dt.date, float, float]:
    day = local_now(now).date()
    return day, at_local(day, 0), at_local(day + dt.timedelta(days=1), 2)


def _viewer_channels(db, allowed: list[int]) -> dict[int, dict]:
    from .app_api import _NOT_VOD
    sql, params = _in_playlist(db, "SELECT id, display_name, (upstream_path LIKE 'partner:%') AS partner FROM channels "
                                   f"WHERE enabled=1 AND {_NOT_VOD}", allowed or None)
    return {r["id"]: dict(r) for r in db.execute(sql, params)}


def _recordings(db, viewer_id: int, since: float) -> list[dict]:
    try:
        return [dict(r) for r in db.execute(
            "SELECT id, channel_id, start_at, end_at, status, title FROM recordings WHERE viewer_id=? AND end_at > ? "
            "AND status IN ('scheduled','recording','processing','uploading','completed')", (viewer_id, since))]
    except sqlite3.OperationalError:
        return []


_STATE = {"scheduled": "planned", "recording": "recording", "processing": "completed", "uploading": "completed",
          "completed": "completed"}


def recording_json(r: dict) -> dict:
    """{"id", "state": planned | recording | completed, "watchable"} (a recording being joined counts as done)."""
    state = _STATE[r["status"]]
    return {"id": r["id"], "state": state, "watchable": state in ("recording", "completed")}


def recording_for(recs: list[dict], channel_ids, start: float, end: float) -> dict | None:
    ids = set(channel_ids)
    for r in recs:
        if r["channel_id"] in ids and r["start_at"] < end and r["end_at"] > start:
            return recording_json(r)
    return None


def _channel_base(name: str) -> str:
    """The channel without its country, quality and note: 'TR: Bein Sports 1 4K' and
    'TR: Bein Sport 1HD' are the same channel ('beinsport1')."""
    from .recorder import _NOTE, _QUALITY
    t = _NOTE.sub(" ", _PREFIX.sub("", name or ""))
    t = _QUALITY.sub(" ", t)
    t = re.sub(r"(?<=\d)\s*(fhd|uhd|hd|sd|4k|hevc|h265|p50|p60)", " ", t, flags=re.I)   # "Bein Sport 1HD"
    t = re.sub(r"(fhd|uhd|hd|sd|4k|hevc|h265|p50|p60)\s*(?=\d)", " ", t, flags=re.I)   # "Bein Sports FHD1"
    t = re.sub(r"\b(1080|720|576)p\b", " ", t, flags=re.I)
    t = t.replace("+", " plus ")
    t = re.sub(r"[^a-z0-9]+", "", t.casefold())
    return re.sub(r"sports", "sport", t)


def _match_channels(progs: list[dict], channels: dict[int, dict]) -> list[dict]:
    """One entry per channel for a match (the quality variants of one channel together), with the
    time it is on there: the match is on ESPN 1 at 20:00 and a rerun on ESPN 3 at 22:30."""
    from .recorder import _quality_rank
    by_base: dict[str, dict] = {}
    for p in progs:
        name = channels[p["channel_id"]]["display_name"]
        theirs = bool(channels[p["channel_id"]].get("partner"))
        # the partner server's channel is another stream than ours of the same name (app/partner.py)
        base = ("partner|" if theirs else "") + _channel_base(name)
        rank = _quality_rank(name)
        cur = by_base.get(base)
        if cur is None:
            by_base[base] = {"channel_id": p["channel_id"], "name": name, "start": p["start_at"],
                             "end": p["end_at"], "rank": rank, "source": "partner" if theirs else "local"}
        else:
            cur["start"] = min(cur["start"], p["start_at"])
            cur["end"] = max(cur["end"], p["end_at"])
            if rank < cur["rank"]:                 # a better stream of the same channel
                cur["rank"], cur["channel_id"], cur["name"] = rank, p["channel_id"], name
    for base in list(by_base):                     # 'Bein Sports' and 'Bein Sports 1' are one channel
        if any(c.isdigit() for c in base):
            continue
        for other in list(by_base):
            if other != base and re.fullmatch(re.escape(base) + r"\d+", other):
                cur, other_c = by_base[base], by_base[other]
                if cur["rank"] < other_c["rank"]:
                    other_c["rank"], other_c["channel_id"], other_c["name"] = cur["rank"], cur["channel_id"], cur["name"]
                other_c["start"] = min(other_c["start"], cur["start"])
                other_c["end"] = max(other_c["end"], cur["end"])
                del by_base[base]
                break
    return [{"channel_id": c["channel_id"], "name": c["name"], "start": c["start"], "end": c["end"],
             "source": c["source"]}
            for c in sorted(by_base.values(), key=lambda c: (c["start"], c["rank"], c["name"]))]


def channel_competition(chans: list[dict], channels: dict[int, dict]) -> str:
    """The competition of a match we could not read from the title: the Turkish guide does not
    name it, but the channel says which competition it is ('A Spor' has the Türkiye Kupası)."""
    for c in chans:
        name = fold(channels.get(c["channel_id"], {}).get("display_name") or "")
        for pat, comp in CHANNEL_COMPETITIONS:
            if re.search(pat, name):
                return comp
    return "Football"


def build_matches(db, allowed: list[int], recs: list[dict], now: float, who: int | None = None) -> list[dict]:
    """The matches that are live today: the ones whose first airing in the guide (the last
    HISTORY_DAYS days) is today. A rerun of a match that was played before is not shown.
    The competition and the live state come from the fixtures (app/fixtures.py) when we know
    them; the channel always comes from the guide."""
    from .recorder import _quality_rank
    from . import fixtures as fx_mod
    channels = _viewer_channels(db, allowed)
    if not channels:
        return []
    day = local_now(now).date()
    # the fixtures are in the key: when they change (every 15 min) the matches are built again
    cache_key = (hash(tuple(sorted(channels))), who, day.isoformat(), fx_mod.fixtures_version(db))
    hit = _MATCHES_CACHE.get(cache_key)
    if hit and time.time() - hit[0] < MATCHES_TTL:
        out = hit[1]
        _mark_recordings(out, recs)
        return out
    day_start, day_end = at_local(day, 0), at_local(day + dt.timedelta(days=1), 0)
    history_start = now - HISTORY_DAYS * 86400
    fixtures = fx_mod.fixtures_of(db, day_start - 4 * 3600, day_end + 4 * 3600)
    races = fx_mod.f1_races(db)
    try:
        # the channels of the viewer are filtered in Python: the SQL with json_each() over
        # thousands of ids takes ten seconds on the Pi
        rows = [dict(r) for r in db.execute(
            "SELECT id, channel_id, start_at, end_at, title FROM epg_programs "
            "WHERE start_at >= ? AND start_at < ? "
            "AND (title LIKE '% - %' OR title LIKE '% – %' OR title LIKE '% — %' OR title LIKE '% vs%' "
            "OR title LIKE '% v %' OR title LIKE '%F1%' OR title LIKE '%formul%') ORDER BY start_at",
            (history_start, day_end))]
    except sqlite3.OperationalError:
        return []
    rows = [r for r in rows if r["channel_id"] in channels]
    groups: dict[tuple, dict] = {}
    for r in rows:
        m = parse_match(r["title"])
        if not m:
            continue
        key = ("f1", norm_title(r["title"])) if m.get("f1") else ("fb", m["home"], m["away"])
        g = groups.get(key)
        if g is None:
            g = {"key": key, "match": m, "progs": []}
            groups[key] = g
        elif m.get("competition") and not g["match"].get("competition"):
            g["match"] = m                  # this one names the competition
        elif m.get("labelled") and not g["match"].get("labelled"):
            g["match"] = m                  # the title names it: that one wins
        g["progs"].append(r)
    wanted = set(leagues_of(db, who) or DEFAULT_LEAGUES)
    out = []
    for g in groups.values():
        progs = sorted(g["progs"], key=lambda p: (p["start_at"],
                                                  _quality_rank(channels[p["channel_id"]]["display_name"]),
                                                  channels[p["channel_id"]]["display_name"], p["id"]))
        first = progs[0]                           # the first airing we know of is the live one
        if not (day_start <= first["start_at"] < day_end):
            continue                               # it was played before: this is a rerun
        today_progs = [p for p in progs if day_start <= p["start_at"] < day_end]
        same = [p for p in today_progs if p["start_at"] <= first["start_at"] + 20 * 60]   # the same match, minutes later
        m = g["match"]
        chans = _match_channels(today_progs, channels)
        best = min(same, key=lambda p: (_quality_rank(channels[p["channel_id"]]["display_name"]),
                                         channels[p["channel_id"]]["display_name"], p["id"])) if same else first
        if m.get("f1"):
            title, home, away = re.sub(r"\s+", " ", best["title"]).strip(), "", ""
            race = fx_mod.f1_race_of(title, races) if races else None
            if races and not race:
                continue                           # a rerun of a race of an earlier weekend
        else:
            title, home, away = f"{m['home']} – {m['away']}", m["home"], m["away"]
            race = None
        seen = {c["channel_id"] for c in chans}
        fixture = fx_mod.match_fixture(fixtures, home, away, first["start_at"]) if not m.get("f1") else None
        if fixture:
            cid = competition_id(fixture["competition"])
            comp = COMPETITION_NAMES.get(cid, cid)
            live = fixture["state"] == "in"
            goals = (fixture["home_goals"], fixture["away_goals"])
            if fixture["state"] == "post":
                continue                           # the match is over
        elif race:
            comp, cid = "F1", "f1"
            live = race["state"] == "in"
            goals = (None, None)
            if first["end_at"] < now and not live:
                continue                           # it is over
        else:
            comp = m.get("competition") or ""
            if comp in ("", "Football"):
                comp = channel_competition(chans, channels)
            cid = competition_id(comp)
            live = first["start_at"] <= now < first["end_at"]
            goals = (None, None)
            if first["end_at"] < now:
                continue                           # it is over
        if cid not in wanted and cid not in ALWAYS_SHOWN:
            continue                               # a league the person did not pick
        out.append({"competition": comp, "competition_id": cid, "title": title, "home": home, "away": away,
                    "start": first["start_at"], "end": first["end_at"],
                    "live": live, "channels": chans, "program_id": best["id"],
                    "home_goals": goals[0], "away_goals": goals[1],
                    "recording": recording_for(recs, seen, first["start_at"], first["end_at"])})
    out.sort(key=lambda x: (competition_rank(x["competition_id"]), x["start"], x["title"]))
    if len(_MATCHES_CACHE) > 40:
        _MATCHES_CACHE.clear()
    _MATCHES_CACHE[cache_key] = (time.time(), out)
    _mark_recordings(out, recs)
    return out


def _mark_recordings(matches: list[dict], recs: list[dict]) -> None:
    """The recording marker of every match (fresh: the person may have just recorded one)."""
    for m in matches:
        m["recording"] = recording_for(recs, {c["channel_id"] for c in m["channels"]}, m["start"], m["end"])


def build_highlights(db, allowed: list[int], now: float) -> list[dict]:
    """The highlights of the matches of the Dutch and Turkish national teams (today)."""
    from .recorder import _quality_rank
    channels = _viewer_channels(db, allowed)
    if not channels:
        return []
    day = local_now(now).date()
    day_start, day_end = at_local(day, 0), at_local(day + dt.timedelta(days=1), 0)
    try:
        rows = [dict(r) for r in db.execute(
            "SELECT id, channel_id, start_at, end_at, title FROM epg_programs "
            "WHERE channel_id IN (SELECT value FROM json_each(?)) AND end_at - start_at >= ? "
            "AND start_at >= ? AND start_at < ? AND end_at > ? "
            "AND (title LIKE '% - %' OR title LIKE '% – %' OR title LIKE '% vs%' OR title LIKE '% v %') "
            "ORDER BY start_at",
            (json.dumps(sorted(channels)), 10 * 60, day_start, day_end, now))]
    except sqlite3.OperationalError:
        return []
    out, seen = [], set()
    for r in rows:
        if _OTHER_SPORT.search(fold(r["title"])):      # handball, volleyball, ...
            continue
        m = parse_national_highlight(r["title"])
        if not m:
            continue
        key = (m["home"], m["away"])
        if key in seen:
            continue
        seen.add(key)
        name = channels[r["channel_id"]]["display_name"]
        out.append({"competition": "National teams", "competition_id": "national teams",
                    "title": f"{m['home']} – {m['away']}",
                    "home": m["home"], "away": m["away"], "start": r["start_at"], "end": r["end_at"],
                    "live": r["start_at"] <= now < r["end_at"],
                    "channels": [{"channel_id": r["channel_id"], "name": name, "start": r["start_at"],
                                   "end": r["end_at"]}],
                    "program_id": r["id"], "programme": re.sub(r"\s+", " ", r["title"]).strip()})
    out.sort(key=lambda x: (x["start"], x["title"]))
    return out


# =================================================================================================
# 3. Today: films tonight
# =================================================================================================

FTA_NL = {"npo1", "npo2", "npo3", "rtl4", "rtl5", "rtl7", "rtl8", "sbs6", "sbs9", "net5", "veronica"}
FTA_TR = {"trt1", "atv", "showtv", "startv", "kanald", "now", "nowtv", "tv8", "kanal7"}
FIRST = {"rtl7", "veronica"}                     # the film channels: first in the list
GENRES = ["Romantische komedie", "Sciencefiction", "Documentaire", "Romantiek", "Biografie", "Animatie",
          "Avontuur", "Thriller", "Komedie", "Familie", "Misdaad", "Fantasy", "Western", "Horror", "Oorlog",
          "Muziek", "Drama", "Actie"]
_GENRE = re.compile(r"\s+(" + "|".join(re.escape(g) for g in GENRES) + r")\s*$", re.I)
MIN_FILM = 80 * 60


def strip_genre(title: str) -> tuple[str, str]:
    """'Meg 2: The Trench Actie' -> ('Meg 2: The Trench', 'Actie')."""
    t = re.sub(r"\s+", " ", title or "").strip()
    m = _GENRE.search(t)
    if not m:
        return t, ""
    genre = next(g for g in GENRES if g.casefold() == m.group(1).casefold())
    return t[:m.start()].strip(" -:"), genre


def fta_key(name: str) -> str | None:
    """'NL: RTL 7 FHD' -> 'rtl7'; None for channels that are not a free-to-air NL/TR channel."""
    m = _PREFIX.match(name or "")
    country = m.group(0)[:2].upper() if m else ""
    key = re.sub(r"\s+", "", fold(short_channel(name)))
    if country in ("NL", "") and key in FTA_NL:
        return key
    if country in ("TR", "") and key in FTA_TR:
        return key
    return None


def tonight(now: float) -> tuple[float, float]:
    day = local_now(now).date()
    return at_local(day, 18), at_local(day + dt.timedelta(days=1), 1)


def _film_programmes(db, channel_ids: list[int], start: float, end: float, now: float) -> list[dict]:
    try:
        # the channels are filtered in Python: json_each() over thousands of ids is slow
        rows = [dict(r) for r in db.execute(
            "SELECT id, channel_id, start_at, end_at, title FROM epg_programs WHERE start_at >= ? "
            "AND start_at < ? AND end_at > ? AND end_at - start_at >= ? ORDER BY start_at",
            (start, end, now, MIN_FILM))]
    except sqlite3.OperationalError:
        return []
    wanted = set(channel_ids)
    return [r for r in rows if r["channel_id"] in wanted]


def film_candidates(db, now: float) -> list[str]:
    """For the warm-up: titles (genre word off) of long programmes on the free channels tonight and
    tomorrow evening."""
    from .app_api import _NOT_VOD
    ids = [r["id"] for r in db.execute(f"SELECT id, display_name FROM channels WHERE enabled=1 AND {_NOT_VOD}")
           if fta_key(r["display_name"])]
    if not ids:
        return []
    start, end = tonight(now)
    titles = []
    for p in _film_programmes(db, ids, start, end + 86400, now):
        t = strip_genre(p["title"])[0]
        if t and t not in titles:
            titles.append(t)
    return titles


def build_films(db, allowed: list[int], recs: list[dict], now: float, img) -> list[dict]:
    from .recorder import _quality_rank
    chans = {cid: c for cid, c in _viewer_channels(db, allowed).items() if fta_key(c["display_name"])}
    if not chans:
        return []
    start, end = tonight(now)
    key = (hash(tuple(sorted(chans))), start, end)
    hit = _FILMS_CACHE.get(key)
    if hit and time.time() - hit[0] < FILMS_TTL:
        out = hit[1]
        for f in out:
            f["recording"] = recording_for(recs, [f["channel_id"]], f["start"], f["end"])
        return out
    movies = tmdb.bulk(db, "movie")
    found = []
    for p in _film_programmes(db, sorted(chans), start, end, now):
        title, genre = strip_genre(p["title"])
        info = movies.get((norm_title(title), ""))
        if not info:
            continue
        name = chans[p["channel_id"]]["display_name"]
        found.append((0 if fta_key(name) in FIRST else 1, p["start_at"], _quality_rank(name), p["id"], p, info, genre, name))
    found.sort(key=lambda x: x[:4])
    out, seen = [], set()
    for _, _, _, _, p, info, genre, name in found:
        if info.get("id") in seen:
            continue
        seen.add(info.get("id"))
        out.append({"title": info.get("title") or strip_genre(p["title"])[0], "year": info.get("year") or "",
                    "genre": genre, "start": p["start_at"], "end": p["end_at"], "channel_id": p["channel_id"],
                    "channel": name, "program_id": p["id"],
                    "poster": img(info["poster"]) if info.get("poster") else "", "rating": info.get("rating"),
                    "overview": info.get("overview") or "",
                    "recording": recording_for(recs, [p["channel_id"]], p["start_at"], p["end_at"])})
    if len(_FILMS_CACHE) > 40:
        _FILMS_CACHE.clear()
    _FILMS_CACHE[key] = (time.time(), out)
    return out


# =================================================================================================
# 3. Today: highlight, tip, new recordings
# =================================================================================================

def best_films(db, allowed: list[int], img) -> list[dict]:
    """The provider films in this playlist that are in TMDB's top rated, in TMDB's order."""
    from .app_api import provider_films
    top = tmdb.top_rated(db)
    if not top:
        return []
    films: dict[tuple[str, str], dict] = {}
    for f in provider_films(db, allowed, {}, img):
        if f["year"]:
            films.setdefault((norm_title(f["title"]), f["year"]), f)
    out, seen = [], set()
    for t in top:
        f = films.get((norm_title(t.get("title") or ""), t.get("year") or "")) or \
            films.get((norm_title(t.get("original_title") or ""), t.get("year") or ""))
        if f and t.get("id") not in seen:
            seen.add(t.get("id"))
            out.append({"id": f["id"], "vod": f["vod"], "title": t.get("title") or f["title"], "year": f["year"],
                        "poster": f["poster"] or (img(t["poster"]) if t.get("poster") else ""),
                        "rating": t.get("rating"), "overview": t.get("overview") or "",
                        "reason": "Best films: one every day", "tmdb_id": t.get("id")})
    return out


def pick_highlight(films: list[dict], day: dt.date) -> dict | None:
    return films[day.toordinal() % len(films)] if films else None


def coming_highlights(films: list[dict], day: dt.date, days: int = 3) -> list[dict]:
    """The best film of today and the next days (to download ahead): each with its "day" (ISO date), no film twice."""
    out, seen = [], set()
    for i in range(days):
        d = day + dt.timedelta(days=i)
        f = pick_highlight(films, d)
        if f and f["id"] not in seen:
            seen.add(f["id"])
            out.append(dict(f, day=d.isoformat()))
    return out


def is_big(m: dict) -> bool:
    if m["competition"] == "F1":
        f = fold(m["title"])
        return bool(re.search(r"(?<!\w)(race|grand prix|gp|grote prijs|kwalificatie|qualifying|qualification)(?!\w)", f)) \
            and "sprint" not in f
    return m["home"] in TOP_TEAMS and m["away"] in TOP_TEAMS


def choose_tip(matches: list[dict], films: list[dict], highlight: dict | None, now: float) -> dict | None:
    big = [(i, m) for i, m in enumerate(matches) if is_big(m) and m["end"] > now]
    if big:
        i, m = min(big, key=lambda x: (not x[1]["live"], x[1]["start"]))
        channel = short_channel(m["channels"][0]["name"]) if m["channels"] else ""
        return {"kind": "match", "title": m["title"],
                "subtitle": " · ".join(x for x in (m["competition"], hhmm(m["start"]), channel) if x),
                "reason": "F1 today" if m["competition"] == "F1" else "Top match today",
                "poster": "", "ref": {"match": i}}
    good = [(i, f) for i, f in enumerate(films) if (f.get("rating") or 0) >= 7]
    if good:
        i, f = max(good, key=lambda x: (x[1]["rating"], -x[1]["start"]))
        return {"kind": "film", "title": f["title"],
                "subtitle": " · ".join(x for x in (f["genre"] or "Film", hhmm(f["start"]), short_channel(f["channel"])) if x),
                "reason": "Best film tonight", "poster": f["poster"], "ref": {"film": i}}
    if highlight:
        return {"kind": "highlight", "title": highlight["title"],
                "subtitle": " · ".join(x for x in (highlight["year"], f"★ {highlight['rating']}" if highlight.get("rating") else "") if x),
                "reason": highlight["reason"], "poster": highlight["poster"], "ref": {"highlight": True}}
    return None


def new_recordings(db, viewer_id: int, now: float, allowed: list[int] | None = None) -> list[dict]:
    """Finished recordings of today and yesterday (local days), newest first; a narrowed playlist (a kids profile)
    only its own channels."""
    since = at_local(local_now(now).date() - dt.timedelta(days=1), 0)
    sql = ("SELECT r.id, r.title, r.start_at, r.end_at, COALESCE(c.display_name, '') AS channel FROM recordings r "
           "LEFT JOIN channels c ON c.id = r.channel_id WHERE r.viewer_id=? AND r.status='completed' AND r.end_at > ?")
    args: tuple = (viewer_id, since)
    if allowed:
        sql += " AND r.channel_id IN (SELECT value FROM json_each(?))"
        args += (json.dumps(allowed),)
    try:
        return [{"id": r["id"], "title": r["title"], "start": r["start_at"], "end": r["end_at"], "channel": r["channel"]}
                for r in db.execute(sql + " ORDER BY r.end_at DESC LIMIT 20", args)]
    except sqlite3.OperationalError:
        return []


# =================================================================================================
# 3. Today: weather (Open-Meteo, no key)
# =================================================================================================

FORECAST_URL = "https://api.open-meteo.com/v1/forecast"         # tests point these at a local server
GEOCODE_URL = "https://geocoding-api.open-meteo.com/v1/search"
WEATHER_TTL = 30 * 60
_WEATHER: dict[str, tuple[float, dict | None]] = {}
_WEATHER_LOCK = asyncio.Lock()

WMO = {0: "Clear sky", 1: "Mainly clear", 2: "Partly cloudy", 3: "Overcast", 45: "Fog", 48: "Rime fog",
       51: "Light drizzle", 53: "Drizzle", 55: "Dense drizzle", 56: "Freezing drizzle", 57: "Freezing drizzle",
       61: "Light rain", 63: "Rain", 65: "Heavy rain", 66: "Freezing rain", 67: "Freezing rain",
       71: "Light snow", 73: "Snow", 75: "Heavy snow", 77: "Snow grains", 80: "Light showers", 81: "Showers",
       82: "Heavy showers", 85: "Snow showers", 86: "Heavy snow showers", 95: "Thunderstorm",
       96: "Thunderstorm with hail", 99: "Thunderstorm with hail"}


def parse_weather(data: dict, place: str) -> dict | None:
    """Open-Meteo's answer as the app gets it."""
    try:
        cur, daily, hourly = data["current"], data.get("daily") or {}, data.get("hourly") or {}
        code = int(cur.get("weather_code") or 0)

        def first(key):
            v = daily.get(key) or []
            return v[0] if v else None
        hours = []
        for t, temp, c in zip(hourly.get("time") or [], hourly.get("temperature_2m") or [],
                              hourly.get("weather_code") or []):
            ts = dt.datetime.fromisoformat(t).replace(tzinfo=TZ).timestamp()
            hours.append({"t": int(ts), "temp_c": round(temp) if temp is not None else None, "code": int(c or 0)})
        rain = first("precipitation_sum")
        return {"place": place, "temp_c": round(float(cur["temperature_2m"]), 1),
                "min_c": round(float(first("temperature_2m_min")), 1) if first("temperature_2m_min") is not None else None,
                "max_c": round(float(first("temperature_2m_max")), 1) if first("temperature_2m_max") is not None else None,
                "code": code, "text": WMO.get(code, ""),
                "rain_mm": round(float(rain), 1) if rain is not None else 0.0,
                "wind_kmh": round(float(cur.get("wind_speed_10m") or 0)), "hours": hours}
    except (KeyError, TypeError, ValueError):
        return None


async def weather(place: str, lat: str, lon: str) -> dict | None:
    """The weather for the place set on the website, kept 30 min; a failed fetch keeps the old one."""
    if not (place and lat and lon):
        return None
    key = f"{lat},{lon}"
    hit = _WEATHER.get(key)
    if hit and time.time() - hit[0] < WEATHER_TTL:
        return hit[1]
    async with _WEATHER_LOCK:
        hit = _WEATHER.get(key)
        if hit and time.time() - hit[0] < WEATHER_TTL:
            return hit[1]
        params = {"latitude": lat, "longitude": lon,
                  "current": "temperature_2m,weather_code,wind_speed_10m",
                  "daily": "temperature_2m_min,temperature_2m_max,precipitation_sum,weather_code",
                  "hourly": "temperature_2m,weather_code", "timezone": "auto", "forecast_days": "1"}
        try:
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=5)) as s:
                async with s.get(FORECAST_URL, params=params) as r:
                    data = await r.json(content_type=None) if r.status == 200 else None
        except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
            logger.info("weather fetch failed: %s", exc)
            data = None
        got = parse_weather(data, place) if data else None
        if got is None and hit:
            _WEATHER[key] = (time.time() - WEATHER_TTL + 300, hit[1])      # try again in 5 min
            return hit[1]
        _WEATHER[key] = (time.time() if got else time.time() - WEATHER_TTL + 300, got)
        return got


async def geocode(name: str) -> dict | None:
    """'Weert' -> {"name": "Weert", "lat": "51.25", "lon": "5.70"} (Open-Meteo geocoding), None if unknown.
    Raises aiohttp.ClientError / asyncio.TimeoutError when the service does not answer."""
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as s:
        async with s.get(GEOCODE_URL, params={"name": name, "count": "1", "language": "nl"}) as r:
            if r.status != 200:
                raise aiohttp.ClientError(f"HTTP {r.status}")
            data = await r.json(content_type=None)
    res = (data or {}).get("results") or []
    if not res:
        return None
    return {"name": res[0].get("name") or name, "lat": str(res[0]["latitude"]), "lon": str(res[0]["longitude"])}


# =================================================================================================
# GET /today
# =================================================================================================

_HIGHLIGHTS: dict[tuple, tuple[float, list]] = {}
# the matches of the day per person: the Pi is slow (the guide is a big table), so they
# are kept for a minute
_MATCHES_CACHE: dict[tuple, tuple[float, list]] = {}
MATCHES_TTL = 300
# the films of tonight, the same way
_FILMS_CACHE: dict[tuple, tuple[float, list]] = {}
FILMS_TTL = 300
# Berrie's advice per person (the provider films and the series take seconds on the Pi)
_SUGGESTIONS_CACHE: dict[tuple, tuple[float, list]] = {}
SUGGESTIONS_TTL = 300


def build_today(db, viewer_id: int, allowed: list[int], now: float, img, scope: str, who: int | None = None) -> dict:
    t0 = time.time()
    day = local_now(now).date()
    recs = _recordings(db, viewer_id, now - 86400)
    matches = build_matches(db, allowed, recs, now, who)
    t1 = time.time()
    try:
        nat_highlights = build_highlights(db, allowed, now)
    except sqlite3.OperationalError:
        nat_highlights = []
    t2 = time.time()
    films = [f for f in build_films(db, allowed, recs, now, img) if f["end"] > now]     # not the ones that ended
    t3 = time.time()
    key = (scope, day.isoformat())
    hit = _HIGHLIGHTS.get(key)
    if hit and time.time() - hit[0] < 900:
        best = hit[1]
    else:
        best = best_films(db, allowed, img)
        if len(_HIGHLIGHTS) > 50:
            _HIGHLIGHTS.clear()
        _HIGHLIGHTS[key] = (time.time(), best)
    highlight = pick_highlight(best, day)
    t4 = time.time()
    leagues = leagues_json(db, who if who is not None else viewer_id)
    t5 = time.time()
    recs2 = new_recordings(db, viewer_id, now, allowed)
    eps = _new_episodes(db, who, allowed, img)
    t6 = time.time()
    sugg = _suggestions(db, who, allowed, img, now)
    t7 = time.time()
    tips = _record_tips(db, viewer_id, allowed, who, recs, now, img)
    t8 = time.time()
    from . import sport                     # the games of today per league (ESPN), with the channels
    games = sport.today_block(db, who, allowed, img, viewer_id, now)
    from . import review, weekly_pick       # Berrie's weekly pick (made in the background) and the year in review
    pick = weekly_pick.for_today(db, who, viewer_id, allowed, now, img)
    took = time.time() - t0
    if took > 3:
        logger.info("today-warm scope=%s took %.1f s (matches %.1f, highlights %.1f, films %.1f, best %.1f, "
                    "leagues %.1f, episodes %.1f, suggestions %.1f, tips %.1f)",
                    scope, took, t1 - t0, t2 - t1, t3 - t2, t4 - t3, t5 - t4, t6 - t5, t7 - t6, t8 - t7)
    return {"date": day.isoformat(), "generated_at": int(now), "weather": None,
            "tip": choose_tip(matches, films, highlight, now), "matches": matches, "films": films,
            "highlight": highlight, "highlights": coming_highlights(best, day),
            "national_highlights": nat_highlights,
            "leagues": leagues,
            "new_recordings": recs2,
            "new_episodes": eps,
            "suggestions": sugg,
            "record_tips": tips,
            "games": games,
            "weekly_pick": pick,
            "review": review.today_flag(now)}


def routes(r) -> None:
    r.add_get("/leagues", app_leagues_get)
    r.add_put("/leagues", app_leagues_put)


def _record_tips(db, viewer_id, allowed, who, recs, now, img) -> list[dict]:
    from . import rec_tips
    try:
        return rec_tips.for_today(db, viewer_id, allowed, who, recs, now, img)
    except sqlite3.OperationalError:
        return []


def _suggestions(db, who, allowed, img, now) -> list[dict]:
    if who is None:
        return []
    from . import recommend
    key = (who, hash(tuple(sorted(allowed))), tmdb.version())
    hit = _SUGGESTIONS_CACHE.get(key)
    if hit and time.time() - hit[0] < SUGGESTIONS_TTL:
        return hit[1]
    try:
        out = recommend.build(db, who, allowed, img, now)
    except sqlite3.OperationalError:
        out = []
    if len(_SUGGESTIONS_CACHE) > 40:
        _SUGGESTIONS_CACHE.clear()
    _SUGGESTIONS_CACHE[key] = (time.time(), out)
    return out


def _new_episodes(db, who, allowed, img) -> list[dict]:
    if who is None:
        return []
    from . import follow
    try:
        return follow.new_episodes(db, who, allowed, img)
    except sqlite3.OperationalError:
        return []


async def app_leagues_get(request: web.Request) -> web.Response:
    """GET /leagues -> the competitions there are and the ones this person picked."""
    from .app_api import _db_path, _run, _who
    who = _who(request)
    return web.json_response(await _run(_db_path(request), leagues_json, who))


async def app_leagues_put(request: web.Request) -> web.Response:
    """PUT /leagues {"leagues": ["eredivisie", ...]} -> the competitions this person wants to see."""
    from .app_api import _db_path, _error, _run, _who
    try:
        body = await request.json()
    except ValueError:
        body = {}
    body = body if isinstance(body, dict) else {}
    got = body.get("leagues")
    if not isinstance(got, list):
        return _error("BAD_REQUEST", "leagues must be a list", 400)
    who = _who(request)

    def go(db):
        save_leagues(db, who, [str(x) for x in got])
        _MATCHES_CACHE.clear()          # the matches of the other competitions go at once
        return leagues_json(db, who)
    return web.json_response(await _run(_db_path(request), go))


async def warm_today(db_path: str, settings) -> None:
    """Keep the Today page of every viewer and profile warm: on the Pi building it takes
    seconds (the guide is a big table), and a device gives up after 20 s."""
    await asyncio.sleep(90)                    # the server starts first
    while True:
        try:
            public = ((await settings.get("public_url")) or "").rstrip("/")
            # the build is slow (seconds) and must not block the server: it runs in a thread
            await asyncio.get_running_loop().run_in_executor(None, _warm_round, db_path, public)
        except Exception:
            logger.exception("today-warm-failed")
        await asyncio.sleep(120)


def _warm_round(db_path: str, public: str) -> None:
    """One round of warming: the Today page of every viewer and profile."""
    from .app_api import _allowed_ids, _img_url
    db = sqlite3.connect(db_path)
    db.row_factory = sqlite3.Row
    try:
        now = _clock()
        for r in db.execute("SELECT * FROM viewers").fetchall():
            viewer = dict(r)
            try:                                   # the ids of the channels of this viewer
                viewer["allowed_channel_ids"] = json.loads(viewer.get("allowed_channels") or "[]")
            except (TypeError, ValueError):
                viewer["allowed_channel_ids"] = []
            allowed = _allowed_ids(viewer)
            # the account of this viewer (the same one the request uses, app_api._who)
            accounts = [r[0] for r in db.execute(
                "SELECT DISTINCT account_id FROM app_devices WHERE viewer_id=? AND account_id IS NOT NULL",
                (viewer["id"],))]
            if not accounts and viewer.get("account_id"):
                accounts = [viewer["account_id"]]
            for account_id in accounts:
                scope = "%s|%s" % (viewer.get("id", ""), account_id)
                # the person is the account, or a family profile (-its id): the same keys
                # as the request uses (app_api._who)
                people = [(account_id, scope)]
                for pr in db.execute("SELECT id FROM app_profiles WHERE account_id=?", (account_id,)):
                    people.append((-int(pr["id"]), f"{scope}|p{pr['id']}"))
                for who, sc in people:
                    build_today(db, viewer["id"], allowed, now,
                                lambda u: _img_url(public, db_path, u), sc, who)
    finally:
        db.close()


async def app_today(request: web.Request) -> web.Response:
    from .app_api import _db_path, _img_url, _public_url, _run, _allowed_ids, _scope, _who
    now = _clock()
    public = await _public_url(request)
    db_path = _db_path(request)
    t0 = time.time()
    out = await _run(db_path, build_today, request["viewer"]["id"], _allowed_ids(request["viewer"]), now,
                     lambda u: _img_url(public, db_path, u), _scope(request), _who(request))
    t1 = time.time()
    settings = request.config_dict["settings_store"]
    # the viewer's own place (Admin -> Settings), else the default place
    sfx = ".v%d" % request["viewer"]["id"]
    if not await settings.get("weather_lat" + sfx):
        sfx = ""
    out["weather"] = await weather(await settings.get("weather_name" + sfx) or "", await settings.get("weather_lat" + sfx) or "",
                                   await settings.get("weather_lon" + sfx) or "")
    if time.time() - t0 > 3:
        logger.info("today-request %.1f s (the build %.1f s)", time.time() - t0, t1 - t0)
    return web.json_response(out)
