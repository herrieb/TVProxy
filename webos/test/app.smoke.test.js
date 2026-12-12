'use strict';
// The whole webOS app in jsdom (a simulated browser in node, nothing is drawn):
// it signs in against the real API answers saved by the server's contract test
// (android/app/src/test/resources/api) and goes through every screen, so a
// JavaScript error in a screen shows up here and not on the TV.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const { JSDOM } = require('jsdom');

const APP = path.join(__dirname, '..', 'app');
const FIX = path.join(__dirname, '..', '..', 'android', 'app', 'src', 'test', 'resources', 'api');
const fixture = (n) => JSON.parse(fs.readFileSync(path.join(FIX, n + '.json'), 'utf8'));
const shift = Date.now() / 1000 - fixture('status').at;           // move the saved times to "now"
const TIME_KEYS = new Set(['start', 'end', 'at', 'since', 'from', 'to', 'updated_at', 'last_seen_at']);
function moved(v) {
  if (Array.isArray(v)) return v.map(moved);
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, TIME_KEYS.has(k) && typeof x === 'number' ? x + shift : moved(x)]));
  return v;
}
const ROUTES = [
  [/^\/me$/, 'me'], [/^\/channels/, 'channels'], [/^\/guide\/now/, 'guide_now'], [/^\/guide\/search/, 'search'],
  [/^\/guide\?/, 'guide'], [/^\/status/, 'status'], [/^\/library/, 'library'], [/^\/upcoming/, 'upcoming'],
];

function boot({ token = 'tok', settings = {}, homeReachable = false } = {}) {
  const html = fs.readFileSync(path.join(APP, 'index.html'), 'utf8').replace(/<script[^>]*><\/script>/g, '');
  const dom = new JSDOM(html, { url: 'http://tv.local/index.html', pretendToBeVisual: true, runScripts: 'outside-only' });
  const w = dom.window;
  const calls = [];
  const errors = [];
  w.addEventListener('error', (e) => errors.push(e.message));
  w.HTMLMediaElement.prototype.load = function () {};
  w.HTMLMediaElement.prototype.play = function () { return Promise.resolve(); };
  w.HTMLMediaElement.prototype.pause = function () {};
  w.fetch = async (url, opts = {}) => {
    calls.push([opts.method || 'GET', url, opts.body]);
    if (String(url).endsWith('/health')) { if (homeReachable) return { ok: true, status: 0 }; throw new TypeError('unreachable'); }
    const p = String(url).replace(/^https?:\/\/[^/]+\/api\/app\/v1/, '');
    const reply = (status, body) => ({ ok: status < 300, status, headers: { get: () => null }, text: async () => JSON.stringify(body), json: async () => body });
    if (p === '/login') return reply(201, fixture('login'));
    if (p.startsWith('/media-link')) return reply(200, { url: 'https://tv.example/api/app/v1/recordings/1/file?dev=1&exp=9&sig=x', expires: 9 });
    if (p.startsWith('/progress') || p.startsWith('/errors') || p.startsWith('/favorites') || p === '/recordings') return reply(200, { channel_ids: [], ok: true, note: '', recording: {} });
    if (!/^https?:/.test(String(url))) return reply(200, {});      // the home /health probe
    for (const [re, name] of ROUTES) if (re.test(p)) return reply(200, moved(fixture(name)));
    return reply(404, { error: { code: 'NOT_FOUND', message: 'no fixture for ' + p } });
  };
  if (token) w.localStorage.setItem('tvproxy.token', JSON.stringify(token));
  w.localStorage.setItem('tvproxy.errorReports', JSON.stringify(settings.errorReports || 'no'));
  for (const [k, v] of Object.entries(settings)) w.localStorage.setItem('tvproxy.' + k, JSON.stringify(v));
  for (const f of ['i18n.js', 'logic.js', 'cache.js', 'nav.js', 'app.js']) w.eval(fs.readFileSync(path.join(APP, 'js', f), 'utf8'));
  opened.push(w);
  return { dom, w, d: w.document, calls, errors };
}
const opened = [];
// the app has timers (status, guide, reminders): close the windows so node can end
test.afterEach(() => { while (opened.length) opened.pop().close(); });
const settle = () => new Promise((r) => setTimeout(r, 60));
const key = (w, code) => w.document.dispatchEvent(new w.KeyboardEvent('keydown', { keyCode: code, bubbles: true }));
const text = (d) => d.body.textContent;

