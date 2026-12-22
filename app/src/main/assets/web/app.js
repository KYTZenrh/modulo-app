'use strict';
/* App shell: router with back stack, mini player, now-playing screen, live theme/add-on refresh,
 * heartbeat to the native watchdog.
 *
 * Performance: the mini player and now-playing screen are built once and only the fields that
 * changed are written. Progress is interpolated locally (requestAnimationFrame, transform only)
 * from the last player state, so the 1 s state poll (kept for extensions' "progress" events) does
 * no layout work. */
const App = (() => {
  const { h, icon, iconBtn, fmtTime, toast, sheet } = UI;
  const view = document.getElementById('view');
  const topbar = document.querySelector('.topbar');
  const stack = [];
  const ROUTES = {
    home: Views.home, search: Views.search, library: Views.library, apps: Views.apps,
    collection: Views.collection, artist: Views.artist, playlist: Views.playlist, queue: Views.queue, app: Views.customApp,
    settings: SettingsViews.settings, appearance: SettingsViews.appearance, hideparts: SettingsViews.hideParts,
    addons: SettingsViews.addonsView, marketplace: SettingsViews.marketplace, diagnostics: SettingsViews.diagnostics, harness: SettingsViews.harness,
  };
  const TABS = ['home', 'search', 'library', 'apps', 'settings'];
  let state = {};
  let settings = {};

  function setTitle(t) { document.getElementById('title').textContent = t; }

  // ---------- router ----------
  /** anim: 'push' (slide in from the right), 'back' (from the left), 'tab' (rise); none for in-place refreshes. */
  function render(restore, anim) {
    const cur = stack[stack.length - 1];
    if (cur.name !== 'app') Addons.closeApp();
    document.getElementById('back').classList.toggle('hidden', stack.length <= 1);
    document.querySelectorAll('.nav button').forEach(b => b.classList.toggle('active', b.dataset.nav === cur.name));
    view.scrollTop = 0;
    topbar.classList.remove('scrolled');
    try {
      const r = ROUTES[cur.name](view, cur.params || {});
      if (r && r.catch) r.catch(e => view.replaceChildren(UI.errorBox(e)));
    } catch (e) { view.replaceChildren(UI.errorBox(e)); }
    const from = { push: 'translate3d(28px, 0, 0)', back: 'translate3d(-28px, 0, 0)', tab: 'translate3d(0, 10px, 0) scale(.99)' }[anim];
    if (from && !UI.reduceMotion.matches && view.animate) view.animate([{ opacity: 0, transform: from }, { opacity: 1, transform: 'none' }], { duration: 260, easing: 'cubic-bezier(.2, .8, .2, 1)' });
    if (restore && cur.scroll) restoreScroll(cur, cur.scroll);
  }

  /** Back navigation returns to the previous scroll position once the (async) content is tall enough. */
  function restoreScroll(entry, y) {
    const until = performance.now() + 1500;
    const step = () => {
      if (stack[stack.length - 1] !== entry) return;
      if (view.scrollHeight - view.clientHeight >= y) { view.scrollTop = y; return; }
      if (performance.now() < until) requestAnimationFrame(step);
    };
    requestAnimationFrame(step);
  }

  /** Navigate. Tabs reset the stack; other pages push onto it. */
  function go(name, params, replace) {
    if (!ROUTES[name]) return;
    if (stack.length) stack[stack.length - 1].scroll = view.scrollTop;
    if (TABS.includes(name)) stack.length = 0;
    else if (replace) stack.pop();
    stack.push({ name, params });
    render(false, TABS.includes(name) ? 'tab' : 'push');
  }

  function back() {
    if (UI.backStack.length) { const close = UI.backStack.pop(); close(); return true; }
    if (N.lyrCard && N.lyrCard.classList.contains('full')) { setLyricsFull(false); return true; }
    if (np.classList.contains('open')) { closeNp(); return true; }
    if (stack.length > 1) { stack.pop(); render(true, 'back'); return true; }
    if (stack[0] && stack[0].name !== 'home') { go('home'); return true; }
    return false;
  }
  window.moduloBack = back;   // called by MainActivity for the system back gesture

  // Dialogs/sheets register close handlers; drop the ones already removed from the DOM.
  setInterval(() => { if (UI.backStack.length) UI.backStack = UI.backStack.filter(f => f && document.querySelector('.scrim:not(.closing), .wr:not(.out)')); }, 1000);

  let scrollQueued = false;
  view.addEventListener('scroll', () => {
    if (scrollQueued) return;
    scrollQueued = true;
    requestAnimationFrame(() => { scrollQueued = false; topbar.classList.toggle('scrolled', view.scrollTop > 4); });
  }, { passive: true });

  // ---------- artwork colors ----------
  const colorCache = new Map();
  /** Palette for an image URL from native (cached); resolves null when unavailable. */
  function artColors(url, candidates) {
    if (!colorCache.has(url)) {
      colorCache.set(url, Native.call('art.colors', { url, candidates: candidates || [url] }).catch(() => null));
      if (colorCache.size > 80) colorCache.delete(colorCache.keys().next().value);
    }
    return colorCache.get(url);
  }

  // ---------- square album art for music videos ----------
  /*
   * Video results only carry a 16:9 video frame (i.ytimg.com). YouTube Music does not link the song
   * version anonymously, so look it up: a Songs search for the cleaned title + artist, accepted only
   * when the title matches (>= 0.8), the artist matches (>= 0.5) and the length is within 20 s.
   * Cached per video id for the session.
   */
  const songArtCache = new Map();
  function songArt(t) {
    const cur = t && (t.artwork || t.thumbnail || '');
    if (!t || !t.id || !/ytimg\.com\//.test(cur) || typeof LyricsMatch === 'undefined') return Promise.resolve(null);
    if (songArtCache.has(t.id)) return songArtCache.get(t.id);
    const c = LyricsMatch.clean(t);
    const pr = (!c.title || c.title === t.id || !c.artist) ? Promise.resolve(null) :
      Native.call('catalog.search', { query: c.title + ' ' + c.artist, filter: 'SONGS' }).then(items => {
        for (const it of (items || []).slice(0, 6)) {
          if (it.kind !== 'TRACK' || !(it.artwork || it.thumbnail) || /ytimg\.com\//.test(it.artwork || it.thumbnail)) continue;
          const ts = LyricsMatch.similar(LyricsMatch.stripTitle(it.title || ''), c.title);
          const as = LyricsMatch.similar(LyricsMatch.cleanArtist(it.artist || it.subtitle || ''), c.artist);
          const dd = t.durationMs && it.durationMs ? Math.abs(t.durationMs - it.durationMs) : 0;
          if (ts >= 0.8 && as >= 0.5 && dd <= 20000) return it.artwork || it.thumbnail;
        }
        return null;
      }).catch(() => null);
    songArtCache.set(t.id, pr);
    if (songArtCache.size > 200) songArtCache.delete(songArtCache.keys().next().value);
    return pr;
  }
  /** Shows the song version's square art for a video track (mini player, now playing, art colors). */
  function upgradeArt(t) {
    songArt(t).then(u => {
      if (!u || !state.current || state.current.id !== t.id) return;
      UI.setArt(M.art, [u, t.thumbnail, t.artwork]);
      UI.setArt(N.art, [u, t.artwork, t.thumbnail]);
      if (N.lyrics && N.lyrics.overrideArtwork) N.lyrics.overrideArtwork(u);
      updateArtColors(Object.assign({}, t, { artwork: u }));
    });
  }

  let artUrl = null, artRaw = null;
  function updateArtColors(t) {
    const url = t ? t.artwork || t.thumbnail || null : null;
    if (url === artUrl) return;
    artUrl = url;
    if (!url) { artRaw = null; paintArt(); return; }
    artColors(url, [t.artwork, t.thumbnail].filter(Boolean)).then(c => { if (artUrl === url) { artRaw = c; paintArt(); } });
  }

  /** Writes --art* variables (now playing tint, mini player tint, progress color); removed = neutral. */
  function paintArt() {
    const root = document.documentElement;
    const cs = getComputedStyle(root);
    const p = UI.artPalette(artRaw, root.dataset.mode === 'light', cs.getPropertyValue('--bg').trim(), cs.getPropertyValue('--fg').trim());
    const vars = { '--art': p && p.art, '--art-on': p && p.on, '--art-tint': p && p.tint, '--art-accent': p && p.accent };
    for (const [k, v] of Object.entries(vars)) {
      if (v) { if (root.style.getPropertyValue(k) !== v) root.style.setProperty(k, v); }
      else root.style.removeProperty(k);
    }
  }

  // ---------- player UI ----------
  const mini = document.getElementById('mini');
  const np = document.getElementById('np');
  const M = { art: mini.querySelector('.thumb'), t1: mini.querySelector('.t1'), t2: mini.querySelector('.t2'),
    like: mini.querySelector('.like'), toggle: mini.querySelector('.toggle'), fill: mini.querySelector('.bar > i') };
  const N = {};

  const setText = (el, v) => { v = v == null ? '' : String(v); if (el.textContent !== v) el.textContent = v; };
  /** Swaps a button's icon only when it changes. */
  function setIcon(btn, name, opts) {
    const key = name + (opts && opts.fill ? '+' : '');
    if (btn.dataset.ic === key) return;
    btn.dataset.ic = key;
    const old = btn.querySelector('svg');
    const s = icon(name, opts);
    if (old) old.replaceWith(s); else btn.prepend(s);
  }
  const trackKey = t => t ? [t.id, t.title, t.artist, t.subtitle, t.thumbnail, t.artwork].join('\u0001') : '';
  const errorFor = s => s.lastError && s.current && s.lastError.videoId === s.current.id ? s.lastError : null;

  function onState(s) {
    const prev = state;
    state = s || {};
    const t = state.current;
    const trackChanged = trackKey(t) !== trackKey(prev.current);
    updateMini(prev, trackChanged);
    updateNp(prev, trackChanged);
    syncProgress(prev);
    if (trackChanged) { updateArtColors(t); if (t) upgradeArt(t); }
    Addons.onPlayerState(state);
    feedLyrics();
    const cur = stack[stack.length - 1];
    const qk = x => (x.queue || []).map(q => q.id).join(',');
    if (cur && cur.name === 'queue' && (qk(prev) !== qk(state) || prev.index !== state.index)) { const y = view.scrollTop; render(false); view.scrollTop = y; }
    if ((prev.current && prev.current.id) !== (t && t.id))
      document.querySelectorAll('.item[data-track]').forEach(el => el.classList.toggle('playing', !!t && el.dataset.track === t.id));
  }

  function updateMini(prev, trackChanged) {
    const t = state.current;
    mini.classList.toggle('hidden', !t);
    if (!t) return;
    if (trackChanged) UI.setArt(M.art, [t.thumbnail, t.artwork]);
    setText(M.t1, t.title || t.id);
    const err = errorFor(state), perr = errorFor(prev);
    if (trackChanged || (err && err.message) !== (perr && perr.message) || !M.t2.firstChild) {
      if (err) M.t2.replaceChildren(icon('triangle-alert', { size: 14 }), err.message);
      else setText(M.t2, Names.artistOf(t));
    }
    setIcon(M.toggle, state.isPlaying ? 'pause' : 'play', { fill: true });
    setIcon(M.like, 'heart', { fill: !!state.liked });
    M.like.classList.toggle('on', !!state.liked);
    M.like.setAttribute('aria-pressed', String(!!state.liked));
  }

  mini.addEventListener('click', e => {
    if (e.target.closest('.toggle')) return Native.call('player.toggle');
    if (e.target.closest('.like')) return toggleLike();
    openNp();
  });

  function toggleLike() {
    const t = state.current; if (!t) return;
    Native.call('library.setLiked', { track: t, liked: !state.liked }).then(() => toast(state.liked ? 'Removed from Liked' : 'Added to Liked'));
  }

  // ---------- now playing (built once) ----------
  function buildNp() {
    N.ctx = h('div', { class: 'v ellipsis' });
    const head = h('div', { class: 'np-head' },
      iconBtn('chevron-down', 'Close', closeNp, null, { size: 28 }),
      h('div', { class: 'ctx' }, h('div', { class: 'k', text: 'Now playing' }), N.ctx),
      iconBtn('ellipsis-vertical', 'More', () => { if (state.current) Views.trackMenu(state.current); }, null, { size: 22 }));
    N.art = h('div', { class: 'art' });
    const drag = h('div', { class: 'np-drag' }, head, N.art);
    N.t1 = h('div', { class: 't1 ellipsis' });
    N.t2 = h('div', { class: 't2 ellipsis', onclick: () => { const t = state.current; if (t && t.artistId) { closeNp(); go('artist', { id: t.artistId }); } } });
    N.like = iconBtn('heart', 'Like', toggleLike, 'like', { size: 26 });
    N.fill = h('i');
    N.knob = h('div', { class: 'knob-track' }, h('div', { class: 'knob' }));
    N.range = h('input', { type: 'range', min: '0', max: '1', value: '0', step: '1', 'aria-label': 'Seek' });
    N.seek = h('div', { class: 'seek' }, h('div', { class: 'rail' }, N.fill), N.knob, N.range);
    N.pos = h('span', { text: '0:00' }); N.dur = h('span', { text: '–:––' });
    N.shuffle = iconBtn('shuffle', 'Shuffle', () => Native.call('player.shuffle', { on: !state.shuffle }), 'mode');
    N.repeat = iconBtn('repeat', 'Repeat', () => Native.call('player.repeat', { mode: { off: 'all', all: 'one', one: 'off' }[state.repeat || 'off'] }), 'mode');
    N.play = h('button', { class: 'play', 'aria-label': 'Play/pause', onclick: () => Native.call('player.toggle') }, icon('play', { fill: true }));
    N.sleepLbl = h('span');
    N.sleep = h('button', { class: 'icon-btn sleep', 'aria-label': 'Sleep timer', onclick: sleepMenu }, icon('moon'), N.sleepLbl);
    N.err = h('div', { class: 'np-error' });
    N.strategy = h('div', { class: 'small muted strategy' });
    np.replaceChildren(h('div', { class: 'np-bg' }), h('div', { class: 'np-inner' },
      drag,
      N.player = h('div', { class: 'np-player' },   // full-screen lyrics show this same block at the bottom
        h('div', { class: 'np-meta' }, h('div', { class: 'grow' }, N.t1, N.t2), N.like),
        N.seek,
        h('div', { class: 'times' }, N.pos, N.dur),
        h('div', { class: 'controls' }, N.shuffle,
          iconBtn('skip-back', 'Previous', () => Native.call('player.previous'), 'skip', { fill: true }),
          N.play,
          iconBtn('skip-forward', 'Next', () => Native.call('player.next'), 'skip', { fill: true }),
          N.repeat)),
      h('div', { class: 'np-secondary' }, N.sleep,
        h('button', { class: 'icon-btn lyrics-btn', 'aria-label': 'Full-screen lyrics', onclick: () => setLyricsFull(true) }, icon('mic-vocal'), h('span', { text: 'Lyrics' })),
        h('button', { class: 'icon-btn queue-btn', 'aria-label': 'Queue', onclick: () => { closeNp(); go('queue'); } }, icon('list-music'), h('span', { text: 'Queue' }))),
      buildLyrics(),
      N.err, N.strategy));
    N.player.addEventListener('pointerdown', () => { if (np.classList.contains('lyr-controls')) showLyricsControls(true); });   // in use: stay
    initSeek();
    initSwipe(drag);
  }

  // ---------- lyrics: a card under the controls that expands to full screen ----------
  function buildLyrics() {
    const viewEl = h('div', { class: 'np-lyrics-view' });
    N.lyrTitle = h('div', { class: 'np-lyrics-title ellipsis' });
    N.lyrCard = h('div', { id: 'np-lyrics', hidden: true },
      h('div', { class: 'np-lyrics-bar' },
        h('div', { class: 'grow' }, h('div', { class: 'k', text: 'Lyrics' }), N.lyrTitle),
        N.lyrToggle = iconBtn('mic-vocal', 'Full-screen lyrics', () => setLyricsFull(!N.lyrCard.classList.contains('full')), null, { size: 20 })),
      viewEl);
    N.lyrics = new LyricsView(viewEl, { onSeek: ms => Native.call('player.seek', { ms: Math.max(0, Math.round(ms)) }) });
    N.lyrCard.addEventListener('click', e => {   // capture: a tap at the bottom must not also seek to the line under it
      if (!N.lyrCard.classList.contains('full') || e.target.closest('button')) return;
      if (np.classList.contains('lyr-controls')) showLyricsControls(false);
      else if (e.clientY > innerHeight * 0.7) { e.stopPropagation(); showLyricsControls(true); }
    }, true);
    return N.lyrCard;
  }
  /** Player over full-screen lyrics: a tap on the bottom part brings it up; it leaves by itself while music plays. */
  let lyrHide = 0;
  function showLyricsControls(on) {
    clearTimeout(lyrHide);
    if (on) np.classList.add('lyr-moving');   // slide only from the first use on, not when the sheet opens
    np.classList.toggle('lyr-controls', on);
    if (on) lyrHide = setTimeout(() => showLyricsControls(!state.isPlaying || N.seek.classList.contains('active')), 5000);
  }
  // Back closes full-screen lyrics first (handled in back(); UI.backStack is only for sheets/dialogs).
  let lyrScroll = 0;
  function setLyricsFull(on) {
    if (!N.lyrCard || !state.current) return;
    const was = N.lyrCard.classList.contains('full');
    if (on === was) return;
    const y = np.scrollTop;
    showLyricsControls(false);
    np.classList.remove('lyr-moving');
    N.lyrCard.classList.toggle('full', on);
    np.classList.toggle('lyrics-full', on);
    if (on) lyrScroll = y; else np.scrollTop = lyrScroll;   // the page is shorter while the player sits over the lyrics
    setIcon(N.lyrToggle, on ? 'chevron-down' : 'mic-vocal', { size: 20 });
    N.lyrToggle.setAttribute('aria-label', on ? 'Close full-screen lyrics' : 'Full-screen lyrics');
    N.lyrics.setVisible(npOpen());
  }
  function feedLyrics() {
    if (!N.lyrics || !npOpen()) return;          // look up lyrics only when someone can see them
    N.lyrCard.hidden = !state.current;
    if (state.current) setText(N.lyrTitle, (state.current.title || '') + (Names.artistOf(state.current) ? ' · ' + Names.artistOf(state.current) : ''));
    N.lyrics.update(state);
  }

  function updateNp(prev, trackChanged) {
    const t = state.current;
    if (!t) { if (np.classList.contains('open')) closeNp(); return; }
    if (trackChanged) {
      UI.setArt(N.art, [t.artwork, t.thumbnail]);
      setText(N.t1, t.title || t.id);
      setText(N.t2, Names.artistOf(t));
      N.t2.classList.toggle('link', !!t.artistId);
    }
    const q = state.queue || [];
    setText(N.ctx, q.length > 1 && state.index >= 0 ? 'Track ' + (state.index + 1) + ' of ' + q.length : '');
    setIcon(N.like, 'heart', { fill: !!state.liked, size: 26 });
    N.like.classList.toggle('on', !!state.liked);
    N.like.setAttribute('aria-pressed', String(!!state.liked));
    setIcon(N.play, state.isPlaying ? 'pause' : 'play', { fill: true });
    N.shuffle.classList.toggle('on', !!state.shuffle);
    N.shuffle.setAttribute('aria-pressed', String(!!state.shuffle));
    setIcon(N.repeat, state.repeat === 'one' ? 'repeat-1' : 'repeat');
    N.repeat.classList.toggle('on', !!state.repeat && state.repeat !== 'off');
    N.repeat.setAttribute('aria-label', 'Repeat: ' + (state.repeat || 'off'));
    const sleepOn = !!(state.sleep && (state.sleep.endsAt || state.sleep.endOfTrack));
    N.sleep.classList.toggle('on', sleepOn);
    setText(N.sleepLbl, sleepOn ? sleepLabel() : '');
    const err = errorFor(state), perr = errorFor(prev);
    if (trackChanged || (err && err.ts) !== (perr && perr.ts)) {
      N.err.replaceChildren(...(err ? [h('div', { class: 'error-box small', text: err.message + (err.attempts ? '\nTried: ' + err.attempts : '') })] : []));
    }
    setText(N.strategy, state.strategy ? 'Playing via ' + state.strategy : '');
  }

  function openNp() {
    if (!state.current || np.classList.contains('open')) return;
    np.scrollTop = 0;
    np.style.transform = '';
    np.classList.add('open');
    document.body.classList.add('np-open');
    lastSec = -1; lastRangeAt = 0;
    kick();
    feedLyrics();
    if (N.lyrics) N.lyrics.setVisible(true);
  }
  function closeNp() {
    setLyricsFull(false);
    if (N.lyrics) N.lyrics.setVisible(false);
    np.classList.remove('dragging');
    np.style.transform = '';
    np.classList.remove('open');
    document.body.classList.remove('np-open');
    kick();
  }
  const npOpen = () => np.classList.contains('open');

  /** Swipe down on the header/artwork closes now playing. */
  function initSwipe(zone) {
    let id = null, y0 = 0, t0 = 0, dy = 0, active = false;
    zone.addEventListener('pointerdown', e => {
      if (e.button || e.target.closest('button') || !npOpen()) return;
      id = e.pointerId; y0 = e.clientY; t0 = performance.now(); dy = 0; active = false;
      try { zone.setPointerCapture(id); } catch (err) { /* ignore */ }
    }, { passive: true });
    zone.addEventListener('pointermove', e => {
      if (e.pointerId !== id) return;
      dy = Math.max(0, e.clientY - y0);
      if (!active && dy > 8) { active = true; np.classList.add('dragging'); }
      if (active) np.style.transform = 'translate3d(0,' + dy + 'px,0)';
    }, { passive: true });
    const end = e => {
      if (e.pointerId !== id) return;
      id = null;
      if (!active) return;
      active = false;
      const v = dy / Math.max(1, performance.now() - t0);
      np.classList.remove('dragging');
      if (dy > 140 || (v > .5 && dy > 40)) closeNp();
      else np.style.transform = '';
    };
    zone.addEventListener('pointerup', end, { passive: true });
    zone.addEventListener('pointercancel', end, { passive: true });
  }

  // ---------- progress (interpolated) ----------
  const prog = { pos: 0, dur: 0, playing: false, at: 0, id: null };
  let raf = 0, lastSec = -1, lastRangeAt = 0, seeking = false;
  const position = () => prog.playing ? Math.min(prog.dur || Infinity, prog.pos + performance.now() - prog.at) : prog.pos;

  function syncProgress() {
    const id = state.current ? state.current.id : null;
    const pos = state.positionMs || 0, dur = state.durationMs || 0;
    const playing = !!state.isPlaying && state.state !== 'buffering';
    const drift = Math.abs(position() - pos);
    // Ignore small jitter from the poll's latency so the bar never steps backwards.
    if (id !== prog.id || dur !== prog.dur || playing !== prog.playing || drift > 400) {
      prog.pos = pos; prog.at = performance.now();
    }
    if (dur !== prog.dur) { N.range.max = String(Math.max(1, dur)); setText(N.dur, fmtTime(dur || null)); }
    prog.id = id; prog.dur = dur; prog.playing = playing;
    kick();
  }

  function paintProgress(p) {
    const f = prog.dur ? Math.max(0, Math.min(1, p / prog.dur)) : 0;
    if (!mini.classList.contains('hidden')) M.fill.style.transform = 'scaleX(' + f.toFixed(4) + ')';
    if (npOpen() && !seeking) {
      N.fill.style.transform = 'scaleX(' + f.toFixed(4) + ')';
      N.knob.style.transform = 'translateX(' + (f * 100).toFixed(3) + '%)';
      const sec = Math.floor(p / 1000);
      if (sec !== lastSec) { lastSec = sec; setText(N.pos, fmtTime(p)); }
      const now = performance.now();
      if (now - lastRangeAt > 250) { lastRangeAt = now; N.range.value = String(Math.round(p)); }
    }
  }

  function frame() {
    raf = 0;
    paintProgress(position());
    if (prog.playing && !document.hidden && (npOpen() || !mini.classList.contains('hidden'))) raf = requestAnimationFrame(frame);
  }
  function kick() { if (!raf) raf = requestAnimationFrame(frame); }
  document.addEventListener('visibilitychange', () => { if (!document.hidden) kick(); });

  function initSeek() {
    const show = () => {
      const v = +N.range.value, f = prog.dur ? Math.min(1, v / prog.dur) : 0;
      N.fill.style.transform = 'scaleX(' + f.toFixed(4) + ')';
      N.knob.style.transform = 'translateX(' + (f * 100).toFixed(3) + '%)';
      setText(N.pos, fmtTime(v));
    };
    const stop = () => { if (!seeking) return; seeking = false; N.seek.classList.remove('active'); lastSec = -1; kick(); };
    N.range.addEventListener('pointerdown', () => { seeking = true; N.seek.classList.add('active'); }, { passive: true });
    N.range.addEventListener('input', () => { seeking = true; N.seek.classList.add('active'); show(); });
    N.range.addEventListener('change', () => {
      const ms = +N.range.value;
      Native.call('player.seek', { ms }).catch(e => toast(e.message, { error: true }));
      prog.pos = ms; prog.at = performance.now();
      stop();
    });
    N.range.addEventListener('pointerup', () => setTimeout(stop, 0), { passive: true });
    N.range.addEventListener('pointercancel', stop, { passive: true });
  }

  function sleepLabel() {
    const s = state.sleep || {};
    if (s.endOfTrack) return 'End of track';
    if (s.endsAt) return Math.max(0, Math.ceil((s.endsAt - Date.now()) / 60000)) + ' min';
    return '';
  }

  function sleepMenu() {
    const set = p => Native.call('player.sleep', p).then(() => Native.call('player.state')).then(onState);
    const on = !!(state.sleep && (state.sleep.endsAt || state.sleep.endOfTrack));
    sheet('Sleep timer', [5, 15, 30, 45, 60, 90].map(m => ({ icon: 'timer', label: m + ' minutes', onClick: () => set({ minutes: m }) }))
      .concat([{ icon: 'music', label: 'End of this track', onClick: () => set({ endOfTrack: true }) },
        on ? { icon: 'x', label: 'Turn off', onClick: () => set({}) } : null]));
  }

  // Poll position while playing (state events cover everything else); also feeds extensions' "progress".
  setInterval(() => {
    if (state.isPlaying && !seeking) Native.call('player.state').then(onState).catch(() => {});
  }, 1000);

  // ---------- theme & add-ons ----------
  async function refreshTheme() { await Theme.apply(settings, Addons.list()); paintArt(); }
  async function reloadAddons() { await Addons.sync(); settings = await Native.call('settings.get'); await refreshTheme(); }

  // ---------- heartbeat for the native UI watchdog ----------
  setInterval(() => { Native.call('ui.heartbeat', { activeAddon: Addons.activeApp() }).catch(() => {}); }, 1000);

  // ---------- events ----------
  Native.on('player.state', onState);
  Native.on('player.error', e => toast(e.message, { error: true, duration: 6000 }));
  Native.on('player.sleep', () => Native.call('player.state').then(onState));
  Native.on('settings.changed', s => { settings = s; refreshTheme(); });
  Native.on('addons.changed', () => reloadAddons().then(() => { const c = stack[stack.length - 1]; if (c && ['addons', 'apps', 'appearance'].includes(c.name)) render(false); }));
  Native.on('library.changed', () => { const c = stack[stack.length - 1]; if (c && ['library', 'playlist'].includes(c.name)) { const y = view.scrollTop; render(false); restoreScroll(c, y); } Native.call('player.state').then(onState); });
  Native.on('app.resume', () => Native.call('player.state').then(onState).catch(() => {}));

  document.querySelectorAll('.nav button').forEach(b => b.addEventListener('click', () => {
    const cur = stack[stack.length - 1];
    if (cur && cur.name === b.dataset.nav && stack.length === 1 && view.scrollTop > 0) { view.scrollTo({ top: 0, behavior: UI.reduceMotion.matches ? 'auto' : 'smooth' }); return; }
    go(b.dataset.nav);
  }));
  document.getElementById('back').addEventListener('click', back);
  document.getElementById('open-search').addEventListener('click', () => go('search'));

  buildNp();

  async function start() {
    if (!Native.available) { view.replaceChildren(UI.errorBox(new Error('Native bridge unavailable: open this page inside the Modulo app.'))); return; }
    settings = await Native.call('settings.get');
    await refreshTheme();
    go('home');
    setTimeout(() => Native.call('ui.ready').catch(() => {}), 60);   // lets the launch logo go
    SettingsViews.offerRestore(settings).then(s => { settings = s; return Wrapped.onStart(s); }).then(() => SettingsViews.offerUpdate(settings)).catch(e => toast(e.message, { error: true }));
    Addons.sync().then(refreshTheme).catch(e => toast('Add-ons failed to load: ' + e.message, { error: true }));
    Native.call('player.state').then(onState).catch(() => {});
  }

  return { go, back, setTitle, start, refreshTheme, reloadAddons, artColors, get state() { return state; }, get settings() { return settings; } };
})();

App.start();
