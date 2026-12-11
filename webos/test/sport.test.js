'use strict';
// 1.30: Sport: games of today per league, the day per league, the (live) table, a match page; scores hidden by default.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle } = require('./helpers');
const Logic = require('../app/js/logic.js');

test.afterEach(closeAll);
const now = () => Math.floor(Date.now() / 1000);
const team = (id, name, score) => ({ id, name, short: name.slice(0, 3).toUpperCase(), logo: '', color: '', score, form: 'WWDLW', winner: false });

function day() {
  const t = now();
  return { date: '2026-12-06', today: '2026-12-06', all: false,
    days: [{ date: '2026-12-05', count: 2 }, { date: '2026-12-06', count: 2 }, { date: '2026-12-07', count: 0 }],
    leagues: [{ id: 'eredivisie', name: 'Eredivisie', slug: 'ned.1', table: true, live: 1, logo: '',
      matches: [
        { id: '11', kickoff: t - 3600, state: 'in', status: "67'", clock: "67'", home: team('1', 'Ajax', 2), away: team('2', 'FC Utrecht', 0),
          channels: [{ channel_id: 3, name: 'NL: ESPN 1', start: t - 4000, end: t + 4000 }], program_id: 77, recording: null, goals: [], reds: [], league: 'eredivisie', slug: 'ned.1' },
        { id: '12', kickoff: t + 7200, state: 'pre', status: 'Scheduled', clock: '', home: team('3', 'PSV', null), away: team('4', 'Telstar', null),
          channels: [], program_id: null, recording: null, goals: [], reds: [], league: 'eredivisie', slug: 'ned.1' }] }] };
}
const TABLE = () => ({ league: 'eredivisie', name: 'Eredivisie', live: true, live_matches: 1, groups: [{ name: '', rows: [
  { team_id: '1', team: 'Ajax', rank: 1, move: 1, played: 16, won: 11, drawn: 3, lost: 2, gf: 40, ga: 15, gd: 25, points: 36, logo: '', zone: { color: '#81D6AC', label: 'Champions League' }, live: { score: '2-0', result: 'W', opponent: 'UTR', at: 'vs' } },
  { team_id: '5', team: 'PSV', rank: 2, move: -1, played: 15, won: 11, drawn: 2, lost: 2, gf: 50, ga: 17, gd: 33, points: 35, logo: '', zone: null, live: null }] }] });
const MATCH = () => Object.assign({}, day().leagues[0].matches[0], { league_name: 'Eredivisie', has_table: true,
  table_rows: { home: { rank: 1 }, away: { rank: 9 } }, prediction: { home: 61, draw: 22, away: 17, score: '2-0' },
  facts: ['Ajax won their last 3 matches'],
  details: { events: [{ minute: "39'", kind: 'goal', team: 'home', player: 'Tolu Arokodare', other: 'Youri Baas' }],
    stats: [{ key: 'possessionPct', label: 'Possession', home: 62, away: 38, pct: true }],
    lineups: [{ team: 'home', formation: '4-3-3', starters: Array.from({ length: 11 }, (_, i) => ({ name: 'Player ' + (i + 1), number: String(i + 1), place: i + 1 })), subs: [] }],
    form: { home: [{ result: 'W', at: 'vs', opponent: 'NEC', score: '3-0' }], away: [] }, h2h: { summary: 'UTR leads series 3-1-1', games: [] },
    odds: { home: 70, draw: 18, away: 12, source: 'DraftKings' }, commentary: [{ minute: "66'", text: 'Goal! Ajax 3, FC Utrecht 0.' }],
    venue: 'Johan Cruijff Arena', city: 'Amsterdam', attendance: 53426, referee: 'Danny Makkelie' } });

function bootSport(extra) {
  return boot(Object.assign({ routes: {
    '/today': () => ({ date: '2026-12-06', generated_at: now(), weather: null, matches: [], films: [], games: day().leagues }),
    '/sport/day': day, '/sport/table': TABLE, '/sport/match': MATCH,
  } }, extra || {}));
}
const text = (d) => d.getElementById('app').textContent;

