"""Sport: the football per league and per day, live standings and a page per match.

Everything comes from ESPN's public site API (the same source as app/fixtures.py) and is kept in
the table ``sport_cache`` (key -> compact JSON), so the pages never wait for ESPN except the match page
the first time (and then at most every 30 s while it is live):

  sb:<slug>:<YYYYMMDD>   the matches of one league on one day (scoreboard)
  st:<slug>              the standings of a league
  sm:<event id>          the details of one match (summary): events, stats, lineups, form, head-to-head, odds

``run`` (main.py) keeps the scoreboards fresh: every minute for a league with a match that is live or about to
start, every 10 minutes for today and tomorrow, every 3 hours for the other days (yesterday .. 6 days ahead).

The channel comes from the guide: a programme whose title is this match (today.parse_match + fixtures.same_team)
that starts between 90 minutes before and 30 minutes after the kickoff.

"Live standings": ESPN's table plus the matches that are being played now, as if they ended like this
(won/draw/lost, goals, points), sorted again; "move" says how many places a team goes up (+) or down (-).

The apps hide the scores (and what gives them away: the goals, the stats, the live table) until the person
presses "Show scores"; the server always sends everything.
"""
from __future__ import annotations

import asyncio
import datetime as dt
import json
import logging
import math
import re
import sqlite3
import time

import aiohttp
from aiohttp import web

logger = logging.getLogger("tvproxy.sport")

API = "https://site.api.espn.com/apis/site/v2/sports/soccer"          # tests point these at a local server
STANDINGS_API = "https://site.api.espn.com/apis/v2/sports/soccer"
USER_AGENT = "BerrieTV/1.0 (home TV server; sport page)"
TIMEOUT = 12
DAYS_BACK, DAYS_AHEAD = 1, 6

# the ESPN leagues -> our competition id (app/today.py COMPETITIONS); the order is the order on the page
LEAGUES = [
    ("ned.1", "eredivisie"), ("ned.2", "keuken kampioen divisie"), ("ned.cup", "knvb beker"),
    ("ned.supercup", "johan cruijff schaal"),
    ("tur.1", "super lig"),
    ("uefa.champions", "champions league"), ("uefa.europa", "europa league"),
    ("uefa.europa.conf", "conference league"), ("uefa.nations", "nations league"),
    ("fifa.worldq.uefa", "national teams"), ("uefa.euroq", "national teams"), ("fifa.world", "national teams"),
    ("eng.1", "premier league"), ("esp.1", "la liga"), ("ita.1", "serie a"), ("ger.1", "bundesliga"),
    ("fra.1", "ligue 1"), ("por.1", "liga portugal"), ("ger.dfb_pokal", "dfb pokal"),
    ("ita.coppa_italia", "coppa italia"),
]
SLUG_OF = {}
for _slug, _cid in LEAGUES:
    SLUG_OF.setdefault(_cid, []).append(_slug)
TABLE_LEAGUES = {"ned.1", "ned.2", "tur.1", "eng.1", "esp.1", "ita.1", "ger.1", "fra.1", "por.1",
                 "uefa.champions", "uefa.europa", "uefa.europa.conf"}

SCHEMA = """
CREATE TABLE IF NOT EXISTS sport_cache (
    key        TEXT PRIMARY KEY,
    json       TEXT NOT NULL,
    fetched_at REAL NOT NULL
);
"""

STATS = [  # (ESPN name, label, percent?)
    ("possessionPct", "Possession", True), ("totalShots", "Shots", False), ("shotsOnTarget", "Shots on target", False),
    ("wonCorners", "Corners", False), ("foulsCommitted", "Fouls", False), ("yellowCards", "Yellow cards", False),
    ("redCards", "Red cards", False), ("offsides", "Offsides", False), ("saves", "Saves", False),
    ("totalPasses", "Passes", False), ("passPct", "Pass accuracy", True), ("totalTackles", "Tackles", False),
]


def ensure(db) -> None:
    db.executescript(SCHEMA)


def get(db, key: str):
    """(answer, fetched_at) or (None, 0)."""
    try:
        r = db.execute("SELECT json, fetched_at FROM sport_cache WHERE key=?", (key,)).fetchone()
    except sqlite3.OperationalError:
        return None, 0.0
    return (json.loads(r[0]), r[1]) if r else (None, 0.0)


def put(db, key: str, value) -> None:
    ensure(db)
    db.execute("INSERT OR REPLACE INTO sport_cache (key, json, fetched_at) VALUES (?,?,?)",
               (key, json.dumps(value), time.time()))
    db.commit()


def _iso(text: str) -> float:
    return dt.datetime.fromisoformat((text or "").replace("Z", "+00:00")).timestamp()


def _int(v):
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return None


# ---- parsing ESPN ------------------------------------------------------------------------------------------------

