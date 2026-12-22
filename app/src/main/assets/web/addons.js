'use strict';
/*
 * Add-on host (runs in the trusted host page).
 *  - Extensions: one sandboxed iframe (/assets/runtime/ext-host.html) per enabled extension; the
 *    code runs in a Worker inside it. Messages are attributed by event.source, which an add-on
 *    cannot forge, and forwarded to native "ext.*" methods that re-check permissions.
 *  - Custom apps: shown in a sandboxed iframe loaded from /app/<id>/ (own CSP, opaque origin).
 *  - UI hooks: top-bar buttons, track menu items, toasts (permission "ui").
 * Failures (throws on load, hangs, renderer stalls) disable the add-on and are reported.
 */
const Addons = (() => {
  const { h } = UI;
  const runtimes = new Map();      // id -> { frame, info, loaded, lastHostPong }
  const topButtons = new Map();    // "id:btn" -> { addonId, id, label, icon }
  const menuItems = new Map();     // "id:item" -> { addonId, id, label }
  let installed = [];
  let currentApp = null;           // { id, frame }
  let lastState = null;

  const API_PERMS = {
    'player.getState': 'player:read', 'player.control': 'player:control',
    'player.setSpeed': 'player:control', 'player.getSpeed': 'player:read',
    'queue.get': 'queue', 'queue.add': 'queue', 'queue.remove': 'queue', 'queue.move': 'queue', 'queue.clear': 'queue',
    'library.likes': 'library:read', 'library.playlists': 'library:read', 'library.history': 'library:read', 'library.setLiked': 'library:write',
    'storage.get': 'storage', 'storage.set': 'storage', 'net.fetch': 'network', 'catalog.search': null,
    'ui.addTopBarButton': 'ui', 'ui.removeTopBarButton': 'ui', 'ui.addMenuItem': 'ui', 'ui.removeMenuItem': 'ui', 'ui.showToast': 'ui',
  };

  /** Recent add-on message log (Diagnostics/debugging; never contains message payloads). */
  const recent = [];
  function log(line) { recent.push(new Date().toISOString().slice(11, 23) + ' ' + line); if (recent.length > 200) recent.shift(); }

  function info(id) { return installed.find(a => a.id === id); }
  function has(id, perm) { const a = info(id); return !!a && a.enabled && (perm == null || (a.permissions || []).includes(perm)); }

  async function sync() {
    installed = await Native.call('addons.list');
    const want = new Set(installed.filter(a => a.enabled && a.type === 'extension' && a.manifest).map(a => a.id));
    for (const id of [...runtimes.keys()]) if (!want.has(id)) stopExtension(id);
    for (const id of want) if (!runtimes.has(id)) startExtension(info(id));
    if (currentApp && !has(currentApp.id)) App.go('addons', null, true);
    renderTopBar();
    return installed;
  }

  // ---------------- extensions ----------------
  function startExtension(a) {
    log('start ' + a.id);
    const frame = h('iframe', { sandbox: 'allow-scripts', src: '/assets/runtime/ext-host.html', title: 'ext ' + a.id, 'aria-hidden': 'true' });
    const rt = { frame, info: a, loaded: false, lastHostPong: Date.now(), startedAt: Date.now() };
    runtimes.set(a.id, rt);
    document.getElementById('ext-runtimes').append(frame);
  }

  function stopExtension(id) {
    const rt = runtimes.get(id);
    if (!rt) return;
    log('stop ' + id);
    try { rt.frame.contentWindow.postMessage({ __modulo: 1, type: 'stop' }, '*'); } catch (e) { /* ignore */ }
    rt.frame.remove();
    runtimes.delete(id);
    for (const [k, b] of topButtons) if (b.addonId === id) topButtons.delete(k);
    for (const [k, m] of menuItems) if (m.addonId === id) menuItems.delete(k);
    renderTopBar();
  }

  async function fail(id, kind, reason) {
    stopExtension(id);
    UI.toast('Add-on "' + id + '" was disabled: ' + reason, { error: true, duration: 6000 });
    try { await Native.call('addons.reportFailure', { id, kind, reason: String(reason).slice(0, 1000) }); } catch (e) { console.error(e); }
  }

  function post(win, msg) { msg.__modulo = 1; win.postMessage(msg, '*'); }

  window.addEventListener('message', async ev => {
    const d = ev.data;
    if (!d || d.__modulo !== 1) return;
    let id = null, win = ev.source, isApp = false;
    for (const [rid, rt] of runtimes) if (rt.frame.contentWindow === ev.source) { id = rid; break; }
    if (!id && currentApp && currentApp.frame.contentWindow === ev.source) { id = currentApp.id; isApp = true; }
    log((id || 'UNKNOWN-FRAME') + ' ' + d.type + ' ' + (d.api || ''));
    if (!id) return; // not from a known add-on frame: ignore

    const rt = runtimes.get(id);
    switch (d.type) {
      case 'runtimeReady': {
        try {
          log(id + ' reading ' + rt.info.manifest.main);
          const code = (await Native.call('addons.readFile', { id, path: rt.info.manifest.main })).text;
          log(id + ' read ' + code.length + ' chars; sending load');
          post(rt.frame.contentWindow, { type: 'load', addonId: id, code });
        } catch (e) { log(id + ' load failed ' + e.message); fail(id, 'LOAD_ERROR', e.message); }
        return;
      }
      case 'loaded': rt.loaded = true; if (lastState) sendPlayerEvents(lastState, null, id); return;
      case 'loadError': return fail(id, 'LOAD_ERROR', 'threw while loading: ' + d.message);
      case 'hang': return fail(id, 'HANG', d.message);
      case 'hostPong': if (rt) rt.lastHostPong = Date.now(); return;
      case 'log': console.warn('[' + id + ']', d.text || d.message); return;
      case 'call': {
        let value, ok = true, error, errorType;
        try { value = await handleCall(id, d.api, d.args || {}); }
        catch (e) { ok = false; error = e.message; errorType = e.type || 'Error'; }
        if (isApp ? currentApp && currentApp.id === id : runtimes.has(id)) post(win, { type: 'result', id: d.id, ok, value, error, errorType });
        return;
      }
    }
  });

  async function handleCall(id, api, args) {
    if (!(api in API_PERMS)) throw Object.assign(new Error('Unknown API ' + api), { type: 'BadRequest' });
    const perm = API_PERMS[api];
    if (api.startsWith('ui.')) {
      if (!has(id, 'ui')) throw Object.assign(new Error(id + ' does not have the "ui" permission'), { type: 'PermissionDenied' });
      return uiCall(id, api, args);
    }
    const p = Object.assign({}, args, { addonId: id });
    switch (api) {   // native re-checks every permission below
      case 'player.getState': return Native.call('ext.player.state', p);
      case 'player.control': return Native.call('ext.player.control', p);
      case 'queue.get': return Native.call('ext.queue.get', p);
      case 'player.setSpeed': return Native.call('ext.player.setSpeed', p);
      case 'player.getSpeed': return Native.call('ext.player.getSpeed', p);
      case 'queue.add': return Native.call('ext.queue.add', p);
      case 'queue.remove': return Native.call('ext.queue.remove', p);
      case 'queue.move': return Native.call('ext.queue.move', p);
      case 'queue.clear': return Native.call('ext.queue.clear', p);
      case 'library.likes': return Native.call('ext.library.likes', p);
      case 'library.playlists': return Native.call('ext.library.playlists', p);
      case 'library.history': return Native.call('ext.library.history', p);
      case 'library.setLiked': return Native.call('ext.library.setLiked', p);
      case 'storage.get': return Native.call('ext.storage.get', p);
      case 'storage.set': return Native.call('ext.storage.set', p);
      case 'net.fetch': return Native.call('ext.net.fetch', p);
      case 'catalog.search': return Native.call('ext.catalog.search', p);
    }
    void perm;
  }

  // Top-bar icon: an icon name (lowercase, e.g. "trash-2"; rendered by the UI when it knows it) or up to 4 characters of text.
  const iconOf = (icon, label) => { const v = String(icon || label.slice(0, 2)); return /^[a-z][a-z0-9-]{0,31}$/.test(v) ? v : v.slice(0, 4); };

  function uiCall(id, api, a) {
    const label = String(a.label || '').slice(0, 40), bid = String(a.id || '').slice(0, 40);
    switch (api) {
      case 'ui.addTopBarButton':
        if (!bid) throw new Error('id required');
        topButtons.set(id + ':' + bid, { addonId: id, id: bid, label, icon: iconOf(a.icon, label) });
        renderTopBar(); return true;
      case 'ui.removeTopBarButton': topButtons.delete(id + ':' + bid); renderTopBar(); return true;
      case 'ui.addMenuItem':
        if (!bid) throw new Error('id required');
        menuItems.set(id + ':' + bid, { addonId: id, id: bid, label }); return true;
      case 'ui.removeMenuItem': menuItems.delete(id + ':' + bid); return true;
      case 'ui.showToast': UI.toast((info(id) ? info(id).manifest.name + ': ' : '') + String(a.text || '').slice(0, 200), { duration: a.duration }); return true;
    }
  }

  function renderTopBar() {
    const bar = document.getElementById('topbar-ext');
    // A known icon name (README "Extension API") renders that icon; anything else its first 2 characters.
    bar.replaceChildren(...[...topButtons.values()].map(b => h('button', {
      class: 'icon-btn', title: b.label, 'aria-label': b.label, 'data-addon': b.addonId,
      onclick: () => sendEvent(b.addonId, 'ui.click', { key: 'tb:' + b.id }),
    }, UI.iconOrText(b.icon))));
  }

  /** Extra entries for a track's ⋯ menu contributed by extensions. */
  function trackMenuEntries(track) {
    return [...menuItems.values()].map(m => ({ label: m.label, onClick: () => sendEvent(m.addonId, 'ui.click', { key: 'mi:' + m.id, track }) }));
  }

  function sendEvent(id, name, data) {
    const rt = runtimes.get(id);
    if (rt && rt.loaded) post(rt.frame.contentWindow, { type: 'event', name, data });
    if (currentApp && currentApp.id === id) post(currentApp.frame.contentWindow, { type: 'event', name, data });
  }

  /*
   * "trackend" bookkeeping for the current track instance, from successive host states (native
   * events + the ~1 s poll while playing). playedMs counts forward position movement that wall-clock
   * time can explain (seeks are not listening time); "completed" = played >= 90 %, or the last seen
   * position was within 3 s of the end, or the player reported "ended".
   */
  let listen = null;   // { id, index, track, playedMs, lastPos, lastAt, durationMs, done }
  function trackEndOf(s) {
    const now = Date.now(), cur = s.current || null, pos = s.positionMs || 0;
    const make = () => ({ id: cur.id, index: s.index, track: cur, playedMs: 0, lastPos: pos, lastAt: now, durationMs: s.durationMs || cur.durationMs || 0, done: false });
    const summary = (l, next, ended) => {
      const dur = l.durationMs || 0;
      const completed = ended || (dur > 0 && (l.playedMs >= 0.9 * dur || l.lastPos >= dur - 3000));
      return { track: l.track, playedMs: Math.round(l.playedMs), durationMs: dur || null, completed, skipped: !completed && !!next,
        reason: completed ? 'completed' : next ? 'skipped' : 'stopped' };
    };
    let end = null;
    if (listen) {
      const same = cur && cur.id === listen.id;
      const d = listen.durationMs;
      const wrapped = same && s.repeat === 'one' && d > 0 && listen.lastPos >= 0.9 * d && pos < 0.1 * d;   // repeat-one loop
      const restarted = same && listen.done && s.state !== 'ended';                                        // replay after the end
      const replayed = same && s.index !== listen.index && pos < 3000 && listen.lastPos > pos + 3000;       // same id started at another queue slot
      if (!same || wrapped || restarted || replayed) {
        if (!listen.done) end = summary(listen, cur, false);
        listen = null;
      }
    }
    if (!cur) return end;
    if (!listen) { listen = make(); return end; }
    const delta = pos - listen.lastPos, wall = now - listen.lastAt;
    if (delta > 0 && delta <= wall * Math.max(1, s.speed || 1) + 1500) listen.playedMs += delta;
    listen.lastPos = pos; listen.lastAt = now; listen.track = cur; listen.index = s.index;
    if (s.durationMs) listen.durationMs = s.durationMs;
    if (s.state === 'ended' && !listen.done) { listen.done = true; end = summary(listen, null, true); }   // end of the queue
    return end;
  }

  /** Player events for add-ons holding "player:read". */
  function sendPlayerEvents(s, prev, onlyId) {
    const targets = [...runtimes.keys()].concat(currentApp ? [currentApp.id] : []).filter(id => (!onlyId || id === onlyId) && has(id, 'player:read'));
    // songchange also fires when the same track's title/artist change (e.g. metadata filled after resolve).
    const key = t => t ? [t.id, t.title, t.artist].join('') : '';
    const changed = key(s.current) !== key(prev && prev.current);
    const ended = onlyId ? null : trackEndOf(s);   // once per host state, not on per-add-on replays
    for (const id of targets) {
      if (ended) sendEvent(id, 'trackend', ended);
      if (changed || onlyId) sendEvent(id, 'songchange', s.current || null);
      if (!prev || prev.isPlaying !== s.isPlaying || onlyId) sendEvent(id, 'playpause', { isPlaying: s.isPlaying });
      sendEvent(id, 'progress', { positionMs: s.positionMs, durationMs: s.durationMs });
      const qk = q => (q.queue || []).map(t => t.id).join(',');
      if (!prev || qk(prev) !== qk(s)) sendEvent(id, 'queuechange', { queue: s.queue });
    }
  }

  function onPlayerState(s) { const prev = lastState; lastState = s; sendPlayerEvents(s, prev); }

  // ---------------- custom apps ----------------
  function apps() { return installed.filter(a => a.type === 'app' && a.enabled && a.manifest); }

  function openApp(id, container) {
    const a = info(id);
    if (!a || !a.enabled) throw new Error('App not available');
    closeApp();
    const frame = h('iframe', { class: 'custom-app', sandbox: 'allow-scripts', src: '/app/' + id + '/' + a.manifest.main, title: a.manifest.app.title });
    currentApp = { id, frame };
    container.append(frame);
    frame.addEventListener('load', () => { if (lastState && has(id, 'player:read')) sendPlayerEvents(lastState, null, id); });
  }

  function closeApp() { if (currentApp) { currentApp.frame.remove(); currentApp = null; } }
  function activeApp() { return currentApp ? currentApp.id : null; }

  // Host-side liveness check of runtime iframes (the worker watchdog lives inside each runtime).
  setInterval(() => {
    for (const [id, rt] of runtimes) {
      try { post(rt.frame.contentWindow, { type: 'hostPing' }); } catch (e) { /* frame gone */ }
      if (Date.now() - rt.lastHostPong > 15000 && Date.now() - rt.startedAt > 15000) fail(id, 'HANG', 'runtime stopped responding');
    }
  }, 3000);

  return { log: () => recent.slice(), sync, openApp, closeApp, activeApp, apps, trackMenuEntries, onPlayerState, list: () => installed, has };
})();
