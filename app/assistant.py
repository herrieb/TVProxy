"""Ask Berrie: a TV assistant on Ollama Cloud ("wat is er vanavond voor de kinderen?", "neem PSV op").

POST /assistant {"message": "...", "history": [{"role": "user"|"assistant", "content": "..."}], "lang": "nl"}
  -> {"reply": "...", "actions": [{"kind": "record"|"remind"|"play", ..., "label": "..."}]}

How it is safe:
  * the model's tools only READ, and they read through this server's own app API with the asking device's token
    and profile (X-Profile): a kids profile's assistant sees exactly what that profile sees, nothing more;
  * anything that changes something (record, remind, play) is not done by the model: it comes back as an action,
    a button on the TV; a person presses it and the TV does it through the normal API.

Per viewer (website: Admin → Viewers → edit): an Ollama Cloud API key and a model (a name from
https://ollama.com/api/tags), kept in their own table (viewer_assistant) so no viewer listing ever carries the key.
Requests go to https://ollama.com/api/chat (docs.ollama.com/cloud).
"""
from __future__ import annotations

import asyncio
import datetime as dt
import json
import logging
import re
import sqlite3
import time

import aiohttp
from aiohttp import web

logger = logging.getLogger("tvproxy.assistant")

OLLAMA = "https://ollama.com"            # tests point this at a local fake
DEFAULT_MODEL = "gemma4:31b"
MAX_ROUNDS = 6
MAX_HISTORY = 8
TIMEOUT = 90
LANG_NAMES = {"nl": "Dutch", "tr": "Turkish", "en": "English"}
DAYS = {"nl": ["ma", "di", "wo", "do", "vr", "za", "zo"], "tr": ["Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz"],
        "en": ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]}

SCHEMA = """CREATE TABLE IF NOT EXISTS viewer_assistant (
    viewer_id   INTEGER PRIMARY KEY,
    ollama_key  TEXT NOT NULL DEFAULT '',
    model       TEXT NOT NULL DEFAULT ''
)"""


KEEP_LOG_DAYS = 14
LOG_SCHEMA = """CREATE TABLE IF NOT EXISTS assistant_log (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    at          REAL NOT NULL,
    viewer_id   INTEGER NOT NULL,
    profile_id  INTEGER NOT NULL DEFAULT 0,
    profile     TEXT NOT NULL DEFAULT '',
    lang        TEXT NOT NULL DEFAULT '',
    question    TEXT NOT NULL,
    reply       TEXT NOT NULL DEFAULT '',
    actions     TEXT NOT NULL DEFAULT '[]',
    tools       TEXT NOT NULL DEFAULT '',
    tokens_in   INTEGER NOT NULL DEFAULT 0,
    tokens_out  INTEGER NOT NULL DEFAULT 0,
    model       TEXT NOT NULL DEFAULT '',
    took_s      REAL NOT NULL DEFAULT 0,
    error       TEXT NOT NULL DEFAULT ''
)"""


def log_entry(db_path: str, e: dict, now: float | None = None) -> None:
    """One question with its answer, tokens and buttons; entries older than 14 days are removed."""
    now = time.time() if now is None else now
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.execute(LOG_SCHEMA)
        db.execute("INSERT INTO assistant_log (at, viewer_id, profile_id, profile, lang, question, reply, actions, tools, "
                   "tokens_in, tokens_out, model, took_s, error) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                   (now, e["viewer_id"], e.get("profile_id", 0), e.get("profile", ""), e.get("lang", ""),
                    e["question"], e.get("reply", ""), json.dumps(e.get("actions") or [], ensure_ascii=False),
                    e.get("tools", ""), int(e.get("tokens_in") or 0), int(e.get("tokens_out") or 0),
                    e.get("model", ""), round(float(e.get("took_s") or 0), 1), e.get("error", "")))
        db.execute("DELETE FROM assistant_log WHERE at < ?", (now - KEEP_LOG_DAYS * 86400,))
        db.commit()
    finally:
        db.close()


