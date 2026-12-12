"""Sport, per person: followed teams (recorded in the person's order), goal alerts and no spoilers.

docs/API_DEC12.md describes the API (sections A, B and C); this is the server side.

Tables (created on first use):
  sport_prefs     who -> goal_alerts ("off" | "teams" | "all")
  sport_teams     who, pos, team (ESPN id, name, short, logo, league), record, rule_id (autorecord rule)
  sport_goals     the goals seen while the scoreboards refreshed (kept a day)
  sport_revealed  who opened the match page of a match (that ends its spoiler)

Goals: app/sport.py calls ``seen_scores`` after every scoreboard it fetched. The last score of every match is
kept in memory, so the first look at a match after a restart is only remembered (no false alerts from a cold
cache); a score that went up while the match is "in" is a goal.

Recording a followed team: a rule of kind "team" (app/autorecord.py) for the request's viewer, priority
TEAM_PRIORITY + the place in the person's list. Manual recordings stay first (the planner never moves them),
F1 rules have 10, hand-made team rules 20, guide rules 100.
"""
from __future__ import annotations

import asyncio
import json
import logging
import sqlite3
import time

from aiohttp import web

from . import autorecord as ar
from .tmdb import fold

logger = logging.getLogger("tvproxy.sport_follow")

ALERTS = ("off", "teams", "all")
MAX_TEAMS = 20
TEAM_PRIORITY = 30
GOAL_WINDOW = 600            # /sport/goals: at most the last 10 minutes
GOAL_KEEP = 86400
WATCHED_SHARE = 0.85         # a recording watched to 85 % counts as watched
REC_BEFORE, REC_AFTER = 90 * 60, 2 * 3600     # a recording of a match overlaps kickoff - 90 min .. + 2 h

SCHEMA = """
CREATE TABLE IF NOT EXISTS sport_prefs (
    who         INTEGER PRIMARY KEY,
    goal_alerts TEXT NOT NULL DEFAULT 'off'
);
CREATE TABLE IF NOT EXISTS sport_teams (
    who      INTEGER NOT NULL,
    pos      INTEGER NOT NULL,
    team_id  TEXT NOT NULL,
    name     TEXT NOT NULL,
    short    TEXT NOT NULL DEFAULT '',
    logo     TEXT NOT NULL DEFAULT '',
    league   TEXT NOT NULL DEFAULT '',
    record   INTEGER NOT NULL DEFAULT 0,
    rule_id  INTEGER,
    PRIMARY KEY (who, team_id)
);
CREATE TABLE IF NOT EXISTS sport_goals (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    match_id    TEXT NOT NULL,
    slug        TEXT NOT NULL,
    at          REAL NOT NULL,
    side        TEXT NOT NULL,
    home_score  INTEGER NOT NULL,
    away_score  INTEGER NOT NULL,
    minute      TEXT NOT NULL DEFAULT '',
    player      TEXT NOT NULL DEFAULT '',
    match_json  TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS sport_goals_at ON sport_goals (at);
CREATE TABLE IF NOT EXISTS sport_revealed (
    who       INTEGER NOT NULL,
    match_id  TEXT NOT NULL,
    at        REAL NOT NULL,
    PRIMARY KEY (who, match_id)
);
"""


def ensure(db) -> None:
    db.executescript(SCHEMA)


# ---- preferences ---------------------------------------------------------------------------------------------------

def alerts_of(db, who: int) -> str:
    ensure(db)
    r = db.execute("SELECT goal_alerts FROM sport_prefs WHERE who=?", (who,)).fetchone()
    return r[0] if r and r[0] in ALERTS else "off"


def teams_of(db, who: int) -> list[dict]:
    ensure(db)
    cols = ("team_id", "name", "short", "logo", "league", "record", "rule_id")
    return [dict(zip(cols, r)) for r in db.execute(
        f"SELECT {', '.join(cols)} FROM sport_teams WHERE who=? ORDER BY pos", (who,))]


def followed_ids(db, who: int | None) -> set[str]:
    if who is None:
        return set()
    try:
        return {r[0] for r in db.execute("SELECT team_id FROM sport_teams WHERE who=?", (who,))}
    except sqlite3.OperationalError:
        return set()


