"""Sport per person (app/sport_follow.py, docs/API_DEC12.md A-C): goal alerts, followed teams and their recording
rules, no spoilers for a match you recorded."""

import copy
import datetime as dt
import json
import time

import pytest

from app import sport, sport_follow
from tests.test_sport import AJAX_UTRECHT, SB, ST
from tests.test_today import API, H, add_channel, add_prog, app, db  # noqa: F401  (the fixture)

KO = dt.datetime(2026, 12, 6, 13, 30, tzinfo=dt.timezone.utc).timestamp()      # Ajax - FC Utrecht


@pytest.fixture(autouse=True)
def _clean(monkeypatch):
    sport_follow._SCORES.clear()
    sport_follow._INDEX.update(at=0.0, teams={})
    runs = []
    monkeypatch.setattr(sport_follow, "RUN_PLANNER", lambda path: runs.append(path) or [])
    yield runs


def live_board(h, a, goals=(), state="in"):
    sb = sport.parse_scoreboard(copy.deepcopy(SB))
    m = next(x for x in sb["matches"] if x["id"] == AJAX_UTRECHT)
    m.update(state=state)
    m["home"]["score"], m["away"]["score"] = h, a
    m["goals"] = [{"team": t, "minute": mi, "player": p, "own_goal": False, "penalty": False} for t, mi, p in goals]
    return sb


# ---- A. goals ------------------------------------------------------------------------------------------------------

def test_goals_are_found_when_the_score_goes_up_but_not_from_a_cold_cache():
    assert sport_follow.seen_scores("ned.1", live_board(1, 0, [("home", "12'", "Weghorst")])) == []   # first look
    assert sport_follow.seen_scores("ned.1", live_board(1, 0, [("home", "12'", "Weghorst")])) == []   # same score
    got = sport_follow.seen_scores("ned.1", live_board(3, 1, [("home", "12'", "Weghorst"), ("away", "30'", "Haller"),
                                                              ("home", "44'", "Taylor"), ("home", "45'", "Berghuis")]))
    assert [(g["side"], g["home_score"], g["away_score"], g["minute"], g["player"]) for g in got] == [
        ("home", 2, 0, "44'", "Taylor"), ("home", 3, 0, "45'", "Berghuis"), ("away", 3, 1, "30'", "Haller")]
    # a match seen before kickoff: the first goal counts
    sport_follow._SCORES.clear()
    sport_follow.seen_scores("ned.1", live_board(None, None, state="pre"))
    assert len(sport_follow.seen_scores("ned.1", live_board(1, 0))) == 1
    # a disallowed goal (score down) and a finished match: nothing
    assert sport_follow.seen_scores("ned.1", live_board(0, 0)) == []
    assert sport_follow.seen_scores("ned.1", live_board(2, 0, state="post")) == []


async def test_goal_alerts_per_setting(app):
    client, stores, data, token = app
    d = db(stores)
    sport.put(d, "sb:ned.1:20261206", sport.parse_scoreboard(SB))
    sport_follow.seen_scores("ned.1", live_board(0, 0))
    sport_follow.store_goals(d, sport_follow.seen_scores("ned.1", live_board(1, 0, [("home", "39'", "Arokodare")])))
    body = await (await client.get(f"{API}/sport/goals?since=0", headers=H(token))).json()
    assert body["goal_alerts"] == "off" and body["goals"] == [] and body["now"] > 0      # the default
    await client.put(f"{API}/sport/prefs", json={"goal_alerts": "teams"}, headers=H(token))
    assert (await (await client.get(f"{API}/sport/goals", headers=H(token))).json())["goals"] == []   # no teams
    await client.put(f"{API}/sport/prefs", json={"goal_alerts": "all"}, headers=H(token))
    g = (await (await client.get(f"{API}/sport/goals", headers=H(token))).json())["goals"]
    assert len(g) == 1 and g[0]["match_id"] == AJAX_UTRECHT and g[0]["side"] == "home"
    assert (g[0]["home_score"], g[0]["away_score"], g[0]["player"], g[0]["minute"]) == (1, 0, "Arokodare", "39'")
    assert g[0]["home"]["name"] == "Ajax Amsterdam" and "/img/" in g[0]["home"]["logo"]
    assert g[0]["league"] == "Eredivisie" and g[0]["league_id"] == "eredivisie"
    assert g[0]["mine"] is False and g[0]["spoiler"] is False
    # "teams": only the matches of a followed team
    await client.put(f"{API}/sport/prefs", json={"goal_alerts": "teams", "teams": [{"team_id": "139", "name": "Ajax"}]},
                     headers=H(token))
    g = (await (await client.get(f"{API}/sport/goals", headers=H(token))).json())["goals"]
    assert len(g) == 1 and g[0]["mine"] is True
    # since: only newer goals; older than 10 minutes: gone
    assert (await (await client.get(f"{API}/sport/goals?since={g[0]['at']}", headers=H(token))).json())["goals"] == []
    d.execute("UPDATE sport_goals SET at=at-700")
    d.commit()
    assert (await (await client.get(f"{API}/sport/goals", headers=H(token))).json())["goals"] == []