def read_log(db_path: str, viewer_id: int, limit: int = 200) -> list[dict]:
    """This viewer's questions of the last 14 days, newest first."""
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        db.execute(LOG_SCHEMA)
        rows = db.execute("SELECT * FROM assistant_log WHERE viewer_id=? AND at >= ? ORDER BY at DESC LIMIT ?",
                          (viewer_id, time.time() - KEEP_LOG_DAYS * 86400, limit)).fetchall()
        return [dict(r, actions=json.loads(r["actions"] or "[]")) for r in rows]
    finally:
        db.close()


def _ensure_history_column(db) -> None:
    db.execute(SCHEMA)
    cols = {r[1] for r in db.execute("PRAGMA table_info(viewer_assistant)")}
    if "history" not in cols:
        db.execute("ALTER TABLE viewer_assistant ADD COLUMN history INTEGER NOT NULL DEFAULT 1")


def uses_history(db_path: str, viewer_id: int) -> bool:
    """May Berrie read what this viewer's profiles watched? On unless switched off on the website."""
    db = sqlite3.connect(db_path, timeout=10)
    try:
        _ensure_history_column(db)
        r = db.execute("SELECT history FROM viewer_assistant WHERE viewer_id=?", (viewer_id,)).fetchone()
        return bool(r[0]) if r else True
    finally:
        db.close()


def set_history(db_path: str, viewer_id: int, on: bool) -> None:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        _ensure_history_column(db)
        db.execute("INSERT OR IGNORE INTO viewer_assistant (viewer_id) VALUES (?)", (viewer_id,))
        db.execute("UPDATE viewer_assistant SET history=? WHERE viewer_id=?", (1 if on else 0, viewer_id))
        db.commit()
    finally:
        db.close()


def watch_history(db_path: str, who: int, now: float | None = None, days: int = 60) -> dict:
    """What this person (account, or -profile id) watched lately: films, episodes and recordings, newest first.
    Never the locked Adult section: it is a catalogue of its own and keeps no progress."""
    from . import today
    from .app_api import vod_title
    now = time.time() if now is None else now
    since = now - days * 86400
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        films, episodes, recordings = [], [], []
        try:
            rows = db.execute(
                "SELECT p.film_id, p.position_s, p.duration_s, p.watched, p.updated_at, c.display_name, "
                "c.upstream_path FROM app_film_progress p JOIN channels c ON 'p' || c.id = p.film_id "
                "WHERE p.account_id=? AND p.updated_at>? ORDER BY p.updated_at DESC LIMIT 60", (who, since)).fetchall()
        except sqlite3.OperationalError:
            rows = []
        for r in rows:
            done = bool(r["watched"]) or (r["duration_s"] and r["position_s"] >= 0.9 * r["duration_s"])
            state = "finished" if done else (f"stopped at {int(100 * r['position_s'] / r['duration_s'])}%"
                                             if r["duration_s"] else "started")
            when = _when(r["updated_at"], "en")
            if "/series/" in (r["upstream_path"] or ""):
                ep = today.parse_episode(r["display_name"])
                episodes.append({"series": ep[0] if ep else r["display_name"], "episode": r["display_name"],
                                 "when": when, "state": state})
            else:
                title, year = vod_title(r["display_name"])
                films.append({"title": title, "year": year, "when": when, "state": state})
        try:
            rows = db.execute(
                "SELECT p.position_s, p.duration_s, p.watched, p.updated_at, r.title, COALESCE(c.display_name, '') AS ch "
                "FROM app_progress p JOIN recordings r ON r.id = p.recording_id "
                "LEFT JOIN channels c ON c.id = r.channel_id WHERE p.account_id=? AND p.updated_at>? "
                "ORDER BY p.updated_at DESC LIMIT 30", (who, since)).fetchall()
        except sqlite3.OperationalError:
            rows = []
        for r in rows:
            done = bool(r["watched"]) or (r["duration_s"] and r["position_s"] >= 0.9 * r["duration_s"])
            recordings.append({"title": r["title"], "channel": r["ch"], "when": _when(r["updated_at"], "en"),
                               "state": "finished" if done else "started"})
        from . import taste                  # what this person said in Berrie picks
        try:
            vs = taste.votes(db, who)
        except sqlite3.OperationalError:
            vs = []
        def film(v):                          # with the person's own why, when they wrote one
            return f"{v['title']} ({v['year']})" + (f" - why: {v['note']}" if v.get("note") else "")
        liked = [film(v) for v in vs if v["vote"] == 1][:25]
        disliked = [film(v) for v in vs if v["vote"] == -1][:25]
        from . import ratings                # what this person said after watching a film or a recording
        return {"films": films[:15], "episodes": episodes[:15], "recordings": recordings[:10],
                "liked_films": liked, "disliked_films": disliked, "rated_after_watching": ratings.for_assistant(db, who)}
    finally:
        db.close()


