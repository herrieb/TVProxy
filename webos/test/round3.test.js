'use strict';
// 1.16: Equal volume (Web Audio, with the safety fallback) and subtitle settings (docs/MORE-FEATURES.md 9, 10).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, overlayText, button, openLive } = require('./helpers');
const L = require('../app/js/logic.js');

test.afterEach(closeAll);
const RED = 403, BACK = 461;

/** A pretend Web Audio: records the graph; the analyser hears `level.value` (0 = silence). */
function mockAudio(w, level) {
  const made = { ctx: 0, sources: [], links: [], comp: null, gain: null };
  const param = () => ({ value: 0, setValueAtTime(v) { this.value = v; } });
  const node = (name) => ({ name, connect(t) { made.links.push([name, t.name]); }, disconnect() { made.links = made.links.filter((l) => l[0] !== name); } });
  w.AudioContext = function () { made.ctx++; this.state = 'running'; this.currentTime = 0; this.destination = node('dest'); };
  Object.assign(w.AudioContext.prototype, {
    createDynamicsCompressor() { const n = node('comp'); ['threshold', 'knee', 'ratio', 'attack', 'release'].forEach((k) => { n[k] = param(); }); made.comp = n; return n; },
    createGain() { const n = node('gain'); n.gain = param(); made.gain = n; return n; },
    createAnalyser() { const n = node('an'); n.getByteTimeDomainData = (a) => { a.fill(128); a[3] = 128 + level.value; }; return n; },
    createMediaElementSource(el) { made.sources.push(el); return node('src'); },
  });
  return made;
}
/** The 500 ms safety tick runs every 5 ms here; the video "plays" (time moves on). */
function fastAndPlaying(w) {
  const orig = w.setInterval.bind(w);
  w.setInterval = (fn, ms, ...a) => orig(fn, ms === 500 ? 5 : ms, ...a);
  Object.defineProperty(w.HTMLMediaElement.prototype, 'paused', { configurable: true, get: () => false });
  Object.defineProperty(w.HTMLMediaElement.prototype, 'currentTime', { configurable: true, get: () => Date.now() / 1000, set: () => {} });
}
async function playChannel(d, app) {
  await settle(); await settle();
  await openLive(d);
  const g = app.state.groups.find((x) => x.name === 'NL: ESPN 1');
  d.querySelector('[data-id="ch-' + g.key + '"]').click(); await settle();
  return g;
}

test('logic: compressor per mode, the 6 s silence check, subtitle settings and the automatic choice', () => {
  assert.strictEqual(L.eqParams('off'), null);
  assert.deepStrictEqual([L.eqParams('even').threshold, L.eqParams('even').ratio], [-24, 4]);
  assert.deepStrictEqual([L.eqParams('night').threshold, L.eqParams('night').ratio], [-36, 12]);
  const st = { playedMs: 0 };
  assert.strictEqual(L.eqCheck(st, 500, false, 0), 'wait');     // paused: does not count
  for (let i = 0; i < 11; i++) assert.strictEqual(L.eqCheck(st, 500, true, 0), 'wait');
  assert.strictEqual(L.eqCheck(st, 500, true, 0), 'fail');      // 6 s playing in silence
  assert.strictEqual(L.eqCheck({ playedMs: 0 }, 500, true, 0.2), 'ok');
  // settings: defaults, and the language remembered before 1.16 carried over
  assert.deepStrictEqual(L.subSettings(null, 'off'), { order: ['nl', 'en', 'tr'], off: true, size: 'normal', style: 'box', pos: 'bottom' });
  assert.deepStrictEqual(L.subSettings(null, 'en').order, ['en', 'nl', 'tr']);
  assert.strictEqual(L.subSettings(null, 'en').off, false);
  assert.deepStrictEqual(L.subSettings({ order: ['tr'], off: false, size: 'xl', style: 'nope' }, 'off'),
    { order: ['tr', 'nl', 'en'], off: false, size: 'xl', style: 'box', pos: 'bottom' });
  const items = [{ id: 1, lang: 'nl' }, { id: 2, lang: 'en' }];
  assert.strictEqual(L.subPick(items, { order: ['tr', 'en', 'nl'], off: false }).id, 2);
  assert.strictEqual(L.subPick(items, { order: ['tr', 'en', 'nl'], off: true }), null);
  assert.deepStrictEqual(L.subFirst(['nl', 'en', 'tr'], 'tr'), ['tr', 'nl', 'en']);
  assert.strictEqual(L.cueLine({ pos: 'higher' }), -3);
  assert.strictEqual(L.cueLine({ pos: 'bottom' }), 'auto');
  assert.strictEqual(L.subClasses({ size: 'large', style: 'yellow' }), 'subs-large subs-yellow');
});

