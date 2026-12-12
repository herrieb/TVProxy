'use strict';
// 1.32: the match info panel next to a live match, and the split screen (docs/API_SPLIT.md).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers');
const Logic = require('../app/js/logic.js');

test.afterEach(closeAll);
const BLUE = 406, YELLOW = 405, BACK = 461, LEFT = 37, RIGHT = 39, OK = 13, UP = 38;
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name, score, color) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: color || '', score, form: '', winner: false });

function day(opts = {}) {
  const t = now();
  return { date: '2026-12-12', today: '2026-12-12', all: true, days: [],
    leagues: [{ id: 'eredivisie', name: 'Eredivisie', table: true, live: 2, matches: [
      { id: '11', kickoff: t - 3600, state: 'in', clock: "67'", status: "67'", home: team('1', 'Ajax', 2, 'c8102e'), away: team('2', 'FC Utrecht', 0),
        channels: [{ channel_id: 1, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000 }], goals: [{ team: 'home', minute: "39'", player: 'Tolu Arokodare' }],
        league: 'eredivisie', spoiler: !!opts.spoiler, mine: false, recording: null },
      { id: '21', kickoff: t - 1800, state: 'in', clock: "30'", status: "30'", home: team('5', 'PSV', 1), away: team('6', 'NAC Breda', 1),
        channels: [{ channel_id: 3, name: 'NL: NPO 1', start: t - 2000, end: t + 6000 }], goals: [], league: 'eredivisie', spoiler: false, mine: false, recording: null },
      { id: '31', kickoff: t + 7200, state: 'pre', clock: '', status: '', home: team('7', 'Twente', null), away: team('8', 'AZ', null),
        channels: [], goals: [], league: 'eredivisie', spoiler: false, recording: null }] }] };
}
const TABLE = () => ({ league: 'eredivisie', name: 'Eredivisie', live: true, live_matches: 2, spoiler: false, spoiler_matches: [], groups: [{ name: '', rows: [
  { team_id: '1', team: 'Ajax', rank: 1, move: 1, played: 16, won: 11, drawn: 3, lost: 2, gf: 40, ga: 15, gd: 25, points: 36, live: { score: '2-0', result: 'W' } },
  { team_id: '5', team: 'PSV', rank: 2, move: -1, played: 15, won: 11, drawn: 2, lost: 2, gf: 50, ga: 17, gd: 33, points: 35, live: null },
  { team_id: '2', team: 'FC Utrecht', rank: 9, move: 0, played: 16, won: 6, drawn: 3, lost: 7, gf: 20, ga: 25, gd: -5, points: 21, live: { score: '0-2', result: 'L' } }] }] });
function match(id, opts = {}) {
  const m = day(opts).leagues[0].matches.find((x) => x.id === id);
  return Object.assign({}, m, { league_name: 'Eredivisie', has_table: true, details: {
    events: [{ minute: "39'", kind: 'goal', team: 'home', player: 'Tolu Arokodare' }],
    stats: [{ label: 'Possession', home: 62, away: 38, pct: true }],
    lineups: [{ team: 'home', formation: '4-3-3', starters: [{ name: 'Remko Pasveer', number: '22', place: 1 }] }] } });
}
function bootSplit(o = {}) {
  const st = o.status || { total: 2, in_use: 1, free: 1, uses: [{ kind: 'live', channel_id: 1, channel: 'ESPN 1 FHD', title: null, who: null, mine: true, viewers: 1 }] };
  return boot({ store: o.store || {}, routes: Object.assign({
    '/sport/day': () => day(o), '/sport/table': TABLE,
    '/sport/match': (b, p) => match(p.split('/')[3].split('?')[0], o.spoilerAfter && !/reveal=0/.test(p) ? {} : o),
    '/streams/status': () => st,
  }, o.routes || {}) });
}
async function playEspn(w, d) {
  await settle(); await settle();
  d.querySelector('[data-id="menu-live"]').click(); await settle();
  d.querySelector('[data-id^="ch-"][data-id*="espn"]').click(); await settle(); await settle();
}
const panel = (d) => d.getElementById('mpanel');