def get_config(db_path: str, viewer_id: int) -> tuple[str, str]:
    """(key, model) of this viewer's assistant; ("", "") when not set up."""
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.execute(SCHEMA)
        r = db.execute("SELECT ollama_key, model FROM viewer_assistant WHERE viewer_id=?", (viewer_id,)).fetchone()
        return (r[0], r[1]) if r else ("", "")
    finally:
        db.close()


def set_config(db_path: str, viewer_id: int, key: str | None, model: str | None) -> None:
    """None leaves that part as it is; "" for the key switches the assistant off."""
    old_key, old_model = get_config(db_path, viewer_id)
    db = sqlite3.connect(db_path, timeout=10)
    try:
        db.execute("INSERT OR REPLACE INTO viewer_assistant (viewer_id, ollama_key, model) VALUES (?,?,?)",
                   (viewer_id, old_key if key is None else key, old_model if model is None else model))
        db.commit()
    finally:
        db.close()


TOOLS = [
    {"type": "function", "function": {
        "name": "search",
        "description": "Search everything this profile can watch: live channels, programmes in the TV guide (now and the "
                       "coming 7 days), films, series and radio stations. Use short queries: a title, team, sport, "
                       "person or channel name.",
        "parameters": {"type": "object", "required": ["query"],
                       "properties": {"query": {"type": "string", "description": "2 or more characters"}}}}},
    {"type": "function", "function": {
        "name": "on_now",
        "description": "What is on now and next. Without a channel: the profile's favourite channels.",
        "parameters": {"type": "object", "properties": {
            "channel": {"type": "string", "description": "a channel name, e.g. 'NPO 1' (optional)"}}}}},
    {"type": "function", "function": {
        "name": "guide",
        "description": "The TV guide of one channel for a day: every programme with its time and program_id. Use it for "
                       "'what is on <channel> tonight/tomorrow/at 21:00', and to find a programme to record or remind. "
                       "Also returns the channel_id, to open the channel with propose_play.",
        "parameters": {"type": "object", "required": ["channel"], "properties": {
            "channel": {"type": "string", "description": "a channel name, e.g. 'NPO 1', 'SBS 9', 'TRT 1'"},
            "day": {"type": "string", "description": "'today' (default), 'tomorrow', or a date YYYY-MM-DD (at most 7 days ahead)"},
            "from_hour": {"type": "integer", "description": "only programmes from this hour (0-23), e.g. 20 for tonight"}}}}},
    {"type": "function", "function": {
        "name": "tonight",
        "description": "Today's overview: matches today, films on TV tonight, the best film of the day, new episodes "
                       "of followed series and suggestions for this profile.",
        "parameters": {"type": "object", "properties": {}}}},
    {"type": "function", "function": {
        "name": "my_recordings",
        "description": "The recordings planned and the latest finished recordings, and what this profile was watching "
                       "(continue watching).",
        "parameters": {"type": "object", "properties": {}}}},
    {"type": "function", "function": {
        "name": "propose_record",
        "description": "Offer to record a programme from the guide (an id from search/on_now/tonight). It is NOT recorded "
                       "yet: the viewer gets a button to confirm.",
        "parameters": {"type": "object", "required": ["program_id"],
                       "properties": {"program_id": {"type": "integer"}}}}},
    {"type": "function", "function": {
        "name": "propose_reminder",
        "description": "Offer a reminder 2 minutes before a programme starts (an id from the guide). The viewer confirms.",
        "parameters": {"type": "object", "required": ["program_id"],
                       "properties": {"program_id": {"type": "integer"}}}}},
    {"type": "function", "function": {
        "name": "propose_play",
        "description": "Offer to start something now; the viewer confirms with a button. kind: channel (channel_id), "
                       "film (film_id, from search), series (series_id), recording (recording_id), radio (station_id).",
        "parameters": {"type": "object", "required": ["kind", "id"],
                       "properties": {"kind": {"type": "string", "enum": ["channel", "film", "series", "recording", "radio"]},
                                      "id": {"type": "string", "description": "the id from a search result"}}}}},
]