def _team(c: dict) -> dict:
    t = c.get("team") or {}
    return {"id": str(t.get("id") or ""), "name": (t.get("displayName") or t.get("name") or "").strip(),
            "short": t.get("abbreviation") or "", "logo": t.get("logo") or ((t.get("logos") or [{}])[0].get("href") or ""),
            "color": ("#" + t["color"]) if t.get("color") else "", "score": _int(c.get("score")),
            "form": c.get("form") or "", "winner": bool(c.get("winner"))}


def parse_event(e: dict) -> dict | None:
    comp = (e.get("competitions") or [{}])[0]
    cs = comp.get("competitors") or []
    home = next((c for c in cs if c.get("homeAway") == "home"), None)
    away = next((c for c in cs if c.get("homeAway") == "away"), None)
    if not home or not away or not e.get("date"):
        return None
    st = (e.get("status") or {})
    typ = st.get("type") or {}
    ids = {str((home.get("team") or {}).get("id")): "home", str((away.get("team") or {}).get("id")): "away"}
    goals, reds = [], []
    for d in comp.get("details") or []:
        kind = ((d.get("type") or {}).get("text") or "").lower()
        side = ids.get(str((d.get("team") or {}).get("id")), "")
        who = ", ".join(a.get("displayName") or "" for a in d.get("athletesInvolved") or [])[:60]
        minute = ((d.get("clock") or {}).get("displayValue") or "")
        if d.get("scoringPlay") or "goal" in kind:
            goals.append({"team": side, "minute": minute, "player": who,
                          "own_goal": bool(d.get("ownGoal")), "penalty": bool(d.get("penaltyKick"))})
        elif "red card" in kind:
            reds.append({"team": side, "minute": minute, "player": who})
    note = " · ".join(n.get("headline") or "" for n in comp.get("notes") or [] if n.get("headline"))
    return {"id": str(e.get("id")), "kickoff": _iso(e["date"]), "state": typ.get("state") or "pre",
            "status": typ.get("shortDetail") or typ.get("detail") or "", "completed": bool(typ.get("completed")),
            "clock": st.get("displayClock") or "", "home": _team(home), "away": _team(away),
            "venue": (comp.get("venue") or {}).get("fullName") or "", "note": note or comp.get("altGameNote") or "",
            "goals": goals, "reds": reds}


def parse_scoreboard(data: dict) -> dict:
    league = (data.get("leagues") or [{}])[0]
    return {"name": league.get("name") or "", "logo": ((league.get("logos") or [{}])[0].get("href") or ""),
            "matches": [m for m in (parse_event(e) for e in data.get("events") or []) if m]}


def parse_standings(data: dict) -> dict:
    groups = []
    kids = data.get("children") or ([data] if data.get("standings") else [])
    for ch in kids:
        rows = []
        for e in ((ch.get("standings") or {}).get("entries") or []):
            s = {x.get("name"): x.get("value") for x in e.get("stats") or []}
            t = e.get("team") or {}
            note = e.get("note") or {}
            rows.append({"team_id": str(t.get("id") or ""), "team": t.get("displayName") or "",
                         "short": t.get("abbreviation") or "",
                         "logo": ((t.get("logos") or [{}])[0].get("href") or ""),
                         "rank": _int(s.get("rank")) or 0, "played": _int(s.get("gamesPlayed")) or 0,
                         "won": _int(s.get("wins")) or 0, "drawn": _int(s.get("ties")) or 0,
                         "lost": _int(s.get("losses")) or 0, "gf": _int(s.get("pointsFor")) or 0,
                         "ga": _int(s.get("pointsAgainst")) or 0, "points": _int(s.get("points")) or 0,
                         "zone": {"color": note.get("color") or "", "label": note.get("description") or ""} if note else None})
        rows.sort(key=lambda r: r["rank"] or 999)
        if rows:
            groups.append({"name": ch.get("name") or "", "rows": rows})
    season = ((data.get("seasons") or [{}])[0].get("displayName") or (data.get("season") or {}).get("displayName") or "")
    return {"name": data.get("name") or "", "season": season, "groups": groups}


def _odds_pct(odds: list) -> dict | None:
    """The chances from the bookmaker's money lines (American odds), without its margin."""
    for o in odds or []:
        lines = [((o.get("homeTeamOdds") or {}).get("moneyLine")), ((o.get("drawOdds") or {}).get("moneyLine")),
                 ((o.get("awayTeamOdds") or {}).get("moneyLine"))]
        if any(x is None for x in lines):
            continue
        p = [(100 / (x + 100)) if x > 0 else (-x / (-x + 100)) for x in map(float, lines)]
        tot = sum(p)
        if tot <= 0:
            continue
        h, d, a = (round(100 * x / tot) for x in p)
        return {"home": h, "draw": d, "away": a, "source": ((o.get("provider") or {}).get("name") or "")}
    return None