test('logic: the match of the channel playing now', () => {
  const L = day().leagues, t = now();
  assert.strictEqual(Logic.matchForChannel(L, [1, 2], t).id, '11');
  assert.strictEqual(Logic.matchForChannel(L, [3], t).id, '21');
  assert.strictEqual(Logic.matchForChannel(L, [99], t), null, 'another channel');
  assert.strictEqual(Logic.matchForChannel(L, [1], t + 5000), null, 'the programme is over');
  assert.deepStrictEqual(Logic.liveOthers(L, '11').map((m) => m.id), ['21']);
});

test('logic: layouts, sound, backdrop fallback, the streams check', () => {
  const side = Logic.splitRects('side', 0, 1920, 1080);
  assert.deepStrictEqual(side, [{ left: 0, top: 270, width: 960, height: 540 }, { left: 960, top: 270, width: 960, height: 540 }]);
  const pip = Logic.splitRects('pip-tl', 0, 1920, 1080);
  assert.deepStrictEqual(pip[0], { left: 0, top: 0, width: 1920, height: 1080 });
  assert.ok(pip[1].left === 32 && pip[1].top === 32 && pip[1].width < 600);
  assert.ok(Logic.isSmall('pip-tl', 0, 1) && !Logic.isSmall('pip-tl', 0, 0) && !Logic.isSmall('side', 0, 1));
  const swapped = Logic.splitRects('big', 1, 1920, 1080);
  assert.ok(swapped[1].width > swapped[0].width, 'big = video 1 after a swap');
  assert.strictEqual(Logic.splitRects('stack', 0, 1920, 1080)[1].top, 540);
  assert.strictEqual(Logic.nextLayout('stack'), 'side');
  assert.deepStrictEqual(Logic.splitAudio('1', 1), [{ muted: false, volume: 1 }, { muted: true, volume: 1 }]);
  assert.deepStrictEqual(Logic.splitAudio('2', 0), [{ muted: true, volume: 1 }, { muted: false, volume: 1 }]);
  assert.deepStrictEqual(Logic.splitAudio('both', 1), [{ muted: false, volume: 0.4 }, { muted: false, volume: 1 }]);
  assert.strictEqual(Logic.backdropKind('clubs', false), 'theme');
  assert.strictEqual(Logic.backdropKind('score', false), 'theme');
  assert.strictEqual(Logic.backdropKind('info', true), 'info');
  assert.strictEqual(Logic.backdropKind('blur', false), 'blur');
  assert.strictEqual(Logic.backdropKind('nonsense', true), 'theme');
  assert.strictEqual(Logic.splitCheck({ total: 1, free: 0, uses: [] }, [3]), 'single');
  assert.strictEqual(Logic.splitCheck({ total: 2, free: 0, uses: [{ channel_id: 3 }] }, [3]), 'shared');
  assert.strictEqual(Logic.splitCheck({ total: 2, free: 1, uses: [] }, [3]), 'free');
  assert.strictEqual(Logic.splitCheck({ total: 2, free: 0, uses: [{ channel_id: 1 }] }, [3]), 'busy');
});

