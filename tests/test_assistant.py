"""Ask Berrie (app/assistant.py): the Ollama Cloud tool loop, reading as the asking profile, actions as buttons."""
import json
import time

from aiohttp import web
from aiohttp.test_utils import TestServer

from app import assistant
from tests.test_today import API, H, add_channel, add_prog, app, db  # noqa: F401


async def _fake_ollama(script):
    """An Ollama stand-in: each /api/chat answers the next scripted message; keeps what it was sent."""
    seen = []

    async def chat(request):
        body = await request.json()
        seen.append({"auth": request.headers.get("Authorization"), **body})
        return web.json_response({"model": body["model"], "message": {"role": "assistant", **script[len(seen) - 1]},
                                  "done": True, "done_reason": "stop", "prompt_eval_count": 100, "eval_count": 10})

    async def web_search(request):
        body = await request.json()
        seen.append({"web_search": body, "auth": request.headers.get("Authorization")})
        script.insert(len(seen) - 1, None)          # keeps the chat script in step
        return web.json_response({"results": [{"title": "PSV wint", "url": "https://nos.nl/psv", "content": "PSV won 3-1."}]})

    async def tags(request):
        return web.json_response({"models": [{"name": "gemma4:31b"}, {"name": "qwen3:235b"}]})
    srv = web.Application()
    srv.router.add_post("/api/chat", chat)
    srv.router.add_get("/api/tags", tags)
    srv.router.add_post("/api/web_search", web_search)
    server = TestServer(srv)
    await server.start_server()
    return server, seen


def call(name, **args):
    return {"content": "", "tool_calls": [{"function": {"name": name, "arguments": args}}]}


async def test_off_without_a_key(app):  # noqa: F811
    client, stores, data, token = app
    r = await client.post(f"{API}/assistant", headers=H(token), json={"message": "hoi"})
    assert r.status == 503 and (await r.json())["error"]["code"] == "ASSISTANT_OFF"


