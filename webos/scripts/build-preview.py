#!/usr/bin/env python3
"""Builds a preview page of the webOS app for a normal browser.

    python3 webos/scripts/build-preview.py <data.json> <out-dir>

The real app code from webos/app (CSS and JS, unchanged except that the
"playing" class goes on the TV frame instead of <body>) runs in a 1920x1080
frame scaled to the window. A stand-in for the App API answers from data.json
(an export of channels, guide, recordings and status, times moved to now).
The keyboard and on-screen buttons act as the remote. No video plays: a
placeholder shows what would be on.
"""
import json
import pathlib
import re
import sys

APP = pathlib.Path(__file__).resolve().parent.parent / "app"
data_path, out_dir = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
out_dir.mkdir(parents=True, exist_ok=True)

css = (APP / "css" / "app.css").read_text()
css = css.replace("html, body { margin: 0; width: 1920px; height: 1080px; overflow: hidden; }",
                  "#tv { margin: 0; width: 1920px; height: 1080px; overflow: hidden; position: relative; }")
css = re.sub(r"^body \{", "#tv {", css, flags=re.M)
css = css.replace("body.playing, body.playing html { background: transparent; }", "#tv.playing { background: transparent; }")
css = css.replace("body.playing", "#tv.playing")
js = {name: (APP / "js" / name).read_text() for name in ("logic.js", "nav.js", "app.js")}
js["app.js"] = js["app.js"].replace("document.body.classList", "document.getElementById('tv').classList")
appinfo = json.loads((APP / "appinfo.json").read_text())