def prefs_json(db, who: int, img) -> dict:
    from . import today
    out = []
    for t in teams_of(db, who):
        rule = t["rule_id"]
        if rule is not None and not db.execute("SELECT 1 FROM autorecord_rules WHERE id=?", (rule,)).fetchone():
            rule = None
        out.append({"team_id": t["team_id"], "name": t["name"], "short": t["short"],
                    "logo": img(t["logo"]) if t["logo"] else "", "league": t["league"],
                    "league_name": today.competition_name(t["league"]) if t["league"] else "",
                    "record": bool(t["record"]), "rule_id": rule})
    return {"goal_alerts": alerts_of(db, who), "can_record": True, "teams": out}


def guide_words(name: str, short: str = "") -> tuple[str, list[str]]:
    """(guide_word, guide_words) for the autorecord rule: how the guide writes this club. Our own club lists
    (app/today.py) know the spellings of the guides; else ESPN's name (and its words without 'FC' etc.)."""
    from . import today
    from .fixtures import tokens
    lists = [today.EREDIVISIE, today.SUPER_LIG, today.EERSTE_DIVISIE, today.PREMIER_LEAGUE, today.LA_LIGA,
             today.SERIE_A, today.BUNDESLIGA, today.LIGUE_1]
    want, want_t = fold(name), tokens(name)
    for exact in (True, False):
        for lst in lists:
            for canon, variants in lst.items():
                for v in [canon, *variants]:
                    if (fold(v) == want) if exact else (tokens(v) and tokens(v) == want_t):
                        words = [canon] + [x for x in variants if x != canon and
                                           (len(x) >= 4 or fold(x) not in today._CAPS_ONLY)]
                        return canon, list(dict.fromkeys(words))
    core = " ".join(want_t)
    words = [name] + ([core] if core and core != want else [])
    return name, list(dict.fromkeys(w for w in words if w))


def _clean_team(t) -> dict | None:
    if not isinstance(t, dict):
        return None
    tid, name = str(t.get("team_id") or "").strip(), str(t.get("name") or "").strip()
    if not tid or not name or len(tid) > 20:
        return None
    return {"team_id": tid, "name": name[:80], "short": str(t.get("short") or "")[:12],
            "league": str(t.get("league") or "")[:40], "record": bool(t.get("record"))}


def save_prefs(db_path: str, who: int, viewer_id: int, alerts: str | None, teams: list[dict] | None) -> bool:
    """Saves the choice; returns True when the recording rules changed (the planner should run)."""
    db = ar.connect(db_path)
    try:
        ensure(db)
        if alerts is not None:
            db.execute("INSERT INTO sport_prefs (who, goal_alerts) VALUES (?,?) "
                       "ON CONFLICT(who) DO UPDATE SET goal_alerts=excluded.goal_alerts", (who, alerts))
        changed = False
        if teams is not None:
            known = team_index(db)
            old = {t["team_id"]: t for t in teams_of(db, who)}
            db.execute("DELETE FROM sport_teams WHERE who=?", (who,))
            for pos, t in enumerate(teams):
                k = known.get(t["team_id"]) or {}
                prev = old.get(t["team_id"]) or {}
                db.execute("INSERT INTO sport_teams (who, pos, team_id, name, short, logo, league, record, rule_id) "
                           "VALUES (?,?,?,?,?,?,?,?,?)",
                           (who, pos, t["team_id"], t["name"], t["short"] or k.get("short") or "",
                            k.get("logo") or prev.get("logo") or "", t["league"] or k.get("league") or prev.get("league") or "",
                            1 if t["record"] else 0, prev.get("rule_id")))
            changed = _sync_rules(db, who, viewer_id, old)
        db.commit()
        return changed
    finally:
        db.close()


def _rule_users(db, rule_id: int, but_who: int) -> int:
    return db.execute("SELECT COUNT(*) FROM sport_teams WHERE rule_id=? AND record=1 AND who<>?",
                      (rule_id, but_who)).fetchone()[0]


