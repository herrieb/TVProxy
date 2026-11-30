/* Logic without a screen, shared by the app and the tests (node): channel
   grouping (the same rules as the Android and desktop apps), search, the order
   of recording sources, jump-point URLs. Chrome 79: no "?." or "??". */
(function (root) {
  'use strict';
  var QUALITY = /\s*(\b(FHD|UHD|4K|HD|SD|HEVC|H\.?265|50FPS|RAW)\b|\(.*?\))+\s*$/i;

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
      var q = g.variants.filter(function (c) { return (c.quality || '').toUpperCase() === quality.toUpperCase(); })[0];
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

  var L = { cleanName: cleanName, groupChannels: groupChannels, pick: pick, search: search, dedupe: dedupe, origin: origin,
    orderedSources: orderedSources, homeSkipUrl: homeSkipUrl, filePath: filePath, resumeAt: resumeAt, plannedFor: plannedFor,
    seekTarget: seekTarget, seekByte: seekByte, recSize: recSize };
  if (typeof module !== 'undefined' && module.exports) module.exports = L; else root.Logic = L;
})(this);
