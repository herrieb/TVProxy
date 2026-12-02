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

  var MODES = ['bars', 'mirror', 'led', 'dots', 'scope', 'radial', 'rings', 'milk', 'tunnel', 'stars', 'aurora',
    'fall', 'vu', 'lyrics', 'dim'];
  var NAMES = {
    bars: 'Spectrum', mirror: 'Mirror', led: 'LED', dots: 'Dots', scope: 'Wave', radial: 'Sunburst', rings: 'Rings',
    milk: 'Plasma', tunnel: 'Tunnel', stars: 'Stars', aurora: 'Aurora', fall: 'Waterfall', vu: 'VU meters', lyrics: 'Lyrics', dim: 'Dimmed',
  };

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
        v = 0.8 * Math.pow(v, 1.6);                      // lower: quiet stays low, only loud sound reaches up
        freq[i] = Math.max(0, Math.min(255, 255 * v * (0.88 + 0.12 * Math.sin(t * 9 + i * 0.7))));
      }
      var bass = (lv[0] + lv[1]) / 2, mid = (lv[3] + lv[4]) / 2, high = (lv[6] + lv[7]) / 2;
      for (i = 0; i < wave.length; i++) {
        var s = bass * Math.sin(i * 0.013 + t * 5) + 0.6 * mid * Math.sin(i * 0.09 + t * 11) + 0.35 * high * Math.sin(i * 0.41 + t * 17);
        wave[i] = Math.max(0, Math.min(255, 128 + 55 * s));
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

    /** The theme's red (k=0) to blue (k=1); `a` the opacity. */
    function col(k, a) {
      k = Math.max(0, Math.min(1, k));
      return 'rgba(' + Math.round(255 * (1 - k) + 127 * k) + ',' + Math.round(107 * (1 - k) + 211 * k) + ',' +
        Math.round(94 * (1 - k) + 255 * k) + ',' + (a === undefined ? 1 : a) + ')';
    }
    function fade(a) { ctx.fillStyle = 'rgba(13,18,32,' + a + ')'; ctx.fillRect(0, 0, W, H); }
    function avg(bs, a, b) { var s = 0; for (var i = a; i < b; i++) s += bs[i]; return s / (b - a); }

    /** Mirror: the spectrum up and down from the middle line. */
    function drawMirror() {
      fade(0.45);
      var bs = bands(), gap = 5, bw = (W - 80) / BARS - gap, mid = H / 2;
      for (var b = 0; b < BARS; b++) {
        var h = Math.max(2, bs[b] * (H / 2 - 50));
        ctx.fillStyle = col(b / (BARS - 1), 0.9);
        ctx.fillRect(40 + b * (bw + gap), mid - h, bw, h * 2);
      }
      ctx.fillStyle = 'rgba(230,233,240,0.25)';
      ctx.fillRect(30, mid - 1, W - 60, 2);
    }

    /** LED: a hi-fi display of lit blocks, the top ones red. */
    function drawLed() {
      ctx.fillStyle = '#0a0e1a'; ctx.fillRect(0, 0, W, H);
      var bs = bands(), cols = 24, rows = 16, cw = (W - 120) / cols, rh = (H - 140) / rows;
      for (var c = 0; c < cols; c++) {
        var v = Math.max(bs[c * 2], bs[c * 2 + 1]), lit = Math.round(v * rows);
        peaks[c] = Math.max((peaks[c] || 0) - 0.12, lit);
        for (var r = 0; r < rows; r++) {
          var on = r < lit, pk = r === Math.floor(peaks[c]) && r >= lit;
          ctx.fillStyle = on || pk ? (r > rows * 0.8 ? '#ff6b5e' : r > rows * 0.55 ? '#ffd166' : '#7fd3ff') : 'rgba(127,211,255,0.07)';
          ctx.fillRect(60 + c * cw, H - 70 - (r + 1) * rh, cw - 6, rh - 5);
        }
      }
    }

    /** Dots: a matrix of dots, each column a band, bigger where it is loud. */
    function drawDots() {
      fade(0.6);
      var bs = bands(), cols = 32, rows = 12, cw = (W - 80) / cols, rh = (H - 120) / rows;
      for (var c = 0; c < cols; c++) {
        var v = bs[Math.floor(c * BARS / cols)];
        for (var r = 0; r < rows; r++) {
          var on = Math.max(0, Math.min(1, v * rows - r)), size = 2 + on * cw * 0.38;
          ctx.fillStyle = col(c / (cols - 1), 0.15 + on * 0.85);
          ctx.beginPath(); ctx.arc(40 + (c + 0.5) * cw, H - 60 - (r + 0.5) * rh, size, 0, Math.PI * 2); ctx.fill();
        }
      }
    }

    /** Sunburst: the spectrum as rays around a pulsing sun. */
    function drawRadial() {
      fade(0.4);
      var t = (Date.now() - t0) / 1000, bs = bands(), bass = avg(bs, 0, 4), cx = W / 2, cy = H / 2, r0 = 70 + bass * 40;
      ctx.lineWidth = 6; ctx.lineCap = 'round';
      for (var b = 0; b < BARS * 2; b++) {
        var v = bs[b < BARS ? b : BARS * 2 - 1 - b], a = b / (BARS * 2) * Math.PI * 2 + t * 0.15, len = 6 + v * 170;
        ctx.strokeStyle = col(v * 1.4, 0.9);
        ctx.beginPath();
        ctx.moveTo(cx + Math.cos(a) * r0, cy + Math.sin(a) * r0);
        ctx.lineTo(cx + Math.cos(a) * (r0 + len), cy + Math.sin(a) * (r0 + len));
        ctx.stroke();
      }
      ctx.lineCap = 'butt';
      ctx.fillStyle = col(0, 0.25 + bass * 0.5);
      ctx.beginPath(); ctx.arc(cx, cy, r0 - 12, 0, Math.PI * 2); ctx.fill();
    }

    /** Rings: eight circles, one per band (bass inside), wider and brighter when loud. */
    function drawRings() {
      fade(0.25);
      var bs = bands(), cx = W / 2, cy = H / 2;
      for (var i = 0; i < 8; i++) {
        var v = avg(bs, i * 6, i * 6 + 6);
        ctx.strokeStyle = col(i / 7, 0.2 + v * 0.8);
        ctx.lineWidth = 2 + v * 14;
        ctx.beginPath(); ctx.arc(cx, cy, 30 + i * 30 + v * 22, 0, Math.PI * 2); ctx.stroke();
      }
    }

    /** Tunnel: rings flying towards you (the last picture, zoomed), the new one shaped by the sound. */
    function drawTunnel() {
      var t = (Date.now() - t0) / 1000, bs = bands(), bass = avg(bs, 0, 4);
      ctx.save();
      ctx.globalAlpha = 0.9;
      ctx.translate(W / 2, H / 2);
      var z = 1.04 + bass * 0.05;
      ctx.scale(z, z); ctx.rotate(0.01);
      ctx.drawImage(canvas, -W / 2, -H / 2);
      ctx.restore();
      fade(0.1);
      ctx.strokeStyle = col((Math.sin(t * 0.5) + 1) / 2, 0.9);
      ctx.lineWidth = 3;
      ctx.beginPath();
      for (var i = 0; i <= 48; i++) {
        var a = i / 48 * Math.PI * 2, r = 30 + bs[i % BARS] * 40;
        var x = W / 2 + Math.cos(a) * r, y = H / 2 + Math.sin(a) * r;
        if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      }
      ctx.stroke();
    }

    /** Stars: flying through space, faster with the bass; the treble makes them sparkle. */
    var stars = [];
    function drawStars() {
      var bs = bands(), bass = avg(bs, 0, 6), high = avg(bs, 30, 48), i;
      while (stars.length < 160) stars.push({ x: Math.random() * 2 - 1, y: Math.random() * 2 - 1, z: Math.random() });
      fade(0.5);
      var speed = 0.004 + bass * 0.04;
      for (i = 0; i < stars.length; i++) {
        var s = stars[i];
        s.z -= speed;
        if (s.z <= 0.02) { s.x = Math.random() * 2 - 1; s.y = Math.random() * 2 - 1; s.z = 1; }
        var px = W / 2 + s.x / s.z * W * 0.25, py = H / 2 + s.y / s.z * H * 0.25;
        if (px < 0 || px > W || py < 0 || py > H) { s.z = 1; continue; }
        var size = (1 - s.z) * 4 + high * 3;
        ctx.fillStyle = col(i % 3 === 0 ? 0 : 1, Math.min(1, 1.2 - s.z));
        ctx.fillRect(px, py, size, size);
      }
    }

    /** Aurora: soft curtains of light, their height from the bass, mids and treble. */
    function drawAurora() {
      fade(0.3);
      var t = (Date.now() - t0) / 1000, bs = bands(), parts = [avg(bs, 0, 10), avg(bs, 10, 26), avg(bs, 26, 48)];
      ctx.globalCompositeOperation = 'lighter';
      for (var p = 0; p < 3; p++) {
        var h = 40 + parts[p] * 230, base = H * 0.72 - p * 40;
        var g = ctx.createLinearGradient(0, base - h, 0, base);
        g.addColorStop(0, col(p / 2, 0));
        g.addColorStop(1, col(p / 2, 0.35));
        ctx.fillStyle = g;
        ctx.beginPath(); ctx.moveTo(0, base);
        for (var x = 0; x <= W; x += 24) {
          ctx.lineTo(x, base - h * (0.6 + 0.4 * Math.sin(x * 0.008 + t * (0.6 + p * 0.3) + p * 2)));
        }
        ctx.lineTo(W, base); ctx.closePath(); ctx.fill();
      }
      ctx.globalCompositeOperation = 'source-over';
    }

    /** Waterfall: the spectrum as a picture that scrolls up (time going up, bass on the left). */
    function drawFall() {
      ctx.drawImage(canvas, 0, 4, W, H - 4, 0, 0, W, H - 4);
      var bs = bands(), bw = W / BARS;
      for (var b = 0; b < BARS; b++) {
        var v = bs[b];
        ctx.fillStyle = v < 0.04 ? '#0d1220' : col(1 - v, 0.15 + v * 0.85);
        ctx.fillRect(b * bw, H - 4, bw + 1, 4);
      }
    }

    /** VU meters: two needles (low and high), like an old amplifier. */
    var needles = [0, 0];
    function drawVu() {
      ctx.fillStyle = '#0d1220'; ctx.fillRect(0, 0, W, H);
      var bs = bands(), vals = [avg(bs, 0, 16), avg(bs, 16, 48)], labels = ['LOW', 'HIGH'];
      for (var m = 0; m < 2; m++) {
        needles[m] += (vals[m] * 1.3 - needles[m]) * 0.25;             // a needle has weight
        var cx = W * (m ? 0.73 : 0.27), cy = H * 0.75, r = 170, i, a;
        ctx.strokeStyle = 'rgba(230,233,240,0.35)'; ctx.lineWidth = 3;
        ctx.beginPath(); ctx.arc(cx, cy, r, Math.PI * 1.2, Math.PI * 1.8); ctx.stroke();
        ctx.strokeStyle = '#ff6b5e';
        ctx.beginPath(); ctx.arc(cx, cy, r, Math.PI * 1.65, Math.PI * 1.8); ctx.stroke();
        for (i = 0; i <= 10; i++) {
          a = Math.PI * (1.2 + 0.06 * i);
          ctx.strokeStyle = i > 7 ? '#ff6b5e' : 'rgba(230,233,240,0.5)';
          ctx.beginPath(); ctx.moveTo(cx + Math.cos(a) * (r - 14), cy + Math.sin(a) * (r - 14));
          ctx.lineTo(cx + Math.cos(a) * r, cy + Math.sin(a) * r); ctx.stroke();
        }
        a = Math.PI * (1.2 + 0.6 * Math.min(1, needles[m]));
        ctx.strokeStyle = '#7fd3ff'; ctx.lineWidth = 4;
        ctx.beginPath(); ctx.moveTo(cx, cy); ctx.lineTo(cx + Math.cos(a) * (r + 6), cy + Math.sin(a) * (r + 6)); ctx.stroke();
        ctx.fillStyle = 'rgba(230,233,240,0.6)'; ctx.font = '22px sans-serif'; ctx.textAlign = 'center';
        ctx.fillText(labels[m], cx, cy - 50);
      }
    }

    var DRAW = {
      bars: drawBars, mirror: drawMirror, led: drawLed, dots: drawDots, scope: drawScope, radial: drawRadial,
      rings: drawRings, milk: drawMilk, tunnel: drawTunnel, stars: drawStars, aurora: drawAurora, fall: drawFall, vu: drawVu,
      lyrics: drawAurora,               // (the words are on the page above it: app.js)
    };

    function frame() {
      if (!running) return;
      if (mode === 'dim') { drawDim(); raf = root.setTimeout(frame, 1000); return; }
      sample();
      (DRAW[mode] || drawBars)();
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
