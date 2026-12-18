/* The core test: does the WebAssembly emulator start on this TV?
   Every step is written on the screen, so the answer can be read from the sofa. */
(function () {
  'use strict';
  var out = document.getElementById('out');
  var lines = [];

  var SERVER = 'https://tv.berrie.uk';

  /** Send the log to the server, so it can be read without looking at the TV. */
  function sendLog() {
    try {
      var text = lines.join(' | ');
      if (text.length > 900) text = text.slice(0, 900);
      var url = SERVER + '/api/app/v1/status?diag=' + encodeURIComponent(btoa(text));
      fetch(url, { mode: 'no-cors', cache: 'no-store' }).catch(function () {});
    } catch (e) { /* no server */ }
  }

  function say(text, kind) {
    lines.push(text);
    sendLog();
    out.innerHTML = '';
    lines.forEach(function (line, i) {
      var d = document.createElement('div');
      d.className = 'step ' + (kind || (i === lines.length - 1 ? 'now' : 'ok'));
      d.textContent = line;
      out.appendChild(d);
    });
    document.title = lines[lines.length - 1].slice(0, 40);
  }

  function bytesFromBase64(b64) {
    var raw = atob(b64);
    var bytes = new Uint8Array(raw.length);
    for (var i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    return bytes;
  }

  say('the browser: ' + navigator.userAgent.slice(0, 70));
  say('WebAssembly: ' + (typeof WebAssembly));

  if (!window.RetroCores || !window.RetroCores.fceumm) {
    say('the core file did not load (RetroCores is missing)', 'bad');
    say('the file is ' + (window.RetroCores ? 'there' : 'not there') + ' - check the vendor script', 'bad');
    return;
  }
  say('the core file is loaded');

  var entry = window.RetroCores.fceumm;
  say('the wasm is ' + Math.round(entry.wasmBase64.length / 1024) + ' KB of base64');

  var tries = 0;
  function attempt() {
    tries++;
    say('try ' + tries + ': making the wasm…');
    var t0 = Date.now();
    entry.create().then(function (core) {
      say('the wasm started in ' + (Date.now() - t0) + ' ms: ' + core.name + ' ' + core.version);
      return loadRom(core);
    }).then(function () {
      say('ALL GOOD - the core runs on this TV');
    }).catch(function (e) {
      say('FAILED: ' + (e && e.message ? e.message : String(e)), 'bad');
      say('  ' + (e && e.name ? e.name : '') + ' ' + (e && e.stack ? e.stack.split('\n')[0] : ''), 'bad');
      if (tries < 3) setTimeout(attempt, 1500);
    });
  }

  function loadRom(core) {
    say('loading the test ROM…');
    var rom = bytesFromBase64(window.TEST_ROM);
    core.loadGame(rom, 'game.nes');
    say('the ROM is loaded');
    core.runFrame();
    var f = core.frame;
    say('a frame is drawn: ' + f.width + 'x' + f.height);
    var colours = {};
    for (var i = 0; i < f.data.length; i += 4) {
      colours[f.data[i] + ',' + f.data[i + 1] + ',' + f.data[i + 2]] = 1;
    }
    say('the picture has ' + Object.keys(colours).length + ' colours');
    var t0 = Date.now();
    for (var k = 0; k < 120; k++) core.runFrame();
    var ms = (Date.now() - t0) / 120;
    say('a frame takes ' + ms.toFixed(2) + ' ms (' + Math.round(1000 / ms) + ' fps on this TV)');
    var state = core.saveState();
    say('a saved game: ' + (state ? state.length + ' bytes' : 'none'));
  }

  attempt();
}());
