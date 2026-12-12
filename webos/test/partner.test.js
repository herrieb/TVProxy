'use strict';
// 1.34: two servers (docs/PARTNER.md): the partner's channels (Turkey) next to the Pi's (Netherlands), each server its
// own stream; which channels can still be the second screen, the server badge, no pause live TV for partner channels.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, fixture } = require('./helpers');
const Logic = require('../app/js/logic.js');

test.afterEach(closeAll);
const BLUE = 406, UP = 38, DOWN = 40, OK = 13;
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score: 0, form: '', winner: false });

const TR = [
  { id: 905, base_name: 'tr: trt 1', favorite: false, group: 'Turkey · TR: Ulusal', logo: '', name: 'TR: TRT 1', number: 905, quality: '', quality_rank: 0,
    slug: 'partner-905', source: 'partner', source_name: 'Turkey', streams: { direct: 'https://tv.berrie.uk/live/partner-905.m3u8?token=TEST', ts: '' } },
  { id: 906, base_name: 'hd: bein sports 1', favorite: false, group: 'Turkey · TR: Spor', logo: '', name: 'HD: beIN Sports 1', number: 906, quality: 'HD', quality_rank: 0,
    slug: 'partner-906', source: 'partner', source_name: 'Turkey', streams: { direct: 'https://tv.berrie.uk/live/partner-906.m3u8?token=TEST', ts: '' } }];
const channels = () => { const f = fixture('channels'); f.items = f.items.map((c) => Object.assign({ source: 'local', source_name: '' }, c)).concat(TR); f.total = f.items.length; return f; };

const use = (id, channel, kind, source, extra) => Object.assign({ kind: kind || 'live', channel_id: id, channel, title: null, who: null, mine: false, viewers: 1, since: now(), source: source || 'local' }, extra || {});
/** /streams/status with the Pi (local, 1 stream) and the partner (Turkey, 1 stream). */
function status(local, partner, reach) {
  const src = (source, name, uses, ok) => ({ source, name, reachable: ok !== false, total: ok === false ? 0 : 1, in_use: uses.length, free: ok === false ? 0 : Math.max(0, 1 - uses.length), uses });
  const s = [src('local', '', local), src('partner', 'Turkey', partner, reach)];
  return { total: s[0].total + s[1].total, in_use: local.length + partner.length, free: s[0].free + s[1].free, uses: local.concat(partner), sources: s };
}

function day() {
  const t = now();
  const m = (id, home, away, ch) => ({ id, kickoff: t - 1800, state: 'in', clock: "30'", status: "30'", home: team(id + 'h', home), away: team(id + 'a', away),
    channels: [ch], goals: [], league: 'x', spoiler: false, mine: false, recording: null });
  return { date: '2026-12-12', today: '2026-12-12', all: true, days: [], leagues: [{ id: 'x', name: 'Mixed', table: false, live: 3, matches: [
    m('11', 'Ajax', 'FC Utrecht', { channel_id: 1, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000, source: 'local' }),
    m('21', 'PSV', 'NAC Breda', { channel_id: 3, name: 'NL: NPO 1', start: t - 2000, end: t + 6000, source: 'local' }),
    m('41', 'Galatasaray', 'Fenerbahce', { channel_id: 906, name: 'HD: beIN Sports 1', start: t - 2000, end: t + 6000, source: 'partner' })] }] };
}
const PARTNER_REC = () => ({ id: 77, title: 'Galatasaray - Fenerbahce', channel: 'HD: beIN Sports 1', source: 'partner', start: now() - 9000, end: now() - 2000, duration_s: 7000, time_zone: 'UTC',
  markers: [], progress: null, sources: [{ where: 'partner', auth: true, size: 1000000, url: 'https://tv.berrie.uk/api/app/v1/recordings/77/file' }] });

function bootTwo(o = {}) {
  const st = { cur: o.status || status([use(1, 'NL: ESPN 1 FHD')], []) };
  const ctx = boot({ store: o.store || {}, routes: Object.assign({
    '/channels': channels, '/sport/day': day, '/streams/status': () => st.cur,
    '/sport/match': (b, p) => Object.assign({}, day().leagues[0].matches.find((x) => x.id === p.split('/')[3].split('?')[0]), { league_name: 'Mixed', has_table: false, details: { events: [], stats: [], lineups: [] } }),
  }, o.routes || {}) });
  ctx.st = st;
  return ctx;
}
async function playKey(d, w, tabText, rowRe) {
  await settle(); await settle();
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  if (tabText) { [...d.querySelectorAll('#app .grouptabs .btn')].find((b) => b.textContent === tabText).click(); await settle(); }
  [...d.querySelectorAll('#app [data-id^="ch-"]')].find((r) => rowRe.test(r.textContent)).click(); await settle(); await settle();
}
const item = (d, id) => d.querySelector('[data-id="' + id + '"]');