def parse_summary(data: dict) -> dict:
    head = ((data.get("header") or {}).get("competitions") or [{}])[0]
    cs = head.get("competitors") or []
    side = {str((c.get("team") or {}).get("id")): c.get("homeAway") for c in cs}
    events = []
    for k in data.get("keyEvents") or []:
        text = ((k.get("type") or {}).get("text") or "")
        kind = {"goal": "goal", "own goal": "own_goal", "penalty - scored": "penalty", "yellow card": "yellow",
                "red card": "red", "substitution": "sub", "halftime": "halftime", "end regular time": "fulltime",
                "penalty - missed": "penalty_missed", "penalty - saved": "penalty_missed"}.get(text.lower())
        if not kind and "goal" in text.lower():
            kind = "goal"
        if not kind:
            continue
        ppl = [(p.get("athlete") or {}).get("displayName") or "" for p in k.get("participants") or []]
        events.append({"minute": ((k.get("clock") or {}).get("displayValue") or ""), "kind": kind,
                       "team": side.get(str((k.get("team") or {}).get("id")), ""),
                       "player": ppl[0] if ppl else "", "other": ppl[1] if len(ppl) > 1 else ""})
    stats = []
    teams = (data.get("boxscore") or {}).get("teams") or []
    by = {}
    for t in teams:
        hs = side.get(str((t.get("team") or {}).get("id")), "")
        by[hs] = {s.get("name"): s.get("displayValue") for s in t.get("statistics") or []}
    for name, label, pct in STATS:
        h, a = (by.get("home") or {}).get(name), (by.get("away") or {}).get(name)
        if h is None and a is None:
            continue
        hv, av = float(h or 0), float(a or 0)
        if name == "passPct":
            hv, av = round(hv * 100), round(av * 100)
        stats.append({"key": name, "label": label, "home": hv if hv % 1 else int(hv), "away": av if av % 1 else int(av),
                      "pct": pct})
    lineups = []
    for r in data.get("rosters") or []:
        hs = side.get(str((r.get("team") or {}).get("id")), "")
        players = [{"name": (p.get("athlete") or {}).get("displayName") or "", "number": p.get("jersey") or "",
                    "pos": (p.get("position") or {}).get("abbreviation") or "",
                    "place": _int(p.get("formationPlace")) or 0, "starter": bool(p.get("starter")),
                    "subbed_in": bool(p.get("subbedIn")), "subbed_out": bool(p.get("subbedOut"))}
                   for p in r.get("roster") or []]
        lineups.append({"team": hs, "formation": r.get("formation") or "",
                        "starters": sorted([p for p in players if p["starter"]], key=lambda p: p["place"]),
                        "subs": [p for p in players if not p["starter"]]})
    form = {}
    for t in data.get("lastFiveGames") or []:
        hs = side.get(str((t.get("team") or {}).get("id")), "")
        form[hs] = [{"result": e.get("gameResult") or "", "at": e.get("atVs") or "",
                     "opponent": (e.get("opponent") or {}).get("displayName") or "", "score": e.get("score") or "",
                     "date": (e.get("gameDate") or "")[:10]} for e in t.get("events") or []][:5]
    h2h = None
    for s in data.get("seasonseries") or []:
        games = []
        for e in (s.get("events") or [])[:6]:
            cc = e.get("competitors") or []
            hh = next((c for c in cc if c.get("homeAway") == "home"), {})
            aa = next((c for c in cc if c.get("homeAway") == "away"), {})
            games.append({"date": (e.get("date") or "")[:10],
                          "home": ((hh.get("team") or {}).get("displayName") or ""),
                          "away": ((aa.get("team") or {}).get("displayName") or ""),
                          "score": f"{hh.get('score', '')}-{aa.get('score', '')}" if hh and aa else ""})
        h2h = {"summary": s.get("summary") or "", "games": games}
        break
    info = data.get("gameInfo") or {}
    leaders = []
    for t in data.get("leaders") or []:
        hs = side.get(str((t.get("team") or {}).get("id")), "")
        for cat in (t.get("leaders") or [])[:3]:
            top = (cat.get("leaders") or [{}])[0]
            leaders.append({"team": hs, "label": cat.get("displayName") or "",
                            "player": (top.get("athlete") or {}).get("displayName") or "", "value": top.get("displayValue") or ""})
    comm = [{"minute": (c.get("time") or {}).get("displayValue") or "", "text": c.get("text") or ""}
            for c in data.get("commentary") or [] if c.get("text")]
    return {"events": events, "stats": stats, "lineups": lineups, "form": form, "h2h": h2h,
            "venue": (info.get("venue") or {}).get("fullName") or "", "city": ((info.get("venue") or {}).get("address") or {}).get("city") or "",
            "attendance": _int(info.get("attendance")) or 0,
            "referee": next((o.get("displayName") for o in info.get("officials") or [] if o.get("displayName")), ""),
            "odds": _odds_pct(data.get("pickcenter") or data.get("odds") or []),
            "leaders": leaders, "commentary": list(reversed(comm))[:40],
            "state": (((head.get("status") or {}).get("type") or {}).get("state") or "")}


# ---- fetching ------------------------------------------------------------------------------------------------------

async def _json(session: aiohttp.ClientSession, url: str):
    async with session.get(url, headers={"User-Agent": USER_AGENT}) as r:
        if r.status != 200:
            raise aiohttp.ClientError(f"HTTP {r.status}")
        return await r.json(content_type=None)


