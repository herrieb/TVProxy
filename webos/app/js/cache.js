/* TVProxy: lists kept on the TV (IndexedDB), so the app shows them at once and only asks
 * the Pi what changed. The Pi is the master: this is a copy, thrown away when it does not fit.
 *
 *   Cache.get(key) -> Promise(value | null)      Cache.set(key, value) -> Promise
 *   Cache.clear() -> Promise                       Cache.merge(old, delta, idkey) -> items | null
 *
 * Every call resolves, also when IndexedDB is missing or full (the app then works as before).
 * webOS 6 = Chrome 79: no ?. / ??.
 */
(function (root) {
  'use strict';
  var DB = 'tvproxy-cache', STORE = 'lists', dbp = null;

  function open() {
    if (dbp) return dbp;
    dbp = new Promise(function (resolve) {
      try {
        var req = root.indexedDB.open(DB, 1);
        req.onupgradeneeded = function () { req.result.createObjectStore(STORE); };
        req.onsuccess = function () { resolve(req.result); };
        req.onerror = function () { resolve(null); };
        req.onblocked = function () { resolve(null); };
      } catch (e) { resolve(null); }
    });
    return dbp;
  }

  function run(mode, fn) {
    return open().then(function (db) {
      if (!db) return null;
      return new Promise(function (resolve) {
        try {
          var tx = db.transaction(STORE, mode), st = tx.objectStore(STORE), out = { v: null };
          fn(st, out);
          tx.oncomplete = function () { resolve(out.v); };
          tx.onerror = tx.onabort = function () { resolve(null); };
        } catch (e) { resolve(null); }
      });
    });
  }

  /** The new list from the copy and the changes ({changed, removed, order}); null when they do not fit. */
  function merge(old, delta, idkey) {
    idkey = idkey || 'id';
    var by = {}, i;
    for (i = 0; i < (old || []).length; i++) by[old[i][idkey]] = old[i];
    for (i = 0; i < delta.changed.length; i++) by[delta.changed[i][idkey]] = delta.changed[i];
    var out = [];
    for (i = 0; i < delta.order.length; i++) {
      var it = by[delta.order[i]];
      if (!it) return null;                     // the copy misses one: fetch the whole list
      out.push(it);
    }
    return out;
  }

  root.Cache = {
    get: function (key) { return run('readonly', function (st, out) { var r = st.get(key); r.onsuccess = function () { out.v = r.result === undefined ? null : r.result; }; }); },
    set: function (key, value) { return run('readwrite', function (st) { st.put(value, key); }); },
    clear: function () { return run('readwrite', function (st) { st.clear(); }); },
    merge: merge,
  };
}(typeof window !== 'undefined' ? window : this));
