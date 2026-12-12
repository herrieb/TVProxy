"""The website's /apps page: "Get Berrie TV", one card per platform with the version
this server has published (latest.json, desktop/latest-*.json), made on the server
so it works without JavaScript and makes no request to another site."""

import datetime as dt
import html
import os
from pathlib import Path

from aiohttp import web

from . import qr

_H = html.escape


def _published(path: Path) -> str:
    """The day a latest*.json was written (published), e.g. '12 Dec 2026'."""
    try:
        d = dt.datetime.fromtimestamp(path.stat().st_mtime)
    except OSError:
        return ""
    return f"{d.day} {d:%b %Y}"


def _meta(version, published: str, size_mb: float | None) -> str:
    bits = [f"Version <b>{_H(str(version))}</b>"]
    if published:
        bits.append(f"published {_H(published)}")
    if size_mb:
        bits.append(f"{size_mb:.0f} MB")
    return f'<p class="ver">{" · ".join(bits)}</p>'


async def _base_url(request: web.Request) -> str:
    stored = (await request.config_dict["settings_store"].get("public_url")) or ""
    return stored.rstrip("/") or f"{request.scheme}://{request.host}"


async def handle_apps(request: web.Request) -> web.Response:
    from .admin import _app_release
    from .app_api import _app_dir, desktop_release
    base = await _base_url(request)
    dl = f"{base}/dl"
    news = []

    info, path = _app_release()
    if info and path:
        news.append(("Android", info))
        android = (
            _meta(info.get("version"), _published(_app_dir() / "latest.json"), os.path.getsize(path) / 1e6)
            + '<div class="dlrow"><div><a class="btn red" href="/dl">Download for Android</a>'
            '<p class="small">Phone, tablet, Android TV and Mi Box (Android 10 or newer).</p></div>'
            f'<figure class="qr">{qr.svg(dl, "QR code: " + dl)}'
            f'<figcaption>Scan with the phone<br><code>{_H(dl.split("://", 1)[-1])}</code></figcaption></figure></div>'
            '<h4>Phone</h4><ol class="how"><li>Tap <b>Download for Android</b> (or scan the code).</li>'
            '<li>Open the downloaded file.</li>'
            '<li>When asked, allow <b>Install unknown apps</b> for your browser, then tap Install.</li>'
            '<li>Sign in with your Berrie TV account. Later versions install from the app (More → Check for updates).</li></ol>'
            '<h4>Android TV / Mi Box</h4><ol class="how"><li>Install <b>Downloader</b> from the Play Store.</li>'
            '<li>Allow it to install unknown apps (Settings → Apps → Security).</li>'
            f'<li>In Downloader, type <code>{_H(dl.split("://", 1)[-1])}</code> and install.</li></ol>'
        )
    else:
        android = '<p class="ver">No Android version has been published on this server yet.</p>'

    desktop = []
    for platform, label, file_kind, how in (
        ("windows", "Windows", "installer",
         '<li>Download and run the installer.</li><li>It installs for your Windows user only (no administrator '
         'needed) and adds Berrie TV to the Start menu and the desktop.</li>'),
        ("linux", "Ubuntu", ".deb",
         '<li>Download the .deb and open it with the software installer, or run '
         '<code>sudo apt install ./tvproxy_*.deb</code>.</li><li>mpv (the player) is installed with it.</li>'),
    ):
        dinfo, dpath = desktop_release(platform)
        if dinfo and dpath:
            news.append((label, dinfo))
            desktop.append(
                f'<div class="card"><h3>{label}</h3>'
                + _meta(dinfo.get("version"), _published(_app_dir() / "desktop" / f"latest-{platform}.json"),
                        dpath.stat().st_size / 1e6)
                + f'<div class="btns"><a class="btn red" href="/admin/app/download/{platform}">Download the {file_kind}</a></div>'
                '<p class="small">Asks you to sign in with your Berrie TV account first.</p>'
                f'<ol class="how">{how}<li>Sign in. The app updates itself (Settings → Check for updates).</li></ol></div>')
        else:
            desktop.append(f'<div class="card"><h3>{label}</h3><p class="ver">No {label} version has been '
                           'published on this server yet.</p></div>')

    seen, items = set(), []
    for label, rel in news:
        note = " ".join(str(rel.get("notes") or "").split())
        if "handover" in note.lower():          # the deploy script's placeholder, not for visitors
            note = ""
        if note and note not in seen:
            seen.add(note)
            items.append(f'<li><b>{_H(label)} {_H(str(rel.get("version")))}</b> {_H(note)}</li>')
    whats_new = (f'<section class="band news" id="new"><div class="in"><h2>What is new</h2>'
                 f'<ul>{"".join(items)}</ul></div></section>') if items else ""

    page = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="dark light">
<title>Get Berrie TV</title>
<meta name="description" content="Download Berrie TV for Android, Android TV, Windows and Ubuntu.">
<link rel="icon" type="image/svg+xml" href="/img/berrie-icon.svg">
<link rel="stylesheet" href="/style.css">
</head>
<body class="apps-page">
<header class="nav"><div class="in">
  <a class="logo" href="/"><img src="/img/berrie-icon.svg" alt="">Berrie TV</a>
  <nav class="links" aria-label="Sections"><a href="/">Home</a><a href="/setup.html">Set up</a><a href="/apps" aria-current="page">Get the apps</a></nav>
</div></header>

<main class="in">
<div class="page-head">
  <h1>Get Berrie TV</h1>
  <p>The apps for this server. Sign in with the same account on every device.</p>
</div>

<section class="card app" id="android"><h3>Android</h3>{android}</section>

<div class="grid desk" id="desktop">{"".join(desktop)}</div>

<section class="card app" id="webos"><h3>LG TV (webOS)</h3>
<p>There is no store version. The household's admin installs it on the TV in developer mode
and keeps it up to date.</p></section>
</main>
{whats_new}
<footer><div class="in">
  <div>Berrie TV</div>
  <nav aria-label="Footer"><a href="/">Home</a><a href="/setup.html">Setup guide</a></nav>
</div></footer>
</body>
</html>
"""
    return web.Response(text=page, content_type="text/html", charset="utf-8",
                        headers={"Cache-Control": "no-cache", "X-Content-Type-Options": "nosniff",
                                 "Referrer-Policy": "no-referrer"})
