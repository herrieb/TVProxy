'use strict';
// The player's buttons on the screen (▲ or Info), for remotes without ⏪ ⏩ ⏸ and CH+/CH−; and
// "did you like it?" after a recording watched to the end (app/ratings.py).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, button, fixture, openLive } = require('./helpers');

test.afterEach(closeAll);
const UP = 38, BACK = 461;

test('live TV: ▲ shows the buttons; ⏪, Pause, CH+ work by OK; Back hides them first', async () => {
  const since = Date.now() / 1000 - 3600;
  const { d, w, app } = boot({ routes: { '/timeshift': (b, p) => (p.endsWith('/stream') ? {} : { buffering: true, since, now: Date.now() / 1000 }) } });
  await settle(); await settle();
  await openLive(d);
  d.querySelector('[data-id^="ch-"]').click(); await settle(); await settle();
  const first = app.state.playing.group;
  assert.match(overlayText(d), /▲ buttons/);
  key(w, UP); await settle();
  for (const id of ['ctl-rew', 'ctl-pause', 'ctl-ff', 'ctl-chdown', 'ctl-chup', 'ctl-list', 'ctl-stop'])
    assert.ok(d.querySelector('#overlay .osd [data-id="' + id + '"]'), id);
  d.querySelector('[data-id="ctl-pause"]').click(); await settle();
  assert.ok(app.state.playing.pausedAt > 0, 'paused by the button');
  assert.ok(d.querySelector('#overlay .osd [data-id="ctl-live"]'), 'back to live is offered');
  assert.match(d.querySelector('[data-id="ctl-pause"]').textContent, /Play/);
  d.querySelector('[data-id="ctl-chup"]').click(); await settle(); await settle();
  assert.notStrictEqual(app.state.playing.group, first, 'CH+ by the button');
  key(w, UP); await settle();
  assert.ok(d.querySelector('#overlay .osd .ctl'));
  key(w, BACK); await settle();
  assert.ok(app.state.playing, 'Back hides the buttons, the channel plays on');
  assert.ok(!d.querySelector('#overlay .osd .ctl'));
  key(w, BACK); await settle();
  assert.ok(!app.state.playing);
});

test('a recording: ⏪ ⏩ by button add up like the keys; Stop; then "did you like it?" once', async () => {
  const lib = fixture('library');
  const { d, w, app, calls } = boot({ routes: { '/library': () => lib, '/ratings': () => ({ items: [], ok: true }),
    '/suggestions': () => ({ items: [{ type: 'film', id: 'p901', vod: 901, title: 'Collateral', year: '2004', poster: '', rating: 7.5, overview: 'A cab.' }] }) } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /Aftrap/).click(); await settle(); await settle();
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-ff"]').click(); d.querySelector('[data-id="ctl-ff"]').click(); await settle();
  assert.match(overlayText(d), /⏩ to 18:40 of 2:20:00/);
  assert.ok(d.querySelector('[data-id="ctl-ff"]'), 'the buttons stay while seeking');
  await settle(900);
  // watched to the end, then Stop: the question
  const v = d.getElementById('video');
  Object.defineProperty(v, 'currentTime', { configurable: true, get: () => 8400 });
  app.state.playing.offset = 0;
  d.querySelector('[data-id="ctl-stop"]').click(); await settle();
  assert.ok(!app.state.playing);
  assert.match(overlayText(d), /Did you like it\?/);
  await settle(); await settle();
  assert.match(overlayText(d), /Maybe you like these:/, 'the films that go with it');
  assert.ok(d.querySelector('#overlay [data-id="sg-p901"]'), 'and the film itself');
  button(d, /Like it/).click(); await settle();
  const put = calls.filter((c) => c.method === 'PUT' && /\/ratings\/recording\/\d+$/.test(c.url));
  assert.strictEqual(put.length, 1);
  assert.strictEqual(put[0].body.vote, 'like');
});

test('a recording that is being recorded: the timeshift (a minute back, pause, live)', async () => {
  const { d, app, calls } = boot({ routes: { '/media-link': (b, p) => ({ url: 'http://x/rec.m3u8' }) } });
  await settle(); await settle();
  // the app plays a recording that is being recorded (the "watch live" of a running recording)
  app.state.playing = { mode: 'reclive', recId: 7, title: 'Live match' };
  await settle();
  key(d.defaultView, UP); await settle();
  for (const id of ['ctl-rew', 'ctl-pause', 'ctl-ff', 'ctl-live'])
    assert.ok(d.querySelector('#overlay .osd [data-id="' + id + '"]'), id);
  // a minute back: the server is asked for the bytes at that moment
  d.querySelector('[data-id="ctl-rew"]').click(); await settle(); await settle();
  const link = calls.filter((c) => c.url.indexOf('/media-link') >= 0).pop();
  assert.ok(link, 'the media link is asked for');
  assert.match(link.url, /recordings%2F7%2Flive%3Fat%3D/, 'with the moment: ' + link.url);
  // back to live: the stream starts at the live edge again
  d.querySelector('[data-id="ctl-live"]').click(); await settle(); await settle();
  const links = calls.filter((c) => c.url.indexOf('/media-link') >= 0);
  assert.match(links[links.length - 1].url, /recordings%2F7%2Flive%3Fat%3D/, 'live at the edge');
});