test('equal volume Off (the default): no Web Audio and no crossOrigin, exactly as before', async () => {
  const { d, w, app } = boot();
  const audio = mockAudio(w, { value: 0 });
  await playChannel(d, app);
  const v = d.getElementById('video');
  assert.ok(v.getAttribute('src'));
  assert.strictEqual(v.getAttribute('crossorigin'), null);
  assert.strictEqual(audio.ctx, 0);
  assert.strictEqual(audio.sources.length, 0);
});

test('equal volume Even: the video goes through the compressor; Night and Off switch at once', async () => {
  const { d, w, app } = boot({ store: { eqMode: 'even' } });
  const level = { value: 40 };
  const audio = mockAudio(w, level);
  fastAndPlaying(w);
  await playChannel(d, app);
  const v = d.getElementById('video');
  assert.strictEqual(v.getAttribute('crossorigin'), 'anonymous');
  assert.strictEqual(audio.sources[0], v);
  assert.strictEqual(audio.comp.threshold.value, -24);
  assert.ok(audio.links.some((l) => l[0] === 'src' && l[1] === 'comp'));
  await settle(100);
  assert.doesNotMatch(d.getElementById('toast').textContent, /does not work/);
  // the player options (RED): Equal volume -> Night
  key(w, RED); await settle();
  assert.match(overlayText(d), /Equal volume: Even/);
  d.querySelector('[data-id="opt-eq"]').click(); await settle();
  d.querySelector('[data-id="eq-night"]').click(); await settle();
  assert.strictEqual(audio.comp.threshold.value, -36);
  assert.strictEqual(audio.comp.ratio.value, 12);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.eqMode')), 'night', 'remembered on the TV');
  assert.strictEqual(d.getElementById('video'), v, 'no restart');
  // Off while playing: straight past the compressor; the next channel gets a plain element again
  key(w, RED); await settle();
  d.querySelector('[data-id="opt-eq"]').click(); await settle();
  d.querySelector('[data-id="eq-off"]').click(); await settle();
  assert.ok(audio.links.some((l) => l[0] === 'src' && l[1] === 'an'));
  assert.ok(!audio.links.some((l) => l[0] === 'src' && l[1] === 'comp'));
  key(w, 33); await settle();                                            // CH+
  const plain = d.getElementById('video');
  assert.notStrictEqual(plain, v);
  assert.strictEqual(plain.getAttribute('crossorigin'), null);
  assert.strictEqual(audio.sources.length, 1);
});

test('equal volume safety: silence for 6 s of playing -> this video again without it, with a toast', async () => {
  const { d, w, app } = boot({ store: { eqMode: 'even' } });
  const audio = mockAudio(w, { value: 0 });
  fastAndPlaying(w);
  await playChannel(d, app);
  const v = d.getElementById('video');
  const url = v.getAttribute('src');
  await settle(300);
  const now = d.getElementById('video');
  assert.notStrictEqual(now, v, 'a fresh element (the old one stays in Web Audio)');
  assert.strictEqual(now.getAttribute('crossorigin'), null);
  assert.strictEqual(now.getAttribute('src'), url, 'the same channel');
  assert.match(d.getElementById('toast').textContent, /Equal volume does not work on this channel/);
  assert.strictEqual(audio.sources.length, 1);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.eqMode')), 'even', 'the setting itself stays');
});

