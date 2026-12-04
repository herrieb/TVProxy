"""The football fixtures of today: what plays, when it starts and whether it is live.

The guide (EPGShare) says 'Galatasaray - Aston Villa' without naming the competition and it
repeats every match a few times a day. ESPN's public scoreboard says what plays, when it starts,
whether it is live and the score. We take the competition and the live state from there and the
channel from the guide. What ESPN does not know (the Turkish cup, the F1) stays as the guide
says it.

The fixtures are kept in the database (app_fixtures) so a request never waits for the internet.
"""
from __future__ import annotations

import asyncio
import logging
import re
import sqlite3
import time

import aiohttp

logger = logging.getLogger("tvproxy.fixtures")

SCOREBOARD = ("https://site.api.espn.com/apis/site/v2/sports/soccer/{slug}/scoreboard"
               "?dates={day}&limit=200")
F1_SCOREBOARD = "https://site.api.espn.com/apis/site/v2/sports/racing/f1/scoreboard?dates={day}&limit=50"
USER_AGENT = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
TTL = 15 * 60                  # how long the fixtures are good for
TIMEOUT = 12

# the ESPN league -> our competition (the id and the name)
LEAGUES = {
    "tur.1": ("super lig", "Süper Lig"),
    "ned.1": ("eredivisie", "Eredivisie"),
    "ned.2": ("keuken kampioen divisie", "Keuken Kampioen Divisie"),
    "ned.cup": ("knvb beker", "KNVB Beker"),
    "uefa.champions": ("champions league", "Champions League"),
    "uefa.europa": ("europa league", "Europa League"),
    "uefa.europa.conf": ("conference league", "Conference League"),
    "uefa.nations": ("nations league", "Nations League"),
    "eng.1": ("premier league", "Premier League"),
    "esp.1": ("la liga", "La Liga"),
    "ita.1": ("serie a", "Serie A"),
    "ger.1": ("bundesliga", "Bundesliga"),
    "fra.1": ("ligue 1", "Ligue 1"),
}
# the national teams of the Dutch and Turkish viewer (the World Cup qualification)
NATIONAL_LEAGUES = {
    "fifa.worldq.uefa": ("national teams", "National teams"),
}
NATIONAL_TEAMS = {"netherlands", "nederland", "turkiye"}

SCHEMA = """
CREATE TABLE IF NOT EXISTS app_fixtures (
    competition TEXT NOT NULL,
    home        TEXT NOT NULL,
    away        TEXT NOT NULL,
    kickoff     REAL NOT NULL,
    state       TEXT NOT NULL DEFAULT 'pre',
    home_goals  INTEGER,
    away_goals  INTEGER,
    updated_at  REAL NOT NULL,
    PRIMARY KEY (competition, home, away, kickoff)
);
CREATE INDEX IF NOT EXISTS app_fixtures_kickoff ON app_fixtures(kickoff);
"""

# the words that are not part of a club name
_STOP = {"fc", "sc", "ac", "afc", "club", "spvgg", "tsv", "tsg", "bsc", "sv", "vfl", "vfb", "vfl",
         "calcio", "spa", "ssc", "as", "ss", "us", "ud", "cd", "rcd", "rc", "ca", "sk", "fk",
         "bk", "if", "aik", "ff", "fs", "sd", "de", "the", "1", "04", "05", "1899", "1900"}


def _fold(text: str) -> str:
    """Lower case without the accents: 'Beşiktaş' -> 'besiktas'."""
    import unicodedata
    out = []
    for ch in (text or ""):
        if ch in "ıİ":
            out.append("i")
            continue
        out.append("".join(c for c in unicodedata.normalize("NFKD", ch) if not unicodedata.combining(c)).casefold())
    return "".join(out)


def tokens(name: str) -> list[str]:
    """The words of a club name that say something: 'sc Heerenveen' -> ['heerenveen']."""
    out = []
    for w in re.split(r"[^0-9a-z]+", _fold(name)):
        if not w or w in _STOP:
            continue
        out.append(w)
    return out


def same_team(one: str, two: str) -> bool:
    """'Ajax' and 'AFC Ajax' are the same club, 'Inter' and 'Internazionale' too."""
    a, b = tokens(one), tokens(two)
    if not a or not b:
        return False
    for x in a:
        for y in b:
            if x == y:
                return True
            if len(x) >= 4 and len(y) >= 4 and (x.startswith(y) or y.startswith(x)):
                return True
    return False


