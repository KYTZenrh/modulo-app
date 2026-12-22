'use strict';
/*
 * Lyrics view for the Now Playing screen (card and full-screen mode). Written from scratch for Modulo.
 *
 * Rendering: lines, words, background-vocal sub-lines and interlude dots are built once per track.
 * One requestAnimationFrame loop drives an interpolated clock (LyricsCore.Clock) and touches only the
 * active line (words, background vocals) and the active interlude. Words are filled with a gradient
 * through the CSS variable --p (0..1) clipped to the text. For real word timing, each word of the
 * active line also gets a lift, a scale and a glow driven by small damped springs; per-letter fill
 * and a stronger glow for long words. Estimated and approximate timing get the fill only, so they do
 * not pretend to be precise. Layout is never read per frame: line offsets are cached and
 * invalidated on resize / re-render.
 *
 * Offsets: the per-track manual offset is a lyrics delay in ms (t = clock - offset; + shows lyrics
 * later). It is loaded from / saved to the native bridge (lyrics.offset.get / .set).
 */
(function (root) {
  const { h } = UI;
  const GAP_MS = 2500;        // minimum gap that gets an interlude
  const DOT_OUT_MS = 250;     // dots shrink away this long before the next line
  const clamp01 = x => x < 0 ? 0 : x > 1 ? 1 : x;
  const mql = q => (window.matchMedia ? window.matchMedia(q) : { matches: false, addEventListener() {} });

  /** Exact-ish damped spring step (semi-implicit Euler, sub-stepped); mutates o.x / o.v. */
  function spring(o, target, dt) {
    const K = 170, C = 20;                      // slightly under-damped
    const n = dt > 0.02 ? 2 : 1, d = dt / n;
    for (let i = 0; i < n; i++) { o.v += (-K * (o[0] - target) - C * o.v) * d; o[0] += o.v * d; }
  }
  const settled = (s, target) => Math.abs(s[0] - target) < 0.0008 && Math.abs(s.v) < 0.004;

  // Target curves as a function of word progress p (0 before, 1 after).
  const tScale = p => p <= 0 ? 0.96 : p >= 1 ? 1 : p < 0.5 ? 0.96 + 0.07 * (p / 0.5) : 1.03 - 0.03 * ((p - 0.5) / 0.5);
  const tLift = p => p <= 0 || p >= 1 ? 0 : -0.06 * Math.sin(Math.PI * Math.min(1, p * 1.25));
  const tGlow = p => p <= 0 || p >= 1 ? 0 : Math.sin(Math.PI * p);

  class LyricsView {
    /** @param {HTMLElement} el container  @param {{onSeek:(ms:number)=>void}} opts */
    constructor(el, opts) {
      this.el = el;
      this.opts = opts || {};
      this.clock = new LyricsCore.Clock();
      this.model = null; this.trackKey = ''; this.trackId = null; this.artUrl = ''; this.token = 0;
      this.offset = 0; this.offsetTouched = false; this.saveTimer = 0;
      this.lines = []; this.active = -1; this.dotsActive = -1; this.focus = -2; this.lineEls = []; this.wordEls = [];
      this.visible = false; this.raf = 0; this.lastFrame = 0; this.userScrollAt = 0; this.resumeTimer = 0;
      this.full = false; this.springy = false; this.tops = null; this.bgFx = null; this.dirty = false;
      this.reduce = mql('(prefers-reduced-motion: reduce)');
      if (this.reduce.addEventListener) this.reduce.addEventListener('change', () => this.applyMode());
      el.classList.add('lyrics');
      this.header = h('div', { class: 'lyrics-head' });
      this.body = h('div', { class: 'lyrics-body' });
      el.replaceChildren(this.header, this.body);
      const markUser = () => {
        this.userScrollAt = performance.now();
        clearTimeout(this.resumeTimer);
        this.resumeTimer = setTimeout(() => { if (this.visible) this.scrollToActive(false); }, 2600);
      };
      for (const ev of ['touchstart', 'touchmove', 'wheel', 'pointerdown']) this.body.addEventListener(ev, markUser, { passive: true });
      this.tick = this.tick.bind(this);
      if (window.ResizeObserver) {
        this.ro = new ResizeObserver(() => { this.tops = null; if (this.visible) this.scrollToActive(true); });
        this.ro.observe(this.body);
      }
      const card = el.parentElement;
      if (card && window.MutationObserver) { this.mo = new MutationObserver(() => this.applyMode()); this.mo.observe(card, { attributes: true, attributeFilter: ['class'] }); }
    }

    // ---------- public API ----------

    /** Feed every player state (position, play/pause, track). Cheap; safe to call often. */
    update(state) {
      const t = state && state.current;
      const key = t ? [t.id, t.title, t.artist].join('|') : '';
      if (key !== this.trackKey) {
        this.trackKey = key; this.trackId = t ? t.id : null; this.artOverride = null; this.load(t);
      }
      // the host may upgrade a video frame to the song's square cover (overrideArtwork) for this track
      this.setArtwork(this.artOverride || (t ? (t.artwork || t.thumbnail || '') : ''));
      if (state && state.positionMs != null) this.clock.update(state.positionMs, !!state.isPlaying, performance.now(), state.speed || 1);
      this.schedule();
    }

    setVisible(v) {
      this.visible = !!v;
      this.applyMode();
      if (v) { this.scrollToActive(true); this.schedule(); }
      else { cancelAnimationFrame(this.raf); this.raf = 0; }
    }

    /** Optional: cover-art URL for the full-screen background (update() also derives it from state.current). */
    setArtwork(url) {
      url = url || '';
      if (url === this.artUrl) return;
      this.artUrl = url;
      if (this.bgFx) this.bgFx.layers.forEach(l => { l.style.backgroundImage = url ? 'url("' + url.replace(/"/g, '%22') + '")' : 'none'; });
      this.applyMode();
    }

    /** Cover for the current track that wins over state.current.artwork until the track changes. */
    overrideArtwork(url) { this.artOverride = url || null; this.setArtwork(url); }

    /** Optional: track id for the saved offset (update() also takes it from state.current.id). */
    setTrackId(id) { if (id !== this.trackId) { this.trackId = id; this.loadOffset(); } }

    // ---------- mode (full-screen, motion preferences, background) ----------

    applyMode() {
      const card = this.el.parentElement;
      const full = !!(card && card.classList.contains('full'));
      const reduce = !!this.reduce.matches;
      const springy = !!(this.model && this.model.kind === 'word' && !this.model.estimated && !this.model.approximate && !reduce);
      const changed = full !== this.full || springy !== this.springy;
      this.full = full; this.springy = springy;
      this.el.classList.toggle('reduced', reduce);
      this.el.classList.toggle('springy', springy);
      this.el.classList.toggle('is-full', full);
      // dynamic background: full-screen card only, never with reduced motion
      const wantBg = full && !reduce && !!this.artUrl && this.visible;
      if (wantBg && !this.bgFx && card) this.makeBg(card);
      if (this.bgFx) {
        this.bgFx.root.classList.toggle('paused', !this.visible || !full);
        if (!wantBg) { this.bgFx.root.remove(); this.bgFx = null; }
      }
      if (changed) { this.focus = -2; this.applyStates(true); this.tops = null; }
    }

    makeBg(card) {
      const root = h('div', { class: 'lyrics-bgfx', 'aria-hidden': 'true' });
      const layers = [0, 1, 2].map(i => {
        const l = h('div', { class: 'lyrics-bgl l' + i });
        l.style.backgroundImage = 'url("' + this.artUrl.replace(/"/g, '%22') + '")';
        return l;
      });
      root.append(...layers, h('div', { class: 'lyrics-bgshade' }));
      card.prepend(root);
      this.bgFx = { root, layers };
    }

    // ---------- loading ----------

    async load(track) {
      const my = ++this.token;
      this.model = null; this.lines = []; this.active = -1; this.dotsActive = -1; this.focus = -2;
      this.lineEls = []; this.wordEls = []; this.offset = 0; this.offsetTouched = false; this.tops = null;
      clearTimeout(this.saveTimer);
      this.applyMode();
      if (!track) { this.message('Nothing is playing'); return; }
      this.message('Looking for lyrics…', true);
      this.loadOffset();
      try {
        const m = await LyricsService.get(track);
        if (my !== this.token) return;
        this.render(m);
      } catch (e) {
        if (my === this.token) this.message(e.message || 'Lyrics are unavailable right now');
      }
    }

    loadOffset() {
      const id = this.trackId, my = this.token;
      if (id == null || typeof Native === 'undefined' || !Native.call) return;
      this.offsetTouched = false;
      Promise.resolve(Native.call('lyrics.offset.get', { id })).then(v => {
        if (my !== this.token || id !== this.trackId || this.offsetTouched) return;
        const n = Number(v && typeof v === 'object' ? v.ms : v);
        if (Number.isFinite(n)) { this.offset = n; this.showOffset(); this.focus = -2; this.schedule(); }
      }).catch(() => {});
    }

    saveOffset() {
      clearTimeout(this.saveTimer);
      const id = this.trackId, my = this.token;
      this.saveTimer = setTimeout(() => {
        if (id == null || typeof Native === 'undefined' || !Native.call) return;
        Promise.resolve(Native.call('lyrics.offset.set', { id, ms: Math.round(this.offset) })).then(v => {
          const n = Number(v && typeof v === 'object' ? v.ms : v);
          if (my === this.token && Number.isFinite(n) && n !== this.offset) { this.offset = n; this.showOffset(); }
        }).catch(() => {});
      }, 400);
    }

    changeOffset(ms) {
      this.offset = Math.max(-30000, Math.min(30000, ms));
      this.offsetTouched = true;
      this.showOffset(); this.saveOffset(); this.focus = -2; this.schedule();
    }

    message(text, loading) {
      this.header.replaceChildren();
      this.lines = []; this.lineEls = []; this.wordEls = [];
      this.body.replaceChildren(h('p', { class: 'lyrics-msg' + (loading ? ' loading' : ''), text }));
    }

    // ---------- building ----------

    /** Builds word spans into `box`; returns word states. Whitespace stays outside the inline-block spans. */
    buildWords(words, box, springy) {
      const out = [];
      let group = null;
      const flush = () => { group = null; };
      for (const w of words) {
        const raw = String(w.text == null ? '' : w.text);
        const lead = (raw.match(/^\s+/) || [''])[0];
        const trail = raw.length > lead.length ? (raw.match(/\s+$/) || [''])[0] : '';
        const core = raw.slice(lead.length, raw.length - trail.length);
        if (lead) { flush(); box.append(document.createTextNode(' ')); }
        if (!core) { if (!lead) box.append(document.createTextNode(' ')); continue; }
        if (!group) { group = h('span', { class: 'lw-g' }); box.append(group); }
        const el = h('span', { class: 'lw' });
        const st = { el, w, p: -1, letters: null, sc: [1], ly: [0], gl: [0], rest: true };
        st.sc.v = 0; st.ly.v = 0; st.gl.v = 0;
        const dur = (w.end || 0) - (w.start || 0);
        if (springy && dur >= 1000 && core.length <= 12) {
          el.classList.add('split');
          st.letters = Array.from(core).map(ch => { const s = h('span', { class: 'lc', text: ch }); s._p = -1; return s; });
          el.append(...st.letters);
        } else el.textContent = core;
        group.append(el);
        out.push(st);
        if (trail) { flush(); box.append(document.createTextNode(' ')); }
      }
      return out;
    }

    render(m) {
      this.model = m;
      this.header.replaceChildren();
      this.lines = []; this.lineEls = []; this.wordEls = []; this.tops = null;
      if (m.reason === 'waiting') { this.message('Waiting for track info…', true); this.model = null; return; }
      if (m.kind === 'none') { this.message('No lyrics found for this track'); return; }
      if (m.kind === 'instrumental') { this.message('Instrumental'); return; }
      if (m.kind === 'plain') {
        this.header.append(h('span', { class: 'lyrics-chip', text: 'Not synced' }));
        this.body.replaceChildren(h('div', { class: 'lyrics-plain', text: m.plain }));
        return;
      }
      this.applyMode();
      const springy = this.springy;
      if (m.approximate) this.header.append(h('span', { class: 'lyrics-chip warn', text: 'Approximate timing', title: 'This source has no timing at all; lines are spread over the song. Tap the line being sung to sync.' }));
      else if (m.estimated) this.header.append(h('span', { class: 'lyrics-chip', text: 'Estimated timing', title: 'This source has line timing only; word timing is estimated' }));
      else if (m.kind === 'word' && m.aligned === 'per-line') this.header.append(h('span', { class: 'lyrics-chip', text: 'Word timing aligned', title: 'Word timing comes from the album recording and is moved line by line onto this version using its synced lines. Words keep their real rhythm; line starts are as accurate as the synced lines.' }));
      else if (m.kind === 'word') this.header.append(h('span', { class: 'lyrics-chip', text: 'Word synced', title: 'This source has timing for every word' }));
      this.offsetLabel = h('span', { class: 'lyrics-offset' });
      this.header.append(
        h('button', { class: 'lyrics-nudge', 'aria-label': 'Lyrics earlier by half a second', text: '−', onclick: () => this.changeOffset(this.offset - 500) }),
        this.offsetLabel,
        h('button', { class: 'lyrics-nudge', 'aria-label': 'Lyrics later by half a second', text: '+', onclick: () => this.changeOffset(this.offset + 500) }));
      this.showOffset();
      this.el.classList.toggle('estimated', !!m.estimated);
      this.el.classList.toggle('approximate', !!m.approximate);

      const frag = document.createDocumentFragment();
      m.lines.forEach((line, i) => {
        // interlude dots before this line (also before the first line when it starts late)
        const gs = i === 0 ? 0 : Math.max(m.lines[i - 1].end || 0, m.lines[i - 1].start);
        let dots = null;
        if (line.start - gs >= GAP_MS && line.words && line.words.length) {
          dots = h('div', { class: 'lyrics-dots', 'aria-hidden': 'true' }, h('i'), h('i'), h('i'));
          dots._gs = gs; dots._ge = line.start; dots._d = [-1, -1, -1]; dots._kids = Array.from(dots.children);
          frag.append(dots);
        }
        const le = h('div', { class: 'lyrics-line' + (line.opposite ? ' opposite' : ''), 'data-i': i });
        const main = h('div', { class: 'lyrics-main' });
        let words = line.words;
        if (!words || !words.length) { le.classList.add('gap'); main.textContent = line.text || '…'; words = []; }
        const states = this.buildWords(words, main, springy);
        le.append(main);
        const bgs = (line.bg || []).map(b => {
          const bw = b.words && b.words.length ? b.words : (b.text ? [{ text: b.text, start: b.start, end: b.end }] : []);
          const box = h('div', { class: 'lyrics-bgv' });
          const st = this.buildWords(bw, box, false);
          le.append(box);
          return { start: b.start, end: b.end, box, states: st };
        });
        le.addEventListener('click', () => {
          if (m.approximate) {       // no real timing: tapping says "this line is being sung now"
            this.changeOffset(this.clock.now(performance.now()) - line.start);
          } else if (this.opts.onSeek) this.opts.onSeek(line.start);
        });
        this.lines.push({ line, el: le, main, states, bgs, dots, state: '', blur: -1, live: false });
        this.lineEls.push(le); this.wordEls.push(states.map(s => s.el));
        frag.append(le);
      });
      this.body.replaceChildren(frag);
      const src = m.source || {};
      this.body.append(h('div', { class: 'lyrics-credit', text: 'Lyrics: ' + (src.provider || 'LRCLIB') + (src.credit ? ' · ' + String(src.credit).replace(/^Source:\s*/i, '') : '') }));
      this.active = -1; this.dotsActive = -1; this.focus = -2;
      this.applyStates(true);
      this.schedule();
    }

    showOffset() {
      if (this.offsetLabel) this.offsetLabel.textContent = this.offset ? (this.offset > 0 ? '+' : '−') + (Math.abs(this.offset) / 1000).toFixed(1) + ' s' : 'Sync';
    }

    // ---------- loop ----------

    schedule() { if (!this.raf && this.visible && this.lines.length) this.raf = requestAnimationFrame(this.tick); }

    tick(now) {
      this.raf = 0;
      if (!this.visible || !this.lines.length) return;
      const dt = this.lastFrame ? Math.min(0.05, Math.max(0.001, (now - this.lastFrame) / 1000)) : 1 / 60;
      this.lastFrame = now;
      const t = this.clock.now(performance.now()) - this.offset;
      const lines = this.model.lines;
      const li = LyricsCore.lineAt(lines, t);
      // interlude: the dots before line li+1 while t is inside its gap; otherwise none
      let di = -1;
      const nx = this.lines[li + 1];
      if (nx && nx.dots && t >= nx.dots._gs && t < nx.dots._ge) di = li + 1;
      else if (li === -1 && this.lines[0] && this.lines[0].dots && t < this.lines[0].dots._ge) di = 0;
      if (li !== this.active || di !== this.dotsActive) this.setActive(li, di);
      let busy = false;
      if (di >= 0) this.updateDots(this.lines[di].dots, t);
      const cur = this.lines[this.active];
      if (cur && di < 0) busy = this.updateLine(cur, t, dt);
      else if (cur) { busy = this.updateLine(cur, t, dt); }
      if (this.clock.playing || busy) this.raf = requestAnimationFrame(this.tick); else this.lastFrame = 0;
    }

    /** Updates fills and springs of one line. Returns true while springs are still moving. */
    updateLine(L, t, dt) {
      let busy = this.updateWords(L.states, t, dt, this.springy);
      for (const b of L.bgs) if (this.updateWords(b.states, t, dt, false)) busy = true;
      return busy;
    }

    updateWords(states, t, dt, springy) {
      let busy = false;
      for (let k = 0; k < states.length; k++) {
        const s = states[k], w = s.w;
        const p = LyricsCore.wordProgress(w, t);
        if (p !== s.p && (Math.abs(p - s.p) >= 0.004 || p === 0 || p === 1)) {
          s.p = p;
          if (s.letters) {
            const n = s.letters.length;
            for (let i = 0; i < n; i++) {
              const lp = clamp01(p * n - i);
              const L = s.letters[i];
              if (L._p !== lp) { L._p = lp; L.style.setProperty('--p', lp.toFixed(3)); }
            }
          } else s.el.style.setProperty('--p', p.toFixed(3));
        }
        if (!springy) continue;
        if (s.rest && (p === 0 || p === 1) && s.p === p && s.sc[0] === (p ? 1 : 0.96)) continue;
        const ts = tScale(p), tl = tLift(p), tg = tGlow(p);
        spring(s.sc, ts, dt); spring(s.ly, tl, dt); spring(s.gl, tg, dt);
        const quiet = settled(s.sc, ts) && settled(s.ly, tl) && settled(s.gl, tg);
        if (quiet) { s.sc[0] = ts; s.ly[0] = tl; s.gl[0] = tg; s.sc.v = s.ly.v = s.gl.v = 0; }
        s.rest = quiet && (p === 0 || p === 1);
        if (!quiet) busy = true;
        this.paintWord(s);
      }
      return busy;
    }

    paintWord(s) {
      const sc = s.sc[0], ly = s.ly[0], g = Math.max(0, s.gl[0]) * (s.letters ? 1.7 : 1);
      const st = s.el.style;
      st.transform = (Math.abs(sc - 1) < 0.002 && Math.abs(ly) < 0.002) ? '' : 'translateY(' + ly.toFixed(3) + 'em) scale(' + sc.toFixed(3) + ')';
      st.filter = g < 0.02 ? '' : 'drop-shadow(0 0 ' + (g * 0.45).toFixed(2) + 'em rgba(255,255,255,' + Math.min(0.9, g * 0.55).toFixed(2) + '))';
    }

    resetWords(states) {
      for (const s of states) {
        s.p = -1; s.rest = true;
        s.sc[0] = 1; s.ly[0] = 0; s.gl[0] = 0; s.sc.v = s.ly.v = s.gl.v = 0;
        s.el.style.transform = ''; s.el.style.filter = '';
        s.el.style.removeProperty('--p');
        if (s.letters) for (const l of s.letters) { l._p = -1; l.style.removeProperty('--p'); }
      }
    }

    updateDots(d, t) {
      const pr = clamp01((t - d._gs) / Math.max(1, d._ge - d._gs));
      for (let k = 0; k < 3; k++) {
        const v = Math.round(clamp01(pr * 3 - k) * 100) / 100;
        if (d._d[k] !== v) { d._d[k] = v; d._kids[k].style.setProperty('--d', v); }
      }
      d.classList.toggle('out', d._ge - t < DOT_OUT_MS);
    }

    // ---------- states ----------

    setActive(li, di) {
      const prev = this.lines[this.active];
      this.active = li; this.dotsActive = di;
      if (prev && this.lines[li] !== prev) { this.resetWords(prev.states); prev.bgs.forEach(b => this.resetWords(b.states)); }
      const cur = this.lines[li];
      if (cur && cur !== prev) { this.resetWords(cur.states); cur.bgs.forEach(b => this.resetWords(b.states)); }
      this.applyStates(false);
      this.scrollToActive(false);
    }

    /** Idle / active / sung classes, blur by distance, dots state. Writes only what changed. */
    applyStates(force) {
      const li = this.active, di = this.dotsActive;
      const focus = di >= 0 ? di : li;
      const blurOn = this.full && !this.reduce.matches;
      for (let k = 0; k < this.lines.length; k++) {
        const L = this.lines[k];
        let s = k === li && di < 0 ? 'active' : k === li && di >= 0 ? 'past' : k < li ? 'past' : 'idle';
        if (k === li && di >= 0 && di > li) s = 'past';
        if (force || L.state !== s) {
          L.state = s;
          L.el.className = 'lyrics-line' + (L.line.opposite ? ' opposite' : '') + (L.el.classList.contains('gap') ? ' gap' : '') + (s === 'active' ? ' active' : s === 'past' ? ' past' : '');
        }
        const b = blurOn && focus >= 0 ? Math.min(Math.abs(k - focus), 4) * 1.1 : 0;
        if (force || L.blur !== b) { L.blur = b; L.el.style.setProperty('--b', b.toFixed(1) + 'px'); }
        if (L.dots) {
          const ds = k === di ? 'active' : k < di || (di < 0 && k <= li) ? 'done' : 'idle';
          if (force || L.dots._s !== ds) {
            L.dots._s = ds;
            L.dots.className = 'lyrics-dots ' + ds;
            if (ds !== 'active') L.dots._d = [-1, -1, -1], L.dots._kids.forEach(x => x.style.setProperty('--d', ds === 'done' ? 1 : 0));
          }
        }
      }
    }

    // ---------- scrolling ----------

    measure() {
      // one batched read of all offsets; invalidated on resize / re-render
      this.tops = this.lines.map(L => ({ line: L.el.offsetTop, dots: L.dots ? L.dots.offsetTop : -1 }));
    }

    scrollToActive(instant) {
      if (!this.lines.length || (this.active < 0 && this.dotsActive < 0)) return;
      if (!instant && performance.now() - this.userScrollAt < 2500) return;   // don't fight the user's scroll
      if (!this.tops) this.measure();
      const i = this.dotsActive >= 0 ? this.dotsActive : this.active;
      const entry = this.tops[i];
      if (!entry) return;
      const top = this.dotsActive >= 0 ? entry.dots : entry.line;
      const target = Math.max(0, top - this.body.clientHeight * 0.35);
      const reduce = this.reduce.matches;
      this.body.scrollTo({ top: target, behavior: instant || reduce ? 'auto' : 'smooth' });
    }
  }

  root.LyricsView = LyricsView;
})(window);
