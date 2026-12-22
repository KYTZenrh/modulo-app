'use strict';
/* Theme engine: light/dark mode, installed theme CSS + named color scheme, CSS snippets and
 * "hide built-in UI parts" toggles. Everything is applied live; reset removes every trace. */
const Theme = (() => {
  /** Built-in parts a user can hide (Settings > Hide UI parts). Keys become body classes "hide-<key>". */
  const PARTS = {
    'home-recent': 'Home: "Recently played" shelf',
    'home-charts': 'Home: trending charts',
    'nav-labels': 'Navigation labels',
    'nav-apps': 'Navigation: Apps tab',
    'mini-like': 'Mini player: like button',
    'np-sleep': 'Now playing: sleep timer button',
    'np-queue': 'Now playing: queue button',
    'np-strategy': 'Now playing: playback method line',
    'search-suggestions': 'Search suggestions',
  };
  let appliedVars = [];
  let lastKey = '';

  function setMode(mode) {
    const light = mode === 'light' || (mode === 'system' && window.matchMedia('(prefers-color-scheme: light)').matches);
    document.documentElement.dataset.mode = light ? 'light' : 'dark';
  }

  function setHidden(parts) {
    for (const k of Object.keys(PARTS)) document.body.classList.toggle('hide-' + k, parts.includes(k));
  }

  function clearVars() {
    for (const v of appliedVars) document.documentElement.style.removeProperty(v);
    appliedVars = [];
  }

  /** Applies settings + installed add-ons. Safe to call often; only touches what changed. */
  async function apply(settings, addons) {
    setMode(settings.mode || 'system');
    setHidden(settings.hiddenParts || []);
    const theme = addons.find(a => a.id === settings.theme && a.type === 'theme' && a.enabled && a.manifest);
    const snippets = addons.filter(a => a.type === 'snippet' && a.enabled && a.manifest);
    const key = JSON.stringify([theme && [theme.id, theme.version, settings.colorScheme], snippets.map(s => [s.id, s.version])]);
    if (key === lastKey) return;
    lastKey = key;

    // Theme CSS + scheme variables
    clearVars();
    const themeStyle = document.getElementById('mod-theme');
    if (theme) {
      try {
        const css = (await Native.call('addons.readFile', { id: theme.id, path: theme.manifest.main })).text;
        themeStyle.textContent = '/* theme: ' + theme.id + ' */\n' + css;
        const schemes = theme.manifest.schemes || {};
        const name = settings.colorScheme && schemes[settings.colorScheme] ? settings.colorScheme : Object.keys(schemes)[0];
        for (const [k, v] of Object.entries(name ? schemes[name] : {})) {
          document.documentElement.style.setProperty(k, v);
          appliedVars.push(k);
        }
      } catch (e) {
        themeStyle.textContent = '';
        UI.toast('Theme failed to load: ' + e.message, { error: true });
      }
    } else {
      themeStyle.textContent = '';
    }

    // Snippets (each in its own block so one bad snippet only breaks itself)
    const parts = [];
    for (const s of snippets) {
      try { parts.push('/* snippet: ' + s.id + ' */\n' + (await Native.call('addons.readFile', { id: s.id, path: s.manifest.main })).text); }
      catch (e) { UI.toast('Snippet ' + s.id + ' failed: ' + e.message, { error: true }); }
    }
    document.getElementById('mod-snippets').textContent = parts.join('\n');
  }

  /** A fingerprint of the computed look of key elements: used to verify "reset restores defaults exactly". */
  function fingerprint() {
    const probe = ['body', '#mini', '.nav', '.topbar', '#view'];
    const props = ['color', 'background-color', 'font-family', 'font-size', 'border-top-color', 'border-radius'];
    const vars = ['--bg', '--bg-elev', '--fg', '--accent', '--radius', '--font'];
    const root = getComputedStyle(document.documentElement);
    return JSON.stringify({
      vars: vars.map(v => root.getPropertyValue(v).trim()),
      els: probe.map(sel => { const el = document.querySelector(sel); if (!el) return null; const cs = getComputedStyle(el); return props.map(p => cs.getPropertyValue(p)); }),
      themeCss: document.getElementById('mod-theme').textContent.length,
      snippetCss: document.getElementById('mod-snippets').textContent.length,
      bodyClasses: [...document.body.classList].sort().join(' '),
    });
  }

  window.matchMedia('(prefers-color-scheme: light)').addEventListener('change', () => App.refreshTheme());
  return { PARTS, apply, fingerprint };
})();