def _day_key(d: dt.date) -> str:
    return d.strftime("%Y%m%d")


def _ttl_sb(value: dict | None, day: dt.date, today: dt.date, now: float) -> float:
    if value:
        for m in value.get("matches") or []:
            if m["state"] == "in" or (m["state"] == "pre" and m["kickoff"] - 20 * 60 < now < m["kickoff"] + 3 * 3600):
                return 60
    if day in (today, today + dt.timedelta(days=1)):
        return 600
    return 3 * 3600


def todo(db, now: float | None = None) -> list[tuple[str, str]]:
    """What to fetch now, most urgent first: [(key, url)]."""
    from .today import local_now
    now = now or time.time()
    today = local_now(now).date()
    out = []
    for d in range(-DAYS_BACK, DAYS_AHEAD + 1):
        day = today + dt.timedelta(days=d)
        for slug, _ in LEAGUES:
            key = f"sb:{slug}:{_day_key(day)}"
            value, at = get(db, key)
            ttl = _ttl_sb(value, day, today, now)
            if now - at >= ttl:
                out.append((ttl, d != 0, key, f"{API}/{slug}/scoreboard?dates={_day_key(day)}&limit=100"))
    for slug, _ in LEAGUES:
        if slug not in TABLE_LEAGUES:
            continue
        key = f"st:{slug}"
        _, at = get(db, key)
        today_sb, _ = get(db, f"sb:{slug}:{_day_key(today)}")
        ttl = 1800 if today_sb and today_sb.get("matches") else 6 * 3600
        if now - at >= ttl:
            out.append((ttl, True, key, f"{STANDINGS_API}/{slug}/standings"))
    out.sort(key=lambda x: (x[0], x[1]))
    return [(k, u) for _, _, k, u in out]


async def refresh(db_path: str, limit: int = 24, session: aiohttp.ClientSession | None = None) -> int:
    """One round: fetches what is due (at most `limit`, 4 at a time)."""
    from .app_api import _run
    work = (await _run(db_path, todo))[:limit]
    if not work:
        return 0
    own = session is None
    session = session or aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=TIMEOUT))
    sem = asyncio.Semaphore(4)
    done = 0

    async def one(key, url):
        nonlocal done
        async with sem:
            try:
                data = await _json(session, url)
            except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
                logger.info("sport %s: %s", key, exc)
                # keep the old answer, but try again in a while (not at once)
                old, _ = await _run(db_path, get, key)
                await _run(db_path, put, key, old if old is not None else ({"matches": []} if key.startswith("sb:") else {"groups": []}))
                return
        value = parse_scoreboard(data) if key.startswith("sb:") else parse_standings(data)
        await _run(db_path, put, key, value)
        if key.startswith("sb:"):                  # a score that went up: a goal (app/sport_follow.py)
            from . import sport_follow
            goals = sport_follow.seen_scores(key.split(":")[1], value)
            if goals:
                await _run(db_path, sport_follow.store_goals, goals)
        done += 1
    try:
        await asyncio.gather(*(one(k, u) for k, u in work))
    finally:
        if own:
            await session.close()
    return done


async def run(db_path: str) -> None:
    """Background task (main.py): keeps the scoreboards and tables fresh."""
    await asyncio.sleep(60)
    while True:
        try:
            n = await refresh(db_path)
            if n:
                logger.debug("sport: %d fetched", n)
        except asyncio.CancelledError:
            raise
        except Exception:
            logger.exception("sport refresh failed")
        await asyncio.sleep(30)


# ---- building the pages ------------------------------------------------------------------------------------------

def _wanted(db, who: int | None, everything: bool) -> list[str]:
    from . import today
    if everything:
        return [cid for _, cid in LEAGUES]
    got = set(today.leagues_of(db, who) if who is not None else today.DEFAULT_LEAGUES)
    got.add("national teams")
    return [cid for _, cid in LEAGUES if cid in got]


_LINK_CACHE: dict = {}