test('panel: blue opens it next to the playing match, scores hidden first, tabs, Back closes, the video keeps playing', async () => {
  const { w, d, app, calls } = bootSplit();
  await playEspn(w, d);
  assert.strictEqual(app.state.playing.matchId, '11', 'the match of ESPN 1 now');
  key(w, BLUE); await settle(); await settle();
  assert.ok(panel(d), 'the panel');
  assert.ok(calls.some((c) => /\/sport\/match\/11\?reveal=0/.test(c.url)), 'no reveal');
  assert.strictEqual(d.getElementById('video').style.width, '1344px', 'the picture left of the panel');
  let t = panel(d).textContent;
  assert.match(t, /\? – \?/); assert.ok(!/Arokodare/.test(t)); assert.ok(d.querySelector('[data-id="mp-show"]'));
  d.querySelector('[data-id="mp-show"]').click(); await settle();
  t = panel(d).textContent;
  assert.match(t, /2 – 0/); assert.match(t, /Arokodare/);
  w.Nav.focus(d.querySelector('[data-id="mp-tab-live"]')); key(w, RIGHT); await settle();
  assert.match(panel(d).textContent, /Possession/);
  key(w, RIGHT); await settle();
  const rows = [...panel(d).querySelectorAll('.mp-row')];
  assert.deepStrictEqual(rows.filter((r) => r.classList.contains('mine')).map((r) => r.textContent.replace(/[^A-Za-z ]/g, '').trim()), ['Ajax', 'FC Utrecht']);
  assert.match(rows[0].textContent, /Ajax.*2-0/, 'live table after Show scores');
  key(w, RIGHT); await settle();
  assert.match(panel(d).textContent, /PSV  1 – 1  NAC/);
  key(w, RIGHT); await settle();
  assert.match(panel(d).textContent, /Remko Pasveer/);
  key(w, BACK); await settle();
  assert.ok(!panel(d)); assert.ok(app.state.playing, 'still playing');
  assert.strictEqual(d.getElementById('video').style.width, '');
});

test('panel: hidden scores keep the table as before and the other scores hidden; other match OK switches channel', async () => {
  const { w, d, app } = bootSplit();
  await playEspn(w, d);
  key(w, BLUE); await settle(); await settle();
  d.querySelector('[data-id="mp-tab-table"]').click(); await settle();
  assert.match(panel(d).querySelector('[data-id="mp-tr-0-0"]').textContent, /PSV/, 'the table before the live matches');
  assert.ok(!/2-0/.test(panel(d).textContent));
  d.querySelector('[data-id="mp-tab-other"]').click(); await settle();
  assert.match(panel(d).textContent, /PSV  \? – \?  NAC/);
  d.querySelector('[data-id="mp-o-21"]').click(); await settle(); await settle();
  assert.match(app.state.playing.title, /NPO 1/);
  assert.strictEqual(app.state.playing.matchId, '21');
  assert.ok(panel(d), 'the panel stays, now for PSV');
  assert.match(panel(d).textContent, /PSV/);
});