def parse_event(event: dict, comp_id: str, comp_name: str) -> dict | None:
    """One fixture of the ESPN answer: the teams, the kickoff, the state and the score."""
    comps = ((event.get("competitions") or [{}])[0]).get("competitors") or []
    home = next((c for c in comps if c.get("homeAway") == "home"), None)
    away = next((c for c in comps if c.get("homeAway") == "away"), None)
    if not home or not away:
        return None
    date = event.get("date") or ((event.get("competitions") or [{}])[0]).get("date")
    if not date:
        return None
    try:
        kickoff = _iso(date)
    except ValueError:
        return None
    state = (((event.get("status") or {}).get("type") or {}).get("state") or "pre")
    goals = {}
    for c in (home, away):
        try:
            goals[c.get("homeAway")] = int(c.get("score"))
        except (TypeError, ValueError):
            goals[c.get("homeAway")] = None
    return {"competition": comp_id, "competition_name": comp_name,
            "home": ((home.get("team") or {}).get("displayName") or "").strip(),
            "away": ((away.get("team") or {}).get("displayName") or "").strip(),
            "kickoff": kickoff, "state": state,
            "home_goals": goals.get("home"), "away_goals": goals.get("away")}


def _iso(date: str) -> float:
    import datetime as dt
    text = date.replace("Z", "+00:00")
    return dt.datetime.fromisoformat(text).timestamp()


async def fetch(session: aiohttp.ClientSession, day: str) -> list[dict]:
    """The fixtures of one day (YYYYMMDD) of every league we know."""
    out: list[dict] = []

    async def one(slug: str, comp: tuple[str, str]) -> None:
        url = SCOREBOARD.format(slug=slug, day=day)
        try:
            async with session.get(url, headers={"User-Agent": USER_AGENT}) as r:
                if r.status != 200:
                    return
                data = await r.json(content_type=None)
        except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
            logger.info("fixtures %s failed: %s", slug, exc)
            return
        for event in (data or {}).get("events") or []:
            fx = parse_event(event, comp[0], comp[1])
            if fx and fx["home"] and fx["away"]:
                out.append(fx)

    leagues = dict(LEAGUES)
    leagues.update(NATIONAL_LEAGUES)
    await asyncio.gather(*(one(slug, comp) for slug, comp in leagues.items()))
    return out


async def fetch_f1(session: aiohttp.ClientSession, days: list[str]) -> list[dict]:
    """The Formula 1 races of these days: the guide shows the practices, the sprint, the
    qualifying and the race of the weekend, and the reruns of the races before it."""
    out: list[dict] = []

    async def one(day: str) -> None:
        url = F1_SCOREBOARD.format(day=day)
        try:
            async with session.get(url, headers={"User-Agent": USER_AGENT}) as r:
                if r.status != 200:
                    return
                data = await r.json(content_type=None)
        except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as exc:
            logger.info("fixtures f1 failed: %s", exc)
            return
        for event in (data or {}).get("events") or []:
            fx = parse_f1(event)
            if fx:
                out.append(fx)

    await asyncio.gather(*(one(day) for day in days))
    return out


def parse_f1(event: dict) -> dict | None:
    """One Formula 1 race: the name of the race and when it starts."""
    date = event.get("date") or ((event.get("competitions") or [{}])[0]).get("date")
    name = (event.get("name") or "").strip()
    if not date or not name:
        return None
    try:
        kickoff = _iso(date)
    except ValueError:
        return None
    state = (((event.get("status") or {}).get("type") or {}).get("state") or "pre")
    return {"competition": "f1", "competition_name": "F1", "home": name, "away": "",
            "kickoff": kickoff, "state": state, "home_goals": None, "away_goals": None}


def f1_race_of(title: str, races: list[dict]) -> dict | None:
    """The race of this programme: 'Formule 1: GP van Abu Dhabi Training' is the Abu Dhabi race."""
    words = set(tokens(title))
    if not words:
        return None
    for race in races:
        names = set(tokens(race["home"]))
        if names & words:
            return race
    return None


def national_only(fixtures: list[dict]) -> list[dict]:
    """Of the national competitions we only want the Dutch and the Turkish team."""
    out = []
    for fx in fixtures:
        if fx["competition"] != "national teams":
            out.append(fx)
            continue
        if tokens(fx["home"]) and tokens(fx["away"]):
            names = {_fold(fx["home"]), _fold(fx["away"])}
            if names & NATIONAL_TEAMS or any("netherlands" in n or "turkiye" in n for n in names):
                out.append(fx)
    return out


def store(db, fixtures: list[dict]) -> int:
    """Keep the fixtures in the database (they replace the ones of the same match)."""
    db.executescript(SCHEMA)
    now = time.time()
    rows = [(fx["competition"], fx["home"], fx["away"], fx["kickoff"], fx["state"],
             fx["home_goals"], fx["away_goals"], now) for fx in fixtures]
    db.executemany("INSERT OR REPLACE INTO app_fixtures (competition, home, away, kickoff, state, "
                   "home_goals, away_goals, updated_at) VALUES (?,?,?,?,?,?,?,?)", rows)
    # the old fixtures of the days that are over (the Formula 1 we keep longer: the guide
    # shows the sessions of the next weekend too). The ones we just fetched stay.
    oldest = min([fx["kickoff"] for fx in fixtures], default=now)
    db.execute("DELETE FROM app_fixtures WHERE kickoff < ? AND competition <> 'f1'",
               (min(now - 3 * 86400, oldest),))
    db.execute("DELETE FROM app_fixtures WHERE kickoff < ? AND competition = 'f1'", (now - 21 * 86400,))
    db.commit()
    return len(rows)


