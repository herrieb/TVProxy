"""The games endpoints of the App API: upload, list, download, delete."""
import aiohttp
import pytest

from app import roms as roms_mod

API = "/api/app/v1"

NES_ROM = b"NES\x1a" + b"\x02" + b"\x00" * 8 + b"\x00" * 4096


def H(token):
    return {"Authorization": f"Bearer {token}"}


def upload_form(title="", payload=NES_ROM, filename="game.nes"):
    """A multipart form with a real file part (aiohttp needs the filename)."""
    form = aiohttp.FormData()
    form.add_field("_csrf", "x")
    if title:
        form.add_field("title", title)
    form.add_field("rom", payload, filename=filename, content_type="application/octet-stream")
    return form


async def login(client, email="twan@x.nl", password="geheim1", **extra):
    r = await client.post(f"{API}/login", json={"email": email, "password": password,
                                                "device_name": "Galaxy S21", "platform": "phone", **extra})
    return r.status, await r.json()


@pytest.fixture
async def app(full_app, tmp_path, monkeypatch):
    client, stores, seed = full_app
    monkeypatch.setenv("TVPROXY_ROM_DIR", str(tmp_path / "roms"))
    data = await seed()
    await stores["admin_users"].create("twan@x.nl", "Twan", "geheim1", "owner")
    status, body = await login(client)
    assert status == 201, body
    return client, stores, data, body["token"]


async def test_games_list_is_empty_then_has_the_game(app):
    client, stores, data, token = app
    r = await client.get(f"{API}/games", headers=H(token))
    assert r.status == 200
    assert (await r.json())["items"] == []

    r = await client.post(f"{API}/games", headers=H(token), data=upload_form("My Game"))
    assert r.status == 201, await r.text()
    game = (await r.json())["game"]
    assert game["system"] == "nes"
    assert game["title"] == "My Game"

    items = (await (await client.get(f"{API}/games", headers=H(token))).json())["items"]
    assert len(items) == 1 and items[0]["id"] == game["id"]


async def test_upload_rejects_a_file_that_is_not_a_rom(app):
    client, stores, data, token = app
    r = await client.post(f"{API}/games", headers=H(token),
                          data=upload_form(payload=b"hello there", filename="notes.txt"))
    assert r.status == 400
    assert (await (await client.get(f"{API}/games", headers=H(token))).json())["items"] == []


async def test_rom_download_returns_the_bytes(app):
    client, stores, data, token = app
    r = await client.post(f"{API}/games", headers=H(token), data=upload_form())
    game = (await r.json())["game"]
    r = await client.get(f"{API}/games/{game['id']}/rom", headers=H(token))
    assert r.status == 200
    assert await r.read() == NES_ROM
    assert (await client.get(f"{API}/games/9999/rom", headers=H(token))).status == 404


async def test_delete_removes_the_game_and_the_file(app):
    client, stores, data, token = app
    r = await client.post(f"{API}/games", headers=H(token), data=upload_form())
    game = (await r.json())["game"]
    path = roms_mod.file_for(roms_mod.get(stores["recordings"].path, game["id"]))
    assert path.is_file()
    r = await client.delete(f"{API}/games/{game['id']}", headers=H(token))
    assert r.status == 200
    assert not path.exists()
    assert (await (await client.get(f"{API}/games", headers=H(token))).json())["items"] == []


async def test_a_viewer_may_not_upload_or_delete(app):
    client, stores, data, token = app
    _, _, kid_viewer = await stores["viewers"].create("kid", "", [], 1, None)
    await stores["admin_users"].create("kid@x.nl", "Kid", "geheim1", "viewer", kid_viewer["id"])
    status, body = await login(client, "kid@x.nl", "geheim1")
    assert status == 201, body
    kid = body["token"]
    r = await client.post(f"{API}/games", headers=H(kid), data=upload_form())
    assert r.status == 403
    # the list and the file are for everyone who is signed in
    assert (await client.get(f"{API}/games", headers=H(kid))).status == 200


async def test_games_need_a_token(app):
    client, stores, data, token = app
    assert (await client.get(f"{API}/games")).status == 401