test('panel: a spoiler match needs Show scores even with scores shown; that reveals it on the server', async () => {
  const { w, d, calls } = bootSplit({ spoiler: true, spoilerAfter: true, store: { showScores: true } });
  await playEspn(w, d);
  key(w, BLUE); await settle(); await settle();
  assert.match(panel(d).textContent, /You recorded this match/);
  assert.ok(!/Arokodare/.test(panel(d).textContent));
  d.querySelector('[data-id="mp-show"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => /\/sport\/match\/11\?lang=/.test(c.url)), 'opened = revealed');
  assert.match(panel(d).textContent, /Arokodare/);
});

test('split: status check, second video, sound follows the selection, layouts, swap, Back closes only the second', async () => {
  const { w, d, app, calls } = bootSplit();
  await playEspn(w, d);
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/streams/status')));
  const v1 = d.getElementById('video'), v2 = d.getElementById('video2');
  assert.ok(v2 && /npo-1/.test(v2.src), 'NPO 1 in the second video');
  assert.strictEqual(app.split.matchId, '21');
  v2.dispatchEvent(new w.Event('playing'));
  assert.strictEqual(v1.muted, false); assert.strictEqual(v2.muted, true);
  assert.strictEqual(v1.style.width, '960px'); assert.strictEqual(v2.style.left, '960px');
  key(w, RIGHT);
  assert.strictEqual(app.split.sel, 1); assert.strictEqual(v1.muted, true); assert.strictEqual(v2.muted, false);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitSound')), '2');
  assert.strictEqual(d.getElementById('split-frame').style.left, '960px', 'the border on the one with sound');
  key(w, LEFT); assert.strictEqual(app.split.sel, 0); assert.strictEqual(v1.muted, false);
  key(w, YELLOW);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitLayout')), 'pip-br');
  assert.strictEqual(v1.style.width, '1920px');
  key(w, RIGHT); assert.strictEqual(app.split.sel, 1);
  key(w, OK);
  assert.strictEqual(app.split.big, 1, 'OK on the small one: it is the big one now');
  assert.strictEqual(v2.style.width, '1920px');
  key(w, BACK); await settle();
  assert.ok(!d.getElementById('video2')); assert.ok(app.state.playing); assert.strictEqual(v1.muted, false);
  assert.strictEqual(v1.style.width, '');
});

test('split: sound Both = the selected one loud, the other at 40 %; the settings sheet remembers layout, backdrop, sound', async () => {
  const { w, d, app } = bootSplit({ store: { splitSound: 'both', splitBackdrop: 'clubs' } });
  await playEspn(w, d);
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  const v1 = d.getElementById('video'), v2 = d.getElementById('video2');
  assert.ok(!v1.muted && !v2.muted); assert.strictEqual(v1.volume, 1); assert.strictEqual(v2.volume, 0.4);
  assert.strictEqual(d.getElementById('split-bg').className, 'bd-clubs');
  assert.match(d.getElementById('split-bg').style.background, /200, 16, 46|#c8102e/i, 'Ajax red');
  key(w, RIGHT); assert.strictEqual(v1.volume, 0.4); assert.strictEqual(v2.volume, 1);
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitSound')), 'both', 'still both');
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-splitset"]').click(); await settle();
  d.querySelector('[data-id="ss-l-big"]').click(); await settle();
  d.querySelector('[data-id="ss-b-score"]').click(); await settle();
  d.querySelector('[data-id="ss-s-1"]').click(); await settle();
  assert.ok(d.querySelector('[data-id="ss-l-big"]').classList.contains('on'));
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitLayout')), 'big');
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitBackdrop')), 'score');
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.splitSound')), '1');
  assert.ok(v2.muted && !v1.muted);
  const bar = d.getElementById('split-bg').textContent;
  assert.match(bar, /AJA  \? – \?  FC /, 'scoreboard with hidden scores'); assert.match(bar, /PSV  \? – \?  NAC/);
  assert.ok(app.split.on);
});

test('split: per profile; the backdrop falls back to the theme without a match', async () => {
  const { w, d, app } = bootSplit({ store: { profile: { id: 4, name: 'Tugce', kind: 'adult' }, 'p4.splitBackdrop': 'info' } });
  await playEspn(w, d);
  key(w, BLUE); await settle(); await settle();
  d.querySelector('[data-id="mp-tab-other"]').click(); await settle();
  d.querySelector('[data-id="mp-2-21"]').click(); await settle(); await settle();
  assert.ok(!d.getElementById('mpanel'), 'the panel makes way');
  assert.strictEqual(d.getElementById('split-bg').className, 'bd-info');
  assert.strictEqual(w.localStorage.getItem('tvproxy.splitBackdrop'), null, 'kept for the profile only');
  app.state.playing.matchId = null; app.split.matchId = null;
  key(w, YELLOW);
  assert.strictEqual(d.getElementById('split-bg').className, 'bd-theme');
  assert.strictEqual(JSON.parse(w.localStorage.getItem('tvproxy.p4.splitLayout')), 'pip-br');
});

test('split: no free stream -> the reason and the panel instead; one provider stream -> no split', async () => {
  const busy = { total: 2, in_use: 2, free: 0, uses: [{ kind: 'recording', channel_id: 31, channel: 'ESPN 2', title: 'PSV – Ajax', who: 'Twan' }, { kind: 'live', channel_id: 1, channel: 'ESPN 1 FHD' }] };
  const { w, d } = bootSplit({ status: busy });
  await playEspn(w, d);
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle(); await settle();
  // 1.35: no stream free: the picker went to the recordings; the Live tab chosen by hand stays
  assert.ok(d.querySelector('[data-id="sp2-tab-rec"]').classList.contains('on'), 'on the Recordings tab');
  assert.match(d.querySelector('.sp2-rechead').textContent, /Choose a recording instead/);
  d.querySelector('[data-id="sp2-tab-live"]').click(); await settle(); await settle(); await settle();
  assert.match(d.querySelector('#overlay .av-head').textContent, /Free now: 0 · Choose a recording instead/);
  d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  assert.match(d.getElementById('overlay').textContent, /Both streams are in use: ESPN 2 \(recording 'PSV – Ajax' · Twan\), ESPN 1 FHD \(watching\)\./);
  assert.ok(d.querySelector('[data-id="sp2-recs"]'), 'Choose a recording instead');
  assert.ok(!d.getElementById('video2'));
  d.querySelector('[data-id="sp2-info"]').click(); await settle(); await settle();
  assert.ok(d.getElementById('mpanel'));
  assert.match(d.getElementById('mpanel').textContent, /PSV/, 'the info of the match asked for');
  closeAll();
  const b = bootSplit({ status: { total: 1, in_use: 1, free: 0, uses: [] } });
  await playEspn(b.w, b.d);
  key(b.w, UP); await settle();
  b.d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle(); await settle();
  b.d.querySelector('[data-id="sp2-tab-live"]').click(); await settle(); await settle();
  b.d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  assert.match(b.d.getElementById('overlay').textContent, /needs a second stream from the provider/);
});

test('split: the second video fails or does not start -> closed, told, remembered on this TV, reported, the panel', async () => {
  const { w, d, app, calls } = bootSplit({ store: { errorReports: 'yes' } });
  await playEspn(w, d);
  key(w, UP); await settle();
  d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  d.getElementById('video2').dispatchEvent(new w.Event('error')); await settle(); await settle();
  assert.ok(!d.getElementById('video2')); assert.ok(!app.split.on);
  assert.match(d.getElementById('toast').textContent, /cannot play two videos at the same time/);
  assert.ok(JSON.parse(w.localStorage.getItem('tvproxy.splitFail')).why.startsWith('error'));
  const rep = calls.find((c) => c.method === 'POST' && c.url.endsWith('/errors'));
  assert.ok(rep && /Second screen \(split\) failed/.test(rep.body.items[0].message));
  assert.ok(d.getElementById('mpanel'), 'the info panel instead');
  assert.ok(app.state.playing && !d.getElementById('video').muted, 'the first one plays on with sound');
  // next time the option says so, and asks
  key(w, BACK); await settle();
  key(w, UP); await settle();
  assert.match(d.querySelector('[data-id="ctl-split"]').textContent, /did not work on this TV/);
  d.querySelector('[data-id="ctl-split"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sp2-21"]').click(); await settle(); await settle();
  assert.match(d.getElementById('overlay').textContent, /could not play two videos at the same time last time/);
  d.querySelector('[data-id="sp2-retry"]').click(); await settle(); await settle();
  assert.ok(d.getElementById('video2'), 'tried again');
  app.splitCheckStart(); await settle();           // 10 s without a picture
  assert.ok(!d.getElementById('video2'));
  assert.match(d.getElementById('toast').textContent, /did not start in time/);
  // a timeout is not the TV's fault: it is not remembered as a TV that cannot play two videos
  assert.ok(!JSON.parse(w.localStorage.getItem('tvproxy.splitFail')), 'not remembered');
});

test('match page: Watch links the panel to the match; Watch next to … opens both', async () => {
  const { w, d, app } = bootSplit({ routes: { '/today': () => ({ date: '2026-12-12', generated_at: now(), weather: null, matches: [], films: [], games: day().leagues }) } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="g-11"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sm-watch2"]').click(); await settle(); await settle();
  d.querySelector('[data-id="wn-21"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.playing.matchId, '11');
  assert.ok(d.getElementById('video2') && /npo-1/.test(d.getElementById('video2').src));
  assert.ok(w);
});
