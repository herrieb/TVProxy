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

test('the menu stays open, with Live and Media as groups', async () => {
  const { d } = bootPicks();
  await settle(); await settle();
  const slot = d.querySelector('#app .menu-slot');
  assert.ok(slot.querySelector('[data-id="menu-today"] .lb'), 'the names are always there');
  const live = slot.querySelector('[data-id="menu-g-live"]').parentNode, media = slot.querySelector('[data-id="menu-g-media"]').parentNode;
  assert.ok(live.querySelector('[data-id="menu-live"]') && live.querySelector('[data-id="menu-guide"]') && live.querySelector('[data-id="menu-radio"]') && live.querySelector('[data-id="menu-recordings"]'));
  assert.ok(media.querySelector('[data-id="menu-films"]') && media.querySelector('[data-id="menu-picks"]'));
  assert.ok(!live.classList.contains('open') && !media.classList.contains('open'), 'closed on Today');
  d.querySelector('[data-id="menu-g-live"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="menu-g-live"]').parentNode.classList.contains('open'), 'Live opens');
  assert.ok(d.querySelector('[data-id="menu-live"]').classList.contains('active'), 'and goes to TV');
  d.querySelector('[data-id="menu-g-media"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="menu-films"]').classList.contains('active'), 'Media goes to Films');
  assert.ok(!d.querySelector('[data-id="menu-g-live"]').parentNode.classList.contains('open'), 'one group open at a time');
});

test('a question round: actors as cards, the answer goes into the steering, undo takes it back', async () => {
  const page = { cards: [{ id: -1, ask: 'actor', key: '31', title: 'Tom Hanks', overview: 'Known for: Big', poster: '' },
    { id: -2, ask: 'actor', key: '5', title: 'Zendaya', overview: 'Known for: Dune', poster: '' }],
  counts: { like: 0, dislike: 0, unknown: 0, total: 20, ready: false }, taste: {}, round: 10, ready_at: 20, available: true,
  theme: { kind: 'ask', ask: 'actor', label: 'Which actors do you like?' }, steer: { on: true, people: ['Jim Carrey'], more: [], less: [] } };
  const { d, calls } = boot({ routes: { '/taste': () => page } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-picks"]').click(); await settle(); await settle();
  const text = d.getElementById('app').textContent;
  assert.match(text, /Which actors do you like\?/);
  assert.match(text, /You told Berrie: Jim Carrey/);
  assert.match(d.querySelector('[data-id="pk-like"]').textContent, /Yes, more of this/);
  d.querySelector('[data-id="pk-like"]').click(); await settle();
  const put = calls.filter((c) => c.method === 'PUT' && c.url.includes('/taste/ask/actor/31'));
  assert.strictEqual(put.length, 1);
  assert.deepStrictEqual(put[0].body, { vote: 'like', title: 'Tom Hanks' });
  assert.ok(!calls.some((c) => c.method === 'PUT' && /\/taste\/-1/.test(c.url)), 'not a film vote');
  d.querySelector('[data-id="pk-undo"]').click(); await settle();
  assert.ok(calls.some((c) => c.method === 'DELETE' && c.url.includes('/taste/ask/actor/31')));
});
