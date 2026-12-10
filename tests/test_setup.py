"""The first run (app/setup.py): /setup with the setup code, then /admin/setup."""
import os

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from app import admin as admin_mod
from app import main as main_mod
from app import setup as setup_mod
from tests.test_admin import stores, tmp_db_path  # noqa: F401

BROWSER = {"User-Agent": "Mozilla/5.0"}


@pytest.fixture
async def client(stores):  # noqa: F811
    root = web.Application()
    root["admin_users"] = stores["admin_users"]
    root["audit"] = stores["audit"]
    root.router.add_get("/", main_mod.handle_root)
    setup_mod.add_public_routes(root)
    root.add_subapp("/admin", admin_mod.make_admin_subapp(stores))
    c = TestClient(TestServer(root))
    await c.start_server()
    from app.admin import LOGIN_FAILURES
    LOGIN_FAILURES.clear()
    yield c
    await c.close()
    setup_mod._CODES.clear()
    LOGIN_FAILURES.clear()


def _form(code, **kw):
    return {"code": code, "display_name": "Alex", "email": "alex@example.com", "password": "a-long-password", **kw}


async def test_a_fresh_server_sends_the_browser_to_setup(client):
    for path in ("/", "/admin/login"):
        r = await client.get(path, headers=BROWSER, allow_redirects=False)
        assert r.status == 302 and r.headers["Location"] == "/setup"
    r = await client.get("/setup")
    assert r.status == 200 and "Setup code" in await r.text()


async def test_the_code_is_written_beside_the_database_for_the_owner_only(client, stores):  # noqa: F811
    await client.get("/setup")
    p = setup_mod.code_file(stores["admin_users"].path)
    assert p.read_text().strip() == setup_mod.setup_code(stores["admin_users"].path)
    assert os.stat(p).st_mode & 0o077 == 0


async def test_a_wrong_code_makes_no_account(client, stores):  # noqa: F811
    await client.get("/setup")
    for code in ("", "AAAA-AAAA", "nope"):
        r = await client.post("/setup", data=_form(code), allow_redirects=False)
        assert r.status in (403, 429)
    assert await stores["admin_users"].count() == 0


async def test_the_right_code_makes_the_owner_and_signs_in(client, stores):  # noqa: F811
    from app.admin import LOGIN_FAILURES as _FAILED_LOGINS
    _FAILED_LOGINS.clear()
    path = stores["admin_users"].path
    code = setup_mod.setup_code(path)
    r = await client.post("/setup", data=_form(code.lower().replace("-", "")), allow_redirects=False)   # typed sloppily
    assert r.status == 302 and r.headers["Location"].startswith("/admin/setup")
    owner = await stores["admin_users"].verify("alex@example.com", "a-long-password")
    assert owner and owner["role"] == "owner"
    assert not setup_mod.code_file(path).exists()
    # signed in: the next steps open; /setup itself is closed now
    assert (await client.get("/admin/setup?step=server")).status == 200
    r = await client.post("/setup", data=_form(code, email="b@example.com"), allow_redirects=False)
    assert r.status == 302 and await stores["admin_users"].count() == 1
    r = await client.get("/", headers=BROWSER, allow_redirects=False)
    assert r.status == 200                                  # the website, no longer /setup


async def test_a_short_password_is_refused(client, stores):  # noqa: F811
    code = setup_mod.setup_code(stores["admin_users"].path)
    r = await client.post("/setup", data=_form(code, password="short"), allow_redirects=False)
    assert r.status == 400 and await stores["admin_users"].count() == 0


async def test_the_signed_in_steps(client, stores):  # noqa: F811
    from app.admin import LOGIN_FAILURES as _FAILED_LOGINS, _csrf_value
    _FAILED_LOGINS.clear()
    code = setup_mod.setup_code(stores["admin_users"].path)
    await client.post("/setup", data=_form(code), allow_redirects=False)
    cookie = next(c.value for c in client.session.cookie_jar if c.key == "tv_session")

    class R:  # the CSRF value for this session
        cookies = {"tv_session": cookie}
        app = {"admin_users": stores["admin_users"]}
    csrf = _csrf_value(R)
    r = await client.post("/admin/setup/server", data={"_csrf": csrf, "public_url": "nope"}, allow_redirects=False)
    assert "err=" in r.headers["Location"]
    r = await client.post("/admin/setup/server", data={"_csrf": csrf, "public_url": "https://tv.example.com/"}, allow_redirects=False)
    assert r.headers["Location"] == "/admin/setup?step=provider"
    assert await stores["settings"].get("public_url") == "https://tv.example.com"
    r = await client.post("/admin/setup/provider", data={"_csrf": csrf, "name": "P", "base_url": "ftp://x"}, allow_redirects=False)
    assert "err=" in r.headers["Location"] and not await stores["connections"].list_all()
    assert (await client.get("/admin/setup?step=apps")).status == 200
    r = await client.post("/admin/setup/finish", data={"_csrf": csrf}, allow_redirects=False)
    assert r.headers["Location"] == "/admin/dashboard"
    assert await stores["settings"].get(setup_mod.DONE_KEY) == "1"
    # without the session cookie nothing of this opens
    client.session.cookie_jar.clear()
    r = await client.get("/admin/setup", headers=BROWSER, allow_redirects=False)
    assert r.status in (302, 401)