test('logic: every server its own streams (Dutch + Turkish side by side, two Dutch need 2 on the Pi)', () => {
  const g = (id, source) => ({ key: 'k' + id, ids: [id], source: source || 'local' });
  const espn = g(1), npo = g(3), trt = g(905, 'partner'), bein = g(906, 'partner');
  let st = status([use(1, 'NL: ESPN 1 FHD')], []);
  assert.deepStrictEqual([Logic.channelAvail(st, trt, [espn]).ok, Logic.channelAvail(st, trt, [espn]).why], [true, 'free']);
  const a = Logic.channelAvail(st, npo, [espn]);
  assert.deepStrictEqual([a.ok, a.why, a.source, a.many, a.uses[0].channel], [false, 'busy', 'local', true, 'NL: ESPN 1 FHD']);
  assert.strictEqual(st.free, 1, 'the top-level free says 1, but not for a Dutch channel');
  assert.strictEqual(Logic.channelAvail(st, espn, []).why, 'shared', 'already playing: no extra stream');
  assert.strictEqual(Logic.channelAvail(st, espn, [espn]).why, 'same');
  assert.deepStrictEqual(Logic.freeNow(st, [espn]), [{ source: 'partner', name: 'Turkey', free: 1 }, { source: 'local', name: '', free: 0 }]);
  // the channel on screen 1 just started (the status does not list it yet): it takes its server's stream all the same
  st = status([], []);
  assert.strictEqual(Logic.channelAvail(st, npo, [espn]).why, 'busy');
  assert.strictEqual(Logic.channelAvail(st, bein, [trt]).why, 'busy');
  assert.strictEqual(Logic.channelAvail(st, bein, [espn]).why, 'free');
  // replacing a screen: the channel that goes frees its stream (not a recording, not when others watch it too)
  st = status([use(1, 'NL: ESPN 1 FHD')], [use(905, 'TR: TRT 1', 'live', 'partner')]);
  assert.strictEqual(Logic.channelAvail(st, npo, [trt], espn).why, 'free');
  assert.strictEqual(Logic.channelAvail(st, bein, [trt], espn).why, 'busy');
  assert.strictEqual(Logic.channelAvail(st, espn, [trt], espn).why, 'current');
  assert.strictEqual(Logic.channelAvail(status([use(1, 'x', 'live', 'local', { viewers: 2 })], []), npo, [], espn).why, 'busy');
  // the partner does not answer
  st = status([use(1, 'NL: ESPN 1 FHD')], [], false);
  assert.strictEqual(Logic.channelAvail(st, trt, [espn]).why, 'single', 'one stream in all now');
  assert.strictEqual(Logic.channelAvail(Object.assign(st, { sources: [st.sources[0], Object.assign({}, st.sources[1])], total: 3 }), trt, [espn]).why, 'single');
  const two = status([], [], false); two.sources[0].total = 2; two.sources[0].free = 2;
  assert.strictEqual(Logic.channelAvail(two, trt, [espn]).why, 'unreachable');
  // an older server (no sources): the top-level numbers, as before
  assert.strictEqual(Logic.channelAvail({ total: 2, free: 1, uses: [{ channel_id: 1 }] }, npo, [espn]).why, 'free');
  assert.strictEqual(Logic.channelAvail({ total: 2, free: 0, uses: [{ channel_id: 1 }, { channel_id: 9 }] }, npo, [espn]).why, 'busy');
  assert.strictEqual(Logic.channelAvail({ total: 1, free: 0, uses: [] }, npo, [espn]).why, 'single');
  // channels carry their server; a recording on the partner plays through /media-link like a server copy
  const gs = Logic.groupChannels(channels().items);
  const tg = gs.find((x) => x.ids[0] === 905);
  assert.deepStrictEqual([tg.source, tg.sourceName, tg.group], ['partner', 'Turkey', 'Turkey · TR: Ulusal']);
  assert.strictEqual(gs.find((x) => x.ids[0] === 3).source, 'local');
  assert.ok(Logic.partnerOnly(tg) && !Logic.partnerOnly(gs[0]));
  assert.deepStrictEqual(Logic.orderedSources(PARTNER_REC(), {}).map((s) => s.where), ['partner']);
});

