'use strict';
// node --test webos/test/: the screen-less logic of the webOS app
const test = require('node:test');
const assert = require('node:assert');
const L = require('../app/js/logic.js');

const ch = (id, number, name, quality, rank, extra) => Object.assign({ id, number, name, quality, quality_rank: rank, group: 'Netherland - Sport', base_name: 'nl: espn 1' }, extra || {});

test('qualities of one channel are one entry, the best first', () => {
  const g = L.groupChannels([ch(2, 2, 'NL: ESPN 1 HD', 'HD', 1), ch(1, 1, 'NL: ESPN 1 FHD', 'FHD', 0), ch(3, 3, 'NL: ESPN 1 4K', '4K', 3, { favorite: true })]);
  assert.strictEqual(g.length, 1);
  assert.strictEqual(g[0].name, 'NL: ESPN 1');
  assert.deepStrictEqual(g[0].ids, [1, 2, 3]);
  assert.strictEqual(g[0].favorite, true);
  assert.strictEqual(L.pick(g[0], 'HD').id, 2);
  assert.strictEqual(L.pick(g[0], 'auto').id, 1);
  assert.strictEqual(L.pick(g[0], 'SD').id, 1);            // no SD: the best one
  assert.strictEqual(L.pick(g[0], '4K').id, 3);            // the 4K TV setting
});

test('search by number, name or group', () => {
  const g = L.groupChannels([ch(1, 1, 'NL: ESPN 1 FHD', 'FHD', 0), ch(9, 7, 'TR: Bein Sports 1', '', 2, { group: 'Turkiye', base_name: 'tr: bein sports 1' })]);
  assert.deepStrictEqual(L.search(g, '7').map((x) => x.number), [7]);
  assert.deepStrictEqual(L.search(g, 'bein').map((x) => x.number), [7]);
  assert.deepStrictEqual(L.search(g, 'turk').map((x) => x.number), [7]);
  assert.strictEqual(L.search(g, '').length, 2);
});

test('jump points and the order of the sources', () => {
  assert.strictEqual(L.homeSkipUrl('http://192.168.1.35:8090/T/files/thuis/a.ts', 376), 'http://192.168.1.35:8090/T/skip/376/thuis/a.ts');
  assert.strictEqual(L.homeSkipUrl('http://h/T/files/a.ts', 0), 'http://h/T/files/a.ts');
  assert.strictEqual(L.filePath(5, 0), '/recordings/5/file');
  assert.strictEqual(L.filePath(5, 188), '/recordings/5/file?skip=188');
  const r = { sources: [{ where: 'server', url: 'https://tv/x' }, { where: 'home', url: 'http://192.168.1.35:8090/T/files/a.ts' }] };
  assert.deepStrictEqual(L.orderedSources(r, {}).map((s) => s.where), ['server']);
  assert.deepStrictEqual(L.orderedSources(r, { 'http://192.168.1.35:8090': true }).map((s) => s.where), ['home', 'server']);
});

test('duplicates from the quality variants go, resume only part-way', () => {
  const items = [{ start: 100, end: 200, title: 'A' }, { start: 100, end: 200, title: 'A' }, { start: 50, end: 100, title: 'B' }];
  assert.deepStrictEqual(L.dedupe(items).map((p) => p.title), ['B', 'A']);
  assert.strictEqual(L.resumeAt({ progress: { position_s: 600, watched: 0 } }), 600);
  assert.strictEqual(L.resumeAt({ progress: { position_s: 10, watched: 0 } }), null);
  assert.strictEqual(L.resumeAt({ progress: { position_s: 600, watched: 1 } }), null);
});

test('planned marks in the guide', () => {
  const p = { start: 1000, end: 4000, title: 'PSV - AZ' };
  assert.ok(L.plannedFor([{ start: 900, end: 4600, channel_id: 2, title: 'x' }], [1, 2], p));
  assert.strictEqual(L.plannedFor([{ start: 900, end: 4600, channel_id: 5, title: 'x' }], [1, 2], p), null);
  assert.strictEqual(L.plannedFor([{ start: 5000, end: 6000, channel_id: 2, title: 'x' }], [1, 2], p), null);
});

