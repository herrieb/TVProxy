'use strict';
// The Games screen: the list of games from the server, and the game itself
// (the emulator runs on the TV; only the ROM comes from the server).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const { boot, closeAll, settle, key } = require('./helpers.js');

/** A tiny but real iNES ROM: the header, one PRG bank, CHR in RAM.
 *  The program is an endless jump (the reset vector points at it), so the
 *  emulator has something to do and the picture is the background. */
function nesRom(w) {
  // the ROM must come from the same world as the emulator (the window)
  const rom = w ? w.eval('new Uint8Array(16 + 16384)') : new Uint8Array(16 + 16384);
  rom.set([0x4e, 0x45, 0x53, 0x1a, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
  rom[16] = 0x4c; rom[17] = 0x00; rom[18] = 0x80;      // JMP $8000
  const vectors = 16 + 16384 - 6;                      // $FFFA, $FFFC, $FFFE
  for (let i = 0; i < 3; i++) { rom[vectors + i * 2] = 0x00; rom[vectors + i * 2 + 1] = 0x80; }
  return rom;
}

const GAMES = {
  items: [
    { id: 7, title: 'My Game', system: 'nes', system_name: 'NES', filename: 'game.nes', size: 40960, created_at: 1700000000 },
    { id: 8, title: 'Old Platformer', system: 'snes', system_name: 'SNES', filename: 'old.sfc', size: 524288, created_at: 1700000001 },
  ],
};

/** Boots the app with the games page.  The ROM is made inside the window: the
 *  emulator and the ROM have to come from the same world (jsdom and node do not
 *  share their typed arrays). */
function bootGames(extra = {}, store = {}) {
  const r = {};
  const app = boot({ routes: r, store: store });
  r['/games/7/rom'] = () => ({ __raw: nesRom(app.w) });   // the first match wins
  r['/games'] = () => GAMES;
  Object.assign(r, extra);                                 // a test can change them
  return app;
}

test.after(() => closeAll());
// every test closes its window: a game that keeps running would eat the CPU of the next test
test.afterEach(() => closeAll());

test('the menu has a Games item and it opens the list of games', async () => {
  const { w, d, calls, errors } = bootGames();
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
  const { w, d } = bootGames({ '/games': () => ({ items: [] }) });
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  assert.ok(d.querySelector('.page').textContent.includes('No games yet'));
  w.close();
});

test('a game that this TV cannot run says so instead of starting', async () => {
  const { w, d } = bootGames();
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
  const { w, d, calls, errors } = bootGames();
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
  // the real emulator (jsdom has no canvas: the picture is a stub)
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));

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

test('the picture the emulator draws is opaque and in the right colours', async () => {
  const { w, d } = bootGames();
  const drawn = [];
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      if (k === 'putImageData') return (img) => { drawn.push(new Uint32Array(img.data.buffer.slice(0))); };
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(300);
  assert.ok(drawn.length, 'nothing was drawn on the canvas');
  const last = drawn[drawn.length - 1];
  let opaque = 0;
  const colours = new Set();
  for (let i = 0; i < last.length; i++) {
    if ((last[i] >>> 24) === 0xFF) opaque++;
    colours.add(last[i]);
  }
  assert.ok(opaque > 1000, 'the picture is not opaque: ' + opaque);
  assert.ok(colours.size > 1, 'the picture is empty');
  w.close();
});

test('the keys of a game can be changed (Settings → Game controls) and are remembered', async () => {
  const { w, d } = bootGames();
  await settle();
  // open the settings and then the key page
  d.querySelector('[data-id="menu-settings"]').click();
  await settle();
  const row = [...d.querySelectorAll('#app .btn')].find((b) => /Game controls/.test(b.textContent));
  assert.ok(row, 'no Game controls button in the settings');
  row.click();
  await settle();
  assert.ok(d.querySelector('[data-id="gk-a"]'), 'no action for A');
  assert.ok(d.querySelector('[data-id="gk-start"]'), 'no action for Start');
  // the default: OK is A
  assert.ok(d.querySelector('[data-id="gk-a"]').textContent.includes('OK'), 'the default is not shown');
  // press a key for "start": the blue key of the remote
  d.querySelector('[data-id="gk-start"]').click();
  await settle();
  assert.ok(d.querySelector('[data-id="gk-start"]').textContent.includes('Press a key'), 'no capture');
  key(w, 406);                                   // blue
  await settle();
  assert.ok(d.querySelector('[data-id="gk-start"]').textContent.includes('Blue'), 'the key was not taken over');
  const saved = JSON.parse(w.localStorage.getItem('tvproxy.gameKeys'));
  assert.strictEqual(saved.remote['406'], 'start', 'the mapping was not remembered');
  w.close();
});

test('a key that is mapped is what the game gets', async () => {
  const { w } = bootGames({}, { gameKeys: { remote: { 13: 'b' } } });
  await settle();
  const map = w.Emulators.mapping();
  assert.strictEqual(map.remote['13'], 'b', 'the saved mapping is not used');
  assert.strictEqual(map.remote['38'], 'up', 'the other keys kept their meaning');
  w.close();
});

test('the keys of the game can be changed from inside the game', async () => {
  const { w, d } = bootGames();
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(300);
  assert.ok(d.body.classList.contains('game'), 'the game is not on');
  // the blue key opens the keys over the game
  key(w, 406);
  await settle();
  const box = d.getElementById('game-keys');
  assert.ok(box.style.display !== 'none', 'the keys are not shown over the game');
  assert.ok(box.textContent.includes('A'), 'no action in the list');
  // down to "start" (a, b, select, start are the 4th..8th? the order is up, down, left, right, a, b, select, start)
  for (let i = 0; i < 7; i++) key(w, 40);
  await settle();
  key(w, 13);                       // OK: choose the action
  await settle();
  assert.ok(box.textContent.includes('Press a key'), 'no capture');
  key(w, 415);                      // the play key becomes the action
  await settle();
  const saved = JSON.parse(w.localStorage.getItem('tvproxy.gameKeys'));
  assert.strictEqual(saved.remote['415'], 'start', 'the key was not taken over');
  // back leaves the overlay, the game keeps running
  key(w, 461);
  await settle();
  assert.ok(d.body.classList.contains('game'), 'the game was closed by the overlay');
  w.close();
});

test('live TV can play next to the game', async () => {
  const { w, d } = bootGames();
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(300);
  key(w, 403);                      // Red: the TV next to the game
  await settle();
  assert.ok(d.body.classList.contains('game-tv'), 'the TV is not next to the game');
  assert.ok(d.getElementById('game-info').textContent.includes('CH+'), 'no hint about the channel');
  key(w, 403);                      // and off again
  await settle();
  assert.ok(!d.body.classList.contains('game-tv'), 'the TV did not go off');
  w.close();
});

test('a quick tap of a key reaches the game (a press and a release between two frames)', async () => {
  const { w, d } = bootGames();
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  // a stand-in for the emulator that remembers the buttons it was given
  w.eval(`window.jsnes = { NES: function () {
    var self = this;
    this.controllers = [null, { state: [], buttonDown: function (b) { self.pressed.push(b); }, buttonUp: function () {} }];
    this.pressed = [];
    this.loadROM = function () {};
    this.frame = function () {};
    this.stop = function () {};
  } };`);
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(200);
  // pressed and released again right away: the game must still see it
  key(w, 13);
  key(w, 13, 'keyup');
  await settle(100);
  const core = w.Emulators.core();
  assert.ok(core && core.presses.length > 0, 'the emulator never saw the press');
  assert.strictEqual(core.presses[0], 'a', 'the wrong button');
  // and the key is not stuck
  assert.strictEqual(w.Emulators.state().pad.a, false, 'the key stayed pressed');
  w.close();
});

test('a controller is for the game only: it does not drive the app', async () => {
  const { w, d } = bootGames();
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(300);
  assert.ok(d.body.classList.contains('game'), 'the game did not start');
  // the B button of the controller: in a game it is a button, not Back
  w.Emulators.lunaEvent({ type: 1, code: 305, value: 1 });
  await settle(100);
  assert.ok(d.body.classList.contains('game'), 'the controller left the game');
  w.Emulators.lunaEvent({ type: 1, code: 305, value: 0 });
  // and the app does not get a key out of it
  let keys = 0;
  w.document.addEventListener('keydown', () => { keys++; });
  w.Emulators.lunaEvent({ type: 1, code: 547, value: 1 });
  await settle(50);
  assert.strictEqual(keys, 0, 'the controller drove the app');
  w.Emulators.lunaEvent({ type: 1, code: 547, value: 0 });
  w.close();
});

test('a controller can be paired with the TV from the app itself', async () => {
  const { w, d } = bootGames();
  const calls = [];
  // the TV's own bluetooth service (the modern luna API of webOS 4+)
  w.webOS = { service: { request: (uri, req) => {
    calls.push({ uri, method: req.method, params: req.parameters });
    if (req.method === 'device/getStatus') req.onSuccess({ returnValue: { devices: [
      { name: 'Xbox Wireless Controller', address: 'AA:BB:CC:DD:EE:FF', paired: true },
      { name: 'Xbox Controller', address: '11:22:33:44:55:66', paired: false },
    ] } });
    else if (req.method === 'adapter/discover') req.onSuccess({ returnValue: { devices: [] } });
    else if (req.method === 'adapter/pair') req.onSuccess({ request: 'endPairing', returnValue: true });
  } } };
  await settle();
  d.querySelector('[data-id="menu-settings"]').click();
  await settle();
  const pair = [...d.querySelectorAll('#app .btn')].find((b) => /Pair a controller/.test(b.textContent));
  assert.ok(pair, 'no button to pair a controller');
  pair.click();
  await settle();
  assert.ok(calls.some((c) => c.method === 'device/getStatus'), 'the TV was not asked for the devices');
  const page = d.querySelector('.page').textContent;
  assert.ok(page.includes('Xbox Wireless Controller'), 'the paired controller is not shown');
  assert.ok(page.includes('Press OK to pair it'), 'the controller that is not paired is not shown');
  // OK on the controller that is not paired
  d.querySelector('[data-id="bp-11:22:33:44:55:66"]').click();
  await settle();
  assert.ok(calls.some((c) => c.method === 'adapter/pair' && c.params.address === '11:22:33:44:55:66'), 'the pairing did not happen');
  w.close();
});

test('a game can be saved and loaded again', async () => {
  const { w, d } = bootGames();
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createImageData') return () => ({ data: new Uint8ClampedArray(256 * 240 * 4) });
      return () => {};
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  w.HTMLCanvasElement.prototype.getContext = () => ctx;
  w.eval(fs.readFileSync(path.join(__dirname, '..', 'app', 'js', 'vendor', 'jsnes.js'), 'utf8'));
  await settle();
  d.querySelector('[data-id="menu-games"]').click();
  await settle();
  d.querySelector('[data-id="gm-7"]').click();
  await settle(300);
  // rewind saves the game
  key(w, 412);
  await settle(100);
  const saved = w.localStorage.getItem('tvproxy.gameState.7');
  assert.ok(saved, 'the game was not saved');
  assert.ok(saved.length > 100, 'the saved game is empty');
  assert.ok(d.getElementById('toast').textContent.includes('saved'), 'no message');
  // forward loads it again
  key(w, 417);
  await settle(100);
  assert.ok(d.getElementById('toast').textContent.includes('loaded'), 'not loaded');
  // and the games page shows that there is a saved game
  key(w, 461);
  await settle();
  assert.ok(d.querySelector('.page').textContent.includes('a saved game'), 'the card does not show it');
  w.close();
});
