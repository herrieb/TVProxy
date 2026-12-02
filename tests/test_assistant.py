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
                                  "done": True, "done_reason": "stop"})

    async def tags(request):
        return web.json_response({"models": [{"name": "gemma4:31b"}, {"name": "qwen3:235b"}]})
    srv = web.Application()
    srv.router.add_post("/api/chat", chat)
    srv.router.add_get("/api/tags", tags)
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