test('without a session: the sign-in screen, and signing in', async () => {
  const { w, d, calls, errors } = boot({ token: null });
  await settle();
  assert.match(text(d), /Sign in with your Berrie TV account/);
  d.querySelector('input[type=email]').value = 'twan@x.nl';
  d.querySelector('input[type=password]').value = 'secret';
  d.querySelector('[data-id="signin"]').click();
  await settle(); await settle();
  const login = calls.find((c) => c[1].endsWith('/login'));
  assert.ok(login, 'login was sent');
  assert.strictEqual(JSON.parse(login[2]).platform, 'tv-webos');
  assert.match(text(d), /Live.*TV.*Guide/);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.token')), fixture('login').token);
  assert.deepStrictEqual(errors, []);
});

test('every screen renders with real data, and the player starts and stops', async () => {
  const { w, d, calls, errors } = boot();
  await settle(); await settle();
  assert.ok(d.querySelector('#app .today'), 'the app opens on Today');
  assert.match(text(d), /Today/);
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  assert.match(text(d), /NL: ESPN 1/);                                   // grouped channel name
  assert.match(text(d), /Red: options/);
  // channel options (red button) on the focused row
  const row = d.querySelector('[data-id^="ch-"]');
  w.Nav.focus(row);
  key(w, 403);
  assert.match(d.getElementById('overlay').textContent, /Record now/);
  key(w, 461);                                                           // Back closes the dialog
  assert.strictEqual(d.querySelector('#overlay .scrim'), null);
  // guide: channel, grid, search
  d.querySelector('[data-id="menu-guide"]').click(); await settle();
  assert.match(text(d), /Guide/); assert.match(text(d), /Today/);
  d.querySelector('[data-id="gt-grid"]').click(); await settle(); await settle();
  assert.match(text(d), /Favourites/);
  d.querySelector('[data-id="gt-search"]').click(); await settle();       // the guide's search: now the Search page
  assert.ok(d.querySelector('[data-id="menu-search"].active'));
  const input = d.querySelector('[data-id="search-in"]');
  input.value = 'PSV';
  d.querySelector('[data-id="search-go"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c[1].includes('/api/app/v1/search?q=PSV')));
  // recordings: library and the dialog with play / jump points
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  const card = d.querySelector('[data-id^="r-"]');
  assert.ok(card, 'a recording card');
  card.click();
  assert.match(d.getElementById('overlay').textContent, /Play|Resume/);
  key(w, 461);
  d.querySelector('[data-id="tab-up"]').click(); await settle();
  // settings
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  assert.match(text(d), /Start on the last channel/); assert.match(text(d), /Channel groups/);
  d.querySelector('[data-id="groups"]').click();
  assert.match(d.getElementById('overlay').textContent, /Show these groups/);
  key(w, 461);
  // live: play a channel, zap, back
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id^="ch-"]').click(); await settle();
  assert.ok(d.body.classList.contains('playing'), 'the player is on');
  assert.match(d.getElementById('video').src, /\.ts$|\.m3u8|^https?:/);
  key(w, 33); await settle();                                            // channel up
  key(w, 461); await settle();                                           // Back stops
  assert.ok(!d.body.classList.contains('playing'), 'the player stopped');
  assert.deepStrictEqual(errors, []);
});

async function playFirstRecording(opts) {
  const ctx = boot(opts);
  const { d } = ctx;
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  const play = [...d.querySelectorAll('#overlay .btn')].find((b) => /Play|From the start/.test(b.textContent));
  play.click(); await settle(); await settle();
  return ctx;
}

test('at home the copy on srv01 plays directly (no signed link needed)', async () => {
  const lib = fixture('library').items[0];
  if (!lib.sources.some((s) => s.where === 'home')) return;     // the fixture has no home copy
  const { d, calls, errors } = await playFirstRecording({ homeReachable: true });
  assert.ok(!calls.some((c) => c[1].includes('/media-link')));
  assert.match(d.getElementById('video').src, /\/files\/|\/skip\//);
  assert.deepStrictEqual(errors, []);
});

test('a recording from the server plays through a signed link', async () => {
  const { w, d, calls, errors } = boot();
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  const play = [...d.querySelectorAll('#overlay .btn')].find((b) => /Play|From the start/.test(b.textContent));
  play.click(); await settle(); await settle();
  assert.ok(calls.some((c) => c[1].includes('/media-link?path=')), 'asked for a signed link');
  assert.match(d.getElementById('video').src, /sig=/);
  assert.deepStrictEqual(errors, []);
});
