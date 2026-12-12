'use strict';
// 1.35: a recording as a screen of the split screen: from disk, so no provider stream is needed. The pickers'
// Recordings tab, its own position (seek on the selected screen), progress, "Ended" with Replay / Close, split
// started from a recording, two recordings side by side, a recording that is still being recorded.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers');
const Logic = require('../app/js/logic.js');

test.afterEach(closeAll);
const BACK = 461, LEFT = 37, RIGHT = 39, OK = 13, UP = 38, REW = 412, FF = 417, YELLOW = 405;
const now = () => Math.floor(Date.now() / 1000);
const midnight = () => { const d = new Date(); d.setHours(0, 0, 0, 0); return Math.floor(d.getTime() / 1000); };
const team = (id, name) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score: 1, form: '', winner: false });

function day() {
  const t = now(), k = Math.max(midnight() + 60, t - 3 * 3600);
  return { date: '2026-12-12', today: '2026-12-12', all: true, days: [], leagues: [{ id: 'x', name: 'Eredivisie', table: false, live: 1, matches: [
    { id: '11', kickoff: t - 1800, state: 'in', clock: "30'", status: "30'", home: team('1', 'Ajax'), away: team('2', 'FC Utrecht'),
      channels: [{ channel_id: 1, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null },
    { id: '21', kickoff: t - 1200, state: 'in', clock: "20'", status: "20'", home: team('5', 'PSV'), away: team('6', 'NAC Breda'),
      channels: [{ channel_id: 3, name: 'NL: NPO 1', start: t - 2000, end: t + 6000 }], goals: [], league: 'x', spoiler: false, mine: false, recording: null },
    { id: '31', kickoff: k, state: 'post', clock: 'FT', status: 'FT', home: team('7', 'Feyenoord'), away: team('8', 'AZ'),
      channels: [{ channel_id: 2, name: 'NL: ESPN 2', start: k - 900, end: k + 7200 }], goals: [], league: 'x', spoiler: true, mine: false, recording: null }] }] };
}
const rec = (id, title, start, extra) => Object.assign({ id, title, channel: 'NL: ESPN 2', start, end: start + 3600, duration_s: 3600, time_zone: 'UTC', markers: [], progress: null,
  sources: [{ where: 'server', auth: true, size: 2000000000, url: 'https://tv.berrie.uk/api/app/v1/recordings/' + id + '/file' }] }, extra || {});
function library() {
  const k = day().leagues[0].matches[2].kickoff;
  return { items: [
    rec(5, 'Old film night', now() - 5 * 86400),
    rec(6, 'Feyenoord - AZ', k, { channel: 'NL: ESPN 2' }),         // today's match (the recorded half)
    rec(7, 'News', now() - 7200, { channel: 'NL: NPO 1' }),
    rec(8, 'Unreachable', now() - 3600, { sources: [] })] };
}
const UP_REC = () => ({ items: [{ id: 9, title: 'PSV - NAC Breda', channel: 'NL: NPO 1', channel_id: 3, start: now() - 1300, end: now() + 6000, state: 'recording', source: 'local', can_cancel: true }] });
const BUSY = { total: 1, in_use: 1, free: 0, uses: [{ kind: 'live', channel_id: 1, channel: 'ESPN 1 FHD', title: null, who: null, mine: true, viewers: 1 }] };
const FREE1 = { total: 1, in_use: 0, free: 1, uses: [] };

function bootRec(o = {}) {
  const st = { cur: o.status || BUSY };
  const ctx = boot({ store: o.store || {}, routes: Object.assign({
    '/sport/day': day, '/streams/status': () => st.cur, '/library': library, '/upcoming': UP_REC,
    '/sport/match': (b, p) => Object.assign({}, day().leagues[0].matches.find((x) => x.id === p.split('/')[3].split('?')[0]), { league_name: 'x', has_table: false, details: { events: [], stats: [], lineups: [] } }),
  }, o.routes || {}) });
  ctx.st = st;
  return ctx;
}
const item = (d, id) => d.querySelector('[data-id="' + id + '"]');
async function playEspn(w, d) {
  await settle(); await settle();
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id^="ch-"][data-id*="espn"]').click(); await settle(); await settle();
}
async function playRec(d, id) {
  await settle(); await settle();
  item(d, 'menu-recordings').click(); await settle();
  item(d, 'r-' + id).click(); await settle();
  [...d.querySelectorAll('#overlay .btn')].find((x) => /^Play$/.test(x.textContent)).click(); await settle(); await settle();
}
async function openPicker(w, d) {
  key(w, UP); await settle();
  item(d, 'ctl-split').click(); await settle(); await settle(); await settle();
}
const puts = (calls, id) => calls.filter((c) => c.method === 'PUT' && c.url.endsWith('/progress/' + id));
const at = (el, t) => Object.defineProperty(el, 'currentTime', { configurable: true, get: () => t, set: () => {} });

test('logic: the recordings to choose (today\'s matches first, then the newest), no stream needed with a recording on screen 1', () => {
  const L = day().leagues, lib = library().items;
  const list = Logic.splitRecordings(lib, UP_REC().items.concat([{ id: 2, state: 'scheduled', title: 'Later' }]), L, now());
  assert.deepStrictEqual(list.map((e) => e.id), [9, 6, 7, 5], 'today\'s match recordings first (the one being recorded, the recorded half), then the newest; no copy: left out');
  assert.deepStrictEqual([list[1].today, list[1].match.id, list[0].live, list[0].match.id, list[2].match], [true, '31', true, '21', null]);
  assert.strictEqual(Logic.splitRecordings([{ id: 3, film: true, sources: [{}] }], [], [], now()).length, 0, 'not films');
  assert.strictEqual(Logic.recMatch(L, { title: 'Ajax - FC Utrecht', channel: 'other', start: now() - 2000, end: now() + 600 }).id, '11', 'by a team in the title');
  // a recording on screen 1 uses no stream: one stream is enough for a live second screen
  const espn = { key: 'k1', ids: [1], source: 'local' }, npo = { key: 'k3', ids: [3], source: 'local' };
  assert.strictEqual(Logic.channelAvail(FREE1, npo, []).why, 'free');
  assert.strictEqual(Logic.channelAvail(FREE1, npo, [espn]).why, 'single', 'a live screen 1: as before');
  assert.strictEqual(Logic.noFreeStream(BUSY, [espn]), true);
  assert.strictEqual(Logic.noFreeStream(FREE1, []), false);
  assert.strictEqual(Logic.recLiveTarget(now() - 600, 60, now() - 3000, now()), now() - 540);
  assert.strictEqual(Logic.recLiveTarget(now() - 30, 60, now() - 3000, now()), null, 'past now: live');
  assert.strictEqual(Logic.recLiveTarget(now() - 3000, -600, now() - 3000, now()), now() - 3000, 'not before its start');
});

test('picker: no free stream -> the Recordings tab, all green; a recording as the second screen uses no stream', async () => {
  const { w, d, app, calls } = bootRec();
  await playEspn(w, d);
  await openPicker(w, d);
  assert.ok(item(d, 'sp2-tab-rec').classList.contains('on'), 'jumped to the recordings: no stream free');
  assert.match(d.querySelector('.sp2-rechead').textContent, /No stream free for a live channel .*Choose a recording instead/);
  const ids = [...d.querySelectorAll('#overlay .av-item')].map((x) => x.getAttribute('data-id'));
  assert.deepStrictEqual(ids, ['sp2-r-9', 'sp2-r-6', 'sp2-r-7', 'sp2-r-5']);
  for (const x of d.querySelectorAll('#overlay .av-item')) {
    assert.ok(x.classList.contains('av-ok'));
    assert.strictEqual(x.querySelector('.av-line').textContent, 'Free · From the recording: no stream needed');
  }
  assert.match(item(d, 'sp2-r-9').textContent, /● PSV - NAC Breda.*Recording now/);
  assert.match(item(d, 'sp2-r-6').textContent, /⚽ Today/);
  const before = calls.length;
  item(d, 'sp2-r-6').click(); await settle(); await settle();
  const v2 = d.getElementById('video2');
  assert.ok(v2 && /\/recordings\/6\/file/.test(v2.src), v2 && v2.src);
  assert.ok(!calls.slice(before).some((c) => c.url.endsWith('/streams/status')), 'no stream check: from disk');
  assert.strictEqual(app.split.kind, 'rec'); assert.strictEqual(app.split.matchId, '31', 'the match of the recording (backdrops)');
  assert.ok(/espn/i.test(d.getElementById('video').src), 'screen 1 plays on');
  // the channel list's Recordings tab and the Live tab chosen by hand
  key(w, UP); await settle();
  item(d, 'ctl-split2').click(); await settle(); await settle(); await settle();
  item(d, 'sp2-tab-live').click(); await settle(); await settle(); await settle();
  assert.ok(item(d, 'sp2-tab-live').classList.contains('on'), 'stays on Live');
  assert.match(d.querySelector('#overlay .av-head').textContent, /Choose a recording instead/);
  item(d, 'sp2-channels').click(); await settle(); await settle();
  const recTab = [...d.querySelectorAll('#overlay .chlist .grouptabs .btn')][0];
  assert.match(recTab.textContent, /Recordings/);
  recTab.click(); await settle(); await settle();
  assert.ok(item(d, 'sp2-tab-rec').classList.contains('on'));
  assert.match(item(d, 'sp2-r-6').textContent, /On screen now/);
});

test('seek keys act on the selected screen; progress saved; Ended with Replay / Close', async () => {
  const { w, d, app, calls } = bootRec({ status: FREE1 });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const v1 = d.getElementById('video'), v2 = d.getElementById('video2'), src1 = v1.src;
  v2.dispatchEvent(new w.Event('playing'));
  assert.strictEqual(app.split.sel, 0);
  key(w, RIGHT); assert.strictEqual(app.split.sel, 1, '◀ ▶ on a live screen: select');
  assert.match(d.getElementById('split-pos').textContent, /News · 0:00 of 1:00:00/);
  at(v2, 600);
  key(w, RIGHT); key(w, RIGHT); key(w, LEFT);
  assert.match(d.getElementById('split-pos').textContent, /News · ⏩ 11:00 of 1:00:00/);
  assert.strictEqual(app.split.sel, 1, 'still the recording');
  await settle(900);
  assert.match(v2.src, /\/recordings\/7\/file\?skip=\d+/, 'screen 2 jumped');
  assert.strictEqual(v1.src, src1, 'screen 1 (live) untouched');
  assert.strictEqual(app.state.playing.mode, 'live');
  at(v2, 0);
  key(w, FF); await settle(900);
  at(v2, 30);
  key(w, OK); assert.strictEqual(app.split.sel, 0, 'OK: the other screen (side by side)');
  key(w, RIGHT); assert.strictEqual(app.split.sel, 1);
  key(w, BACK); await settle();
  const p = puts(calls, 7);
  assert.ok(p.length, 'progress saved when it closes');
  assert.strictEqual(Math.round(p[p.length - 1].body.position_s), 720 + 30);
  assert.ok(p[p.length - 1].body.position_byte > 0);
  // again, to the end: Ended on that screen, Replay, Close
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  assert.match(item(d, 'sp2-r-7').textContent, /Resume at 12 min/, 'resumes where it was');
  item(d, 'sp2-r-7').click(); await settle(); await settle();
  const v2b = d.getElementById('video2');
  assert.match(v2b.src, /skip=/, 'from where it was left');
  at(v2b, 3600);
  v2b.dispatchEvent(new w.Event('ended')); await settle();
  assert.ok(puts(calls, 7).some((c) => c.body.watched === true), 'watched');
  const end = d.getElementById('split-end1');
  assert.ok(end && /Ended/.test(end.textContent) && /Replay/.test(end.textContent) && /Close/.test(end.textContent));
  assert.ok(app.split.on, 'the other screen plays on');
  key(w, RIGHT); key(w, OK); await settle(); await settle();
  assert.ok(!d.getElementById('split-end1'), 'Replay');
  assert.match(v2b.src, /\/recordings\/7\/file/); assert.doesNotMatch(v2b.src, /skip=/, 'from the start');
  v2b.dispatchEvent(new w.Event('ended')); await settle();
  key(w, BACK); await settle();
  assert.ok(!d.getElementById('video2') && !app.split.on, 'Close');
  assert.ok(app.state.playing && app.state.playing.mode === 'live');
});

test('a live second screen stays live: ⏪ ⏩ on it say so', async () => {
  const { w, d, app } = bootRec({ status: { total: 2, in_use: 1, free: 1, uses: BUSY.uses } });
  await playEspn(w, d);
  await openPicker(w, d);
  item(d, 'sp2-21').click(); await settle(); await settle();
  assert.strictEqual(app.split.kind, 'live');
  key(w, RIGHT); key(w, REW);
  assert.match(d.getElementById('toast').textContent, /stays live/);
  assert.ok(/npo-1/.test(d.getElementById('video2').src));
});

test('split from a recording: live channels (one stream is enough) and recordings; seek on screen 1; Ended -> Close shows screen 2', async () => {
  const { w, d, app, calls } = bootRec({ status: FREE1 });
  await playRec(d, 7);
  assert.strictEqual(app.state.playing.mode, 'recording');
  await openPicker(w, d);
  assert.ok(item(d, 'sp2-tab-live').classList.contains('on'), 'a stream is free: the live channels');
  assert.match(d.querySelector('#overlay .av-head').textContent, /Free now: 1/);
  const ajax = item(d, 'sp2-11');
  assert.ok(ajax.classList.contains('av-ok'), ajax.textContent);
  assert.strictEqual(ajax.querySelector('.av-line').textContent, 'Free');
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  assert.match(item(d, 'sp2-r-7').textContent, /On screen now/);
  item(d, 'sp2-tab-live').click(); await settle(); await settle(); await settle();
  item(d, 'sp2-11').click(); await settle(); await settle();
  const v1 = d.getElementById('video'), v2 = d.getElementById('video2');
  assert.ok(v2 && /espn/i.test(v2.src), 'ESPN next to the recording');
  assert.strictEqual(app.state.playing.mode, 'recording');
  // ◀ ▶ on screen 1 (the recording, selected): its own seek; the split stays
  at(v1, 100);
  key(w, RIGHT); key(w, RIGHT);
  assert.strictEqual(app.state.playing.seekTo, 220);
  await settle(900);
  assert.match(v1.src, /\/recordings\/7\/file\?skip=/);
  assert.ok(app.split.on && d.getElementById('video2'), 'the jump keeps the second screen');
  // the recording ends: Ended on screen 1; Back closes it and screen 2 (ESPN) goes on full screen
  at(v1, 3600);
  v1.dispatchEvent(new w.Event('ended')); await settle();
  assert.ok(puts(calls, 7).some((c) => c.body.watched === true));
  assert.ok(d.getElementById('split-end0'), 'Ended on screen 1');
  assert.ok(app.split.on);
  key(w, BACK); await settle(); await settle();
  assert.ok(!app.split.on && !d.getElementById('video2'));
  assert.strictEqual(app.state.playing.mode, 'live');
  assert.ok(/espn/i.test(v1.src), 'screen 2 is the main one now');
});

test('two recordings side by side; a recording being recorded from the start; layouts, swap, sound', async () => {
  const { w, d, app } = bootRec({ status: BUSY });
  await playRec(d, 6);
  await openPicker(w, d);
  item(d, 'sp2-tab-rec').click(); await settle(); await settle();
  item(d, 'sp2-r-9').click(); await settle();
  assert.match(d.getElementById('overlay').textContent, /Watch live/);
  item(d, 'sp2-rl-start').click(); await settle(); await settle();
  const v1 = d.getElementById('video'), v2 = d.getElementById('video2');
  assert.match(v2.src, /\/recordings\/9\/live\?from=start/);
  assert.match(v1.src, /\/recordings\/6\/file/);
  assert.strictEqual(app.split.matchId, '21');
  assert.ok(!v1.muted && v2.muted);
  key(w, OK); assert.strictEqual(app.split.sel, 1, 'OK: the other screen (◀ ▶ seek the selected recording)'); assert.ok(v1.muted && !v2.muted, 'the sound goes with the selection');
  key(w, YELLOW); key(w, OK);
  assert.strictEqual(app.split.big, 1, 'OK on the small one swaps');
  assert.strictEqual(v2.style.width, '1920px');
  // seek in the one being recorded: a moment of it
  key(w, RIGHT); await settle(900);
  assert.match(v2.src, /\/recordings\/9\/live\?at=\d+/);
  key(w, OK); assert.strictEqual(app.split.sel, 0, 'OK on the big one: the other screen');
  key(w, BACK); await settle();
  assert.ok(!app.split.on && app.state.playing.mode === 'recording');
});
