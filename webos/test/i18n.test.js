'use strict';
// The languages (i18n.js): each profile its own; the main profile only chooses its language.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const { boot, closeAll, settle, key } = require('./helpers');

test.afterEach(closeAll);

const PROFILES = { pin_set: false, items: [
  { id: 0, name: 'Twan', kind: 'adult', lang: 'nl', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  { id: 4, name: 'Tugce', kind: 'adult', lang: 'tr', max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null }] };

test('every text has a Dutch and a Turkish version, and every T() text in the app is known', () => {
  const T = require('../app/js/i18n.js');
  const seen = new Set();
  for (const r of T.ROWS) {
    assert.strictEqual(r.length, 3, r[0]);
    assert.ok(!seen.has(r[0]), 'twice: ' + r[0]); seen.add(r[0]);
    if (r[0] !== ' any more') assert.ok(r[1] && r[2], r[0]);
  }
  const src = fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'app.js'), 'utf8');
  const missing = [...src.matchAll(/T\('((?:[^'\\\n]|\\.)*)'\)/g)].map((m) => eval("'" + m[1] + "'")).filter((s) => !seen.has(s));
  assert.deepStrictEqual(missing, []);
});

test('the language follows the profile; the main profile sets its own language', async () => {
  const puts = [];
  const { d, app } = boot({ routes: { '/profiles': (b, p) => { if (b && p === '/profiles/0') { puts.push(b); return Object.assign({}, PROFILES.items[0], b); } return PROFILES; } } });
  await settle(); await settle(); await settle();
  assert.match(d.querySelector('#overlay').textContent, /Wie kijkt er\?/, 'the main profile is Dutch');
  d.querySelector('[data-id="prof-4"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.profile.id, 4);
  const menu = d.querySelector('#app .menu').textContent;
  assert.match(menu, /Bugün/); assert.match(menu, /Canlı/); assert.match(menu, /Medya/);
  assert.strictEqual(d.documentElement.lang, 'tr');
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /Profiller/);
  d.querySelector('[data-id="pf-edit-0"]').click(); await settle();
  assert.strictEqual(d.querySelector('[data-id="pf-name"]').value, 'Twan');
  assert.ok(!d.querySelector('[data-id="pf-delete"]'), 'the main profile cannot be deleted');
  d.querySelector('[data-id="pf-lang-en"]').click();
  d.querySelector('[data-id="pf-save"]').click(); await settle(); await settle();
  assert.deepStrictEqual(puts, [{ name: 'Twan', lang: 'en', pin: '' }]);
  assert.strictEqual(app.state.profile.id, 4, 'still Tugce, in Turkish');
  assert.match(d.querySelector('#app .menu').textContent, /Bugün/);
});