def _drop_rule(db, rule_id: int) -> None:
    """A rule this person no longer wants: gone when the app made it (and nobody else uses it); a rule made by
    hand is switched off."""
    row = db.execute("SELECT params FROM autorecord_rules WHERE id=?", (rule_id,)).fetchone()
    if not row:
        return
    ar.set_rule_enabled(db, rule_id, False)
    if json.loads(row[0] or "{}").get("made_by") == "sport":
        db.execute("DELETE FROM autorecord_log WHERE rule_id=?", (rule_id,))
        db.execute("DELETE FROM autorecord_rules WHERE id=?", (rule_id,))


def _sync_rules(db, who: int, viewer_id: int, old: dict[str, dict]) -> bool:
    changed = False
    now_rows = teams_of(db, who)
    wanted = {t["team_id"] for t in now_rows if t["record"]}
    for tid, t in old.items():                         # no longer recorded (or not followed): the rule goes
        rid = t.get("rule_id")
        if rid is not None and t.get("record") and tid not in wanted:
            changed = True
            if not _rule_users(db, rid, who):
                _drop_rule(db, rid)
    for pos, t in enumerate(now_rows):
        if not t["record"]:
            if t["rule_id"] is not None:
                db.execute("UPDATE sport_teams SET rule_id=NULL WHERE who=? AND team_id=?", (who, t["team_id"]))
            continue
        rule = None
        if t["rule_id"] is not None:
            rule = db.execute("SELECT * FROM autorecord_rules WHERE id=?", (t["rule_id"],)).fetchone()
        if rule is None:                               # the same team for this viewer already has a rule: share it
            for r in db.execute("SELECT * FROM autorecord_rules WHERE kind='team' AND viewer_id=?", (viewer_id,)):
                if str(json.loads(r["params"] or "{}").get("espn_team_id")) == t["team_id"]:
                    rule = r
                    break
        prio = TEAM_PRIORITY + pos
        if rule is None:
            word, words = guide_words(t["name"], t["short"])
            params = {"espn_team_id": t["team_id"], "guide_word": word, "guide_words": words, "made_by": "sport"}
            rid = db.execute(
                "INSERT INTO autorecord_rules (name, include_re, exclude_re, before_min, after_min, priority, "
                "viewer_id, enabled, created_at, kind, params) VALUES (?,?,?,?,?,?,?,1,?,'team',?)",
                (f"Sport: {t['name']}", "", "", 10, 20, prio, viewer_id, time.time(), json.dumps(params))).lastrowid
            changed = True
        else:
            rid = rule["id"]
            if rule["priority"] != prio or not rule["enabled"]:
                db.execute("UPDATE autorecord_rules SET priority=?, enabled=1 WHERE id=?", (prio, rid))
                changed = True
        db.execute("UPDATE sport_teams SET rule_id=? WHERE who=? AND team_id=?", (rid, who, t["team_id"]))
    return changed


# the planner after a change (tests replace RUN_PLANNER); one run at a time
RUN_PLANNER = ar.run
_PLANNER_LOCK = asyncio.Lock()


async def kick_planner(db_path: str) -> None:
    async with _PLANNER_LOCK:
        try:
            report = await asyncio.wait_for(asyncio.to_thread(RUN_PLANNER, db_path), timeout=180)
            logger.info("sport teams: planner ran (%d lines)", len(report or []))
        except Exception as exc:              # noqa: BLE001  (a failed run is retried by the timer)
            logger.warning("sport teams: planner failed: %s: %s", type(exc).__name__, exc)


# ---- the teams we know (search) --------------------------------------------------------------------------------------

_INDEX: dict = {"at": 0.0, "teams": {}}
INDEX_TTL = 600