test('Today: the games of today per league, the score hidden until Show scores', async () => {
  const { d } = bootSport();
  await settle(); await settle(); await settle();
  assert.match(text(d), /Games of today/); assert.match(text(d), /Eredivisie/);
  const card = d.querySelector('[data-id="g-11"]');
  assert.ok(card, 'a card per match');
  assert.match(card.textContent, /Ajax/); assert.match(card.textContent, /\? – \?/); assert.ok(!/2 – 0/.test(card.textContent));
  assert.match(card.textContent, /NL: ESPN 1/);
  assert.match(d.querySelector('[data-id="g-12"]').textContent, /Not in your channels/);
  d.querySelector('[data-id="tg-scores"]').click(); await settle();
  assert.match(d.querySelector('[data-id="g-11"]').textContent, /2 – 0/);
  assert.ok(d.querySelector('[data-id="gt-eredivisie"]'), 'the table at the end of the row');
});

test('Sport: days, leagues, the match page (spoilers hidden), the live table', async () => {
  const { d, app, calls } = bootSport();
  await settle(); await settle();
  d.querySelector('[data-id="menu-sport"]').click(); await settle(); await settle();
  assert.strictEqual(app.state.view, 'sport');
  assert.ok(d.querySelector('[data-id="sp-day-2026-12-05"]') && /Yesterday/.test(d.querySelector('[data-id="sp-day-2026-12-05"]').textContent));
  assert.ok(d.querySelector('[data-id="sp-11"]') && /67'/.test(d.querySelector('[data-id="sp-11"]').textContent));
  d.querySelector('[data-id="sp-11"]').click(); await settle(); await settle();
  assert.ok(calls.some((c) => /\/sport\/match\/11\?lang=en/.test(c.url)));
  let t = text(d);
  assert.match(t, /Where to watch/); assert.match(t, /Berrie thinks: 2-0/); assert.match(t, /The bookmakers \(DraftKings\)/);
  assert.match(t, /Ajax won their last 3 matches/); assert.match(t, /Lineups/); assert.match(t, /4-3-3/);
  assert.match(t, /Hidden, so the score is not spoiled/);
  assert.ok(!/Tolu Arokodare/.test(t) && !/Goal! Ajax 3/.test(t) && !/53426/.test(t), 'no goals, commentary or crowd yet');
  d.querySelector('[data-id="sm-scores"]').click(); await settle();
  t = text(d);
  assert.match(t, /Tolu Arokodare/); assert.match(t, /Possession/); assert.match(t, /Goal! Ajax 3/); assert.match(t, /2 – 0/);
  d.querySelector('[data-id="sm-scores"]').click(); await settle();            // hidden again
  d.querySelector('[data-id="sm-table"]').click(); await settle(); await settle();
  t = text(d);
  assert.match(t, /this is the table before them/);
  const first = d.querySelector('[data-id="st-0-0"]').textContent;
  assert.match(first, /PSV/, 'before the live match PSV led');
  d.querySelector('[data-id="st-scores"]').click(); await settle();
  assert.match(d.querySelector('[data-id="st-0-0"]').textContent, /Ajax.*2-0.*▲1/);
});

test('logic: the table without the live matches, the lineup in lines', () => {
  const rows = TABLE().groups[0].rows;
  const before = Logic.tableAsShown(rows, false);
  assert.deepStrictEqual(before.map((r) => [r.team, r.rank, r.points, r.played, r.gf]), [['PSV', 1, 35, 15, 50], ['Ajax', 2, 33, 15, 38]]);
  assert.strictEqual(before[0].zone.label, 'Champions League', 'the zone stays with first place');
  assert.strictEqual(before[1].zone, null);
  assert.strictEqual(Logic.tableAsShown(rows, true), rows);
  const ps = Array.from({ length: 11 }, (_, i) => ({ name: 'P' + (i + 1), place: i + 1 }));
  assert.deepStrictEqual(Logic.formationRows('4-2-3-1', ps).map((l) => l.length), [1, 4, 2, 3, 1]);
  assert.deepStrictEqual(Logic.formationRows('', ps).map((l) => l.length), [1, 4, 4, 2]);
});
