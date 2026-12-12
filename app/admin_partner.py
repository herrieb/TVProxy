"""Admin page /admin/partner (docs/PARTNER.md): the two sides of a partner link, on every server.

* "Use a partner server" (on the leading server, the Pi): the partner's public URL, a name for its channels
  ("Turkey") and the token made on the partner. The token is kept in the settings (like the TMDB key), never
  shown again, never logged.
* "This server as a partner" (on the partner, srv01): make a token for the leading server. It is a device of
  the owner's account that watches as the viewer "Partner server" (all channels); shown once, revoke it like
  any app device.
"""

from __future__ import annotations

import asyncio
import html
import secrets
import sqlite3
import time

from aiohttp import web

from . import partner as partner_mod

DEVICE_PLATFORM = "partner"
VIEWER_NAME = "Partner server"


def _e(v) -> str:
    return html.escape(str(v if v is not None else ""))


def _when(t) -> str:
    return time.strftime("%d-%m %H:%M", time.localtime(t)) if t else "never"


def _devices(db_path: str) -> list[dict]:
    db = sqlite3.connect(db_path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        return [dict(r) for r in db.execute("SELECT id, name, created_at, last_seen_at, last_ip FROM app_devices "
                                            "WHERE platform=? ORDER BY id", (DEVICE_PLATFORM,))]
    except sqlite3.OperationalError:
        return []
    finally:
        db.close()


def _counts(db_path: str) -> dict:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        cid = partner_mod.connection_id(db)
        if cid is None:
            return {"channels": 0, "programmes": 0, "recordings": 0}
        ch = db.execute("SELECT COUNT(*) FROM channels WHERE connection_id=? AND enabled=1", (cid,)).fetchone()[0]
        try:
            pr = db.execute("SELECT COUNT(*) FROM epg_programs WHERE guide_channel_id='partner' AND end_at > ?",
                            (time.time(),)).fetchone()[0]
        except sqlite3.OperationalError:
            pr = 0
        rec = len(partner_mod.linked(db))
        return {"channels": ch, "programmes": pr, "recordings": rec}
    finally:
        db.close()


async def _page(request: web.Request, note: str = "") -> web.Response:
    from .admin import _emit_csrf_field, _flash_consume, _render
    db_path = request.app["admin_users"].path
    store = request.app["settings_store"]
    cfg = {k: (await store.get(k)) or "" for k in partner_mod.KEYS}
    csrf = await _emit_csrf_field(request)
    st = partner_mod.STATUS
    counts = await asyncio.to_thread(_counts, db_path)
    if not partner_mod.active(cfg):
        state = '<p class="muted">No partner server in use. Everything works as before.</p>'
    elif st.get("ok"):
        state = (f'<p>Last sync <b>{_when(st.get("ok_at"))}</b>: {counts["channels"]} channels, '
                 f'{counts["programmes"]} programmes to come, {counts["recordings"]} recordings there.</p>')
    elif st.get("error"):
        state = f'<p class="err">{_e(st["error"])} (last good sync {_when(st.get("ok_at"))}).</p>'
    else:
        state = '<p class="muted">Not synced yet (within a minute after saving).</p>'
    use = (
        "<h2>Use a partner server</h2>"
        '<p class="muted">Another Berrie server for another provider (srv01 in Turkey). Its channels, guide and '
        "recordings appear in the apps next to ours; its streams go straight from it to the TV or phone.</p>"
        + state
        + f'<form method="post" action="/admin/partner">{csrf}'
        '<label>Public URL of the partner server</label>'
        f'<input name="partner_url" type="url" placeholder="https://tv2.berrie.uk" value="{_e(cfg["partner_url"])}">'
        '<label>Name of its channels in the apps</label>'
        f'<input name="partner_name" type="text" placeholder="Turkey" value="{_e(cfg["partner_name"])}">'
        '<label>Token (made on the partner: Admin → Partner → Make a token)</label>'
        '<input name="partner_token" type="password" autocomplete="off" placeholder="'
        + ("set: leave empty to keep it" if cfg["partner_token"] else "paste the token here") + '">'
        '<label><input type="checkbox" name="partner_enabled" value="1"'
        + (" checked" if cfg["partner_enabled"] == "1" else "") + "> Use it</label>"
        '<p><button class="primary" type="submit">Save</button></p></form>'
        f'<form method="post" action="/admin/partner/sync">{csrf}<button type="submit">Sync now</button></form>'
    )
    devices = await asyncio.to_thread(_devices, db_path)
    rows = "".join(
        f"<tr><td>{_e(d['name'])}</td><td>{_when(d['created_at'])}</td><td>{_when(d['last_seen_at'])}</td>"
        f"<td>{_e(d['last_ip'])}</td><td><form class=\"inline\" method=\"post\" action=\"/admin/devices/{d['id']}/revoke\" "
        f"onsubmit=\"return confirm('Revoke this token?')\">{csrf}<button class=\"danger\" type=\"submit\">Revoke"
        "</button></form></td></tr>" for d in devices)
    serve = (
        '<h2 style="margin-top:2rem">This server as a partner</h2>'
        '<p class="muted">Make a token here and paste it on the leading server (the Pi): Admin → Partner. It '
        f'can see all channels (as the viewer "{VIEWER_NAME}"), the guide, and record. It is shown once.</p>'
        + note
        + f'<form method="post" action="/admin/partner/token">{csrf}'
        '<label>For</label><input name="label" type="text" value="Berrie Pi">'
        '<p><button class="primary" type="submit">Make a token</button></p></form>'
        + ("<table><thead><tr><th>Token for</th><th>Made</th><th>Last used</th><th>From</th><th></th></tr></thead>"
           f"<tbody>{rows}</tbody></table>" if rows else '<p class="muted">No partner tokens.</p>')
    )
    return _render(request, "Partner", "/admin/partner", _flash_consume(request.app) + use + serve)


def _owner_only(request: web.Request):
    from .admin import _is_owner
    if not _is_owner(request):
        raise web.HTTPForbidden(text="Owner only")


async def partner_get(request: web.Request) -> web.Response:
    _owner_only(request)
    return await _page(request)


async def partner_post(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    _owner_only(request)
    form = await request.post()
    store = request.app["settings_store"]
    url = str(form.get("partner_url") or "").strip().rstrip("/")
    if url and not url.startswith(("https://", "http://")):
        _flash_set(request.app, "err", "The URL must start with https://")
        raise web.HTTPFound("/admin/partner")
    await store.set("partner_url", url)
    await store.set("partner_name", str(form.get("partner_name") or "").strip()[:40])
    token = str(form.get("partner_token") or "").strip()
    if token:
        await store.set("partner_token", token)
    await store.set("partner_enabled", "1" if form.get("partner_enabled") == "1" else "0")
    await _audit(request, "partner.settings", "settings", None,
                 {"url": url, "enabled": form.get("partner_enabled") == "1", "token_changed": bool(token)})
    status = await partner_mod.sync_once(request.app["admin_users"].path, force=True)
    if not status.get("active"):
        _flash_set(request.app, "ok", "Saved. No partner server in use.")
    elif status.get("ok"):
        _flash_set(request.app, "ok", f"Saved. {status.get('channels', 0)} channels and "
                                      f"{status.get('programmes', 0)} programmes from {status.get('name')}.")
    else:
        _flash_set(request.app, "err", f"Saved, but: {status.get('error')}")
    raise web.HTTPFound("/admin/partner")


async def partner_sync(request: web.Request) -> web.Response:
    from .admin import _flash_set
    _owner_only(request)
    status = await partner_mod.sync_once(request.app["admin_users"].path, force=True)
    _flash_set(request.app, "ok" if status.get("ok") or not status.get("active") else "err",
               "Synced." if status.get("ok") else (status.get("error") or "No partner server in use."))
    raise web.HTTPFound("/admin/partner")


def _make_device(db_path: str, account_id: int, viewer_id: int, name: str, token_hash: str) -> int:
    db = sqlite3.connect(db_path, timeout=10)
    try:
        cur = db.execute("INSERT INTO app_devices (account_id, viewer_id, name, platform, token_hash, created_at, "
                         "last_seen_at, last_ip, app_version) VALUES (?,?,?,?,?,?,NULL,'','')",
                         (account_id, viewer_id, name, DEVICE_PLATFORM, token_hash, time.time()))
        db.commit()
        return cur.lastrowid
    finally:
        db.close()


async def partner_token(request: web.Request) -> web.Response:
    """Make a token for a leading server. The answer is the page itself (no redirect), so the token is never
    kept anywhere but in the hash."""
    from .admin import _audit
    from .app_api import _hash
    _owner_only(request)
    form = await request.post()
    name = ("Partner: " + (str(form.get("label") or "").strip() or "Berrie Pi"))[:80]
    viewers = request.app["viewers"]
    viewer = next((v for v in await viewers.list_all() if v.get("name") == VIEWER_NAME), None)
    if viewer is None:
        _, _, viewer = await viewers.create(VIEWER_NAME, "Used by the leading server (Admin → Partner)", [], 1, None)
    token = secrets.token_urlsafe(32)
    did = await asyncio.to_thread(_make_device, request.app["admin_users"].path, request["admin_user"]["id"],
                                  viewer["id"], name, _hash(token))
    await _audit(request, "partner.token", "app_device", did, {"name": name})
    note = ('<div class="msg ok">The token (shown once; copy it now, paste it on the leading server in Admin → '
            f'Partner → Token):<br><code style="user-select:all;font-size:1.1em">{_e(token)}</code></div>')
    return await _page(request, note)


def add_routes(sub: web.Application) -> None:
    sub.router.add_get("/partner", partner_get)
    sub.router.add_post("/partner", partner_post)
    sub.router.add_post("/partner/sync", partner_sync)
    sub.router.add_post("/partner/token", partner_token)
