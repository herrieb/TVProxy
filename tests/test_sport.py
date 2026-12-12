"""Sport (app/sport.py): matches per league and day with the channel, live standings, the match page.
The ESPN answers in tests/fixtures/espn_*.json are real ones (Eredivisie, 6 Dec 2026), made smaller."""

import datetime as dt
import json
from pathlib import Path

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from app import sport
from tests.test_today import API, H, add_channel, add_prog, app, db  # noqa: F401  (the fixture)

FIX = Path(__file__).parent / "fixtures"
SB = json.loads((FIX / "espn_scoreboard.json").read_text())
ST = json.loads((FIX / "espn_standings.json").read_text())
SM = json.loads((FIX / "espn_summary.json").read_text())
AJAX_UTRECHT = "401875528"
DAY = dt.date(2026, 12, 6)


def test_scoreboard_matches_scores_and_goals():
    sb = sport.parse_scoreboard(SB)
    assert sb["name"] == "Dutch Eredivisie" and len(sb["matches"]) == 4
    m = next(x for x in sb["matches"] if x["id"] == AJAX_UTRECHT)
    assert (m["home"]["name"], m["away"]["name"]) == ("Ajax Amsterdam", "FC Utrecht")
    assert (m["home"]["score"], m["away"]["score"]) == (4, 0) and m["state"] == "post" and m["status"] == "FT"
    assert m["home"]["logo"].endswith("/139.png") and m["home"]["short"] == "AJA"
    assert [g["minute"] for g in m["goals"]][:3] == ["39'", "45'", "66'"] and all(g["team"] == "home" for g in m["goals"])
    assert m["venue"] == "Johan Cruijff Arena"


def test_standings_with_zones():
    st = sport.parse_standings(ST)
    rows = st["groups"][0]["rows"]
    assert len(rows) == 18 and rows[0]["team"] == "PSV Eindhoven" and rows[0]["rank"] == 1
    assert rows[0]["points"] == 35 and rows[0]["played"] == 15 and rows[0]["gf"] == 50
    assert rows[0]["zone"]["label"] == "Champions League"


def test_summary_everything_for_the_match_page():
    s = sport.parse_summary(SM)
    goals = [e for e in s["events"] if e["kind"] in ("goal", "penalty", "own_goal")]
    assert len(goals) == 4 and goals[0] == {"minute": "39'", "kind": "goal", "team": "home",
                                             "player": "Tolu Arokodare", "other": "Youri Baas"}
    assert any(e["kind"] == "sub" and e["team"] == "away" for e in s["events"])
    poss = next(x for x in s["stats"] if x["key"] == "possessionPct")
    assert (poss["home"], poss["away"], poss["pct"]) == (62, 38, True)
    assert next(x for x in s["stats"] if x["key"] == "passPct")["home"] == 90
    home = next(x for x in s["lineups"] if x["team"] == "home")
    assert home["formation"] == "4-3-3" and len(home["starters"]) == 11 and home["starters"][0]["place"] == 1
    assert len(s["form"]["home"]) == 5 and s["form"]["home"][0]["result"] in "WDL"
    assert s["h2h"]["summary"] == "UTR leads series 3-1-1" and s["h2h"]["games"]
    assert s["venue"] == "Johan Cruijff Arena" and s["attendance"] == 53426
    o = s["odds"]
    assert o and o["home"] > 60 and 98 <= o["home"] + o["draw"] + o["away"] <= 102
    assert s["leaders"] and s["commentary"]


def row(tid, team, rank, pts, played=10, gf=20, ga=10):
    return {"team_id": tid, "team": team, "short": team[:3].upper(), "logo": "", "rank": rank, "played": played,
            "won": 0, "drawn": 0, "lost": 0, "gf": gf, "ga": ga, "points": pts, "zone": None}


def live(hid, aid, hs, as_, state="in"):
    return {"id": "1", "state": state, "clock": "67'", "kickoff": 0,
            "home": {"id": hid, "name": hid, "short": hid.upper(), "score": hs},
            "away": {"id": aid, "name": aid, "short": aid.upper(), "score": as_}}


def test_live_table_moves_teams():
    table = {"groups": [{"name": "", "rows": [row("a", "Alpha", 1, 30), row("b", "Beta", 2, 29), row("c", "Gamma", 3, 28)]}]}
    t = sport.live_table(table, [live("c", "a", 2, 0)])            # Gamma beats Alpha now
    rows = t["groups"][0]["rows"]
    assert t["live"] and [r["team"] for r in rows] == ["Gamma", "Alpha", "Beta"]
    assert rows[0]["move"] == 2 and rows[0]["points"] == 31 and rows[0]["live"]["score"] == "2-0"
    assert rows[1]["live"]["result"] == "L" and rows[2]["move"] == -1 and rows[2]["live"] is None
    t2 = sport.live_table(table, [live("c", "a", 2, 0, state="post")])    # over: ESPN's table has it
    assert not t2["live"] and [r["team"] for r in t2["groups"][0]["rows"]] == ["Alpha", "Beta", "Gamma"]


def test_prediction_favours_the_better_team():
    rows = [row("a", "Strong", 1, 35, 15, 50, 10), row("b", "Weak", 18, 8, 15, 12, 40)] + \
           [row(str(i), f"T{i}", i, 20, 15, 22, 22) for i in range(2, 18)]
    p = sport.predict(rows[0], rows[1], rows)
    assert p["home"] > 70 and p["away"] < 10 and p["score"][0] > p["score"][2]
    assert 98 <= p["home"] + p["draw"] + p["away"] <= 102