def link_channels(db, allowed: list[int], matches: list[dict], viewer_id: int | None = None) -> None:
    """Puts "channels", "program_id" and "recording" on every match, from the guide."""
    from . import today
    from .fixtures import same_team
    from .recorder import _quality_rank
    for m in matches:
        m.setdefault("channels", [])
        m.setdefault("program_id", None)
        m.setdefault("recording", None)
    if not matches:
        return
    channels = today._viewer_channels(db, allowed)
    if not channels:
        return
    lo = min(m["kickoff"] for m in matches) - 2 * 3600
    hi = max(m["kickoff"] for m in matches) + 3600
    key = (hash(tuple(sorted(channels))), int(lo // 600), int(hi // 600))
    hit = _LINK_CACHE.get(key)
    if hit and time.time() - hit[0] < 300:
        progs = hit[1]
    else:
        try:
            rows = [dict(r) for r in db.execute(
                "SELECT id, channel_id, start_at, end_at, title FROM epg_programs WHERE start_at >= ? AND start_at < ? "
                "AND (title LIKE '% - %' OR title LIKE '% – %' OR title LIKE '% — %' OR title LIKE '% vs%' "
                "OR title LIKE '% v %')", (lo, hi))]
        except sqlite3.OperationalError:
            rows = []
        progs = []
        for r in rows:
            if r["channel_id"] not in channels:
                continue
            pm = today.parse_match(r["title"])
            if pm and not pm.get("f1") and pm.get("home") and pm.get("away"):
                r["home"], r["away"] = pm["home"], pm["away"]
                progs.append(r)
        if len(_LINK_CACHE) > 30:
            _LINK_CACHE.clear()
        _LINK_CACHE[key] = (time.time(), progs)
    recs = today._recordings(db, viewer_id, lo - 3600) if viewer_id is not None else []
    auto: dict[int, set[int]] = {}               # guide programme -> the recordings the planner made for it
    if recs:
        try:
            for pid, rid in db.execute("SELECT program_id, recording_id FROM autorecord_log WHERE recording_id IS NOT "
                                       "NULL AND program_id IS NOT NULL AND first_air_at >= ?", (lo - 86400,)):
                auto.setdefault(pid, set()).add(rid)
        except sqlite3.OperationalError:
            pass
    from .sport_follow import find_recording
    for m in matches:
        h, a = m["home"]["name"], m["away"]["name"]
        mine = [p for p in progs if m["kickoff"] - 90 * 60 <= p["start_at"] <= m["kickoff"] + 30 * 60
                and ((same_team(p["home"], h) and same_team(p["away"], a)) or
                     (same_team(p["home"], a) and same_team(p["away"], h)))]
        if not mine:
            continue
        m["channels"] = today._match_channels(mine, channels)
        best = min(mine, key=lambda p: (_quality_rank(channels[p["channel_id"]]["display_name"]), abs(p["start_at"] - m["kickoff"]), p["id"]))
        m["program_id"] = best["id"]
        rec = find_recording(recs, set().union(*(auto.get(p["id"], set()) for p in mine)),
                             {p["channel_id"] for p in mine}, m["kickoff"], h, a)
        m["recording"] = today.recording_json(rec) if rec else None


def _img_all(m: dict, img) -> dict:
    for side in ("home", "away"):
        if m[side].get("logo"):
            m[side]["logo"] = img(m[side]["logo"])
    return m


def build_day(db, day: dt.date, who: int | None, allowed: list[int], img, everything: bool = False,
              viewer_id: int | None = None, now: float | None = None) -> dict:
    """The matches of one day, per league (the person's competitions, or all)."""
    from . import today
    now = now or time.time()
    start, end = today.at_local(day, 0), today.at_local(day + dt.timedelta(days=1), 0)
    wanted = _wanted(db, who, everything)
    leagues, seen = [], set()
    by_cid: dict[str, dict] = {}
    for slug, cid in LEAGUES:
        if cid not in wanted:
            continue
        got = []
        for d in (day - dt.timedelta(days=1), day, day + dt.timedelta(days=1)):   # ESPN's days are UTC days
            sb, _ = get(db, f"sb:{slug}:{_day_key(d)}")
            for m in (sb or {}).get("matches") or []:
                if start <= m["kickoff"] < end and m["id"] not in seen:
                    seen.add(m["id"])
                    got.append(dict(m, league=cid, slug=slug))
            if sb and not by_cid.get(cid, {}).get("logo") and sb.get("logo"):
                by_cid.setdefault(cid, {})["logo"] = sb["logo"]
        if not got:
            continue
        if cid not in by_cid or "matches" not in by_cid[cid]:
            entry = by_cid.setdefault(cid, {})
            entry.update({"id": cid, "name": today.competition_name(cid), "slug": slug,
                          "table": slug in TABLE_LEAGUES, "matches": []})
            leagues.append(entry)
        by_cid[cid]["matches"].extend(got)
    every = [m for lg in leagues for m in lg["matches"]]
    link_channels(db, allowed, every, viewer_id)
    from . import sport_follow
    sport_follow.mark(db, who, every)              # "mine" and "spoiler"
    for lg in leagues:
        lg["matches"].sort(key=lambda m: (m["kickoff"], m["home"]["name"]))
        lg["live"] = sum(1 for m in lg["matches"] if m["state"] == "in")
        lg["logo"] = img(lg["logo"]) if lg.get("logo") else ""
        for m in lg["matches"]:
            _img_all(m, img)
    days = []
    for d in range(-DAYS_BACK, DAYS_AHEAD + 1):
        dd = today.local_now(now).date() + dt.timedelta(days=d)
        days.append({"date": dd.isoformat(), "count": _count_day(db, dd, wanted)})
    return {"date": day.isoformat(), "today": today.local_now(now).date().isoformat(), "days": days,
            "leagues": leagues, "all": everything}


def _count_day(db, day: dt.date, wanted: list[str]) -> int:
    from . import today
    start, end = today.at_local(day, 0), today.at_local(day + dt.timedelta(days=1), 0)
    n, seen = 0, set()
    for slug, cid in LEAGUES:
        if cid not in wanted:
            continue
        for d in (day - dt.timedelta(days=1), day, day + dt.timedelta(days=1)):
            sb, _ = get(db, f"sb:{slug}:{_day_key(d)}")
            for m in (sb or {}).get("matches") or []:
                if start <= m["kickoff"] < end and m["id"] not in seen:
                    seen.add(m["id"])
                    n += 1
    return n


def live_table(table: dict, matches: list[dict]) -> dict:
    """The standings with the matches that are being played now counted in (see the module text)."""
    out = {"name": table.get("name", ""), "season": table.get("season", ""), "groups": [], "live": False}
    live = [m for m in matches if m["state"] == "in" and m["home"]["score"] is not None and m["away"]["score"] is not None]
    for g in table.get("groups") or []:
        rows = [dict(r, live=None, move=0) for r in g["rows"]]
        by_id = {r["team_id"]: r for r in rows}
        base = {r["team_id"]: r["rank"] for r in rows}
        changed = False
        for m in live:
            h, a = by_id.get(m["home"]["id"]), by_id.get(m["away"]["id"])
            if not h or not a:
                continue
            changed = True
            hs, as_ = m["home"]["score"], m["away"]["score"]
            for r, gf, ga, opp, at in ((h, hs, as_, m["away"]["short"] or m["away"]["name"], "vs"),
                                       (a, as_, hs, m["home"]["short"] or m["home"]["name"], "@")):
                r["played"] += 1
                r["gf"] += gf
                r["ga"] += ga
                res = "W" if gf > ga else "D" if gf == ga else "L"
                r["won" if res == "W" else "drawn" if res == "D" else "lost"] += 1
                r["points"] += 3 if res == "W" else 1 if res == "D" else 0
                r["live"] = {"score": f"{gf}-{ga}", "result": res, "opponent": opp, "at": at, "clock": m.get("clock", "")}
        if changed:
            out["live"] = True
            zones = [r["zone"] for r in sorted(rows, key=lambda r: r["rank"])]
            rows.sort(key=lambda r: (-r["points"], -(r["gf"] - r["ga"]), -r["gf"], r["team"]))
            for i, r in enumerate(rows):
                r["move"] = base[r["team_id"]] - (i + 1)
                r["rank"] = i + 1
                r["zone"] = zones[i] if i < len(zones) else None      # the zones go with the place, not the team
        for r in rows:
            r["gd"] = r["gf"] - r["ga"]
        out["groups"].append({"name": g["name"], "rows": rows})
    return out


def build_table(db, cid: str, img, now: float | None = None, who: int | None = None,
                allowed: list[int] | None = None, viewer_id: int | None = None) -> dict | None:
    from . import today
    now = now or time.time()
    slug = next((s for s in SLUG_OF.get(cid, []) if s in TABLE_LEAGUES), None)
    if not slug:
        return None
    table, at = get(db, f"st:{slug}")
    if not table:
        return {"league": cid, "name": today.competition_name(cid), "groups": [], "live": False, "updated": 0}
    day = today.local_now(now).date()
    matches = []
    for d in (day - dt.timedelta(days=1), day, day + dt.timedelta(days=1)):
        sb, _ = get(db, f"sb:{slug}:{_day_key(d)}")
        matches.extend((sb or {}).get("matches") or [])
    out = live_table(table, matches)
    for g in out["groups"]:
        for r in g["rows"]:
            if r.get("logo"):
                r["logo"] = img(r["logo"])
    out.update({"league": cid, "name": today.competition_name(cid), "updated": at,
                "live_matches": sum(1 for m in matches if m["state"] == "in")})
    spoilers = []
    if who is not None and viewer_id is not None:       # a recorded match not watched yet is in this table
        from . import sport_follow
        played = [dict(m) for m in matches if m["state"] != "pre"]
        link_channels(db, allowed or [], played, viewer_id)
        sport_follow.mark(db, who, played)
        spoilers = sorted({m["id"] for m in played if m["spoiler"]})
    out["spoiler"], out["spoiler_matches"] = bool(spoilers), spoilers
    return out


def find_match(db, event_id: str) -> dict | None:
    """The match from the scoreboards we keep."""
    try:
        rows = db.execute("SELECT key, json FROM sport_cache WHERE key LIKE 'sb:%' AND json LIKE ?",
                          (f'%"id": "{event_id}"%',)).fetchall()
    except sqlite3.OperationalError:
        return None
    for key, js in rows:
        for m in json.loads(js).get("matches") or []:
            if m["id"] == event_id:
                slug = key.split(":")[1]
                return dict(m, slug=slug, league=dict(LEAGUES).get(slug, ""))
    return None


# ---- Berrie's own view: a prediction and a few facts ----------------------------------------------------------------

def _poisson(k: int, lam: float) -> float:
    return math.exp(-lam) * lam ** k / math.factorial(k)


def predict(home: dict | None, away: dict | None, league_rows: list[dict]) -> dict | None:
    """A simple Poisson model from the table: attack and defence per game against the league average, a little
    home advantage. {"home", "draw", "away" (percent), "score": "2-1"}."""
    if not home or not away or not league_rows:
        return None
    played = sum(r["played"] for r in league_rows)
    if played < 10 or not home["played"] or not away["played"]:
        return None
    avg = sum(r["gf"] for r in league_rows) / played                     # goals per team per game
    if avg <= 0:
        return None
    att_h, def_h = home["gf"] / home["played"] / avg, home["ga"] / home["played"] / avg
    att_a, def_a = away["gf"] / away["played"] / avg, away["ga"] / away["played"] / avg
    lam_h = max(0.2, avg * att_h * def_a * 1.12)
    lam_a = max(0.2, avg * att_a * def_h * 0.9)
    ph = pd = pa = 0.0
    best, best_p = (1, 1), 0.0
    for i in range(8):
        for j in range(8):
            p = _poisson(i, lam_h) * _poisson(j, lam_a)
            if i > j:
                ph += p
            elif i == j:
                pd += p
            else:
                pa += p
            if p > best_p:
                best, best_p = (i, j), p
    tot = ph + pd + pa
    return {"home": round(100 * ph / tot), "draw": round(100 * pd / tot), "away": round(100 * pa / tot),
            "score": f"{best[0]}-{best[1]}", "goals": round(lam_h + lam_a, 1)}


_FACTS = {
    "unbeaten": {"en": "{team} are unbeaten in their last {n} matches", "nl": "{team} is al {n} wedstrijden ongeslagen",
                 "tr": "{team} son {n} maçta yenilmedi"},
    "wins": {"en": "{team} won their last {n} matches", "nl": "{team} won de laatste {n} wedstrijden",
             "tr": "{team} son {n} maçını kazandı"},
    "winless": {"en": "{team} have not won in {n} matches", "nl": "{team} heeft al {n} wedstrijden niet gewonnen",
                "tr": "{team} {n} maçtır kazanamıyor"},
    "top": {"en": "Top against {place}: {a} is {pa}th, {b} is {pb}th", "nl": "Top tegen {place}: {a} staat {pa}e, {b} {pb}e",
            "tr": "Zirve maçı sayılır: {a} {pa}., {b} {pb}."},
    "gap": {"en": "{n} points between them in the table", "nl": "{n} punten verschil op de ranglijst",
            "tr": "Puan tablosunda aralarında {n} puan var"},
    "goals": {"en": "{team} score {x} goals a game this season", "nl": "{team} scoort {x} doelpunten per wedstrijd dit seizoen",
              "tr": "{team} bu sezon maç başına {x} gol atıyor"},
    "crowd": {"en": "{n} people in the stadium", "nl": "{n} mensen in het stadion", "tr": "Stadyumda {n} kişi"},
}


def facts(m: dict, details: dict, rows: dict, lang: str) -> list[str]:
    """A few short things worth knowing (no score in them: they are shown before the match too)."""
    def say(k, **kw):
        return _FACTS[k].get(lang, _FACTS[k]["en"]).format(**kw)
    out = []
    for side in ("home", "away"):
        team = m[side]["name"]
        res = [g["result"] for g in reversed((details.get("form") or {}).get(side) or [])]   # newest first
        res = res or list(reversed(list(m[side].get("form") or "")))
        if res:
            n = 0
            for r in res:
                if r == "W":
                    n += 1
                else:
                    break
            if n >= 3:
                out.append(say("wins", team=team, n=n))
                continue
            n = next((i for i, r in enumerate(res) if r == "L"), len(res))
            if n >= 4:
                out.append(say("unbeaten", team=team, n=n))
                continue
            n = next((i for i, r in enumerate(res) if r == "W"), len(res))
            if n >= 4:
                out.append(say("winless", team=team, n=n))
    h, a = rows.get("home"), rows.get("away")
    if h and a:
        if h["rank"] <= 4 and a["rank"] <= 4:
            out.append(say("top", place=min(h["rank"], a["rank"]), a=m["home"]["name"], pa=h["rank"], b=m["away"]["name"], pb=a["rank"]))
        out.append(say("gap", n=abs(h["points"] - a["points"])))
        for side, r in (("home", h), ("away", a)):
            if r["played"] >= 5 and r["gf"] / r["played"] >= 2.2:
                out.append(say("goals", team=m[side]["name"], x=f"{r['gf'] / r['played']:.1f}"))
    if details.get("attendance", 0) >= 20000 and m["state"] != "pre":
        out.append(say("crowd", n=f"{details['attendance']:,}".replace(",", ".")))
    return out[:5]


# ---- the App API -------------------------------------------------------------------------------------------------

def _summary_ttl(state: str) -> float:
    return 30 if state == "in" else 1800 if state == "pre" else 6 * 3600


async def match_details(db_path: str, m: dict) -> dict:
    """The details of a match: from the cache, or from ESPN when old (waits at most TIMEOUT)."""
    from .app_api import _run
    key = f"sm:{m['id']}"
    cached, at = await _run(db_path, get, key)
    if cached and time.time() - at < _summary_ttl(m["state"]):
        return cached
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=TIMEOUT)) as s:
            data = await _json(s, f"{API}/{m['slug']}/summary?event={m['id']}")
        got = parse_summary(data)
        await _run(db_path, put, key, got)
        return got
    except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
        logger.info("sport summary %s: %s", m["id"], exc)
        return cached or {}


