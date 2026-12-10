"""First run: the one-time setup of a fresh server (/setup, then /admin/setup).

A fresh install has no accounts. Until the first one exists:

  * the server makes a one-time setup code, writes it to its log and to
    setup-code.txt beside the database (readable by the service user only);
  * "/" and the admin sign-in page send a browser to /setup;
  * /setup asks for that code and creates the owner account. The code is what
    stops a stranger from claiming a fresh server that is already reachable
    through a tunnel; nobody can read the log or the file without the machine.

Signed in, /admin/setup walks through the rest: the server's public address,
the TV provider (an M3U link, imported in the background) and connecting the
apps. "Finish" sets the setting setup_done=1; the page can be opened again
from the admin later, but it never opens to anyone who is not signed in.
"""
from __future__ import annotations

import hmac
import html
import logging
import os
import secrets
from pathlib import Path
from urllib.parse import urlparse

from aiohttp import web

log = logging.getLogger("tvproxy.setup")

DONE_KEY = "setup_done"
_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"     # no 0/O, 1/I: read off a screen
_CODES: dict[str, str] = {}                         # db path -> the code of this run
MIN_PASSWORD = 10


def code_file(db_path: str) -> Path:
    return Path(db_path).with_name("setup-code.txt")


def setup_code(db_path: str) -> str:
    """The setup code of this run: made once, logged, and written beside the database."""
    code = _CODES.get(db_path)
    if code:
        return code
    raw = "".join(secrets.choice(_ALPHABET) for _ in range(8))
    code = raw[:4] + "-" + raw[4:]
    _CODES[db_path] = code
    try:
        p = code_file(db_path)
        fd = os.open(p, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(code + "\n")
    except OSError as exc:                          # a read-only folder: the log still has it
        log.warning("setup: could not write %s: %s", code_file(db_path), exc)
    log.warning("First run: open /setup in a browser and enter the setup code %s", code)
    return code


def check_code(db_path: str, given: str) -> bool:
    given = (given or "").strip().upper().replace(" ", "")
    if len(given) == 8:
        given = given[:4] + "-" + given[4:]
    return hmac.compare_digest(given.encode(), setup_code(db_path).encode())


def forget_code(db_path: str) -> None:
    _CODES.pop(db_path, None)
    try:
        code_file(db_path).unlink()
    except OSError:
        pass


async def needs_setup(request: web.Request) -> bool:
    return await request.config_dict["admin_users"].count() == 0


# ---------------------------------------------------------------------------
# the page
# ---------------------------------------------------------------------------

_E = html.escape

_CSS = """
:root{color-scheme:dark;--bg:#0b101d;--ink:#eef2f8;--muted:#a9b3c6;--line:rgba(255,255,255,.12);--red:#e52521;--blue:#049cd8;--sky:#7fd3ff}
*{box-sizing:border-box;min-width:0}
html,body{margin:0;min-height:100%}
body{background:radial-gradient(1200px 700px at 85% -10%,rgba(4,156,216,.28),transparent 60%),radial-gradient(900px 600px at -10% 110%,rgba(229,37,33,.22),transparent 60%),var(--bg);color:var(--ink);font:16px/1.55 "Inter","Segoe UI",system-ui,sans-serif;padding:clamp(20px,5vw,64px) max(5vw,16px)}
.wrap{max-width:980px;margin:0 auto;display:grid;grid-template-columns:260px minmax(0,1fr);gap:40px}
.brand{display:flex;align-items:center;gap:12px;font-weight:600;font-size:20px;margin-bottom:32px}
.brand img{width:44px;height:44px}
ol{list-style:none;margin:0;padding:0;display:grid;gap:6px}
ol li{display:flex;gap:12px;align-items:center;padding:10px 12px;border-radius:12px;color:var(--muted)}
ol li b{display:grid;place-items:center;width:28px;height:28px;border-radius:50%;border:1px solid var(--line);font-size:13px;flex:none}
ol li.now{background:rgba(255,255,255,.06);color:var(--ink)}
ol li.now b{background:var(--red);border-color:var(--red);color:#fff}
ol li.done b{background:rgba(129,199,132,.18);border-color:#81c784;color:#81c784}
.card{background:rgba(255,255,255,.05);border:1px solid var(--line);border-radius:20px;padding:clamp(22px,4vw,40px);backdrop-filter:blur(12px)}
h1{font-size:clamp(28px,4vw,38px);line-height:1.1;letter-spacing:-.02em;margin:0 0 10px;font-weight:650}
p{margin:0 0 16px;color:var(--muted);max-width:62ch}
label{display:block;font-weight:600;margin:18px 0 6px;font-size:15px}
.hint{font-weight:400;color:var(--muted);font-size:14px;margin-top:4px}
input{width:100%;font:inherit;font-size:16px;color:var(--ink);background:rgba(0,0,0,.35);border:1px solid var(--line);border-radius:12px;padding:12px 14px;min-height:48px}
input:focus{outline:2px solid var(--sky);outline-offset:1px;border-color:transparent}
input.code{font:600 24px/1 ui-monospace,Consolas,monospace;letter-spacing:.18em;text-transform:uppercase;max-width:260px}
.row{display:flex;gap:12px;flex-wrap:wrap;align-items:center;margin-top:28px}
button,.btn{font:inherit;font-weight:600;border:0;border-radius:999px;padding:12px 24px;min-height:48px;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center}
.primary{background:linear-gradient(135deg,#ef3b2f,#b8141b);color:#fff;box-shadow:0 6px 24px rgba(229,37,33,.35)}
.ghost{background:transparent;color:var(--ink);border:1px solid var(--line)}
button:focus-visible,.btn:focus-visible{outline:2px solid var(--sky);outline-offset:2px}
.err{background:rgba(255,82,82,.12);border:1px solid rgba(255,82,82,.4);color:#ffb4ab;border-radius:12px;padding:12px 14px;margin:0 0 16px}
.ok{color:#81c784}
code,pre{font-family:ui-monospace,Consolas,monospace;font-size:14px}
pre{background:rgba(0,0,0,.4);border:1px solid var(--line);border-radius:12px;padding:12px 14px;overflow-x:auto;color:var(--ink)}
.apps{display:grid;grid-template-columns:repeat(auto-fit,minmax(200px,1fr));gap:12px;margin-top:16px}
.app{border:1px solid var(--line);border-radius:16px;padding:16px;background:rgba(0,0,0,.2)}
.app h3{margin:0 0 6px;font-size:16px}.app p{font-size:14px;margin:0}
.app a{color:var(--sky)}
.bar{height:8px;border-radius:8px;background:rgba(255,255,255,.08);overflow:hidden;margin:8px 0}
.bar i{display:block;height:100%;width:0;background:linear-gradient(90deg,var(--blue),var(--sky));transition:width .4s}
@media(max-width:760px){.wrap{grid-template-columns:minmax(0,1fr);gap:20px}.brand{margin-bottom:12px}ol{grid-auto-flow:column;overflow-x:auto}ol li span{display:none}}
@media(prefers-reduced-motion:reduce){.bar i{transition:none}}
"""

STEPS = [("account", "Your account"), ("server", "Server address"), ("provider", "TV provider"), ("apps", "Connect your apps")]


def _page(step: str, body: str, status: int = 200) -> web.Response:
    idx = [s for s, _ in STEPS].index(step)
    items = "".join(
        f'<li class="{"now" if i == idx else "done" if i < idx else ""}"><b>{"✓" if i < idx else i + 1}</b><span>{_E(label)}</span></li>'
        for i, (_, label) in enumerate(STEPS))
    doc = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8">'
        '<meta name="viewport" content="width=device-width,initial-scale=1">'
        '<title>Set up Berrie TV</title><link rel="icon" href="/favicon.ico" sizes="any">'
        f'<link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><style>{_CSS}</style></head><body>'
        '<div class="wrap"><aside><div class="brand"><img src="/brand/berrie-icon.svg" alt="">Berrie TV</div>'
        f'<ol>{items}</ol></aside><main class="card">{body}</main></div></body></html>')
    return web.Response(text=doc, content_type="text/html", status=status,
                        headers={"Cache-Control": "no-store", "X-Frame-Options": "DENY",
                                 "Referrer-Policy": "no-referrer"})


