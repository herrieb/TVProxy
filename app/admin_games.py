"""Admin page /admin/games: the games the family made (homebrew ROMs).

The owner uploads a ROM here; the TV plays it with the emulator in the webOS app
(webos/app/js/emulators.js).  Only the file itself lives on this server (plus its
name, system and size in SQLite, see app/roms.py).

The bytes go to TVPROXY_ROM_DIR, the details go in the admin database (the same
one the rest of the admin pages use: request.app["admin_users"].path).

WIRING for app/admin.py - another agent adds these two lines, this module does not
touch admin.py:

    from .admin_games import add_routes as _games_routes
    _games_routes(sub)                              # /admin/games

and in admin.py's NAV_ITEMS:

    ("Games",       "/admin/games"),

The admin subapp also needs client_max_size=16*1024*1024 (aiohttp's default of
1 MiB answers 413 for a real ROM).
"""

from __future__ import annotations

import asyncio
import time

from aiohttp import web

from . import roms as roms_mod
from . import rominfo as rominfo_mod


MAX_MB = roms_mod.MAX_FILE // (1024 * 1024)
ACCEPTED = ".nes,.sfc,.smc,.fig,.gb,.gbc,.dmg"


def _e(value) -> str:
    """Escape anything that came from the user (admin._html_escape, imported here
    so there is no circular import at module level)."""
    from .admin import _html_escape
    return _html_escape(value)


def _when(ts: float) -> str:
    try:
        return time.strftime("%d-%m-%Y %H:%M", time.localtime(float(ts)))
    except (TypeError, ValueError):
        return ""


async def _read_upload(field) -> bytes:
    """The bytes of the uploaded file.  aiohttp keeps them in a temp file
    (field.file); older versions had a read() on the field itself."""
    read = getattr(field, "read", None)
    if read is not None:
        out = read()
        if hasattr(out, "__await__"):
            return await out
        return out
    return await asyncio.to_thread(field.file.read)


def _games_table(games: list[dict], csrf: str) -> str:
    if not games:
        return '<p class="muted">No games yet. Upload one below.</p>'
    rows = []
    for row in games:
        g = roms_mod.json_of(row)
        cover = ""
        if g.get("has_cover"):
            cover = (f'<img src="/admin/games/{int(g["id"])}/cover" alt="" '
                     f'style="height:80px;vertical-align:middle">')
        story = (g.get("story") or "")[:220]
        rows.append(
            "<tr>"
            f"<td>{cover}</td>"
            f"<td><b>{_e(g['title'])}</b>"
            + (f'<div class="muted">{_e(story)}</div>' if story else "")
            + (f'<div class="muted">{_e(g.get("genre") or "")}</div>' if g.get("genre") else "")
            + "</td>"
            f"<td><span class=\"pill\">{_e(g['system_name'])}</span></td>"
            f"<td>{g['size'] / 1024:.1f} KB</td>"
            f"<td><code>{_e(g['filename'])}</code></td>"
            f"<td class=\"muted\">{_e(_when(g['created_at']))}</td>"
            "<td>"
            f'<form class="inline" method="post" action="/admin/games/{int(g["id"])}/delete" '
            "onsubmit=\"return confirm('Delete this game? The file goes too.')\">"
            f"{csrf}"
            '<button class="danger" type="submit">Delete</button>'
            "</form>"
            f'<form class="inline" method="post" action="/admin/games/{int(g["id"])}/lookup">{csrf}'
            '<button type="submit">Look up</button></form>'
            "</td></tr>"
        )
    return (
        "<table><thead><tr><th>Title</th><th>System</th><th>Size</th>"
        "<th>File as uploaded</th><th>Added</th><th></th></tr></thead>"
        f"<tbody>{''.join(rows)}</tbody></table>"
    )


def _upload_form(csrf: str) -> str:
    return (
        '<h2 style="margin-top:2rem">Upload a game</h2>'
        f'<p class="muted">A NES (<code>.nes</code>), SNES (<code>.sfc</code> or <code>.smc</code>) '
        f"or Game Boy (<code>.gb</code> or <code>.gbc</code>) ROM, up to {MAX_MB} MB. "
        "The TV plays it with the emulator in the app.</p>"
        '<form method="post" action="/admin/games" enctype="multipart/form-data">'
        f"{csrf}"
        '<label>Game file</label>'
        f'<input type="file" name="rom" accept="{ACCEPTED}" required>'
        '<label>Title (optional)</label>'
        '<input type="text" name="title" placeholder="Title of the game" maxlength="120">'
        '<p><button class="primary" type="submit">Upload</button></p>'
        "</form>"
    )


