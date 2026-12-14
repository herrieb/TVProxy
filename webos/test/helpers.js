'use strict';
// Shared by the tests: the webOS app in jsdom (a simulated browser in node,
// nothing is drawn), with fetch answered from the real API answers saved by
// the server's contract test, and times moved to "now".
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const APP = path.join(__dirname, '..', 'app');
const FIX = path.join(__dirname, '..', '..', 'android', 'app', 'src', 'test', 'resources', 'api');
const raw = (n) => JSON.parse(fs.readFileSync(path.join(FIX, n + '.json'), 'utf8'));
const shift = Date.now() / 1000 - raw('status').at;
const TIME_KEYS = new Set(['start', 'end', 'at', 'since', 'from', 'to', 'updated_at', 'last_seen_at']);
function moved(v) {
  if (Array.isArray(v)) return v.map(moved);
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, TIME_KEYS.has(k) && typeof x === 'number' ? x + shift : moved(x)]));
  return v;
}
const fixture = (n) => moved(raw(n));
const ROUTES = [
  [/^\/me$/, 'me'], [/^\/channels/, 'channels'], [/^\/guide\/now/, 'guide_now'], [/^\/guide\/search/, 'search'],
  [/^\/guide\?/, 'guide'], [/^\/status/, 'status'], [/^\/library/, 'library'], [/^\/upcoming/, 'upcoming'],
];
const opened = [];

/**
 * boot({token, store, routes, homeReachable, scripts}): the app (or only some of
 * its scripts) in a fresh window. routes: {"/upcoming": () => body} overrides.
 */
function boot(opts = {}) {
  const { token = 'tok', store = {}, routes = {}, homeReachable = false, scripts = ['i18n.js', 'logic.js', 'cache.js', 'nav.js', 'emulators.js', 'app.js'] } = opts;
  const html = fs.readFileSync(path.join(APP, 'index.html'), 'utf8').replace(/<script[^>]*><\/script>/g, '');
  const dom = new JSDOM(html, { url: 'http://tv.local/index.html', pretendToBeVisual: true, runScripts: 'outside-only' });
  const w = dom.window;
  const calls = [], errors = [];
  w.addEventListener('error', (e) => errors.push(e.message));
  w.HTMLMediaElement.prototype.load = function () {};
  w.HTMLMediaElement.prototype.play = function () { return Promise.resolve(); };
  w.HTMLMediaElement.prototype.pause = function () {};
  w.fetch = async (url, o = {}) => {
    const body = o.body ? JSON.parse(o.body) : undefined;
    calls.push({ method: o.method || 'GET', url: String(url), body });
    if (String(url).endsWith('/health')) { if (homeReachable) return { ok: true, status: 0 }; throw new TypeError('unreachable'); }
    const p = String(url).replace(/^https?:\/\/[^/]+\/api\/app\/v1/, '');
    const reply = (status, b) => ({
      ok: status < 300, status, headers: { get: () => null },
      text: async () => (b && b.__text !== undefined ? b.__text : JSON.stringify(b)),
      json: async () => b,
      // a route may answer with raw bytes: {__raw: Uint8Array}
      arrayBuffer: async () => {
        const raw = b && b.__raw;
        if (raw) return raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.byteLength);
        return new TextEncoder().encode(JSON.stringify(b)).buffer;
      },
    });
    for (const k of Object.keys(routes)) if (p === k || p.startsWith(k + '?') || p.startsWith(k + '/')) {
      const r = routes[k](body, p, o.headers || {});
      // a route may answer with a status of its own: {__status: 403, body: {...}}
      return r && r.__status ? reply(r.__status, r.body) : reply(200, r);
    }
    if (p === '/login') return reply(201, fixture('login'));
    if (p.startsWith('/media-link')) return reply(200, { url: 'https://tv.example/api/app/v1' + decodeURIComponent(p.split('path=')[1]) + '&dev=1&exp=9&sig=x', expires: 9 });
    if (p === '/favorites') return reply(200, { channel_ids: body.channel_ids });
    if (p === '/recordings' && o.method === 'POST') return reply(201, { recording: { id: 50 }, note: '' });
    if (o.method && o.method !== 'GET') return reply(200, { ok: true });
    for (const [re, name] of ROUTES) if (re.test(p)) return reply(200, fixture(name));
    return reply(404, { error: { code: 'NOT_FOUND', message: 'no fixture for ' + p } });
  };
  if (token) w.localStorage.setItem('tvproxy.token', JSON.stringify(token));
  if (!('errorReports' in store)) w.localStorage.setItem('tvproxy.errorReports', JSON.stringify('no'));
  for (const [k, v] of Object.entries(store)) w.localStorage.setItem('tvproxy.' + k, JSON.stringify(v));
  for (const f of scripts) w.eval(fs.readFileSync(path.join(APP, 'js', f), 'utf8'));
  opened.push(w);
  return { dom, w, d: w.document, calls, errors, app: w.TVProxyApp };
}

function closeAll() { while (opened.length) opened.pop().close(); }

const settle = (ms = 60) => new Promise((r) => setTimeout(r, ms));
const key = (w, code, type) => w.document.dispatchEvent(
  new w.KeyboardEvent(type || 'keydown', { keyCode: code, bubbles: true }));
const overlayText = (d) => d.getElementById('overlay').textContent;
/** The app opens on Today: to the Live TV page. */
const openLive = async (d) => { d.querySelector('[data-id="menu-live"]').click(); await settle(); };
const button = (d, re) => [...d.querySelectorAll('#overlay .btn, #app .btn')].find((b) => re.test(b.textContent));

module.exports = { boot, closeAll, settle, key, overlayText, button, fixture, openLive };
