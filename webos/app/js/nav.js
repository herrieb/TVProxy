/* Remote control navigation for webOS: arrow keys move the focus to the
   nearest focusable element in that direction, OK presses it, Back goes back.
   Focusable elements carry the class "f". Only elements in the top layer
   (an open dialog, else the page) are candidates. Chrome 79: no "?." or "??".

   Speed: a page is split in zones (data-zone="menu" / "page"); the arrows look only inside
   the zone of the focus, and cross to the next zone (to the element last focused there) when
   nothing is left in that direction. A long list built in pieces (data-lazy, with el._more())
   gets its next piece when the focus comes near its end. The pointer (Magic Remote) moves the
   focus too, and OK / a click shows a short "pressed" state. */
(function () {
  'use strict';
  var KEY = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, ESC: 27, BACKSPACE: 8 };
  var current = null;
  var zoneEl = null;          // the zone the focus is in
  var lastIn = {};            // zone name -> element focused there last

  function layer() {
    var overlays = document.querySelectorAll('#overlay .scrim, #overlay .layer');
    if (overlays.length) return overlays[overlays.length - 1];
    return document.getElementById('app');
  }

  function zoneOf(el) { return el && el.closest ? el.closest('[data-zone]') : null; }

  function candidates(root) {
    var all = (root || layer()).querySelectorAll('.f');
    var out = [];
    for (var i = 0; i < all.length; i++) {
      var r = all[i].getBoundingClientRect();
      if (r.width > 0 && r.height > 0 && all[i].offsetParent !== null) out.push(all[i]);
    }
    return out;
  }

  function focus(el, noScroll) {
    if (current && current !== el) current.classList.remove('focused');
    current = el;
    if (!el) return;
    el.classList.add('focused');
    if (el.tagName === 'INPUT') el.focus(); else if (document.activeElement && document.activeElement.tagName === 'INPUT') document.activeElement.blur();
    if (!noScroll) scrollIntoView(el);
    var z = zoneOf(el);
    if (z) lastIn[z.getAttribute('data-zone')] = el;
    if (z !== zoneEl) {                 // the zone with the focus gets .zone-focus (the menu opens on it)
      if (zoneEl) zoneEl.classList.remove('zone-focus');
      zoneEl = z;
      if (z) z.classList.add('zone-focus');
    }
    moreNear(el);
  }

  /** In a list built in pieces: build the next piece when the focus is near the end. */
  function moreNear(el) {
    var lz = el.closest ? el.closest('[data-lazy]') : null;
    if (!lz || !lz._more) return;
    var fs = lz.querySelectorAll('.f');
    for (var i = fs.length - 1, n = 0; i >= 0 && n < 15; i--, n++) if (fs[i] === el) { lz._more(); return; }
  }

  // keep the focused element inside its scrolling container (no smooth scroll on old engines)
  function scrollIntoView(el) {
    var box = el.parentElement;
    while (box && box !== document.body) {
      var style = window.getComputedStyle(box);
      if (box.classList.contains('scroll') || box.hasAttribute('data-scroll') || style.overflowY === 'auto' ||
          (style.overflowY === 'hidden' && box.scrollHeight > box.clientHeight + 2)) {
        var r = el.getBoundingClientRect(), b = box.getBoundingClientRect();
        if (r.top < b.top + 20) box.scrollTop -= (b.top + 20 - r.top);
        else if (r.bottom > b.bottom - 20) box.scrollTop += (r.bottom - (b.bottom - 20));
        var rx = el.getBoundingClientRect();
        if (rx.left < b.left) box.scrollLeft -= (b.left - rx.left);
        else if (rx.right > b.right) box.scrollLeft += (rx.right - b.right);
        // a row that scrolls sideways inside a list that scrolls down (Today): the list too
        if (box.classList.contains('scroll') || !box.parentElement || !box.parentElement.closest) return;
        var outer = box.parentElement.closest('.scroll');
        if (!outer) return;
        var ro = el.getBoundingClientRect(), bo = outer.getBoundingClientRect();
        if (ro.top < bo.top + 20) outer.scrollTop -= (bo.top + 20 - ro.top);
        else if (ro.bottom > bo.bottom - 20) outer.scrollTop += (ro.bottom - (bo.bottom - 20));
        return;
      }
      box = box.parentElement;
    }
  }

  function visible(el) {
    if (!el || !document.body.contains(el) || el.offsetParent === null) return false;
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  function move(dir) {
    var zone = current && document.body.contains(current) ? zoneOf(current) : null;
    if (zone && !layer().contains(zone)) zone = null;
    var list = candidates(zone);
    if (!list.length) return false;
    if (!current || list.indexOf(current) < 0) { focus(preferred(list)); return true; }
    // inside a scrolling list: first the items of that list (also the ones scrolled out of
    // sight, which then scroll into view); only past its end to the buttons above or below it
    var box = current.closest ? current.closest('.scroll, [data-scroll]') : null;
    var best = null;
    if (box) best = nearest(list.filter(function (el) { return box.contains(el); }), dir);
    if (!best) best = nearest(list, dir);
    if (best) { focus(best); return true; }
    if (zone && (dir === KEY.LEFT || dir === KEY.RIGHT)) return crossZone(zone, dir);
    return false;
  }

  /** Left/right out of a zone: into the zone on that side, where the focus was last. */
  function crossZone(zone, dir) {
    var a = zone.getBoundingClientRect(), zones = layer().querySelectorAll('[data-zone]');
    for (var i = 0; i < zones.length; i++) {
      var z = zones[i];
      if (z === zone || z.contains(zone) || zone.contains(z)) continue;
      var b = z.getBoundingClientRect();
      if (dir === KEY.LEFT ? b.right > a.left + 4 : b.left < a.right - 4) continue;
      var name = z.getAttribute('data-zone'), el = lastIn[name];
      if (el && z.contains(el) && visible(el)) { focus(el); return true; }
      el = z.querySelector('.f.active') || z.querySelector('[data-autofocus].f');
      if (el && visible(el)) { focus(el); return true; }
      var list = candidates(z);
      if (list.length) { focus(nearest(list, dir) || list[0]); return true; }
    }
    return false;
  }

  function nearest(list, dir) {
    var a = current.getBoundingClientRect();
    var ax = a.left + a.width / 2, ay = a.top + a.height / 2;
    var best = null, bestScore = Infinity;
    for (var i = 0; i < list.length; i++) {
      var el = list[i];
      if (el === current) continue;
      var b = el.getBoundingClientRect();
      var bx = b.left + b.width / 2, by = b.top + b.height / 2;
      var dx = bx - ax, dy = by - ay, main, cross;
      if (dir === KEY.LEFT) { if (b.right > a.left + 4) continue; main = -dx; cross = Math.abs(dy); }
      else if (dir === KEY.RIGHT) { if (b.left < a.right - 4) continue; main = dx; cross = Math.abs(dy); }
      else if (dir === KEY.UP) { if (b.bottom > a.top + 4) continue; main = -dy; cross = Math.abs(dx); }
      else { if (b.top < a.bottom - 4) continue; main = dy; cross = Math.abs(dx); }
      var score = main + cross * 2.5;
      if (score < bestScore) { bestScore = score; best = el; }
    }
    return best;
  }

  function preferred(list) {
    for (var i = 0; i < list.length; i++) if (list[i].hasAttribute('data-autofocus')) return list[i];
    return list[0];
  }

  function pressed(el) {
    el.classList.add('pressed');
    setTimeout(function () { el.classList.remove('pressed'); }, 180);
  }

  // the pointer (Magic Remote): moving it over a button focuses it (without scrolling the list);
  // mousemove, not mouseover, so a redraw under a resting pointer does not steal the focus
  document.addEventListener('mousemove', function (e) {
    var t = e.target && e.target.closest ? e.target.closest('.f') : null;
    if (t && t !== current && layer().contains(t)) focus(t, true);
  });
  document.addEventListener('mousedown', function (e) {
    var t = e.target && e.target.closest ? e.target.closest('.f') : null;
    if (t) pressed(t);
  });
  // the pointer's wheel scrolls a list built in pieces: build more near its end
  document.addEventListener('scroll', function (e) {
    var box = e.target;
    if (!box || !box.querySelector) return;
    var lz = box.hasAttribute && box.hasAttribute('data-lazy') ? box : box.querySelector('[data-lazy]');
    if (lz && lz._more && box.scrollTop + box.clientHeight > box.scrollHeight - 600) lz._more();
  }, true);

  window.Nav = {
    KEY: KEY,
    /** After a redraw: focus the element with data-autofocus, or keep the same id, or the first one. */
    refresh: function (keepId) {
      var list = candidates();
      if (!list.length) { current = null; return; }
      if (keepId) {
        var same = layer().querySelector('[data-id="' + keepId + '"]');
        if (same) { focus(same); return; }
      }
      focus(preferred(list));
    },
    focus: focus,
    current: function () { return current; },
    currentId: function () { return current ? current.getAttribute('data-id') : null; },
    handle: function (e) {
      var k = e.keyCode;
      if (k === KEY.LEFT || k === KEY.RIGHT || k === KEY.UP || k === KEY.DOWN) {
        // inside a text field left/right move the cursor
        if (current && current.tagName === 'INPUT' && (k === KEY.LEFT || k === KEY.RIGHT)) return false;
        return move(k);
      }
      if (k === KEY.OK && current) {
        if (current.tagName === 'INPUT') { current.focus(); return false; }
        pressed(current);
        current.click();
        return true;
      }
      return false;
    },
  };
})();