def _lang(request) -> str:
    v = (request.query.get("lang") or (request.get("profile") or {}).get("lang") or "en")[:2].lower()
    return v if v in ("en", "nl", "tr") else "en"


async def app_sport_day(request: web.Request) -> web.Response:
    """GET /sport/day?date=YYYY-MM-DD&all=1 -> the matches of that day per league."""
    from . import today
    from .app_api import _allowed_ids, _db_path, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    try:
        day = dt.date.fromisoformat(request.query.get("date") or "")
    except ValueError:
        day = today.local_now(time.time()).date()
    every = request.query.get("all") in ("1", "true", "yes")
    who, allowed, vid = _who(request), _allowed_ids(request["viewer"]), request["viewer"]["id"]

    def go(db):
        db.row_factory = sqlite3.Row
        return build_day(db, day, who, allowed, lambda u: _img_url(public, db_path, u), every, vid)
    return web.json_response(await _run(db_path, go))


async def app_sport_table(request: web.Request) -> web.Response:
    """GET /sport/table/{league} -> the (live) standings."""
    from .app_api import _allowed_ids, _db_path, _error, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    # "super lig": Android (2026.12.38 and older) sends the space as "+" (form encoding)
    cid = request.match_info["league"].replace("+", " ")
    who, allowed, vid = _who(request), _allowed_ids(request["viewer"]), request["viewer"]["id"]

    def go(db):
        db.row_factory = sqlite3.Row
        from .today import _clock
        return build_table(db, cid, lambda u: _img_url(public, db_path, u), _clock(), who, allowed, vid)
    out = await _run(db_path, go)
    if out is None:
        return _error("NOT_FOUND", "This competition has no table", 404)
    return web.json_response(out)


