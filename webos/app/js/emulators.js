/* The emulators: the TV runs the game itself, only the ROM comes from the server.

   One core per system, all with the same shape:
     core.create({canvas}) -> { load(bytes), frame(pad), stop() }
   pad is {up,down,left,right,a,b,select,start} (true = held).

   The input comes from three places, each with its own key table (so a remote
   key, a gamepad button and a Bluetooth HID button can all mean the same
   thing):
     remote  the remote's keys (keyCode)
     pad     the Gamepad API's buttons (the standard numbering)
     hid     the raw Linux input codes of a Bluetooth gamepad (the HID service
             of the community app "GamePads" on the TV)
   The tables live in the TV's storage (Settings -> Game controls) and the
   player reads them here.

   Chrome 79 (webOS 6): no ?., no ??, no replaceAll, no Array.at. */
(function (root) {
  'use strict';

  var ACTIONS = ['up', 'down', 'left', 'right', 'a', 'b', 'select', 'start'];

  var NES = {
    name: 'NES',
    create: function (opts) {
      var canvas = opts.canvas;
      var ctx = canvas.getContext && canvas.getContext('2d');
      if (!ctx) throw new Error('no canvas');
      var W = 256, H = 240;
      if (canvas.width !== W) { canvas.width = W; canvas.height = H; }
      var image = ctx.createImageData(W, H);
      var pixels = new Uint32Array(image.data.buffer);
      var Nes = (root.jsnes && (root.jsnes.NES || root.jsnes.Nes));    // jsnes 2.0: NES, 1.x: Nes
      if (!Nes) throw new Error('the NES emulator is not there');
      var nes = new Nes({
        onFrame: function (frame) { pixels.set(frame); ctx.putImageData(image, 0, 0); }
      });
      // jsnes writes the picture as 0x00RRGGBB; a canvas wants 0xAABBGGRR, opaque
      function fixPalette() {
        var ppu = nes.ppu;
        if (!ppu || !ppu.palTable) return;
        function conv(table) {
          if (!table) return;
          for (var i = 0; i < table.length; i++) {
            var c = table[i];
            table[i] = 0xFF000000 | ((c & 0xFF) << 16) | (c & 0xFF00) | ((c >>> 16) & 0xFF);
          }
        }
        var pal = ppu.palTable;
        conv(pal.curTable);
        if (pal.emphTable) for (var o = 0; o < pal.emphTable.length; o++) conv(pal.emphTable[o]);
        conv(ppu.imgPalette);        // the picture is drawn with these
        conv(ppu.sprPalette);
      }
      fixPalette();
      // jsnes 2.0: the buttons are 0-based (A=0, B=1, Select=2, Start=3, Up=4 ...)
      var BTN = { a: 0, b: 1, select: 2, start: 3, up: 4, down: 5, left: 6, right: 7 };
      var held = {};
      return {
        load: function (bytes) {
          var view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
          nes.loadROM(view);
          fixPalette();                 // the ROM may have brought its own palette
        },
        frame: function (pad) {
          for (var name in BTN) {
            var down = !!pad[name];
            if (down && !held[name]) nes.controllers[1].buttonDown(BTN[name]);
            else if (!down && held[name]) nes.controllers[1].buttonUp(BTN[name]);
            held[name] = down;
          }
          nes.frame();
        },
        stop: function () { nes.stop(); }
      };
    }
  };

  var CORES = { nes: NES };

  var DEFAULT_MAPPING = {
    remote: { 13: 'a', 403: 'b', 404: 'select', 405: 'start', 38: 'up', 40: 'down', 37: 'left', 39: 'right' },
    pad: { 0: 'a', 1: 'b', 8: 'select', 9: 'start', 12: 'up', 13: 'down', 14: 'left', 15: 'right' },
    hid: { 304: 'a', 305: 'b', 313: 'select', 314: 'start', 544: 'up', 545: 'down', 546: 'left', 547: 'right' }
  };

  var REMOTE_NAMES = {
    13: 'OK', 27: 'Esc', 32: 'Space', 33: 'Ch+', 34: 'Ch−', 37: '←', 38: '↑', 39: '→', 40: '↓',
    403: 'Red', 404: 'Green', 405: 'Yellow', 406: 'Blue', 412: 'Rew', 413: 'Stop', 415: 'Play',
    417: 'Fwd', 457: 'Info', 461: 'Back'
  };
  var PAD_NAMES = {
    0: 'A', 1: 'B', 2: 'X', 3: 'Y', 4: 'LB', 5: 'RB', 6: 'LT', 7: 'RT', 8: 'Back', 9: 'Start',
    10: 'L3', 11: 'R3', 12: '↑', 13: '↓', 14: '←', 15: '→', 16: 'Home'
  };
  var HID_NAMES = {
    304: 'South', 305: 'East', 307: 'North', 308: 'West', 310: 'LB', 311: 'RB', 312: 'LT', 313: 'RT',
    314: 'Select', 315: 'Start', 316: 'Mode', 544: '↑', 545: '↓', 546: '←', 547: '→'
  };

  function copyMapping(m) {
    // the defaults, with the family's own keys on top of them
    var out = { remote: {}, pad: {}, hid: {} };
    for (var src in DEFAULT_MAPPING) {
      for (var code in DEFAULT_MAPPING[src]) out[src][code] = DEFAULT_MAPPING[src][code];
      var from = (m && m[src]) || {};
      for (var code2 in from) out[src][code2] = from[code2];
    }
    return out;
  }

  var mapping = copyMapping(null);

  // --- the pad -------------------------------------------------------------------------------------------------

  var pad = { up: false, down: false, left: false, right: false, a: false, b: false, select: false, start: false };
  var source = 'keys';            // keys | gamepad | luna
  var gamepadSeen = 0;
  var lunaSeen = 0;
  var lunaState = 'no';           // no | asking | ready | failed

  function set(name, down) {
    if (!(name in pad)) return;
    if (pad[name] === down) return;
    pad[name] = down;
  }

  /** The remote's keys: the app calls this with the action a key means. */
  function key(name, down) {
    if (source !== 'gamepad' && source !== 'luna') source = 'keys';
    set(name, down);
  }

  // The Gamepad API: the browser's own (works where the TV exposes a gamepad to web apps).
  function pollGamepad() {
    if (!root.navigator || !root.navigator.getGamepads) return false;
    var pads = null;
    try { pads = root.navigator.getGamepads(); } catch (e) { return false; }
    var any = false;
    for (var i = 0; i < pads.length; i++) {
      var g = pads[i];
      if (!g) continue;
      any = true;
      gamepadSeen++;
      var b = g.buttons || [], axes = g.axes || [];
      function down(idx) { return !!(b[idx] && (b[idx].pressed || b[idx].value > 0.4)); }
      // a pressed button that is being mapped (the settings screen listens for it)
      for (var j = 0; j < b.length; j++) {
        if (down(j) && root.Emulators && root.Emulators.onCapture) { root.Emulators.onCapture('pad', j); return any; }
      }
      // the buttons of the mapping
      var map = mapping.pad, done = {};
      for (var code in map) {
        var idx = Number(code), action = map[code];
        if (!done[action] && down(idx)) { set(action, true); done[action] = true; }
      }
      for (var action2 in done) { /* the ones that are not pressed are set below */ }
      for (var code2 in map) {
        var idx2 = Number(code2);
        if (!down(idx2) && done[map[code2]]) set(map[code2], false);
      }
      // the stick, for the directions that no button is mapped to
      var has = {};
      for (var c3 in map) has[map[c3]] = true;
      if (!has.left) pad.left = down(14) || (axes[0] || 0) < -0.5;
      if (!has.right) pad.right = down(15) || (axes[0] || 0) > 0.5;
      if (!has.up) pad.up = down(12) || (axes[1] || 0) < -0.5;
      if (!has.down) pad.down = down(13) || (axes[1] || 0) > 0.5;
      if (source === 'keys' && (pad.a || pad.b || pad.left || pad.right || pad.up || pad.down)) source = 'gamepad';
      break;
    }
    return any;
  }

  // The Bluetooth HID service (the community app "GamePads" on the TV).
  var LUNA_SERVICE = 'com.superd22.bluetoothhid.service3';

  function lunaEvent(raw) {
    var ev = raw;
    if (typeof raw === 'string') { try { ev = JSON.parse(raw); } catch (e) { return; } }
    if (!ev || typeof ev !== 'object') return;
    var data = ev.data !== undefined ? ev.data : ev;
    if (typeof data === 'string') { try { data = JSON.parse(data); } catch (e) { return; } }
    if (!data || data.type !== 1) return;          // EV_KEY only
    if (root.Emulators && root.Emulators.onCapture) { root.Emulators.onCapture('hid', data.code); return; }
    var action = mapping.hid[data.code];
    if (!action) return;
    lunaSeen++;
    lunaState = 'ready';
    source = 'luna';
    set(action, !!data.value);
  }

  function startLuna() {
    if (lunaState === 'asking' || lunaState === 'ready') return;
    var webos = root.webOS;
    if (!webos || !webos.service || !webos.service.request) { lunaState = 'no'; return; }
    lunaState = 'asking';
    try {
      webos.service.request('luna://' + LUNA_SERVICE, {
        method: 'web/keydown',
        parameters: {},
        subscribe: true,
        resubscribe: false,
        onSuccess: function (reply) { lunaEvent(reply); },
        onFailure: function () { lunaState = 'failed'; }
      });
    } catch (e) { lunaState = 'failed'; }
  }

  // --- the open game -------------------------------------------------------------------------------------------

  var open = null;

  function supported(system) { return !!CORES[system]; }

  var lastError = '';

  function start(system, canvas) {
    stop();
    var core = CORES[system];
    if (!core) { lastError = 'This system does not run on this TV yet.'; return null; }
    var game;
    try { game = core.create({ canvas: canvas }); }
    catch (e) { lastError = (e && e.message) ? e.message : 'the emulator did not start'; return null; }
    open = { system: system, game: game, raf: 0, last: 0 };
    return open;
  }

  function stop() {
    if (!open) return;
    if (open.raf && root.cancelAnimationFrame) root.cancelAnimationFrame(open.raf);
    try { open.game.stop(); } catch (e) { /* the game is already gone */ }
    open = null;
  }

  /** One frame: the pad is read, the game runs, the picture is on the canvas. */
  function step() {
    if (!open) return;
    pollGamepad();
    try {
      open.game.frame(pad);
    } catch (e) {
      lastError = (e && e.message) ? e.message : 'the game stopped';
      stop();
      if (root.Emulators && root.Emulators.onError) root.Emulators.onError(lastError);
      return;
    }
    open.raf = root.requestAnimationFrame(step);
  }

  function run(system, canvas, bytes) {
    lastError = '';
    var handle = start(system, canvas);
    if (!handle) return { ok: false, error: lastError || 'This system does not run on this TV yet.' };
    try {
      handle.game.load(bytes);
    } catch (e) {
      stop();
      return { ok: false, error: 'The game file could not be read: ' + (e && e.message ? e.message : 'unknown error') };
    }
    startLuna();
    handle.raf = root.requestAnimationFrame(step);
    return { ok: true };
  }

  function state() {
    return {
      open: !!open,
      system: open ? open.system : '',
      source: source,
      gamepad: gamepadSeen,
      luna: lunaState,
      lunaEvents: lunaSeen,
      pad: pad
    };
  }

  function resetPad() {
    for (var k in pad) pad[k] = false;
  }

  root.Emulators = {
    ACTIONS: ACTIONS,
    REMOTE_NAMES: REMOTE_NAMES,
    PAD_NAMES: PAD_NAMES,
    HID_NAMES: HID_NAMES,
    run: run,
    stop: stop,
    key: key,
    resetPad: resetPad,
    state: state,
    supported: supported,
    systems: Object.keys(CORES),
    lunaEvent: lunaEvent,
    mapping: function () { return copyMapping(mapping); },
    setMapping: function (m) { mapping = copyMapping(m); },
    defaultMapping: function () { return copyMapping(null); },
    poll: pollGamepad,
    onCapture: null,
    onError: null,
    lastError: function () { return lastError; }
  };
}(typeof window !== 'undefined' ? window : this));
