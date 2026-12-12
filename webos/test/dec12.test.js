'use strict';
// 1.31 (12 Dec): goal alerts, my teams, no spoilers, Berrie's weekly pick, the phone as remote, the year in review
// (docs/API_DEC12.md and docs/API_DEC12_PICK_REVIEW.md).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle } = require('./helpers');
const Logic = require('../app/js/logic.js');

test.afterEach(closeAll);
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name, score) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score, form: '', winner: false });
const text = (d) => d.getElementById('app').textContent;
const TODAY = (extra) => Object.assign({ date: '2026-12-12', generated_at: now(), weather: null, matches: [], films: [] }, extra || {});

// --- A. goal alerts ---------------------------------------------------------------------------------------------
const goal = (id, extra) => Object.assign({ id, match_id: '11', at: now(), side: 'home', minute: "63'", player: 'Tolu Arokodare',
  home: { id: '1', name: 'Ajax', short: 'AJA', logo: '' }, away: { id: '5', name: 'PSV', short: 'PSV', logo: '' },
  home_score: 2, away_score: 1, league: 'Eredivisie', league_id: 'eredivisie', mine: true, spoiler: false }, extra || {});

function bootGoals(answers, store) {
  const asked = [];
  const r = boot({ store: Object.assign({ goalAlerts: 'teams' }, store || {}), routes: {
    '/today': () => TODAY(),
    '/sport/prefs': () => ({ goal_alerts: 'teams', can_record: true, teams: [] }),
    '/sport/goals': (b, p) => { asked.push(p); return answers.shift() || { now: 300, goal_alerts: 'teams', goals: [] }; },
  } });
  return Object.assign(r, { asked });
}
const banner = (d) => d.getElementById('goal-banner');

test('goal alerts: the first answer is only remembered; with hidden scores the banner names only the match', async () => {
  const { d, app, asked } = bootGoals([
    { now: 100, goal_alerts: 'teams', goals: [goal(1)] },
    { now: 200, goal_alerts: 'teams', goals: [goal(1), goal(2)] }]);
  await settle(); await settle();
  await app.pollGoals();
  assert.strictEqual(banner(d), null, 'old goals are not shown at start');
  await app.pollGoals();
  assert.deepStrictEqual(asked, ['/sport/goals', '/sport/goals?since=100'], 'the server\'s now is the next since');
  assert.strictEqual(banner(d).textContent, '⚽ Goal in Ajax – PSV');
  assert.ok(!/2–1|Arokodare|63/.test(banner(d).textContent), 'no score, scorer or minute');
});

test('goal alerts: with scores shown the score, minute, scorer and crests; a spoiler stays hidden; one banner at a time', async () => {
  const { d, app } = bootGoals([
    { now: 100, goal_alerts: 'teams', goals: [] },
    { now: 200, goal_alerts: 'teams', goals: [goal(5), goal(6, { spoiler: true, home: { id: '3', name: 'Feyenoord', short: 'FEY', logo: '' } })] }],
  { showScores: true });
  await settle(); await settle();
  await app.pollGoals(); await app.pollGoals();
  const b = banner(d);
  assert.strictEqual(b.textContent, "⚽ 2–1 · 63' Tolu Arokodare · AJAAjax – PSVPSV");
  assert.strictEqual(b.querySelectorAll('.sp-crest').length, 2, 'both crests');
  assert.strictEqual(b.querySelector('.gb-scorer').textContent, 'Ajax', 'the side that scored stands out');
  assert.strictEqual(d.querySelectorAll('.goal-banner').length, 1, 'never two banners');
  assert.strictEqual(app.goalQueue.queue.length, 1, 'the next one waits');
  // the next one (a recorded match not watched yet): only which match, also with scores shown
  app.goalQueue.showing.remove(); app.goalQueue.showing = null;
  await app.pollGoals();       // nothing new: the queued one is shown now
  assert.strictEqual(banner(d).textContent, '⚽ Goal in Feyenoord – PSV');
});

