"""TVProxy IPTV/HLS reverse proxy.

Lightweight async HTTP proxy intended to run on a Raspberry Pi.
Listens on 127.0.0.1:8081, expects an nginx front-end on 127.0.0.1:8080
which in turn is reached from the public Internet only via a Cloudflare
Tunnel.

No transcoding, no decoding, no FFmpeg.  Pure HTTP/HLS proxying.

The app is split into modules:
  app.security   - pure security helpers (SSRF, tokens, IP classification)
  app.streaming  - pure HLS / M3U helpers
  app.stores     - SQLite-backed CRUD (viewers, channels, connections, ...)
  app.admin      - admin HTML handlers + auth/session middleware
  app.main       - this file: aiohttp app + public streaming routes

Currently in this build:
  - Per-viewer tokens (HLS auth)  -- NEW
  - Channels CRUD with /admin/channels (test-stream coming next)
  - Connections CRUD with /admin/connections
  - Admin accounts (owner/admin roles) with /admin/admins
  - Settings page /admin/settings
  - Audit log writes for admin actions
  - In-memory session tracking + terminate via /admin/sessions
  - M3U generator + /playlist.m3u route
  - Bootstrap: first user can be created without auth via /admin/users
                (legacy path) or /admin/admins/bootstrap

Deferred to Phase B (see docs/PHASE_B.md):
  - Geo-IP country lookups
  - 2FA TOTP
  - Statistics graphs / per-user traffic charts
  - QR codes
  - Per-session bandwidth counters
  - IP/country restrictions
"""

from __future__ import annotations

import asyncio
from pathlib import Path
import base64
from datetime import datetime, timedelta
import html
import json
import logging
import os
import socket
import sys
import hashlib
import hmac
import time
from typing import Optional
from urllib.parse import quote, urljoin
from zoneinfo import ZoneInfo

import aiohttp
from aiohttp import web

# Local imports
from .security import (
    ip_is_public,
    redact_token,
    token_is_valid,
    validate_upstream_url_runtime,
)
from .groups import display_group
from .streaming import (
    add_media_cors,
    looks_like_playlist,
    rewrite_playlist,
    safe_host,
)
from .epg import EPG_ROOT, EpgStore, run_daily
from .theme import theme_middleware
from .stream_slots import StreamSlots, StreamsBusy, busy_message


APP_VERSION = "1.2.0"

LISTEN_HOST = os.environ.get("TVPROXY_LISTEN_HOST", "127.0.0.1")
LISTEN_PORT = int(os.environ.get("TVPROXY_LISTEN_PORT", "8081"))

UPSTREAM_CONNECT_TIMEOUT = float(os.environ.get("UPSTREAM_CONNECT_TIMEOUT", "5"))
UPSTREAM_READ_TIMEOUT = float(os.environ.get("UPSTREAM_READ_TIMEOUT", "30"))

CHUNK_SIZE = 16 * 1024

DB_PATH = os.environ.get("TVPROXY_DB_PATH", "/var/lib/tv-proxy/mappings.db")

FORWARD_HEADERS = (
    "user-agent",
    "accept",
    "accept-language",
    "accept-encoding",
    "range",
    "if-range",
)

logger = logging.getLogger("tvproxy")

# Movies folder (setting "movie_dir"), listed in playlists as group "Movies".
MOVIE_EXTENSIONS = (
    ".avi", ".mp4", ".mkv", ".ts", ".mov", ".m4v", ".flv",
    ".webm", ".mpg", ".mpeg", ".wmv", ".divx", ".vob",
)
_MOVIE_CACHE: dict = {"stamp": 0.0, "files": []}
MOVIE_CACHE_SECONDS = 60


# ---------------------------------------------------------------------------
# Logging
# ---------------------------------------------------------------------------


class _AccessFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        ts = self.formatTime(record, "%Y-%m-%dT%H:%M:%S")
        message = f"{ts} {record.getMessage()}"
        if record.exc_info:
            message += "\n" + self.formatException(record.exc_info)
        return message


def _configure_logging() -> None:
    handler = logging.StreamHandler(stream=sys.stdout)
    handler.setFormatter(_AccessFormatter())
    logger.handlers[:] = [handler]
    logger.setLevel(logging.INFO)
    logger.propagate = False


# ---------------------------------------------------------------------------
# Public streaming routes
# ---------------------------------------------------------------------------


async def handle_root(request: web.Request) -> web.Response:
    """The website (site/) for browsers, a status line for monitors and scripts.
    A fresh server, with no account yet, sends the browser to the first-run page."""
    from .admin import _is_browser
    from .setup import needs_setup
    if _is_browser(request):
        if await needs_setup(request):
            raise web.HTTPFound("/setup")
        return _site_file("index.html")
    return web.Response(
        text="Berrie TV\nStatus: running\n",
        content_type="text/plain",
    )


async def handle_login_shortcut(request: web.Request) -> web.Response:
    """/login: the admin dashboard, which asks to sign in first when needed."""
    raise web.HTTPFound("/admin/dashboard")


SITE_DIR = Path(__file__).resolve().parent.parent / "site"
_SITE_TYPES = {".html": "text/html; charset=utf-8", ".css": "text/css; charset=utf-8",
               ".webp": "image/webp", ".svg": "image/svg+xml", ".png": "image/png"}


def _site_file(rel: str) -> web.FileResponse:
    path = (SITE_DIR / rel).resolve()
    if SITE_DIR not in path.parents or path.suffix not in _SITE_TYPES or not path.is_file():
        raise web.HTTPNotFound()
    cache = "no-cache" if path.suffix in (".html", ".css") else "public, max-age=86400"
    return web.FileResponse(path, headers={"Content-Type": _SITE_TYPES[path.suffix], "Cache-Control": cache,
                                           "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer"})


async def handle_site(request: web.Request) -> web.Response:
    """The website's other pages and pictures (site/), next to / ."""
    name = request.match_info.get("name") or request.path.lstrip("/")
    if request.path.startswith("/img/"):
        name = "img/" + request.match_info["name"]
    return _site_file(name)


_BRAND = {"favicon.ico": "image/x-icon", "berrie-icon.svg": "image/svg+xml", "berrie-icon-180.png": "image/png"}


async def handle_brand(request: web.Request) -> web.Response:
    """The Berrie TV logo and favicon (app/static), for the website."""
    name = request.match_info.get("name", "favicon.ico")
    if name not in _BRAND:
        raise web.HTTPNotFound()
    return web.FileResponse(Path(__file__).with_name("static") / name,
                            headers={"Content-Type": _BRAND[name], "Cache-Control": "public, max-age=86400"})


async def handle_health(request: web.Request) -> web.Response:
    return web.Response(text="OK\n", content_type="text/plain")