async def test_it_looks_up_and_offers_a_button_to_record(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    d = db(stores)
    ch = add_channel(d, "NL: ESPN 1 FHD", "Netherland - Sport")
    start = time.time() + 7200
    pid = add_prog(d, ch, start, start + 6300, "Eredivisie: PSV - AZ")
    d.commit()
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    server, seen = await _fake_ollama([
        call("search", query="PSV"),
        call("propose_record", program_id=pid),
        {"content": "PSV - AZ is vanavond op ESPN 1. Druk op de knop om op te nemen."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        r = await client.post(f"{API}/assistant", headers=H(token),
                              json={"message": "neem PSV op", "lang": "nl",
                                    "history": [{"role": "user", "content": "hoi"}, {"role": "assistant", "content": "Hoi!"}]})
        assert r.status == 200, await r.text()
        out = await r.json()
    finally:
        await server.close()
    assert out["reply"].startswith("PSV - AZ")
    assert out["actions"] == [{"kind": "record", "program_id": pid, "title": "Eredivisie: PSV - AZ",
                               "channel": "NL: ESPN 1 FHD", "start": start, "end": start + 6300}]
    assert seen[0]["auth"] == "Bearer k-test" and seen[0]["model"] == assistant.DEFAULT_MODEL and seen[0]["stream"] is False
    assert {t["function"]["name"] for t in seen[0]["tools"]} >= {"search", "propose_record", "propose_play"}
    first = seen[0]["messages"]
    assert first[0]["role"] == "system" and "Dutch" in first[0]["content"]
    assert [m["role"] for m in first[1:]] == ["user", "assistant", "user"], "the history, then the question"
    tool_msg = seen[1]["messages"][-1]
    assert tool_msg["role"] == "tool" and tool_msg["tool_name"] == "search"
    found = json.loads(tool_msg["content"])
    assert found["programmes"][0]["program_id"] == pid and found["programmes"][0]["channel"] == "NL: ESPN 1 FHD"
    # nothing was recorded by the assistant itself
    assert not d.execute("SELECT 1 FROM recordings").fetchall()


async def test_a_kids_profile_assistant_sees_only_kids_content(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    d = db(stores)
    nick = add_channel(d, "NL: Nickelodeon", "Netherland - Kinderen")
    adult = add_channel(d, "NL: Spannend TV", "Netherland - Algemeen")
    start = time.time() + 3600
    add_prog(d, nick, start, start + 1800, "Paw Patrol")
    hidden = add_prog(d, adult, start, start + 3600, "Paw Patrol: de enge versie")
    d.commit()
    kid = await (await client.post(f"{API}/profiles", headers=H(token),
                                   json={"name": "Talya", "kind": "kid", "max_age": 9, "lang": "nl"})).json()
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    server, seen = await _fake_ollama([
        call("search", query="Paw Patrol"),
        call("propose_record", program_id=hidden),            # a programme this profile cannot see
        {"content": "Paw Patrol is straks op Nickelodeon."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        out = await (await client.post(f"{API}/assistant", headers={**H(token), "X-Profile": str(kid["id"])},
                                       json={"message": "wanneer is paw patrol?"})).json()
    finally:
        await server.close()
    found = json.loads(seen[1]["messages"][-1]["content"])
    assert [p["title"] for p in found["programmes"]] == ["Paw Patrol"], "the kids profile's own search"
    assert "error" in json.loads(seen[2]["messages"][-1]["content"]), "not a programme it was shown"
    assert out["actions"] == []
    assert "child" in seen[0]["messages"][0]["content"] and "Dutch" in seen[0]["messages"][0]["content"], "its language"


async def test_each_viewer_its_own_key_and_model(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    path, vid = stores["recordings"].path, data["viewer"]["id"]
    assert assistant.get_config(path, vid) == ("", "")
    assistant.set_config(path, vid, "k-secret", None)
    assistant.set_config(path, vid, None, "qwen3:235b")
    assert assistant.get_config(path, vid) == ("k-secret", "qwen3:235b"), "each part kept when the other changes"
    assert assistant.get_config(path, vid + 1) == ("", ""), "another viewer: off"
    server, _ = await _fake_ollama([])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        assert await assistant.models("k-secret") == ["gemma4:31b", "qwen3:235b"]
    finally:
        await server.close()
    for path_ in ("/me", "/viewers"):
        assert "k-secret" not in await (await client.get(f"{API}{path_}", headers=H(token))).text()
    assistant.set_config(path, vid, "", None)
    assert (await client.post(f"{API}/assistant", headers=H(token), json={"message": "hoi"})).status == 503


def test_secrets_are_not_shown_by_the_settings_api():
    from app.api import _shown_settings
    shown = _shown_settings({"public_url": "https://x", "tmdb_key": "abc", "opensubtitles_password": "pw", "empty_key": ""})
    assert shown == {"public_url": "https://x", "tmdb_key": "set", "opensubtitles_password": "set", "empty_key": ""}


async def test_the_guide_of_a_channel_for_a_day_then_record_and_open_it(app, monkeypatch):  # noqa: F811
    """'what is on SBS 9 tonight': the channel's guide (all its qualities, once), a Record and a Play button."""
    from app.today import at_local, local_now
    import datetime as dt
    client, stores, data, token = app
    d = db(stores)
    hd, sd = add_channel(d, "NL: SBS 9 HD", "Netherland - Algemeen"), add_channel(d, "NL: SBS 9", "Netherland - Algemeen")
    add_channel(d, "NL: SBS 6 HD", "Netherland - Algemeen")
    tomorrow = local_now(time.time()).date() + dt.timedelta(days=1)
    film = add_prog(d, hd, at_local(tomorrow, 20, 30), at_local(tomorrow, 22, 30), "Bullet Proof")
    add_prog(d, sd, at_local(tomorrow, 20, 30), at_local(tomorrow, 22, 30), "Bullet Proof")    # the same, other quality
    add_prog(d, hd, at_local(tomorrow, 9), at_local(tomorrow, 10), "Ochtendshow")                # before from_hour
    d.commit()
    assert assistant.channel_key("NL: SBS 9 HD") == assistant.channel_key("sbs9") == "sbs9"
    assistant.set_config(stores["recordings"].path, data["viewer"]["id"], "k-test", None)
    server, seen = await _fake_ollama([
        call("guide", channel="SBS 9", day="tomorrow", from_hour=18),
        call("propose_record", program_id=film),
        call("propose_play", kind="channel", id=str(hd)),
        {"content": "Morgen om 20:30 is Bullet Proof op SBS 9."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        r = await client.post(f"{API}/assistant", headers=H(token), json={"message": "wat is er morgenavond op sbs 9", "lang": "nl"})
        assert r.status == 200, await r.text()
        out = await r.json()
    finally:
        await server.close()
    found = json.loads(seen[1]["messages"][-1]["content"])
    assert found["channel_id"] in (hd, sd)
    assert [p["title"] for p in found["programmes"]] == ["Bullet Proof"]          # once, and not the morning show
    assert [a["kind"] for a in out["actions"]] == ["record", "play"]
    assert out["actions"][0]["program_id"] == film
    assert out["actions"][1] == {"kind": "play", "what": "channel", "id": str(hd), "title": "NL: SBS 9 HD"}
    assert "guide" in {t["function"]["name"] for t in seen[0]["tools"]}


async def test_every_question_is_logged_with_tokens_for_14_days(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    path, vid = stores["recordings"].path, data["viewer"]["id"]
    assistant.set_config(path, vid, "k-test", None)
    server, seen = await _fake_ollama([call("search", query="PSV"), {"content": "Niets gevonden."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        r = await client.post(f"{API}/assistant", headers=H(token), json={"message": "wanneer speelt PSV", "lang": "nl"})
        out = await r.json()
    finally:
        await server.close()
    assert "_log" not in out, "the log details stay on the server"
    log = assistant.read_log(path, vid)
    assert len(log) == 1
    e = log[0]
    assert (e["question"], e["reply"], e["lang"], e["tools"]) == ("wanneer speelt PSV", "Niets gevonden.", "nl", "search")
    assert (e["tokens_in"], e["tokens_out"]) == (200, 20), "two rounds of 100 + 10"
    assert assistant.read_log(path, vid + 1) == [], "per viewer"
    # older than 14 days: removed when the next question is logged
    old = time.time() - 15 * 86400
    assistant.log_entry(path, {"viewer_id": vid, "question": "oud"}, now=old)
    assistant.log_entry(path, {"viewer_id": vid, "question": "nieuw"})
    assert [x["question"] for x in assistant.read_log(path, vid)] == ["nieuw", "wanneer speelt PSV"]


async def test_web_search_for_adults_not_for_kids(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    path, vid = stores["recordings"].path, data["viewer"]["id"]
    assistant.set_config(path, vid, "k-test", None)
    server, seen = await _fake_ollama([call("web_search", query="PSV uitslag"), {"content": "PSV won met 3-1 (NOS)."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        out = await (await client.post(f"{API}/assistant", headers=H(token), json={"message": "hoe speelde PSV"})).json()
    finally:
        await server.close()
    assert out["reply"] == "PSV won met 3-1 (NOS)."
    chats = [x for x in seen if "messages" in x]
    assert "web_search" in {t["function"]["name"] for t in chats[0]["tools"]}
    searched = [x for x in seen if "web_search" in x]
    assert searched[0]["web_search"]["query"] == "PSV uitslag" and searched[0]["auth"] == "Bearer k-test"
    result = json.loads(chats[1]["messages"][-1]["content"])
    assert result["results"][0]["url"] == "https://nos.nl/psv"
    assert assistant.read_log(path, vid)[0]["tools"] == "web_search"
    # a kids profile has no web search
    assert "web_search" not in {t["function"]["name"] for t in assistant.tools_for({"kind": "kid"})}
    assert "web_search" in {t["function"]["name"] for t in assistant.tools_for({"kind": "adult"})}



async def test_the_watch_history_of_the_profile_on_by_default_and_optional(app, monkeypatch):  # noqa: F811
    client, stores, data, token = app
    d = db(stores)
    path, vid = stores["recordings"].path, data["viewer"]["id"]
    film = add_channel(d, "NL: Heat - 1995", "Movies: NL", "http://p/movie/u/p/10.mkv")
    ep = add_channel(d, "NL: The Simpsons S01 E02", "Series: NL", "http://p/series/u/p/11.mkv")
    # what this person watched (the account itself; a profile would be -id)
    client_me = await (await client.get(f"{API}/me", headers=H(token))).json()
    who = int(client_me["account"]["id"])
    now = time.time()
    for fid, pos, dur, w in ((f"p{film}", 7000, 7200, 1), (f"p{ep}", 300, 1300, 0)):
        await client.put(f"{API}/films/{fid}/progress", headers=H(token),
                         json={"position_s": pos, "duration_s": dur, "watched": bool(w)})
    h = assistant.watch_history(path, who)
    assert [f["title"] for f in h["films"]] == ["Heat"] and h["films"][0]["state"] == "finished"
    assert h["episodes"][0]["series"] == "The Simpsons" and h["episodes"][0]["state"].startswith("stopped at 23")
    # on by default: the tool is there and answers
    assert assistant.uses_history(path, vid) is True
    assistant.set_config(path, vid, "k-test", None)
    server, seen = await _fake_ollama([call("my_history"), {"content": "Je keek Heat."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        await client.post(f"{API}/assistant", headers=H(token), json={"message": "wat keek ik"})
    finally:
        await server.close()
    assert "my_history" in {t["function"]["name"] for t in seen[0]["tools"]}
    assert json.loads(seen[1]["messages"][-1]["content"])["films"][0]["title"] == "Heat"
    # switched off on the website: no tool, and a call is refused
    assistant.set_history(path, vid, False)
    assert assistant.uses_history(path, vid) is False
    assert assistant.get_config(path, vid)[0] == "k-test", "the key is kept"
    server, seen = await _fake_ollama([call("my_history"), {"content": "Dat weet ik niet."}])
    monkeypatch.setattr(assistant, "OLLAMA", str(server.make_url("")).rstrip("/"))
    try:
        await client.post(f"{API}/assistant", headers=H(token), json={"message": "wat keek ik"})
    finally:
        await server.close()
    assert "my_history" not in {t["function"]["name"] for t in seen[0]["tools"]}
    assert "error" in json.loads(seen[1]["messages"][-1]["content"])