# ---- B. followed teams ---------------------------------------------------------------------------------------------

async def test_team_search_from_the_cached_tables(app):
    client, stores, data, token = app
    d = db(stores)
    sport.put(d, "st:ned.1", sport.parse_standings(ST))
    sport.put(d, "sb:ned.1:20261206", sport.parse_scoreboard(SB))
    sport.put(d, "sb:uefa.champions:20261209", {"matches": [dict(sport.parse_scoreboard(SB)["matches"][0])]})
    items = (await (await client.get(f"{API}/sport/teams/search?q=psv", headers=H(token))).json())["items"]
    assert items[0] == {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "logo": items[0]["logo"],
                        "league": "eredivisie", "league_name": "Eredivisie", "followed": False}
    heer = (await (await client.get(f"{API}/sport/teams/search?q=heeren", headers=H(token))).json())["items"]
    assert heer[0]["league"] == "eredivisie"                           # its own league, not the Champions League
    every = (await (await client.get(f"{API}/sport/teams/search?q=", headers=H(token))).json())["items"]
    assert len(every) >= 18 and len(every) <= 200
    assert len((await (await client.get(f"{API}/sport/teams/search?q=a", headers=H(token))).json())["items"]) <= 20


async def test_followed_teams_make_recording_rules_in_priority_order(app, _clean):
    client, stores, data, token = app
    d = db(stores)
    sport.put(d, "st:ned.1", sport.parse_standings(ST))
    body = {"goal_alerts": "teams", "teams": [
        {"team_id": "148", "name": "PSV Eindhoven", "short": "PSV", "league": "eredivisie", "record": True},
        {"team_id": "432", "name": "Galatasaray", "short": "GS", "league": "super lig", "record": True},
        {"team_id": "139", "name": "Ajax Amsterdam", "record": False}]}
    r = await client.put(f"{API}/sport/prefs", json=body, headers=H(token))
    out = await r.json()
    assert r.status == 200 and out["goal_alerts"] == "teams" and out["can_record"] is True
    assert [(t["team_id"], t["record"], t["rule_id"] is not None) for t in out["teams"]] == \
        [("148", True, True), ("432", True, True), ("139", False, False)]
    assert out["teams"][0]["league_name"] == "Eredivisie" and "/img/" in out["teams"][0]["logo"]   # logo from the table
    rules = {r["id"]: dict(r) for r in d.execute("SELECT * FROM autorecord_rules")}
    psv, gala = rules[out["teams"][0]["rule_id"]], rules[out["teams"][1]["rule_id"]]
    assert (psv["kind"], psv["priority"], psv["viewer_id"], psv["enabled"]) == ("team", 30, data["viewer"]["id"], 1)
    assert json.loads(psv["params"]) == {"espn_team_id": "148", "guide_word": "PSV",
                                         "guide_words": ["PSV", "PSV Eindhoven"], "made_by": "sport"}
    assert gala["priority"] == 31 and json.loads(gala["params"])["guide_word"] == "Galatasaray"
    for _ in range(20):                       # the planner runs after the change (in the background)
        if _clean:
            break
        await __import__("asyncio").sleep(0.05)
    assert _clean
    # reorder: Galatasaray first now
    body["teams"] = [body["teams"][1], body["teams"][0]]
    out = await (await client.put(f"{API}/sport/prefs", json=body, headers=H(token))).json()
    prio = {r["id"]: r["priority"] for r in d.execute("SELECT id, priority FROM autorecord_rules")}
    assert prio[out["teams"][0]["rule_id"]] == 30 and prio[out["teams"][1]["rule_id"]] == 31
    # a planned recording of PSV goes with the rule
    psv_rule = out["teams"][1]["rule_id"]
    rec = await stores["recordings"].create(data["viewer"]["id"], data["channels"][0]["id"], "PSV - Ajax",
                                            time.time() + 3600, time.time() + 9000, "UTC")
    d.execute("INSERT INTO autorecord_log (rule_id, match_key, first_air_at, recording_id, state, created_at) "
              "VALUES (?, 'k', 0, ?, 'scheduled', 0)", (psv_rule, rec["id"]))
    d.commit()
    out = await (await client.put(f"{API}/sport/prefs", json={"teams": [body["teams"][0]]}, headers=H(token))).json()
    assert [t["team_id"] for t in out["teams"]] == ["432"] and out["goal_alerts"] == "teams"
    assert not d.execute("SELECT 1 FROM autorecord_rules WHERE id=?", (psv_rule,)).fetchone()
    assert not d.execute("SELECT 1 FROM recordings WHERE id=?", (rec["id"],)).fetchone()
    # record off: the rule goes, the team stays
    out = await (await client.put(f"{API}/sport/prefs", json={"teams": [dict(body["teams"][0], record=False)]},
                                  headers=H(token))).json()
    assert out["teams"][0]["rule_id"] is None and d.execute("SELECT COUNT(*) FROM autorecord_rules").fetchone()[0] == 0
    got = await (await client.get(f"{API}/sport/prefs", headers=H(token))).json()
    assert got["teams"][0]["team_id"] == "432" and got["teams"][0]["record"] is False