test('favourites: the 5 most watched lately first, then NL and TR in the order of their remotes', () => {
  const g = (name, group, number) => ({ key: name.toLowerCase(), name, group, number });
  const favs = [g('NL: RTL 4', 'Netherland - General', 40), g('NL: NPO 1', 'Netherland - General', 41), g('NL: ESPN 1', 'Netherland - Sport', 10),
    g('TR: Show TV', 'Türkiye - Ulusal', 90), g('TR: TRT 1', 'Türkiye - Ulusal', 95), g('TR: ATV', 'Türkiye - Ulusal', 91),
    g('NL: Unknown TV', 'Netherland - General', 5), g('DE: ZDF', 'Germany', 200)];
  const now = 1e9, day = 86400;
  let watch = {};
  watch = L.addWatch(watch, 'tr: atv', 3600, now - 30 * day);   // much, but a month ago: halved twice
  watch = L.addWatch(watch, 'nl: espn 1', 1200, now);
  watch = L.addWatch(watch, 'tr: show tv', 200, now);            // under 5 minutes: not in the top
  const parts = L.orderFavourites(favs, watch, now);
  const names = (t) => parts.find((p) => p.title === t).items.map((x) => x.name);
  assert.deepStrictEqual(parts.map((p) => p.title), ['Most watched', 'Nederland', 'Türkiye', 'Other']);
  assert.deepStrictEqual(names('Most watched'), ['NL: ESPN 1', 'TR: ATV']);      // 1200 s now > 3600 s a month ago (~837)
  assert.deepStrictEqual(names('Nederland'), ['NL: NPO 1', 'NL: RTL 4', 'NL: Unknown TV']);
  assert.deepStrictEqual(names('Türkiye'), ['TR: TRT 1', 'TR: Show TV']);
  assert.deepStrictEqual(names('Other'), ['DE: ZDF']);
  assert.strictEqual(L.orderKey('NL: NPO 1 HD'), 'npo1');
});

test('the quality setting also finds "HD 50" when HD is chosen; auto is the best (FHD first)', () => {
  const g = { variants: [{ id: 1, quality: 'FHD 50' }, { id: 2, quality: 'HD 50' }, { id: 3, quality: '4K' }] };
  assert.strictEqual(L.pick(g, 'HD').id, 2);
  assert.strictEqual(L.pick(g, '4K').id, 3);
  assert.strictEqual(L.pick(g, 'SD').id, 1);          // not there: the best one
  assert.strictEqual(L.pick(g, 'auto').id, 1);
});

test('shiftVtt: subtitles for a film restarted at a position (its clock starts there)', () => {
  const L = require('../app/js/logic.js');
  const v = 'WEBVTT\n\n00:00:01.000 --> 00:00:03.500\nHallo\n\n00:10:05.000 --> 00:10:07.250 line:-3\nLater\n\n01:00:00.000 --> 01:00:02.000\nEnd';
  assert.strictEqual(L.shiftVtt(v, 600), 'WEBVTT\n\n00:00:05.000 --> 00:00:07.250 line:-3\nLater\n\n00:50:00.000 --> 00:50:02.000\nEnd');
  assert.strictEqual(L.shiftVtt(v, 0), v);
});

test('songAt / lyricLine: the song and the line at a stream time', () => {
  const songs = [{ at_s: 0, title: 'A - x', exact: false }, { at_s: 30, title: '', exact: true }, { at_s: 60, title: 'B - y', exact: true }];
  assert.strictEqual(L.songAt(songs, 10).title, 'A - x');
  assert.strictEqual(L.songAt(songs, 40), null, 'news: no song');
  assert.strictEqual(L.songAt(songs, 61).title, 'B - y');
  assert.strictEqual(L.songAt([], 5), null);
  const lines = [[0.5, 'a'], [4, 'b'], [8, 'c']];
  assert.strictEqual(L.lyricLine(lines, 0.2), -1);
  assert.strictEqual(L.lyricLine(lines, 4), 1);
  assert.strictEqual(L.lyricLine(lines, 99), 2);
});

test('usualNow: the channels watched at this hour of the day (neighbour hours half), fading over weeks', () => {
  const at = (d, h) => new Date(2026, 11, d, h, 30).getTime() / 1000;
  let hrs = {};
  for (let d = 1; d <= 5; d++) { hrs = L.addHourWatch(hrs, 'npo1', 900, at(d, 20)); hrs = L.addHourWatch(hrs, 'espn', 600, at(d, 21)); }
  hrs = L.addHourWatch(hrs, 'rtl4', 300, at(5, 20));                         // only 5 min: not a habit
  assert.deepStrictEqual(L.usualNow(hrs, at(6, 20)), ['npo1', 'espn']);
  assert.deepStrictEqual(L.usualNow(hrs, at(6, 21)), ['espn', 'npo1']);
  assert.deepStrictEqual(L.usualNow(hrs, at(6, 9)), []);
  assert.deepStrictEqual(L.usualNow(hrs, at(6, 20) + 120 * 86400), [], 'months later: forgotten');
});