def team_index(db) -> dict[str, dict]:
    """team id -> {team_id, name, short, logo, league (our id), slug}, from the cached tables and scoreboards.
    A club in a domestic league and in Europe gets its domestic league."""
    from . import sport
    if _INDEX["teams"] and time.time() - _INDEX["at"] < INDEX_TTL:
        return _INDEX["teams"]
    cid_of = dict(sport.LEAGUES)
    per_slug: dict[str, list[dict]] = {}
    try:
        rows = db.execute("SELECT key, json FROM sport_cache WHERE key LIKE 'st:%' OR key LIKE 'sb:%'").fetchall()
    except sqlite3.OperationalError:
        rows = []
    for key, js in rows:
        slug = key.split(":")[1]
        lst = per_slug.setdefault(slug, [])
        val = json.loads(js)
        if key.startswith("st:"):
            for g in val.get("groups") or []:
                for r in g.get("rows") or []:
                    lst.append({"team_id": r["team_id"], "name": r["team"], "short": r.get("short") or "",
                                "logo": r.get("logo") or ""})
        else:
            for m in val.get("matches") or []:
                for side in ("home", "away"):
                    t = m[side]
                    lst.append({"team_id": t["id"], "name": t["name"], "short": t.get("short") or "",
                                "logo": t.get("logo") or ""})
    out: dict[str, dict] = {}
    order = [s for s, _ in sport.LEAGUES if not s.startswith(("uefa.", "fifa."))] + \
            [s for s, _ in sport.LEAGUES if s.startswith(("uefa.", "fifa."))]
    for slug in order:
        for t in per_slug.get(slug) or []:
            if t["team_id"] and t["name"] and t["team_id"] not in out:
                out[t["team_id"]] = dict(t, league=cid_of[slug], slug=slug)
            elif t["team_id"] in out and not out[t["team_id"]]["logo"] and t["logo"]:
                out[t["team_id"]]["logo"] = t["logo"]
    _INDEX.update(at=time.time(), teams=out)
    return out


def search(db, who: int, q: str, img) -> list[dict]:
    from . import sport, today
    teams = team_index(db)
    mine = sport._wanted(db, who, False)
    rank_l = {cid: i for i, cid in enumerate(mine)}
    follow = followed_ids(db, who)
    qf = fold(q)
    hits = []
    for t in teams.values():
        in_mine = t["league"] in rank_l
        if not qf:
            if not in_mine:
                continue
            score = 0
        else:
            n, s = fold(t["name"]), fold(t["short"])
            if n.startswith(qf) or s.startswith(qf):
                score = 0
            elif any(w.startswith(qf) for w in n.split()):
                score = 1
            elif qf in n:
                score = 2
            else:
                continue
        hits.append((score, rank_l.get(t["league"], 99), fold(t["name"]), t))
    hits.sort(key=lambda x: x[:3])
    out = [{"team_id": t["team_id"], "name": t["name"], "short": t["short"], "logo": img(t["logo"]) if t["logo"] else "",
            "league": t["league"], "league_name": today.competition_name(t["league"]),
            "followed": t["team_id"] in follow} for *_, t in hits]
    return out[:20] if qf else out[:200]


# ---- goals -----------------------------------------------------------------------------------------------------------

_SCORES: dict[str, tuple[int, int]] = {}         # match id -> the last score seen (in memory: cold after a restart)


def seen_scores(slug: str, value: dict, now: float | None = None) -> list[dict]:
    """A scoreboard was fetched: the goals since the last look (rows for sport_goals)."""
    now = now or time.time()
    out = []
    for m in value.get("matches") or []:
        h, a = m["home"].get("score"), m["away"].get("score")
        if m["state"] == "pre":
            _SCORES[m["id"]] = (0, 0)
            continue
        if h is None or a is None:
            continue
        prev = _SCORES.get(m["id"])
        _SCORES[m["id"]] = (h, a)
        if prev is None or m["state"] != "in":
            continue
        info = {"home": {k: m["home"].get(k) or "" for k in ("id", "name", "short", "logo")},
                "away": {k: m["away"].get(k) or "" for k in ("id", "name", "short", "logo")}}
        hs, as_ = prev
        for side, new in (("home", h), ("away", a)):
            old = hs if side == "home" else as_
            if new <= old:
                continue
            scorers = [g for g in m.get("goals") or [] if g.get("team") == side][old:new]
            for i in range(new - old):
                g = scorers[i] if i < len(scorers) else {}
                if side == "home":
                    hs += 1
                else:
                    as_ += 1
                out.append({"match_id": m["id"], "slug": slug, "at": now, "side": side, "home_score": hs,
                            "away_score": as_, "minute": g.get("minute") or "", "player": g.get("player") or "",
                            "match_json": json.dumps(info)})
    if len(_SCORES) > 5000:
        _SCORES.clear()
    return out