test('goal alerts: off asks nothing; the Sport page changes the setting with PUT /sport/prefs', async () => {
  const puts = [];
  const { d, app, calls } = boot({ store: { goalAlerts: 'off' }, routes: {
    '/today': () => TODAY(),
    '/sport/prefs': (b) => { if (b) puts.push(b); return { goal_alerts: b && b.goal_alerts || 'off', can_record: true, teams: [] }; },
    '/sport/day': () => ({ date: '2026-12-12', today: '2026-12-12', all: false, days: [{ date: '2026-12-12', count: 0 }], leagues: [] }),
  } });
  await settle(); await settle();
  await app.pollGoals();
  assert.ok(!calls.some((c) => /sport\/goals/.test(c.url)));
  d.querySelector('[data-id="menu-sport"]').click(); await settle(); await settle();
  assert.match(text(d), /Goal alerts/);
  d.querySelector('[data-id="ga-all"]').click(); await settle();
  assert.deepStrictEqual(puts, [{ goal_alerts: 'all' }]);
  assert.strictEqual(app.state.goalAlerts, 'all');
  assert.ok(d.querySelector('[data-id="ga-all"]').classList.contains('on'));
});

// --- B. my teams ------------------------------------------------------------------------------------------------
test('my teams: moving a team changes the order (= the recording priority)', () => {
  const l = ['a', 'b', 'c'];
  assert.deepStrictEqual(Logic.moveItem(l, 2, -1), ['a', 'c', 'b']);
  assert.deepStrictEqual(Logic.moveItem(l, 0, 1), ['b', 'a', 'c']);
  assert.deepStrictEqual(Logic.moveItem(l, 0, -1), ['a', 'b', 'c'], 'the first cannot go up');
  assert.deepStrictEqual(Logic.moveItem(l, 2, 1), ['a', 'b', 'c'], 'the last cannot go down');
  assert.deepStrictEqual(l, ['a', 'b', 'c'], 'a copy');
  assert.deepStrictEqual(Logic.mineFirst([{ id: 1 }, { id: 2, mine: true }, { id: 3 }]).map((m) => m.id), [2, 1, 3]);
});

const PSV = { team_id: '148', name: 'PSV Eindhoven', short: 'PSV', logo: '', league: 'eredivisie', league_name: 'Eredivisie', record: true, rule_id: 41 };
const GS = { team_id: '432', name: 'Galatasaray', short: 'GS', logo: '', league: 'super lig', league_name: 'Süper Lig', record: false, rule_id: null };
function bootTeams() {
  const puts = [];
  let teams = [PSV, GS];
  const r = boot({ routes: {
    '/today': () => TODAY(),
    '/sport/prefs': (b) => { if (b) { puts.push(b); teams = b.teams; } return { goal_alerts: 'off', can_record: true, teams }; },
    '/sport/day': () => ({ date: '2026-12-12', today: '2026-12-12', all: false, days: [{ date: '2026-12-12', count: 2 }],
      leagues: [{ id: 'eredivisie', name: 'Eredivisie', table: false, live: 0, logo: '', matches: [
        { id: '21', kickoff: now() + 3600, state: 'pre', status: '', clock: '', home: team('1', 'Ajax', null), away: team('2', 'Telstar', null), channels: [], mine: false },
        { id: '22', kickoff: now() + 7200, state: 'pre', status: '', clock: '', home: team('148', 'PSV Eindhoven', null), away: team('4', 'NEC', null), channels: [], mine: true }] }] }),
    '/sport/teams/search': () => ({ items: [{ team_id: '139', name: 'Ajax Amsterdam', short: 'AJA', logo: '', league: 'eredivisie', league_name: 'Eredivisie', followed: false },
      { team_id: '148', name: 'PSV Eindhoven', short: 'PSV', logo: '', league: 'eredivisie', league_name: 'Eredivisie', followed: true }] }),
  } });
  return Object.assign(r, { puts });
}