async def handle_guide_data(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    def viewer_ids(value, fallback):
        if isinstance(value, list):
            return {int(item) for item in value}
        try:
            return {int(item) for item in json.loads(value or "[]")}
        except (TypeError, ValueError, json.JSONDecodeError):
            return set(fallback or [])

    allowed = viewer_ids(viewer.get("allowed_channels"), viewer.get("allowed_channel_ids"))
    favorites = viewer_ids(viewer.get("favorite_channels"), viewer.get("favorite_channel_ids"))
    mappings = await request.app["epg"].mappings()
    channel_ids = {int(row["channel_id"]) for row in mappings}
    if favorites:
        channel_ids &= favorites
    elif allowed:
        channel_ids &= allowed
    channels = {c["id"]: c for c in await request.app["channels"].list_all()
                if c["id"] in channel_ids}
    start = time.time() - 3600
    end = time.time() + 120 * 3600
    items = []
    for channel_id, channel in channels.items():
        programs = await request.app["epg"].programs(channel_id, start, end)
        seen = set()
        for program in programs:
            key = (channel_id, program["start_at"], program["title"])
            if key in seen or program["end_at"] <= program["start_at"]:
                continue
            seen.add(key)
            items.append({"channel_id": channel["id"], "channel": channel["display_name"],
                          "title": program["title"], "description": program["description"],
                          "start": program["start_at"], "end": program["end_at"]})
    return web.json_response({"generated_at": time.time(), "items": sorted(items, key=lambda x: (x["start"], x["channel"]))})


async def handle_guide(request: web.Request) -> web.Response:
    token = request.query.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required")
    page = """<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>
<title>Berrie TV Guide</title><link rel="icon" href="/favicon.ico" sizes="any"><link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><link rel="apple-touch-icon" href="/brand/berrie-icon-180.png"><style>body{font:15px system-ui;background:#071426;color:#eaf7ff;max-width:1000px;margin:auto;padding:1rem}article{background:#102943;border:1px solid #4385ad;border-radius:8px;padding:.8rem;margin:.6rem 0}button{padding:.45rem .7rem;background:#168bd0;color:white;border:0;border-radius:5px;cursor:pointer}.muted{color:#9fc0d4}</style>
<h1>TV Guide</h1><p class=muted>Recordings include 5 minutes before and after the program.</p><main id=guide>Loading...</main>
<script>const token=%r,box=document.getElementById('guide'),esc=s=>String(s||'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c]);fetch('/guide/data?token='+encodeURIComponent(token)).then(r=>r.json()).then(rows=>{box.innerHTML=rows.map((p,i)=>`<article><b>${esc(p.channel)}</b><br><strong>${esc(p.title)}</strong><br><span class=muted>${new Date(p.start*1000).toLocaleString()} - ${new Date(p.end*1000).toLocaleTimeString()}</span>${p.description?'<p>'+esc(p.description)+'</p>':''}<br><button data-i="${i}">Record with padding</button></article>`).join('')||'No guide data available';box.querySelectorAll('button').forEach((b)=>b.onclick=()=>fetch('/guide/record?token='+encodeURIComponent(token),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(rows[b.dataset.i])}).then(r=>r.json()).then(x=>{b.textContent=x.error||'Recording scheduled';b.disabled=true}))}).catch(()=>box.textContent='Unable to load guide')</script>""" % token
    return web.Response(text=page, content_type="text/html")


async def handle_guide_slick(request: web.Request) -> web.Response:
    token = request.query.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required")
    safe_token = json.dumps(token)
    page = r'''<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Berrie TV | Guide</title><link rel="icon" href="/favicon.ico" sizes="any"><link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><link rel="apple-touch-icon" href="/brand/berrie-icon-180.png">
<style>
:root{color-scheme:dark;--bg:#06101e;--panel:#10243a;--line:#6fcdf344;--text:#edf8ff;--muted:#91b6ca;--cyan:#78e6ff;--blue:#249be4;--green:#b6f36d;--red:#ff9b8e}*{box-sizing:border-box}body{margin:0;min-height:100vh;background:radial-gradient(circle at 75% -10%,#1d6688,#0b1e34 42%,var(--bg) 80%);color:var(--text);font:15px/1.45 system-ui,-apple-system,"Segoe UI",sans-serif}.wrap{max-width:1440px;margin:auto;padding:24px}.top{display:flex;gap:20px;align-items:end;justify-content:space-between;margin-bottom:20px}.eyebrow{color:var(--green);font-size:11px;letter-spacing:.18em;text-transform:uppercase}.top h1{font-size:32px;font-weight:300;letter-spacing:.04em;margin:4px 0}.muted{color:var(--muted)}.tools{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:16px}.tools input,.tools select,.tools button{border:1px solid var(--line);border-radius:8px;background:#07192a;color:var(--text);padding:10px 12px;font:inherit}.tools input{min-width:240px;flex:1}.tools button{cursor:pointer}.tools button.active,.tools button:hover{background:var(--blue);border-color:#8ee9ff}.days{display:flex;gap:8px;overflow:auto;padding-bottom:8px}.days button{min-width:110px}.notice{min-height:24px;color:var(--muted);margin:4px 0 12px}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(310px,1fr));gap:12px}.channel{background:#0b1b2de6;border:1px solid var(--line);border-radius:12px;overflow:hidden;box-shadow:0 10px 30px #0004}.channel-head{display:flex;justify-content:space-between;align-items:center;padding:13px 15px;background:linear-gradient(100deg,#17476b,#102b45);border-bottom:1px solid var(--line)}.channel-name{font-weight:600;color:var(--cyan)}.program{position:relative;padding:13px 15px;border-bottom:1px solid #78cfff1c}.program:last-child{border:0}.program.current{background:#16472d77;border-left:3px solid var(--green);padding-left:12px}.time{font-size:12px;color:var(--muted)}.title{font-size:16px;font-weight:600;margin:3px 0}.desc{font-size:13px;color:#b9d3e1;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.progress{height:3px;background:#ffffff18;margin:8px 0}.progress i{display:block;height:100%;background:var(--green)}.record{margin-top:9px;border:1px solid #57b7eb88;border-radius:7px;padding:7px 10px;background:#0c3150;color:white;cursor:pointer}.record:hover{background:var(--blue)}.record:disabled{cursor:default;background:#254836;color:#c9f4bd;border-color:#75bd6c}.empty{padding:35px;text-align:center;background:#0b1b2d;border:1px dashed var(--line);border-radius:12px;color:var(--muted)}@media(max-width:650px){.wrap{padding:15px}.top{display:block}.top h1{font-size:27px}.tools input{min-width:100%}.grid{grid-template-columns:1fr}}
</style></head><body><main class="wrap"><header class="top"><div><div class="eyebrow">Berrie TV / private relay</div><h1>TV Guide</h1><div class="muted">The next 48 hours, with five minutes of recording padding.</div></div><a class="muted" href="/player?token=''' + html.escape(token, quote=True) + '''">Back to player</a></header>
<nav class="tools"><input id="search" placeholder="Search programmes or channels" autocomplete="off"><select id="channel"><option value="">All channels</option></select><button id="refresh">Refresh</button></nav><div class="days" id="days"></div><p class="notice" id="notice">Loading guide...</p><section class="grid" id="grid"></section></main>
<script>const token=''' + safe_token + r''',grid=document.getElementById('grid'),notice=document.getElementById('notice'),days=document.getElementById('days'),search=document.getElementById('search'),channel=document.getElementById('channel');let rows=[],selectedDay='all',scheduled=new Set();const esc=s=>String(s||'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c]);const key=p=>p.channel_id+':'+p.start+':'+p.title;const day=p=>new Date(p.start*1000).toLocaleDateString([], {year:'numeric',month:'2-digit',day:'2-digit'});const time=t=>new Date(t*1000).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'});function renderDays(){const keys=[...new Set(rows.map(day))];days.innerHTML='<button data-day="all">All</button>'+keys.map((k,i)=>'<button data-day="'+k+'">'+(i?' '+new Date(rows.find(p=>day(p)===k).start*1000).toLocaleDateString([], {weekday:'short',day:'numeric',month:'short'}):'Today')+'</button>').join('');days.querySelectorAll('button').forEach(b=>{b.className=b.dataset.day===selectedDay?'active':'';b.onclick=()=>{selectedDay=b.dataset.day;renderDays();render()}})}function render(){const q=search.value.trim().toLowerCase(),chosen=channel.value,now=Date.now()/1000,filtered=rows.filter(p=>(selectedDay==='all'||day(p)===selectedDay)&&(!chosen||String(p.channel_id)===chosen)&&(!q||(p.title+' '+p.channel+' '+p.description).toLowerCase().includes(q)));const groups=new Map();filtered.forEach(p=>{if(!groups.has(p.channel_id))groups.set(p.channel_id,{name:p.channel,items:[]});groups.get(p.channel_id).items.push(p)});grid.innerHTML='';if(!filtered.length){grid.innerHTML='<div class="empty">No programmes match this view.</div>';return}for(const [id,g] of groups){const card=document.createElement('article');card.className='channel';card.innerHTML='<header class="channel-head"><span class="channel-name">'+esc(g.name)+'</span><span class="muted">'+g.items.length+' programmes</span></header>'+g.items.map(p=>{const current=p.start<=now&&p.end>now,pct=current?Math.min(100,Math.max(0,(now-p.start)/(p.end-p.start)*100)):0,k=key(p),past=p.end<=now;return '<div class="program '+(current?'current':'')+'"><div class="time">'+time(p.start)+' - '+time(p.end)+'</div><div class="title">'+esc(p.title)+'</div>'+(current?'<div class="progress"><i style="width:'+pct+'%"></i></div>':'')+(p.description?'<div class="desc">'+esc(p.description)+'</div>':'')+'<button class="record" data-key="'+esc(k)+'" data-id="'+rows.indexOf(p)+'" '+(scheduled.has(k)||past?'disabled':'')+'>'+(scheduled.has(k)?'Scheduled':past?'Finished':'Record with padding')+'</button></div>'}).join('');grid.appendChild(card)}grid.querySelectorAll('.record:not(:disabled)').forEach(b=>b.onclick=()=>record(rows[Number(b.dataset.id)],b))}async function record(p,b){b.disabled=true;b.textContent='Scheduling...';try{const r=await fetch('/guide/record?token='+encodeURIComponent(token),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(p)}),x=await r.json();if(!r.ok)throw Error(x.error||'Unable to schedule');scheduled.add(b.dataset.key);b.textContent='Scheduled';notice.textContent='Recording scheduled successfully.'}catch(e){b.disabled=false;b.textContent='Record with padding';notice.textContent=e.message;notice.style.color='var(--red)'}}async function load(){notice.textContent='Refreshing guide...';try{const r=await fetch('/guide/data?token='+encodeURIComponent(token));const x=await r.json();if(!r.ok)throw Error(x.error||'Unable to load guide');rows=x.items||[];channel.innerHTML='<option value="">All channels</option>'+[...new Map(rows.map(p=>[p.channel_id,p.channel])).entries()].sort((a,b)=>a[1].localeCompare(b[1])).map(([id,n])=>'<option value="'+id+'">'+esc(n)+'</option>').join('');renderDays();render();notice.textContent=rows.length+' programmes available';notice.style.color='var(--muted)'}catch(e){grid.innerHTML='<div class="empty">Unable to load the guide. Please try again.</div>';notice.textContent=e.message;notice.style.color='var(--red)'}}search.oninput=render;channel.onchange=render;document.getElementById('refresh').onclick=load;load();setInterval(load,300000);setInterval(render,60000)</script></body></html>'''
    return web.Response(text=page, content_type="text/html")


async def handle_guide_calendar(request: web.Request) -> web.Response:
    token = request.query.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required")
    safe_token = json.dumps(token)
    page = r'''<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Berrie TV | Guide</title><link rel="icon" href="/favicon.ico" sizes="any"><link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><link rel="apple-touch-icon" href="/brand/berrie-icon-180.png">
<style>
:root{color-scheme:dark;--bg:#06101e;--panel:#10243a;--line:#6fcdf344;--text:#edf8ff;--muted:#91b6ca;--cyan:#78e6ff;--blue:#249be4;--green:#b6f36d;--red:#ff9b8e}*{box-sizing:border-box}body{margin:0;min-height:100vh;background:radial-gradient(circle at 75% -10%,#1d6688,#0b1e34 42%,var(--bg) 80%);color:var(--text);font:14px/1.4 system-ui,-apple-system,"Segoe UI",sans-serif}.wrap{max-width:1600px;margin:auto;padding:22px}.top{display:flex;justify-content:space-between;align-items:end;gap:20px;margin-bottom:18px}.eyebrow{color:var(--green);font-size:11px;letter-spacing:.18em;text-transform:uppercase}.top h1{font-size:31px;font-weight:300;margin:4px 0}.muted{color:var(--muted)}.tools{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:14px}.tools input,.tools button{border:1px solid var(--line);border-radius:8px;background:#07192a;color:var(--text);padding:10px 12px;font:inherit}.tools input{min-width:260px;flex:1}.tools button{cursor:pointer}.tools button:hover{background:var(--blue)}.notice{color:var(--muted);min-height:22px;margin:5px 0 12px}.calendar{display:grid;grid-template-columns:245px minmax(760px,1fr);gap:12px;align-items:start}.rail,.calendar-main{background:#0b1b2de8;border:1px solid var(--line);border-radius:12px;box-shadow:0 12px 36px #0004}.rail{overflow:hidden}.rail-title{padding:15px;background:linear-gradient(100deg,#17476b,#102b45);color:var(--cyan);font-weight:600}.channel-list{max-height:calc(100vh - 240px);overflow:auto;padding:7px}.channel{display:block;width:100%;text-align:left;border:1px solid transparent;border-radius:8px;background:transparent;color:var(--text);padding:10px;margin:3px 0;cursor:pointer}.channel:hover{background:#164365}.channel.active{background:linear-gradient(100deg,#14679e,#164466);border-color:#8ee9ff88}.channel small{display:block;color:var(--muted);margin-top:2px}.calendar-main{overflow:hidden}.day-heads{display:grid;grid-template-columns:repeat(3,minmax(250px,1fr));background:linear-gradient(100deg,#17476b,#102b45);border-bottom:1px solid var(--line)}.day-head{padding:13px 15px;border-right:1px solid var(--line);font-weight:600;color:var(--cyan)}.day-head small{display:block;color:var(--muted);font-weight:400}.days{display:grid;grid-template-columns:repeat(3,minmax(250px,1fr));overflow:auto}.day{position:relative;height:1728px;border-right:1px solid #6fcdf322;background:repeating-linear-gradient(to bottom,transparent 0,transparent 71px,#6fcdf31c 72px)}.hour{position:absolute;left:4px;right:0;border-top:1px solid #6fcdf333;color:#648aa0;font-size:10px;padding-left:3px;pointer-events:none}.program{position:absolute;left:30px;right:7px;min-height:22px;padding:5px 8px;line-height:1.25;border:1px solid #71d6ff66;border-radius:7px;background:linear-gradient(135deg,#145785ee,#12385be8);overflow:hidden;box-shadow:0 3px 10px #0005}
.program.compact{display:flex;align-items:center;gap:6px;padding:2px 6px;min-height:20px}
.program.compact .program-title{flex:1;min-width:0;font-size:13px}
.program.compact .program-time{flex:none;font-size:10px;white-space:nowrap}
.program.compact .record{flex:none;margin:0;padding:1px 6px;font-size:10px;line-height:1.4}.program.current{border-color:var(--green);background:linear-gradient(135deg,#176443ee,#174b3be8)}.program-title{font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.program-time{font-size:11px;color:#b8d4e0}.record{margin-top:5px;border:1px solid #8de5ff77;border-radius:5px;padding:4px 7px;background:#0a2942;color:white;cursor:pointer;font-size:11px}.record:hover{background:var(--blue)}.record:disabled{background:#254836;color:#c9f4bd;border-color:#75bd6c;cursor:default}.empty{padding:45px;text-align:center;color:var(--muted)}@media(max-width:850px){.wrap{padding:14px}.top{display:block}.calendar{grid-template-columns:1fr}.rail{order:0}.channel-list{display:flex;overflow:auto;max-height:none;gap:5px}.channel{min-width:180px}.calendar-main{overflow-x:auto}.day-heads,.days{min-width:810px}.tools input{min-width:100%}}
</style></head><body><main class="wrap"><header class="top"><div><div class="eyebrow">Berrie TV / private relay</div><h1>TV Guide</h1><div class="muted">Select a channel, then browse three days like a calendar. Block height follows programme duration.</div></div><a class="muted" href="/player?token=''' + html.escape(token, quote=True) + '''">Back to player</a></header>
<nav class="tools"><input id="search" placeholder="Filter channels or programmes" autocomplete="off"><button id="refresh">Refresh</button></nav><p class="notice" id="notice">Loading guide...</p><section class="calendar"><aside class="rail"><div class="rail-title">Channels</div><div class="channel-list" id="channels"></div></aside><section class="calendar-main"><div class="day-heads" id="heads"></div><div class="days" id="days"></div></section></section></main>
<script>const token=''' + safe_token + r''',channels=document.getElementById('channels'),heads=document.getElementById('heads'),days=document.getElementById('days'),search=document.getElementById('search'),notice=document.getElementById('notice');let rows=[],selected=null,scheduled=new Set();const esc=s=>String(s||'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));const fmt=t=>new Date(t*1000).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'});const startOfDay=d=>{const x=new Date(d);x.setHours(0,0,0,0);return x};const key=p=>p.channel_id+':'+p.start+':'+p.title;function channelRows(){const q=search.value.trim().toLowerCase();return [...new Map(rows.filter(p=>!q||(p.channel+' '+p.title+' '+p.description).toLowerCase().includes(q)).map(p=>[p.channel_id,p.channel])).entries()].sort((a,b)=>a[1].localeCompare(b[1]))}function renderRail(){const list=channelRows();if(!selected||!list.some(x=>x[0]===selected))selected=list[0]?.[0]||null;channels.innerHTML=list.map(([id,name])=>'<button class="channel '+(id===selected?'active':'')+'" data-id="'+id+'">'+esc(name)+'<small>'+rows.filter(p=>p.channel_id===id).length+' programmes</small></button>').join('')||'<div class="empty">No channels found.</div>';channels.querySelectorAll('button').forEach(b=>b.onclick=()=>{selected=Number(b.dataset.id);renderRail();renderCalendar()})}function renderCalendar(){const now=Date.now()/1000,base=startOfDay(new Date()),dayAt=i=>new Date(base.getFullYear(),base.getMonth(),base.getDate()+i),dates=[0,1,2].map(dayAt);heads.innerHTML=dates.map(d=>'<div class="day-head">'+d.toLocaleDateString([], {weekday:'long',day:'numeric',month:'short'})+'<small>'+d.toLocaleDateString([], {year:'numeric'})+'</small></div>').join('');days.innerHTML=dates.map((d,index)=>{const dayStart=d.getTime()/1000,dayEnd=new Date(d.getFullYear(),d.getMonth(),d.getDate()+1).getTime()/1000,span=dayEnd-dayStart,items=rows.filter(p=>p.channel_id===selected&&p.end>dayStart&&p.start<dayEnd);let html='';for(let h=1;h<24;h++)html+='<span class="hour" style="top:'+(h*3600/span*100)+'%">'+String(h).padStart(2,'0')+':00</span>';for(const p of items){const start=Math.max(p.start,dayStart),end=Math.min(p.end,dayEnd),top=(start-dayStart)/86400*100,height=Math.max(2.6,(end-start)/86400*100),mins=(end-start)/60,current=p.start<=now&&p.end>now,k=key(p),past=p.end<=now;html+='<article class=\"program '+(mins<=40?'compact ':'')+(current?'current':'')+'\" style=\"top:'+top+'%;height:'+height+'%\" title="'+esc(p.title)+'"><div class="program-time">'+fmt(p.start)+' - '+fmt(p.end)+'</div><div class="program-title">'+esc(p.title)+'</div><button class="record" data-key="'+esc(k)+'" data-id="'+rows.indexOf(p)+'" '+(scheduled.has(k)||past?'disabled':'')+'>'+(scheduled.has(k)?'Scheduled':past?'Finished':'Record')+'</button></article>'}return '<div class="day">'+html+'</div>'}).join('');days.querySelectorAll('.record:not(:disabled)').forEach(b=>b.onclick=()=>record(rows[Number(b.dataset.id)],b));if(!selected)days.innerHTML='<div class="empty">Select a channel to view its schedule.</div>'}async function record(p,b){b.disabled=true;b.textContent='Scheduling...';try{const r=await fetch('/guide/record?token='+encodeURIComponent(token),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(p)}),x=await r.json();if(!r.ok)throw Error(x.error||'Unable to schedule');scheduled.add(b.dataset.key);b.textContent='Scheduled';notice.textContent='Recording scheduled successfully.'}catch(e){b.disabled=false;b.textContent='Record';notice.textContent=e.message;notice.style.color='var(--red)'}}async function load(){notice.textContent='Refreshing guide...';try{const r=await fetch('/guide/data?token='+encodeURIComponent(token));const x=await r.json();if(!r.ok)throw Error(x.error||'Unable to load guide');rows=x.items||[];renderRail();renderCalendar();notice.textContent=rows.length+' programmes across '+channelRows().length+' channels';notice.style.color='var(--muted)'}catch(e){notice.textContent=e.message;notice.style.color='var(--red)';channels.innerHTML='<div class="empty">Unable to load guide.</div>'}}search.oninput=()=>{renderRail();renderCalendar()};document.getElementById('refresh').onclick=load;load();setInterval(load,300000);setInterval(renderCalendar,60000)</script></body></html>'''
    return web.Response(text=page, content_type="text/html")


async def handle_guide_calendar5(request: web.Request) -> web.Response:
    if request.query.get("view") == "all":
        return await handle_guide_all(request)
    response = await handle_guide_calendar(request)
    if response.status != 200:
        return response
    page = response.text
    page = page.replace(
        "</style>",
        ".view-toggle{display:inline-block;color:#b7f36b;border:1px solid #75cfff66;border-radius:8px;padding:8px 11px;text-decoration:none}.view-toggle:hover{background:#218bd0}</style>",
        1,
    )
    page = page.replace(
        "</nav><p class=\"notice\"",
        "<a class=\"view-toggle\" href=\"/guide?token=" + html.escape(request.query.get("token", ""), quote=True) + "&view=all\">All channels</a></nav><p class=\"notice\"",
        1,
    )
    page = page.replace("repeat(3,minmax(250px,1fr))", "repeat(5,minmax(250px,1fr))")
    page = page.replace("dates=[0,1,2].map", "dates=[0,1,2,3,4].map")
    page = page.replace("browse three days like a calendar", "browse five days like a calendar")
    page = page.replace("grid-template-columns:repeat(5,minmax(250px,1fr));", "grid-template-columns:repeat(5,minmax(250px,1fr));min-width:1250px;")
    page = page.replace(
        "<script>const token=",
        "<script>const token=",
        1,
    )
    page = page.replace(
        "document.getElementById('refresh').onclick=load;load();",
        "days.addEventListener('scroll',()=>{heads.style.transform='translateX(-'+days.scrollLeft+'px)'});document.getElementById('refresh').onclick=load;load();",
        1,
    )
    page = page.replace("b.textContent=x.error||'Recording scheduled'", "b.textContent=x.message||x.error||'Recording scheduled'")
    page = page.replace(
        "if(!r.ok)throw Error(x.error||'Unable to schedule');",
        "if(!r.ok){if(x.can_split&&confirm(x.message+' Split into parts?')){const y=await fetch('/guide/record?token='+encodeURIComponent(token),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({...p,split:true})});const z=await y.json();if(!y.ok)throw Error(z.message||z.error||'Unable to split recording');scheduled.add(b.dataset.key);b.textContent='Scheduled in parts';notice.textContent=z.message||'Recording scheduled in parts.';return}throw Error(x.message||x.error||'Unable to schedule');}"
    )
    return web.Response(text=page, content_type="text/html")


async def handle_guide_all(request: web.Request) -> web.Response:
    response = await handle_guide_slick(request)
    if response.status != 200:
        return response
    page = response.text.replace(
        "</header>",
        "<a class=\"view-toggle\" href=\"/guide?token=" + html.escape(request.query.get("token", ""), quote=True) + "\">Calendar view</a></header>",
        1,
    )
    page = page.replace(
        "</style>",
        ".view-toggle{display:inline-block;color:#b7f36b;border:1px solid #75cfff66;border-radius:8px;padding:8px 11px;text-decoration:none}.view-toggle:hover{background:#218bd0}</style>",
        1,
    )
    return web.Response(text=page, content_type="text/html")


async def handle_guide_record(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    try:
        data = await request.json()
        channel_id = int(data["channel_id"])
        raw_start = float(data["start"])
        raw_end = float(data["end"])
        start = raw_start - 300
        end = raw_end + 300
        channel = await request.app["channels"].get(channel_id)
        allowed = viewer.get("allowed_channel_ids") or []
        if not channel or not channel.get("enabled") or (allowed and channel_id not in allowed) or end <= start:
            raise ValueError
        if start < time.time() - 60:
            raise ValueError
        matches = await request.app["epg"].programs(channel_id, raw_start - 2, raw_end + 2)
        if not any(abs(p["start_at"] - float(data["start"])) < 2 and
                   p["title"] == str(data.get("title") or "") for p in matches):
            return web.json_response({"error": "programme-no-longer-available"}, status=409)
        from .conflicts import check as check_conflict
        clash = await asyncio.to_thread(check_conflict, request.app["recordings"].path, channel_id, start, end)
        if clash and clash.blocking:
            return web.json_response({"error": "recording-overlaps-existing", "message": clash.message}, status=409)
        if end - start > 4 * 3600:
            if not data.get("split"):
                return web.json_response({"error": "recording-too-long", "message": "This recording exceeds the 4-hour limit.", "can_split": True}, status=422)
            parts = []
            cursor = raw_start
            while cursor < raw_end:
                part_end = min(cursor + 4 * 3600 - 600, raw_end)
                part_start = cursor - 300 if cursor == raw_start else cursor
                part_stop = part_end + 300 if part_end == raw_end else part_end
                row = await request.app["recordings"].create(viewer["id"], channel_id,
                    f"{data.get('title') or 'Recording'} (part {len(parts) + 1})", part_start, part_stop, "Europe/Amsterdam")
                parts.append(row["id"])
                cursor = part_end
            return web.json_response({"parts": parts, "message": f"Scheduled {len(parts)} recording parts."}, status=201)
        row = await request.app["recordings"].create(viewer["id"], channel_id,
            str(data.get("title") or "")[:200], start, end, "Europe/Amsterdam")
        return web.json_response({"id": row["id"], "start": start, "end": end,
                                  "message": "Recording scheduled." + (f" {clash.message}" if clash else "")},
                                 status=201)
    except (KeyError, TypeError, ValueError):
        return web.json_response({"error": "invalid-program"}, status=422)


async def handle_player(request: web.Request) -> web.Response:
    """Serve the browser player without exposing provider URLs."""
    token = request.query.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token) if token else None
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required",
                            content_type="text/plain")
    page_html = r'''<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Berrie TV | Live Lounge</title><link rel="icon" href="/favicon.ico" sizes="any"><link rel="icon" type="image/svg+xml" href="/brand/berrie-icon.svg"><link rel="apple-touch-icon" href="/brand/berrie-icon-180.png">
<style>
:root{color-scheme:dark;--ink:#07111f;--panel:#101d31e8;--blue:#2e9cff;--cyan:#7de7ff;--green:#b7f36b;--line:#75cfff38}
*{box-sizing:border-box}body{margin:0;min-height:100vh;color:#eaf7ff;font:15px/1.4 "Segoe UI",Arial,sans-serif;background:radial-gradient(circle at 70% -10%,#1b668d,#0a1c34 42%,#020711 100%);overflow-x:hidden}
body:before{content:"";position:fixed;inset:0;pointer-events:none;opacity:.08;background:repeating-linear-gradient(0deg,transparent 0 3px,#fff 4px)}
.shell{position:relative;max-width:1500px;margin:auto;padding:24px}.brand{display:flex;align-items:center;justify-content:space-between;margin-bottom:22px}.brand h1{margin:0;font-size:28px;font-weight:300;letter-spacing:.08em;text-shadow:0 0 24px #4ecbff}.brand small{color:#9cc9e5;letter-spacing:.14em;text-transform:uppercase}.layout{display:grid;grid-template-columns:330px minmax(0,1fr);gap:18px;align-items:start}.rail,.stage{border:1px solid var(--line);background:linear-gradient(145deg,#173758d9,#071426ee);box-shadow:0 18px 60px #0008;border-radius:12px}.rail{padding:16px;max-height:calc(100vh - 116px);overflow:auto}.rail-head{display:flex;justify-content:space-between;align-items:center;margin-bottom:12px}.rail h2{font-weight:300;margin:0;color:var(--cyan)}.count{color:var(--green);font-size:12px}.search{width:100%;padding:11px 12px;color:white;background:#020a16aa;border:1px solid var(--line);border-radius:7px;outline:0;margin-bottom:12px}.search:focus{border-color:var(--blue);box-shadow:0 0 15px #2e9cff55}.channel{display:block;width:100%;border:1px solid transparent;border-radius:8px;padding:11px 12px;margin:5px 0;text-align:left;background:#0b2239aa;color:#dff4ff;cursor:pointer}.channel:hover,.channel.active{border-color:#63caff99;background:linear-gradient(100deg,#106ab2,#16446c);box-shadow:0 0 18px #148ce044}.channel strong{display:block;font-size:14px;font-weight:500}.channel span{display:block;color:#93bad5;font-size:12px;margin-top:2px}.stage{padding:14px}.screen{position:relative;background:#000;border-radius:9px;overflow:hidden;aspect-ratio:16/9;box-shadow:0 0 0 1px #83dfff22,0 16px 45px #000b}.screen video{width:100%;height:100%;display:block}.welcome{position:absolute;inset:0;display:grid;place-content:center;text-align:center;background:radial-gradient(circle,#16466b,#030912 70%);color:#bfeaff}.welcome b{font-size:24px;font-weight:300}.welcome p{color:#8fb8d3}.controls{display:flex;align-items:center;gap:10px;padding:14px 4px 3px}.now{flex:1;min-width:0}.now b{display:block;font-size:18px;font-weight:400;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.now span{color:#90b7d1;font-size:12px}.action{border:1px solid #68cfff77;background:linear-gradient(#176da0,#0a355e);color:#fff;border-radius:7px;padding:9px 13px;cursor:pointer}.action:hover{filter:brightness(1.3)}.hint{color:#789bb6;font-size:12px;margin:10px 4px 0}@media(max-width:800px){.shell{padding:14px}.layout{grid-template-columns:1fr}.rail{order:2;max-height:43vh}.stage{order:1}.brand h1{font-size:21px}}
</style><style>
 .groups{display:block;padding:2px 0 10px}.groups details{margin:6px 0;border:1px solid var(--line);border-radius:8px;background:#06182aaa}.groups summary{padding:9px 11px;color:var(--cyan);cursor:pointer;list-style-position:inside}.groups details>div{padding:0 6px 5px}.group{white-space:nowrap;border:0;border-radius:20px;padding:6px 10px;background:#09223a;color:#9fc7df;cursor:pointer}.group.active,.group:hover{background:#218bd0;color:white}.channel-row{display:flex;align-items:center;gap:4px}.channel{display:flex;align-items:center;gap:10px;flex:1}.favorite{border:0;background:transparent;color:#7fa1b8;font-size:20px;padding:5px;cursor:pointer}.favorite.on{color:#ffd35a}.thumb{width:28px;height:28px;border-radius:50%;display:grid;place-items:center;background:linear-gradient(135deg,#37b6e8,#164c86);color:#dff8ff;font-size:11px;font-weight:600;flex:none}.channel strong{flex:1}.stage:before{content:"LIVE RELAY";display:block;color:#b7f36b;font-size:11px;letter-spacing:.18em;margin:2px 4px 10px}.screen:after{content:"TVProxy";position:absolute;right:12px;top:10px;color:#ffffff99;font-size:11px;letter-spacing:.12em}.screen{isolation:isolate}.screen video{position:relative;z-index:0}.welcome{z-index:1}
</style></head><body><main class="shell"><header class="brand"><div><h1>Berrie TV</h1><small>Live Lounge</small></div><small>Private relay</small></header>
<section class="layout"><aside class="rail"><div class="rail-head"><h2>Channels</h2><span class="count" id="count"></span></div><input class="search" id="search" placeholder="Find a channel..." autocomplete="off"><div class="groups" id="groups"></div><div id="channels"></div></aside>
 <section class="stage"><div class="screen"><video id="video" controls playsinline></video><div class="welcome" id="welcome"><div><b>Choose a channel</b><p>Every stream is delivered through TVProxy.</p></div></div></div><div class="controls"><div class="now"><b id="now">Ready to watch</b><span id="meta">Select a channel from the lounge</span></div><button class="action" id="fullscreen" type="button">Fullscreen</button><button class="action" id="sync-favorites" type="button">Sync local favorites</button><a class="action" href="/guide?token=''' + html.escape(token, quote=True) + '''">TV Guide</a></div><p class="hint">Tip: press F for fullscreen. Your player never connects directly to the provider.</p></section></section></main>
<script src="https://cdn.jsdelivr.net/npm/hls.js@1.5.17/dist/hls.min.js"></script><script src="https://cdn.jsdelivr.net/npm/mpegts.js@1.8.0/dist/mpegts.min.js"></script>
<script>
  const video=document.getElementById('video'), list=document.getElementById('channels'), welcome=document.getElementById('welcome');let hls=null,ts=null,items=[],activeGroup='All';const viewerToken=new URLSearchParams(location.search).get('token')||'',favKey='tvproxy-favorites-'+viewerToken;let favorites=new Set();function favoriteSlug(item){let marker='/live/',start=item.url.indexOf(marker);if(start<0)return item.url;start+=marker.length;let end=item.url.indexOf('.',start);if(end<0)end=item.url.indexOf('?',start);if(end<0)end=item.url.length;return decodeURIComponent(item.url.slice(start,end))}
function stop(){if(hls){hls.destroy();hls=null}if(ts){ts.destroy();ts=null}video.removeAttribute('src');video.load()}
function play(item,button){stop();document.querySelectorAll('.channel').forEach(x=>x.classList.remove('active'));button.classList.add('active');welcome.style.display='none';document.getElementById('now').textContent=item.name;document.getElementById('meta').textContent=item.group||'TVProxy';
 if(window.mpegts&&mpegts.isSupported()){playTs(item,()=>playHls(item))}
 else {playHls(item)} }
 function playHls(item){if(window.Hls&&Hls.isSupported()){hls=new Hls({enableWorker:true});hls.loadSource(item.url);hls.attachMedia(video);hls.on(Hls.Events.MANIFEST_PARSED,()=>video.play().catch(()=>{}));hls.on(Hls.Events.ERROR,(e,d)=>{if(d.fatal)showError('HLS playback failed')})}
 else if(video.canPlayType('application/vnd.apple.mpegurl')){video.src=item.url;video.play().catch(()=>showError('Playback was blocked by the browser'))}
 else {showError('This browser cannot play this stream')} }
 function playTs(item,onfail){if(!window.mpegts||!mpegts.isSupported()){onfail();return}ts=mpegts.createPlayer({type:'mpegts',url:item.url,isLive:true});ts.attachMediaElement(video);ts.on(mpegts.Events.ERROR,()=>{if(ts){ts.destroy();ts=null}onfail()});ts.load();ts.play().catch(()=>{})}
 function showError(message){document.getElementById('meta').textContent=message;welcome.style.display='grid';welcome.querySelector('b').textContent='Playback unavailable';welcome.querySelector('p').textContent='The stream could not be played in this browser.'}
 function renderGroups(){let groups=['Favorites',...new Set(items.map(x=>x.group||'TVProxy'))].filter((g,i,a)=>a.indexOf(g)===i).sort((a,b)=>a==='Favorites'?-1:b==='Favorites'?1:a.localeCompare(b));document.getElementById('groups').innerHTML='';groups.forEach(g=>{let d=document.createElement('details');let s=document.createElement('summary');s.textContent=g;d.appendChild(s);let target=document.createElement('div');target.dataset.group=g;d.appendChild(target);document.getElementById('groups').appendChild(d)})}
  function render(){let q=document.getElementById('search').value.toLowerCase();document.querySelectorAll('#groups details').forEach(d=>d.querySelector('div').innerHTML='');items.filter(x=>x.name.toLowerCase().includes(q)||(x.group||'').toLowerCase().includes(q)).forEach(item=>{let groups=[item.group||'TVProxy'];if(favorites.has(favoriteSlug(item)))groups.unshift('Favorites');groups.forEach(g=>{let target=Array.from(document.querySelectorAll('#groups details div')).find(x=>x.dataset.group===g);if(!target)return;let row=document.createElement('div');row.className='channel-row';let b=document.createElement('button');b.className='channel';b.innerHTML='<span class="thumb"></span><strong></strong><span></span>';b.querySelector('.thumb').textContent=item.name.slice(0,1).toUpperCase();b.querySelector('strong').textContent=item.name;b.querySelectorAll('span')[1].textContent=item.group||'TVProxy';b.onclick=()=>play(item,b);let star=document.createElement('button');star.className='favorite'+(favorites.has(favoriteSlug(item))?' on':'');star.textContent=favorites.has(favoriteSlug(item))?'★':'☆';star.title='Add or remove favorite';star.onclick=()=>{let slug=favoriteSlug(item);if(favorites.has(slug))favorites.delete(slug);else favorites.add(slug);try{localStorage.setItem(favKey,JSON.stringify([...favorites]))}catch(e){}fetch('/favorites?token='+encodeURIComponent(viewerToken),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({slugs:[...favorites]})});render()};row.append(b,star);target.appendChild(row)})});if(q)document.querySelectorAll('#groups details').forEach(d=>{if(d.querySelector('.channel'))d.open=true})}
 function attr(text,name){let marker=name+'="',start=text.indexOf(marker);if(start<0)return'';start+=marker.length;let end=text.indexOf('"',start);return end<0?'':text.slice(start,end)}
 function parse(text){let lines=text.split(String.fromCharCode(10)),out=[],pending=null;for(let line of lines){line=line.trim();if(line.indexOf('#EXTINF')===0){let p=line.indexOf(','),attrs=line.slice(0,p),name=line.slice(p+1)||'Channel';pending={name:name,group:attr(attrs,'group-title')||'TVProxy',logo:attr(attrs,'tvg-logo')}}else if(line&&line.charAt(0)!=='#'&&pending){pending.url=line;out.push(pending);pending=null}}return out}
   const playlistKey='tvproxy-playlist-'+viewerToken;try{let cached=localStorage.getItem(playlistKey);if(cached){items=parse(cached);document.getElementById('count').textContent=items.length+' available';renderGroups();render()}}catch(e){}fetch('/playlist.m3u?token='+encodeURIComponent(viewerToken)).then(r=>{if(!r.ok)throw Error('playlist '+r.status);return r.text()}).then(t=>{try{localStorage.setItem(playlistKey,t)}catch(e){}items=parse(t);document.getElementById('count').textContent=items.length+' available';renderGroups();render();return fetch('/favorites?token='+encodeURIComponent(viewerToken)).then(r=>r.json())}).then(data=>{favorites=new Set(data.slugs||[]);let old=[];try{old=JSON.parse(localStorage.getItem(favKey)||'[]')}catch(e){}if(old.length){favorites=new Set([...favorites,...old.map(u=>favoriteSlug({url:u}))]);fetch('/favorites?token='+encodeURIComponent(viewerToken),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({slugs:[...favorites]})})}render()}).catch(()=>{if(!items.length)list.textContent='Unable to load playlist'});document.getElementById('sync-favorites').onclick=()=>{let old=[];try{old=JSON.parse(localStorage.getItem(favKey)||'[]')}catch(e){}let slugs=[...new Set([...favorites,...old.map(u=>favoriteSlug({url:u}))])];fetch('/favorites?token='+encodeURIComponent(viewerToken),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({slugs})}).then(r=>r.json()).then(data=>{favorites=new Set(data.slugs||[]);render();document.getElementById('sync-favorites').textContent='Favorites synced';setTimeout(()=>document.getElementById('sync-favorites').textContent='Sync local favorites',1800)});};
document.getElementById('search').oninput=render;document.getElementById('fullscreen').onclick=()=>{let s=document.querySelector('.screen');(document.fullscreenElement?document.exitFullscreen():s.requestFullscreen())};document.onkeydown=e=>{if(e.key.toLowerCase()==='f'&&!['INPUT','TEXTAREA'].includes(document.activeElement.tagName))document.getElementById('fullscreen').click()};
</script></body></html>'''
    return web.Response(text=page_html, content_type="text/html")