def store_goals(db, goals: list[dict]) -> None:
    ensure(db)
    db.executemany("INSERT INTO sport_goals (match_id, slug, at, side, home_score, away_score, minute, player, "
                   "match_json) VALUES (:match_id, :slug, :at, :side, :home_score, :away_score, :minute, :player, "
                   ":match_json)", goals)
    db.execute("DELETE FROM sport_goals WHERE at < ?", (time.time() - GOAL_KEEP,))
    db.commit()


def goals_for(db, who: int, viewer_id: int, allowed: list[int], since: float, now: float, img) -> dict:
    from . import sport, today
    ensure(db)
    setting = alerts_of(db, who)
    out = {"now": now, "goal_alerts": setting, "goals": []}
    if setting == "off":
        return out
    rows = [dict(r) for r in db.execute("SELECT * FROM sport_goals WHERE at > ? ORDER BY at, id",
                                        (max(since, now - GOAL_WINDOW),))]
    if not rows:
        return out
    follow = followed_ids(db, who)
    wanted = set(sport._wanted(db, who, False))
    cid_of = dict(sport.LEAGUES)
    spoil: dict[str, bool] = {}
    for r in rows:
        info = json.loads(r["match_json"] or "{}")
        home, away = info.get("home") or {}, info.get("away") or {}
        mine = home.get("id") in follow or away.get("id") in follow
        cid = cid_of.get(r["slug"], "")
        if not mine and (setting == "teams" or cid not in wanted):
            continue
        if r["match_id"] not in spoil:
            m = sport.find_match(db, r["match_id"])
            if m:
                sport.link_channels(db, allowed, [m], viewer_id)
                mark(db, who, [m])
            spoil[r["match_id"]] = bool(m and m.get("spoiler"))
        for t in (home, away):
            if t.get("logo"):
                t["logo"] = img(t["logo"])
        out["goals"].append({"id": r["id"], "match_id": r["match_id"], "at": r["at"], "side": r["side"],
                             "minute": r["minute"], "player": r["player"], "home": home, "away": away,
                             "home_score": r["home_score"], "away_score": r["away_score"],
                             "league": today.competition_name(cid) if cid else "", "league_id": cid,
                             "mine": mine, "spoiler": spoil[r["match_id"]]})
    return out


# ---- spoilers --------------------------------------------------------------------------------------------------------

def find_recording(recs: list[dict], auto_ids: set[int], channel_ids, kickoff: float, home: str, away: str) -> dict | None:
    """The recording of a match: one the planner made for its guide programme, or one on its channel that overlaps
    the kickoff and has a team in the title."""
    from .fixtures import same_team
    ids = set(channel_ids)
    for r in recs:
        if r["id"] in auto_ids:
            return r
    for r in recs:
        if r["channel_id"] in ids and r["start_at"] < kickoff + REC_AFTER and r["end_at"] > kickoff - REC_BEFORE \
                and r["end_at"] > kickoff and (same_team(r.get("title") or "", home) or same_team(r.get("title") or "", away)):
            return r
    return None


def watched(db, who: int, rec_ids: list[int]) -> set[int]:
    if not rec_ids:
        return set()
    q = ",".join("?" * len(rec_ids))
    try:
        rows = db.execute(f"SELECT recording_id, position_s, duration_s, watched FROM app_progress "
                          f"WHERE account_id=? AND recording_id IN ({q})", (who, *rec_ids)).fetchall()
    except sqlite3.OperationalError:
        return set()
    return {r[0] for r in rows if r[3] or (r[2] and r[1] >= WATCHED_SHARE * r[2])}


def revealed(db, who: int, match_ids: list[str]) -> set[str]:
    if not match_ids:
        return set()
    try:
        q = ",".join("?" * len(match_ids))
        return {r[0] for r in db.execute(f"SELECT match_id FROM sport_revealed WHERE who=? AND match_id IN ({q})",
                                         (who, *match_ids))}
    except sqlite3.OperationalError:
        return set()