_PREFIX = re.compile(r"^[a-z]{2,3}\s*[:|-]\s*")
_QUALITY = re.compile(r"\b(uhd|fhd|hd|sd|4k|hevc|h265|backup|raw|\+1)\b")


def channel_key(name: str) -> str:
    """'NL: NPO 1 FHD' -> 'npo1': the channel without its country prefix, quality and spaces (people say 'sbs9')."""
    k = _PREFIX.sub("", name.casefold().strip())
    k = _QUALITY.sub(" ", k)
    return "".join(k.replace("-", " ").split())


HISTORY_TOOL = {"type": "function", "function": {
    "name": "my_history",
    "description": "What this profile watched lately (films, series episodes, recordings; finished or where it "
                   "stopped), and the films they said they like or do not like in Berrie picks. Use it for 'what did I watch', 'where was I', or to suggest something they will like.",
    "parameters": {"type": "object", "properties": {}}}}

WEB_TOOL = {"type": "function", "function": {
    "name": "web_search",
    "description": "Search the internet, for what Berrie TV itself does not know: news, results, who plays in a "
                   "film, when a series returns, background on a programme. Not for what is on TV (use guide/search).",
    "parameters": {"type": "object", "required": ["query"],
                   "properties": {"query": {"type": "string", "description": "a short search query"}}}}}


def tools_for(profile: dict | None, history: bool = True) -> list[dict]:
    """The tools of a profile: a kids profile does not search the internet; the watch history only when it is on."""
    out = TOOLS + ([HISTORY_TOOL] if history else [])
    return out if profile and profile.get("kind") == "kid" else out + [WEB_TOOL]


def _when(ts: float, lang: str) -> str:
    from .today import local_now
    d = local_now(ts)
    return f"{DAYS.get(lang, DAYS['en'])[d.weekday()]} {d.day}-{d.month} {d:%H:%M}"


def system_prompt(lang: str, profile: dict | None, now: float) -> str:
    from .today import local_now
    d = local_now(now)
    who = ""
    if profile and profile.get("kind") == "kid":
        who = (f" You are talking with a child ({profile.get('name')}, kids profile up to {profile.get('max_age')}+). "
               "Use short, simple, friendly sentences. Everything the tools return is already suitable for this child.")
    elif profile:
        who = f" You are talking with {profile.get('name')}."
    return (
        "You are Berrie, the assistant of Berrie TV, a family's own TV app (live TV, a TV guide, recordings, films, "
        "series and radio). Answer in " + LANG_NAMES.get(lang, "English") + ", in at most 3 short sentences: the "
        "answer is read on a TV screen." + who +
        f" Now it is {DAYS['en'][d.weekday()]} {d:%Y-%m-%d %H:%M} (local time)."
        " Use the tools to look things up; never invent programmes, times, channels or titles. For a channel's programme"
        " at a time or day use guide; to put a channel on, find its channel_id (guide, on_now or search) and call"
        " propose_play with kind channel. For things outside Berrie TV (news, results, actors, background) use"
        " web_search when you have it, and say briefly where it comes from. Only items returned by "
        "the tools exist for this viewer. To record, remind or play something, call the propose_ tools: that shows "
        "the viewer a button; say it is ready to confirm, not that it is done. If nothing matches, say so briefly.")


