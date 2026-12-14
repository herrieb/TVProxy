"""Admin web UI.

Provides:
  /admin/                     redirect to /admin/dashboard
  /admin/login (GET/POST)     form login
  /admin/logout (POST)        clear session cookie
  /admin/dashboard (GET)      overview
  /admin/connections (CRUD)
  /admin/channels (CRUD + test-stream)
  /admin/viewers (CRUD + token regenerate)
  /admin/sessions (list/terminate)
  /admin/admins (CRUD + change password)
  /admin/settings (GET/POST)
  /admin/logs (list)
  /admin/system (status + restart buttons)

The first admin is made on /setup (app/setup.py), or via POST /admin/admins/bootstrap
(with the setup code from the log) when zero
admins exist.  Subsequent admin creation requires owner role.
"""

from __future__ import annotations

import asyncio
import base64
import hmac
import json
import logging
import os
import re
import secrets
import time
from datetime import datetime, timedelta
from typing import Optional
from urllib.parse import urlparse
from zoneinfo import ZoneInfo

import aiohttp
from aiohttp import web

from .security import constant_time_eq, token_is_valid


SESSION_COOKIE = "tv_session"
LOGIN_FAILURES: dict[str, list[float]] = {}   # ip -> recent failed login times
LOGIN_MAX_FAILURES = 10                       # per LOGIN_WINDOW seconds
LOGIN_WINDOW = 15 * 60
_SECRETS: dict[str, bytes] = {}


