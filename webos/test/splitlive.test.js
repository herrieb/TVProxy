'use strict';
// 1.38: srv01's live compositor. The combined video goes on while a screen, the layout or the sound changes: an
// update says inplace (and seek on the screen that jumped), the same URL comes back, the <video> is not loaded again,
// only the half that changed shows "Loading…", and the sound is one of the video's three tracks when the TV lists them.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers');

test.afterEach(closeAll);
const LEFT = 37, RIGHT = 39, UP = 38, YELLOW = 405, BACK = 461;
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score: 1, form: '', winner: false });
function day() {
  const t = now();
  return { date: '2026-12-13', today: '2026-12-13', all: true, days: [], leagues: [{ id: 'x', name: 'Eredivisie', table: false, live: 2, matches: [
    { id: '11', kickoff: t - 1800, state: 'in', clock: "30'", status: "30'", home: team('1', 'Ajax'), away: team('2', 'FC Utrecht'),
      channels: [{ channel_id: 1, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null },
    { id: '21', kickoff: t - 1200, state: 'in', clock: "20'", status: "20'", home: team('5', 'PSV'), away: team('6', 'NAC Breda'),
      channels: [{ channel_id: 3, name: 'NL: NPO 1', start: t - 2000, end: t + 6000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null }] }] };
}
const rec = (id, title, start) => ({ id, title, channel: 'NL: NPO 1', start, end: start + 3600, duration_s: 3600, time_zone: 'UTC', markers: [], progress: null,
  sources: [{ where: 'server', auth: true, size: 2000000000, url: 'https://tv.berrie.uk/api/app/v1/recordings/' + id + '/file' }] });
const FREE = { total: 2, in_use: 1, free: 1, uses: [{ kind: 'live', channel_id: 1, channel: 'ESPN 1 FHD', title: null, who: null, mine: true, viewers: 1 }] };
const URL1 = 'https://tv2.berrie.uk/api/app/v1/compose/TOKENLIVEabcdefghijkl/index.m3u8';

/** srv01 with the live compositor: one URL for the whole session; an update answers same: true. */
function bootLive(o = {}) {
  const ins = () => [{ state: 'playing', error: '' }, { state: o.loading ? 'loading' : 'playing', error: o.loading ? 'Could not connect' : '' }];
  let n = 0;
  const start = () => o.old ? { id: 'c1', url: URL1.replace('LIVE', 'OLD' + (++n)), server: 'Turkey', ready: true, encoder: 'vaapi' }
    : { id: 'c1', url: URL1, server: 'Turkey', ready: true, encoder: 'vaapi', live: true, same: false, tracks: ['both', '1', '2'], inputs: ins() };
  const update = (b) => {
    if (o.fail && b.inplace && (b.a.seek || b.b.seek) && o.fail-- > 0) return { __status: 502, body: { error: { code: 'SPLIT_FAILED', message: 'srv01 hiccup' } } };
    if (o.newUrl && b.inplace && (b.a.seek || b.b.seek)) return Object.assign(start(), { url: URL1.replace('LIVE', 'RESTARTED') });
    return b.inplace ? Object.assign(start(), { same: true, changed: [] }) : start();
  };
  return boot({ routes: {
    '/sport/day': day, '/streams/status': () => FREE, '/library': () => ({ items: [rec(7, 'News', now() - 7200)] }), '/upcoming': () => ({ items: [] }),
    '/sport/match': (b, p) => Object.assign({}, day().leagues[0].matches.find((x) => x.id === p.split('/')[3].split('?')[0]), { league_name: 'x', has_table: false, details: { events: [], stats: [], lineups: [] } }),
    '/split/start': start, '/split/update': update, '/split/stop': () => ({ stopped: true }),
  } });
}
const item = (d, id) => d.querySelector('[data-id="' + id + '"]');
const posts = (calls, path) => calls.filter((c) => c.method === 'POST' && c.url.endsWith(path));
async function playEspn(w, d) {
  await settle(); await settle();
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id^="ch-"][data-id*="espn"]').click(); await settle(); await settle();
}
async function openPicker(w, d) {
  key(w, UP); await settle();
  item(d, 'ctl-split').click(); await settle(); await settle(); await settle();
}
function tracks(video, n) {
  const list = Array.from({ length: n }, (_, i) => ({ enabled: i === 0, language: ['mul', 'qaa', 'mis'][i] }));
  Object.defineProperty(video, 'audioTracks', { value: list, configurable: true });
  return list;
}

test('the video goes on: a new layout is the same URL, no reload, no "Combining…" note', async () => {
  const { w, d, app, calls } = bootLive();
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  assert.strictEqual(video.getAttribute('src'), URL1);
  video.dispatchEvent(new w.Event('playing')); await settle();
  let loads = 0; const real = video.load.bind(video); video.load = () => { loads += 1; real(); };
  key(w, YELLOW); await settle(900);
  const up = posts(calls, '/split/update').pop();
  assert.strictEqual(up.body.inplace, true);
  assert.strictEqual(up.body.layout, 'pip-br');
  assert.ok(!up.body.a.seek && !up.body.b.seek, 'nothing jumped');
  assert.ok(!d.getElementById('split-wait'), 'no full-screen note');
  assert.ok(!d.getElementById('split-load0') && !d.getElementById('split-load1'), 'no half changed');
  await settle();
  assert.strictEqual(video.getAttribute('src'), URL1);
  assert.strictEqual(loads, 0, 'the <video> was not loaded again');
  assert.ok(app.split.on && app.split.cmb.t0, 'the clock goes on');
  key(w, BACK); await settle();
});

test('the sound: the TV lists three tracks → it switches them itself, srv01 mixes both in track 1', async () => {
  const { w, d, calls } = bootLive();
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  const list = tracks(video, 3);
  video.dispatchEvent(new w.Event('playing')); await settle(900);
  assert.deepStrictEqual(list.map((t) => t.enabled), [false, true, false], 'screen 1 = track 2');
  assert.strictEqual(posts(calls, '/split/update').pop().body.tracks, true, 'srv01 is told');
  // ▶: screen 2 and its sound, at once on the TV
  key(w, RIGHT); await settle();
  assert.deepStrictEqual(list.map((t) => t.enabled), [false, false, true], 'screen 2 = track 3, instantly');
  key(w, BACK); await settle();
});

test('the sound without the tracks: srv01 changes the mix (an update with the new sound)', async () => {
  const { w, d, calls } = bootLive();
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  tracks(video, 1);
  video.dispatchEvent(new w.Event('playing')); await settle();
  key(w, RIGHT); await settle(900);
  const up = posts(calls, '/split/update').pop();
  assert.strictEqual(up.body.audio, '2');
  assert.strictEqual(up.body.tracks, false);
  assert.strictEqual(up.body.inplace, true);
  assert.strictEqual(video.getAttribute('src'), URL1);
  key(w, BACK); await settle();
});

test('a jump in the recording on screen 2: seek on screen 2 only, "Loading…" on that half only', async () => {
  const { w, d, calls } = bootLive({ loading: true });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  key(w, RIGHT); await settle(900);           // select screen 2
  key(w, RIGHT); await settle(1000);         // ▶ = a minute on in the recording (applied 0.8 s after the press)
  assert.ok(d.getElementById('split-load1'), '"Loading…" on screen 2 while srv01 opens it');
  await settle(900);
  const up = posts(calls, '/split/update').pop();
  assert.strictEqual(up.body.b.seek, true);
  assert.ok(!up.body.a.seek, 'screen 1 plays on');
  assert.ok(up.body.b.offset >= 60, JSON.stringify(up.body.b));
  assert.ok(d.getElementById('split-load1'), '"Loading…" on screen 2');
  assert.ok(!d.getElementById('split-load0'), 'not on screen 1');
  assert.match(d.getElementById('toast').textContent, /Screen 2 is still loading: Could not connect/);
  assert.strictEqual(video.getAttribute('src'), URL1);
  key(w, BACK); await settle();
});

test('srv01 without the live compositor (an ffmpeg srv01): no inplace, every change a new URL as in 1.36', async () => {
  const { w, d, calls } = bootLive({ old: true });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  tracks(video, 3);
  video.dispatchEvent(new w.Event('playing')); await settle();
  assert.match(video.getAttribute('src'), /OLD1/);
  key(w, YELLOW); await settle(900);
  const up = posts(calls, '/split/update').pop();
  assert.ok(!up.body.inplace && !up.body.tracks, 'an old srv01 is not asked to change in place');
  assert.match(video.getAttribute('src'), /OLD2/, 'the new video is loaded');
  assert.match(d.getElementById('split-wait').textContent, /Combining both screens/);
  key(w, BACK); await settle();
});

async function liveSplit(w, d) {
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  return video;
}

test('another recording on screen 2 while the video plays: an in-place update, never stop + start', async () => {
  const { w, d, app, calls } = bootLive();
  const video = await liveSplit(w, d);
  let loads = 0; const real = video.load.bind(video); video.load = () => { loads += 1; real(); };
  const starts = posts(calls, '/split/start').length;
  key(w, UP); await settle();
  item(d, 'ctl-split2').click(); await settle(); await settle(); await settle();
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle();
  assert.ok(d.getElementById('split-load1'), '"Loading…" on screen 2 at once');
  assert.ok(!d.getElementById('split-load0'), 'screen 1 plays on');
  await settle(900);
  assert.strictEqual(posts(calls, '/split/stop').length, 0, 'the combined video was not stopped');
  assert.strictEqual(posts(calls, '/split/start').length, starts, 'no new video');
  const up = posts(calls, '/split/update').pop();
  assert.strictEqual(up.body.inplace, true);
  assert.strictEqual(up.body.b.recording, 7);
  assert.strictEqual(up.body.b.seek, true);
  assert.ok(!up.body.a.seek, 'screen 1 is not opened again');
  assert.strictEqual(video.getAttribute('src'), URL1);
  assert.strictEqual(loads, 0, 'the <video> was not loaded again');
  assert.ok(app.split.on && app.split.kind === 'rec', 'screen 2 is the recording now');
  key(w, BACK); await settle();
});

test('a jump answered with a new URL (srv01 restarted): the "Loading…" box goes with the old video', async () => {
  const { w, d } = bootLive({ newUrl: true });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  key(w, RIGHT); await settle(900);           // select screen 2
  key(w, RIGHT); await settle(1000);         // ▶ a minute on
  await settle(900);
  await settle(900);
  assert.match(video.getAttribute('src'), /RESTARTED/, 'the new video is loaded');
  assert.ok(!d.getElementById('split-load0') && !d.getElementById('split-load1'), 'no stale "Loading…" over the new video');
  key(w, BACK); await settle();
});

test('a jump that fails is not lost: the next change asks for it again', async () => {
  const { w, d, calls } = bootLive({ fail: 1 });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  key(w, RIGHT); await settle(900);           // select screen 2
  key(w, RIGHT); await settle(1000);         // ▶ a minute on: srv01 answers 502
  await settle(900);
  const failed = posts(calls, '/split/update').pop();
  assert.strictEqual(failed.body.b.seek, true);
  assert.match(d.getElementById('toast').textContent, /The change did not work/);
  key(w, YELLOW); await settle(900);         // the next change (the layout)
  const again = posts(calls, '/split/update').pop();
  assert.notStrictEqual(again, failed);
  assert.strictEqual(again.body.b.seek, true, 'the jump is asked again');
  assert.ok(again.body.b.offset >= 60, JSON.stringify(again.body.b));
  key(w, BACK); await settle();
});
