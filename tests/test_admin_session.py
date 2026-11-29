"""Admin sessions are signed with a per-server secret: a cookie made by
someone else (the old format was just base64 of id|email|time) is refused."""

import base64
import os
import re
import time

from app import admin as admin_mod

from test_admin import client, stores, tmp_db_path  # noqa: F401  (fixtures)

BROWSER = {"User-Agent": "curl/8"}          # not a browser: 401 instead of a redirect


async def login(client, stores):
    await stores["admin_users"].create("a@x.com", "Alice", "secret", "owner")
    r = await client.post("/admin/login", data={"email": "a@x.com", "password": "secret"},
                          allow_redirects=False)
    assert r.status == 302
    return client.session.cookie_jar.filter_cookies(client.make_url("/admin/"))["tv_session"].value


async def test_signed_cookie_works_and_forged_ones_do_not(client, stores):
    good = await login(client, stores)
    assert (await client.get("/admin/dashboard")).status == 200
    client.session.cookie_jar.clear()
    old_style = base64.urlsafe_b64encode(f"1|a@x.com|{int(time.time())}".encode()).decode()
    for forged in (old_style, old_style + ".deadbeef", good[:-4] + "0000",
                   base64.urlsafe_b64encode(f"2|a@x.com|{int(time.time())}".encode()).decode() + "." + good.split(".")[1]):
        r = await client.get("/admin/dashboard", headers={**BROWSER, "Cookie": f"tv_session={forged}"})
        assert r.status == 401, forged


async def test_password_change_ends_sessions(client, stores):
    cookie = await login(client, stores)
    await stores["admin_users"].change_password(1, "another")
    client.session.cookie_jar.clear()
    r = await client.get("/admin/dashboard", headers={**BROWSER, "Cookie": f"tv_session={cookie}"})
    assert r.status == 401


async def test_expired_session(client, stores, tmp_db_path):
    await stores["admin_users"].create("a@x.com", "Alice", "secret", "owner")
    user = await stores["admin_users"].get_by_email("a@x.com")
    secret = admin_mod.server_secret(stores["admin_users"].path)
    old = admin_mod.make_session_cookie(secret, user, now=time.time() - admin_mod.SESSION_MAX_AGE - 60)
    r = await client.get("/admin/dashboard", headers={**BROWSER, "Cookie": f"tv_session={old}"})
    assert r.status == 401


async def test_per_server_secret_file_and_csrf_not_default(client, stores, tmp_db_path):
    await login(client, stores)
    key = os.path.join(os.path.dirname(os.path.abspath(tmp_db_path)), "session.key")
    assert os.stat(key).st_mode & 0o777 == 0o600
    body = await (await client.get("/admin/dashboard")).text()
    csrf = re.search(r'_csrf" value="([a-f0-9]+)"', body).group(1)
    import hmac
    default = hmac.new(b"change-me-csrf-secret", b"", "sha256").hexdigest()[:16]
    assert csrf != default and len(csrf) == 32


async def test_login_rate_limit(client, stores):
    await stores["admin_users"].create("a@x.com", "Alice", "secret", "owner")
    admin_mod.LOGIN_FAILURES.clear()
    for _ in range(admin_mod.LOGIN_MAX_FAILURES):
        r = await client.post("/admin/login", data={"email": "a@x.com", "password": "wrong"})
        assert r.status == 401
    r = await client.post("/admin/login", data={"email": "a@x.com", "password": "secret"}, allow_redirects=False)
    assert r.status == 429
    admin_mod.LOGIN_FAILURES.clear()