async def _record_page_classic(request: web.Request) -> web.Response:
    token = request.query.get("token", "") or request.match_info.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required.")
    zone_name = "Europe/Amsterdam"
    next_hour = (datetime.now(ZoneInfo(zone_name)).replace(minute=0, second=0, microsecond=0) + timedelta(hours=1))
    message = request.query.get("message", "")
    page_html = f"""<!doctype html><html lang="en"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Plan recording</title>
<style>body{{margin:0;padding:1rem;background:#071426;color:#eaf7ff;font:16px system-ui}}main{{max-width:520px;margin:auto}}section{{padding:1rem;background:#102943;border:1px solid #4385ad;border-radius:12px}}label{{display:block;margin:.8rem 0 .3rem}}input,select,button{{width:100%;padding:.75rem;border-radius:7px;border:1px solid #5798bd;background:#06182b;color:inherit;font:inherit}}button{{margin-top:1rem;background:#168bd0;cursor:pointer}}.msg{{padding:.7rem;background:#3d8a3d66;border-radius:7px}}</style>
<main><h1>Plan recording</h1><p>Viewer: {html.escape(str(viewer.get("name", "Viewer")))}</p><section>{f'<p class="msg">{html.escape(message)}</p>' if message else ''}<form method="post" action="/record"><input type="hidden" name="token" value="{html.escape(token, quote=True)}">
<label>Channel</label><select id="channel" name="channel_id" required><option>Loading channels...</option></select>
<label>Title (optional)</label><input name="title" placeholder="Recording title">
<label>Start</label><input name="start_at" type="datetime-local" value="{next_hour.strftime('%Y-%m-%dT%H:%M')}" required>
<label>End</label><input name="end_at" type="datetime-local" value="{(next_hour + timedelta(hours=1)).strftime('%Y-%m-%dT%H:%M')}" required>
<label>Timezone</label><input name="timezone" value="{zone_name}" required><button type="submit">Schedule recording</button></form></section><section><h2>Available recordings</h2><div id="recordings">Loading recordings...</div></section></main><script src="https://cdn.jsdelivr.net/npm/mpegts.js@1.8.0/dist/mpegts.min.js"></script>
<script>const token={token!r},channel=document.getElementById('channel');document.querySelector('[name=timezone]').value=Intl.DateTimeFormat().resolvedOptions().timeZone||'UTC';const now=new Date();now.setMinutes(0,0,0);now.setHours(now.getHours()+1);const pad=n=>String(n).padStart(2,'0'),fmt=d=>d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+'T'+pad(d.getHours())+':'+pad(d.getMinutes());document.querySelector('[name=start_at]').value=fmt(now);now.setHours(now.getHours()+1);document.querySelector('[name=end_at]').value=fmt(now);fetch('/favorites?token='+encodeURIComponent(token)).then(r=>r.json()).then(account=>fetch('/record/channels?token='+encodeURIComponent(token)).then(r=>r.json()).then(rows=>{{const fav=new Set(account.slugs||[]),filtered=rows.filter(c=>fav.has(c.slug));channel.innerHTML=filtered.map(c=>'<option value="'+c.id+'">'+c.name.replace(/&/g,'&amp;').replace(/</g,'&lt;')+'</option>').join('')||'<option value="">No favorites saved</option>'}}));fetch('/recordings?token='+encodeURIComponent(token)).then(r=>r.json()).then(rows=>{{const box=document.getElementById('recordings');box.innerHTML=rows.map(r=>'<div><strong>'+r.title.replace(/</g,'&lt;')+'</strong><br><video id="recording-'+r.id+'" controls preload="metadata" style="width:100%"></video><a href="/recording/'+r.id+'.ts?token='+encodeURIComponent(token)+'" download>Download</a></div>').join('')||'<p>No completed recordings yet.</p>';rows.forEach(r=>{{const p=mpegts.createPlayer({{type:'mpegts',url:'/recording/'+r.id+'.ts?token='+encodeURIComponent(token),isLive:false}});p.attachMediaElement(document.getElementById('recording-'+r.id));p.load()}})}}).catch(()=>document.getElementById('recordings').textContent='Unable to load recordings')</script>"""
    page_html = page_html.replace("<h2>Available recordings</h2>", "<h2>Available recordings</h2><p><label><input type='checkbox' id='select-all-recordings'> Select all</label> <button type='button' id='delete-selected-recordings'>Delete selected/all</button></p>", 1)
    page_html = page_html.replace("</body>", "<script>const recordingBox=document.getElementById('recordings'),selectAll=document.getElementById('select-all-recordings'),deleteSelected=document.getElementById('delete-selected-recordings');const addRecordingSelectors=()=>recordingBox.querySelectorAll(':scope > div').forEach(card=>{if(card.querySelector('.recording-select'))return;const video=card.querySelector('video');if(!video)return;const id=video.id.replace('recording-','');const label=document.createElement('label');label.innerHTML='<input type=checkbox class=recording-select value='+id+'> Select';card.prepend(label,document.createElement('br'))});new MutationObserver(addRecordingSelectors).observe(recordingBox,{childList:true});selectAll.onchange=()=>recordingBox.querySelectorAll('.recording-select').forEach(x=>x.checked=selectAll.checked);deleteSelected.onclick=()=>{const ids=[...recordingBox.querySelectorAll('.recording-select:checked')].map(x=>Number(x.value));if(!confirm(ids.length?'Delete selected recordings?':'Delete all recordings?'))return;fetch('/recordings/delete-all?token='+encodeURIComponent(token),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({ids})}).then(r=>r.json()).then(()=>location.reload())};addRecordingSelectors();</script></body>", 1)
    return web.Response(text=page_html, content_type="text/html")