async def admin_games_get(request: web.Request) -> web.Response:
    from .admin import _emit_csrf_field, _flash_consume, _render
    flash = _flash_consume(request.app)
    csrf = await _emit_csrf_field(request)
    db_path = request.app["admin_users"].path
    games = await asyncio.to_thread(roms_mod.list_all, db_path)
    body = (
        flash
        + '<p class="muted">The games the family made. The TV plays them with the emulator in the app; '
        "only the file itself lives on this server.</p>"
        + f"<h2>The games ({len(games)})</h2>"
        + _games_table(games, csrf)
        + _upload_form(csrf)
    )
    return _render(request, "Games", "/admin/games", body)


async def admin_games_add(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    data = await request.post()
    field = data.get("rom")
    if not isinstance(field, web.FileField):
        _flash_set(request.app, "err", "Choose a file.")
        raise web.HTTPFound("/admin/games")
    filename = str(field.filename or "")
    content = await _read_upload(field)
    title = str(data.get("title") or "").strip()
    user = request.get("admin_user") or {}
    account_id = int(user.get("id") or 0)
    db_path = request.app["admin_users"].path
    try:
        row = await asyncio.to_thread(roms_mod.add, db_path, content, filename, title, account_id)
    except ValueError as exc:
        _flash_set(request.app, "err", str(exc))
        raise web.HTTPFound("/admin/games")
    await _audit(request, "game.add", "rom", int(row["id"]),
                 {"title": row["title"], "system": row["system"], "size": int(row["size"])})
    rominfo_mod.start(db_path, int(row["id"]))
    _flash_set(request.app, "ok", f"Added {row['title']} ({row['system']}).")
    raise web.HTTPFound("/admin/games")


async def admin_games_delete(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    try:
        rom_id = int(request.match_info["id"])
    except (TypeError, ValueError):
        _flash_set(request.app, "err", "Game not found.")
        raise web.HTTPFound("/admin/games")
    db_path = request.app["admin_users"].path
    row = await asyncio.to_thread(roms_mod.get, db_path, rom_id)
    removed = await asyncio.to_thread(roms_mod.remove, db_path, rom_id)
    if removed:
        await _audit(request, "game.delete", "rom", rom_id,
                     {"title": row["title"] if row else ""})
        _flash_set(request.app, "ok", "Game deleted.")
    else:
        _flash_set(request.app, "err", "Game not found.")
    raise web.HTTPFound("/admin/games")


async def admin_games_cover(request: web.Request) -> web.Response:
    """The cover of a game (the admin page shows it next to the title)."""
    from .admin import _html_escape
    try:
        rom_id = int(request.match_info["id"])
    except (TypeError, ValueError):
        raise web.HTTPNotFound()
    row = await asyncio.to_thread(roms_mod.get, request.app["admin_users"].path, rom_id)
    if not row:
        raise web.HTTPNotFound()
    data, ctype = await asyncio.to_thread(roms_mod.cover_bytes, row)
    if not data:
        raise web.HTTPNotFound()
    return web.Response(body=data, headers={"Content-Type": ctype, "Cache-Control": "no-cache"})


async def admin_games_lookup(request: web.Request) -> web.Response:
    """Looks a game up again (the cover and the story)."""
    from .admin import _flash_set
    try:
        rom_id = int(request.match_info["id"])
    except (TypeError, ValueError):
        raise web.HTTPNotFound()
    found = await rominfo_mod.fill(request.app["admin_users"].path, rom_id)
    if found:
        _flash_set(request.app, "ok", f"Found: {found.get('genre') or found.get('maker') or 'the game'}.")
    else:
        _flash_set(request.app, "err", "Nothing found for this game.")
    raise web.HTTPFound("/admin/games")


def add_routes(sub: web.Application) -> None:
    sub.router.add_get("/games", admin_games_get)
    sub.router.add_post("/games", admin_games_add)
    sub.router.add_post("/games/{id}/delete", admin_games_delete)
    sub.router.add_post("/games/{id}/lookup", admin_games_lookup)
    sub.router.add_get("/games/{id}/cover", admin_games_cover)
