'use strict';
// The WebAssembly cores (FCEUmm for the NES, Snes9x for the SNES) in one file
// with the .wasm inside it: the app runs from the TV's storage (file://) and
// cannot fetch it.  This test runs the core outside the browser.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const VENDOR = path.join(__dirname, '..', 'app', 'js', 'vendor');

/** A tiny but real NES ROM: the header, one PRG bank, CHR in RAM. */
function nesRom() {
  const rom = new Uint8Array(16 + 16384);
  rom.set([0x4e, 0x45, 0x53, 0x1a, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
  rom[16] = 0x4c; rom[17] = 0x00; rom[18] = 0x80;          // JMP $8000
  for (let i = 0; i < 3; i++) { rom[16394 + i * 2] = 0x00; rom[16394 + i * 2 + 1] = 0x80; }
  return rom;
}

function loadVendor(name) {
  global.window = global;
  global.atob = (s) => Buffer.from(s, 'base64').toString('binary');
  const file = path.join(VENDOR, name + '.js');
  if (!fs.existsSync(file)) return false;
  // eslint-disable-next-line no-eval
  eval(fs.readFileSync(file, 'utf8'));
  return !!(global.RetroCores && global.RetroCores[name]);
}

test('the NES core runs a game and can save it', async (t) => {
  if (!loadVendor('fceumm')) return t.skip('the NES core is not vendored (yet)');
  const core = await global.RetroCores.fceumm.create();
  core.loadGame(nesRom(), 'game.nes');
  core.runFrame();
  const frame = core.frame;
  assert.strictEqual(frame.width, 256);
  assert.strictEqual(frame.height, 240);
  assert.ok(frame.data.length >= frame.width * frame.height * 4);
  assert.strictEqual(frame.data[3], 255, 'the picture must be opaque');
  // the buttons
  core.setInput(0, global.RetroCore.BUTTON.A | global.RetroCore.BUTTON.START);
  core.runFrame();
  // a saved game
  const state = core.saveState();
  assert.ok(state && state.length > 1000, 'no saved game');
  assert.ok(core.loadState(state), 'the saved game could not be loaded again');
  // fast enough for the TV: the NES wants 60 frames a second
  const t0 = Date.now();
  for (let i = 0; i < 120; i++) core.runFrame();
  const ms = (Date.now() - t0) / 120;
  assert.ok(ms < 16, 'a frame takes ' + ms.toFixed(1) + ' ms (the TV is about 5 times slower)');
});

test('the file with the core has no syntax that Chrome 79 does not know', () => {
  const file = path.join(VENDOR, 'fceumm.js');
  if (!fs.existsSync(file)) return;
  const text = fs.readFileSync(file, 'utf8');
  assert.ok(!/\?\.[A-Za-z_$]/.test(text), 'optional chaining is in there');
  assert.ok(!/\?\?=/.test(text), '??= is in there');
});

test('a ROM with a strange header is still played (the header is repaired)', async (t) => {
  if (!loadVendor('fceumm')) return t.skip('the NES core is not vendored (yet)');
  const rom = nesRom();
  rom[7] |= 0x08;                       // the NES 2.0 bit, but the sizes are in the old places
  const core = await global.RetroCores.fceumm.create();
  let loaded = false;
  try {
    core.loadGame(rom, 'game.nes');
    core.runFrame();
    loaded = true;
  } catch (e) { /* the strict core says no */ }
  if (loaded) return;                    // this core takes it as it is
  // the app tries the usual headers itself
  const repairs = [];
  for (let mapper = 0; mapper <= 7; mapper++) {
    for (let mirror = 0; mirror < 2; mirror++) {
      const v = new Uint8Array(rom);
      v[6] = (mapper & 0x0f) | (mirror ? 0x80 : 0x40) | (rom[6] & 0x30);
      v[7] = rom[7] & 0x0f & ~0x08;
      repairs.push(v);
    }
  }
  let ok = false;
  for (const v of repairs) {
    try { core.loadGame(v, 'game.nes'); core.runFrame(); ok = true; break; } catch (e) { /* next */ }
  }
  assert.ok(ok, 'no header worked');
});
