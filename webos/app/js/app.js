/* TVProxy for LG webOS (webOS 6 = Chrome 79): the same App API as the Android
   and desktop apps (/api/app/v1). The video is the TV's own player (<video>),
   which plays the MPEG-TS streams and AC-3 sound itself. No "?." or "??". */
(function () {
  'use strict';
  var VERSION = '1.13.1';
  var SERVERS = [['https://tv.berrie.uk', 'Pi (tv.berrie.uk)'], ['https://tv2.berrie.uk', 'srv01 (tv2.berrie.uk)']];
  var K = { BACK: 461, ESC: 27, BACKSPACE: 8, CH_UP: 33, CH_DOWN: 34, RED: 403, GREEN: 404, YELLOW: 405, BLUE: 406,
            PLAY: 415, PAUSE: 19, STOP: 413, REW: 412, FF: 417, INFO: 457, OK: 13, UP: 38, DOWN: 40, LEFT: 37, RIGHT: 39 };

  var store = {
    get: function (k, d) { try { var v = localStorage.getItem('tvproxy.' + k); return v === null ? d : JSON.parse(v); } catch (e) { return d; } },
    set: function (k, v) { try { localStorage.setItem('tvproxy.' + k, JSON.stringify(v)); } catch (e) { /* full */ } },
  };

  var S = {
    server: store.get('server', SERVERS[0][0]), token: store.get('token', null), email: store.get('email', ''),
    me: null, view: 'live', recTab: 'library', groups: [], channels: [], nowNext: {}, status: {}, library: null,
    upcoming: null, homeOk: {}, playing: null, guideKey: null, guideDay: 0, guideItems: null, lastKey: null,
    quality: store.get('quality', 'auto'), followId: null, warned: store.get('warned', []),
    hidden: store.get('hiddenGroups', []), startLast: store.get('startLast', false), reminders: store.get('reminders', []),
    watch: store.get('watch', {}), filmQ: '', liveTab: store.get('liveTab', ''), radioTab: store.get('radioTab', ''), filmGenre: store.get('filmGenre', '*'), clTab: null,
    guideTab: 'channel', searchQ: '', searchItems: null, gridFilter: 'fav', gridItems: {}, gridLoaded: null,
  };

  // --- helpers --------------------------------------------------------------------------

  function h(tag, attrs) {
    var el = document.createElement(tag);
    if (tag === 'img') el.setAttribute('loading', 'lazy');     // only when it comes into view
    if (attrs) for (var k in attrs) {
      var v = attrs[k];
      if (v === null || v === undefined || v === false) continue;
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k === 'style') for (var s in v) el.style[s] = v[s];
      else if (k.indexOf('on') === 0) el.addEventListener(k.slice(2), v);
      else el.setAttribute(k, v === true ? '' : v);
    }
    for (var i = 2; i < arguments.length; i++) append(el, arguments[i]);
    return el;
  }
  function append(el, c) {
    if (c === null || c === undefined || c === false) return;
    if (Array.isArray(c)) { for (var i = 0; i < c.length; i++) append(el, c[i]); return; }
    el.appendChild(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  function btn(label, onclick, cls, id, auto) {
    return h('div', { class: 'btn f' + (cls ? ' ' + cls : ''), onclick: onclick, 'data-id': id || null, 'data-autofocus': auto || null }, label);
  }
  var pad = function (n) { return (n < 10 ? '0' : '') + n; };
  function fmtTime(t) { var d = new Date(t * 1000); return pad(d.getHours()) + ':' + pad(d.getMinutes()); }
  function fmtDay(t) {
    var d = new Date(t * 1000), today = new Date(); today.setHours(0, 0, 0, 0);
    var day = new Date(d.getTime()); day.setHours(0, 0, 0, 0);
    var diff = Math.round((day - today) / 86400000);
    if (diff === 0) return 'Today'; if (diff === 1) return 'Tomorrow'; if (diff === -1) return 'Yesterday';
    return d.toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' });
  }
  function clock(s) { s = Math.max(0, Math.floor(s)); var hh = Math.floor(s / 3600), mm = Math.floor(s / 60) % 60, ss = s % 60; return (hh ? hh + ':' + (mm < 10 ? '0' : '') : '') + mm + ':' + (ss < 10 ? '0' : '') + ss; }
  function fmtDur(s) { var m = Math.floor(s / 60); return m >= 60 ? Math.floor(m / 60) + ' h ' + (m % 60) + ' min' : m + ' min'; }
  function now() { return Date.now() / 1000; }
  var toastTimer;
  function toast(msg) {
    var t = document.getElementById('toast'); t.textContent = msg; t.classList.add('show');
    clearTimeout(toastTimer); toastTimer = setTimeout(function () { t.classList.remove('show'); }, 4500);
  }
  function logo(url) {
    var box = h('div', { class: 'logo-box' });
    if (url) { var img = h('img', { src: url }); img.onerror = function () { img.remove(); }; box.appendChild(img); }
    return box;
  }
  function badge(text, color) {
    return h('span', { class: 'badge', text: text, style: { color: color, background: 'rgba(255,255,255,.08)', border: '1px solid ' + color } });
  }

  // --- API -------------------------------------------------------------------------------

  function ApiError(status, code, message, viewers) { this.status = status; this.code = code; this.message = message; this.viewers = viewers || []; }
  function api(method, path, body, opts) {
    opts = opts || {};
    var headers = { 'Accept': 'application/json' };
    for (var hk in (opts.headers || {})) headers[hk] = opts.headers[hk];
    if (S.token) headers.Authorization = 'Bearer ' + S.token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    var ctrl = new AbortController();
    var timer = setTimeout(function () { ctrl.abort(); }, 20000);
    return fetch(S.server + '/api/app/v1' + path, { method: method, headers: headers, body: body === undefined ? undefined : JSON.stringify(body), signal: ctrl.signal })
      .then(function (r) {
        clearTimeout(timer);
        if (r.status === 304) return opts.raw ? { status: 304 } : null;
        if (r.status === 204) return null;
        return r.text().then(function (text) {
          var data = null;
          try { data = text ? JSON.parse(text) : null; } catch (e) { /* not JSON */ }
          if (!r.ok) {
            var err = data && data.error;
            if (r.status >= 500) report('server', 'HTTP ' + r.status + ' on ' + method + ' ' + path.split('?')[0], text.slice(0, 500));
            throw new ApiError(r.status, err ? err.code : 'HTTP_' + r.status, err ? err.message : 'The server answered ' + r.status, err && err.viewers);
          }
          return opts.raw ? { status: r.status, etag: r.headers.get('ETag'), data: data } : data;
        });
      }, function () {
        clearTimeout(timer);
        throw new ApiError(0, 'NETWORK', 'No connection to ' + S.server);
      });
  }
  /** Like api(), but a 401 signs out and other errors become a message (null). */
  function guard(method, path, body) {
    return api(method, path, body).catch(function (e) {
      if (e.status === 401 && S.token) { signedOut('Signed out: ' + e.message); return null; }
      toast(e.message || String(e));
      return null;
    });
  }

  // --- error reports (opt-in) ------------------------------------------------------------------

  function report(kind, message, details, context) {
    if (store.get('errorReports', '') !== 'yes') return;
    var pending = store.get('pendingReports', []);
    pending.push({ kind: kind, message: String(message || '').slice(0, 500), details: String(details || '').slice(0, 8000),
      context: context || '', at: now(), platform: 'webos', os: navigator.userAgent.slice(0, 60), app_version: VERSION });
    store.set('pendingReports', pending.slice(-50));
    sendReports();
  }
  var sending = false;
  function sendReports() {
    var pending = store.get('pendingReports', []);
    if (sending || !pending.length || !S.token || store.get('errorReports', '') !== 'yes') return;
    sending = true;
    api('POST', '/errors', { items: pending }).then(function () { store.set('pendingReports', []); })
      .catch(function () { /* next time */ }).then(function () { sending = false; });
  }
  window.addEventListener('error', function (e) {
    report('crash', (e.error && e.error.name ? e.error.name + ': ' : '') + e.message, (e.error && e.error.stack) || (e.filename + ':' + e.lineno));
  });
  window.addEventListener('unhandledrejection', function (e) {
    var r = e.reason || {};
    if (r instanceof ApiError) return;     // shown to the user already
    report('app', 'Unhandled: ' + (r.message || String(r)), r.stack || '');
  });

  // --- channels ------------------------------------------------------------------------------

  // the logic without a screen is in logic.js (tested with node)
  var groupChannels = Logic.groupChannels;
  function pick(g) { return Logic.pick(g, S.quality); }
  function nowFor(g) { for (var i = 0; i < g.ids.length; i++) if (S.nowNext[g.ids[i]]) return S.nowNext[g.ids[i]]; return null; }
  function groupOf(id) { return S.groups.filter(function (g) { return g.ids.indexOf(id) >= 0; })[0] || null; }
  function progressOf(nn) { return nn && nn.now ? Math.max(0, Math.min(1, (now() - nn.now.start) / (nn.now.end - nn.now.start))) : 0; }

  // --- data --------------------------------------------------------------------------------------

  // The lists are kept on the TV (cache.js): at start the app shows its copy at once, then asks
  // the Pi (the master) with the copy's ETag and ?delta=1: "304 nothing changed", only the
  // changed items, or the whole list. Checked again now and then, and when the app comes back.

  var renderQueued = false;
  function a0() { var a = document.activeElement; return a && a.tagName === 'INPUT' ? 1500 : 0; }
  /** Redraw once (several lists arriving together = one redraw), and only when the page shows that data. */
  function changed(views) {
    if (S.playing || renderQueued || (views && views.indexOf(S.view) < 0)) return;
    renderQueued = true;
    (function later() {
      setTimeout(function () {
        var a = document.activeElement;
        if (a && a.tagName === 'INPUT' && document.getElementById('app').contains(a)) { setTimeout(later, 0); return; }  // not while typing
        renderQueued = false; if (!S.playing) render();
      }, a0());
    })();
  }
  function filmOf(f) {
    return { id: f.id, film: true, kind: f.kind, title: f.title, group: f.group, state: f.state, convert: f.progress_convert || 0,
      container: f.container, duration_s: f.duration_s || 0, start: f.start, sources: f.sources || [], progress: f.progress, markers: [],
      posters: f.posters || [], overview: f.overview || '', year: f.year || '', rating: f.rating || null,
      vod: f.vod || null, poster: f.poster || '' };
  }
  var LISTS = {
    channels: { path: '/channels?limit=5000', id: 'id', apply: function (items) { S.channels = items; S.groups = groupChannels(items); changed(['live', 'guide', 'settings']); } },
    nownext: { path: '/guide/now', id: 'channel_id', apply: function (items) { S.nowNext = {}; items.forEach(function (n) { S.nowNext[n.channel_id] = n; }); patchNowNext(); } },
    library: { path: '/library', id: 'id', apply: function (items) { S.library = items; probeHome(); changed(['recordings']); } },
    films: { path: '/films', id: 'id', apply: function (items, extra) {
      S.filmsAvailable = extra.available !== false; S.filmsReason = extra.reason || '';
      S.films = items.map(filmOf); probeHome(); changed(['films', 'recordings']);
    } },
    radio: { path: '/radio', id: 'id', apply: function (items) { S.stations = items; changed(['radio']); } },
  };
  var copies = {}, syncing = {};
  function cacheOwner() { return S.server + '|' + String(S.token || '').slice(-16); }
  /** The copies on the TV, shown at once (the guide's "now" only when it is recent). */
  function loadCopies() {
    return Promise.all(Object.keys(LISTS).map(function (name) {
      return Cache.get(name).then(function (c) {
        if (!c || c.owner !== cacheOwner() || !c.items) return;
        if (name === 'nownext' && !(c.extra && now() - c.extra.at < 600)) { c.etag = null; copies[name] = c; return; }
        copies[name] = c; LISTS[name].apply(c.items, c.extra || {});
      });
    }));
  }
  var BODY_KEYS = ['items', 'changed', 'removed', 'order', 'delta', 'base'];
  function sync(name) {
    if (syncing[name]) return syncing[name];
    var L = LISTS[name], c = copies[name], headers = {};
    if (c && c.etag) headers['If-None-Match'] = c.etag;
    var p = api('GET', L.path + (L.path.indexOf('?') >= 0 ? '&' : '?') + 'delta=1', undefined, { headers: headers, raw: true }).then(function (res) {
      if (res.status === 304) return false;
      var body = res.data || {}, items = body.items || [];
      if (body.delta) {
        items = c ? Cache.merge(c.items, body, L.id) : null;
        if (!items) { copies[name] = null; syncing[name] = null; return sync(name); }   // copy did not fit: whole list
      }
      var extra = {}; for (var k in body) if (BODY_KEYS.indexOf(k) < 0) extra[k] = body[k];
      copies[name] = { owner: cacheOwner(), etag: res.etag, items: items, extra: extra };
      Cache.set(name, copies[name]);
      L.apply(items, extra);
      return true;
    }).catch(function (e) {
      if (e.status === 401 && S.token) { signedOut('Signed out: ' + e.message); return false; }
      if (!c) { if (name === 'films') { S.films = []; changed(['films']); } toast(e.message || String(e)); }
      return false;                         // a copy is there: keep showing it, try again later
    }).then(function (r) { syncing[name] = null; return r; });
    syncing[name] = p;
    return p;
  }
  /** The guide's now/next changed: only the channel rows on screen are rebuilt, not the page. */
  function patchNowNext() {
    if (S.view !== 'live' || S.playing) return;
    var rows = document.querySelectorAll('#app .ch[data-id^="ch-"]'), by = {}, cur = Nav.current();
    S.groups.forEach(function (g) { by[g.key] = g; });
    for (var i = 0; i < rows.length; i++) {
      var g = by[rows[i].getAttribute('data-id').slice(3)];
      if (!g) continue;
      var row = channelRow(g);
      rows[i].parentNode.replaceChild(row, rows[i]);
      if (rows[i] === cur) Nav.focus(row, true);
    }
  }

  function loadAll() {
    return Promise.all([sync('channels'), sync('nownext'), loadStatus(), sync('library'), loadUpcoming(), sync('films'), sync('radio')]);
  }
  function loadChannels() { return sync('channels'); }
  function loadNowNext() { return sync('nownext'); }
  function loadStatus() { return api('GET', '/status').then(function (s) { S.status = s; updateStatus(); checkFollow(); }, function () {}); }
  function loadLibrary() { return sync('library'); }
  function loadFilms() { return sync('films'); }
  function loadRadio() { return sync('radio'); }
  function loadUpcoming() {
    var manager = S.me && (S.me.account.role === 'owner' || S.me.account.role === 'admin');
    return guard('GET', '/upcoming' + (manager ? '?all=1' : '')).then(function (r) { if (r) { S.upcoming = r.items; changed(['recordings', 'guide']); checkSoon(); } });
  }
  function origin(u) { return Logic.origin(u); }
  /** Is srv01 (home) reachable from here? Then recordings come from there: faster, and no load on the Pi. */
  function probeHome() {
    var seen = {};
    (S.library || []).concat(S.films || []).forEach(function (r) { (r.sources || []).forEach(function (s) { if (s.where === 'home') seen[origin(s.url)] = true; }); });
    Object.keys(seen).forEach(function (o) {
      var ctrl = new AbortController(); setTimeout(function () { ctrl.abort(); }, 1500);
      fetch(o + '/health', { mode: 'no-cors', signal: ctrl.signal }).then(function () { S.homeOk[o] = true; }, function () { S.homeOk[o] = false; });
    });
  }
  function orderedSources(r) { return Logic.orderedSources(r, S.homeOk); }
  function resumeAt(r) { return Logic.resumeAt(r); }

  // --- session ---------------------------------------------------------------------------------

  function signedOut(why) {
    S.token = null; store.set('token', null); S.me = null; copies = {}; Cache.clear(); stopVideo(); S.view = 'login'; render(); if (why) toast(why);
  }
  function start() {
    if (!S.token) { S.view = 'login'; render(); return; }
    S.view = 'live';
    loadCopies().then(function () { changed(null); });
    api('GET', '/me').then(function (me) {
      S.me = me; changed(null);
      loadAll().then(function () {
        if (S.startLast && !S.playing) { var g = S.groups.filter(function (x) { return x.key === store.get('lastChannel', ''); })[0]; if (g) playLive(g); }
      });
      askErrorReports(); sendReports();
    }, function (e) {
      if (e.status === 401) signedOut(); else { S.view = 'live'; render(); toast(e.message); loadAll(); }
    });
  }

  // --- views -------------------------------------------------------------------------------------

  function render() {
    if (S.playing) { renderOsd(); return; }
    var keep = Nav.currentId();
    var app = document.getElementById('app');
    app.innerHTML = '';
    if (S.view === 'login' || !S.token) { app.appendChild(loginView()); Nav.refresh(keep); return; }
    var page;
    if (S.view === 'guide') page = guideView();
    else if (S.view === 'recordings') page = recordingsView();
    else if (S.view === 'films') page = filmsView();
    else if (S.view === 'radio') page = radioView();
    else if (S.view === 'settings') page = settingsView();
    else page = liveView();
    app.appendChild(h('div', { class: 'shell' }, menu(), h('div', { class: 'page', 'data-zone': 'page' }, page)));
    if (!document.querySelector('#overlay .scrim')) Nav.refresh(keep);
  }

  function menu() {
    function item(view, label) {
      return h('div', { class: 'item f' + (S.view === view ? ' active' : ''), 'data-id': 'menu-' + view,
        onclick: function () {
          S.view = view; render(); Nav.refresh('menu-' + view);
          var list = { recordings: 'library', films: 'films', radio: 'radio' }[view];
          if (list) sync(list);                      // a quick "anything new?" (usually 304)
          if (view === 'recordings') loadUpcoming(); // the page that changes most: always checked
        } }, label);
    }
    return h('div', { class: 'menu', 'data-zone': 'menu' }, h('div', { class: 'logo' }, h('img', { src: 'icon.png' }), h('span', { text: 'Berrie TV' })),
      item('live', 'Live TV'), item('guide', 'Guide'), item('recordings', 'Recordings'), item('films', 'Films'), item('radio', 'Radio'), h('div', { class: 'spacer' }), item('settings', 'Settings'));
  }

  function statusText(s) {
    if (s.state === 'recording' && s.recording) return ['var(--live)', 'Recording ' + s.recording.title + ' until ' + fmtTime(s.recording.end)];
    if (s.state === 'recording') return ['var(--live)', 'Stream in use by the recorder'];
    if (s.state === 'watching') { var v = (s.streams || []).filter(function (x) { return x.kind === 'viewer'; })[0]; return ['var(--warn)', 'Watching' + (v ? ' ' + v.channel : '')]; }
    return ['var(--ok)', 'Stream free' + (s.next_recording ? ' · next recording ' + fmtDay(s.next_recording.start) + ' ' + fmtTime(s.next_recording.start) : '')];
  }
  function statusBar() { var t = statusText(S.status || {}); return h('div', { class: 'status', id: 'status' }, h('span', { class: 'dot', style: { background: t[0] } }), t[1]); }
  function updateStatus() { var el = document.getElementById('status'); if (el) el.parentNode.replaceChild(statusBar(), el); }

  function channelRow(g) {
    var nn = nowFor(g);
    return h('div', { class: 'ch f', 'data-id': 'ch-' + g.key, onclick: function () { playLive(g); } },
      h('div', { class: 'num', text: g.number }), logo(g.logo),
      h('div', { class: 'grow' }, h('div', { class: 'name ellipsis' }, (g.favorite ? '★ ' : '') + g.name),
        nn && nn.now ? [h('div', { class: 'now ellipsis', text: nn.now.title + ' · until ' + fmtTime(nn.now.end) }),
          h('div', { class: 'bar' }, h('i', { style: { width: (progressOf(nn) * 100) + '%' } }))] : null),
      g.variants.length > 1 ? h('div', { class: 'sub', text: g.variants.map(function (v) { return v.quality || 'SD'; }).join(' ') }) : null);
  }

  /** A long list in pieces of 40 (nav.js asks for the next piece near the end); far enough to hold keepId. */
  var CHUNK = 40;
  function lazyFill(list, entries, build, keepId) {
    var shown = 0, want = CHUNK;
    if (keepId) for (var i = 0; i < entries.length; i++) if (entries[i].id === keepId) { want = i + CHUNK; break; }
    list.setAttribute('data-lazy', '');
    list._more = function () {
      var end = Math.min(entries.length, shown + CHUNK);
      for (; shown < end; shown++) list.appendChild(build(entries[shown]));
    };
    do list._more(); while (shown < want && shown < entries.length);
  }

  /** A row of tabs (scrolls sideways when there are many); tabs: [{key, label}], the chosen one marked. */
  function groupTabs(prefix, tabs, chosen, choose) {
    return h('div', { class: 'tabs grouptabs', 'data-scroll': true },
      tabs.map(function (t, i) {
        return btn(t.label, function () { choose(t.key); }, t.key === chosen ? 'on' : '', prefix + i);
      }));
  }
  /** The channel groups as tabs: Favourites first (when there are any), then the groups in their order. */
  function channelTabs() {
    var favs = S.groups.filter(function (g) { return g.favorite; }), tabs = [], by = {}, sections = {};
    if (favs.length) {
      // most watched first (on this TV, lately), then NL and TR in the order of their remotes
      var parts = Logic.orderFavourites(favs, S.watch, now());
      tabs.push({ key: '\u2605', label: '\u2605 Favourites' });
      by['\u2605'] = []; sections['\u2605'] = [];
      parts.forEach(function (p) { sections['\u2605'].push({ title: p.title, at: by['\u2605'].length }); by['\u2605'] = by['\u2605'].concat(p.items); });
    }
    var groupTabs_ = [];
    visibleGroups().forEach(function (g) {
      if (!by[g.group]) { by[g.group] = []; groupTabs_.push({ key: g.group, label: g.group }); }
      by[g.group].push(g);
    });
    // first NL Algemeen, NL Sport and TR Sport, then the other groups in their usual order
    var FIRST = [/^netherland\s*-\s*algemeen$/i, /^netherland\s*-\s*sport$/i, /^t(ü|u)rkiye\s*-\s*sport$/i];
    function prio(t) { for (var i = 0; i < FIRST.length; i++) if (FIRST[i].test(t.key)) return i; return FIRST.length; }
    groupTabs_ = groupTabs_.map(function (t, i) { return { t: t, i: i }; })
      .sort(function (a, b) { return (prio(a.t) - prio(b.t)) || (a.i - b.i); }).map(function (x) { return x.t; });
    tabs = tabs.concat(groupTabs_);
    return { tabs: tabs, by: by, sections: sections };
  }
  function pickTab(tabs, wanted) {
    for (var i = 0; i < tabs.length; i++) if (tabs[i].key === wanted) return wanted;
    return tabs.length ? tabs[0].key : null;
  }

  function visibleGroups() { return S.groups.filter(function (g) { return S.hidden.indexOf(g.group) < 0; }); }

  function liveView() {
    var ct = channelTabs(), tab = pickTab(ct.tabs, S.liveTab);
    if (tab && tab !== S.liveTab) { S.liveTab = tab; store.set('liveTab', tab); }   // stays put when a tab appears
    var list = h('div', { class: 'scroll', style: { top: '330px' } });
    if (!S.groups.length) list.appendChild(h('div', { class: 'sub', text: 'Loading channels…' }));
    var entries = [], heads = ct.sections[tab] || [];
    (ct.by[tab] || []).forEach(function (g, i) {
      heads.forEach(function (sct) { if (sct.at === i && heads.length > 1) entries.push({ section: sct.title }); });
      entries.push({ g: g, id: 'ch-' + g.key });
    });
    lazyFill(list, entries, function (e) { return e.section ? h('div', { class: 'section', text: e.section }) : channelRow(e.g); }, Nav.currentId());
    return [h('div', { class: 'title', text: 'Live TV' }), statusBar(),
      groupTabs('lt-', ct.tabs, tab, function (key) { S.liveTab = key; store.set('liveTab', key); render(); }),
      h('div', { class: 'sub', style: { position: 'absolute', bottom: '8px', right: '64px', fontSize: '20px' } }, h('span', { style: { color: '#ff5252' }, text: '● ' }), 'Red: options for a channel'),
      list];
  }

  /** The channel the focus is on (a row in the live list or the channel list). */
  function focusedGroup() {
    var id = Nav.currentId() || '';
    var key = id.indexOf('ch-') === 0 ? id.slice(3) : id.indexOf('cl-') === 0 ? id.slice(3) : null;
    return key ? S.groups.filter(function (g) { return g.key === key; })[0] || null : null;
  }

  function recordNow(g) {
    var nn = nowFor(g), t = now();
    var end = (nn && nn.now ? nn.now.end : t + 7200) + 300;
    guard('POST', '/recordings', { channel_id: pick(g).id, start: t, end: end, title: nn && nn.now ? nn.now.title : g.name,
      time_zone: Intl.DateTimeFormat().resolvedOptions().timeZone }).then(function (r) {
      if (r) { toast('Recording ' + g.name + ' until ' + fmtTime(end) + (r.note ? ' · ' + r.note : '')); loadUpcoming(); }
    });
  }

  function toggleFavourite(g) {
    var ids = S.channels.filter(function (c) { return c.favorite; }).map(function (c) { return c.id; });
    if (g.favorite) ids = ids.filter(function (id) { return g.ids.indexOf(id) < 0; }); else ids.push(g.variants[0].id);
    guard('PUT', '/favorites', { channel_ids: ids }).then(function (r) {
      if (!r) return;
      S.channels.forEach(function (c) { c.favorite = r.channel_ids.indexOf(c.id) >= 0; });
      S.groups = groupChannels(S.channels); render();
      toast(g.favorite ? 'Removed from favourites' : 'Added to favourites');
    });
  }

  function channelOptions(g) {
    var nn = nowFor(g), actions = [btn('Watch', function () { closeDialog(); playLive(g); }, 'primary', null, true)];
    g.variants.length > 1 && g.variants.forEach(function (v) { actions.push(btn('▶ ' + (v.quality || 'SD'), function () { closeDialog(); playLive(g, v); })); });
    actions.push(btn(g.favorite ? '★ Remove favourite' : '☆ Favourite', function () { closeDialog(); toggleFavourite(g); }));
    actions.push(btn('● Record now', function () { closeDialog(); recordNow(g); }, 'danger'));
    actions.push(btn('Guide', function () { closeDialog(); stopVideoQuiet(); S.view = 'guide'; S.guideTab = 'channel'; S.guideKey = g.key; render(); }));
    actions.push(btn('Hide group “' + g.group + '”', function () {
      closeDialog(); S.hidden = S.hidden.concat([g.group]); store.set('hiddenGroups', S.hidden); render(); toast('Hidden; show it again in Settings');
    }));
    dialog(g.number + '  ' + g.name, [nn && nn.now ? h('div', { class: 'sub', text: 'Now: ' + nn.now.title + ' · until ' + fmtTime(nn.now.end) }) : null,
      nn && nn.next ? h('div', { class: 'sub', text: 'Next: ' + fmtTime(nn.next.start) + ' ' + nn.next.title }) : null], actions);
  }

  // guide: one channel per day, a grid of the favourites, or search
  function guideView() {
    var tabs = h('div', { class: 'tabs' },
      btn('Channel', function () { S.guideTab = 'channel'; render(); }, S.guideTab === 'channel' ? 'on' : '', 'gt-channel'),
      btn('Grid', function () { S.guideTab = 'grid'; render(); }, S.guideTab === 'grid' ? 'on' : '', 'gt-grid'),
      btn('Search', function () { S.guideTab = 'search'; render(); }, S.guideTab === 'search' ? 'on' : '', 'gt-search'));
    var body = S.guideTab === 'grid' ? guideGrid() : S.guideTab === 'search' ? guideSearch() : guideChannel();
    return [h('div', { class: 'title', text: 'Guide' }), tabs].concat(body);
  }

  function guideChannel() {
    var g = S.groups.filter(function (x) { return x.key === S.guideKey; })[0] || S.groups.filter(function (x) { return x.favorite; })[0] || S.groups[0];
    if (!g) return [h('div', { class: 'sub', text: 'Loading…' })];
    var day = new Date(); day.setHours(0, 0, 0, 0);
    var from = day.getTime() / 1000 + S.guideDay * 86400, to = from + 86400;
    var key = g.key + '|' + from;
    if (S.guideLoaded !== key) {
      S.guideLoaded = key; S.guideItems = null;
      guard('GET', '/guide?from=' + Math.floor(from) + '&to=' + Math.floor(to) + '&channel_ids=' + g.ids.join(',')).then(function (r) {
        if (S.guideLoaded !== key) return;
        S.guideItems = r ? Logic.dedupe(r.items) : []; render();
      });
    }
    var head = h('div', { class: 'row', style: { marginBottom: '16px' } },
      btn('◀', function () { stepChannel(g, -1); }, null, 'g-prev'), logo(g.logo), h('div', { class: 'grow', style: { fontSize: '34px' } }, g.name),
      btn('▶', function () { stepChannel(g, 1); }, null, 'g-next'), btn('Watch', function () { playLive(g); }, 'primary', 'g-watch'));
    var days = h('div', { class: 'tabs' });
    for (var i = 0; i < 7; i++) (function (i) {
      var label = i === 0 ? 'Today' : i === 1 ? 'Tomorrow' : new Date((day.getTime() / 1000 + i * 86400) * 1000).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric' });
      days.appendChild(btn(label, function () { S.guideDay = i; render(); }, S.guideDay === i ? 'on' : '', 'day-' + i));
    })(i);
    var list = h('div', { class: 'scroll', style: { top: '420px' } });
    var t = now();
    if (S.guideItems === null) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
    else if (!S.guideItems.length) list.appendChild(h('div', { class: 'sub', text: 'No guide for this day' }));
    else S.guideItems.forEach(function (p) { list.appendChild(programmeRow(p, g, false, t)); });
    return [head, days, list];
  }

  function programmeRow(p, g, showChannel, t) {
    var on = p.start <= t && p.end > t;
    var planned = Logic.plannedFor(S.upcoming, g ? g.ids : [p.channel_id], p);
    var reminded = S.reminders.some(function (r) { return r.id === p.id; });
    return h('div', { class: 'prog f' + (on ? ' onair' : ''), 'data-id': 'p-' + p.id, 'data-autofocus': on || null, onclick: function () { programmeDialog(p, g); } },
      h('div', { class: 'time', style: showChannel ? { width: '300px' } : null, text: showChannel ? fmtDay(p.start) + ' ' + fmtTime(p.start) : fmtTime(p.start) }),
      h('div', { class: 'grow ellipsis', text: p.title + (showChannel && g ? '  ·  ' + g.name : '') }),
      reminded ? badge('reminder', 'var(--warn)') : null,
      planned ? badge(planned.state === 'recording' ? '● recording' : planned.state === 'skipped' ? 'skipped' : '● planned', planned.state === 'skipped' ? 'var(--muted)' : 'var(--live)') : null);
  }

  var GRID_PX_PER_MIN = 7;
  function guideGrid() {
    var favs = S.groups.filter(function (g) { return g.favorite; });
    var names = []; visibleGroups().forEach(function (g) { if (names.indexOf(g.group) < 0) names.push(g.group); });
    if (S.gridFilter !== 'fav' && names.indexOf(S.gridFilter) < 0) S.gridFilter = 'fav';
    var rows = S.gridFilter === 'fav' ? (favs.length ? favs : visibleGroups().slice(0, 25)) : S.groups.filter(function (g) { return g.group === S.gridFilter; }).slice(0, 60);
    var t = now(), from = Math.floor((t - 1800) / 1800) * 1800, to = from + 8 * 3600;
    var key = S.gridFilter + '|' + from;
    if (S.gridLoaded !== key) {
      S.gridLoaded = key; S.gridItems = {};
      var ids = []; rows.forEach(function (g) { ids = ids.concat(g.ids); });
      guard('GET', '/guide?from=' + from + '&to=' + to + '&channel_ids=' + ids.join(',')).then(function (r) {
        if (S.gridLoaded !== key || !r) return;
        rows.forEach(function (g) { S.gridItems[g.key] = Logic.dedupe(r.items.filter(function (p) { return g.ids.indexOf(p.channel_id) >= 0; })); });
        render();
      });
    }
    var filters = h('div', { class: 'tabs', style: { overflow: 'hidden', whiteSpace: 'nowrap' } },
      btn('★ Favourites', function () { S.gridFilter = 'fav'; render(); }, S.gridFilter === 'fav' ? 'on' : '', 'gf-fav'),
      names.slice(0, 6).map(function (n) { return btn(n, function () { S.gridFilter = n; render(); }, S.gridFilter === n ? 'on' : '', 'gf-' + n); }));
    var width = (to - from) / 60 * GRID_PX_PER_MIN;
    var box = h('div', { 'data-scroll': true, style: { position: 'absolute', left: '36px', right: '44px', top: '408px', bottom: '0', overflow: 'hidden', padding: '12px 20px' } });
    var inner = h('div', { style: { position: 'relative', width: (260 + width) + 'px' } });
    var head = h('div', { style: { position: 'relative', height: '44px', marginLeft: '260px' } });
    for (var m = 0; m < 8 * 60; m += 30) head.appendChild(h('div', { class: 'sub', style: { position: 'absolute', left: (m * GRID_PX_PER_MIN) + 'px' }, text: fmtTime(from + m * 60) }));
    inner.appendChild(head);
    rows.forEach(function (g) {
      var row = h('div', { style: { position: 'relative', height: '96px', borderTop: '1px solid #252b2c' } },
        h('div', { class: 'row', style: { position: 'absolute', left: '0', width: '250px', top: '12px' } }, logo(g.logo), h('div', { class: 'ellipsis', style: { fontSize: '22px' }, text: g.name })));
      (S.gridItems[g.key] || []).forEach(function (p) {
        var s0 = Math.max(p.start, from), e0 = Math.min(p.end, to);
        if (e0 <= s0) return;
        var on = p.start <= t && p.end > t;
        var planned = Logic.plannedFor(S.upcoming, g.ids, p);
        row.appendChild(h('div', { class: 'f', 'data-id': 'gp-' + p.id, 'data-autofocus': on && g === rows[0] || null, onclick: function () { programmeDialog(p, g); },
          style: { position: 'absolute', top: '8px', height: '78px', left: (260 + (s0 - from) / 60 * GRID_PX_PER_MIN) + 'px', width: Math.max(8, (e0 - s0) / 60 * GRID_PX_PER_MIN - 6) + 'px',
                   background: on ? 'var(--primary-container)' : 'var(--c-high)', borderRadius: '14px', padding: '6px 12px', overflow: 'hidden', boxSizing: 'border-box' } },
          h('div', { class: 'ellipsis', style: { fontSize: '22px', fontWeight: 600 }, text: (planned ? '● ' : '') + p.title }),
          h('div', { class: 'sub', style: { fontSize: '18px' }, text: fmtTime(p.start) + '–' + fmtTime(p.end) })));
      });
      if (t > from && t < to) row.appendChild(h('div', { style: { position: 'absolute', top: '0', bottom: '0', width: '3px', background: 'var(--live)', left: (260 + (t - from) / 60 * GRID_PX_PER_MIN) + 'px' } }));
      inner.appendChild(row);
    });
    box.appendChild(inner);
    return [filters, box];
  }

  function guideSearch() {
    var input = h('input', { class: 'f', type: 'text', value: S.searchQ, placeholder: 'PSV, Formule 1, Galatasaray…', 'data-id': 'search-in', 'data-autofocus': true });
    input.addEventListener('change', function () { runSearch(input.value); });
    input.addEventListener('keydown', function (e) { if (e.keyCode === 13) { runSearch(input.value); input.blur(); } });
    var list = h('div', { class: 'scroll', style: { top: '420px' } });
    var t = now();
    if (S.searchQ.length < 2) list.appendChild(h('div', { class: 'sub', text: 'Type at least 2 letters and press OK: the coming 7 days are searched' }));
    else if (S.searchItems === null) list.appendChild(h('div', { class: 'sub', text: 'Searching…' }));
    else if (!S.searchItems.length) list.appendChild(h('div', { class: 'sub', text: 'Nothing found in the coming 7 days' }));
    else S.searchItems.forEach(function (p) { list.appendChild(programmeRow(p, groupOf(p.channel_id), true, t)); });
    return [h('div', { class: 'field', style: { width: '900px' } }, input, h('div', { style: { marginTop: '16px' } }, btn('Search', function () { runSearch(input.value); }, 'primary', 'search-go'))), list];
  }
  function runSearch(q) {
    S.searchQ = String(q || '').trim(); S.searchItems = null; render();
    if (S.searchQ.length < 2) return;
    guard('GET', '/guide/search?q=' + encodeURIComponent(S.searchQ)).then(function (r) { S.searchItems = r ? r.items : []; render(); Nav.refresh('search-go'); });
  }

  function stepChannel(g, step) {
    var i = S.groups.indexOf(g); var n = S.groups[(i + step + S.groups.length) % S.groups.length];
    S.guideKey = n.key; render(); Nav.refresh(step < 0 ? 'g-prev' : 'g-next');
  }
  function programmeDialog(p, g) {
    var t = now(), actions = [];
    g = g || groupOf(p.channel_id);
    if (p.start <= t && p.end > t && g) actions.push(btn('Watch', function () { closeDialog(); playLive(g); }, 'primary', null, true));
    if (p.end > t) actions.push(btn('● Record', function () {
      closeDialog();
      guard('POST', '/recordings', { program_id: p.id, time_zone: Intl.DateTimeFormat().resolvedOptions().timeZone }).then(function (r) {
        if (r) { toast(['Scheduled: ' + p.title, r.note].filter(Boolean).join(' · ')); loadUpcoming(); }
      });
    }, null, null, !(p.start <= t && p.end > t)));
    if (p.start > t + 60 && g) {
      var on = S.reminders.some(function (r) { return r.id === p.id; });
      actions.push(btn(on ? 'Remove reminder' : 'Remind me', function () {
        closeDialog();
        S.reminders = on ? S.reminders.filter(function (r) { return r.id !== p.id; })
          : S.reminders.concat([{ id: p.id, title: p.title, start: p.start, key: g.key, channel: g.name }]);
        store.set('reminders', S.reminders); render();
        toast(on ? 'Reminder removed' : 'Berrie TV shows a reminder when it starts (while the app is open)');
      }));
    }
    actions.push(btn('Close', closeDialog));
    dialog(p.title, [h('div', { class: 'sub', text: (g ? g.name + ' · ' : '') + fmtDay(p.start) + ' ' + fmtTime(p.start) + '–' + fmtTime(p.end) + ' · ' + fmtDur(p.end - p.start) }),
      p.description ? h('p', { text: p.description.slice(0, 600) }) : null], actions);
  }

  /** Reminders: when a programme starts (the app is open), offer to watch it. */
  function checkReminders() {
    var t = now(), due = S.reminders.filter(function (r) { return r.start - t <= 60; });
    if (!due.length) return;
    S.reminders = S.reminders.filter(function (r) { return r.start - t > 60; }); store.set('reminders', S.reminders);
    due.forEach(function (r) {
      if (r.start < t - 1800) return;      // long gone (the app was closed)
      var g = S.groups.filter(function (x) { return x.key === r.key; })[0];
      dialog('Starting now: ' + r.title, h('div', { class: 'sub', text: r.channel + ' · ' + fmtTime(r.start) }),
        [g ? btn('Watch', function () { closeDialog(); playLive(g); }, 'primary', null, true) : null, btn('Close', closeDialog, null, null, !g)]);
    });
  }
  setInterval(checkReminders, 20000);

  // recordings
  function recordingsView() {
    var tabs = h('div', { class: 'tabs' },
      btn('Library', function () { S.recTab = 'library'; render(); }, S.recTab === 'library' ? 'on' : '', 'tab-lib'),
      btn('Upcoming', function () { S.recTab = 'upcoming'; render(); }, S.recTab === 'upcoming' ? 'on' : '', 'tab-up'));
    var list = h('div', { class: 'scroll', style: { top: '230px' } });
    if (S.recTab === 'library') {
      if (S.library === null) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
      else if (!S.library.length) list.appendChild(h('div', { class: 'sub', text: 'No recordings' }));
      else {
        var cards = h('div', { class: 'cards' });
        S.library.forEach(function (r) {
          var pos = resumeAt(r);
          cards.appendChild(h('div', { class: 'card f', 'data-id': 'r-' + r.id, onclick: function () { recordingDialog(r); } },
            h('div', { class: 't', text: r.title }),
            h('div', { class: 'sub', text: fmtDay(r.start) + ' ' + fmtTime(r.start) + ' · ' + fmtDur(r.duration_s) }),
            h('div', null, r.progress && r.progress.watched ? badge('✓ watched', 'var(--ok)') : null,
              (r.markers || []).map(function (m) { return badge('▶ ' + m.label, 'var(--primary)'); })),
            pos ? h('div', { class: 'bar', style: { width: '100%' } }, h('i', { style: { width: Math.min(100, pos / Math.max(1, r.duration_s) * 100) + '%' } })) : null));
        });
        list.appendChild(cards);
      }
    } else {
      if (S.upcoming === null) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
      else if (!S.upcoming.length) list.appendChild(h('div', { class: 'sub', text: 'Nothing planned' }));
      else S.upcoming.forEach(function (u) {
        var color = u.state === 'recording' || u.state === 'conflict' ? 'var(--live)' : u.state === 'skipped' ? 'var(--muted)' : 'var(--info)';
        list.appendChild(h('div', { class: 'prog f', 'data-id': 'u-' + (u.id || u.title + u.start), onclick: function () { upcomingDialog(u); } },
          h('div', { class: 'time', style: { width: '260px' }, text: u.start ? fmtDay(u.start) + ' ' + fmtTime(u.start) : '' }),
          h('div', { class: 'grow ellipsis', text: u.title + (u.channel ? ' · ' + u.channel : '') }), badge(stateText(u), color)));
      });
    }
    return [h('div', { class: 'title', text: 'Recordings' }), tabs, list];
  }
  /** The poster from a home address that answers (the same as the film's source). */
  function posterOf(f) {
    if (f.poster) return f.poster;                 // a provider film: its cover, through the server
    var ok = (f.posters || []).filter(function (u) { return S.homeOk[origin(u)] === true; });
    return ok[0] || null;
  }
  /** A cover that shows only once it is whole (the title underneath until then); tried again twice when it fails. */
  function posterImg(src) {
    var tries = 0, img = h('img', { src: src, alt: '', class: 'cover' });
    img.addEventListener('load', function () { img.className = 'cover ok'; });
    img.addEventListener('error', function () {
      if (++tries > 2) { img.style.display = 'none'; return; }
      setTimeout(function () { img.src = src + (src.indexOf('?') < 0 ? '?' : '&') + 'r=' + tries; }, tries * 5000);
    });
    return img;
  }
  function filmCard(f) {
    var pos = resumeAt(f), ready = f.state === 'ready', poster = posterOf(f);
    return h('div', { class: 'poster-card f', 'data-id': 'f-' + f.id, onclick: function () { if (ready) recordingDialog(f); else toast(f.title + ' is still being converted'); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: f.title }), poster ? posterImg(poster) : null,
        f.state === 'converting' ? h('div', { class: 'poster-badge', text: 'converting ' + Math.round(f.convert * 100) + '%' })
          : f.state === 'queued' ? h('div', { class: 'poster-badge', text: 'waiting to convert' })
          : f.progress && f.progress.watched ? h('div', { class: 'poster-badge ok', text: '✓ watched' }) : null,
        pos ? h('div', { class: 'poster-bar' }, h('i', { style: { width: Math.min(100, pos / Math.max(1, f.duration_s) * 100) + '%' } })) : null),
      h('div', { class: 'poster-title ellipsis', text: f.title }),
      h('div', { class: 'sub', text: [f.year, f.duration_s ? fmtDur(f.duration_s) : '', f.rating ? '★ ' + f.rating : ''].filter(Boolean).join(' · ') }));
  }
  /** Searching and sorting ignore case and accents ("é" = "e"). */
  function fold(t) {
    t = String(t || '').toLowerCase();
    return t.normalize ? t.normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/ı/g, 'i') : t;
  }
  function letterOf(title) {
    var c = fold(title).replace(/^[^a-z0-9]+/, '').charAt(0);
    return !c ? '#' : /[0-9]/.test(c) ? '0–9' : c.toUpperCase();
  }
  function archiveCard(f) {
    var pos = resumeAt(f), ready = f.state === 'ready';
    return h('div', { class: 'card f', 'data-id': 'f-' + f.id, onclick: function () { if (ready) recordingDialog(f); else toast(f.title + ' is still being converted'); } },
      h('div', { class: 't', text: f.title }),
      h('div', { class: 'sub', text: (f.start ? fmtDay(f.start) + ' · ' : '') + (f.duration_s ? fmtDur(f.duration_s) : '') }),
      h('div', null, f.progress && f.progress.watched ? badge('✓ watched', 'var(--ok)') : null,
        f.state === 'converting' ? badge('converting ' + Math.round(f.convert * 100) + '%', 'var(--warn)') : f.state === 'queued' ? badge('waiting to convert', 'var(--muted)') : null),
      pos ? h('div', { class: 'bar', style: { width: '100%' } }, h('i', { style: { width: Math.min(100, pos / Math.max(1, f.duration_s) * 100) + '%' } })) : null);
  }
  /** The films A–Z under a heading per first letter (the archive newest first), filtered by the search. */
  function fillFilms(list, shown, tab, q, keepId) {
    list.innerHTML = '';
    var words = fold(q).split(/\s+/).filter(Boolean);
    // every word typed matches the start of a word in the title ("ro" finds Rocky, not Pirates)
    var hits = shown.filter(function (f) {
      var t = ' ' + fold(f.title + ' ' + (f.year || '')).replace(/[^a-z0-9]+/g, ' ');
      return words.every(function (w) { return t.indexOf(' ' + w.replace(/[^a-z0-9]+/g, ' ').trim()) >= 0; });
    });
    if (!hits.length) { list.appendChild(h('div', { class: 'sub', text: words.length ? 'Nothing found for "' + q + '"' : 'Nothing here yet.' })); list._more = null; return; }
    var entries = [], CH = 12;
    if (tab !== 'archive') {
      hits.sort(function (a, b) { return fold(a.title) < fold(b.title) ? -1 : fold(a.title) > fold(b.title) ? 1 : 0; });
      var letter = null, run = [];
      var flush = function () { for (var i = 0; i < run.length; i += CH) entries.push({ films: run.slice(i, i + CH), id: 'f-' + run[i].id }); run = []; };
      hits.forEach(function (f) {
        var l = letterOf(f.title);
        if (l !== letter) { flush(); letter = l; entries.push({ section: l }); }
        run.push(f);
      });
      flush();
    } else {
      hits.sort(function (a, b) { return (b.start || 0) - (a.start || 0); });
      for (var i = 0; i < hits.length; i += CH) entries.push({ films: hits.slice(i, i + CH), id: 'f-' + hits[i].id });
    }
    var where = keepId;
    if (keepId && keepId.indexOf('f-') === 0) entries.forEach(function (e) { if (e.films && e.films.some(function (f) { return 'f-' + f.id === keepId; })) where = e.id; });
    lazyFill(list, entries, function (e) {
      if (e.section) return h('div', { class: 'section letter', text: e.section });
      return h('div', { class: tab !== 'archive' ? 'posters' : 'cards' }, e.films.map(tab !== 'archive' ? filmCard : archiveCard));
    }, where);
  }
  /** Films: the home server's films, the provider's films (from the playlist, with genre buttons), the recordings archive. */
  function filmsView() {
    var all = S.films || [];
    var kinds = { films: all.filter(function (f) { return f.kind !== 'recordings' && f.kind !== 'provider'; }),
      provider: all.filter(function (f) { return f.kind === 'provider'; }),
      archive: all.filter(function (f) { return f.kind === 'recordings'; }) };
    var avail = [{ key: 'films', label: 'Films' }];
    if (kinds.provider.length) avail.push({ key: 'provider', label: 'Provider' });
    if (kinds.archive.length) avail.push({ key: 'archive', label: 'Recordings archive' });
    // without films at home (or away from home) the provider's films come first
    var wanted = S.filmTab || (kinds.films.length || !kinds.provider.length ? 'films' : 'provider');
    var tab = pickTab(avail, wanted);
    var tabs = avail.length > 1 ? h('div', { class: 'tabs', style: { display: 'inline-flex', marginRight: '24px' } },
      avail.map(function (t) { return btn(t.label, function () { S.filmTab = t.key; S.filmQ = ''; render(); }, tab === t.key ? 'on' : '', 'tab-' + t.key); })) : null;
    var list = h('div', { class: 'scroll', style: { top: tab === 'provider' ? '330px' : '250px' } });
    var shown = kinds[tab], genres = null;
    if (tab === 'provider') {
      // genre buttons: All, then the genres in the playlist's order
      var names = [], count = {};
      shown.forEach(function (f) { if (!count[f.group]) { count[f.group] = 0; names.push(f.group); } count[f.group]++; });
      var gtabs = [{ key: '*', label: 'All (' + shown.length + ')' }].concat(names.map(function (g) { return { key: g, label: g + ' (' + count[g] + ')' }; }));
      var genre = pickTab(gtabs, S.filmGenre || '*');
      genres = groupTabs('fg-', gtabs, genre, function (k) { S.filmGenre = k; store.set('filmGenre', k); render(); });
      if (genre !== '*') shown = shown.filter(function (f) { return f.group === genre; });
    }
    var search = null;
    if (S.films === null || S.films === undefined) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
    else if (tab === 'films' && !shown.length && !S.filmsAvailable) list.appendChild(h('div', { class: 'sub', text: 'The home server cannot be reached (' + S.filmsReason + ').' }));
    else if (!shown.length) list.appendChild(h('div', { class: 'sub', text: 'No films yet. Add a folder on the website: Admin → Media.' }));
    else {
      search = h('input', { class: 'f film-search', type: 'search', value: S.filmQ || '', 'data-id': 'film-q',
        placeholder: '🔍  Search ' + (tab === 'archive' ? 'recordings' : 'films') + ' (' + shown.length + ')' });
      // as you type: only the list changes (the page stays, so the TV keyboard stays open)
      search.addEventListener('input', function () { S.filmQ = search.value; fillFilms(list, shown, tab, S.filmQ, null); list.scrollTop = 0; });
      search.addEventListener('keydown', function (e) { if (e.keyCode === 13) { search.blur(); var first = list.querySelector('.f'); if (first) Nav.focus(first); } });
      fillFilms(list, shown, tab, S.filmQ || '', Nav.currentId());
    }
    return [h('div', { class: 'title', text: 'Films' }), h('div', { class: 'filmbar' }, tabs, search), genres, list];
  }
  // --- radio --------------------------------------------------------------------------------------
  // The stations come from the website (Admin → Radio). The TV plays them straight from the
  // station; "now playing" comes from the server (it reads the song title inside the stream).

  function stationLogo(st, cls) {
    return st.logo ? h('img', { class: cls || 'st-logo', src: st.logo, alt: '' })
      : h('div', { class: (cls || 'st-logo') + ' st-initials', text: st.name.replace(/[^A-Za-z0-9ÇĞİÖŞÜçğıöşü% ]/g, '').split(' ').map(function (w) { return w.charAt(0); }).join('').slice(0, 3) });
  }
  function radioView() {
    var list = h('div', { class: 'scroll', style: { top: '240px' } }), tabsRow = null;
    if (!S.stations) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
    else if (!S.stations.length) list.appendChild(h('div', { class: 'sub', text: 'No stations. Add them on the website: Admin → Radio.' }));
    else {
      var groups = [], by = {};
      S.stations.forEach(function (st) { var g = st.country || 'Radio'; if (!by[g]) { by[g] = []; groups.push(g); } by[g].push(st); });
      var tab = pickTab(groups.map(function (g) { return { key: g }; }), S.radioTab);
      tabsRow = groupTabs('rt-', groups.map(function (g) { return { key: g, label: g }; }), tab,
        function (key) { S.radioTab = key; store.set('radioTab', key); render(); });
      [tab].forEach(function (g) {
        var row = h('div', { class: 'stations' });
        by[g].forEach(function (st) {
          var on = S.radio && S.radio.station.id === st.id;
          row.appendChild(h('div', { class: 'station f' + (on ? ' on' : ''), 'data-id': 'st-' + st.id, onclick: function () { playRadio(st); } },
            stationLogo(st), h('div', { class: 'st-name ellipsis', text: st.name })));
        });
        list.appendChild(row);
      });
    }
    return [h('div', { class: 'title', text: 'Radio' }), tabsRow, list];
  }

  var radioAudio = document.getElementById('radio-audio');
  var viz = null, nowTimer = null, dimTimer = null;
  function vizMode() { return store.get('vizMode', 'bars'); }
  function playRadio(st, corsOff) {
    if (S.playing) stopVideoQuiet();
    S.radio = { station: st, title: '', cors: !corsOff };
    document.body.classList.add('radio');
    radioAudio.pause();
    if (corsOff) radioAudio.removeAttribute('crossorigin'); else radioAudio.setAttribute('crossorigin', 'anonymous');
    radioAudio.src = st.stream_url;
    radioAudio.load();
    var pr = radioAudio.play(); if (pr && pr.catch) pr.catch(function () {});
    if (!viz && window.Visualizer) viz = window.Visualizer(document.getElementById('viz'));
    if (viz) { if (!corsOff) viz.attach(radioAudio); viz.mode(vizMode()); viz.start(); viz.resume(); }
    renderRadio();
    clearInterval(nowTimer);
    loadNow(); nowTimer = setInterval(loadNow, 15000);
  }
  function loadNow() {
    var r = S.radio; if (!r) return;
    api('GET', '/radio/' + r.station.id + '/now').then(function (n) {
      if (S.radio !== r) return;
      if (n.title !== r.title) { r.title = n.title || ''; renderRadio(); }
    }, function () {});
  }
  radioAudio.addEventListener('error', function () {
    var r = S.radio; if (!r) return;
    // a station that does not allow the visualizer to read it: play it anyway (made-up visualizer)
    if (r.cors) { playRadio(r.station, true); return; }
    report('player', 'Cannot play radio ' + r.station.name, (radioAudio.error && radioAudio.error.message) || '', r.station.stream_url.slice(0, 80));
    toast('Cannot play ' + r.station.name);
  });
  radioAudio.addEventListener('playing', function () { renderRadio(); });
  radioAudio.addEventListener('waiting', function () { renderRadio(); });
  function stopRadio() {
    if (!S.radio) return;
    var id = S.radio.station.id;
    S.radio = null;
    clearInterval(nowTimer); clearInterval(dimTimer);
    radioAudio.pause(); radioAudio.removeAttribute('src'); radioAudio.load();
    if (viz) viz.stop();
    document.body.classList.remove('radio');
    document.getElementById('radio-info').innerHTML = '';
    S.view = 'radio'; render(); Nav.refresh('st-' + id);
  }
  function zapRadio(step) {
    var list = S.stations || [], r = S.radio; if (!r || !list.length) return;
    var i = 0; for (var j = 0; j < list.length; j++) if (list[j].id === r.station.id) i = j;
    playRadio(list[(i + step + list.length) % list.length]);
  }
  /** "Artist - Title" -> ['Artist', 'Title'] (as most stations send it). */
  function splitSong(t) {
    var m = /^(.+?)\s+-\s+(.+)$/.exec(t || '');
    return m ? [m[1], m[2]] : ['', t || ''];
  }
  function renderRadio() {
    var r = S.radio, box = document.getElementById('radio-info'); if (!r) return;
    var song = splitSong(r.title), dim = vizMode() === 'dim';
    var loading = radioAudio.readyState < 3 && !radioAudio.paused;
    document.body.classList.toggle('radio-dim', dim);
    box.innerHTML = '';
    if (dim) {
      box.appendChild(h('div', { class: 'dim-card', id: 'dim-card' }, stationLogo(r.station, 'dim-logo'),
        h('div', { class: 'dim-title', text: song[1] || r.station.name }),
        h('div', { class: 'dim-artist', text: song[0] || (song[1] ? r.station.name : '') })));
      moveDim();
      clearInterval(dimTimer); dimTimer = setInterval(moveDim, 30000);
      return;
    }
    clearInterval(dimTimer);
    box.appendChild(h('div', { class: 'radio-card' }, stationLogo(r.station, 'rc-logo'),
      h('div', { class: 'grow' },
        h('div', { class: 'rc-station', text: r.station.name + (loading ? '  ·  tuning in…' : '') }),
        h('div', { class: 'rc-title ellipsis', text: song[1] || (r.title ? r.title : 'Live') }),
        h('div', { class: 'rc-artist ellipsis', text: song[0] || r.station.country || '' }),
        h('div', { class: 'rc-hint', text: 'CH ▲▼ station   ◀ ▶ ' + (viz ? viz.name() : '') + '   Back stop' }))));
  }
  /** Dimmed: the logo and the song wander slowly over the screen (no burn-in). */
  function moveDim() {
    var c = document.getElementById('dim-card'); if (!c) return;
    c.style.left = (120 + Math.floor(Math.random() * 900)) + 'px';
    c.style.top = (120 + Math.floor(Math.random() * 460)) + 'px';
  }
  function radioKey(k) {
    if (k === K.CH_UP || k === K.UP) { zapRadio(1); return true; }
    if (k === K.CH_DOWN || k === K.DOWN) { zapRadio(-1); return true; }
    if ((k === K.LEFT || k === K.RIGHT) && viz) { store.set('vizMode', viz.next(k === K.RIGHT ? 1 : -1)); renderRadio(); toast(viz.name()); return true; }
    if (k === K.OK || k === K.INFO) { renderRadio(); return true; }
    if (k === K.PAUSE || k === K.PLAY) { if (radioAudio.paused) radioAudio.play(); else radioAudio.pause(); return true; }
    if (k === K.STOP) { stopRadio(); return true; }
    return false;
  }

  function stateText(u) {
    return { recording: 'Recording now', waiting: 'Waiting for the stream', conflict: 'Not recorded (conflict)', skipped: 'Skipped', planned: 'Will be planned' }[u.state] || 'Scheduled';
  }
  function recordingDialog(r) {
    var pos = resumeAt(r), actions = [];
    if (pos) actions.push(btn('Resume at ' + fmtDur(pos), function () { closeDialog(); playFrom(r, pos); }, 'primary', null, true));
    actions.push(btn(pos ? 'From the start' : 'Play', function () { closeDialog(); playRecording(r, 0, 0, 0); }, pos ? null : 'primary', null, !pos));
    (r.markers || []).forEach(function (m) { actions.push(btn('▶ ' + m.label, function () { closeDialog(); playRecording(r, m.byte, Math.max(0, m.at - r.start), 0); })); });
    actions.push(btn('Close', closeDialog));
    var poster = r.film ? posterOf(r) : null;
    dialog(r.title, [poster ? h('img', { class: 'dialog-poster', src: poster, alt: '' }) : null,
      h('div', { class: 'sub', text: r.film ? [r.year, r.duration_s ? fmtDur(r.duration_s) : '', r.rating ? '★ ' + r.rating : '', r.group].filter(Boolean).join(' · ') : r.channel + ' · ' + fmtDay(r.start) + ' ' + fmtTime(r.start) + '–' + fmtTime(r.end) + ' · ' + fmtDur(r.duration_s) }),
      r.film && r.overview ? h('p', { class: 'overview', text: r.overview }) : null,
      r.vod || orderedSources(r).length ? null : h('p', { style: { color: 'var(--warn)' }, text: 'Only at home: this copy is on srv01, which is not reachable from here.' })], actions);
  }
  function upcomingDialog(u) {
    var actions = [];
    if (u.state === 'recording' && u.id) {
      actions.push(btn('Watch live', function () { closeDialog(); playRecLive(u.id, u.title, false); }, 'primary', null, true));
      actions.push(btn('From the start', function () { closeDialog(); playRecLive(u.id, u.title, true); }));
    }
    if (u.can_cancel || (!u.id && u.rule)) actions.push(btn(u.state === 'recording' ? 'Stop recording' : 'Cancel recording', function () { closeDialog(); cancel(u); }, 'danger'));
    actions.push(btn('Close', closeDialog, null, null, !actions.length));
    dialog(u.title, [h('div', { class: 'sub', text: (u.start ? fmtDay(u.start) + ' ' + fmtTime(u.start) : '') + (u.end ? '–' + fmtTime(u.end) : '') + ' · ' + u.channel }),
      u.note ? h('p', { class: 'sub', text: u.note }) : null], actions);
  }
  function cancel(u) {
    var p = u.id ? api('POST', '/recordings/' + u.id + '/cancel') : api('POST', '/autorecord/skip', { rule_id: u.rule.id, key: u.rule.key });
    p.then(function () { toast('“' + u.title + '” will not be recorded'); loadUpcoming(); loadStatus(); }, function (e) { toast(e.message); });
  }

  function groupsDialog() {
    var names = []; S.groups.forEach(function (g) { if (names.indexOf(g.group) < 0) names.push(g.group); });
    var body = h('div', { class: 'scroll', style: { position: 'relative', left: '0', right: '0', margin: '0 -20px', maxHeight: '580px', height: '580px' } });
    names.forEach(function (n) {
      var shown = S.hidden.indexOf(n) < 0;
      body.appendChild(btn((shown ? '✔ ' : '✕ ') + n, function () {
        S.hidden = shown ? S.hidden.concat([n]) : S.hidden.filter(function (x) { return x !== n; });
        store.set('hiddenGroups', S.hidden); closeDialog(); groupsDialog(); Nav.refresh('grp-' + n);
      }, shown ? 'primary' : '', 'grp-' + n));
    });
    dialog('Show these groups', body, [btn('Done', function () { closeDialog(); render(); }, null, 'grp-done')]);
  }

  function settingsView() {
    var me = S.me || { account: {}, viewer: {} };
    function row(title, sub, controls) {
      return h('div', { class: 'card', style: { width: '100%', marginRight: '0' } }, h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: title }), sub ? h('div', { class: 'sub', text: sub }) : null)), h('div', { style: { marginTop: '16px' } }, controls));
    }
    var q = ['auto', '4K', 'FHD', 'HD', 'SD'].map(function (k) { return btn(k === 'auto' ? 'Auto' : k, function () { S.quality = k; store.set('quality', k); render(); }, S.quality === k ? 'on primary' : '', 'q-' + k); });
    var rep = store.get('errorReports', '');
    return [h('div', { class: 'title', text: 'Settings' }),
      h('div', { class: 'scroll', style: { top: '140px' } },
        row(me.account.name || me.account.email || '', (me.account.role || '') + ' · watching as ' + (me.viewer.name || '') + ' · ' + S.server, null),
        row('Quality', 'Which version of a channel to play. Auto: the best regular version (FHD). 4K: the 4K version where a channel has one; the TV shows it in 4K', q),
        row('Start on the last channel', 'Open Berrie TV straight into the channel you watched last, like a TV box',
          [btn('On', function () { S.startLast = true; store.set('startLast', true); render(); }, S.startLast ? 'on primary' : '', 'sl-on'),
           btn('Off', function () { S.startLast = false; store.set('startLast', false); render(); }, !S.startLast ? 'on primary' : '', 'sl-off')]),
        row('Channel groups', S.hidden.length ? S.hidden.length + ' hidden: ' + S.hidden.join(', ') : 'All groups are shown',
          [btn('Choose groups', groupsDialog, null, 'groups')]),
        S.reminders.length ? row('Reminders', S.reminders.length + ' programme(s)', S.reminders.map(function (r) {
          return btn('✕ ' + fmtDay(r.start) + ' ' + fmtTime(r.start) + ' ' + r.title, function () {
            S.reminders = S.reminders.filter(function (x) { return x.id !== r.id; }); store.set('reminders', S.reminders); render();
          }, null, 'rem-' + r.id);
        })) : null,
        row('Error reports', 'Send crashes and playback errors to the server, so problems can be found and fixed. No passwords or viewing history.',
          [btn('Send', function () { store.set('errorReports', 'yes'); render(); sendReports(); }, rep === 'yes' ? 'on primary' : '', 'er-yes'),
           btn('Don\'t send', function () { store.set('errorReports', 'no'); store.set('pendingReports', []); render(); }, rep === 'no' ? 'on primary' : '', 'er-no')]),
        row('Berrie TV for webOS ' + VERSION, 'Remote: CH+/CH− zap · OK channel list · numbers jump · ◀▶ ⏪⏩ one minute in recordings · Back stops', [
          btn('Sign out', function () {
            dialog('Sign out?', h('p', { text: 'This TV is signed out on the server too.' }), [btn('Cancel', closeDialog, null, null, true), btn('Sign out', function () {
              closeDialog(); api('POST', '/logout').catch(function () {}).then(function () { signedOut(); });
            }, 'danger')]);
          }, 'danger', 'signout')]))];
  }

  // login
  function loginView() {
    var server = S.server || SERVERS[0][0];
    var err = h('div', { class: 'err' });
    var email = h('input', { class: 'f', type: 'email', value: S.email || '', 'data-id': 'in-email', 'data-autofocus': !S.email || null });
    var pass = h('input', { class: 'f', type: 'password', 'data-id': 'in-pass', 'data-autofocus': S.email ? true : null });
    var chips = h('div', { class: 'tabs' }, SERVERS.map(function (s) {
      return btn(s[1], function () { S.server = s[0]; render(); }, s[0] === server ? 'on' : '', 'srv-' + s[0]);
    }));
    function submit(viewerId) {
      err.textContent = 'Signing in…';
      fetch(server + '/api/app/v1/login', { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ email: email.value.trim(), password: pass.value, device_name: 'LG TV (webOS)', platform: 'tv-webos', app_version: VERSION, viewer_id: viewerId || null }) })
        .then(function (r) { return r.json().then(function (d) { return { ok: r.ok, d: d }; }); })
        .then(function (res) {
          if (res.ok) {
            S.token = res.d.token; S.email = email.value.trim(); S.server = server;
            store.set('token', S.token); store.set('email', S.email); store.set('server', server);
            start(); return;
          }
          var e = res.d.error || {};
          if (e.code === 'CHOOSE_VIEWER') {
            dialog('Watch as', h('div', null), (e.viewers || []).map(function (v, i) { return btn(v.name, function () { closeDialog(); submit(v.id); }, null, null, i === 0); }));
          } else err.textContent = e.message || 'Sign-in failed';
        }, function () { err.textContent = 'No connection to ' + server; });
    }
    return h('div', { class: 'login' },
      h('div', { class: 'row' }, h('img', { src: 'icon.png', style: { width: '96px', height: '96px', marginRight: '28px' } }),
        h('div', null, h('div', { style: { fontSize: '60px' }, text: 'Berrie TV' }), h('div', { class: 'sub', text: 'Sign in with your Berrie TV account' }))),
      h('div', { class: 'field', style: { marginTop: '40px' } }, h('label', { text: 'Server' }), chips),
      h('div', { class: 'field' }, h('label', { text: 'Email' }), email),
      h('div', { class: 'field' }, h('label', { text: 'Password' }), pass),
      btn('Sign in', function () { submit(null); }, 'primary', 'signin'), err);
  }

  // --- dialogs ---------------------------------------------------------------------------------------

  function dialog(title, body, actions) {
    var ov = document.getElementById('overlay');
    var scrim = h('div', { class: 'scrim' }, h('div', { class: 'dialog' }, h('h2', { text: title }), body, h('div', { class: 'actions' }, actions)));
    ov.appendChild(scrim);
    Nav.refresh();
  }
  function closeDialog() {
    var all = document.querySelectorAll('#overlay .scrim');
    if (all.length) all[all.length - 1].remove();
    Nav.refresh();
  }
  function askErrorReports() {
    if (store.get('errorReports', '') !== '') return;
    dialog('Send error reports?', h('p', { text: 'When something goes wrong (a crash, a channel or recording that will not play), Berrie TV can send a report to the server so it can be fixed: the kind of error, the technical details, the app version and the TV model. No passwords or viewing history. You can change this in Settings.' }),
      [btn('Send reports', function () { store.set('errorReports', 'yes'); closeDialog(); sendReports(); }, 'primary', null, true),
       btn('Don\'t send', function () { store.set('errorReports', 'no'); closeDialog(); })]);
  }

  // --- player --------------------------------------------------------------------------------------------

  var video = document.getElementById('video');
  var osdTimer, progressTimer, digits = '', digitTimer;

  function playUrl(url, startS) {
    if (S.radio) { var keep = S.view; stopRadio(); S.view = keep; }
    document.body.classList.add('playing');
    video.pause();
    video.removeAttribute('src'); video.load();
    video.src = url;
    video.load();
    if (startS > 0) {
      var once = function () { video.removeEventListener('loadedmetadata', once); try { video.currentTime = startS; } catch (e) { /* not seekable */ } };
      video.addEventListener('loadedmetadata', once);
    }
    var p = video.play(); if (p && p.catch) p.catch(function () { /* autoplay is allowed on webOS */ });
    renderOsd(true, true);    // without the jump buttons: ◀ ▶ seek straight away (OK shows them)
  }
  function playLive(g, variant, tried) {
    if (S.playing && S.playing.group && S.playing.group.key !== g.key) S.lastKey = S.playing.group.key;
    var v = variant || pick(g);
    var url = (v.streams && (v.streams.ts || v.streams.direct)) || '';
    if (!url) { toast('This channel has no stream'); return; }
    saveProgress(false);
    S.playing = { mode: 'live', group: g, variant: v, title: g.number + '  ' + g.name, tried: (tried || []).concat([v.id]),
      started: false, since: Date.now(), lastData: Date.now() };
    store.set('lastChannel', g.key);
    playUrl(url, 0);
    watchStart(S.playing);
  }

  // A quality that does not run (a 4K channel outside its events, a dead link): the next quality of
  // the channel, quietly. Only before the picture starts, and only when no data arrives for 12 s
  // (a big buffer that keeps filling is waited for), or after 45 s without a picture at all.
  var START_NO_DATA = 12000, START_MAX = 45000, startTimer = null;
  function watchStart(p) {
    clearInterval(startTimer);
    startTimer = setInterval(function () {
      if (S.playing !== p || p.started) { clearInterval(startTimer); return; }
      var t = Date.now();
      if (t - p.lastData > START_NO_DATA || t - p.since > START_MAX) { clearInterval(startTimer); nextQuality(p, t - p.lastData > START_NO_DATA ? 'no data' : 'too slow'); }
    }, 1000);
  }
  /** Try the next quality of the channel that was not tried yet; false when there is none. */
  function nextQuality(p, why) {
    if (S.playing !== p || p.mode !== 'live') return false;
    var next = p.group.variants.filter(function (v) { return p.tried.indexOf(v.id) < 0; })[0];
    if (!next) return false;
    report('player', 'Quality ' + (p.variant.quality || 'SD') + ' of ' + p.group.name + ' did not start (' + why + '), trying ' + (next.quality || 'SD'), '', '');
    toast((p.variant.quality || 'This quality') + ' does not run now · ' + (next.quality || 'SD') + ' instead');
    playLive(p.group, next, p.tried);
    return true;
  }
  ['progress', 'loadedmetadata', 'loadeddata', 'canplay'].forEach(function (ev) {
    video.addEventListener(ev, function () { var p = S.playing; if (p && p.mode === 'live') p.lastData = Date.now(); });
  });
  video.addEventListener('playing', function () { var p = S.playing; if (p) p.started = true; });
  function zap(step) {
    if (!S.playing || S.playing.mode !== 'live') return;
    var i = Math.max(0, S.groups.indexOf(S.playing.group));
    playLive(S.groups[(i + step + S.groups.length) % S.groups.length]);
  }
  function mediaLink(path) {
    return api('GET', '/media-link?path=' + encodeURIComponent(path)).then(function (r) { return r.url; });
  }
  /** Play a recording from second t: the file starts at the matching byte (the TV cannot seek in TS). */
  /** Films in MP4/MKV seek with the TV's own player; TS files (recordings) by byte. */
  function nativeSeek(r) { return !!(r && r.film && r.container && r.container !== 'ts'); }
  function playFrom(r, t) {
    if (nativeSeek(r)) { playRecording(r, 0, 0, t); return; }
    var byte = Logic.seekByte(t, r.duration_s || 0, Logic.recSize(r));
    if (byte > 0) playRecording(r, byte, t, 0); else playRecording(r, 0, 0, t);
  }
  function playRecording(r, byte, offset, startS) {
    if (r.vod) {                          // a provider film: through the server, the TV seeks itself
      saveProgress(false);
      S.playing = { mode: 'recording', rec: r, byte: 0, offset: 0, title: r.title };
      mediaLink('/vod/' + r.vod).then(function (url) { playUrl(url, startS); }, function (e) { stopVideo(); toast(e.message); });
      return;
    }
    var sources = orderedSources(r);
    if (!sources.length) { toast('This recording is not reachable from here'); return; }
    var src = sources[0];
    saveProgress(false);
    S.playing = { mode: 'recording', rec: r, byte: byte, offset: byte ? offset : 0, title: r.title };
    if (src.where === 'home') { playUrl(Logic.homeSkipUrl(src.url, byte), startS); return; }
    var path = Logic.filePath(r.id, byte);
    mediaLink(path).then(function (url) { playUrl(url, startS); }, function (e) { stopVideo(); toast(e.message); });
  }
  function playRecLive(id, title, fromStart) {
    saveProgress(false);
    S.playing = { mode: 'reclive', recId: id, title: title + ' · recording' };
    mediaLink('/recordings/' + id + '/live' + (fromStart ? '?from=start' : '')).then(function (url) { playUrl(url, 0); }, function (e) { stopVideo(); toast(e.message); });
  }
  /** Leave the player without the redraw (the caller draws the next screen). */
  function stopVideoQuiet() {
    if (!S.playing) return;
    saveProgress(false); S.playing = null;
    video.pause(); video.removeAttribute('src'); video.load();
    document.body.classList.remove('playing');
  }

  function playerOptions() {
    var p = S.playing; if (!p) return;
    var actions = [];
    if (p.mode === 'live') {
      var g = p.group;
      g.variants.length > 1 && g.variants.forEach(function (v) { actions.push(btn((v.id === p.variant.id ? '● ' : '') + (v.quality || 'SD'), function () { closeDialog(); playLive(g, v); }, v.id === p.variant.id ? 'primary' : '')); });
      actions.push(btn('● Record now', function () { closeDialog(); recordNow(g); }, 'danger', null, true));
      actions.push(btn(g.favorite ? '★ Remove favourite' : '☆ Favourite', function () { closeDialog(); toggleFavourite(g); }));
    }
    var tracks = video.audioTracks;
    if (tracks && tracks.length > 1) {
      for (var i = 0; i < tracks.length; i++) (function (i) {
        var tr = tracks[i];
        actions.push(btn('Sound: ' + (tr.label || tr.language || 'Track ' + (i + 1)) + (tr.enabled ? ' ●' : ''), function () {
          for (var j = 0; j < tracks.length; j++) tracks[j].enabled = j === i;
          closeDialog();
        }));
      })(i);
    }
    actions.push(btn('Close', closeDialog, null, null, !actions.length));
    dialog(p.title, h('div', { class: 'sub', text: p.mode === 'live' ? 'Quality, recording and sound' : 'Sound' }), actions);
  }

  function stopVideo() {
    saveProgress(false);
    S.playing = null;
    video.pause(); video.removeAttribute('src'); video.load();
    document.body.classList.remove('playing');
    document.getElementById('overlay').innerHTML = '';
    render();
  }
  function saveProgress(ended) {
    var p = S.playing;
    if (!p || p.mode !== 'recording' || !S.token) return;
    var pos = p.offset + (video.currentTime || 0), dur = p.rec.duration_s || video.duration || 0;
    var watched = ended || (dur > 0 && pos >= dur * 0.95);
    if (pos < 5 && !watched) return;
    // remembered here too, so 'Resume' is offered straight away (the list is not loaded again)
    p.rec.progress = { position_s: pos, position_byte: p.byte || 0, duration_s: dur, watched: watched ? 1 : 0, updated_at: now() };
    if (p.rec.film) { api('PUT', '/films/' + p.rec.id + '/progress', { position_s: pos, duration_s: dur, watched: watched }).catch(function () {}); return; }
    api('PUT', '/progress/' + p.rec.id, { position_s: pos, position_byte: p.byte || 0, duration_s: dur, watched: watched }).catch(function () {});
  }
  progressTimer = setInterval(function () { if (S.playing && S.playing.mode === 'recording' && !video.paused) saveProgress(false); }, 15000);

  video.addEventListener('error', function () {
    var p = S.playing; if (!p) return;
    var code = video.error ? video.error.code : 0;
    report('player', 'Cannot play ' + p.title + ' (media error ' + code + ')', (video.error && video.error.message) || '', p.mode + ' ' + (video.currentSrc || '').split('?')[0].slice(-80));
    // a recording on another channel took the stream: show it as a busy screen
    loadStatus().then(function () {
      var s = S.status || {};
      if (p.mode === 'live' && s.state === 'recording' && s.recording) busy(s.recording);
      else if (p.mode === 'live' && !p.started && nextQuality(p, 'error ' + code)) { /* the next quality plays */ }
      else { toast('Cannot play ' + p.title + (code ? ' (error ' + code + ')' : '')); }
    });
  });
  video.addEventListener('ended', function () {
    var p = S.playing; if (!p) return;
    if (p.mode === 'recording') { saveProgress(true); stopVideo(); toast('The end'); }
    else if (p.mode === 'live') setTimeout(function () { if (S.playing === p) playLive(p.group, p.variant); }, 2000);   // stream closed: reconnect
    else { stopVideo(); toast('The recording has ended'); }
  });
  video.addEventListener('waiting', function () { renderOsd(); });
  video.addEventListener('playing', function () { renderOsd(); });

  function busy(rec) {
    var ov = document.getElementById('overlay'); ov.innerHTML = '';
    ov.appendChild(h('div', { class: 'busy layer' }, h('div', null,
      h('div', { style: { color: 'var(--live)', fontWeight: 700 }, text: '● Recording' }),
      h('div', { style: { fontSize: '48px', margin: '12px 0' }, text: rec.title }),
      h('div', { class: 'sub', text: (rec.channel || '') + ' · until ' + fmtTime(rec.end) }),
      h('p', { text: 'The provider allows one stream at a time and this recording has it.' }),
      btn('Watch the recording', function () { playRecLive(rec.id, rec.title, false); }, 'primary', null, true),
      btn('Back', stopVideo))));
    Nav.refresh();
  }

  // Seeking in recordings: every ◀ ▶ ⏪ ⏩ press is one minute; presses add up and
  // the jump happens 0.8 s after the last one (one jump, not one per press).
  var SEEK_STEP = 60, seekTimer = null;
  function position() { var p = S.playing; return p ? p.offset + (video.currentTime || 0) : 0; }
  function seekBy(delta) {
    var p = S.playing; if (!p || p.mode !== 'recording') return;
    var dur = p.rec.duration_s || 0;
    p.seekTo = Logic.seekTarget(p.seekTo !== undefined ? p.seekTo : position(), delta, dur);
    renderOsd(true, true);
    clearTimeout(seekTimer);
    seekTimer = setTimeout(applySeek, 800);
  }
  function applySeek() {
    var p = S.playing; if (!p || p.mode !== 'recording' || p.seekTo === undefined) return;
    var t = p.seekTo; delete p.seekTo;
    if (nativeSeek(p.rec)) { try { video.currentTime = Math.max(0, t); } catch (e) { toast('Cannot jump in this film'); } renderOsd(true, true); return; }
    // Start the file again at the matching byte. The TV's own seek (currentTime)
    // does nothing on a TS stream on webOS 6 (found on the 75UP7700: back did not move).
    var local = t - p.offset;
    var byte = Logic.seekByte(t, p.rec.duration_s || 0, Logic.recSize(p.rec));
    if (byte > 0 || t < 1) { playFrom(p.rec, t); return; }
    try { video.currentTime = Math.max(0, local); } catch (e) { toast('Cannot jump in this recording'); }
    renderOsd(true, true);
  }

  function renderOsd(show, seeking) {
    var p = S.playing; if (!p) return;
    var ov = document.getElementById('overlay');
    if (ov.querySelector('.chlist') || ov.querySelector('.busy') || ov.querySelector('.scrim')) return;
    if (!show && !ov.querySelector('.osd')) return;
    ov.innerHTML = '';
    var sub = '';
    if (p.mode === 'live') { var nn = nowFor(p.group); sub = nn && nn.now ? nn.now.title + ' · until ' + fmtTime(nn.now.end) + (nn.next ? '   Next ' + fmtTime(nn.next.start) + ' ' + nn.next.title : '') : (p.variant.quality || ''); }
    else if (p.mode === 'recording') {
      var at = p.seekTo !== undefined ? p.seekTo : position(), cur = position();
      sub = (p.seekTo !== undefined ? (at >= cur ? '⏩ ' : '⏪ ') + 'to ' : '') + clock(at) + ' of ' + clock(p.rec.duration_s || 0) + '   ◀ ▶ 1 min' + ((p.rec.markers || []).length && seeking ? ' · OK jump points' : '');
    }
    else sub = 'A few seconds behind live';
    var jumps = p.mode === 'recording' && !seeking ? (p.rec.markers || []).map(function (m) { return btn('▶ ' + m.label, function () { playRecording(p.rec, m.byte, Math.max(0, m.at - p.rec.start), 0); }); }) : null;
    ov.appendChild(h('div', { class: 'osd layer' }, h('div', { class: 't', text: p.title }), h('div', { class: 'sub', text: sub }),
      video.readyState < 3 && !video.paused ? h('div', { class: 'sub', text: 'Loading…' }) : null,
      p.mode === 'recording' && p.rec.duration_s ? h('div', { class: 'bar' }, h('div', { style: { width: Math.min(100, 100 * (p.seekTo !== undefined ? p.seekTo : position()) / p.rec.duration_s) + '%' } })) : null,
      jumps && jumps.length ? h('div', { style: { marginTop: '20px' } }, jumps) : null));
    if (jumps && jumps.length) Nav.refresh();
    clearTimeout(osdTimer);
    osdTimer = setTimeout(function () { var o = ov.querySelector('.osd'); if (o && S.playing) o.remove(); Nav.refresh(); }, 5000);
  }

  /** The channel list over the picture: tabs per group, starting on the group of the channel playing. */
  function channelList(tabKey) {
    var ov = document.getElementById('overlay'); ov.innerHTML = '';
    var ct = channelTabs(), playing = S.playing && S.playing.group;
    if (tabKey === undefined) tabKey = playing ? (playing.favorite && S.liveTab === '\u2605' ? '\u2605' : playing.group) : S.liveTab;
    var tab = pickTab(ct.tabs, tabKey);
    var layer = h('div', { class: 'chlist layer' });
    var list = h('div', { class: 'scroll', style: { left: '4px', right: '4px', top: '118px' } });
    var playingKey = playing ? 'cl-' + playing.key : null;
    lazyFill(list, (ct.by[tab] || []).map(function (g) { return { g: g, id: 'cl-' + g.key }; }), function (e) {
      var g = e.g, nn = nowFor(g);
      return h('div', { class: 'ch f', 'data-id': 'cl-' + g.key, 'data-autofocus': playing === g ? true : null,
        onclick: function () { ov.innerHTML = ''; playLive(g); } },
        h('div', { class: 'num', text: g.number }), h('div', { class: 'grow' }, h('div', { class: 'name ellipsis', text: g.name }),
          nn && nn.now ? h('div', { class: 'now ellipsis', text: nn.now.title }) : null));
    }, playingKey);
    layer.appendChild(groupTabs('ct-', ct.tabs, tab, function (key) { channelList(key); Nav.refresh(Nav.currentId()); }));
    layer.appendChild(list);
    ov.appendChild(layer);
    Nav.refresh();
  }

  function numberKey(d) {
    digits = (digits + d).slice(-4);
    var ov = document.getElementById('overlay'); var el = ov.querySelector('.digits');
    if (!el) { el = h('div', { class: 'digits' }); ov.appendChild(el); }
    el.textContent = digits;
    clearTimeout(digitTimer);
    digitTimer = setTimeout(function () {
      var n = parseInt(digits, 10); digits = ''; var e2 = ov.querySelector('.digits'); if (e2) e2.remove();
      var g = S.groups.filter(function (x) { return x.number === n; })[0] || S.groups.filter(function (x) { return x.number >= n; })[0];
      if (g) playLive(g);
    }, 1500);
  }

  // --- "recording in 5 minutes" and watch & record ---------------------------------------------------------

  function checkSoon() {
    var t = now();
    (S.upcoming || []).forEach(function (u) {
      if (['scheduled', 'planned'].indexOf(u.state) < 0 || !u.start) return;
      var key = (u.id || 0) + '|' + u.title + '|' + Math.round(u.start);
      if (u.start - t > 0 && u.start - t <= 330 && S.warned.indexOf(key) < 0) {
        S.warned.push(key); store.set('warned', S.warned.slice(-100));
        var g = u.channel_id ? groupOf(u.channel_id) : null;
        var actions = [btn('Let it record', closeDialog, null, null, true)];
        if (g) actions.push(btn('Watch & record', function () { closeDialog(); playLive(g); S.followId = u.id; }, 'primary'));
        if (u.can_cancel || (!u.id && u.rule)) actions.push(btn('Cancel recording', function () { closeDialog(); cancel(u); }, 'danger'));
        dialog('Recording at ' + fmtTime(u.start), [h('div', { style: { fontSize: '34px' }, text: u.title }), h('div', { class: 'sub', text: u.channel || '' }),
          h('p', { class: 'sub', text: 'The recording takes the stream when it starts. On the channel you are watching it shares the stream; on another channel, Watch & record switches to the recording.' })], actions);
      }
    });
  }
  function checkFollow() {
    var s = S.status || {};
    if (S.followId && S.playing && S.playing.mode === 'live' && s.state === 'recording' && s.recording && s.recording.id === S.followId) {
      var rec = s.recording; S.followId = null;
      if (rec.channel !== S.playing.variant.name) playRecLive(rec.id, rec.title, false);
    }
  }
  setInterval(function () { if (S.token) loadStatus(); }, 15000);
  // watch time per channel (for "most watched" in the favourites): 30 s at a time while live TV plays
  setInterval(function () {
    var p = S.playing;
    if (!p || p.mode !== 'live' || video.paused || video.readyState < 2) return;
    Logic.addWatch(S.watch, p.group.key, 30, now());
    store.set('watch', S.watch);
  }, 30000);
  setInterval(function () { if (S.token) { loadUpcoming(); loadNowNext(); if (S.view === 'recordings') loadLibrary(); } }, 60000);
  // the rest now and then: usually "304, nothing changed"
  setInterval(function () { if (S.token) { loadChannels(); loadLibrary(); loadFilms(); loadRadio(); } }, 15 * 60000);

  // --- keys ----------------------------------------------------------------------------------------------------

  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    var ov = document.getElementById('overlay');
    var hasDialog = !!ov.querySelector('.scrim');
    if (S.radio && !hasDialog && !(k === K.BACK || k === K.ESC || k === K.BACKSPACE)) {
      if (radioKey(k)) { e.preventDefault(); return; }
    }
    if (k === K.BACK || k === K.ESC || (k === K.BACKSPACE && !(Nav.current() && Nav.current().tagName === 'INPUT'))) {
      e.preventDefault();
      if (hasDialog) { closeDialog(); return; }
      if (S.radio) { stopRadio(); return; }
      if (ov.querySelector('.chlist')) { ov.innerHTML = ''; return; }
      if (S.playing) { stopVideo(); return; }
      if (S.view !== 'live' && S.view !== 'login') { S.view = 'live'; render(); return; }
      return;   // webOS: the system handles Back on the start screen (leaves the app)
    }
    if (S.playing && !hasDialog && !ov.querySelector('.chlist') && !ov.querySelector('.busy')) {
      var p = S.playing;
      if (k === K.CH_UP || (p.mode === 'live' && k === K.UP && !ov.querySelector('.osd .f'))) { zap(1); e.preventDefault(); return; }
      if (k === K.CH_DOWN || (p.mode === 'live' && k === K.DOWN && !ov.querySelector('.osd .f'))) { zap(-1); e.preventDefault(); return; }
      if (k >= 48 && k <= 57 && p.mode === 'live') { numberKey(k - 48); return; }
      if (k === K.RED || k === K.GREEN) { playerOptions(); return; }
      if (k === K.OK && p.mode === 'live') { channelList(); return; }
      if (k === K.OK && !ov.querySelector('.osd .f')) { renderOsd(true); return; }
      if (p.mode === 'recording' && (k === K.REW || k === K.FF || ((k === K.LEFT || k === K.RIGHT) && !ov.querySelector('.osd .f')))) {
        seekBy(k === K.LEFT || k === K.REW ? -SEEK_STEP : SEEK_STEP); e.preventDefault(); return;
      }
      if (k === K.PAUSE || (k === K.PLAY && !video.paused)) { video.pause(); renderOsd(true); return; }
      if (k === K.PLAY) { video.play(); return; }
      if (k === K.STOP) { stopVideo(); return; }
      if (k === K.INFO || k === K.UP || k === K.DOWN) { renderOsd(true); }
      if (k === 46 || k === K.BACKSPACE) return;
    }
    if (!S.playing && !hasDialog && (k === K.RED || k === K.INFO)) {
      var fg = focusedGroup();
      if (fg) { channelOptions(fg); e.preventDefault(); return; }
    }
    if (ov.querySelector('.chlist') && k === K.RED) { var cg = focusedGroup(); if (cg) { ov.innerHTML = ''; channelOptions(cg); return; } }
    if (!S.playing && S.view === 'live' && k === K.CH_UP && S.groups.length) { var g = S.groups.filter(function (x) { return x.key === store.get('lastChannel', ''); })[0] || S.groups[0]; playLive(g); return; }
    if (Nav.handle(e)) e.preventDefault();
  });

  // webOS: pause when the app goes to the background, continue when it comes back
  document.addEventListener('webOSRelaunch', function () { if (S.token) loadAll(); });
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { saveProgress(false); if (S.playing && S.playing.mode !== 'recording') stopVideo(); else video.pause(); }
    else if (S.token) loadAll();             // back in the app: check what changed meanwhile
  });

  // for the tests (node + jsdom): run the timer work now instead of waiting for it
  window.TVProxyApp = { state: S, tick: function () { checkReminders(); checkSoon(); return loadStatus(); } };

  start();
})();
