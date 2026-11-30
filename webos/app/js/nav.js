/* Remote control navigation for webOS: arrow keys move the focus to the
   nearest focusable element in that direction, OK presses it, Back goes back.
   Focusable elements carry the class "f". Only elements in the top layer
   (an open dialog, else the page) are candidates. Chrome 79: no "?." or "??". */
(function () {
  'use strict';
  var KEY = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, ESC: 27, BACKSPACE: 8 };
  var current = null;

  function layer() {
    var overlays = document.querySelectorAll('#overlay .scrim, #overlay .layer');
    if (overlays.length) return overlays[overlays.length - 1];
    return document.getElementById('app');
  }

  function candidates() {
    var all = layer().querySelectorAll('.f');
    var out = [];
    for (var i = 0; i < all.length; i++) {
      var r = all[i].getBoundingClientRect();
      if (r.width > 0 && r.height > 0 && all[i].offsetParent !== null) out.push(all[i]);
    }
    return out;
  }

  function focus(el) {
    if (current && current !== el) current.classList.remove('focused');
    current = el;
    if (!el) return;
    el.classList.add('focused');
    if (el.tagName === 'INPUT') el.focus(); else if (document.activeElement && document.activeElement.tagName === 'INPUT') document.activeElement.blur();
    scrollIntoView(el);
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
        return;
      }
      box = box.parentElement;
    }
  }

  function move(dir) {
    var list = candidates();
    if (!list.length) return false;
    if (!current || list.indexOf(current) < 0) { focus(preferred(list)); return true; }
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
    if (best) { focus(best); return true; }
    return false;
  }

  function preferred(list) {
    for (var i = 0; i < list.length; i++) if (list[i].hasAttribute('data-autofocus')) return list[i];
    return list[0];
  }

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
        current.click();
        return true;
      }
      return false;
    },
  };
})();
