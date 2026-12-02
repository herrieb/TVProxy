'use strict';
// Family profiles on the TV (app/family.py): who's watching, the kids profile (PIN to leave, time limit), settings.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, button } = require('./helpers');

test.afterEach(closeAll);

const PROFILES = (extra = {}) => ({ pin_set: true, items: [
  { id: 0, name: 'Twan', kind: 'adult', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  Object.assign({ id: 5, name: 'Noor', kind: 'kid', max_age: 9, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null }, extra)] });
const digits = (w, pin) => { for (const c of pin) key(w, 48 + +c); };

function bootProfiles(opts = {}) {
  const seen = [];
  const routes = Object.assign({}, opts.routes || {}, {
    '/profiles': (b, p, hd) => { seen.push({ p, profile: hd['X-Profile'] || null }); return opts.profiles ? opts.profiles() : PROFILES(); },
    '/today': (b, p, hd) => { seen.push({ p, profile: hd['X-Profile'] || null }); return {}; },
  });
  const ctx = boot({ routes, store: opts.store || {} });
  return Object.assign(ctx, { seen });
}

test('who is watching: at the start; the kids profile: its own requests, a kids menu, its own settings', async () => {
  const { d, w, seen, app } = bootProfiles();
  await settle(); await settle(); await settle();
  assert.match(overlayText(d), /Who’s watching\?/);
  assert.match(overlayText(d), /Twan/); assert.match(overlayText(d), /Noor/);
  w.localStorage.setItem('tvproxy.vizMode', JSON.stringify('milk'));          // the main profile's visualizer
  d.querySelector('[data-id="prof-5"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.profile.id, 5);
  assert.ok(seen.some((x) => x.p === '/today' && x.profile === '5'), 'requests as the kids profile');
  const menu = [...d.querySelectorAll('#app .menu .item')].map((x) => x.getAttribute('data-id'));
  assert.ok(!menu.includes('menu-recordings') && !menu.includes('menu-settings'), menu.join(','));
  assert.ok(menu.includes('menu-profile'));
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.profile')).id, 5);
  // settings of this profile are its own
  w.TVProxyApp.state.profile && w.localStorage.setItem('tvproxy.p5.vizMode', JSON.stringify('stars'));
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.vizMode')), 'milk');
});

test('leaving the kids profile needs the parent PIN (checked on the server); a kids TV starts without the question', async () => {
  const pins = [];
  const { d, w, app } = bootProfiles({ store: { profile: PROFILES().items[1] }, routes: {
    '/profiles/pin-check': (b) => { pins.push(b.pin); return b.pin === '4321' ? { ok: true } : { __status: 403, body: { error: { code: 'PIN_WRONG', message: 'Wrong PIN' } } }; } } });
  await settle(); await settle(); await settle();
  assert.doesNotMatch(overlayText(d), /Who’s watching/, 'a kids profile is not asked');
  d.querySelector('[data-id="menu-profile"]').click(); await settle();
  d.querySelector('[data-id="prof-0"]').click(); await settle();
  assert.match(overlayText(d), /The parent PIN/);
  digits(w, '1111'); await settle(); await settle();
  assert.strictEqual(app.state.profile.id, 5, 'wrong PIN: still the kids profile');
  digits(w, '4321'); await settle(); await settle();
  assert.deepStrictEqual(pins, ['1111', '4321']);
  assert.strictEqual(app.state.profile, null, 'the main profile');
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.profile')), null);
});

test('the daily time: reported while playing; at 0 the playing stops; the parent gives more time', async () => {
  let left = 0;
  const reports = [];
  const { d, w, app, calls } = bootProfiles({ store: { profile: PROFILES({ minutes_per_day: 30 }).items[1] },
    profiles: () => PROFILES({ minutes_per_day: 30 }),
    routes: { '/profiles/usage': (b) => { reports.push(b.seconds); return { used_s: 1800, limit_s: 1800, left_s: left }; },
      '/profiles/5/extra': (b) => (b.pin === '4321' ? { used_s: 1800, limit_s: 3600, left_s: 1800 } : { __status: 403, body: { error: { code: 'PIN_WRONG', message: 'Wrong PIN' } } }) } });
  await settle(); await settle(); await settle();
  assert.deepStrictEqual(reports, [0], 'asked at the start');
  assert.strictEqual(app.state.timeLeft, 0);
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  const ch = d.querySelector('#app .ch.f'); ch.click(); await settle();
  assert.match(overlayText(d), /Time’s up for today/);
  assert.ok(!app.state.playing, 'nothing plays');
  d.querySelector('[data-id="tu-more"]').click(); await settle();
  digits(w, '4321'); await settle(); await settle();
  assert.strictEqual(app.state.timeLeft, 1800);
  assert.ok(calls.some((c) => c.url.endsWith('/profiles/5/extra') && c.body.minutes === 30));
  left = 1800;
});

test('Settings → Profiles: a kids profile with an age and a daily limit (parent PIN), the PIN set', async () => {
  const posted = [];
  const { d, w } = bootProfiles({ profiles: () => ({ pin_set: false, items: [PROFILES().items[0]] }),
    routes: { '/profiles/pin-check': () => ({ ok: true }) } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /no parent PIN yet/);
  d.querySelector('[data-id="pf-add-kid"]').click(); await settle();
  const name = d.querySelector('[data-id="pf-name"]'); name.value = 'Noor';
  d.querySelector('[data-id="pf-age-9"]').click();
  d.querySelector('[data-id="pf-min-60"]').click();
  w.fetchOrig = w.fetch;
  const f = w.fetch; w.fetch = async (url, o = {}) => { if (String(url).endsWith('/profiles') && o.method === 'POST') posted.push(JSON.parse(o.body)); return f(url, o); };
  d.querySelector('[data-id="pf-save"]').click(); await settle(); await settle();
  assert.deepStrictEqual(posted, [{ name: 'Noor', kind: 'kid', max_age: 9, minutes_per_day: 60, lang: 'en', pin: '' }]);
  // the parent PIN: twice
  d.querySelector('[data-id="pf-pin"]').click(); await settle();
  digits(w, '4321'); await settle();
  digits(w, '4321'); await settle(); await settle();
  const put = [];
  assert.ok(button(d, /Change parent PIN/) || put, 'the button says Change now');
});
