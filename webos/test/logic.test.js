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
