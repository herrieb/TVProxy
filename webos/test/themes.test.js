'use strict';
// The TV themes (css/themes.css, app/family.py GET/PUT /theme): per person, chosen in Settings or "Who's watching?".
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const { boot, closeAll, settle } = require('./helpers');

test.afterEach(closeAll);

const IDS = ['berrie', 'psv', 'galatasaray', 'noir', 'aurora', 'ocean', 'sunset', 'emerald', 'velvet', 'graphite'];
const PROFILES = (main = '', kid = '') => ({ pin_set: false, items: [
  { id: 0, name: 'Twan', kind: 'adult', theme: main, max_age: null, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null },
  { id: 5, name: 'Noor', kind: 'kid', theme: kid, max_age: 9, minutes_per_day: 0, used_s: 0, limit_s: 0, left_s: null }] });
const themeOf = (d) => (d.body.className.match(/theme-(\S+)/) || [])[1];

function bootThemes(opts = {}) {
  const puts = [];
  const routes = Object.assign({
    '/profiles': () => opts.profiles || PROFILES(),
    '/theme': (b, p, hd) => { if (b) puts.push({ body: b, profile: hd['X-Profile'] || null }); return { theme: b ? b.theme : 'berrie', themes: IDS }; },
  }, opts.routes || {});
  return Object.assign(boot({ routes, store: opts.store || {} }), { puts });
}

test('every theme has its pictures and its rules, and the server knows the same ten', () => {
  const app = path.join(__dirname, '..', 'app');
  const css = fs.readFileSync(path.join(app, 'css', 'themes.css'), 'utf8');
  for (const id of IDS) {
    for (const f of [`${id}.jpg`, `${id}@2x.jpg`, `${id}-card.jpg`]) assert.ok(fs.existsSync(path.join(app, 'img', 'themes', f)), f);
    if (id !== 'berrie') assert.match(css, new RegExp(`body\\.theme-${id} \\{`), id);
  }
  const py = fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'family.py'), 'utf8');
  assert.match(py, new RegExp(`THEMES = \\(${IDS.map((x) => `"${x}"`).join(', ')}\\)`));
  assert.match(fs.readFileSync(path.join(app, 'index.html'), 'utf8'), /css\/themes\.css/);
});

test('the app starts in the theme of the person watching, and follows the profile that is picked', async () => {
  const { d, w, app } = bootThemes({ profiles: PROFILES('psv', 'galatasaray') });
  await settle(); await settle(); await settle();
  assert.strictEqual(themeOf(d), 'psv');
  d.querySelector('[data-id="prof-5"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.profile.id, 5);
  assert.strictEqual(themeOf(d), 'galatasaray');
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.p5.theme')), 'galatasaray');   // kept per profile on the TV
});

test('a theme kept on the TV is shown before the server answers', async () => {
  const { d } = bootThemes({ store: { theme: 'noir' }, profiles: { pin_set: false, items: [] } });
  assert.strictEqual(themeOf(d), 'noir');
  await settle(); await settle();
});

test('an unknown theme falls back to the standard look', async () => {
  const { d } = bootThemes({ store: { theme: 'barcelona' }, profiles: { pin_set: false, items: [] } });
  assert.strictEqual(themeOf(d), 'berrie');
  await settle(); await settle();
});

test('choosing a theme: ten cards, shown at once, saved for this person', async () => {
  const { d, app, puts } = bootThemes({ profiles: { pin_set: false, items: PROFILES('aurora').items.slice(0, 1) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  d.querySelector('[data-id="theme"]').click(); await settle();
  const cards = [...d.querySelectorAll('#overlay .theme-card')];
  assert.strictEqual(cards.length, 10);
  assert.ok(d.querySelector('#overlay .dialog.dialog-themes'));
  assert.ok(d.querySelector('[data-id="theme-aurora"]').classList.contains('on'), 'the current one is marked');
  assert.ok(cards.every((c) => /img\/themes\/[a-z]+-card\.jpg$/.test(c.querySelector('img').getAttribute('src'))));
  d.querySelector('[data-id="theme-galatasaray"]').click(); await settle(); await settle();
  assert.strictEqual(themeOf(d), 'galatasaray');
  assert.deepStrictEqual(puts, [{ body: { theme: 'galatasaray' }, profile: null }]);
  assert.strictEqual(d.querySelectorAll('#overlay .theme-card').length, 0, 'the picker closed');
});

test('a theme that cannot be saved goes back to the one before', async () => {
  const { d, app } = bootThemes({
    profiles: { pin_set: false, items: PROFILES('ocean').items.slice(0, 1) },
    routes: { '/theme': (b) => (b ? { __status: 500, body: { error: { code: 'X', message: 'no' } } } : { theme: 'ocean', themes: IDS }) },
  });
  await settle(); await settle();
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  d.querySelector('[data-id="theme"]').click(); await settle();
  d.querySelector('[data-id="theme-psv"]').click(); await settle(); await settle(); await settle();
  assert.strictEqual(themeOf(d), 'ocean');
});
