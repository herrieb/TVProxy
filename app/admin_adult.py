"""Admin page /admin/adult: the locked Adult section of the app.

The website decides what the app may show: which categories are there, the
PIN that opens the section, and when the videos in a category are fetched
again (100 per category).
"""

from __future__ import annotations

import asyncio
import html

from aiohttp import web

from . import adult as adult_mod


def _e(text) -> str:
    return html.escape(str(text if text is not None else ""))


async def _store(request: web.Request) -> adult_mod.AdultStore:
    return request.config_dict["adult_store"]


async def _service(request: web.Request) -> adult_mod.AdultService:
    return request.config_dict["adult_service"]


def _render_categories(categories: list[dict], csrf_field: str) -> str:
    if not categories:
        return ('<p class="muted">No categories yet. Fetch them from the site first '
                '(the button below).</p>')
    rows = []
    for cat in categories:
        on = bool(cat.get("enabled"))
        rows.append(
            f'<tr><td><strong>{_e(cat["name"])}</strong><br>'
            f'<span class="muted">#{_e(cat["id"])} · {cat.get("item_count", 0)} videos</span></td>'
            f'<td><label class="inline"><input type="checkbox" name="cat" value="{_e(cat["id"])}"'
            f'{" checked" if on else ""}> shown in the app</label></td></tr>')
    return ('<form method="post" action="/admin/adult/categories">'
            f'{csrf_field}<table><thead><tr><th>Category</th><th>In the app</th></tr></thead>'
            f'<tbody>{"".join(rows)}</tbody></table>'
            '<p><button type="submit" class="primary">Save the categories</button></p></form>')


async def adult_get(request: web.Request) -> web.Response:
    from .admin import _emit_csrf_field, _flash_consume, _render
    csrf_field = await _emit_csrf_field(request)
    flash = _flash_consume(request.app)
    store = await _store(request)
    categories = await store.categories()
    pin_set = await store.pin_set()

    pin_form = (
        '<form class="inline" method="post" action="/admin/adult/pin">'
        f'{csrf_field}<input name="pin" type="text" inputmode="numeric" pattern="[0-9]{{4}}" '
        'maxlength="4" placeholder="1234" style="width:8rem">'
        '<button type="submit">Set a new PIN</button></form>'
        '<form class="inline" method="post" action="/admin/adult/pin-remove">'
        f'{csrf_field}<button type="submit" class="danger">Remove the PIN</button></form>')
    lock = ('<p><span class="pill">the section is open</span></p>' if pin_set else
            '<p><span class="pill err">no PIN</span> the app hides the section until a PIN is set.</p>')
    fetch = ('<form class="inline" method="post" action="/admin/adult/categories-fetch">'
             f'{csrf_field}<button type="submit">Get the categories from the site</button></form>')
    refresh = ('<form class="inline" method="post" action="/admin/adult/refresh">'
               f'{csrf_field}<button type="submit">Fetch 100 videos per category</button></form>')

    body = (
        flash
        + '<h2>The lock</h2>'
        '<p class="muted">The Adult section in the app has its own menu item with a lock. '
        'The PIN is asked for once; the app then keeps a key for it.</p>'
        + lock
        + pin_form
        + '<h2>The categories</h2>'
        '<p class="muted">Only the categories that are switched on are shown in the app. '
        'The app keeps 100 videos per category and can refresh them.</p>'
        + _render_categories(categories, csrf_field)
        + f'<p>{fetch} {refresh}</p>')
    return _render(request, "Adult", "/admin/adult", body)


async def adult_pin_post(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    data = await request.post()
    pin = str(data.get("pin") or "").strip()
    store = await _store(request)
    if not await store.set_pin(pin):
        _flash_set(request.app, "err", "The PIN must be 4 digits.")
        raise web.HTTPFound("/admin/adult")
    await _audit(request, "adult.pin", "adult", None, {"set": True})
    _flash_set(request.app, "ok", "The new PIN is set.")
    raise web.HTTPFound("/admin/adult")


async def adult_pin_remove_post(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    store = await _store(request)
    await store.set_setting("pin_hash", "")
    await store.set_setting("pin_salt", "")
    await _audit(request, "adult.pin", "adult", None, {"set": False})
    _flash_set(request.app, "ok", "The PIN is removed; the app hides the section.")
    raise web.HTTPFound("/admin/adult")


async def adult_categories_fetch_post(request: web.Request) -> web.Response:
    from .admin import _flash_set
    service = await _service(request)
    try:
        n = await service.refresh_categories()
    except Exception as exc:
        _flash_set(request.app, "err", "The site did not answer: %s" % type(exc).__name__)
        raise web.HTTPFound("/admin/adult")
    _flash_set(request.app, "ok", f"{n} categories fetched.")
    raise web.HTTPFound("/admin/adult")


async def adult_categories_post(request: web.Request) -> web.Response:
    from .admin import _audit, _flash_set
    data = await request.post()
    chosen = {str(v) for v in data.getall("cat")}
    store = await _store(request)
    categories = await store.categories()
    wanted = [c["id"] for c in categories if c["id"] in chosen]
    await store.set_enabled(wanted, True)
    await store.set_enabled([c["id"] for c in categories if c["id"] not in chosen], False)
    await _audit(request, "adult.categories", "adult", None, {"enabled": len(wanted)})
    _flash_set(request.app, "ok", f"{len(wanted)} categories are shown in the app.")
    raise web.HTTPFound("/admin/adult")


async def adult_refresh_post(request: web.Request) -> web.Response:
    from .admin import _flash_set
    service = await _service(request)
    store = await _store(request)
    ids = [c["id"] for c in await store.categories(enabled_only=True)]
    if not ids:
        _flash_set(request.app, "err", "No categories are switched on.")
        raise web.HTTPFound("/admin/adult")
    try:
        report = await asyncio.wait_for(service.preload(ids), timeout=600)
    except Exception as exc:
        _flash_set(request.app, "err", "The fetch failed: %s" % type(exc).__name__)
        raise web.HTTPFound("/admin/adult")
    failed = "; ".join(report.get("failed", []))
    message = f"{report['videos']} videos in {report['categories']} categories."
    if failed:
        message += " Not fetched: " + failed
    _flash_set(request.app, "ok" if not failed else "err", message)
    raise web.HTTPFound("/admin/adult")


def add_routes(sub: web.Application) -> None:
    sub.router.add_get("/adult", adult_get)
    sub.router.add_post("/adult/pin", adult_pin_post)
    sub.router.add_post("/adult/pin-remove", adult_pin_remove_post)
    sub.router.add_post("/adult/categories", adult_categories_post)
    sub.router.add_post("/adult/categories-fetch", adult_categories_fetch_post)
    sub.router.add_post("/adult/refresh", adult_refresh_post)