test('second screen picker: "Free now" per server, each match playable or dimmed with the reason, the badge', async () => {
  const { w, d, calls } = bootTwo();
  await playKey(d, w, null, /ESPN/);
  key(w, UP); await settle();
  item(d, 'ctl-split').click(); await settle(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/streams/status')), 'asked when the picker opens');
  const ov = d.getElementById('overlay');
  assert.match(ov.querySelector('.av-head').textContent, /^Free now: Turkey \(1\) · Netherlands \(0\)$/);
  const tr = item(d, 'sp2-41'), nl = item(d, 'sp2-21');
  assert.ok(tr.classList.contains('av-ok') && !tr.classList.contains('av-no'));
  assert.match(tr.textContent, /HD: beIN Sports 1 \(Turkey\)/, 'the match channel with its server');
  assert.match(tr.querySelector('.src-badge').textContent, /Turkey/);
  assert.match(tr.querySelector('.av-line').textContent, /^Free$/);
  assert.ok(nl.classList.contains('av-no') && nl.classList.contains('f'), 'dimmed, still focusable');
  assert.strictEqual(nl.querySelector('.av-line').textContent, 'Netherlands stream in use: NL: ESPN 1 FHD (watching)');
  assert.match(nl.querySelector('.src-badge').textContent, /Netherlands/);
  // OK on the dimmed one: the reason, and the match info instead
  nl.click(); await settle(); await settle();
  assert.match(d.getElementById('toast').textContent, /Netherlands stream in use/);
  assert.ok(!d.getElementById('video2'));
  assert.ok(item(d, 'sp2-info'), 'Match info instead');
  key(w, 461); await settle();
  key(w, UP); await settle();
  item(d, 'ctl-split').click(); await settle(); await settle(); await settle();
  item(d, 'sp2-41').click(); await settle(); await settle();
  const v2 = d.getElementById('video2');
  assert.ok(v2 && /partner-906\.m3u8/.test(v2.src), 'the Turkish match next to the Dutch one');
});

test('second screen: choose a channel; in the channel list while split is open every channel shows its state', async () => {
  const { w, d, st } = bootTwo();
  await playKey(d, w, null, /ESPN/);
  key(w, UP); await settle();
  item(d, 'ctl-split').click(); await settle(); await settle(); await settle();
  item(d, 'sp2-channels').click(); await settle(); await settle();
  const list = d.querySelector('#overlay .chlist.picking');
  assert.ok(list, 'the channel list to choose from');
  assert.match(list.querySelector('.av-head').textContent, /Free now: Turkey \(1\) · Netherlands \(0\)/);
  const npo = [...list.querySelectorAll('.ch')].find((r) => /NPO/.test(r.textContent));
  assert.ok(npo.classList.contains('av-no'));
  assert.match(npo.textContent, /Netherlands stream in use: NL: ESPN 1 FHD \(watching\)/);
  npo.click(); await settle();
  assert.match(d.getElementById('toast').textContent, /Netherlands stream in use/);
  assert.ok(!d.getElementById('video2'), 'not opened');
  [...list.querySelectorAll('.grouptabs .btn')].find((b) => b.textContent === 'Turkey · TR: Ulusal').click(); await settle(); await settle();
  const trt = [...d.querySelectorAll('#overlay .chlist .ch')].find((r) => /TRT 1/.test(r.textContent));
  assert.ok(trt.classList.contains('av-ok')); assert.match(trt.textContent, /Turkey/); assert.match(trt.textContent, /Free/);
  trt.click(); await settle(); await settle();
  assert.ok(/partner-905/.test(d.getElementById('video2').src));
  // now both servers are busy; ▼ the channel list: screen 1 (with the frame) can change to NPO 1 (ESPN makes way),
  // not to beIN (Turkey's stream is TRT 1's)
  st.cur = status([use(1, 'NL: ESPN 1 FHD')], [use(905, 'TR: TRT 1', 'live', 'partner')]);
  key(w, DOWN); await settle(); await settle(); await settle();
  const head = d.querySelector('#overlay .chlist .av-head');
  assert.ok(head, 'the states in the channel list while split is open');
  const npo2 = [...d.querySelectorAll('#overlay .chlist .ch')].find((r) => /NPO/.test(r.textContent));
  assert.ok(npo2.classList.contains('av-ok'), npo2.textContent);
  [...d.querySelectorAll('#overlay .chlist .grouptabs .btn')].find((b) => b.textContent === 'Turkey · TR: Spor').click(); await settle(); await settle();
  const bein = [...d.querySelectorAll('#overlay .chlist .ch')].find((r) => /beIN/.test(r.textContent));
  assert.ok(bein.classList.contains('av-no'));
  assert.match(bein.textContent, /Turkey stream in use: TR: TRT 1 \(watching\)/);
});

test('info panel: Other matches "Add as second screen" shows each state', async () => {
  const { w, d } = bootTwo();
  await playKey(d, w, null, /ESPN/);
  key(w, BLUE); await settle(); await settle();
  item(d, 'mp-tab-other').click(); await settle(); await settle(); await settle();
  const nl = item(d, 'mp-2-21'), tr = item(d, 'mp-2-41');
  assert.ok(nl.classList.contains('av-no')); assert.match(nl.textContent, /Netherlands stream in use/);
  assert.ok(tr.classList.contains('av-ok')); assert.match(tr.textContent, /Turkey/);
  assert.match(d.getElementById('mpanel').textContent, /Free now: Turkey \(1\) · Netherlands \(0\)/);
  tr.click(); await settle(); await settle();
  assert.ok(/partner-906/.test(d.getElementById('video2').src));
});

test('a partner channel: its own group, the badge, no pause/rewind (said, not an error)', async () => {
  const { w, d, app, calls } = bootTwo({ status: status([], []) });
  await settle(); await settle();
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  const tabs = [...d.querySelectorAll('#app .grouptabs .btn')].map((b) => b.textContent);
  assert.ok(tabs.includes('Turkey · TR: Ulusal') && tabs.includes('Turkey · TR: Spor'), tabs.join('|'));
  await playKey(d, w, 'Turkey · TR: Ulusal', /TRT 1/);
  assert.strictEqual(app.state.playing.group.source, 'partner');
  assert.match(d.getElementById('video').src, /partner-905\.m3u8/);
  await settle();
  assert.ok(!calls.some((c) => /\/timeshift\//.test(c.url)), 'no timeshift asked for a partner channel');
  key(w, UP); await settle();
  assert.ok(!item(d, 'ctl-rew') && !item(d, 'ctl-pause'));
  assert.match(item(d, 'ctl-noshift').textContent, /Pause and rewind are not available for Turkey channels/);
  key(w, 461); await settle();                        // the buttons away
  key(w, OK); await settle();
  assert.match(d.getElementById('toast').textContent, /Pause and rewind are not available for Turkey channels/);
  assert.ok(!app.state.playing.pausedAt, 'still live');
  // a Dutch channel keeps pause live TV
  closeAll();
  const b = bootTwo();
  await playKey(b.d, b.w, null, /ESPN/);
  await settle();
  assert.ok(b.calls.some((c) => /\/timeshift\/1/.test(c.url)));
  key(b.w, UP); await settle();
  assert.ok(item(b.d, 'ctl-pause'));
});

test('recordings from the partner: the badge, plays through /media-link', async () => {
  const up = { items: [Object.assign({ id: 78, title: 'TRT Haber', channel: 'TR: TRT 1', channel_id: 905, start: now() + 3600, end: now() + 7200, state: 'scheduled', source: 'partner', can_cancel: true })] };
  const { d, calls } = bootTwo({ routes: { '/library': () => ({ items: [PARTNER_REC()] }), '/upcoming': () => up } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  const card = item(d, 'r-77');
  assert.match(card.querySelector('.src-badge').textContent, /Turkey/);
  card.click();
  [...d.querySelectorAll('#overlay .btn')].find((x) => /^Play$/.test(x.textContent)).click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.includes('/media-link?path=' + encodeURIComponent('/recordings/77/file')) || c.url.includes('/media-link?path=/recordings/77/file')));
  assert.match(d.getElementById('video').src, /sig=/);
  key(d.defaultView, 461); await settle();
  item(d, 'menu-recordings').click(); await settle();
  item(d, 'tab-up').click(); await settle();
  const row = [...d.querySelectorAll('#app .prog')].find((r) => /TRT Haber/.test(r.textContent));
  assert.match(row.querySelector('.src-badge').textContent, /Turkey/);
});