@pytest.fixture
async def espn(monkeypatch):
    asked = []

    async def scoreboard(request):
        asked.append(("sb", request.match_info["slug"], request.query.get("dates")))
        return web.json_response(SB if request.match_info["slug"] == "ned.1" else {"events": []})

    async def standings(request):
        asked.append(("st", request.match_info["slug"]))
        return web.json_response(ST if request.match_info["slug"] == "ned.1" else {"children": []})

    async def summary(request):
        asked.append(("sm", request.query.get("event")))
        return web.json_response(SM)
    srv = web.Application()
    srv.router.add_get("/site/{slug}/scoreboard", scoreboard)
    srv.router.add_get("/site/{slug}/summary", summary)
    srv.router.add_get("/v2/{slug}/standings", standings)
    server = TestServer(srv)
    await server.start_server()
    base = str(server.make_url("")).rstrip("/")
    monkeypatch.setattr(sport, "API", base + "/site")
    monkeypatch.setattr(sport, "STANDINGS_API", base + "/v2")
    yield asked
    await server.close()


async def test_refresh_fetches_what_is_due_and_not_again(app, espn):
    client, stores, data, token = app
    path = stores["recordings"].path
    n = await sport.refresh(path, limit=500)
    leagues_x_days = len(sport.LEAGUES) * (sport.DAYS_BACK + sport.DAYS_AHEAD + 1)
    assert n == leagues_x_days + len(sport.TABLE_LEAGUES)
    espn.clear()
    assert await sport.refresh(path, limit=500) == 0 and not espn          # all fresh


async def test_day_table_and_match_page(app, espn):
    client, stores, data, token = app
    d = db(stores)
    sport.put(d, "sb:ned.1:20261206", sport.parse_scoreboard(SB))
    sport.put(d, "st:ned.1", sport.parse_standings(ST))
    ch = add_channel(d, "NL: ESPN 1 HD", "Netherland - Sports")
    ko = dt.datetime(2026, 12, 6, 13, 30, tzinfo=dt.timezone.utc).timestamp()
    add_prog(d, ch, ko - 15 * 60, ko + 2 * 3600, "Ajax - FC Utrecht")
    add_prog(d, ch, ko + 6 * 3600, ko + 8 * 3600, "Ajax - FC Utrecht")       # a rerun in the evening: not the link
    r = await client.get(f"{API}/sport/day?date=2026-12-06", headers=H(token))
    body = await r.json()
    assert r.status == 200 and body["date"] == "2026-12-06" and len(body["days"]) == 8
    ere = next(lg for lg in body["leagues"] if lg["id"] == "eredivisie")
    assert ere["name"] == "Eredivisie" and ere["table"] and len(ere["matches"]) == 4
    m = next(x for x in ere["matches"] if x["id"] == AJAX_UTRECHT)
    assert m["channels"] and m["channels"][0]["name"] == "NL: ESPN 1 HD" and m["program_id"]
    assert m["channels"][0]["start"] == ko - 15 * 60
    assert "/img/" in m["home"]["logo"]
    others = [x for x in ere["matches"] if x["id"] != AJAX_UTRECHT]
    assert all(not x["channels"] for x in others)                          # not in the guide: no channel
    t = await (await client.get(f"{API}/sport/table/eredivisie", headers=H(token))).json()
    assert t["groups"][0]["rows"][0]["team"] == "PSV Eindhoven" and t["live"] is False
    assert (await client.get(f"{API}/sport/table/knvb%20beker", headers=H(token))).status == 404
    sport.put(d, "st:tur.1", sport.parse_standings(ST))                    # a name with a space: "super lig"
    for name in ("super%20lig", "super+lig"):                                # Android sent "+" for the space
        r = await client.get(f"{API}/sport/table/{name}", headers=H(token))
        assert r.status == 200 and (await r.json())["groups"][0]["rows"], name
    page = await (await client.get(f"{API}/sport/match/{AJAX_UTRECHT}?lang=nl", headers=H(token))).json()
    assert page["home"]["name"] == "Ajax Amsterdam" and page["league_name"] == "Eredivisie"
    assert page["details"]["lineups"] and page["details"]["stats"] and page["channels"]
    assert page["table_rows"]["home"]["team"] == "Ajax Amsterdam" and page["prediction"]
    assert page["facts"] and all(isinstance(f, str) for f in page["facts"])
    assert any("punten verschil" in f for f in page["facts"])               # in the person's language
    assert ("sm", AJAX_UTRECHT) in espn
    espn.clear()
    await client.get(f"{API}/sport/match/{AJAX_UTRECHT}", headers=H(token))
    assert not espn, "a finished match is kept for hours"
    assert (await client.get(f"{API}/sport/match/999", headers=H(token))).status == 404


async def test_today_has_the_games_of_today(app, espn, monkeypatch):
    from app import today
    client, stores, data, token = app
    d = db(stores)
    sport.put(d, "sb:ned.1:20261206", sport.parse_scoreboard(SB))
    noon = dt.datetime(2026, 12, 6, 11, 0, tzinfo=dt.timezone.utc).timestamp()
    monkeypatch.setattr(today, "_clock", lambda: noon)
    body = await (await client.get(f"{API}/today", headers=H(token))).json()
    assert [lg["id"] for lg in body["games"]] == ["eredivisie"] and len(body["games"][0]["matches"]) == 4