async def _record_page_soft(request: web.Request) -> web.Response:
    token = request.query.get("token", "") or request.match_info.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="A valid viewer token is required.")
    message = request.query.get("message", "")
    initial_tab = request.query.get("tab") or "plan"
    if initial_tab not in ("plan", "library", "schedule"):
        initial_tab = "plan"
    page_html = f"""<!doctype html><html lang="en"><meta name="viewport" content="width=device-width,initial-scale=1"><title>My Recordings · {html.escape(str(viewer.get("name", "Viewer")))}</title>
<style>
*{{box-sizing:border-box}}
:root{{color-scheme:light;--rose:#d99bb0;--rose-soft:#f7dbe4;--rose-deep:#b25e7c;--cream:#fff7f3;--cream-soft:#fbeee7;--sage:#9bbf9b;--sage-soft:#dceadc;--ink:#4a3340;--ink-soft:#7a5e6e;--line:#f1d4dd;--line-strong:#e9b8c8}}
html,body{{margin:0;padding:0;background:linear-gradient(180deg,#fff7f3 0%,#fbeee7 60%,#f7dbe4 100%);color:var(--ink);font:16px/1.45 'Quicksand','Segoe UI',system-ui,sans-serif;min-height:100vh}}
body::before{{content:"";position:fixed;inset:0;pointer-events:none;opacity:.35;background:radial-gradient(circle at 20% 10%,#f9d6e0 0,transparent 45%),radial-gradient(circle at 80% 90%,#e6d8ee 0,transparent 55%)}}
main{{max-width:560px;margin:0 auto;padding:1.25rem 1rem 4rem;position:relative}}
header.hero{{padding:.6rem .2rem 1.2rem}}
header.hero .greet{{font-size:.8rem;letter-spacing:.18em;text-transform:uppercase;color:var(--rose-deep);opacity:.8}}
header.hero h1{{margin:.2rem 0 .2rem;font-weight:400;font-size:1.9rem;letter-spacing:.01em;color:var(--ink)}}
header.hero .sub{{color:var(--ink-soft);font-size:.95rem}}
.nav-tabs{{display:flex;gap:.4rem;padding:.4rem;border-radius:999px;background:#fff;border:1px solid var(--line);box-shadow:0 6px 18px #d99bb033;margin:1rem 0 1.2rem}}
.nav-tabs button{{flex:1;padding:.7rem 1rem;border:0;border-radius:999px;background:transparent;color:var(--ink-soft);font:600 .95rem 'Quicksand',sans-serif;cursor:pointer;transition:all .25s ease}}
.nav-tabs button.active{{background:linear-gradient(135deg,#f3bccf,#d99bb0);color:#fff;box-shadow:0 6px 14px #d99bb066}}
.nav-tabs button:not(.active):hover{{color:var(--ink)}}
.panel{{display:none;animation:fade .35s ease}}
.panel.active{{display:block}}
@keyframes fade{{from{{opacity:0;transform:translateY(6px)}}to{{opacity:1;transform:none}}}}
.card{{background:#ffffffd9;backdrop-filter:blur(6px);border:1px solid var(--line);border-radius:24px;padding:1.4rem 1.2rem;box-shadow:0 10px 30px #d99bb022,0 2px 6px #c98a9d22;margin-bottom:1rem}}
.card h2{{margin:0 0 1rem;font-weight:500;font-size:1.1rem;color:var(--rose-deep);display:flex;align-items:center;gap:.5rem}}
.card h2::before{{content:"✿";color:var(--rose);font-size:1.1rem}}
label{{display:block;margin:.9rem 0 .35rem;font-size:.85rem;font-weight:600;color:var(--ink-soft);letter-spacing:.04em;text-transform:uppercase}}
input,select{{width:100%;max-width:100%;padding:.85rem 1rem;border-radius:14px;border:1.5px solid var(--line);background:#fffafc;color:var(--ink);font:500 .95rem inherit;min-width:0;transition:border-color .2s,box-shadow .2s}}
input:focus,select:focus{{outline:0;border-color:var(--rose);box-shadow:0 0 0 4px #f3bccf55}}
input[readonly]{{background:#faf0f3;color:var(--ink-soft)}}
button.primary{{display:block;width:100%;padding:.95rem;margin-top:1.4rem;border:0;border-radius:999px;background:linear-gradient(135deg,#f3bccf,#d99bb0);color:#fff;font:600 1rem 'Quicksand',sans-serif;letter-spacing:.04em;cursor:pointer;box-shadow:0 8px 18px #d99bb066;transition:transform .15s,box-shadow .2s}}
button.primary:hover{{transform:translateY(-1px);box-shadow:0 12px 24px #d99bb088}}
button.primary:active{{transform:translateY(0)}}
button.ghost{{padding:.6rem 1rem;border:1px solid var(--line);border-radius:999px;background:#fff;color:var(--rose-deep);font:600 .85rem 'Quicksand',sans-serif;cursor:pointer}}
.tz-hint{{font-size:.8rem;color:var(--ink-soft);margin:.4rem 0 0}}
.msg{{padding:.8rem 1rem;border-radius:14px;background:var(--sage-soft);border:1px solid var(--sage);color:#4f6a4f;margin-bottom:1rem}}
.record-toolbar{{display:flex;align-items:center;justify-content:space-between;gap:.5rem;margin-bottom:1rem;flex-wrap:wrap}}
.record-toolbar label{{display:inline-flex;align-items:center;gap:.4rem;margin:0;text-transform:none;letter-spacing:0;font-size:.85rem;color:var(--ink-soft);font-weight:500}}
.recording-card{{background:#fff;border:1px solid var(--line);border-radius:18px;padding:1rem;margin-bottom:1rem;box-shadow:0 4px 12px #d99bb018}}
.recording-card h3{{margin:0 0 .5rem;font-weight:500;font-size:1rem;color:var(--ink)}}
.recording-card video{{width:100%;border-radius:12px;margin-top:.4rem;background:#000}}
.recording-card a{{display:inline-block;margin-top:.6rem;padding:.45rem .9rem;border-radius:999px;background:var(--rose-soft);color:var(--rose-deep);text-decoration:none;font-weight:600;font-size:.85rem}}
.empty{{text-align:center;padding:2rem 1rem;color:var(--ink-soft);font-style:italic}}
footer.link{{position:fixed;bottom:0;left:0;right:0;padding:.7rem;text-align:center;background:linear-gradient(0deg,#fff7f3d9,#fff7f300);backdrop-filter:blur(8px);font-size:.85rem;color:var(--ink-soft)}}
footer.link a{{color:var(--rose-deep);text-decoration:none;font-weight:600}}
@media (prefers-reduced-motion:reduce){{*{{animation:none!important;transition:none!important}}}}
</style>
</head><body>
<main>
<header class="hero">
  <div class="greet">Hello</div>
  <h1>{html.escape(str(viewer.get("name", "Viewer")))}</h1>
  <div class="sub">Plan a recording, or browse what you've already captured.</div>
</header>
<nav class="nav-tabs" role="tablist">
  <button id="tab-plan" role="tab" aria-controls="panel-plan" aria-selected="{str(initial_tab == 'plan').lower()}">✿ Plan</button>
  <button id="tab-schedule" role="tab" aria-controls="panel-schedule" aria-selected="{str(initial_tab == 'schedule').lower()}">⏰ Schedule</button>
  <button id="tab-library" role="tab" aria-controls="panel-library" aria-selected="{str(initial_tab == 'library').lower()}">♥ Library</button>
</nav>
<section id="panel-plan" class="panel{' active' if initial_tab == 'plan' else ''}" role="tabpanel" aria-labelledby="tab-plan">
  <div class="card">
    <h2>Schedule a new recording</h2>
    {f'<p class="msg">{html.escape(message)}</p>' if message else ''}
    <form method="post" action="/record">
      <input type="hidden" name="token" value="{html.escape(token, quote=True)}">
      <label>Category</label>
      <select id="category" name="category"><option>Loading categories…</option></select>
      <label>Channel</label>
      <select id="channel" name="channel_id" required><option>Loading channels…</option></select>
      <label>Title <span style="font-weight:400;text-transform:none;letter-spacing:0;color:var(--ink-soft)">(optional)</span></label>
      <input name="title" placeholder="e.g. Morning news">
      <label>Start</label>
      <input name="start_at" id="start_at" type="datetime-local" required>
      <label>End</label>
      <input name="end_at" id="end_at" type="datetime-local" required>
      <label>Timezone</label>
      <input name="timezone" id="timezone" placeholder="Detecting…" readonly>
      <p class="tz-hint" id="tz-hint">Detected from your device.</p>
      <button class="primary" type="submit">♥  Save recording</button>
    </form>
  </div>
</section>
<section id="panel-schedule" class="panel{' active' if initial_tab == 'schedule' else ''}" role="tabpanel" aria-labelledby="tab-schedule">
  <div class="card">
    <h2>Upcoming recordings</h2>
    <div id="schedule">Loading…</div>
  </div>
</section>
<section id="panel-library" class="panel{' active' if initial_tab == 'library' else ''}" role="tabpanel" aria-labelledby="tab-library">
  <div class="card">
    <h2>Your library</h2>
    <p class="record-toolbar"><label><input type='checkbox' id='select-all-recordings'> Select all</label> <button class='ghost' type='button' id='delete-selected-recordings'>Delete selected / all</button></p>
    <div id="recordings">Loading recordings…</div>
  </div>
</section>
</main>
<footer class="link">Made with ✿ for {html.escape(str(viewer.get("name", "Viewer")))}</footer>
<script src="https://cdn.jsdelivr.net/npm/mpegts.js@1.8.0/dist/mpegts.min.js"></script>
<script>
(function(){{
  const tabs=document.querySelectorAll('.nav-tabs button');
  const panels={{plan:document.getElementById('panel-plan'),schedule:document.getElementById('panel-schedule'),library:document.getElementById('panel-library')}};
  function show(name){{
    if(!panels[name])name='plan';
    tabs.forEach(t=>{{const on=t.id==='tab-'+name;t.classList.toggle('active',on);t.setAttribute('aria-selected',on);}});
    Object.entries(panels).forEach(([k,el])=>el.classList.toggle('active',k===name));
    try{{history.replaceState(null,'','?tab='+name+(window.location.search.replace(/[?&]tab=[^&]*/,'')));}}catch(e){{}}
    if(name==='schedule')loadSchedule();
  }}
  tabs.forEach(t=>t.addEventListener('click',()=>show(t.id.replace('tab-',''))));
  show({initial_tab!r});
  if({initial_tab!r}==='schedule')loadSchedule();
  function loadSchedule(){{
    const box=document.getElementById('schedule');
    if(!box)return;
    box.innerHTML='Loading your upcoming recordings…';
    fetch('/schedule/upcoming?token='+encodeURIComponent(token)).then(r=>r.json()).then(data=>{{
      const items=data.items||[];
      if(!items.length){{box.innerHTML='<p class="empty">Nothing scheduled yet. Tap “Plan” to set one up.</p>';return;}}
      const now=Math.floor(Date.now()/1000);
      box.innerHTML=items.map(it=>{{
        const startsIn=it.start_at-now;
        const human=startsIn>0?(startsIn>3600?'in '+Math.ceil(startsIn/3600)+' h':'in '+Math.ceil(startsIn/60)+' min'):'imminent';
        const status='<span class="pill '+(it.status==="recording"?"err":(it.editable?"ok":"warn"))+'">'+(it.status==="recording"?"recording now":(human))+'</span>';
        const edit=it.editable?'<a class="action" href="/schedule/'+it.id+'/edit?token='+encodeURIComponent(token)+'">✎ Edit</a>':'';
        return '<article class="recording-card" data-id="'+it.id+'"><h3>'+(it.title.replace(/</g,'&lt;'))+'</h3><div class="meta"><span>📺 '+(it.channel.replace(/</g,'&lt;'))+'</span><span>⏱ '+it.length_minutes+' min</span>'+status+'</div><div class="times"><span>✦ '+it.start_local+'</span><span class="muted">→ '+it.end_local+'</span></div><div class="actions">'+edit+'</div></article>';
      }}).join('');
    }}).catch(()=>{{box.innerHTML='<p class="empty">Couldn\\u2019t load your schedule.</p>';}});
  }}
}})();
const token={token!r},channel=document.getElementById('channel'),category=document.getElementById('category'),tzInput=document.getElementById('timezone'),tzHint=document.getElementById('tz-hint'),startInput=document.getElementById('start_at'),endInput=document.getElementById('end_at');let allChannels=[];const esc=s=>String(s||'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/"/g,'&quot;');let userZone='UTC';try{{userZone=Intl.DateTimeFormat().resolvedOptions().timeZone||'UTC'}}catch(e){{}}tzInput.value=userZone;tzHint.textContent='Detected from your device: '+userZone;const now=new Date();now.setMinutes(0,0,0);now.setHours(now.getHours()+1);const pad=n=>String(n).padStart(2,'0'),fmt=d=>d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+'T'+pad(d.getHours())+':'+pad(d.getMinutes());startInput.value=fmt(now);now.setHours(now.getHours()+1);endInput.value=fmt(now);Promise.all([fetch('/favorites?token='+encodeURIComponent(token)).then(r=>r.json()),fetch('/record/channels?token='+encodeURIComponent(token)).then(r=>r.json())]).then(([account,rows])=>{{const fav=new Set(account.slugs||[]);allChannels=rows;const groups=[...new Set(rows.map(c=>c.group))].sort((a,b)=>a.localeCompare(b));category.innerHTML=['<option value="__favorites">★ Favorites ('+fav.size+')</option>'].concat(groups.map(g=>'<option value="'+esc(g)+'">'+esc(g)+' ('+rows.filter(c=>c.group===g).length+')</option>')).join('');const renderChannels=list=>channel.innerHTML=list.map(c=>'<option value="'+c.id+'">'+esc(c.name)+'</option>').join('')||'<option value="">No channels in this category</option>';category.onchange=()=>{{const v=category.value;renderChannels(v==='__favorites'?rows.filter(c=>fav.has(c.slug)):rows.filter(c=>c.group===v));}};category.onchange();}});fetch('/recordings?token='+encodeURIComponent(token)).then(r=>r.json()).then(rows=>{{const box=document.getElementById('recordings');box.innerHTML=rows.map(r=>'<article class="recording-card"><h3>'+r.title.replace(/</g,'&lt;')+'</h3><video id="recording-'+r.id+'" controls preload="metadata"></video><br><a href="/recording/'+r.id+'.ts?token='+encodeURIComponent(token)+'" download>↓ Download</a></article>').join('')||'<p class="empty">No completed recordings yet — schedule one in the Plan tab.</p>';}}).catch(()=>{{document.getElementById('recordings').innerHTML='<p class="empty">Couldn\\u2019t load your library.</p>';}});
</script>
<script>
const recordingBox=document.getElementById('recordings'),selectAll=document.getElementById('select-all-recordings'),deleteSelected=document.getElementById('delete-selected-recordings');const addRecordingSelectors=()=>recordingBox.querySelectorAll(':scope > article').forEach(card=>{{if(card.querySelector('.recording-select'))return;const video=card.querySelector('video');if(!video)return;const id=video.id.replace('recording-','');const label=document.createElement('label');label.innerHTML='<input type=checkbox class=recording-select value='+id+'> Select';card.prepend(label)}});new MutationObserver(addRecordingSelectors).observe(recordingBox,{{childList:true}});selectAll.onchange=()=>recordingBox.querySelectorAll('.recording-select').forEach(x=>x.checked=selectAll.checked);deleteSelected.onclick=()=>{{const ids=[...recordingBox.querySelectorAll('.recording-select:checked')].map(x=>Number(x.value));if(!confirm(ids.length?'Delete selected recordings?':'Delete all recordings?'))return;const payload=Object.create(null);payload.ids=ids;fetch('/recordings/delete-all?token='+encodeURIComponent(token),{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify(payload)}}).then(r=>r.json()).then(()=>location.reload())}};addRecordingSelectors();
</script>
"""


    return web.Response(text=page_html, content_type="text/html")


