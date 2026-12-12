'use strict';
// 1.36: the split screen as ONE video. An LG plays one <video> at a time, so the partner server combines both
// screens (POST /split/start on the Pi); layout, sound, backdrop and jumps in a recording = /split/update (a new
// video); Back = /split/stop and screen 1 goes on alone; a failure = the reason and the match info panel.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers');

test.afterEach(closeAll);
const BACK = 461, LEFT = 37, RIGHT = 39, UP = 38, YELLOW = 405, PAUSE = 19;
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score: 1, form: '', winner: false });

function day() {
  const t = now();
  return { date: '2026-12-12', today: '2026-12-12', all: true, days: [], leagues: [{ id: 'x', name: 'Eredivisie', table: false, live: 2, matches: [
    { id: '11', kickoff: t - 1800, state: 'in', clock: "30'", status: "30'", home: team('1', 'Ajax'), away: team('2', 'FC Utrecht'),
      channels: [{ channel_id: 1, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null },
    { id: '21', kickoff: t - 1200, state: 'in', clock: "20'", status: "20'", home: team('5', 'PSV'), away: team('6', 'NAC Breda'),
      channels: [{ channel_id: 3, name: 'NL: NPO 1', start: t - 2000, end: t + 6000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null }] }] };
}
const rec = (id, title, start) => ({ id, title, channel: 'NL: NPO 1', start, end: start + 3600, duration_s: 3600, time_zone: 'UTC', markers: [], progress: null,
  sources: [{ where: 'server', auth: true, size: 2000000000, url: 'https://tv.berrie.uk/api/app/v1/recordings/' + id + '/file' }] });
const FREE = { total: 2, in_use: 1, free: 1, uses: [{ kind: 'live', channel_id: 1, channel: 'ESPN 1 FHD', title: null, who: null, mine: true, viewers: 1 }] };

/** The Pi: /split/start and /split/update answer a new combined URL each time (or `fail`). */
function bootCombo(o = {}) {
  const n = { v: 0 };
  const answer = (b) => {
    if (o.fail) return o.fail;
    n.v += 1;
    return { id: 'c1', url: 'https://tv2.berrie.uk/api/app/v1/compose/TOKEN' + n.v + 'abcdefghijkl/index.m3u8', server: 'Turkey', ready: true, encoder: 'vaapi' };
  };
  const answerUpdate = (b) => {
    if (o.failUpdate) return o.failUpdate;
    return answer(b);
  };
  return boot({ store: o.store || {}, routes: {
    '/sport/day': day, '/streams/status': () => FREE, '/library': () => ({ items: [rec(7, 'News', now() - 7200)] }), '/upcoming': () => ({ items: [] }),
    '/sport/match': (b, p) => Object.assign({}, day().leagues[0].matches.find((x) => x.id === p.split('/')[3].split('?')[0]), { league_name: 'x', has_table: false, details: { events: [], stats: [], lineups: [] } }),
    '/split/start': answer, '/split/update': answerUpdate, '/split/stop': () => ({ stopped: true }),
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

test('two live channels: one combined video in the one <video>; layout and sound = a new one; Back stops it', async () => {
  const { w, d, app, calls } = bootCombo();
  await playEspn(w, d);
  const video = d.getElementById('video'), espnSrc = video.getAttribute('src'), espnId = app.state.playing.variant.id;
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  assert.ok(!d.getElementById('video2'), 'no second <video>');
  const start = posts(calls, '/split/start');
  assert.strictEqual(start.length, 1);
  assert.deepStrictEqual(start[0].body.a, { channel: espnId });
  assert.deepStrictEqual(start[0].body.b, { channel: 3 });
  assert.strictEqual(start[0].body.layout, 'side');
  assert.strictEqual(start[0].body.audio, '1');
  assert.deepStrictEqual(start[0].body.playing, [espnId]);
  assert.match(video.getAttribute('src'), /compose\/TOKEN1/);
  assert.match(d.getElementById('split-wait').textContent, /Combining both screens on the .* server/);
  video.dispatchEvent(new w.Event('playing')); await settle();
  assert.ok(!d.getElementById('split-wait'), 'it plays: the note is gone');
  assert.strictEqual(d.getElementById('split-frame').style.display, 'block');
  assert.ok(app.split.on && app.split.kind === 'live');
  // YELLOW: the next layout = a new video (0.7 s after the last change)
  key(w, YELLOW); await settle(900);
  const up = posts(calls, '/split/update');
  assert.strictEqual(up.length, 1);
  assert.strictEqual(up[0].body.layout, 'pip-br');
  assert.strictEqual(up[0].body.id, 'c1');
  assert.match(video.getAttribute('src'), /TOKEN2/);
  // ▶: the other screen gets the sound = a new video with the sound of screen 2
  video.dispatchEvent(new w.Event('playing'));
  key(w, RIGHT); await settle(900);
  assert.strictEqual(posts(calls, '/split/update').pop().body.audio, '2');
  // pause: not while combined
  key(w, PAUSE); await settle();
  assert.match(d.getElementById('toast').textContent, /not available while both screens are combined/);
  // Back: stopped on the server, ESPN alone again
  key(w, BACK); await settle(); await settle();
  assert.strictEqual(posts(calls, '/split/stop').length, 1);
  assert.strictEqual(posts(calls, '/split/stop')[0].body.id, 'c1');
  assert.ok(!app.split.on);
  assert.strictEqual(video.getAttribute('src'), espnSrc);
});

test('a recording as screen 2: its position goes with the combined video; ◀ ▶ on it = update with the new place', async () => {
  const { w, d, app, calls } = bootCombo();
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const start = posts(calls, '/split/start').pop();
  assert.deepStrictEqual(start.body.b, { recording: 7, offset: 0 });
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  assert.strictEqual(app.split.kind, 'rec');
  // select screen 2 (the sound follows: a new video), then ▶ ▶ = two minutes on in the recording
  key(w, RIGHT); await settle(900);
  video.dispatchEvent(new w.Event('playing'));
  key(w, RIGHT); key(w, RIGHT); await settle(1800);
  const last = posts(calls, '/split/update').pop();
  assert.strictEqual(last.body.b.recording, 7);
  assert.ok(last.body.b.offset >= 120 && last.body.b.offset < 125, JSON.stringify(last.body.b));
  key(w, BACK); await settle();
});

test('it cannot be combined: the reason on screen, screen 1 goes on, the match info panel', async () => {
  const { w, d, app, calls } = bootCombo({ fail: { __status: 503, body: { error: { code: 'SPLIT_NEEDS_PARTNER', message: 'Turkey is not reachable: it combines the two screens.' } } } });
  await playEspn(w, d);
  const video = d.getElementById('video'), espnSrc = video.getAttribute('src');
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle(); await settle();
  assert.ok(!app.split.on);
  assert.match(d.getElementById('toast').textContent, /could not be combined: Turkey is not reachable/);
  assert.strictEqual(video.getAttribute('src'), espnSrc, 'ESPN never stopped');
  assert.ok(d.getElementById('mpanel'), 'the match info panel instead');
  assert.strictEqual(posts(calls, '/split/stop').length, 0);
});

test('a server without /split/start (an older Pi): the two <video>s as before', async () => {
  const { w, d, app } = boot({ routes: { '/sport/day': day, '/streams/status': () => FREE } });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  assert.ok(app.split.on && d.getElementById('video2'), 'the second <video>');
  assert.ok(/npo-1/.test(d.getElementById('video2').src));
});

test('the "did not work on this TV" note of 1.35 is not asked any more', async () => {
  const { w, d, calls } = bootCombo({ store: { splitFail: { at: 1, why: 'no picture' } } });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  assert.strictEqual(posts(calls, '/split/start').length, 1, 'straight to the combined video');
});

test('a change that does not come: the old picture stays, the split screen stays', async () => {
  // 12 Dec: the server stopped the old video before the new one had pictures; the TV got a 404 and fell back to one
  // channel. Now the server keeps the old video (kept: true) and the TV keeps playing it.
  const { w, d, app, calls } = bootCombo({ failUpdate: { kept: true, id: 'c1', url: 'https://tv2.berrie.uk/api/app/v1/compose/TOKEN1abcdefghijkl/index.m3u8', failed: 'the new video did not come' } });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  const src = video.getAttribute('src');
  assert.match(src, /TOKEN1/);
  // YELLOW: the next layout; the server cannot make it
  key(w, YELLOW); await settle(900);
  assert.strictEqual(posts(calls, '/split/update').length, 1);
  assert.strictEqual(video.getAttribute('src'), src, 'the old video keeps playing');
  assert.ok(app.split.on, 'the split screen stays');
  assert.match(d.getElementById('toast').textContent, /did not work/);
});

test('a change that fails with an error: the old picture stays, the split screen stays', async () => {
  const { w, d, app, calls } = bootCombo({ failUpdate: { __status: 502, body: { error: { code: 'COMPOSE_FAILED', message: 'Combining did not start' } } } });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  const video = d.getElementById('video');
  video.dispatchEvent(new w.Event('playing')); await settle();
  const src = video.getAttribute('src');
  key(w, YELLOW); await settle(900);
  assert.strictEqual(video.getAttribute('src'), src, 'the old video keeps playing');
  assert.ok(app.split.on, 'the split screen stays');
  assert.match(d.getElementById('toast').textContent, /did not work/);
});
