/* TVProxy for LG webOS (webOS 6 = Chrome 79): the same App API as the Android
   and desktop apps (/api/app/v1). The video is the TV's own player (<video>),
   which plays the MPEG-TS streams and AC-3 sound itself. No "?." or "??". */
(function () {
  'use strict';
  var VERSION = '1.0.0';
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
  };

  // --- helpers --------------------------------------------------------------------------

  function h(tag, attrs) {
    var el = document.createElement(tag);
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
  function api(method, path, body) {
    var headers = { 'Accept': 'application/json' };
    if (S.token) headers.Authorization = 'Bearer ' + S.token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    var ctrl = new AbortController();
    var timer = setTimeout(function () { ctrl.abort(); }, 20000);
    return fetch(S.server + '/api/app/v1' + path, { method: method, headers: headers, body: body === undefined ? undefined : JSON.stringify(body), signal: ctrl.signal })
      .then(function (r) {
        clearTimeout(timer);
        if (r.status === 204) return null;
        return r.text().then(function (text) {
          var data = null;
          try { data = text ? JSON.parse(text) : null; } catch (e) { /* not JSON */ }
          if (!r.ok) {
            var err = data && data.error;
            if (r.status >= 500) report('server', 'HTTP ' + r.status + ' on ' + method + ' ' + path.split('?')[0], text.slice(0, 500));
            throw new ApiError(r.status, err ? err.code : 'HTTP_' + r.status, err ? err.message : 'The server answered ' + r.status, err && err.viewers);
          }
          return data;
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

  var QUALITY = /\s*(\b(FHD|UHD|4K|HD|SD|HEVC|H\.?265|50FPS|RAW)\b|\(.*?\))+\s*$/i;
  function cleanName(n) { var c = String(n).replace(QUALITY, '').trim(); return c || n; }
  function groupChannels(list) {
    var map = {}, order = [];
    list.forEach(function (c) {
      var key = (c.base_name || cleanName(c.name)).toLowerCase() + '|' + (c.group || 'Other');
      if (!map[key]) { map[key] = []; order.push(key); }
      map[key].push(c);
    });
    return order.map(function (key) {
      var v = map[key].slice().sort(function (a, b) { return (a.quality_rank - b.quality_rank) || (a.number - b.number); });
      return { key: key, name: cleanName(v[0].name), number: Math.min.apply(null, v.map(function (c) { return c.number; })),
        group: v[0].group || 'Other', logo: (v.filter(function (c) { return c.logo; })[0] || {}).logo || '',
        favorite: v.some(function (c) { return c.favorite; }), variants: v, ids: v.map(function (c) { return c.id; }) };
    }).sort(function (a, b) { return a.number - b.number; });
  }
  function pick(g) {
    if (S.quality !== 'auto') { var q = g.variants.filter(function (c) { return (c.quality || '').toUpperCase() === S.quality; })[0]; if (q) return q; }
    return g.variants[0];
  }
  function nowFor(g) { for (var i = 0; i < g.ids.length; i++) if (S.nowNext[g.ids[i]]) return S.nowNext[g.ids[i]]; return null; }
  function groupOf(id) { return S.groups.filter(function (g) { return g.ids.indexOf(id) >= 0; })[0] || null; }
  function progressOf(nn) { return nn && nn.now ? Math.max(0, Math.min(1, (now() - nn.now.start) / (nn.now.end - nn.now.start))) : 0; }

  // --- data --------------------------------------------------------------------------------------

  function loadAll() {
    return Promise.all([loadChannels(), loadNowNext(), loadStatus(), loadLibrary(), loadUpcoming()]);
  }
  function loadChannels() { return guard('GET', '/channels?limit=5000').then(function (r) { if (r) { S.channels = r.items; S.groups = groupChannels(r.items); render(); } }); }
  function loadNowNext() { return guard('GET', '/guide/now').then(function (r) { if (r) { S.nowNext = {}; r.items.forEach(function (n) { S.nowNext[n.channel_id] = n; }); render(); } }); }
  function loadStatus() { return api('GET', '/status').then(function (s) { S.status = s; updateStatus(); checkFollow(); }, function () {}); }
  function loadLibrary() { return guard('GET', '/library').then(function (r) { if (r) { S.library = r.items; probeHome(); render(); } }); }
  function loadUpcoming() {
    var manager = S.me && (S.me.account.role === 'owner' || S.me.account.role === 'admin');
    return guard('GET', '/upcoming' + (manager ? '?all=1' : '')).then(function (r) { if (r) { S.upcoming = r.items; render(); checkSoon(); } });
  }
  function origin(u) { var m = /^(https?:\/\/[^/]+)/.exec(u); return m ? m[1] : null; }
  function probeHome() {
    var seen = {};
    (S.library || []).forEach(function (r) { (r.sources || []).forEach(function (s) { if (s.where === 'home') seen[origin(s.url)] = true; }); });
    Object.keys(seen).forEach(function (o) {
      var ctrl = new AbortController(); setTimeout(function () { ctrl.abort(); }, 1500);
      fetch(o + '/health', { mode: 'no-cors', signal: ctrl.signal }).then(function () { S.homeOk[o] = true; }, function () { S.homeOk[o] = false; });
    });
  }
  function orderedSources(r) {
    var home = (r.sources || []).filter(function (s) { return s.where === 'home' && S.homeOk[origin(s.url)] === true; });
    return home.concat((r.sources || []).filter(function (s) { return s.where === 'server'; }));
  }
  function resumeAt(r) { var p = r.progress; return p && !p.watched && p.position_s > 30 ? p.position_s : null; }

  // --- session ---------------------------------------------------------------------------------

  function signedOut(why) {
    S.token = null; store.set('token', null); S.me = null; stopVideo(); S.view = 'login'; render(); if (why) toast(why);
  }
  function start() {
    if (!S.token) { S.view = 'login'; render(); return; }
    api('GET', '/me').then(function (me) {
      S.me = me; S.view = 'live'; render(); loadAll(); askErrorReports(); sendReports();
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
    else if (S.view === 'settings') page = settingsView();
    else page = liveView();
    app.appendChild(h('div', { class: 'shell' }, menu(), h('div', { class: 'page' }, page)));
    if (!document.querySelector('#overlay .scrim')) Nav.refresh(keep);
  }

  function menu() {
    function item(view, label) {
      return h('div', { class: 'item f' + (S.view === view ? ' active' : ''), 'data-id': 'menu-' + view,
        onclick: function () { S.view = view; render(); Nav.refresh('menu-' + view); } }, label);
    }
    return h('div', { class: 'menu' }, h('div', { class: 'logo' }, h('img', { src: 'icon.png' }), 'TVProxy'),
      item('live', 'Live TV'), item('guide', 'Guide'), item('recordings', 'Recordings'), h('div', { class: 'spacer' }), item('settings', 'Settings'));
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

  function liveView() {
    var favs = S.groups.filter(function (g) { return g.favorite; });
    var byGroup = {}, order = [];
    S.groups.forEach(function (g) { if (!byGroup[g.group]) { byGroup[g.group] = []; order.push(g.group); } byGroup[g.group].push(g); });
    var list = h('div', { class: 'scroll', style: { top: '220px' } });
    if (!S.groups.length) list.appendChild(h('div', { class: 'sub', text: 'Loading channels…' }));
    if (favs.length) { list.appendChild(h('div', { class: 'section', text: 'Favourites' })); favs.forEach(function (g) { list.appendChild(channelRow(g)); }); }
    order.forEach(function (name) { list.appendChild(h('div', { class: 'section', text: name })); byGroup[name].forEach(function (g) { list.appendChild(channelRow(g)); }); });
    return [h('div', { class: 'title', text: 'Live TV' }), statusBar(), list];
  }

  // guide: one channel, one day
  function guideView() {
    var g = S.groups.filter(function (x) { return x.key === S.guideKey; })[0] || S.groups.filter(function (x) { return x.favorite; })[0] || S.groups[0];
    if (!g) return [h('div', { class: 'title', text: 'Guide' }), h('div', { class: 'sub', text: 'Loading…' })];
    var day = new Date(); day.setHours(0, 0, 0, 0);
    var from = day.getTime() / 1000 + S.guideDay * 86400, to = from + 86400;
    var key = g.key + '|' + from;
    if (S.guideLoaded !== key) {
      S.guideLoaded = key; S.guideItems = null;
      guard('GET', '/guide?from=' + Math.floor(from) + '&to=' + Math.floor(to) + '&channel_ids=' + g.ids.join(',')).then(function (r) {
        var seen = {};
        S.guideItems = r ? r.items.filter(function (p) { var k = Math.round(p.start) + '|' + p.title; if (seen[k]) return false; seen[k] = true; return true; })
          .sort(function (a, b) { return a.start - b.start; }) : [];
        render();
      });
    }
    var head = h('div', { class: 'row', style: { marginBottom: '16px' } },
      btn('◀', function () { stepChannel(g, -1); }, null, 'g-prev'), logo(g.logo), h('div', { class: 'grow', style: { fontSize: '34px' } }, g.name),
      btn('▶', function () { stepChannel(g, 1); }, null, 'g-next'), btn('Watch', function () { playLive(g); }, 'primary', 'g-watch'));
    var days = h('div', { class: 'tabs' });
    for (var i = 0; i < 7; i++) (function (i) {
      var label = i === 0 ? 'Today' : i === 1 ? 'Tomorrow' : new Date((from - S.guideDay * 86400 + i * 86400) * 1000).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric' });
      days.appendChild(btn(label, function () { S.guideDay = i; render(); }, S.guideDay === i ? 'on' : '', 'day-' + i));
    })(i);
    var list = h('div', { class: 'scroll', style: { top: '330px' } });
    var t = now();
    if (S.guideItems === null) list.appendChild(h('div', { class: 'sub', text: 'Loading…' }));
    else if (!S.guideItems.length) list.appendChild(h('div', { class: 'sub', text: 'No guide for this day' }));
    else S.guideItems.forEach(function (p) {
      var on = p.start <= t && p.end > t;
      list.appendChild(h('div', { class: 'prog f' + (on ? ' onair' : ''), 'data-id': 'p-' + p.id, 'data-autofocus': on || null, onclick: function () { programmeDialog(p, g); } },
        h('div', { class: 'time', text: fmtTime(p.start) }), h('div', { class: 'grow ellipsis', text: p.title })));
    });
    return [h('div', { class: 'title', text: 'Guide' }), head, days, list];
  }
  function stepChannel(g, step) {
    var i = S.groups.indexOf(g); var n = S.groups[(i + step + S.groups.length) % S.groups.length];
    S.guideKey = n.key; render(); Nav.refresh(step < 0 ? 'g-prev' : 'g-next');
  }
  function programmeDialog(p, g) {
    var t = now(), actions = [];
    if (p.start <= t && p.end > t) actions.push(btn('Watch', function () { closeDialog(); playLive(g); }, 'primary', null, true));
    if (p.end > t) actions.push(btn('Record', function () {
      closeDialog();
      guard('POST', '/recordings', { program_id: p.id, time_zone: Intl.DateTimeFormat().resolvedOptions().timeZone }).then(function (r) {
        if (r) { toast(['Scheduled: ' + p.title, r.note].filter(Boolean).join(' · ')); loadUpcoming(); }
      });
    }, null, null, !(p.start <= t && p.end > t)));
    actions.push(btn('Close', closeDialog));
    dialog(p.title, [h('div', { class: 'sub', text: g.name + ' · ' + fmtDay(p.start) + ' ' + fmtTime(p.start) + '–' + fmtTime(p.end) + ' · ' + fmtDur(p.end - p.start) }),
      p.description ? h('p', { text: p.description.slice(0, 600) }) : null], actions);
  }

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
  function stateText(u) {
    return { recording: 'Recording now', waiting: 'Waiting for the stream', conflict: 'Not recorded (conflict)', skipped: 'Skipped', planned: 'Will be planned' }[u.state] || 'Scheduled';
  }
  function recordingDialog(r) {
    var pos = resumeAt(r), actions = [];
    if (pos) actions.push(btn('Resume at ' + fmtDur(pos), function () { closeDialog(); playRecording(r, 0, 0, pos); }, 'primary', null, true));
    actions.push(btn(pos ? 'From the start' : 'Play', function () { closeDialog(); playRecording(r, 0, 0, 0); }, pos ? null : 'primary', null, !pos));
    (r.markers || []).forEach(function (m) { actions.push(btn('▶ ' + m.label, function () { closeDialog(); playRecording(r, m.byte, Math.max(0, m.at - r.start), 0); })); });
    actions.push(btn('Close', closeDialog));
    dialog(r.title, [h('div', { class: 'sub', text: r.channel + ' · ' + fmtDay(r.start) + ' ' + fmtTime(r.start) + '–' + fmtTime(r.end) + ' · ' + fmtDur(r.duration_s) }),
      orderedSources(r).length ? null : h('p', { style: { color: 'var(--warn)' }, text: 'Only at home: this copy is on srv01, which is not reachable from here.' })], actions);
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

  function settingsView() {
    var me = S.me || { account: {}, viewer: {} };
    function row(title, sub, controls) {
      return h('div', { class: 'card', style: { width: '100%', marginRight: '0' } }, h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: title }), sub ? h('div', { class: 'sub', text: sub }) : null)), h('div', { style: { marginTop: '16px' } }, controls));
    }
    var q = ['auto', 'FHD', 'HD', 'SD'].map(function (k) { return btn(k === 'auto' ? 'Auto' : k, function () { S.quality = k; store.set('quality', k); render(); }, S.quality === k ? 'on primary' : '', 'q-' + k); });
    var rep = store.get('errorReports', '');
    return [h('div', { class: 'title', text: 'Settings' }),
      h('div', { class: 'scroll', style: { top: '140px' } },
        row(me.account.name || me.account.email || '', (me.account.role || '') + ' · watching as ' + (me.viewer.name || '') + ' · ' + S.server, null),
        row('Quality', 'Which version of a channel to play', q),
        row('Error reports', 'Send crashes and playback errors to the server, so problems can be found and fixed. No passwords or viewing history.',
          [btn('Send', function () { store.set('errorReports', 'yes'); render(); sendReports(); }, rep === 'yes' ? 'on primary' : '', 'er-yes'),
           btn('Don\'t send', function () { store.set('errorReports', 'no'); store.set('pendingReports', []); render(); }, rep === 'no' ? 'on primary' : '', 'er-no')]),
        row('TVProxy for webOS ' + VERSION, 'Remote: CH+/CH− zap · OK channel list · numbers jump · ◀▶ seek recordings · Back stops', [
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
        h('div', null, h('div', { style: { fontSize: '60px' }, text: 'TVProxy' }), h('div', { class: 'sub', text: 'Sign in with your TVProxy account' }))),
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
    dialog('Send error reports?', h('p', { text: 'When something goes wrong (a crash, a channel or recording that will not play), TVProxy can send a report to the server so it can be fixed: the kind of error, the technical details, the app version and the TV model. No passwords or viewing history. You can change this in Settings.' }),
      [btn('Send reports', function () { store.set('errorReports', 'yes'); closeDialog(); sendReports(); }, 'primary', null, true),
       btn('Don\'t send', function () { store.set('errorReports', 'no'); closeDialog(); })]);
  }

  // --- player --------------------------------------------------------------------------------------------

  var video = document.getElementById('video');
  var osdTimer, progressTimer, digits = '', digitTimer;

  function playUrl(url, startS) {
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
    renderOsd(true);
  }
  function playLive(g, variant) {
    if (S.playing && S.playing.group && S.playing.group.key !== g.key) S.lastKey = S.playing.group.key;
    var v = variant || pick(g);
    var url = (v.streams && (v.streams.ts || v.streams.direct)) || '';
    if (!url) { toast('This channel has no stream'); return; }
    saveProgress(false);
    S.playing = { mode: 'live', group: g, variant: v, title: g.number + '  ' + g.name };
    playUrl(url, 0);
  }
  function zap(step) {
    if (!S.playing || S.playing.mode !== 'live') return;
    var i = Math.max(0, S.groups.indexOf(S.playing.group));
    playLive(S.groups[(i + step + S.groups.length) % S.groups.length]);
  }
  function mediaLink(path) {
    return api('GET', '/media-link?path=' + encodeURIComponent(path)).then(function (r) { return r.url; });
  }
  function playRecording(r, byte, offset, startS) {
    var sources = orderedSources(r);
    if (!sources.length) { toast('This recording is not reachable from here'); return; }
    var src = sources[0];
    saveProgress(false);
    S.playing = { mode: 'recording', rec: r, byte: byte, offset: byte ? offset : 0, title: r.title };
    if (src.where === 'home') { playUrl(byte ? src.url.replace('/files/', '/skip/' + byte + '/') : src.url, startS); return; }
    var path = '/recordings/' + r.id + '/file' + (byte ? '?skip=' + byte : '');
    mediaLink(path).then(function (url) { playUrl(url, startS); }, function (e) { stopVideo(); toast(e.message); });
  }
  function playRecLive(id, title, fromStart) {
    saveProgress(false);
    S.playing = { mode: 'reclive', recId: id, title: title + ' · recording' };
    mediaLink('/recordings/' + id + '/live' + (fromStart ? '?from=start' : '')).then(function (url) { playUrl(url, 0); }, function (e) { stopVideo(); toast(e.message); });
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

  function renderOsd(show) {
    var p = S.playing; if (!p) return;
    var ov = document.getElementById('overlay');
    if (ov.querySelector('.chlist') || ov.querySelector('.busy') || ov.querySelector('.scrim')) return;
    if (!show && !ov.querySelector('.osd')) return;
    ov.innerHTML = '';
    var sub = '';
    if (p.mode === 'live') { var nn = nowFor(p.group); sub = nn && nn.now ? nn.now.title + ' · until ' + fmtTime(nn.now.end) + (nn.next ? '   Next ' + fmtTime(nn.next.start) + ' ' + nn.next.title : '') : (p.variant.quality || ''); }
    else if (p.mode === 'recording') sub = fmtDur(p.offset + (video.currentTime || 0)) + ' of ' + fmtDur(p.rec.duration_s);
    else sub = 'A few seconds behind live';
    var jumps = p.mode === 'recording' ? (p.rec.markers || []).map(function (m) { return btn('▶ ' + m.label, function () { playRecording(p.rec, m.byte, Math.max(0, m.at - p.rec.start), 0); }); }) : null;
    ov.appendChild(h('div', { class: 'osd layer' }, h('div', { class: 't', text: p.title }), h('div', { class: 'sub', text: sub }),
      video.readyState < 3 && !video.paused ? h('div', { class: 'sub', text: 'Loading…' }) : null,
      jumps && jumps.length ? h('div', { style: { marginTop: '20px' } }, jumps) : null));
    if (jumps && jumps.length) Nav.refresh();
    clearTimeout(osdTimer);
    osdTimer = setTimeout(function () { var o = ov.querySelector('.osd'); if (o && S.playing) o.remove(); Nav.refresh(); }, 5000);
  }

  function channelList() {
    var ov = document.getElementById('overlay'); ov.innerHTML = '';
    var list = h('div', { class: 'chlist layer scroll', style: { left: '0', right: 'auto', top: '0', bottom: '0', position: 'absolute' } });
    S.groups.forEach(function (g) {
      var nn = nowFor(g);
      list.appendChild(h('div', { class: 'ch f', 'data-id': 'cl-' + g.key, 'data-autofocus': S.playing && S.playing.group === g ? true : null,
        onclick: function () { ov.innerHTML = ''; playLive(g); } },
        h('div', { class: 'num', text: g.number }), h('div', { class: 'grow' }, h('div', { class: 'name ellipsis', text: g.name }),
          nn && nn.now ? h('div', { class: 'now ellipsis', text: nn.now.title }) : null)));
    });
    ov.appendChild(list);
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
  setInterval(function () { if (S.token) { loadUpcoming(); loadNowNext(); } }, 60000);

  // --- keys ----------------------------------------------------------------------------------------------------

  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    var ov = document.getElementById('overlay');
    var hasDialog = !!ov.querySelector('.scrim');
    if (k === K.BACK || k === K.ESC || (k === K.BACKSPACE && !(Nav.current() && Nav.current().tagName === 'INPUT'))) {
      e.preventDefault();
      if (hasDialog) { closeDialog(); return; }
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
      if (k === K.OK && p.mode === 'live') { channelList(); return; }
      if (k === K.OK && !ov.querySelector('.osd .f')) { renderOsd(true); return; }
      if (k === K.LEFT && p.mode === 'recording' && !ov.querySelector('.osd .f')) { try { video.currentTime = Math.max(0, video.currentTime - 10); } catch (x) { /* */ } renderOsd(true); return; }
      if (k === K.RIGHT && p.mode === 'recording' && !ov.querySelector('.osd .f')) { try { video.currentTime = video.currentTime + 30; } catch (x) { /* */ } renderOsd(true); return; }
      if (k === K.REW) { try { video.currentTime = Math.max(0, video.currentTime - 30); } catch (x) { /* */ } return; }
      if (k === K.FF) { try { video.currentTime = video.currentTime + 60; } catch (x) { /* */ } return; }
      if (k === K.PAUSE || (k === K.PLAY && !video.paused)) { video.pause(); renderOsd(true); return; }
      if (k === K.PLAY) { video.play(); return; }
      if (k === K.STOP) { stopVideo(); return; }
      if (k === K.INFO || k === K.UP || k === K.DOWN) { renderOsd(true); }
      if (k === 46 || k === K.BACKSPACE) return;
    }
    if (!S.playing && S.view === 'live' && k === K.CH_UP && S.groups.length) { var g = S.groups.filter(function (x) { return x.key === store.get('lastChannel', ''); })[0] || S.groups[0]; playLive(g); return; }
    if (Nav.handle(e)) e.preventDefault();
  });

  // webOS: pause when the app goes to the background, continue when it comes back
  document.addEventListener('webOSRelaunch', function () { if (S.token) loadAll(); });
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { saveProgress(false); if (S.playing && S.playing.mode !== 'recording') stopVideo(); else video.pause(); }
  });

  start();
})();
