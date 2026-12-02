'use strict';
// Every visualization draws (on a stub canvas: jsdom has none) and the server's levels set the bar height.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

function load() {
  const calls = [];
  const ctx = new Proxy({}, {
    get(o, k) {
      if (k in o) return o[k];
      if (k === 'createLinearGradient') return () => ({ addColorStop() {} });
      return (...a) => { calls.push(k); };
    },
    set(o, k, v) { o[k] = v; return true; },
  });
  const canvas = { width: 960, height: 540, getContext: () => ctx };
  const root = { raf: null, requestAnimationFrame: (f) => { root.raf = f; return 1; }, cancelAnimationFrame() {}, setTimeout: () => 1, clearTimeout() {} };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../app/js/visualizer.js'), 'utf8'), { window: root });
  return { V: root.Visualizer, canvas, calls, root };
}

test('visualizer: 14 modes, every one draws with and without the server levels', () => {
  const { V, canvas, calls, root } = load();
  assert.strictEqual(V.MODES.length, 15);
  V.MODES.forEach((m) => assert.ok(V.NAMES[m], 'no name for ' + m));
  assert.strictEqual(V.MODES[V.MODES.length - 1], 'dim');
  const v = V(canvas);
  for (const levels of [null, [0.9, 0.8, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2]]) {
    v.feed(levels ? () => levels : null);
    for (const m of V.MODES) {
      assert.strictEqual(v.mode(m), m);
      calls.length = 0;
      v.start();
      root.raf(); if (m !== 'dim') root.raf();                    // a frame or two
      v.stop();
      assert.ok(calls.length > (m === 'dim' ? 1 : 3), m + ' drew nothing');
    }
  }
});

test('visualizer: the server levels are drawn lower (quiet stays low)', () => {
  const { V, canvas } = load();
  const v = V(canvas);
  v.feed(() => [0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.5]);
  const half = Math.max.apply(null, Array.from(v._sample().bands));
  assert.ok(half < 0.35 && half > 0.15, 'half level -> ' + half);
  v.feed(() => [1, 1, 1, 1, 1, 1, 1, 1]);
  const full = Math.max.apply(null, Array.from(v._sample().bands));
  assert.ok(full > 0.7 && full <= 0.85, 'full level -> ' + full);
});