def fixtures_version(db) -> float:
    """When the fixtures were fetched last: the matches are built again when they change."""
    try:
        r = db.execute("SELECT MAX(updated_at) FROM app_fixtures").fetchone()
    except sqlite3.OperationalError:
        return 0.0
    return float(r[0] or 0.0)


def f1_races(db) -> list[dict]:
    """The Formula 1 races we know (this weekend and the next one)."""
    ensure_schema(db)
    try:
        rows = db.execute("SELECT * FROM app_fixtures WHERE competition='f1' AND kickoff > ? "
                          "ORDER BY kickoff", (time.time() - 10 * 86400,)).fetchall()
    except sqlite3.OperationalError:
        return []
    return [dict(r) for r in rows]


def ensure_schema(db) -> None:
    try:
        db.executescript(SCHEMA)
    except sqlite3.OperationalError:
        pass


def fixtures_of(db, start: float, end: float) -> list[dict]:
    """The fixtures between two moments."""
    ensure_schema(db)
    try:
        rows = db.execute("SELECT * FROM app_fixtures WHERE kickoff >= ? AND kickoff < ? ORDER BY kickoff",
                          (start, end)).fetchall()
    except sqlite3.OperationalError:
        return []
    return [dict(r) for r in rows]


def fresh(db) -> bool:
    """Are the fixtures still good?"""
    ensure_schema(db)
    try:
        r = db.execute("SELECT MAX(updated_at) FROM app_fixtures").fetchone()
    except sqlite3.OperationalError:
        return False
    return bool(r and r[0] and time.time() - r[0] < TTL)


def match_fixture(fixtures: list[dict], home: str, away: str, start: float) -> dict | None:
    """The fixture of this match: the same teams, the closest kickoff to the programme."""
    best = None
    for fx in fixtures:
        same = ((same_team(home, fx["home"]) and same_team(away, fx["away"])) or
                (same_team(home, fx["away"]) and same_team(away, fx["home"])))
        if not same:
            continue
        gap = abs(fx["kickoff"] - start)
        if gap > 4 * 3600:
            continue
        if best is None or gap < best[0]:
            best = (gap, fx)
    return best[1] if best else None


async def refresh(db_path: str, day: str) -> int:
    """Fetch the fixtures of one day and keep them in the database."""
    import sqlite3
    timeout = aiohttp.ClientTimeout(total=TIMEOUT)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        fixtures = await fetch(session, day)
    fixtures = national_only(fixtures)
    db = sqlite3.connect(db_path)
    try:
        return store(db, fixtures)
    finally:
        db.close()


async def refresh_f1(db_path: str, days: list[str]) -> int:
    """Fetch the Formula 1 races of these days (they change once a week)."""
    import sqlite3
    timeout = aiohttp.ClientTimeout(total=TIMEOUT)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        races = await fetch_f1(session, days)
    db = sqlite3.connect(db_path)
    try:
        return store(db, races)
    finally:
        db.close()


def f1_is_old(db_path: str) -> bool:
    """Do we need the Formula 1 races again? (once an hour is enough)"""
    import sqlite3
    try:
        db = sqlite3.connect(db_path)
        try:
            r = db.execute("SELECT MAX(updated_at) FROM app_fixtures WHERE competition='f1'").fetchone()
        finally:
            db.close()
    except sqlite3.Error:
        return True
    return not (r and r[0] and time.time() - r[0] < 3600)


async def run_daily(db_path: str) -> None:
    """Keep the fixtures up to date (the live state changes during the day)."""
    import datetime as dt
    from .today import TZ
    await asyncio.sleep(120)                    # the server starts first
    while True:
        try:
            today = dt.datetime.now(TZ)
            days = {(today + dt.timedelta(days=d)).strftime("%Y%m%d") for d in (-1, 0, 1)}
            total = 0
            for day in sorted(days):
                total += await refresh(db_path, day)
            if f1_is_old(db_path):
                race_days = [(today + dt.timedelta(days=d)).strftime("%Y%m%d") for d in range(-1, 8)]
                total += await refresh_f1(db_path, race_days)
            logger.info("fixtures-refresh count=%s", total)
        except Exception:
            logger.exception("fixtures-refresh-failed")
        await asyncio.sleep(TTL)