test('my teams: their matches first with a star; the editor moves, records, removes and adds', async () => {
  const { d, puts, calls } = bootTeams();
  await settle(); await settle();
  d.querySelector('[data-id="menu-sport"]').click(); await settle(); await settle();
  const rows = [...d.querySelectorAll('.sp-row')].map((r) => r.getAttribute('data-id'));
  assert.deepStrictEqual(rows, ['sp-22', 'sp-21'], 'the followed team first in its league');
  assert.match(d.querySelector('[data-id="sp-22"]').textContent, /⭐/);
  assert.match(text(d), /PSV Eindhoven ⏺/);
  d.querySelector('[data-id="sp-teams"]').click(); await settle(); await settle();
  assert.match(text(d), /Higher in the list wins when two matches clash/);
  assert.ok(calls.some((c) => /\/sport\/teams\/search\?q=$/.test(c.url)), 'all teams of my competitions to browse');
  assert.ok(!d.querySelector('[data-id="tm-up-0"]') && !d.querySelector('[data-id="tm-down-1"]'), 'no moves past the ends');
  d.querySelector('[data-id="tm-down-0"]').click(); await settle();
  assert.deepStrictEqual(puts[0].teams.map((t) => t.team_id), ['432', '148']);
  assert.deepStrictEqual(puts[0].teams.map((t) => t.record), [false, true]);
  assert.match(d.querySelector('[data-id="tm-0"]').textContent, /Galatasaray/);
  d.querySelector('[data-id="tm-rec-0"]').click(); await settle();
  assert.deepStrictEqual(puts[1].teams.map((t) => t.record), [true, true], 'Galatasaray is recorded too');
  d.querySelector('[data-id="tm-add-139"]').click(); await settle();
  assert.deepStrictEqual(puts[2].teams.map((t) => t.team_id), ['432', '148', '139'], 'added at the end (lowest priority)');
  assert.deepStrictEqual(puts[2].teams[2], { team_id: '139', name: 'Ajax Amsterdam', short: 'AJA', league: 'eredivisie', record: false });
  d.querySelector('[data-id="tm-del-1"]').click(); await settle();
  assert.deepStrictEqual(puts[3].teams.map((t) => t.team_id), ['432', '139']);
});

// --- C. no spoilers ---------------------------------------------------------------------------------------------
function spoilerDay() {
  const t = now();
  return { date: '2026-12-12', today: '2026-12-12', all: false, days: [{ date: '2026-12-12', count: 2 }],
    leagues: [{ id: 'eredivisie', name: 'Eredivisie', table: true, live: 0, logo: '', matches: [
      { id: '31', kickoff: t - 9000, state: 'post', status: 'FT', clock: "90'", home: team('1', 'Ajax', 4), away: team('2', 'FC Utrecht', 0),
        channels: [], recording: { id: 512, state: 'recording', watchable: true }, mine: false, spoiler: true, league: 'eredivisie' },
      { id: '32', kickoff: t - 9000, state: 'post', status: 'FT', clock: "90'", home: team('3', 'Feyenoord', 1), away: team('4', 'NEC', 1),
        channels: [], recording: null, mine: false, spoiler: false, league: 'eredivisie' }] }] };
}
const SPOIL_TABLE = () => ({ league: 'eredivisie', name: 'Eredivisie', live: true, live_matches: 1, spoiler: true, spoiler_matches: ['31'], groups: [{ name: '', rows: [
  { team_id: '1', team: 'Ajax', rank: 1, move: 1, played: 16, won: 11, drawn: 3, lost: 2, gf: 40, ga: 15, gd: 25, points: 36, logo: '', zone: null, live: { score: '4-0', result: 'W' } },
  { team_id: '5', team: 'PSV', rank: 2, move: -1, played: 15, won: 11, drawn: 2, lost: 2, gf: 50, ga: 17, gd: 33, points: 35, logo: '', zone: null, live: null }] }] });
const SPOIL_MATCH = () => Object.assign({}, spoilerDay().leagues[0].matches[0], { spoiler: false, was_spoiler: true, league_name: 'Eredivisie', has_table: true,
  details: { events: [{ minute: "39'", kind: 'goal', team: 'home', player: 'Tolu Arokodare' }], stats: [], commentary: [{ minute: "88'", text: 'Goal! Ajax 4, FC Utrecht 0.' }] } });