def _account_form(err: str = "", email: str = "", name: str = "") -> str:
    e = f'<div class="err">{_E(err)}</div>' if err else ""
    return (
        '<h1>Welcome to Berrie TV</h1>'
        '<p>This server is new. Create the owner account first: it signs in to the admin and to the apps.</p>' + e +
        '<form method="post" action="/setup" autocomplete="on">'
        '<label for="code">Setup code<div class="hint">Shown in the server\'s log, and in <code>setup-code.txt</code> next to its database '
        '(<code>sudo cat /var/lib/tv-proxy/setup-code.txt</code>).</div></label>'
        '<input class="code" id="code" name="code" required autocomplete="off" spellcheck="false" placeholder="XXXX-XXXX" maxlength="9">'
        f'<label for="name">Your name</label><input id="name" name="display_name" value="{_E(name)}" required autocomplete="name">'
        f'<label for="email">Email</label><input id="email" type="email" name="email" value="{_E(email)}" required autocomplete="username">'
        f'<label for="pw">Password<div class="hint">At least {MIN_PASSWORD} characters.</div></label>'
        f'<input id="pw" type="password" name="password" required minlength="{MIN_PASSWORD}" autocomplete="new-password">'
        '<div class="row"><button class="primary" type="submit">Create account</button></div></form>')


