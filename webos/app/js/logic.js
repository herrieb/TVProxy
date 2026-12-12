/* Logic without a screen, shared by the app and the tests (node): channel
   grouping (the same rules as the Android and desktop apps), search, the order
   of recording sources, jump-point URLs. Chrome 79: no "?." or "??". */
(function (root) {
  'use strict';
  var QUALITY = /\s*(\b(FHD|UHD|4K|HD|SD|HEVC|H\.?265|50FPS|60FPS|P50|P60|RAW)\b|\(.*?\)|\[.*?\])+\s*$/i;

  // 0 is the best rank (FHD), so not "|| 9": that would put FHD last
  function rank(c) { return typeof c.quality_rank === 'number' ? c.quality_rank : 9; }

  function cleanName(n) { var c = String(n).replace(QUALITY, '').trim(); return c || String(n); }

  /** "NL: ESPN 1" once, with its FHD/HD/SD/4K variants (best first). */
  function groupChannels(list) {
    var map = {}, order = [];
    list.forEach(function (c) {
      var key = (c.base_name || cleanName(c.name)).toLowerCase() + '|' + (c.group || 'Other');
      if (!map[key]) { map[key] = []; order.push(key); }
      map[key].push(c);
    });
    return order.map(function (key) {
      var v = map[key].slice().sort(function (a, b) { return (rank(a) - rank(b)) || (a.number - b.number); });
      return {
        key: key, name: cleanName(v[0].name), number: Math.min.apply(null, v.map(function (c) { return c.number; })),
        group: v[0].group || 'Other', logo: (v.filter(function (c) { return c.logo; })[0] || {}).logo || '',
        favorite: v.some(function (c) { return c.favorite; }), variants: v, ids: v.map(function (c) { return c.id; }),
        source: v[0].source || 'local', sourceName: v[0].source_name || '',     // 1.34: a partner server's channel
      };
    }).sort(function (a, b) { return a.number - b.number; });
  }

  /** The variant to play: "auto" = the best one, else the asked quality when there is one. */
  function pick(g, quality) {
    if (quality && quality !== 'auto') {
      // "FHD 50" (50 frames/s) counts as FHD
      var q = g.variants.filter(function (c) { return (c.quality || '').toUpperCase().split(' ')[0] === quality.toUpperCase(); })[0];
      if (q) return q;
    }
    return g.variants[0];
  }

  function search(groups, q) {
    var t = String(q || '').trim().toLowerCase();
    if (!t) return groups;
    if (/^\d+$/.test(t)) return groups.filter(function (g) { return g.number === Number(t) || g.name.toLowerCase().indexOf(t) >= 0; });
    return groups.filter(function (g) {
      return g.name.toLowerCase().indexOf(t) >= 0 || g.group.toLowerCase().indexOf(t) >= 0 ||
        g.variants.some(function (v) { return v.name.toLowerCase().indexOf(t) >= 0; });
    });
  }

  /** Programmes of all quality variants of a channel, once each, in time order. */
  function dedupe(items) {
    var seen = {};
    return items.filter(function (p) { var k = Math.round(p.start) + '|' + p.title; if (seen[k]) return false; seen[k] = true; return true; })
      .sort(function (a, b) { return a.start - b.start; });
  }

  // --- favourites: the most watched first, then NL and TR in the order of a Dutch / Turkish remote ---

  // NL: the order of KPN Digitenne (1 NPO 1 ... 10 RTL 8), then RTL Z, SBS9 and the sports channels.
  var NL_ORDER = ['npo1', 'npo2', 'npo3', 'rtl4', 'rtl5', 'sbs6', 'rtl7', 'net5', 'veronica', 'rtl8', 'rtlz', 'sbs9',
    'npopolitiekennieuws', 'npo1extra', 'npo2extra', 'espn', 'espn1', 'espn2', 'espn3', 'espn4', 'ziggosport', 'ziggosport1',
    'ziggosport2', 'ziggosport3', 'ziggosport4', 'ziggosport5', 'ziggosport6', 'viaplay', 'viaplaytv'];
  // TR: no fixed numbering; the usual order of the big national channels, then news and sports.
  var TR_ORDER = ['trt1', 'atv', 'showtv', 'startv', 'kanald', 'now', 'nowtv', 'foxtv', 'tv8', 'kanal7', 'beyaztv', 'teve2', 'tv360',
    'trthaber', 'cnnturk', 'ntv', 'haberturk', 'trtspor', 'trtsporyildiz', 'aspor', 'beinsports1', 'beinsports2', 'beinsports3',
    'beinsports4', 'beinsports5', 'beinsportsmax1', 'beinsportsmax2', 'ssport', 'ssport2', 'tivibuspor', 'tivibuspor1', 'tivibuspor2'];
  var HALF_LIFE = 14 * 86400;

  function plain(t) {
    t = String(t || '').toLowerCase();
    if (t.normalize) t = t.normalize('NFD').replace(/[\u0300-\u036f]/g, '');
    return t.replace(/ı/g, 'i');
  }
  /** "NL: NPO 1 HD" -> "npo1", "TR: Show TV" -> "showtv". */
  function orderKey(name) { return plain(cleanName(name)).replace(/^(nl|tr|be|uk)\s*[:|]\s*/, '').replace(/[^a-z0-9]/g, ''); }
  function countryOf(g) {
    var n = String(g.name || ''), grp = String(g.group || '');
    if (/^NL\s*[:|]/i.test(n) || /^(netherland|nederland)/i.test(grp)) return 'nl';
    if (/^TR\s*[:|]/i.test(n) || /^t(ü|u)rk/i.test(grp)) return 'tr';
    return '';
  }

  /** Watch time with a 14-day half-life, so the top follows what is watched lately. */
  function watchScore(watch, key, at) {
    var w = watch && watch[key];
    return w ? w.s * Math.pow(0.5, Math.max(0, at - w.at) / HALF_LIFE) : 0;
  }
  function addWatch(watch, key, seconds, at) {
    watch[key] = { s: watchScore(watch, key, at) + seconds, at: at };
    return watch;
  }

  /** The profile's last played channels and stations, newest first ({kind:'live'|'radio', id, at}), at most 12. */
  function addRecent(list, kind, id, at) {
    var out = (list || []).filter(function (x) { return !(x.kind === kind && String(x.id) === String(id)); });
    out.unshift({ kind: kind, id: id, at: at });
    return out.slice(0, 12);
  }
  /** "Good morning" (5-12), "Good afternoon" (12-18), "Good evening" (18-24), "Good night" (0-5). */
  function greeting(hour) {
    return hour < 5 ? 'Good night' : hour < 12 ? 'Good morning' : hour < 18 ? 'Good afternoon' : 'Good evening';
  }

  /** The favourites in order, as sections: most watched (5, at least 5 min), Nederland, Türkiye, other. */
  function orderFavourites(favs, watch, at) {
    var top = favs.filter(function (g) { return watchScore(watch, g.key, at) >= 300; })
      .sort(function (a, b) { return watchScore(watch, b.key, at) - watchScore(watch, a.key, at); }).slice(0, 5);
    var rest = favs.filter(function (g) { return top.indexOf(g) < 0; });
    function byOrder(list, order) {
      return list.slice().sort(function (a, b) {
        var ia = order.indexOf(orderKey(a.name)), ib = order.indexOf(orderKey(b.name));
        if (ia < 0) ia = 9999; if (ib < 0) ib = 9999;
        return (ia - ib) || (a.number - b.number);
      });
    }
    var out = [];
    if (top.length) out.push({ title: 'Most watched', items: top });
    var nl = byOrder(rest.filter(function (g) { return countryOf(g) === 'nl'; }), NL_ORDER);
    var tr = byOrder(rest.filter(function (g) { return countryOf(g) === 'tr'; }), TR_ORDER);
    var other = rest.filter(function (g) { return !countryOf(g); }).sort(function (a, b) { return a.number - b.number; });
    if (nl.length) out.push({ title: 'Nederland', items: nl });
    if (tr.length) out.push({ title: 'Türkiye', items: tr });
    if (other.length) out.push({ title: 'Other', items: other });
    return out;
  }

  function origin(u) { var m = /^(https?:\/\/[^/]+)/.exec(u || ''); return m ? m[1] : null; }

  /** Sources in the order to try: srv01 (home) when it answers, then the server. */
  function orderedSources(r, homeOk) {
    var home = (r.sources || []).filter(function (s) { return s.where === 'home' && homeOk[origin(s.url)] === true; });
    // a recording made on the partner server (where "partner"): through /media-link like a server copy
    return home.concat((r.sources || []).filter(function (s) { return s.where === 'server' || s.where === 'partner'; }));
  }

  /** The URL of a home source starting at a jump point (/files/ -> /skip/N/). */
  function homeSkipUrl(url, byte) { return byte > 0 ? url.replace('/files/', '/skip/' + byte + '/') : url; }

  /** The App API path of a server copy, from a jump point. */
  function filePath(id, byte) { return '/recordings/' + id + '/file' + (byte > 0 ? '?skip=' + byte : ''); }

  /** A seek target: the position plus the steps, kept inside the recording (not the last 5 s). */
  function seekTarget(pos, delta, dur) {
    var t = pos + delta;
    if (dur > 0) t = Math.min(t, Math.max(0, dur - 5));
    return Math.max(0, t);
  }

  /** The byte to start a recording file at for second t (the average bit rate, whole 188-byte TS packets). */
  function seekByte(t, dur, size) {
    if (!(dur > 0) || !(size > 0) || t <= 0) return 0;
    var b = Math.floor(Math.min(1, t / dur) * size / 188) * 188;
    return Math.min(b, Math.max(0, size - 188 * 1000));
  }

  /** The size of a recording from any of its sources. */
  function recSize(r) {
    var s = (r.sources || []).filter(function (x) { return x.size > 0; })[0];
    return s ? s.size : 0;
  }

  /** Watched to the end: the video ended, or 95 % of it (rate after watching). */
  function finished(pos, dur, ended) { return !!ended || (dur > 0 && pos >= dur * 0.95); }
  function resumeAt(r) { var p = r.progress; return p && !p.watched && p.position_s > 30 ? p.position_s : null; }

  /** Upcoming recordings that cover programme p on one of the channel ids. */
  function plannedFor(upcoming, ids, p) {
    return (upcoming || []).filter(function (u) {
      if (!u.start) return false;
      var end = u.end || u.start + 3600;
      return (u.channel_id === null || u.channel_id === undefined || ids.indexOf(u.channel_id) >= 0) && u.start < p.end && end > p.start &&
        (u.channel_id !== null && u.channel_id !== undefined || u.title.toLowerCase().indexOf(p.title.toLowerCase()) >= 0);
    })[0] || null;
  }

  /** The weather picture for a WMO weather code (Open-Meteo). */
  function weatherKind(code) {
    var c = Number(code);
    if (c === 0) return 'sun';
    if (c === 1 || c === 2) return 'partly';
    if (c === 3) return 'cloud';
    if (c === 45 || c === 48) return 'fog';
    if ((c >= 71 && c <= 77) || c === 85 || c === 86) return 'snow';
    if (c >= 95) return 'thunder';
    if ((c >= 51 && c <= 67) || (c >= 80 && c <= 82)) return 'rain';
    return 'cloud';
  }

  /** "S01E03" */
  function episodeCode(ep) { var p2 = function (n) { return (n < 10 ? '0' : '') + n; }; return 'S' + p2(ep.season) + 'E' + p2(ep.episode); }

  /** The episode after epId in a show (the next one in the season, else the first of the next season); null at the end. */
  function nextEpisode(show, epId) {
    var all = [];
    (show.seasons || []).forEach(function (s) { (s.episodes || []).forEach(function (e) { all.push(e); }); });
    for (var i = 0; i < all.length; i++) if (all[i].id === epId) return all[i + 1] || null;
    return null;
  }

  /** The clock: "21:34" (24 h, the TV's local time). */
  function clockText(d) { var p2 = function (n) { return (n < 10 ? '0' : '') + n; }; return p2(d.getHours()) + ':' + p2(d.getMinutes()); }

  // --- equal volume (Web Audio on the <video>): the compressor per mode; null = Off (no graph) ---------------------
  // Chromium's DynamicsCompressorNode applies its own makeup gain (more for a lower threshold / higher
  // ratio), so the gain after it only trims: Night ends with quieter peaks than Even.
  var EQ_MODES = ['off', 'even', 'night'];
  var EQ_PARAMS = {
    even: { threshold: -24, knee: 12, ratio: 4, attack: 0.01, release: 0.25, gain: 1.0 },
    night: { threshold: -36, knee: 6, ratio: 12, attack: 0.003, release: 0.25, gain: 0.9 },
  };
  function eqParams(mode) { return EQ_PARAMS[mode] || null; }
  function eqLabel(mode) { return mode === 'even' ? 'Even' : mode === 'night' ? 'Night' : 'Off'; }
  /** Safety check, called every dtMs: 'ok' once sound reaches the analyser; 'fail' after 6 s of playing in silence. */
  var EQ_SILENT_MS = 6000, EQ_MIN_LEVEL = 0.004;
  function eqCheck(st, dtMs, playing, level) {
    if (level > EQ_MIN_LEVEL) return 'ok';
    if (playing) st.playedMs = (st.playedMs || 0) + dtMs;
    return st.playedMs >= EQ_SILENT_MS ? 'fail' : 'wait';
  }

  // --- subtitle settings (stored on the device) ------------------------------------------------------------------
  var SUB_LANGS = ['nl', 'en', 'tr'];
  var SUB_SIZES = [['small', 'Small'], ['normal', 'Normal'], ['large', 'Large'], ['xl', 'Extra large']];
  var SUB_STYLES = [['box', 'White on dark box'], ['shadow', 'White with shadow'], ['yellow', 'Yellow with shadow']];
  var SUB_POSITIONS = [['bottom', 'Bottom'], ['higher', 'Slightly higher']];
  function has(list, v) { for (var i = 0; i < list.length; i++) if (list[i][0] === v) return true; return false; }
  /** Stored settings, completed; legacyLang = the language remembered before 1.16 ('off', 'nl', …). */
  function subSettings(stored, legacyLang) {
    var s = stored || {};
    var order = (s.order || []).filter(function (l) { return SUB_LANGS.indexOf(l) >= 0; });
    if (!stored && legacyLang && SUB_LANGS.indexOf(legacyLang) >= 0) order = [legacyLang];
    SUB_LANGS.forEach(function (l) { if (order.indexOf(l) < 0) order.push(l); });
    return {
      order: order,
      off: typeof s.off === 'boolean' ? s.off : !(legacyLang && legacyLang !== 'off'),
      size: has(SUB_SIZES, s.size) ? s.size : 'normal',
      style: has(SUB_STYLES, s.style) ? s.style : 'box',
      pos: has(SUB_POSITIONS, s.pos) ? s.pos : 'bottom',
    };
  }
  /** The language first in the order, the others after it in their old order. */
  function subFirst(order, lang) { return [lang].concat(order.filter(function (l) { return l !== lang; })); }
  /** The subtitle to switch on by itself: the first language of the order that this film has; null when off. */
  function subPick(items, s) {
    if (!s || s.off) return null;
    for (var i = 0; i < s.order.length; i++) {
      for (var j = 0; j < (items || []).length; j++) if (items[j].lang === s.order[i]) return items[j];
    }
    return null;
  }
  /** Classes on the <video> that style ::cue (css/app.css). */
  function subClasses(s) { return 'subs-' + s.size + ' subs-' + s.style; }
  /** VTTCue.line: 'auto' = the bottom line; -3 = two lines higher. */
  function cueLine(s) { return s.pos === 'higher' ? -3 : 'auto'; }

  /** WebVTT for a video whose clock starts at `offset` seconds of the film (a film restarted at a position, its
   * sound converted on the server): every cue `offset` earlier; cues that ended before it are left out. */
  function shiftVtt(text, offset) {
    if (!(offset > 0)) return text;
    var T = /(\d{2,}):(\d{2}):(\d{2})\.(\d{3})/g;
    function sec(m) { var p = /(\d{2,}):(\d{2}):(\d{2})\.(\d{3})/.exec(m); return +p[1] * 3600 + +p[2] * 60 + +p[3] + +p[4] / 1000; }
    function fmt(t) {
      var ms = Math.round(Math.max(0, t) * 1000), h = Math.floor(ms / 3600000), m = Math.floor(ms / 60000) % 60, s = Math.floor(ms / 1000) % 60;
      function z(n, w) { n = String(n); while (n.length < w) n = '0' + n; return n; }
      return z(h, 2) + ':' + z(m, 2) + ':' + z(s, 2) + '.' + z(ms % 1000, 3);
    }
    var blocks = text.replace(/\r\n/g, '\n').split(/\n\s*\n/), out = [];
    blocks.forEach(function (b) {
      var lines = b.split('\n'), i = -1;
      for (var k = 0; k < lines.length; k++) if (lines[k].indexOf('-->') >= 0) { i = k; break; }
      if (i < 0) { out.push(b); return; }                                  // the header, notes
      var times = lines[i].match(T);
      if (!times || times.length < 2 || sec(times[1]) - offset <= 0) return; // over before the video starts
      var j = 0;
      lines[i] = lines[i].replace(T, function (m) { return j++ < 2 ? fmt(sec(m) - offset) : m; });
      out.push(lines.join('\n'));
    });
    return out.join('\n\n');
  }

  /** The song playing at stream second `t`: the last title change at or before it ({title, at_s, exact}; null
   * before the first, or when that title is empty: news, adverts). */
  function songAt(songs, t) {
    var cur = null;
    for (var i = 0; i < (songs || []).length; i++) if (songs[i].at_s <= t + 0.01) cur = songs[i]; else break;
    return cur && cur.title ? cur : null;
  }
  /** The timed lyric line sung `s` seconds into the song (-1: before the first). */
  function lyricLine(lines, s) {
    var k = -1;
    for (var i = 0; i < (lines || []).length; i++) if (lines[i][0] <= s) k = i; else break;
    return k;
  }

  /** Viewing per channel per hour of the day (local), for "Usually on now": {key: {h: [24 decayed seconds], at}}.
   * The hour before and after count half (a habit is not to the minute). */
  var HOUR_HALF_LIFE = 21 * 86400;
  function addHourWatch(hours, key, seconds, at) {
    var e = hours[key] || { h: [], at: at }, k = Math.pow(0.5, Math.max(0, at - e.at) / HOUR_HALF_LIFE);
    for (var i = 0; i < 24; i++) e.h[i] = (e.h[i] || 0) * k;
    var hr = new Date(at * 1000).getHours();
    e.h[hr] += seconds;
    e.at = at;
    hours[key] = e;
    return hours;
  }
  /** The channels usually watched at this hour (at least 20 minutes, weighted), best first, at most `max`. */
  function usualNow(hours, at, max) {
    var hr = new Date(at * 1000).getHours(), out = [];
    Object.keys(hours || {}).forEach(function (key) {
      var e = hours[key], k = Math.pow(0.5, Math.max(0, at - e.at) / HOUR_HALF_LIFE);
      var s = ((e.h[hr] || 0) + 0.5 * ((e.h[(hr + 23) % 24] || 0) + (e.h[(hr + 1) % 24] || 0))) * k;
      if (s >= 1200) out.push({ key: key, score: s });
    });
    out.sort(function (a, b) { return b.score - a.score; });
    return out.slice(0, max || 8).map(function (x) { return x.key; });
  }
  /** The ad break (app/adskip.py) playing at second t of a recording, if any; not in its last 3 seconds. */
  function adAt(ads, t) {
    for (var i = 0; i < (ads || []).length; i++) {
      var a = ads[i];
      if (t >= a.start_s && t < a.end_s - 3) return a;
    }
    return null;
  }

  /** Sport: the table as it is shown. With the live matches (live true): as the server sends it. Without (the
   *  scores are hidden): the live results taken out again, the places as they were (rank + move). */
  function tableAsShown(rows, live) {
    if (live) return rows;
    var zones = rows.slice().sort(function (a, b) { return a.rank - b.rank; }).map(function (r) { return r.zone; });   // the zones go with the place
    return rows.map(function (r) {
      var o = {}; for (var k in r) o[k] = r[k];
      if (r.live) {
        var g = String(r.live.score || '').split('-'), gf = +g[0] || 0, ga = +g[1] || 0, res = r.live.result;
        o.played -= 1; o.gf -= gf; o.ga -= ga;
        if (res === 'W') { o.won -= 1; o.points -= 3; } else if (res === 'D') { o.drawn -= 1; o.points -= 1; } else o.lost -= 1;
        o.live = null;
      }
      o.rank = r.rank + (r.move || 0); o.move = 0; o.gd = o.gf - o.ga;
      return o;
    }).sort(function (a, b) { return a.rank - b.rank; }).map(function (o, i) { o.zone = zones[i] || null; return o; });
  }
  /** Sport: the starting eleven in lines, from the keeper to the attack: '4-3-3' -> [[GK], [4], [3], [3]]. */
  function formationRows(formation, starters) {
    var ps = (starters || []).slice().sort(function (a, b) { return (a.place || 99) - (b.place || 99); });
    if (!ps.length) return [];
    var nums = String(formation || '').split('-').map(Number).filter(function (n) { return n > 0; });
    var total = nums.reduce(function (a, b) { return a + b; }, 0);
    if (total !== ps.length - 1) nums = [4, 4, 2].slice(0);
    var out = [[ps[0]]], i = 1;
    nums.forEach(function (n) { if (i < ps.length) { out.push(ps.slice(i, i + n)); i += n; } });
    if (i < ps.length) out.push(ps.slice(i));
    return out;
  }

  /** Sport, my teams: the list with item i moved one place up (dir -1) or down (+1); a copy, the same list at the ends. */
  function moveItem(list, i, dir) {
    var out = (list || []).slice(), j = i + dir;
    if (i < 0 || i >= out.length || j < 0 || j >= out.length) return out;
    var x = out[i]; out[i] = out[j]; out[j] = x;
    return out;
  }
  /** Sport: the matches of a followed team ("mine") first, the rest in the server's order. */
  function mineFirst(matches) {
    var ms = matches || [];
    return ms.filter(function (m) { return m.mine; }).concat(ms.filter(function (m) { return !m.mine; }));
  }
  /** Sport: is the score of this match hidden? Before kickoff there is none; a recorded match not watched yet
   *  (spoiler) is hidden whatever "Show scores" says. */
  function scoreHidden(m, showScores) { return !!m && m.state !== 'pre' && (!showScores || !!m.spoiler); }

  // --- 1.32: the match info panel and the second screen ---------------------------------------------------------
  /** The match on a channel now: one of the channel's ids (all its variants) is a channel of the match, that
   *  programme is on at t and the kickoff is within it. A live match first, then the kickoff closest to t. */
  function matchForChannel(leagues, ids, t) {
    var best = null, bestScore = Infinity;
    (leagues || []).forEach(function (lg) {
      (lg.matches || []).forEach(function (m) {
        (m.channels || []).forEach(function (c) {
          if ((ids || []).indexOf(c.channel_id) < 0) return;
          var ok = c.start && c.end ? c.start <= t && c.end > t && m.kickoff >= c.start - 900 && m.kickoff < c.end : m.state === 'in';
          if (!ok || m.state === 'post' && m.kickoff + 3 * 3600 < t) return;
          var score = (m.state === 'in' ? 0 : 1e6) + Math.abs(t - m.kickoff);
          if (score < bestScore) { bestScore = score; best = m; }
        });
      });
    });
    return best;
  }
  /** The other matches being played now (state "in"), the ones with a channel first. */
  function liveOthers(leagues, exceptId) {
    var out = [];
    (leagues || []).forEach(function (lg) { (lg.matches || []).forEach(function (m) { if (m.state === 'in' && String(m.id) !== String(exceptId)) out.push(m); }); });
    return out.filter(function (m) { return (m.channels || []).length; }).concat(out.filter(function (m) { return !(m.channels || []).length; }));
  }
  /** Split screen layouts; the key cycles them in this order. */
  var SPLIT_LAYOUTS = ['side', 'pip-br', 'pip-bl', 'pip-tl', 'pip-tr', 'big', 'stack'];
  function nextLayout(l) { return SPLIT_LAYOUTS[(SPLIT_LAYOUTS.indexOf(l) + 1) % SPLIT_LAYOUTS.length]; }
  function fit(x, y, w, h) { var vw = Math.min(w, h * 16 / 9), vh = vw * 9 / 16; return { left: Math.round(x + (w - vw) / 2), top: Math.round(y + (h - vh) / 2), width: Math.round(vw), height: Math.round(vh) }; }
  /** Where the two videos go in a W x H stage: [rect of video 0, rect of video 1]. big = the index of the big one
   *  (pip, big + small) or the left/top one (side by side, stacked). */
  function splitRects(layout, big, W, H) {
    var a, b, m = 32;
    if (layout === 'side') { a = fit(0, 0, W / 2, H); b = fit(W / 2, 0, W / 2, H); }
    else if (layout === 'stack') { a = fit(0, 0, W, H / 2); b = fit(0, H / 2, W, H / 2); }
    else if (layout === 'big') { var bw = Math.round(W * 0.7); a = fit(0, 0, bw, H); b = fit(bw + 16, 0, W - bw - 16, H); }
    else {
      a = fit(0, 0, W, H);
      var sw = Math.round(W * 0.28), sh = Math.round(sw * 9 / 16), c = layout.slice(4) || 'br';
      b = { left: c.charAt(1) === 'l' ? a.left + m : a.left + a.width - sw - m, top: c.charAt(0) === 't' ? a.top + m : a.top + a.height - sh - m, width: sw, height: sh };
    }
    var out = [null, null]; out[big ? 1 : 0] = a; out[big ? 0 : 1] = b;
    return out;
  }
  /** Is video i the small one (pip, big + small)? */
  function isSmall(layout, big, i) { return (layout.indexOf('pip') === 0 || layout === 'big') && i !== big; }
  /** The sound: "1" or "2" (only that screen), "both" (the selected one at 100 %, the other at 40 %). */
  function splitAudio(sound, sel) {
    if (sound === 'both') return [{ muted: false, volume: sel === 0 ? 1 : 0.4 }, { muted: false, volume: sel === 1 ? 1 : 0.4 }];
    var on = sound === '2' ? 1 : 0;
    return [{ muted: on !== 0, volume: 1 }, { muted: on !== 1, volume: 1 }];
  }
  /** The backdrop that can be shown: the views that need a match fall back to the theme without one. */
  var BACKDROPS = ['black', 'theme', 'blur', 'clubs', 'score', 'info'];
  function backdropKind(kind, hasMatch) {
    if (BACKDROPS.indexOf(kind) < 0) return 'theme';
    if ((kind === 'clubs' || kind === 'score' || kind === 'info') && !hasMatch) return 'theme';
    return kind;
  }

  /** May a second live channel be opened (docs/API_SPLIT.md 4)? GET /streams/status and the channel's ids:
   *  "single" (one stream from the provider: no split screen), "shared" (that channel is open already),
   *  "free" (a slot is free), "busy" (all in use). */
  function splitCheck(st, ids) {
    if (!st || !(st.total >= 2)) return 'single';
    if ((st.uses || []).some(function (u) { return (ids || []).indexOf(u.channel_id) >= 0; })) return 'shared';
    return st.free >= 1 ? 'free' : 'busy';
  }

  // --- 1.34: two servers (docs/PARTNER.md, docs/API_SPLIT.md 7): every source has its own stream slots ---------------

  /** The sources of /streams/status; an older server (no `sources`): one local source from the top-level numbers. */
  function streamSources(st) {
    if (!st) return [];
    if (st.sources && st.sources.length) return st.sources;
    return [{ source: 'local', name: '', reachable: true, total: st.total || 0, in_use: st.in_use || 0, free: st.free || 0, uses: st.uses || [], legacy: true }];
  }
  function sourceOf(g) { return (g && g.source) || 'local'; }
  function useOf(src, g) {
    return g ? (src.uses || []).filter(function (u) { return g.ids.indexOf(u.channel_id) >= 0; })[0] || null : null;
  }
  /** The free slots of source `src` when the screens `keep` stay on and `leave` goes: a kept channel the server does
   *  not list yet (just started) takes one; the channel left frees one when only this TV watches it live. */
  function freeOf(src, keep, leave) {
    if (src.reachable === false) return 0;
    var f = src.free || 0;
    (keep || []).forEach(function (k) { if (k && sourceOf(k) === src.source && !useOf(src, k)) f--; });
    var u = leave && sourceOf(leave) === src.source ? useOf(src, leave) : null;
    if (u && u.kind !== 'recording' && (u.viewers || 1) <= 1 && !(keep || []).some(function (k) { return k && k.key === leave.key; })) f++;
    return Math.max(0, f);
  }
  /** May channel group g be opened next to the screens `keep` (instead of `leave`)? {ok, why, source, name, uses}:
   *  why "free" (a slot of its own server), "shared" (that channel plays already), "current" (it is the one being
   *  replaced), "same" (on the other screen), "single" (one stream in all: no split screen), "unreachable"
   *  (its server does not answer), "unknown" (its server is not in the status), "busy" (its server's slots are taken). */
  function channelAvail(st, g, keep, leave) {
    var srcs = streamSources(st), s = sourceOf(g);
    var src = srcs.filter(function (x) { return x.source === s; })[0] || null;
    var r = { ok: false, why: 'busy', source: s, name: src ? src.name || '' : (g && g.sourceName) || '', uses: src ? src.uses || [] : [], many: srcs.length > 1 };
    if (leave && g && leave.key === g.key) { r.ok = true; r.why = 'current'; return r; }
    if ((keep || []).some(function (k) { return k && g && k.key === g.key; })) { r.why = 'same'; return r; }
    var total = srcs.reduce(function (n, x) { return n + (x.reachable === false ? 0 : x.total || 0); }, 0);
    // 1.35: screen 1 a recording (keep empty): it uses no stream, so one stream is enough for the live one
    var kept = (keep || []).filter(function (k) { return !!k; }).length;
    if (!st || (total < 2 && !leave && kept)) { r.why = 'single'; return r; }
    if (!src) { r.why = 'unknown'; return r; }
    if (src.reachable === false) { r.why = 'unreachable'; return r; }
    if (useOf(src, g)) { r.ok = true; r.why = 'shared'; return r; }
    if (freeOf(src, keep, leave) >= 1) { r.ok = true; r.why = 'free'; return r; }
    return r;
  }
  /** "Free now" per server, the most free first: [{source, name, free}]. */
  function freeNow(st, keep) {
    return streamSources(st).map(function (src, i) { return { source: src.source, name: src.name || '', free: freeOf(src, keep, null), i: i }; })
      .sort(function (a, b) { return (b.free - a.free) || (a.i - b.i); })
      .map(function (x) { return { source: x.source, name: x.name, free: x.free }; });
  }
  /** 1.35: no stream free on any server for a new channel next to `keep` (the picker then offers the recordings). */
  function noFreeStream(st, keep) {
    var f = st ? freeNow(st, keep) : [];
    return f.length > 0 && f.every(function (x) { return !(x.free >= 1); });
  }

  // --- 1.35: a recording as a screen of the split screen (from disk: no provider stream) -------------------------------
  function foldText(t) {
    t = String(t || '').toLowerCase();
    return t.normalize ? t.normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/\u0131/g, 'i') : t;
  }
  /** The match of the day a recording shows: kickoff inside the recording (or up to 30 min before), on its channel or
   *  with a team in its title. */
  function recMatch(leagues, r) {
    var title = foldText(r.title), found = null;
    (leagues || []).forEach(function (lg) {
      (lg.matches || []).forEach(function (m) {
        if (found || !m.kickoff || !r.start || m.kickoff < r.start - 1800 || m.kickoff > (r.end || r.start + 4 * 3600)) return;
        var onCh = (m.channels || []).some(function (c) { return (r.channel && c.name === r.channel) || (r.channel_id && c.channel_id === r.channel_id); });
        var named = [m.home, m.away].some(function (tm) {
          return tm && [tm.name, tm.short].some(function (n) { return n && n.length > 2 && title.indexOf(foldText(n)) >= 0; });
        });
        if (onCh || named) found = m;
      });
    });
    return found;
  }
  /** The recordings to choose as a screen: the ones being recorded (from /upcoming, state "recording") and the
   *  finished ones of the library that can play (a server, partner or home copy); matches of today first, then the
   *  most recent. [{id, rec, live, today, match}]; `max` entries (30). */
  function splitRecordings(library, upcoming, leagues, t, max) {
    var d = new Date(t * 1000); d.setHours(0, 0, 0, 0);
    var midnight = d.getTime() / 1000, seen = {}, out = [];
    (upcoming || []).forEach(function (u) {
      if (u.state !== 'recording' || !u.id || seen[u.id]) return;
      seen[u.id] = true;
      out.push({ id: u.id, live: true, rec: { id: u.id, title: u.title, channel: u.channel, channel_id: u.channel_id, start: u.start, end: u.end, source: u.source || 'local', sources: [] } });
    });
    (library || []).forEach(function (r) {
      if (!r || r.film || r.vod || seen[r.id] || !(r.sources || []).length) return;
      seen[r.id] = true;
      out.push({ id: r.id, live: false, rec: r });
    });
    out.forEach(function (e, i) {
      e.i = i;
      e.today = (e.rec.start || 0) >= midnight;
      e.match = recMatch(leagues, e.rec);
    });
    out.sort(function (a, b) {
      var am = a.today && a.match ? 0 : 1, bm = b.today && b.match ? 0 : 1;
      return (am - bm) || ((b.rec.start || 0) - (a.rec.start || 0)) || (a.i - b.i);
    });
    return out.slice(0, max || 30).map(function (e) { return { id: e.id, live: e.live, today: e.today, match: e.match, rec: e.rec }; });
  }
  /** Seeking in a recording that is being recorded: the moment (unix time) `delta` from `at`, kept between its
   *  start and now; null = live (within 8 s of now). */
  function recLiveTarget(at, delta, start, t) {
    var x = Math.max(start || 0, Math.min(t, at + delta));
    return x >= t - 8 ? null : x;
  }

  /** Partner channels cannot pause live TV (no timeshift on the Pi for them) nor be cast/relayed (docs/PARTNER.md 6). */
  function partnerOnly(g) { return sourceOf(g) === 'partner'; }

  var L = { matchForChannel: matchForChannel, noFreeStream: noFreeStream, recMatch: recMatch, splitRecordings: splitRecordings, recLiveTarget: recLiveTarget, splitCheck: splitCheck, streamSources: streamSources, channelAvail: channelAvail, freeNow: freeNow, partnerOnly: partnerOnly, liveOthers: liveOthers, SPLIT_LAYOUTS: SPLIT_LAYOUTS, nextLayout: nextLayout, splitRects: splitRects, isSmall: isSmall, splitAudio: splitAudio, BACKDROPS: BACKDROPS, backdropKind: backdropKind, fitRect: fit,
    moveItem: moveItem, mineFirst: mineFirst, scoreHidden: scoreHidden, tableAsShown: tableAsShown, formationRows: formationRows, adAt: adAt, shiftVtt: shiftVtt, songAt: songAt, lyricLine: lyricLine, addHourWatch: addHourWatch, usualNow: usualNow, clockText: clockText, weatherKind: weatherKind, episodeCode: episodeCode, nextEpisode: nextEpisode, cleanName: cleanName, groupChannels: groupChannels, pick: pick, search: search, dedupe: dedupe, origin: origin,
    orderedSources: orderedSources, homeSkipUrl: homeSkipUrl, filePath: filePath, resumeAt: resumeAt, finished: finished, plannedFor: plannedFor,
    seekTarget: seekTarget, seekByte: seekByte, recSize: recSize,
    orderFavourites: orderFavourites, addRecent: addRecent, greeting: greeting, addWatch: addWatch, watchScore: watchScore, orderKey: orderKey,
    EQ_MODES: EQ_MODES, eqParams: eqParams, eqLabel: eqLabel, eqCheck: eqCheck,
    SUB_LANGS: SUB_LANGS, SUB_SIZES: SUB_SIZES, SUB_STYLES: SUB_STYLES, SUB_POSITIONS: SUB_POSITIONS,
    subSettings: subSettings, subFirst: subFirst, subPick: subPick, subClasses: subClasses, cueLine: cueLine };
  if (typeof module !== 'undefined' && module.exports) module.exports = L; else root.Logic = L;
})(this);
