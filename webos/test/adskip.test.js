'use strict';
// Skipping ads in recordings (app/adskip.py): the TV offers "Skip ads" while a break the Pi found plays.
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key, fixture, button } = require('./helpers');

test.afterEach(closeAll);

test('the ad break at a moment: not in its last seconds', () => {
  const { w } = boot({ scripts: ['logic.js'] });
  const ads = [{ start_s: 100, end_s: 300, start_byte: 1880, end_byte: 9400 }];
  assert.strictEqual(w.Logic.adAt(ads, 99), null);
  assert.strictEqual(w.Logic.adAt(ads, 100), ads[0]);
  assert.strictEqual(w.Logic.adAt(ads, 298), null);
  assert.strictEqual(w.Logic.adAt(undefined, 150), null);
});

test('during an ad break "Skip ads" shows; OK starts the file at the end of the break', async () => {
  const lib = fixture('library');
  const rec = lib.items[0];
  const offset = rec.markers[0].at - rec.start;                        // the "Aftrap" jump point: 1000 s
  rec.ads = [{ start_s: offset + 100, end_s: offset + 340, start_byte: 188 * 1000, end_byte: 188 * 5000 }];
  const { w, d, calls, app } = boot({ routes: { '/library': () => lib } });
  await settle(); await settle();
  d.querySelector('[data-id="menu-recordings"]').click(); await settle();
  d.querySelector('[data-id^="r-"]').click();
  button(d, /Aftrap/).click(); await settle(); await settle();
  const video = d.getElementById('video');
  Object.defineProperty(video, 'currentTime', { value: 50, configurable: true, writable: true });
  await settle(1100);
  assert.ok(!d.getElementById('adskip'), 'not before the break');
  video.currentTime = 150;
  await settle(1100);
  assert.match(d.getElementById('adskip').textContent, /Skip ads/);
  const ov = d.getElementById('overlay'); ov.innerHTML = '';             // no OSD buttons in focus
  key(w, 13); await settle(); await settle();
  const last = calls.filter((c) => c.url.includes('/media-link')).pop();
  assert.ok(decodeURIComponent(last.url).includes('/recordings/1/file?skip=' + 188 * 5000), last.url);
  assert.strictEqual(app.state.playing.offset, offset + 340);
  assert.ok(!d.getElementById('adskip'));
  assert.match(d.getElementById('toast').textContent, /Ads skipped/);
});