async def setup_get(request: web.Request) -> web.Response:
    if not await needs_setup(request):
        raise web.HTTPFound("/admin/setup")
    setup_code(request.config_dict["admin_users"].path)          # made (and logged) on the first visit at the latest
    return _page("account", _account_form())


async def setup_post(request: web.Request) -> web.Response:
    from .admin import (SESSION_COOKIE, SESSION_MAX_AGE, _login_blocked, _login_failed,
                        make_session_cookie, server_secret)
    users = request.config_dict["admin_users"]
    if not await needs_setup(request):
        raise web.HTTPFound("/admin/login")
    data = await request.post()
    email = (data.get("email") or "").strip()
    name = (data.get("display_name") or "").strip()
    password = data.get("password") or ""
    ip = request.headers.get("X-Real-IP") or request.remote or ""
    if _login_blocked(ip):
        return _page("account", _account_form("Too many wrong codes. Try again in 15 minutes.", email, name), 429)
    if not check_code(users.path, str(data.get("code") or "")):
        _login_failed(ip)
        return _page("account", _account_form("That setup code is not right. Check the server's log.", email, name), 403)
    if len(password) < MIN_PASSWORD:
        return _page("account", _account_form(f"Choose a password of at least {MIN_PASSWORD} characters.", email, name), 400)
    ok, reason = await users.create(email, name, password, "owner")
    if not ok:
        msg = {"invalid-email": "That email address does not look right."}.get(reason, "The account could not be created.")
        return _page("account", _account_form(msg, email, name), 400)
    user = await users.verify(email, password)
    await request.config_dict["audit"].add(action="admin.bootstrap", actor_id=user["id"], actor_email=user["email"],
                                           target_type="admin_user", target_id=user["id"], details='{"via":"setup"}', ip=ip)
    forget_code(users.path)
    cookie = make_session_cookie(server_secret(users.path), user)
    raise web.HTTPFound("/admin/setup?step=server", headers={
        "Set-Cookie": f"{SESSION_COOKIE}={cookie}; HttpOnly; Path=/admin; SameSite=Strict; Max-Age={SESSION_MAX_AGE}"})