async def test_a_hand_made_team_rule_is_taken_over_and_only_switched_off(app):
    client, stores, data, token = app
    d = db(stores)
    sport_follow.ar.connect(stores["recordings"].path).close()
    rid = d.execute("INSERT INTO autorecord_rules (name, include_re, priority, viewer_id, created_at, kind, params) "
                    "VALUES ('PSV live', '', 20, ?, 0, 'team', ?)",
                    (data["viewer"]["id"], json.dumps({"espn_team_id": "148", "guide_word": "PSV"}))).lastrowid
    d.commit()
    out = await (await client.put(f"{API}/sport/prefs", json={"teams": [{"team_id": "148", "name": "PSV", "record": True}]},
                                  headers=H(token))).json()
    assert out["teams"][0]["rule_id"] == rid
    assert tuple(d.execute("SELECT priority, enabled FROM autorecord_rules WHERE id=?", (rid,)).fetchone()) == (30, 1)
    await client.put(f"{API}/sport/prefs", json={"teams": []}, headers=H(token))
    assert tuple(d.execute("SELECT enabled FROM autorecord_rules WHERE id=?", (rid,)).fetchone()) == (0,)


async def test_prefs_validation(app):
    client, stores, data, token = app
    for body in ({"goal_alerts": "loud"}, {"teams": "PSV"}, {"teams": [{"team_id": "1"}]},
                 {"teams": [{"team_id": str(i), "name": "x"} for i in range(21)]}):
        assert (await client.put(f"{API}/sport/prefs", json=body, headers=H(token))).status == 422, body


def test_guide_words_from_our_club_lists():
    assert sport_follow.guide_words("PSV Eindhoven") == ("PSV", ["PSV", "PSV Eindhoven"])
    assert sport_follow.guide_words("Fenerbahce SK")[0] == "Fenerbahçe"
    assert "GS" not in sport_follow.guide_words("Galatasaray")[1]         # too short to look for alone
    assert sport_follow.guide_words("Club Brugge") == ("Club Brugge", ["Club Brugge", "brugge"])


# ---- C. mine and spoilers ------------------------------------------------------------------------------------------

async def _recorded_match(stores, data, title="Eredivisie: Ajax - FC Utrecht"):
    d = db(stores)
    sport.put(d, "sb:ned.1:20261206", sport.parse_scoreboard(SB))
    sport.put(d, "st:ned.1", sport.parse_standings(ST))
    ch = add_channel(d, "NL: ESPN 1 HD", "Netherland - Sports")
    add_prog(d, ch, KO - 15 * 60, KO + 2 * 3600, "Ajax - FC Utrecht")
    rec = await stores["recordings"].create(data["viewer"]["id"], ch, title, KO - 25 * 60, KO + 2 * 3600 + 1200, "UTC")
    await stores["recordings"].update(rec["id"], status="completed")
    return d, rec