def server_secret(db_path: str) -> bytes:
    """This server's secret for signing sessions and CSRF tokens.

    TVPROXY_SESSION_SECRET when set; otherwise a random key created once in
    session.key next to the database (0600), so every server has its own and
    nothing has to be configured. Changing it logs everybody out."""
    env = os.environ.get("TVPROXY_SESSION_SECRET", "")
    if env:
        return env.encode()
    if db_path not in _SECRETS:
        key_file = os.path.join(os.path.dirname(os.path.abspath(db_path)), "session.key")
        try:
            with open(key_file, "rb") as fh:
                key = fh.read().strip()
        except FileNotFoundError:
            key = secrets.token_hex(32).encode()
            try:
                fd = os.open(key_file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
                with os.fdopen(fd, "wb") as fh:
                    fh.write(key)
            except FileExistsError:           # another process was first
                with open(key_file, "rb") as fh:
                    key = fh.read().strip()
        _SECRETS[db_path] = key
    return _SECRETS[db_path]


def _sign(secret: bytes, purpose: str, value: str) -> str:
    return hmac.new(secret, f"{purpose}|{value}".encode(), "sha256").hexdigest()


def make_session_cookie(secret: bytes, user: dict, now: float | None = None) -> str:
    """id|email|issued, signed; the signature also covers the password hash, so
    changing the password ends all sessions of that admin."""
    payload = f"{user['id']}|{user['email']}|{int(time.time() if now is None else now)}"
    sig = _sign(secret, "session", payload + "|" + user["password_hash"])
    return base64.urlsafe_b64encode(payload.encode()).decode() + "." + sig


def _login_blocked(ip: str, now: float | None = None) -> bool:
    now = time.time() if now is None else now
    recent = [t for t in LOGIN_FAILURES.get(ip, []) if now - t < LOGIN_WINDOW]
    LOGIN_FAILURES[ip] = recent
    return len(recent) >= LOGIN_MAX_FAILURES


def _login_failed(ip: str) -> None:
    LOGIN_FAILURES.setdefault(ip, []).append(time.time())
SESSION_MAX_AGE = 86400 * 7

logger = logging.getLogger("tvproxy")

IMPORT_JOBS: dict[str, dict] = {}


# ---------------------------------------------------------------------------
# HTML helpers
# ---------------------------------------------------------------------------


_HTML_HEAD = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>Berrie TV Admin</title>
<link rel="icon" href="/favicon.ico" sizes="any"><link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><link rel="apple-touch-icon" href="/brand/berrie-icon-180.png">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
  :root { color-scheme: dark; --blue:#0879d1; --line:#4a9bd866; }
  * { box-sizing: border-box; }
   body { font-family: "Segoe UI", Arial, sans-serif; max-width: 1400px;
          margin: 0 auto; padding: 1.5rem 1.2rem 3rem; line-height: 1.45;
         color: #e8f4ff; background: radial-gradient(ellipse at 50% -20%, #1b6da8 0, #09294d 38%, #030b18 85%); min-height: 100vh; }
  body:before { content:""; position:fixed; inset:0; pointer-events:none; opacity:.12;
                background: repeating-linear-gradient(0deg, transparent 0 3px, #fff 4px); }
   header { display: flex; align-items: center; justify-content: space-between;
            border-bottom: 1px solid var(--line); padding-bottom: 1rem; margin-bottom: 1.4rem;
            gap: 1rem; position:relative; }
   header:before { content:"TVPROXY / CONTROL"; position:absolute; top:-.9rem; left:0; color:#76c9ef99; font-size:.65rem; letter-spacing:.18em; }
   h1 { font-size: 1.65rem; font-weight: 300; letter-spacing: .04em; margin: 0; text-shadow: 0 0 16px #52b8ff99; }
  h2 { font-weight: 300; letter-spacing: .03em; color: #bde4ff; }
   nav.main { display:flex; align-items:stretch; gap:.55rem; min-width:0; }
   .nav-group { display:flex; flex-wrap:wrap; gap:.18rem; padding:.18rem; border:1px solid #4a9bd844; border-radius:.55rem; background:#03172b88; }
   .nav-group:before { content:attr(data-label); display:block; width:100%; padding:.12rem .5rem .05rem; color:#75b9d899; font-size:.6rem; letter-spacing:.14em; text-transform:uppercase; }
   nav.main a { padding: .48rem .62rem; border-radius: .35rem; color: #b9dff3; text-decoration: none; white-space:nowrap; font-size:.88rem; }
   nav.main a:hover { color:white; background:#12649b99; }
   nav.main a.active { color:white; background:linear-gradient(135deg,#1da8ef,#0756a0); box-shadow:0 0 14px #168de266; }
   nav span.user { display:flex; align-items:center; gap:.4rem; color:#9dc6e8; font-size:.82em; white-space:normal; padding:.4rem .2rem; }
  table { border-collapse: separate; border-spacing: 0; width: 100%; background: #061a31bb; border: 1px solid var(--line); border-radius: .45rem; overflow: hidden; }
  th, td { padding: .65rem .7rem; border-bottom: 1px solid #4a9bd833;
           text-align: left; vertical-align: top; }
  th { background: linear-gradient(#15588d, #0b365e); color: #d9f1ff; font-weight: 500; }
  tr:last-child td { border-bottom: 0; }
  code { background: #021225aa; color: #b9e7ff; padding: .12rem .35rem; border-radius: .2rem; }
  input[type=text], input[type=email], input[type=password], input[type=url],
  input[type=number], input[type=datetime-local], textarea, select {
    width: 100%; box-sizing: border-box; padding: .45rem .55rem;
    border: 1px solid #4a9bd888; border-radius: .3rem;
    background: #021a33cc; color: inherit; font-family: inherit;
  }
  label { display: block; font-weight: 600; margin-top: .8rem; }
  .row { display: flex; gap: 1rem; align-items: center; flex-wrap: wrap; }
  button { padding: .5rem .9rem; border: 1px solid #4a9bd888;
           border-radius: .3rem; background: linear-gradient(#176ca4, #0a3b69); color: inherit;
           cursor: pointer; }
  button:hover { filter: brightness(1.25); box-shadow: 0 0 12px #168de255; }
  button.primary { background: linear-gradient(#31a9ff, #0871c8); color: white; border-color: #67c4ff; }
  button.danger  { background: linear-gradient(#d44c4c, #861f2a); color: white; border-color: #ec7777; }
  .msg { padding: .7rem .9rem; border-radius: .3rem; margin-bottom: 1rem; border: 1px solid #4a9bd855; }
  .msg.ok   { background: #3d8a3d44; border-color: #8bd45099; }
  .msg.err  { background: #991b1b66; border-color: #ee7777aa; }
  .muted { color: #8fb2cf; font-size: .9em; }
  form.inline { display: inline; }
  .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 1rem; }
   @media (max-width: 900px) { header { flex-wrap:wrap; } nav.main { width:100%; overflow-x:auto; padding-bottom:.2rem; } .nav-group { min-width:max-content; } }
   @media (max-width: 700px) { .grid { grid-template-columns: 1fr; } header { padding-top:.8rem; } nav.main { display:block; } .nav-group { margin-bottom:.4rem; } }
  .login-card { padding: 1.25rem; border: 1px solid var(--line); border-radius: .45rem;
                background: linear-gradient(135deg, #155486aa, #061b36dd); box-shadow: 0 8px 28px #0005; }
  body > .login-card { max-width: 380px; margin: 5rem auto; }
  pre.kv { background: #021225cc; padding: .8rem; border: 1px solid var(--line); border-radius: .3rem; overflow: auto; }
  .pill { display: inline-block; padding: .1rem .5rem; border-radius: 1rem;
          background: #17679b88; font-size: .85em; }
  .pill.ok   { background: #398a4d99; color: #d8ffd9; }
  .pill.err  { background: #a72e3d99; }
  .pill.warn { background: #a6671b99; color: #ffe6a8; }
</style>
<script>
document.addEventListener('click', function(e) {
  var b = e.target.closest('.copy-rec');
  if (!b) return;
  var t = document.getElementById(b.dataset.target);
  if (!t) return;
  var done = function() {
    var old = b.textContent;
    b.textContent = 'Copied';
    b.disabled = true;
    setTimeout(function() { b.textContent = old; b.disabled = false; }, 1800);
  };
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(t.value).then(done, done);
  } else {
    t.select(); document.execCommand('copy'); done();
  }
});
</script>
</head>
<body>
"""


_HTML_FOOT = "</body></html>"


def _html_escape(value) -> str:
    if value is None:
        return ""
    s = str(value)
    return (
        s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
        .replace("'", "&#39;")
    )


NAV_ITEMS = [
    ("Dashboard",   "/admin/dashboard"),
    ("Viewers",     "/admin/viewers"),
    ("Channels",    "/admin/channels"),
    ("Connections", "/admin/connections"),
    ("Recordings",  "/admin/recordings"),
    ("Auto-record", "/admin/autorecord"),
    ("Sessions",    "/admin/sessions"),
    ("Logs",        "/admin/logs"),
    ("Errors",      "/admin/errors"),
    ("System",      "/admin/system"),
    ("Settings",    "/admin/settings"),
    ("Admins",      "/admin/admins"),
    ("App",         "/admin/app"),
    ("Media",       "/admin/media"),
    ("Radio",       "/admin/radio"),
    ("Adult",       "/admin/adult"),
    ("Partner",     "/admin/partner"),
    ("Games",       "/admin/games"),
]

# Pages an app-only (viewer role) account may open on the site.
VIEWER_PATHS = ("/admin/app", "/admin/app/download", "/admin/app/download/windows", "/admin/app/download/linux", "/admin/logout")


def _nav(request: web.Request, current: str) -> str:
    user = request.get("admin_user")
    if not user:
        return ""
    groups = {
        "Operate": NAV_ITEMS[:6],
        "Monitor": NAV_ITEMS[6:10],
        "Configure": NAV_ITEMS[10:],
    }
    if user.get("role") == "viewer":
        groups = {"App": [("App", "/admin/app")]}
    links = []
    for group, items in groups.items():
        links.append(f'<div class="nav-group" data-label="{group}">')
        for label, href in items:
            active = ' class="active"' if href == current else ""
            links.append(f'<a{active} href="{href}">{label}</a>')
        links.append("</div>")
    name = _html_escape(user.get("display_name") or user.get("email") or "")
    role = _html_escape(user.get("role", ""))
    user_html = (
        f'<span class="user">{name} <span class="pill">{role}</span></span>'
        '<form class="inline" method="post" action="/admin/logout">'
        f'<input type="hidden" name="_csrf" value="{_csrf_value(request)}">'
        '<button class="danger" type="submit">Logout</button></form>'
    )
    return f'<nav class="main">{"".join(links)}</nav>{user_html}'


def _csrf_value(request: web.Request) -> str:
    cookie = request.cookies.get(SESSION_COOKIE) or ""
    return _sign(server_secret(request.app["admin_users"].path), "csrf", cookie)[:32]


def _render(
    request: web.Request, title: str, current: str, body: str, status: int = 200
) -> web.Response:
    nav = _nav(request, current)
    html = _HTML_HEAD + f'<header><h1><img src="/brand/berrie-icon.svg" alt="Berrie TV" title="Berrie TV" style="width:42px;height:42px;vertical-align:middle;margin-right:.55rem">{_html_escape(title)}</h1>{nav}</header>' + body + _HTML_FOOT
    return web.Response(text=html, content_type="text/html", status=status)


def _flash_set(app: web.Application, kind: str, message: str) -> None:
    app["_flash"] = (kind, message)


def _flash_consume(app: web.Application) -> str:
    pair = app.pop("_flash", None)
    if not pair:
        return ""
    kind, message = pair
    return f'<div class="msg {kind}">{_html_escape(message)}</div>'


# ---------------------------------------------------------------------------
# Auth / sessions
# ---------------------------------------------------------------------------


async def _resolve_session(
    request: web.Request, admin_users
) -> Optional[dict]:
    """The admin of a valid, signed, unexpired session cookie, else None."""
    cookie = request.cookies.get(SESSION_COOKIE)
    if not cookie or "." not in cookie:
        return None
    encoded, _, sig = cookie.rpartition(".")
    try:
        payload = base64.urlsafe_b64decode(encoded.encode("ascii")).decode("utf-8")
        aid, email, issued = payload.split("|", 2)
        aid, issued = int(aid), int(issued)
    except (ValueError, UnicodeDecodeError):
        return None
    if not 0 <= time.time() - issued <= SESSION_MAX_AGE:
        return None
    user = await admin_users.get_by_email(email)
    if not user or user["id"] != aid:
        return None
    expected = _sign(server_secret(admin_users.path), "session", payload + "|" + user["password_hash"])
    if not hmac.compare_digest(expected, sig):
        return None
    return await admin_users.get(aid)       # without the password hash


async def _authenticate(request: web.Request, admin_users) -> Optional[dict]:
    # Cookie session
    user = await _resolve_session(request, admin_users)
    if user:
        return user
    # HTTP Basic
    auth = request.headers.get("Authorization", "")
    if auth.lower().startswith("basic "):
        try:
            raw = base64.b64decode(auth.split(" ", 1)[1]).decode("utf-8", errors="replace")
            if ":" in raw:
                ip = request.remote or ""
                if _login_blocked(ip):
                    return None
                email, _, pw = raw.partition(":")
                user = await admin_users.verify(email, pw)
                if not user:
                    _login_failed(ip)
                return user
        except Exception:
            return None
    return None


def _is_browser(request: web.Request) -> bool:
    ua = request.headers.get("User-Agent", "").lower()
    return any(
        x in ua for x in ("mozilla", "chrome", "safari", "firefox", "edge", "webkit")
    )


@web.middleware
async def admin_auth_middleware(request: web.Request, handler):
    if not request.path.startswith("/admin"):
        return await handler(request)
    # Public admin paths
    if request.path in ("/admin/login",):
        return await handler(request)
    if request.path == "/admin/admins/bootstrap" and request.method == "POST":
        return await handler(request)

    admin_users = request.app["admin_users"]
    user = await _authenticate(request, admin_users)
    if user is None:
        if request.method == "GET" and _is_browser(request):
            loc = "/admin/login"
            if request.path != "/admin/":
                loc += "?next=" + request.path
                if request.query_string:
                    loc += "?" + request.query_string
            return web.Response(status=302, headers={"Location": loc}, text="")
        return web.Response(
            status=401,
            headers={"WWW-Authenticate": 'Basic realm="Berrie TV Admin", charset="UTF-8"'},
            text="Authentication required",
            content_type="text/plain",
        )
    if user.get("role") == "viewer" and request.path not in VIEWER_PATHS:
        if request.method == "GET" and request.path in ("/admin", "/admin/", "/admin/dashboard"):
            raise web.HTTPFound("/admin/app")
        return web.Response(status=403, text="This account is for the app only.",
                            content_type="text/plain")
    request["admin_user"] = user
    return await handler(request)


# ---------------------------------------------------------------------------
# In-memory session registry (active viewer sessions)
# ---------------------------------------------------------------------------


class SessionRegistry:
    """Track currently-active HLS viewer sessions for /admin/sessions.

    In-memory only; lost on restart, by design (cheaper than writing to
    SQLite on every request).  Sessions older than STALE_AFTER are
    reaped on each call to list().
    """

    STALE_AFTER = 60.0  # seconds without activity before considered stale

    def __init__(self) -> None:
        self._sessions: dict[str, dict] = {}
        self._lock = asyncio.Lock()

    async def touch(
        self,
        viewer_id: int,
        channel_id: int,
        request: web.Request,
        started_at: Optional[float] = None,
    ) -> None:
        ip = request.remote or ""
        ua = request.headers.get("User-Agent", "")[:200]
        key = f"{viewer_id}:{channel_id}:{ip}:{ua}"
        now = time.time()
        async with self._lock:
            entry = self._sessions.get(key)
            if entry is None:
                entry = {
                    "id": key,
                    "viewer_id": viewer_id,
                    "channel_id": channel_id,
                    "ip": ip,
                    "user_agent": ua,
                    "started_at": started_at or now,
                }
                self._sessions[key] = entry
            entry["last_seen"] = now

    async def list(self) -> list[dict]:
        now = time.time()
        async with self._lock:
            stale = [k for k, v in self._sessions.items()
                     if now - v.get("last_seen", 0) > self.STALE_AFTER]
            for k in stale:
                self._sessions.pop(k, None)
            return list(self._sessions.values())

    async def terminate(self, session_id: str) -> bool:
        async with self._lock:
            return self._sessions.pop(session_id, None) is not None

    async def count(self) -> int:
        return len(await self.list())


# ---------------------------------------------------------------------------
# CSRF
# ---------------------------------------------------------------------------


async def csrf_token(request: web.Request) -> str:
    """Stateless CSRF token: derived from session cookie.  Both must be
    present and matched to validate a form post.
    """
    return _csrf_value(request)


async def check_csrf(request: web.Request) -> bool:
    if request.method != "POST":
        return True
    # The verdict is remembered: the CSRF middleware checks first and the
    # handler may check again, but the form body can only be read once.
    cached = request.get("_csrf_ok")
    if cached is not None:
        return cached
    expected = await csrf_token(request)
    # In an htmx-less setup, accept form token OR a header.
    form_tok = (await request.post()).get("_csrf") if request.can_read_body else None
    if form_tok and constant_time_eq(str(form_tok), expected):
        ok = True
    elif constant_time_eq(request.headers.get("X-CSRF-Token", ""), expected):
        ok = True
    elif not request.cookies.get(SESSION_COOKIE):
        # Also accept if no cookie was set (first-admin bootstrap)
        ok = True
    else:
        ok = False
    request["_csrf_ok"] = ok
    return ok


@web.middleware
async def csrf_middleware(request: web.Request, handler):
    if not request.path.startswith("/admin"):
        return await handler(request)
    # Login and first-admin bootstrap cannot be CSRF-protected because
    # they're the entry points that create the session cookie itself.
    if request.path in ("/admin/login", "/admin/admins/bootstrap"):
        return await handler(request)
    if request.method == "POST":
        if not await check_csrf(request):
            return web.Response(status=403, text="CSRF check failed",
                                content_type="text/plain")
    return await handler(request)


# ---------------------------------------------------------------------------
# Subapp factory
# ---------------------------------------------------------------------------


def make_admin_subapp(stores: dict) -> web.Application:
    sub = web.Application(middlewares=[admin_auth_middleware, csrf_middleware],
                           client_max_size=16 * 1024 * 1024)   # a ROM upload (up to 8 MB)

    sub["admin_users"] = stores["admin_users"]
    sub["viewers"]     = stores["viewers"]
    sub["channels"]    = stores["channels"]
    sub["connections"] = stores["connections"]
    sub["audit"]       = stores["audit"]
    sub["settings_store"] = stores["settings"]
    sub["recordings"] = stores["recordings"]
    sub["sessions_registry"] = SessionRegistry()

    # Routes
    sub.router.add_get("/", admin_root)
    sub.router.add_get("/login", admin_login_get)
    sub.router.add_post("/login", admin_login_post)
    sub.router.add_post("/logout", admin_logout)

    sub.router.add_get("/dashboard", admin_dashboard)
    sub.router.add_get("/connections", admin_connections_get)
    sub.router.add_post("/connections", admin_connections_post)
    sub.router.add_post("/connections/{id}/update", admin_connection_update_channels)
    sub.router.add_get("/connections/import/{job_id}", admin_import_status)
    sub.router.add_get("/connections/{id}/edit", admin_connections_edit_get)
    sub.router.add_post("/connections/{id}", admin_connections_update)
    sub.router.add_post("/connections/{id}/delete", admin_connections_delete)
    sub.router.add_post("/connections/{id}/test", admin_connections_test)
    sub.router.add_post("/connections/{id}/streams", admin_connection_streams)
    sub.router.add_get("/recordings", admin_recordings_get)
    sub.router.add_post("/recordings", admin_recordings_post)
    sub.router.add_post("/recordings/delete-selected", admin_recordings_delete_selected)
    sub.router.add_get("/recordings/channels", admin_recording_channels_get)
    sub.router.add_get("/recordings/{id}/play", admin_recording_play)
    sub.router.add_get("/recordings/{id}/edit", admin_recording_edit_get)
    sub.router.add_post("/recordings/{id}/edit", admin_recording_edit_post)
    sub.router.add_get("/recordings/{id}/file", admin_recording_file)
    sub.router.add_get("/recordings/{id}/download", admin_recording_download)
    sub.router.add_post("/recordings/{id}/delete", admin_recording_delete)
    sub.router.add_post("/recordings/{id}/cancel", admin_recording_cancel)

    sub.router.add_get("/channels", admin_channels_get)
    sub.router.add_post("/channels", admin_channels_post)
    sub.router.add_post("/channels/update", admin_channels_update_all)
    sub.router.add_get("/channels/group", admin_channels_group_get)
    sub.router.add_get("/channels/{id}/edit", admin_channels_edit_get)
    sub.router.add_post("/channels/{id}", admin_channels_update)
    sub.router.add_post("/channels/{id}/delete", admin_channels_delete)
    sub.router.add_post("/channels/{id}/test", admin_channels_test)

    sub.router.add_get("/viewers", admin_viewers_get)
    sub.router.add_post("/viewers", admin_viewers_post)
    sub.router.add_get("/viewers/channels", admin_viewer_channels_group_get)
    sub.router.add_get("/viewers/{id}/edit", admin_viewers_edit_get)
    sub.router.add_post("/viewers/{id}", admin_viewers_update)
    sub.router.add_post("/viewers/{id}/delete", admin_viewers_delete)
    sub.router.add_post("/viewers/{id}/token", admin_viewers_regen_token)
    sub.router.add_post("/viewers/{id}/assistant", admin_viewers_assistant)
    sub.router.add_post("/viewers/{id}/short", admin_viewers_short_toggle)
    sub.router.add_post("/viewers/{id}/short-code", admin_viewers_short_regen)

    sub.router.add_get("/sessions", admin_sessions_get)
    sub.router.add_post("/sessions/{id}/terminate", admin_sessions_terminate)

    sub.router.add_get("/admins", admin_admins_get)
    sub.router.add_post("/admins", admin_admins_post)
    sub.router.add_get("/admins/{id}/edit", admin_admins_edit_get)
    sub.router.add_post("/admins/{id}", admin_admins_update)
    sub.router.add_post("/admins/{id}/delete", admin_admins_delete)
    sub.router.add_post("/admins/{id}/password", admin_admins_change_password)
    sub.router.add_post("/admins/bootstrap", admin_admins_bootstrap)
    from . import setup as setup_mod
    setup_mod.add_admin_routes(sub)                  # /admin/setup: the rest of the first run
    sub.router.add_post("/devices/{id}/revoke", admin_device_revoke)

    sub.router.add_get("/settings", admin_settings_get)
    sub.router.add_post("/settings", admin_settings_post)

    sub.router.add_get("/logs", admin_logs_get)

    sub.router.add_get("/app", admin_app_get)
    sub.router.add_get("/app/download", admin_app_download)
    sub.router.add_get("/app/download/{platform}", admin_desktop_download)

    sub.router.add_get("/radio", admin_radio_get)
    sub.router.add_post("/radio", admin_radio_add)
    sub.router.add_post("/radio/{id}/edit", admin_radio_edit)
    sub.router.add_post("/radio/{id}/{action}", admin_radio_action)
    sub.router.add_get("/media", admin_media_get)
    sub.router.add_post("/media/locations", admin_media_add)
    sub.router.add_post("/media/locations/{key}/delete", admin_media_delete)
    sub.router.add_post("/media/scan", admin_media_scan)
    sub.router.add_post("/media/tmdb", admin_media_tmdb)
    sub.router.add_post("/media/opensubtitles", admin_media_opensubtitles)
    sub.router.add_get("/errors", admin_errors_get)
    sub.router.add_post("/errors/{id}/delete", admin_errors_delete)
    sub.router.add_post("/errors/clear", admin_errors_clear)

    sub.router.add_get("/system", admin_system_get)
    sub.router.add_post("/system/restart", admin_system_restart)

    from .admin_autorecord import add_routes as _autorecord_routes
    _autorecord_routes(sub)

    from .admin_adult import add_routes as _adult_routes
    _adult_routes(sub)

    from .admin_partner import add_routes as _partner_routes
    _partner_routes(sub)                             # /admin/partner: the partner server (docs/PARTNER.md)

    from .admin_games import add_routes as _games_routes
    _games_routes(sub)                               # /admin/games: the family's own game ROMs

    return sub


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _is_admin(request: web.Request) -> bool:
    u = request.get("admin_user")
    return bool(u and u.get("role") == "admin")


def _is_owner(request: web.Request) -> bool:
    u = request.get("admin_user")
    return bool(u and u.get("role") == "owner")


def _require_admin(request: web.Request) -> Optional[web.Response]:
    if not (request.get("admin_user")):
        return web.Response(status=401, text="Authentication required",
                            content_type="text/plain")
    return None


async def _emit_csrf_field(request: web.Request) -> str:
    tok = await csrf_token(request)
    return f'<input type="hidden" name="_csrf" value="{tok}">'


async def _audit(request: web.Request, action: str, target_type: str,
                 target_id: Optional[int], details: dict) -> None:
    user = request.get("admin_user") or {}
    ip = request.remote or ""
    await request.app["audit"].add(
        action=action,
        actor_id=user.get("id"),
        actor_email=user.get("email", ""),
        target_type=target_type,
        target_id=target_id,
        details=json.dumps(details, default=str),
        ip=ip,
    )


# ---------------------------------------------------------------------------
# Handlers
# ---------------------------------------------------------------------------


async def admin_root(request: web.Request) -> web.Response:
    raise web.HTTPFound("/admin/dashboard")


# ---- Login ----


def _login_html(error: Optional[str] = None, next_path: str = "/admin/") -> str:
    err = (
        f'<div class="msg err">{_html_escape(error)}</div>'
        if error
        else ""
    )
    return (
        _HTML_HEAD
        + '<div class="login-card">'
        + '<h1><img src="/brand/berrie-icon.svg" alt="" style="width:56px;height:56px;vertical-align:middle;margin-right:.6rem">Berrie TV Admin</h1>'
        + err
        + '<form method="post" action="/admin/login">'
        + f'<input type="hidden" name="next" value="{_html_escape(next_path)}">'
        + '<label>Email</label>'
        + '<input type="email" name="email" autocomplete="username" required>'
        + '<label>Password</label>'
        + '<input type="password" name="password" autocomplete="current-password" required>'
        + '<p><button class="primary" type="submit">Sign in</button></p>'
        + "</form></div>" + _HTML_FOOT
    )


async def admin_login_get(request: web.Request) -> web.Response:
    if await request.app["admin_users"].count() == 0:
        raise web.HTTPFound("/setup")                # a fresh install: nobody to sign in yet
    nxt = request.query.get("next") or "/admin/"
    if not nxt.startswith("/admin") or nxt.startswith("//"):
        nxt = "/admin/"
    return web.Response(text=_login_html(next_path=nxt), content_type="text/html")


async def admin_login_post(request: web.Request) -> web.Response:
    data = await request.post()
    email = (data.get("email") or "").strip()
    password = data.get("password") or ""
    nxt = (data.get("next") or "/admin/").strip()
    if not nxt.startswith("/admin") or nxt.startswith("//"):
        nxt = "/admin/"
    ip = request.remote or ""
    if _login_blocked(ip):
        return web.Response(
            text=_login_html(error="Too many failed logins. Try again in 15 minutes.", next_path=nxt),
            content_type="text/html",
            status=429,
        )
    user = await request.app["admin_users"].verify(email, password)
    if not user:
        _login_failed(ip)
        return web.Response(
            text=_login_html(error="Invalid email or password.", next_path=nxt),
            content_type="text/html",
            status=401,
        )
    # record login
    await request.app["admin_users"].record_login(user["id"], request.remote or "")
    await _audit(request, "admin.login", "admin_user", user["id"],
                 {"email": user["email"]})
    cookie_value = make_session_cookie(server_secret(request.app["admin_users"].path), user)
    raise web.HTTPFound(
        nxt,
        headers={
            "Set-Cookie": (
                f"{SESSION_COOKIE}={cookie_value}; HttpOnly; Path=/admin; "
                f"SameSite=Strict; Max-Age={SESSION_MAX_AGE}"
            )
        },
    )


async def admin_logout(request: web.Request) -> web.Response:
    user = request.get("admin_user")
    if user:
        await _audit(request, "admin.logout", "admin_user", user.get("id"), {})
    raise web.HTTPFound(
        "/admin/login",
        headers={
            "Set-Cookie": (
                f"{SESSION_COOKIE}=; HttpOnly; Path=/admin; "
                "SameSite=Strict; Max-Age=0"
            )
        },
    )


# ---- Dashboard ----


async def admin_dashboard(request: web.Request) -> web.Response:
    viewer_count = len(await request.app["viewers"].list_all())
    channel_count = len(await request.app["channels"].list_all())
    conn_count = len(await request.app["connections"].list_all())
    admin_count = await request.app["admin_users"].count()
    sessions = await request.app["sessions_registry"].list()
    recent_logs = await request.app["audit"].list_recent(limit=10)
    body = _flash_consume(request.app)
    body += (
        f'<p>Welcome, <code>{_html_escape(request["admin_user"]["email"])}</code>.</p>'
        '<div class="grid">'
        f'<div class="login-card"><h2>Viewers</h2><p style="font-size:2em;margin:0">{viewer_count}</p><a href="/admin/viewers">Manage</a></div>'
        f'<div class="login-card"><h2>Channels</h2><p style="font-size:2em;margin:0">{channel_count}</p><a href="/admin/channels">Manage</a></div>'
        f'<div class="login-card"><h2>Connections</h2><p style="font-size:2em;margin:0">{conn_count}</p><a href="/admin/connections">Manage</a></div>'
        f'<div class="login-card"><h2>Active sessions</h2><p style="font-size:2em;margin:0">{len(sessions)}</p><a href="/admin/sessions">View</a></div>'
        f'<div class="login-card"><h2>Admins</h2><p style="font-size:2em;margin:0">{admin_count}</p><a href="/admin/admins">Manage</a></div>'
        "</div>"
        + "<h2 style=\"margin-top:2rem\">Recent activity</h2>"
        + _render_audit_rows(recent_logs)
    )
    return _render(request, "Dashboard", "/admin/dashboard", body)


def _render_audit_rows(rows: list[dict]) -> str:
    if not rows:
        return '<p class="muted">No activity yet.</p>'
    out = ["<table><thead><tr><th>When</th><th>Actor</th><th>Action</th><th>Target</th><th>Details</th></tr></thead><tbody>"]
    for r in rows:
        ts = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(r["ts"]))
        out.append(
            "<tr>"
            f"<td>{ts}</td>"
            f"<td>{_html_escape(r.get('actor_email', '-'))}</td>"
            f"<td><code>{_html_escape(r.get('action', '-'))}</code></td>"
            f"<td>{_html_escape(r.get('target_type', '-'))} #{_html_escape(r.get('target_id', '-'))}</td>"
            f"<td><code>{_html_escape(r.get('details', '')[:120])}</code></td>"
            "</tr>"
        )
    out.append("</tbody></table>")
    return "".join(out)


# ---- Connections ----


async def admin_connections_get(request: web.Request) -> web.Response:
    rows = await request.app["connections"].list_all()
    flash = _flash_consume(request.app)
    public_url = (await request.app["settings_store"].get("public_url")) or "https://tv.berrie.uk"
    viewers = await request.app["viewers"].list_all()
    playlist_cards = ""
    for viewer in viewers:
        playlist_url = f'{public_url.rstrip("/")}/tv/{viewer.get("short_code")}' if viewer.get("short_code") and viewer.get("short_enabled", 1) else f'{public_url.rstrip("/")}/playlist.m3u?token={viewer["token"]}'
        field_id = f'playlist-url-{viewer["id"]}'
        rec_url = f'{public_url.rstrip("/")}/rec/{viewer["token"]}'
        rec_field_id = f'rec-url-{viewer["id"]}'
        playlist_cards += (
            '<div class="login-card">'
            f'<strong>{_html_escape(viewer.get("name") or "Viewer")}</strong>'
            f'<input id="{field_id}" readonly value="{_html_escape(playlist_url)}" style="width:100%;margin:0.6rem 0">'
            f'<button type="button" onclick="navigator.clipboard.writeText(document.getElementById(\'{field_id}\').value);this.textContent=\'Copied\'">'
            'Copy full M3U URL</button>'
            f' <a href="/player?token={_html_escape(viewer["token"])}" target="_blank" rel="noopener">'
            '<button type="button">Open Player</button></a>'
            f'<input id="{rec_field_id}" readonly value="{_html_escape(rec_url)}" '
            'style="width:100%;font:12px ui-monospace,monospace;margin:0.6rem 0 0;padding:.4rem .5rem">'
            f'<button type="button" class="copy-rec" data-target="{rec_field_id}" '
            'style="margin-top:.4rem">Copy record link</button>'
            f' <a href="/rec/{_html_escape(viewer["token"])}" target="_blank" rel="noopener">'
            '<button type="button">Open record page</button></a>'
            '</div>'
        )
    playlist_box = (
        '<h2>Viewer M3U URLs</h2>' + playlist_cards
        if playlist_cards else '<p class="muted">Create a viewer to get a copyable M3U URL.</p>'
    )
    table = ""
    for r in rows:
        table += (
            "<tr>"
            f"<td>{r['id']}</td>"
            f"<td><code>{_html_escape(r['name'])}</code></td>"
            f"<td><code>{_html_escape(r['base_url'])}</code></td>"
            f"<td><code>{_html_escape(r['allowed_host'])}</code></td>"
            f"<td>{'on' if r['enabled'] else 'off'}</td>"
            f"<td>{_fmt_check(r.get('last_check_at'), r.get('last_check_ok'), r.get('last_check_ms'), r.get('last_check_msg'))}</td>"
            "<td>"
            f'<a href="/admin/connections/{r["id"]}/edit">Edit</a> &middot; '
            f'<form class="inline" method="post" action="/admin/connections/{r["id"]}/update">'
            f'{await _emit_csrf_field(request)}'
            f'<button type="submit">Update channels</button></form> &middot; '
            f'<form class="inline" method="post" action="/admin/connections/{r["id"]}/test">'
            f'{await _emit_csrf_field(request)}'
            f'<button type="submit">Test</button></form> &middot; '
            f'<form class="inline" method="post" action="/admin/connections/{r["id"]}/delete" '
            'onsubmit="return confirm(\'Delete this connection?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button class="danger" type="submit">Delete</button></form>'
            "</td></tr>"
        )
    body = flash + playlist_box + "<h2>Connections</h2>" + (
        "<table><thead><tr>"
        "<th>ID</th><th>Name</th><th>Base URL</th><th>Allowed Host</th>"
        "<th>Enabled</th><th>Last check</th><th></th>"
        "</tr></thead><tbody>" + table + "</tbody></table>"
        if table else "<p class=\"muted\">No connections yet.</p>"
    ) + await _connection_form(request)
    return _render(request, "Connections", "/admin/connections", body)


async def _connection_form(request: web.Request, conn: Optional[dict] = None,
                           action: str = "/admin/connections",
                           submit: str = "Add connection",
                           extra: str = "") -> str:
    csrf = await _emit_csrf_field(request)
    c = conn or {}
    viewer_field = '' if conn else (
        '<label>New user name (optional)</label>'
        '<input name="viewer_name" type="text" placeholder="e.g. John">'
        '<label>Only import this group (optional)</label>'
        '<input name="group_filter" type="text" placeholder="e.g. Movies">'
    )
    return (
        f'<h2 style="margin-top:2rem">{submit}</h2>'
        f"<form method=\"post\" action=\"{action}\">"
        f"{csrf}{extra}"
        '<div class="grid">'
        f'<div><label>Name</label><input name="name" type="text" required value="{_html_escape(c.get("name", ""))}"></div>'
        f'<div><label>Allowed host</label><input name="allowed_host" type="text" required value="{_html_escape(c.get("allowed_host", ""))}"></div>'
        "</div>"
        f'<label>M3U URL (new connection) / base URL (existing)</label>'
        f'<input name="base_url" type="url" required value="{_html_escape(c.get("base_url", ""))}">'
        f'<label>Provider token/header (optional, e.g. "Bearer abc123")</label>'
        f'<input name="auth_header" type="text" value="{_html_escape(c.get("auth_header", ""))}">'
        f'{viewer_field}'
        '<div class="grid">'
        f'<div><label>Connect timeout (s)</label><input name="timeout_connect" type="number" min="1" max="60" value="{c.get("timeout_connect", 5)}"></div>'
        f'<div><label>Read timeout (s)</label><input name="timeout_read" type="number" min="1" max="600" value="{c.get("timeout_read", 30)}"></div>'
        "</div>"
        f'<label><input type="checkbox" name="enabled" value="1" {"checked" if c.get("enabled", True) else ""}> Enabled</label>'
        f'<p><button class="primary" type="submit">{submit}</button></p>'
        "</form>"
    )


def _fmt_check(at, ok, ms, msg) -> str:
    if at is None:
        return '<span class="pill warn">never</span>'
    ts = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(at))
    pill = "ok" if ok else "err"
    return (
        f'<span class="pill {pill}">{"OK" if ok else "FAIL"}</span> '
        f"{_html_escape(str(ms) + ' ms' if ms is not None else '')} "
        f'<span class="muted">{ts}</span><br>'
        f'<span class="muted">{_html_escape(msg or "")}</span>'
    )


async def admin_connections_post(request: web.Request) -> web.Response:
    data = await request.post()
    name = (data.get("name") or "").strip()
    base_url = (data.get("base_url") or "").strip()
    auth_header = (data.get("auth_header") or "").strip()
    allowed_host = (data.get("allowed_host") or "").strip()
    viewer_name = (data.get("viewer_name") or "").strip()
    group_filter = (data.get("group_filter") or "").strip().casefold()
    try:
        timeout_connect = int(data.get("timeout_connect") or 5)
        timeout_read = int(data.get("timeout_read") or 30)
    except ValueError:
        _flash_set(request.app, "err", "Timeout must be a number.")
        raise web.HTTPFound("/admin/connections")
    if not name or not base_url:
        _flash_set(request.app, "err", "name and M3U URL are required.")
        raise web.HTTPFound("/admin/connections")
    if not allowed_host:
        allowed_host = urlparse(base_url).hostname or ""
    if not allowed_host:
        _flash_set(request.app, "err", "M3U URL must include a hostname.")
        raise web.HTTPFound("/admin/connections")
    ok, reason = await request.app["connections"].create(
        name, base_url, auth_header, allowed_host,
        timeout_connect, timeout_read,
    )
    if not ok:
        _flash_set(request.app, "err", f"Could not create connection: {reason}")
    else:
        connections = await request.app["connections"].list_all()
        conn_id = next(c["id"] for c in connections if c["name"] == name)
        job_id = secrets.token_urlsafe(12)
        IMPORT_JOBS[job_id] = {"status": "queued", "name": name, "total": 0, "imported": 0}
        asyncio.create_task(_run_m3u_import(
            request.app, job_id, conn_id, base_url, auth_header,
            timeout_connect, timeout_read, viewer_name, group_filter,
        ))
        _flash_set(request.app, "ok", f"Import started. Track it at /admin/connections/import/{job_id}")
    raise web.HTTPFound("/admin/connections")


def _queue_m3u_import(app: web.Application, conn: dict, viewer_name: str = "", group_filter: str = "") -> str:
    job_id = secrets.token_urlsafe(12)
    IMPORT_JOBS[job_id] = {"status": "queued", "name": conn["name"], "connection_id": conn["id"], "total": 0, "imported": 0}
    asyncio.create_task(_run_m3u_import(
        app, job_id, conn["id"], conn["base_url"], conn.get("auth_header", ""),
        conn.get("timeout_connect", 5), conn.get("timeout_read", 30), viewer_name, group_filter,
    ))
    return job_id


async def admin_connection_update_channels(request: web.Request) -> web.Response:
    cid = int(request.match_info["id"])
    conn = await request.app["connections"].get(cid)
    if not conn:
        _flash_set(request.app, "err", "Connection not found.")
    else:
        job_id = _queue_m3u_import(request.app, conn)
        _flash_set(request.app, "ok", f"Channel update started for '{conn['name']}'. Job: {job_id}")
    raise web.HTTPFound("/admin/connections")


async def admin_channels_update_all(request: web.Request) -> web.Response:
    jobs = []
    for conn in await request.app["connections"].list_all():
        if conn.get("enabled", True):
            jobs.append(_queue_m3u_import(request.app, conn))
    _flash_set(request.app, "ok", f"Channel updates started for {len(jobs)} connection(s).")
    raise web.HTTPFound("/admin/channels")


async def _run_m3u_import(app: web.Application, job_id: str, conn_id: int,
                          base_url: str, auth_header: str, timeout_connect: int,
                          timeout_read: int, viewer_name: str, group_filter: str) -> None:
    job = IMPORT_JOBS[job_id]
    try:
        job["status"] = "downloading"
        timeout = aiohttp.ClientTimeout(sock_connect=timeout_connect, sock_read=max(timeout_read, 900))
        headers = {"Authorization": auth_header} if auth_header else {}
        async with aiohttp.ClientSession(timeout=timeout) as client:
            async with client.get(base_url, headers=headers) as resp:
                resp.raise_for_status()
                body = await resp.text()
        from .streaming import parse_m3u_entries
        entries = parse_m3u_entries(body, base_url)
        if group_filter:
            entries = [e for e in entries if group_filter in e.get("group", "").casefold()]
        job["total"] = len(entries)
        job["status"] = "importing"
        existing = await app["channels"].list_all()
        by_upstream = {(c["connection_id"], c["upstream_path"]): c for c in existing}
        by_name = {(c["connection_id"], c["display_name"].casefold()): c for c in existing}
        by_slug = {c["slug"]: c for c in existing}
        seen_ids = set()
        for index, entry in enumerate(entries, 1):
            slug = re.sub(r"[^a-z0-9]+", "-", entry["display_name"].lower()).strip("-")[:50] or "channel"
            channel = by_upstream.get((conn_id, entry["url"])) or by_name.get((conn_id, entry["display_name"].casefold()))
            if channel:
                await app["channels"].update(channel["id"], channel["slug"], entry["display_name"], entry.get("group", ""), entry.get("logo_url", ""), conn_id, entry["url"], True)
            else:
                candidate, suffix = slug, 2
                while candidate in by_slug:
                    candidate = f"{slug}-{suffix}"
                    suffix += 1
                created, _ = await app["channels"].create(candidate, entry["display_name"], entry.get("group", ""), entry.get("logo_url", ""), conn_id, entry["url"])
                channel = await app["channels"].get_by_slug(candidate) if created else None
            if channel:
                seen_ids.add(channel["id"])
                by_upstream[(conn_id, entry["url"])] = channel
                by_name[(conn_id, entry["display_name"].casefold())] = channel
            job["imported"] = index
        for channel in existing:
            if channel["connection_id"] == conn_id and channel["id"] not in seen_ids:
                await app["channels"].update(channel["id"], channel["slug"], channel["display_name"], channel.get("description", ""), channel.get("logo_url", ""), conn_id, channel["upstream_path"], False)
        if viewer_name:
            _, _, viewer = await app["viewers"].create(
                viewer_name, "Imported connection user", sorted(seen_ids), 1, None
            )
            public_url = (await app["settings_store"].get("public_url")) or "https://tv.berrie.uk"
            job["playlist_url"] = f"{public_url}/playlist.m3u?token={viewer['token']}"
        job["status"] = "complete"
    except Exception as exc:
        logger.exception("m3u-import-failed job=%s", job_id)
        job["status"] = "failed"
        job["error"] = type(exc).__name__ + ": " + str(exc)[:200]


async def admin_import_status(request: web.Request) -> web.Response:
    job = IMPORT_JOBS.get(request.match_info["job_id"])
    if not job:
        return web.json_response({"error": "not-found"}, status=404)
    return web.json_response(job)


async def admin_connections_edit_get(request: web.Request) -> web.Response:
    cid = int(request.match_info["id"])
    conn = await request.app["connections"].get(cid)
    if not conn:
        _flash_set(request.app, "err", "Connection not found.")
        raise web.HTTPFound("/admin/connections")
    csrf = await _emit_csrf_field(request)
    body = (
        f"<p><a href=\"/admin/connections\">&laquo; Back</a></p>"
        + _flash_consume(request.app)
        + await _connection_form(
            request, conn,
            action=f"/admin/connections/{cid}",
            submit="Save changes",
        )
        + _streams_section(request, conn, csrf)
    )
    return _render(request, f"Edit connection #{cid}",
                   "/admin/connections", body)


def _streams_section(request: web.Request, conn: dict, csrf: str) -> str:
    """Streams: the extra logins and the streams per login (stream_slots.py). Passwords are never shown."""
    from . import stream_slots as ss
    cid = conn["id"]
    action = f"/admin/connections/{cid}/streams"
    total = ss.capacity(conn)
    slots = request.config_dict.get("stream_slots")
    in_use = len(slots.held(cid)) if slots is not None else 0
    rows = ""
    for i, x in enumerate(ss.extra_logins(conn), 1):
        rows += (
            f"<tr><td>{i + 1}</td><td><code>{_html_escape(x['username'])}</code></td><td>••••••</td><td>"
            f'<form class="inline" method="post" action="{action}">{csrf}'
            f'<input type="hidden" name="index" value="{i}">'
            '<button type="submit" name="do" value="test_saved">Test</button> '
            '<button class="danger" type="submit" name="do" value="remove" '
            'onclick="return confirm(\'Remove this login?\')">Remove</button></form>'
            "</td></tr>"
        )
    main = ss.main_login(conn)
    warn = "" if main else (
        '<p class="muted"><strong>Note:</strong> this connection\'s M3U link has no <code>username=</code>/'
        '<code>password=</code>, so an extra login cannot be put into its channel links. "Streams per login" '
        "still works (the same login opening more streams).</p>")
    return (
        '<h2 style="margin-top:2rem">Streams</h2>'
        f"<p>The provider gives <strong>{total}</strong> stream(s) at a time with these settings "
        f"({in_use} in use now). Two different channels at once (split screen, a recording next to live TV, "
        "two recordings) need 2. The same channel twice needs only 1.</p>" + warn
        + "<table><thead><tr><th>#</th><th>Login</th><th>Password</th><th></th></tr></thead><tbody>"
        + f'<tr><td>1</td><td colspan="3" class="muted">the login in the M3U link above</td></tr>' + rows
        + "</tbody></table>"
        f'<h3>Add a login</h3><form method="post" action="{action}" autocomplete="off">{csrf}'
        '<div class="grid">'
        '<div><label>Username</label><input name="username" type="text" autocomplete="off" spellcheck="false"></div>'
        '<div><label>Password</label><input name="password" type="password" autocomplete="new-password"></div>'
        "</div>"
        '<p><button type="submit" name="do" value="test">Test</button> '
        '<button class="primary" type="submit" name="do" value="add">Add login</button></p>'
        '<p class="muted">Test asks the provider about the login and opens a live channel with it for 3 seconds '
        "(it does not save anything). The second login of the same provider gives the same channels.</p></form>"
        f'<form method="post" action="{action}">{csrf}'
        '<label>Streams per login (what the provider allows one login; normally 1)</label>'
        f'<input name="streams_per_login" type="number" min="1" max="10" value="{ss.per_login(conn)}" style="width:6rem">'
        ' <button type="submit" name="do" value="per">Save</button></form>'
    )


async def admin_connection_streams(request: web.Request) -> web.Response:
    """POST /admin/connections/{id}/streams: add/test/remove an extra login, or the streams per login.

    The credentials are stored like the M3U link's (in the connections table) and never logged or audited."""
    from . import stream_slots as ss
    cid = int(request.match_info["id"])
    back = f"/admin/connections/{cid}/edit"
    conn = await request.app["connections"].get(cid)
    if not conn:
        _flash_set(request.app, "err", "Connection not found.")
        raise web.HTTPFound("/admin/connections")
    data = await request.post()
    do = (data.get("do") or "").strip()
    logins = ss.extra_logins(conn)
    per = ss.per_login(conn)
    if do == "per":
        try:
            per = max(1, min(10, int(data.get("streams_per_login") or 1)))
        except ValueError:
            _flash_set(request.app, "err", "Streams per login must be a number.")
            raise web.HTTPFound(back)
        await request.app["connections"].set_streams(cid, logins, per)
        await _audit(request, "connection.streams", "connection", cid, {"streams_per_login": per})
        _flash_set(request.app, "ok", f"Saved: {ss.capacity({**conn, 'streams_per_login': per})} stream(s) at a time.")
        raise web.HTTPFound(back)
    if do in ("test", "add"):
        user = (data.get("username") or "").strip()
        pw = (data.get("password") or "").strip()
        if not user or not pw:
            _flash_set(request.app, "err", "Type the username and the password of the login.")
            raise web.HTTPFound(back)
        main = ss.main_login(conn)
        if main and (user, pw) == tuple(main) or any(x["username"] == user and x["password"] == pw for x in logins):
            _flash_set(request.app, "err", "That login is already there.")
            raise web.HTTPFound(back)
        if do == "test":
            result = await ss.test_login(conn, (user, pw), await _sample_live_url(request, cid))
            _flash_set(request.app, "ok" if result["ok"] else "err", ("Test OK: " if result["ok"] else "Test failed: ")
                       + result["msg"] + " (nothing saved)")
            raise web.HTTPFound(back)
        logins.append({"username": user, "password": pw})
        await request.app["connections"].set_streams(cid, logins, per)
        await _audit(request, "connection.login_add", "connection", cid, {"logins": len(logins) + 1})
        _flash_set(request.app, "ok", f"Login added: {ss.capacity({**conn, 'extra_logins': json.dumps(logins)})} "
                                      "stream(s) at a time now. Use Test to check it.")
        raise web.HTTPFound(back)
    if do in ("remove", "test_saved"):
        try:
            idx = int(data.get("index") or 0)
        except ValueError:
            idx = 0
        if not 1 <= idx <= len(logins):
            _flash_set(request.app, "err", "No such login.")
            raise web.HTTPFound(back)
        if do == "remove":
            logins.pop(idx - 1)
            await request.app["connections"].set_streams(cid, logins, per)
            await _audit(request, "connection.login_remove", "connection", cid, {"logins": len(logins) + 1})
            _flash_set(request.app, "ok", "Login removed (a stream that uses it now runs on until it ends).")
            raise web.HTTPFound(back)
        x = logins[idx - 1]
        slots = request.config_dict.get("stream_slots")
        busy = slots is not None and any(s.login_index == idx for s in slots.held(cid))
        result = await ss.test_login(conn, (x["username"], x["password"]), await _sample_live_url(request, cid),
                                     stream=not busy)
        if busy:
            result["msg"] += "; this login is streaming right now, so no stream test (that it streams shows it works)"
        _flash_set(request.app, "ok" if result["ok"] else "err",
                   ("Test OK: " if result["ok"] else "Test failed: ") + result["msg"])
        raise web.HTTPFound(back)
    _flash_set(request.app, "err", "Unknown action.")
    raise web.HTTPFound(back)


async def _sample_live_url(request: web.Request, cid: int) -> str:
    """A live channel of the connection to test a login with (the one checked OK most recently)."""
    conn = await request.app["connections"].get(cid)
    best = ""
    for c in await request.app["channels"].list_all():
        p = c.get("upstream_path") or ""
        if c.get("connection_id") != cid or not c.get("enabled", 1) or "/movie/" in p or "/series/" in p:
            continue
        if not p.startswith(("http://", "https://")):
            p = (conn.get("base_url") or "").rstrip("/") + "/" + p.lstrip("/")
        if c.get("last_check_ok"):
            return p
        best = best or p
    return best


async def admin_connections_update(request: web.Request) -> web.Response:
    cid = int(request.match_info["id"])
    data = await request.post()
    name = (data.get("name") or "").strip()
    base_url = (data.get("base_url") or "").strip()
    auth_header = (data.get("auth_header") or "").strip()
    allowed_host = (data.get("allowed_host") or "").strip()
    enabled = bool(data.get("enabled"))
    try:
        timeout_connect = int(data.get("timeout_connect") or 5)
        timeout_read = int(data.get("timeout_read") or 30)
    except ValueError:
        _flash_set(request.app, "err", "Timeout must be a number.")
        raise web.HTTPFound(f"/admin/connections/{cid}/edit")
    ok, reason = await request.app["connections"].update(
        cid, name, base_url, auth_header, allowed_host,
        timeout_connect, timeout_read, enabled,
    )
    if not ok:
        _flash_set(request.app, "err", f"Update failed: {reason}")
        raise web.HTTPFound(f"/admin/connections/{cid}/edit")
    await _audit(request, "connection.update", "connection", cid, {"name": name})
    _flash_set(request.app, "ok", f"Connection '{name}' updated.")
    raise web.HTTPFound("/admin/connections")


async def admin_connections_delete(request: web.Request) -> web.Response:
    cid = int(request.match_info["id"])
    conn = await request.app["connections"].get(cid)
    name = conn["name"] if conn else "?"
    if await request.app["connections"].delete(cid):
        await _audit(request, "connection.delete", "connection", cid, {"name": name})
        _flash_set(request.app, "ok", f"Connection '{name}' deleted.")
    else:
        _flash_set(request.app, "err", "Delete failed (in use?).")
    raise web.HTTPFound("/admin/connections")


async def admin_connections_test(request: web.Request) -> web.Response:
    cid = int(request.match_info["id"])
    conn = await request.app["connections"].get(cid)
    if not conn:
        _flash_set(request.app, "err", "Connection not found.")
        raise web.HTTPFound("/admin/connections")
    await _audit(request, "connection.test", "connection", cid,
                 {"name": conn["name"]})
    result = await _test_upstream(
        conn["base_url"], conn["allowed_host"], conn.get("auth_header", ""),
        conn.get("timeout_connect", 5), conn.get("timeout_read", 30),
    )
    await request.app["connections"].record_check(
        cid, result["ok"], result["ms"], result["msg"]
    )
    if result["ok"]:
        _flash_set(request.app, "ok",
                   f"OK {result['ms']}ms: {result['msg']}")
    else:
        _flash_set(request.app, "err",
                   f"FAIL: {result['msg']}")
    raise web.HTTPFound("/admin/connections")


# ---- Recordings ----


async def admin_recordings_get(request: web.Request) -> web.Response:
    from .recorder import storage_status
    recordings = await request.app["recordings"].list_all()
    viewers = await request.app["viewers"].list_all()
    channels = await request.app["channels"].list_all()
    viewer_names = {v["id"]: v.get("name", "") for v in viewers}
    channel_names = {c["id"]: c.get("display_name", "") for c in channels}
    form = request.app.pop("recording_form", {})
    default_timezone = form.get("timezone") or "Europe/Amsterdam"
    try:
        default_zone = ZoneInfo(default_timezone)
    except (KeyError, ValueError):
        default_timezone = "Europe/Amsterdam"
        default_zone = ZoneInfo(default_timezone)
    next_hour = datetime.now(default_zone).replace(minute=0, second=0, microsecond=0) + timedelta(hours=1)
    default_start = form.get("start_at") or next_hour.strftime("%Y-%m-%dT%H:%M")
    default_end = form.get("end_at") or (next_hour + timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M")
    table_rows = []
    for r in recordings:
        watch = f'<a href="/admin/recordings/{r["id"]}/play">Watch</a>' if r.get("local_path") and os.path.isfile(r["local_path"]) else "-"
        actions = f'<a href="/admin/recordings/{r["id"]}/play">Watch</a> &middot; <a href="/admin/recordings/{r["id"]}/download">Download</a>' if watch != "-" else "-"
        if r.get("status") == "scheduled":
            actions = f'<a href="/admin/recordings/{r["id"]}/edit">Edit</a> &middot; ' + actions
        if r.get("status") in ("scheduled", "recording"):
            actions += f' &middot; <form class="inline" method="post" action="/admin/recordings/{r["id"]}/cancel" onsubmit="return confirm(\'Cancel this recording? It is stopped, what was recorded so far is deleted, and it will not be scheduled again automatically.\')">{await _emit_csrf_field(request)}<button class="danger" type="submit">Cancel</button></form>'
        actions += f' &middot; <form class="inline" method="post" action="/admin/recordings/{r["id"]}/delete" onsubmit="return confirm(\'Delete this recording?\')">{await _emit_csrf_field(request)}<button class="danger" type="submit">Delete</button></form>'
        expected = _duration_label(r["end_at"] - r["start_at"])
        actual = _duration_label(r.get("actual_duration")) if r.get("actual_duration") is not None else "-"
        table_rows.append(
            f'<tr><td><input type="checkbox" name="recording_ids" value="{r["id"]}"></td><td>{r["id"]}</td><td>{_html_escape(viewer_names.get(r["viewer_id"], "?"))}</td>'
            f'<td>{_html_escape(channel_names.get(r["channel_id"], "?"))}</td>'
            f'<td>{_html_escape(r["title"] or "-")}</td><td><span class="pill">{_html_escape(r["status"])}</span></td>'
            f'<td>{time.strftime("%Y-%m-%d %H:%M", time.localtime(r["start_at"]))}</td>'
            f'<td>{expected} expected<br><span class="muted">{actual} actual</span></td>'
            f'<td>{_html_escape(r.get("error", ""))}</td><td>{actions}</td></tr>'
        )
    table = "".join(table_rows)
    viewer_options = "".join(f'<option value="{v["id"]}" {"selected" if str(v["id"]) == str(form.get("viewer_id", "")) else ""}>{_html_escape(v.get("name") or "Viewer")}</option>' for v in viewers)
    storage = storage_status()
    body = (
        '<h2>Recording storage</h2>'
        f'<pre class="kv">Free: {storage["free_bytes"] // 1024**3} GB | '
        f'Reserved: {storage["reserve_bytes"] // 1024**3} GB | '
        f'Available for recordings: {storage["recording_space_available"] // 1024**3} GB</pre>'
        '<h2>Schedule recording</h2><form method="post" action="/admin/recordings">'
        f'{await _emit_csrf_field(request)}<div class="grid">'
         f'<div><label>Viewer</label><select id="recording-viewer" name="viewer_id" required><option value="">Select a viewer</option>{viewer_options}</select></div>'
         f'<div><label>Channel</label><select id="recording-channel" name="channel_id" data-selected="{_html_escape(str(form.get("channel_id", "")))}" required disabled><option value="">Select a viewer first</option></select></div>'
         f'</div><label>Title</label><input name="title" type="text" placeholder="Optional recording title" value="{_html_escape(form.get("title", ""))}">'
         f'<div class="grid"><div><label>Start (local time)</label><input name="start_at" type="datetime-local" value="{_html_escape(default_start)}" required></div>'
         f'<div><label>End (local time)</label><input name="end_at" type="datetime-local" value="{_html_escape(default_end)}" required></div></div>'
         f'<label>Timezone</label><input name="timezone" type="text" value="{_html_escape(default_timezone)}" required>'
        '<p><button class="primary" type="submit">Schedule recording</button></p></form>'
        '<h2>Schedules</h2>'
           + (f'<form method="post" action="/admin/recordings/delete-selected" onsubmit="return confirm(\'Delete selected recordings?\')">{await _emit_csrf_field(request)}<p><button class="danger" type="submit">Delete selected</button> <button type="button" onclick="document.querySelectorAll(\'input[name=recording_ids]\').forEach(x=>x.checked=true)">Select all</button></p><table><thead><tr><th></th><th>ID</th><th>Viewer</th><th>Channel</th><th>Title</th><th>Status</th><th>Start</th><th>Length</th><th>Error</th><th></th></tr></thead><tbody>{table}</tbody></table></form>' if table else '<p class="muted">No recordings scheduled.</p>')
         + '<script>const rv=document.getElementById("recording-viewer"),rc=document.getElementById("recording-channel");function loadRecordingChannels(){if(!rv.value){rc.disabled=true;rc.innerHTML="<option value=\'\'>Select a viewer first</option>";return}rc.disabled=true;rc.innerHTML="<option>Loading channels...</option>";fetch("/admin/recordings/channels?viewer_id="+encodeURIComponent(rv.value)).then(r=>r.json()).then(rows=>{rc.innerHTML="<option value=\'\'>Select a channel</option>"+rows.map(c=>"<option value=\'"+c.id+"\'>"+c.name.replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;")+"</option>").join("");rc.value=rc.dataset.selected||"";rc.disabled=false}).catch(()=>{rc.innerHTML="<option>Unable to load channels</option>"})}rv.addEventListener("change",function(){rc.dataset.selected="";loadRecordingChannels()});loadRecordingChannels();</script>'
    )
    return _render(request, "Recordings", "/admin/recordings", _flash_consume(request.app) + body)


def _duration_label(seconds) -> str:
    if seconds is None:
        return "-"
    total = max(0, int(seconds))
    hours, remainder = divmod(total, 3600)
    minutes, secs = divmod(remainder, 60)
    if hours:
        return f"{hours}h {minutes:02d}m {secs:02d}s"
    return f"{minutes}m {secs:02d}s"


def _recording_local_value(timestamp: float, timezone: str) -> str:
    return datetime.fromtimestamp(timestamp, ZoneInfo(timezone)).strftime("%Y-%m-%dT%H:%M")


async def admin_recording_edit_get(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    if not recording:
        raise web.HTTPNotFound(text="Recording not found.")
    if recording["status"] != "scheduled":
        _flash_set(request.app, "err", "Only scheduled recordings can be edited.")
        raise web.HTTPFound("/admin/recordings")
    body = (
        '<p><a href="/admin/recordings">&laquo; Back to recordings</a></p>'
        '<h2>Edit recording</h2>'
        f'<form method="post" action="/admin/recordings/{recording_id}/edit">'
        f'{await _emit_csrf_field(request)}'
        f'<label>Title</label><input name="title" type="text" value="{_html_escape(recording.get("title", ""))}">'
        f'<label>Start</label><input name="start_at" type="datetime-local" required value="{_html_escape(_recording_local_value(recording["start_at"], recording["timezone"]))}">'
        f'<label>End</label><input name="end_at" type="datetime-local" required value="{_html_escape(_recording_local_value(recording["end_at"], recording["timezone"]))}">'
        f'<label>Timezone</label><input name="timezone" required value="{_html_escape(recording["timezone"])}">'
        f'<p class="muted">Expected length: {_duration_label(recording["end_at"] - recording["start_at"])}</p>'
        '<p><button class="primary" type="submit">Save changes</button></p></form>'
    )
    return _render(request, "Edit recording", "/admin/recordings", body)


async def admin_recording_edit_post(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    if not recording:
        raise web.HTTPNotFound(text="Recording not found.")
    if recording["status"] != "scheduled":
        _flash_set(request.app, "err", "Only scheduled recordings can be edited.")
        raise web.HTTPFound("/admin/recordings")
    data = await request.post()
    try:
        timezone_name = str(data.get("timezone") or "UTC")
        zone = ZoneInfo(timezone_name)
        start = datetime.fromisoformat(str(data["start_at"])).replace(tzinfo=zone).timestamp()
        end = datetime.fromisoformat(str(data["end_at"])).replace(tzinfo=zone).timestamp()
        if end <= start or end - start > 86400:
            raise ValueError("length must be between 1 second and 24 hours")
        if start < time.time():
            raise ValueError("start time cannot be in the past")
        from .conflicts import check as check_conflict
        clash = await asyncio.to_thread(check_conflict, request.app["recordings"].path,
                                        recording["channel_id"], start, end, recording_id)
        if clash and clash.blocking:
            _flash_set(request.app, "err", clash.message)
            raise web.HTTPFound("/admin/recordings")
        await request.app["recordings"].update(
            recording_id, title=str(data.get("title") or "")[:200],
            start_at=start, end_at=end, timezone=timezone_name[:64],
        )
        _flash_set(request.app, "ok", "Recording updated." + (f" {clash.message}" if clash else ""))
    except (KeyError, TypeError, ValueError):
        _flash_set(request.app, "err", "Invalid recording details.")
    raise web.HTTPFound("/admin/recordings")


async def admin_recording_channels_get(request: web.Request) -> web.Response:
    try:
        viewer_id = int(request.query.get("viewer_id", "0"))
    except ValueError:
        return web.json_response({"error": "invalid-viewer"}, status=400)
    viewer = await request.app["viewers"].get(viewer_id)
    if not viewer:
        return web.json_response({"error": "viewer-not-found"}, status=404)
    allowed = set(viewer.get("allowed_channel_ids") or [])
    channels = await request.app["channels"].list_all()
    if allowed:
        channels = [c for c in channels if c["id"] in allowed]
    return web.json_response([{"id": c["id"], "name": c.get("display_name") or c.get("slug")} for c in channels])


async def admin_recording_play(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    path = recording.get("local_path", "") if recording else ""
    if not path or not os.path.isfile(path):
        raise web.HTTPNotFound(text="Local recording is no longer available.")
    root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
    if os.path.commonpath((root, os.path.realpath(path))) != root:
        raise web.HTTPForbidden(text="Invalid recording path.")
    title = _html_escape(recording.get("title") or f"Recording #{recording_id}")
    body = (
        f'<p><a href="/admin/recordings">&laquo; Back to recordings</a></p>'
        f'<h2>{title}</h2>'
        f'<video id="recording-player" controls autoplay style="width:100%;max-height:75vh;background:#000"></video>'
        f'<script src="https://cdn.jsdelivr.net/npm/mpegts.js@1.8.0/dist/mpegts.min.js"></script>'
        f'<script>const player=mpegts.createPlayer({{type:"mpegts",url:"/admin/recordings/{recording_id}/file",isLive:false}});player.attachMediaElement(document.getElementById("recording-player"));player.load();player.play().catch(()=>{{}});</script>'
    )
    return _render(request, "Watch recording", "/admin/recordings", body)


async def _stream_recording(request: web.Request, path: str, extra_headers: dict | None = None) -> web.StreamResponse:
    size = os.path.getsize(path)
    start, end = 0, size - 1
    range_header = request.headers.get("Range", "")
    if range_header.startswith("bytes="):
        value = range_header[6:].split(",", 1)[0]
        first, _, last = value.partition("-")
        try:
            if first:
                start = int(first)
                end = int(last) if last else size - 1
            else:
                start = max(0, size - int(last))
            if start < 0 or start > end or end >= size:
                raise ValueError
        except ValueError:
            return web.Response(status=416, headers={"Content-Range": f"bytes */{size}"})
    partial = bool(range_header)
    headers = {"Content-Type": "video/mp2t", "Accept-Ranges": "bytes", "Content-Length": str(end - start + 1), **(extra_headers or {})}
    if partial:
        headers["Content-Range"] = f"bytes {start}-{end}/{size}"
    response = web.StreamResponse(status=206 if partial else 200, headers=headers)
    await response.prepare(request)
    try:
        with open(path, "rb") as recording_file:
            recording_file.seek(start)
            remaining = end - start + 1
            while remaining:
                chunk = recording_file.read(min(1024 * 1024, remaining))
                if not chunk:
                    break
                await response.write(chunk)
                remaining -= len(chunk)
    except ConnectionResetError:
        return response
    await response.write_eof()
    return response


async def admin_recording_file(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    path = recording.get("local_path", "") if recording else ""
    root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
    if not path or os.path.commonpath((root, os.path.realpath(path))) != root or not os.path.isfile(path):
        raise web.HTTPNotFound(text="Local recording is no longer available.")
    return await _stream_recording(request, path)


async def admin_recording_download(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    path = recording.get("local_path", "") if recording else ""
    root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
    if not path or os.path.commonpath((root, os.path.realpath(path))) != root or not os.path.isfile(path):
        raise web.HTTPNotFound(text="Local recording is no longer available.")
    filename = os.path.basename(path).replace(chr(34), "")
    return await _stream_recording(request, path, {"Content-Disposition": f'attachment; filename="{filename}"'})


async def admin_recording_delete(request: web.Request) -> web.Response:
    recording_id = int(request.match_info["id"])
    recording = await request.app["recordings"].get(recording_id)
    if not recording:
        _flash_set(request.app, "err", "Recording not found.")
        raise web.HTTPFound("/admin/recordings")
    path = recording.get("local_path", "")
    if path and os.path.isfile(path):
        root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
        if os.path.commonpath((root, os.path.realpath(path))) == root:
            os.unlink(path)
    await request.app["recordings"].delete(recording_id)
    await _audit(request, "recording.delete", "recording", recording_id, {})
    _flash_set(request.app, "ok", "Recording deleted.")
    raise web.HTTPFound("/admin/recordings")


async def admin_recording_cancel(request: web.Request) -> web.Response:
    """Cancel a scheduled or running recording and keep auto-record from re-adding it.

    A scheduled one is removed right away. A running one is marked 'cancelling';
    the recorder process (a separate service) then stops ffmpeg, deletes the
    partial file and removes the recording."""
    from . import autorecord as ar
    recording_id = int(request.match_info["id"])
    store = request.app["recordings"]
    recording = await store.get(recording_id)
    if not recording or recording.get("status") not in ("scheduled", "recording"):
        _flash_set(request.app, "err", "Only scheduled or running recordings can be cancelled.")
        raise web.HTTPFound("/admin/recordings")

    def skip() -> int:
        db = ar.connect(store.path)
        try:
            return ar.skip_recording(db, recording_id)
        finally:
            db.close()
    skipped = await asyncio.to_thread(skip)
    if recording["status"] == "scheduled":
        await store.delete(recording_id)
        message = "Recording cancelled."
    else:
        await store.update(recording_id, status="cancelling", error="cancelled by user")
        message = "Recording is being stopped; the partial file will be deleted."
    if skipped:
        message += " Auto-record will not schedule it again."
    await _audit(request, "recording.cancel", "recording", recording_id,
                 {"status": recording["status"], "autorecord_skipped": skipped})
    _flash_set(request.app, "ok", message)
    raise web.HTTPFound("/admin/recordings")


async def admin_recordings_delete_selected(request: web.Request) -> web.Response:
    data = await request.post()
    ids = {int(value) for value in data.getall("recording_ids", [])}
    deleted = 0
    for recording_id in ids:
        recording = await request.app["recordings"].get(recording_id)
        if not recording or recording.get("status") in ("recording", "uploading"):
            continue
        path = recording.get("local_path", "")
        if path and os.path.isfile(path):
            root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
            if os.path.commonpath((root, os.path.realpath(path))) == root:
                os.unlink(path)
        if await request.app["recordings"].delete(recording_id):
            await _audit(request, "recording.delete", "recording", recording_id, {"bulk": True})
            deleted += 1
    _flash_set(request.app, "ok", f"Deleted {deleted} recording(s).")
    raise web.HTTPFound("/admin/recordings")


async def admin_recordings_post(request: web.Request) -> web.Response:
    data = await request.post()
    try:
        if not data.get("viewer_id"):
            raise ValueError("select a viewer")
        if not data.get("channel_id"):
            raise ValueError("select a channel")
        if not data.get("start_at") or not data.get("end_at"):
            raise ValueError("enter both start and end times")
        viewer_id = int(data.get("viewer_id"))
        channel_id = int(data.get("channel_id"))
        tz_name = str(data.get("timezone") or "UTC")
        try:
            zone = ZoneInfo(tz_name)
        except (KeyError, ValueError):
            raise ValueError(f"unknown timezone '{tz_name}'")
        try:
            start = datetime.fromisoformat(str(data.get("start_at"))).replace(tzinfo=zone).timestamp()
            end = datetime.fromisoformat(str(data.get("end_at"))).replace(tzinfo=zone).timestamp()
        except ValueError:
            raise ValueError("invalid date/time format")
        if end <= start:
            raise ValueError("end time must be after start time")
        if end - start > 86400:
            raise ValueError("recording cannot be longer than 24 hours")
        viewer = await request.app["viewers"].get(viewer_id)
        channel = await request.app["channels"].get(channel_id)
        if not viewer:
            raise ValueError("viewer was not found")
        if not channel:
            raise ValueError("channel was not found")
        allowed = viewer.get("allowed_channel_ids", [])
        if allowed and channel_id not in allowed:
            _flash_set(request.app, "err", "Viewer is not assigned to that channel.")
            raise web.HTTPFound("/admin/recordings")
        from .conflicts import check as check_conflict
        clash = await asyncio.to_thread(check_conflict, request.app["recordings"].path, channel_id, start, end)
        if clash and clash.blocking:
            raise ValueError(clash.message)
        await request.app["recordings"].create(viewer_id, channel_id, str(data.get("title") or ""), start, end, tz_name)
        _flash_set(request.app, "ok", "Recording scheduled." + (f" {clash.message}" if clash else ""))
    except (TypeError, ValueError, KeyError) as exc:
        logger.warning("invalid recording schedule: %s", exc)
        request.app["recording_form"] = {key: str(data.get(key) or "") for key in ("viewer_id", "channel_id", "title", "start_at", "end_at", "timezone")}
        _flash_set(request.app, "err", f"Invalid recording schedule: {exc}")
    raise web.HTTPFound("/admin/recordings")


async def _test_upstream(base_url: str, allowed_host: str, auth_header: str,
                         timeout_connect: int, timeout_read: int) -> dict:
    """Fetch base_url and return {ok, ms, msg}."""
    from .security import validate_upstream_url_runtime
    ok, reason = validate_upstream_url_runtime(base_url, allowed_host)
    if not ok:
        return {"ok": False, "ms": 0, "msg": f"blocked: {reason}"}
    headers = {}
    if auth_header:
        headers["Authorization"] = auth_header
    t0 = time.time()
    timeout = aiohttp.ClientTimeout(sock_connect=timeout_connect,
                                    sock_read=timeout_read)
    try:
        async with aiohttp.ClientSession(timeout=timeout) as s:
            async with s.get(base_url, headers=headers,
                             allow_redirects=False) as resp:
                ms = int((time.time() - t0) * 1000)
                msg = f"HTTP {resp.status}"
                return {"ok": 200 <= resp.status < 400, "ms": ms, "msg": msg}
    except aiohttp.ClientError as exc:
        return {"ok": False, "ms": int((time.time() - t0) * 1000),
                "msg": f"{type(exc).__name__}: {exc}"}
    except Exception as exc:
        return {"ok": False, "ms": int((time.time() - t0) * 1000),
                "msg": f"{type(exc).__name__}: {exc}"}


# ---- Channels ----


async def admin_channels_get(request: web.Request) -> web.Response:
    rows = await request.app["channels"].list_all()
    conns = {c["id"]: c for c in await request.app["connections"].list_all()}
    flash = _flash_consume(request.app)
    groups = {}
    for r in rows:
        group = r.get("description") or "Uncategorized"
        groups[group] = groups.get(group, 0) + 1
    grouped = "".join(
        f'<details class="channel-category" data-group="{_html_escape(group)}"><summary>{_html_escape(group)} <span class="muted">({count})</span></summary><div class="category-content"><p class="muted">Expand to load channels.</p></div></details>'
        for group, count in sorted(groups.items(), key=lambda x: x[0].casefold())
    )
    body = flash + '<div style="display:flex;justify-content:space-between;align-items:center;gap:1rem"><h2>Channels</h2><form method="post" action="/admin/channels/update">' + await _emit_csrf_field(request) + '<button class="primary" type="submit">Update all channel lists</button></form></div>' + (
        grouped if grouped else "<p class=\"muted\">No channels yet.</p>"
    ) + ('<script>document.querySelectorAll(".channel-category").forEach(function(d){d.addEventListener("toggle",function(){if(!d.open||d.dataset.loaded)return;d.dataset.loaded="1";var box=d.querySelector(".category-content");fetch("/admin/channels/group?name="+encodeURIComponent(d.dataset.group)).then(function(r){return r.text()}).then(function(t){box.innerHTML=t}).catch(function(){box.innerHTML="<p class=\\"msg err\\">Unable to load category.</p>"})})})</script>' if grouped else '') + await _channel_form(request, conns)
    return _render(request, "Channels", "/admin/channels", body)


async def admin_channels_group_get(request: web.Request) -> web.Response:
    group = request.query.get("name", "")
    rows = await request.app["channels"].list_all()
    rows = [r for r in rows if (r.get("description") or "Uncategorized") == group]
    conns = {c["id"]: c for c in await request.app["connections"].list_all()}
    out = ['<table><thead><tr><th>ID</th><th>Slug</th><th>Name</th><th>Connection</th><th>Path</th><th>Enabled</th><th>Last check</th><th></th></tr></thead><tbody>']
    for r in rows:
        conn = conns.get(r["connection_id"])
        out.append(
            "<tr>" + f"<td>{r['id']}</td><td><code>{_html_escape(r['slug'])}</code></td>"
            f"<td>{_html_escape(r['display_name'])}</td><td>{_html_escape(conn['name']) if conn else '?'}</td>"
            f"<td><code>{_html_escape(r['upstream_path'])}</code></td><td>{'on' if r['enabled'] else 'off'}</td>"
            f"<td>{_fmt_check(r.get('last_check_at'), r.get('last_check_ok'), r.get('last_check_ms'), r.get('last_check_msg'))}</td><td>"
            f'<a href="/admin/channels/{r["id"]}/edit">Edit</a> &middot; '
            f'<form class="inline" method="post" action="/admin/channels/{r["id"]}/test">{await _emit_csrf_field(request)}<button type="submit">Test stream</button></form> &middot; '
            f'<form class="inline" method="post" action="/admin/channels/{r["id"]}/delete" onsubmit="return confirm(\'Delete this channel?\')">{await _emit_csrf_field(request)}<button class="danger" type="submit">Delete</button></form></td></tr>'
        )
    out.append("</tbody></table>")
    return web.Response(text="".join(out), content_type="text/html")


async def _channel_form(request: web.Request, conns: dict,
                        ch: Optional[dict] = None,
                        action: str = "/admin/channels",
                        submit: str = "Add channel") -> str:
    csrf = await _emit_csrf_field(request)
    c = ch or {}
    options = "".join(
        f'<option value="{cid}" {"selected" if c.get("connection_id") == cid else ""}>'
        f'{_html_escape(name)}</option>'
        for cid, conn in sorted(conns.items())
        for name in [conn["name"]]
    )
    return (
        f'<h2 style="margin-top:2rem">{submit}</h2>'
        f"<form method=\"post\" action=\"{action}\">{csrf}"
        '<div class="grid">'
        f'<div><label>Slug</label><input name="slug" type="text" pattern="[a-zA-Z0-9._-]{{1,64}}" required value="{_html_escape(c.get("slug", ""))}"></div>'
        f'<div><label>Display name</label><input name="display_name" type="text" required value="{_html_escape(c.get("display_name", ""))}"></div>'
        "</div>"
        f'<label>Connection</label><select name="connection_id" required>{options}</select>'
        f'<label>Upstream path (joined to connection base_url)</label>'
        f'<input name="upstream_path" type="text" required value="{_html_escape(c.get("upstream_path", ""))}">'
        '<div class="grid">'
        f'<div><label>Description</label><input name="description" type="text" value="{_html_escape(c.get("description", ""))}"></div>'
        f'<div><label>Logo URL</label><input name="logo_url" type="url" value="{_html_escape(c.get("logo_url", ""))}"></div>'
        "</div>"
        f'<label><input type="checkbox" name="enabled" value="1" {"checked" if c.get("enabled", True) else ""}> Enabled</label>'
        f'<p><button class="primary" type="submit">{submit}</button></p>'
        "</form>"
    )


async def admin_channels_post(request: web.Request) -> web.Response:
    data = await request.post()
    try:
        cid = int(data.get("connection_id"))
    except (TypeError, ValueError):
        _flash_set(request.app, "err", "Choose a connection.")
        raise web.HTTPFound("/admin/channels")
    fields = {
        "slug": (data.get("slug") or "").strip(),
        "display_name": (data.get("display_name") or "").strip(),
        "description": (data.get("description") or "").strip(),
        "logo_url": (data.get("logo_url") or "").strip(),
        "upstream_path": (data.get("upstream_path") or "").strip(),
    }
    if not all([fields["slug"], fields["display_name"], fields["upstream_path"]]):
        _flash_set(request.app, "err", "slug, display_name, path required.")
        raise web.HTTPFound("/admin/channels")
    ok, reason = await request.app["channels"].create(
        fields["slug"], fields["display_name"], fields["description"],
        fields["logo_url"], cid, fields["upstream_path"],
    )
    if not ok:
        _flash_set(request.app, "err", f"Could not create channel: {reason}")
    else:
        await _audit(request, "channel.create", "channel", None, fields)
        _flash_set(request.app, "ok", f"Channel '{fields['slug']}' created.")
    raise web.HTTPFound("/admin/channels")


async def admin_channels_edit_get(request: web.Request) -> web.Response:
    chid = int(request.match_info["id"])
    ch = await request.app["channels"].get(chid)
    if not ch:
        _flash_set(request.app, "err", "Channel not found.")
        raise web.HTTPFound("/admin/channels")
    conns = {c["id"]: c for c in await request.app["connections"].list_all()}
    body = (
        f"<p><a href=\"/admin/channels\">&laquo; Back</a></p>"
        + await _channel_form(
            request, conns, ch,
            action=f"/admin/channels/{chid}",
            submit="Save changes",
        )
    )
    return _render(request, f"Edit channel #{chid}",
                   "/admin/channels", body)


async def admin_channels_update(request: web.Request) -> web.Response:
    chid = int(request.match_info["id"])
    data = await request.post()
    try:
        cid = int(data.get("connection_id"))
    except (TypeError, ValueError):
        _flash_set(request.app, "err", "Choose a connection.")
        raise web.HTTPFound(f"/admin/channels/{chid}/edit")
    fields = {
        "slug": (data.get("slug") or "").strip(),
        "display_name": (data.get("display_name") or "").strip(),
        "description": (data.get("description") or "").strip(),
        "logo_url": (data.get("logo_url") or "").strip(),
        "upstream_path": (data.get("upstream_path") or "").strip(),
    }
    enabled = bool(data.get("enabled"))
    ok, reason = await request.app["channels"].update(
        chid, fields["slug"], fields["display_name"], fields["description"],
        fields["logo_url"], cid, fields["upstream_path"], enabled,
    )
    if not ok:
        _flash_set(request.app, "err", f"Update failed: {reason}")
        raise web.HTTPFound(f"/admin/channels/{chid}/edit")
    await _audit(request, "channel.update", "channel", chid, fields)
    _flash_set(request.app, "ok", f"Channel '{fields['slug']}' updated.")
    raise web.HTTPFound("/admin/channels")


async def admin_channels_delete(request: web.Request) -> web.Response:
    chid = int(request.match_info["id"])
    if await request.app["channels"].delete(chid):
        await _audit(request, "channel.delete", "channel", chid, {})
        _flash_set(request.app, "ok", f"Channel #{chid} deleted.")
    else:
        _flash_set(request.app, "err", "Delete failed.")
    raise web.HTTPFound("/admin/channels")


async def admin_channels_test(request: web.Request) -> web.Response:
    chid = int(request.match_info["id"])
    ch = await request.app["channels"].get(chid)
    if not ch:
        _flash_set(request.app, "err", "Channel not found.")
        raise web.HTTPFound("/admin/channels")
    conn = await request.app["connections"].get(ch["connection_id"])
    if not conn:
        _flash_set(request.app, "err", "Connection missing.")
        raise web.HTTPFound("/admin/channels")
    from . import channel_check
    upstream = channel_check.upstream_of(ch, conn)
    await _audit(request, "channel.test", "channel", chid,
                 {"slug": ch["slug"]})
    result = await _test_channel(upstream, conn["allowed_host"],
                                 conn.get("auth_header", ""))
    await request.app["channels"].record_check(
        chid, result["ok"], result["ms"], result["msg"], result.get("variants", 0)
    )
    msg = (f"OK {result['ms']}ms — {result['msg']} (variants: "
           f"{result.get('variants', 0)})" if result["ok"]
           else f"FAIL: {result['msg']}")
    _flash_set(request.app, "ok" if result["ok"] else "err", msg)
    raise web.HTTPFound("/admin/channels")


async def _test_channel(upstream: str, allowed_host: str, auth_header: str) -> dict:
    """Test one channel with the provider (the same test the night check uses)."""
    from . import channel_check
    return await channel_check.test_upstream(upstream, allowed_host, auth_header)


# ---- Viewers ----


def _rec_link_cell(viewer: dict, public_url: str) -> str:
    """Render a copyable mobile-friendly record link for one viewer."""
    base = (public_url or "").rstrip("/") or "https://tv.berrie.uk"
    url = f"{base}/rec/{viewer['token']}"
    fid = f"rec-url-{viewer['id']}"
    return (
        f'<input id="{fid}" readonly value="{_html_escape(url)}" '
        'style="width:100%;font:12px ui-monospace,monospace;padding:.3rem .4rem">'
        f'<button type="button" class="copy-rec" data-target="{fid}" '
        'style="margin-top:.3rem;font-size:11px;padding:.25rem .55rem">'
        'Copy record link</button>'
    )


async def admin_viewers_get(request: web.Request) -> web.Response:
    rows = await request.app["viewers"].list_all()
    flash = _flash_consume(request.app)
    public_url = (await request.app["settings_store"].get("public_url")) or "https://tv.berrie.uk"
    table = ""
    now = time.time()
    for r in rows:
        exp = r.get("expires_at")
        exp_str = (
            "no expiry"
            if exp is None else
            time.strftime("%Y-%m-%d", time.localtime(exp))
        )
        if exp is not None and exp < now:
            exp_pill = ' <span class="pill err">expired</span>'
        else:
            exp_pill = ""
        last = r.get("last_seen_at")
        last_str = (
            time.strftime("%Y-%m-%d %H:%M", time.localtime(last))
            if last else "never"
        )
        muted_dash = '<span class="muted">-</span>'
        name_cell = _html_escape(r['name']) or muted_dash
        table += (
            "<tr>"
            f"<td>{r['id']}</td>"
            f"<td>{name_cell}</td>"
             f"<td><code>{_html_escape(r['token_prefix'])}***</code></td>"
             f"<td><code>/tv/{_html_escape(r.get('short_code') or '-')}</code> "
             f"<span class=\"pill {'ok' if r.get('short_enabled', 1) else 'warn'}\">"
             f"{'enabled' if r.get('short_enabled', 1) else 'disabled'}</span><br>"
             f'<form class="inline" method="post" action="/admin/viewers/{r["id"]}/short">'
             f'{await _emit_csrf_field(request)}'
             f'<input type="hidden" name="enabled" value="{0 if r.get("short_enabled", 1) else 1}">'
             f'<button type="submit">{"Disable" if r.get("short_enabled", 1) else "Enable"}</button></form>'
             f' <form class="inline" method="post" action="/admin/viewers/{r["id"]}/short-code">'
             f'{await _emit_csrf_field(request)}<button type="submit">New code</button></form></td>'
            f"<td>{r['max_connections']}</td>"
            f"<td>{exp_str}{exp_pill}</td>"
            f"<td>{'disabled' if r['disabled'] else 'enabled'}</td>"
            f"<td>{last_str}</td>"
            f'<td>{_rec_link_cell(r, public_url)}</td>'
            "<td>"
            f'<a href="/admin/viewers/{r["id"]}/edit">Edit</a> &middot; '
            f'<form class="inline" method="post" action="/admin/viewers/{r["id"]}/token" '
            'onsubmit="return confirm(\'Regenerate access token? Old token stops working immediately.\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button type="submit">New token</button></form> &middot; '
            f'<form class="inline" method="post" action="/admin/viewers/{r["id"]}/delete" '
            'onsubmit="return confirm(\'Delete this viewer?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button class="danger" type="submit">Delete</button></form>'
            "</td></tr>"
        )
    body = flash + "<h2>Viewers</h2>" + (
        "<table><thead><tr>"
         "<th>ID</th><th>Name</th><th>Token</th><th>Short M3U</th><th>Max conn</th>"
        "<th>Expires</th><th>Status</th><th>Last seen</th><th>Record link</th><th></th>"
        "</tr></thead><tbody>" + table + "</tbody></table>"
        if table else "<p class=\"muted\">No viewers yet.</p>"
    ) + await _viewer_form(request)
    return _render(request, "Viewers", "/admin/viewers", body)


async def _viewer_form(request: web.Request, viewer: Optional[dict] = None,
                       action: str = "/admin/viewers",
                       submit: str = "Add viewer") -> str:
    csrf = await _emit_csrf_field(request)
    v = viewer or {}
    channels = await request.app["channels"].list_all()
    selected = set(v.get("allowed_channel_ids") or [])
    groups = {}
    for c in channels:
        groups.setdefault(c.get("description") or "Uncategorized", []).append(c)
    options = "".join(
        f'<details class="viewer-category" data-group="{_html_escape(group)}"><summary>'
        f'<label><input type="checkbox" name="category_selector" value="{_html_escape(group)}" '
        f'{"checked" if (not selected or all(c["id"] in selected for c in items)) else ""} '
        f'onclick="event.stopPropagation()"> {_html_escape(group)} '
        f'<span class="muted">({len(items)})</span></label></summary>'
        '<div class="category-content"><p class="muted">Expand to load channels.</p></div></details>'
        for group, items in sorted(groups.items(), key=lambda x: x[0].casefold())
    )
    exp_val = ""
    if v.get("expires_at"):
        exp_val = time.strftime("%Y-%m-%dT%H:%M",
                                time.localtime(v["expires_at"]))
    category_script = ('<script>document.querySelectorAll(".viewer-category").forEach(function(d){d.addEventListener("toggle",function(){if(!d.open||d.dataset.loaded)return;d.dataset.loaded="1";var box=d.querySelector(".category-content");fetch("/admin/viewers/channels?name="+encodeURIComponent(d.dataset.group)+"&viewer_id=' + str(v.get("id") or 0) + '").then(function(r){return r.text()}).then(function(t){box.innerHTML=t}).catch(function(){box.innerHTML="<span class=\\"msg err\\">Unable to load channels.</span>"})})});document.getElementById("viewer-form").addEventListener("submit",function(){document.querySelectorAll(".viewer-category input[name=category_selector]:checked").forEach(function(c){var h=document.createElement("input");h.type="hidden";h.name="allowed_channel_groups";h.value=c.value;this.appendChild(h)},this)})</script>') if options else ''
    return (
        f'<h2 style="margin-top:2rem">{submit}</h2>'
        f'<form id="viewer-form" method="post" action="{action}">{csrf}'
        '<div class="grid">'
        f'<div><label>Name</label><input name="name" type="text" value="{_html_escape(v.get("name", ""))}"></div>'
        f'<div><label>Description</label><input name="description" type="text" value="{_html_escape(v.get("description", ""))}"></div>'
        "</div>"
        '<div class="grid">'
        f'<div><label>Max simultaneous connections</label><input name="max_connections" type="number" min="1" max="50" value="{v.get("max_connections", 1)}"></div>'
        f'<div><label>Expires at (optional)</label><input name="expires_at" type="datetime-local" value="{exp_val}"></div>'
        "</div>"
        f'<label><input type="checkbox" name="disabled" value="1" {"checked" if v.get("disabled") else ""}> Disabled</label>'
        f'<label>Allowed channels (none = all)</label>'
        f'<div id="viewer-channel-groups" style="border:1px solid #8886;border-radius:.3rem;padding:.5rem">{options or "<span class=muted>No channels configured yet.</span>"}</div>'
        + category_script
        + f'<p><button class="primary" type="submit">{submit}</button></p>'
        "</form>"
    )


async def admin_viewer_channels_group_get(request: web.Request) -> web.Response:
    group = request.query.get("name", "")
    try:
        viewer_id = int(request.query.get("viewer_id", "0"))
    except ValueError:
        viewer_id = 0
    viewer = await request.app["viewers"].get(viewer_id) if viewer_id else None
    selected = set(viewer.get("allowed_channel_ids") or []) if viewer else set()
    channels = [c for c in await request.app["channels"].list_all() if (c.get("description") or "Uncategorized") == group]
    return web.Response(
        text="".join(
            f'<label style="display:block"><input type="checkbox" name="allowed_channel_ids" value="{c["id"]}" '
            f'{"checked" if not selected or c["id"] in selected else ""}> '
            f'{_html_escape(c["display_name"])} ({_html_escape(c["slug"])})</label>'
            for c in channels
        ) or '<span class="muted">No channels in this category.</span>',
        content_type="text/html",
    )


async def _viewer_allowed_channels(request: web.Request, data) -> list[int]:
    ids = {int(x) for x in data.getall("allowed_channel_ids", []) if x}
    groups = {str(x) for x in data.getall("allowed_channel_groups", []) if x}
    if groups:
        ids.update(c["id"] for c in await request.app["channels"].list_all() if (c.get("description") or "Uncategorized") in groups)
    return sorted(ids)


async def admin_viewers_post(request: web.Request) -> web.Response:
    data = await request.post()
    name = (data.get("name") or "").strip()
    description = (data.get("description") or "").strip()
    try:
        max_conn = int(data.get("max_connections") or 1)
    except ValueError:
        max_conn = 1
    exp_raw = (data.get("expires_at") or "").strip()
    expires_at = None
    if exp_raw:
        try:
            expires_at = time.mktime(time.strptime(exp_raw, "%Y-%m-%dT%H:%M"))
        except ValueError:
            _flash_set(request.app, "err", "Invalid expiry date.")
            raise web.HTTPFound("/admin/viewers")
    allowed = await _viewer_allowed_channels(request, data)
    ok, reason, viewer = await request.app["viewers"].create(
        name, description, allowed, max_conn, expires_at,
    )
    if not ok:
        _flash_set(request.app, "err", f"Could not create viewer: {reason}")
        raise web.HTTPFound("/admin/viewers")
    await _audit(request, "viewer.create", "viewer", viewer["id"],
                 {"name": name})
    _flash_set(request.app, "ok",
               f"Viewer created. Token: <code>{viewer['token']}</code>")
    raise web.HTTPFound(f"/admin/viewers/{viewer['id']}/edit")


async def admin_viewers_edit_get(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    viewer = await request.app["viewers"].get(vid)
    if not viewer:
        _flash_set(request.app, "err", "Viewer not found.")
        raise web.HTTPFound("/admin/viewers")
    public_url = (await request.app["settings_store"].get("public_url")) or "https://tv.berrie.uk"
    rec_url = f"{public_url.rstrip('/')}/rec/{viewer['token']}"
    player_url = f"{public_url.rstrip('/')}/player?token={viewer['token']}"
    body = (
        f"<p><a href=\"/admin/viewers\">&laquo; Back</a></p>"
        f"<p><strong>Token:</strong> <code>{viewer['token']}</code></p>"
        '<div class="login-card" style="margin:1rem 0">'
        '<strong>Viewer links</strong>'
        f'<label style="margin-top:.6rem">Record page (mobile-friendly)</label>'
        f'<input id="rec-url-edit" readonly value="{_html_escape(rec_url)}" '
        'style="width:100%;font:12px ui-monospace,monospace;padding:.4rem .5rem">'
        '<button type="button" class="copy-rec" data-target="rec-url-edit" '
        'style="margin-top:.4rem">Copy record link</button>'
        f' <a href="{_html_escape(rec_url)}" target="_blank" rel="noopener">'
        '<button type="button">Open record page</button></a>'
        f'<label style="margin-top:.6rem">Player</label>'
        f'<input id="player-url-edit" readonly value="{_html_escape(player_url)}" '
        'style="width:100%;font:12px ui-monospace,monospace;padding:.4rem .5rem">'
        '<button type="button" class="copy-rec" data-target="player-url-edit" '
        'style="margin-top:.4rem">Copy player link</button>'
        f' <a href="{_html_escape(player_url)}" target="_blank" rel="noopener">'
        '<button type="button">Open player</button></a>'
        '</div>'
        + await _viewer_form(
            request, viewer,
            action=f"/admin/viewers/{vid}",
            submit="Save changes",
        )
        + await _assistant_form(request, vid)
        + await _assistant_log(request, vid)
    )
    return _render(request, f"Edit viewer #{vid}",
                   "/admin/viewers", body)


async def admin_viewers_update(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    data = await request.post()
    name = (data.get("name") or "").strip()
    description = (data.get("description") or "").strip()
    try:
        max_conn = int(data.get("max_connections") or 1)
    except ValueError:
        max_conn = 1
    exp_raw = (data.get("expires_at") or "").strip()
    expires_at = None
    if exp_raw:
        try:
            expires_at = time.mktime(time.strptime(exp_raw, "%Y-%m-%dT%H:%M"))
        except ValueError:
            _flash_set(request.app, "err", "Invalid expiry date.")
            raise web.HTTPFound(f"/admin/viewers/{vid}/edit")
    disabled = bool(data.get("disabled"))
    allowed = await _viewer_allowed_channels(request, data)
    ok, reason = await request.app["viewers"].update(
        vid, name, description, allowed, max_conn, expires_at, disabled,
    )
    if not ok:
        _flash_set(request.app, "err", f"Update failed: {reason}")
        raise web.HTTPFound(f"/admin/viewers/{vid}/edit")
    await _audit(request, "viewer.update", "viewer", vid,
                 {"name": name, "disabled": disabled})
    _flash_set(request.app, "ok", "Viewer updated.")
    raise web.HTTPFound("/admin/viewers")


async def _assistant_form(request: web.Request, vid: int) -> str:
    """Ask Berrie (app/assistant.py) for this viewer: their Ollama Cloud key and model."""
    from . import assistant
    csrf = await _emit_csrf_field(request)
    key, model = await asyncio.to_thread(assistant.get_config, request.app["viewers"].path, vid)
    model = model or assistant.DEFAULT_MODEL
    history = await asyncio.to_thread(assistant.uses_history, request.app["viewers"].path, vid)
    names: list[str] = []
    if key:
        try:
            names = await assistant.models(key)
        except Exception:                                   # noqa: BLE001 (the page shows without the list)
            names = []
    options = "".join(f'<option value="{_html_escape(n)}">' for n in names)
    state = ("on, model " + _html_escape(model) + (f" ({len(names)} models available to this key)" if names else
             " (the model list could not be read: check the key)")) if key else "off (no key)"
    return ('<div class="login-card" style="margin:1rem 0"><strong>Assistant (Ollama Cloud)</strong>'
            f'<form method="post" action="/admin/viewers/{vid}/assistant">{csrf}<div class="grid">'
            '<div><label>Ollama Cloud API key (ollama.com → Settings → Keys)</label>'
            f'<input type="password" name="key" autocomplete="off" placeholder="{"set (leave empty to keep it)" if key else "not set"}"></div>'
            '<div><label>Model</label>'
            f'<input type="text" name="model" list="ollama-models" value="{_html_escape(model)}">'
            f'<datalist id="ollama-models">{options}</datalist></div>'
            '<div style="align-self:end"><label style="display:block;margin-bottom:.5rem">'
            f'<input type="hidden" name="history_shown" value="1"><input type="checkbox" name="history" value="1"'
            f'{" checked" if history else ""}> Berrie may use the watch history (films, series, recordings; never the '
            'Adult section)</label><button class="primary" type="submit">Save</button> '
            + ('<button type="submit" name="clear" value="1" class="danger">Remove the key</button>' if key else "")
            + f'</div></div><p class="muted">“Ask Berrie” in the apps of this viewer: {state}. It only looks things up '
            'as the asking profile; recording or playing is always confirmed with a button on the TV.</p></form></div>')


async def _assistant_log(request: web.Request, vid: int) -> str:
    """What this viewer asked Berrie in the last 14 days: question, answer, buttons, tokens (newest first)."""
    from . import assistant
    rows = await asyncio.to_thread(assistant.read_log, request.app["viewers"].path, vid)
    if not rows:
        return ('<div class="login-card" style="margin:1rem 0"><strong>Ask Berrie log</strong>'
                '<p class="muted">No questions in the last 14 days.</p></div>')
    per: dict[str, list[int]] = {}
    for r in rows:
        t = per.setdefault(r["profile"] or "main profile", [0, 0, 0])
        t[0] += 1
        t[1] += r["tokens_in"]
        t[2] += r["tokens_out"]
    totals = " · ".join(f"{_html_escape(n)}: {c} questions, {i + o:,} tokens ({i:,} in, {o:,} out)"
                        for n, (c, i, o) in sorted(per.items()))
    body = []
    for r in rows:
        buttons = ", ".join(_html_escape(a.get("kind", "") + ": " + (a.get("title") or "")) for a in r["actions"])
        answer = (f'<span class="danger">{_html_escape(r["error"])}</span>' if r["error"] else _html_escape(r["reply"]))
        body.append(
            f'<tr><td style="white-space:nowrap">{time.strftime("%d-%m %H:%M", time.localtime(r["at"]))}</td>'
            f'<td>{_html_escape(r["profile"] or "main")}</td><td>{_html_escape(r["question"])}</td>'
            f'<td>{answer}' + (f'<br><span class="muted">buttons: {buttons}</span>' if buttons else "")
            + (f'<br><span class="muted">looked up: {_html_escape(r["tools"])}</span>' if r["tools"] else "")
            + f'</td><td style="white-space:nowrap">{r["tokens_in"]:,} + {r["tokens_out"]:,}</td>'
            f'<td style="white-space:nowrap">{r["took_s"]:.0f} s</td></tr>')
    return ('<div class="login-card" style="margin:1rem 0"><strong>Ask Berrie log (last 14 days)</strong>'
            f'<p class="muted">{totals}</p><div style="overflow-x:auto"><table><thead><tr><th>When</th><th>Profile</th>'
            '<th>Question</th><th>Answer</th><th>Tokens (in + out)</th><th>Took</th></tr></thead><tbody>'
            + "".join(body) + '</tbody></table></div></div>')


async def admin_viewers_assistant(request: web.Request) -> web.Response:
    from . import assistant
    vid = int(request.match_info["id"])
    if not await request.app["viewers"].get(vid):
        raise web.HTTPFound("/admin/viewers")
    data = await request.post()
    path = request.app["viewers"].path
    if data.get("clear"):
        await asyncio.to_thread(assistant.set_config, path, vid, "", None)
        await _audit(request, "viewer.assistant_key_removed", "viewer", vid, {})
        _flash_set(request.app, "ok", "Assistant key removed: Ask Berrie is off for this viewer.")
        raise web.HTTPFound(f"/admin/viewers/{vid}/edit")
    key = str(data.get("key", "")).strip()
    model = str(data.get("model", "")).strip()[:100]
    await asyncio.to_thread(assistant.set_config, path, vid, key or None, model or None)
    if data.get("history_shown"):
        await asyncio.to_thread(assistant.set_history, path, vid, bool(data.get("history")))
    if key:
        await _audit(request, "viewer.assistant_key_set", "viewer", vid, {})        # (never the key itself)
    _flash_set(request.app, "ok", "Assistant: " + ", ".join(x for x in ("key saved" if key else "", f"model {model}" if model else "",
               ("watch history on" if data.get("history") else "watch history off") if data.get("history_shown") else "") if x) + ".")
    raise web.HTTPFound(f"/admin/viewers/{vid}/edit")


async def admin_viewers_delete(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    if await request.app["viewers"].delete(vid):
        await _audit(request, "viewer.delete", "viewer", vid, {})
        _flash_set(request.app, "ok", f"Viewer #{vid} deleted.")
    raise web.HTTPFound("/admin/viewers")


async def admin_viewers_regen_token(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    new = await request.app["viewers"].regenerate_token(vid)
    if new:
        await _audit(request, "viewer.token_regenerate", "viewer", vid, {})
        _flash_set(request.app, "ok",
                   f"New token: <code>{new}</code>")
    raise web.HTTPFound(f"/admin/viewers/{vid}/edit")


async def admin_viewers_short_toggle(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    enabled = bool(int(request.query.get("enabled", "0"))) if request.query.get("enabled") else False
    data = await request.post()
    enabled = bool(int(data.get("enabled", "0")))
    if await request.app["viewers"].set_short_access(vid, enabled):
        _flash_set(request.app, "ok", f"Short URL {'enabled' if enabled else 'disabled'}.")
    raise web.HTTPFound("/admin/viewers")


async def admin_viewers_short_regen(request: web.Request) -> web.Response:
    vid = int(request.match_info["id"])
    code = await request.app["viewers"].regenerate_short_code(vid)
    _flash_set(request.app, "ok" if code else "err", f"New short code: {code}" if code else "Could not generate short code.")
    raise web.HTTPFound("/admin/viewers")


# ---- Sessions ----


async def admin_sessions_get(request: web.Request) -> web.Response:
    sessions = await request.app["sessions_registry"].list()
    viewers = {v["id"]: v for v in await request.app["viewers"].list_all()}
    channels = {c["id"]: c for c in await request.app["channels"].list_all()}
    flash = _flash_consume(request.app)
    rows = ""
    for s in sessions:
        v = viewers.get(s["viewer_id"])
        c = channels.get(s["channel_id"])
        started = time.strftime("%H:%M:%S", time.localtime(s["started_at"]))
        last = time.strftime("%H:%M:%S", time.localtime(s["last_seen"]))
        dur = int(s["last_seen"] - s["started_at"])
        rows += (
            "<tr>"
            f"<td>{_html_escape((v['name'] or '-') if v else str(s['viewer_id']))}</td>"
            f"<td>{_html_escape((c['display_name'] or c['slug']) if c else str(s['channel_id']))}</td>"
            f"<td>{_html_escape(s['ip'])}</td>"
            f"<td>{started} → {last} ({dur}s)</td>"
            f"<td><span class=\"muted\">{_html_escape(s['user_agent'][:60])}</span></td>"
            "<td>"
            f'<form class="inline" method="post" action="/admin/sessions/{s["id"]}/terminate" '
            'onsubmit="return confirm(\'Terminate this session?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button class="danger" type="submit">Terminate</button></form>'
            "</td></tr>"
        )
    body = flash + "<h2>Active sessions</h2>" + (
        "<p class=\"muted\">In-memory only; sessions are reaped after 60s of inactivity. "
        "Terminate will block new segment requests from this viewer/channel pair.</p>"
        "<table><thead><tr>"
        "<th>Viewer</th><th>Channel</th><th>IP</th><th>Started → Last</th><th>UA</th><th></th>"
        "</tr></thead><tbody>" + rows + "</tbody></table>"
        if rows else "<p class=\"muted\">No active sessions.</p>"
    )
    return _render(request, "Sessions", "/admin/sessions", body)


async def admin_sessions_terminate(request: web.Request) -> web.Response:
    sid = request.match_info["id"]
    if await request.app["sessions_registry"].terminate(sid):
        await _audit(request, "session.terminate", "session", None,
                     {"id": sid})
        _flash_set(request.app, "ok", "Session terminated.")
    raise web.HTTPFound("/admin/sessions")


# ---- Admins ----


async def _devices_table(request: web.Request) -> str:
    """Phones and TVs signed in to the app (owner sees all, others their own)."""
    import sqlite3

    def q():
        db = sqlite3.connect(request.app["admin_users"].path, timeout=10)
        db.row_factory = sqlite3.Row
        try:
            sql = ("SELECT d.id, d.name, d.platform, d.last_seen_at, d.last_ip, d.app_version, a.email, "
                   "v.name AS viewer FROM app_devices d LEFT JOIN admin_users a ON a.id=d.account_id "
                   "LEFT JOIN viewers v ON v.id=d.viewer_id")
            if _is_owner(request):
                return [dict(r) for r in db.execute(sql + " ORDER BY d.last_seen_at DESC")]
            return [dict(r) for r in db.execute(sql + " WHERE d.account_id=? ORDER BY d.last_seen_at DESC",
                                                (request["admin_user"]["id"],))]
        except sqlite3.OperationalError:          # app API not initialised yet
            return []
        finally:
            db.close()
    rows = await asyncio.to_thread(q)
    if not rows:
        return '<h2 style="margin-top:2rem">App devices</h2><p class="muted">No phone or TV signed in to the app.</p>'
    csrf = await _emit_csrf_field(request)
    body = "".join(
        "<tr>"
        f"<td>{_html_escape(r['name'])} <span class=\"muted\">({_html_escape(r['platform'])})</span></td>"
        f"<td>{_html_escape(r['email'])}</td><td>{_html_escape(r['viewer'] or '-')}</td>"
        f"<td>{time.strftime('%Y-%m-%d %H:%M', time.localtime(r['last_seen_at'])) if r['last_seen_at'] else '-'}"
        f" <span class=\"muted\">{_html_escape(r['last_ip'])}</span></td>"
        f"<td>{_html_escape(r['app_version'] or '-')}</td>"
        f'<td><form class="inline" method="post" action="/admin/devices/{r["id"]}/revoke" '
        'onsubmit="return confirm(\'Sign this device out?\')">'
        f'{csrf}<button class="danger" type="submit">Sign out</button></form></td></tr>'
        for r in rows)
    return ('<h2 style="margin-top:2rem">App devices</h2><table><thead><tr><th>Device</th><th>Account</th>'
            '<th>Viewer</th><th>Last seen</th><th>App</th><th></th></tr></thead><tbody>' + body + "</tbody></table>")


async def admin_device_revoke(request: web.Request) -> web.Response:
    import sqlite3
    did = int(request.match_info["id"])

    def rm():
        db = sqlite3.connect(request.app["admin_users"].path, timeout=10)
        try:
            row = db.execute("SELECT account_id FROM app_devices WHERE id=?", (did,)).fetchone()
            if not row or (row[0] != request["admin_user"]["id"] and not _is_owner(request)):
                return False
            db.execute("DELETE FROM app_devices WHERE id=?", (did,))
            db.commit()
            return True
        finally:
            db.close()
    if await asyncio.to_thread(rm):
        await _audit(request, "app.device_revoke", "app_device", did, {})
        _flash_set(request.app, "ok", "Device signed out.")
    else:
        _flash_set(request.app, "err", "Device not found.")
    raise web.HTTPFound("/admin/admins")


async def admin_admins_get(request: web.Request) -> web.Response:
    rows = await request.app["admin_users"].list_all()
    flash = _flash_consume(request.app)
    table = ""
    for r in rows:
        last = r.get("last_login_at")
        last_str = (time.strftime("%Y-%m-%d %H:%M", time.localtime(last))
                    if last else "never")
        table += (
            "<tr>"
            f"<td>{r['id']}</td>"
            f"<td><code>{_html_escape(r['email'])}</code></td>"
            f"<td>{_html_escape(r['display_name'])}</td>"
            f"<td><span class=\"pill\">{_html_escape(r['role'])}</span></td>"
            f"<td>{last_str} from {_html_escape(r.get('last_login_ip', '-'))}</td>"
            "<td>"
            f'<a href="/admin/admins/{r["id"]}/edit">Edit</a> &middot; '
            f'<form class="inline" method="post" action="/admin/admins/{r["id"]}/password" '
            'onsubmit="return confirm(\'Reset password?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button type="submit">Set password</button></form> &middot; '
            f'<form class="inline" method="post" action="/admin/admins/{r["id"]}/delete" '
            'onsubmit="return confirm(\'Delete this admin?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<button class="danger" type="submit">Delete</button></form>'
            "</td></tr>"
        )
    body = flash + "<h2>Admins</h2>" + (
        "<table><thead><tr>"
        "<th>ID</th><th>Email</th><th>Name</th><th>Role</th>"
        "<th>Last login</th><th></th>"
        "</tr></thead><tbody>" + table + "</tbody></table>"
        if table else "<p class=\"muted\">No admins.</p>"
    ) + await _devices_table(request) + await _admin_form(request)
    return _render(request, "Admins", "/admin/admins", body)


async def _admin_form(request: web.Request, admin: Optional[dict] = None,
                      action: str = "/admin/admins",
                      submit: str = "Add admin") -> str:
    csrf = await _emit_csrf_field(request)
    a = admin or {}
    viewers = await request.app["viewers"].list_all()
    viewer_options = '<option value="">(none)</option>' + "".join(
        f'<option value="{v["id"]}" {"selected" if a.get("viewer_id") == v["id"] else ""}>'
        f'{_html_escape(v.get("name") or "Viewer")}</option>' for v in viewers)
    return (
        f'<h2 style="margin-top:2rem">{submit}</h2>'
        f"<form method=\"post\" action=\"{action}\">{csrf}"
        '<div class="grid">'
        f'<div><label>Email</label><input name="email" type="email" required value="{_html_escape(a.get("email", ""))}"></div>'
        f'<div><label>Display name</label><input name="display_name" type="text" value="{_html_escape(a.get("display_name", ""))}"></div>'
        "</div>"
        '<div class="grid">'
        f'<div><label>Password</label><input name="password" type="password" minlength="4"></div>'
        f'<div><label>Role</label><select name="role"><option value="admin" {"selected" if a.get("role") not in ("owner", "viewer") else ""}>admin</option><option value="owner" {"selected" if a.get("role") == "owner" else ""}>owner</option><option value="viewer" {"selected" if a.get("role") == "viewer" else ""}>viewer (app only, no admin)</option></select></div>'
        "</div>"
        f'<label>Watches as viewer (app login)</label><select name="viewer_id">{viewer_options}</select>'
        '<p class="muted">The app shows this viewer\'s channels, favourites and recordings. '
        'A viewer account must be linked; owners and admins may also pick one in the app.</p>'
        f'<p><button class="primary" type="submit">{submit}</button></p>'
        "</form>"
    )


async def admin_admins_post(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    data = await request.post()
    email = (data.get("email") or "").strip()
    name = (data.get("display_name") or "").strip()
    password = data.get("password") or ""
    role = data.get("role") or "admin"
    viewer_id = int(data["viewer_id"]) if (data.get("viewer_id") or "").isdigit() else None
    if role == "viewer" and viewer_id is None:
        _flash_set(request.app, "err", "A viewer account must be linked to a viewer.")
        raise web.HTTPFound("/admin/admins")
    ok, reason = await request.app["admin_users"].create(
        email, name, password, role, viewer_id,
    )
    if not ok:
        _flash_set(request.app, "err", f"Create failed: {reason}")
    else:
        await _audit(request, "admin.create", "admin_user", None,
                     {"email": email, "role": role})
        _flash_set(request.app, "ok", f"Admin '{email}' created.")
    raise web.HTTPFound("/admin/admins")


async def admin_admins_edit_get(request: web.Request) -> web.Response:
    aid = int(request.match_info["id"])
    admin = await request.app["admin_users"].get(aid)
    if not admin:
        _flash_set(request.app, "err", "Admin not found.")
        raise web.HTTPFound("/admin/admins")
    body = (
        f"<p><a href=\"/admin/admins\">&laquo; Back</a></p>"
        + await _admin_form(
            request, admin,
            action=f"/admin/admins/{aid}",
            submit="Save changes",
        )
    )
    return _render(request, f"Edit admin #{aid}",
                   "/admin/admins", body)


async def admin_admins_update(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    aid = int(request.match_info["id"])
    data = await request.post()
    email = (data.get("email") or "").strip()
    name = (data.get("display_name") or "").strip()
    password_raw = data.get("password") or ""
    role = data.get("role") or "admin"
    password = password_raw if password_raw else None
    viewer_id = int(data["viewer_id"]) if (data.get("viewer_id") or "").isdigit() else None
    if aid == request["admin_user"]["id"] and role != "owner":
        _flash_set(request.app, "err", "You cannot take away your own owner role.")
        raise web.HTTPFound(f"/admin/admins/{aid}/edit")
    if role == "viewer" and viewer_id is None:
        _flash_set(request.app, "err", "A viewer account must be linked to a viewer.")
        raise web.HTTPFound(f"/admin/admins/{aid}/edit")
    ok, reason = await request.app["admin_users"].update(
        aid, email, name, role, password, viewer_id,
    )
    if not ok:
        _flash_set(request.app, "err", f"Update failed: {reason}")
        raise web.HTTPFound(f"/admin/admins/{aid}/edit")
    await _audit(request, "admin.update", "admin_user", aid, {"email": email})
    _flash_set(request.app, "ok", "Admin updated.")
    raise web.HTTPFound("/admin/admins")


async def admin_admins_delete(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    aid = int(request.match_info["id"])
    me = request["admin_user"]
    if aid == me["id"]:
        _flash_set(request.app, "err", "Cannot delete yourself.")
        raise web.HTTPFound("/admin/admins")
    rows = await request.app["admin_users"].list_all()
    if len([r for r in rows if r["role"] == "owner"]) <= 1:
        target = next((r for r in rows if r["id"] == aid), None)
        if target and target["role"] == "owner":
            _flash_set(request.app, "err", "Refusing to delete the last owner.")
            raise web.HTTPFound("/admin/admins")
    if await request.app["admin_users"].delete(aid):
        await _audit(request, "admin.delete", "admin_user", aid, {})
        _flash_set(request.app, "ok", f"Admin #{aid} deleted.")
    raise web.HTTPFound("/admin/admins")


async def admin_admins_change_password(request: web.Request) -> web.Response:
    aid = int(request.match_info["id"])
    # owner or self can change password
    me = request["admin_user"]
    if not (_is_owner(request) or aid == me["id"]):
        return web.Response(status=403, text="Forbidden",
                            content_type="text/plain")
    data = await request.post()
    pw = data.get("password") or ""
    if not pw:
        _flash_set(request.app, "err", "Password required.")
        raise web.HTTPFound("/admin/admins")
    if await request.app["admin_users"].change_password(aid, pw):
        await _audit(request, "admin.password_change", "admin_user", aid, {})
        _flash_set(request.app, "ok", "Password changed.")
    raise web.HTTPFound("/admin/admins")


async def admin_admins_bootstrap(request: web.Request) -> web.Response:
    """First-admin bootstrap: open only when zero admins exist."""
    n = await request.app["admin_users"].count()
    if n > 0:
        return web.Response(status=403, text="Bootstrap closed",
                            content_type="text/plain")
    data = await request.post()
    from .setup import check_code, forget_code
    if not check_code(request.app["admin_users"].path, str(data.get("setup_code") or "")):
        _login_failed(request.remote or "")
        return web.Response(status=403, text="The setup code (in the server log) is required",
                            content_type="text/plain")
    email = (data.get("email") or "").strip()
    name = (data.get("display_name") or "").strip()
    password = data.get("password") or ""
    role = "owner"
    ok, reason = await request.app["admin_users"].create(email, name, password, role)
    if not ok:
        return web.Response(status=400, text=f"create failed: {reason}",
                            content_type="text/plain")
    await request.app["audit"].add(
        action="admin.bootstrap", actor_id=None, actor_email=email,
        target_type="admin_user", target_id=None,
        details="{}", ip=request.remote or "",
    )
    forget_code(request.app["admin_users"].path)
    raise web.HTTPFound("/admin/login")


# ---- Settings ----


async def admin_settings_get(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    settings = await request.app["settings_store"].get_all()
    viewers = await request.app["viewers"].list_all()
    flash = _flash_consume(request.app)
    csrf = await _emit_csrf_field(request)
    body = flash + (
        f"<form method=\"post\" action=\"/admin/settings\">{csrf}"
        '<label>Public URL (used in M3U and player links)</label>'
        f'<input name="public_url" type="url" required value="{_html_escape(settings.get("public_url", ""))}">'
        '<div class="grid">'
        f'<div><label>Default max connections</label><input name="default_max_connections" type="number" min="1" max="50" value="{_html_escape(settings.get("default_max_connections", "1"))}"></div>'
        f'<div><label>Default expires days (0 = no expiry)</label><input name="default_expires_days" type="number" min="0" max="3650" value="{_html_escape(settings.get("default_expires_days", "0"))}"></div>'
        "</div>"
        '<div class="grid">'
        f'<div><label>Session timeout seconds (0 = no timeout)</label><input name="session_timeout_seconds" type="number" min="0" max="86400" value="{_html_escape(settings.get("session_timeout_seconds", "0"))}"></div>'
        f'<div><label>Upstream connect timeout (s)</label><input name="upstream_connect_timeout" type="number" min="1" max="60" value="{_html_escape(settings.get("upstream_connect_timeout", "5"))}"></div>'
        "</div>"
        '<div class="grid">'
        f'<div><label>Upstream read timeout (s)</label><input name="upstream_read_timeout" type="number" min="1" max="600" value="{_html_escape(settings.get("upstream_read_timeout", "30"))}"></div>'
        f'<div><label>Log retention (days)</label><input name="log_retention_days" type="number" min="1" max="3650" value="{_html_escape(settings.get("log_retention_days", "30"))}"></div>'
        "</div>"
        '<div class="grid">'
        '<div><label>Movies folder (server path; empty = disabled)</label>'
        f'<input name="movie_dir" type="text" value="{_html_escape(settings.get("movie_dir", ""))}" placeholder="/mnt/data/torrents/complete"></div>'
        f'<div><label>M3U live URLs</label><select name="m3u_original_urls">'
        f'<option value="0" {"selected" if settings.get("m3u_original_urls", "0") != "1" else ""}>Via proxy</option>'
        f'<option value="1" {"selected" if settings.get("m3u_original_urls", "0") == "1" else ""}>Original provider URLs</option>'
        '</select></div>'
        "</div>"
        f'<label>Viewer record page (/rec)</label><select name="record_page_style">'
        f'<option value="classic" {"selected" if settings.get("record_page_style", "classic") != "soft" else ""}>Classic (dark)</option>'
        f'<option value="soft" {"selected" if settings.get("record_page_style") == "soft" else ""}>My Recordings (light, with schedule tab)</option>'
        '</select>'
        '<label>Weather place (Today page in the apps; empty = no weather)</label>'
        f'<input name="weather_place" type="text" value="{_html_escape(settings.get("weather_place", ""))}" placeholder="Weert">'
        + (f'<p class="muted">Found: {_html_escape(settings.get("weather_name", ""))} '
           f'({_html_escape(settings.get("weather_lat", ""))}, {_html_escape(settings.get("weather_lon", ""))})</p>'
           if settings.get("weather_lat") else "")
        + "".join(
            f'<label>Weather place for {_html_escape(v["name"])} (empty = the place above)</label>'
            f'<input name="weather_place_v{v["id"]}" type="text" value="{_html_escape(settings.get("weather_place.v%d" % v["id"], ""))}" placeholder="Ankara Çankaya">'
            + (f'<p class="muted">Found: {_html_escape(settings.get("weather_name.v%d" % v["id"], ""))}</p>'
               if settings.get(f"weather_lat.v{v['id']}") else "")
            for v in viewers)
        + '<p><button class="primary" type="submit">Save settings</button></p>'
        "</form>"
    )
    return _render(request, "Settings", "/admin/settings", body)


async def _save_weather_place(request: web.Request, place: str, suffix: str = "") -> str:
    """Looks a new weather place up once (Open-Meteo geocoding) and keeps name, lat, lon.
    [suffix] '' = the default place, '.v<id>' = a viewer's own place. Returns a note for the flash message."""
    import asyncio
    import aiohttp
    from . import today
    store = request.app["settings_store"]
    k = {n: f"weather_{n}{suffix}" for n in ("place", "name", "lat", "lon")}
    old = (await store.get(k["place"])) or ""
    if place == old and (not place or await store.get(k["lat"])):
        return ""
    if not place:
        await store.set_many({k["place"]: "", k["name"]: "", k["lat"]: "", k["lon"]: ""})
        return " Weather place removed."
    try:
        found = await today.geocode(place)
    except (aiohttp.ClientError, asyncio.TimeoutError, ValueError):
        return " The weather place could not be looked up now (Open-Meteo does not answer); try again."
    if not found:
        return f" Weather place '{place}' was not found."
    await store.set_many({k["place"]: place, k["name"]: found["name"], k["lat"]: found["lat"], k["lon"]: found["lon"]})
    return f" Weather: {found['name']} ({found['lat']}, {found['lon']})."


async def admin_settings_post(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    data = await request.post()
    keys = [
        "public_url", "default_max_connections", "default_expires_days",
        "session_timeout_seconds", "upstream_connect_timeout",
        "upstream_read_timeout", "log_retention_days",
        "movie_dir", "m3u_original_urls", "record_page_style",
    ]
    updates = {k: str(data.get(k) or "").strip() for k in keys}
    await request.app["settings_store"].set_many(updates)
    weather_note = await _save_weather_place(request, str(data.get("weather_place") or "").strip())
    for v in await request.app["viewers"].list_all():
        name = f"weather_place_v{v['id']}"
        if name in data:
            weather_note += await _save_weather_place(request, str(data.get(name) or "").strip(), f".v{v['id']}")
    # prune audit log
    try:
        days = int(updates["log_retention_days"])
    except ValueError:
        days = 30
    pruned = await request.app["audit"].prune_older_than(days)
    await _audit(request, "settings.update", "settings", None,
                 {"pruned_audit_rows": pruned, **updates})
    _flash_set(request.app, "ok", f"Settings saved (pruned {pruned} old audit rows).{weather_note}")
    raise web.HTTPFound("/admin/settings")


# ---- Logs ----


async def admin_logs_get(request: web.Request) -> web.Response:
    action_filter = request.query.get("action") or None
    actor_filter = request.query.get("actor") or None
    rows = await request.app["audit"].list_recent(
        limit=500, action_filter=action_filter, actor_filter=actor_filter,
    )
    flash = _flash_consume(request.app)
    csrf = await _emit_csrf_field(request)
    body = flash + (
        f"<form method=\"get\" action=\"/admin/logs\">{csrf}"
        '<div class="grid">'
        f'<div><label>Action filter (prefix)</label><input name="action" type="text" value="{_html_escape(action_filter or "")}"></div>'
        f'<div><label>Actor email contains</label><input name="actor" type="text" value="{_html_escape(actor_filter or "")}"></div>'
        "</div>"
        '<p><button type="submit">Filter</button> '
        '<a href="/admin/logs">Clear</a></p></form>'
        + _render_audit_rows(rows)
    )
    return _render(request, "Logs", "/admin/logs", body)


# ---- App (Android APK download) ----


def _app_release() -> tuple[Optional[dict], Optional[str]]:
    """latest.json and the APK path published with android/publish-apk.sh."""
    from .app_api import _app_dir
    try:
        info = json.loads((_app_dir() / "latest.json").read_text())
    except (OSError, ValueError):
        return None, None
    name = str(info.get("file", ""))
    if not re.fullmatch(r"[A-Za-z0-9._-]+\.apk", name) or not (_app_dir() / name).is_file():
        return info, None
    return info, str(_app_dir() / name)


async def admin_app_get(request: web.Request) -> web.Response:
    info, path = _app_release()
    if not info or not path:
        body = ('<div class="msg err">No app has been published on this server yet.</div>'
                '<p class="muted">Publish one with <code>android/publish-apk.sh &lt;apk&gt; &lt;host&gt;</code>.</p>')
        return _render(request, "Apps", "/admin/app", body + _desktop_section())
    size_mb = os.path.getsize(path) / 1e6
    notes = _html_escape(info.get("notes") or "")
    body = (
        '<h2>Berrie TV for Android</h2>'
        '<p>For phones (Android 10 or newer, e.g. Samsung S9 / S21) and Android TV. '
        'Sign in with the same email and password as this site.</p>'
        f'<p><a href="/admin/app/download"><button class="primary" type="button">'
        f'Download version {_html_escape(info.get("version"))} ({size_mb:.1f} MB)</button></a></p>'
        + (f'<p>{notes}</p>' if notes else '')
        + '<h2>Installing</h2>'
        '<p><b>Phone:</b> open this page on the phone, tap Download, open the file and allow '
        '"Install unknown apps" for your browser when asked. Later versions install from inside the app '
        '(More → Check for updates).</p>'
        '<p><b>Android TV:</b> install "Downloader" from the Play Store, allow it under Unknown sources and open '
        '<code>tv.berrie.uk/dl</code> (no sign-in needed: the app asks for your account). Or from a computer: '
        f'<code>adb connect &lt;tv-ip&gt;</code> and <code>adb install {_html_escape(info.get("file"))}</code>. '
        'Or download it on the TV with a browser or "Downloader" app and open it.</p>'
        f'<p class="muted">Version {_html_escape(info.get("version"))} (build {_html_escape(info.get("code"))}) · '
        f'SHA-256 <code>{_html_escape(info.get("sha256"))}</code></p>'
    )
    return _render(request, "Apps", "/admin/app", body + _desktop_section())


def _desktop_section() -> str:
    from .app_api import desktop_release
    rows = []
    for platform, label, how in (
        ("windows", "Windows", "Run the installer. It installs for your Windows user only (no administrator needed) and adds Berrie TV to the Start menu and the desktop."),
        ("linux", "Ubuntu", "Open the .deb with the software installer, or run <code>sudo apt install ./tvproxy_*.deb</code>; mpv (the player) is installed with it."),
    ):
        info, path = desktop_release(platform)
        if info and path:
            size_mb = path.stat().st_size / 1e6
            rows.append(f'<p><a href="/admin/app/download/{platform}"><button class="primary" type="button">'
                        f'Download for {label} · {_html_escape(info.get("version"))} ({size_mb:.0f} MB)</button></a></p>'
                        f'<p class="muted">{how}</p>')
        else:
            rows.append(f'<p class="muted">{label}: no version published yet.</p>')
    return '<h2>Berrie TV for Windows and Ubuntu</h2><p>The desktop app: live TV, guide and recordings in its own window, full screen or windowed. ' \
           'It updates itself (Settings → Check for updates).</p>' + "".join(rows)


async def admin_desktop_download(request: web.Request) -> web.StreamResponse:
    from .app_api import desktop_release
    info, path = desktop_release(request.match_info["platform"])
    if not path:
        raise web.HTTPNotFound(text="No version published for this platform yet.")
    return web.FileResponse(path, headers={"Content-Type": "application/octet-stream",
                                           "Content-Disposition": f'attachment; filename="{path.name}"'})


async def admin_app_download(request: web.Request) -> web.StreamResponse:
    info, path = _app_release()
    if not path:
        raise web.HTTPNotFound(text="No app has been published on this server yet.")
    name = os.path.basename(path)
    return web.FileResponse(path, headers={"Content-Type": "application/vnd.android.package-archive",
                                           "Content-Disposition": f'attachment; filename="{name}"'})


# ---- Errors from the apps (opt-in reports) ----


def _ago(t: float) -> str:
    s = time.time() - t
    if s < 3600:
        return f"{int(s // 60)} min ago"
    if s < 86400:
        return f"{int(s // 3600)} h ago"
    return datetime.fromtimestamp(t).strftime("%d-%m %H:%M")


async def admin_errors_get(request: web.Request) -> web.Response:
    from . import errors as errors_mod
    rows = await asyncio.to_thread(errors_mod.list_errors, request.app["admin_users"].path)
    csrf = await _emit_csrf_field(request)
    flash = _flash_consume(request.app)
    colors = {"crash": "#ee7777", "player": "#f0b45a", "network": "#8fb2cf", "server": "#f0b45a", "app": "#b9dff3"}
    if not rows:
        body = flash + '<p class="muted">No error reports. The apps only send them when the user agreed to it ' \
                       '(asked once after signing in; Settings in the app).</p>'
        return _render(request, "Errors", "/admin/errors", body)
    trs = []
    for r in rows:
        color = colors.get(r["kind"], "#b9dff3")
        details = _html_escape(r["details"] or "(no details)")
        trs.append(
            "<tr>"
            f'<td><span class="pill" style="border-color:{color};color:{color}">{_html_escape(r["kind"])}</span></td>'
            f'<td><b>{_html_escape(r["message"])}</b>'
            + (f'<div class="muted">{_html_escape(r["context"])}</div>' if r["context"] else "")
            + f'<details><summary class="muted">details</summary><pre style="white-space:pre-wrap;font-size:.8em">{details}</pre></details></td>'
            f'<td style="text-align:right"><b>{r["count"]}×</b></td>'
            f'<td>{_ago(r["last_at"])}<div class="muted">first {_ago(r["first_at"])}</div></td>'
            f'<td class="muted">{_html_escape(", ".join(r["platforms"]))}<br>{_html_escape(", ".join(r["versions"]))}</td>'
            f'<td class="muted">{"<br>".join(_html_escape(d) for d in r["devices"])}</td>'
            f'<td><form class="inline" method="post" action="/admin/errors/{r["id"]}/delete">{csrf}'
            '<button type="submit">Solved</button></form></td>'
            "</tr>")
    body = flash + (
        f'<p class="muted">{len(rows)} kinds of error, grouped; newest first. Reports only come from apps whose user agreed to share them.</p>'
        f'<form class="inline" method="post" action="/admin/errors/clear">{csrf}<button class="danger" type="submit">Clear the list</button></form>'
        "<table><tr><th>Kind</th><th>Error</th><th>Times</th><th>Last</th><th>Where</th><th>Devices</th><th></th></tr>"
        + "".join(trs) + "</table>")
    return _render(request, "Errors", "/admin/errors", body)


async def admin_errors_delete(request: web.Request) -> web.Response:
    from . import errors as errors_mod
    if not await check_csrf(request):
        raise web.HTTPForbidden(text="CSRF check failed")
    await asyncio.to_thread(errors_mod.delete, request.app["admin_users"].path, int(request.match_info["id"]))
    _flash_set(request.app, "ok", "Marked as solved.")
    raise web.HTTPFound("/admin/errors")


async def admin_errors_clear(request: web.Request) -> web.Response:
    from . import errors as errors_mod
    if not await check_csrf(request):
        raise web.HTTPForbidden(text="CSRF check failed")
    await asyncio.to_thread(errors_mod.delete, request.app["admin_users"].path, None)
    _flash_set(request.app, "ok", "Error list cleared.")
    raise web.HTTPFound("/admin/errors")


# ---- System ----


async def admin_system_get(request: web.Request) -> web.Response:
    csrf = await _emit_csrf_field(request)
    # We can't run systemctl from this process (no auth); instruct admin
    # to use the buttons which hit our restart endpoint.
    services = ["tv-proxy", "nginx", "cloudflared"]
    rows = ""
    for s in services:
        active = (await _read_text(
            f"/run/systemd/system/{s}.service.wants/"  # dummy probe
        )) is not None
        rows += (
            "<tr>"
            f"<td><code>{s}</code></td>"
            "<td>see systemctl on host</td>"
            f"<td><form class=\"inline\" method=\"post\" action=\"/admin/system/restart\" "
            'onsubmit="return confirm(\'Restart ' + s + '?\')">'
            f'{await _emit_csrf_field(request)}'
            f'<input type="hidden" name="service" value="{s}">'
            f'<button type="submit">Restart</button></form></td>'
            "</tr>"
        )
    body = (
        "<p>System status is approximate; full health checks live in "
        "individual sections. Use the Restart buttons below; "
        "tv-proxy, nginx and cloudflared are managed by systemd.</p>"
        '<table><thead><tr><th>Service</th><th>Status</th><th></th></tr></thead><tbody>'
        + rows + "</tbody></table>"
        + await asyncio.to_thread(_backup_html, request.app["admin_users"].path)
    )
    return _render(request, "System", "/admin/system", body)


def _mb(n) -> str:
    return "?" if n is None else f"{n / 1e6:.1f} MB"


def _backup_html(db_path: str) -> str:
    """The nightly backup (app/backup.py): last run, size, the files kept, the next run."""
    import html as _html
    from . import backup as backup_mod
    from .today import local_now
    st = backup_mod.status(db_path)
    last = st["last"]
    when = lambda t: local_now(t).strftime("%a %d %b %H:%M")   # noqa: E731
    if not last:
        line = "No backup made yet."
    elif last.get("ok"):
        line = (f"Last backup: <b>{when(last['at'])}</b>, {_html.escape(str(last.get('file', '')))}, "
                f"{_mb(last.get('size'))} (database {_mb(last.get('db_size'))}, {last.get('seconds', '?')} s).")
    else:
        line = f'<span class="err">Last backup FAILED at {when(last["at"])}: {_html.escape(str(last.get("error", "")))}</span>'
    files = ", ".join(f"{_html.escape(n)} ({_mb(sz)})" for n, sz in st["files"]) or "none"
    return ("<h2>Backups</h2>"
            f"<p>{line}</p>"
            f"<p class=\"muted\">Kept ({len(st['files'])}): {files}. Database now: {_mb(st['db_size'])}. "
            f"Next: {when(st['next'])}. Folder <code>{_html.escape(st['dir'])}</code>; srv01 pulls them at 05:15 "
            "(deploy/pull-backups.sh).</p>")


async def admin_system_restart(request: web.Request) -> web.Response:
    if not _is_owner(request):
        return web.Response(status=403, text="Owner only",
                            content_type="text/plain")
    data = await request.post()
    service = (data.get("service") or "").strip()
    allowed = {"tv-proxy", "nginx", "cloudflared"}
    if service not in allowed:
        _flash_set(request.app, "err", "Unknown service.")
        raise web.HTTPFound("/admin/system")
    await _audit(request, "system.restart", "service", None, {"service": service})
    # Spawn the restart in a subprocess; do not await; do not block the
    # response.  Best-effort; failures are logged via journalctl.
    proc = await asyncio.create_subprocess_exec(
        "sudo", "-n", "systemctl", "restart", service,
        stdout=asyncio.subprocess.DEVNULL,
        stderr=asyncio.subprocess.DEVNULL,
    )
    asyncio.create_task(proc.wait())
    _flash_set(request.app, "ok", f"Restart of {service} initiated.")
    raise web.HTTPFound("/admin/system")


async def _read_text(path: str) -> Optional[str]:
    try:
        with open(path, "r") as fh:
            return fh.read()
    except (FileNotFoundError, PermissionError):
        return None


# ---------------------------------------------------------------------------
# media locations: film and recording folders on the home server (srv01)
# ---------------------------------------------------------------------------

def _gb(n) -> str:
    n = float(n or 0)
    return f"{n / 1e9:.1f} GB" if n >= 1e9 else f"{n / 1e6:.0f} MB"


def _dur(s) -> str:
    s = int(s or 0)
    return f"{s // 3600}:{s % 3600 // 60:02d} h" if s >= 3600 else (f"{s // 60} min" if s else "")


def _tmdb_form(csrf: str, home_set: bool, pi_set: bool, home: bool = True) -> str:
    """The TMDB key form: saved on the home server (posters) and on this server (Series, Today)."""
    any_set = home_set or pi_set
    where = (f'On the home server: {"set" if home_set else "not set"}; ' if home else "") + \
        f'on this server (Series, Today in the apps): {"set" if pi_set else "not set"}.'
    return (f'<form method="post" action="/admin/media/tmdb">{csrf}<div class="grid">'
            '<div><label>TMDB key (API read access token or API key)</label>'
            f'<input type="password" name="tmdb" autocomplete="off" placeholder="{"set (leave empty to keep it)" if any_set else "not set"}"></div>'
            '<div style="align-self:end"><button class="primary" type="submit">Save</button> '
            + ('<button type="submit" name="clear" value="1" class="danger">Remove the key</button>' if any_set else "")
            + f'</div></div><p class="muted">{where}</p></form>')


def _subs_form(csrf: str, is_set: bool, user: str = "", stored: tuple[int, int] = (0, 0)) -> str:
    """The OpenSubtitles key and account (subtitles in the apps, docs/MORE-FEATURES.md 2), kept on this server."""
    from . import more
    st = more.subtitle_status()
    if not is_set:
        state = "off (no key)"
    else:
        state = "on"
        if user:
            state += (f", signed in as {_html_escape(user)}" if st["signed_in"] else
                      f", account {_html_escape(user)} (signs in at the next download"
                      + (f"; last login failed: {_html_escape(st['login_error'])}" if st["login_error"] else "") + ")")
        else:
            state += ", without an account (about 5 downloads a day; with the account about 20)"
        if st["remaining"] is not None:
            state += f". Downloads left today: {st['remaining']}"
            if st["reset"]:
                state += f" (new ones at {_html_escape(st['reset'])} UTC)"
    files, size = stored
    return ('<h2>Subtitles (OpenSubtitles)</h2>'
            f'<form method="post" action="/admin/media/opensubtitles">{csrf}<div class="grid">'
            '<div><label>OpenSubtitles API key (opensubtitles.com → API consumers)</label>'
            f'<input type="password" name="key" autocomplete="off" placeholder="{"set (leave empty to keep it)" if is_set else "not set"}"></div>'
            '<div><label>OpenSubtitles username (not the email)</label>'
            f'<input type="text" name="user" autocomplete="off" value="{_html_escape(user)}"></div>'
            '<div><label>OpenSubtitles password</label>'
            f'<input type="password" name="password" autocomplete="new-password" placeholder="{"set (leave empty to keep it)" if user else "not set"}"></div>'
            '<div style="align-self:end"><button class="primary" type="submit">Save</button> '
            + ('<button type="submit" name="clear" value="1" class="danger">Remove the key</button>' if is_set else "")
            + f'</div></div><p class="muted">Subtitles in the apps: {state}. '
            f'Stored on this server (kept forever): {files} files, {size / 1048576:.1f} MB.</p></form>')


def _subs_stored() -> tuple[int, int]:
    from . import more
    try:
        files = list(more._subs_dir().glob("*.vtt"))
        return len(files), sum(f.stat().st_size for f in files)
    except OSError:
        return 0, 0


async def admin_media_get(request: web.Request) -> web.Response:
    from . import home_media
    csrf = await _emit_csrf_field(request)
    flash = _flash_consume(request.app)
    pi_set = bool(await request.app["settings_store"].get("tmdb_key"))
    subs_set = bool(await request.app["settings_store"].get("opensubtitles_key"))
    subs_user = await request.app["settings_store"].get("opensubtitles_user") or ""
    subs_stored = await asyncio.to_thread(_subs_stored)
    if not home_media.configured():
        return _render(request, "Media locations", "/admin/media", flash +
                       '<p class="muted">No home server is configured (TVPROXY_HOME_FILES_URLS).</p>'
                       '<h2>TMDB</h2>' + _tmdb_form(csrf, False, pi_set, home=False) + _subs_form(csrf, subs_set, subs_user, subs_stored))
    browse_path = request.query.get("browse", "")
    try:
        home_media.forget()
        data = await home_media.library(max_age=0)
        _, folders = await home_media.call("GET", "/browse", params={"path": browse_path})
    except home_media.HomeUnreachable as exc:
        return _render(request, "Media locations", "/admin/media", flash +
                       f'<div class="msg err">The home server does not answer: {_html_escape(str(exc))}</div>'
                       '<h2>TMDB</h2>' + _tmdb_form(csrf, False, pi_set, home=False) + _subs_form(csrf, subs_set, subs_user, subs_stored))
    locs = data.get("locations", [])
    items = data.get("items", [])
    counts: dict[str, dict] = {}
    for it in items:
        c = counts.setdefault(it["location"], {"n": 0, "ready": 0, "size": 0})
        c["n"] += 1
        c["ready"] += it["state"] == "ready"
        c["size"] += it.get("size", 0)
    rows = []
    for l in locs:
        c = counts.get(l["key"], {"n": 0, "ready": 0, "size": 0})
        missing = "" if l.get("exists") else ' <span class="pill err">folder missing</span>'
        rows.append(
            f'<tr><td><b>{_html_escape(l["label"])}</b>{missing}</td>'
            f'<td><code>{_html_escape(l["path"])}</code></td>'
            f'<td>{"Films" if l["kind"] == "films" else "Recordings"}</td>'
            f'<td>{c["ready"]} of {c["n"]} playable<div class="muted">{_gb(c["size"])}</div></td>'
            f'<td><form class="inline" method="post" action="/admin/media/locations/{_html_escape(l["key"])}/delete" '
            f'onsubmit="return confirm(\'Remove this location? The files stay where they are.\')">{csrf}'
            '<button class="danger" type="submit">Remove</button></form></td></tr>')
    table = ("<table><tr><th>Name</th><th>Folder on the home server</th><th>Type</th><th>Contents</th><th></th></tr>"
             + "".join(rows) + "</table>") if rows else '<p class="muted">No locations yet. Add a folder below.</p>'

    # folder picker: click through the home server's folders, then "Use this folder"
    crumbs = []
    here = folders.get("path", "")
    if here:
        up = folders.get("parent", "")
        crumbs.append(f'<a href="/admin/media?browse={_html_escape(up)}#add">⬑ up</a> · ' if up else
                      '<a href="/admin/media#add">⬑ start</a> · ')
        crumbs.append(f'<code>{_html_escape(here)}</code>')
    links = "".join(f'<li><a href="/admin/media?browse={_html_escape(f["path"])}#add">📁 {_html_escape(f["name"])}</a></li>'
                    for f in folders.get("folders", [])) or '<li class="muted">no sub-folders</li>'
    picker = (f'<div class="login-card" style="max-height:340px;overflow:auto"><div>{"".join(crumbs) or "Choose a starting point:"}</div>'
              f'<ul style="list-style:none;padding-left:.2rem;columns:2">{links}</ul></div>')
    add = (
        '<h2 id="add">Add a location</h2>'
        '<p class="muted">Pick a folder on the home server. Films: everything in it and its sub-folders becomes a film '
        '(a film in its own folder takes the folder name; DVD folders (VIDEO_TS) and .iso images count as one film). '
        'Recordings: recordings copied from the Pi (dated file names).</p>'
        + picker +
        f'<form method="post" action="/admin/media/locations">{csrf}<div class="grid">'
        f'<div><label>Folder</label><input type="text" name="path" required value="{_html_escape(here)}" placeholder="/mnt/filestore3/Films"></div>'
        f'<div><label>Name</label><input type="text" name="label" placeholder="{_html_escape(here.rsplit("/", 1)[-1] if here else "Films")}"></div>'
        '<div><label>Type</label><select name="kind"><option value="films">Films</option><option value="recordings">Recordings</option></select></div>'
        '</div><p><button class="primary" type="submit">Add this folder</button></p></form>')

    # what is being converted / waiting / failed
    work = [it for it in items if it["state"] in ("converting", "queued", "failed")]
    order = {"converting": 0, "queued": 1, "failed": 2}
    wrows = []
    for it in sorted(work, key=lambda i: order[i["state"]]):
        if it["state"] == "converting":
            st = f'<span class="pill warn">converting {it["progress"] * 100:.0f}%</span>'
        elif it["state"] == "queued":
            st = '<span class="pill">waiting</span>'
        else:
            st = (f'<span class="pill err">failed</span><details><summary class="muted">why</summary>'
                  f'<pre style="white-space:pre-wrap;font-size:.8em">{_html_escape(it["error"])}</pre></details>'
                  f'<form class="inline" method="post" action="/admin/media/scan?retry={_html_escape(it["id"])}">{csrf}'
                  '<button type="submit">Try again</button></form>')
        wrows.append(f'<tr><td><b>{_html_escape(it["title"])}</b><div class="muted">{_html_escape(it["original"])}</div></td>'
                     f'<td>{"DVD" if it.get("dvd") else "video"} · {_gb(it.get("size"))}</td><td>{st}</td></tr>')
    work_html = ('<h2>Converting</h2><p class="muted">AVI, MPEG, DVD folders and .iso images are converted once to MP4 '
                 '(H.264, AAC) so every app and the TV can play them; one at a time, at low priority. The originals are '
                 'not changed.</p><table><tr><th>Film</th><th>What</th><th>State</th></tr>' + "".join(wrows) + "</table>") if wrows else ""

    try:
        _, st = await home_media.call("GET", "/settings")
    except home_media.HomeUnreachable:
        st = {}
    films = [it for it in items if it["kind"] == "films"]
    with_poster = sum(1 for it in films if it.get("poster"))
    tmdb_html = (
        '<h2>Posters</h2><p class="muted">Films get a poster from their folder (poster.jpg, folder.jpg, cover.jpg), '
        'else from TMDB (themoviedb.org: only the title and year are sent) when a key is set, else a still from the film. '
        f'{with_poster} of {len(films)} films have one.</p>'
        + _tmdb_form(csrf, bool(st.get("tmdb_set")), pi_set) + _subs_form(csrf, subs_set, subs_user, subs_stored))
    ready = [it for it in items if it["state"] == "ready"]
    lib_rows = "".join(
        f'<tr><td>{_html_escape(it["title"])}' + (f' <span class="muted">({_html_escape(str(it["year"]))})</span>' if it.get("year") else "")
        + ('' if not it.get("poster") or it["kind"] != "films" else ' <span class="pill ok">poster</span>') + f'</td><td class="muted">{_html_escape(it["group"])}</td>'
        f'<td>{_dur(it.get("duration_s"))}</td><td class="muted">{_gb(it.get("size"))}</td></tr>' for it in ready[:300])
    lib_html = (f'<h2>In the apps ({len(ready)})</h2><table><tr><th>Title</th><th>Group</th><th>Length</th><th>Size</th></tr>'
                + lib_rows + "</table>") if ready else ""
    body = flash + (
        '<p class="muted">Folders on the home server with films and recordings. They appear in the apps under Films '
        '(at home, or away over Tailscale). Changes are picked up within a few minutes; '
        f'<form class="inline" method="post" action="/admin/media/scan">{csrf}<button type="submit">look again now</button></form></p>'
        + table + work_html + add + tmdb_html + lib_html)
    return _render(request, "Media locations", "/admin/media", body)


async def admin_media_add(request: web.Request) -> web.Response:
    from . import home_media
    data = await request.post()
    try:
        status, out = await home_media.call("POST", "/locations", json_body={
            "label": str(data.get("label", "")).strip(), "path": str(data.get("path", "")).strip(),
            "kind": str(data.get("kind", "films"))})
    except home_media.HomeUnreachable as exc:
        status, out = 0, {"error": f"the home server does not answer ({exc})"}
    if status == 201:
        _flash_set(request.app, "ok", f'Added {out["location"]["label"]} ({out["location"]["path"]}). It is being scanned.')
    else:
        _flash_set(request.app, "err", out.get("error") or f"Could not add the folder (HTTP {status})")
    home_media.forget()
    raise web.HTTPFound("/admin/media")


async def admin_media_delete(request: web.Request) -> web.Response:
    from . import home_media
    key = request.match_info["key"]
    try:
        status, _ = await home_media.call("DELETE", f"/locations/{key}")
    except home_media.HomeUnreachable as exc:
        status = 0
    _flash_set(request.app, "ok" if status == 200 else "err",
               "Location removed (the files are untouched)." if status == 200 else "Could not remove the location.")
    home_media.forget()
    raise web.HTTPFound("/admin/media")


async def admin_media_scan(request: web.Request) -> web.Response:
    from . import home_media
    params = {"retry": request.query["retry"]} if request.query.get("retry") else None
    try:
        await home_media.call("POST", "/library/scan", params=params)
        _flash_set(request.app, "ok", "The home server is looking again; refresh in a minute.")
    except home_media.HomeUnreachable as exc:
        _flash_set(request.app, "err", f"The home server does not answer ({exc})")
    home_media.forget()
    raise web.HTTPFound("/admin/media")


async def admin_media_opensubtitles(request: web.Request) -> web.Response:
    data = await request.post()
    settings = request.app["settings_store"]
    if data.get("clear"):
        for k in ("opensubtitles_key", "opensubtitles_user", "opensubtitles_password"):
            await settings.set(k, "")
        _flash_set(request.app, "ok", "OpenSubtitles key and account removed.")
        raise web.HTTPFound("/admin/media")
    key = str(data.get("key", "")).strip()
    user = str(data.get("user", "")).strip()
    password = str(data.get("password", ""))
    done = []
    if key:
        await settings.set("opensubtitles_key", key)
        done.append("key saved: subtitles are on in the apps")
    if "user" in data and user != (await settings.get("opensubtitles_user") or ""):
        await settings.set("opensubtitles_user", user)
        if not user:
            await settings.set("opensubtitles_password", "")
        done.append(f"account {user}" if user else "account removed")
    if password and user:
        await settings.set("opensubtitles_password", password)
        done.append("password saved")
    _flash_set(request.app, "ok", ("OpenSubtitles: " + ", ".join(done) + ".") if done else "Nothing changed.")
    raise web.HTTPFound("/admin/media")
    await request.app["settings_store"].set("opensubtitles_key", key)
    _flash_set(request.app, "ok", "OpenSubtitles key saved: subtitles are on in the apps." if key
               else "OpenSubtitles key removed.")
    raise web.HTTPFound("/admin/media")


async def admin_media_tmdb(request: web.Request) -> web.Response:
    from . import home_media
    data = await request.post()
    key = "" if data.get("clear") else str(data.get("tmdb", "")).strip()
    if not key and not data.get("clear"):
        _flash_set(request.app, "ok", "Nothing changed (no key entered).")
        raise web.HTTPFound("/admin/media")
    # the key on this server too (Series, Today: app/tmdb.py), whatever the home server says
    from . import tmdb as tmdb_mod
    await request.app["settings_store"].set("tmdb_key", key)
    tmdb_mod.WAKE.set()
    if not home_media.configured():
        _flash_set(request.app, "ok", "TMDB key saved on this server." if key else "TMDB key removed.")
        raise web.HTTPFound("/admin/media")
    try:
        status, out = await home_media.call("PUT", "/settings", json_body={"tmdb": key})
        ok = status == 200
    except home_media.HomeUnreachable:
        ok = False
    _flash_set(request.app, "ok" if ok else "err",
               ("TMDB key saved on the home server; posters are being fetched." if key else "TMDB key removed.")
               if ok else "The key was saved on this server, but the home server does not answer: "
               "it was not saved there.")
    home_media.forget()
    raise web.HTTPFound("/admin/media")


# ---------------------------------------------------------------------------
# radio stations (app/radio.py): the list the apps show
# ---------------------------------------------------------------------------

def _radio_db(request):
    import sqlite3
    db = sqlite3.connect(request.app["admin_users"].path, timeout=10)
    db.row_factory = sqlite3.Row
    return db


async def admin_radio_get(request: web.Request) -> web.Response:
    from . import radio as radio_mod
    csrf = await _emit_csrf_field(request)
    flash = _flash_consume(request.app)
    edit = request.query.get("edit", "")

    def load():
        db = _radio_db(request)
        try:
            return radio_mod.stations(db, only_enabled=False)
        finally:
            db.close()
    rows = await asyncio.to_thread(load)
    test = request.query.get("test", "")
    now_html = ""
    if test.isdigit():
        st = next((r for r in rows if r["id"] == int(test)), None)
        if st:
            try:
                title = await radio_mod.read_now(st["stream_url"])
                now_html = (f'<div class="msg ok">{_html_escape(st["name"])} answers. Now playing: '
                            f'<b>{_html_escape(title) if title else "(the station sends no song titles)"}</b></div>')
            except Exception as exc:
                now_html = f'<div class="msg err">{_html_escape(st["name"])} does not answer: {_html_escape(type(exc).__name__)} {_html_escape(str(exc))[:200]}</div>'

    def field(name, label, value, ph=""):
        return (f'<div><label>{label}</label><input type="text" name="{name}" value="{_html_escape(value)}" '
                f'placeholder="{_html_escape(ph)}"></div>')

    def form(action, st=None, button="Add station"):
        st = st or {}
        return (f'<form method="post" action="{action}">{csrf}<div class="grid">'
                + field("name", "Name", st.get("name", ""), "Radio 538")
                + field("country", "Group (country)", st.get("country", ""), "Nederland")
                + field("stream_url", "Stream address", st.get("stream_url", ""), "https://…/stream.mp3 (or .m3u8)")
                + field("logo_url", "Logo (optional)", st.get("logo_url", ""), "https://…/logo.png")
                + field("homepage", "Website (optional)", st.get("homepage", ""), "https://…")
                + f'</div><p><button class="primary" type="submit">{button}</button></p></form>')

    trs = []
    for i, r in enumerate(rows):
        sid = r["id"]
        btn = lambda action, label, cls="": (f'<form class="inline" method="post" action="/admin/radio/{sid}/{action}">{csrf}'
                                             f'<button type="submit" class="{cls}">{label}</button></form>')
        state = '<span class="pill ok">on</span>' if r["enabled"] else '<span class="pill">off</span>'
        trs.append(
            f'<tr><td>{state}</td><td><b>{_html_escape(r["name"])}</b><div class="muted">{_html_escape(r["country"])}'
            + (' · HLS' if r["hls"] else '') + '</div></td>'
            f'<td style="max-width:420px;word-break:break-all"><code>{_html_escape(r["stream_url"])}</code></td>'
            '<td style="white-space:nowrap">'
            + (btn("up", "▲") if i else "") + (btn("down", "▼") if i < len(rows) - 1 else "")
            + f' <a href="/admin/radio?test={sid}">test</a> · <a href="/admin/radio?edit={sid}#edit">edit</a> '
            + btn("toggle", "turn off" if r["enabled"] else "turn on")
            + btn("delete", "delete", "danger")
            + '</td></tr>')
    editing = next((r for r in rows if str(r["id"]) == edit), None)
    body = flash + now_html + (
        '<p class="muted">The stations in the apps (Radio). The apps play the station directly; "now playing" '
        '(artist – title) is read here from the stream when the station sends it. "test" checks a station now.</p>'
        '<table><tr><th></th><th>Station</th><th>Stream</th><th></th></tr>' + "".join(trs) + "</table>"
        + (f'<h2 id="edit">Edit {_html_escape(editing["name"])}</h2>' + form(f'/admin/radio/{editing["id"]}/edit', editing, "Save")
           if editing else "")
        + '<h2>Add a station</h2><p class="muted">Tip: radio-browser.info lists the stream addresses of most stations.</p>'
        + form("/admin/radio"))
    return _render(request, "Radio", "/admin/radio", body)


async def _radio_change(request, fn, ok_text):
    from . import radio as radio_mod  # noqa: F401
    def work():
        db = _radio_db(request)
        try:
            return fn(db)
        finally:
            db.close()
    try:
        await asyncio.to_thread(work)
        if ok_text:
            _flash_set(request.app, "ok", ok_text)
    except ValueError as exc:
        _flash_set(request.app, "err", str(exc))
    raise web.HTTPFound("/admin/radio")


async def admin_radio_add(request: web.Request) -> web.Response:
    from . import radio as radio_mod
    data = dict(await request.post())
    return await _radio_change(request, lambda db: radio_mod.add(db, data), f'Added {data.get("name", "")}.')


async def admin_radio_edit(request: web.Request) -> web.Response:
    from . import radio as radio_mod
    sid = int(request.match_info["id"])
    data = dict(await request.post())
    return await _radio_change(request, lambda db: radio_mod.update(db, sid, data), "Saved.")


async def admin_radio_action(request: web.Request) -> web.Response:
    from . import radio as radio_mod
    sid, action = int(request.match_info["id"]), request.match_info["action"]
    if action == "up":
        return await _radio_change(request, lambda db: radio_mod.move(db, sid, -1), "")
    if action == "down":
        return await _radio_change(request, lambda db: radio_mod.move(db, sid, 1), "")
    if action == "delete":
        return await _radio_change(request, lambda db: radio_mod.delete(db, sid), "Station deleted.")
    if action == "toggle":
        def toggle(db):
            st = radio_mod.get(db, sid)
            if st:
                radio_mod.set_enabled(db, sid, not st["enabled"])
        return await _radio_change(request, toggle, "")
    raise web.HTTPNotFound()