test('no spoilers: a recorded match stays hidden with the scores shown; the table as before it', async () => {
  const { d } = boot({ store: { showScores: true }, routes: {
    '/today': () => TODAY(), '/sport/day': spoilerDay, '/sport/table': SPOIL_TABLE, '/sport/match': SPOIL_MATCH } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-sport"]').click(); await settle(); await settle();
  const spoiled = d.querySelector('[data-id="sp-31"]').textContent;
  assert.match(spoiled, /\? – \?/); assert.ok(!/4 – 0/.test(spoiled)); assert.match(spoiled, /Recorded · no spoilers/);
  assert.match(d.querySelector('[data-id="sp-32"]').textContent, /1 – 1/, 'the other match shows its score');
  d.querySelector('[data-id="sp-t-eredivisie"]').click(); await settle(); await settle();
  assert.match(text(d), /You recorded a match in this table and have not watched it yet/);
  assert.match(d.querySelector('[data-id="st-0-0"]').textContent, /PSV/, 'the table before the match');
  assert.ok(!d.querySelector('[data-id="st-scores"]'), 'no live table to switch to');
});

test('no spoilers: the match page reveals on the server, stays hidden here until asked; Watch recording plays it', async () => {
  const { d, calls, app } = boot({ store: { showScores: true }, routes: {
    '/today': () => TODAY(), '/sport/day': spoilerDay, '/sport/match': SPOIL_MATCH } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-sport"]').click(); await settle(); await settle();
  d.querySelector('[data-id="sp-31"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => /\/sport\/match\/31\?lang=en$/.test(c.url)), 'opened for real: no reveal=0');
  let t = text(d);
  assert.match(t, /You recorded this match and have not watched it yet/);
  assert.ok(!/Tolu Arokodare|Goal! Ajax 4|4 – 0/.test(t), 'no timeline, commentary or score: ' + t);
  assert.match(d.querySelector('[data-id="sm-scores"]').textContent, /Show the score/);
  d.querySelector('[data-id="sm-scores"]').click(); await settle();
  t = text(d);
  assert.match(t, /4 – 0/); assert.match(t, /Tolu Arokodare/);
  d.querySelector('[data-id="sm-watch-rec"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.playing.mode, 'reclive');
  assert.ok(calls.some((c) => /media-link\?path=%2Frecordings%2F512%2Flive%3Ffrom%3Dstart/.test(c.url)), 'from the start');
});

// --- D. the weekly pick -----------------------------------------------------------------------------------------
const PICK = (title, vod) => ({ week: '2026-W50', film: { tmdb_id: 11216, title, year: '1988', overview: '', poster: '', backdrop: '', rating: 8.4,
  runtime: 155, genres: ['Drama'], trailer: 'C2-GX0Tltgw', vod_id: vod }, reason: 'Because you liked Heat.',
  reasons: { en: 'Because you liked Heat.', nl: 'Omdat je Heat leuk vond.', tr: 'Heat beğendiğin için.' }, kind: 'foreign' });

test('weekly pick: a wide card on Today; Play, Trailer and Not for me', async () => {
  const skips = [];
  const { d, w } = boot({ routes: {
    '/today': () => TODAY({ weekly_pick: PICK('Cinema Paradiso', 412345) }),
    '/weekly-pick/skip': (b, p) => { skips.push(p); return PICK('Il Postino', null); },
    '/vod': () => ({ known: true, convert: false, duration_s: 9300 }),
  } });
  const opened = []; w.open = (u) => { opened.push(u); };
  await settle(); await settle(); await settle();
  const card = d.querySelector('.wp-hero');
  assert.ok(card, 'the card');
  assert.match(card.textContent, /Berrie's pick of the week/); assert.match(card.textContent, /Cinema Paradiso/);
  assert.match(card.textContent, /1988/); assert.match(card.textContent, /★ 8.4/); assert.match(card.textContent, /Because you liked Heat/);
  d.querySelector('[data-id="wp-trailer"]').click();
  assert.deepStrictEqual(opened, ['https://www.youtube.com/watch?v=C2-GX0Tltgw']);
  d.querySelector('[data-id="wp-skip"]').click(); await settle(); await settle();
  assert.deepStrictEqual(skips, ['/weekly-pick/skip?lang=en']);
  assert.match(d.querySelector('.wp-hero').textContent, /Il Postino/);
  assert.ok(!d.querySelector('[data-id="wp-play"]'), 'no Play without vod_id');
});

test('weekly pick: Play plays the provider film like the others (with the converted-sound path)', async () => {
  const { d, calls, app } = boot({ routes: {
    '/today': () => TODAY({ weekly_pick: PICK('Cinema Paradiso', 412345) }),
    '/vod': () => ({ known: true, convert: true, duration_s: 9300 }),
  } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="wp-play"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.playing.mode, 'recording');
  assert.ok(calls.some((c) => /\/vod\/412345\/info/.test(c.url)));
  assert.ok(calls.some((c) => /media-link\?path=%2Fvod%2F412345%2Ffilm\.ts%3Faudio%3Dac3/.test(c.url)), 'the sound converted on the server');
});

// --- E. the phone as remote -------------------------------------------------------------------------------------
test('remote: the TV long-polls with its device id; keys go through the key handling, text into search or the text field', async () => {
  const answers = [{ keys: ['down', 'back', '5'], text: null, from: 'phone', more: true }, { keys: [], text: 'Ajax', from: 'phone', more: false }];
  const polls = [];
  const { d, w, app, calls } = boot({ routes: {
    '/today': () => TODAY(),
    '/remote/next': (b, p) => { polls.push(p); return answers.shift() || { keys: [], text: null, from: '', more: false }; },
  } });
  const pressed = [];
  w.document.addEventListener('keydown', (e) => pressed.push(e.keyCode));
  await settle(); await settle(); await settle(400);
  assert.match(polls[0], new RegExp('^/remote/next\\?device_id=' + app.deviceId + '&wait=25&name=LG%20TV&kind=webos$'));
  assert.deepStrictEqual(pressed.slice(0, 3), [40, 461, 53], 'the remote\'s own key codes');
  assert.strictEqual(app.state.view, 'search', 'text without a text field: a search');
  assert.strictEqual(app.state.searchQ, 'Ajax');
  assert.ok(calls.some((c) => /\/search\?q=Ajax/.test(c.url)));
  // now the search field has the focus: the text replaces what is in it
  const input = d.querySelector('[data-id="search-in"]');
  w.Nav.focus(input);
  answers.push({ keys: [], text: 'PSV', from: 'phone', more: false });
  await settle(2300);
  assert.strictEqual(app.state.searchQ, 'PSV');
  assert.ok(calls.some((c) => /\/search\?q=PSV/.test(c.url)));
  answers.push({ keys: ['home'], text: null, from: 'phone', more: false });
  await settle(2300);
  assert.strictEqual(app.state.view, 'today');
});

// --- F. the year in review --------------------------------------------------------------------------------------
test('year in review: the card on Today opens the review; sections the server leaves out are not shown', async () => {
  const asked = [];
  const { d } = boot({ routes: {
    '/today': () => TODAY({ review: { year: 2026, available: true } }),
    '/review': (b, p) => { asked.push(p); return { year: 2026, lang: 'en', hours_total: 312.5, by_month: [10.5, 8, 12, 20.1, 25, 30.2, 18, 22.4, 31, 40, 45.3, 50],
      busiest_day: { date: '2026-12-05', hours: 7.5 }, tv: { hours: 41, since: '2026-12-12', shared: true, top_channels: [{ id: 12, name: 'NPO 1 HD', logo: '', hours: 12.5 }] },
      films: null, series: null, recordings: { watched: 30, hours: 70, recorded: 64, top: [{ title: 'Studio Voetbal', count: 9 }] }, radio: null, sport: null,
      berrie: null, facts: ['Your channel: NPO 1 HD (12.5 hours).'] }; },
  } });
  await settle(); await settle(); await settle();
  const card = d.querySelector('[data-id="rv-entry"]');
  assert.match(card.textContent, /Your 2026 on Berrie/);
  card.click(); await settle(); await settle();
  assert.deepStrictEqual(asked, ['/review?year=2026&lang=en']);
  const list = d.querySelector('.rv-list');
  const titles = [...list.querySelectorAll('.rv-sec-t')].map((x) => x.textContent);
  assert.deepStrictEqual(titles, ['⏱ Your year', '📡 Live TV', '⏺ Recordings', '✨ Did you know?']);
  assert.match(list.textContent, /312.5/); assert.match(list.textContent, /NPO 1 HD/); assert.match(list.textContent, /Studio Voetbal/);
  assert.match(list.textContent, /the whole household/);
  assert.strictEqual(list.querySelectorAll('.rv-bar').length, 12);
});

test('year in review: nothing at all says so', async () => {
  const { d } = boot({ routes: {
    '/today': () => TODAY({ review: { year: 2026, available: true } }),
    '/review': () => ({ year: 2026, hours_total: 0, by_month: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], busiest_day: null, tv: null, films: null, series: null,
      recordings: null, radio: null, sport: null, berrie: null, facts: [] }),
  } });
  await settle(); await settle(); await settle();
  d.querySelector('[data-id="rv-entry"]').click(); await settle(); await settle();
  const list = d.querySelector('.rv-list');
  assert.match(list.textContent, /Not much to show yet/);
  assert.strictEqual(list.querySelectorAll('.rv-sec').length, 1);
});