async def test_a_recorded_match_is_a_spoiler_until_the_match_page_is_opened(app, monkeypatch):
    from app import today
    client, stores, data, token = app
    d, rec = await _recorded_match(stores, data)
    await client.put(f"{API}/sport/prefs", json={"teams": [{"team_id": "153", "name": "FC Utrecht"}]}, headers=H(token))
    day = await (await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))).json()
    ms = {m["id"]: m for lg in day["leagues"] for m in lg["matches"]}
    m = ms[AJAX_UTRECHT]
    assert m["recording"] == {"id": rec["id"], "state": "completed", "watchable": True}
    assert m["spoiler"] is True and m["mine"] is True
    assert all(not x["spoiler"] and not x["mine"] for k, x in ms.items() if k != AJAX_UTRECHT)
    # Today's games say the same
    monkeypatch.setattr(today, "_clock", lambda: KO + 4 * 3600)
    games = (await (await client.get(f"{API}/today", headers=H(token))).json())["games"]
    tm = next(x for lg in games for x in lg["matches"] if x["id"] == AJAX_UTRECHT)
    assert tm["spoiler"] is True and tm["mine"] is True
    # the table: a spoiler match is in it (the table counts the matches of yesterday, today and tomorrow)
    monkeypatch.setattr(today, "_clock", lambda: KO + 3600)
    t = await (await client.get(f"{API}/sport/table/eredivisie", headers=H(token))).json()
    assert t["spoiler"] is True and t["spoiler_matches"] == [AJAX_UTRECHT]
    # peeking does not reveal; opening the page does
    p = await (await client.get(f"{API}/sport/match/{AJAX_UTRECHT}?reveal=0", headers=H(token))).json()
    assert p["spoiler"] is True and p["was_spoiler"] is False and p["recording"]["watchable"] is True
    p = await (await client.get(f"{API}/sport/match/{AJAX_UTRECHT}", headers=H(token))).json()
    assert p["spoiler"] is False and p["was_spoiler"] is True and p["mine"] is True
    p = await (await client.get(f"{API}/sport/match/{AJAX_UTRECHT}", headers=H(token))).json()
    assert p["was_spoiler"] is False
    day = await (await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))).json()
    assert not next(x for lg in day["leagues"] for x in lg["matches"] if x["id"] == AJAX_UTRECHT)["spoiler"]
    t = await (await client.get(f"{API}/sport/table/eredivisie", headers=H(token))).json()
    assert t["spoiler"] is False and t["spoiler_matches"] == []


async def test_watching_the_recording_ends_the_spoiler(app):
    client, stores, data, token = app
    d, rec = await _recorded_match(stores, data)

    async def spoiler():
        day = await (await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))).json()
        return next(x for lg in day["leagues"] for x in lg["matches"] if x["id"] == AJAX_UTRECHT)["spoiler"]
    assert await spoiler() is True
    await client.put(f"{API}/progress/{rec['id']}", json={"position_s": 1000, "duration_s": 9000}, headers=H(token))
    assert await spoiler() is True
    await client.put(f"{API}/progress/{rec['id']}", json={"position_s": 7800, "duration_s": 9000}, headers=H(token))
    assert await spoiler() is False


async def test_a_recording_of_something_else_on_that_channel_is_no_spoiler(app):
    client, stores, data, token = app
    await _recorded_match(stores, data, title="Studio Voetbal")
    day = await (await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))).json()
    m = next(x for lg in day["leagues"] for x in lg["matches"] if x["id"] == AJAX_UTRECHT)
    assert m["recording"] is None and m["spoiler"] is False


async def test_a_recording_the_planner_made_for_the_programme_counts_whatever_its_title(app):
    client, stores, data, token = app
    d, rec = await _recorded_match(stores, data, title="Sport: part 1")
    sport_follow.ar.connect(stores["recordings"].path).close()
    pid = d.execute("SELECT id FROM epg_programs WHERE title='Ajax - FC Utrecht'").fetchone()[0]
    d.execute("INSERT INTO autorecord_log (rule_id, match_key, first_air_at, program_id, recording_id, state, created_at) "
              "VALUES (1, 'k', ?, ?, ?, 'scheduled', 0)", (KO, pid, rec["id"]))
    d.commit()
    day = await (await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))).json()
    m = next(x for lg in day["leagues"] for x in lg["matches"] if x["id"] == AJAX_UTRECHT)
    assert m["recording"]["id"] == rec["id"] and m["spoiler"] is True


async def test_a_goal_in_a_recorded_match_is_a_spoiler(app):
    client, stores, data, token = app
    d, rec = await _recorded_match(stores, data)
    await client.put(f"{API}/sport/prefs", json={"goal_alerts": "all"}, headers=H(token))
    sport_follow.seen_scores("ned.1", live_board(0, 0))
    sport_follow.store_goals(d, sport_follow.seen_scores("ned.1", live_board(1, 0)))
    g = (await (await client.get(f"{API}/sport/goals", headers=H(token))).json())["goals"]
    assert len(g) == 1 and g[0]["spoiler"] is True