def reveal(db, who: int, match_id: str) -> None:
    ensure(db)
    db.execute("INSERT OR REPLACE INTO sport_revealed (who, match_id, at) VALUES (?,?,?)", (who, match_id, time.time()))
    db.execute("DELETE FROM sport_revealed WHERE at < ?", (time.time() - 60 * 86400,))
    db.commit()


def mark(db, who: int | None, matches: list[dict]) -> None:
    """"mine" (a followed team plays) and "spoiler" (an unwatched recording of it) on every match; the matches
    went through sport.link_channels (it puts "recording" on them)."""
    follow = followed_ids(db, who)
    rec_ids = [m["recording"]["id"] for m in matches if m.get("recording")]
    seen = watched(db, who, rec_ids) if who is not None else set()
    shown = revealed(db, who, [m["id"] for m in matches if m.get("recording")]) if who is not None else set()
    for m in matches:
        m["mine"] = m["home"].get("id") in follow or m["away"].get("id") in follow
        rec = m.get("recording")
        m["spoiler"] = bool(who is not None and rec and rec["id"] not in seen and m["id"] not in shown)


# ---- the App API -----------------------------------------------------------------------------------------------------

async def app_prefs_get(request: web.Request) -> web.Response:
    from .app_api import _db_path, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    who = _who(request)
    return web.json_response(await _run(db_path, lambda db: prefs_json(db, who, lambda u: _img_url(public, db_path, u))))


async def app_prefs_put(request: web.Request) -> web.Response:
    from .app_api import _db_path, _error, _img_url, _public_url, _run, _who
    try:
        body = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    if not isinstance(body, dict):
        return _error("VALIDATION_ERROR", "An object is required", 422)
    alerts = body.get("goal_alerts")
    if alerts is not None and alerts not in ALERTS:
        return _error("VALIDATION_ERROR", "goal_alerts must be off, teams or all", 422)
    teams = None
    if "teams" in body:
        raw = body["teams"]
        if not isinstance(raw, list):
            return _error("VALIDATION_ERROR", "teams must be a list", 422)
        if len(raw) > MAX_TEAMS:
            return _error("VALIDATION_ERROR", f"At most {MAX_TEAMS} teams", 422)
        teams = []
        for t in raw:
            c = _clean_team(t)
            if c is None:
                return _error("VALIDATION_ERROR", "Every team needs team_id and name", 422)
            if c["team_id"] not in {x["team_id"] for x in teams}:
                teams.append(c)
    db_path = _db_path(request)
    who = _who(request)
    changed = await asyncio.to_thread(save_prefs, db_path, who, int(request["viewer"]["id"]), alerts, teams)
    if changed:
        asyncio.get_running_loop().create_task(kick_planner(db_path))
    public = await _public_url(request)
    return web.json_response(await _run(db_path, lambda db: prefs_json(db, who, lambda u: _img_url(public, db_path, u))))


async def app_team_search(request: web.Request) -> web.Response:
    from .app_api import _db_path, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    who = _who(request)
    q = (request.query.get("q") or "").strip()[:60]
    return web.json_response({"items": await _run(db_path, search, who, q, lambda u: _img_url(public, db_path, u))})


async def app_goals(request: web.Request) -> web.Response:
    from .app_api import _allowed_ids, _db_path, _float, _img_url, _public_url, _run, _who
    db_path = _db_path(request)
    public = await _public_url(request)
    who, allowed, vid = _who(request), _allowed_ids(request["viewer"]), request["viewer"]["id"]
    since = _float(request.query.get("since"), 0.0) or 0.0

    def go(db):
        db.row_factory = sqlite3.Row
        return goals_for(db, who, vid, allowed, since, time.time(), lambda u: _img_url(public, db_path, u))
    return web.json_response(await _run(db_path, go))


def routes(r) -> None:
    r.add_get("/sport/prefs", app_prefs_get)
    r.add_put("/sport/prefs", app_prefs_put)
    r.add_get("/sport/teams/search", app_team_search)
    r.add_get("/sport/goals", app_goals)
