'use strict';
/* DOM helpers. All user-visible strings go through textContent (never innerHTML) so titles,
 * add-on labels and error messages cannot inject markup. Icons are built with createElementNS. */
const UI = (() => {
  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)');

  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v == null || v === false) continue;
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2), v);
      else if (k === 'style' && typeof v === 'object') Object.assign(el.style, v);
      else if (k in el && typeof v !== 'string') el[k] = v;
      else el.setAttribute(k, v === true ? '' : String(v));
    }
    for (const c of children.flat()) {
      if (c == null || c === false) continue;
      el.append(c instanceof Node ? c : document.createTextNode(String(c)));
    }
    return el;
  }

  /** An icon element (<svg>), or null for an unknown name. */
  function icon(name, opts) { return Icons.el(name, opts); }

  /** Icon for a known icon name, else the first two characters as text (add-on supplied icons). */
  function iconOrText(name, opts) {
    return Icons.has(name) ? Icons.el(name, opts) : h('span', { class: 'txt-ico', text: String(name || '').slice(0, 2) });
  }

  /** Icon button. */
  function iconBtn(name, label, onclick, cls, opts) {
    return h('button', { class: 'icon-btn' + (cls ? ' ' + cls : ''), 'aria-label': label, title: label, onclick }, icon(name, opts));
  }

  /** Button with a leading icon and a text label. */
  function btn(iconName, label, onclick, cls, extra) {
    return h('button', Object.assign({ class: 'btn' + (cls ? ' ' + cls : ''), onclick }, extra || {}), iconName ? icon(iconName) : null, h('span', { text: label }));
  }

  const uniq = list => [].concat(list).filter((v, i, a) => v && a.indexOf(v) === i);

  /**
   * Artwork box: a fixed-size element (no layout shift) with a placeholder icon, and a lazily
   * loaded <img> that fades in after decode. On error it tries the next URL, then keeps the
   * placeholder. opts: { cls, round, ph (placeholder icon), eager }
   */
  function art(srcs, opts = {}) {
    const list = uniq(srcs);
    const box = h('div', { class: (opts.cls || 'thumb') + (opts.round ? ' round' : '') }, icon(opts.ph || 'music', { cls: 'ph' }));
    if (!list.length) return box;
    const im = h('img', { alt: '', loading: opts.eager ? 'eager' : 'lazy', decoding: 'async', draggable: 'false' });
    let i = 0;
    im.addEventListener('load', () => {
      const shown = () => box.classList.add('loaded');
      if (im.decode) im.decode().then(shown, shown); else shown();
    });
    im.addEventListener('error', () => { if (++i < list.length) im.src = list[i]; else im.remove(); });
    im.src = list[0];
    box.append(im);
    return box;
  }

  /**
   * Updates a persistent artwork box (mini player, now playing, headers) without flashing: the new
   * image is decoded off-screen and swapped in; on failure the next URL is tried, then the placeholder.
   */
  // ---------- artwork sizing ----------
  const BUCKETS = [120, 240, 360, 544, 720, 1080, 1440];
  /** Device pixels the box needs, rounded up to a bucket (few distinct URLs -> HTTP cache hits). */
  function artPx(box) {
    const css = box.clientWidth || Math.min(window.innerWidth, 640) * 0.9;   // hidden now-playing: assume its size
    const want = css * (window.devicePixelRatio || 1);
    return BUCKETS.find(b => b >= want) || BUCKETS[BUCKETS.length - 1];
  }
  const GOOGLE = /^https:\/\/([a-z0-9-]+\.)*(googleusercontent|ggpht)\.com\//i;
  const YTIMG = /^https:\/\/i\d*\.ytimg\.com\/(?:vi|vi_webp)\/([A-Za-z0-9_-]{11})\/(maxresdefault|sddefault|hqdefault|mqdefault|default|hq720)\.(?:jpg|webp)$/;
  /**
   * Same image at the size this box needs. Google CDN: rewrite the w/h/s tokens of the "=…" parameter
   * string (verified 2026-11-14: the CDN serves the requested size up to the original, e.g. 1425 px).
   * i.ytimg.com: a ladder by size, because maxresdefault is missing for some videos (HTTP 404 with a
   * 120x90 grey image; setArt skips that): maxresdefault (1280x720) -> sddefault (640x480) -> hqdefault (480x360).
   */
  function sizedArt(url, px) {
    if (!url) return [];
    const y = YTIMG.exec(url);
    if (y) {
      const b = 'https://i.ytimg.com/vi/' + y[1] + '/';
      return px > 400 ? [b + 'maxresdefault.jpg', b + 'sddefault.jpg', b + 'hqdefault.jpg'] : [b + 'mqdefault.jpg', b + 'hqdefault.jpg'];
    }
    if (!GOOGLE.test(url)) return [url];
    const slash = url.lastIndexOf('/'), eq = url.indexOf('=', slash + 1);
    if (eq < 0) return [url];
    const tokens = url.slice(eq + 1).split('-').filter(Boolean);
    const rest = tokens.filter(t => !/^[whs]\d+$/.test(t));
    const w = tokens.find(t => /^w\d+$/.test(t)), hh = tokens.find(t => /^h\d+$/.test(t));
    let size;
    if (w && hh && w.slice(1) !== hh.slice(1)) {
      const W = +w.slice(1), H = +hh.slice(1);
      size = W >= H ? ['w' + px, 'h' + Math.round(H * px / W)] : ['w' + Math.round(W * px / H), 'h' + px];
    } else if (!w && !hh && tokens.some(t => /^s\d+$/.test(t))) size = ['s' + px];
    else size = ['w' + px, 'h' + px];
    return [url.slice(0, eq + 1) + size.concat(rest).join('-')];
  }

  const missing = new Set();   // i.ytimg URLs that answered with the 120x90 "missing" placeholder
  function setArt(box, srcs, ph) {
    const px = artPx(box);
    const list = uniq([].concat(...(srcs || []).map(u => sizedArt(u, px)))).filter(u => !missing.has(u));
    const key = list.join('\n');
    if (box.dataset.key === key && box.dataset.key !== undefined) return;
    box.dataset.key = key;
    if (!box.querySelector('.ph')) box.prepend(icon(ph || 'music', { cls: 'ph' }));
    const clear = () => { const old = box.querySelector('img'); if (old) old.remove(); box.classList.remove('loaded'); };
    let i = 0;
    const next = () => {
      if (box.dataset.key !== key) return;
      if (i >= list.length) { clear(); return; }
      const src = list[i++];
      const pre = new Image();
      pre.decoding = 'async';
      pre.onload = () => {
        // i.ytimg.com answers a missing size (often maxresdefault) with HTTP 404 plus a 120x90 grey
        // placeholder image, which still "loads": treat it as missing and try the next candidate.
        if (/^https:\/\/i\d?\.ytimg\.com\//.test(src) && pre.naturalWidth <= 120 && i < list.length) { missing.add(src); if (missing.size > 500) missing.delete(missing.values().next().value); next(); return; }
        const done = () => {
          if (box.dataset.key !== key) return;
          let im = box.querySelector('img');
          if (!im) { im = h('img', { alt: '', draggable: 'false' }); box.append(im); }
          const had = box.classList.contains('loaded');
          im.src = src;
          // 4:3 YouTube frames (sd/hq) carry letterbox bars for 16:9 videos: zoom them out of a square box
          im.classList.toggle('lb', /\/(sddefault|hqdefault)\.jpg$/.test(src));
          box.classList.add('loaded');
          if (had && !reduceMotion.matches && im.animate) im.animate([{ opacity: .3 }, { opacity: 1 }], { duration: 260, easing: 'ease-out' });
        };
        if (pre.decode) pre.decode().then(done, done); else done();
      };
      pre.onerror = next;
      pre.src = src;
    };
    next();
  }

  function fmtTime(ms) {
    if (ms == null || isNaN(ms) || ms < 0) return '–:––';
    const s = Math.floor(ms / 1000), m = Math.floor(s / 60);
    if (m >= 60) return Math.floor(m / 60) + ':' + String(m % 60).padStart(2, '0') + ':' + String(s % 60).padStart(2, '0');
    return m + ':' + String(s % 60).padStart(2, '0');
  }

  /** "1 hr 4 min" / "43 min" for a total duration. */
  function fmtTotal(ms) {
    const m = Math.round((ms || 0) / 60000);
    if (!m) return '';
    return m >= 60 ? Math.floor(m / 60) + ' hr ' + (m % 60) + ' min' : m + ' min';
  }

  function toast(text, opts = {}) {
    const t = h('div', { class: 'toast' + (opts.error ? ' error' : ''), role: 'status', text: String(text).slice(0, 300) });
    document.getElementById('toasts').append(t);
    const ms = Math.min(Math.max(opts.duration || 2600, 1000), 10000);
    setTimeout(() => t.classList.add('out'), ms);
    setTimeout(() => t.remove(), ms + 220);
  }

  /** Closes an overlay with a short fade, then removes it. */
  function dismiss(scrim) {
    if (scrim.classList.contains('closing')) return;
    scrim.classList.add('closing');
    setTimeout(() => scrim.remove(), reduceMotion.matches ? 0 : 170);
  }

  /** Bottom sheet menu. items: [{label, icon, onClick, danger}]; opts.head: Node shown at the top. */
  function sheet(title, items, opts = {}) {
    const scrim = h('div', { class: 'scrim', onclick: e => { if (e.target === scrim) close(); } });
    const close = () => dismiss(scrim);
    const s = h('div', { class: 'sheet', role: 'menu' },
      opts.head ? opts.head : title ? h('div', { class: 'sheet-title ellipsis', text: title }) : null,
      items.filter(Boolean).map((it, i) => h('button', { class: it.danger ? 'btn-danger' : '', role: 'menuitem', style: { animationDelay: Math.min(i, 10) * 22 + 40 + 'ms' },
        onclick: () => { close(); try { it.onClick(); } catch (e) { toast(e.message, { error: true }); } } },
        it.icon ? iconOrText(it.icon) : icon('puzzle'), h('span', { class: 'grow ellipsis', text: it.label }))));
    scrim.append(s);
    document.body.append(scrim);
    UI.backStack.push(close);
    return close;
  }

  /** Modal dialog. body: Node; buttons: [{label, primary, danger, onClick -> bool|Promise (false keeps open)}] */
  function dialog(title, body, buttons) {
    return new Promise(resolve => {
      const scrim = h('div', { class: 'scrim dialog-wrap' });
      const close = v => { dismiss(scrim); resolve(v); };
      const d = h('div', { class: 'dialog', role: 'dialog' }, h('h2', { text: title, style: { marginTop: '0' } }), body,
        h('div', { class: 'actions' }, buttons.map(b => h('button', {
          class: 'btn' + (b.primary ? ' primary' : '') + (b.danger ? ' danger' : ''), text: b.label,
          onclick: async () => { const r = b.onClick ? await b.onClick() : true; if (r !== false) close(b.value !== undefined ? b.value : r); }
        }))));
      scrim.append(d);
      document.body.append(scrim);
      UI.backStack.push(() => close(undefined));
    });
  }

  function confirm(title, text, okLabel = 'OK', danger = false) {
    return dialog(title, h('p', { class: 'muted', text }), [
      { label: 'Cancel', value: false },
      { label: okLabel, primary: !danger, danger, value: true },
    ]);
  }

  function prompt(title, value = '', placeholder = '') {
    const input = h('input', { value, placeholder });
    setTimeout(() => input.focus(), 50);
    return dialog(title, input, [{ label: 'Cancel', value: null }, { label: 'OK', primary: true, onClick: () => input.value }]);
  }

  function switchInput(checked, onChange) {
    const s = h('input', { type: 'checkbox', class: 'switch', role: 'switch' });
    s.checked = !!checked;
    s.addEventListener('change', () => onChange(s.checked, s));
    return s;
  }

  function errorBox(e) { return h('div', { class: 'error-box', text: (e && e.message) || String(e) }); }

  /** Empty state with an icon. */
  function empty(iconName, text, ...extra) { return h('div', { class: 'empty' }, icon(iconName || 'music'), h('div', { text }), ...extra); }

  /** Loading placeholders. kind: 'rows' | 'shelf' | 'header' */
  function skeleton(kind, n) {
    const line = (w, extra) => h('div', { class: 'sk-line', style: Object.assign({ width: w }, extra || {}) });
    const row = () => h('div', { class: 'sk-row' }, h('div', { class: 'sk-box' }), h('div', { class: 'grow' }, line('62%'), line('38%', { marginTop: '8px' })));
    if (kind === 'shelf') return h('div', { class: 'skeleton' }, line('40%', { height: '16px', margin: '26px 0 14px' }),
      h('div', { class: 'sk-shelf' }, Array.from({ length: n || 4 }, () => h('div', { class: 'sk-card' }, h('div', { class: 'sk-box' }), line('80%', { marginTop: '10px' }), line('50%', { marginTop: '6px' })))));
    if (kind === 'header') return h('div', { class: 'skeleton' },
      h('div', { class: 'sk-box', style: { width: 'min(62vw, 248px)', height: 'min(62vw, 248px)', margin: '12px auto 20px', borderRadius: 'var(--art-radius)' } }),
      line('55%', { height: '20px', margin: '0 auto' }), line('35%', { margin: '10px auto 24px' }), Array.from({ length: n || 6 }, row));
    return h('div', { class: 'skeleton' }, Array.from({ length: n || 8 }, row));
  }

  // ---------- artwork colors ----------
  const hexRgb = x => { const m = /^#?([0-9a-f]{6})$/i.exec(x || ''); if (!m) return null; const n = parseInt(m[1], 16); return [n >> 16 & 255, n >> 8 & 255, n & 255]; };
  const rgbHex = c => '#' + c.map(v => Math.round(Math.max(0, Math.min(255, v))).toString(16).padStart(2, '0')).join('');
  function rgbHsl([r, g, b]) {
    r /= 255; g /= 255; b /= 255;
    const max = Math.max(r, g, b), min = Math.min(r, g, b), l = (max + min) / 2;
    if (max === min) return [0, 0, l];
    const d = max - min, s = l > .5 ? d / (2 - max - min) : d / (max + min);
    const hh = max === r ? (g - b) / d + (g < b ? 6 : 0) : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
    return [hh / 6, s, l];
  }
  function hslRgb([hh, s, l]) {
    if (!s) return [l * 255, l * 255, l * 255];
    const q = l < .5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
    const f = t => { t = (t + 1) % 1; return 255 * (t < 1 / 6 ? p + (q - p) * 6 * t : t < .5 ? q : t < 2 / 3 ? p + (q - p) * (2 / 3 - t) * 6 : p); };
    return [f(hh + 1 / 3), f(hh), f(hh - 1 / 3)];
  }
  function lum(c) { const a = c.map(v => { v /= 255; return v <= .03928 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4); }); return .2126 * a[0] + .7152 * a[1] + .0722 * a[2]; }
  function contrast(a, b) { const x = lum(a), y = lum(b); return (Math.max(x, y) + .05) / (Math.min(x, y) + .05); }

  /**
   * Derives display colors from a native art.colors palette for the current mode.
   * tint: quiet background tint (white/near-black text stays AA); accent: progress/active color with
   * at least 3:1 against both the tint and the page background. Null when the palette is unusable.
   */
  function artPalette(c, light, bgHex, fgHex) {
    if (!c) return null;
    const pick = (...ks) => { for (const k of ks) { const v = hexRgb(c[k]); if (v) return v; } return null; };
    const bg = hexRgb(bgHex) || (light ? [250, 250, 250] : [11, 11, 12]);
    if (hexRgb(bgHex)) light = lum(bg) > .35;          // a theme's scheme may be light in dark mode
    const base = light ? pick('muted', 'dominant', 'lightVibrant', 'vibrant') : pick('darkMuted', 'darkVibrant', 'muted', 'dominant');
    const acc = light ? pick('darkVibrant', 'vibrant', 'dominant', 'darkMuted') : pick('vibrant', 'lightVibrant', 'dominant', 'muted');
    if (!base && !acc) return null;
    const fg = hexRgb(fgHex) || (light ? [17, 17, 19] : [244, 244, 245]);
    let tint = null;
    if (base) {
      const [hh, s] = rgbHsl(base);
      tint = hslRgb(light ? [hh, Math.min(s, .4), .88] : [hh, Math.min(s, .42), .19]);
      for (let i = 0; i < 10 && contrast(tint, fg) < 7; i++) { const t = rgbHsl(tint); t[2] += light ? .015 : -.015; tint = hslRgb(t); }
    }
    let accent = null;
    if (acc) {
      const [hh, s0] = rgbHsl(acc);
      if (s0 >= .14) {
        let l = light ? .4 : .66; const s = Math.min(s0, light ? .7 : .72);
        accent = hslRgb([hh, s, l]);
        for (let i = 0; i < 30 && (contrast(accent, bg) < 3.2 || (tint && contrast(accent, tint) < 3)); i++) { l += light ? -.02 : .02; accent = hslRgb([hh, s, l]); }
      }
    }
    return { tint: tint && rgbHex(tint), accent: accent && rgbHex(accent), art: rgbHex(base || acc), on: c.onDominant || null };
  }

  return { h, icon, iconOrText, iconBtn, btn, art, setArt, sizedArt, fmtTime, fmtTotal, toast, sheet, dialog, confirm, prompt, switchInput, errorBox, empty, skeleton,
    artPalette, reduceMotion, backStack: [] };
})();
