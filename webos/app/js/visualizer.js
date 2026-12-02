/* TVProxy radio visualizer (the kind Winamp / Windows Media Player had), in the app's
 * own colours: the red and blue of the theme on a dark background.
 *
 *   var v = Visualizer(canvas);  v.attach(audioElement);  v.start();  v.mode('bars'|'scope'|'milk');  v.stop();
 *
 * The sound: band levels measured on the server (v.feed(fn): fn() gives BANDS levels 0..1 for the moment
 * the TV plays now, or null), because an LG TV decodes audio in hardware and Web Audio's analyser only
 * sees silence there. Else the Web Audio API (an AnalyserNode on the <audio>, attach()) where that works;
 * else made-up movement, so the screen is never dead. webOS 6 = Chrome 79: no ?. / ?? here.
 */
(function (root) {
  'use strict';

  var MODES = ['bars', 'scope', 'milk', 'dim'];
  var NAMES = { bars: 'Spectrum', scope: 'Wave', milk: 'Plasma', dim: 'Dimmed' };

  function Visualizer(canvas) {
    var ctx = canvas.getContext('2d');
    var W = canvas.width, H = canvas.height;
    var actx = null, analyser = null, freq = null, wave = null, source = null, attached = null;
    var mode = 'bars', raf = 0, running = false, t0 = Date.now();
    var peaks = [], silentSince = 0, real = false;
    var ext = null, extAt = 0;          // feed(): the server's band levels
    var BARS = 48;

    function attach(audio) {
      if (attached === audio) return true;
      try {
        var AC = root.AudioContext || root.webkitAudioContext;
        if (!AC) return false;
        actx = actx || new AC();
        source = actx.createMediaElementSource(audio);     // once per element
        analyser = actx.createAnalyser();
        analyser.fftSize = 2048;
        analyser.smoothingTimeConstant = 0.78;
        source.connect(analyser);
        analyser.connect(actx.destination);
        freq = new Uint8Array(analyser.frequencyBinCount);
        wave = new Uint8Array(analyser.fftSize);
        attached = audio;
        return true;
      } catch (e) {
        analyser = null;
        return false;
      }
    }

    /** The sound now: real when the analyser has it, else made up (smooth noise that still "dances"). */
    /** freq/wave from the server's band levels (bass first, 0..1): the bins on the same log scale as bands(). */
    function fromLevels(lv, t) {
      var n = freq.length, L = lv.length, top = Math.log(n * 0.7), i;
      for (i = 0; i < n; i++) {
        var x = Math.min(1, Math.log(Math.max(i, 1)) / top) * (L - 1), k = Math.min(L - 2, Math.floor(x)), f = x - k;
        var v = lv[k] * (1 - f) + lv[k + 1] * f;
        freq[i] = Math.max(0, Math.min(255, 255 * v * (0.88 + 0.12 * Math.sin(t * 9 + i * 0.7))));
      }
      var bass = (lv[0] + lv[1]) / 2, mid = (lv[3] + lv[4]) / 2, high = (lv[6] + lv[7]) / 2;
      for (i = 0; i < wave.length; i++) {
        var s = bass * Math.sin(i * 0.013 + t * 5) + 0.6 * mid * Math.sin(i * 0.09 + t * 11) + 0.35 * high * Math.sin(i * 0.41 + t * 17);
        wave[i] = Math.max(0, Math.min(255, 128 + 90 * s));
      }
    }

    function sample() {
      var t = (Date.now() - t0) / 1000, i, sum = 0;
      if (!freq) { freq = new Uint8Array(1024); wave = new Uint8Array(2048); }
      if (ext) {
        var lv = ext();
        if (lv && lv.length > 1) { fromLevels(lv, t); real = true; extAt = Date.now(); return; }
        if (real && Date.now() - extAt < 1500) return;          // a moment without levels: keep the last picture
      }
      if (analyser) {
        if (actx && actx.state === 'suspended' && actx.resume) actx.resume();
        analyser.getByteFrequencyData(freq);
        analyser.getByteTimeDomainData(wave);
        for (i = 0; i < freq.length; i += 8) sum += freq[i];
        if (sum > 0) { real = true; silentSince = 0; return; }
        if (!silentSince) silentSince = Date.now();
        if (real && Date.now() - silentSince < 2000) return;   // a quiet moment, not "no data"
      }
      real = false;
      var beat = Math.pow(Math.max(0, Math.sin(t * 7.5)), 6);  // ~ 120 bpm
      for (i = 0; i < freq.length; i++) {
        var x = i / freq.length;
        var v = 170 * Math.exp(-x * 3.2) * (0.55 + 0.45 * Math.sin(t * 2.1 + i * 0.09) * Math.sin(t * 0.7 + i * 0.013));
        freq[i] = Math.max(0, Math.min(255, v + beat * 80 * Math.exp(-x * 8) + 20 * Math.sin(t * 9 + i)));
      }
      for (i = 0; i < wave.length; i++) {
        wave[i] = 128 + 60 * Math.sin(i * 0.02 + t * 6) * Math.sin(i * 0.0031 + t) + 25 * beat * Math.sin(i * 0.11);
      }
    }

    /** BARS bands on a log scale (bass on the left, like Winamp). */
    function bands() {
      var out = [], n = freq.length, i, b;
      for (b = 0; b < BARS; b++) {
        var lo = Math.floor(Math.pow(n * 0.7, b / BARS)), hi = Math.max(lo + 1, Math.floor(Math.pow(n * 0.7, (b + 1) / BARS)));
        var m = 0;
        for (i = lo; i < hi && i < n; i++) if (freq[i] > m) m = freq[i];
        out.push(m / 255);
      }
      return out;
    }

    function roundTop(x, y, w, h, r) {
      r = Math.min(r, w / 2, h);
      ctx.beginPath();
      ctx.moveTo(x, y + h); ctx.lineTo(x, y + r); ctx.quadraticCurveTo(x, y, x + r, y);
      ctx.lineTo(x + w - r, y); ctx.quadraticCurveTo(x + w, y, x + w, y + r); ctx.lineTo(x + w, y + h);
      ctx.closePath(); ctx.fill();
    }

    function drawBars() {
      ctx.fillStyle = 'rgba(13,18,32,0.5)';
      ctx.fillRect(0, 0, W, H);
      var bs = bands(), gap = 6, bw = (W - 80) / BARS - gap, base = H - 70, top = 60;
      for (var b = 0; b < BARS; b++) {
        var h = Math.max(4, bs[b] * (base - top));
        var x = 40 + b * (bw + gap);
        // red on the bass side to blue on the treble side, brighter at the top
        var mix = b / (BARS - 1);
        var grad = ctx.createLinearGradient(0, base, 0, base - h);
        grad.addColorStop(0, 'rgba(' + Math.round(229 * (1 - mix) + 4 * mix) + ',' + Math.round(37 * (1 - mix) + 156 * mix) + ',' + Math.round(33 * (1 - mix) + 216 * mix) + ',0.35)');
        grad.addColorStop(1, 'rgb(' + Math.round(255 * (1 - mix) + 127 * mix) + ',' + Math.round(107 * (1 - mix) + 211 * mix) + ',' + Math.round(94 * (1 - mix) + 255 * mix) + ')');
        ctx.fillStyle = grad;
        roundTop(x, base - h, bw, h, 6);
        // falling peak caps
        peaks[b] = Math.max((peaks[b] || 0) - 2.2, h);
        ctx.fillStyle = 'rgba(230,233,240,0.85)';
        ctx.fillRect(x, base - peaks[b] - 9, bw, 3);
      }
      // a mirror on the floor
      ctx.globalAlpha = 0.18;
      ctx.scale(1, -1);
      ctx.drawImage(canvas, 0, base - 120, W, 120, 0, -base - 120, W, 120);
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.globalAlpha = 1;
    }

    function drawScope() {
      ctx.fillStyle = 'rgba(13,18,32,0.35)';                // trails
      ctx.fillRect(0, 0, W, H);
      var mid = H / 2, n = wave.length, step = W / (n / 2);
      var line = ctx.createLinearGradient(0, 0, W, 0);
      line.addColorStop(0, '#ff6b5e');
      line.addColorStop(1, '#7fd3ff');
      ctx.lineWidth = 4;
      ctx.strokeStyle = line;
      ctx.shadowColor = '#7fd3ff';
      ctx.shadowBlur = 16;
      ctx.beginPath();
      for (var i = 0; i < n / 2; i++) {
        var y = mid + (wave[i * 2] - 128) * (H / 300);
        if (i === 0) ctx.moveTo(0, y); else ctx.lineTo(i * step, y);
      }
      ctx.stroke();
      ctx.shadowBlur = 0;
      ctx.strokeStyle = 'rgba(127,211,255,0.08)';
      ctx.lineWidth = 1;
      for (var g = 1; g < 8; g++) { ctx.beginPath(); ctx.moveTo(0, g * H / 8); ctx.lineTo(W, g * H / 8); ctx.stroke(); }
    }

    function drawMilk() {
      var t = (Date.now() - t0) / 1000, bs = bands(), bass = (bs[0] + bs[1] + bs[2]) / 3;
      // MilkDrop-style feedback: the last frame, zoomed and turned a little, fading
      ctx.save();
      ctx.globalAlpha = 0.92;
      ctx.translate(W / 2, H / 2);
      ctx.rotate(0.004 + bass * 0.01);
      var z = 1.012 + bass * 0.03;
      ctx.scale(z, z);
      ctx.drawImage(canvas, -W / 2, -H / 2);
      ctx.restore();
      ctx.fillStyle = 'rgba(8,10,18,0.08)';
      ctx.fillRect(0, 0, W, H);
      // a ring of the spectrum, red to blue
      var cx = W / 2 + Math.sin(t * 0.4) * W * 0.12, cy = H / 2 + Math.cos(t * 0.33) * H * 0.1;
      var r0 = 60 + bass * 90;
      for (var b = 0; b < BARS; b++) {
        var a = (b / BARS) * Math.PI * 2 + t * 0.5;
        var len = 10 + bs[b] * 170;
        // the theme's red and blue, swapping places slowly
        var k = (Math.sin(b / BARS * Math.PI * 2 + t * 0.6) + 1) / 2;
        ctx.strokeStyle = 'rgba(' + Math.round(255 * k + 127 * (1 - k)) + ',' + Math.round(107 * k + 211 * (1 - k)) + ',' + Math.round(94 * k + 255 * (1 - k)) + ',0.9)';
        ctx.lineWidth = 4;
        ctx.beginPath();
        ctx.moveTo(cx + Math.cos(a) * r0, cy + Math.sin(a) * r0);
        ctx.lineTo(cx + Math.cos(a) * (r0 + len), cy + Math.sin(a) * (r0 + len));
        ctx.stroke();
      }
      ctx.fillStyle = 'rgba(255,255,255,' + (0.15 + bass * 0.5) + ')';
      ctx.beginPath(); ctx.arc(cx, cy, 6 + bass * 30, 0, Math.PI * 2); ctx.fill();
    }

    /** Dimmed: almost black; the page shows only the logo and the song (moving slowly, against burn-in). */
    function drawDim() {
      ctx.fillStyle = '#000';
      ctx.fillRect(0, 0, W, H);
    }

    function frame() {
      if (!running) return;
      if (mode === 'dim') { drawDim(); raf = root.setTimeout(frame, 1000); return; }
      sample();
      if (mode === 'scope') drawScope(); else if (mode === 'milk') drawMilk(); else drawBars();
      raf = root.requestAnimationFrame(frame);
    }

    return {
      attach: attach,
      start: function () { if (running) return; running = true; ctx.fillStyle = '#0d1220'; ctx.fillRect(0, 0, W, H); raf = root.requestAnimationFrame(frame); },
      stop: function () { running = false; if (raf) { root.cancelAnimationFrame(raf); root.clearTimeout(raf); } raf = 0; },
      mode: function (m) {
        if (MODES.indexOf(m) >= 0) {
          var was = mode; mode = m; peaks = []; ctx.fillStyle = '#0d1220'; ctx.fillRect(0, 0, W, H);
          if (running && (was === 'dim') !== (m === 'dim')) { this.stop(); this.start(); }
        }
        return mode;
      },
      next: function (step) { var i = (MODES.indexOf(mode) + (step || 1) + MODES.length) % MODES.length; this.mode(MODES[i]); return mode; },
      isReal: function () { return real; },
      /** fn() -> the band levels (0..1, bass first) for now, or null; null removes it. */
      feed: function (fn) { ext = fn || null; extAt = 0; },
      resume: function () { if (actx && actx.resume) actx.resume(); },
      name: function () { return NAMES[mode]; },
      _sample: function () { sample(); return { freq: freq, wave: wave, bands: bands() }; },
    };
  }
  Visualizer.MODES = MODES;
  Visualizer.NAMES = NAMES;
  root.Visualizer = Visualizer;
}(typeof window !== 'undefined' ? window : this));
