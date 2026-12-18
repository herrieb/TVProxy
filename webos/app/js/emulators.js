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
        onFrame: function (frame) {
          var t0 = Date.now();
          pixels.set(frame);
          ctx.putImageData(image, 0, 0);
          drawMs = drawMs * 0.9 + (Date.now() - t0) * 0.1;
        }
      });
      var drawMs = 0;                    // how long the picture takes
      // jsnes writes the picture as 0x00RRGGBB; a canvas wants 0xAABBGGRR, opaque
      function fixPalette() {
        var ppu = nes.ppu;
        if (!ppu || !ppu.palTable) return;
        function conv(table) {
          if (!table) return;
          for (var i = 0; i < table.length; i++) {
            var c = table[i];
            table[i] = 0xFF000000 | ((c >>> 16) & 0xFF) | (c & 0xFF00) | ((c & 0xFF) << 16);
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
      var gameMs = 0;                    // how long the emulator takes
      var loaded = false;               // the ROM is loaded (no ROM, no frames)
      var presses = [];                 // the last buttons that went down (for the tests)
      return {
        name: 'jsnes',
        presses: presses,
        times: function () { return { game: Math.round(gameMs * 10) / 10, draw: Math.round(drawMs * 10) / 10 }; },
        load: function (bytes) {
          var view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
          nes.loadROM(view);
          fixPalette();                 // the ROM may have brought its own palette
          loaded = true;
        },
        frame: function (pad, taps) {
          if (!loaded) return;                    // no ROM: nothing to run
          for (var name in BTN) {
            var down = !!pad[name] || !!(taps && taps[name]);
            if (down && !held[name]) {
              nes.controllers[1].buttonDown(BTN[name]);
              presses.push(name);
              if (presses.length > 20) presses.shift();
            }
            else if (!down && held[name]) nes.controllers[1].buttonUp(BTN[name]);
            held[name] = down;
          }
          var t0 = Date.now();
          nes.frame();
          gameMs = gameMs * 0.9 + (Date.now() - t0) * 0.1;
          // a key that is not held any more is released after the frame: the game has seen it
          for (var n2 in BTN) if (held[n2] && !pad[n2]) { nes.controllers[1].buttonUp(BTN[n2]); held[n2] = false; }
        },
        stop: function () { nes.stop(); },
        /** The state of the game (the CPU, the picture and the sound), as text. */
        save: function () {
          try { return JSON.stringify(nes.toJSON()); } catch (e) { return ''; }
        },
        restore: function (text) {
          try { nes.fromJSON(JSON.parse(text)); return true; } catch (e) { return false; }
        }
      };
    }
  };

  // --- the libretro cores (WebAssembly) ---------------------------------------------------------------
  // FCEUmm for the NES, Snes9x for the SNES (built by retro-wasm-cores; the .wasm
  // is inside the file with the glue, see scripts/vendor-retro-core.js).  They are
  // much faster than the JavaScript emulator: the NES runs at 60 frames a second
  // on the TV, the NES needs exactly that.
  var RETRO = {
    nes: { name: 'FCEUmm', file: 'game.nes', system: 'nes' },
    snes: { name: 'Snes9x', file: 'game.sfc', system: 'snes' }
  };

  function retroBits() {
    return (root.RetroCore && root.RetroCore.BUTTON) || { A: 256, B: 1, SELECT: 4, START: 8, UP: 16, DOWN: 32, LEFT: 64, RIGHT: 128 };
  }

  /** A new core for a game (the core keeps the state of the game). */
  function retroCore(system) {
    var what = RETRO[system];
    if (!what) return Promise.reject(new Error('no core for ' + system));
    if (!root.RetroCores || !root.RetroCores[what.name.toLowerCase()]) return Promise.reject(new Error('the core is not there'));
    var entry = root.RetroCores[what.name.toLowerCase()];
    return entry.create();
  }

  /** Some ROMs have a header the cores do not accept (the NES 2.0 bit with the
   *  sizes in the old places, or a mapper that was zeroed).  We try the usual
   *  combinations and keep the one that loads. */
  function repairHeader(bytes) {
    var out = [];
    var rom = new Uint8Array(bytes);
    out.push(rom);
    var variants = [];
    if (rom.length > 16 && rom[0] === 0x4e && rom[1] === 0x45 && rom[2] === 0x53 && rom[3] === 0x1a) {
      var prg10 = rom[4] * 16384, chr10 = rom[5] * 8192;
      var prg20 = (rom[10] | (rom[11] << 8)) * 16384, chr20 = (rom[12] | (rom[13] << 8)) * 8192;
      var fits10 = 16 + prg10 + chr10 === rom.length;
      var fits20 = 16 + prg20 + chr20 === rom.length;
      for (var mapper = 0; mapper <= 7; mapper++) {
        for (var mirror = 0; mirror < 2; mirror++) {
          // a NES 1.0 header: the mapper in the low bits of byte 6
          if (fits10) {
            var v = new Uint8Array(rom);
            v[6] = (mapper & 0x0f) | (mirror ? 0x80 : 0x40) | (rom[6] & 0x30);
            v[7] = rom[7] & 0x0f & ~0x08;      // not a NES 2.0 header: the sizes are in the old places
            variants.push(v);
          }
          // a NES 2.0 header: the mapper in the high bits of byte 7
          if (fits20) {
            var w = new Uint8Array(rom);
            w[6] = (rom[6] & 0x0f) | (mirror ? 0x80 : 0x00);
            w[7] = (mapper << 4) | 0x08;
            variants.push(w);
          }
        }
      }
    }
    return out.concat(variants);
  }

  /** The core of a system, as the same shape as the JavaScript one. */
  function retroCoreFor(system, opts, core) {
    var canvas = opts.canvas;
    var ctx = canvas.getContext && canvas.getContext('2d');
    if (!ctx) throw new Error('no canvas');
    var image = null, pixels = null, W = 0, H = 0;
    var bits = retroBits();
    var BUTTON = { a: bits.A, b: bits.B, select: bits.SELECT, start: bits.START,
                   up: bits.UP, down: bits.DOWN, left: bits.LEFT, right: bits.RIGHT };
    var held = {};
    var mask = 0;
    var what = RETRO[system];

    function prepare(frame) {
      if (frame.width === W && frame.height === H && image) return;
      W = frame.width; H = frame.height;
      canvas.width = W; canvas.height = H;
      image = ctx.createImageData(W, H);
      pixels = new Uint8Array(image.data.buffer);
    }

    return {
      core: core,
      name: what.name,
      load: function (bytes) {
        var view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
        var last = null;
        var variants = repairHeader(view);
        for (var i = 0; i < variants.length; i++) {
          try {
            core.loadGame(variants[i], what.file);
            last = null;
            break;
          } catch (e) { last = e; }
        }
        if (last) throw last;
        var frame = core.frame;
        prepare(frame);
      },
      frame: function (pad, taps) {
        var m = 0;
        for (var name in BUTTON) {
          var down = !!pad[name] || !!(taps && taps[name]);
          if (down) m |= BUTTON[name];
        }
        core.setInput(0, m);
        core.runFrame();
        var frame = core.frame;
        prepare(frame);
        pixels.set(frame.data);
        ctx.putImageData(image, 0, 0);
      },
      stop: function () { try { core.unload(); } catch (e) { /* already gone */ } },
      /** The state of the game, as text (base64 of the core's own format). */
      save: function () {
        try {
          var state = core.saveState();
          if (!state) return '';
          var text = '';
          for (var i = 0; i < state.length; i++) text += String.fromCharCode(state[i]);
          return root.btoa(text);
        } catch (e) { return ''; }
      },
      restore: function (text) {
        try {
          var raw = root.atob(text);
          var bytes = new Uint8Array(raw.length);
          for (var i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
          return !!core.loadState(bytes);
        } catch (e) { return false; }
      }
    };
  }

  var CORES = { nes: NES };

  var DEFAULT_MAPPING = {
    remote: { 13: 'a', 404: 'b', 405: 'select', 415: 'start', 38: 'up', 40: 'down', 37: 'left', 39: 'right' },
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
  var tapped = {};                  // pressed since the last frame (a tap lasts one frame)
  var source = 'keys';            // keys | gamepad | luna
  var gamepadSeen = 0;
  var lunaSeen = 0;
  var lunaState = 'no';           // no | asking | ready | failed

  function set(name, down) {
    if (!(name in pad)) return;
    if (down) { if (!pad[name]) tapped[name] = true; pad[name] = true; }
    else pad[name] = false;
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
      // a button that is being mapped (the settings screen listens for it)
      for (var j = 0; j < b.length; j++) {
        if (down(j) && root.Emulators && root.Emulators.onCapture) { root.Emulators.onCapture('pad', j); return any; }
      }
      // the buttons of the controller mean something in the game (the 'pad' table)
      var map = mapping.pad, down2 = {};
      for (var code in map) {
        var idx = Number(code), action = map[code];
        if (down(idx)) { set(action, true); down2[action] = true; }
      }
      for (var code2 in map) {
        if (down2[map[code2]]) set(map[code2], false);
      }
      // the stick: the directions that no button is mapped to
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
  var LUNA_SERVICE_ALT = 'com.superd22.bluetoothhid.service';

  function lunaEvent(raw) {
    var ev = raw;
    if (typeof raw === 'string') { try { ev = JSON.parse(raw); } catch (e) { return; } }
    if (!ev || typeof ev !== 'object') return;
    var data = ev.data !== undefined ? ev.data : ev;
    if (typeof data === 'string') { try { data = JSON.parse(data); } catch (e) { return; } }
    if (!data || data.type !== 1) return;          // EV_KEY only
    if (root.Emulators && root.Emulators.onCapture) { root.Emulators.onCapture('hid', data.code); return; }
    lunaSeen++;
    lunaState = 'ready';
    source = 'luna';
    // the app takes the button: it becomes a key for the whole app
    if (root.Emulators && root.Emulators.onHid) { root.Emulators.onHid(data.code, !!data.value); return; }
    var action = mapping.hid[data.code];
    if (!action) return;
    set(action, !!data.value);
  }

  function startLuna() {
    if (lunaState === 'asking' || lunaState === 'ready') return;
    var webos = root.webOS;
    if (!webos || !webos.service || !webos.service.request) { lunaState = 'no'; return; }
    lunaState = 'asking';
    // the service of the community app "GamePads"; both names are tried
    [LUNA_SERVICE, LUNA_SERVICE_ALT].forEach(function (name) {
      try {
        webos.service.request('luna://' + name, {
          method: 'web/keydown',
          parameters: {},
          subscribe: true,
          resubscribe: false,
          onSuccess: function (reply) { lunaEvent(reply); },
          onFailure: function () { if (name === LUNA_SERVICE) lunaState = 'failed'; }
        });
      } catch (e) { if (name === LUNA_SERVICE) lunaState = 'failed'; }
    });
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
    open = { system: system, game: game, timer: 0, last: 0, acc: 0, count: 0, fps: 0, fpsAt: 0 };
    return open;
  }

  function stop() {
    if (!open) return;
    if (open.timer) { clearTimeout(open.timer); open.timer = 0; }
    try { open.game.stop(); } catch (e) { /* the game is already gone */ }
    open = null;
  }

  var FRAME_MS = 1000 / 60;             // the NES runs at 60 frames a second

  /** The game has its own clock, not the picture's: a slow screen must not make
      the game slow (and the keys must not wait for the screen). */
  function step() {
    if (!open) return;
    var now = Date.now();
    open.acc += now - (open.last || now);
    open.last = now;
    var frames = 0;
    // one frame a tick.  When the TV is too slow for 60 frames a second, the game
    // runs slower (the NES needs 60) - the CPU is not asked for more than it can do.
    if (open.acc >= FRAME_MS) { open.acc -= FRAME_MS; frames = 1; if (open.acc > FRAME_MS) open.acc = 0; }
    try {
      for (var i = 0; i < frames; i++) {
        pollGamepad();
        open.game.frame(pad, tapped);
        for (var t in tapped) delete tapped[t];
        open.count++;
      }
    } catch (e) {
      lastError = (e && e.message) ? e.message : 'the game stopped';
      stop();
      if (root.Emulators && root.Emulators.onError) root.Emulators.onError(lastError);
      return;
    }
    // the speed, measured once a second
    if (!open.fpsAt) { open.fpsAt = now; open.count = 0; }
    if (now - open.fpsAt >= 1000) {
      open.fps = Math.round(open.count * 1000 / (now - open.fpsAt));
      open.count = 0;
      open.fpsAt = now;
      if (root.Emulators && root.Emulators.onFps) root.Emulators.onFps(open.fps);
    }
    // the rest of this tick: the tick is 60 times a second, or as long as a frame takes
    var spent = Date.now() - now;
    var wait = Math.max(1, Math.round(FRAME_MS - spent));
    open.timer = setTimeout(step, wait);
  }

  /** Starts a game with the JavaScript emulator (the fallback). */
  function runJsnes(system, canvas, bytes) {
    lastError = '';
    var handle = start(system, canvas);
    if (!handle) return { ok: false, error: lastError || 'This system does not run on this TV yet.' };
    return play(system, handle.game, bytes);
  }

  /** Starts a game that is already loaded (the picture and the loop). */
  function play(system, game, bytes) {
    open = { system: system, game: game, timer: 0, last: 0, acc: 0, count: 0, fps: 0, fpsAt: 0 };
    try {
      game.load(bytes);
    } catch (e) {
      open = null;
      return { ok: false, error: 'The game file could not be read: ' + (e && e.message ? e.message : 'unknown error') };
    }
    startLuna();
    open.last = Date.now();
    open.timer = setTimeout(step, 1);
    return { ok: true };
  }

  /** Starts a game: the WebAssembly core if there is one, the JavaScript one otherwise. */
  function run(system, canvas, bytes) {
    if (!RETRO[system] || !root.RetroCores) return runJsnes(system, canvas, bytes);
    return retroCore(system).catch(function (e) {
      // the core can fail to start (the browser, the memory); try again a few times
      if (root.Emulators && root.Emulators.onCoreError) root.Emulators.onCoreError(e, system, 1);
      return new Promise(function (resolve) {
        setTimeout(function () {
          retroCore(system).then(resolve, function (e2) {
            if (root.Emulators && root.Emulators.onCoreError) root.Emulators.onCoreError(e2, system, 3);
            resolve(null);           // null: the caller falls back to the JavaScript core
          });
        }, 1200);
      });
    }).then(function (core) {
      if (!core) return runJsnes(system, canvas, bytes);
      var game = retroCoreFor(system, { canvas: canvas }, core);
      var res = play(system, game, bytes);
      if (!res.ok && system === 'nes') {          // the wasm core did not take the ROM
        return runJsnes(system, canvas, bytes);
      }
      return res;
    }).catch(function (e) {
      if (root.Emulators && root.Emulators.onCoreError) root.Emulators.onCoreError(e, system, 3);
      if (system === 'nes') return runJsnes(system, canvas, bytes);
      return { ok: false, error: (e && e.message) ? e.message : 'This system does not run on this TV yet.' };
    });
  }

  function state() {
    return {
      open: !!open,
      fps: open ? open.fps : 0,
      system: open ? open.system : '',
      source: source,
      gamepad: gamepadSeen,
      luna: lunaState,
      lunaEvents: lunaSeen,
      pad: pad
    };
  }

  /** The state of the game that is running (empty when there is none). */
  function saveState() {
    if (!open) return '';
    try { return open.game.save ? open.game.save() : ''; } catch (e) { return ''; }
  }

  function loadState(text) {
    if (!open || !text) return false;
    try { return open.game.restore ? !!open.game.restore(text) : false; } catch (e) { return false; }
  }

  function resetPad() {
    for (var k in pad) pad[k] = false;
  }

  if (root.document && root.document.addEventListener) {
    root.document.addEventListener('visibilitychange', function () {
      if (!open) return;
      if (root.document.hidden) { if (open.timer) { clearTimeout(open.timer); open.timer = 0; } }
      else if (!open.timer) { open.last = Date.now(); open.acc = 0; open.timer = setTimeout(step, 1); }
    });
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
    saveState: saveState,
    loadState: loadState,
    mapping: function () { return copyMapping(mapping); },
    setMapping: function (m) { mapping = copyMapping(m); },
    defaultMapping: function () { return copyMapping(null); },
    poll: pollGamepad,
    startLuna: startLuna,
    luna: function () { return lunaState; },
    core: function () { return open ? open.game : null; },   // for the tests
    coreName: function () { return open && open.game && open.game.name ? open.game.name : ''; },
    onCapture: null,
    onError: null,
    lastError: function () { return lastError; }
  };
}(typeof window !== 'undefined' ? window : this));