# ---- signed in: /admin/setup ----

def _csrf(request: web.Request) -> str:
    from .admin import _csrf_value
    return f'<input type="hidden" name="_csrf" value="{_E(_csrf_value(request))}">'


def _guess_url(request: web.Request) -> str:
    host = request.headers.get("X-Forwarded-Host") or request.host
    scheme = request.headers.get("X-Forwarded-Proto") or request.scheme
    return f"{scheme}://{host}"


async def admin_setup_get(request: web.Request) -> web.Response:
    settings = request.app["settings_store"]
    step = request.query.get("step") or "server"
    err = request.query.get("err") or ""
    e = f'<div class="err">{_E(err)}</div>' if err else ""
    if step == "provider":
        conns = await request.app["connections"].list_all()
        have = (f'<p class="ok">✓ Already set up: {", ".join(_E(c["name"]) for c in conns)}. You can add another, or skip.</p>'
                if conns else "")
        user = request.get("admin_user") or {}
        body = (
            '<h1>Add your TV provider</h1>'
            '<p>Paste the M3U link your provider gave you. Berrie TV imports the channels in the background; '
            'the link stays on this server and is never sent to the apps.</p>' + have + e +
            f'<form method="post" action="/admin/setup/provider">{_csrf(request)}'
            '<label for="name">Name<div class="hint">Only for you, in the admin.</div></label>'
            '<input id="name" name="name" value="My provider" required>'
            '<label for="url">M3U link</label>'
            '<input id="url" name="base_url" type="url" required placeholder="https://provider.example/get.php?username=…&amp;type=m3u_plus" spellcheck="false">'
            '<label for="viewer">Who watches<div class="hint">A viewer gets the channels; the apps sign in with your account and watch as this viewer.</div></label>'
            f'<input id="viewer" name="viewer_name" value="{_E(user.get("display_name") or "Home")}" required>'
            '<label for="groups">Only these groups (optional)<div class="hint">Part of a group name, e.g. "NL" to import only Dutch channels. Empty: everything.</div></label>'
            '<input id="groups" name="group_filter" placeholder="NL">'
            '<div class="row"><button class="primary" type="submit">Import channels</button>'
            '<a class="btn ghost" href="/admin/setup?step=apps">Skip for now</a></div></form>')
        return _page("provider", body)
    if step == "apps":
        job = request.query.get("job") or ""
        public = (await settings.get("public_url")) or _guess_url(request)
        progress = ""
        if job:
            progress = (
                '<p id="imp">Importing channels…</p><div class="bar"><i id="bar"></i></div>'
                '<script>(function(){var j=' + _js(job) + ';function t(){fetch("/admin/connections/import/"+encodeURIComponent(j),{credentials:"same-origin"})'
                '.then(function(r){return r.json()}).then(function(s){var p=document.getElementById("imp"),b=document.getElementById("bar");'
                'var n=s.imported||0,all=s.total||0;b.style.width=(all?Math.round(100*n/all):(s.status==="done"?100:10))+"%";'
                'if(s.status==="done"){p.textContent="✓ "+n+" channels imported.";p.className="ok";b.style.width="100%";return}'
                'if(s.status==="error"){p.textContent="The import failed: "+(s.error||"check the link in Connections");p.className="err";return}'
                'p.textContent="Importing channels… "+n+(all?" of "+all:"");setTimeout(t,1500)}).catch(function(){setTimeout(t,3000)})}t()})()</script>')
        body = (
            '<h1>Connect your apps</h1>' + progress +
            '<p>Install Berrie TV on your TV, phone or computer. Each app asks for this server\'s address and your account.</p>'
            f'<pre>{_E(public)}</pre>'
            '<div class="apps">'
            '<div class="app"><h3>Android TV and phones</h3><p>On the device, open <code>' + _E(public) + '/dl</code> in a browser or the Downloader app, '
            'or download the APK under <a href="/admin/app">Apps</a>.</p></div>'
            '<div class="app"><h3>Windows and Ubuntu</h3><p>Installers under <a href="/admin/app">Apps</a>. The app updates itself.</p></div>'
            '<div class="app"><h3>LG webOS TV</h3><p>Put the TV in developer mode and install the <code>.ipk</code> with <code>ares-install</code>; '
            'see the setup guide.</p></div>'
            '<div class="app"><h3>Any player</h3><p>A personal M3U link per viewer, under <a href="/admin/viewers">Viewers</a>, for VLC, Kodi or TiviMate.</p></div>'
            '</div>'
            f'<form method="post" action="/admin/setup/finish">{_csrf(request)}'
            '<div class="row"><button class="primary" type="submit">Finish and open the admin</button></div></form>')
        return _page("apps", body)
    public = (await settings.get("public_url")) if await settings.get(DONE_KEY) == "1" else ""
    body = (
        '<h1>Where can the apps find this server?</h1>'
        '<p>The address your TV, phone and computer use, with https if it is reachable from outside '
        '(for example through a Cloudflare Tunnel). On a home network only, the local address is fine.</p>' + e +
        f'<form method="post" action="/admin/setup/server">{_csrf(request)}'
        '<label for="url">Public address</label>'
        f'<input id="url" name="public_url" type="url" required value="{_E(public or _guess_url(request))}" spellcheck="false">'
        '<div class="row"><button class="primary" type="submit">Continue</button></div></form>')
    return _page("server", body)