page = """<title>TVProxy webOS Preview</title>
<meta name="claude:viewport-fit-sides" content="cover">
<style>
/* layout: a dark viewing room; the TV frame scaled to the width, the remote under it */
:root { --room: #0a0f10; --bezel: #1b1f20; --ink: #dee3e5; --dim: #9aa7a9; --accent: #4fd8eb; --red: #e53935; color-scheme: dark; }
body { background: var(--room); color: var(--ink); font: 15px/1.5 Inter, system-ui, sans-serif; padding-left: max(16px, env(safe-area-inset-left, 0px)); padding-right: max(16px, env(safe-area-inset-right, 0px)); padding-block: 20px 40px; }
.wrap { max-width: 1400px; margin: 0 auto; display: grid; gap: 16px; }
header h1 { margin: 0; font-size: 22px; font-weight: 600; letter-spacing: .01em; }
header p { margin: 4px 0 0; color: var(--dim); max-width: 75ch; }
.screen { background: var(--bezel); border-radius: 14px; padding: 10px; box-shadow: 0 20px 60px rgba(0,0,0,.6); }
#viewport { position: relative; width: 100%; overflow: hidden; border-radius: 6px; background: #000; }
#tv { transform-origin: 0 0; position: absolute; left: 0; top: 0; }
#picture { position: absolute; left: 0; top: 0; width: 1920px; height: 1080px; display: none; align-items: center; justify-content: center; flex-direction: column;
  background: radial-gradient(ellipse at 30% 30%, #12423f, #050808 70%); color: #cfe9ea; font-family: Arial, sans-serif; }
#picture .lg { font-size: 72px; font-weight: 700; }
#picture .sm { font-size: 34px; opacity: .8; margin-top: 12px; }
#picture .note { position: absolute; top: 40px; right: 56px; font-size: 26px; padding: 8px 18px; border: 2px solid #4fd8eb66; border-radius: 10px; color: #8fdfe9; }
#tv.playing #picture { display: flex; }
#tv.playing #video { display: none !important; }
.remote { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
.remote button { font: 600 14px/1 Inter, system-ui, sans-serif; color: var(--ink); background: #252b2c; border: 1px solid #3f484a; border-radius: 10px; padding: 10px 14px; cursor: pointer; min-width: 44px; }
.remote button:hover { background: #303637; }
.remote button:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.remote .red { background: var(--red); border-color: var(--red); color: #fff; }
.remote .ok { background: #004f58; border-color: #4fd8eb; }
.keys { color: var(--dim); font-size: 13px; }
.keys kbd { background: #252b2c; border: 1px solid #3f484a; border-radius: 5px; padding: 1px 6px; font: 12px ui-monospace, monospace; color: var(--ink); }
@media (max-width: 700px) { .keys { display: none; } }
""" + css + """
</style>
<div class="wrap">
  <header>
    <h1>TVProxy on the LG TV</h1>
    <p>The real webOS app (version """ + appinfo["version"] + """) at TV size, with channels, guide and recordings exported from the Pi. Use the keyboard or the buttons below as the remote. Video does not play here; a placeholder shows what would be on. Changes you make (favourites, recordings) stay in this page only.</p>
  </header>
  <div class="screen"><div id="viewport"><div id="tv">
    <div id="picture"><div class="note">preview: here the TV shows the stream</div><div class="lg" id="pic-title"></div><div class="sm" id="pic-sub"></div></div>
    <video id="video" preload="auto"></video>
    <div id="app"></div>
    <div id="overlay"></div>
    <div id="toast"></div>
  </div></div></div>
  <div class="remote" aria-label="Remote control">
    <button data-key="38" aria-label="Up">&#9650;</button><button data-key="40" aria-label="Down">&#9660;</button>
    <button data-key="37" aria-label="Left">&#9664;</button><button data-key="39" aria-label="Right">&#9654;</button>
    <button data-key="13" class="ok">OK</button><button data-key="461">Back</button>
    <button data-key="403" class="red">Red</button>
    <button data-key="33">CH +</button><button data-key="34">CH &minus;</button>
    <button data-key="49">1</button><button data-key="50">2</button><button data-key="51">3</button>
    <span class="keys"><kbd>arrows</kbd> move &middot; <kbd>Enter</kbd> OK &middot; <kbd>Esc</kbd> Back &middot; <kbd>R</kbd> red &middot; <kbd>PgUp</kbd>/<kbd>PgDn</kbd> channel &middot; <kbd>0-9</kbd> numbers</span>
  </div>
</div>
<script>
(function () {
  'use strict';
  var vp = document.getElementById('viewport'), tv = document.getElementById('tv');
  function fit() { var s = vp.clientWidth / 1920; tv.style.transform = 'scale(' + s + ')'; vp.style.height = (1080 * s) + 'px'; }
  window.addEventListener('resize', fit); fit();
  function send(code) {
    var e = new KeyboardEvent('keydown', { bubbles: true, cancelable: true });
    Object.defineProperty(e, 'keyCode', { get: function () { return code; } });
    document.dispatchEvent(e);
  }
  document.querySelectorAll('.remote button').forEach(function (b) { b.addEventListener('click', function () { send(Number(b.getAttribute('data-key'))); }); });
  // keyboard keys that a PC has no TV code for
  document.addEventListener('keydown', function (e) {
    if (e.__tv) return;
    var map = { r: 403, R: 403, i: 457, I: 457 };
    if (map[e.key] && !(document.activeElement && document.activeElement.tagName === 'INPUT')) { e.stopImmediatePropagation(); e.preventDefault(); send(map[e.key]); }
    if (e.key === 'ArrowUp' || e.key === 'ArrowDown' || e.key === 'PageUp' || e.key === 'PageDown' || e.key === ' ') { if (!(document.activeElement && document.activeElement.tagName === 'INPUT')) e.preventDefault(); }
  }, true);
  try {
    localStorage.setItem('tvproxy.token', JSON.stringify('preview'));
    if (localStorage.getItem('tvproxy.errorReports') === null) localStorage.setItem('tvproxy.errorReports', JSON.stringify('no'));
  } catch (e) { /* no storage: the app starts at sign-in */ }
  HTMLMediaElement.prototype.load = function () {};
  HTMLMediaElement.prototype.play = function () { return Promise.resolve(); };
  HTMLMediaElement.prototype.pause = function () {};

  fetch('data.json').then(function (r) { return r.json(); }).then(function (D) {
    var shift = Date.now() / 1000 - D.exported;
    var T = { start: 1, end: 1, at: 1, from: 1, to: 1, since: 1, updated_at: 1 };
    (function move(v) {
      if (Array.isArray(v)) { v.forEach(move); return; }
      if (v && typeof v === 'object') Object.keys(v).forEach(function (k) { if (T[k] && typeof v[k] === 'number') v[k] += shift; else move(v[k]); });
    })(D);
    var nextId = 9000;
    function reply(status, body) { return Promise.resolve({ ok: status < 300, status: status, json: function () { return Promise.resolve(body); }, text: function () { return Promise.resolve(JSON.stringify(body)); } }); }
    function nowNext() {
      var t = Date.now() / 1000, out = {};
      D.guide.slice().sort(function (a, b) { return a.start - b.start; }).forEach(function (p) {
        var s = out[p.channel_id] || (out[p.channel_id] = { channel_id: p.channel_id, now: null, next: null });
        if (p.start <= t && t < p.end && !s.now) s.now = p; else if (p.start > t && !s.next) s.next = p;
      });
      return Object.keys(out).map(function (k) { return out[k]; });
    }
    window.fetch = function (url, o) {
      o = o || {}; url = String(url);
      var method = o.method || 'GET', body = o.body ? JSON.parse(o.body) : null;
      if (url.indexOf('/api/app/v1') < 0) return Promise.reject(new TypeError('offline in the preview'));
      var p = url.split('/api/app/v1')[1], q = {};
      (p.split('?')[1] || '').split('&').forEach(function (kv) { if (kv) { var i = kv.indexOf('='); q[decodeURIComponent(kv.slice(0, i))] = decodeURIComponent(kv.slice(i + 1)); } });
      var path = p.split('?')[0];
      if (path === '/login') return reply(201, { token: 'preview', device: D.me.device, account: D.me.account, viewer: D.me.viewer });
      if (path === '/me') return reply(200, D.me);
      if (path === '/channels') return reply(200, { items: D.channels, total: D.channels.length, offset: 0 });
      if (path === '/guide/now') return reply(200, { items: nowNext(), at: Date.now() / 1000 });
      if (path === '/guide/search') { var t = (q.q || '').toLowerCase(); return reply(200, { items: D.guide.filter(function (x) { return x.title.toLowerCase().indexOf(t) >= 0 && x.end > Date.now() / 1000; }).slice(0, 80) }); }
      if (path === '/guide') {
        var ids = (q.channel_ids || '').split(',').map(Number), f = Number(q.from), to = Number(q.to);
        return reply(200, { items: D.guide.filter(function (x) { return (!q.channel_ids || ids.indexOf(x.channel_id) >= 0) && x.end > f && x.start < to; }), from: f, to: to });
      }
      if (path === '/status') return reply(200, D.status);
      if (path === '/library') return reply(200, { items: D.library });
      if (path === '/upcoming') return reply(200, { items: D.upcoming });
      if (path === '/media-link') return reply(200, { url: 'preview://recording', expires: 0 });
      if (path === '/favorites') { D.channels.forEach(function (c) { c.favorite = body.channel_ids.indexOf(c.id) >= 0; }); return reply(200, { channel_ids: body.channel_ids }); }
      if (path === '/recordings' && method === 'POST') {
        var c = D.channels.filter(function (x) { return x.id === body.channel_id; })[0], prog = D.guide.filter(function (x) { return x.id === body.program_id; })[0];
        var item = { kind: 'recording', id: nextId++, title: prog ? prog.title : body.title, channel: c ? c.name : (prog ? (D.channels.filter(function (x) { return x.id === prog.channel_id; })[0] || {}).name : ''),
          channel_id: c ? c.id : prog && prog.channel_id, start: prog ? prog.start - 300 : body.start, end: prog ? prog.end + 900 : body.end, state: 'scheduled', note: '', viewer: 'twan', badges: [], can_cancel: true, can_edit: true };
        D.upcoming.push(item); D.upcoming.sort(function (a, b) { return a.start - b.start; });
        return reply(201, { recording: { id: item.id, title: item.title }, note: 'Preview: nothing is recorded for real.' });
      }
      var m = /^\\/recordings\\/(\\d+)\\/cancel$/.exec(path);
      if (m) { D.upcoming = D.upcoming.filter(function (u) { return u.id !== Number(m[1]); }); return reply(204, null); }
      if (method !== 'GET') return reply(200, { ok: true });
      return reply(404, { error: { code: 'NOT_FOUND', message: 'Not in the preview' } });
    };
    ['logic.js', 'nav.js', 'app.js'].forEach(function (n) { var s = document.createElement('script'); s.textContent = SRC[n]; document.body.appendChild(s); });
    setInterval(function () {
      var a = window.TVProxyApp, p = a && a.state.playing;
      if (!p) return;
      document.getElementById('pic-title').textContent = p.title;
      var sub = '';
      if (p.mode === 'live' && p.group) { var nn = a.state.nowNext[p.variant.id]; sub = (nn && nn.now ? nn.now.title : '') + (p.variant.quality ? '  ·  ' + p.variant.quality : ''); }
      else sub = p.mode === 'recording' ? 'Recording' : 'Watching a running recording';
      document.getElementById('pic-sub').textContent = sub;
    }, 400);
  }, function () { document.getElementById('app').textContent = 'The preview data could not be loaded.'; });
})();
var SRC = """ + json.dumps(js) + """;
</script>
"""
(out_dir / "index.html").write_text(page)
(out_dir / "data.json").write_bytes(data_path.read_bytes()) if data_path.resolve() != (out_dir / "data.json").resolve() else None
print("preview:", out_dir / "index.html", f"{len(page) // 1024} KB")
