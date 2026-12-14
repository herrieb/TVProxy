/* TVProxy for LG webOS (webOS 6 = Chrome 79): the same App API as the Android
   and desktop apps (/api/app/v1). The video is the TV's own player (<video>),
   which plays the MPEG-TS streams and AC-3 sound itself. No "?." or "??". */
(function () {
  'use strict';
  var VERSION = '1.38.5';
  var SERVERS = [['https://tv.berrie.uk', 'Pi (tv.berrie.uk)'], ['https://tv2.berrie.uk', 'srv01 (tv2.berrie.uk)']];
  var K = { BACK: 461, ESC: 27, BACKSPACE: 8, CH_UP: 33, CH_DOWN: 34, RED: 403, GREEN: 404, YELLOW: 405, BLUE: 406,
            PLAY: 415, PAUSE: 19, STOP: 413, REW: 412, FF: 417, INFO: 457, OK: 13, UP: 38, DOWN: 40, LEFT: 37, RIGHT: 39 };

  // Family profiles (app/family.py): these settings are kept per profile on this TV; the rest is the TV's own.
  var PERSONAL = ['askLog', 'recent', 'watch', 'watchHours', 'subSettings', 'subLang', 'seriesSeason', 'lastChannel', 'lastStation', 'vizMode',
    'toldEpisodes', 'filmGenre', 'hiddenGroups', 'startLast', 'eqMode', 'liveTab', 'radioTab', 'lang', 'theme', 'showScores', 'goalAlerts',
    'splitLayout', 'splitSound', 'splitBackdrop'];
  var PROFILE = null;
  try { PROFILE = JSON.parse(localStorage.getItem('tvproxy.profile') || 'null'); } catch (e) { PROFILE = null; }
  function skey(k) { return 'tvproxy.' + (PROFILE && PROFILE.id && PERSONAL.indexOf(k) >= 0 ? 'p' + PROFILE.id + '.' : '') + k; }
  var store = {
    get: function (k, d) { try { var v = localStorage.getItem(skey(k)); return v === null ? d : JSON.parse(v); } catch (e) { return d; } },
    set: function (k, v) { try { localStorage.setItem(skey(k), JSON.stringify(v)); } catch (e) { /* full */ } },
  };
  // The language (i18n.js): the profile's, kept on this TV too so the app starts in it before the server answers.
  T.set(store.get('lang', 'en'));

  // The theme (css/themes.css), per person: kept on the server with the profile (GET/PUT /theme) and on this TV,
  // so the app starts in it before the server answers. Ids as app/family.py THEMES.
  var THEMES = ['berrie', 'psv', 'galatasaray', 'noir', 'aurora', 'ocean', 'sunset', 'emerald', 'velvet', 'graphite'];
  var THEME_NAMES = { berrie: 'Berrie', psv: 'PSV', galatasaray: 'Galatasaray', noir: 'Noir', aurora: 'Aurora',
    ocean: 'Ocean', sunset: 'Sunset', emerald: 'Emerald', velvet: 'Velvet', graphite: 'Graphite' };
  function applyTheme(id) {
    id = THEMES.indexOf(id) >= 0 ? id : 'berrie';
    var b = document.body;
    if (b) b.className = (b.className.replace(/(^|\s)theme-\S+/g, '') + ' theme-' + id).replace(/^\s+/, '');
    store.set('theme', id);
    return id;
  }
  applyTheme(store.get('theme', 'berrie'));
  // the club themes show the club's crest where Berrie's logo is (menu)
  var THEME_LOGOS = { psv: 'img/themes/psv-logo.png', galatasaray: 'img/themes/galatasaray-logo.png' };
  function themeLogo() { return THEME_LOGOS[store.get('theme', 'berrie')] || null; }
  function profileLang() {
    var p = S.profile || (S.profiles || []).filter(function (x) { return x.id === 0; })[0];
    return (p && p.lang) || store.get('lang', 'en');
  }
  function profileTheme() {
    var p = S.profile || (S.profiles || []).filter(function (x) { return x.id === 0; })[0];
    return (p && p.theme) || store.get('theme', 'berrie');
  }
  /** Use the profile's language; true when it changed (the caller draws again). */
  function applyLang() {
    var was = T.lang(), now = T.set(profileLang());
    store.set('lang', now);
    try { document.documentElement.lang = now; } catch (e) { /* no document */ }
    return was !== now;
  }

  var S = {
    server: store.get('server', SERVERS[0][0]), token: store.get('token', null), email: store.get('email', ''),
    me: null, view: 'today', recTab: 'library', groups: [], channels: [], nowNext: {}, status: {}, library: null,
    upcoming: null, homeOk: {}, playing: null, guideKey: null, guideDay: 0, guideItems: null, lastKey: null,
    quality: store.get('quality', 'auto'), followId: null, warned: store.get('warned', []),
    askLog: store.get('askLog', []), askChosen: false, sport: { date: null, sub: null }, showScores: store.get('showScores', false), goalAlerts: store.get('goalAlerts', 'off'), sportPrefs: null, review: null, hidden: store.get('hiddenGroups', []), startLast: store.get('startLast', false), reminders: [], remShown: [],
    watch: store.get('watch', {}), filmQ: '', liveTab: store.get('liveTab', ''), radioTab: store.get('radioTab', ''), filmGenre: store.get('filmGenre', '*'), clTab: null,
    guideTab: 'channel', searchQ: '', searchItems: null, gridFilter: 'fav', gridItems: {}, gridLoaded: null,
    adult: { available: false, shown: false, unlocked: false, categories: [], items: null, category: '', q: '', key: null },
    pinOpen: null,
    today: null, cont: null, todayAt: 0, series: null, seriesShow: null, radioBack: null,
    games: null, game: null, gameKeys: null, keyCapture: null, gameTv: false, gameKeysOpen: false, gameKeyIndex: 0,
    ctrlKeys: null, ctrlIndex: 0, ctrlOpen: false, axisDir: {}, pair: null, pairMsg: '', pairBusy: false,
    details: null, detailsBack: null, history: null,
    profile: PROFILE, profiles: null, timeLeft: null,
  };
  /** This TV's own id for casting (random, kept on the TV). */
  var DEVICE_ID = store.get('deviceId', null);
  if (!DEVICE_ID) { DEVICE_ID = 'webos-' + Math.random().toString(36).slice(2, 10) + Date.now().toString(36); store.set('deviceId', DEVICE_ID); }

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
    if (diff === 0) return T('Today'); if (diff === 1) return T('Tomorrow'); if (diff === -1) return T('Yesterday');
    return d.toLocaleDateString(T.locale(), { weekday: 'short', day: 'numeric', month: 'short' });
  }
  function clock(s) { s = Math.max(0, Math.floor(s)); var hh = Math.floor(s / 3600), mm = Math.floor(s / 60) % 60, ss = s % 60; return (hh ? hh + ':' + (mm < 10 ? '0' : '') : '') + mm + ':' + (ss < 10 ? '0' : '') + ss; }
  function fmtDur(s) { var m = Math.floor(s / 60); return m >= 60 ? Math.floor(m / 60) + ' h ' + (m % 60) + T(' min') : m + T(' min'); }
  function now() { return Date.now() / 1000; }
  var toastTimer;
  function toast(msg) {
    var t = document.getElementById('toast'); t.textContent = T(msg);   // (also the server's messages) t.classList.add('show');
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
    if (S.profile && S.profile.id) headers['X-Profile'] = String(S.profile.id);
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    var ctrl = new AbortController();
    var timer = setTimeout(function () { ctrl.abort(); }, opts.timeout || 20000);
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
            throw new ApiError(r.status, err ? err.code : 'HTTP_' + r.status, err ? err.message : T('The server answered ') + r.status, err && err.viewers);
          }
          return opts.raw ? { status: r.status, etag: r.headers.get('ETag'), data: data } : data;
        });
      }, function () {
        clearTimeout(timer);
        throw new ApiError(0, 'NETWORK', T('No connection to ') + S.server);
      });
  }
  /** Like api(), but a 401 signs out and other errors become a message (null). */
  function guard(method, path, body) {
    return api(method, path, body).catch(function (e) {
      if (e.status === 401 && S.token) { signedOut(T('Signed out: ') + e.message); return null; }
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
    radio: { path: '/radio', id: 'id', apply: function (items) { S.stations = items; changed(['radio', 'today']); } },
    series: { path: '/series', id: 'id', quiet: true, apply: function (items) {
      S.series = items;
      if (S.playing && S.playing.rec && S.playing.rec.show) {            // the show playing: its new copy (for the next episode)
        var fresh = items.filter(function (x) { return x.id === S.playing.rec.show.id; })[0];
        if (fresh) S.playing.rec.show = fresh;
      }
      changed(['films', 'today']);
    } },
  };
  var copies = {}, syncing = {};
  function cacheOwner() { return S.server + '|' + String(S.token || '').slice(-16) + (S.profile && S.profile.id ? '|p' + S.profile.id : ''); }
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
      if (e.status === 401 && S.token) { signedOut(T('Signed out: ') + e.message); return false; }
      if (!c && L.quiet) { if (name === 'series' && !S.series) S.series = []; return false; }   // not on this server (yet)
      if (!c) { if (name === 'films') { S.films = []; changed(['films']); } toast(e.message || String(e)); }
      return false;                         // a copy is there: keep showing it, try again later
    }).then(function (r) { syncing[name] = null; return r; });
    syncing[name] = p;
    return p;
  }
  /** The guide's now/next changed: only the channel rows on screen are rebuilt, not the page. */
  function patchNowNext() {
    if (S.view === 'today') { changed(['today']); return; }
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
    return Promise.all([sync('channels'), sync('nownext'), loadStatus(), sync('library'), loadUpcoming(), sync('films'), sync('radio'), loadAdult(), sync('series'), loadReminders(),
      loadRatings(), S.view === 'today' ? loadToday() : null]);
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
    gameKeys();                     // the keys of a game, as the family set them
    controllerKeysOn();             // a controller drives the whole app
    S.view = 'today';
    loadCopies().then(function () { changed(null); });
    api('GET', '/me').then(function (me) {
      S.me = me; changed(null);
      loadProfiles(true);
      loadAll().then(function () {
        if (S.startLast && !S.playing) { var g = S.groups.filter(function (x) { return x.key === store.get('lastChannel', ''); })[0]; if (g) playLive(g); }
      });
      askErrorReports(); sendReports(); moveOldReminders(); hello(); loadSportPrefs(); remoteStart();
    }, function (e) {
      if (e.status === 401) signedOut(); else { S.view = 'today'; render(); toast(e.message); loadAll(); }
    });
  }

  // --- views -------------------------------------------------------------------------------------

  function render() {
    if (S.playing) { renderOsd(); return; }
    if (S.view !== 'gamekeys') stopKeyPoll();
    var keep = Nav.currentId();
    if (S.view !== 'ask') S.askChosen = false;   // asked again next time Ask Berrie opens
    var app = document.getElementById('app');
    var scrolls = keepScroll(app);
    app.innerHTML = '';
    if (S.view === 'login' || !S.token) { app.appendChild(loginView()); app.appendChild(clockEl('clock')); Nav.refresh(keep); return; }
    var page;
    if (S.view === 'today') page = todayView();
    else if (S.view === 'search') page = searchView();
    else if (S.view === 'ask') page = askView();
    else if (S.view === 'picks') page = picksView();
    else if (S.view === 'sport') page = sportView();
    else if (S.view === 'review') page = reviewView();
    else if (S.view === 'details' && S.details) page = detailsView();
    else if (S.view === 'guide') page = guideView();
    else if (S.view === 'recordings') page = recordingsView();
    else if (S.view === 'films') page = filmsView();
    else if (S.view === 'adult') page = adultView();
    else if (S.view === 'radio') page = radioView();
    else if (S.view === 'games') page = gamesView();
    else if (S.view === 'gamekeys') page = gameKeysView();
    else if (S.view === 'ctrlkeys') page = ctrlKeysView();
    else if (S.view === 'ctrlpair') page = ctrlPairView();
    else if (S.view === 'settings') page = settingsView();
    else page = liveView();
    app.appendChild(h('div', { class: 'shell' }, menu(), h('div', { class: 'page', 'data-zone': 'page' }, page, clockEl('clock'))));
    scrolls();
    if (!document.querySelector('#overlay .scrim')) Nav.refresh(keep);
  }
  /** Today's rows keep their scroll position over a redraw (no jumps when new data comes in). */
  function keepScroll(app) {
    var was = {}, list = app.querySelector('.today');
    if (!list) return function () {};
    was.top = list.scrollTop;
    var rows = list.querySelectorAll('[data-row]');
    for (var i = 0; i < rows.length; i++) was[rows[i].getAttribute('data-row')] = rows[i].scrollLeft;
    return function () {
      var l2 = app.querySelector('.today'); if (!l2) return;
      l2.scrollTop = was.top;
      var r2 = l2.querySelectorAll('[data-row]');
      for (var j = 0; j < r2.length; j++) { var k = r2[j].getAttribute('data-row'); if (was[k]) r2[j].scrollLeft = was[k]; }
    };
  }

  // the menu: always open, with groups (Live, Media) whose items show under them when the group is chosen
  var MENU_GROUPS = {
    live: { label: 'Live', icon: '📺', views: ['live', 'guide', 'radio', 'recordings'] },
    media: { label: 'Media', icon: '🎬', views: ['films', 'series', 'provider', 'picks'] }
  };
  function menuGroupOf(view) {
    if (view === 'films') return 'media';
    for (var g in MENU_GROUPS) if (MENU_GROUPS[g].views.indexOf(view) >= 0) return g;
    return null;
  }
  function menu() {
    function go(view, tab) {
      if (view === 'today') { S.menuOpen = null; openToday(); return; }
      S.menuOpen = menuGroupOf(view);
      if (view === 'search') { S.view = 'search'; render(); Nav.refresh('search-in'); return; }
      if (view === 'films') { S.filmTab = tab || null; S.filmQ = ''; S.seriesShow = null; }   // Films: the page picks its tab
      S.view = view; render(); Nav.refresh('menu-' + (tab && tab !== 'films' ? tab : view));
      var list = { recordings: 'library', films: 'films', radio: 'radio' }[view];
      if (list) sync(list);
      if (view === 'films') sync('series');                      // a quick "anything new?" (usually 304)
      if (view === 'recordings') loadUpcoming(); // the page that changes most: always checked
      if (view === 'picks' && (!S.picks || S.picks.error)) loadPicks();
      if (view === 'games') loadGames();
      if (view === 'sport') { S.sport.sub = null; loadSport(S.sport.date); }
    }
    function active(view, tab) {
      if (view === 'films') return S.view === 'films' && (tab ? S.filmTab === tab : !S.filmTab || S.filmTab === 'films');
      return S.view === view;
    }
    function item(view, label, icon, tab, sub) {
      return h('div', { class: 'item f' + (sub ? ' sub-item' : '') + (active(view, tab) ? ' active' : ''), 'data-id': 'menu-' + (tab && tab !== 'films' ? tab : view),
        onclick: function () { go(view, tab); } }, h('span', { class: 'ic', text: icon }), h('span', { class: 'lb', text: label }));
    }
    var kid = isKid();
    var cur = S.view === 'films' ? 'media' : menuGroupOf(S.view);
    var open = S.menuOpen === undefined ? cur : S.menuOpen;
    function group(key, children) {
      var g = MENU_GROUPS[key], isOpen = open === key || cur === key;
      var head = h('div', { class: 'item f group-head' + (cur === key ? ' in-group' : '') + (isOpen ? ' open' : ''), 'data-id': 'menu-g-' + key,
        onclick: function () { if (isOpen && cur === key) { S.menuOpen = null; render(); Nav.refresh('menu-g-' + key); return; } children[0].click(); } },
        h('span', { class: 'ic', text: g.icon }), h('span', { class: 'lb', text: T(g.label) }), h('span', { class: 'chev', text: isOpen ? '▾' : '▸' }));
      return h('div', { class: 'menu-group' + (isOpen ? ' open' : '') }, head, h('div', { class: 'subs' }, children));
    }
    var hasProvider = (S.films || []).some(function (f) { return f.kind === 'provider'; });
    var live = [item('live', T('TV'), '📺', null, true), item('guide', T('Guide'), '📅', null, true), item('radio', T('Radio'), '📻', null, true)];
    if (!kid) live.push(item('recordings', T('Recordings'), '⏺', null, true));
    var media = [item('films', T('Films'), '🎬', null, true)];
    if (hasProvider) media.push(item('films', T('Provider films'), '🎞', 'provider', true));
    if (S.series && S.series.length) media.push(item('films', T('Series'), '📺', 'series', true));
    media.push(item('picks', T('Berrie picks'), '👍', null, true));
    var links = [item('today', T('Today'), '☀'), group('live', live), group('media', media), item('sport', T('Sport'), '⚽'),
      item('games', T('Games'), '🎮'), item('ask', T('Ask Berrie'), '💬'), item('search', T('Search'), '🔍')];
    // only after Settings → Adult section → Show; never remembered: hidden again when Berrie TV starts
    if (!kid && S.adult.available && S.adult.shown) links.push(item('adult', T('Adult'), '🔒'));
    links.push(h('div', { class: 'spacer' }));
    if ((S.profiles || []).length > 1) links.push(h('div', { class: 'item f profile-item', 'data-id': 'menu-profile', onclick: function () { profilePicker(); } },
      h('span', { class: 'ic', text: kid ? '🧸' : '👤' }), h('span', { class: 'lb', text: S.profile ? S.profile.name : profileName(0) })));
    if (!kid) links.push(item('settings', T('Settings'), '⚙'));
    return h('div', { class: 'menu-slot', 'data-zone': 'menu' }, h('div', { class: 'menu' },
      h('div', { class: 'logo' }, h('img', { src: themeLogo() || 'icon.png' }), h('span', { text: 'Berrie TV' })), links));
  }

  function statusText(s) {
    if (s.state === 'recording' && s.recording) return ['var(--live)', T('Recording ') + s.recording.title + T(' until ') + fmtTime(s.recording.end)];
    if (s.state === 'recording') return ['var(--live)', T('Stream in use by the recorder')];
    if (s.state === 'watching') { var v = (s.streams || []).filter(function (x) { return x.kind === 'viewer'; })[0]; return ['var(--warn)', T('Watching') + (v ? ' ' + v.channel : '')]; }
    return ['var(--ok)', T('Stream free') + (s.next_recording ? T(' · next recording ') + fmtDay(s.next_recording.start) + ' ' + fmtTime(s.next_recording.start) : '')];
  }
  function statusBar() { var t = statusText(S.status || {}); return h('div', { class: 'status', id: 'status' }, h('span', { class: 'dot', style: { background: t[0] } }), t[1]); }
  function updateStatus() { var el = document.getElementById('status'); if (el) el.parentNode.replaceChild(statusBar(), el); }

  function channelRow(g) {
    var nn = nowFor(g);
    return h('div', { class: 'ch f', 'data-id': 'ch-' + g.key, onclick: function () { playLive(g); } },
      h('div', { class: 'num', text: g.number }), logo(g.logo),
      h('div', { class: 'grow' }, h('div', { class: 'name ellipsis' }, (g.favorite ? '★ ' : '') + g.name, groupBadge(g)),
        nn && nn.now ? [h('div', { class: 'now ellipsis', text: nn.now.title + T(' · until ') + fmtTime(nn.now.end) }),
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
      tabs.push({ key: '\u2605', label: T('\u2605 Favourites') });
      by['\u2605'] = []; sections['\u2605'] = [];
      parts.forEach(function (p) { sections['\u2605'].push({ title: T(p.title), at: by['\u2605'].length }); by['\u2605'] = by['\u2605'].concat(p.items); });
    }
    var groupTabs_ = [];
    visibleGroups().forEach(function (g) {
      if (!by[g.group]) { by[g.group] = []; groupTabs_.push({ key: g.group, label: g.group }); }
      by[g.group].push(g);
    });
    // first NL Algemeen, NL Sport and TR Sport, then the other groups in their usual order
    var FIRST = [/^(netherland|nederland)\s*-\s*algemeen$/i, /^(netherland|nederland)\s*-\s*sport$/i, /^t(ü|u)rkiye\s*-\s*sport$/i];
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
    if (!S.groups.length) list.appendChild(h('div', { class: 'sub', text: T('Loading channels…') }));
    var entries = [], heads = ct.sections[tab] || [];
    (ct.by[tab] || []).forEach(function (g, i) {
      heads.forEach(function (sct) { if (sct.at === i && heads.length > 1) entries.push({ section: sct.title }); });
      entries.push({ g: g, id: 'ch-' + g.key });
    });
    lazyFill(list, entries, function (e) { return e.section ? h('div', { class: 'section', text: e.section }) : channelRow(e.g); }, Nav.currentId());
    return [h('div', { class: 'title', text: T('Live TV') }), statusBar(),
      groupTabs('lt-', ct.tabs, tab, function (key) { S.liveTab = key; store.set('liveTab', key); render(); }),
      h('div', { class: 'sub', style: { position: 'absolute', bottom: '8px', right: '64px', fontSize: '20px' } }, h('span', { style: { color: '#ff5252' }, text: '● ' }), T('Red: options for a channel')),
      list];
  }

  /** The channel the focus is on (a row in the live list or the channel list). */
  function focusedGroup() {
    var id = Nav.currentId() || '';
    var key = id.indexOf('ch-') === 0 || id.indexOf('cl-') === 0 || id.indexOf('tl-') === 0 ? id.slice(3) : null;
    return key ? S.groups.filter(function (g) { return g.key === key; })[0] || null : null;
  }

  function recordNow(g) {
    var nn = nowFor(g), t = now();
    var end = (nn && nn.now ? nn.now.end : t + 7200) + 300;
    guard('POST', '/recordings', { channel_id: pick(g).id, start: t, end: end, title: nn && nn.now ? nn.now.title : g.name,
      time_zone: Intl.DateTimeFormat().resolvedOptions().timeZone }).then(function (r) {
      if (r) { toast(T('Recording ') + g.name + T(' until ') + fmtTime(end) + (r.note ? ' · ' + r.note : '')); loadUpcoming(); }
    });
  }

  function toggleFavourite(g) {
    var ids = S.channels.filter(function (c) { return c.favorite; }).map(function (c) { return c.id; });
    if (g.favorite) ids = ids.filter(function (id) { return g.ids.indexOf(id) < 0; }); else ids.push(g.variants[0].id);
    guard('PUT', '/favorites', { channel_ids: ids }).then(function (r) {
      if (!r) return;
      S.channels.forEach(function (c) { c.favorite = r.channel_ids.indexOf(c.id) >= 0; });
      S.groups = groupChannels(S.channels); render();
      toast(g.favorite ? T('Removed from favourites') : T('Added to favourites'));
    });
  }

  function channelOptions(g) {
    var nn = nowFor(g), actions = [btn(T('Watch'), function () { closeDialog(); playLive(g); }, 'primary', null, true)];
    g.variants.length > 1 && g.variants.forEach(function (v) { actions.push(btn('▶ ' + (v.quality || 'SD'), function () { closeDialog(); playLive(g, v); })); });
    actions.push(btn(g.favorite ? T('★ Remove favourite') : T('☆ Favourite'), function () { closeDialog(); toggleFavourite(g); }));
    actions.push(btn(T('● Record now'), function () { closeDialog(); recordNow(g); }, 'danger'));
    actions.push(btn(T('Guide'), function () { closeDialog(); stopVideoQuiet(); S.view = 'guide'; S.guideTab = 'channel'; S.guideKey = g.key; render(); }));
    actions.push(btn(T('Hide group “') + g.group + '”', function () {
      closeDialog(); S.hidden = S.hidden.concat([g.group]); store.set('hiddenGroups', S.hidden); render(); toast(T('Hidden; show it again in Settings'));
    }));
    dialog(g.number + '  ' + g.name, [nn && nn.now ? h('div', { class: 'sub', text: T('Now: ') + nn.now.title + T(' · until ') + fmtTime(nn.now.end) }) : null,
      nn && nn.next ? h('div', { class: 'sub', text: T('Next: ') + fmtTime(nn.next.start) + ' ' + nn.next.title }) : null], actions);
  }

  // guide: one channel per day, a grid of the favourites, or search
  function guideView() {
    var tabs = h('div', { class: 'tabs' },
      btn(T('Channel'), function () { S.guideTab = 'channel'; render(); }, S.guideTab === 'channel' ? 'on' : '', 'gt-channel'),
      btn(T('Grid'), function () { S.guideTab = 'grid'; render(); }, S.guideTab === 'grid' ? 'on' : '', 'gt-grid'),
      btn(T('🔍 Search'), function () { S.view = 'search'; render(); Nav.refresh('search-in'); }, '', 'gt-search'));
    var body = S.guideTab === 'grid' ? guideGrid() : guideChannel();
    return [h('div', { class: 'title', text: T('Guide') }), tabs].concat(body);
  }

  function guideChannel() {
    var g = S.groups.filter(function (x) { return x.key === S.guideKey; })[0] || S.groups.filter(function (x) { return x.favorite; })[0] || S.groups[0];
    if (!g) return [h('div', { class: 'sub', text: T('Loading…') })];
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
      btn('◀', function () { stepChannel(g, -1); }, null, 'g-prev'), logo(g.logo), h('div', { class: 'grow', style: { fontSize: '34px' } }, g.name, groupBadge(g)),
      btn('▶', function () { stepChannel(g, 1); }, null, 'g-next'), btn(T('Watch'), function () { playLive(g); }, 'primary', 'g-watch'));
    var days = h('div', { class: 'tabs' });
    for (var i = 0; i < 7; i++) (function (i) {
      var label = i === 0 ? T('Today') : i === 1 ? T('Tomorrow') : new Date((day.getTime() / 1000 + i * 86400) * 1000).toLocaleDateString(T.locale(), { weekday: 'short', day: 'numeric' });
      days.appendChild(btn(label, function () { S.guideDay = i; render(); }, S.guideDay === i ? 'on' : '', 'day-' + i));
    })(i);
    var list = h('div', { class: 'scroll', style: { top: '420px' } });
    var t = now();
    if (S.guideItems === null) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
    else if (!S.guideItems.length) list.appendChild(h('div', { class: 'sub', text: T('No guide for this day') }));
    else S.guideItems.forEach(function (p) { list.appendChild(programmeRow(p, g, false, t)); });
    return [head, days, list];
  }

  function programmeRow(p, g, showChannel, t) {
    var on = p.start <= t && p.end > t;
    var planned = Logic.plannedFor(S.upcoming, g ? g.ids : [p.channel_id], p);
    if (!planned && p.recording) planned = { state: p.recording.state === 'planned' ? 'scheduled' : p.recording.state };
    var reminded = hasReminder(p.id);
    return h('div', { class: 'prog f' + (on ? ' onair' : ''), 'data-id': 'p-' + p.id, 'data-autofocus': on || null, onclick: function () { programmeDialog(p, g); } },
      h('div', { class: 'time', style: showChannel ? { width: '300px' } : null, text: showChannel ? fmtDay(p.start) + ' ' + fmtTime(p.start) : fmtTime(p.start) }),
      h('div', { class: 'grow ellipsis', text: p.title + (showChannel && (g || p.channel) ? '  ·  ' + (g ? g.name : p.channel) : '') }),
      reminded ? badge('reminder', 'var(--warn)') : null,
      planned ? badge(planned.state === 'recording' ? T('● recording') : planned.state === 'processing' ? T('● saving') : planned.state === 'skipped' ? 'skipped' : T('● planned'), planned.state === 'skipped' ? 'var(--muted)' : 'var(--live)') : null);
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
      btn(T('★ Favourites'), function () { S.gridFilter = 'fav'; render(); }, S.gridFilter === 'fav' ? 'on' : '', 'gf-fav'),
      names.slice(0, 6).map(function (n) { return btn(n, function () { S.gridFilter = n; render(); }, S.gridFilter === n ? 'on' : '', 'gf-' + n); }));
    var width = (to - from) / 60 * GRID_PX_PER_MIN;
    var box = h('div', { 'data-scroll': true, style: { position: 'absolute', left: '36px', right: '44px', top: '408px', bottom: '0', overflow: 'hidden', padding: '12px 20px' } });
    var inner = h('div', { style: { position: 'relative', width: (260 + width) + 'px' } });
    var head = h('div', { style: { position: 'relative', height: '44px', marginLeft: '260px' } });
    for (var m = 0; m < 8 * 60; m += 30) head.appendChild(h('div', { class: 'sub', style: { position: 'absolute', left: (m * GRID_PX_PER_MIN) + 'px' }, text: fmtTime(from + m * 60) }));
    inner.appendChild(head);
    rows.forEach(function (g) {
      var row = h('div', { style: { position: 'relative', height: '96px', borderTop: '1px solid #252b2c' } },
        h('div', { class: 'row', style: { position: 'absolute', left: '0', width: '250px', top: '12px' } }, logo(g.logo), h('div', { class: 'ellipsis', style: { fontSize: '22px' } }, g.name, groupBadge(g))));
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

  function stepChannel(g, step) {
    var i = S.groups.indexOf(g); var n = S.groups[(i + step + S.groups.length) % S.groups.length];
    S.guideKey = n.key; render(); Nav.refresh(step < 0 ? 'g-prev' : 'g-next');
  }
  function programmeDialog(p, g) {
    var t = now(), actions = [];
    g = g || groupOf(p.channel_id);
    if (p.start <= t && p.end > t && g) actions.push(btn(T('Watch'), function () { closeDialog(); playLive(g); }, 'primary', null, true));
    if (p.end > t) actions.push(btn(T('● Record'), function () {
      closeDialog();
      guard('POST', '/recordings', { program_id: p.id, time_zone: Intl.DateTimeFormat().resolvedOptions().timeZone }).then(function (r) {
        if (r) { toast([T('Scheduled: ') + p.title, r.note].filter(Boolean).join(' · ')); loadUpcoming(); }
      });
    }, null, null, !(p.start <= t && p.end > t)));
    var rb = reminderButton({ program_id: p.id, title: p.title, start: p.start });
    if (rb) actions.push(rb);
    actions.push(btn(T('Close'), closeDialog));
    dialog(p.title, [h('div', { class: 'sub', text: (g ? g.name + ' · ' : p.channel ? p.channel + ' · ' : '') + fmtDay(p.start) + ' ' + fmtTime(p.start) + '–' + fmtTime(p.end) + ' · ' + fmtDur(p.end - p.start) }),
      p.description ? h('p', { text: p.description.slice(0, 600) }) : null], actions);
  }

  // --- reminders (on the server, per viewer: the same list on every device) ---------------------------
  function hasReminder(pid) { return S.reminders.some(function (r) { return r.program_id === pid; }); }
  function loadReminders() {
    if (!S.token) return Promise.resolve();
    return api('GET', '/reminders').then(function (r) {
      var before = JSON.stringify(S.reminders);
      S.reminders = (r && r.items) || [];
      if (JSON.stringify(S.reminders) !== before) changed(['guide', 'search', 'settings']);
      checkReminders();
    }, function () {});
  }
  /** Reminders the TV kept itself (before 1.15): moved to the server once. */
  function moveOldReminders() {
    var old = store.get('reminders', []);
    if (!old || !old.length) return;
    store.set('reminders', []);
    old.filter(function (r) { return r.id && r.start > now(); }).forEach(function (r) {
      api('POST', '/reminders', { program_id: r.id }).then(loadReminders, function () {});
    });
  }
  function toggleReminder(item) {
    var on = hasReminder(item.program_id);
    (on ? api('DELETE', '/reminders/' + item.program_id) : api('POST', '/reminders', { program_id: item.program_id })).then(function () {
      toast(on ? T('Reminder removed') : T('Berrie TV reminds you 2 minutes before ') + item.title + T(' starts'));
      return loadReminders();
    }, function (e) { toast(e.message); }).then(function () { if (!S.playing) render(); });
  }
  /** "Remind me" / "Remove reminder" for a programme that has not started yet. */
  function reminderButton(item) {
    if (!item.program_id || !(item.start > now() + 60)) return null;
    return btn(hasReminder(item.program_id) ? T('Remove reminder') : T('🔔 Remind me'), function () { closeDialog(); toggleReminder(item); });
  }
  var REMIND_BEFORE = 120;
  /** 2 minutes before a reminded programme starts: Watch / Close (over whatever is on screen). */
  function checkReminders() {
    var t = now();
    S.reminders.forEach(function (r) {
      if (r.start - t > REMIND_BEFORE || r.start < t - 600 || S.remShown.indexOf(r.program_id) >= 0) return;
      S.remShown.push(r.program_id);
      var g = groupOf(r.channel_id), mins = Math.max(0, Math.round((r.start - t) / 60));
      dialog((mins ? T('Starts in ') + mins + T(' min') : T('Starting now')) + ' — ' + r.title, h('div', { class: 'sub', text: r.channel + ' · ' + fmtTime(r.start) }),
        [g ? btn(T('Watch'), function () { closeDialog(); playLive(g, g.variants.filter(function (v) { return v.id === r.channel_id; })[0]); }, 'primary', null, true) : null,
         btn(T('Close'), closeDialog, null, null, !g)]);
    });
  }
  setInterval(checkReminders, 20000);

  // recordings
  function recordingsView() {
    var tabs = h('div', { class: 'tabs' },
      btn(T('Library'), function () { S.recTab = 'library'; render(); }, S.recTab === 'library' ? 'on' : '', 'tab-lib'),
      btn(T('Upcoming'), function () { S.recTab = 'upcoming'; render(); }, S.recTab === 'upcoming' ? 'on' : '', 'tab-up'));
    var list = h('div', { class: 'scroll', style: { top: '230px' } });
    if (S.recTab === 'library') {
      if (S.library === null) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
      else if (!S.library.length) list.appendChild(h('div', { class: 'sub', text: T('No recordings') }));
      else {
        var cards = h('div', { class: 'cards' });
        S.library.forEach(function (r) {
          var pos = resumeAt(r);
          cards.appendChild(h('div', { class: 'card f', 'data-id': 'r-' + r.id, onclick: function () { recordingDialog(r); } },
            h('div', { class: 't', text: r.title }),
            h('div', { class: 'sub', text: fmtDay(r.start) + ' ' + fmtTime(r.start) + ' · ' + fmtDur(r.duration_s) }),
            h('div', null, srcBadge(r.source), r.progress && r.progress.watched ? badge(T('✓ watched'), 'var(--ok)') : null,
              (r.markers || []).map(function (m) { return badge('▶ ' + m.label, 'var(--primary)'); })),
            pos ? h('div', { class: 'bar', style: { width: '100%' } }, h('i', { style: { width: Math.min(100, pos / Math.max(1, r.duration_s) * 100) + '%' } })) : null));
        });
        list.appendChild(cards);
      }
    } else {
      if (S.upcoming === null) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
      else if (!S.upcoming.length) list.appendChild(h('div', { class: 'sub', text: T('Nothing planned') }));
      else S.upcoming.forEach(function (u) {
        var color = u.state === 'recording' || u.state === 'conflict' ? 'var(--live)' : u.state === 'skipped' ? 'var(--muted)' : 'var(--info)';
        list.appendChild(h('div', { class: 'prog f', 'data-id': 'u-' + (u.id || u.title + u.start), onclick: function () { upcomingDialog(u); } },
          h('div', { class: 'time', style: { width: '260px' }, text: u.start ? fmtDay(u.start) + ' ' + fmtTime(u.start) : '' }),
          h('div', { class: 'grow ellipsis', text: u.title + (u.channel ? ' · ' + u.channel : '') }), srcBadge(u.source), badge(stateText(u), color)));
      });
    }
    return [h('div', { class: 'title', text: T('Recordings') }), tabs, list];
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
    return h('div', { class: 'poster-card f', 'data-id': 'f-' + f.id, onclick: function () { if (ready) openDetails({ film: f }); else toast(f.title + T(' is still being converted')); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: f.title }), poster ? posterImg(poster) : null,
        f.state === 'converting' ? h('div', { class: 'poster-badge', text: T('converting ') + Math.round(f.convert * 100) + '%' })
          : f.state === 'queued' ? h('div', { class: 'poster-badge', text: T('waiting to convert') })
          : f.progress && f.progress.watched ? h('div', { class: 'poster-badge ok', text: T('✓ watched') }) : null,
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
    return h('div', { class: 'card f', 'data-id': 'f-' + f.id, onclick: function () { if (ready) recordingDialog(f); else toast(f.title + T(' is still being converted')); } },
      h('div', { class: 't', text: f.title }),
      h('div', { class: 'sub', text: (f.start ? fmtDay(f.start) + ' · ' : '') + (f.duration_s ? fmtDur(f.duration_s) : '') }),
      h('div', null, f.progress && f.progress.watched ? badge(T('✓ watched'), 'var(--ok)') : null,
        f.state === 'converting' ? badge(T('converting ') + Math.round(f.convert * 100) + '%', 'var(--warn)') : f.state === 'queued' ? badge(T('waiting to convert'), 'var(--muted)') : null),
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
    if (!hits.length) { list.appendChild(h('div', { class: 'sub', text: words.length ? T('Nothing found for "') + q + '"' : T('Nothing here yet.') })); list._more = null; return; }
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
      return h('div', { class: tab !== 'archive' ? 'posters' : 'cards' }, e.films.map(tab === 'series' ? seriesCard : tab !== 'archive' ? filmCard : archiveCard));
    }, where);
  }
  /** Films: the home server's films, the provider's films (from the playlist, with genre buttons), the recordings archive. */
  function filmsView() {
    var all = S.films || [];
    var kinds = { films: all.filter(function (f) { return f.kind !== 'recordings' && f.kind !== 'provider'; }),
      provider: all.filter(function (f) { return f.kind === 'provider'; }),
      archive: all.filter(function (f) { return f.kind === 'recordings'; }) };
    var avail = [{ key: 'films', label: T('Films') }];
    if (kinds.provider.length) avail.push({ key: 'provider', label: T('Provider') });
    if (S.series && S.series.length) avail.push({ key: 'series', label: T('Series') });
    if (kinds.archive.length) avail.push({ key: 'archive', label: T('Recordings archive') });
    // without films at home (or away from home) the provider's films come first
    var wanted = S.filmTab || (kinds.films.length || !kinds.provider.length ? 'films' : 'provider');
    var tab = pickTab(avail, wanted);
    var tabs = avail.length > 1 ? h('div', { class: 'tabs', style: { display: 'inline-flex', marginRight: '24px' } },
      avail.map(function (t) { return btn(t.label, function () { S.filmTab = t.key; S.filmQ = ''; S.seriesShow = null; render(); }, tab === t.key ? 'on' : '', 'tab-' + t.key); })) : null;
    if (tab === 'series') {
      var show = S.seriesShow ? seriesById(S.seriesShow) : null;
      if (show) return showView(show);
      kinds.series = S.series;
    }
    var list = h('div', { class: 'scroll', style: { top: tab === 'provider' ? '330px' : '250px' } });
    var shown = kinds[tab], genres = null;
    if (tab === 'provider') {
      // genre buttons: All, then the genres in the playlist's order
      var names = [], count = {};
      shown.forEach(function (f) { if (!count[f.group]) { count[f.group] = 0; names.push(f.group); } count[f.group]++; });
      var gtabs = [{ key: '*', label: T('All (') + shown.length + ')' }].concat(names.map(function (g) { return { key: g, label: g + ' (' + count[g] + ')' }; }));
      var genre = pickTab(gtabs, S.filmGenre || '*');
      genres = groupTabs('fg-', gtabs, genre, function (k) { S.filmGenre = k; store.set('filmGenre', k); render(); });
      if (genre !== '*') shown = shown.filter(function (f) { return f.group === genre; });
    }
    var search = null;
    if (S.films === null || S.films === undefined) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
    else if (tab === 'films' && !shown.length && !S.filmsAvailable) list.appendChild(h('div', { class: 'sub', text: T('The home server cannot be reached (') + S.filmsReason + ').' }));
    else if (!shown.length) list.appendChild(h('div', { class: 'sub', text: T('No films yet. Add a folder on the website: Admin → Media.') }));
    else {
      search = h('input', { class: 'f film-search', type: 'search', value: S.filmQ || '', 'data-id': 'film-q',
        placeholder: T('🔍  Search ') + (tab === 'archive' ? 'recordings' : tab === 'series' ? 'series' : 'films') + ' (' + shown.length + ')' });
      // as you type: only the list changes (the page stays, so the TV keyboard stays open)
      search.addEventListener('input', function () { S.filmQ = search.value; fillFilms(list, shown, tab, S.filmQ, null); list.scrollTop = 0; });
      search.addEventListener('keydown', function (e) { if (e.keyCode === 13) { search.blur(); var first = list.querySelector('.f'); if (first) Nav.focus(first); } });
      fillFilms(list, shown, tab, S.filmQ || '', Nav.currentId());
    }
    return [h('div', { class: 'title', text: T('Films') }), h('div', { class: 'filmbar' }, tabs, search), genres, list];
  }
  // --- the locked section ------------------------------------------------------------------------
  // Its own menu item with a lock. The PIN is asked for once; the app then keeps
  // the key the server gives it (until the app is closed).

  var ADULT_KEY = 'X-Adult-Key';

  function adultApi(method, path, body) {
    var opts = { headers: {} };
    if (S.adult.key) opts.headers[ADULT_KEY] = S.adult.key;
    return api(method, path, body, opts);
  }

  function loadAdult() {
    if (!S.token) return Promise.resolve();
    var was = !!S.adult.available;
    return adultApi('GET', '/adult').then(function (r) {
      S.adult.available = !!r.available;
      S.adult.unlocked = !!r.unlocked;
      S.adult.categories = r.categories || [];
      // switched on or off on the website: the menu item comes or goes on every page
      if (was !== S.adult.available) changed(null); else changed(['adult']);
    }, function () { /* keep what we had (offline) */ });
  }

  /** A four-digit PIN pad in a dialog: [got](pin, reset) is called with the four digits. */
  // --- family profiles (app/family.py) ---------------------------------------------------------------------
  // Each person their own progress, favourites, follows and settings; a kids profile sees kids content only (the
  // server filters), leaves only with the parent PIN and can have a daily time limit (reported every minute).
  function isKid() { return !!(S.profile && S.profile.kind === 'kid'); }
  function profileName(id) {
    var p = (S.profiles || []).filter(function (x) { return x.id === id; })[0];
    return p ? p.name : (S.me && S.me.account && (S.me.account.name || S.me.account.email)) || T('Me');
  }
  /** Settings > Theme: ten cards; choosing one shows it at once and keeps it for this person on the server. */
  function themeDialog() {
    var cur = profileTheme();
    function choose(id) {
      var was = cur;
      applyTheme(id); closeDialog(); render();
      api('PUT', '/theme', { theme: id }).then(function () {
        var p = S.profile || (S.profiles || []).filter(function (x) { return x.id === 0; })[0];
        if (p) p.theme = id;
        if (S.profile) store.set('profile', S.profile);
        toast(T('Theme: ') + THEME_NAMES[id]);
      }, function () { applyTheme(was); render(); toast(T('The theme could not be saved')); });
    }
    dialog(T('Choose a theme'), h('div', { class: 'themes' }, THEMES.map(function (id) {
      return h('div', { class: 'theme-card f' + (id === cur ? ' on' : ''), 'data-id': 'theme-' + id, 'data-autofocus': id === cur || null,
        onclick: function () { choose(id); } },
        h('img', { src: 'img/themes/' + id + '-card.jpg', alt: '' }),
        id === cur ? h('div', { class: 'tc-tick', text: '✓' }) : null,
        h('div', { class: 'tc-name', text: THEME_NAMES[id] }));
    })), [btn(T('Close'), closeDialog, null, 'theme-close')]);
    var all = document.querySelectorAll('#overlay .dialog');
    if (all.length) all[all.length - 1].className += ' dialog-themes';
  }

  function loadProfiles(atStart) {
    return api('GET', '/profiles').then(function (r) {
      S.profiles = r.items || []; S.pinSet = !!r.pin_set;
      if (S.profile) {
        var mine = S.profiles.filter(function (x) { return x.id === S.profile.id; })[0];
        if (!mine) { applyProfile(null); return; }                 // deleted elsewhere: the main profile
        S.profile = PROFILE = mine; store.set('profile', mine);
      }
      startUsage();
      applyTheme(profileTheme());
      if (applyLang()) render();
      changed(null);
      if (atStart && S.profiles.length > 1 && !isKid()) profilePicker();
    }, function () { S.profiles = S.profiles || []; });
  }
  /** "Who's watching?": leaving a kids profile needs the parent PIN. */
  function profilePicker() {
    var cur = S.profile ? S.profile.id : 0;
    function pick(p) {
      if (p.id === cur) { closeDialog(); return; }
      if (isKid() && S.pinSet) {
        closeDialog();
        withPin(T('Leave ') + S.profile.name + T('’s profile'), T('The parent PIN.'), function () { applyProfile(p); });
        return;
      }
      closeDialog(); applyProfile(p);
    }
    dialog(T('Who’s watching?'), h('div', { class: 'profiles' }, (S.profiles || []).map(function (p) {
      return h('div', { class: 'profile f' + (p.id === cur ? ' on' : ''), 'data-id': 'prof-' + p.id, 'data-autofocus': p.id === cur || null,
        onclick: function () { pick(p); } },
        h('div', { class: 'profile-face' + (p.kind === 'kid' ? ' kid' : ''), text: p.kind === 'kid' ? '🧸' : (p.name || '?').charAt(0).toUpperCase() }),
        h('div', { class: 'profile-name ellipsis', text: p.name }));
    })), [btn(T('Choose a theme…'), function () { closeDialog(); themeDialog(); }, null, 'prof-theme')]);   // also for a kid (no Settings)
  }
  /** Another profile on this TV: its own settings and lists (the server answers for it from now on). */
  function applyProfile(p) {
    if (S.playing) stopVideo();
    if (S.radio) stopRadio();
    PROFILE = p && p.id ? p : null; S.profile = PROFILE;
    try { localStorage.setItem('tvproxy.profile', JSON.stringify(PROFILE)); } catch (e) { /* full */ }
    S.watch = store.get('watch', {}); S.watchHours = null; S.hidden = store.get('hiddenGroups', []); S.startLast = store.get('startLast', false);
    S.filmGenre = store.get('filmGenre', '*'); S.liveTab = store.get('liveTab', ''); S.radioTab = store.get('radioTab', '');
    copies = {}; S.channels = []; S.groups = []; S.nowNext = {}; S.films = null; S.series = null; S.library = null;
    S.askLog = store.get('askLog', []); S.askChosen = false; S.picks = null;
    S.sport = { date: null, sub: null }; S.showScores = store.get('showScores', false); S.rated = null;
    S.goalAlerts = store.get('goalAlerts', 'off'); S.sportPrefs = null; S.review = null; goalReset(); loadSportPrefs();
    S.today = null; S.cont = null; S.seriesShow = null; S.details = null; S.timeLeft = null; S.timeWarned = false;
    hideAdult();
    applyLang();
    applyTheme(profileTheme());
    loadCopies().then(function () { changed(null); });
    loadAll(); startUsage(); openToday();
    toast(PROFILE ? T('Watching as ') + PROFILE.name : T('Watching as ') + profileName(0));
  }
  /** Ask the parent PIN (when one is set) and check it on the server before going on. */
  function withPin(title, text, then) {
    if (!S.pinSet) { then(''); return; }
    pinDialog(title, text, function (pin, reset) {
      api('POST', '/profiles/pin-check', { pin: pin }).then(function () { closeDialog(); then(pin); },
        function (e) { toast(e.message); reset(); });
    });
  }
  function profilesRow(row) {
    if (isKid()) return null;
    var list = (S.profiles || []).filter(function (p) { return p.id; }), all = S.profiles || [];
    var sub = (list.length ? list.map(function (p) { return p.name + (p.kind === 'kid' ? T(' (kids, ') + p.max_age + '+' + (p.minutes_per_day ? ', ' + p.minutes_per_day + T(' min a day') : '') + ')' : ''); }).join(' · ') : T('Only you')) +
      (S.pinSet ? T(' · parent PIN set') : T(' · no parent PIN yet'));
    return row(T('Profiles'), T('Each person their own favourites, continue watching and subtitles. A kids profile shows only kids channels and films for its age. ') + sub,
      all.map(function (p) { return btn('✎ ' + p.name, function () { profileDialog(p); }, null, 'pf-edit-' + p.id); }).concat([
        btn(T('+ Kids profile'), function () { profileDialog(null, 'kid'); }, null, 'pf-add-kid'),
        btn(T('+ Person'), function () { profileDialog(null, 'adult'); }, null, 'pf-add'),
        btn(S.pinSet ? T('Change parent PIN') : T('Set parent PIN'), parentPin, null, 'pf-pin')]));
  }
  function chips(prefix, values, label, cur, set) {
    var box = h('div', { class: 'tabs' });
    values.forEach(function (v) {
      box.appendChild(btn(label(v), function () {
        set(v);
        var all = box.querySelectorAll('.btn');
        for (var i = 0; i < all.length; i++) all[i].classList.toggle('on', all[i].getAttribute('data-id') === prefix + v);
      }, v === cur ? 'on' : null, prefix + v));
    });
    return box;
  }
  function profileDialog(p, kind) {
    kind = p ? p.kind : kind;
    var age = p && p.max_age ? p.max_age : 6, minutes = p ? p.minutes_per_day : 0, lang = (p && p.lang) || T.lang();
    var main = !!p && p.id === 0;            // the account itself: a name and a language, nothing to delete
    var name = h('input', { class: 'f', type: 'text', value: p ? p.name : '', 'data-id': 'pf-name', 'data-autofocus': true, placeholder: T('Name') });
    var body = [h('p', { class: 'sub', text: kind === 'kid' ? T('Kids channels, and films and series rated for this age or younger (ratings from TMDB).') : T('A person with their own lists.') }), name,
      h('div', { class: 'sub', text: T('Language') }),
      chips('pf-lang-', T.LANGS.map(function (l) { return l[0]; }), function (v) { return T.LANGS.filter(function (l) { return l[0] === v; })[0][1]; }, lang, function (v) { lang = v; })];
    if (kind === 'kid') {
      body.push(h('div', { class: 'sub', text: T('Age') }), chips('pf-age-', [3, 6, 9, 12, 14, 16], function (v) { return v + '+'; }, age, function (v) { age = v; }));
      body.push(h('div', { class: 'sub', text: T('TV a day') }), chips('pf-min-', [0, 30, 60, 90, 120, 180], function (v) { return v ? v + T(' min') : T('No limit'); }, minutes, function (v) { minutes = v; }));
    }
    function save() {
      var data = main ? { name: name.value.trim(), lang: lang } : { name: name.value.trim(), kind: kind, max_age: age, minutes_per_day: minutes, lang: lang };
      if (!data.name) { toast(T('A name is needed')); return; }
      closeDialog();
      withPin(T('Parent PIN'), T('Changes to the profiles need the parent PIN.'), function (pin) {
        data.pin = pin;
        api(p ? 'PUT' : 'POST', '/profiles' + (p ? '/' + p.id : ''), data).then(function () {
          toast((p ? T('Saved ') : T('Added ')) + data.name + (kind === 'kid' && !S.pinSet ? T(': set a parent PIN, so the kids profile can only be left with it') : ''));
          loadProfiles(false);
        }, function (e) { toast(e.message); });
      });
    }
    function remove() {
      closeDialog();
      withPin(T('Delete ') + p.name, T('The parent PIN.'), function (pin) {
        api('DELETE', '/profiles/' + p.id + '?pin=' + encodeURIComponent(pin)).then(function () { toast(T('Deleted ') + p.name); loadProfiles(false); },
          function (e) { toast(e.message); });
      });
    }
    dialog(p ? p.name : kind === 'kid' ? T('New kids profile') : T('New person'), h('div', { class: 'pf-form' }, body),
      [btn(T('Save'), save, 'primary', 'pf-save'), p && !main ? btn(T('Delete'), remove, 'danger', 'pf-delete') : null, btn(T('Cancel'), closeDialog, null, 'pf-cancel')]);
  }
  function parentPin() {
    function ask(old) {
      pinDialog(T('Parent PIN'), T('The new PIN (4 digits).'), function (pin1) {
        closeDialog();
        pinDialog(T('Parent PIN'), T('The new PIN once more.'), function (pin2, reset) {
          if (pin1 !== pin2) { toast(T('Not the same PIN')); reset(); return; }
          api('PUT', '/profiles/pin', { pin: pin1, old: old }).then(function () { closeDialog(); S.pinSet = true; toast(T('Parent PIN set')); render(); },
            function (e) { closeDialog(); toast(e.message); });
        });
      });
    }
    if (!S.pinSet) { ask(''); return; }
    pinDialog(T('Parent PIN'), T('The current PIN.'), function (old) { closeDialog(); ask(old); });
  }
  // the kids profile's daily time: a report each minute something plays; at 0 playing stops (more time: parent PIN)
  var usageTimer = null;
  function startUsage() {
    clearInterval(usageTimer); usageTimer = null;
    if (!isKid() || !S.profile.minutes_per_day) { S.timeLeft = null; return; }
    usageTimer = setInterval(function () { reportUsage(); }, 60000);
    reportUsage(0);
  }
  function watchingNow() { return !!((S.playing && !document.getElementById('video').paused) || (S.radio && !radioAudio.paused)); }
  function reportUsage(secs) {
    var p = S.profile; if (!p) return;
    var sec = secs === undefined ? (watchingNow() ? 60 : 0) : secs;
    api('POST', '/profiles/usage', { seconds: sec }).then(function (r) {
      if (S.profile !== p || !r) return;
      S.timeLeft = r.left_s;
      if (r.left_s !== null && r.left_s <= 0) { if (watchingNow()) timeUp(); }
      else if (r.left_s !== null && r.left_s <= 300 && !S.timeWarned && watchingNow()) { S.timeWarned = true; toast('5 more minutes of TV today'); }
    }, function () {});
  }
  function timeUp() {
    if (S.playing) stopVideo();
    if (S.radio) stopRadio();
    dialog(T('Time’s up for today'), h('p', { text: S.profile.name + T(' has had ') + S.profile.minutes_per_day + T(' minutes of TV today. Tomorrow there is more.') }),
      [btn(T('OK'), closeDialog, 'primary', 'tu-ok', true), btn(T('More time (parent)'), moreTime, null, 'tu-more')]);
  }
  function moreTime() {
    closeDialog();
    pinDialog(T('More time'), T('The parent PIN gives 30 more minutes today.'), function (pin, reset) {
      api('POST', '/profiles/' + S.profile.id + '/extra', { pin: pin, minutes: 30 }).then(function (r) {
        closeDialog(); S.timeLeft = r.left_s; S.timeWarned = false; toast('30 more minutes today');
      }, function (e) { toast(e.message); reset(); });
    });
  }
  function blockedByTime() { if (isKid() && S.timeLeft !== null && S.timeLeft <= 0) { timeUp(); return true; } return false; }

  function pinDialog(title, text, got) {
    var pin = '';
    var dots = h('div', { class: 'pin-dots' });
    function draw() { dots.textContent = pin.length ? new Array(pin.length + 1).join('●') : ''; }
    function press(d) {
      if (pin.length >= 4) return;
      pin += d; draw();
      if (pin.length === 4) got(pin, function () { pin = ''; draw(); });
    }
    S.pinOpen = press;
    var pad = h('div', { class: 'keypad' });
    ['1', '2', '3', '4', '5', '6', '7', '8', '9'].forEach(function (d) {
      pad.appendChild(btn(d, function () { press(d); }, null, 'pin-' + d));
    });
    pad.appendChild(btn('⌫', function () { pin = pin.slice(0, -1); draw(); }, null, 'pin-del'));
    pad.appendChild(btn('0', function () { press('0'); }, null, 'pin-0'));
    dialog(title, h('div', null, h('p', { class: 'sub', text: text }), dots, pad),
      [btn(T('Cancel'), function () { S.pinOpen = null; closeDialog(); }, null, null, true)]);
  }
  /** Change the PIN: the current one, then the new one twice. */
  function hideAdult() {
    S.adult.shown = false;
    S.adult.key = null; S.adult.unlocked = false; S.adult.items = null; S.adult.categories = [];   // locked again
  }

  function adultChangePin() {
    pinDialog(T('Change PIN'), T('The current PIN.'), function (old) {
      closeDialog();
      pinDialog(T('Change PIN'), T('The new PIN.'), function (pin1) {
        closeDialog();
        pinDialog(T('Change PIN'), T('The new PIN once more.'), function (pin2, reset) {
          if (pin2 !== pin1) { reset(); toast(T('The two PINs are not the same')); return; }
          adultApi('POST', '/adult/pin', { old: old, 'new': pin1 }).then(function () {
            closeDialog(); toast(T('The PIN is changed'));
          }, function (e) { closeDialog(); toast(e.message || T('The PIN was not changed')); });
        });
      });
    });
  }

  /** The PIN: four digits on the screen (the remote's number keys work too). */
  function adultUnlock(done) {
    var pin = '';
    var dots = h('div', { class: 'pin-dots' });
    function draw() { dots.textContent = pin.length ? new Array(pin.length + 1).join('●') : ''; }
    function press(d) {
      if (pin.length >= 4) return;
      pin += d; draw();
      if (pin.length === 4) send();
    }
    function send() {
      adultApi('POST', '/adult/unlock', { pin: pin }).then(function (r) {
        S.adult.key = r.key; S.adult.unlocked = true;
        closeDialog();
        loadAdult().then(done);          // the categories come with the key
      }, function (e) {
        pin = ''; draw(); toast(e.message || T('That PIN is not right'));
      });
    }
    S.pinOpen = press;
    var pad = h('div', { class: 'keypad' });
    ['1', '2', '3', '4', '5', '6', '7', '8', '9'].forEach(function (d) {
      pad.appendChild(btn(d, function () { press(d); }, null, 'pin-' + d));
    });
    pad.appendChild(btn('⌫', function () { pin = pin.slice(0, -1); draw(); }, null, 'pin-del'));
    pad.appendChild(btn('0', function () { press('0'); }, null, 'pin-0'));
    dialog(T('Locked'), h('div', null, h('p', { class: 'sub', text: T('The PIN opens this section.') }), dots, pad),
      [btn(T('Cancel'), function () { S.pinOpen = null; closeDialog(); }, null, null, true)]);
  }

  function adultItem(item) {
    return h('div', { class: 'poster-card f', 'data-id': 'a-' + item.id, onclick: function () { playAdult(item); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: item.title }),
        item.poster ? posterImg(item.poster) : null),
      h('div', { class: 'poster-title ellipsis', text: item.title }),
      h('div', { class: 'sub', text: item.duration_s ? fmtDur(item.duration_s) : '' }));
  }

  function adultFill(list, items) {
    list.innerHTML = '';
    if (!items || !items.length) {
      list.appendChild(h('div', { class: 'sub', text: T('Nothing here yet. Press Refresh.') }));
      return;
    }
    var entries = [];
    for (var i = 0; i < items.length; i += 12) entries.push({ films: items.slice(i, i + 12), id: 'a-' + items[i].id });
    lazyFill(list, entries, function (e) { return h('div', { class: 'posters' }, e.films.map(adultItem)); }, Nav.currentId());
  }

  function adultLoad(category, list) {
    if (!category) return;
    adultApi('GET', '/adult/items?category=' + encodeURIComponent(category)).then(function (r) {
      S.adult.items = r.items || [];
      S.adult.total = r.total || 0;
      if (list) adultFill(list, S.adult.items); else render();
    }, function (e) { toast(e.message); });
  }

  function adultSearch(q, list) {
    S.adult.q = q;
    if (q.length < 2) { if (list) adultFill(list, S.adult.items || []); return; }
    adultApi('GET', '/adult/search?q=' + encodeURIComponent(q)).then(function (r) {
      S.adult.items = r.items || [];
      if (list) adultFill(list, S.adult.items);
    }, function (e) { toast(e.message); });
  }

  function adultRefresh(category, list) {
    toast(T('Fetching the videos again…'));
    adultApi('POST', '/adult/refresh', { category: category || '' }).then(function (r) {
      toast((r.videos || 0) + T(' videos fetched.'));
      adultLoad(category, list);
    }, function (e) { toast(e.message); });
  }

  function playAdult(item) {
    saveProgress(false);
    S.playing = { mode: 'adult', item: item, title: item.title, started: false, since: Date.now(), lastData: Date.now() };
    mediaLink('/adult/stream/' + item.id).then(function (url) { playUrl(url, 0); },
      function (e) { stopVideo(); toast(e.message); });
  }

  function adultView() {
    if (!S.adult.available) {
      return [h('div', { class: 'title', text: T('Adult') }),
        h('div', { class: 'sub', text: T('This section is not switched on for this TV.') })];
    }
    if (!S.adult.unlocked) {
      return [h('div', { class: 'title', text: T('🔒 Adult') }),
        h('div', { class: 'card adult-lock' }, h('div', { class: 't', text: T('Locked') }),
          h('div', { class: 'sub', text: T('The PIN opens this section. It is asked for every time the app starts.') }),
          btn(T('Enter the PIN'), function () { adultUnlock(function () { render(); }); }, 'primary', 'adult-unlock', true))];
    }
    var cats = S.adult.categories || [];
    var cat = pickTab(cats.map(function (c) { return { key: c.id }; }), S.adult.category);
    if (cat && cat !== S.adult.category) { S.adult.category = cat; adultLoad(cat); }
    var tabs = cats.length ? groupTabs('ac-', cats.map(function (c) {
      return { key: c.id, label: c.name + ' (' + c.count + ')' }; }), cat,
      function (k) { S.adult.category = k; S.adult.q = ''; S.adult.items = null; render(); adultLoad(k); }) : null;
    var list = h('div', { class: 'scroll', style: { top: '330px' } });
    var search = h('input', { class: 'f film-search', type: 'search', value: S.adult.q || '',
      'data-id': 'adult-q', placeholder: T('🔍  Search the videos') });
    search.addEventListener('input', function () { adultSearch(search.value, list); });
    search.addEventListener('keydown', function (e) {
      if (e.keyCode === 13) { search.blur(); var first = list.querySelector('.f'); if (first) Nav.focus(first); }
    });
    var bar = h('div', { class: 'filmbar' }, search, btn(T('Refresh'), function () { adultRefresh(S.adult.category, list); }, null, 'adult-refresh'),
      btn(T('Change PIN'), adultChangePin, null, 'adult-pin'));
    if (!S.adult.items) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
    else adultFill(list, S.adult.items);
    return [h('div', { class: 'title', text: T('🔒 Adult') }), bar, tabs, list];
  }

  // --- Today ---------------------------------------------------------------------------------------------
  // The first page: the weather, a tip, continue watching, today's matches, what is on, the films
  // tonight, the best film of the day, new recordings and the radio. /today when the page opens and
  // every 5 minutes while it is open; /continue every time it opens. Redrawn only when something
  // changed (the focus and the scroll position stay).

  var TODAY_EVERY = 5 * 60000;
  function tz() { return Intl.DateTimeFormat().resolvedOptions().timeZone; }
  function todayKey() {
    var c = {}, t = S.today || {};
    for (var k in t) if (k !== 'generated_at') c[k] = t[k];
    return JSON.stringify(c) + '|' + JSON.stringify(S.cont);
  }
  /** The day of the Today page (the copy on the TV is per day). */
  function todayDay() {
    var d = new Date();
    return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate());
  }
  function loadToday(contToo) {
    if (!S.token) return Promise.resolve();
    var before = S.today ? todayKey() : null;
    S.todayAt = Date.now();
    // the copy of today on the TV: the page is there at once, the new one comes after
    var cached = store.get('today.' + todayDay(), null);
    if (cached && (!S.today || !S.today.matches || !S.today.matches.length) && cached.matches) {
      S.today = cached; render();
    }
    return Promise.all([
      api('GET', '/today').then(function (r) { S.today = r || {}; noticeNewEpisodes(); store.set('today.' + todayDay(), S.today); }, function (e) {
        if (e.status === 401 && S.token) { signedOut(T('Signed out: ') + e.message); return; }
        if (!S.today) S.today = {};
      }),
      contToo === false ? null : api('GET', '/continue').then(function (r) { S.cont = (r && r.items) || []; }, function () { if (!S.cont) S.cont = []; }),
    ]).then(function () { if (todayKey() !== before) changed(['today']); });
  }
  function openToday() {
    S.view = 'today'; render(); Nav.refresh('menu-today');
    loadToday();
  }
  setInterval(function () {
    if (S.token && S.view === 'today' && !S.playing && Date.now() - (S.todayAt || 0) >= TODAY_EVERY - 1000) loadToday(false);
  }, 30000);

  // weather pictures for the WMO codes (drawn here: the TV has no colour emoji)
  var WX_CLOUD = '<path d="M18 40h28a9 9 0 0 0 0-18 13 13 0 0 0-25-3A10.5 10.5 0 0 0 18 40z" fill="#cfd8e3"/>';
  var WX = {
    sun: '<circle cx="32" cy="32" r="12" fill="#ffd54f"/><path d="M32 6v8M32 50v8M6 32h8M50 32h8M13.6 13.6l5.6 5.6M44.8 44.8l5.6 5.6M13.6 50.4l5.6-5.6M44.8 19.2l5.6-5.6" stroke="#ffd54f" stroke-width="4" stroke-linecap="round"/>',
    partly: '<circle cx="24" cy="22" r="10" fill="#ffd54f"/><path d="M24 4v5M6 22h5M11.3 9.3l3.5 3.5M36.7 9.3l-3.5 3.5" stroke="#ffd54f" stroke-width="3.5" stroke-linecap="round"/>' +
      '<path d="M22 50h26a9 9 0 0 0 0-18 13 13 0 0 0-25-3A10.5 10.5 0 0 0 22 50z" fill="#cfd8e3"/>',
    cloud: '<path d="M16 48h32a11 11 0 0 0 0-22 15 15 0 0 0-29-4A12.5 12.5 0 0 0 16 48z" fill="#cfd8e3"/>',
    fog: '<path d="M10 22h44M6 32h52M12 42h40M18 52h28" stroke="#cfd8e3" stroke-width="5" stroke-linecap="round"/>',
    rain: WX_CLOUD + '<path d="M23 46l-3 9M33 46l-3 9M43 46l-3 9" stroke="#7fd3ff" stroke-width="4" stroke-linecap="round"/>',
    snow: WX_CLOUD + '<circle cx="22" cy="50" r="3" fill="#fff"/><circle cx="32" cy="56" r="3" fill="#fff"/><circle cx="42" cy="50" r="3" fill="#fff"/>',
    thunder: WX_CLOUD + '<path d="M33 40l-9 13h7l-4 10 12-15h-7l4-8z" fill="#ffd54f"/>',
  };
  function wxIcon(code, size) {
    var span = h('span', { class: 'wx-icon', 'data-kind': Logic.weatherKind(code), style: { width: size + 'px', height: size + 'px' } });
    span.innerHTML = '<svg viewBox="0 0 64 64" width="' + size + '" height="' + size + '">' + WX[Logic.weatherKind(code)] + '</svg>';
    return span;
  }
  function weatherCard(w) {
    if (!w) return null;
    var hours = (w.hours || []).filter(function (x) { return x.t >= now() - 1800; }).slice(0, 5);
    return h('div', { class: 'weather' }, wxIcon(w.code, 84),
      h('div', { class: 'wx-temp', text: Math.round(w.temp_c) + '°' }),
      h('div', null, h('div', { class: 'wx-place', text: w.place + (w.text ? ' · ' + w.text : '') }),
        h('div', { class: 'sub', text: '↓ ' + Math.round(w.min_c) + '°  ↑ ' + Math.round(w.max_c) + '°' +
          (w.rain_mm ? ' · ' + w.rain_mm + ' mm' : '') + (w.wind_kmh ? ' · ' + Math.round(w.wind_kmh) + ' km/h' : '') })),
      hours.length ? h('div', { class: 'wx-hours' }, hours.map(function (x) {
        return h('div', { class: 'wx-hour' }, h('div', { class: 'sub', text: fmtTime(x.t) }), wxIcon(x.code, 40), h('div', { text: Math.round(x.temp_c) + '°' }));
      })) : null);
  }
  function todayDate(TD) {
    var d = TD.date ? new Date(TD.date + 'T12:00:00') : new Date();
    if (isNaN(d.getTime())) d = new Date();
    return d.toLocaleDateString(T.locale(), { weekday: 'long', day: 'numeric', month: 'long' });
  }

  /** A row of cards that scrolls sideways with the focus. */
  function todayRow(list, key, title, items, card) {
    if (!items || !items.length) return;
    list.appendChild(h('div', { class: 'section', text: title }));
    list.appendChild(h('div', { class: 'trow', 'data-scroll': true, 'data-row': key }, items.map(card)));
  }
  /** The competitions the person wants to see: the chips above the matches. */
  function leagueRow() {
    var L = (S.today && S.today.leagues) || {};
    var all = L.all || [];
    if (!all.length) return null;
    var sel = L.selected || [];
    return h('div', {}, h('div', { class: 'section', text: T('Competitions') }),
      h('div', { class: 'tabs', 'data-scroll': true, style: { overflow: 'hidden', whiteSpace: 'nowrap' } },
        all.map(function (c) {
          var on = sel.indexOf(c.id) >= 0;
          return btn(c.name, function () { pickLeague(c.id, on); }, on ? 'on' : '', 'lg-' + c.id);
        })));
  }
  function pickLeague(id, on) {
    var L = (S.today && S.today.leagues) || {};
    var sel = (L.selected || []).slice();
    if (on) { var i = sel.indexOf(id); if (i >= 0) sel.splice(i, 1); }
    else if (sel.indexOf(id) < 0) sel.push(id);
    if (!sel.length) { toast(T('Keep at least one competition')); return; }
    guard('PUT', '/leagues', { leagues: sel }).then(function (r) {
      if (!r) return;
      S.today.leagues = r;
      loadToday(); render();
    });
  }
  function recMark(item) { return item.recording ? h('span', { class: 'rec-mark', text: item.recording.state === 'recording' ? T('⏺ recording') : item.recording.state === 'processing' ? T('⏺ saving') : item.recording.state === 'completed' ? T('⏺ recorded') : T('⏺ planned') }) : null; }
  function isOn(p) { var t = now(); return p.start <= t && p.end > t; }

  /** Record a programme of the Today page (POST /recordings {program_id}), the marker updates. */
  function recordItem(item) {
    guard('POST', '/recordings', { program_id: item.program_id, time_zone: tz() }).then(function (r) {
      if (!r) return;
      item.recording = { id: r.recording ? r.recording.id : null, state: 'planned' };
      toast([T('Scheduled: ') + item.title, r.note].filter(Boolean).join(' · '));
      loadUpcoming(); changed(['today']);
    });
  }
  function cancelItem(item) {
    var id = item.recording && item.recording.id; if (!id) return;
    api('POST', '/recordings/' + id + '/cancel').then(function () {
      item.recording = null; toast('“' + item.title + T('” will not be recorded')); loadUpcoming(); changed(['today']);
    }, function (e) { toast(e.message); });
  }
  function recordButtons(item, auto) {
    if (!item.program_id || item.end <= now()) return [];
    if (item.recording && item.recording.id && item.recording.state !== 'completed') {
      return [btn(item.recording.state === 'recording' ? T('Stop recording') : T('Cancel recording'), function () { closeDialog(); cancelItem(item); }, 'danger', null, auto)];
    }
    if (item.recording) return [];
    return [btn(T('● Record'), function () { closeDialog(); recordItem(item); }, null, null, auto)];
  }
  /** Watch the best of the channels a programme is on that is in the viewer's list. */
  function watchChannel(ids) {
    for (var i = 0; i < ids.length; i++) {
      var g = groupOf(ids[i]);
      if (g) { playLive(g, g.variants.filter(function (v) { return v.id === ids[i]; })[0]); return; }
    }
    toast(T('This channel is not in your channel list'));
  }
  function matchIds(m) { return (m.channels || []).map(function (c) { return c.channel_id; }); }

  /** A match channel's name; a partner server's channel with its name: "TR: beIN Sports 1 (Turkey)". */
  function chName(c) { return c.source === 'partner' ? c.name + ' (' + srcLabel('partner', c.source_name) + ')' : c.name; }
  function matchChannels(m) {
    var cs = m.channels || [];
    if (!cs.length) return '';
    return cs.length > 1 ? chName(cs[0]) + ' +' + (cs.length - 1) : chName(cs[0]);
  }
  function matchChannelsWithTime(m) {
    return (m.channels || []).map(function (c) { return c.start ? chName(c) + ' ' + fmtTime(c.start) : chName(c); }).join(', ');
  }
  function matchCard(m, i) {
    return h('div', { class: 'tcard match f' + (m.live ? ' live' : ''), 'data-id': 'm-' + (m.program_id || i), onclick: function () { matchOk(m); } },
      h('div', { class: 'row' }, h('div', { class: 'm-time', text: fmtTime(m.start) }),
        m.live ? h('span', { class: 'live-dot', text: T('● LIVE') }) : null, h('div', { class: 'grow' }), recMark(m)),
      h('div', { class: 'm-comp ellipsis', text: m.competition || '' }),
      h('div', { class: 'm-title', text: m.home && m.away ? m.home + ' – ' + m.away : m.title }),
      h('div', { class: 'sub ellipsis', text: matchChannels(m) }));
  }
  function matchOk(m) {
    if (m.live) { watchChannel(matchIds(m)); return; }
    var actions = [btn(T('Watch'), function () { closeDialog(); watchChannel(matchIds(m)); }, 'primary')];
    actions = actions.concat(recordButtons(m, true));
    var mr = reminderButton(m); if (mr) actions.push(mr);
    actions.push(btn(T('Close'), closeDialog, null, null, actions.length === 1));
    dialog(m.title, [h('div', { class: 'sub', text: [m.competition, fmtDay(m.start) + ' ' + fmtTime(m.start) + '–' + fmtTime(m.end),
      matchChannelsWithTime(m)].filter(Boolean).join(' · ') }),
      m.recording ? h('p', { class: 'sub', text: recMark(m).textContent }) : null], actions);
  }

  function liveCard(g) {
    var nn = nowFor(g);
    return h('div', { class: 'tcard live-card f', 'data-id': 'tl-' + g.key, onclick: function () { playLive(g); } },
      h('div', { class: 'row' }, logo(g.logo), h('div', { class: 'grow ellipsis', style: { fontSize: '26px', fontWeight: 600 }, text: g.name }), groupBadge(g)),
      nn && nn.now ? [h('div', { class: 'ellipsis', style: { marginTop: '14px' }, text: nn.now.title }),
        h('div', { class: 'sub', text: T('until ') + fmtTime(nn.now.end) }),
        h('div', { class: 'bar', style: { width: '100%' } }, h('i', { style: { width: (progressOf(nn) * 100) + '%' } }))]
        : h('div', { class: 'sub', style: { marginTop: '14px' }, text: T('No guide') }));
  }

  function filmTonightCard(f, i) {
    return h('div', { class: 'poster-card f', 'data-id': 'ft-' + (f.program_id || i), onclick: function () { filmTonightOk(f); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: f.title }), f.poster ? posterImg(f.poster) : null,
        f.recording ? h('div', { class: 'poster-badge rec', text: '⏺' }) : isOn(f) ? h('div', { class: 'poster-badge live', text: T('● now') }) : null),
      h('div', { class: 'poster-title ellipsis', text: f.title }),
      h('div', { class: 'sub ellipsis', text: fmtTime(f.start) + ' · ' + String(f.channel || '').replace(/^[A-Z]{2}:\s*/, '') }),
      h('div', { class: 'sub', text: [f.year, f.rating ? '★ ' + f.rating : ''].filter(Boolean).join(' · ') }));
  }
  /** "Because you recorded X" / "You recorded it before". */
  function tipWhy(f) { return f.reason === 'again' ? T('You recorded it before') : T('Because you recorded ') + f.because; }
  function recTipCard(f, i) {
    return h('div', { class: 'poster-card f', 'data-id': 'rt-' + (f.program_id || i), onclick: function () { filmTonightOk(f, tipWhy(f)); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: f.title }), f.poster ? posterImg(f.poster) : null,
        f.recording ? h('div', { class: 'poster-badge rec', text: '⏺' }) : isOn(f) ? h('div', { class: 'poster-badge live', text: T('● now') }) : null),
      h('div', { class: 'poster-title ellipsis', text: f.title }),
      h('div', { class: 'sub ellipsis', text: fmtDay(f.start) + ' ' + fmtTime(f.start) + ' · ' + String(f.channel || '').replace(/^[A-Z]{2}:\s*/, '') }),
      h('div', { class: 'sub ellipsis', text: tipWhy(f) }));
  }
  function filmTonightOk(f, why) {
    var actions = [];
    if (isOn(f)) actions.push(btn(T('Watch'), function () { closeDialog(); watchChannel([f.channel_id]); }, 'primary', null, true));
    actions = actions.concat(recordButtons(f, !actions.length));
    var fr = reminderButton(f); if (fr) actions.push(fr);
    actions.push(btn(T('Close'), closeDialog, null, null, !actions.length));
    dialog(f.title + (f.year ? ' (' + f.year + ')' : ''), [f.poster ? h('img', { class: 'dialog-poster', src: f.poster, alt: '' }) : null,
      h('div', { class: 'sub', text: [f.channel, fmtTime(f.start) + '–' + fmtTime(f.end), f.genre, f.rating ? '★ ' + f.rating : ''].filter(Boolean).join(' · ') }),
      why ? h('p', { class: 'sub', text: why }) : null,
      f.recording ? h('p', { class: 'sub', text: recMark(f).textContent }) : null,
      f.overview ? h('p', { class: 'overview', text: f.overview }) : null], actions);
  }

  /** A provider film by its id ("p555"): the one in the films list (with its progress), else made from what is known. */
  function providerFilm(x) {
    var f = (S.films || []).filter(function (y) { return y.id === x.id; })[0];
    if (f) return f;
    return { id: x.id, film: true, kind: 'provider', vod: x.vod, title: x.title, year: x.year || '', container: '', duration_s: x.duration_s || 0,
      progress: null, markers: [], sources: [], poster: x.poster || '', overview: x.overview || '', rating: x.rating || null };
  }
  function playHighlight(hl) { var f = providerFilm(hl); if (!f.vod) f.vod = hl.vod; playRecording(f, 0, 0, resumeAt(f) || 0); }
  /** "Today", "Tomorrow", "Thursday" for the ISO date of a best film (YYYY-MM-DD, local). */
  function hlDay(iso) {
    var p = iso.split('-');
    return fmtDay(new Date(+p[0], +p[1] - 1, +p[2], 12).getTime() / 1000);
  }
  function highlightCard(hl) {
    return h('div', { class: 'tcard wide f', 'data-id': 'hl-' + hl.id, onclick: function () { var f = providerFilm(hl); if (!f.vod) f.vod = hl.vod; openDetails({ film: f }); } },
      h('div', { class: 'poster small' }, h('div', { class: 'poster-none', text: hl.title }), hl.poster ? posterImg(hl.poster) : null),
      h('div', { class: 'grow' }, hl.day ? h('div', { class: 'hl-day', text: hlDay(hl.day) }) : null,
        h('div', { class: 'hl-title ellipsis', text: hl.title }),
        h('div', { class: 'sub', text: [hl.year, hl.rating ? '★ ' + hl.rating : '', hl.reason].filter(Boolean).join(' · ') }),
        hl.overview ? h('div', { class: 'hl-overview', text: hl.overview }) : null));
  }

  function contCard(c) {
    var pct = c.duration_s ? Math.min(100, c.position_s / c.duration_s * 100) : 0;
    return h('div', { class: 'poster-card f', 'data-id': 'c-' + c.kind + '-' + c.id, onclick: function () { playContinue(c); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: c.title }), c.poster ? posterImg(c.poster) : null,
        pct ? h('div', { class: 'poster-bar' }, h('i', { style: { width: pct + '%' } })) : null),
      h('div', { class: 'poster-title ellipsis', text: c.title }),
      h('div', { class: 'sub ellipsis', text: c.subtitle || (c.duration_s ? clock(c.position_s) + T(' of ') + clock(c.duration_s) : '') }));
  }
  /** Continue watching: at the saved position (an episode with the next one after it). */
  function playContinue(c) {
    var pos = c.position_s || 0;
    if (c.kind === 'episode') {
      var show = seriesById(c.show_id), ep = show ? episodeById(show, c.id) : null;
      if (ep) { playEpisode(show, ep, pos); return; }
    }
    if (c.kind === 'episode' || c.kind === 'provider') {
      var f = providerFilm({ id: c.id, vod: c.vod, title: c.title + (c.subtitle && c.kind === 'episode' ? ' · ' + c.subtitle : ''), duration_s: c.duration_s, poster: c.poster });
      if (!f.vod) f.vod = c.vod;
      playRecording(f, 0, 0, pos); return;
    }
    if (c.kind === 'film') {
      var hf = (S.films || []).filter(function (y) { return y.id === c.film_id; })[0];
      if (hf) playFrom(hf, pos); else toast(c.title + T(' is not reachable from here'));
      return;
    }
    var r = (S.library || []).filter(function (y) { return y.id === c.recording_id; })[0];
    if (r) playFrom(r, pos); else toast(c.title + T(' is not in the recordings any more'));
  }

  function newRecCard(n) {
    return h('div', { class: 'tcard small f', 'data-id': 'nr-' + n.id, onclick: function () { openRecording(n.id); } },
      h('div', { class: 't', text: n.title }), h('div', { class: 'sub', text: n.start
        ? [fmtDay(n.start) + ' ' + fmtTime(n.start) + '–' + fmtTime(n.end), n.channel].filter(Boolean).join(' · ')
        : T('Recorded ') + fmtDay(n.end).toLowerCase() + T(' until ') + fmtTime(n.end) }));
  }
  /** A suggestion: a film (its details: Play / trailer / subtitles) or a series (its page). */
  function suggestCard(x) {
    return h('div', { class: 'poster-card f', 'data-id': 'sg-' + x.id, onclick: function () {
      if (x.type === 'series') { var show = seriesById(x.id); if (show) openShow(show); else toast(x.title + T(' is not in the series list (yet)')); return; }
      var f = providerFilm(x); if (!f.vod) f.vod = x.vod; openDetails({ film: f });
    } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: x.title }), x.poster ? posterImg(x.poster) : null),
      h('div', { class: 'poster-title ellipsis', text: x.title }),
      h('div', { class: 'sub ellipsis', text: [x.year, x.type === 'series' ? T('Series') : '', x.rating ? '★ ' + x.rating : ''].filter(Boolean).join(' · ') }));
  }
  /** A followed show with new episodes: plays the first new one (the show page from the list). */
  function newEpCard(n) {
    var ep = n.episode;
    return h('div', { class: 'poster-card f', 'data-id': 'ne-' + n.show_id, onclick: function () {
      var show = seriesById(n.show_id), e = show ? episodeById(show, ep.id) : null;
      if (e) playEpisode(show, e); else playContinue({ kind: 'episode', id: ep.id, vod: ep.vod, title: n.title, subtitle: Logic.episodeCode(ep) + ' · ' + ep.title, poster: n.poster });
    } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: n.title }), n.poster ? posterImg(n.poster) : null,
        h('div', { class: 'poster-new', text: n.count > 1 ? n.count + T(' new') : T('new') })),
      h('div', { class: 'poster-title ellipsis', text: n.title }),
      h('div', { class: 'sub ellipsis', text: Logic.episodeCode(ep) + ' · ' + ep.title }));
  }
  /** A message once per new episode (on any screen), when Today learns of it. */
  function noticeNewEpisodes() {
    var told = store.get('toldEpisodes', {}), fresh = [];
    ((S.today || {}).new_episodes || []).forEach(function (n) { if (!told[n.episode.id]) { told[n.episode.id] = 1; fresh.push(n); } });
    if (!fresh.length) return;
    var keys = Object.keys(told); if (keys.length > 300) keys.slice(0, keys.length - 300).forEach(function (k) { delete told[k]; });
    store.set('toldEpisodes', told);
    toast(fresh.length === 1 ? T('New episode: ') + fresh[0].title + ' ' + Logic.episodeCode(fresh[0].episode) : fresh.length + T(' new episodes of series you follow (Today)'));
  }
  function openRecording(id) {
    var find = function () { return (S.library || []).filter(function (r) { return r.id === id; })[0]; };
    if (find()) { recordingDialog(find()); return; }
    sync('library').then(function () { if (find()) recordingDialog(find()); else toast(T('This recording is not in the library yet')); });
  }

  function radioCard(st) {
    return h('div', { class: 'station f', 'data-id': 'tr-' + st.id, onclick: function () { S.radioBack = 'today'; playRadio(st); } },
      stationLogo(st), h('div', { class: 'st-name ellipsis', text: st.name }));
  }

  function tipCard(TD) {
    var tip = TD.tip; if (!tip) return null;
    var ref = tip.ref || {}, item = null, actions = [];
    if (ref.match !== undefined && TD.matches) item = TD.matches[ref.match];
    else if (ref.film !== undefined && TD.films) item = TD.films[ref.film];
    if (item && item.end <= now()) return null;            // over since the page was loaded
    if (ref.highlight && TD.highlight) actions.push(btn(T('▶ Watch'), function () { playHighlight(TD.highlight); }, 'primary', 'tip-watch', true));
    else if (item) {
      var live = tip.kind === 'match' ? item.live : isOn(item);
      if (live) actions.push(btn(T('▶ Watch'), function () { if (tip.kind === 'match') watchChannel(matchIds(item)); else watchChannel([item.channel_id]); }, 'primary', 'tip-watch', true));
      if (item.program_id && item.end > now()) {
        if (item.recording) actions.push(h('span', { class: 'rec-mark big', text: recMark(item).textContent }));
        else actions.push(btn(T('● Record'), function () { recordItem(item); }, live ? null : 'primary', 'tip-rec', !live));
      }
    }
    return h('div', { class: 'tip' },
      tip.poster ? h('div', { class: 'poster small' }, posterImg(tip.poster)) : null,
      h('div', { class: 'grow' }, h('div', { class: 'tip-label', text: T('Tip of the day') + (tip.reason ? ' · ' + tip.reason : '') }),
        h('div', { class: 'tip-title ellipsis', text: tip.title }), h('div', { class: 'sub', text: tip.subtitle || '' }),
        h('div', { class: 'tip-actions' }, actions)));
  }

  /** "Good evening, Tuğçe" (the profile watching), or "Today" before the profiles are known. */
  function todayHello() {
    var name = S.profile ? S.profile.name : (S.profiles ? profileName(0) : '');
    return name ? T(Logic.greeting(new Date().getHours())) + ', ' + name : T('Today');
  }
  /** The channels and stations this profile played last (newest first), the ones still in the lists. */
  function lastWatched() {
    return store.get('recent', []).map(function (x) {
      var item = x.kind === 'live' ? S.groups.filter(function (g) { return g.key === x.id; })[0]
        : (S.stations || []).filter(function (st) { return String(st.id) === String(x.id); })[0];
      return item ? { kind: x.kind, item: item } : null;
    }).filter(Boolean).slice(0, 10);
  }
  /** Live now or still to come (the page may have been loaded a while ago). */
  function notOver(items) { var t = now(); return (items || []).filter(function (x) { return !x.end || x.end > t; }); }
  function todayView() {
    var TD = S.today, list = h('div', { class: 'scroll today' });
    list.appendChild(h('div', { class: 'today-head' }, h('div', { class: 'grow' }, h('div', { class: 'title', text: todayHello() }),
      h('div', { class: 'today-date', text: todayDate(TD || {}) })), TD ? weatherCard(TD.weather) : null));
    if (!TD) { list.appendChild(h('div', { class: 'sub', text: T('Loading…') })); return [list]; }
    var recent = lastWatched();
    todayRow(list, 'recent', T('Last watched'), recent.length ? recent.concat([{ kind: 'clear' }]) : recent, function (x) {
      if (x.kind === 'clear') return h('div', { class: 'card f clear-card', 'data-id': 'tr-clear', onclick: function () {
        store.set('recent', []); toast(T('Last watched is cleared')); render(); Nav.refresh('menu-today');
      } }, h('div', { class: 'clear-x', text: '✕' }), h('div', { class: 'sub', text: T('Clear') }));
      var c = x.kind === 'live' ? liveCard(x.item) : radioCard(x.item);
      c.setAttribute('data-id', 'tr-' + x.kind + '-' + (x.kind === 'live' ? x.item.key : x.item.id)); return c;
    });
    todayRow(list, 'continue', T('Continue watching'), S.cont, contCard);
    var tip = tipCard(TD); if (tip) list.appendChild(tip);
    var leagues = leagueRow(); if (leagues) list.appendChild(leagues);
    if (TD.games) {
      gamesBlock(list, TD.games);
      todayRow(list, 'matches', T('Formula 1'), notOver((TD.matches || []).filter(function (m) { return m.competition_id === 'f1'; })), matchCard);
    } else todayRow(list, 'matches', T('Matches today'), notOver(TD.matches), matchCard);
    weeklyPickBlock(list, TD);
    if (TD.review && TD.review.available !== false && TD.review.year) todayRow(list, 'review', T('Year in review'), [TD.review], reviewCard);
    todayRow(list, 'nathigh', T('Highlights: the national teams'), TD.national_highlights, matchCard);
    var favs = S.groups.filter(function (g) { return g.favorite; }), live = [];
    Logic.orderFavourites(favs, S.watch, now()).forEach(function (p) { live = live.concat(p.items); });
    todayRow(list, 'live', T('Live now'), live.slice(0, 24), liveCard);
    var usual = Logic.usualNow(S.watchHours || store.get('watchHours', {}), now(), 8).map(function (k) {
      return S.groups.filter(function (g) { return g.key === k; })[0]; }).filter(Boolean);
    if (usual.length >= 2) todayRow(list, 'usual', T('Usually on now'), usual, function (g) { var c = liveCard(g); c.setAttribute('data-id', 'tu-' + g.key); return c; });
    todayRow(list, 'films', T('Films tonight'), notOver(TD.films), filmTonightCard);
    // Berrie's recording tips (app/rec_tips.py, made at 05:00 from what was recorded before)
    todayRow(list, 'rtips', T('Berrie suggests recording'), notOver(TD.record_tips), recTipCard);
    todayRow(list, 'highlight', T('Best film of the day: today and the next 2 days'),
      TD.highlights && TD.highlights.length ? TD.highlights : TD.highlight ? [TD.highlight] : null, highlightCard);
    todayRow(list, 'recs', T('Recorded today and yesterday'), TD.new_recordings, newRecCard);
    todayRow(list, 'neweps', T('New episodes'), TD.new_episodes, newEpCard);
    (TD.suggestions || []).forEach(function (row, i) { todayRow(list, 'sug' + i, T('Berrie advises to watch this'), row.items, suggestCard); });
    todayRow(list, 'picks', T('Berrie picks'), [1], function () {
      return h('div', { class: 'card f pk-entry', 'data-id': 'pk-entry', onclick: openPicks },
        h('div', { class: 'pk-entry-ic', text: '👍 🤷 👎' }),
        h('div', { class: 'tip-title', text: T('Help Berrie learn your taste') }),
        h('div', { class: 'sub', text: T('10 films at a time: like it, don\'t like it or don\'t know it. Better suggestions for you.') }));
    });
    var stations = S.stations || [], last = store.get('lastStation', null);
    var lastSt = stations.filter(function (s) { return s.id === last; })[0];
    todayRow(list, 'radio', T('Radio'), (lastSt ? [lastSt] : []).concat(stations.filter(function (s) { return s !== lastSt; })).slice(0, 10), radioCard);
    // the focus starts on the content: the tip, else the first card
    if (!list.querySelector('[data-autofocus]')) { var first = list.querySelector('.f'); if (first) first.setAttribute('data-autofocus', ''); }
    return [list];
  }

  // --- series (Films → Series) ------------------------------------------------------------------------
  // Shows A–Z with search; a show page with a season selector (remembered per show) and its episodes.
  // Played like provider films (/vod/<vod>, progress PUT /films/p<id>/progress); at the end of an
  // episode the next one starts after a 10 s countdown (Back cancels).

  function seriesById(id) { return (S.series || []).filter(function (s) { return s.id === id; })[0] || null; }
  function episodeById(show, id) {
    var found = null;
    (show.seasons || []).forEach(function (s) { (s.episodes || []).forEach(function (e) { if (e.id === id) found = e; }); });
    return found;
  }
  function seriesCard(s) {
    var n = (s.seasons || []).length;
    return h('div', { class: 'poster-card f', 'data-id': 'f-' + s.id, onclick: function () { openShow(s); } },
      h('div', { class: 'poster' }, h('div', { class: 'poster-none', text: s.title }), s.poster ? posterImg(s.poster) : null),
      h('div', { class: 'poster-title ellipsis', text: s.title }),
      h('div', { class: 'sub', text: [s.year, n + (n === 1 ? T(' season') : T(' seasons')), s.rating ? '★ ' + s.rating : ''].filter(Boolean).join(' · ') }));
  }
  function openShow(s) {
    S.view = 'films'; S.filmTab = 'series'; S.seriesShow = s.id; render(); Nav.refresh();
    if (s.following && (s.new_episodes || []).length) {
      api('POST', '/series/' + s.id + '/seen').then(function () { loadToday(false); }, function () {});
      // (the "new" badges stay until the series list comes again from the server)
    }
  }
  function closeShow() { var id = S.seriesShow; S.seriesShow = null; render(); Nav.refresh('f-' + id); }
  function seasonOf(show) {
    var seasons = (show.seasons || []).map(function (s) { return { key: s.season }; });
    return pickTab(seasons, store.get('seriesSeason', {})[show.id]);
  }
  function episodeRec(show, ep) {
    return { id: ep.id, film: true, kind: 'provider', vod: ep.vod, title: show.title + ' · ' + Logic.episodeCode(ep) + (ep.title ? ' · ' + ep.title : ''),
      container: ep.container || '', duration_s: (ep.progress && ep.progress.duration_s) || 0, progress: ep.progress, markers: [], sources: [],
      episode: ep, show: show };
  }
  function playEpisode(show, ep, startS) {
    var r = episodeRec(show, ep);
    playRecording(r, 0, 0, startS === undefined ? (resumeAt(r) || 0) : startS);
  }
  function episodeRow(show, ep) {
    var p = ep.progress, pos = resumeAt({ progress: p });
    return h('div', { class: 'prog ep f', 'data-id': 'ep-' + ep.id, onclick: function () { playEpisode(show, ep); } },
      h('div', { class: 'time', style: { width: '150px' }, text: Logic.episodeCode(ep) }),
      h('div', { class: 'grow' }, h('div', { class: 'ellipsis', text: ep.title || T('Episode ') + ep.episode }),
        pos && p.duration_s ? h('div', { class: 'bar' }, h('i', { style: { width: Math.min(100, pos / p.duration_s * 100) + '%' } })) : null),
      p && p.watched ? badge(T('✓ watched'), 'var(--ok)') : pos ? badge(fmtDur(pos) + T(' watched'), 'var(--primary)') :
        (show.new_episodes || []).indexOf(ep.id) >= 0 ? badge(T('new'), 'var(--red)') : null);
  }
  /** Follow / stop following: new episodes of a followed show come on Today (app/follow.py). */
  function toggleFollow(show) {
    var on = !show.following;
    api(on ? 'PUT' : 'DELETE', '/series/' + show.id + '/follow').then(function () {
      show.following = on; show.new_episodes = [];
      toast(on ? T('Following ') + show.title + T(': new episodes come on Today') : T('Not following ') + show.title + T(' any more'));
      render(); Nav.refresh('show-follow'); loadToday(false);
    }, function (e) { toast(T('Could not ') + (on ? 'follow' : 'unfollow') + ': ' + e.message); });
  }
  function showView(show) {
    var season = seasonOf(show);
    var stabs = groupTabs('ss-', (show.seasons || []).map(function (s) { return { key: s.season, label: T('Season ') + s.season }; }), season, function (k) {
      var m = store.get('seriesSeason', {}); m[show.id] = k; store.set('seriesSeason', m);
      render(); Nav.refresh('ss-' + (show.seasons || []).map(function (s) { return s.season; }).indexOf(k));
    });
    var list = h('div', { class: 'scroll', style: { top: '520px' } });
    var eps = ((show.seasons || []).filter(function (s) { return s.season === season; })[0] || { episodes: [] }).episodes || [];
    var next = eps.filter(function (e) { return !(e.progress && e.progress.watched); })[0];
    eps.forEach(function (ep) { var row = episodeRow(show, ep); if (ep === next) row.setAttribute('data-autofocus', ''); list.appendChild(row); });
    if (!eps.length) list.appendChild(h('div', { class: 'sub', text: T('No episodes in this season') }));
    var head = h('div', { class: 'show-head' },
      h('div', { class: 'poster small' }, h('div', { class: 'poster-none', text: show.title }), show.poster ? posterImg(show.poster) : null),
      h('div', { class: 'grow' }, h('div', { class: 'row' }, btn('◀', closeShow, null, 'show-back'), btn(T('ⓘ Details'), function () { openDetails({ show: show }); }, null, 'show-details'),
        btn(show.following ? T('★ Following') : T('☆ Follow'), function () { toggleFollow(show); }, show.following ? 'on' : null, 'show-follow'),
        h('div', { class: 'show-title ellipsis', text: show.title + (show.year ? ' (' + show.year + ')' : '') })),
        h('div', { class: 'sub', text: [show.rating ? '★ ' + show.rating : '', (show.seasons || []).length + T(' season(s)')].filter(Boolean).join(' · ') }),
        show.overview ? h('div', { class: 'show-overview', text: show.overview }) : null));
    return [head, h('div', { class: 'show-seasons' }, stabs), list];
  }

  /** At the end of an episode: the next one in 10 s (Play now, or Back / Cancel). */
  var nextTimer = null;
  function nextUp(show, ep) {
    var nx = Logic.nextEpisode(show, ep.id);
    if (!nx) { toast(T('The end of ') + show.title); return; }
    var left = 10, count = h('span', { class: 'next-count', text: String(left) });
    function go() { clearInterval(nextTimer); nextTimer = null; closeDialog(); playEpisode(show, nx); }
    dialog(T('Next episode'), [h('div', { class: 'sub', text: show.title }),
      h('div', { style: { fontSize: '34px', margin: '8px 0' }, text: Logic.episodeCode(nx) + (nx.title ? ' · ' + nx.title : '') }),
      h('p', { class: 'sub' }, T('Starts in '), count, ' s · Back cancels')],
      [btn(T('▶ Play now'), go, 'primary', 'next-play', true), btn(T('Cancel'), closeDialog, null, 'next-cancel')]);
    clearInterval(nextTimer);
    nextTimer = setInterval(function () { left--; count.textContent = String(left); if (left <= 0) go(); }, 1000);
  }

  // --- radio --------------------------------------------------------------------------------------
  // The stations come from the website (Admin → Radio). The TV plays them straight from the
  // station; "now playing" comes from the server (it reads the song title inside the stream).

  function stationLogo(st, cls) {
    return st.logo ? h('img', { class: cls || 'st-logo', src: st.logo, alt: '' })
      : h('div', { class: (cls || 'st-logo') + ' st-initials', text: st.name.replace(/[^A-Za-z0-9ÇĞİÖŞÜçğıöşü% ]/g, '').split(' ').map(function (w) { return w.charAt(0); }).join('').slice(0, 3) });
  }
  /** Record the station: the Pi takes the stream, the recording stops after an hour (the user can
   *  stop it sooner). When the station is already being recorded, it is stopped instead. */
  function recordRadio(st) {
    if (!st) return;
    var running = radioRecording(st.id);
    if (running) {
      api('POST', '/recordings/' + running.id + '/stop', {}).then(function () {
        toast(T('Stopped recording the station'));
        loadUpcoming();
      }, function (e) { toast(e.message || String(e)); });
      return;
    }
    api('POST', '/radio/' + st.id + '/record', { start: now() }).then(function (x) {
      toast(T('Recording the station until ') + (x && x.recording ? fmtTime(x.recording.end) : ''));
      loadUpcoming();
    }, function (e) {
      toast(e.message || String(e));
    });
  }
  /** The running recording of the radio station [id] (null: it is not being recorded). */
  function radioRecording(id) {
    var items = S.upcoming || [];
    for (var i = 0; i < items.length; i++) {
      var u = items[i];
      if (u.kind === 'recording' && u.radio_id === id && u.state !== 'skipped' && u.state !== 'conflict') return u;
    }
    return null;
  }
  function radioView() {
    var list = h('div', { class: 'scroll', style: { top: '240px' } }), tabsRow = null;
    if (!S.stations) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
    else if (!S.stations.length) list.appendChild(h('div', { class: 'sub', text: T('No stations. Add them on the website: Admin → Radio.') }));
    else {
      var groups = [], by = {};
      S.stations.forEach(function (st) { var g = st.country || T('Radio'); if (!by[g]) { by[g] = []; groups.push(g); } by[g].push(st); });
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
    return [h('div', { class: 'title', text: T('Radio') }), tabsRow, list];
  }

  var radioAudio = document.getElementById('radio-audio');
  var viz = null, nowTimer = null, dimTimer = null;
  function vizMode() { return store.get('vizMode', 'bars'); }
  function wireRadio(el) {
    el.addEventListener('error', onRadioError);
    el.addEventListener('playing', function () { renderRadio(); });
    el.addEventListener('waiting', function () { renderRadio(); });
  }

  // The visualizer's sound: this TV decodes audio in hardware, so Web Audio only hears silence. The server's
  // relay measures what it sends (?viz=<id>, app/radio_viz.py); the levels come by stream time, which is
  // audio.currentTime here, so each one is shown at the moment that sound plays.
  var vizFeed = null;
  /** Stream seconds of what plays now: the relay's buffer (app/radio_shift.py) may be read from a later point
   * (&from=<s>, after a pause or a jump), then the <audio> clock starts at 0 there. */
  function radioTime() { var r = S.radio; return (r && r.offset || 0) + (radioAudio.currentTime || 0); }
  function stopVizFeed() {
    if (vizFeed) clearInterval(vizFeed.timer);
    vizFeed = null;
    if (viz) viz.feed(null);
  }
  function startVizFeed(url) {
    stopVizFeed();
    var f = vizFeed = { url: url, frames: {}, fps: 20, busy: false, misses: 0 };
    function pull() {
      if (vizFeed !== f || f.busy) return;
      f.busy = true;
      var from = Math.max(0, radioTime() - 0.5);
      fetch(f.url + '&from=' + from.toFixed(2), { cache: 'no-store' }).then(function (r) {
        if (!r.ok) throw new Error(r.status);
        return r.json();
      }).then(function (d) {
        if (vizFeed !== f) return;
        f.fps = d.fps || 20; f.misses = 0;
        (d.levels || []).forEach(function (lv, k) { if (lv) f.frames[d.start + k] = lv; });
        var keep = Math.floor(radioTime() * f.fps) - 2 * f.fps;
        Object.keys(f.frames).forEach(function (k) { if (+k < keep) delete f.frames[k]; });
        if (d.ended) { clearInterval(f.timer); }
      }).catch(function () { if (++f.misses > 5) clearInterval(f.timer); })     // no meter: made-up movement
        .then(function () { f.busy = false; });
    }
    pull();
    f.timer = setInterval(pull, 1000);
    if (viz) viz.feed(function () {
      if (vizFeed !== f || radioAudio.paused) return null;
      var at = radioTime() * f.fps, i = Math.floor(at), a = f.frames[i], b = f.frames[i + 1];
      if (!a) return null;
      var k = b ? at - i : 0, out = [];
      for (var j = 0; j < a.length; j++) out.push(((b ? a[j] * (1 - k) + b[j] * k : a[j])) / 100);
      return out;
    });
  }

  /** Dimmed: the server pauses measuring (no picture, nothing to draw). Back to a picture: it measures again from
   * where the stream is (it keeps the stream time); the sound plays on, nothing is reloaded. */
  function vizModeChanged() {
    var r = S.radio; if (!r) return;
    if (lyricsMode() && !LY.timer) startLyrics(); else if (!lyricsMode() && LY.timer) stopLyrics();
    if (r.stage !== 'relay' || !r.vizUrl) return;
    if (vizMode() === 'dim') {
      if (vizFeed) { fetch(r.vizUrl + '&pause=1', { cache: 'no-store' }).catch(function () {}); stopVizFeed(); }
    } else if (!vizFeed) {
      var url = r.vizUrl;
      fetch(url + '&resume=1', { cache: 'no-store' }).catch(function () {}).then(function () {
        if (S.radio === r && r.vizUrl === url && !vizFeed && vizMode() !== 'dim') startVizFeed(url);
      });
    }
  }

  /**
   * The radio. First through this server's relay (GET /radio/<id>/relay), which also measures the sound for the
   * visualizer; when that does not work: straight from the station, with the made-up visualizer (stage 'direct').
   */
  function playRadio(st, stage) {
    if (blockedByTime()) return;
    if (S.playing) stopVideoQuiet();
    var direct = stage === 'direct';
    var r = S.radio = { station: st, title: '', stage: direct ? 'direct' : 'relay' };
    store.set('lastStation', st.id);
    store.set('recent', Logic.addRecent(store.get('recent', []), 'radio', st.id, now()));
    document.body.classList.add('radio');
    radioAudio.pause();
    stopVizFeed();
    if (!viz && window.Visualizer) viz = window.Visualizer(document.getElementById('viz'));
    if (viz) { viz.mode(vizMode()); viz.start(); viz.resume(); }
    function go(src) {
      if (S.radio !== r) return;
      radioAudio.removeAttribute('crossorigin');
      radioAudio.src = src;
      radioAudio.load();
      var pr = radioAudio.play(); if (pr && pr.catch) pr.catch(function () {});
    }
    stopLyrics();
    if (direct) { go(st.stream_url); if (lyricsMode()) startLyrics(); }
    else api('GET', '/radio/' + st.id + '/relay').then(function (x) {
      if (S.radio !== r) return;
      var id = Math.random().toString(36).slice(2, 12) + Date.now().toString(36);
      r.vizUrl = S.server + x.path + '/viz?s=' + id;
      r.src = S.server + x.path + '?viz=' + id; r.offset = 0;
      // in Dimmed the server only measures the first seconds (to keep the stream time for later), then pauses
      go(S.server + x.path + '?viz=' + id + (vizMode() === 'dim' ? '&dim=1' : ''));
      if (vizMode() !== 'dim') startVizFeed(r.vizUrl);
      if (lyricsMode()) startLyrics();
    }, function () { if (S.radio === r) { r.stage = 'direct'; go(st.stream_url); if (lyricsMode()) startLyrics(); } });
    S.radio.history = null;
    renderRadio();
    clearInterval(nowTimer);
    loadNow(); nowTimer = setInterval(loadNow, 15000);
    loadHistory();
    loadUpcoming();          // the RED key records the station: it must know if it is recording already
  }
  function loadNow() {
    var r = S.radio; if (!r) return;
    api('GET', '/radio/' + r.station.id + '/now').then(function (n) {
      if (S.radio !== r) return;
      if (n.title !== r.title) { r.title = n.title || ''; renderRadio(); loadHistory(); }
      else if (r.shifted || r.pausedAt !== undefined) renderRadio();        // the "behind live" count
    }, function () {});
  }
  function onRadioError() {
    var r = S.radio; if (!r) return;
    // the relay did not work (the server cannot reach the station?): straight from the station, made-up visualizer
    if (r.stage === 'relay') { playRadio(r.station, 'direct'); return; }
    report('player', T('Cannot play radio ') + r.station.name, (radioAudio.error && radioAudio.error.message) || '', r.station.stream_url.slice(0, 80));
    toast(T('Cannot play ') + r.station.name);
  }
  wireRadio(radioAudio);
  function stopRadio() {
    if (!S.radio) return;
    var id = S.radio.station.id, vizUrl = S.radio.vizUrl;
    S.radio = null;
    clearInterval(nowTimer); clearInterval(dimTimer); clearTimeout(rsTimer); stopLyrics();
    if (vizUrl) fetch(vizUrl + '&stop=1&end=1', { cache: 'no-store' }).catch(function () {});   // meter and buffer go
    stopVizFeed();
    radioAudio.pause(); radioAudio.removeAttribute('src'); radioAudio.load();
    if (viz) viz.stop();
    document.body.classList.remove('radio'); document.body.classList.remove('radio-lyrics');
    document.getElementById('radio-info').innerHTML = '';
    S.view = S.radioBack || 'radio'; S.radioBack = null; render(); Nav.refresh((S.view === 'today' ? 'tr-' : 'st-') + id);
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
    document.body.classList.toggle('radio-lyrics', lyricsMode());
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
    box.appendChild(clockEl('clock'));
    var played = (r.history || []).filter(function (x, i) { return !(i === 0 && x.raw === r.title); }).slice(0, 8);
    if (played.length) box.appendChild(h('div', { class: 'radio-history' }, h('div', { class: 'rh-title', text: T('Played before') }),
      played.map(function (x) {
        return h('div', { class: 'rh-row' }, h('span', { class: 'rh-time', text: fmtTime(x.at) }),
          h('span', { class: 'rh-song ellipsis', text: x.artist ? x.artist + ' – ' + x.title : x.title }));
      })));
    var rec = radioRecording(r.station.id);
    box.appendChild(h('div', { class: 'radio-card' }, stationLogo(r.station, 'rc-logo'),
      h('div', { class: 'grow' },
        h('div', { class: 'rc-station', text: r.station.name + (loading ? T('  ·  tuning in…') : '') +
          (r.pausedAt !== undefined ? T('  ·  ⏸ paused') : '') + (rsBehind(r) >= 3 ? '  ·  ' + fmtBehind(rsBehind(r)) + T(' behind live') : '') }),
        h('div', { class: 'rc-title ellipsis', text: song[1] || (r.title ? r.title : T('Live')) }),
        h('div', { class: 'rc-artist ellipsis', text: song[0] || r.station.country || '' }),
        h('div', { class: 'rc-hint', text: T('CH +/− station   ▲▼ ') + (viz ? T(viz.name()) : '') + (r.src ? T('   ◀▶ 30 s   OK pause') : '') +
          (rec ? T('   ⏹ stop until ') + fmtTime(rec.end) : T('   ⏺ record')) + T('   Back stop') }))));
  }
  /** Dimmed: the logo and the song wander slowly over the screen (no burn-in). */
  function moveDim() {
    var c = document.getElementById('dim-card'); if (!c) return;
    c.style.left = (120 + Math.floor(Math.random() * 900)) + 'px';
    c.style.top = (120 + Math.floor(Math.random() * 460)) + 'px';
  }
  // ---- lyrics (the "Lyrics" visualization): the song from the buffer's title changes, the words from LRCLIB -------
  // Timed lyrics: line k shows when stream time - the song's start >= its time. The start is exact when the
  // station sends titles in the stream (radio_shift notes the byte); else (website titles, the song already on when
  // the radio began) the words scroll along the song instead.
  var LY = { timer: null, songsTimer: null, cache: {}, shown: '' };
  function lyricsMode() { return vizMode() === 'lyrics'; }
  function lyricsFor(title) {
    var c = LY.cache[title];
    if (!c) {
      c = LY.cache[title] = { state: 'loading' };
      api('GET', '/lyrics?title=' + encodeURIComponent(title)).then(function (x) { c.state = 'done'; c.data = x; },
        function () { c.state = 'error'; setTimeout(function () { if (LY.cache[title] === c) delete LY.cache[title]; }, 30000); });
    }
    return c;
  }
  function startLyrics() {
    stopLyrics();
    var box = document.getElementById('lyrics'); if (box) box.innerHTML = '';
    LY.shown = '';
    var r = S.radio; if (!r) return;
    var songs = function () { if (S.radio === r && r.vizUrl) rsPos(r).then(function (p) { if (p && S.radio === r) r.songs = p.songs || []; }); };
    songs();
    LY.songsTimer = setInterval(songs, 10000);
    LY.timer = setInterval(tickLyrics, 250);
    tickLyrics();
  }
  function stopLyrics() {
    clearInterval(LY.timer); clearInterval(LY.songsTimer); LY.timer = LY.songsTimer = null;
    var box = document.getElementById('lyrics'); if (box) box.innerHTML = '';
  }
  function tickLyrics() {
    var r = S.radio, box = document.getElementById('lyrics'); if (!r || !box) return;
    var t = radioTime();
    var song = r.songs ? Logic.songAt(r.songs, t) : null;
    if (!song && !r.vizUrl && r.title) song = { title: r.title, at_s: 0, exact: false, noStart: true };   // straight from the station
    var view, key;
    if (!song) { key = 'none'; view = [h('div', { class: 'ly-note', text: r.songs ? T('Lyrics come with the next song') : T('Looking for the song…') })]; }
    else {
      var c = lyricsFor(song.title), d = c.data, since = t - song.at_s;
      if (c.state === 'loading') { key = 'load' + song.title; view = [h('div', { class: 'ly-note', text: T('Looking up the lyrics of ') + song.title + '…' })]; }
      else if (!d || !d.found) { key = 'nf' + song.title; view = [h('div', { class: 'ly-note', text: T('No lyrics found for ') + song.title })]; }
      else if (d.instrumental) { key = 'ins' + song.title; view = [h('div', { class: 'ly-note', text: '♪ ' + song.title + T(' — instrumental') })]; }
      else if (song.exact && d.lines.length) {
        var k = Logic.lyricLine(d.lines, since);
        key = 'l' + song.title + k;
        view = [];
        for (var i = k - 2; i <= k + 3; i++) {
          if (i < 0 || i >= d.lines.length) { view.push(h('div', { class: 'ly-line', text: ' ' })); continue; }
          view.push(h('div', { class: 'ly-line' + (i === k ? ' now' : ''), text: d.lines[i][1] || '♪' }));
        }
      } else {
        var text = d.plain || d.lines.map(function (x) { return x[1]; }).join('\n');
        var frac = song.noStart || !d.duration_s ? 0 : Math.max(0, Math.min(1, since / d.duration_s));
        key = 'p' + song.title + Math.round(frac * 200);
        view = [h('div', { class: 'ly-plain', style: { transform: 'translateY(' + Math.round(-frac * Math.max(0, text.split('\n').length * 57 - 420)) + 'px)' }, text: text })];
      }
    }
    if (key === LY.shown) return;
    LY.shown = key;
    box.innerHTML = '';
    view.forEach(function (v) { box.appendChild(v); });
  }

  // ---- pause & rewind (the relay keeps the last hour: app/radio_shift.py) ----------------------------------------
  var RS_STEP = 30, rsTimer = null;
  /** Where live is in this TV's buffer: {live_s, since_s} (null: no buffer, e.g. straight from the station). */
  function rsPos(r) {
    if (!r.vizUrl) return Promise.resolve(null);
    return fetch(r.vizUrl + '&pos=1', { cache: 'no-store' }).then(function (x) { return x.ok ? x.json() : null; })
      .then(function (p) { if (p && S.radio === r) { r.pos = p; r.posAt = Date.now(); } return p; }, function () { return null; });
  }
  function rsLiveNow(r) { return r.pos ? r.pos.live_s + (Date.now() - r.posAt) / 1000 : radioTime(); }
  function rsBehind(r) { return r.pausedAt !== undefined ? rsLiveNow(r) - r.pausedAt : (r.shifted ? rsLiveNow(r) - radioTime() : 0); }
  /** Play the buffer from stream second `at` (a new source; the levels follow by stream time). */
  function rsPlay(r, at) {
    if (S.radio !== r || !r.src) return;
    r.offset = Math.max(0, at); r.shifted = true; delete r.pausedAt;
    radioAudio.pause();
    radioAudio.src = r.src + '&from=' + r.offset.toFixed(2);
    radioAudio.load();
    var pr = radioAudio.play(); if (pr && pr.catch) pr.catch(function () {});
    if (vizMode() !== 'dim') startVizFeed(r.vizUrl);
    renderRadio();
  }
  function rsPause() {
    var r = S.radio; if (!r) return;
    r.pausedAt = radioTime(); r.pausedWall = Date.now();
    radioAudio.pause();
    rsPos(r).then(function () { renderRadio(); });
    renderRadio();
  }
  /** Go on where it was paused: a short pause just plays on, a longer one reads the buffer from that point (the
   * TV's own connection may have given up, and its decoder buffer is only a few seconds). */
  function rsResume() {
    var r = S.radio; if (!r) return;
    if (r.pausedAt === undefined || !r.src || Date.now() - r.pausedWall < 10000) {
      delete r.pausedAt; var pr = radioAudio.play(); if (pr && pr.catch) pr.catch(function () {}); renderRadio(); return;
    }
    var at = r.pausedAt;
    rsPos(r).then(function (p) { if (S.radio === r) rsPlay(r, p ? Math.max(p.since_s, at) : at); });   // (over an hour: the oldest kept)
  }
  /** ⏪ / ⏩ RS_STEP seconds; presses add up, the jump comes 0.8 s after the last. Forward past live: live. */
  function rsSeek(delta) {
    var r = S.radio; if (!r || !r.src) { toast(T('Pause and rewind need the relay')); return; }
    r.seekTo = (r.seekTo !== undefined ? r.seekTo : (r.pausedAt !== undefined ? r.pausedAt : radioTime())) + delta;
    clearTimeout(rsTimer);
    rsPos(r).then(function (p) {
      if (S.radio !== r || !p) return;
      r.seekTo = Math.max(p.since_s, Math.min(r.seekTo, rsLiveNow(r)));
      toast(rsLiveNow(r) - r.seekTo < 3 ? T('Live') : fmtBehind(rsLiveNow(r) - r.seekTo) + T(' behind live'));
      clearTimeout(rsTimer);
      rsTimer = setTimeout(function () {
        var to = r.seekTo; delete r.seekTo;
        if (S.radio !== r || to === undefined) return;
        if (rsLiveNow(r) - to < 3) { rsPlay(r, rsLiveNow(r)); r.shifted = false; renderRadio(); }
        else rsPlay(r, to);
      }, 800);
    });
  }
  function fmtBehind(s) { s = Math.round(s); return Math.floor(s / 60) + ':' + ('0' + s % 60).slice(-2); }

  /** The radio on the remote: CH +/- station, ▲▼ visualization, ◀▶ 30 s back / forward, OK pause / play,
   * RED records the station for an hour.
   * (The media keys do the same where a remote has them.) */
  function radioKey(k) {
    if (k === K.CH_UP) { zapRadio(1); return true; }
    if (k === K.CH_DOWN) { zapRadio(-1); return true; }
    if (k === K.RED) { recordRadio(S.radio && S.radio.station); return true; }
    if ((k === K.UP || k === K.DOWN) && viz) { store.set('vizMode', viz.next(k === K.UP ? 1 : -1)); vizModeChanged(); renderRadio(); toast(T(viz.name())); return true; }
    if (k === K.OK || k === K.PAUSE || k === K.PLAY) { if (radioAudio.paused || S.radio.pausedAt !== undefined) rsResume(); else rsPause(); return true; }
    if (k === K.LEFT || k === K.RIGHT || k === K.REW || k === K.FF) { rsSeek(k === K.LEFT || k === K.REW ? -RS_STEP : RS_STEP); return true; }
    if (k === K.INFO) { renderRadio(); return true; }
    if (k === K.STOP) { stopRadio(); return true; }
    return false;
  }

  function stateText(u) {
    return { recording: T('Recording now'), waiting: T('Waiting for the stream'), conflict: T('Not recorded (conflict)'), skipped: T('Skipped'), planned: T('Will be planned') }[u.state] || T('Scheduled');
  }
  function recordingDialog(r) {
    var pos = resumeAt(r), actions = [];
    if (pos) actions.push(btn(T('Resume at ') + fmtDur(pos), function () { closeDialog(); playFrom(r, pos); }, 'primary', null, true));
    actions.push(btn(pos ? T('From the start') : T('Play'), function () { closeDialog(); playRecording(r, 0, 0, 0); }, pos ? null : 'primary', null, !pos));
    (r.markers || []).forEach(function (m) { actions.push(btn('▶ ' + m.label, function () { closeDialog(); playRecording(r, m.byte, Math.max(0, m.at - r.start), 0); })); });
    actions.push(btn(T('Close'), closeDialog));
    var poster = r.film ? posterOf(r) : null;
    dialog(r.title, [poster ? h('img', { class: 'dialog-poster', src: poster, alt: '' }) : null,
      h('div', { class: 'sub', text: r.film ? [r.year, r.duration_s ? fmtDur(r.duration_s) : '', r.rating ? '★ ' + r.rating : '', r.group].filter(Boolean).join(' · ') : r.channel + ' · ' + fmtDay(r.start) + ' ' + fmtTime(r.start) + '–' + fmtTime(r.end) + ' · ' + fmtDur(r.duration_s) }),
      r.film && r.overview ? h('p', { class: 'overview', text: r.overview }) : null,
      r.vod || orderedSources(r).length ? null : h('p', { style: { color: 'var(--warn)' }, text: T('Only at home: this copy is on srv01, which is not reachable from here.') })], actions);
  }
  function upcomingDialog(u) {
    var actions = [];
    if (u.state === 'recording' && u.id) {
      actions.push(btn(T('Watch live'), function () { closeDialog(); playRecLive(u.id, u.title, false); }, 'primary', null, true));
      actions.push(btn(T('From the start'), function () { closeDialog(); playRecLive(u.id, u.title, true); }));
    }
    if (u.can_cancel || (!u.id && u.rule)) actions.push(btn(u.state === 'recording' ? T('Stop recording') : T('Cancel recording'), function () { closeDialog(); cancel(u); }, 'danger'));
    actions.push(btn(T('Close'), closeDialog, null, null, !actions.length));
    dialog(u.title, [h('div', { class: 'sub', text: (u.start ? fmtDay(u.start) + ' ' + fmtTime(u.start) : '') + (u.end ? '–' + fmtTime(u.end) : '') + ' · ' + u.channel }),
      u.note ? h('p', { class: 'sub', text: u.note }) : null], actions);
  }
  function cancel(u) {
    var p = u.id ? api('POST', '/recordings/' + u.id + '/cancel') : api('POST', '/autorecord/skip', { rule_id: u.rule.id, key: u.rule.key });
    p.then(function () { toast('“' + u.title + T('” will not be recorded')); loadUpcoming(); loadStatus(); }, function (e) { toast(e.message); });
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
    dialog(T('Show these groups'), body, [btn(T('Done'), function () { closeDialog(); render(); }, null, 'grp-done')]);
  }

  function subSummary() {
    var s = subSet(), pick = function (list, v) { return T(list.filter(function (x) { return x[0] === v; })[0][1]); };
    return (s.off ? T('Off by default') : T('On by themselves: ') + s.order.map(function (l) { return l.toUpperCase(); }).join(' › ')) +
      ' · ' + pick(Logic.SUB_SIZES, s.size) + ' · ' + pick(Logic.SUB_STYLES, s.style) + ' · ' + pick(Logic.SUB_POSITIONS, s.pos);
  }
  function settingsView() {
    var me = S.me || { account: {}, viewer: {} };
    function row(title, sub, controls) {
      return h('div', { class: 'card', style: { width: '100%', marginRight: '0' } }, h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: title }), sub ? h('div', { class: 'sub', text: sub }) : null)), h('div', { style: { marginTop: '16px' } }, controls));
    }
    var q = ['auto', '4K', 'FHD', 'HD', 'SD'].map(function (k) { return btn(k === 'auto' ? T('Auto') : k, function () { S.quality = k; store.set('quality', k); render(); }, S.quality === k ? 'on primary' : '', 'q-' + k); });
    var rep = store.get('errorReports', '');
    return [h('div', { class: 'title', text: T('Settings') }),
      h('div', { class: 'scroll', style: { top: '140px' } },
        row(me.account.name || me.account.email || '', (me.account.role || '') + T(' · watching as ') + (me.viewer.name || '') + ' · ' + S.server, null),
        row(T('Quality'), T('Which version of a channel to play. Auto: the best regular version (FHD). 4K: the 4K version where a channel has one; the TV shows it in 4K'), q),
        row(T('Start on the last channel'), T('Open Berrie TV straight into the channel you watched last, like a TV box'),
          [btn(T('On'), function () { S.startLast = true; store.set('startLast', true); render(); }, S.startLast ? 'on primary' : '', 'sl-on'),
           btn(T('Off'), function () { S.startLast = false; store.set('startLast', false); render(); }, !S.startLast ? 'on primary' : '', 'sl-off')]),
        row(T('Equal volume'), T('Evens out loud adverts and quiet speech (Web Audio on this TV). Even: a little; Night: strongly, quieter peaks. Off: the sound as broadcast. Also in the player options (RED)'),
          Logic.EQ_MODES.map(function (m) { return btn(T(Logic.eqLabel(m)), function () { store.set('eqMode', m); render(); }, eqMode() === m ? 'on primary' : '', 'eqs-' + m); })),
        row(T('Theme'), THEME_NAMES[profileTheme()] + T(' · your own colours and background; everyone in the family can have their own'),
          [btn(T('Choose a theme…'), themeDialog, null, 'theme')]),
        row(T('Split screen'), T(LAYOUT_NAMES[splitLayout()]) + ' · ' + T(BACKDROP_NAMES[splitBackdrop()]) + ' · 🔊 ' + T(SOUND_NAMES[splitSound()]) +
          (store.get('splitFail', null) && !comboWanted() ? T(' · did not work on this TV last time') : ''), [btn(T('Split screen…'), function () { splitSettings(); }, null, 'split-settings')]),
        row(T('Subtitles'), subSummary(), [btn(T('Subtitle settings…'), function () { subSettingsDialog(); }, null, 'subs-settings')]),
        row(T('Game controls'), T('What the remote and the controller do in a game. Choose an action and press the key that should do it'),
          [btn(T('Game controls…'), function () { S.keyBack = 'settings'; S.keyCapture = null; S.view = 'gamekeys'; startKeyPoll(); render(); }, null, 'gamekeys')]),
        row(T('The controller'), T('What the buttons of a controller do. A controller over Bluetooth (an Xbox controller) or one the TV sees by itself'),
          [btn(T('Pair a controller…'), function () { S.keyBack = 'settings'; S.view = 'ctrlpair'; S.pairMsg = ''; btStatus(); render(); }, null, 'ctrlpair'),
           btn(T('The controller…'), function () { S.keyBack = 'settings'; S.keyCapture = null; S.view = 'ctrlkeys'; startKeyPoll(); render(); }, null, 'ctrlkeys')]),
        profilesRow(row),
        S.adult.available ? row(T('Adult section'), T('Show the locked Adult section in the menu. Until Berrie TV is closed: it is hidden again at the next start. Hide also locks it again'),
          [btn(T('Show'), function () { S.adult.shown = true; render(); }, S.adult.shown ? 'on primary' : '', 'adult-on'),
           btn(T('Hide'), function () { hideAdult(); render(); }, !S.adult.shown ? 'on primary' : '', 'adult-off')]) : null,
        row(T('Channel groups'), S.hidden.length ? S.hidden.length + T(' hidden: ') + S.hidden.join(', ') : T('All groups are shown'),
          [btn(T('Choose groups'), groupsDialog, null, 'groups')]),
        S.reminders.length ? row(T('Reminders'), S.reminders.length + T(' programme(s) · a reminder 2 minutes before the start'), S.reminders.map(function (r) {
          return btn('✕ ' + fmtDay(r.start) + ' ' + fmtTime(r.start) + ' ' + r.title, function () { toggleReminder(r); }, null, 'rem-' + r.program_id);
        })) : null,
        row(T('Error reports'), T('Send crashes and playback errors to the server, so problems can be found and fixed. No passwords or viewing history.'),
          [btn(T('Send'), function () { store.set('errorReports', 'yes'); render(); sendReports(); }, rep === 'yes' ? 'on primary' : '', 'er-yes'),
           btn(T('Don\'t send'), function () { store.set('errorReports', 'no'); store.set('pendingReports', []); render(); }, rep === 'no' ? 'on primary' : '', 'er-no')]),
        row(T('Berrie TV for webOS ') + VERSION, T('Remote: CH+/CH− zap · OK pause/play · ▼ channel list · numbers jump · ◀▶ ⏪⏩ one minute · Back stops'), [
          btn(T('Sign out'), function () {
            dialog(T('Sign out?'), h('p', { text: T('This TV is signed out on the server too.') }), [btn(T('Cancel'), closeDialog, null, null, true), btn(T('Sign out'), function () {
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
      err.textContent = T('Signing in…');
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
            dialog(T('Watch as'), h('div', null), (e.viewers || []).map(function (v, i) { return btn(v.name, function () { closeDialog(); submit(v.id); }, null, null, i === 0); }));
          } else err.textContent = e.message || T('Sign-in failed');
        }, function () { err.textContent = T('No connection to ') + server; });
    }
    return h('div', { class: 'login' },
      h('div', { class: 'row' }, h('img', { src: 'icon.png', style: { width: '96px', height: '96px', marginRight: '28px' } }),
        h('div', null, h('div', { style: { fontSize: '60px' }, text: 'Berrie TV' }), h('div', { class: 'sub', text: T('Sign in with your Berrie TV account') }))),
      h('div', { class: 'field', style: { marginTop: '40px' } }, h('label', { text: T('Server') }), chips),
      h('div', { class: 'field' }, h('label', { text: T('Email') }), email),
      h('div', { class: 'field' }, h('label', { text: T('Password') }), pass),
      btn(T('Sign in'), function () { submit(null); }, 'primary', 'signin'), err);
  }

  // --- dialogs ---------------------------------------------------------------------------------------

  function dialog(title, body, actions) {
    var ov = document.getElementById('overlay');
    var scrim = h('div', { class: 'scrim' }, h('div', { class: 'dialog' }, h('h2', { text: title }), body, h('div', { class: 'actions' }, actions)));
    scrim._back = document.querySelector('#overlay .scrim') ? null : Nav.currentId();   // the focus goes back there when it closes
    ov.appendChild(scrim);
    Nav.refresh();
  }
  function closeDialog() {
    S.pinOpen = null;
    if (nextTimer) { clearInterval(nextTimer); nextTimer = null; }       // the next-episode countdown: cancelled
    var all = document.querySelectorAll('#overlay .scrim'), back = null;
    if (all.length) { back = all[all.length - 1]._back; all[all.length - 1].remove(); }
    Nav.refresh(back);
  }
  function askErrorReports() {
    if (store.get('errorReports', '') !== '') return;
    dialog(T('Send error reports?'), h('p', { text: T('When something goes wrong (a crash, a channel or recording that will not play), Berrie TV can send a report to the server so it can be fixed: the kind of error, the technical details, the app version and the TV model. No passwords or viewing history. You can change this in Settings.') }),
      [btn(T('Send reports'), function () { store.set('errorReports', 'yes'); closeDialog(); sendReports(); }, 'primary', null, true),
       btn(T('Don\'t send'), function () { store.set('errorReports', 'no'); closeDialog(); })]);
  }

  // --- player --------------------------------------------------------------------------------------------

  var video = document.getElementById('video');
  var osdTimer, progressTimer, digits = '', digitTimer;
  // Every listener of the <video> goes through onVideo: "Equal volume" may swap in a fresh element (see freshVideo).
  var videoHandlers = [];
  function onVideo(ev, fn) { videoHandlers.push([ev, fn]); video.addEventListener(ev, fn); }

  function playUrl(url, startS) {
    if (SPLIT.cmb) {                     // 1.36: one combined video (made on the partner server): screen 1 changed
      if (splitHost(S.playing)) { comboScreen1(startS); return; }
      closeSplit(true);
    }
    if (S.playing) delete S.playing.frozen;
    if (S.radio) { var keep = S.view; stopRadio(); S.view = keep; }
    if (TS.cid && !(S.playing && S.playing.mode === 'live')) tsDrop();      // a film/recording: free the provider
    document.body.classList.add('playing');
    // Equal volume: Web Audio needs a CORS request (crossOrigin). Off keeps today's element exactly as it was.
    var eq = eqWanted(S.playing);
    if (!eq && EQ.el === video) freshVideo();
    video.pause();
    clearSubs();
    video.removeAttribute('src'); video.load();
    if (eq) video.crossOrigin = 'anonymous'; else video.removeAttribute('crossorigin');
    subStyle();
    video.src = url;
    video.load();
    if (eq) eqAttach(S.playing);
    if (startS > 0) {
      var once = function () { video.removeEventListener('loadedmetadata', once); try { video.currentTime = startS; } catch (e) { /* not seekable */ } };
      video.addEventListener('loadedmetadata', once);
    }
    var p = video.play(); if (p && p.catch) p.catch(function () { /* autoplay is allowed on webOS */ });
    if (!(S.playing && S.playing.mode === 'live') && panelOpen()) closePanel();
    if (!splitHost(S.playing)) closeSplit(true);     // 1.35: a recording (also a jump in it) keeps the second screen
    splitEndedOff(0);
    layoutVideos();
    renderOsd(true, true);    // without the jump buttons: ◀ ▶ seek straight away (OK shows them)
  }
  function playLive(g, variant, tried) {
    if (blockedByTime()) return;
    if (S.playing && S.playing.group && S.playing.group.key !== g.key) S.lastKey = S.playing.group.key;
    var v = variant || pick(g);
    var url = (v.streams && (v.streams.ts || v.streams.direct)) || '';
    if (!url) { toast(T('This channel has no stream')); return; }
    saveProgress(false);
    S.playing = { mode: 'live', group: g, variant: v, title: g.number + '  ' + g.name, tried: (tried || []).concat([v.id]),
      started: false, since: Date.now(), lastData: Date.now() };
    store.set('lastChannel', g.key);
    store.set('recent', Logic.addRecent(store.get('recent', []), 'live', g.key, now()));
    playUrl(url, 0);
    watchStart(S.playing);
    if (Logic.partnerOnly(g)) tsDrop(); else tsKeep(S.playing);     // 1.34: no pause live TV for a partner channel
    linkMatch(S.playing);
  }

  // --- pause & rewind live TV (the Pi keeps the channel watched: app/timeshift.py) -----------------------------------
  // While a channel plays the TV renews a lease every minute (POST /timeshift/<channel>); the Pi then writes the last
  // ~90 minutes to disk. Pause = the picture stops; play = the stream from the Pi from that moment
  // (/timeshift/<channel>/stream?at=<unix time>), ◀ ▶ ⏪ ⏩ = a minute back/forward, forward past live = live again.
  // p.shift = { at: the moment the stream started at, t0: the video clock then } while not live.
  var TS = { timer: null, cid: 0, since: 0 }, TS_STEP = 60, tsSeekTimer = null;
  function tsKeep(p) {
    var cid = p.variant.id;
    if (TS.cid !== cid) TS.since = 0;
    TS.cid = cid;
    function renew() {
      if (!S.playing || S.playing.mode !== 'live' || S.playing.variant.id !== cid) return;
      api('POST', '/timeshift/' + cid).then(function (r) {
        if (r && r.buffering) { TS.since = r.since; S.playing.tsOk = true; }
      }, function () { if (S.playing) S.playing.tsOk = false; });
    }
    clearInterval(TS.timer);
    renew();
    TS.timer = setInterval(renew, 60000);
  }
  function tsDrop() {
    clearInterval(TS.timer); TS.timer = null;
    if (TS.cid) api('DELETE', '/timeshift/' + TS.cid).catch(function () {});
    TS.cid = 0; TS.since = 0;
  }
  function nowS() { return Date.now() / 1000; }
  /** The moment of the broadcast on screen (unix time). */
  function liveAt(p) {
    if (p.pausedAt) return p.pausedAt;
    if (!p.shift) return nowS();
    var t = video.currentTime || 0;
    if (p.shift.t0 === undefined) return p.shift.at;
    return p.shift.at + Math.max(0, t - p.shift.t0);
  }
  function behind(p) { return Math.max(0, nowS() - (p.seekAt !== undefined ? p.seekAt : liveAt(p))); }
  /** Play the channel from moment `at` out of the Pi's buffer (or live, when `at` is (nearly) now). */
  function tsPlay(p, at) {
    delete p.pausedAt;
    if (at >= nowS() - 8 || !p.tsOk) { tsLive(p); return; }
    at = Math.max(TS.since || at, at);
    p.shift = { at: at };
    mediaLink('/timeshift/' + p.variant.id + '/stream?at=' + at.toFixed(1)).then(function (url) {
      if (S.playing !== p) return;
      playUrl(url, 0);
      var mark = function () { if (p.shift && p.shift.t0 === undefined) p.shift.t0 = video.currentTime || 0; video.removeEventListener('playing', mark); };
      video.addEventListener('playing', mark);
      renderOsd(true, true);
    }, function () { toast(T('The paused part is not available')); tsLive(p); });
  }
  function tsLive(p) {
    delete p.shift; delete p.pausedAt;
    var url = (p.variant.streams && (p.variant.streams.ts || p.variant.streams.direct)) || '';
    playUrl(url, 0);
    renderOsd(true);
  }
  /** 1.34: "Pause and rewind are not available for Turkey channels" (a partner server's channel: docs/PARTNER.md 6). */
  function noShiftText(g) { return T('Pause and rewind are not available for %s channels').replace('%s', srcLabel('partner', g && g.sourceName)); }
  function noShift(p) {
    if (!(p && p.mode === 'live' && Logic.partnerOnly(p.group))) return false;
    toast(noShiftText(p.group));
    return true;
  }
  function tsPause(p) {
    if (p.pausedAt || noShift(p) || comboNoPause()) return;
    p.pausedAt = liveAt(p);
    video.pause();
    renderOsd(true);
  }
  function tsResume(p) {
    var at = p.pausedAt || liveAt(p);
    if (!p.tsOk) { delete p.pausedAt; tsLive(p); return; }
    tsPlay(p, at);
  }
  function tsSeek(p, delta) {
    if (noShift(p) || comboNoPause()) return;
    if (!p.tsOk) { toast(T('Rewinding starts a moment after the channel starts')); return; }
    var from = p.seekAt !== undefined ? p.seekAt : liveAt(p);
    p.seekAt = Math.min(nowS(), Math.max(TS.since || from, from + delta));
    renderOsd(true, true);
    clearTimeout(tsSeekTimer);
    tsSeekTimer = setTimeout(function () {
      if (S.playing !== p || p.seekAt === undefined) return;
      var at = p.seekAt; delete p.seekAt;
      tsPlay(p, at);
    }, 800);
  }
  /** The programme on now (or at the moment on screen), when the buffer holds its start. */
  function tsProgrammeStart(p) {
    var nn = nowFor(p.group), prog = nn && nn.now;
    return prog && TS.since && prog.start >= TS.since ? prog : null;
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
    report('player', 'Quality ' + (p.variant.quality || 'SD') + T(' of ') + p.group.name + ' did not start (' + why + '), trying ' + (next.quality || 'SD'), '', '');
    toast((p.variant.quality || T('This quality')) + T(' does not run now · ') + (next.quality || 'SD') + T(' instead'));
    playLive(p.group, next, p.tried);
    return true;
  }
  ['progress', 'loadedmetadata', 'loadeddata', 'canplay'].forEach(function (ev) {
    onVideo(ev, function () { var p = S.playing; if (p && p.mode === 'live') p.lastData = Date.now(); });
  });
  onVideo('playing', function () { var p = S.playing; if (p) p.started = true; });
  function zap(step) {
    if (!S.playing || S.playing.mode !== 'live') return;
    var i = Math.max(0, S.groups.indexOf(S.playing.group));
    playLive(S.groups[(i + step + S.groups.length) % S.groups.length]);
  }
  /** GET /vod/<id>/info once per film (the sound format): null when the server does not know (play as it is). */
  var vodInfos = {};
  function vodInfo(r) {
    if (vodInfos[r.vod]) return Promise.resolve(vodInfos[r.vod]);
    return api('GET', '/vod/' + r.vod + '/info').then(function (i) { if (i && i.known) vodInfos[r.vod] = i; return i; },
      function () { return null; });
  }
  function mediaLink(path) {
    // a link into the locked section needs the key too
    return (path.indexOf('/adult/') === 0 ? adultApi : api)('GET', '/media-link?path=' + encodeURIComponent(path)).then(function (r) { return r.url; });
  }
  /** Play a recording from second t: the file starts at the matching byte (the TV cannot seek in TS). */
  /** Films in MP4/MKV seek with the TV's own player; TS files (recordings) by byte. */
  function nativeSeek(r) { return !!(r && r.film && r.container && r.container !== 'ts' && !r.convertAudio); }
  function playFrom(r, t) {
    if (nativeSeek(r) || r.convertAudio) { playRecording(r, 0, 0, t); return; }
    var byte = Logic.seekByte(t, r.duration_s || 0, Logic.recSize(r));
    if (byte > 0) playRecording(r, byte, t, 0); else playRecording(r, 0, 0, t);
  }
  function playRecording(r, byte, offset, startS) {
    if (blockedByTime()) return;
    if (r.vod) {                          // a provider film: through the server, the TV seeks itself
      var was = S.playing && S.playing.rec === r ? S.playing.sub : null;   // (a jump keeps the chosen subtitles)
      saveProgress(false);
      S.playing = { mode: 'recording', rec: r, byte: 0, offset: 0, title: r.title };
      var pv = S.playing;
      vodInfo(r).then(function (info) {
        if (S.playing !== pv) return null;
        // sound the TV cannot play (DTS, TrueHD): converted to AC3 on the server; a jump = the stream again from there
        if (info && info.convert) {
          r.convertAudio = true;
          if (!r.duration_s && info.duration_s) r.duration_s = info.duration_s;
          var from = Math.max(0, Math.floor(startS || 0));
          pv.offset = from;
          return mediaLink('/vod/' + r.vod + '/film.ts?audio=ac3' + (from > 0 ? '&start=' + from : '')).then(function (url) { return [url, 0]; });
        }
        return mediaLink('/vod/' + r.vod).then(function (url) { return [url, startS]; });
      }).then(function (x) {
        if (!x || S.playing !== pv) return;
        playUrl(x[0], x[1]);
        if (was) showSub(pv, was); else autoSubs(pv);
      }, function (e) { stopVideo(); toast(e.message); });
      return;
    }
    var sources = orderedSources(r);
    if (!sources.length) { toast(T('This recording is not reachable from here')); return; }
    var src = sources[0];
    saveProgress(false);
    S.playing = { mode: 'recording', rec: r, byte: byte, offset: byte ? offset : 0, title: r.title };
    if (src.where === 'home') { playUrl(Logic.homeSkipUrl(src.url, byte), startS); autoSubs(S.playing); return; }
    var path = Logic.filePath(r.id, byte);
    mediaLink(path).then(function (url) { playUrl(url, startS); }, function (e) { stopVideo(); toast(e.message); });
  }
  function playRecLive(id, title, fromStart) {
    saveProgress(false);
    S.playing = { mode: 'reclive', recId: id, recTitle: title, title: title + T(' · recording'), cmbAt: fromStart ? 'start' : null };
    mediaLink('/recordings/' + id + '/live' + (fromStart ? '?from=start' : '')).then(function (url) { playUrl(url, 0); }, function (e) { stopVideo(); toast(e.message); });
  }
  /** The timeshift of a recording that is being recorded: the file grows while we watch it, so we
   * ask the server for the bytes at that moment (the TV cannot seek in a TS stream). */
  function recLiveAt(p, at) {
    p.cmbAt = at;
    mediaLink('/recordings/' + p.recId + '/live?at=' + at.toFixed(1)).then(function (url) {
      if (S.playing !== p) return;
      playUrl(url, 0);
      renderOsd(true, true);
    }, function (e) { toast(e.message); });
  }
  function recLiveSeek(p, delta) { recLiveAt(p, Math.max(0, nowS() + delta)); }
  function recLiveLive(p) { recLiveAt(p, nowS()); }
  /** Leave the player without the redraw (the caller draws the next screen). */
  function stopVideoQuiet() {
    if (!S.playing) return;
    if (panelOpen()) closePanel();
    closeSplit(false, 'stop');
    if (S.playing.mode === 'live') tsDrop();
    saveProgress(false); clearSubs(); S.playing = null;
    var ad = document.getElementById('adskip'); if (ad) ad.remove();
    video.pause(); video.removeAttribute('src'); video.load();
    document.body.classList.remove('playing');
  }

  // --- equal volume (LG only): <video> -> Web Audio compressor -> speakers --------------------------------------------
  // Off: no Web Audio and no crossOrigin at all. Safety first: when the graph cannot be built, the media fails with
  // crossOrigin, or no sound reaches the analyser within 6 s of playing, this video plays again without it.
  var EQ = { ctx: null, el: null, src: null, comp: null, gain: null, an: null, data: null, timer: null };
  function eqMode() { var m = store.get('eqMode', 'off'); return Logic.EQ_MODES.indexOf(m) >= 0 ? m : 'off'; }
  function eqWanted(p) { return eqMode() !== 'off' && !(p && p.eqOff); }
  /** A new <video> in place of the old one (a media element stays in its Web Audio graph for good). */
  function freshVideo() {
    var old = video, el = document.createElement('video');
    clearInterval(EQ.timer);
    videoHandlers.forEach(function (x) { old.removeEventListener(x[0], x[1]); });
    try { old.pause(); old.removeAttribute('src'); old.load(); } catch (e) { /* already gone */ }
    el.id = 'video'; el.setAttribute('preload', 'auto'); el.className = old.className;
    if (old.parentNode) old.parentNode.replaceChild(el, old);
    video = el;
    videoHandlers.forEach(function (x) { el.addEventListener(x[0], x[1]); });
    if (EQ.src) { try { EQ.src.disconnect(); } catch (e) { /* fine */ } }
    EQ.el = null; EQ.src = null;
  }
  function eqAttach(p) {
    try {
      var AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) throw new Error(T('no Web Audio'));
      if (!EQ.ctx) {                                  // once; resumed on play
        EQ.ctx = new AC();
        EQ.comp = EQ.ctx.createDynamicsCompressor(); EQ.gain = EQ.ctx.createGain(); EQ.an = EQ.ctx.createAnalyser();
        EQ.an.fftSize = 1024; EQ.data = new Uint8Array(EQ.an.fftSize);
        EQ.comp.connect(EQ.gain); EQ.gain.connect(EQ.an); EQ.an.connect(EQ.ctx.destination);
      }
      if (EQ.el !== video) { EQ.src = EQ.ctx.createMediaElementSource(video); EQ.el = video; }
      eqApply(eqMode());
      eqResume();
      eqWatch(p);
    } catch (e) {
      report('player', T('Equal volume: no audio graph'), String(e && e.message || e), '');
      setTimeout(function () { eqFallback(p, 'graph'); }, 0);
    }
  }
  function eqResume() { if (EQ.ctx && EQ.ctx.state === 'suspended' && EQ.ctx.resume) EQ.ctx.resume().catch(function () {}); }
  onVideo('play', eqResume);
  /** Route the element through the compressor for the mode (Off while captured: straight to the speakers). */
  function eqApply(mode) {
    if (!EQ.src) return;
    var c = Logic.eqParams(mode), t = EQ.ctx.currentTime;
    try { EQ.src.disconnect(); } catch (e) { /* not connected yet */ }
    if (!c) { EQ.src.connect(EQ.an); return; }
    EQ.comp.threshold.setValueAtTime(c.threshold, t); EQ.comp.knee.setValueAtTime(c.knee, t);
    EQ.comp.ratio.setValueAtTime(c.ratio, t); EQ.comp.attack.setValueAtTime(c.attack, t);
    EQ.comp.release.setValueAtTime(c.release, t); EQ.gain.gain.setValueAtTime(c.gain, t);
    EQ.src.connect(EQ.comp);
  }
  function eqLevel() {
    if (!EQ.an) return 0;
    EQ.an.getByteTimeDomainData(EQ.data);
    var max = 0;
    for (var i = 0; i < EQ.data.length; i++) { var v = Math.abs(EQ.data[i] - 128); if (v > max) max = v; }
    return max / 128;
  }
  function eqWatch(p) {
    clearInterval(EQ.timer);
    var st = { playedMs: 0 }, el = video, lastT = -1;
    EQ.timer = setInterval(function () {
      if (S.playing !== p || video !== el || EQ.el !== el || p.eqOff) { clearInterval(EQ.timer); return; }
      var t = el.currentTime, playing = !el.paused && t !== lastT; lastT = t;
      var r = Logic.eqCheck(st, 500, playing, eqLevel());
      if (r === 'ok') clearInterval(EQ.timer);
      else if (r === 'fail') eqFallback(p, T('no sound'));
    }, 500);
  }
  /** This video without Equal volume: played again on a fresh element, at the same place. */
  function eqFallback(p, why) {
    if (!p || S.playing !== p || p.eqOff) return;
    p.eqOff = true;
    clearInterval(EQ.timer);
    report('player', T('Equal volume off for ') + p.title + ' (' + why + ')', '', '');
    toast(T('Equal volume does not work on this channel'));
    replay(p);
  }
  /** The same media again (with or without Equal volume now), at the same place, subtitles kept. */
  function replay(p) {
    var url = video.currentSrc || video.src || '';
    if (!url) return;
    var at = p.mode === 'live' || p.mode === 'reclive' ? 0 : (video.currentTime || 0), sub = p.sub;
    playUrl(url, at);
    if (sub) showSub(p, sub);
  }
  function setEqMode(mode) {
    store.set('eqMode', mode);
    var p = S.playing;
    if (!p) return;
    p.eqOff = false;
    if (EQ.el === video) { eqApply(mode); if (mode !== 'off') eqWatch(p); }   // already in the graph: at once
    else if (mode !== 'off') replay(p);                                       // needs a CORS request: start again
  }
  function eqDialog() {
    var cur = eqMode();
    var actions = Logic.EQ_MODES.map(function (m) {
      return btn((cur === m ? '● ' : '') + T(Logic.eqLabel(m)), function () { closeDialog(); setEqMode(m); toast(T('Equal volume: ') + T(Logic.eqLabel(m))); }, cur === m ? 'primary' : '', 'eq-' + m, cur === m);
    });
    dialog(T('Equal volume'), h('p', { text: T('Even: loud adverts and quiet speech closer together. Night: much smaller differences, quieter peaks. Off: the sound as broadcast. Remembered on this TV.') }), actions);
  }

  function playerOptions() {
    var p = S.playing; if (!p) return;
    var actions = [];
    if (p.mode === 'live') {
      var g = p.group;
      g.variants.length > 1 && g.variants.forEach(function (v) { actions.push(btn((v.id === p.variant.id ? '● ' : '') + (v.quality || 'SD'), function () { closeDialog(); playLive(g, v); }, v.id === p.variant.id ? 'primary' : '')); });
      var ps = tsProgrammeStart(p);
      if (ps) actions.push(btn(T('⏮ From the start of ') + ps.title, function () { closeDialog(); tsPlay(p, ps.start); }, null, 'opt-start'));
      if (p.shift || p.pausedAt) actions.push(btn(T('● Back to live'), function () { closeDialog(); tsLive(p); }, 'primary', 'opt-live'));
      actions.push(btn(T('● Record now'), function () { closeDialog(); recordNow(g); }, 'danger', null, true));
      actions.push(btn(g.favorite ? T('★ Remove favourite') : T('☆ Favourite'), function () { closeDialog(); toggleFavourite(g); }));
    }
    if (subsQuery(p)) actions.push(btn(T('Subtitles: ') + (p.sub ? p.sub.lang.toUpperCase() : T('Off')), function () { closeDialog(); subtitlesDialog(p); }, null, 'opt-subs'));
    actions.push(btn(T('Equal volume: ') + T(Logic.eqLabel(p.eqOff ? 'off' : eqMode())), function () { closeDialog(); eqDialog(); }, null, 'opt-eq'));
    var ci = castItem();
    if (ci) actions.push(btn(T('📺 Play on…'), function () { closeDialog(); castDialog(ci, p.mode === 'recording' ? position() : 0); }, null, 'opt-cast'));
    var tracks = video.audioTracks;
    if (tracks && tracks.length > 1) {
      for (var i = 0; i < tracks.length; i++) (function (i) {
        var tr = tracks[i];
        actions.push(btn(T('Sound: ') + (tr.label || tr.language || T('Track ') + (i + 1)) + (tr.enabled ? ' ●' : ''), function () {
          for (var j = 0; j < tracks.length; j++) tracks[j].enabled = j === i;
          closeDialog();
        }));
      })(i);
    }
    actions.push(btn(T('Close'), closeDialog, null, null, !actions.length));
    dialog(p.title, h('div', { class: 'sub', text: p.mode === 'live' ? T('Quality, recording and sound') : T('Subtitles, sound and other devices') }), actions);
  }

  // --- rate after watching (app/ratings.py): a film or recording watched to the end gets one question ------------
  // "did you like it?" (like / don't like / not now; the why is written on the phone or the desktop, not here)
  function loadRatings() {
    return guard('GET', '/ratings').then(function (r) {
      if (!r) return;
      S.rated = {};
      (r.items || []).forEach(function (x) { S.rated[x.kind + ':' + x.item] = true; });
    });
  }
  /** The film (not an episode) or recording playing, when watched to the end; else null. */
  function rateItem(p, ended) {
    if (!p || p.mode !== 'recording' || !p.rec || p.rec.episode) return null;
    var pos = p.offset + vtime(), dur = p.rec.duration_s || (isFinite(video.duration) && !SPLIT.cmb ? video.duration : 0);
    if (!Logic.finished(pos, dur, ended)) return null;
    return { kind: p.rec.film ? 'film' : 'recording', item: String(p.rec.id), title: p.rec.title || '', year: p.rec.year || '' };
  }
  function offerRate(it) {
    if (!it || !S.rated || S.rated[it.kind + ':' + it.item]) return;
    S.rated[it.kind + ':' + it.item] = true;
    var send = function (vote) {
      closeDialog();
      api('PUT', '/ratings/' + it.kind + '/' + encodeURIComponent(it.item), { vote: vote, title: it.title, year: it.year }).then(function () {
        if (vote !== 'skip') toast(T('Thanks! Berrie will remember that.'));
      }, function () { delete S.rated[it.kind + ':' + it.item]; });
    };
    var more = h('div', { class: 'trow', 'data-scroll': true, 'data-row': 'rate-sug' });   // "maybe you like these"
    dialog(T('Did you like it?'), h('div', null,
      h('p', { text: it.title + (it.year ? ' (' + it.year + ')' : '') }),
      h('p', { class: 'sub', text: T('Berrie uses this for your suggestions and in Ask Berrie.') }),
      more),
      [btn('\uD83D\uDC4D ' + T('Like it'), function () { send('like'); }, 'primary', null, true),
       btn('\uD83D\uDC4E ' + T('Don\'t like it'), function () { send('dislike'); }),
       btn(T('Not now'), function () { send('skip'); })]);
    api('GET', '/suggestions?title=' + encodeURIComponent(it.title) + '&year=' + encodeURIComponent(it.year)).then(function (r) {
      var items = (r && r.items) || [];
      if (!items.length) return;
      more.appendChild(h('div', { class: 'sub', text: T('Maybe you like these:') }));
      items.slice(0, 4).forEach(function (x) { more.appendChild(suggestCard(x)); });
      Nav.refresh();
    }, function () { });
  }

  function stopVideo(ended) {
    if (panelOpen()) closePanel();
    closeSplit(false, 'stop');
    var rate = rateItem(S.playing, ended === true);
    if (S.playing && S.playing.mode === 'live') tsDrop();
    saveProgress(false);
    clearSubs();
    S.playing = null;
    video.pause(); video.removeAttribute('src'); video.load();
    document.body.classList.remove('playing');
    document.getElementById('overlay').innerHTML = '';
    render();
    if (S.view === 'today') loadToday();                 // continue watching changed
    offerRate(rate);
  }
  function saveProgress(ended) {
    var p = S.playing;
    if (!p || p.mode !== 'recording' || !S.token) return;
    var pos = p.offset + vtime(), dur = p.rec.duration_s || (isFinite(video.duration) && !SPLIT.cmb ? video.duration : 0);
    var watched = ended || (dur > 0 && pos >= dur * 0.95);
    if (pos < 5 && !watched) return;
    // remembered here too, so T('Resume') is offered straight away (the list is not loaded again)
    p.rec.progress = { position_s: pos, position_byte: p.byte || 0, duration_s: dur, watched: watched ? 1 : 0, updated_at: now() };
    if (p.rec.episode) p.rec.episode.progress = p.rec.progress;     // the show page shows it straight away
    if (p.rec.film) { api('PUT', '/films/' + p.rec.id + '/progress', { position_s: pos, duration_s: dur, watched: watched }).catch(function () {}); return; }
    api('PUT', '/progress/' + p.rec.id, { position_s: pos, position_byte: p.byte || 0, duration_s: dur, watched: watched }).catch(function () {});
  }
  // Ad breaks the Pi found at night (app/adskip.py): "Skip ads" while one plays; OK jumps to its end.
  function adNow() {
    var p = S.playing;
    if (!p || p.mode !== 'recording' || !p.rec.ads || !p.rec.ads.length || p.seekTo !== undefined) return null;
    return Logic.adAt(p.rec.ads, position());
  }
  function checkAds() {
    var a = adNow(), el = document.getElementById('adskip');
    if (!a) { if (el) el.remove(); return; }
    if (!el) {
      el = h('div', { id: 'adskip', class: 'adskip', text: T('\u23ED Skip ads (OK)'), onclick: skipAds });
      document.body.appendChild(el);
    }
  }
  function skipAds() {
    var a = adNow(); if (!a) return false;
    var el = document.getElementById('adskip'); if (el) el.remove();
    var p = S.playing;
    toast(T('Ads skipped (') + clock(a.end_s - Math.max(a.start_s, position())) + ')');
    playRecording(p.rec, a.end_byte, a.end_s, 0);
    return true;
  }
  setInterval(checkAds, 1000);
  progressTimer = setInterval(function () {
    if (S.playing && S.playing.mode === 'recording' && !video.paused) saveProgress(false);
    if (SPLIT.on && SPLIT.kind === 'rec' && (SPLIT.el ? !SPLIT.el.paused : SPLIT.cmb && SPLIT.cmb.t0)) splitSaveProgress(false);      // 1.35: screen 2
  }, 15000);

  onVideo('error', function () {
    var p = S.playing; if (!p) return;
    if (SPLIT.cmb) { comboError(video.error ? video.error.code : 0); return; }
    if (video.crossOrigin && !p.eqOff) { eqFallback(p, T('media error ') + (video.error ? video.error.code : 0)); return; }
    var code = video.error ? video.error.code : 0;
    report('player', T('Cannot play ') + p.title + T(' (media error ') + code + ')', (video.error && video.error.message) || '', p.mode + ' ' + (video.currentSrc || '').split('?')[0].slice(-80));
    // a recording on another channel took the stream: show it as a busy screen
    loadStatus().then(function () {
      var s = S.status || {};
      if (p.mode === 'live' && s.state === 'recording' && s.recording) busy(s.recording);
      else if (p.mode === 'live' && !p.started && nextQuality(p, T('error ') + code)) { /* the next quality plays */ }
      else { toast(T('Cannot play ') + p.title + (code ? T(' (error ') + code + ')' : '')); }
    });
  });
  onVideo('ended', function () {
    var p = S.playing; if (!p) return;
    if (SPLIT.cmb) { comboFail(T('The combined video stopped')); return; }
    if ((p.mode === 'recording' || p.mode === 'reclive') && SPLIT.on && splitHost(p)) { if (p.mode === 'recording') saveProgress(true); splitShowEnded(0); return; }
    if (p.mode === 'recording') { saveProgress(true); stopVideo(true); if (p.rec.episode) nextUp(p.rec.show, p.rec.episode); else toast(T('The end')); }
    else if (p.mode === 'live' && p.shift) tsLive(p);                    // the Pi's buffer ended: live again
    else if (p.mode === 'live') setTimeout(function () { if (S.playing === p) playLive(p.group, p.variant); }, 2000);   // stream closed: reconnect
    else if (p.mode === 'adult') { stopVideo(); toast(T('The video has ended')); }
    else { stopVideo(); toast(T('The recording has ended')); }
  });
  onVideo('waiting', function () { renderOsd(); });
  onVideo('playing', function () { if (SPLIT.cmb) comboPlaying(); renderOsd(); });

  function busy(rec) {
    var ov = document.getElementById('overlay'); ov.innerHTML = '';
    ov.appendChild(h('div', { class: 'busy layer' }, h('div', null,
      h('div', { style: { color: 'var(--live)', fontWeight: 700 }, text: T('● Recording') }),
      h('div', { style: { fontSize: '48px', margin: '12px 0' }, text: rec.title }),
      h('div', { class: 'sub', text: (rec.channel || '') + T(' · until ') + fmtTime(rec.end) }),
      h('p', { text: T('The provider allows one stream at a time and this recording has it.') }),
      btn(T('Watch the recording'), function () { playRecLive(rec.id, rec.title, false); }, 'primary', null, true),
      btn(T('Back'), stopVideo))));
    Nav.refresh();
  }

  // Seeking in recordings: every ◀ ▶ ⏪ ⏩ press is one minute; presses add up and
  // the jump happens 0.8 s after the last one (one jump, not one per press).
  var SEEK_STEP = 60, seekTimer = null;
  function position() { var p = S.playing; return p ? p.offset + vtime() : 0; }
  /** The seconds played: of the <video>, or (1.36) of the combined split screen video since it started. */
  function vtime() {
    if (SPLIT.cmb && SPLIT.cmb.touched) return comboEl();
    if (S.playing && S.playing.frozen) return 0;
    return video.currentTime || 0;
  }
  function seekBy(delta) {
    var p = S.playing; if (!p || (p.mode !== 'recording' && p.mode !== 'adult')) return;
    var dur = p.mode === 'adult' ? (p.item.duration_s || 0) : (p.rec.duration_s || 0);
    p.seekTo = Logic.seekTarget(p.seekTo !== undefined ? p.seekTo : position(), delta, dur);
    renderOsd(true, true);
    clearTimeout(seekTimer);
    seekTimer = setTimeout(applySeek, 800);
  }
  function applySeek() {
    var p = S.playing; if (!p || (p.mode !== 'recording' && p.mode !== 'adult') || p.seekTo === undefined) return;
    var t = p.seekTo; delete p.seekTo;
    if (p.mode === 'adult') {
      try { video.currentTime = Math.max(0, t); } catch (e) { toast(T('Cannot jump in this video')); }
      renderOsd(true, true); return;
    }
    if (nativeSeek(p.rec)) { try { video.currentTime = Math.max(0, t); } catch (e) { toast(T('Cannot jump in this film')); } renderOsd(true, true); return; }
    if (SPLIT.cmb) { comboRebase(); comboJump(0); p.offset = t; p.byte = 0; splitEndedOff(0); comboApply(true); renderOsd(true, true); return; }
    if (p.rec.convertAudio) { playFrom(p.rec, t); return; }        // converted sound: the stream again from there
    // Start the file again at the matching byte. The TV's own seek (currentTime)
    // does nothing on a TS stream on webOS 6 (found on the 75UP7700: back did not move).
    var local = t - p.offset;
    var byte = Logic.seekByte(t, p.rec.duration_s || 0, Logic.recSize(p.rec));
    if (byte > 0 || t < 1) { playFrom(p.rec, t); return; }
    try { video.currentTime = Math.max(0, local); } catch (e) { toast(T('Cannot jump in this recording')); }
    renderOsd(true, true);
  }

  function renderOsd(show, seeking) {
    var p = S.playing; if (!p) return;
    var ov = document.getElementById('overlay');
    if (ov.querySelector('.chlist') || ov.querySelector('.busy') || ov.querySelector('.scrim') || ov.querySelector('.mpanel')) return;
    if (!show && !ov.querySelector('.osd')) return;
    var keep = p.controls ? Nav.currentId() : null;           // the button with the focus keeps it
    ov.innerHTML = '';
    var sub = '';
    if (p.mode === 'live' && (p.shift || p.pausedAt || p.seekAt !== undefined)) {
      var bh = behind(p);
      sub = (p.pausedAt ? T('⏸ Paused · ') : p.seekAt !== undefined ? (p.seekAt >= liveAt(p) ? '⏩ ' : '⏪ ') : '⏵ ') +
        (bh < 8 ? 'live' : clock(bh) + T(' behind live')) + T('   ◀ ▶ 1 min · ▶ play') + (p.shift ? T(' · red: back to live') : '');
    }
    else if (p.mode === 'live') { var nn = nowFor(p.group); sub = nn && nn.now ? nn.now.title + T(' · until ') + fmtTime(nn.now.end) + (nn.next ? T('   Next ') + fmtTime(nn.next.start) + ' ' + nn.next.title : '') : (p.variant.quality || ''); }
    else if (p.mode === 'recording') {
      var at = p.seekTo !== undefined ? p.seekTo : position(), cur = position();
      sub = (p.seekTo !== undefined ? (at >= cur ? '⏩ ' : '⏪ ') + T('to ') : '') + clock(at) + T(' of ') + clock(p.rec.duration_s || 0) + T('   ◀ ▶ 1 min') + ((p.rec.markers || []).length && seeking ? T(' · OK jump points') : '');
    }
    else if (p.mode === 'adult') {
      var at2 = p.seekTo !== undefined ? p.seekTo : (video.currentTime || 0);
      sub = clock(at2) + T(' of ') + clock(p.item.duration_s || 0) + T('   ◀ ▶ 1 min');
    }
    else sub = T('A few seconds behind live');
    var jumps = p.mode === 'recording' && !seeking && !p.controls ? (p.rec.markers || []).map(function (m) { return btn('▶ ' + m.label, function () { playRecording(p.rec, m.byte, Math.max(0, m.at - p.rec.start), 0); }); }) : null;
    if (jumps && jumps.length) jumps.unshift(btn(video.paused ? T('\u25B6 Play') : T('\u275A\u275A Pause'), function () { togglePause(); }));
    var controls = p.controls ? playerButtons(p) : null;
    var canPause = p.mode !== 'live';
    var pp = canPause ? h('div', { class: 'pp' + (video.paused ? ' paused' : ''), text: video.paused ? '\u25B6' : '\u275A\u275A',
      onclick: function () { togglePause(); } }) : null;
    var until = p.mode === 'live' ? (nowFor(p.group) && nowFor(p.group).now ? nowFor(p.group).now.end : 0)
      : p.mode === 'recording' && p.rec.duration_s && !video.paused ? now() + Math.max(0, p.rec.duration_s - position()) : 0;
    ov.appendChild(h('div', { class: 'osd layer' + (canPause ? ' with-pp' : '') }, pp, clockEl('osd-clock', until, p.mode === 'live' ? 'until' : 'ends'), h('div', { class: 't', text: p.title }),
      h('div', { class: 'sub', text: (canPause && video.paused ? T('Paused \u00B7 OK to play   ') : '') + sub + (controls ? '' : T('   \u25B2 buttons')) }),
      video.readyState < 3 && !video.paused ? h('div', { class: 'sub', text: T('Loading…') }) : null,
      p.mode === 'recording' && p.rec.duration_s ? h('div', { class: 'bar' }, h('div', { style: { width: Math.min(100, 100 * (p.seekTo !== undefined ? p.seekTo : position()) / p.rec.duration_s) + '%' } })) : null,
      p.mode === 'adult' && p.item.duration_s ? h('div', { class: 'bar' }, h('div', { style: { width: Math.min(100, 100 * (p.seekTo !== undefined ? p.seekTo : (video.currentTime || 0)) / p.item.duration_s) + '%' } })) : null,
      controls ? h('div', { class: 'ctl', style: { marginTop: '20px' } }, controls) : null,
      jumps && jumps.length ? h('div', { style: { marginTop: '20px' } }, jumps) : null));
    if (controls) Nav.refresh(keep && document.querySelector('[data-id="' + keep + '"]') ? keep : 'ctl-pause');
    else if (jumps && jumps.length) Nav.refresh();
    clearTimeout(osdTimer);
    // paused: the bar stays, so you can see it is paused and where
    if (canPause && video.paused) return;
    osdTimer = setTimeout(hideOsd, controls ? 10000 : 5000);
  }
  function hideOsd() {
    var o = document.querySelector('#overlay .osd');
    if (S.playing) S.playing.controls = false;
    if (o && S.playing) o.remove();
    Nav.refresh();
  }
  /** The buttons on the screen (▲ or Info): everything the remote's media keys do, for remotes without them. */
  function playerButtons(p) {
    var out = [], live = p.mode === 'live', seekable = p.mode === 'recording' || p.mode === 'adult';
    var b = function (label, fn, id) { out.push(btn(label, function () { fn(); }, null, id)); };
    if (live) {
      var paused = !!p.pausedAt;                            // the viewer's pause (not a stall)
      if (Logic.partnerOnly(p.group)) out.push(h('span', { class: 'sub ctl-note', 'data-id': 'ctl-noshift', text: '\u23F8 ' + noShiftText(p.group) }));
      else {
        b('\u23EA ' + T('1 min'), function () { tsSeek(p, -TS_STEP); }, 'ctl-rew');
        b(paused ? T('\u25B6 Play') : T('\u275A\u275A Pause'), function () { if (paused) tsResume(p); else tsPause(p); }, 'ctl-pause');
        b(T('1 min') + ' \u23E9', function () { tsSeek(p, TS_STEP); }, 'ctl-ff');
      }
      if (p.shift || p.pausedAt) b('\u25CF ' + T('Live'), function () { tsLive(p); }, 'ctl-live');
      b('CH\u2212', function () { zap(-1); }, 'ctl-chdown');
      b('CH+', function () { zap(1); }, 'ctl-chup');
      b('\u2630 ' + T('Channels'), function () { channelList(); }, 'ctl-list');
      if (p.matchId) b('\u26BD ' + T('Match info'), function () { openPanel(); }, 'ctl-info');
      splitButtons(b);
    } else if (p.mode === 'reclive') {
      // a recording that is being recorded: the timeshift of the growing file
      b('\u23EA ' + T('1 min'), function () { recLiveSeek(p, -TS_STEP); }, 'ctl-rew');
      b(video.paused ? T('\u25B6 Play') : T('\u275A\u275A Pause'), function () { togglePause(); }, 'ctl-pause');
      b(T('1 min') + ' \u23E9', function () { recLiveSeek(p, TS_STEP); }, 'ctl-ff');
      b('\u25CF ' + T('Live'), function () { recLiveLive(p); }, 'ctl-live');
      splitButtons(b);
    } else if (seekable) {
      b('\u23EA ' + T('1 min'), function () { seekBy(-SEEK_STEP); }, 'ctl-rew');
      b(video.paused ? T('\u25B6 Play') : T('\u275A\u275A Pause'), function () { togglePause(); }, 'ctl-pause');
      b(T('1 min') + ' \u23E9', function () { seekBy(SEEK_STEP); }, 'ctl-ff');
      if (p.mode === 'recording' && p.rec.episode && p.rec.show && Logic.nextEpisode(p.rec.show, p.rec.episode.id))
        b('\u23ED ' + T('Next episode'), function () { var show = p.rec.show, nx = Logic.nextEpisode(show, p.rec.episode.id); saveProgress(false); playEpisode(show, nx); }, 'ctl-next');
      if (p.mode === 'recording' && (p.rec.markers || []).length)
        (p.rec.markers || []).forEach(function (m, i) { b('\u25B6 ' + m.label, function () { playRecording(p.rec, m.byte, Math.max(0, m.at - p.rec.start), 0); }, 'ctl-jump' + i); });
      if (splitHost(p)) splitButtons(b);
    }
    b('\u25A0 ' + T('Stop'), function () { stopVideo(); }, 'ctl-stop');
    return out;
  }

  /** Films, series, recordings: pause or play, with the bar showing it. */
  function togglePause() {
    var p = S.playing; if (!p) return;
    if (comboNoPause()) return;
    if (video.paused) { var r = video.play(); if (r && r.catch) r.catch(function () {}); }
    else { video.pause(); if (p.mode === 'recording') saveProgress(false); }
    var keep = Nav.currentId();
    renderOsd(true);
    if (keep) Nav.refresh(keep);
  }

  /** The channel list over the picture: tabs per group, starting on the group of the channel playing.
   *  mode 'second' (1.34): choose the second screen; with a second screen open: OK changes the screen with the frame.
   *  In both every channel shows whether its server has a stream free (dimmed with the reason when not). */
  function channelList(tabKey, mode) {
    var ov = document.getElementById('overlay'); ov.innerHTML = '';
    var ct = channelTabs(), playing = S.playing && S.playing.group;
    var picking = mode === 'second' || (SPLIT.on && S.playing && S.playing.mode === 'live');
    // the screen OK changes: the second one (choosing it, or it has the frame), else screen 1
    var two = SPLIT.on && SPLIT.g, onSecond = mode === 'second' || (SPLIT.on && SPLIT.sel === 1);
    var keep = !picking ? [] : onSecond ? (playing ? [playing] : []) : (two ? [SPLIT.g] : []);
    var leave = !picking ? null : onSecond ? (two ? SPLIT.g : null) : playing;
    var at = onSecond && two ? SPLIT.g : playing;
    if (tabKey === undefined) tabKey = at ? (at.favorite && S.liveTab === '★' ? '★' : at.group) : S.liveTab;
    var tab = pickTab(ct.tabs, tabKey);
    var layer = h('div', { class: 'chlist layer' + (picking ? ' picking' : '') });
    var list = h('div', { class: 'scroll', style: { left: '4px', right: '4px', top: picking ? '168px' : '118px' } });
    var playingKey = at ? 'cl-' + at.key : null;
    lazyFill(list, (ct.by[tab] || []).map(function (g) { return { g: g, id: 'cl-' + g.key }; }), function (e) {
      var g = e.g, nn = nowFor(g);
      var row = h('div', { class: 'ch f' + (picking ? ' av-item' : ''), 'data-id': 'cl-' + g.key, 'data-autofocus': at === g ? true : null,
        onclick: function () {
          if (!picking) { ov.innerHTML = ''; playLive(g); return; }
          avChoose(row, function (gg, a) { clPicked(gg, a, onSecond, leave); });
        } },
        h('div', { class: 'num', text: g.number }), h('div', { class: 'grow' }, h('div', { class: 'name ellipsis' }, g.name, picking ? groupBadge(g, twoServers()) : groupBadge(g)),
          nn && nn.now ? h('div', { class: 'now ellipsis', text: nn.now.title }) : null,
          picking ? avLine() : null));
      if (picking) row._av = { g: g, keep: keep, leave: leave };
      if (picking) avPaintItem(row);
      return row;
    }, playingKey);
    // 1.35: choosing the second screen: a Recordings tab first (from disk, no stream needed)
    var shown = picking && onSecond ? [{ key: '\u23FA', label: '\u23FA ' + T('Recordings') }].concat(ct.tabs) : ct.tabs;
    layer.appendChild(groupTabs('ct-', shown, tab, function (key) {
      if (key === '\u23FA') { ov.innerHTML = ''; avStop(); pickSecond('rec'); return; }
      channelList(key, mode); Nav.refresh(Nav.currentId());
    }));
    if (picking) {
      layer.appendChild(h('div', { class: 'av-head sub cl-head', text: AV.st ? freeNowText(AV.st, keep) : T('Checking the streams…') }));
      layer._keep = keep;
    }
    layer.appendChild(list);
    ov.appendChild(layer);
    Nav.refresh();
    if (picking) avWatch(function () { return avPaint(layer); });
  }
  /** OK on a channel in the list while choosing a screen: open it there, or (cannot play) offer the match info. */
  function clPicked(g, a, onSecond, leave) {
    var ov = document.getElementById('overlay');
    if (a && !a.ok) {
      var m = Logic.matchForChannel(dayLeagues(), g.ids, now());
      if (m || onSecond) {
        ov.innerHTML = ''; avStop();
        dialog(T('Second screen'), [h('p', { text: availText(a, AV.st) + (onSecond ? ' \u00B7 ' + T('Choose a recording instead') : '') })], [
          m ? btn('⚽ ' + T('Match info instead'), function () { closeDialog(); openPanel(m.id); }, 'primary', 'sp2-info') : null,
          onSecond ? recInsteadBtn(!m) : null,
          btn(T('Close'), closeDialog, null, 'sp2-close')]);
      }
      return;
    }
    if (a && (a.why === 'current' || a.why === 'same')) { ov.innerHTML = ''; avStop(); return; }
    ov.innerHTML = ''; avStop();
    if (!onSecond) { playLive(g); return; }
    var m2 = Logic.matchForChannel(dayLeagues(), g.ids, now());
    openSecond([g], m2 ? m2.id : null, false, leave, g.ids);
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
        var actions = [btn(T('Let it record'), closeDialog, null, null, true)];
        if (g) actions.push(btn(T('Watch & record'), function () { closeDialog(); playLive(g); S.followId = u.id; }, 'primary'));
        if (u.can_cancel || (!u.id && u.rule)) actions.push(btn(T('Cancel recording'), function () { closeDialog(); cancel(u); }, 'danger'));
        dialog(T('Recording at ') + fmtTime(u.start), [h('div', { style: { fontSize: '34px' }, text: u.title }), h('div', { class: 'sub', text: u.channel || '' }),
          h('p', { class: 'sub', text: T('The recording takes the stream when it starts. On the channel you are watching it shares the stream; on another channel, Watch & record switches to the recording.') })], actions);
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
    S.watchHours = Logic.addHourWatch(S.watchHours || store.get('watchHours', {}), p.group.key, 30, now());
    store.set('watchHours', S.watchHours);
  }, 30000);
  setInterval(function () { if (S.token) { loadUpcoming(); loadNowNext(); loadReminders(); if (S.view === 'recordings') loadLibrary(); } }, 60000);
  // the rest now and then: usually "304, nothing changed"
  setInterval(function () { if (S.token) { loadChannels(); loadLibrary(); loadFilms(); loadRadio(); loadAdult(); } }, 15 * 60000);

  // --- the clock (top right on every screen, and in the player bar) -------------------------------------------
  // Elements with class "clock-t" show the local time (HH:MM, 24 h); updated on the minute.
  function clockEl(cls, until, word) {
    var el = h('div', { class: cls + ' clock-t', 'data-until': until ? String(Math.round(until)) : null, 'data-word': until ? word || 'until' : null });
    el.textContent = clockText(el);
    return el;
  }
  function clockText(el) {
    var u = Number(el.getAttribute('data-until') || 0);
    return Logic.clockText(new Date()) + (u ? ' · ' + (el.getAttribute('data-word') || 'until') + ' ' + fmtTime(u) : '');
  }
  var clockTimer = null;
  function tickClock() {
    var all = document.querySelectorAll('.clock-t');
    for (var i = 0; i < all.length; i++) all[i].textContent = clockText(all[i]);
    clearTimeout(clockTimer);
    clockTimer = setTimeout(tickClock, 60000 - (Date.now() % 60000) + 50);      // just after the next minute starts
  }
  tickClock();

  // --- search everything (channels, guide, films, series, radio): GET /search ------------------------------------
  function searchView() {
    var input = h('input', { type: 'text', value: S.searchQ, placeholder: 'PSV, Formule 1, The Godfather, Qmusic…', 'data-id': 'search-in', class: 'f big-in', 'data-autofocus': true });
    input.addEventListener('change', function () { runSearch(input.value); });
    input.addEventListener('keydown', function (e) { if (e.keyCode === 13) { runSearch(input.value); input.blur(); } });
    var list = h('div', { class: 'scroll', style: { top: '300px' } }), R = S.searchRes, t = now();
    if (S.searchQ.length < 2) list.appendChild(h('div', { class: 'sub', text: T('Type at least 2 letters and press OK: channels, the guide (7 days), films, series and radio are searched') }));
    else if (!R) list.appendChild(h('div', { class: 'sub', text: T('Searching…') }));
    else {
      var any = false;
      var part = function (title, items, build, wrap) {
        if (!items || !items.length) return;
        any = true;
        list.appendChild(h('div', { class: 'section', text: title }));
        list.appendChild(wrap ? h('div', { class: wrap }, items.map(build)) : h('div', null, items.map(build)));
      };
      part(T('Channels'), R.channels, function (c) {
        var g = groupOf(c.channel_id), nn = g ? nowFor(g) : null;
        return h('div', { class: 'prog f', 'data-id': 'sc-' + c.channel_id, onclick: function () { if (g) playLive(g, g.variants.filter(function (v) { return v.id === c.channel_id; })[0]); else toast(T('This channel is not in your channel list')); } },
          h('div', { class: 'grow ellipsis', text: c.name }), nn && nn.now ? h('div', { class: 'sub ellipsis', style: { maxWidth: '700px' }, text: nn.now.title }) : null);
      });
      part(T('Guide'), R.programmes, function (p) { return programmeRow(p, groupOf(p.channel_id), true, t); });
      part(T('Films'), R.films, function (x) {
        var f = (S.films || []).filter(function (y) { return y.id === x.id; })[0] ||
          filmOf({ id: x.id, kind: x.vod ? 'provider' : 'films', title: x.title, year: x.year, poster: x.poster, vod: x.vod, state: 'ready' });
        return filmCard(f);
      }, 'posters');
      part(T('Series'), (R.series || []).map(function (x) { return seriesById(x.id) || { id: x.id, title: x.title, year: x.year, poster: x.poster, seasons: [] }; }), seriesCard, 'posters');
      part(T('Radio'), R.radio, function (x) {
        var st = (S.stations || []).filter(function (y) { return y.id === x.id; })[0] || x;
        return h('div', { class: 'station f', 'data-id': 'sr-' + x.id, onclick: function () { if (st.stream_url) { S.radioBack = 'search'; playRadio(st); } } },
          stationLogo(st), h('div', { class: 'st-name ellipsis', text: st.name }));
      }, 'stations');
      if (!any) list.appendChild(h('div', { class: 'sub', text: T('Nothing found for "') + S.searchQ + '"' }));
    }
    return [h('div', { class: 'title', text: T('Search') }),
      h('div', { class: 'row', style: { width: '1300px' } }, h('div', { class: 'grow' }, input), btn(T('Search'), function () { runSearch(input.value); }, 'primary', 'search-go')), list];
  }
  function runSearch(q) {
    S.searchQ = String(q || '').trim(); S.searchRes = null; render();
    if (S.searchQ.length < 2) return;
    var asked = S.searchQ;
    guard('GET', '/search?q=' + encodeURIComponent(asked)).then(function (r) {
      if (S.searchQ !== asked) return;
      S.searchRes = r || { channels: [], programmes: [], films: [], series: [], radio: [] };
      if (S.view === 'search' && !S.playing) { render(); Nav.refresh('search-go'); }
    });
  }

  // --- Ask Berrie (POST /assistant, app/assistant.py): a question in words; the answer, and buttons for what it
  // offers (record, remind, play). The server only looks things up; a button does the thing, like anywhere else.
  function askView() {
    var title = h('div', { class: 'title', text: T('Ask Berrie') });
    // an earlier conversation of this profile: go on with it, or start again
    if (S.askLog.length && !S.askChosen) {
      var last = S.askLog[S.askLog.length - 1];
      return [title, h('div', { class: 'sub', style: { marginBottom: '30px' }, text: T('Last question: ') + '“' + last.q + '”' }),
        h('div', { class: 'tabs' },
          btn(T('▶ Continue the conversation'), function () { S.askChosen = true; render(); Nav.refresh('ask-in'); }, 'primary', 'ask-continue', true),
          btn(T('✚ Start a new conversation'), function () { askNew(); }, '', 'ask-new'))];
    }
    var input = h('input', { class: 'f big-in', type: 'text', value: '', placeholder: T('“What is on tonight for the kids?” · “Record PSV”'), 'data-id': 'ask-in', 'data-autofocus': !S.askLog.length || null });
    var go = function () { var q = input.value.trim(); if (!q) return; input.value = ''; input.blur(); askBerrie(q); };
    input.addEventListener('keydown', function (e) { if (e.keyCode === 13) go(); });
    var list = h('div', { class: 'scroll', style: { top: '320px' } });
    if (!S.askLog.length) list.appendChild(h('div', { class: 'sub', text: T('Berrie looks things up in the guide, films, series, radio and recordings. Nothing is recorded or played until you press its button.') }));
    S.askLog.slice().reverse().forEach(function (x, i) {
      list.appendChild(h('div', { class: 'ask-q', text: x.q }));
      list.appendChild(h('div', { class: 'ask-a' + (x.error ? ' err' : ''), text: x.busy ? T('Berrie is thinking…') : x.error || x.reply || '…' }));
      if (x.actions && x.actions.length) list.appendChild(h('div', { class: 'tabs ask-actions' }, x.actions.map(function (a, j) { return askButton(a, i + '-' + j); })));
    });
    return [title,
      h('div', { class: 'row ask-row' }, h('div', { class: 'grow' }, input), btn(T('Ask'), go, 'primary', 'ask-go'),
        S.askLog.length ? btn(T('✚ New'), function () { askNew(); }, '', 'ask-new') : null), list];
  }
  function askNew() {
    S.askLog = []; S.askChosen = true; store.set('askLog', []);
    render(); Nav.refresh('ask-in');
  }
  /** Kept per profile on this TV (the answers, not the "thinking" ones). */
  function askSave() {
    store.set('askLog', S.askLog.filter(function (x) { return !x.busy; }).map(function (x) {
      return { q: x.q, reply: x.reply || '', error: x.error || '', actions: x.actions || [] };
    }));
  }
  function askButton(a, id) {
    var when = a.start ? ' · ' + fmtDay(a.start) + ' ' + fmtTime(a.start) : '';
    if (a.kind === 'record') return btn(T('● Record') + ': ' + a.title + when, function () { recordItem({ program_id: a.program_id, title: a.title }); }, null, 'ask-' + id);
    if (a.kind === 'remind') return btn(T('🔔 Remind me') + ': ' + a.title + when, function () {
      api('POST', '/reminders', { program_id: a.program_id }).then(function () { loadReminders(); toast(T('Berrie TV reminds you 2 minutes before ') + a.title + T(' starts')); }, function (e) { toast(e.message); });
    }, null, 'ask-' + id);
    if (a.kind === 'play') return btn('▶ ' + a.title, function () { askPlay(a); }, 'primary', 'ask-' + id);
    return null;
  }
  function askPlay(a) {
    var id = a.id;
    if (a.what === 'channel') playItem({ kind: 'live', channel_id: +id }, 0);
    else if (a.what === 'film') playItem(a.vod ? { kind: 'provider', vod: a.vod, title: a.title } : { kind: 'film', film_id: id }, 0);
    else if (a.what === 'recording') playItem({ kind: 'recording', recording_id: +id }, 0);
    else if (a.what === 'radio') playItem({ kind: 'radio', station_id: +id }, 0);
    else if (a.what === 'series') { var sh = seriesById(id) || seriesById(+id); if (sh) openShow(sh); else toast(T('This series is not in the list')); }
  }
  function askBerrie(q) {
    var entry = { q: q, busy: true };
    S.askChosen = true;
    var history = [];
    S.askLog.slice(-4).forEach(function (x) { if (x.reply) history.push({ role: 'user', content: x.q }, { role: 'assistant', content: x.reply }); });
    S.askLog.push(entry); S.askLog = S.askLog.slice(-10);
    render(); Nav.refresh('ask-go');
    api('POST', '/assistant', { message: q, history: history, lang: T.lang() }).then(function (r) {
      entry.busy = false; entry.reply = (r && r.reply) || ''; entry.actions = (r && r.actions) || [];
      if (!entry.reply && !entry.actions.length) entry.error = T('Berrie has no answer to that');
    }, function (e) { entry.busy = false; entry.error = T(e.message || 'The assistant could not answer right now'); })
      .then(function () { askSave(); if (S.view === 'ask' && !S.playing) { render(); Nav.refresh(entry.actions && entry.actions.length ? 'ask-0-0' : 'ask-go'); } });
  }

  // --- details & trailer (GET /details): films (home and provider) and series -------------------------------------
  function openDetails(src) {
    S.detailsBack = S.view === 'details' && S.detailsBack ? S.detailsBack : { view: S.view, focus: Nav.currentId() };
    S.details = { src: src, data: null, loading: true };
    S.view = 'details'; render(); Nav.refresh();
    var f = src.film, q = src.show ? 'show=' + encodeURIComponent(src.show.id) : f.vod ? 'vod=' + f.vod : 'film=' + encodeURIComponent(f.id);
    var D = S.details;
    api('GET', '/details?' + q).then(function (d) { D.data = d; }, function () { /* not known: what the list knows */ })
      .then(function () { D.loading = false; if (S.details === D && S.view === 'details' && !S.playing) { var keep = Nav.currentId(); render(); Nav.refresh(keep); } });
  }
  function closeDetails() {
    var b = S.detailsBack || { view: 'films' };
    S.details = null; S.detailsBack = null; S.view = b.view; render(); Nav.refresh(b.focus);
  }
  function playDetailsFilm(f, pos) {
    if (f.vod) playRecording(f, 0, 0, pos || 0);
    else if (pos) playFrom(f, pos);
    else playRecording(f, 0, 0, 0);
  }
  function filmCastItem(f) { return f.vod ? { kind: 'provider', vod: f.vod } : { kind: 'film', film_id: f.id }; }
  // --- Berrie picks: 10 films a round; like / don't like / don't know; the next 10 from the answers (app/taste.py) ---
  function loadPicks() {
    S.picks = { loading: true, cards: [], i: 0, round: { like: 0, dislike: 0, unknown: 0 }, done: [] };
    if (S.view === 'picks') render();
    api('GET', '/taste?lang=' + T.lang()).then(function (r) {
      if (!S.picks) return;
      S.picks.loading = false; S.picks.cards = r.cards || []; S.picks.counts = r.counts || {}; S.picks.taste = r.taste || {};
      S.picks.available = r.available; S.picks.readyAt = r.ready_at || 20; S.picks.theme = r.theme || null; S.picks.steer = r.steer || {};
      if (S.view === 'picks' && !S.playing) { render(); Nav.refresh('pk-like'); }
    }, function (e) {
      if (!S.picks) return;
      S.picks.loading = false; S.picks.error = e.message;
      if (S.view === 'picks' && !S.playing) render();
    });
  }
  function openPicks() { S.view = 'picks'; if (!S.picks || S.picks.error) loadPicks(); render(); Nav.refresh('pk-like'); }
  function picksCard() { var P = S.picks; return P && !P.loading && P.cards[P.i] || null; }
  function pickVote(v) {
    var P = S.picks, c = picksCard(); if (!c) return;
    P.round[v]++; P.done.push({ id: c.id, v: v, ask: c.ask, key: c.key }); P.i++;
    // a question card (actors, genres, languages, decades: app/taste_ask.py) goes into the steering
    if (c.ask) api('PUT', '/taste/ask/' + c.ask + '/' + encodeURIComponent(c.key), { vote: v, title: c.title }).then(function (r) { if (r && r.steer) P.steer = r.steer; },
      function (e) { toast(e.message); });
    else api('PUT', '/taste/' + c.id, { vote: v }).then(function (r) { if (r && r.counts) { P.counts = r.counts; if (S.view === 'picks' && !S.playing && !picksCard()) render(); } },
      function (e) { toast(e.message); });
    render(); Nav.refresh(picksCard() ? 'pk-like' : 'pk-next');
  }
  function pickUndo() {
    var P = S.picks, last = P && P.done.pop(); if (!last) return;
    P.i--; P.round[last.v]--;
    if (last.ask) api('DELETE', '/taste/ask/' + last.ask + '/' + encodeURIComponent(last.key)).then(function (r) { if (r && r.steer) P.steer = r.steer; }, function () {});
    else api('DELETE', '/taste/' + last.id).then(function (r) { if (r && r.counts) P.counts = r.counts; }, function () {});
    render(); Nav.refresh('pk-like');
  }
  var PICK_WORDS = { like: '👍', superlike: '⭐', dislike: '👎', unknown: '🤷' };
  /** "You told Berrie: more Comedy · less Horror · 1990– · Jim Carrey" (said on the phone or the desktop). */
  function steerLine(st) {
    if (!st || !st.on) return null;
    var pp = st.people || [];
    var parts = [st.more && st.more.length ? T('more ') + st.more.join(', ') : '', st.less && st.less.length ? T('less ') + st.less.join(', ') : '',
      st.years || '', pp.length > 4 ? pp.slice(0, 4).join(', ') + ' +' + (pp.length - 4) : pp.join(', '),
      (st.languages || []).join(', '), (st.decades || []).join(', ')].filter(Boolean);
    return h('div', { class: 'sub ellipsis', text: T('You told Berrie: ') + parts.join(' · ') });
  }
  function picksView() {
    var P = S.picks, title = h('div', { class: 'title', text: T('Berrie picks') });
    if (!P || P.loading) return [title, h('div', { class: 'sub', text: T('Berrie is choosing 10 films for you…') })];
    if (P.error) return [title, h('div', { class: 'sub', text: P.error }), h('div', { class: 'tabs' }, btn(T('Try again'), loadPicks, 'primary', 'pk-next', true))];
    if (!P.available) return [title, h('div', { class: 'sub', text: T('Berrie has no films to choose from yet: a TMDB key is needed on the website (Media). Try again later.') })];
    var c = picksCard(), n = P.counts || {};
    var total = (n.like || 0) + (n.dislike || 0);
    var known = n.ready ? T('Berrie knows your taste: your suggestions on Today use it.')
      : T('Berrie knows your taste after ') + (P.readyAt || 20) + T(' likes or dislikes. So far: ') + total;
    if (!c) {                                    // the round is done
      var t = P.taste || {};
      return [title,
        h('div', { class: 'pk-done' },
          h('div', { class: 'd-title', text: T('Round done!') }),
          h('div', { class: 'pk-score', text: '👍 ' + P.round.like + '   👎 ' + P.round.dislike + '   🤷 ' + P.round.unknown }),
          t.likes && t.likes.length ? h('div', { class: 'sub', text: T('Berrie thinks you like: ') + t.likes.join(', ') }) : null,
          t.dislikes && t.dislikes.length ? h('div', { class: 'sub', text: T('…and not so much: ') + t.dislikes.join(', ') }) : null,
          h('div', { class: 'sub pk-known', text: known }),
          steerLine(P.steer),
          h('div', { class: 'd-actions' },
            btn(T('▶ Next 10'), loadPicks, 'primary', 'pk-next', true),
            P.done.length ? btn(T('↶ Back'), pickUndo, null, 'pk-undo') : null,
            btn(T('Today'), function () { openToday(); }, null, 'pk-today'),
            btn(T('Start again'), function () {
              dialog(T('Start again?'), h('p', { text: T('Forget all your answers and start again?') }), [
                btn(T('Start again'), function () {
                  closeDialog();
                  api('DELETE', '/taste').then(function () { loadPicks(); }, function (e) { toast(e.message); });
                }, 'primary', 'pk-reset-yes'),
                btn(T('Cancel'), closeDialog, null, 'pk-reset-no', true)]);
            }, null, 'pk-reset')))];
    }
    var facts = [c.year, c.runtime ? fmtDur(c.runtime * 60) : '', c.rating ? '★ ' + c.rating : '', c.age != null ? c.age + '+' : '',
      (c.genres || []).join(', ')].filter(Boolean).join(' · ');
    var actions = [
      c.ask ? null : btn('⭐ ' + T('Super like'), function () { pickVote('superlike'); }, null, 'pk-superlike', true),
      btn('👍 ' + (c.ask ? T('Yes, more of this') : T('Like it')), function () { pickVote('like'); }, 'primary', 'pk-like', true),
      btn('🤷 ' + (c.ask ? T('No opinion') : T("Don't know it")), function () { pickVote('unknown'); }, null, 'pk-unknown'),
      btn('👎 ' + (c.ask ? T('Less of this') : T("Don't like it")), function () { pickVote('dislike'); }, null, 'pk-dislike'),
      c.trailer ? btn('▶ ' + T('Trailer'), function () { playTrailer({ youtube: c.trailer, url: c.trailer_url }); }, null, 'pk-trailer') : null,
      c.vod ? btn('▶ ' + T('Watch'), function () { playItem({ kind: 'provider', vod: c.vod, title: c.title }, 0); }, null, 'pk-watch') : null,
      P.done.length ? btn('↶', pickUndo, null, 'pk-undo') : null];
    return [c.backdrop ? h('div', { class: 'pk-backdrop' }, posterImg(c.backdrop)) : null,
      h('div', { class: 'row pk-head' }, h('div', { class: 'title grow', text: T('Berrie picks') }),
        h('div', { class: 'pk-count', text: (P.i + 1) + ' / ' + P.cards.length }),
        h('div', { class: 'pk-sofar', text: '⭐ ' + (n.superlike || 0) + '  👍 ' + (n.like || 0) + '  👎 ' + (n.dislike || 0) + '  🤷 ' + (n.unknown || 0) })),
      P.theme && P.theme.label ? h('div', { class: 'pk-theme', text: P.theme.label }) : null,
      steerLine(P.steer),
      h('div', { class: 'details pk-card' },
        h('div', { class: 'poster big' }, h('div', { class: 'poster-none', text: c.title }), c.poster ? posterImg(c.poster) : null),
        h('div', { class: 'grow d-body' },
          h('div', { class: 'd-title ellipsis', text: c.title }),
          c.original_title && c.original_title !== c.title ? h('div', { class: 'sub ellipsis', text: c.original_title }) : null,
          h('div', { class: 'sub', text: facts }),
          c.director ? h('div', { class: 'sub ellipsis', text: T('Director: ') + c.director }) : null,
          c.cast && c.cast.length ? h('div', { class: 'sub ellipsis', text: T('With ') + c.cast.join(', ') }) : null,
          c.tagline ? h('div', { class: 'pk-tagline ellipsis', text: '“' + c.tagline + '”' }) : null,
          h('div', { class: 'overview d-overview', text: c.overview || '' }),
          h('div', { class: 'd-actions' }, actions),
          h('div', { class: 'sub pk-keys', text: T('Remote: GREEN like · YELLOW don\'t know · RED don\'t like') })))];
  }

  // --- Sport (app/sport.py): the matches per league and day, the live table, a page per match ----------------------
  // The scores are hidden until "Show scores" (per profile); so are the goals, the stats, the commentary and the live
  // table, they give the score away.
  function loadSport(date, quiet) {
    var P = S.sport;
    if (!quiet) { P.loading = true; if (S.view === 'sport') render(); }
    return api('GET', '/sport/day?' + (date ? 'date=' + date + '&' : '') + (P.all ? 'all=1' : 'all=0')).then(function (r) {
      P.loading = false; P.day = r; P.date = r.date; P.error = null;
      if (S.view === 'sport' && !S.playing && !P.sub) { render(); if (!quiet) Nav.refresh('sp-day-' + r.date); }
    }, function (e) { P.loading = false; P.error = e.message; if (S.view === 'sport' && !S.playing) render(); });
  }
  function openSportMatch(m) {
    var P = S.sport; S.view = 'sport'; P.sub = 'match'; P.matchId = m.id; P.match = null; P.matchStub = m; P.keepHidden = !!m.spoiler;
    render(); Nav.refresh('sm-back');
    loadSportMatch(false);
  }
  function loadSportMatch(quiet) {
    var P = S.sport, id = P.matchId;
    return api('GET', '/sport/match/' + id + '?lang=' + T.lang()).then(function (r) {
      if (P.matchId !== id) return;
      if (!quiet) P.keepHidden = !!(r && (r.was_spoiler || r.spoiler));   // just revealed: still hidden on this page until asked
      P.match = r;
      if (S.view === 'sport' && P.sub === 'match' && !S.playing) { var keep = Nav.currentId(); render(); Nav.refresh(quiet ? keep : 'sm-watch'); }
    }, function (e) { if (!quiet) toast(e.message); });
  }
  function openSportTable(league, name) {
    var P = S.sport; S.view = 'sport'; P.sub = 'table'; P.league = league; P.leagueName = name; P.table = null;
    render(); Nav.refresh('st-back');
    api('GET', '/sport/table/' + encodeURIComponent(league)).then(function (r) {
      if (P.league !== league) return;
      P.table = r; if (S.view === 'sport' && P.sub === 'table' && !S.playing) { render(); Nav.refresh('st-back'); }
    }, function (e) { toast(e.message); });
  }
  function toggleScores() {
    S.showScores = !S.showScores; store.set('showScores', S.showScores);
    if (S.sport) S.sport.keepHidden = false;
    var keep = Nav.currentId(); render(); Nav.refresh(keep);
  }
  function scoresButton(id) {
    return btn(S.showScores ? '🙈 ' + T('Hide scores') : '👁 ' + T('Show scores'), toggleScores, S.showScores ? 'on' : '', id || 'sp-scores');
  }
  // every 30 s while something is live: the clock, the score, the table
  setInterval(function () {
    var P = S.sport; if (!P || S.view !== 'sport' || S.playing || document.querySelector('#overlay .scrim')) return;
    if (P.sub === 'match' && P.match && P.match.state === 'in') loadSportMatch(true);
    else if (!P.sub && P.day && P.day.leagues.some(function (l) { return l.live; })) loadSport(P.date, true);
    else if (P.sub === 'table' && P.table && P.table.live_matches) openSportTableQuiet();
  }, 30000);
  function openSportTableQuiet() {
    var P = S.sport, league = P.league;
    api('GET', '/sport/table/' + encodeURIComponent(league)).then(function (r) {
      if (P.league === league && P.sub === 'table' && S.view === 'sport' && !S.playing) { P.table = r; var keep = Nav.currentId(); render(); Nav.refresh(keep); }
    }, function () {});
  }
  function sportDayName(iso, todayIso) {
    var d = new Date(iso + 'T12:00:00'), t = new Date(todayIso + 'T12:00:00');
    var diff = Math.round((d - t) / 86400000);
    if (diff === 0) return T('Today');
    if (diff === -1) return T('Yesterday');
    if (diff === 1) return T('Tomorrow');
    return d.toLocaleDateString(T.locale(), { weekday: 'short', day: 'numeric' });
  }
  function teamLogo(t, cls) { return h('div', { class: 'sp-crest' + (cls ? ' ' + cls : '') }, t.logo ? h('img', { src: t.logo }) : h('span', { text: (t.short || t.name || '?').slice(0, 3) })); }
  /** "20:45", "● 67'" or "FT" (the clock is no spoiler, the score is). */
  function matchClock(m) {
    if (m.state === 'in') return h('span', { class: 'sp-live', text: '● ' + (m.clock || T('LIVE')) });
    if (m.state === 'post') return h('span', { class: 'sp-ft', text: m.status || T('FT') });
    if (/postp|cancel|susp/i.test(m.status || '')) return h('span', { class: 'sp-ft', text: m.status });
    return h('span', { class: 'sp-ko', text: fmtTime(m.kickoff) });
  }
  /** The score of this match is not shown: scores hidden, or a recording of it not watched yet (spoiler). */
  function scoreHidden(m) { return Logic.scoreHidden(m, S.showScores); }
  function scoreText(m, hide) {
    if (m.state === 'pre' || m.home.score == null) return T('vs');
    return hide || scoreHidden(m) ? '? – ?' : m.home.score + ' – ' + m.away.score;
  }
  /** ⭐ a followed team plays; 🎞 recorded and not watched yet (no spoilers). */
  function mineMark(m) { return m.mine ? h('span', { class: 'sp-mine', text: '⭐' }) : null; }
  function spoilerMark(m) { return m.spoiler ? h('span', { class: 'sp-spoiler', text: '🎞 ' + T('Recorded · no spoilers') }) : null; }
  /** A match in a league row (Today) */
  function gameCard(m) {
    return h('div', { class: 'tcard game f' + (m.state === 'in' ? ' live' : ''), 'data-id': 'g-' + m.id, onclick: function () { openSportMatch(m); } },
      h('div', { class: 'row' }, mineMark(m), matchClock(m), h('div', { class: 'grow' }), m.spoiler ? spoilerMark(m) : recMark(m)),
      h('div', { class: 'g-teams' },
        h('div', { class: 'g-team' }, teamLogo(m.home), h('div', { class: 'ellipsis', text: m.home.name })),
        h('div', { class: 'g-score' + (scoreHidden(m) ? ' hidden' : ''), text: scoreText(m) }),
        h('div', { class: 'g-team' }, teamLogo(m.away), h('div', { class: 'ellipsis', text: m.away.name }))),
      h('div', { class: 'sub ellipsis', text: m.channels && m.channels.length ? '📺 ' + matchChannels(m) : T('Not in your channels') }));
  }
  /** Today: "Games of today", one row per league; the scores button with them. */
  function gamesBlock(list, leagues) {
    if (!leagues || !leagues.length) return;
    list.appendChild(h('div', { class: 'row sp-head' }, h('div', { class: 'section grow', text: T('Games of today') }),
      scoresButton('tg-scores'), btn('⚽ ' + T('All sport'), function () { S.view = 'sport'; S.sport.sub = null; loadSport(null); }, null, 'tg-sport')));
    leagues.forEach(function (lg) {
      list.appendChild(h('div', { class: 'row sp-league' }, lg.logo ? h('img', { class: 'sp-lglogo', src: lg.logo }) : null,
        h('div', { class: 'grow', text: lg.name + (lg.live ? '  ·  ● ' + lg.live + ' ' + T('live') : '') })));
      var cards = Logic.mineFirst(lg.matches).map(gameCard);
      if (lg.table) cards.push(h('div', { class: 'tcard game-table f', 'data-id': 'gt-' + lg.id, onclick: function () { S.view = 'sport'; openSportTable(lg.id, lg.name); } },
        h('div', { class: 'gt-ic', text: '📊' }), h('div', { text: lg.live ? T('Live table') : T('Table') })));
      list.appendChild(h('div', { class: 'trow', 'data-scroll': true, 'data-row': 'g-' + lg.id }, cards));
    });
  }
  function sportView() {
    var P = S.sport;
    if (P.sub === 'match') return sportMatchView();
    if (P.sub === 'table') return sportTableView();
    if (P.sub === 'teams') return sportTeamsView();
    var head = h('div', { class: 'row' }, h('div', { class: 'title grow', text: T('Sport') }), scoresButton(),
      btn(P.all ? T('My competitions') : T('All competitions'), function () { P.all = !P.all; loadSport(P.date); }, P.all ? 'on' : '', 'sp-all'));
    if (!P.day) return [head, h('div', { class: 'sub', text: P.error || T('Loading…') })];
    var D = P.day;
    var days = h('div', { class: 'tabs sp-days' }, D.days.map(function (d) {
      return btn(sportDayName(d.date, D.today) + (d.count ? ' · ' + d.count : ''), function () { loadSport(d.date); },
        d.date === D.date ? 'on' : '', 'sp-day-' + d.date, d.date === D.date);
    }));
    var list = h('div', { class: 'scroll sp-list', style: { top: '250px' } });
    list.appendChild(myTeamsBlock());
    if (!D.leagues.length) list.appendChild(h('div', { class: 'sub', text: P.loading ? T('Loading…') : T('No matches of your competitions on this day') }));
    D.leagues.forEach(function (lg) {
      list.appendChild(h('div', { class: 'row sp-league' }, lg.logo ? h('img', { class: 'sp-lglogo', src: lg.logo }) : null,
        h('div', { class: 'grow', text: lg.name + (lg.live ? '  ·  ● ' + lg.live + ' ' + T('live') : '') }),
        lg.table ? btn('📊 ' + (lg.live ? T('Live table') : T('Table')), function () { openSportTable(lg.id, lg.name); }, null, 'sp-t-' + lg.id) : null));
      Logic.mineFirst(lg.matches).forEach(function (m) {
        list.appendChild(h('div', { class: 'sp-row f' + (m.state === 'in' ? ' live' : '') + (m.mine ? ' mine' : ''), 'data-id': 'sp-' + m.id, onclick: function () { openSportMatch(m); } },
          h('div', { class: 'sp-when' }, mineMark(m), matchClock(m)),
          h('div', { class: 'sp-side home' }, h('span', { class: 'ellipsis', text: m.home.name }), teamLogo(m.home, 'small')),
          h('div', { class: 'sp-mid' + (scoreHidden(m) ? ' hidden' : ''), text: scoreText(m) }),
          h('div', { class: 'sp-side away' }, teamLogo(m.away, 'small'), h('span', { class: 'ellipsis', text: m.away.name })),
          h('div', { class: 'sp-ch ellipsis', text: m.channels && m.channels.length ? '📺 ' + matchChannels(m) : '' }),
          m.spoiler ? spoilerMark(m) : recMark(m)));
      });
    });
    return [head, days, list];
  }
  /** The table; with the scores hidden a live table is shown as it was before the live matches. */
  function sportTableView() {
    var P = S.sport, t = P.table;
    var head = h('div', { class: 'row' }, h('div', { class: 'title grow', text: (P.leagueName || '') + ' · ' + T('Table') }),
      t && t.live ? h('span', { class: 'sp-live big', text: '● ' + T('LIVE') }) : null, t && t.spoiler ? null : scoresButton('st-scores'),
      btn(T('◀ Back'), function () { P.sub = null; render(); Nav.refresh('sp-t-' + P.league); }, null, 'st-back', true));
    if (!t) return [head, h('div', { class: 'sub', text: T('Loading…') })];
    var showLive = t.live && S.showScores && !t.spoiler;
    var list = h('div', { class: 'scroll', style: { top: '140px' } });
    if (t.spoiler) list.appendChild(h('div', { class: 'sub sp-spoiler-note', style: { margin: '0 0 12px 8px' }, text: '🎞 ' + T('You recorded a match in this table and have not watched it yet') }));
    if (t.live && !showLive && !t.spoiler) list.appendChild(h('div', { class: 'sub', style: { margin: '0 0 12px 8px' }, text: T('Matches are being played: this is the table before them. Show scores for the live table.') }));
    (t.groups || []).forEach(function (g, gi) {
      if (g.name && t.groups.length > 1) list.appendChild(h('div', { class: 'section', text: g.name }));
      list.appendChild(h('div', { class: 'st-row st-headrow' }, ['#', '', T('Team'), T('P'), T('W'), T('D'), T('L'), T('Goals'), '+/-', T('Pts'), showLive ? T('Now') : ''].map(function (x, i) {
        return h('div', { class: 'st-c c' + i, text: x }); })));
      Logic.tableAsShown(g.rows, showLive).forEach(function (r, i) {
        var z = r.zone && r.zone.color;
        list.appendChild(h('div', { class: 'st-row f' + (r.live && showLive ? ' live' : ''), 'data-id': 'st-' + gi + '-' + i },
          h('div', { class: 'st-c c0', style: z ? { borderLeft: '6px solid ' + z } : {}, text: String(r.rank) }),
          h('div', { class: 'st-c c1' }, r.logo ? h('img', { src: r.logo }) : null),
          h('div', { class: 'st-c c2 ellipsis', text: r.team }),
          h('div', { class: 'st-c c3', text: String(r.played) }), h('div', { class: 'st-c c4', text: String(r.won) }),
          h('div', { class: 'st-c c5', text: String(r.drawn) }), h('div', { class: 'st-c c6', text: String(r.lost) }),
          h('div', { class: 'st-c c7', text: r.gf + ':' + r.ga }), h('div', { class: 'st-c c8', text: (r.gd > 0 ? '+' : '') + r.gd }),
          h('div', { class: 'st-c c9', text: String(r.points) }),
          h('div', { class: 'st-c c10' }, showLive && r.live ? [h('span', { class: 'st-now ' + r.live.result, text: r.live.score }),
            r.move ? h('span', { class: 'st-move ' + (r.move > 0 ? 'up' : 'down'), text: (r.move > 0 ? '▲' : '▼') + Math.abs(r.move) }) : null] : null)));
      });
      var zones = []; g.rows.forEach(function (r) { if (r.zone && r.zone.label && !zones.some(function (z) { return z.label === r.zone.label; })) zones.push(r.zone); });
      if (zones.length) list.appendChild(h('div', { class: 'st-zones' }, zones.map(function (z) {
        return h('span', { class: 'st-zone' }, h('i', { style: { background: z.color } }), z.label); })));
    });
    return [head, list];
  }
  function statBar(st) {
    var tot = (+st.home) + (+st.away) || 1, hp = Math.round(100 * st.home / tot);
    var unit = st.pct ? '%' : '';
    return h('div', { class: 'sm-stat' }, h('div', { class: 'row' }, h('b', { text: st.home + unit }), h('div', { class: 'grow sm-stat-l', text: T(st.label) }), h('b', { text: st.away + unit })),
      h('div', { class: 'sm-bar' }, h('i', { class: 'h', style: { width: hp + '%' } }), h('i', { class: 'a', style: { width: (100 - hp) + '%' } })));
  }
  var EVENT_ICONS = { goal: '⚽', own_goal: '⚽', penalty: '⚽', penalty_missed: '✖', yellow: '🟨', red: '🟥', sub: '🔁', halftime: '⏸', fulltime: '🏁' };
  function pitch(lu, side) {
    var rows = Logic.formationRows(lu.formation, lu.starters);
    return h('div', { class: 'sm-pitch ' + side },
      h('div', { class: 'sm-formation', text: lu.formation || '' }),
      rows.map(function (line) {
        return h('div', { class: 'sm-line' }, line.map(function (p) {
          return h('div', { class: 'sm-player' }, h('div', { class: 'sm-shirt', text: p.number || '' }),
            h('div', { class: 'sm-pname ellipsis', text: p.name.split(' ').slice(-1)[0] }));
        }));
      }));
  }
  function predBar(p, label) {
    return h('div', { class: 'sm-pred' }, h('div', { class: 'sub', text: label }),
      h('div', { class: 'sm-bar three' }, h('i', { class: 'h', style: { width: p.home + '%' }, text: p.home + '%' }),
        h('i', { class: 'd', style: { width: p.draw + '%' }, text: p.draw + '%' }), h('i', { class: 'a', style: { width: p.away + '%' }, text: p.away + '%' })));
  }
  function sportMatchView() {
    var P = S.sport, m = P.match || P.matchStub, D = (P.match && P.match.details) || {};
    if (!m) return [h('div', { class: 'sub', text: T('Loading…') })];
    var spoil = !!(m.spoiler || P.keepHidden);       // recorded and not watched: hidden until "Show the score"
    var item = { program_id: m.program_id, start: m.kickoff, end: m.kickoff + 2 * 3600, title: m.home.name + ' – ' + m.away.name, recording: m.recording, channels: m.channels };
    var actions = [];
    if (m.channels && m.channels.length) actions.push(btn('▶ ' + T('Watch') + ' · ' + m.channels[0].name.replace(/^[A-Z]{2}:\s*/, ''), function () { watchMatch(m); }, 'primary', 'sm-watch'));
    if (m.state === 'in' && m.channels && m.channels.length) actions.push(btn('\u29C9 ' + T('Watch next to …'), function () { watchNextTo(m); }, null, 'sm-watch2'));
    recordButtons(item, false).forEach(function (b) { b.setAttribute('data-id', 'sm-rec'); actions.push(b); });
    var rb = reminderButton(item); if (rb) { rb.setAttribute('data-id', 'sm-remind'); actions.push(rb); }
    if (m.recording && m.recording.watchable) actions.unshift(btn('▶ ' + T('Watch recording'), function () { watchMatchRecording(m); }, 'primary', 'sm-watch-rec'));
    if (m.state !== 'pre') {
      if (spoil && S.showScores) actions.push(btn('👁 ' + T('Show the score'), function () { P.keepHidden = false; var k = Nav.currentId(); render(); Nav.refresh(k); }, null, 'sm-scores'));
      else actions.push(scoresButton('sm-scores'));
    }
    if (P.match && P.match.has_table) actions.push(btn('📊 ' + T('Table'), function () { openSportTable(m.league, P.match.league_name); }, null, 'sm-table'));
    actions.push(btn(T('◀ Back'), function () { P.sub = null; render(); Nav.refresh('sp-' + m.id); }, null, 'sm-back', !actions.length));
    var hidden = m.state !== 'pre' && (!S.showScores || spoil);
    var hero = h('div', { class: 'sm-hero' + (m.state === 'in' ? ' live' : '') },
      h('div', { class: 'sm-team' }, teamLogo(m.home, 'big'), h('div', { class: 'sm-tname', text: m.home.name }),
        P.match && P.match.table_rows && P.match.table_rows.home ? h('div', { class: 'sub', text: '#' + P.match.table_rows.home.rank }) : null),
      h('div', { class: 'sm-center' },
        h('div', { class: 'sub', text: [(P.match && P.match.league_name) || '', fmtDay(m.kickoff) + ' ' + fmtTime(m.kickoff)].filter(Boolean).join(' · ') }),
        h('div', { class: 'sm-score' + (hidden ? ' hidden' : ''), text: scoreText(m, hidden) }),
        h('div', {}, matchClock(m)),
        m.note ? h('div', { class: 'sub', text: m.note }) : null),
      h('div', { class: 'sm-team' }, teamLogo(m.away, 'big'), h('div', { class: 'sm-tname', text: m.away.name }),
        P.match && P.match.table_rows && P.match.table_rows.away ? h('div', { class: 'sub', text: '#' + P.match.table_rows.away.rank }) : null));
    var blocks = [];
    if (spoil && m.state !== 'pre') blocks.push(h('div', { class: 'sm-block sp-spoiler-note' }, h('div', { class: 'sub', text: '🎞 ' + T('You recorded this match and have not watched it yet: the score stays hidden') })));
    function block(id, title, body) { if (body) blocks.push(h('div', { class: 'sm-block f', 'data-id': 'sb-' + id }, h('div', { class: 'section', text: title }), body)); }
    if (m.channels && m.channels.length) block('ch', T('Where to watch'), h('div', { class: 'sub', text: matchChannelsWithTime(m) }));
    else block('ch', T('Where to watch'), h('div', { class: 'sub', text: T('This match is not in your channels (not in the guide)') }));
    if (P.match) {
      var M = P.match;
      if (M.prediction || D.odds) block('pred', T('Who wins?'), h('div', {},
        M.prediction ? predBar(M.prediction, T('Berrie thinks: ') + M.prediction.score + ' · ' + M.home.short + ' / ' + T('draw') + ' / ' + M.away.short) : null,
        D.odds ? predBar(D.odds, T('The bookmakers') + (D.odds.source ? ' (' + D.odds.source + ')' : '')) : null));
      if (M.facts && M.facts.length) block('facts', T('Good to know'), h('ul', { class: 'sm-facts' }, M.facts.map(function (f) { return h('li', { text: f }); })));
      if (D.form && (D.form.home || D.form.away)) block('form', T('Form: the last 5'), h('div', { class: 'sm-form' }, ['home', 'away'].map(function (sd) {
        return h('div', { class: 'row' }, h('div', { class: 'sm-form-team ellipsis', text: M[sd].name }), (D.form[sd] || []).map(function (g) {
          return h('span', { class: 'sm-wdl ' + g.result, title: g.opponent, text: g.result }); }),
          h('div', { class: 'sub ellipsis grow', text: (D.form[sd] || []).map(function (g) { return (g.at === '@' ? '@ ' : '') + g.opponent + ' ' + g.score; }).slice(-3).join(' · ') }));
      })));
      if (hidden && !spoil && (D.events || []).length) block('hidden', T('Goals, cards and stats'), h('div', { class: 'sub', text: T('Hidden, so the score is not spoiled. Press “Show scores”.') }));
      if (!hidden) {
        var evs = (D.events || []).filter(function (e) { return e.kind !== 'halftime' && e.kind !== 'fulltime'; });
        if (evs.length) block('events', T('Timeline'), h('div', { class: 'sm-events' }, evs.map(function (e) {
          return h('div', { class: 'sm-ev ' + e.team }, h('span', { class: 'sm-min', text: e.minute }), h('span', { text: (EVENT_ICONS[e.kind] || '•') + ' ' }),
            h('span', { text: e.player + (e.kind === 'sub' && e.other ? ' ⇄ ' + e.other : e.other && e.kind !== 'sub' ? ' (' + e.other + ')' : '') + (e.kind === 'own_goal' ? ' (' + T('own goal') + ')' : e.kind === 'penalty' ? ' (' + T('penalty') + ')' : '') }));
        })));
        if ((D.stats || []).length) block('stats', T('Stats'), h('div', { class: 'sm-stats' }, D.stats.map(statBar)));
        if ((D.commentary || []).length) block('comm', m.state === 'in' ? T('Live commentary') : T('Commentary'), h('div', { class: 'sm-comm' }, D.commentary.slice(0, 8).map(function (c) {
          return h('div', {}, h('b', { text: c.minute ? c.minute + ' ' : '' }), c.text); })));
      }
      if ((D.lineups || []).length) {
        var lh = D.lineups.filter(function (l) { return l.team === 'home'; })[0], la = D.lineups.filter(function (l) { return l.team === 'away'; })[0];
        block('lineups', T('Lineups'), h('div', { class: 'row sm-pitches' }, lh ? pitch(lh, 'home') : null, la ? pitch(la, 'away') : null));
      }
      if (D.h2h && D.h2h.games && D.h2h.games.length) block('h2h', T('Head to head'), h('div', {},
        D.h2h.summary ? h('div', { class: 'sub', text: D.h2h.summary }) : null,
        D.h2h.games.filter(function (g) { return !hidden || g.date !== new Date(m.kickoff * 1000).toISOString().slice(0, 10); }).map(function (g) {
          return h('div', { class: 'sm-h2h' }, h('span', { class: 'sub', text: g.date }), h('span', { text: g.home + '  ' + g.score + '  ' + g.away })); })));
      var info = [D.venue ? '🏟 ' + D.venue + (D.city ? ', ' + D.city : '') : '', D.referee ? T('Referee: ') + D.referee : '',
        D.attendance && !hidden ? '👥 ' + D.attendance : ''].filter(Boolean);
      if (info.length) block('info', T('The match'), h('div', { class: 'sub', text: info.join(' · ') }));
    } else block('wait', T('Loading…'), h('div', { class: 'sub', text: '' }));
    var scroll = h('div', { class: 'scroll sm-scroll', style: { top: '420px' } }, blocks);
    return [hero, h('div', { class: 'tabs sm-actions' }, actions), scroll];
  }

  // --- 1.31 (12 Dec): followed teams, goal alerts, no spoilers (docs/API_DEC12.md A-C) -----------------------------
  // GET/PUT /sport/prefs: the goal alerts setting and the followed teams; their order is the recording priority.
  var ALERT_NAMES = { off: 'Off', teams: 'My teams', all: 'All matches' };
  function loadSportPrefs() {
    if (!S.token) return Promise.resolve();
    return api('GET', '/sport/prefs').then(function (r) {
      if (!r) return;
      S.sportPrefs = r; setAlertsLocal(r.goal_alerts || 'off');
      if (S.view === 'sport' && !S.playing) { var k = Nav.currentId(); render(); Nav.refresh(k); }
    }, function () { /* a server without it: no teams, no alerts */ });
  }
  function setAlertsLocal(v) {
    if (v !== 'off' && S.goalAlerts === 'off') goalReset();      // switched on: only goals from now on
    S.goalAlerts = v; store.set('goalAlerts', v);
  }
  function setGoalAlerts(v) {
    setAlertsLocal(v);
    var k = Nav.currentId(); render(); Nav.refresh(k);
    api('PUT', '/sport/prefs', { goal_alerts: v }).then(function (r) { if (r) S.sportPrefs = r; }, function (e) { toast(e.message); });
  }
  function teamsOf() { return (S.sportPrefs && S.sportPrefs.teams) || []; }
  /** Save the whole list (add, remove, move, record: the server takes the new list); the screen changes at once. */
  function saveTeams(teams, focus) {
    if (!S.sportPrefs) S.sportPrefs = { goal_alerts: S.goalAlerts, can_record: true, teams: [] };
    S.sportPrefs.teams = teams;
    if (S.view === 'sport' && !S.playing) { render(); Nav.refresh(focus || Nav.currentId()); }
    return api('PUT', '/sport/prefs', { teams: teams.map(function (t) {
      return { team_id: t.team_id, name: t.name, short: t.short || '', league: t.league || '', record: !!t.record }; }) })
      .then(function (r) {
        if (!r) return;
        S.sportPrefs = r;
        if (S.view === 'sport' && S.sport.sub === 'teams' && !S.playing) { var k = Nav.currentId(); render(); Nav.refresh(k); }
      }, function (e) { toast(e.message); loadSportPrefs(); });
  }
  function moveTeam(i, dir) {
    var teams = Logic.moveItem(teamsOf(), i, dir), j = i + dir;
    if (j < 0 || j >= teams.length) return;
    var focus = 'tm-' + (dir < 0 ? 'up' : 'down') + '-' + j;
    if (dir < 0 && j === 0) focus = 'tm-down-0';
    if (dir > 0 && j === teams.length - 1) focus = 'tm-up-' + j;
    saveTeams(teams, focus);
  }
  function removeTeam(i) {
    var teams = teamsOf().slice(); teams.splice(i, 1);
    saveTeams(teams, teams.length ? 'tm-del-' + Math.min(i, teams.length - 1) : 'tm-search');
  }
  function toggleTeamRecord(i) {
    var teams = teamsOf().map(function (t, n) { if (n !== i) return t; var c = {}; for (var k in t) c[k] = t[k]; c.record = !t.record; return c; });
    saveTeams(teams, 'tm-rec-' + i);
  }
  function followTeam(t) {
    var teams = teamsOf();
    if (teams.some(function (x) { return x.team_id === t.team_id; })) { toast(T('You follow this team already')); return; }
    if (teams.length >= 20) { toast(T('At most 20 teams')); return; }
    saveTeams(teams.concat([{ team_id: t.team_id, name: t.name, short: t.short || '', logo: t.logo || '', league: t.league || '',
      league_name: t.league_name || '', record: false, rule_id: null }]), 'tm-add-' + t.team_id);
    toast(T('Following ') + t.name);
  }
  /** On the Sport page: my teams (to the editor) and the goal alerts setting. */
  function myTeamsBlock() {
    var teams = teamsOf();
    return h('div', { class: 'sp-mine-block' },
      h('div', { class: 'row' }, h('div', { class: 'section grow', text: '⭐ ' + T('My teams') }),
        btn('✎ ' + T('Edit my teams'), openTeams, null, 'sp-teams')),
      h('div', { class: 'sub sp-mine-list ellipsis', text: teams.length ? teams.map(function (t) { return t.name + (t.record ? ' ⏺' : ''); }).join('  ·  ')
        : T('Follow your teams: their matches come first with a ⭐, and Berrie can record them') }),
      h('div', { class: 'row sp-alerts' }, h('div', { class: 'sub', text: '⚽ ' + T('Goal alerts') + ':' }),
        ['off', 'teams', 'all'].map(function (v) { return btn(T(ALERT_NAMES[v]), function () { setGoalAlerts(v); }, S.goalAlerts === v ? 'on' : '', 'ga-' + v); })));
  }
  function openTeams() {
    var P = S.sport; S.view = 'sport'; P.sub = 'teams'; P.teamQ = ''; P.teamRes = null;
    render(); Nav.refresh(teamsOf().length ? 'tm-back' : 'tm-search');
    searchTeams('');
  }
  var teamTimer = null;
  function searchTeams(q) {
    var P = S.sport; P.teamQ = q;
    return api('GET', '/sport/teams/search?q=' + encodeURIComponent(q)).then(function (r) {
      if (P.teamQ !== q) return;
      P.teamRes = (r && r.items) || []; fillTeamResults();
    }, function (e) { P.teamRes = []; fillTeamResults(); toast(e.message); });
  }
  function teamResult(t) {
    var on = teamsOf().some(function (x) { return x.team_id === t.team_id; });
    return h('div', { class: 'tm-row tm-res f' + (on ? ' on' : ''), 'data-id': 'tm-add-' + t.team_id, onclick: function () { followTeam(t); } },
      teamLogo(t, 'small'), h('div', { class: 'grow ellipsis', text: t.name }), h('div', { class: 'sub tm-lg ellipsis', text: t.league_name || '' }),
      h('div', { class: 'tm-state', text: on ? '✓ ' + T('Following') : '+ ' + T('Follow') }));
  }
  /** Only the results change (not the page: the text field keeps its focus while typing). */
  function fillTeamResults() {
    var box = document.getElementById('tm-results'), P = S.sport;
    if (!box) return;
    box.innerHTML = '';
    if (!P.teamRes) { box.appendChild(h('div', { class: 'sub', text: T('Loading…') })); return; }
    if (!P.teamRes.length) { box.appendChild(h('div', { class: 'sub', text: T('No teams found') })); return; }
    P.teamRes.forEach(function (t) { box.appendChild(teamResult(t)); });
  }
  function sportTeamsView() {
    var P = S.sport, pr = S.sportPrefs || {}, teams = teamsOf(), canRec = pr.can_record !== false;
    var head = h('div', { class: 'row' }, h('div', { class: 'title grow', text: '⭐ ' + T('My teams') }),
      btn(T('◀ Back'), function () { P.sub = null; render(); Nav.refresh('sp-teams'); }, null, 'tm-back'));
    var list = h('div', { class: 'scroll', style: { top: '140px' } });
    list.appendChild(h('div', { class: 'sub tm-note', text: T('Their matches come first in the Sport lists.') + (canRec
      ? ' ' + T('Record: Berrie records every match of the team. Higher in the list wins when two matches clash.') : '') }));
    if (!teams.length) list.appendChild(h('div', { class: 'sub', style: { margin: '12px 8px' }, text: T('You do not follow a team yet: find one below') }));
    teams.forEach(function (t, i) {
      list.appendChild(h('div', { class: 'tm-row', 'data-id': 'tm-' + i },
        h('div', { class: 'tm-pos', text: String(i + 1) }), teamLogo(t, 'small'),
        h('div', { class: 'grow' }, h('div', { class: 'ellipsis', text: t.name }), h('div', { class: 'sub ellipsis', text: t.league_name || '' })),
        i > 0 ? btn('▲', function () { moveTeam(i, -1); }, 'tm-mv', 'tm-up-' + i) : h('div', { class: 'tm-gap' }),
        i < teams.length - 1 ? btn('▼', function () { moveTeam(i, 1); }, 'tm-mv', 'tm-down-' + i) : h('div', { class: 'tm-gap' }),
        canRec ? btn('⏺ ' + T('Record') + ': ' + (t.record ? T('On') : T('Off')), function () { toggleTeamRecord(i); }, t.record ? 'on' : '', 'tm-rec-' + i) : null,
        btn('✕', function () { removeTeam(i); }, null, 'tm-del-' + i)));
    });
    var input = h('input', { type: 'text', value: P.teamQ || '', placeholder: T('Find a team: PSV, Fenerbahçe, Ajax…'), 'data-id': 'tm-search', class: 'f big-in' });
    input.addEventListener('input', function () { clearTimeout(teamTimer); teamTimer = setTimeout(function () { searchTeams(input.value.trim()); }, 400); });
    input.addEventListener('change', function () { clearTimeout(teamTimer); searchTeams(input.value.trim()); });
    input.addEventListener('keydown', function (e) { if (e.keyCode === 13) { clearTimeout(teamTimer); searchTeams(input.value.trim()); input.blur(); } });
    list.appendChild(h('div', { class: 'section', text: T('Add a team') }));
    list.appendChild(h('div', { style: { width: '1300px', marginBottom: '16px' } }, input));
    list.appendChild(h('div', { id: 'tm-results' }));
    setTimeout(fillTeamResults, 0);
    return [head, list];
  }
  /** The match's recording (recording: being recorded, from the start; completed: like the library). */
  function watchMatchRecording(m) {
    var rec = m.recording; if (!rec) return;
    var title = m.home.name + ' – ' + m.away.name;
    if (rec.state === 'recording') { playRecLive(rec.id, title, true); return; }
    playItem({ kind: 'recording', recording_id: rec.id }, 0);
  }

  // Goal alerts: GET /sport/goals every 30 s (also while playing), a banner per goal, one at a time.
  var GOAL = { since: null, seen: {}, queue: [], showing: null, busy: false, timer: null };
  function goalReset() { GOAL.since = null; GOAL.queue = []; }
  function pollGoals() {
    if (!S.token || document.hidden || GOAL.busy || S.goalAlerts === 'off' || S.view === 'login') return Promise.resolve();
    GOAL.busy = true;
    var first = GOAL.since === null;
    return api('GET', '/sport/goals' + (first ? '' : '?since=' + GOAL.since)).then(function (r) {
      if (!r) return;
      if (r.goal_alerts && r.goal_alerts !== S.goalAlerts) { S.goalAlerts = r.goal_alerts; store.set('goalAlerts', r.goal_alerts); }
      (r.goals || []).forEach(function (g) {
        if (GOAL.seen[g.id]) return;
        GOAL.seen[g.id] = true;
        if (!first) GOAL.queue.push(g);           // the first answer: only what is new from now on
      });
      if (r.now) GOAL.since = r.now;               // the server's clock, not the TV's
      nextGoal();
    }, function () {}).then(function () { GOAL.busy = false; });
  }
  setInterval(pollGoals, 30000);
  /** The banner's content: with the scores hidden, or a match recorded and not watched, only which match. */
  function goalContent(g) {
    var home = g.home.name || g.home.short || '', away = g.away.name || g.away.short || '';
    if (!S.showScores || g.spoiler) return [h('span', { class: 'gb-ball', text: '⚽ ' }), T('Goal in ') + home + ' – ' + away];
    var who = [g.minute || '', g.player || ''].filter(Boolean).join(' ');
    return [h('span', { class: 'gb-ball', text: '⚽ ' }), h('b', { class: 'gb-score', text: g.home_score + '–' + g.away_score }),
      who ? ' · ' + who : '', ' · ', teamLogo(g.home, 'small'),
      h('span', { class: g.side === 'home' ? 'gb-scorer' : '', text: home }), ' – ',
      h('span', { class: g.side === 'away' ? 'gb-scorer' : '', text: away }), teamLogo(g.away, 'small')];
  }
  function nextGoal() {
    if (GOAL.showing || !GOAL.queue.length) return;
    var g = GOAL.queue.shift();
    var el = h('div', { class: 'goal-banner', id: 'goal-banner', onclick: function () {
      closeGoal();
      if (S.playing) stopVideoQuiet();
      openSportMatch({ id: g.match_id, home: g.home, away: g.away, kickoff: g.at, state: 'in', channels: [], spoiler: g.spoiler });
    } }, goalContent(g));
    document.body.appendChild(el);
    GOAL.showing = el;
    GOAL.timer = setTimeout(closeGoal, 8000);
  }
  function closeGoal() {
    clearTimeout(GOAL.timer);
    if (GOAL.showing && GOAL.showing.parentNode) GOAL.showing.parentNode.removeChild(GOAL.showing);
    GOAL.showing = null;
    if (GOAL.queue.length) GOAL.timer = setTimeout(nextGoal, 600);
  }

  // --- Berrie's weekly pick and the year in review (docs/API_DEC12_PICK_REVIEW.md) -----------------------------------
  function weeklyPickBlock(list, TD) {
    var wp = TD.weekly_pick, f = wp && wp.film;
    if (!f) return;
    var reason = (wp.reasons && wp.reasons[T.lang()]) || wp.reason || '';
    var facts = [f.year, f.rating ? '★ ' + f.rating : '', f.runtime ? fmtDur(f.runtime * 60) : '', (f.genres || []).join(', ')].filter(Boolean).join(' · ');
    var actions = [
      f.vod_id ? btn('▶ ' + T('Play'), function () { playItem({ kind: 'provider', vod: f.vod_id, title: f.title }, 0); }, 'primary', 'wp-play') : null,
      f.trailer ? btn('▶ ' + T('Trailer'), function () { playTrailer({ youtube: f.trailer, url: 'https://www.youtube.com/watch?v=' + f.trailer }); }, f.vod_id ? null : 'primary', 'wp-trailer') : null,
      btn('✕ ' + T('Not for me'), skipWeeklyPick, null, 'wp-skip')];
    var pic = f.backdrop || f.poster;
    list.appendChild(h('div', { class: 'wp-hero', 'data-row': 'wp' },
      pic ? h('div', { class: 'wp-bg' + (f.backdrop ? '' : ' poster-only') }, posterImg(pic)) : null,
      h('div', { class: 'wp-body' },
        h('div', { class: 'wp-label', text: '✨ ' + T('Berrie\'s pick of the week') }),
        h('div', { class: 'wp-title ellipsis', text: f.title }),
        facts ? h('div', { class: 'sub wp-facts', text: facts }) : null,
        reason ? h('div', { class: 'wp-reason', text: reason }) : null,
        h('div', { class: 'wp-actions' }, actions))));
  }
  function skipWeeklyPick() {
    api('POST', '/weekly-pick/skip?lang=' + T.lang()).then(function (r) {
      if (!S.today) return;
      S.today.weekly_pick = r && r.film ? r : null;
      store.set('today.' + todayDay(), S.today);
      if (!S.today.weekly_pick) toast(T('No other pick this week'));
      if (S.view === 'today' && !S.playing) { render(); Nav.refresh(S.today.weekly_pick ? 'wp-skip' : 'menu-today'); }
    }, function (e) { toast(e.message); });
  }
  function reviewTitle(year) { return T('Your %s on Berrie').replace('%s', year); }
  function reviewCard(rv) {
    return h('div', { class: 'card f rv-entry', 'data-id': 'rv-entry', onclick: function () { openReview(rv.year); } },
      h('div', { class: 'rv-entry-ic', text: '🎉' }),
      h('div', { class: 'tip-title', text: reviewTitle(rv.year) }),
      h('div', { class: 'sub', text: T('Your year in numbers: hours, films, series, channels and more') }));
  }
  function openReview(year) {
    S.view = 'review'; S.review = { year: year, data: null, error: null };
    render(); Nav.refresh('rv-back');
    var R = S.review;
    return api('GET', '/review?year=' + year + '&lang=' + T.lang()).then(function (r) {
      if (S.review !== R) return;
      R.data = r || {};
      if (S.view === 'review' && !S.playing) { render(); Nav.refresh('rv-back'); }
    }, function (e) { R.error = e.message; if (S.view === 'review' && !S.playing) render(); });
  }
  function num(n) { return (Math.round((+n || 0) * 10) / 10).toLocaleString(T.locale()); }
  function bigNum(n, label) { return h('div', { class: 'rv-num' }, h('div', { class: 'rv-n', text: num(n) }), h('div', { class: 'rv-l', text: label })); }
  function reviewView() {
    var R = S.review || {}, d = R.data;
    var head = h('div', { class: 'row rv-head' }, h('div', { class: 'title grow rv-title', text: '🎉 ' + reviewTitle(R.year || '') }),
      btn(T('◀ Back'), openToday, null, 'rv-back'));
    if (!d) return [h('div', { class: 'rv-confetti' }), head, h('div', { class: 'sub', text: R.error || T('Loading…') })];
    var list = h('div', { class: 'scroll rv-list', style: { top: '150px' } }), n = 0;
    function section(icon, title, body) {
      list.appendChild(h('div', { class: 'rv-sec f', 'data-id': 'rv-' + (n++) }, h('div', { class: 'rv-sec-t', text: icon + ' ' + title }), body));
    }
    function tops(items, img, sub) {
      return items && items.length ? h('div', { class: 'rv-tops' }, items.slice(0, 6).map(function (x, i) {
        var pic = x[img];
        return h('div', { class: 'rv-top' }, h('div', { class: 'rv-rank', text: String(i + 1) }),
          pic ? h('div', { class: img === 'logo' ? 'rv-logo' : 'rv-poster' }, posterImg(pic)) : null,
          h('div', { class: 'rv-top-t ellipsis', text: x.title || x.name || '' }), h('div', { class: 'sub', text: sub(x) }));
      })) : null;
    }
    var sections = ['films', 'series', 'tv', 'recordings', 'radio', 'sport', 'berrie'];
    var empty = !d.hours_total && sections.every(function (k) { return !d[k]; }) && !(d.facts || []).length;
    if (empty) section('🌱', T('Not much to show yet.'), h('div', { class: 'sub', text: T('Watch, record and vote: next time there is more to see here') }));
    if (!empty && (d.hours_total || (d.by_month || []).length)) {
      var months = d.by_month || [], max = Math.max.apply(null, months.concat([0.1]));
      section('⏱', T('Your year'), h('div', {},
        h('div', { class: 'row' }, bigNum(d.hours_total, T('hours of watching')),
          d.busiest_day ? bigNum(d.busiest_day.hours, T('hours on your busiest day: ') + fmtDay(new Date(d.busiest_day.date + 'T12:00:00').getTime() / 1000)) : null),
        months.length ? h('div', { class: 'rv-bars' }, months.map(function (v, i) {
          return h('div', { class: 'rv-bar' }, h('div', { class: 'rv-bar-v', text: v ? num(v) : '' }),
            h('i', { style: { height: Math.max(4, Math.round(200 * v / max)) + 'px' } }),
            h('div', { class: 'rv-bar-m', text: new Date(2026, i, 1).toLocaleDateString(T.locale(), { month: 'short' }) }));
        })) : null));
    }
    var F = d.films;
    if (F) section('🎬', T('Films'), h('div', {}, h('div', { class: 'row' }, bigNum(F.count, T('films')), bigNum(F.hours, T('hours'))),
      tops(F.top, 'poster', function (x) { return [x.year, num(x.hours) + ' h'].filter(Boolean).join(' · '); })));
    var SE = d.series;
    if (SE) section('📺', T('Series'), h('div', {}, h('div', { class: 'row' }, bigNum(SE.episodes, T('episodes')), bigNum(SE.hours, T('hours'))),
      tops(SE.top, 'poster', function (x) { return x.episodes + T(' episodes') + ' · ' + num(x.hours) + ' h'; })));
    var TV = d.tv;
    if (TV) section('📡', T('Live TV'), h('div', {}, h('div', { class: 'row' }, bigNum(TV.hours, T('hours'))),
      tops(TV.top_channels, 'logo', function (x) { return num(x.hours) + ' h'; }),
      TV.since ? h('div', { class: 'sub rv-note', text: T('Since ') + fmtDay(new Date(TV.since + 'T12:00:00').getTime() / 1000) + (TV.shared ? T(', the whole household') : '') }) : null));
    var RC = d.recordings;
    if (RC) section('⏺', T('Recordings'), h('div', {}, h('div', { class: 'row' }, bigNum(RC.watched, T('watched')), bigNum(RC.hours, T('hours')), bigNum(RC.recorded, T('recorded'))),
      tops(RC.top, 'none', function (x) { return x.count + '×'; })));
    var SP = d.sport;
    if (SP) section('⚽', T('Sport'), h('div', {}, h('div', { class: 'row' }, bigNum(SP.matches_recorded, T('matches recorded')), bigNum(SP.matches_watched, T('matches watched')), bigNum(SP.hours, T('hours'))),
      (SP.top_teams || []).length ? h('div', { class: 'sub rv-note', text: T('Your teams: ') + SP.top_teams.join(', ') }) : null));
    var RA = d.radio;
    if (RA) section('📻', T('Radio'), h('div', {}, h('div', { class: 'row' }, bigNum(RA.recordings, T('radio recordings'))),
      tops(RA.top_stations, 'logo', function (x) { return x.recordings + '×'; })));
    var B = d.berrie;
    if (B) section('👍', T('Berrie picks'), h('div', {}, h('div', { class: 'row' }, bigNum(B.votes, T('votes')), bigNum(B.liked, T('liked')),
      bigNum(B.superliked, T('loved')), bigNum(B.disliked, T('not for you'))),
      B.top_genre ? h('div', { class: 'sub rv-note', text: T('Your favourite genre: ') + B.top_genre }) : null));
    if ((d.facts || []).length) section('✨', T('Did you know?'), h('ul', { class: 'rv-facts' }, d.facts.map(function (f) { return h('li', { text: f }); })));
    return [h('div', { class: 'rv-confetti' }), head, list];
  }

  // --- the phone as a remote (docs/API_DEC12.md E): the TV long-polls GET /remote/next ------------------------------
  // The keys go through the same key handling as the real remote (focus, OSD, player); "text" goes into the
  // focused text field, else into Search. One poll at a time, only while the app is open and visible.
  var REMOTE = { on: false, busy: false, fail: 0, timer: null, muted: false, noLuna: false };
  var REMOTE_KEYS = { up: K.UP, down: K.DOWN, left: K.LEFT, right: K.RIGHT, ok: K.OK, back: K.BACK, play_pause: K.PLAY, stop: K.STOP,
    rewind: K.REW, forward: K.FF, ch_up: K.CH_UP, ch_down: K.CH_DOWN, info: K.INFO, red: K.RED, green: K.GREEN, yellow: K.YELLOW, blue: K.BLUE };
  function remoteStart() { if (REMOTE.on) return; REMOTE.on = true; REMOTE.fail = 0; remotePoll(); }
  function remotePoll() {
    clearTimeout(REMOTE.timer); REMOTE.timer = null;
    if (!S.token || document.hidden || S.view === 'login') { REMOTE.on = false; return; }   // started again when the app is back
    if (REMOTE.busy) return;
    REMOTE.busy = true;
    var asked = Date.now();
    api('GET', '/remote/next?device_id=' + encodeURIComponent(DEVICE_ID) + '&wait=25&name=' + encodeURIComponent(store.get('deviceName', 'LG TV')) + '&kind=webos',
      undefined, { timeout: 35000 }).then(function (r) {
      REMOTE.busy = false; REMOTE.fail = 0;
      r = r || {};
      var empty = !(r.keys || []).length && (r.text === null || r.text === undefined);
      return runRemote(r).then(function () {
        // the next poll at once; a server that answers an empty poll at once is not asked again right away
        REMOTE.timer = setTimeout(remotePoll, empty && !r.more && Date.now() - asked < 1000 ? 2000 : 0);
      });
    }, function (e) {
      REMOTE.busy = false; REMOTE.fail++;
      var wait = e.status === 404 ? 300000 : Math.min(60000, 5000 * Math.pow(2, REMOTE.fail - 1));   // 404: a server without it
      REMOTE.timer = setTimeout(remotePoll, wait);
    });
  }
  function runRemote(r) {
    var keys = document.hidden ? [] : (r.keys || []).slice();      // the app went to the background meanwhile: not on a hidden app
    if (document.hidden) r = { text: null };
    return new Promise(function (done) {
      (function next() {
        if (!keys.length) { if (typeof r.text === 'string') remoteText(r.text); done(); return; }
        remoteKey(keys.shift());
        if (keys.length) setTimeout(next, 80); else next();
      })();
    });
  }
  /** A key as if it was pressed on the remote: through the app's own key handling. */
  function pressKey(code) {
    var ev;
    try { ev = new KeyboardEvent('keydown', { keyCode: code, which: code, bubbles: true, cancelable: true }); } catch (e) { ev = null; }
    if (!ev) { ev = document.createEvent('Event'); ev.initEvent('keydown', true, true); }
    if (ev.keyCode !== code) {                       // Chrome ignores keyCode in the constructor
      try { Object.defineProperty(ev, 'keyCode', { get: function () { return code; } }); Object.defineProperty(ev, 'which', { get: function () { return code; } }); } catch (e) { /* jsdom */ }
    }
    var a = document.activeElement, target = a && a.tagName === 'INPUT' ? a : document;
    target.dispatchEvent(ev);
  }
  function remoteKey(name) {
    name = String(name);
    if (/^[0-9]$/.test(name)) { pressKey(48 + (+name)); return; }
    if (name === 'home') {
      while (document.querySelector('#overlay .scrim')) closeDialog();
      if (S.radio) stopRadio();
      if (S.playing) stopVideo();
      openToday(); return;
    }
    if (name === 'guide') {
      while (document.querySelector('#overlay .scrim')) closeDialog();
      if (S.radio) stopRadio();
      if (S.playing) stopVideo();
      S.view = 'guide'; render(); Nav.refresh('menu-guide'); return;
    }
    if (name === 'vol_up' || name === 'vol_down' || name === 'mute') { remoteVolume(name); return; }
    if (REMOTE_KEYS[name]) pressKey(REMOTE_KEYS[name]);
  }
  /** Text from the phone: into the focused text field (its content replaced, as if typed), else a search. */
  function remoteText(text) {
    var cur = Nav.current(), a = document.activeElement;
    var input = cur && cur.tagName === 'INPUT' && document.body.contains(cur) ? cur : a && a.tagName === 'INPUT' ? a : null;
    if (input) {
      input.value = text;
      ['input', 'change'].forEach(function (t) { var ev = document.createEvent('Event'); ev.initEvent(t, true, false); input.dispatchEvent(ev); });
      return;
    }
    while (document.querySelector('#overlay .scrim')) closeDialog();
    if (S.radio) stopRadio();
    if (S.playing) stopVideo();
    S.view = 'search';
    runSearch(text);
    Nav.refresh('search-in');
  }
  /** Volume from the phone: the TV's own (luna com.webos.audio) when webOS lets the app; else the player's volume. */
  function remoteVolume(name) {
    var method = { vol_up: 'volumeUp', vol_down: 'volumeDown', mute: 'setMuted' }[name];
    if (window.PalmServiceBridge && !REMOTE.noLuna) {
      try {
        var b = new window.PalmServiceBridge();
        b.onservicecallback = function (msg) {
          var r = {}; try { r = JSON.parse(msg); } catch (e) { /* none */ }
          if (r.returnValue === false) { REMOTE.noLuna = true; playerVolume(name); }    // not allowed: the player's own from now on
        };
        if (name === 'mute') REMOTE.muted = !REMOTE.muted;
        b.call('luna://com.webos.audio/' + method, JSON.stringify(name === 'mute' ? { muted: REMOTE.muted } : {}));
        window._volBridge = b;
        return;
      } catch (e) { REMOTE.noLuna = true; }
    }
    playerVolume(name);
  }
  function playerVolume(name) {
    var el = S.radio ? radioAudio : video;
    if (!S.playing && !S.radio) return;                // nothing plays: nothing to change
    if (name === 'mute') el.muted = !el.muted;
    else { el.muted = false; el.volume = Math.max(0, Math.min(1, Math.round((el.volume + (name === 'vol_up' ? 0.1 : -0.1)) * 10) / 10)); }
    toast(el.muted ? T('Sound off') : T('Volume ') + Math.round(el.volume * 100) + '%');
  }

  function detailsView() {
    var D = S.details, src = D.src, d = D.data || {}, f = src.film, show = src.show;
    var title = d.title || (f ? f.title : show.title), year = d.year || (f ? f.year : show.year) || '';
    var poster = (f && posterOf(f)) || (show && show.poster) || d.poster || '';
    var runtime = d.runtime_min ? fmtDur(d.runtime_min * 60) : f && f.duration_s ? fmtDur(f.duration_s) : '';
    var rating = d.rating || (f ? f.rating : show.rating);
    var facts = [year, runtime, rating ? '★ ' + rating : '', (d.genres || []).join(', ')].filter(Boolean).join(' · ');
    var actions = [];
    if (f) {
      var pos = resumeAt(f);
      if (pos) actions.push(btn(T('▶ Resume at ') + fmtDur(pos), function () { playDetailsFilm(f, pos); }, 'primary', 'd-resume', true));
      actions.push(btn(pos ? T('From the start') : T('▶ Play'), function () { playDetailsFilm(f, 0); }, pos ? null : 'primary', 'd-play', !pos));
    } else actions.push(btn(T('▶ Episodes'), function () { S.details = null; openShow(show); }, 'primary', 'd-episodes', true));
    if (d.trailer) actions.push(btn(T('Trailer'), function () { playTrailer(d.trailer); }, null, 'd-trailer'));
    if (f && d.subtitles) actions.push(btn(T('Subtitles: ') + (subSet().off ? T('Off') : subSet().order[0].toUpperCase()), function () { subtitlesDialog(null, f); }, null, 'd-subs'));
    if (f) actions.push(btn(T('📺 Play on…'), function () { castDialog(filmCastItem(f), resumeAt(f) || 0); }, null, 'd-cast'));
    actions.push(btn(T('◀ Back'), closeDetails, null, 'd-back'));
    var cast = (d.cast || []).map(function (c, i) {
      return h('div', { class: 'cast-card f', 'data-id': 'cast-' + i },
        h('div', { class: 'cast-photo' }, h('div', { class: 'cast-initials', text: c.name.split(' ').map(function (w) { return w.charAt(0); }).join('').slice(0, 2) }),
          c.photo ? posterImg(c.photo) : null),
        h('div', { class: 'cast-name ellipsis', text: c.name }), h('div', { class: 'sub ellipsis', text: c.character || '' }));
    });
    return [h('div', { class: 'details' },
      h('div', { class: 'poster big' }, h('div', { class: 'poster-none', text: title }), poster ? posterImg(poster) : null),
      h('div', { class: 'grow d-body' },
        h('div', { class: 'd-title ellipsis', text: title + (year ? ' (' + year + ')' : '') }),
        h('div', { class: 'sub', text: facts }),
        d.director ? h('div', { class: 'sub', text: (d.kind === 'tv' ? T('Created by ') : T('Director: ')) + d.director }) : null,
        h('div', { class: 'overview d-overview', text: d.overview || (f ? f.overview : show.overview) || (D.loading ? T('Loading…') : '') }),
        h('div', { class: 'd-actions' }, actions))),
      cast.length ? h('div', { class: 'section', text: T('Cast') }) : null,
      cast.length ? h('div', { class: 'trow cast-row', 'data-scroll': true }, cast) : null];
  }
  /** The trailer in the TV's YouTube app (webOS application manager); elsewhere in a new window. */
  function playTrailer(tr) {
    var params = { id: 'youtube.leanback.v4', params: { contentTarget: 'https://www.youtube.com/tv?v=' + tr.youtube } };
    if (window.PalmServiceBridge) {
      try {
        var bridge = new window.PalmServiceBridge();
        bridge.onservicecallback = function (msg) {
          var r = {}; try { r = JSON.parse(msg); } catch (e) { /* none */ }
          if (r.returnValue === false) toast(T('The YouTube app could not be started'));
        };
        bridge.call('luna://com.webos.applicationManager/launch', JSON.stringify(params));
        window._ytBridge = bridge;            // kept until it answers
        return;
      } catch (e) { /* fall through */ }
    }
    try { window.open(tr.url, '_blank'); } catch (e) { toast(T('Trailer: ') + tr.url); }
  }

  // --- subtitles (OpenSubtitles through the server): a <track> from the signed .vtt link ------------------------------
  function subPref() { return store.get('subLang', {})[S.email || ''] || 'off'; }
  /** The choice in the player is remembered: a language goes first in the order and switches "Off by default" off. */
  function setSubPref(lang) {
    var m = store.get('subLang', {}); m[S.email || ''] = lang; store.set('subLang', m);
    var s = subSet();
    if (lang === 'off') s.off = true; else { s.off = false; if (Logic.SUB_LANGS.indexOf(lang) >= 0) s.order = Logic.subFirst(s.order, lang); }
    store.set('subSettings', s);
  }
  /** Subtitle settings of this TV (language order, off by default, size, style, position). */
  function subSet() { return Logic.subSettings(store.get('subSettings', null), subPref()); }
  function changeSub(k, v) { var s = subSet(); s[k] = v; store.set('subSettings', s); subStyle(); }
  /** Size and style through ::cue (classes on the <video>), position through VTTCue.line. */
  function subStyle() {
    var s = subSet();
    video.className = Logic.subClasses(s);
    var tr = video.querySelectorAll('track');
    for (var i = 0; i < tr.length; i++) subPosition(tr[i].track, s);
  }
  function subPosition(track, s) {
    var cues = track && track.cues, line = Logic.cueLine(s || subSet());
    if (!cues) return;
    for (var i = 0; i < cues.length; i++) { try { cues[i].line = line; } catch (e) { /* read-only on some engines */ } }
  }
  function subSettingsDialog(back) {
    var s = subSet(), body = h('div', { class: 'subset' });
    function line(label, items) { body.appendChild(h('div', { class: 'subset-row' }, h('div', { class: 'sub subset-label', text: label }), items)); }
    function choice(k, v, label, id) {
      var on = s[k] === v;
      return btn((on ? '● ' : '') + T(label), function () { changeSub(k, v); closeDialog(); subSettingsDialog(back); Nav.refresh(id); }, on ? 'primary small' : 'small', id);
    }
    line(T('Language (first available is used): ') + s.order.map(function (l) { return l.toUpperCase(); }).join(' › '),
      s.order.map(function (l, i) {
        return btn((i === 0 ? '● ' : '') + l.toUpperCase() + T(' first'), function () { changeSub('order', Logic.subFirst(s.order, l)); closeDialog(); subSettingsDialog(back); Nav.refresh('ss-lang-' + l); }, i === 0 ? 'primary small' : 'small', 'ss-lang-' + l);
      }));
    line(T('Off by default'), [choice('off', true, T('On'), 'ss-off-on'), choice('off', false, T('Off (subtitles on by themselves)'), 'ss-off-no')]);
    line(T('Size'), Logic.SUB_SIZES.map(function (x) { return choice('size', x[0], x[1], 'ss-size-' + x[0]); }));
    line(T('Style'), Logic.SUB_STYLES.map(function (x) { return choice('style', x[0], x[1], 'ss-style-' + x[0]); }));
    line(T('Position'), Logic.SUB_POSITIONS.map(function (x) { return choice('pos', x[0], x[1], 'ss-pos-' + x[0]); }));
    dialog(T('Subtitle settings'), body, [btn(T('Done'), function () { closeDialog(); if (back) back(); else if (!S.playing) render(); }, null, 'ss-done', true)]);
  }
  /** The /subtitles query of what is playing (films, episodes; not recordings), else null. */
  function subsQuery(p) {
    var r = p && p.mode === 'recording' ? p.rec : null;
    if (!r) return null;
    if (r.vod) return 'vod=' + r.vod;
    if (r.film && r.kind !== 'recordings') return 'film=' + encodeURIComponent(r.id);
    return null;
  }
  function loadSubs(q) {
    return api('GET', '/subtitles?' + q).then(function (r) { return r || { available: false, items: [] }; }, function () { return { available: false, reason: 'ERROR', items: [] }; });
  }
  function clearSubs() {
    var tr = video.querySelectorAll('track');
    for (var i = 0; i < tr.length; i++) { var src = tr[i].getAttribute('src') || ''; if (src.indexOf('blob:') === 0 && window.URL && URL.revokeObjectURL) URL.revokeObjectURL(src); tr[i].remove(); }
    if (S.playing) S.playing.sub = null;
  }
  function showSub(p, item) {
    return mediaLink('/subtitles/' + item.id + '.vtt').then(function (url) { return fetch(url); }).then(function (r) {
      if (!r.ok) return r.json().then(function (j) { throw new Error((j && j.error && j.error.message) || T('The subtitles could not be loaded')); }, function () { throw new Error(T('The subtitles could not be loaded')); });
      return r.text();
    }).then(function (text) {
      if (S.playing !== p) return;
      clearSubs();
      text = Logic.shiftVtt(text, p.offset || 0);        // a film restarted at a position: its clock starts there
      var src = window.URL && URL.createObjectURL ? URL.createObjectURL(new Blob([text], { type: 'text/vtt' })) : 'data:text/vtt;charset=utf-8,' + encodeURIComponent(text);
      var el = h('track', { kind: 'subtitles', srclang: item.lang, label: item.name, src: src, default: true });
      var show = function () { if (el.track) { el.track.mode = 'showing'; subPosition(el.track); } };
      el.addEventListener('load', show);
      video.appendChild(el); show();
      p.sub = item;
    }).catch(function (e) { toast(e.message || T('The subtitles could not be loaded')); });
  }
  /** A film starts: the remembered language on, when it exists for this film. */
  function autoSubs(p) {
    var q = subsQuery(p), set = subSet();
    if (!q || set.off) return;
    loadSubs(q).then(function (r) {
      var it = Logic.subPick(r.items, set);
      if (it && S.playing === p) showSub(p, it).then(function () { if (p.sub) toast(T('Subtitles: ') + it.name); });
    });
  }
  /** Subtitles: Off / NL / EN / TR … (while playing: switch; on the details page: the language to use). */
  function subtitlesDialog(p, film) {
    var q = p ? subsQuery(p) : 'vod=' + film.vod;
    if (film && !film.vod) q = 'film=' + encodeURIComponent(film.id);
    loadSubs(q).then(function (r) {
      if (!r.available) {
        dialog(T('Subtitles'), h('p', { text: r.reason === 'NO_KEY' ? T('Subtitles are not set up on the server (website: Admin → Media, OpenSubtitles key).') : T('Subtitles cannot be found right now.') }),
          [btn(T('Close'), closeDialog, null, null, true), btn(T('Subtitle settings…'), function () { closeDialog(); subSettingsDialog(); }, null, 'sub-settings')]);
        return;
      }
      var cur = p ? (p.sub ? p.sub.id : 'off') : (subSet().off ? 'off' : '');
      var actions = [btn((cur === 'off' ? '● ' : '') + T('Off'), function () { closeDialog(); setSubPref('off'); if (p) clearSubs(); if (!p) render(); }, cur === 'off' ? 'primary' : '', 'sub-off', true)];
      (r.items || []).forEach(function (it, i) {
        var on = p ? cur === it.id : false;
        actions.push(btn((on ? '● ' : '') + it.lang.toUpperCase() + ' · ' + (it.release || it.name).slice(0, 48), function () {
          closeDialog(); setSubPref(it.lang);
          if (p) showSub(p, it); else { toast(T('Subtitles: ') + it.name + T(' (on when the film plays)')); render(); }
        }, on ? 'primary' : '', 'sub-' + i));
      });
      if (!(r.items || []).length) actions.push(h('div', { class: 'sub', text: T('No subtitles found in Dutch, English or Turkish') }));
      actions.push(btn(T('Subtitle settings…'), function () { closeDialog(); subSettingsDialog(); }, null, 'sub-settings'));
      dialog(T('Subtitles'), h('div', { class: 'sub', text: T('Your choice of language is remembered on this TV') }), actions);
    });
  }

  // --- cast: play on another device of this account (POST /cast); this TV takes what is sent to it --------------------
  function playingName() { return S.playing ? S.playing.title : S.radio ? S.radio.station.name : ''; }
  var helloBusy = false;
  function hello() {
    if (!S.token || document.hidden || helloBusy) return Promise.resolve();
    helloBusy = true;
    return api('POST', '/devices/hello', { device_id: DEVICE_ID, name: store.get('deviceName', 'LG TV'), kind: 'webos', can_play: true, playing: playingName() })
      .catch(function () {}).then(function () { helloBusy = false; });
  }
  setInterval(hello, 60000);
  var pollBusy = false;
  function pollCast() {
    if (!S.token || document.hidden || pollBusy || S.view === 'login') return Promise.resolve();
    pollBusy = true;
    return api('GET', '/cast/next?device_id=' + encodeURIComponent(DEVICE_ID)).then(function (r) {
      if (r && r.item) playCast(r.item, r.position_s || 0, r.from);
    }, function () {}).then(function () { pollBusy = false; });
  }
  setInterval(pollCast, 4000);             // only while the app is open and visible (see pollCast)
  /** What is playing, as a cast item (null: nothing that another device can play). */
  function castItem() {
    var p = S.playing;
    if (!p) return S.radio ? { kind: 'radio', station_id: S.radio.station.id } : null;
    if (p.mode === 'live') return { kind: 'live', channel_id: p.variant.id };
    if (p.mode !== 'recording') return null;
    var r = p.rec;
    if (r.episode && r.show) return { kind: 'episode', vod: r.vod, show_id: r.show.id };
    if (r.vod) return { kind: 'provider', vod: r.vod };
    if (r.film && r.kind !== 'recordings') return { kind: 'film', film_id: r.id };
    if (!r.film) return { kind: 'recording', recording_id: r.id };
    return null;
  }
  var KIND_NAMES = { webos: 'TV', androidtv: 'Android TV', phone: 'phone', desktop: 'computer' };
  function castDialog(item, pos) {
    api('GET', '/devices?self=' + encodeURIComponent(DEVICE_ID)).then(function (r) {
      var items = (r && r.items) || [];
      if (!items.length) { toast(T('No other Berrie TV device is open right now')); return; }
      dialog(T('Play on…'), h('div', { class: 'sub', text: T('The devices of your account that have Berrie TV open') }),
        items.map(function (d, i) {
          return btn(d.name + ' (' + T(KIND_NAMES[d.kind] || d.kind) + ')' + (d.playing ? ' · ' + d.playing : ''), function () {
            closeDialog();
            api('POST', '/cast', { device_id: d.device_id, from_device_id: DEVICE_ID, item: item, position_s: Math.round(pos || 0) })
              .then(function () { toast(T('Playing on ') + d.name); }, function (e) { toast(e.message); });
          }, i === 0 ? 'primary' : '', 'cast-' + i, i === 0);
        }).concat([btn(T('Close'), closeDialog)]));
    }, function (e) { toast(e.message); });
  }
  /** Something sent from another device: it starts at once. */
  function playCast(item, pos, from) {
    while (document.querySelector('#overlay .scrim')) closeDialog();
    toast(T('From ') + (from || T('another device')));
    playItem(item, pos);
  }
  /** Start an item (a cast from another device, or an Ask Berrie button). */
  function playItem(item, pos) {
    var k = item.kind;
    if (k === 'live') {
      var g = groupOf(item.channel_id);
      if (g) playLive(g, g.variants.filter(function (v) { return v.id === item.channel_id; })[0]); else toast(T('This channel is not in your channel list'));
    } else if (k === 'episode' || k === 'provider') {
      var show = k === 'episode' ? seriesById(item.show_id) : null, ep = show ? episodeById(show, 'p' + item.vod) : null;
      if (ep) { playEpisode(show, ep, pos); return; }
      var f = providerFilm({ id: 'p' + item.vod, vod: item.vod, title: item.title || T('Film') });
      if (!f.vod) f.vod = item.vod;
      playRecording(f, 0, 0, pos);
    } else if (k === 'film') {
      var hf = (S.films || []).filter(function (y) { return y.id === item.film_id; })[0];
      if (hf) playDetailsFilm(hf, pos); else toast(T('This film is not reachable from here'));
    } else if (k === 'recording') {
      var find = function () { return (S.library || []).filter(function (y) { return y.id === item.recording_id; })[0]; };
      var go = function () { var r = find(); if (!r) { toast(T('This recording is not in the library')); return; } if (pos) playFrom(r, pos); else playRecording(r, 0, 0, 0); };
      if (find()) go(); else sync('library').then(go);
    } else if (k === 'radio') {
      var st = (S.stations || []).filter(function (y) { return y.id === item.station_id; })[0];
      if (st) playRadio(st); else toast(T('This station is not in the list'));
    }
  }

  // --- radio: "Played before" (GET /radio/<id>/history) ------------------------------------------------------------
  function loadHistory() {
    var r = S.radio; if (!r) return;
    api('GET', '/radio/' + r.station.id + '/history').then(function (x) {
      if (S.radio !== r) return;
      r.history = (x && x.items) || []; renderRadio();
    }, function () {});
  }

  // --- 1.32: the match info panel next to a live match (blue key, OSD "Match info") --------------------------------
  // The picture shrinks to the left 70 % (all of it stays visible), the panel takes the right 30 %: tabs Live, Stats,
  // Table, Other matches, Lineups; refreshed every 30 s. The match page is asked with reveal=0 (looking at the panel is
  // not "opening the match page"); hidden scores and spoilers: "Show scores" first. The video keeps playing.
  var MI = { matchId: null, match: null, table: null, day: null, dayAt: 0, tab: 'live', reveal: false, timer: null, error: null };
  var MI_TABS = [['live', 'Live'], ['stats', 'Stats'], ['table', 'Table'], ['other', 'Other matches'], ['lineups', 'Lineups']];
  /** /sport/day of all competitions, kept a minute (finding the match of a channel, the other live matches). */
  function sportDayFresh(force) {
    if (!force && MI.day && now() - MI.dayAt < 60) return Promise.resolve(MI.day);
    return api('GET', '/sport/day?all=1').then(function (r) { if (r && r.leagues) { MI.day = r; MI.dayAt = now(); } return MI.day; });
  }
  function dayLeagues() { return (MI.day && MI.day.leagues) || []; }
  function matchById(id) {
    var out = null;
    dayLeagues().forEach(function (lg) { (lg.matches || []).forEach(function (m) { if (String(m.id) === String(id)) out = m; }); });
    return out;
  }
  /** The match on the channel of p (a live channel): p.matchId, set by the match page's Watch or found here. */
  function linkMatch(p) {
    if (!p || p.mode !== 'live' || p.matchId) return Promise.resolve(p && p.matchId);
    return sportDayFresh().then(function () {
      var m = Logic.matchForChannel(dayLeagues(), p.group.ids, now());
      if (m && !p.matchId) p.matchId = m.id;
      return p.matchId || null;
    }, function () { return null; });
  }
  function panelOpen() { return !!document.querySelector('#overlay .mpanel'); }
  /** Opens the panel for match id (else the match of the selected screen). */
  function openPanel(id) {
    var p = SPLIT.on && SPLIT.sel === 1 ? SPLIT : S.playing;
    if (!S.playing) return Promise.resolve();
    var find = id ? Promise.resolve(id) : (p === SPLIT ? Promise.resolve(SPLIT.matchId) : linkMatch(S.playing));
    return find.then(function (mid) {
      if (!mid) { toast(T('No match found on this channel right now')); return; }
      if (MI.matchId !== mid) { MI.match = matchById(mid); MI.table = null; MI.reveal = false; MI.error = null; }
      MI.matchId = mid;
      var ov = document.getElementById('overlay'); ov.innerHTML = '';
      clearTimeout(osdTimer); S.playing.controls = false;
      ov.appendChild(h('div', { class: 'mpanel layer', id: 'mpanel' }));
      layoutVideos();
      renderPanel('mp-tab-' + MI.tab);
      clearInterval(MI.timer); MI.timer = setInterval(loadPanel, 30000);
      return loadPanel();
    });
  }
  function closePanel() {
    clearInterval(MI.timer); MI.timer = null;
    var el = document.querySelector('#overlay .mpanel'); if (el) el.remove();
    layoutVideos();
    Nav.refresh();
  }
  function loadPanel() {
    if (!panelOpen()) { clearInterval(MI.timer); return Promise.resolve(); }
    var id = MI.matchId;
    return Promise.all([api('GET', '/sport/match/' + id + '?reveal=0&lang=' + T.lang()), sportDayFresh(true).catch(function () { return null; })]).then(function (r) {
      if (MI.matchId !== id) return;
      MI.match = r[0]; MI.error = null;
      if (MI.match && MI.match.has_table && MI.match.league) {
        return api('GET', '/sport/table/' + encodeURIComponent(MI.match.league)).then(function (t) { if (MI.matchId === id) MI.table = t; }, function () {});
      }
    }).then(function () { renderPanel(); }, function (e) { MI.error = e.message; renderPanel(); });
  }
  /** Is the score of m hidden in the panel? The panel's "Show scores" shows them; a spoiler only for this match. */
  function panelHides(m) {
    if (!m || m.state === 'pre') return false;
    if (m.spoiler) return !(MI.reveal && String(m.id) === String(MI.matchId));
    return !(S.showScores || MI.reveal);
  }
  function panelReveal() {
    MI.reveal = true;
    var m = MI.match;
    // a recorded match not watched yet: showing its score here is opening it (the server stops calling it a spoiler)
    if (m && m.spoiler) api('GET', '/sport/match/' + m.id + '?lang=' + T.lang()).then(function (r) { if (r && MI.matchId === m.id) { MI.match = r; renderPanel(); } }, function () {});
    renderPanel('mp-tab-' + MI.tab);
  }
  function panelScore(m, hide) { return m.state === 'pre' || m.home.score == null ? T('vs') : hide ? '? – ?' : m.home.score + ' – ' + m.away.score; }
  function setPanelTab(key) { if (MI.tab === key) return; MI.tab = key; renderPanel('mp-tab-' + key); }
  function revealButton() {
    return h('div', { class: 'mp-reveal' }, h('div', { class: 'sub', text: MI.match && MI.match.spoiler ? '🎞 ' + T('You recorded this match and have not watched it yet: the score stays hidden') : T('Scores are hidden') }),
      btn('👁 ' + T('Show scores'), panelReveal, 'primary', 'mp-show'));
  }
  function renderPanel(focusId) {
    var el = document.getElementById('mpanel'); if (!el) return;
    var keep = focusId || Nav.currentId();
    var m = MI.match, hide = panelHides(m), D = (m && m.details) || {};
    el.innerHTML = '';
    if (!m) { el.appendChild(h('div', { class: 'sub', text: MI.error || T('Loading…') })); Nav.refresh(); return; }
    el.appendChild(h('div', { class: 'mp-head' },
      h('div', { class: 'sub ellipsis', text: m.league_name || '' }),
      h('div', { class: 'mp-score' }, teamLogo(m.home, 'small'), h('span', { class: 'mp-t ellipsis', text: m.home.short || m.home.name }),
        h('b', { class: hide ? 'hidden' : '', text: panelScore(m, hide) }),
        h('span', { class: 'mp-t ellipsis', text: m.away.short || m.away.name }), teamLogo(m.away, 'small')),
      h('div', {}, matchClock(m))));
    el.appendChild(h('div', { class: 'tabs mp-tabs' }, MI_TABS.map(function (t) {
      var b = btn(T(t[1]), function () { setPanelTab(t[0]); }, MI.tab === t[0] ? 'on' : '', 'mp-tab-' + t[0]);
      b.setAttribute('data-tab', t[0]); return b;
    })));
    var body = h('div', { class: 'scroll mp-body' });
    var tab = MI.tab;
    if (tab === 'live') {
      if (hide) body.appendChild(revealButton());
      else {
        var evs = (D.events || []).filter(function (e) { return e.kind !== 'halftime' && e.kind !== 'fulltime'; }).slice().reverse();
        if (!evs.length) body.appendChild(h('div', { class: 'sub', text: m.state === 'pre' ? T('Not started yet') : T('Nothing happened yet') }));
        evs.forEach(function (e, i) {
          body.appendChild(h('div', { class: 'mp-ev f ' + e.team, 'data-id': 'mp-ev-' + i }, h('span', { class: 'sm-min', text: e.minute }),
            h('span', { text: (EVENT_ICONS[e.kind] || '•') + ' ' + e.player + (e.kind === 'own_goal' ? ' (' + T('own goal') + ')' : e.kind === 'penalty' ? ' (' + T('penalty') + ')' : '') }),
            h('span', { class: 'sub', text: ' ' + (e.team === 'home' ? m.home.short || m.home.name : m.away.short || m.away.name) })));
        });
      }
    } else if (tab === 'stats') {
      if (hide) body.appendChild(revealButton());
      else if (!(D.stats || []).length) body.appendChild(h('div', { class: 'sub', text: T('No stats yet') }));
      else D.stats.forEach(function (st, i) { var s = statBar(st); s.className += ' f'; s.setAttribute('data-id', 'mp-st-' + i); body.appendChild(s); });
    } else if (tab === 'table') {
      var t = MI.table;
      if (!m.has_table) body.appendChild(h('div', { class: 'sub', text: T('No table for this competition') }));
      else if (!t) body.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
      else {
        var spoilOk = !t.spoiler || (MI.reveal && (t.spoiler_matches || []).every(function (x) { return String(x) === String(MI.matchId); }));
        var showLive = t.live && !hide && spoilOk;
        if (t.live && !showLive) body.appendChild(revealButton());
        var ids = [String(m.home.id), String(m.away.id)];
        (t.groups || []).forEach(function (g, gi) {
          var rows = Logic.tableAsShown(g.rows, showLive);
          if ((t.groups || []).length > 1 && !rows.some(function (r) { return ids.indexOf(String(r.team_id)) >= 0; })) return;
          rows.forEach(function (r, i) {
            body.appendChild(h('div', { class: 'mp-row f' + (ids.indexOf(String(r.team_id)) >= 0 ? ' mine' : ''), 'data-id': 'mp-tr-' + gi + '-' + i },
              h('span', { class: 'mp-rank', text: String(r.rank) }), h('span', { class: 'grow ellipsis', text: r.team }),
              showLive && r.live ? h('span', { class: 'st-now ' + r.live.result, text: r.live.score }) : null,
              h('span', { class: 'mp-num', text: String(r.played) }), h('span', { class: 'mp-num', text: (r.gd > 0 ? '+' : '') + r.gd }),
              h('b', { class: 'mp-num', text: String(r.points) })));
          });
        });
      }
    } else if (tab === 'other') {
      var others = Logic.liveOthers(dayLeagues(), m.id);
      if (!others.length) body.appendChild(h('div', { class: 'sub', text: T('No other live matches right now') }));
      var pkeep = S.playing && S.playing.group ? [S.playing.group] : [];
      if (others.length) body.appendChild(h('div', { class: 'av-head sub' }, AV.st ? freeNowText(AV.st, pkeep) : ''));
      body._keep = pkeep;
      others.forEach(function (o) {
        var oh = panelHides(o), has = (o.channels || []).length, add = null;
        if (has) {
          // 1.34: the state of its channel for the second screen (dimmed with the reason when it cannot play now)
          add = h('div', { class: 'av-item btn f mp-add', 'data-id': 'mp-2-' + o.id },
            h('div', { class: 'av-title' }, h('span', { class: 'grow', text: '⧉ ' + T('Add as second screen') }), h('span', { class: 'av-badge' })), avLine());
          add._av = { g: null, keep: pkeep, leave: null };
          add._g = function () { add._av.g = matchGroup(o, pkeep, null); return add._av.g; };
          add._g();
          add.onclick = function () { add._g(); avChoose(add, function () { secondScreen(o); }); };
        }
        body.appendChild(h('div', { class: 'mp-other' },
          h('div', { class: 'mp-row f', 'data-id': 'mp-o-' + o.id, onclick: function () { if (has) switchToMatch(o); else toast(T('This match is not in your channels')); } },
            h('span', { class: 'sp-live', text: o.clock || '' }), h('span', { class: 'grow ellipsis', text: (o.home.short || o.home.name) + '  ' + panelScore(o, oh) + '  ' + (o.away.short || o.away.name) }),
            has ? h('span', { class: 'sub', text: '▶' }) : null),
          add));
      });
      if (others.length) setTimeout(function () { avWatch(function () { return MI.tab === 'other' && panelOpen() ? avPaint(body) : false; }); }, 0);
    } else if (tab === 'lineups') {
      var lus = D.lineups || [];
      if (!lus.length) body.appendChild(h('div', { class: 'sub', text: T('No lineups yet') }));
      lus.forEach(function (lu, li) {
        body.appendChild(h('div', { class: 'section', text: (lu.team === 'home' ? m.home.name : m.away.name) + (lu.formation ? ' · ' + lu.formation : '') }));
        (lu.starters || []).forEach(function (pl, i) {
          body.appendChild(h('div', { class: 'mp-row f', 'data-id': 'mp-lu-' + li + '-' + i }, h('span', { class: 'mp-rank', text: pl.number || '' }), h('span', { class: 'grow ellipsis', text: pl.name })));
        });
      });
    }
    el.appendChild(body);
    el.appendChild(h('div', { class: 'sub mp-hint', text: T('◀ ▶ tabs · Back closes') }));
    var f = (keep && el.querySelector('[data-id="' + keep + '"]')) || el.querySelector('[data-id="mp-tab-' + MI.tab + '"]');
    if (f) Nav.focus(f); else Nav.refresh();
  }
  /** Other matches: OK plays that match's channel; the panel follows it. */
  function switchToMatch(o) {
    watchChannel(matchIds(o));
    if (S.playing) S.playing.matchId = o.id;
    MI.matchId = o.id; MI.match = o; MI.table = null; MI.reveal = false; MI.tab = 'live';
    if (!panelOpen()) return openPanel(o.id);
    renderPanel('mp-tab-live');
    return loadPanel();
  }
  /** The match page's Watch: the channel, linked to this match (for the panel). */
  function watchMatch(m) {
    watchChannel(matchIds(m));
    if (S.playing && S.playing.mode === 'live') S.playing.matchId = m.id;
  }
  /** The match page's "Watch next to …": this match, and another live match as the second screen. */
  function watchNextTo(m) {
    return sportDayFresh().then(function () {
      var others = Logic.liveOthers(dayLeagues(), m.id).filter(function (o) { return (o.channels || []).length; });
      if (!others.length) {
        toast(T('No other live matches with a channel right now'));
        // 1.35: a recording can always be the second screen
        if (Logic.splitRecordings(S.library, S.upcoming, dayLeagues(), now()).length)
          dialog(T('Watch next to …'), [h('div', { class: 'sub', text: m.home.name + ' – ' + m.away.name }), h('p', { text: T('No other live matches with a channel right now') })], [
            btn('\u23FA ' + T('A recording instead…'), function () { closeDialog(); watchMatch(m); if (S.playing) pickSecond('rec'); }, 'primary', 'wn-recs'),
            btn(T('Close'), closeDialog)]);
        return;
      }
      // 1.34: each with its state: screen 1 will be this match's channel (the channel playing now makes way)
      var mg = null; matchIds(m).forEach(function (id) { if (!mg) mg = groupOf(id); });
      var keep = mg ? [mg] : [], leave = S.playing && S.playing.mode === 'live' && S.playing.group !== mg ? S.playing.group : null;
      var list = h('div', { class: 'av-list' }, others.slice(0, 8).map(function (o, i) {
        return avMatchItem(o, 'wn-' + o.id, keep, leave, function () {
          closeDialog(); watchMatch(m); if (S.playing) secondScreen(o, false, leave);
        }, !i);
      }));
      dialog(T('Watch next to …'), [h('div', { class: 'sub', text: m.home.name + ' – ' + m.away.name }),
        h('div', { class: 'av-head sub', text: T('Checking the streams…') }), list], [
        btn('\u23FA ' + T('A recording instead…'), function () { closeDialog(); avStop(); watchMatch(m); if (S.playing) pickSecond('rec'); }, null, 'wn-recs'),
        btn(T('Close'), closeDialog)]);
      var root = document.querySelector('#overlay .scrim:last-child'); if (root) root._keep = keep;
      avWatch(function () { return avPaint(root); });
    }, function (e) { toast(e.message); });
  }
  /** Keys while the panel is open; true when handled. */
  function panelKey(k, e) {
    if (k === K.BACK || k === K.ESC || k === K.BACKSPACE || k === K.BLUE) { closePanel(); return true; }
    var cur = Nav.current(), tabs = MI_TABS.map(function (t) { return t[0]; });
    if ((k === K.LEFT || k === K.RIGHT) && cur && cur.getAttribute('data-tab')) {
      var i = tabs.indexOf(MI.tab) + (k === K.LEFT ? -1 : 1);
      if (i >= 0 && i < tabs.length) setPanelTab(tabs[i]);
      return true;
    }
    if (k === K.CH_UP || k === K.CH_DOWN) return false;
    Nav.handle(e);
    return true;
  }

  // --- 1.32: a second screen (docs/API_SPLIT.md): a second live channel in a second <video> ---------------------------
  // Layouts, backdrop and sound are the viewer's choice (per profile, the "Split screen" sheet); YELLOW cycles the
  // layouts, ◀ ▶ select a screen (the sound follows unless "Both"), OK on the small one swaps, Back closes it.
  // An LG that cannot decode two videos: the second fails or does not start within 10 s -> closed, remembered on this
  // TV (splitFail), reported, and the match info panel instead.
  var SPLIT = { on: false, el: null, kind: null, g: null, v: null, rp: null, ended: false, url: '', matchId: null, sel: 0, big: 0, timer: null, started: false, retried: false,
    bgTimer: null, tick: null, seekTimer: null, posTimer: null, CHECK_MS: 10000 };
  /** 1.35: may p be screen 1 of a split screen? A live channel, or a recording from disk (also one being recorded);
   *  not a provider film (it has a stream of its own) nor the locked section. */
  function splitHost(p) { return !!p && (p.mode === 'live' || p.mode === 'reclive' || (p.mode === 'recording' && !!p.rec && !p.rec.vod && !p.rec.film)); }
  /** Is screen i (0, 1) a recording? */
  function screenIsRec(i) {
    if (i === 1) return SPLIT.on && SPLIT.kind === 'rec';
    return !!S.playing && (S.playing.mode === 'recording' || S.playing.mode === 'reclive');
  }
  function screenEnded(i) { return i === 1 ? SPLIT.on && SPLIT.ended : !!(S.playing && S.playing.ended); }
  function splitRect(i) { return Logic.splitRects(splitLayout(), SPLIT.big, panelOpen() ? 1344 : 1920, 1080)[i]; }
  var LAYOUT_NAMES = { side: 'Side by side', 'pip-br': 'Picture in picture, bottom right', 'pip-bl': 'Picture in picture, bottom left',
    'pip-tl': 'Picture in picture, top left', 'pip-tr': 'Picture in picture, top right', big: 'Big + small', stack: 'One above the other' };
  var BACKDROP_NAMES = { black: 'Black', theme: 'Theme colours', blur: 'Blurred picture', clubs: 'Club colours', score: 'Scoreboard', info: 'Live info' };
  var SOUND_NAMES = { '1': 'Screen 1', '2': 'Screen 2', both: 'Both' };
  function splitLayout() { var l = store.get('splitLayout', 'side'); return Logic.SPLIT_LAYOUTS.indexOf(l) >= 0 ? l : 'side'; }
  function splitSound() { var s = store.get('splitSound', '1'); return s === '2' || s === 'both' ? s : '1'; }
  function splitBackdrop() { var b = store.get('splitBackdrop', 'theme'); return Logic.BACKDROPS.indexOf(b) >= 0 ? b : 'theme'; }
  function place(el, r) { el.style.left = r.left + 'px'; el.style.top = r.top + 'px'; el.style.width = r.width + 'px'; el.style.height = r.height + 'px'; }
  function unplace(el) { el.style.left = ''; el.style.top = ''; el.style.width = ''; el.style.height = ''; el.style.zIndex = ''; }
  function splitPart(id, cls, before) {
    var el = document.getElementById(id);
    if (!el) { el = h(cls === 'video' ? 'video' : 'div', { id: id }); document.body.insertBefore(el, before || document.getElementById('app')); }
    return el;
  }
  /** Where the videos go: full screen, left of the panel, or the split layout (in the space left of the panel). */
  function layoutVideos() {
    var W = panelOpen() ? 1344 : 1920, H = 1080, frame = document.getElementById('split-frame');
    if (SPLIT.on && SPLIT.cmb) { comboLayout(); return; }
    if (SPLIT.on && SPLIT.el) {
      var l = splitLayout(), r = Logic.splitRects(l, SPLIT.big, W, H);
      place(video, r[0]); place(SPLIT.el, r[1]);
      video.style.zIndex = Logic.isSmall(l, SPLIT.big, 0) ? '2' : '1';
      SPLIT.el.style.zIndex = Logic.isSmall(l, SPLIT.big, 1) ? '2' : '1';
      frame = splitPart('split-frame', 'div');
      place(frame, r[SPLIT.sel]); frame.style.display = 'block';
      [0, 1].forEach(function (i) { var e = document.getElementById('split-end' + i); if (e) { place(e, r[i]); e.classList.toggle('sel', SPLIT.sel === i); } });
      var ps = document.getElementById('split-pos'); if (ps) place(ps, { left: r[1].left, top: r[1].top + r[1].height - 64, width: r[1].width, height: 64 });
      applySound();
      renderBackdrop();
      return;
    }
    if (frame) frame.style.display = 'none';
    if (panelOpen()) place(video, Logic.fitRect(0, 0, W, H)); else unplace(video);
  }
  function applySound() {
    if (!SPLIT.on || !SPLIT.el) { video.muted = false; video.volume = 1; return; }
    var a = Logic.splitAudio(splitSound(), SPLIT.sel);
    video.muted = a[0].muted; video.volume = a[0].volume;
    SPLIT.el.muted = a[1].muted; SPLIT.el.volume = a[1].volume;
  }
  /** "ESPN 1 (recording 'PSV – Ajax'), NPO 1 (watching)" from the uses of /streams/status. */
  function usesText(uses) {
    return (uses || []).map(function (u) {
      var what = u.kind === 'recording' ? T('recording') + (u.title ? " '" + u.title + "'" : '') : u.kind === 'film' ? T('a film') : T('watching');
      return (u.channel || '?') + ' (' + what + (u.who ? ' · ' + u.who : '') + ')';
    }).join(', ');
  }
  /** "Both streams are in use: ESPN 1 (recording 'PSV – Ajax'), NPO 1 (watching)." from /streams/status. */
  function busyText(st) {
    var n = st.total || 1;
    var head = n === 1 ? T('The stream is in use: ') : n === 2 ? T('Both streams are in use: ') : T('All %s streams are in use: ').replace('%s', n);
    return head + usesText(st.uses) + '.';
  }

  // --- 1.34: two servers (docs/PARTNER.md): which channels can still be the second screen -------------------------
  // Every server (source) has its own streams: a Dutch channel next to a Turkish one needs one free stream on each,
  // two Dutch channels two on the Pi. Wherever the second screen is chosen, each channel shows whether it can play
  // and why not; GET /streams/status is asked when a picker opens and every 15 s while it is open.
  var AV = { st: null, at: 0, timer: null, paint: null };
  /** The name of a server: the partner's own name ("Turkey"), the Pi's own channels "Netherlands". */
  function srcLabel(source, name) {
    if (name) return name;
    if (source === 'partner') { var c = (S.channels || []).filter(function (x) { return x.source === 'partner' && x.source_name; })[0]; return c ? c.source_name : T('Partner server'); }
    return T('Netherlands');
  }
  /** A small badge with the server of a partner channel (the Pi's own channels: none, unless `always`). */
  function srcBadge(source, name, always) {
    if ((source || 'local') !== 'partner' && !always) return null;
    return h('span', { class: 'src-badge' + ((source || 'local') === 'partner' ? ' partner' : ''), text: srcLabel(source || 'local', name) });
  }
  function groupBadge(g, always) { return g ? srcBadge(g.source, g.sourceName, always) : null; }
  /** The one line under a channel in a picker: "Free", or why it cannot play now. */
  function availText(a, st) {
    var who = srcLabel(a.source, a.name);
    switch (a.why) {
      case 'free': return T('Free');
      case 'shared': return T('Free · already playing, no extra stream');
      case 'current': return T('On screen now');
      case 'same': return T('On the other screen');
      case 'single': return T('Split screen needs a second stream from the provider');
      case 'unreachable': return T('%s is not reachable').replace('%s', who);
      case 'unknown': return T('%s: no stream information').replace('%s', who);
      default:
        if (!a.many && st) return busyText(st);
        return T('%s stream in use').replace('%s', who) + (a.uses.length ? ': ' + usesText(a.uses) : '');
    }
  }
  /** "Free now: Turkey (1) · Netherlands (0)". */
  function freeNowText(st, keep) {
    var f = Logic.freeNow(st, keep);
    if (f.length === 1) return T('Free now: ') + f[0].free;
    return T('Free now: ') + f.map(function (x) { return srcLabel(x.source, x.name) + ' (' + x.free + ')'; }).join(' · ');
  }
  function avLoad() { return api('GET', '/streams/status').then(function (st) { AV.st = st; AV.at = Date.now(); return st; }); }
  function avStop() { clearInterval(AV.timer); AV.timer = null; AV.paint = null; }
  /** Ask the status now and every 15 s; paint() redraws the states, and answers false once its view is gone. */
  function avWatch(paint) {
    avStop();
    AV.paint = paint;
    var run = function () {
      if (AV.paint !== paint) return;
      if (paint() === false) { avStop(); return; }
      avLoad().then(function () { if (AV.paint === paint && paint() === false) avStop(); }, function () { /* the last answer stays */ });
    };
    run();
    AV.timer = setInterval(run, 15000);
  }
  /** The screens that stay when `g` is chosen in a picker, and the one it replaces (ctx: {keep: [groups], leave}). */
  function avOf(el) { var x = el._av; return x && x.g ? Logic.channelAvail(AV.st, x.g, x.keep, x.leave) : null; }
  /** Redraw the state of one channel in a picker (dimmed + the reason, or a green dot + Free). */
  function avPaintItem(el) {
    if (!el._av) return;
    if (el._g) el._g();
    var a = AV.st && el._av.g ? avOf(el) : null, line = el.querySelector('.av-line'), bx = el.querySelector('.av-badge');
    if (bx) { bx.innerHTML = ''; var bd = groupBadge(el._av.g, twoServers()); if (bd) bx.appendChild(bd); }
    if (!el._av.g) { el.classList.add('av-no'); if (line) line.textContent = T('This channel is not in your channel list'); return; }
    el.classList.toggle('av-no', !!a && !a.ok);
    el.classList.toggle('av-ok', !!a && a.ok);
    if (line) line.textContent = a ? availText(a, AV.st) : T('Checking the streams…');
  }
  /** Redraw the states of every channel in `root` and its "Free now" line; false when it is gone. */
  function avPaint(root) {
    if (!root || !document.body.contains(root)) return false;
    var items = root.querySelectorAll('.av-item');
    for (var i = 0; i < items.length; i++) avPaintItem(items[i]);
    var head = root.querySelector('.av-head');
    if (head && AV.st) head.textContent = freeNowText(AV.st, root._keep || []);
    return true;
  }
  /** The state line (dot + text) for a channel in a picker. */
  function avLine() { return h('div', { class: 'av-state' }, h('span', { class: 'av-dot' }), h('span', { class: 'av-line', text: T('Checking the streams…') })); }
  /** The best channel group of a match for the second screen (one that can play, else the first one). */
  function matchGroup(o, keep, leave) {
    var gs = [];
    matchIds(o).forEach(function (id) { var g = groupOf(id); if (g && gs.indexOf(g) < 0) gs.push(g); });
    if (!gs.length) return null;
    if (AV.st) for (var i = 0; i < gs.length; i++) if (Logic.channelAvail(AV.st, gs[i], keep, leave).ok) return gs[i];
    return gs[0];
  }
  /** Two servers (a partner): the server badge goes on every channel in a picker. */
  function twoServers() {
    return AV.st ? Logic.streamSources(AV.st).length > 1 : (S.channels || []).some(function (c) { return c.source === 'partner'; });
  }
  /** A match in a picker: the teams, its channel with the server badge, its state. */
  function avMatchItem(o, id, keep, leave, onok, primary) {
    var el = h('div', { class: 'av-item btn f' + (primary ? ' primary' : ''), 'data-id': id },
      h('div', { class: 'av-title' }, h('span', { class: 'grow ellipsis', text: (o.home.short || o.home.name) + ' – ' + (o.away.short || o.away.name) + ' · ' + matchChannels(o) }),
        h('span', { class: 'av-badge' })),
      avLine());
    el._av = { g: null, keep: keep, leave: leave };
    el._g = function () { el._av.g = matchGroup(o, keep, leave); return el._av.g; };
    el._g();
    el.onclick = function () { el._g(); avChoose(el, onok); };
    return el;
  }
  /** OK on a channel in a picker: a playable one opens; another one says why (and the next steps follow in onok). */
  function avChoose(el, onok) {
    var a = AV.st ? avOf(el) : null;
    if (a && !a.ok) toast(availText(a, AV.st));
    onok(el._av.g, a);
  }
  /** The OSD "Second screen": tabs Live channels (the other live matches and every channel, each with its state;
   *  "Free now" on top) and (1.35) Recordings (from disk: no stream needed, always free). Screen 1 may be a recording.
   *  No stream free for a live channel: it opens on Recordings ("Choose a recording instead"); `stay`: the viewer chose
   *  the Live tab, it stays. */
  function pickSecond(tab, stay) {
    var p = S.playing;
    if (!splitHost(p)) return Promise.resolve();
    var keep = p.mode === 'live' ? [p.group] : [], leave = SPLIT.on ? SPLIT.g : null;
    return sportDayFresh().then(null, function () { return null; }).then(function () {
      if (S.playing !== p) return;
      var tabs = h('div', { class: 'tabs sp2-tabs' },
        btn('📺 ' + T('Live channels'), function () { closeDialog(); avStop(); pickSecond('live', true); }, tab !== 'rec' ? 'on' : '', 'sp2-tab-live'),
        btn('⏺ ' + T('Recordings'), function () { closeDialog(); avStop(); pickSecond('rec'); }, tab === 'rec' ? 'on' : '', 'sp2-tab-rec'));
      if (tab === 'rec') { avStop(); pickRecordings(p, tabs, stay === 'busy'); return; }
      var others = Logic.liveOthers(dayLeagues(), p.matchId);
      others = others.filter(function (o) { return (o.channels || []).length && matchIds(o).some(function (id) { var g = groupOf(id); return g && g !== p.group; }); });
      var list = h('div', { class: 'av-list' });
      others.slice(0, 8).forEach(function (o, i) {
        list.appendChild(avMatchItem(o, 'sp2-' + o.id, keep, leave, function () { closeDialog(); secondScreen(o, false, leave); }, !i));
      });
      if (!others.length) list.appendChild(h('div', { class: 'sub', text: T('No other live matches with a channel right now') }));
      var body = h('div', null, tabs, h('div', { class: 'av-head sub', text: AV.st ? freeNowText(AV.st, keep) : T('Checking the streams…') }),
        h('div', { class: 'sub', text: others.length ? T('Which match or channel next to this one?') : T('Which channel next to this one?') }), list);
      dialog(T('Second screen'), body, [
        btn('☰ ' + T('Choose a channel…'), function () { closeDialog(); channelList(undefined, 'second'); }, others.length ? null : 'primary', 'sp2-channels'),
        btn(T('Close'), closeDialog, null, 'sp2-close')]);
      if (others.length) Nav.refresh('sp2-' + others[0].id);
      var root = document.querySelector('#overlay .scrim:last-child'); if (root) root._keep = keep;
      avWatch(function () {
        var alive = avPaint(root);
        if (!alive || !AV.st || !Logic.noFreeStream(AV.st, keep)) return alive;
        var head = root.querySelector('.av-head');
        if (head) head.textContent = freeNowText(AV.st, keep) + ' · ' + T('Choose a recording instead');
        // 1.35: no stream free anywhere: to the recordings (once; the Live tab chosen by hand stays)
        if (!stay) { setTimeout(function () { if (document.body.contains(root)) { closeDialog(); pickSecond('rec', 'busy'); } }, 0); return false; }
        return alive;
      });
    });
  }
  /** The line under a recording in the pickers: always free (from disk, no provider stream). */
  function recFreeText() { return T('Free') + ' · ' + T('From the recording: no stream needed'); }
  /** The Recordings tab of the second-screen picker: being recorded and recent ones, matches of today first. */
  function pickRecordings(p, tabs, busy) {
    var entries = Logic.splitRecordings(S.library, S.upcoming, dayLeagues(), now());
    var onScreen = [p.mode === 'recording' ? p.rec.id : p.mode === 'reclive' ? p.recId : null, SPLIT.on && SPLIT.rp ? SPLIT.rp.rec.id : null];
    var list = h('div', { class: 'av-list' });
    entries.forEach(function (e) { list.appendChild(recPickItem(e, onScreen.indexOf(e.id) >= 0)); });
    if (!entries.length) list.appendChild(h('div', { class: 'sub', text: S.library === null ? T('Loading…') : T('No recordings') }));
    var head = busy && AV.st ? T('No stream free for a live channel') + ' (' + freeNowText(AV.st, p.mode === 'live' ? [p.group] : []) + ') · ' + T('Choose a recording instead')
      : T('From the recording: no stream needed');
    dialog(T('Second screen'), h('div', null, tabs, h('div', { class: 'av-head sub sp2-rechead', text: head }),
      h('div', { class: 'sub', text: T('Which recording next to this one?') }), list),
      [btn(T('Close'), closeDialog, null, 'sp2-close')]);
    var first = entries.filter(function (e) { return onScreen.indexOf(e.id) < 0; })[0];
    if (first) Nav.refresh('sp2-r-' + first.id);
  }
  /** A recording in a picker: title, channel, when, its server, and the green "Free" line. */
  function recPickItem(e, onScreen) {
    var r = e.rec, pos = e.live ? null : resumeAt(r);
    var when = e.live ? T('Recording now') + ' · ' + fmtTime(r.start) + '–' + fmtTime(r.end)
      : fmtDay(r.start) + ' ' + fmtTime(r.start) + ' · ' + fmtDur(r.duration_s || 0);
    var el = h('div', { class: 'av-item btn f ' + (onScreen ? 'av-no' : 'av-ok'), 'data-id': 'sp2-r-' + e.id },
      h('div', { class: 'av-title' }, h('span', { class: 'grow ellipsis', text: (e.live ? '● ' : '') + r.title + (r.channel ? ' · ' + r.channel : '') }),
        h('span', { class: 'av-badge' }, srcBadge(r.source))),
      h('div', { class: 'sub ellipsis sp2-when', text: when + (pos ? ' · ' + T('Resume at ') + fmtDur(pos) : '') + (e.today && e.match ? ' · ⚽ ' + T('Today') : '') }),
      h('div', { class: 'av-state' }, h('span', { class: 'av-dot' }), h('span', { class: 'av-line', text: onScreen ? T('On screen now') : recFreeText() })));
    el.onclick = function () {
      if (onScreen) { toast(T('On screen now')); return; }
      closeDialog();
      if (!e.live) { startSplitRec(e, null); return; }
      dialog(r.title, [h('div', { class: 'sub', text: when }), h('p', { class: 'sub', text: recFreeText() })], [
        btn('● ' + T('Watch live'), function () { closeDialog(); startSplitRec(e, 'live'); }, 'primary', 'sp2-rl-live', true),
        btn(T('From the start'), function () { closeDialog(); startSplitRec(e, 'start'); }, null, 'sp2-rl-start'),
        btn(T('Close'), closeDialog)]);
    };
    return el;
  }
  /** Open match o as the second screen, after asking /streams/status; `leave`: the channel that makes way (screen 1
   *  just before, the match page's "Watch next to …" switched it; or the second screen being replaced). */
  function secondScreen(o, force, leave) {
    var p = S.playing;
    if (!splitHost(p)) { toast(T('Start a live channel first')); return Promise.resolve(); }
    var ids = matchIds(o), gs = [];
    ids.forEach(function (id) { var g = groupOf(id); if (g && gs.indexOf(g) < 0) gs.push(g); });
    if (!gs.length) { toast(T('This channel is not in your channel list')); return Promise.resolve(); }
    if (gs.length === 1 && gs[0] === p.group) { toast(T('That match is on this channel already')); return Promise.resolve(); }
    gs = gs.filter(function (g) { return g !== p.group; });
    return openSecond(gs, o.id, force, leave, ids);
  }
  /** The variant of group g to show as the second screen (the one the match lists first, else the usual pick). */
  function variantFor(g, ids) {
    for (var i = 0; i < (ids || []).length; i++) { var v = g.variants.filter(function (x) { return x.id === ids[i]; })[0]; if (v) return v; }
    return pick(g);
  }
  /** This TV could not play two videos last time: ask first (Try again runs `again`). */
  function splitFailedAsk(again, matchId) {
    if (!store.get('splitFail', null) || comboWanted()) return false;      // 1.36: one combined video works on every TV
    dialog(T('Second screen'), [h('p', { text: T('This TV could not play two videos at the same time last time.') })], [
      btn(T('Try again'), function () { closeDialog(); store.set('splitFail', null); again(); }, 'primary', 'sp2-retry'),
      matchId ? btn('⚽ ' + T('Match info instead'), function () { closeDialog(); openPanel(matchId); }, null, 'sp2-info') : null,
      btn(T('Close'), closeDialog)]);
    return true;
  }
  /** "Choose a recording instead" (1.35): the Recordings tab of the picker. */
  function recInsteadBtn(primary) { return btn('⏺ ' + T('Choose a recording instead'), function () { closeDialog(); pickSecond('rec'); }, primary ? 'primary' : null, 'sp2-recs'); }
  /** Open the first of the channel groups `gs` that can play next to screen 1; else say why, with the match info
   *  and the recordings. */
  function openSecond(gs, matchId, force, leave, ids) {
    var p = S.playing;
    if (!force && splitFailedAsk(function () { openSecond(gs, matchId, true, leave, ids); }, matchId)) return Promise.resolve();
    return avLoad().then(function (st) {
      var keep = p.mode === 'live' ? [p.group] : [], a = null, g = null;
      for (var i = 0; i < gs.length && !g; i++) { a = Logic.channelAvail(st, gs[i], keep, leave); if (a.ok) g = gs[i]; }
      if (!g) {
        a = Logic.channelAvail(st, gs[0], keep, leave);
        dialog(T('Second screen'), [h('p', { text: availText(a, st) + ' · ' + T('Choose a recording instead') }),
          a.many && a.why === 'busy' ? h('div', { class: 'sub', text: freeNowText(st, keep) }) : null], [
          matchId ? btn('⚽ ' + T('Match info instead'), function () { closeDialog(); openPanel(matchId); }, 'primary', 'sp2-info') : null,
          recInsteadBtn(!matchId),
          btn(T('Close'), closeDialog, null, 'sp2-close')]);
        return;
      }
      startSplit(g, variantFor(g, ids), matchId);
    }, function (e) { toast(e.message); });
  }
  /** The second <video> and the split state; o: {kind 'live'|'rec', g, v, url, matchId}. */
  function splitBegin(o) {
    if (panelOpen()) closePanel();
    closeSplit(true);
    var el = splitPart('video2', 'video', video.nextSibling);
    el.setAttribute('preload', 'auto');
    el.onplaying = function () { SPLIT.started = true; clearTimeout(SPLIT.timer); };
    el.onerror = function () { splitFail('error ' + (el.error ? el.error.code : 0)); };
    el.onended = function () { splitEnded(); };
    SPLIT.on = true; SPLIT.el = el; SPLIT.kind = o.kind; SPLIT.g = o.g || null; SPLIT.v = o.v || null; SPLIT.rp = null; SPLIT.ended = false;
    SPLIT.url = o.url || ''; SPLIT.matchId = o.matchId || null; SPLIT.started = false; SPLIT.retried = false;
    SPLIT.big = 0; SPLIT.sel = splitSound() === '2' ? 1 : 0;
    var p = S.playing;           // screen 1 a recording of a match of today: its club colours / scoreboard too
    if (p && p.mode === 'recording' && !p.splitMatch) { var m0 = Logic.recMatch(dayLeagues(), p.rec); p.splitMatch = m0 ? m0.id : null; }
    document.body.classList.add('split-on');
    el.muted = true;
    if (SPLIT.url) { el.src = SPLIT.url; el.load(); var r = el.play(); if (r && r.catch) r.catch(function () {}); }
    layoutVideos();
    hideOsd();                         // ◀ ▶ YELLOW OK work on the screens straight away
    clearTimeout(SPLIT.timer); SPLIT.timer = setTimeout(splitCheckStart, SPLIT.CHECK_MS);
    clearInterval(SPLIT.tick); SPLIT.tick = setInterval(function () { sportDayFresh(true).then(renderBackdrop, function () {}); }, 30000);
    return el;
  }
  function startSplit(g, v, matchId, legacy) {
    var url = (v.streams && (v.streams.ts || v.streams.direct)) || '';
    if (!url) { toast(T('This channel has no stream')); return; }
    if (!legacy && comboWanted()) {
      if (!comboScreen2({ kind: 'live', g: g, v: v, matchId: matchId })) comboBegin({ kind: 'live', g: g, v: v, matchId: matchId }, function () { startSplit(g, v, matchId, true); });
      toast(T('Second screen: ') + g.name + (screenIsRec(0) ? T(' · ◀ ▶ 1 min on the selected recording · OK other screen · Back closes') : T(' · ◀ ▶ sound · YELLOW layout · Back closes')));
      return;
    }
    splitBegin({ kind: 'live', g: g, v: v, url: url, matchId: matchId });
    toast(T('Second screen: ') + g.name + (screenIsRec(0) ? T(' · ◀ ▶ 1 min on the selected recording · OK other screen · Back closes') : T(' · ◀ ▶ sound · YELLOW layout · Back closes')));
  }

  // --- 1.35: a recording as the second screen (docs/API_SPLIT.md: from disk, no provider stream) ----------------------
  // It has its own position: ◀ ▶ ⏪ ⏩ seek the selected screen when it is a recording (a live one stays live), OK
  // selects the other screen (or swaps a small one), the progress is saved like normal playback, and at the end the
  // screen shows "Ended" with Replay / Close. A recording being recorded plays live or from the start.
  /** e: an entry of Logic.splitRecordings; how: 'live' / 'start' (being recorded), else from where it was left. */
  function startSplitRec(e, how, force) {
    var p = S.playing, r = e.rec;
    if (!splitHost(p)) return;
    if (!force && splitFailedAsk(function () { startSplitRec(e, how, true); }, null)) return;
    if (!e.live && !orderedSources(r).length) { toast(T('This recording is not reachable from here')); return; }
    if (how !== 'legacy' && comboWanted()) {
      var rp0 = { rec: r, live: !!e.live, byte: 0, offset: e.live ? 0 : resumeAt(r) || 0, at0: e.live ? (how === 'start' ? (r.start || 0) : nowS()) : 0, start: e.live && how === 'start' };
      var o0 = { kind: 'rec', matchId: e.match ? e.match.id : null, rp: rp0 };
      if (!comboScreen2(o0)) comboBegin(o0, function () { startSplitRec(e, e.live ? how : 'legacy', true); });
      toast(T('Second screen: ') + r.title + T(' · ◀ ▶ 1 min on the selected recording · OK other screen · Back closes'));
      return;
    }
    if (how === 'legacy') how = null;
    splitBegin({ kind: 'rec', matchId: e.match ? e.match.id : null });
    SPLIT.rp = { rec: r, live: !!e.live, byte: 0, offset: 0, at0: 0 };
    if (e.live) splitRecLiveAt(how === 'start' ? (r.start || 0) : null);
    else splitRecAt(resumeAt(r) || 0);
    toast(T('Second screen: ') + r.title + T(' · ◀ ▶ 1 min on the selected recording · OK other screen · Back closes'));
  }
  function splitSrc(url, startS) {
    var el = SPLIT.el; if (!el) return;
    SPLIT.url = url;
    el.src = url; el.load();
    if (startS > 0) {
      var once = function () { el.removeEventListener('loadedmetadata', once); try { el.currentTime = startS; } catch (x) { /* not seekable */ } };
      el.addEventListener('loadedmetadata', once);
    }
    var r = el.play(); if (r && r.catch) r.catch(function () {});
  }
  /** The finished recording of screen 2 from second t (a TS file starts at the matching byte, as on screen 1). */
  function splitRecAt(t) {
    var rp = SPLIT.rp; if (!rp) return;
    var r = rp.rec, src = orderedSources(r)[0];
    splitEndedOff(1);
    if (SPLIT.cmb) { comboRebase(); comboJump(1); rp.offset = Math.max(0, t); rp.byte = 0; comboApply(true); return; }
    var byte = Logic.seekByte(t, r.duration_s || 0, Logic.recSize(r));
    rp.byte = byte; rp.offset = byte > 0 ? t : 0;
    var startS = byte > 0 ? 0 : t;
    var get = src && src.where === 'home' ? Promise.resolve(Logic.homeSkipUrl(src.url, byte)) : mediaLink(Logic.filePath(r.id, byte));
    get.then(function (url) { if (SPLIT.rp === rp) splitSrc(url, startS); }, function (x) { if (SPLIT.rp === rp) { toast(x.message); closeSplit(); } });
  }
  /** A recording being recorded on screen 2 from moment `at` (unix time; its start = from the start; null = live). */
  function splitRecLiveAt(at) {
    var rp = SPLIT.rp; if (!rp) return;
    splitEndedOff(1);
    if (SPLIT.cmb) comboRebase();
    rp.at0 = at === null ? nowS() : at; rp.offset = 0;
    if (SPLIT.cmb) { rp.start = at !== null && at <= (rp.rec.start || 0) + 1; comboJump(1); comboApply(true); return; }
    var q = at === null ? '' : at <= (rp.rec.start || 0) + 1 ? '?from=start' : '?at=' + at.toFixed(1);
    mediaLink('/recordings/' + rp.rec.id + '/live' + q).then(function (url) { if (SPLIT.rp === rp) splitSrc(url, 0); },
      function (x) { if (SPLIT.rp === rp) { toast(x.message); closeSplit(); } });
  }
  /** Where screen 2's recording is: seconds into it, or (being recorded) the moment on screen. */
  function splitRecPos() {
    var rp = SPLIT.rp, t = SPLIT.cmb ? comboEl() : SPLIT.el ? SPLIT.el.currentTime || 0 : 0;
    return rp ? (rp.live ? rp.at0 + t : rp.offset + t) : 0;
  }
  /** ◀ ▶ ⏪ ⏩ on screen 2: one minute a press; presses add up, the jump comes 0.8 s after the last. */
  function splitSeekBy(dir) {
    var rp = SPLIT.rp; if (!rp || SPLIT.ended) return;
    var base = rp.seekTo !== undefined ? rp.seekTo : splitRecPos();
    rp.seekTo = rp.live ? Math.max(rp.rec.start || 0, Math.min(nowS(), base + dir * TS_STEP)) : Logic.seekTarget(base, dir * SEEK_STEP, rp.rec.duration_s || 0);
    splitPosShow();
    clearTimeout(SPLIT.seekTimer); SPLIT.seekTimer = setTimeout(splitApplySeek, 800);
  }
  function splitApplySeek() {
    var rp = SPLIT.on ? SPLIT.rp : null; if (!rp || rp.seekTo === undefined) return;
    var t = rp.seekTo; delete rp.seekTo;
    if (rp.live) splitRecLiveAt(Logic.recLiveTarget(t, 0, rp.rec.start, nowS())); else splitRecAt(t);
    splitPosShow();
  }
  /** The title and position of screen 2's recording, on it, for 4 s. */
  function splitPosShow() {
    if (!SPLIT.on || SPLIT.kind !== 'rec' || !SPLIT.rp) return;
    var rp = SPLIT.rp, el = splitPart('split-pos', 'div'), cur = splitRecPos(), at = rp.seekTo !== undefined ? rp.seekTo : cur;
    var arrow = rp.seekTo !== undefined ? (at >= cur ? '⏩ ' : '⏪ ') : '';
    var where = rp.live ? (nowS() - at < 8 ? '● ' + T('Live') : clock(nowS() - at) + T(' behind live')) : clock(at) + T(' of ') + clock(rp.rec.duration_s || 0);
    el.textContent = rp.rec.title + ' · ' + arrow + where;
    var r = splitRect(1); place(el, { left: r.left, top: r.top + r.height - 64, width: r.width, height: 64 });
    el.style.display = 'block';
    clearTimeout(SPLIT.posTimer); SPLIT.posTimer = setTimeout(function () { el.style.display = 'none'; }, 4000);
  }
  /** Screen 2's progress, like normal playback (PUT /progress/{id}); not for one being recorded (as on screen 1). */
  function splitSaveProgress(ended) {
    var rp = SPLIT.on && SPLIT.kind === 'rec' ? SPLIT.rp : null;
    if (!rp || rp.live || !S.token || (!SPLIT.el && !SPLIT.cmb)) return;
    var r = rp.rec, pos = splitRecPos(), dur = r.duration_s || (SPLIT.el && isFinite(SPLIT.el.duration) ? SPLIT.el.duration : 0);
    var watched = Logic.finished(pos, dur, ended);
    if (pos < 5 && !watched) return;
    r.progress = { position_s: pos, position_byte: rp.byte || 0, duration_s: dur, watched: watched ? 1 : 0, updated_at: now() };
    api('PUT', '/progress/' + r.id, { position_s: pos, position_byte: rp.byte || 0, duration_s: dur, watched: watched }).catch(function () {});
  }
  /** A recording ended on screen i: "Ended" on it, with Replay (OK when selected) and Close (Back). */
  function splitShowEnded(i) {
    if (!SPLIT.on) return;
    if (i === 1) SPLIT.ended = true; else if (S.playing) S.playing.ended = true;
    var box = splitPart('split-end' + i, 'div');
    box.className = 'split-end'; box.innerHTML = '';
    box.appendChild(h('div', { class: 'se-in' },
      h('div', { class: 'se-t', text: T('Ended') }),
      h('div', { class: 'se-b' },
        h('span', { class: 'se-btn', 'data-id': 'se-replay' + i, text: '↻ ' + T('Replay'), onclick: function () { splitReplay(i); } }),
        h('span', { class: 'se-btn', 'data-id': 'se-close' + i, text: '✕ ' + T('Close'), onclick: function () { splitCloseScreen(i); } })),
      h('div', { class: 'se-k', text: T('OK replays (select it first) · Back closes it') })));
    layoutVideos();
  }
  function splitEndedOff(i) {
    if (i === 1) SPLIT.ended = false; else if (S.playing) delete S.playing.ended;
    var b = document.getElementById('split-end' + i); if (b) b.remove();
  }
  /** Replay the ended recording of screen i from the start. */
  function splitReplay(i) {
    if (i === 1) { var rp = SPLIT.rp; if (!rp) return; if (rp.live) splitRecLiveAt(rp.rec.start || 0); else splitRecAt(0); return; }
    if (SPLIT.cmb && S.playing && S.playing.mode === 'recording') { comboRebase(); comboJump(0); S.playing.offset = 0; S.playing.byte = 0; splitEndedOff(0); comboApply(true); return; }
    var p = S.playing; if (!p) return;
    if (p.mode === 'recording') playRecording(p.rec, 0, 0, 0);
    else if (p.mode === 'reclive') playRecLive(p.recId, p.recTitle || p.title, true);
  }
  function splitCloseScreen(i) {
    if (i === 1) { closeSplit(); toast(T('Second screen closed')); renderOsd(true); return; }
    closeFirst();
  }
  /** Close screen 1 (its recording ended): screen 2 goes on full screen, from where it is. */
  function closeFirst() {
    if (!SPLIT.on) { stopVideo(true); return; }
    var kind = SPLIT.kind, g = SPLIT.g, v = SPLIT.v, rp = SPLIT.rp, pos = rp ? splitRecPos() : 0, ended2 = SPLIT.ended;
    saveProgress(false);
    closeSplit(true);
    if (ended2 || (!g && !rp)) { stopVideo(true); return; }
    document.getElementById('overlay').innerHTML = '';
    if (kind === 'live') { playLive(g, v); return; }
    if (rp.live) {
      S.playing = { mode: 'reclive', recId: rp.rec.id, recTitle: rp.rec.title, title: rp.rec.title + T(' · recording') };
      var at = Logic.recLiveTarget(pos, 0, rp.rec.start, nowS());
      if (at === null) recLiveLive(S.playing); else recLiveAt(S.playing, at);
      return;
    }
    playFrom(rp.rec, pos);
  }
  /** The keys of the split screen (no buttons on the screen); true when handled. */
  function splitKey(k) {
    var sel = SPLIT.sel;
    if (k === K.YELLOW) { cycleLayout(); return true; }
    if (k === K.OK) {
      if (screenEnded(sel)) { splitReplay(sel); return true; }
      if (!splitOk()) splitOther();
      return true;
    }
    if (k === K.LEFT || k === K.RIGHT) {
      if (screenIsRec(sel) && !screenEnded(sel)) { splitSeekScreen(sel, k === K.LEFT ? -1 : 1); return true; }
      splitSelect(k); return true;
    }
    if (k === K.REW || k === K.FF) {
      if (screenIsRec(sel)) { if (!screenEnded(sel)) splitSeekScreen(sel, k === K.REW ? -1 : 1); return true; }
      if (sel === 1) { toast(T('The second screen is live: it stays live')); return true; }
      return false;                    // screen 1 live: pause and rewind as always
    }
    if ((k === K.PAUSE || k === K.PLAY) && SPLIT.cmb) { comboNoPause(); return true; }
    if ((k === K.PAUSE || k === K.PLAY) && sel === 1 && SPLIT.kind === 'rec' && SPLIT.el && !SPLIT.ended) {
      var el = SPLIT.el;
      if (k === K.PLAY && el.paused || k === K.PAUSE && !el.paused) {
        if (el.paused) { var r = el.play(); if (r && r.catch) r.catch(function () {}); } else { el.pause(); splitSaveProgress(false); }
      }
      splitPosShow();
      return true;
    }
    return false;
  }
  /** Seek the recording of screen i by one step back (-1) or forward (1). */
  function splitSeekScreen(i, dir) {
    if (i === 1) { splitSeekBy(dir); return; }
    var p = S.playing;
    if (p.mode === 'recording') seekBy(dir * SEEK_STEP);
    else if (p.mode === 'reclive') recLiveSeek(p, dir * TS_STEP);
  }
  /** Select the other screen (the sound goes with it, unless "Both"). */
  function splitOther() {
    SPLIT.sel = 1 - SPLIT.sel;
    if (splitSound() !== 'both') store.set('splitSound', SPLIT.sel ? '2' : '1');
    layoutVideos();
    if (SPLIT.sel === 1) splitPosShow();
  }
  /** The split screen buttons of the OSD (live and recordings on screen 1). */
  function splitButtons(b) {
    if (!SPLIT.on) { b('⧉ ' + (store.get('splitFail', null) && !comboWanted() ? T('Second screen (did not work on this TV)') : T('Second screen')), function () { pickSecond(); }, 'ctl-split'); return; }
    b('⊞ ' + T('Layout'), function () { cycleLayout(); }, 'ctl-layout');
    b('🔊 ' + T(SOUND_NAMES[splitSound()]), function () { cycleSound(); renderOsd(true); }, 'ctl-sound');
    b('⇄ ' + T('Other screen'), function () { splitOther(); renderOsd(true); }, 'ctl-other');
    b('⧉ ' + T('Change second screen'), function () { pickSecond(); }, 'ctl-split2');
    b('⚙ ' + T('Split screen'), function () { splitSettings(); }, 'ctl-splitset');
    b('✕ ' + T('Close second screen'), function () { closeSplit(); renderOsd(true); }, 'ctl-split-close');
  }
  function splitCheckStart() { if (SPLIT.on && !SPLIT.started) splitFail('no picture within ' + Math.round(SPLIT.CHECK_MS / 1000) + ' s'); }
  /** The second video failed: close it, remember it on this TV, report it, the match info instead. */
  function splitFail(why) {
    if (!SPLIT.on) return;
    var mid = SPLIT.matchId, name = SPLIT.g ? SPLIT.g.name : SPLIT.rp ? SPLIT.rp.rec.title : '';
    if (SPLIT.started) {          // it played: a lost stream, not this TV (a recording may have taken the slot)
      var lost = SPLIT.g, main = S.playing && S.playing.mode === 'live' ? S.playing.group : null;
      closeSplit();
      if (!lost) { toast(T('The second screen stopped')); return; }
      avLoad().then(function (st) {
        var a = Logic.channelAvail(st, lost, main ? [main] : [], null);
        toast(!a.ok && a.why !== 'single' ? availText(a, st) : T('The second screen stopped'));
      }, function () { toast(T('The second screen stopped')); });
      return;
    }
    var live = SPLIT.kind === 'live';
    closeSplit();
    if (why.indexOf('no picture') === 0) {
      // it did not come in time (the stream was slow, the server was busy): this TV may still be able to play two
      // videos, so it is not remembered as a TV that cannot
      report('player', 'Second screen (split) did not start in time: ' + why, navigator.userAgent, 'split ' + name);
      toast(T('The second screen did not start in time'));
      if (mid && live && S.playing && S.playing.mode === 'live') openPanel(mid);
      return;
    }
    store.set('splitFail', { at: now(), why: why });
    report('player', 'Second screen (split) failed: ' + why, navigator.userAgent, 'split ' + name);
    toast(T('This TV cannot play two videos at the same time'));
    if (mid && live && S.playing && S.playing.mode === 'live') openPanel(mid);
  }
  function splitEnded() {
    if (!SPLIT.on) return;
    if (SPLIT.kind === 'rec') { splitSaveProgress(true); splitShowEnded(1); return; }
    if (!SPLIT.retried) { SPLIT.retried = true; SPLIT.el.src = SPLIT.url; SPLIT.el.load(); var r = SPLIT.el.play(); if (r && r.catch) r.catch(function () {}); return; }
    splitFail('ended');
  }
  function closeSplit(quiet, why) {
    if (SPLIT.on && SPLIT.kind === 'rec' && !SPLIT.ended) splitSaveProgress(false);
    var back = SPLIT.cmb ? comboEnd(quiet || why === 'stop') : null;
    clearTimeout(SPLIT.timer); clearInterval(SPLIT.tick); clearInterval(SPLIT.bgTimer); SPLIT.bgTimer = null;
    clearTimeout(SPLIT.seekTimer); clearTimeout(SPLIT.posTimer);
    var el = document.getElementById('video2');
    if (el) { el.onerror = null; el.onended = null; el.onplaying = null; try { el.pause(); el.removeAttribute('src'); el.load(); } catch (e) { /* gone */ } el.remove(); }
    ['split-frame', 'split-bg', 'split-pos', 'split-end0', 'split-end1'].forEach(function (id) { var x = document.getElementById(id); if (x) x.remove(); });
    var was = SPLIT.on;
    if (S.playing) delete S.playing.ended;
    SPLIT.on = false; SPLIT.el = null; SPLIT.kind = null; SPLIT.g = null; SPLIT.rp = null; SPLIT.ended = false; SPLIT.matchId = null; SPLIT.sel = 0; SPLIT.big = 0;
    document.body.classList.remove('split-on');
    video.muted = false; video.volume = 1;
    if (!quiet) layoutVideos();
    if (back) back();
    return was;
  }
  // --- 1.36: the split screen as ONE video (docs/PARTNER.md "Split screen on the TV") -------------------------------
  // An LG plays one <video> at a time. The partner server (srv01) makes one video of both screens (POST /split/start
  // on the Pi); a change of layout, sound, backdrop, the big screen or a jump in a recording = /split/update. 1.38:
  // with srv01's live compositor (answer `live: true`) an update says `inplace: true` and the video goes on: the same
  // URL comes back (`same: true`), the <video> is not loaded again, only the half that changed shows "Loading…"
  // (a jump says `seek: true` on that screen), and the sound is one of the video's three tracks (both, 1, 2)
  // switched here when the TV lists them (video.audioTracks), else the server changes the mix. An older srv01 (no
  // live compositor) answers a new URL: loaded as in 1.36. Screens 1 and 2 keep their state (S.playing,
  // SPLIT.g/v/rp); their positions follow the combined video's clock (comboEl). A server without /split (an older
  // Pi): the two <video>s of 1.32-1.35.
  function comboWanted() { return !S.comboOff; }
  function comboEl() { var c = SPLIT.cmb; return c && c.t0 ? Math.max(0, (Date.now() - c.t0) / 1000) : 0; }
  function comboNoPause() {
    if (!SPLIT.cmb) return false;
    toast(T('Pause and rewind are not available while both screens are combined'));
    return true;
  }
  /** Another channel or recording on screen 2 while srv01's live compositor plays (1.38): the same video, only screen 2
   *  opens again ("Loading…" on that half, an in-place update); screen 1 plays on. False: no live video (comboBegin). */
  function comboScreen2(o) {
    var c = SPLIT.cmb;
    if (!(c && SPLIT.on && c.id && c.live && c.played && S.playing)) return false;
    if (panelOpen()) closePanel();
    if (SPLIT.kind === 'rec' && !SPLIT.ended) splitSaveProgress(false);
    comboRebase();
    SPLIT.kind = o.kind; SPLIT.g = o.g || null; SPLIT.v = o.v || null; SPLIT.rp = o.rp || null; SPLIT.matchId = o.matchId || null;
    splitEndedOff(1);
    hideOsd();
    comboJump(1);
    comboApply(true);
    return true;
  }
  /** Start the combined video; o: {kind 'live'|'rec', g, v, rp, matchId}; legacy: the two-video way (an old server). */
  function comboBegin(o, legacy) {
    if (panelOpen()) closePanel();
    var p = S.playing;
    closeSplit(true);
    SPLIT.on = true; SPLIT.el = null; SPLIT.kind = o.kind; SPLIT.g = o.g || null; SPLIT.v = o.v || null; SPLIT.rp = o.rp || null;
    SPLIT.ended = false; SPLIT.url = ''; SPLIT.matchId = o.matchId || null; SPLIT.started = false; SPLIT.retried = false;
    SPLIT.big = 0; SPLIT.sel = splitSound() === '2' ? 1 : 0;
    if (p.mode === 'recording' && !p.splitMatch) { var m0 = Logic.recMatch(dayLeagues(), p.rec); p.splitMatch = m0 ? m0.id : null; }
    SPLIT.cmb = { id: null, url: '', t0: null, sig: '', seq: 0, timer: null, legacy: legacy, tries: 0, touched: false, played: false,
      live: false, seek: [false, false], sentB: null };
    document.body.classList.add('split-on');
    hideOsd();
    comboWait(true);
    if (p.mode === 'live' && Logic.partnerOnly(p.group)) {      // its server has one stream: the combining needs it
      SPLIT.cmb.touched = true; video.pause(); video.removeAttribute('src'); video.load();
    }
    comboApply(true, true);
    clearInterval(SPLIT.tick); SPLIT.tick = setInterval(function () { sportDayFresh(true).then(renderBackdrop, function () {}); }, 30000);
  }
  /** The positions so far become the start of the next combined video (its clock stops until it plays). */
  function comboRebase(skip0) {
    var c = SPLIT.cmb; if (!c || !c.t0) return;
    var el = comboEl(), p = S.playing, rp = SPLIT.rp;
    if (!skip0 && p) {
      if (p.mode === 'recording') p.offset += el;
      else if (p.mode === 'reclive' && typeof p.cmbAt === 'number') p.cmbAt += el;
    }
    if (rp) { if (rp.live) { rp.at0 += el; rp.start = false; } else rp.offset += el; }
    c.t0 = null;
  }
  function themeColors() {
    var cs = window.getComputedStyle ? getComputedStyle(document.body) : null;
    return cs ? [cs.getPropertyValue('--accent-a').trim(), cs.getPropertyValue('--accent-b').trim()].filter(Boolean) : [];
  }
  /** The request: both screens with their positions, the layout, the sound and the backdrop. */
  function comboBody() {
    var p = S.playing, rp = SPLIT.rp, a, b;
    if (p.mode === 'live') a = { channel: p.variant.id };
    else if (p.mode === 'recording') a = { recording: p.rec.id, offset: Math.max(0, Math.round(position())) };
    else a = p.cmbAt === 'start' ? { recording: p.recId, start: true } : { recording: p.recId, at: typeof p.cmbAt === 'number' ? Math.round(p.cmbAt + vtime()) : 0 };
    if (SPLIT.kind === 'live') b = { channel: SPLIT.v.id };
    else b = rp.live ? (rp.start ? { recording: rp.rec.id, start: true } : { recording: rp.rec.id, at: Math.round(rp.at0) })
      : { recording: rp.rec.id, offset: Math.max(0, Math.round(rp.offset || 0)) };
    var m0 = screenMatch(0), m1 = screenMatch(1), m = screenMatch(SPLIT.sel) || m0 || m1;
    var kind = Logic.backdropKind(splitBackdrop(), !!m);
    var colors = kind === 'clubs' ? [clubColor(m.home, '#0670b3'), clubColor(m.away, '#ef3b2f')] : kind === 'theme' ? themeColors() : [];
    return { a: a, b: b, layout: splitLayout(), big: SPLIT.big, backdrop: kind, audio: splitSound(), sel: SPLIT.sel, colors: colors,
      playing: p.mode === 'live' ? [p.variant.id] : [], tracks: comboTracksOk() };
  }
  /** Screen i jumped (or another channel/recording): the next change opens only that screen again (1.38). */
  function comboJump(i) {
    var c = SPLIT.cmb; if (!c) return;
    c.seek[i] = true;
    if (c.live && c.played) comboHalf(i, true);      // at once: the other half plays on
  }
  /** The same channel or recording (its position aside)? */
  function comboSame(x, y) { return !!x && !!y && x.channel === y.channel && x.recording === y.recording && !!x.start === !!y.start; }
  /** The TV lists the combined video's three sound tracks (both, screen 1, screen 2): it switches them itself. */
  function comboTracksOk() {
    var c = SPLIT.cmb, t = video.audioTracks;
    return !!(c && c.live && c.played && t && t.length >= 3);
  }
  /** The sound: the track of the chosen screen (or both); instant, no new video. */
  function comboTracks() {
    if (!comboTracksOk()) return;
    var t = video.audioTracks, want = { both: 0, '1': 1, '2': 2 }[splitSound()] || 0;
    if (t[want].enabled && [0, 1, 2].every(function (j) { return j === want || !t[j].enabled; })) return;
    for (var j = 0; j < t.length; j++) t[j].enabled = j === want;
  }
  /** "Loading…" over the half that changed while the video goes on (1.38); off after `ms`. */
  function comboHalf(i, on, ms) {
    var id = 'split-load' + i, el = document.getElementById(id);
    if (!on) { if (el) el.remove(); return; }
    el = splitPart(id, 'div'); el.className = 'split-load';
    el.textContent = T('Loading…');
    var r = Logic.splitRects(splitLayout(), SPLIT.big, 1920, 1080)[i];
    place(el, r);
    clearTimeout(el.timer);
    if (ms) el.timer = setTimeout(function () { comboHalf(i, false); }, ms);
  }
  /** What makes a new video: the look and the sound (the positions only on a jump). */
  function comboSig(b) {
    return [b.layout, b.big, b.backdrop, b.audio, b.audio === 'both' || b.backdrop === 'blur' || b.tracks ? b.sel : '', b.colors.join(','),
      b.tracks ? 't' : ''].join('|');
  }
  /** Ask for a new combined video when the look or sound changed (force: a jump), 0.7 s after the last change. */
  function comboApply(force, first) {
    var c = SPLIT.cmb; if (!c || !SPLIT.on || !S.playing) return;
    var sig = comboSig(comboBody());
    if (!force && sig === c.sig) return;
    c.sig = sig;
    clearTimeout(c.timer);
    c.timer = setTimeout(comboSend, first ? 0 : 700);
  }
  function comboSend() {
    var c = SPLIT.cmb; if (!c || !S.playing) return;
    var was = c.url;                      // the video that plays now: it stays if the new one does not come
    var played = c.played;                // it was really showing (not just a URL)
    comboRebase();
    var body = comboBody(); c.sig = comboSig(body);
    var inplace = !!(c.id && c.live && played);       // srv01 changes the running video (1.38)
    var halves = [0, 1].filter(function (i) { return c.seek[i] || !comboSame(i ? body.b : body.a, i ? c.sentB : c.sentA); });
    if (inplace) {
      body.inplace = true;
      if (c.seek[0]) body.a.seek = true;
      if (c.seek[1]) body.b.seek = true;
      if (c.t0 === null) c.t0 = Date.now();       // the picture goes on: so does the clock
    }
    // c.seek and c.sentA/B change only when the change worked: after an error or "kept" the jump is asked again
    var sent = c.seek.slice();
    if (c.id) body.id = c.id;
    var seq = ++c.seq;
    if (inplace) halves.forEach(function (i) { comboHalf(i, true); });
    else comboWait(true);
    api('POST', c.id ? '/split/update' : '/split/start', body, { timeout: 70000 }).then(function (r) {
      if (SPLIT.cmb !== c || seq !== c.seq) return;
      if (!r || !r.url) { comboLegacy(); return; }           // an older server: two videos as before
      if (r.kept) {                       // the new video did not come: the old one is still playing
        comboKeep(was, played, r.failed || T('the old picture stays'));
        return;
      }
      sent.forEach(function (on, i) { if (on) c.seek[i] = false; });
      c.sentA = body.a; c.sentB = body.b;
      c.id = r.id; c.server = r.server || ''; c.tries = 0; c.live = !!r.live;
      if (played && (r.same || r.url === c.url)) { comboSame2(r, halves); return; }
      c.url = r.url;
      comboPlay(r.url);
    }, function (e) {
      if (SPLIT.cmb !== c || seq !== c.seq) return;
      if (e.status === 404 && e.code === 'HTTP_404') { comboLegacy(); return; }
      // the change failed, but the picture that plays now is still there: keep it
      if (was && played) { comboKeep(was, played, e.message || String(e)); return; }
      comboFail(e.message || String(e));
    });
  }
  /** The video went on and srv01 changed it (1.38): no new URL, the <video> keeps playing. The half that changed shows
   *  "Loading…" a little longer (the video reaches the TV a few seconds later); a screen that did not open says so. */
  function comboSame2(r, halves) {
    var c = SPLIT.cmb;
    comboWait(false);
    if (c.t0 === null) c.t0 = Date.now();
    var ins = r.inputs || [];
    halves.forEach(function (i) {
      var st = ins[i] && ins[i].state;
      if (st && st !== 'playing' && st !== 'ended') {
        comboHalf(i, true, 15000);
        toast(T('Screen %s is still loading').replace('%s', String(i + 1)) + (ins[i].error ? ': ' + ins[i].error : ''));
      } else comboHalf(i, true, 4000);
    });
    comboTracks();
    layoutVideos();
  }
  /** The change did not work: the old video keeps playing (the clock goes on) and the reason is on screen. */
  function comboKeep(was, played, why) {
    var c = SPLIT.cmb; if (!c) return;
    comboWait(false);
    comboHalf(0, false); comboHalf(1, false);
    c.url = was; c.tries = 0;
    if (played && c.t0 === null) c.t0 = Date.now();        // the clock goes on with the picture that stays
    toast(T('The change did not work: ') + why);
  }
  function comboPlay(url) {
    var c = SPLIT.cmb, p = S.playing, a = c.sentA || {};
    // screen 1 from now on follows the combined video's clock, from where it was asked for
    if (p.mode === 'recording') { p.offset = a.offset || 0; p.byte = 0; }
    else if (p.mode === 'reclive') p.cmbAt = a.start ? 'start' : a.at ? a.at : null;
    c.touched = true; c.t0 = null;
    comboHalf(0, false); comboHalf(1, false);     // a new video (not the same one changed): the whole picture loads
    clearSubs();
    video.pause();
    video.src = url; video.load();
    var r = video.play(); if (r && r.catch) r.catch(function () {});
    document.body.classList.add('playing');
    clearTimeout(SPLIT.timer);
    SPLIT.timer = setTimeout(function () { if (SPLIT.cmb === c && !c.t0) comboFail(T('No picture from the combined video')); }, 40000);
    layoutVideos();
  }
  function comboPlaying() {
    var c = SPLIT.cmb;
    if (!c.url || c.t0) return;
    c.t0 = Date.now(); SPLIT.started = true; c.played = true;
    clearTimeout(SPLIT.timer);
    comboWait(false);
    layoutVideos();
    // the TV lists the three sound tracks: it switches them itself from now on (and srv01 mixes both in track 1)
    if (comboTracksOk()) { comboTracks(); comboApply(); }
  }
  function comboError(code) {
    var c = SPLIT.cmb;
    if (!c.t0 && c.url && c.tries < 2) { c.tries++; setTimeout(function () { if (SPLIT.cmb === c && !c.t0) comboPlay(c.url); }, 2000); return; }
    comboFail(T('The combined video stopped') + (code ? ' (' + code + ')' : ''));
  }
  /** It did not work: screen 1 goes on alone, the reason on screen, the match info panel when there is a match. */
  function comboFail(why) {
    if (!SPLIT.cmb) return;
    var p = S.playing, mid = SPLIT.matchId || (p && (p.matchId || p.splitMatch)) || null;
    report('player', 'Combined split screen failed: ' + why, navigator.userAgent, 'split combined');
    closeSplit();
    toast(T('Both screens could not be combined: ') + why);
    if (mid && S.playing) openPanel(mid);
  }
  function comboLegacy() {
    var legacy = SPLIT.cmb.legacy;
    S.comboOff = true;
    closeSplit();                        // screen 1 plays alone again (when it was stopped)
    legacy();
  }
  /** Stop the combined video (closeSplit); a function that plays screen 1 alone again, or null. */
  function comboEnd(noReplay) {
    var c = SPLIT.cmb;
    comboRebase();
    clearTimeout(c.timer); clearTimeout(SPLIT.timer);
    comboWait(false);
    comboHalf(0, false); comboHalf(1, false);
    if (c.id) api('POST', '/split/stop', { id: c.id }).catch(function () {});
    SPLIT.cmb = null;
    var p = S.playing;
    if (p && c.touched) p.frozen = true;      // the <video> holds the combined one until screen 1 plays again
    if (noReplay || !c.touched || !p) return null;
    return function () {
      if (S.playing !== p) return;
      if (p.mode === 'live') tsLive(p);
      else if (p.mode === 'recording') playFrom(p.rec, p.offset);
      else if (p.cmbAt === 'start') playRecLive(p.recId, p.recTitle || p.title, true);
      else if (typeof p.cmbAt === 'number') recLiveAt(p, p.cmbAt);
      else recLiveLive(p);
    };
  }
  /** Screen 1 changed while combined (another channel, a jump, replay): the same combined video with it. */
  function comboScreen1(startS) {
    var p = S.playing;
    comboRebase(true);
    comboJump(0);
    if (p.mode === 'recording') { p.offset = (p.offset || 0) + (startS || 0); p.byte = 0; }
    splitEndedOff(0);
    comboApply(true);
    renderOsd(true, true);
  }
  /** "Combining both screens on the Turkey server…" while it starts. */
  function comboWait(on) {
    var el = document.getElementById('split-wait');
    if (!on) { if (el) el.remove(); return; }
    el = splitPart('split-wait', 'div');
    el.textContent = T('Combining both screens on the %s server…').replace('%s', srcLabel('partner'));
  }
  /** The frame of the selected screen and the boxes over the combined picture (it fills the screen). */
  function comboLayout() {
    var pan = panelOpen(), s = pan ? 1344 / 1920 : 1, top = pan ? Math.round((1080 - 1080 * s) / 2) : 0;
    if (pan) place(video, Logic.fitRect(0, 0, 1344, 1080)); else unplace(video);
    video.muted = false; video.volume = 1;
    var r = Logic.splitRects(splitLayout(), SPLIT.big, 1920, 1080).map(function (x) {
      return { left: Math.round(x.left * s), top: Math.round(x.top * s) + top, width: Math.round(x.width * s), height: Math.round(x.height * s) };
    });
    var frame = splitPart('split-frame', 'div');
    place(frame, r[SPLIT.sel]); frame.style.display = SPLIT.cmb.t0 ? 'block' : 'none';
    [0, 1].forEach(function (i) { var e = document.getElementById('split-end' + i); if (e) { place(e, r[i]); e.classList.toggle('sel', SPLIT.sel === i); } });
    var ps = document.getElementById('split-pos'); if (ps) place(ps, { left: r[1].left, top: r[1].top + r[1].height - 64, width: r[1].width, height: 64 });
    [0, 1].forEach(function (i) { var l = document.getElementById('split-load' + i); if (l) place(l, r[i]); });
    comboTracks();
    renderBackdrop();
  }
  /** The server draws the colours or the blur; the scoreboard and live info go over the picture (side by side). */
  function comboBackdrop() {
    var m0 = screenMatch(0), m1 = screenMatch(1), m = screenMatch(SPLIT.sel) || m0 || m1;
    var kind = Logic.backdropKind(splitBackdrop(), !!m), bg = document.getElementById('split-bg');
    if (!((kind === 'score' || kind === 'info') && splitLayout() === 'side' && SPLIT.cmb.t0)) { if (bg) bg.remove(); return; }
    bg = splitPart('split-bg', 'div');
    bg.className = 'bd-' + kind + ' bd-over'; bg.innerHTML = '';
    bdExtras(bg, kind, m0, m1, m);
  }
  // A recording on a screen of the combined video ended (the video goes on): "Ended" on it.
  setInterval(function () {
    if (!SPLIT.cmb || !SPLIT.cmb.t0) return;
    var p = S.playing, rp = SPLIT.rp;
    if (p && p.mode === 'recording' && !p.ended && p.rec.duration_s && position() >= p.rec.duration_s - 1) { saveProgress(true); splitShowEnded(0); }
    if (rp && !rp.live && !SPLIT.ended && rp.rec.duration_s && splitRecPos() >= rp.rec.duration_s - 1) { splitSaveProgress(true); splitShowEnded(1); }
  }, 1000);
  function cycleLayout() {
    var l = Logic.nextLayout(splitLayout()); store.set('splitLayout', l); layoutVideos(); toast(T(LAYOUT_NAMES[l]));
  }
  function setSound(s) { store.set('splitSound', s); if (s !== 'both') SPLIT.sel = s === '2' ? 1 : 0; layoutVideos(); }
  function cycleSound() { var order = ['1', '2', 'both'], s = order[(order.indexOf(splitSound()) + 1) % 3]; setSound(s); toast('🔊 ' + T(SOUND_NAMES[s])); }
  /** ◀ ▶: select the screen on that side (the sound goes with it, unless "Both": then it is the loud one). */
  function splitSelect(k) {
    var r = Logic.splitRects(splitLayout(), SPLIT.big, 1920, 1080), c0 = r[0].left + r[0].width / 2, c1 = r[1].left + r[1].width / 2;
    var sel = Math.abs(c0 - c1) < 40 ? 1 - SPLIT.sel : (k === K.LEFT) === (c0 < c1) ? 0 : 1;
    SPLIT.sel = sel;
    if (splitSound() !== 'both') store.set('splitSound', sel ? '2' : '1');
    layoutVideos();
    if (sel === 1) splitPosShow();
  }
  /** OK on the small screen: it becomes the big one. */
  function splitOk() {
    if (!Logic.isSmall(splitLayout(), SPLIT.big, SPLIT.sel)) return false;
    SPLIT.big = SPLIT.sel; layoutVideos(); return true;
  }
  /** The match of screen i (0 the first, 1 the second), from /sport/day. */
  function screenMatch(i) {
    if (i === 1) return SPLIT.matchId ? matchById(SPLIT.matchId) : null;
    var p = S.playing, id = p && (p.matchId || p.splitMatch);
    return id ? matchById(id) : null;
  }
  function clubColor(t, d) { var c = (t && t.color) || ''; return c ? (c.charAt(0) === '#' ? c : '#' + c) : d; }
  /** The space around the videos: 6 views (the "Split screen" sheet); without a match: the theme's colours. */
  function renderBackdrop() {
    if (!SPLIT.on) return;
    if (SPLIT.cmb) { comboApply(); comboBackdrop(); return; }
    var bg = splitPart('split-bg', 'div', video);
    var m0 = screenMatch(0), m1 = screenMatch(1), m = screenMatch(SPLIT.sel) || m0 || m1;
    var kind = Logic.backdropKind(splitBackdrop(), !!m);
    if (kind !== 'blur') { clearInterval(SPLIT.bgTimer); SPLIT.bgTimer = null; }
    if (kind === 'blur' && SPLIT.bgTimer && bg.className === 'bd-blur') return;     // the canvas keeps drawing
    bg.className = 'bd-' + kind; bg.innerHTML = ''; bg.style.background = '';
    if (kind === 'clubs') {
      bg.style.background = 'linear-gradient(90deg, ' + clubColor(m.home, '#0670b3') + ' 0%, #05070d 50%, ' + clubColor(m.away, '#ef3b2f') + ' 100%)';
      bg.appendChild(teamLogo(m.home, 'bd-crest left')); bg.appendChild(teamLogo(m.away, 'bd-crest right'));
    } else if (kind === 'score' || kind === 'info') {
      bdExtras(bg, kind, m0, m1, m);
    } else if (kind === 'blur') {
      var cv = h('canvas', { class: 'bd-canvas' }); cv.width = 64; cv.height = 36;
      bg.appendChild(cv);
      var draw = function () {
        var src = SPLIT.sel === 1 && SPLIT.el ? SPLIT.el : video;
        try { cv.getContext('2d').drawImage(src, 0, 0, 64, 36); }
        catch (e) {                     // the TV's video plane cannot be drawn: a blurred logo of the channel
          clearInterval(SPLIT.bgTimer); SPLIT.bgTimer = null;
          var g = SPLIT.sel === 1 ? SPLIT.g : S.playing && S.playing.group;
          bg.innerHTML = ''; bg.className = g && g.logo ? 'bd-blur still' : 'bd-theme';
          if (g && g.logo) bg.appendChild(h('img', { class: 'bd-canvas', src: g.logo }));
        }
      };
      draw();
      if (bg.className === 'bd-blur') SPLIT.bgTimer = setInterval(draw, 1000);    // 1 frame a second: cheap
    }
  }
  /** The scoreboard or the live info line of the backdrop (also over a combined video, 1.36). */
  function bdExtras(bg, kind, m0, m1, m) {
    if (kind === 'score') {
      bg.appendChild(h('div', { class: 'bd-bar' }, [m0, m1].filter(Boolean).map(function (x) {
        var hid = scoreHidden(x);
        return h('div', { class: 'bd-match' }, teamLogo(x.home, 'small'), h('span', { text: (x.home.short || x.home.name) + '  ' + scoreText(x, hid) + '  ' + (x.away.short || x.away.name) }),
          teamLogo(x.away, 'small'), matchClock(x));
      })));
    } else {
      var others = Logic.liveOthers(dayLeagues(), m.id).filter(function (x) { return [m0 && m0.id, m1 && m1.id].indexOf(x.id) < 0; }).slice(0, 6);
      var goals = [];
      [m0, m1].filter(Boolean).forEach(function (x) { if (!scoreHidden(x)) (x.goals || []).forEach(function (g) { goals.push((g.minute || '') + ' ⚽ ' + (g.player || '') + ' (' + (g.team === 'home' ? x.home.short || x.home.name : x.away.short || x.away.name) + ')'); }); });
      bg.appendChild(h('div', { class: 'bd-strip' },
        goals.length ? h('div', { class: 'bd-goals ellipsis', text: goals.slice(-4).join('   ') }) : null,
        h('div', { class: 'bd-others ellipsis', text: others.length ? T('Also live: ') + others.map(function (x) {
          return (x.home.short || x.home.name) + ' ' + scoreText(x, scoreHidden(x)) + ' ' + (x.away.short || x.away.name) + ' ' + (x.clock || ''); }).join('  ·  ') : T('No other live matches right now') })));
    }
  }
  /** The "Split screen" sheet: layout, backdrop and sound, with small pictures of each (per profile). */
  function splitSettings(focusId) {
    var cur = splitLayout(), bd = splitBackdrop(), snd = splitSound();
    var redo = function (id) { closeDialog(); splitSettings(id); };
    var thumb = function (l) {
      var r = Logic.splitRects(l, 0, 192, 108);
      return h('div', { class: 'ss-thumb' }, r.map(function (x, i) {
        return h('i', { class: i ? 'b' : 'a', style: { left: x.left + 'px', top: x.top + 'px', width: x.width + 'px', height: x.height + 'px', zIndex: Logic.isSmall(l, 0, i) ? 2 : 1 } });
      }));
    };
    var layouts = Logic.SPLIT_LAYOUTS.map(function (l) {
      return h('div', { class: 'ss-item f' + (l === cur ? ' on' : ''), 'data-id': 'ss-l-' + l, onclick: function () { store.set('splitLayout', l); layoutVideos(); redo('ss-l-' + l); } },
        thumb(l), h('div', { class: 'ss-name', text: T(LAYOUT_NAMES[l]) }));
    });
    var backs = Logic.BACKDROPS.map(function (b) {
      return h('div', { class: 'ss-item f' + (b === bd ? ' on' : ''), 'data-id': 'ss-b-' + b, onclick: function () { store.set('splitBackdrop', b); renderBackdrop(); redo('ss-b-' + b); } },
        h('div', { class: 'ss-thumb ss-bd-' + b }, h('i', { class: 'a', style: { left: '0px', top: '27px', width: '96px', height: '54px' } }), h('i', { class: 'b', style: { left: '96px', top: '27px', width: '96px', height: '54px' } })),
        h('div', { class: 'ss-name', text: T(BACKDROP_NAMES[b]) }));
    });
    var sounds = ['1', '2', 'both'].map(function (s) { return btn('🔊 ' + T(SOUND_NAMES[s]), function () { setSound(s); redo('ss-s-' + s); }, s === snd ? 'on' : '', 'ss-s-' + s); });
    dialog(T('Split screen'), [
      h('div', { class: 'section', text: T('Layout') + ' · ' + T('YELLOW switches') }), h('div', { class: 'ss-row' }, layouts),
      h('div', { class: 'section', text: T('Around the pictures') }), h('div', { class: 'ss-row' }, backs),
      h('div', { class: 'section', text: T('Sound') }), h('div', { class: 'sub', text: T('Both: the selected screen loud, the other one softer') }), h('div', { class: 'ss-row' }, sounds),
    ], [btn(T('Close'), closeDialog, null, 'ss-close')]);
    var dlg = document.querySelector('#overlay .scrim:last-child .dialog'); if (dlg) dlg.classList.add('ss-dialog');
    if (focusId) Nav.refresh(focusId); else Nav.refresh('ss-l-' + cur);
  }

  // --- games: the family's own ROMs (the emulator runs on this TV) ------------------------------------------------

  function romCard(g) {
    var cover = null;
    if (g.cover) {
      cover = h('img', { class: 'gm-cover', src: g.cover, loading: 'lazy', alt: '' });
      cover.onerror = function () { cover.remove(); };
    }
    return h('div', { class: 'station f', 'data-id': 'gm-' + g.id, onclick: function () { openGame(g); } },
      cover,
      h('div', { class: 'st-name ellipsis', text: g.title }),
      h('div', { class: 'muted', text: (g.system_name || g.system) + (g.genre ? ' · ' + g.genre : '') + ' · ' + Math.round((g.size || 0) / 1024) + ' KB' }));
  }

  function gamesView() {
    var list = h('div', { class: 'scroll', style: { top: '240px' } });
    if (!S.games) list.appendChild(h('div', { class: 'sub', text: T('Loading…') }));
    else if (!S.games.length) list.appendChild(h('div', { class: 'sub', text: T('No games yet. Add them on the website: Admin → Games.') }));
    else {
      var row = h('div', { class: 'stations' });
      S.games.forEach(function (g) { row.appendChild(romCard(g)); });
      list.appendChild(row);
    }
    return [h('div', { class: 'title', text: T('Games') }), list];
  }

  function loadGames() {
    if (S.games) return;
    guard('GET', '/games').then(function (r) {
      S.games = (r && r.items) || [];
      if (S.view === 'games' && !S.game) render();
    });
  }

  function gameInfo(text) {
    var el = document.getElementById('game-info');
    if (el) el.textContent = text || '';
  }

  function gameStory(text) {
    var el = document.getElementById('game-story');
    if (el) el.textContent = text || '';
  }

  /** The remote's keys as game buttons: OK = A, red = B, green = select, yellow = start. */
  function gameKey(k, down) {
    if (!window.Emulators) return;
    var action = gameKeys().remote[k];
    if (action) window.Emulators.key(action, down);
  }

  // --- the controller: its buttons become keys of the app ------------------------------------------------------

  // The buttons of a controller (a gamepad over Bluetooth, or the Gamepad API of the
  // browser) do the same as the remote's keys: the whole app reacts to them.
  var CTRL_DEFAULT = {
    hid: { 304: 13, 305: 461, 307: 403, 308: 404, 310: 33, 311: 34, 313: 415, 314: 412, 315: 8,
           544: 38, 545: 40, 546: 37, 547: 39 },
    pad: { 0: 13, 1: 461, 2: 403, 3: 404, 4: 33, 5: 34, 6: 412, 7: 415, 8: 8, 9: 415,
           12: 38, 13: 40, 14: 37, 15: 39 }
  };
  var CTRL_NAMES = { 8: 'Home', 13: 'OK', 33: 'Ch+', 34: 'Ch−', 37: '←', 38: '↑', 39: '→', 40: '↓',
                     403: 'Red', 404: 'Green', 405: 'Yellow', 406: 'Blue', 412: 'Rew', 415: 'Play', 461: 'Back' };

  function ctrlKeys() {
    if (!S.ctrlKeys) {
      var saved = store.get('ctrlKeys', null);
      var out = { hid: {}, pad: {} };
      for (var src in CTRL_DEFAULT) {
        for (var code in CTRL_DEFAULT[src]) out[src][code] = CTRL_DEFAULT[src][code];
        var from = (saved && saved[src]) || {};
        for (var c2 in from) out[src][c2] = from[c2];
      }
      S.ctrlKeys = out;
    }
    return S.ctrlKeys;
  }

  /** A key of the app, as if the remote had pressed it. */
  function fireKey(code, down) {
    if (!code) return;
    var ev;
    try {
      ev = new KeyboardEvent(down ? 'keydown' : 'keyup', { bubbles: true, cancelable: true });
      Object.defineProperty(ev, 'keyCode', { get: function () { return code; } });
      Object.defineProperty(ev, 'which', { get: function () { return code; } });
    } catch (e) { return; }
    document.dispatchEvent(ev);
  }

  function controllerKeysOn() {
    if (!window.Emulators) return;
    // a button of a Bluetooth controller
    window.Emulators.onHid = function (code, down) {
      var key = ctrlKeys().hid[code];
      if (key) fireKey(key, down);
    };
    // a button of the browser's Gamepad API
    window.Emulators.onPad = function (index, down) {
      var key = ctrlKeys().pad[index];
      if (key) fireKey(key, down);
    };
    // the stick of the controller: the directions
    window.Emulators.onAxis = function (axis, value) {
      if (axis !== 0 && axis !== 1) return;
      var dirs = axis === 0 ? { neg: 37, pos: 39 } : { neg: 38, pos: 40 };
      var name = 'ax' + axis;
      var was = S.axisDir[name];
      if (value < -0.5 && was !== dirs.neg) { S.axisDir[name] = dirs.neg; fireKey(dirs.neg, true); }
      else if (value > 0.5 && was !== dirs.pos) { S.axisDir[name] = dirs.pos; fireKey(dirs.pos, true); }
      else if (Math.abs(value) < 0.3 && was) { fireKey(was, false); S.axisDir[name] = 0; }
    };
  }

  // --- pairing a controller with the TV ---------------------------------------------------------------

  /** A call to webOS itself (the luna API of webOS 4 and later). */
  function luna(service, method, params, onOk, onErr, subscribe) {
    if (!window.webOS || !window.webOS.service || !window.webOS.service.request) {
      if (onErr) onErr({ errorText: 'this TV does not give the app webOS' });
      return null;
    }
    var req = { method: method, parameters: params || {}, subscribe: !!subscribe, resubscribe: false };
    if (onOk) req.onSuccess = function (reply) { onOk(reply || {}); };
    if (onErr) req.onFailure = function (err) { onErr(err || {}); };
    try { return window.webOS.service.request('luna://' + service, req); }
    catch (e) { if (onErr) onErr({ errorText: String(e) }); return null; }
  }

  var BT = 'com.webos.service.bluetooth2';

  /** The controllers the TV knows: paired and not yet paired. */
  function btStatus() {
    luna(BT, 'device/getStatus', {}, function (reply) {
      var devices = (reply && reply.returnValue && reply.returnValue.devices) || reply.devices || [];
      S.pair = { devices: devices || [] };
      if (S.view === 'ctrlpair') render();
    }, function (err) {
      S.pairMsg = T('The TV did not answer') + ': ' + ((err && err.errorText) || '?');
      if (S.view === 'ctrlpair') render();
    }, true);
  }

  function btDiscover() {
    S.pairBusy = true;
    S.pairMsg = T('Looking for controllers…');
    render();
    luna(BT, 'adapter/discover', {}, function (reply) {
      S.pairBusy = false;
      var found = (reply && reply.returnValue && reply.returnValue.devices) || reply.devices || [];
      S.pairMsg = found.length ? T('Found a controller: ') + found[0].name : T('No controller found');
      S.pair = { devices: (S.pair && S.pair.devices) || [], found: found };
      render();
    }, function (err) {
      S.pairBusy = false;
      S.pairMsg = T('Looking failed') + ': ' + ((err && err.errorText) || '?');
      render();
    }, true);
  }

  function btPair(address, name) {
    S.pairBusy = true;
    S.pairMsg = T('Pairing… put the controller on the button');
    render();
    luna(BT, 'adapter/pair', { address: address }, function (reply) {
      S.pairBusy = false;
      var r = (reply && reply.returnValue !== undefined) ? reply.returnValue : reply;
      if (reply && reply.request === 'endPairing') {
        S.pairMsg = r ? T('Paired: ') + (name || '') : T('The TV did not pair it');
        btStatus();
      }
      render();
    }, function (err) {
      S.pairBusy = false;
      S.pairMsg = T('Pairing failed') + ': ' + ((err && err.errorText) || '?');
      render();
    }, true);
  }

  /** The screen: pair a controller with the TV. */
  function ctrlPairView() {
    var list = h('div', { class: 'scroll', style: { top: '140px' } });
    list.appendChild(h('div', { class: 'sub', text: T('Pair the controller with the TV: put it in pairing mode (the Xbox button) and press Search. The TV asks for a code, press the button on the controller.') }));
    if (S.pairMsg) list.appendChild(h('div', { class: 'sub', text: S.pairMsg }));
    var devices = (S.pair && S.pair.devices) || [];
    var paired = devices.filter(function (d) { return d.paired; });
    var others = devices.filter(function (d) { return !d.paired; });
    if (paired.length) {
      list.appendChild(h('div', { class: 'title', style: { top: '0px' }, text: T('Paired with the TV') }));
      paired.forEach(function (d) {
        list.appendChild(h('div', { class: 'card f', 'data-id': 'bp-' + d.address },
          h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: d.name || d.address }),
            h('div', { class: 'sub', text: d.address })))));
      });
    }
    if (others.length) {
      list.appendChild(h('div', { class: 'title', style: { top: '0px' }, text: T('Not paired') }));
      others.forEach(function (d) {
        list.appendChild(h('div', { class: 'card f', 'data-id': 'bp-' + d.address, onclick: function () { btPair(d.address, d.name); } },
          h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: d.name || d.address }),
            h('div', { class: 'sub', text: T('Press OK to pair it') })))));
      });
    }
    list.appendChild(h('div', { class: 'row' }, btn(T('Search'), function () { btDiscover(); }, null, 'bp-search'),
      btn(T('Refresh'), function () { btStatus(); }, null, 'bp-refresh')));
    // what the TV gives the app: the browser's own gamepads
    var pads = 0;
    try { if (window.navigator && window.navigator.getGamepads) pads = window.navigator.getGamepads().filter(Boolean).length; } catch (e) { /* none */ }
    list.appendChild(h('div', { class: 'sub', text: T('The TV gives the app') + ': ' + pads + T(' controller(s) by itself') }));
    return [h('div', { class: 'title', text: T('Pair a controller') }), list];
  }

  /** The key tables: what every key means in a game (Settings → Game controls). */
  function gameKeys() {
    if (!S.gameKeys) {
      if (window.Emulators) {
        window.Emulators.setMapping(store.get('gameKeys', null));
        S.gameKeys = window.Emulators.mapping();
      } else S.gameKeys = {};
    }
    return S.gameKeys;
  }

  var keyPoll = 0;
  function startKeyPoll() {
    stopKeyPoll();
    if (window.Emulators && window.Emulators.poll) keyPoll = setInterval(function () { window.Emulators.poll(); }, 120);
  }
  function stopKeyPoll() { if (keyPoll) { clearInterval(keyPoll); keyPoll = 0; } }

  /** The next key (or controller button) that is pressed becomes this action. */
  function captureKey(source, code) {
    if (!S.keyCapture) return;
    var m = gameKeys();
    m[source] = m[source] || {};
    for (var c in m[source]) if (String(c) === String(code)) delete m[source][c];
    m[source][code] = S.keyCapture.action;
    store.set('gameKeys', m);
    S.keyCapture = null;
    if (window.Emulators) { window.Emulators.onCapture = null; window.Emulators.setMapping(m); S.gameKeys = window.Emulators.mapping(); }
    render();
    renderGameKeys();          // the overlay in the game
  }

  function startCapture(action) {
    S.keyCapture = { action: action };
    if (window.Emulators) window.Emulators.onCapture = captureKey;
    render();
  }

  /** The keys of the game, shown over the game itself (the blue key). */
  function renderGameKeys() {
    var box = document.getElementById('game-keys');
    if (!box) return;
    if (!S.gameKeysOpen) { box.style.display = 'none'; box.innerHTML = ''; return; }
    box.style.display = 'block';
    box.innerHTML = '';
    var m = gameKeys();
    var names = { up: T('Up'), down: T('Down'), left: T('Left'), right: T('Right'), a: 'A', b: 'B', select: T('Select'), start: T('Start') };
    var list = h('div', { class: 'gk-list' });
    (window.Emulators ? window.Emulators.ACTIONS : ['up', 'down', 'left', 'right', 'a', 'b', 'select', 'start']).forEach(function (action, i) {
      var keys = [];
      for (var code in m.remote) if (m.remote[code] === action) keys.push((window.Emulators.REMOTE_NAMES[code] || ('key ' + code)));
      var on = S.keyCapture && S.keyCapture.action === action;
      list.appendChild(h('div', { class: 'gk-row' + (i === S.gameKeyIndex ? ' on' : ''), 'data-id': 'gkk-' + action },
        h('div', { class: 'gk-name', text: names[action] }),
        h('div', { class: 'gk-keys', text: on ? T('Press a key…') : (keys.length ? keys.join(' · ') : T('nothing yet')) }),
        h('div', { class: 'gk-arrow', text: on ? '…' : '›' })));
    });
    box.appendChild(h('div', { class: 'gk-title', text: T('Game controls') }));
    box.appendChild(list);
    box.appendChild(h('div', { class: 'gk-hint', text: T('OK chooses an action · then press the key · Back closes') }));
  }

  function openGameKeys() {
    S.gameKeysOpen = true;
    S.gameKeyIndex = 0;
    renderGameKeys();
  }

  function closeGameKeys() {
    S.gameKeysOpen = false;
    S.keyCapture = null;
    if (window.Emulators) window.Emulators.onCapture = null;
    renderGameKeys();
  }

  /** The keys of the game, in the game itself. */
  function gameKeysKey(k) {
    var actions = window.Emulators ? window.Emulators.ACTIONS : ['up', 'down', 'left', 'right', 'a', 'b', 'select', 'start'];
    if (k === K.BACK || k === K.ESC) { closeGameKeys(); return true; }
    if (k === K.UP) { S.gameKeyIndex = (S.gameKeyIndex - 1 + actions.length) % actions.length; renderGameKeys(); return true; }
    if (k === K.DOWN) { S.gameKeyIndex = (S.gameKeyIndex + 1) % actions.length; renderGameKeys(); return true; }
    if (k === K.OK) {
      var action = actions[S.gameKeyIndex];
      S.keyCapture = { action: action };
      if (window.Emulators) window.Emulators.onCapture = captureKey;
      renderGameKeys();
      return true;
    }
    return false;
  }

  /** The keys of the controller: what every button does in the app. */
  function ctrlKeysView() {
    var m = ctrlKeys();
    var list = h('div', { class: 'scroll', style: { top: '140px' } });
    function rowFor(label, table, source, id) {
      var keys = [];
      for (var code in table) keys.push(CTRL_NAMES[table[code]] || ('key ' + table[code]));
      list.appendChild(h('div', { class: 'card f', 'data-id': id, onclick: function () { startCtrlCapture(source, code); } },
        h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: label }),
          h('div', { class: 'sub', text: keys.join(' · ') })))));
    }
    var hid = {};
    for (var code in m.hid) hid[code] = m.hid[code];
    var pad = {};
    for (var code2 in m.pad) pad[code2] = m.pad[code2];
    list.appendChild(h('div', { class: 'sub', text: T('A controller over Bluetooth (an Xbox controller) — the buttons of the TV:') }));
    rowFor(T('Button A'), hid, 'hid', 'ck-a');
    list.appendChild(h('div', { class: 'sub', text: T('The same controller, seen by the browser itself:') }));
    rowFor(T('Button A'), pad, 'pad', 'ck-p');
    list.appendChild(h('div', { class: 'row' }, btn(T('Reset'), function () {
      store.set('ctrlKeys', null); S.ctrlKeys = null; ctrlKeys(); render();
    }, null, 'ck-reset')));
    return [h('div', { class: 'title', text: T('The controller') }), list];
  }

  function startCtrlCapture(source, code) {
    S.ctrlCapture = { source: source, code: code };
    S.keyCapture = { action: '__ctrl__' };
    if (window.Emulators) window.Emulators.onCapture = function (src, c) {
      if (src !== source) return;
      var m = ctrlKeys();
      m[source][c] = m[source][code];
      store.set('ctrlKeys', m);
      S.ctrlCapture = null; S.keyCapture = null;
      if (window.Emulators) window.Emulators.onCapture = null;
      render();
    };
    render();
  }

  function gameKeysView() {
    var m = gameKeys();
    var names = { up: T('Up'), down: T('Down'), left: T('Left'), right: T('Right'), a: 'A', b: 'B', select: T('Select'), start: T('Start') };
    var list = h('div', { class: 'scroll', style: { top: '140px' } });
    (window.Emulators ? window.Emulators.ACTIONS : ['up', 'down', 'left', 'right', 'a', 'b', 'select', 'start']).forEach(function (action) {
      var keys = [];
      for (var code in m.remote) if (m.remote[code] === action) keys.push((window.Emulators.REMOTE_NAMES[code] || ('key ' + code)));
      list.appendChild(h('div', { class: 'card f', 'data-id': 'gk-' + action, onclick: function () { startCapture(action); } },
        h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { text: names[action] }),
          h('div', { class: 'sub', text: keys.length ? keys.join(' · ') : T('nothing yet') })),
          h('div', { class: 'muted', text: S.keyCapture && S.keyCapture.action === action ? T('Press a key…') : '›' }))));
    });
    list.appendChild(h('div', { class: 'row' }, btn(T('Reset'), function () {
      store.set('gameKeys', null); S.gameKeys = null; gameKeys(); render();
    }, null, 'gk-reset')));
    return [h('div', { class: 'title', text: T('Game controls') }), list];
  }

  function openGame(g) {
    if (S.game || !window.Emulators) return;
    window.Emulators.onError = function (message) {       // the game stopped
      closeGame();
      toast(T('The game stopped') + ': ' + message);
    };
    if (!window.Emulators.supported(g.system)) { toast(T('This game does not run on this TV yet')); return; }
    S.game = { info: g };
    document.body.classList.add('game');
    gameInfo(T('Loading the game…'));
    gameStory(g.story || '');
    var canvas = document.getElementById('game-canvas');
    fetch(S.server + '/api/app/v1/games/' + g.id + '/rom', { headers: { Authorization: 'Bearer ' + S.token } })
      .then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.arrayBuffer(); })
      .then(function (buf) {
        var res = window.Emulators.run(g.system, canvas, new Uint8Array(buf));
        if (!res.ok) { closeGame(); toast(res.error || T('The game could not be started')); return; }
        gameInfo(g.title + ' · ' + gameHint());
      })
      .catch(function () { closeGame(); toast(T('The game file could not be loaded')); });
  }

  /** Live TV next to the game (the info key): the channel on the right. */
  function toggleGameTv() {
    if (!S.game) return;
    if (S.gameTv) {
      S.gameTv = false;
      document.body.classList.remove('game-tv');
      gameInfo(gameHint());
      return;
    }
    var g = null;
    if (S.playing && S.playing.mode === 'live' && S.playing.group) g = S.playing.group;
    if (!g) {
      var key = store.get('lastChannel', '');
      g = (S.groups || []).filter(function (x) { return x.key === key; })[0] || (S.groups || [])[0];
    }
    if (!g) { toast(T('No channels')); return; }
    S.gameTv = true;
    document.body.classList.add('game-tv');
    playLive(g);
    gameInfo(gameHint());
  }

  function gameHint() {
    var parts = [];
    if (S.gameTv && S.playing) parts.push(S.playing.title || '');
    parts.push(T('Blue: the keys'));
    parts.push(T('Red: TV next to the game'));
    if (S.gameTv) parts.push(T('CH+ and CH− change the channel'));
    parts.push(T('Back leaves the game'));
    return parts.join(' · ');
  }

  function closeGame() {
    if (!S.game) return;
    if (window.Emulators) { window.Emulators.stop(); window.Emulators.resetPad(); window.Emulators.onError = null; }
    S.game = null;
    S.gameTv = false;
    S.gameKeysOpen = false;
    document.body.classList.remove('game');
    document.body.classList.remove('game-tv');
    renderGameKeys();
    gameInfo('');
    gameStory('');
    render();
    Nav.refresh('gm-' + (S.games && S.games.length ? S.games[0].id : ''));
  }

  document.addEventListener('keyup', function (e) { if (S.game) gameKey(e.keyCode, false); });

  // --- keys ----------------------------------------------------------------------------------------------------

  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    var ov = document.getElementById('overlay');
    var hasDialog = !!ov.querySelector('.scrim');
    if (S.keyCapture && !hasDialog && !S.ctrlCapture) {     // waiting for a key for a game action
      e.preventDefault();
      if (k === K.BACK || k === K.ESC) { S.keyCapture = null; if (window.Emulators) window.Emulators.onCapture = null; render(); return; }
      captureKey('remote', k);
      return;
    }
    if (S.game && !hasDialog) {           // the game has the keys; Back leaves it
      if (k === K.BACK || k === K.ESC) {
        e.preventDefault();
        if (S.gameKeysOpen) closeGameKeys(); else closeGame();
        return;
      }
      if (S.gameKeysOpen && gameKeysKey(k)) { e.preventDefault(); return; }
      if (k === K.BLUE) { e.preventDefault(); openGameKeys(); return; }
      if (k === K.RED) { e.preventDefault(); toggleGameTv(); return; }
      if (S.gameTv && (k === K.CH_UP || k === K.CH_DOWN)) {
        e.preventDefault();
        zap(k === K.CH_UP ? 1 : -1);
        gameInfo(gameHint());
        return;
      }
      gameKey(k, true);
      e.preventDefault();
      return;
    }
    if (S.radio && !hasDialog && !(k === K.BACK || k === K.ESC || k === K.BACKSPACE)) {
      if (radioKey(k)) { e.preventDefault(); return; }
    }
    if (k === K.BACK || k === K.ESC || (k === K.BACKSPACE && !(Nav.current() && Nav.current().tagName === 'INPUT'))) {
      e.preventDefault();
      if (hasDialog) { closeDialog(); return; }
      if (S.playing && panelOpen()) { closePanel(); return; }
      if (S.radio) { stopRadio(); return; }
      if (ov.querySelector('.chlist')) { ov.innerHTML = ''; return; }
      if (S.playing && S.playing.controls && ov.querySelector('.osd .ctl')) { hideOsd(); return; }
      if (S.playing && SPLIT.on && S.playing.ended) { closeFirst(); return; }       // 1.35: screen 1's recording ended
      if (S.playing && SPLIT.on) { closeSplit(); toast(T('Second screen closed')); return; }
      if (S.playing) { stopVideo(); return; }
      if (S.view === 'gamekeys' || S.view === 'ctrlkeys' || S.view === 'ctrlpair') { S.view = S.keyBack || 'settings'; stopKeyPoll(); render(); return; }
      if (S.view === 'details') { closeDetails(); return; }
      if (S.view === 'films' && S.seriesShow) { closeShow(); return; }
      if (S.view !== 'today' && S.view !== 'login') { openToday(); return; }
      return;   // webOS: the system handles Back on the start screen (leaves the app)
    }
    if (hasDialog && S.pinOpen && k >= 48 && k <= 57) { S.pinOpen(k - 48); e.preventDefault(); return; }
    if (S.playing && !hasDialog && panelOpen()) {
      if (panelKey(k, e)) { e.preventDefault(); return; }
    }
    if (S.playing && !hasDialog && !ov.querySelector('.chlist') && !ov.querySelector('.busy')) {
      var p = S.playing;
      if (k === K.BLUE && p.mode === 'live') { openPanel(SPLIT.on && SPLIT.sel === 1 ? SPLIT.matchId : null); e.preventDefault(); return; }
      if (SPLIT.on && !ov.querySelector('.osd .f')) {
        if (splitKey(k)) { e.preventDefault(); return; }
      }
      // the buttons on the screen stay while they are used
      if (p.controls && ov.querySelector('.osd .ctl') && !video.paused) { clearTimeout(osdTimer); osdTimer = setTimeout(hideOsd, 10000); }
      if (k === K.CH_UP) { zap(1); e.preventDefault(); return; }
      if (k === K.CH_DOWN) { zap(-1); e.preventDefault(); return; }
      // live TV like films: OK pauses and plays; ▼ the channel list (▲ the info bar, below)
      if (p.mode === 'live' && k === K.DOWN && !ov.querySelector('.osd .f')) { channelList(); e.preventDefault(); return; }
      if (k >= 48 && k <= 57 && p.mode === 'live') { numberKey(k - 48); return; }
      if (k === K.RED || k === K.GREEN) { playerOptions(); return; }
      if (k === K.OK && p.mode === 'live' && !ov.querySelector('.osd .f')) {
        if (p.pausedAt) tsResume(p); else tsPause(p);          // (the viewer's pause, not a stall)
        e.preventDefault(); return;
      }
      if (k === K.OK && !ov.querySelector('.osd .f') && skipAds()) { e.preventDefault(); return; }
      if (k === K.OK && !ov.querySelector('.osd .f')) { togglePause(); return; }
      if ((p.mode === 'recording' || p.mode === 'adult') && (k === K.REW || k === K.FF || ((k === K.LEFT || k === K.RIGHT) && !ov.querySelector('.osd .f')))) {
        seekBy(k === K.LEFT || k === K.REW ? -SEEK_STEP : SEEK_STEP); e.preventDefault(); return;
      }
      if (p.mode === 'live' && (k === K.REW || k === K.FF || ((k === K.LEFT || k === K.RIGHT) && !ov.querySelector('.osd .f')))) {
        tsSeek(p, k === K.LEFT || k === K.REW ? -TS_STEP : TS_STEP); e.preventDefault(); return;
      }
      if (k === K.PAUSE || k === K.PLAY) {
        if (p.mode === 'live') {
          var paused = !!p.pausedAt || video.paused;
          if (k === K.PAUSE || (k === K.PLAY && !paused)) tsPause(p); else tsResume(p);
        }
        else if ((k === K.PAUSE) !== video.paused || (k === K.PLAY && !video.paused)) togglePause();
        else renderOsd(true);
        return;
      }
      if (k === K.STOP) { stopVideo(); return; }
      // ▲ or Info: the buttons on the screen (the remote may lack ⏪ ⏩ ⏸ and CH+/CH−)
      if ((k === K.INFO || k === K.UP) && !ov.querySelector('.osd .f')) { p.controls = true; renderOsd(true); e.preventDefault(); return; }
      if (k === K.INFO || k === K.UP || k === K.DOWN) { if (!ov.querySelector('.osd .ctl')) renderOsd(true); }
      if (k === 46 || k === K.BACKSPACE) return;
    }
    if (!S.playing && !hasDialog && S.view === 'picks' && (k === K.GREEN || k === K.RED || k === K.YELLOW) && picksCard()) {
      pickVote(k === K.GREEN ? 'like' : k === K.RED ? 'dislike' : 'unknown'); e.preventDefault(); return;
    }
    if (!S.playing && !hasDialog && (k === K.RED || k === K.INFO)) {
      var fg = focusedGroup();
      if (fg) { channelOptions(fg); e.preventDefault(); return; }
    }
    if (ov.querySelector('.chlist') && k === K.RED) { var cg = focusedGroup(); if (cg) { ov.innerHTML = ''; channelOptions(cg); return; } }
    if (!S.playing && (S.view === 'live' || S.view === 'today') && k === K.CH_UP && S.groups.length) { var g = S.groups.filter(function (x) { return x.key === store.get('lastChannel', ''); })[0] || S.groups[0]; playLive(g); return; }
    if (Nav.handle(e)) e.preventDefault();
  });

  // webOS: pause when the app goes to the background, continue when it comes back
  // opened again from the launcher (webOS keeps the app in the background): like a fresh start, Adult hidden and locked
  document.addEventListener('webOSRelaunch', function () {
    if (S.adult.shown || S.adult.key) { hideAdult(); if (S.view === 'adult') S.view = 'today'; if (!S.playing || S.playing.mode !== 'adult') render(); }
    if (S.token) { loadAll(); remoteStart(); }
  });
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { saveProgress(false); splitSaveProgress(false); if (S.playing && S.playing.mode !== 'recording') stopVideo(); else { video.pause(); if (SPLIT.el) SPLIT.el.pause(); } }
    else if (S.token) { loadAll(); hello(); pollCast(); remoteStart(); pollGoals(); }   // back in the app: check what changed meanwhile
  });

  // for the tests (node + jsdom): run the timer work now instead of waiting for it
  window.TVProxyApp = { state: S, deviceId: DEVICE_ID, tick: function () { checkReminders(); checkSoon(); return loadStatus(); },
    pollCast: function () { return pollCast(); }, pollGoals: function () { return pollGoals(); }, goalQueue: GOAL, remote: REMOTE, vizReal: function () { return !!(viz && viz.isReal()); }, hello: function () { return hello(); }, tickClock: function () { tickClock(); },
    split: SPLIT, panel: MI, splitCheckStart: function () { splitCheckStart(); }, loadPanel: function () { return loadPanel(); } };

  start();
})();