async def app_sport_match(request: web.Request) -> web.Response:
    """GET /sport/match/{id}?lang=nl -> everything about one match. Opening it ends a spoiler (?reveal=0 does not)."""
    from .app_api import _allowed_ids, _db_path, _error, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    eid = re.sub(r"\D", "", request.match_info["id"])[:12]
    m = await _run(db_path, find_match, eid) if eid else None
    if not m:
        return _error("NOT_FOUND", "Unknown match", 404)
    details = await match_details(db_path, m)
    lang = _lang(request)
    allowed, vid, who = _allowed_ids(request["viewer"]), request["viewer"]["id"], _who(request)
    do_reveal = request.query.get("reveal") not in ("0", "false", "no")

    def go(db):
        db.row_factory = sqlite3.Row
        from . import sport_follow, today
        img = lambda u: _img_url(public, db_path, u)      # noqa: E731
        mm = dict(m)
        link_channels(db, allowed, [mm], vid)
        sport_follow.mark(db, who, [mm])
        mm["was_spoiler"] = False
        if do_reveal and mm["spoiler"]:
            sport_follow.reveal(db, who, mm["id"])
            mm["spoiler"], mm["was_spoiler"] = False, True
        table = build_table(db, mm["league"], img) if mm["slug"] in TABLE_LEAGUES else None
        rows = {}
        league_rows = []
        for g in (table or {}).get("groups") or []:
            ids = {r["team_id"]: r for r in g["rows"]}
            if mm["home"]["id"] in ids or mm["away"]["id"] in ids:
                rows = {"home": ids.get(mm["home"]["id"]), "away": ids.get(mm["away"]["id"])}
                league_rows = g["rows"]
                break
        _img_all(mm, img)
        out = dict(mm, league_name=today.competition_name(mm["league"]), details=details,
                   table_rows={k: v for k, v in rows.items() if v}, prediction=predict(rows.get("home"), rows.get("away"), league_rows),
                   facts=facts(mm, details, rows, lang), has_table=bool(table and table.get("groups")))
        return out
    return web.json_response(await _run(db_path, go))


def today_block(db, who: int | None, allowed: list[int], img, viewer_id: int | None, now: float) -> list[dict]:
    """For /today: the leagues with matches today (the person's competitions)."""
    from . import today
    try:
        return build_day(db, today.local_now(now).date(), who, allowed, img, False, viewer_id, now)["leagues"]
    except sqlite3.OperationalError:
        return []


def routes(r) -> None:
    r.add_get("/sport/day", app_sport_day)
    r.add_get("/sport/table/{league}", app_sport_table)
    r.add_get(r"/sport/match/{id}", app_sport_match)
    from . import sport_follow
    sport_follow.routes(r)
