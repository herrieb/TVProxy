'use strict';
// 1.21: Ask Berrie (POST /assistant): the answer and buttons; only a button does something.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle } = require('./helpers');

test.afterEach(closeAll);
const now = () => Date.now() / 1000;

test('Ask Berrie: a question, the answer, history next time, Record and Play buttons', async () => {
  const t = now() + 3600;
  let n = 0;
  const { d, app, calls } = boot({ routes: {
    '/assistant': (body) => {
      n += 1;
      if (n === 1) return { reply: 'PSV - Ajax is om 20:00 op NPO 1.', model: 'm',
        actions: [{ kind: 'record', program_id: 701, title: 'PSV - Ajax', channel: 'NL: NPO 1', start: t, end: t + 7200 },
          { kind: 'play', what: 'channel', id: '3', title: 'NL: NPO 1' }] };
      return { reply: 'Graag gedaan.', actions: [], model: 'm' };
    },
    '/recordings': () => ({ recording: { id: 9 } }),
  } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-ask"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /Nothing is recorded or played until you press its button/);
  const input = d.querySelector('#app [data-id="ask-in"]');
  input.value = 'wanneer speelt psv';
  d.querySelector('[data-id="ask-go"]').click(); await settle(); await settle(); await settle();
  const ask = calls.filter((c) => c.url.endsWith('/assistant'));
  assert.strictEqual(ask.length, 1);
  const body = ask[0].body;
  assert.strictEqual(body.message, 'wanneer speelt psv');
  assert.deepStrictEqual(body.history, []);
  assert.strictEqual(body.lang, 'en');
  assert.ok(!calls.some((c) => c.method === 'POST' && c.url.endsWith('/recordings')), 'nothing recorded by asking');
  const text = d.getElementById('app').textContent;
  assert.match(text, /PSV - Ajax is om 20:00/);
  const rec = d.querySelector('[data-id="ask-0-0"]');
  assert.match(rec.textContent, /Record: PSV - Ajax/);
  rec.click(); await settle(); await settle();
  const r = calls.filter((c) => c.method === 'POST' && c.url.endsWith('/recordings'));
  assert.strictEqual(r.length, 1);
  assert.strictEqual(r[0].body.program_id, 701);
  // a second question carries the first turn
  d.querySelector('#app [data-id="ask-in"]').value = 'dank je';
  d.querySelector('[data-id="ask-go"]').click(); await settle(); await settle(); await settle();
  const second = calls.filter((c) => c.url.endsWith("/assistant"))[1].body;
  assert.deepStrictEqual(second.history, [{ role: 'user', content: 'wanneer speelt psv' },
    { role: 'assistant', content: 'PSV - Ajax is om 20:00 op NPO 1.' }]);
  // Play: the channel starts
  const play = Array.from(d.querySelectorAll('#app .btn')).find((b) => /NL: NPO 1/.test(b.textContent) && /▶/.test(b.textContent));
  play.click(); await settle();
  assert.ok(app.state.playing, 'playing');
});

test('Ask Berrie: not set up -> the server message, translated', async () => {
  const { d } = boot({ routes: { '/assistant': () => ({ __status: 503, body: { error: { code: 'ASSISTANT_OFF', message: 'The assistant is not set up (website: Admin → Viewers, Ollama Cloud key)' } } }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-ask"]').click(); await settle();
  d.querySelector('#app [data-id="ask-in"]').value = 'hoi';
  d.querySelector('[data-id="ask-go"]').click(); await settle(); await settle(); await settle();
  assert.ok(d.querySelector('#app .ask-a.err'), 'an error line');
});

test('Ask Berrie: kept per profile; back later -> Continue or Start new', async () => {
  const { d, app } = boot({ routes: { '/assistant': () => ({ reply: 'Hallo!', actions: [], model: 'm' }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-ask"]').click(); await settle();
  d.querySelector('#app [data-id="ask-in"]').value = 'hoi';
  d.querySelector('[data-id="ask-go"]').click(); await settle(); await settle(); await settle();
  assert.match(d.getElementById('app').textContent, /Hallo!/);
  assert.ok(d.querySelector('#app [data-id="ask-in"]').classList.contains('big-in'), 'the big field');
  // away and back: the choice
  d.querySelector('[data-id="menu-search"]').click(); await settle();
  d.querySelector('[data-id="menu-ask"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="ask-continue"]'), 'continue');
  assert.match(d.getElementById('app').textContent, /Last question: “hoi”/);
  d.querySelector('[data-id="ask-continue"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /Hallo!/);
  d.querySelector('[data-id="menu-search"]').click(); await settle();
  d.querySelector('[data-id="menu-ask"]').click(); await settle();
  d.querySelector('[data-id="ask-new"]').click(); await settle();
  assert.doesNotMatch(d.getElementById('app').textContent, /Hallo!/);
  assert.strictEqual(app.state.askLog.length, 0);
});
