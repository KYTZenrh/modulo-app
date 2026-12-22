/*
 * Modulo add-on API prelude. Installed as global `Modulo` in:
 *   - extension Web Workers (context "worker")  – via the sandboxed runtime iframe
 *   - custom-app pages (context "window")       – loaded automatically into every app page
 * Every call becomes a postMessage to the host page, which checks the add-on's permissions
 * (natively, for anything that touches data, playback or the network) and replies.
 * Documented in README "Extension API".
 */
function __moduloInstall(context, info) {
  'use strict';
  var g = context === 'worker' ? self : window;
  var nextId = 1, pending = {}, listeners = {}, uiHandlers = {};
  var send = context === 'worker'
    ? function (m) { self.postMessage(m); }
    : function (m) { window.parent.postMessage(m, '*'); };

  function call(api, args) {
    var id = nextId++;
    return new Promise(function (resolve, reject) {
      pending[id] = { resolve: resolve, reject: reject };
      send({ __modulo: 1, type: 'call', id: id, api: api, args: args || {} });
    });
  }

  function onMessage(data) {
    if (!data || data.__modulo !== 1) return;
    if (data.type === 'ping') { send({ __modulo: 1, type: 'pong' }); return; }
    if (data.type === 'result') {
      var p = pending[data.id]; if (!p) return; delete pending[data.id];
      if (data.ok) p.resolve(data.value); else { var e = new Error(data.error || 'Error'); e.type = data.errorType; p.reject(e); }
      return;
    }
    if (data.type === 'event') {
      if (data.name === 'ui.click') { var h = uiHandlers[data.data && data.data.key]; if (h) try { h(data.data.track); } catch (err) { console.error(err); } return; }
      (listeners[data.name] || []).slice().forEach(function (fn) { try { fn(data.data); } catch (err) { console.error(err); } });
    }
  }
  if (context === 'worker') self.addEventListener('message', function (e) { onMessage(e.data); });
  else window.addEventListener('message', function (e) { if (e.source === window.parent) onMessage(e.data); });

  function on(name, fn) { (listeners[name] = listeners[name] || []).push(fn); return function () { listeners[name] = (listeners[name] || []).filter(function (f) { return f !== fn; }); }; }

  var Modulo = {
    version: 1,
    Platform: { context: context, addonId: info && info.addonId },
    Player: {
      /** @returns {Promise<{current, isPlaying, positionMs, durationMs, queue, index, repeat, shuffle, speed}>} needs "player:read" */
      getState: function () { return call('player.getState'); },
      play: function () { return call('player.control', { action: 'play' }); },
      pause: function () { return call('player.control', { action: 'pause' }); },
      toggle: function () { return call('player.control', { action: 'toggle' }); },
      next: function () { return call('player.control', { action: 'next' }); },
      previous: function () { return call('player.control', { action: 'previous' }); },
      seek: function (ms) { return call('player.control', { action: 'seek', ms: ms }); },
      /** Playback speed 0.5-2.0 (clamped natively); resolves to the applied speed. needs "player:control" */
      setSpeed: function (x) { return call('player.setSpeed', { speed: Number(x) }); },
      /** needs "player:read" */
      getSpeed: function () { return call('player.getSpeed'); },
      /** events: "songchange" (track), "playpause" ({isPlaying}), "progress" ({positionMs,durationMs}), "queuechange" ({queue}),
       *  "trackend" ({track, playedMs, durationMs, completed, skipped, reason}) */
      addEventListener: on,
      removeEventListener: function (name, fn) { listeners[name] = (listeners[name] || []).filter(function (f) { return f !== fn; }); },
    },
    Queue: {
      get: function () { return call('queue.get'); },
      add: function (tracks, opts) { return call('queue.add', { tracks: tracks, next: !!(opts && opts.next) }); },
      /** Index-based edits of the queue as returned by get() (timeline order). needs "queue" */
      remove: function (index) { return call('queue.remove', { index: index }); },
      move: function (from, to) { return call('queue.move', { from: from, to: to }); },
      /** Clears the whole queue, including the current track (playback stops). */
      clear: function () { return call('queue.clear'); },
    },
    Library: {
      getLikes: function () { return call('library.likes'); },
      getPlaylists: function () { return call('library.playlists'); },
      /** Recent plays, newest first: [{...track, playedAt, playCount}] (max 200, one entry per track). needs "library:read" */
      getHistory: function () { return call('library.history'); },
      setLiked: function (track, liked) { return call('library.setLiked', { track: track, liked: liked }); },
    },
    Catalog: {
      search: function (query, filter) { return call('catalog.search', { query: query, filter: filter || 'SONGS' }); },
    },
    UI: {
      /** needs "ui". onClick() is called when tapped. */
      addTopBarButton: function (opts, onClick) { var key = 'tb:' + opts.id; uiHandlers[key] = onClick; return call('ui.addTopBarButton', { id: opts.id, label: opts.label, icon: opts.icon }); },
      removeTopBarButton: function (id) { delete uiHandlers['tb:' + id]; return call('ui.removeTopBarButton', { id: id }); },
      /** Adds an entry to every track's "⋯" menu; onClick(track). needs "ui". */
      addMenuItem: function (opts, onClick) { var key = 'mi:' + opts.id; uiHandlers[key] = onClick; return call('ui.addMenuItem', { id: opts.id, label: opts.label }); },
      removeMenuItem: function (id) { delete uiHandlers['mi:' + id]; return call('ui.removeMenuItem', { id: id }); },
      showToast: function (text, opts) { return call('ui.showToast', { text: String(text), duration: opts && opts.duration }); },
    },
    Storage: {
      /** Private per-add-on key/value storage (JSON values, 1 MB). needs "storage". */
      get: function (key) { return call('storage.get', { key: key }); },
      set: function (key, value) { return call('storage.set', { key: key, value: value }); },
      remove: function (key) { return call('storage.set', { key: key, value: null }); },
    },
    Net: {
      /** needs "network" and the host in the manifest's "network" list. https only. */
      fetch: function (url, opts) {
        opts = opts || {};
        return call('net.fetch', { url: String(url), method: opts.method || 'GET', headers: opts.headers || {}, body: opts.body == null ? null : String(opts.body) })
          .then(function (r) { r.ok = r.status >= 200 && r.status < 300; r.text = function () { return Promise.resolve(r.body); }; r.json = function () { return Promise.resolve(JSON.parse(r.body)); }; return r; });
      },
    },
  };
  Object.freeze(Modulo.Player); Object.freeze(Modulo.Queue); Object.freeze(Modulo.Library); Object.freeze(Modulo.Catalog);
  Object.freeze(Modulo.UI); Object.freeze(Modulo.Storage); Object.freeze(Modulo.Net);
  Object.defineProperty(g, 'Modulo', { value: Object.freeze(Modulo), writable: false, configurable: false });
}

// Custom-app pages get the API automatically; the extension runtime page installs it into workers instead.
if (typeof window !== 'undefined' && !window.__MODULO_RUNTIME__) __moduloInstall('window', null);