class Session:
    """One question: the tools reach this server's own API as the asking device and profile."""

    def __init__(self, request: web.Request, lang: str, key: str = "") -> None:
        port = (request.transport.get_extra_info("sockname") or ("127.0.0.1", 8080))[1] if request.transport else 8080
        self.base = f"http://127.0.0.1:{port}/api/app/v1"
        self.headers = {k: v for k, v in request.headers.items() if k in ("Authorization", "X-Profile")}
        self.lang = lang
        self.known: dict[tuple[str, str], dict] = {}        # (kind, id) -> what the tools saw (for the buttons)
        self.actions: list[dict] = []
        self.used: list[str] = []                             # the tools called, for the log
        self.key = key                                        # Ollama Cloud: also its web search
        self.request = request
        self.history = True                                   # may it read the watch history (ask() sets it)
        self.kid = bool(request.get("profile") and request["profile"].get("kind") == "kid")
        self.http: aiohttp.ClientSession | None = None

    async def get(self, path: str, **params) -> dict:
        async with self.http.get(self.base + path, params=params, headers=self.headers) as r:
            if r.status >= 400:
                return {"error": f"HTTP {r.status}"}
            return await r.json()

    def _prog(self, p: dict, channel: str = "") -> dict:
        out = {"program_id": p["id"], "title": p.get("title", ""), "channel": p.get("channel") or channel,
               "start": _when(p["start"], self.lang), "end": _when(p["end"], self.lang)}
        if p.get("description"):
            out["about"] = p["description"][:160]
        if p.get("recording"):
            out["recording"] = True
        self.known[("program", str(p["id"]))] = {**p, "channel": out["channel"]}
        return out

    async def run(self, name: str, args: dict) -> object:
        if name == "search":
            q = str(args.get("query") or "").strip()
            if len(q) < 2:
                return {"error": "query needs 2 or more characters"}
            r = await self.get("/search", q=q)
            if "error" in r:
                return r
            for c in r.get("channels", []):
                self.known[("channel", str(c["channel_id"]))] = c
            for f in r.get("films", []):
                self.known[("film", str(f["id"]))] = f
            for s in r.get("series", []):
                self.known[("series", str(s["id"]))] = s
            for st in r.get("radio", []):
                self.known[("radio", str(st["id"]))] = st
            return {"channels": [{"channel_id": c["channel_id"], "name": c["name"]} for c in r.get("channels", [])[:8]],
                    "programmes": [self._prog(p) for p in r.get("programmes", [])[:12]],
                    "films": [{"film_id": f["id"], "title": f["title"], "year": f.get("year")} for f in r.get("films", [])[:8]],
                    "series": [{"series_id": s["id"], "title": s["title"], "year": s.get("year")} for s in r.get("series", [])[:8]],
                    "radio": [{"station_id": st["id"], "name": st["name"]} for st in r.get("radio", [])[:5]]}
        if name == "on_now":
            channels = (await self.get("/channels", limit=5000)).get("items", [])
            names = {c["id"]: c.get("display_name") or c.get("name") or "" for c in channels}
            want = str(args.get("channel") or "").strip().casefold()
            if want:
                ids = {cid for cid, n in names.items() if want in n.casefold()}
            else:
                ids = set((await self.get("/favorites")).get("channel_ids", []))
            out = []
            for slot in (await self.get("/guide/now")).get("items", []):
                if slot.get("channel_id") in ids and slot.get("now"):
                    ch = names.get(slot["channel_id"], "")
                    self.known[("channel", str(slot["channel_id"]))] = {"channel_id": slot["channel_id"], "name": ch}
                    out.append({"channel_id": slot["channel_id"], "channel": ch, "now": self._prog(slot["now"], ch),
                                "next": self._prog(slot["next"], ch) if slot.get("next") else None})
            return {"items": out[:15]} if out else {"items": [], "note": "no such channel, or no guide for it"}
        if name == "guide":
            return await self._guide(args)
        if name == "my_history":
            if not self.history:
                return {"error": "the watch history is switched off for this viewer"}
            from .app_api import _db_path, _who
            return await asyncio.to_thread(watch_history, _db_path(self.request), _who(self.request))
        if name == "web_search":
            if self.kid:
                return {"error": "not for this profile"}
            q = str(args.get("query") or "").strip()[:200]
            if len(q) < 2:
                return {"error": "query needs 2 or more characters"}
            async with self.http.post(OLLAMA + "/api/web_search", headers={"Authorization": f"Bearer {self.key}"},
                                      json={"query": q, "max_results": 4}) as r:
                if r.status != 200:
                    return {"error": f"web search answered HTTP {r.status}"}
                found = (await r.json()).get("results") or []
            return {"results": [{"title": x.get("title", ""), "url": x.get("url", ""),
                                 "text": (x.get("content") or "")[:700]} for x in found[:4]]}
        if name == "tonight":
            t = await self.get("/today")
            if "error" in t:
                return t
            out = {}
            if t.get("matches"):
                out["matches"] = []
                for m in t["matches"][:8]:
                    ch = ", ".join(c.get("name", "") for c in m.get("channels") or [])
                    out["matches"].append(self._prog({"id": m["program_id"], "title": m.get("title", ""), "start": m["start"],
                                                      "end": m["end"], "recording": m.get("recording")}, ch))
            if t.get("films"):
                out["films_on_tv"] = [self._prog({"id": f["program_id"], "title": f.get("title", ""), "start": f["start"],
                                                  "end": f["end"], "channel": f.get("channel", ""),
                                                  "recording": f.get("recording")}) for f in t["films"][:8]]
            if t.get("new_episodes"):
                out["new_episodes"] = [{"title": e.get("title"), "series_id": e.get("show_id")} for e in t["new_episodes"][:6]]
            if t.get("suggestions"):
                out["because_you_watched"] = [{"because": s.get("because"), "items": [x.get("title") for x in s.get("items", [])[:5]]}
                                              for s in t["suggestions"][:3]]
            return out or {"note": "nothing special today"}
        if name == "my_recordings":
            up = (await self.get("/upcoming")).get("items", [])
            lib = (await self.get("/library")).get("items", [])
            cont = (await self.get("/continue")).get("items", [])
            for r in lib:
                self.known[("recording", str(r["id"]))] = r
            return {"planned": [{"title": u.get("title"), "channel": u.get("channel"), "start": _when(u["start"], self.lang)}
                                for u in up[:10] if u.get("start")],
                    "recorded": [{"recording_id": r["id"], "title": r.get("title"), "when": _when(r["start"], self.lang)}
                                 for r in lib[:10]],
                    "continue_watching": [c.get("title") for c in cont[:8]]}
        if name in ("propose_record", "propose_reminder"):
            p = self.known.get(("program", str(args.get("program_id"))))
            if not p:
                return {"error": "unknown program_id: look it up with search, on_now or tonight first"}
            if p["start"] < time.time() and name == "propose_reminder":
                return {"error": "that programme has already started"}
            if p["end"] < time.time():
                return {"error": "that programme is over"}
            kind = "record" if name == "propose_record" else "remind"
            self._add({"kind": kind, "program_id": p["id"], "title": p.get("title", ""), "channel": p.get("channel", ""),
                       "start": p["start"], "end": p["end"]})
            return {"ok": "a button to confirm is shown to the viewer"}
        if name == "propose_play":
            kind, iid = str(args.get("kind") or ""), str(args.get("id") or "")
            item = self.known.get((kind, iid))
            if not item:
                return {"error": f"unknown {kind} id: use one returned by a tool"}
            title = item.get("title") or item.get("name") or ""
            act = {"kind": "play", "what": kind, "id": iid, "title": title}
            if kind == "film" and item.get("vod"):
                act["vod"] = item["vod"]
            self._add(act)
            return {"ok": "a button to confirm is shown to the viewer"}
        return {"error": f"no tool {name}"}

    async def _guide(self, args: dict) -> dict:
        from .today import at_local, local_now
        want = channel_key(str(args.get("channel") or ""))
        if not want:
            return {"error": "a channel name is needed"}
        channels = (await self.get("/channels", limit=5000)).get("items", [])
        names = {c["id"]: c.get("display_name") or c.get("name") or "" for c in channels}
        ids = [cid for cid, n in names.items() if channel_key(n) == want] or \
              [cid for cid, n in names.items() if want in channel_key(n)][:6]
        if not ids:
            return {"error": "no such channel for this viewer"}
        now = time.time()
        today = local_now(now).date()
        day_arg = str(args.get("day") or "today").strip().lower()
        try:
            day = today + dt.timedelta(days=1) if day_arg in ("tomorrow", "morgen", "yarın") else \
                today if day_arg in ("", "today", "vandaag", "bugün") else dt.date.fromisoformat(day_arg)
        except ValueError:
            return {"error": "day must be today, tomorrow or YYYY-MM-DD"}
        if not 0 <= (day - today).days <= 7:
            return {"error": "the guide covers today and the next 7 days"}
        hour = args.get("from_hour")
        start = at_local(day, int(hour)) if isinstance(hour, int) and 0 <= hour <= 23 else at_local(day, 0)
        if day == today and start < now - 1800:
            start = now - 1800                       # today: from what is on now
        end = at_local(day + dt.timedelta(days=1), 3)
        rows = (await self.get("/guide", **{"from": start, "to": end, "channel_ids": ",".join(map(str, ids))})).get("items", [])
        seen, out = set(), []
        for p in sorted(rows, key=lambda r: r["start"]):
            key = (int(p["start"]) // 60, p["title"].casefold())
            if key in seen:                          # the same programme on another quality of the channel
                continue
            seen.add(key)
            ch = names.get(p["channel_id"], "")
            self.known[("channel", str(p["channel_id"]))] = {"channel_id": p["channel_id"], "name": ch}
            out.append(self._prog(p, ch))
        first = ids[0]
        self.known[("channel", str(first))] = {"channel_id": first, "name": names[first]}
        return {"channel_id": first, "channel": names[first], "programmes": out[:40]} if out else \
            {"channel_id": first, "channel": names[first], "programmes": [], "note": "no guide for this channel on that day"}

    def _add(self, act: dict) -> None:
        key = (act["kind"], act.get("program_id") or act.get("id"))
        if not any((a["kind"], a.get("program_id") or a.get("id")) == key for a in self.actions):
            self.actions.append(act)


async def _chat(http: aiohttp.ClientSession, key: str, model: str, messages: list, tools: list | None = None) -> dict:
    async with http.post(OLLAMA + "/api/chat", headers={"Authorization": f"Bearer {key}"},
                         json={"model": model, "messages": messages, "tools": TOOLS if tools is None else tools,
                               "stream": False}) as r:
        text = await r.text()
        if r.status != 200:
            raise RuntimeError(f"Ollama answered {r.status}: {text[:200]}")
        return json.loads(text)


async def ask(request: web.Request, message: str, history: list, lang: str, key: str, model: str) -> dict:
    from .app_api import _db_path
    s = Session(request, lang, key)
    s.history = await asyncio.to_thread(uses_history, _db_path(request), int(request["viewer"]["id"]))
    tools = tools_for(request.get("profile"), s.history)
    tokens = [0, 0]                                           # in, out (all rounds)
    messages: list[dict] = [{"role": "system", "content": system_prompt(lang, request.get("profile"), time.time())}]
    for h in history[-MAX_HISTORY:]:
        if isinstance(h, dict) and h.get("role") in ("user", "assistant") and isinstance(h.get("content"), str):
            messages.append({"role": h["role"], "content": h["content"][:2000]})
    messages.append({"role": "user", "content": message})
    reply = ""
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=TIMEOUT)) as http:
        s.http = http
        for _ in range(MAX_ROUNDS):
            out = await _chat(http, key, model, messages, tools)
            tokens[0] += int(out.get("prompt_eval_count") or 0)
            tokens[1] += int(out.get("eval_count") or 0)
            msg = out.get("message") or {}
            calls = msg.get("tool_calls") or []
            messages.append({"role": "assistant", "content": msg.get("content") or "", "tool_calls": calls})
            if not calls:
                reply = (msg.get("content") or "").strip()
                break
            for c in calls:
                fn = c.get("function") or {}
                args = fn.get("arguments") or {}
                if isinstance(args, str):                      # some models send a JSON string
                    try:
                        args = json.loads(args)
                    except ValueError:
                        args = {}
                s.used.append(fn.get("name", ""))
                try:
                    result = await s.run(fn.get("name", ""), args if isinstance(args, dict) else {})
                except (aiohttp.ClientError, KeyError, TypeError, ValueError) as exc:
                    result = {"error": str(exc)[:200]}
                if isinstance(result, dict) and "error" in result:
                    s.used[-1] += "!"                          # in the log: this lookup failed
                messages.append({"role": "tool", "tool_name": fn.get("name", ""),
                                 "content": json.dumps(result, ensure_ascii=False)})
        else:
            reply = reply or ""
    logger.info("assistant tools=%s", ",".join(s.used) or "-")
    return {"reply": reply, "actions": s.actions[:6], "model": model,
            "_log": {"tools": ",".join(s.used), "tokens_in": tokens[0], "tokens_out": tokens[1]}}