async def handle_record_page(request: web.Request) -> web.Response:
    """Viewer record page; setting "record_page_style": classic (default) or soft
    (the "My Recordings" page with plan / library / schedule tabs)."""
    style = (await request.app["settings_store"].get("record_page_style")) or "classic"
    if style == "soft":
        return await _record_page_soft(request)
    return await _record_page_classic(request)


async def handle_record_channels(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    allowed = set(viewer.get("allowed_channel_ids") or [])
    channels = await request.app["channels"].list_all()
    if allowed:
        channels = [c for c in channels if c["id"] in allowed]
    return web.json_response([{"id": c["id"], "slug": c["slug"], "name": c.get("display_name") or c.get("slug"), "group": display_group(c.get("description"), "Other")} for c in channels])


async def handle_favorites(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    channels = await request.app["channels"].list_all()
    if request.method == "GET":
        favorites = set(viewer.get("favorite_channel_ids") or [])
        return web.json_response({"slugs": [c["slug"] for c in channels if c["id"] in favorites]})
    data = await request.json()
    slugs = set(str(s) for s in data.get("slugs", []) if isinstance(s, str))
    allowed = set(viewer.get("allowed_channel_ids") or [])
    ids = [c["id"] for c in channels if c["slug"] in slugs and (not allowed or c["id"] in allowed)]
    await request.app["viewers"].set_favorites(viewer["id"], ids)
    return web.json_response({"slugs": [c["slug"] for c in channels if c["id"] in ids]})


async def handle_viewer_recordings(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    rows = await request.app["recordings"].list_all(viewer["id"])
    return web.json_response([{"id": r["id"], "title": r.get("title") or f"Recording {r['id']}"}
                             for r in rows if r.get("status") == "completed" and r.get("local_path") and os.path.isfile(r["local_path"])])


async def handle_viewer_recordings_delete_all(request: web.Request) -> web.Response:
    viewer = await request.app["viewers"].get_by_token(request.query.get("token", ""))
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    # optional {"ids": [...]}: delete only those; no body (or no ids) deletes them all
    try:
        requested_ids = {int(value) for value in ((await request.json()) or {}).get("ids", [])}
    except (TypeError, ValueError, AttributeError, json.JSONDecodeError):
        requested_ids = set()
    rows = await request.app["recordings"].list_all(viewer["id"])
    deleted = 0
    for row in rows:
        if requested_ids and row["id"] not in requested_ids:
            continue
        if row.get("status") in ("recording", "uploading"):
            continue
        if await request.app["recordings"].delete(row["id"]):
            if row.get("local_path"):
                try:
                    os.remove(row["local_path"])
                except FileNotFoundError:
                    pass
            deleted += 1
    return web.json_response({"deleted": deleted})


async def handle_record_create(request: web.Request) -> web.Response:
    data = await request.post()
    token = str(data.get("token") or "")
    viewer = await request.app["viewers"].get_by_token(token)
    try:
        channel_id = int(data.get("channel_id"))
        zone_name = str(data.get("timezone") or "UTC")
        zone = ZoneInfo(zone_name)
        start = datetime.fromisoformat(str(data.get("start_at"))).replace(tzinfo=zone).timestamp()
        end = datetime.fromisoformat(str(data.get("end_at"))).replace(tzinfo=zone).timestamp()
        channel = await request.app["channels"].get(channel_id)
        allowed = (viewer or {}).get("allowed_channel_ids") or []
        if not _viewer_ok(viewer) or not channel or (allowed and channel_id not in allowed):
            raise ValueError("channel is not available to this viewer")
        if start < time.time():
            raise ValueError("start time cannot be in the past")
        if end <= start or end - start > 4 * 3600:
            raise ValueError("end time must be after start and within 4 hours")
        from .conflicts import check as check_conflict
        clash = await asyncio.to_thread(check_conflict, request.app["recordings"].path, channel_id, start, end)
        if clash and clash.blocking:
            raise ValueError(clash.message)
        await request.app["recordings"].create(viewer["id"], channel_id, str(data.get("title") or ""), start, end, zone_name)
        message = "Recording scheduled." + (f" {clash.message}" if clash else "")
        return web.HTTPFound("/record?token=" + quote(token, safe="") + "&message=" + quote(message, safe=""))
    except (TypeError, ValueError, KeyError) as exc:
        return web.HTTPFound("/record?token=" + quote(token, safe="") + "&message=" + quote("Could not schedule: " + str(exc), safe=""))


# ---- movies and the viewer's own schedule (from srv01) ----


async def _scan_movies(movie_root: str) -> list[dict]:
    """Return sorted video files under movie_root (cached briefly)."""
    if not movie_root or not os.path.isdir(movie_root):
        return []
    now = time.time()
    if now - _MOVIE_CACHE["stamp"] < MOVIE_CACHE_SECONDS:
        return _MOVIE_CACHE["files"]
    real_root = os.path.realpath(movie_root)

    def walk():
        found = []
        for dirpath, dirnames, filenames in os.walk(movie_root):
            dirnames[:] = [d for d in dirnames if not d.startswith(".")]
            for fn in filenames:
                if fn.startswith("."):
                    continue
                if fn.lower().endswith(MOVIE_EXTENSIONS):
                    full = os.path.join(dirpath, fn)
                    if os.path.commonpath((real_root, os.path.realpath(full))) != real_root:
                        continue
                    found.append({
                        "path": full,
                        "name": os.path.splitext(fn)[0],
                        "filename": fn,
                        "size": os.path.getsize(full),
                        "mtime": os.path.getmtime(full),
                    })
        found.sort(key=lambda f: f["name"].lower())
        return found

    try:
        files = await asyncio.to_thread(walk)
    except OSError:
        return []
    _MOVIE_CACHE["stamp"] = now
    _MOVIE_CACHE["files"] = files
    return files


def _guess_mime(path: str) -> str:
    ext = os.path.splitext(path)[1].lower()
    return {
        ".mp4": "video/mp4", ".m4v": "video/mp4", ".mov": "video/quicktime",
        ".mkv": "video/x-matroska", ".avi": "video/x-msvideo", ".ts": "video/mp2t",
        ".webm": "video/webm", ".flv": "video/x-flv", ".wmv": "video/x-ms-wmv",
        ".mpg": "video/mpeg", ".mpeg": "video/mpeg", ".divx": "video/x-divx",
        ".vob": "video/mpeg",
    }.get(ext, "application/octet-stream")


async def handle_movie_list(request: web.Request) -> web.Response:
    token = request.query.get("token") or ""
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)
    movie_root = (await request.app["settings_store"].get("movie_dir")) or ""
    files = await _scan_movies(movie_root)
    return web.json_response([
        {"id": i, "name": f["name"], "filename": f["filename"], "size": f["size"]}
        for i, f in enumerate(files)
    ])


async def handle_movie_file(request: web.Request) -> web.StreamResponse:
    token = request.query.get("token") or ""
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="Forbidden")
    try:
        movie_id = int(request.match_info["id"])
    except ValueError:
        return web.Response(status=404, text="Not found")
    movie_root = (await request.app["settings_store"].get("movie_dir")) or ""
    files = await _scan_movies(movie_root)
    if movie_id < 0 or movie_id >= len(files):
        return web.Response(status=404, text="Not found")
    path = files[movie_id]["path"]
    real_root = os.path.realpath(movie_root)
    if os.path.commonpath((real_root, os.path.realpath(path))) != real_root or not os.path.isfile(path):
        return web.Response(status=404, text="Not found")
    size = os.path.getsize(path)
    start, end = 0, size - 1
    range_header = request.headers.get("Range", "")
    if range_header.startswith("bytes="):
        first, _, last = range_header[6:].split(",", 1)[0].partition("-")
        try:
            start = int(first) if first else max(0, size - int(last))
            end = int(last) if first and last else size - 1
            if start < 0 or start > end or end >= size:
                raise ValueError
        except ValueError:
            return web.Response(status=416, headers={"Content-Range": f"bytes */{size}"})
    response = web.StreamResponse(status=206 if range_header else 200, headers={
        "Content-Type": _guess_mime(path), "Accept-Ranges": "bytes",
        "Content-Length": str(end - start + 1),
        **({"Content-Range": f"bytes {start}-{end}/{size}"} if range_header else {}),
    })
    await response.prepare(request)
    try:
        with open(path, "rb") as movie_file:
            movie_file.seek(start)
            remaining = end - start + 1
            while remaining:
                chunk = movie_file.read(min(1024 * 1024, remaining))
                if not chunk:
                    break
                await response.write(chunk)
                remaining -= len(chunk)
    except ConnectionResetError:
        return response
    await response.write_eof()
    return response


def _format_ts(ts: float, timezone_name: str) -> str:
    try:
        return datetime.fromtimestamp(ts, ZoneInfo(timezone_name)).strftime("%a %d %b %Y, %H:%M")
    except Exception:
        return time.strftime("%Y-%m-%d %H:%M", time.localtime(ts))


def _format_ts_for_input(ts: float, timezone_name: str) -> str:
    try:
        return datetime.fromtimestamp(ts, ZoneInfo(timezone_name)).strftime("%Y-%m-%dT%H:%M")
    except Exception:
        return time.strftime("%Y-%m-%dT%H:%M", time.localtime(ts))


async def _schedule_resolve(request: web.Request) -> Optional[dict]:
    token = request.query.get("token") or request.match_info.get("token", "")
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return None
    return viewer


async def _schedule_owner_check(request: web.Request, recording_id: int) -> Optional[dict]:
    viewer = await _schedule_resolve(request)
    if not viewer:
        return None
    recording = await request.app["recordings"].get(recording_id)
    if not recording or recording["viewer_id"] != viewer["id"]:
        return None
    return recording


async def handle_schedule_upcoming(request: web.Request) -> web.Response:
    viewer = await _schedule_resolve(request)
    if not viewer:
        return web.json_response({"error": "forbidden"}, status=403)
    rows = await request.app["recordings"].list_all(viewer["id"])
    now = time.time()
    upcoming = [r for r in rows if r.get("status") in ("scheduled", "recording")]
    upcoming.sort(key=lambda r: r["start_at"])
    items = []
    for r in upcoming:
        channel = await request.app["channels"].get(r["channel_id"])
        items.append({
            "id": r["id"],
            "title": r.get("title") or f"Recording #{r['id']}",
            "channel": (channel or {}).get("display_name") or (channel or {}).get("slug") or f"Channel {r['channel_id']}",
            "start_at": r["start_at"],
            "end_at": r["end_at"],
            "start_local": _format_ts(r["start_at"], r.get("timezone", "UTC")),
            "end_local": _format_ts(r["end_at"], r.get("timezone", "UTC")),
            "length_minutes": int((r["end_at"] - r["start_at"]) / 60),
            "status": r["status"],
            "editable": r["status"] == "scheduled" and r["start_at"] > now,
        })
    return web.json_response({"items": items})


def _schedule_edit_form(recording: dict, token: str) -> str:
    start_local = _format_ts_for_input(recording["start_at"], recording.get("timezone", "UTC"))
    end_local = _format_ts_for_input(recording["end_at"], recording.get("timezone", "UTC"))
    return (
        f"""<!doctype html><html lang="en"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Edit recording</title>"""
        f"""<style>*{{box-sizing:border-box}}body{{margin:0;padding:1.25rem;background:linear-gradient(180deg,#fff7f3 0%,#fbeee7 60%,#f7dbe4 100%);color:#4a3340;font:16px/1.45 'Quicksand','Segoe UI',system-ui;min-height:100vh}}main{{max-width:520px;margin:0 auto;background:#ffffffe6;border:1px solid #f1d4dd;border-radius:24px;padding:1.5rem 1.2rem;box-shadow:0 10px 30px #d99bb022}}a.back{{display:inline-block;color:#b25e7c;text-decoration:none;font-weight:600;margin-bottom:.8rem}}h1{{margin:.2rem 0 1rem;font-weight:400;color:#b25e7c;font-size:1.5rem}}label{{display:block;margin:1rem 0 .35rem;font-size:.85rem;font-weight:600;color:#7a5e6e;letter-spacing:.04em;text-transform:uppercase}}input{{width:100%;padding:.85rem 1rem;border-radius:14px;border:1.5px solid #f1d4dd;background:#fffafc;color:#4a3340;font:.95rem inherit}}input:focus{{outline:0;border-color:#d99bb0;box-shadow:0 0 0 4px #f3bccf55}}.row{{display:flex;gap:.5rem;margin-top:1.4rem}}button{{flex:1;padding:.95rem;border:0;border-radius:999px;font:600 1rem 'Quicksand',sans-serif;cursor:pointer}}.save{{background:linear-gradient(135deg,#f3bccf,#d99bb0);color:#fff;box-shadow:0 8px 18px #d99bb066}}.del{{background:transparent;color:#b25e7c;border:1.5px solid #f1d4dd}}.msg{{padding:.8rem 1rem;border-radius:14px;margin-bottom:1rem}}.msg.ok{{background:#dceadc;border:1px solid #9bbf9b;color:#4f6a4f}}.msg.err{{background:#fde2e6;border:1px solid #d99bb0;color:#7a3e4e}}</style>"""
        f"""<main><a class="back" href="/rec/{token!s}?tab=schedule">&laquo; Back to your schedule</a>"""
        f"""<h1>Edit recording</h1>"""
        f'<div id="msg"></div>'
        f'<form id="edit-form">'
        f'<input type="hidden" id="token" value="{html.escape(token, quote=True)}">'
        f'<input type="hidden" id="recording_id" value="{recording["id"]}">'
        f'<label>Title</label>'
        f'<input id="title" value="{html.escape(recording.get("title", ""), quote=True)}">'
        f'<label>Start</label>'
        f'<input id="start_at" type="datetime-local" required value="{start_local}">'
        f'<label>End</label>'
        f'<input id="end_at" type="datetime-local" required value="{end_local}">'
        f'<label>Timezone</label>'
        f'<input id="timezone" readonly value="{html.escape(recording.get("timezone", "UTC"), quote=True)}">'
        f'<div class="row"><button type="button" class="save" id="save">♥  Save changes</button>'
        f'<button type="button" class="del" id="cancel">Remove</button></div>'
        f'</form></main>'
        f'<script>'
        f'(function(){{'
        f'const token=document.getElementById("token").value;'
        f'const id=parseInt(document.getElementById("recording_id").value,10);'
        f'const msg=document.getElementById("msg");'
        f'function show(kind,text){{msg.innerHTML=\'<div class="msg \'+(kind==="ok"?"ok":"err")+\'">\'+text+\'</div>\'}}'
        f'document.getElementById("save").onclick=async()=>{{'
        f'document.getElementById("timezone").value=Intl.DateTimeFormat().resolvedOptions().timeZone||document.getElementById("timezone").value;'
        f'const r=await fetch("/schedule/"+id+"/edit?token="+encodeURIComponent(token),{{method:"POST",headers:{{"Content-Type":"application/json"}},body:JSON.stringify({{title:document.getElementById("title").value,start_at:document.getElementById("start_at").value,end_at:document.getElementById("end_at").value,timezone:document.getElementById("timezone").value}})}});'
        f'const j=await r.json();if(r.ok){{show("ok","Saved. Returning to your schedule…");setTimeout(()=>location.href="/rec/"+token+"?tab=schedule",900)}}else show("err",j.error||"Could not save.")'
        f'}};'
        f'document.getElementById("cancel").onclick=async()=>{{if(!confirm("Remove this scheduled recording?"))return;const r=await fetch("/schedule/"+id+"/delete?token="+encodeURIComponent(token),{{method:"POST"}});const j=await r.json();if(r.ok){{show("ok","Removed.");setTimeout(()=>location.href="/rec/"+token+"?tab=schedule",700)}}else show("err",j.error||"Could not remove.")}}'
        f'}})();'
        f'</script>'
    )


async def handle_schedule_edit_get(request: web.Request) -> web.Response:
    recording = await _schedule_owner_check(request, int(request.match_info["id"]))
    if not recording:
        return web.Response(status=403, text="A valid viewer token is required.")
    if recording["status"] != "scheduled":
        return web.Response(status=409, text="Only scheduled recordings can be edited.")
    token = request.query.get("token") or request.match_info.get("token", "")
    return web.Response(
        text=_schedule_edit_form(recording, token),
        content_type="text/html",
    )


async def handle_schedule_edit_post(request: web.Request) -> web.Response:
    recording = await _schedule_owner_check(request, int(request.match_info["id"]))
    if not recording:
        return web.json_response({"error": "forbidden"}, status=403)
    if recording["status"] != "scheduled":
        return web.json_response({"error": "recording-locked"}, status=409)
    try:
        data = await request.json()
        zone_name = str(data.get("timezone") or recording.get("timezone", "UTC"))[:64]
        zone = ZoneInfo(zone_name)
        start = datetime.fromisoformat(str(data["start_at"])).replace(tzinfo=zone).timestamp()
        end = datetime.fromisoformat(str(data["end_at"])).replace(tzinfo=zone).timestamp()
        now = time.time()
        if end <= start:
            raise ValueError("end must be after start")
        if end - start > 4 * 3600:
            raise ValueError("recording too long (max 4 hours)")
        if start < now - 60:
            raise ValueError("start time cannot be in the past")
        from .conflicts import check as check_conflict
        clash = await asyncio.to_thread(check_conflict, request.app["recordings"].path,
                                        recording["channel_id"], start, end, recording["id"])
        if clash and clash.blocking:
            raise ValueError(clash.message)
        await request.app["recordings"].update(
            recording["id"],
            title=str(data.get("title") or recording.get("title") or "")[:200],
            start_at=start, end_at=end, timezone=zone_name,
        )
        return web.json_response({"ok": True})
    except (KeyError, TypeError, ValueError) as exc:
        return web.json_response({"error": str(exc) or "invalid-input"}, status=422)


async def handle_schedule_delete(request: web.Request) -> web.Response:
    recording = await _schedule_owner_check(request, int(request.match_info["id"]))
    if not recording:
        return web.json_response({"error": "forbidden"}, status=403)
    if recording["status"] != "scheduled":
        return web.json_response({"error": "recording-locked"}, status=409)
    from . import autorecord as ar

    def skip() -> None:              # auto-record must not plan it again
        db = ar.connect(request.app["recordings"].path)
        try:
            ar.skip_recording(db, recording["id"], "removed by viewer")
        finally:
            db.close()
    await asyncio.to_thread(skip)
    await request.app["recordings"].delete(recording["id"])
    return web.json_response({"deleted": recording["id"]})


def _extract_token(request: web.Request) -> Optional[str]:
    token = request.query.get("token")
    if token:
        return token
    auth = request.headers.get("Authorization", "")
    if auth.lower().startswith("bearer "):
        return auth[7:].strip()
    return None


async def handle_desktop_shortlink(request: web.Request) -> web.StreamResponse:
    """tv.berrie.uk/dl/windows and /dl/linux: the latest desktop app, without signing in (the user, 12 Dec).
    Like the APK it holds no secrets: the app asks for the account."""
    from .app_api import desktop_release
    info, path = desktop_release(request.match_info["platform"])
    if not path:
        raise web.HTTPNotFound(text="No version published for this platform yet.")
    return web.FileResponse(path, headers={"Content-Type": "application/octet-stream",
                                           "Content-Disposition": f'attachment; filename="{path.name}"',
                                           "Cache-Control": "no-store"})


async def handle_app_shortlink(request: web.Request) -> web.StreamResponse:
    """tv.berrie.uk/dl: the latest Android app, without signing in (easy to type on a TV).

    The APK holds no secrets: the app itself asks for the account."""
    from .admin import _app_release
    info, path = _app_release()
    if not path:
        raise web.HTTPNotFound(text="No app has been published on this server yet.")
    name = os.path.basename(path)
    return web.FileResponse(path, headers={"Content-Type": "application/vnd.android.package-archive",
                                           "Content-Disposition": f'attachment; filename="{name}"',
                                           "Cache-Control": "no-store"})


async def handle_playlist(request: web.Request, session: aiohttp.ClientSession):
    """Serve an HLS playlist by looking up the viewer's allowed channels."""
    viewers = request.app["viewers"]
    viewer = None
    token = request.query.get("token") or ""
    short_code = request.match_info.get("code") or ""
    link = request.query.get("lk") or ""
    slug = request.match_info.get("name", "").rsplit(".", 1)[0]
    if token:
        viewer = await viewers.get_by_token(token)
    elif short_code:
        viewer = await viewers.get_by_short_code(short_code)
        token = viewer.get("token", "") if viewer else ""
    elif link:
        # a signed live link (GET /api/app/v1/live-link/{id}): the partner server's way to hand a player this
        # channel without a viewer token in the URL; the segments carry the link instead of a token
        found_link = check_live_token(request.app["recordings"].path, link)
        if found_link and found_link[1] == slug:
            viewer = await viewers.get(found_link[0])
            token = "lk." + link

    if not viewer:
        return web.json_response({"error": "forbidden"}, status=403)
    if viewer.get("disabled"):
        return web.json_response({"error": "disabled"}, status=403)
    expires_at = viewer.get("expires_at")
    if expires_at and expires_at < time.time():
        return web.json_response({"error": "expired"}, status=403)

    channel = await request.app["channels"].get_by_slug(slug)
    if not channel:
        return web.json_response({"error": "no-such-channel"}, status=404)

    allowed = viewer.get("allowed_channel_ids") or []
    if allowed and channel["id"] not in allowed:
        return web.json_response({"error": "channel-not-allowed"}, status=403)

    from . import partner as partner_mod
    if partner_mod.is_partner_channel(channel):
        # a channel of the partner server (app/partner.py): the player goes there, the video never passes here
        url, why = await partner_mod.live_url(request.app["recordings"].path, channel)
        if not url:
            return web.json_response({"error": "partner-unreachable", "code": "PARTNER_UNREACHABLE",
                                      "message": why}, status=502)
        return web.Response(status=302, headers={"Location": url, "Cache-Control": "no-store"})

    # Build the upstream URL from the channel's connection
    forward = {k: v for k, v in request.headers.items() if k.lower() in FORWARD_HEADERS}
    found = await channel_upstream(request.app, channel, forward)
    if isinstance(found, str):
        return web.json_response({"error": found}, status=502)
    upstream_url, headers = found

    timeout = aiohttp.ClientTimeout(
        sock_connect=UPSTREAM_CONNECT_TIMEOUT,
        sock_read=UPSTREAM_READ_TIMEOUT,
    )
    info = await _use_info(request, viewer, channel)
    # One provider stream per channel: join it when it is already open (sharing.py).
    hub = request.app.get("stream_hub")
    lock = _HeldLock(hub.lock(channel["id"])) if hub is not None else None
    if lock is not None:
        await lock.acquire()
    try:
        shared = hub.get(channel["id"]) if hub is not None else None
        if shared is not None:
            logger.info("stream-shared slug=%s viewers=%d", slug, len(shared.subscribers) + 1)
            return await _serve_shared(request, shared, shared.subscribe(joiner=True, info=info),
                                       viewer, channel, slug, lock)
        # a new provider stream: it needs a free slot (stream_slots.py)
        slot = await take_slot(request.app, channel, info)
        if isinstance(slot, StreamsBusy):
            return web.json_response({"error": "streams-busy", "code": "STREAMS_BUSY", "message": slot.message},
                                     status=503, headers={"Retry-After": "10"})
        if slot is not None:
            upstream_url = slot.url(upstream_url)
        return await _open_upstream(request, session, upstream_url, headers, timeout, viewer, channel, slug, token,
                                    hub, lock, slot, info)
    finally:
        if lock is not None:
            lock.release()


async def _use_info(request, viewer: dict, channel: dict) -> dict:
    """Who uses a live stream: the recorder (its URL carries rec=<running recording of this viewer>) or a viewer."""
    info = {"kind": "live", "viewer_id": viewer["id"]}
    rec_id = request.query.get("rec") or ""
    if rec_id.isdigit():
        rec = await request.app["recordings"].get(int(rec_id))
        if rec and rec.get("status") == "recording" and rec.get("viewer_id") == viewer["id"]:
            info = {"kind": "recording", "viewer_id": viewer["id"], "title": rec.get("title") or ""}
    return info


async def take_slot(app, channel: dict, info: dict):
    """A provider stream slot for `channel` (stream_slots.Slot), StreamsBusy when none is free, or None when
    this app has no slot allocator (some tests)."""
    slots = app.get("stream_slots")
    if slots is None:
        return None
    conn = await app["connections"].get(channel["connection_id"])
    if not conn:
        return None
    try:
        return await slots.acquire(conn, kind=info.get("kind") or "live", channel_id=channel["id"],
                                   channel=channel.get("display_name") or channel.get("slug") or "",
                                   viewer_id=info.get("viewer_id"), title=info.get("title"))
    except StreamsBusy as exc:
        return exc


async def channel_upstream(app, channel: dict, forward: dict | None = None):
    """(provider URL, request headers) for a channel, or an error code string."""
    conn = await app["connections"].get(channel["connection_id"])
    if not conn or not conn.get("enabled"):
        return "upstream-disabled"
    upstream_url = channel["upstream_path"]
    if not upstream_url.startswith(("http://", "https://")):
        upstream_url = urljoin(conn["base_url"].rstrip("/") + "/", upstream_url.lstrip("/"))
    ok, reason = validate_upstream_url_runtime(upstream_url, conn["allowed_host"])
    if not ok:
        logger.warning("upstream-reject reason=%s slug=%s", reason, channel.get("slug"))
        return "upstream-blocked"
    headers = dict(forward or {})
    if conn.get("auth_header"):
        headers["Authorization"] = conn["auth_header"]
    return upstream_url, headers


async def join_live(app, session: aiohttp.ClientSession, channel: dict, user_agent: str = "",
                    kind: str = "", viewer_id=None):
    """For consumers inside tv-proxy (audio-only): the channel's provider stream, shared.

    Joins the stream that is already open for the channel (a TV, the recorder) or opens it
    the same way handle_playlist does, so it never takes a second provider connection.
    Returns ("shared", (SharedStream, Subscriber)); ("url", (provider URL, headers)) when the
    provider answers with an HLS playlist (that cannot be shared; the caller reads the URL
    itself); or ("error", code). The code is "streams-busy" (a BusyCode, with .message) when
    every provider stream slot is taken. `kind` (audio, timeshift, cast) and `viewer_id` say
    who uses it (/streams/status)."""
    if not kind:
        kind = {"TVProxy-timeshift": "timeshift", "TVProxy-cast": "cast"}.get(user_agent, "audio")
    info = {"kind": kind, "viewer_id": viewer_id}
    found = await channel_upstream(app, channel, {"User-Agent": user_agent} if user_agent else None)
    if isinstance(found, str):
        return "error", found
    upstream_url, headers = found
    hub = app.get("stream_hub")
    if hub is None:
        return "url", (upstream_url, headers)
    timeout = aiohttp.ClientTimeout(sock_connect=UPSTREAM_CONNECT_TIMEOUT, sock_read=UPSTREAM_READ_TIMEOUT)
    async with hub.lock(channel["id"]):
        shared = hub.get(channel["id"])
        if shared is not None:
            logger.info("stream-shared slug=%s viewers=%d (%s)", channel["slug"], len(shared.subscribers) + 1, kind)
            return "shared", (shared, shared.subscribe(joiner=True, info=info))
        slot = await take_slot(app, channel, info)
        if isinstance(slot, StreamsBusy):
            return "error", BusyCode(slot)
        if slot is not None:
            upstream_url = slot.url(upstream_url)
        try:
            resp = await session.get(upstream_url, headers=headers, allow_redirects=True,
                                     timeout=timeout, auto_decompress=False)
        except aiohttp.ClientError as exc:
            if slot is not None:
                slot.release()
            logger.warning("upstream-connect-fail slug=%s err=%s", channel["slug"], type(exc).__name__)
            return "error", "upstream-fetch-fail"
        except BaseException:
            if slot is not None:
                slot.release()
            raise
        owned = False
        try:
            if resp.status != 200:
                logger.warning("upstream-fetch-fail slug=%s code=%s", channel["slug"], resp.status)
                return "error", "upstream-non-200"
            ok, _ = validate_upstream_url_runtime(str(resp.url), safe_host(str(resp.url)))
            if not ok:
                return "error", "upstream-redirect-blocked"
            if looks_like_playlist(upstream_url, resp.headers.get("Content-Type", "")):
                return "url", (upstream_url, headers)
            copied = {k: resp.headers[k] for k in ("content-type", "cache-control") if k in resp.headers}
            shared = hub.start(channel["id"], resp, copied, CHUNK_SIZE, slot)
            owned = True
            return "shared", (shared, shared.subscribe(joiner=False, info=info))
        finally:
            if not owned:
                if slot is not None:       # an HLS playlist is read by the caller itself: not counted
                    slot.release()
                await resp.release()


class BusyCode(str):
    """join_live's error code when no provider stream slot is free; `.message` says what uses them."""

    def __new__(cls, exc: StreamsBusy):
        self = super().__new__(cls, "streams-busy")
        self.message, self.total, self.uses = exc.message, exc.total, exc.uses
        return self


class _HeldLock:
    """A lock that this request releases at most once (it may hand it on early)."""

    def __init__(self, lock: asyncio.Lock) -> None:
        self.lock, self.held = lock, False

    async def acquire(self) -> None:
        await self.lock.acquire()
        self.held = True

    def release(self) -> None:
        if self.held:
            self.held = False
            self.lock.release()


async def _serve_shared(request, shared, sub, viewer, channel, slug, lock):
    """Copy a shared provider stream to this client until it or the provider stops."""
    out = web.StreamResponse(status=200)
    for key, value in shared.headers.items():
        out.headers[key] = value
    if lock is not None:
        lock.release()                     # the next one may join while we stream
    await out.prepare(request)
    streams = request.app.get("active_streams")
    sid = streams.add(viewer["id"], channel["id"], slug,
                      request.headers.get("User-Agent", ""),
                      request.headers.get("X-Real-IP") or request.remote or "") if streams else None
    try:
        while (chunk := await sub.queue.get()) is not None:
            await out.write(chunk)
    except (ConnectionResetError, aiohttp.ClientConnectionResetError, ConnectionError, asyncio.CancelledError):
        logger.info("viewer-disconnected slug=%s", slug)
    finally:
        shared.unsubscribe(sub)
        if streams:
            streams.remove(sid)
    return out


async def _open_upstream(request, session, upstream_url, headers, timeout, viewer, channel, slug, token, hub, lock,
                         slot=None, info=None):
    """Open the provider stream; `slot` is given back unless the shared stream took it over."""
    handed = [False]
    try:
        return await _open_upstream_inner(request, session, upstream_url, headers, timeout, viewer, channel, slug,
                                          token, hub, lock, slot, info, handed)
    finally:
        if slot is not None and not handed[0]:
            slot.release()


async def _open_upstream_inner(request, session, upstream_url, headers, timeout, viewer, channel, slug, token, hub,
                               lock, slot, info, handed):
    try:
        resp = await session.get(
            upstream_url, headers=headers, allow_redirects=True,
            timeout=timeout, auto_decompress=False,
        )
    except aiohttp.ClientError as exc:
        logger.warning("upstream-connect-fail slug=%s err=%s", slug, type(exc).__name__)
        return web.json_response({"error": "upstream-fetch-fail"}, status=502)

    owned = False   # True once the shared stream owns resp (it releases it)
    try:
        if resp.status not in (200, 206):
            logger.warning("upstream-fetch-fail slug=%s code=%s", slug, resp.status)
            if slot is not None and slot.overbooked:
                # one slot and it was taken: the provider refused the second stream, say what uses it
                others = slot.owner.snapshot(slot.conn_id, but=slot)
                return web.json_response({"error": "upstream-non-200", "code": "STREAMS_BUSY",
                                          "message": busy_message(1, others)}, status=502)
            return web.json_response({"error": "upstream-non-200"}, status=502)
        final_url = str(resp.url)
        final_host = safe_host(final_url)
        ok, reason = validate_upstream_url_runtime(final_url, final_host)
        if not ok:
            logger.warning("upstream-redirect-reject reason=%s slug=%s", reason, slug)
            return web.json_response({"error": "upstream-redirect-blocked"}, status=502)
        ctype = resp.headers.get("Content-Type", "")
        if not looks_like_playlist(upstream_url, ctype) and hub is not None and resp.status == 200:
            copied = {k: resp.headers[k] for k in ("content-type", "cache-control") if k in resp.headers}
            shared = hub.start(channel["id"], resp, copied, CHUNK_SIZE, slot)
            owned = handed[0] = True
            return await _serve_shared(request, shared, shared.subscribe(joiner=False, info=info),
                                       viewer, channel, slug, lock)
        if not looks_like_playlist(upstream_url, ctype):
            out = web.StreamResponse(status=resp.status)
            for key in ("content-type", "content-length", "content-range",
                        "accept-ranges", "last-modified", "etag", "cache-control"):
                if key in resp.headers:
                    out.headers[key] = resp.headers[key]
            await out.prepare(request)
            streams = request.app.get("active_streams")
            sid = streams.add(viewer["id"], channel["id"], slug,
                              request.headers.get("User-Agent", ""),
                              request.headers.get("X-Real-IP") or request.remote or "") if streams else None
            try:
                async for chunk in resp.content.iter_chunked(CHUNK_SIZE):
                    await out.write(chunk)
            except (ConnectionResetError, aiohttp.ClientConnectionResetError, ConnectionError, asyncio.CancelledError):
                logger.info("viewer-disconnected slug=%s", slug)
            finally:
                if streams:
                    streams.remove(sid)
            return out
        body = await resp.text()
    finally:
        if not owned:
            await resp.release()

    proxy_base = _proxy_base(request)
    rewritten = rewrite_playlist(body, str(resp.url), proxy_base, token, _proxy_signer(request))

    # Record session: mark this viewer as currently active.
    sessions = request.app["sessions"]
    await sessions.touch(viewer["id"], channel["id"], request, started_at=None)

    return web.Response(
        text=rewritten,
        content_type="application/vnd.apple.mpegurl",
        charset="utf-8",
    )


def _viewer_ok(viewer) -> bool:
    """A viewer that exists, is not disabled and has not expired: the check every viewer route needs."""
    if not viewer or viewer.get("disabled"):
        return False
    expires_at = viewer.get("expires_at")
    return not (expires_at and expires_at < time.time())


LIVE_LINK_TTL = 6 * 3600          # a signed live link must be opened within this time
LIVE_LINK_GRACE = 18 * 3600       # ... and its playlist/segments keep working this long after (a long match)


def _live_sig(db_path: str, viewer_id: int, slug: str, exp: int) -> str:
    from .admin import server_secret
    msg = f"live-link|{viewer_id}|{slug}|{exp}".encode()
    return hmac.new(server_secret(db_path), msg, hashlib.sha256).hexdigest()[:32]


def make_live_token(db_path: str, viewer_id: int, slug: str, now: float | None = None) -> tuple[str, int]:
    """(lk value, expiry) of a signed live link for one viewer and channel: <viewer>.<exp>.<slug>.<sig>."""
    exp = int((time.time() if now is None else now) + LIVE_LINK_TTL)
    return f"{viewer_id}.{exp}.{slug}.{_live_sig(db_path, viewer_id, slug, exp)}", exp


def check_live_token(db_path: str, value: str, grace: float = 0) -> tuple[int, str] | None:
    """(viewer id, slug) of a valid signed live link, else None."""
    try:
        vid, exp, rest = value.split(".", 2)
        slug, sig = rest.rsplit(".", 1)
        vid_i, exp_i = int(vid), int(exp)
    except ValueError:
        return None
    if exp_i + grace < time.time():
        return None
    if not hmac.compare_digest(_live_sig(db_path, vid_i, slug, exp_i), sig):
        return None
    return vid_i, slug


def _proxy_base(request: web.Request) -> str:
    """Where the segments of a rewritten playlist go: this server as the player reached it. Behind cloudflared
    the request arrives as http, so the forwarded scheme counts (an https page must not get http segments)."""
    scheme = (request.headers.get("X-Forwarded-Proto") or request.scheme or "http").split(",")[0].strip()
    return f"{scheme}://{request.host}/proxy"


def _proxy_signer(request: web.Request):
    """sign(token, upstream) for the /proxy URLs written into a viewer's playlist."""
    from .admin import server_secret
    key = server_secret(request.app["recordings"].path)

    def sign(token: str, upstream: str) -> str:
        msg = b"proxy|" + token.encode() + b"|" + upstream.encode()
        return hmac.new(key, msg, hashlib.sha256).hexdigest()[:32]
    return sign


async def handle_segment(request: web.Request, session: aiohttp.ClientSession):
    viewers = request.app["viewers"]
    token = request.query.get("token") or ""
    viewer = None
    if token.startswith("lk."):                 # a signed live link's playlist (handle_playlist)
        found_link = check_live_token(request.app["recordings"].path, token[3:], grace=LIVE_LINK_GRACE)
        viewer = await viewers.get(found_link[0]) if found_link else None
    elif token:
        viewer = await viewers.get_by_token(token)

    if not _viewer_ok(viewer):
        return web.json_response({"error": "forbidden"}, status=403)

    target = request.query.get("upstream", "")
    if not target:
        return web.json_response({"error": "missing-upstream"}, status=400)

    # Only addresses this server wrote into this viewer's playlist (so the viewer's channel
    # list is respected and /proxy cannot be used to fetch anything else from the provider).
    sign = _proxy_signer(request)
    if not hmac.compare_digest(sign(token, target), request.query.get("sig", "")):
        return web.json_response({"error": "bad-signature"}, status=403)

    # Verify target's host is in one of the connection allowlists.
    target_host = safe_host(target)
    connections = await request.app["connections"].list_all()
    conn = None
    for c in connections:
        if c.get("enabled") and c["allowed_host"].lower() == target_host.lower():
            conn = c
            break
    # conn None: an address on another host than the connection's (an HLS provider sends its segments from a
    # CDN host, e.g. an IP address). The signature says this server wrote it into the viewer's playlist from the
    # provider's own answer, so it is fetched (without the connection's auth header); the runtime check below
    # still refuses private and local addresses.

    ok, reason = validate_upstream_url_runtime(target, target_host)
    if not ok:
        return web.json_response({"error": "upstream-blocked"}, status=403)

    headers = {
        k: v for k, v in request.headers.items() if k.lower() in FORWARD_HEADERS
    }
    if conn is not None and conn.get("auth_header"):
        headers["Authorization"] = conn["auth_header"]

    timeout = aiohttp.ClientTimeout(
        sock_connect=UPSTREAM_CONNECT_TIMEOUT,
        sock_read=UPSTREAM_READ_TIMEOUT,
    )
    try:
        resp = await session.get(
            target, headers=headers, allow_redirects=True,
            timeout=timeout, auto_decompress=False,
        )
    except aiohttp.ClientError as exc:
        logger.warning(
            "upstream-connect-fail url=%s err=%s", target_host, type(exc).__name__
        )
        return web.json_response({"error": "upstream-fetch-fail"}, status=502)

    try:
        if resp.status >= 400:
            return web.json_response({"error": "upstream-non-2xx"}, status=502)
        final_url = str(resp.url)
        final_host = safe_host(final_url)
        ok, reason = validate_upstream_url_runtime(final_url, final_host)
        if not ok:
            return web.json_response({"error": "upstream-redirect-blocked"}, status=502)

        ctype = resp.headers.get("Content-Type", "")
        if looks_like_playlist(target, ctype):
            body = await resp.text()
            proxy_base = _proxy_base(request)
            rewritten = rewrite_playlist(body, str(resp.url), proxy_base, token, sign)
            return web.Response(
                text=rewritten,
                content_type="application/vnd.apple.mpegurl",
                charset="utf-8",
            )

        out = web.StreamResponse(status=resp.status)
        passthrough = (
            "content-type", "content-length", "content-range",
            "accept-ranges", "last-modified", "etag", "cache-control",
        )
        for k, v in resp.headers.items():
            if k.lower() in passthrough:
                out.headers[k] = v
        await out.prepare(request)
        try:
            async for chunk in resp.content.iter_chunked(CHUNK_SIZE):
                await out.write(chunk)
        except (ConnectionResetError, aiohttp.ClientConnectionResetError, ConnectionError, asyncio.CancelledError):
            logger.info("viewer-disconnected segment")
        return out
    finally:
        if not resp.closed:
            await resp.release()


async def handle_playlist_m3u(request: web.Request):
    """Render an M3U listing all channels the viewer can watch."""
    viewers = request.app["viewers"]
    settings_store = request.app["settings_store"]
    token = request.query.get("token") or ""
    short_code = request.match_info.get("code") or ""
    viewer = await viewers.get_by_token(token) if token else await viewers.get_by_short_code(short_code)
    if not _viewer_ok(viewer):
        return web.Response(text="#EXTM3U\n", content_type="audio/x-mpegurl")
    if viewer.get("expires_at") and viewer["expires_at"] < time.time():
        return web.Response(text="#EXTM3U\n", content_type="audio/x-mpegurl")

    allowed = viewer.get("allowed_channel_ids") or []
    all_channels = await request.app["channels"].list_all()
    if allowed:
        channels = [c for c in all_channels if c["id"] in allowed]
    else:
        channels = all_channels
    recordings = [r for r in await request.app["recordings"].list_all(viewer["id"])
                  if r.get("status") == "completed" and r.get("local_path") and os.path.isfile(r["local_path"])]
    for recording in recordings:
        recording["external_filename"] = os.path.basename(recording["local_path"])

    public_url = (await settings_store.get("public_url")) or "https://tv.berrie.uk"
    original_urls = ((await settings_store.get("m3u_original_urls")) or "0") == "1"
    movie_root = (await settings_store.get("movie_dir")) or ""
    movie_files = await _scan_movies(movie_root)
    movies = [{
        "slug": f"movie-{i}",
        "display_name": f["name"],
        "url": f"{public_url.rstrip('/')}/movie/{i}?token={quote(viewer['token'], safe='')}",
    } for i, f in enumerate(movie_files)]
    from .streaming import generate_user_m3u
    m3u = generate_user_m3u(
        public_url, channels, viewer["token"], viewer.get("short_code") if short_code else None, recordings,
        os.environ.get("TVPROXY_LOCAL_RECORDING_URL", "http://192.168.178.217:8081"),
        os.environ.get("TVPROXY_EXTERNAL_RECORDING_URL", "https://filesharez.berrie.uk/iptv"),
        os.environ.get("TVPROXY_EXTERNAL_RECORDING_TOKEN", ""),
        movies=movies, original_urls=original_urls,
    )
    return web.Response(text=m3u, content_type="audio/x-mpegurl")


async def handle_recording_file(request: web.Request):
    token = request.query.get("token") or ""
    viewer = await request.app["viewers"].get_by_token(token)
    if not _viewer_ok(viewer):
        return web.Response(status=403, text="Forbidden")
    try:
        recording_id = int(request.match_info["id"])
    except ValueError:
        return web.Response(status=404, text="Not found")
    recording = await request.app["recordings"].get(recording_id)
    path = recording.get("local_path", "") if recording else ""
    if not recording or recording["viewer_id"] != viewer["id"] or recording.get("status") != "completed":
        return web.Response(status=404, text="Not found")
    root = os.path.realpath(os.environ.get("TVPROXY_RECORDING_DIR", "/var/lib/tv-proxy/recordings"))
    if not path or os.path.commonpath((root, os.path.realpath(path))) != root or not os.path.isfile(path):
        return web.Response(status=404, text="Not found")
    size = os.path.getsize(path)
    start, end = 0, size - 1
    range_header = request.headers.get("Range", "")
    if range_header.startswith("bytes="):
        first, _, last = range_header[6:].split(",", 1)[0].partition("-")
        try:
            start = int(first) if first else max(0, size - int(last))
            end = int(last) if first and last else size - 1
            if start < 0 or start > end or end >= size:
                raise ValueError
        except ValueError:
            return web.Response(status=416, headers={"Content-Range": f"bytes */{size}"})
    response = web.StreamResponse(status=206 if range_header else 200, headers={
        "Content-Type": "video/mp2t", "Accept-Ranges": "bytes", "Content-Length": str(end - start + 1),
        **({"Content-Range": f"bytes {start}-{end}/{size}"} if range_header else {}),
    })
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


# ---------------------------------------------------------------------------
# App factory
# ---------------------------------------------------------------------------


@web.middleware
async def access_log_middleware(request: web.Request, handler):
    resp = await handler(request)
    logger.info(
        "access method=%s path=%s status=%s token=%s ua=%s",
        request.method,
        request.path,
        resp.status,
        redact_token(_extract_token(request)),
        request.headers.get("User-Agent", "-"),
    )
    return resp


@web.middleware
async def error_middleware(request: web.Request, handler):
    try:
        return await handler(request)
    except web.HTTPException:
        raise
    except Exception:  # pragma: no cover - last-resort guard
        logger.exception("unhandled-error path=%s", request.path)
        return web.json_response({"error": "internal-error"}, status=500)


async def _live_cors(request: web.Request, response: web.StreamResponse) -> None:
    """Live media (/live/…, /tv/<code>/….m3u8, /proxy) may be read by the webOS app's Web Audio."""
    path = request.path
    if path.startswith(("/live/", "/proxy")) or (path.startswith("/tv/") and path.endswith(".m3u8")):
        add_media_cors(response.headers)


def _make_app(stores: dict, session: aiohttp.ClientSession) -> web.Application:
    app = web.Application(
        middlewares=[access_log_middleware, error_middleware, theme_middleware],
    )
    app["viewers"] = stores["viewers"]
    app["channels"] = stores["channels"]
    app["connections"] = stores["connections"]
    app["admin_users"] = stores["admin_users"]
    app["audit"] = stores["audit"]
    app["settings_store"] = stores["settings"]
    app["recordings"] = stores["recordings"]
    app["epg"] = stores["epg"]
    app["adult_store"] = stores["adult_store"]
    app["adult_service"] = stores["adult_service"]
    app["session"] = session
    from .streams import ActiveStreams
    from . import watch_log
    app["active_streams"] = ActiveStreams(on_end=watch_log.recorder(stores["recordings"].path))
    from .sharing import StreamHub
    app["stream_hub"] = StreamHub()
    app["stream_slots"] = StreamSlots()       # N provider streams at a time (stream_slots.py)
    app.on_response_prepare.append(_live_cors)

    app.router.add_get("/", handle_root)
    app.router.add_get("/login", handle_login_shortcut)  # short link to the admin dashboard
    for page in ("index.html", "setup.html", "style.css"):  # the website (site/), / is its landing page
        app.router.add_get("/" + page, handle_site)
    app.router.add_get("/img/{name}", handle_site)
    from .site_apps import handle_apps
    app.router.add_get("/apps", handle_apps)        # the website's download page, with this server's versions
    from . import setup as setup_mod
    setup_mod.add_public_routes(app)                 # the first run: /setup, open only while there is no account
    app.router.add_get("/health", handle_health)
    app.router.add_get("/favicon.ico", handle_brand)
    app.router.add_get("/brand/{name}", handle_brand)
    # short link for typing on a TV (Downloader app): the APK, after signing in if needed
    app.router.add_get("/dl", handle_app_shortlink)
    app.router.add_get(r"/dl/{platform:(windows|linux)}", handle_desktop_shortlink)
    app.router.add_get("/dl/", handle_app_shortlink)
    app.router.add_get("/guide", handle_guide_calendar5)
    app.router.add_get("/guide/data", handle_guide_data)
    app.router.add_post("/guide/record", handle_guide_record)
    app.router.add_get("/epg/guide.xml", lambda r: web.FileResponse(str(EPG_ROOT / "guide.xml"), headers={"Content-Type": "application/xml"}))
    app.router.add_get("/player", handle_player)
    app.router.add_get("/record", handle_record_page)
    app.router.add_get("/record/channels", handle_record_channels)
    app.router.add_post("/record", handle_record_create)
    app.router.add_get("/favorites", handle_favorites)
    app.router.add_post("/favorites", handle_favorites)
    app.router.add_get("/recordings", handle_viewer_recordings)
    app.router.add_post("/recordings/delete-all", handle_viewer_recordings_delete_all)
    app.router.add_get("/schedule/upcoming", handle_schedule_upcoming)
    app.router.add_post("/schedule/{id}/delete", handle_schedule_delete)
    app.router.add_get("/schedule/{id}/edit", handle_schedule_edit_get)
    app.router.add_post("/schedule/{id}/edit", handle_schedule_edit_post)
    app.router.add_get("/rec/{token}", handle_record_page)
    app.router.add_post("/rec/{token}", handle_record_create)
    app.router.add_get("/playlist.m3u", handle_playlist_m3u)
    app.router.add_get("/tv/{code}", handle_playlist_m3u)
    app.router.add_get("/recording/{id}.ts", handle_recording_file)
    app.router.add_get("/movies/list", handle_movie_list)
    app.router.add_get("/movie/{id}", handle_movie_file)
    app.router.add_get(
        "/live/{name:.+\\.m3u8}",
        lambda r: handle_playlist(r, session),
    )
    app.router.add_get(
        "/tv/{code}/{name:.+\\.m3u8}",
        lambda r: handle_playlist(r, session),
    )
    app.router.add_get("/proxy", lambda r: handle_segment(r, session))

    # Admin subapp
    from . import admin as admin_mod
    admin_app = admin_mod.make_admin_subapp(stores)
    app["sessions"] = admin_app["sessions_registry"]
    app.add_subapp("/admin", admin_app)

    # Versioned management API.  Authentication is separate from viewer tokens.
    from . import api as api_mod
    api_app = api_mod.make_api_subapp(stores)
    api_app["sessions"] = app["sessions"]
    app.add_subapp("/api/v1", api_app)
    app.router.add_get("/api/openapi.json", api_mod.api_openapi)

    # App API for the Android app (phone + TV), see docs/APP_API.md
    from . import app_api as app_api_mod
    app.add_subapp("/api/app/v1", app_api_mod.make_app_api(stores))
    app.router.add_get("/api/docs", api_mod.api_docs)

    return app


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------


async def _run() -> None:
    _configure_logging()

    from .stores import (
        AdminUserStore,
        ApiTokenStore,
        RecordingStore,
        AuditStore,
        ChannelStore,
        ConnectionStore,
        SettingsStore,
        ViewerStore,
    )
    from .admin import SessionRegistry
    from .adult import AdultService, AdultStore

    adult_store = AdultStore(DB_PATH)
    adult_service = AdultService(adult_store)

    stores = {
        "viewers":     ViewerStore(DB_PATH),
        "channels":    ChannelStore(DB_PATH),
        "connections": ConnectionStore(DB_PATH),
        "admin_users": AdminUserStore(DB_PATH),
        "api_tokens":  ApiTokenStore(DB_PATH),
        "recordings":  RecordingStore(DB_PATH),
        "audit":       AuditStore(DB_PATH),
        "settings":    SettingsStore(DB_PATH),
        "epg":         EpgStore(DB_PATH),
        "adult_store": adult_store,
        "adult_service": adult_service,
    }
    for s in stores.values():
        if hasattr(s, "init_schema"):
            s.init_schema()

    logger.info("starting listen=%s:%s version=%s", LISTEN_HOST, LISTEN_PORT, APP_VERSION)

    connector = aiohttp.TCPConnector(limit=20, limit_per_host=10, ttl_dns_cache=300)
    timeout = aiohttp.ClientTimeout(total=None, connect=UPSTREAM_CONNECT_TIMEOUT)
    session = aiohttp.ClientSession(connector=connector, timeout=timeout)

    epg_task = asyncio.create_task(run_daily(DB_PATH))
    # ffmpeg/ffprobe under MemoryDenyWriteExecute: private copies of libraries marked "executable stack"
    from . import media_libs
    await asyncio.to_thread(media_libs.prepare)
    from .timeshift import clean_leftovers
    await asyncio.to_thread(clean_leftovers)                  # pause-live-TV files of a previous run
    from .app_api import warm_posters
    poster_task = asyncio.create_task(warm_posters(DB_PATH))
    from .tmdb import warm_tmdb
    tmdb_task = asyncio.create_task(warm_tmdb(DB_PATH))
    adult_task = asyncio.create_task(adult_service.warm_up())
    from .subs_daily import run_daily as subs_daily
    subs_task = asyncio.create_task(subs_daily(DB_PATH))      # leftover subtitle downloads, before the reset
    from .adskip import run_nightly as adskip_nightly
    ads_task = asyncio.create_task(adskip_nightly(DB_PATH))   # ad breaks of new recordings, at night
    from .rec_tips import run_daily as rec_tips_daily
    tips_task = asyncio.create_task(rec_tips_daily(DB_PATH))  # recording tips from past recordings, at 05:00
    from .fixtures import run_daily as fixtures_daily
    fx_task = asyncio.create_task(fixtures_daily(DB_PATH))    # the football fixtures of today (ESPN)
    from . import sport as sport_mod
    sport_task = asyncio.create_task(sport_mod.run(DB_PATH))  # Sport: the matches per league and day, the tables
    from .today import warm_today
    warm_task = asyncio.create_task(warm_today(DB_PATH, stores["settings"]))   # Today stays warm (the Pi is slow)
    app = _make_app(stores, session)
    if await stores["admin_users"].count() == 0:     # a fresh install: the setup code in the log (and setup-code.txt)
        from .setup import setup_code
        setup_code(DB_PATH)
    from . import channel_check
    check_task = asyncio.create_task(channel_check.run(DB_PATH, app.get("stream_hub"), app.get("stream_slots")))  # the channel health check
    from . import films as films_mod
    films_task = asyncio.create_task(films_mod.run_importer(DB_PATH))   # the provider's movies in one table
    search_task = asyncio.create_task(films_mod.run_searcher(DB_PATH))  # the TMDB ids of the films we do not know
    from . import backup as backup_mod
    backup_task = asyncio.create_task(backup_mod.run_nightly(DB_PATH))   # the database backup, every night at 04:30
    from . import partner as partner_mod
    partner_task = asyncio.create_task(partner_mod.run(DB_PATH))   # the partner server's channels, guide, recordings
    runner = web.AppRunner(app, access_log=None, handle_signals=False)
    await runner.setup()
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((LISTEN_HOST, LISTEN_PORT))
    site = web.SockSite(runner, sock)
    await site.start()

    logger.info("listening on %s:%s", LISTEN_HOST, LISTEN_PORT)
    stop = asyncio.Event()
    try:
        await stop.wait()
    finally:
        epg_task.cancel()
        poster_task.cancel()
        tmdb_task.cancel()
        adult_task.cancel()
        subs_task.cancel()
        ads_task.cancel(); tips_task.cancel(); fx_task.cancel(); sport_task.cancel(); warm_task.cancel(); check_task.cancel()
        films_task.cancel(); search_task.cancel(); backup_task.cancel(); partner_task.cancel()
        await asyncio.gather(epg_task, poster_task, tmdb_task, adult_task, subs_task, ads_task, tips_task,
                             fx_task, sport_task, warm_task, check_task, films_task, search_task, backup_task, partner_task,
                             return_exceptions=True)
        await adult_service.site.close()
        await runner.cleanup()
        await session.close()


def main() -> None:
    try:
        asyncio.run(_run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