test('equal volume safety: no Web Audio at all, or a media error with crossOrigin -> played without it', async () => {
  let r = boot({ store: { eqMode: 'night' } });
  await playChannel(r.d, r.app);                    // jsdom has no AudioContext
  await settle();
  assert.strictEqual(r.d.getElementById('video').getAttribute('crossorigin'), null);
  assert.match(r.d.getElementById('toast').textContent, /does not work/);
  closeAll();
  r = boot({ store: { eqMode: 'even' } });
  mockAudio(r.w, { value: 50 });
  await playChannel(r.d, r.app);
  const v = r.d.getElementById('video');
  v.dispatchEvent(new r.w.Event('error'));          // the server answered without CORS
  await settle();
  const now = r.d.getElementById('video');
  assert.notStrictEqual(now, v);
  assert.strictEqual(now.getAttribute('crossorigin'), null);
  assert.match(r.d.getElementById('toast').textContent, /does not work/);
});

test('equal volume in Settings', async () => {
  const { d, w } = boot();
  await settle(); await settle();
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="eqs-off"]').className.indexOf('primary') >= 0, 'Off by default');
  d.querySelector('[data-id="eqs-night"]').click(); await settle();
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.eqMode')), 'night');
});

test('subtitle settings: Settings -> Subtitles; size/style on the video, language order used by itself', async () => {
  const FILM = { id: 'p555', kind: 'provider', vod: 555, title: 'Heat', year: '1995', group: 'Drama', state: 'ready',
    container: 'mkv', duration_s: 9000, sources: [], posters: [], poster: '', progress: null, overview: '' };
  const SUBS = { available: true, items: [{ id: '5', lang: 'nl', name: 'Nederlands', release: 'Heat.NL', downloads: 7 },
    { id: '2', lang: 'en', name: 'English', release: 'Heat.EN', downloads: 500 }] };
  const { d, w } = boot({ store: { email: 'twan@x.nl' }, routes: {
    '/films': () => ({ available: false, reason: 'away', items: [FILM] }),
    '/details': () => ({ tmdb_id: 1, kind: 'movie', title: 'Heat', year: '1995', overview: '', cast: [], trailer: null, subtitles: true, genres: [] }),
    '/subtitles': (body, p) => (p.indexOf('.vtt') >= 0 ? 'WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi\n' : SUBS),
  } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-settings"]').click(); await settle();
  assert.match(d.getElementById('app').textContent, /Off by default/);
  d.querySelector('[data-id="subs-settings"]').click(); await settle();
  assert.match(overlayText(d), /Subtitle settings/);
  d.querySelector('[data-id="ss-lang-en"]').click(); await settle();
  d.querySelector('[data-id="ss-off-no"]').click(); await settle();
  d.querySelector('[data-id="ss-size-large"]').click(); await settle();
  d.querySelector('[data-id="ss-style-yellow"]').click(); await settle();
  d.querySelector('[data-id="ss-pos-higher"]').click(); await settle();
  assert.match(overlayText(d), /EN › NL › TR/);
  assert.deepStrictEqual(JSON.parse(w.localStorage.getItem('tvproxy.subSettings')),
    { order: ['en', 'nl', 'tr'], off: false, size: 'large', style: 'yellow', pos: 'higher' });
  d.querySelector('[data-id="ss-done"]').click(); await settle();
  // a film: English (first in the order) on by itself, styled
  d.querySelector('[data-id="menu-films"]').click(); await settle();
  d.querySelector('[data-id="f-p555"]').click(); await settle(); await settle();
  d.querySelector('[data-id="d-play"]').click(); await settle(); await settle(); await settle();
  const v = d.getElementById('video');
  assert.strictEqual(v.querySelector('track').getAttribute('srclang'), 'en');
  assert.strictEqual(v.className, 'subs-large subs-yellow');
  // also from the subtitles player option
  key(w, RED); await settle();
  d.querySelector('[data-id="opt-subs"]').click(); await settle(); await settle();
  button(d, /Subtitle settings…/).click(); await settle();
  d.querySelector('[data-id="ss-size-small"]').click(); await settle();
  assert.strictEqual(d.getElementById('video').className, 'subs-small subs-yellow', 'at once, while playing');
  key(w, BACK); await settle();
});
