/* The emulators: the TV runs the game itself, only the ROM comes from the server.

   One core per system, all with the same shape:
     core.create({canvas}) -> { load(bytes), frame(pad), stop() }
   pad is {up,down,left,right,a,b,select,start} (true = held).

   The input: the remote's keys (the app hands them over), a gamepad if the TV
   has one (the Gamepad API), and the Bluetooth HID service of the community
   app "GamePads" (luna://com.superd22.bluetoothhid.service3) for a controller
   that is paired with the TV over Bluetooth.  Whichever answers first wins.

   Chrome 79 (webOS 6): no ?., no ??, no replaceAll, no Array.at. */
(function (root) {
  'use strict';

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
      var nes = new root.jsnes.Nes({
        onFrame: function (frame) { pixels.set(frame); ctx.putImageData(image, 0, 0); }
      });
      // jsnes 2.0: the buttons are 0-based (A=0, B=1, Select=2, Start=3, Up=4 ...)
      var BTN = { a: 0, b: 1, select: 2, start: 3, up: 4, down: 5, left: 6, right: 7 };
      var held = {};
      return {
        load: function (bytes) {
          var view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
          nes.loadROM(view);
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
    if (down) source = source === 'keys' ? source : source;
  }

  /** The remote's keys: the app calls this (the Magic Remote has no d-pad as buttons). */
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
      var dpadX = down(14) || (axes[0] || 0) < -0.5;
      var dpadY = down(13) || (axes[1] || 0) < -0.5;
      var dpadX2 = down(15) || (axes[0] || 0) > 0.5;
      var dpadY2 = down(12) || (axes[1] || 0) > 0.5;
      pad.left = dpadX; pad.right = dpadX2; pad.up = dpadY; pad.down = dpadY2;
      pad.a = down(0) || down(1);        // A or the bottom face button
      pad.b = down(2) || down(3);
      pad.start = down(9);
      pad.select = down(8);
      if (source === 'keys' && (pad.a || pad.b || pad.left || pad.right || pad.up || pad.down)) source = 'gamepad';
      break;
    }
    return any;
  }

  // The Bluetooth HID service (the community app "GamePads" on the TV).
  var LUNA_SERVICE = 'com.superd22.bluetoothhid.service3';
  var LINUX_BTN = {
    0x130: 'a',        // BTN_SOUTH (Xbox A)
    0x131: 'b',        // BTN_EAST  (Xbox B)
    0x134: 'b',        // BTN_WEST
    0x133: 'a',        // BTN_NORTH
    0x136: 'select',   // BTN_TL    (LB)
    0x137: 'start',    // BTN_TR    (RB)
    0x138: 'select',   // BTN_TL2
    0x139: 'select',   // BTN_SELECT
    0x13a: 'start',    // BTN_START
    0x220: 'up', 0x221: 'down', 0x222: 'left', 0x223: 'right'
  };

  function lunaEvent(raw) {
    var ev = raw;
    if (typeof raw === 'string') { try { ev = JSON.parse(raw); } catch (e) { return; } }
    if (!ev || typeof ev !== 'object') return;
    var data = ev.data !== undefined ? ev.data : ev;
    if (typeof data === 'string') { try { data = JSON.parse(data); } catch (e) { return; } }
    if (!data || data.type !== 1) return;          // EV_KEY only
    var name = LINUX_BTN[data.code];
    if (!name) return;
    lunaSeen++;
    lunaState = 'ready';
    source = 'luna';
    set(name, !!data.value);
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

  function start(system, canvas) {
    stop();
    var core = CORES[system];
    if (!core) return null;
    var game;
    try { game = core.create({ canvas: canvas }); }
    catch (e) { return null; }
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
    open.game.frame(pad);
    open.raf = root.requestAnimationFrame(step);
  }

  function run(system, canvas, bytes) {
    var handle = start(system, canvas);
    if (!handle) return { ok: false, error: 'This system does not run on this TV yet.' };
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
    run: run,
    stop: stop,
    key: key,
    resetPad: resetPad,
    state: state,
    supported: supported,
    systems: Object.keys(CORES),
    lunaEvent: lunaEvent
  };
}(typeof window !== 'undefined' ? window : this));
