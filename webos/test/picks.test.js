'use strict';
// 1.23: Berrie picks (GET /taste, PUT/DELETE /taste/{id}): 10 films a round, like / don't know / don't like.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers');

test.afterEach(closeAll);

const card = (i, extra) => Object.assign({ id: i, title: 'Film ' + i, original_title: 'Film ' + i, year: '1999', overview: 'About ' + i,
  tagline: '', genres: ['Drama'], runtime: 125, rating: 8.1, age: 12, director: 'Michael Mann', cast: ['Al Pacino', 'Robert De Niro'],
  poster: '', backdrop: '', trailer: 'yt' + i, trailer_url: 'https://www.youtube.com/watch?v=yt' + i, vod: null }, extra || {});

function bootPicks() {
  let round = 0;
  const votes = [];
  const ctx = boot({ routes: {
    '/taste': (body, p) => {
      const m = p.match(/^\/taste\/(\d+)/);
      if (m) { votes.push([+m[1], body && body.vote]); return { counts: { like: 1, dislike: 0, unknown: 0, total: votes.length, ready: false } }; }
      round += 1;
      const base = round * 100;
      return { cards: Array.from({ length: 10 }, (_, i) => card(base + i, i === 1 ? { vod: 555 } : null)), round: 10, ready_at: 20, available: true,
        counts: { like: 0, dislike: 0, unknown: 0, total: 0, ready: false }, taste: { likes: ['Drama', 'Crime'], dislikes: ['Horror'] } };
    },
  } });
  ctx.votes = votes;
  return ctx;
}

test('Berrie picks: a card with everything, votes by button and colour key, back, round done, next 10', async () => {
  const { d, app, calls, votes } = bootPicks();
  await settle(); await settle();
  d.querySelector('[data-id="menu-picks"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.view, 'picks');
  const get = calls.filter((c) => c.url.indexOf('/taste?lang=') >= 0);
  assert.strictEqual(get.length, 1);
  let text = d.getElementById('app').textContent;
  assert.match(text, /Film 100/); assert.match(text, /1 \/ 10/); assert.match(text, /Michael Mann/); assert.match(text, /Al Pacino, Robert De Niro/);
  assert.match(text, /About 100/); assert.match(text, /2 h 5 min/); assert.match(text, /★ 8.1/); assert.match(text, /12\+/);
  assert.ok(d.querySelector('[data-id="pk-trailer"]'), 'trailer button');
  assert.ok(!d.querySelector('[data-id="pk-watch"]'), 'not in the catalogue: no Watch');
  d.querySelector('[data-id="pk-like"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /2 \/ 10/);
  assert.ok(d.querySelector('[data-id="pk-watch"]'), 'in the catalogue: Watch');
  key(d.defaultView, 404); await settle();                          // GREEN: like
  key(d.defaultView, 403); await settle();                          // RED: don't like
  d.querySelector('[data-id="pk-unknown"]').click(); await settle();
  assert.deepStrictEqual(votes.map((v) => v[1]), ['like', 'like', 'dislike', 'unknown']);
  d.querySelector('[data-id="pk-undo"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /4 \/ 10/);
  assert.ok(calls.some((c) => c.method === 'DELETE' && /\/taste\/103$/.test(c.url)), 'the last answer taken back');
  for (let i = 0; i < 7; i++) { d.querySelector('[data-id="pk-dislike"]').click(); await settle(); }
  text = d.getElementById('app').textContent;
  assert.match(text, /Round done!/); assert.match(text, /Drama, Crime/); assert.match(text, /Horror/);
  d.querySelector('[data-id="pk-next"]').click(); await settle(); await settle();
  assert.match(d.getElementById('app').textContent, /Film 200/);
});

test('the menu is a rail of icons that opens with the focus in it', async () => {
  const { d } = bootPicks();
  await settle(); await settle();
  const slot = d.querySelector('#app .menu-slot');
  assert.ok(slot && slot.querySelector('[data-id="menu-today"] .ic') && slot.querySelector('[data-id="menu-today"] .lb'));
  assert.ok(!slot.classList.contains('zone-focus'), 'closed while the focus is on the page');
  d.defaultView.Nav.focus(d.querySelector('[data-id="menu-live"]')); await settle();   // into the menu (jsdom has no layout)
  assert.ok(d.querySelector('#app .menu-slot').classList.contains('zone-focus'), 'open with the focus in it');
});