async def app_assistant(request: web.Request) -> web.Response:
    from .app_api import _error
    try:
        data = await request.json()
    except ValueError:
        return _error("INVALID_JSON", "Request body must be JSON", 400)
    message = str(data.get("message") or "").strip()[:500]
    if not message:
        return _error("VALIDATION_ERROR", "message is required", 422)
    from .app_api import _db_path
    key, model = await asyncio.to_thread(get_config, _db_path(request), int(request["viewer"]["id"]))
    if not key:
        return _error("ASSISTANT_OFF", "The assistant is not set up (website: Admin → Viewers, Ollama Cloud key)", 503)
    model = model or DEFAULT_MODEL
    prof = request.get("profile")
    lang = str(data.get("lang") or (prof or {}).get("lang") or "en")
    lang = lang if lang in LANG_NAMES else "en"
    t = time.monotonic()
    prof = request.get("profile") or {}
    entry = {"viewer_id": int(request["viewer"]["id"]), "profile_id": int(prof.get("id") or 0),
             "profile": str(prof.get("name") or ""), "lang": lang, "question": message, "model": model}
    try:
        out = await ask(request, message, data.get("history") or [], lang, key, model)
    except (aiohttp.ClientError, asyncio.TimeoutError, RuntimeError, ValueError) as exc:
        logger.warning("assistant failed: %s", exc)
        await asyncio.to_thread(log_entry, _db_path(request), {**entry, "error": str(exc)[:300],
                                                               "took_s": time.monotonic() - t})
        return _error("ASSISTANT_FAILED", "The assistant could not answer right now", 502)
    info = out.pop("_log", {})
    logger.info("assistant model=%s took=%.1fs actions=%d tokens=%s+%s", model, time.monotonic() - t,
                len(out["actions"]), info.get("tokens_in"), info.get("tokens_out"))
    await asyncio.to_thread(log_entry, _db_path(request), {**entry, **info, "reply": out["reply"],
                                                           "actions": out["actions"], "took_s": time.monotonic() - t})
    return web.json_response(out)


async def models(key: str) -> list[str]:
    """The model names this key can use (for the settings page)."""
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10)) as http:
        async with http.get(OLLAMA + "/api/tags", headers={"Authorization": f"Bearer {key}"}) as r:
            if r.status != 200:
                return []
            data = await r.json()
    return sorted(m.get("name") or m.get("model") or "" for m in data.get("models", []) if m.get("name") or m.get("model"))


def routes(r) -> None:
    r.add_post("/assistant", app_assistant)