def _js(s: str) -> str:
    import json
    return json.dumps(s).replace("<", "\\u003c")


async def admin_setup_server(request: web.Request) -> web.Response:
    data = await request.post()
    url = (data.get("public_url") or "").strip().rstrip("/")
    p = urlparse(url)
    if p.scheme not in ("http", "https") or not p.hostname or p.path not in ("", "/") or p.query:
        raise web.HTTPFound("/admin/setup?step=server&err=" + _q("Give an address like https://tv.example.com"))
    await request.app["settings_store"].set("public_url", url)
    raise web.HTTPFound("/admin/setup?step=provider")


async def admin_setup_provider(request: web.Request) -> web.Response:
    from .admin import _queue_m3u_import
    data = await request.post()
    name = (data.get("name") or "").strip() or "My provider"
    url = (data.get("base_url") or "").strip()
    viewer = (data.get("viewer_name") or "").strip()
    groups = (data.get("group_filter") or "").strip().casefold()
    host = urlparse(url).hostname or ""
    if urlparse(url).scheme not in ("http", "https") or not host:
        raise web.HTTPFound("/admin/setup?step=provider&err=" + _q("That does not look like an M3U link (http:// or https://)."))
    conns = request.app["connections"]
    ok, reason = await conns.create(name, url, "", host, 5, 30)
    if not ok:
        raise web.HTTPFound("/admin/setup?step=provider&err=" + _q(
            "A provider with that name exists already; choose another name." if reason.startswith("name-exists") else "Could not save the provider."))
    conn = next(c for c in await conns.list_all() if c["name"] == name)
    job = _queue_m3u_import(request.app, conn, viewer, groups)
    raise web.HTTPFound("/admin/setup?step=apps&job=" + _q(job))


async def admin_setup_finish(request: web.Request) -> web.Response:
    await request.app["settings_store"].set(DONE_KEY, "1")
    raise web.HTTPFound("/admin/dashboard")


def _q(s: str) -> str:
    from urllib.parse import quote
    return quote(s, safe="")


def add_public_routes(app: web.Application) -> None:
    app.router.add_get("/setup", setup_get)
    app.router.add_post("/setup", setup_post)


def add_admin_routes(sub: web.Application) -> None:
    sub.router.add_get("/setup", admin_setup_get)
    sub.router.add_post("/setup/server", admin_setup_server)
    sub.router.add_post("/setup/provider", admin_setup_provider)
    sub.router.add_post("/setup/finish", admin_setup_finish)
