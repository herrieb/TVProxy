"""The Admin -> Games page: upload a ROM, see the list, delete a game."""

import os
import re

import aiohttp
import pytest
from aiohttp.test_utils import TestClient, TestServer

from app import roms as roms_mod

from test_admin import client, stores, tmp_db_path  # noqa: F401  (fixtures)


NES_ROM = b"NES\x1a" + b"\x02" + b"\x00" * 8 + b"\x00" * 8192


@pytest.fixture(autouse=True)
def _rom_dir(tmp_path, monkeypatch):
    """The ROM files go to the test's own folder, never to /var/lib."""
    monkeypatch.setenv("TVPROXY_ROM_DIR", str(tmp_path / "roms"))
    # The session secret comes from the env here: the file next to the database
    # (/tmp/session.key for the tmp_db_path fixture) is not ours to read or write.
    monkeypatch.setenv("TVPROXY_SESSION_SECRET", "test-secret-for-admin-games")


@pytest.fixture
async def client(stores):
    """The admin subapp with the Games routes (admin.py wires them; until it does,
    this fixture adds them, so the tests work either way)."""
    from aiohttp import web

    from app import admin as admin_mod
    from app import admin_games

    sub = admin_mod.make_admin_subapp(stores)
    if not any(r.get_info().get("path") == "/games" for r in sub.router.routes()):
        admin_games.add_routes(sub)
    root = web.Application()
    root.add_subapp("/admin", sub)
    test_client = TestClient(TestServer(root))
    await test_client.start_server()
    try:
        yield test_client
    finally:
        await test_client.close()


async def login(client, stores, email="a@x.com", role="owner"):
    await stores["admin_users"].create(email, "Alice", "secret", role)
    resp = await client.post("/admin/login",
                             data={"email": email, "password": "secret"},
                             allow_redirects=False)
    assert resp.status == 302
    return resp


async def csrf_of(client) -> str:
    body = await (await client.get("/admin/games")).text()
    match = re.search(r'_csrf" value="([a-f0-9]+)"', body)
    assert match, "no _csrf token on the page"
    return match.group(1)


async def upload(client, csrf, filename="game.nes", payload=NES_ROM, title="My Game"):
    # aiohttp makes a file field out of FormData(add_field(..., filename=...))
    form = aiohttp.FormData()
    form.add_field("_csrf", csrf)
    form.add_field("title", title)
    form.add_field("rom", payload, filename=filename, content_type="application/octet-stream")
    return await client.post("/admin/games", data=form, allow_redirects=False)


async def test_games_page_is_shown(client, stores):
    await login(client, stores)
    resp = await client.get("/admin/games")
    assert resp.status == 200
    body = await resp.text()
    assert "Games" in body
    assert 'name="rom"' in body
    assert 'enctype="multipart/form-data"' in body
    assert "No games yet" in body


async def test_post_without_csrf_is_refused(client, stores):
    await login(client, stores)
    resp = await upload(client, "0" * 32)
    assert resp.status == 403
    assert roms_mod.list_all(stores["admin_users"].path) == []


async def test_upload_a_nes_game(client, stores):
    await login(client, stores)
    csrf = await csrf_of(client)
    resp = await upload(client, csrf)
    assert resp.status == 302
    assert resp.headers["Location"] == "/admin/games"

    games = roms_mod.list_all(stores["admin_users"].path)
    assert len(games) == 1
    assert games[0]["title"] == "My Game"
    assert games[0]["system"] == "nes"

    body = await (await client.get("/admin/games")).text()
    assert "My Game" in body
    assert "NES" in body
    assert "game.nes" in body
    # the file itself is on disk
    assert roms_mod.file_for(games[0]).is_file()


async def test_upload_something_that_is_not_a_rom(client, stores):
    await login(client, stores)
    csrf = await csrf_of(client)
    resp = await upload(client, csrf, filename="bad.nes", payload=b"hello")
    assert resp.status == 302
    assert roms_mod.list_all(stores["admin_users"].path) == []
    body = await (await client.get("/admin/games")).text()
    assert "not a NES ROM" in body
    assert 'class="msg err"' in body


async def test_upload_without_a_file(client, stores):
    await login(client, stores)
    csrf = await csrf_of(client)
    resp = await client.post("/admin/games", data={"_csrf": csrf, "title": "Nothing"},
                             allow_redirects=False)
    assert resp.status == 302
    assert roms_mod.list_all(stores["admin_users"].path) == []
    body = await (await client.get("/admin/games")).text()
    assert "Choose a file." in body


async def test_delete_a_game(client, stores):
    await login(client, stores)
    csrf = await csrf_of(client)
    await upload(client, csrf)
    games = roms_mod.list_all(stores["admin_users"].path)
    assert len(games) == 1
    path = roms_mod.file_for(games[0])
    assert path.is_file()

    resp = await client.post(f"/admin/games/{games[0]['id']}/delete",
                             data={"_csrf": csrf}, allow_redirects=False)
    assert resp.status == 302
    assert resp.headers["Location"] == "/admin/games"
    assert roms_mod.list_all(stores["admin_users"].path) == []
    assert not path.exists()
    body = await (await client.get("/admin/games")).text()
    assert "My Game" not in body
    assert "Game deleted." in body


async def test_an_app_account_cannot_see_the_games(client, stores):
    await login(client, stores, email="v@x.com", role="viewer")
    resp = await client.get("/admin/games", allow_redirects=False)
    assert resp.status == 403
