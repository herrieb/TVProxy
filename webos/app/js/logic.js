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
    if (/^NL\s*[:|]/i.test(n) || /^netherland/i.test(grp)) return 'nl';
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
    return home.concat((r.sources || []).filter(function (s) { return s.where === 'server'; }));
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

  var L = { clockText: clockText, weatherKind: weatherKind, episodeCode: episodeCode, nextEpisode: nextEpisode, cleanName: cleanName, groupChannels: groupChannels, pick: pick, search: search, dedupe: dedupe, origin: origin,
    orderedSources: orderedSources, homeSkipUrl: homeSkipUrl, filePath: filePath, resumeAt: resumeAt, plannedFor: plannedFor,
    seekTarget: seekTarget, seekByte: seekByte, recSize: recSize,
    orderFavourites: orderFavourites, addWatch: addWatch, watchScore: watchScore, orderKey: orderKey };
  if (typeof module !== 'undefined' && module.exports) module.exports = L; else root.Logic = L;
})(this);
