'use strict';
// The Games screen: the list of games from the server, and the game itself
// (the emulator runs on the TV; only the ROM comes from the server).
const test = require('node:test');
const assert = require('node:assert');
const { boot, closeAll, settle, key } = require('./helpers.js');

const GAMES = {
  items: [
    { id: 7, title: 'My Game', system: 'nes', system_name: 'NES', filename: 'game.nes', size: 40960, created_at: 1700000000 },
    { id: 8, title: 'Old Platformer', system: 'snes', system_name: 'SNES', filename: 'old.sfc', size: 524288, created_at: 1700000001 },
  ],
};

function routes(extra = {}) {
  return Object.assign({
    '/games': () => GAMES,
    '/games/7/rom': () => ({ __raw: new Uint8Array([0x4e, 0x45, 0x53, 0x1a, 2, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]) }),
  }, extra);
}

test.after(() => closeAll());

test('the menu has a Games item and it opens the list of games', async () => {
  const { w, d, calls, errors } = boot({ routes: routes() });
  await settle();
  const menu = d.querySelector('[data-id="menu-games"]');
  assert.ok(menu, 'no Games item in the menu');
  menu.click();
  await settle();
  assert.ok(calls.some((c) => c.url.endsWith('/games')), 'the list of games was not asked for');
  const page = d.querySelector('.page');
  assert.ok(page.textContent.includes('My Game'), 'the game is not on the page');
  assert.ok(page.textContent.includes('Old Platformer'), 'the second game is not on the page');
  assert.ok(page.textContent.includes('NES'), 'the system is not shown');
  assert.deepStrictEqual(errors, []);
  w.close();
});

test('an empty library says so', async () => {
  const { w, d } = boot({ routes: routes({ '/games': () => ({ items: [] }) }) });
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  assert.ok(d.querySelector('.page').textContent.includes('No games yet'));
  w.close();
});

test('a game that this TV cannot run says so instead of starting', async () => {
  const { w, d } = boot({ routes: routes() });
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-8"]').click();          // the SNES one: no core yet
  await settle();
  const toast = d.getElementById('toast').textContent;
  assert.ok(toast.includes('does not run on this TV'), 'no message about the system: ' + toast);
  assert.ok(!d.body.classList.contains('game'), 'the game screen opened anyway');
  w.close();
});

test('a NES game is fetched and started, and Back closes it', async () => {
  const { w, d, calls, errors } = boot({ routes: routes() });
  // jsdom has no canvas: the emulator needs one
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  // the NES core itself: a stand-in (jsdom has no canvas and no real ROM)
  w.eval(`window.jsnes = { Nes: function (opts) {
    var self = this;
    this.controllers = [null, { state: [], buttonDown: function () {}, buttonUp: function () {} }];
    this.loadROM = function (bytes) { self.rom = bytes; };
    this.frame = function () { if (opts && opts.onFrame) opts.onFrame(new Uint32Array(256 * 240)); };
    this.stop = function () {};
  } };`);

  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(200);
  assert.ok(calls.some((c) => c.url.endsWith('/games/7/rom')), 'the ROM was not fetched');
  assert.ok(d.body.classList.contains('game'), 'the game screen did not open');
  assert.ok(d.getElementById('game-info').textContent.includes('My Game'), 'no title on the game screen');
  key(w, 461);                                   // Back
  await settle();
  assert.ok(!d.body.classList.contains('game'), 'the game screen did not close');
  assert.deepStrictEqual(errors, []);
  w.close();
});
