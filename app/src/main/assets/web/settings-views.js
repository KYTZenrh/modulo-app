'use strict';
/* Settings, appearance, add-ons, marketplace, backup, diagnostics and test-harness views. */
const SettingsViews = (() => {
  const { h, icon, btn, toast, confirm, dialog, switchInput, errorBox, fmtTime } = UI;
  const PERM_TEXT = {
    'player:read': 'See what is playing and follow playback',
    'player:control': 'Control playback (play, pause, skip, seek)',
    'queue': 'Read and add to the queue',
    'library:read': 'Read your liked songs and playlists',
    'library:write': 'Change your liked songs',
    'storage': 'Store its own data on this device',
    'ui': 'Add buttons, menu entries and messages to the interface',
    'network': 'Connect to the internet (only the sites listed below)',
  };

  const set = (changes) => Native.call('settings.set', { changes }).catch(e => toast(e.message, { error: true }));
  const section = (title, ...children) => [h('h3', { text: title }), h('div', { class: 'card-box' }, ...children)];
  const settingRow = (label, sub, control) => h('div', { class: 'setting' }, h('div', { class: 'grow' }, h('div', { text: label }), sub ? h('div', { class: 'small muted', text: sub }) : null), control);
  const link = (label, sub, go, lead) => h('div', { class: 'setting', onclick: go, role: 'button' }, lead ? h('span', { class: 'lead' }, icon(lead, { size: 22 })) : null,
    h('div', { class: 'grow' }, h('div', { text: label }), sub ? h('div', { class: 'small muted', text: sub }) : null), h('span', { class: 'chev' }, icon('chevron-right', { size: 20 })));
  const check = on => h('span', { class: 'check' }, on ? icon('check', { size: 20 }) : null);
  const badge = (ok, text) => h('span', { class: 'badge ' + (ok ? 'ok' : 'bad') }, icon(ok ? 'check' : 'x'), text ? h('span', { text }) : null);

  // ---------- main settings ----------
  async function settings(root) {
    App.setTitle('Settings');
    const s = await Native.call('settings.get');
    const info = await Native.call('app.info');
    const addons = Addons.list();
    const wrappedStatus = await Native.call('wrapped.status');
    const backup = await Native.call('backup.status');
    // Wrapped can only be watched in December
    const wrappedYears = wrappedStatus.year ? wrappedStatus.years.filter(y => y <= wrappedStatus.year).reverse() : [];
    const modeSel = h('div', { class: 'segmented', role: 'radiogroup', 'aria-label': 'Mode' }, ['system', 'dark', 'light'].map(m => h('button', {
      class: (s.mode || 'system') === m ? 'active' : '', role: 'radio', 'aria-checked': String((s.mode || 'system') === m), text: m[0].toUpperCase() + m.slice(1),
      onclick: e => { modeSel.querySelectorAll('button').forEach(b => { b.classList.toggle('active', b === e.currentTarget); b.setAttribute('aria-checked', String(b === e.currentTarget)); }); set({ mode: m }); } })));
    root.replaceChildren(
      ...section('Appearance',
        settingRow('Mode', null, modeSel),
        link('Theme & color scheme', themeLabel(s, addons), () => App.go('appearance'), 'palette'),
        link('CSS snippets', addons.filter(a => a.type === 'snippet').length + ' installed', () => App.go('appearance'), 'sliders-horizontal'),
        link('Hide UI parts', (s.hiddenParts || []).length + ' hidden', () => App.go('hideparts'), 'eye-off')),
      ...section('Add-ons',
        link('Marketplace', 'Extensions, themes, snippets', () => App.go('marketplace'), 'store'),
        link('Installed add-ons', addons.length + ' installed', () => App.go('addons'), 'puzzle')),
      ...section('Playback',
        settingRow('On-device PO token', 'Generate YouTube attestation tokens locally (WebView, separate process). Unlocks more playback methods.', switchInput(s.poToken, v => set({ poToken: v }))),
        settingRow('SABR streaming (experimental)', 'Last-resort method for streams only available via SABR. Off by default.', switchInput(s.sabr, v => set({ sabr: v }))),
        settingRow('Stream check after start', 'Probe the end of each stream; switch method early if it would stop mid-track.', switchInput(s.canary, v => set({ canary: v }))),
        settingRow('Autoplay related tracks', 'Keeps the music going with songs in the same style, and mixes in a few of your liked songs that fit.', switchInput(s.autoplay, v => set({ autoplay: v }))),
        settingRow('Skip unplayable tracks', 'After showing the error, move on to the next track.', switchInput(s.skipOnError, v => set({ skipOnError: v })))),
      ...section('Lyrics sources',
        settingRow('BetterLyrics', 'Word-synced lyrics for songs in its cache. Sends title, artist and length to lyrics-api.boidu.dev. The data looks Apple Music-derived; its licensing is unclear.', switchInput(s.lyricsBetter, v => set({ lyricsBetter: v })))),
      ...section('Wrapped',
        settingRow('Collect listening data for Wrapped', 'Songs, artists, when and how long you listen. Stored only on this phone; your Wrapped opens on 1 December and closes when the month ends.',
          switchInput(!!s.wrappedConsent, v => set({ wrappedConsent: v }))),
        ...wrappedYears.map(y => link('Wrapped ' + y, y === wrappedStatus.year ? 'Your latest Wrapped' : 'Watch again', () => Wrapped.open(y), 'star')),
        settingRow('Delete Wrapped data', 'Removes every listening record kept for Wrapped.', btn('trash-2', 'Delete', async () => {
          if (!await confirm('Delete Wrapped data?', 'All listening records kept for Wrapped are deleted from this phone. This cannot be undone.', 'Delete', true)) return;
          await Native.call('wrapped.clear'); toast('Wrapped data deleted'); settings(root);
        }, 'danger'))),
      ...section('Backup',
        backup.supported ? settingRow('Automatic backup', 'Liked songs, playlists, history, Wrapped, settings and add-ons, saved to Documents/Modulo on this phone. The file stays when you uninstall Modulo. ' +
          (backup.lastAt ? 'Last backup: ' + new Date(backup.lastAt).toLocaleString() + '.' : 'No backup yet.'), switchInput(s.autoBackup, v => set({ autoBackup: v }))) : null,
        backup.supported ? settingRow('Back up now', null, btn('upload', 'Back up', async () => {
          try { await Native.call('backup.now'); toast('Saved to Documents/Modulo'); settings(root); } catch (e) { toast('Backup failed: ' + e.message, { error: true }); }
        })) : null,
        settingRow('Export configuration', 'Settings, add-ons and their data (optionally your library and Wrapped) as one file, wherever you choose.',
          btn('upload', 'Export', exportConfig)),
        settingRow('Restore from a file', 'A backup or an exported configuration. Replaces settings and add-ons; songs, playlists and Wrapped are added to what is here.', btn('download', 'Choose file', importConfig)),
        settingRow('Restore defaults', 'Removes every add-on, theme, snippet and setting in one tap. Your library is kept.',
          btn('rotate-ccw', 'Restore', restoreDefaults, 'danger'))),
      ...section('Reliability',
        link('Diagnostics', 'Playback log, method health, export', () => App.go('diagnostics'), 'activity'),
        info.debug ? link('Test harness', 'Measure success rate and time to first audio', () => App.go('harness'), 'flask-conical') : null),
      ...section('About',
        settingRow('Check for updates automatically', 'Asks GitHub for the newest version when the app opens. Nothing about you or your music is sent.', switchInput(s.updateCheck, v => set({ updateCheck: v }))),
        settingRow('Updates', 'You have Modulo ' + info.version + '.', btn('download', 'Check now', async () => {
          try { const u = await Native.call('update.check'); if (u.available) await showUpdate(u); else toast(u.latest ? 'You have the newest version' : 'No update found'); }
          catch (e) { toast('Update check failed: ' + e.message, { error: true }); }
        })),
        h('div', { class: 'small muted', style: { paddingTop: '12px' }, text: 'Modulo ' + info.version + ' · ' + info.device + ' · Android ' + info.android }),
        h('div', { class: 'small muted', style: { margin: '6px 0 12px' }, text: 'GPL-3.0. Uses InnerTubeX, QuackJS, NewPipeExtractor (GPL-3.0), Media3, OkHttp, Ktor (Apache-2.0), Rhino (MPL-2.0). PO-token page adapted from NewPipe/Metrolist (GPL-3.0).' })),
    );
  }

  function themeLabel(s, addons) {
    const t = addons.find(a => a.id === s.theme);
    return t && t.manifest ? t.manifest.name + (s.colorScheme ? ' · ' + s.colorScheme : '') : 'Built-in';
  }

  async function exportConfig() {
    const includeLibrary = await dialog('Export configuration', h('label', { class: 'row' }, (() => { const c = h('input', { type: 'checkbox', id: 'inclib' }); return c; })(), h('span', { text: 'Include liked songs, playlists, history and Wrapped' })),
      [{ label: 'Cancel', value: null }, { label: 'Export', primary: true, onClick: () => document.getElementById('inclib').checked }]);
    if (includeLibrary === null || includeLibrary === undefined) return;
    try { const r = await Native.call('config.export', { includeLibrary }); if (r.saved) toast('Configuration exported'); } catch (e) { toast(e.message, { error: true }); }
  }

  async function importConfig() {
    if (!await confirm('Import configuration?', 'Current add-ons and settings are replaced by the file. Your songs and playlists stay, and those in the file are added.', 'Choose file')) return;
    try { const r = await Native.call('config.import'); if (r.imported) { toast('Configuration imported'); await App.reloadAddons(); App.go('settings', null, true); } } catch (e) { toast('Import failed: ' + e.message, { error: true }); }
  }

  /** First start with an empty library: offer to bring back the backup an uninstall left behind. Resolves the settings. */
  async function offerRestore(s) {
    if (s.restoreAsked) return s;
    const st = await Native.call('backup.status');
    if (st.libraryEmpty) {
      const yes = await dialog('Had Modulo before?', h('p', { class: 'muted', text: 'If you uninstalled it, your liked songs, playlists and Wrapped may be in a backup in Documents/Modulo. Choose the newest “modulo-backup” file to bring them back.' }),
        [{ label: 'Start fresh', value: false }, { label: 'Restore', primary: true, value: true }]);
      if (yes === undefined) return s;   // dismissed with back: ask again next start
      if (yes) {
        try {
          const r = await Native.call('config.import');
          if (!r.imported) return s;
          toast('Welcome back! Your music is restored.'); await App.reloadAddons(); App.go('home', null, true);   // Home was drawn before the history came back
        } catch (e) { toast('Restore failed: ' + e.message, { error: true }); return s; }
      }
    }
    return Native.call('settings.set', { changes: { restoreAsked: true } });
  }

  /** Resolves false when the user chose "Later". */
  async function showUpdate(u) {
    const yes = await dialog('Modulo ' + u.latest + ' is ready', h('div', {},
      u.notes ? h('p', { class: 'muted', style: { whiteSpace: 'pre-wrap', maxHeight: '40vh', overflowY: 'auto' }, text: u.notes }) : null,
      h('p', { class: 'small muted', text: 'Your music and settings stay. Android asks before installing; the first time, it also asks you to allow installs from Modulo.' })),
      [{ label: 'Later', value: false }, { label: 'Update', primary: true, value: true }]);
    if (!yes) return false;
    toast('Downloading Modulo ' + u.latest + '…', { duration: 6000 });
    try { await Native.call('update.install'); } catch (e) { toast('Update failed: ' + e.message, { error: true }); }
    return true;
  }

  /** On start: offers a new version once; "Later" waits for the next version or Settings. */
  async function offerUpdate(s) {
    if (!s.updateCheck || UI.backStack.length || document.querySelector('.wr')) return;   // not on top of another dialog
    const u = await Native.call('update.check').catch(() => null);                         // offline: try next start
    if (!u || !u.available || u.latest === s.updateLater || UI.backStack.length) return;
    if (!await showUpdate(u)) await Native.call('settings.set', { changes: { updateLater: u.latest } });
  }

  async function restoreDefaults() {
    if (!await confirm('Restore defaults?', 'Every add-on, theme, snippet, their stored data and all settings will be removed. Your library (likes, playlists) stays.', 'Restore', true)) return;
    await Native.call('addons.restoreDefaults');
    await App.reloadAddons();
    toast('Defaults restored');
    App.go('settings', null, true);
  }

  // ---------- appearance ----------
  async function appearance(root) {
    App.setTitle('Appearance');
    const s = await Native.call('settings.get');
    const addons = Addons.list();
    const themes = addons.filter(a => a.type === 'theme' && a.manifest);
    const snippets = addons.filter(a => a.type === 'snippet' && a.manifest);
    const current = themes.find(t => t.id === s.theme);
    const themeItems = [h('div', { class: 'setting', onclick: () => set({ theme: null, colorScheme: null }).then(() => appearance(root)) },
      h('div', { class: 'grow', text: 'Built-in' }), check(!s.theme))].concat(themes.map(t => h('div', { class: 'setting',
      onclick: async () => { if (!t.enabled) await Native.call('addons.setEnabled', { id: t.id, enabled: true }); await set({ theme: t.id, colorScheme: null }); appearance(root); } },
      h('div', { class: 'grow' }, h('div', { text: t.manifest.name }), h('div', { class: 'small muted', text: t.manifest.description || '' })), check(s.theme === t.id))));
    const schemes = current ? Object.keys(current.manifest.schemes || {}) : [];
    root.replaceChildren(
      ...section('Theme', ...themeItems),
      ...(schemes.length ? section('Color scheme', ...schemes.map(n => h('div', { class: 'setting', onclick: () => set({ colorScheme: n }).then(() => appearance(root)) },
        h('div', { class: 'grow', text: n }), check((s.colorScheme || schemes[0]) === n)))) : []),
      ...section('CSS snippets', ...(snippets.length ? snippets.map(sn => settingRow(sn.manifest.name, sn.manifest.description,
        switchInput(sn.enabled, v => Native.call('addons.setEnabled', { id: sn.id, enabled: v })))) : [h('div', { class: 'muted', text: 'No snippets installed.' })])),
      h('div', { style: { marginTop: '16px' } }, btn('store', 'Get themes & snippets', () => App.go('marketplace', { tab: 'theme' }))),
    );
  }

  async function hideParts(root) {
    App.setTitle('Hide UI parts');
    const s = await Native.call('settings.get');
    const hidden = new Set(s.hiddenParts || []);
    root.replaceChildren(...section('Hidden parts', ...Object.entries(Theme.PARTS).map(([k, label]) => settingRow(label, null, switchInput(hidden.has(k), v => {
      v ? hidden.add(k) : hidden.delete(k); set({ hiddenParts: [...hidden] });
    })))));
  }

  // ---------- add-on management ----------
  async function addonsView(root) {
    App.setTitle('Installed add-ons');
    const list = await Addons.sync();
    if (!list.length) { root.replaceChildren(UI.empty('puzzle', 'No add-ons installed.', h('button', { class: 'btn', text: 'Open Marketplace', onclick: () => App.go('marketplace') }))); return; }
    root.replaceChildren(h('div', { class: 'list', style: { paddingTop: '4px' } }, list.map(a => h('div', { class: 'card-box addon-card' },
      h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { class: 't1', text: a.manifest ? a.manifest.name : a.id }),
        h('div', { class: 'small muted', text: a.type + ' · v' + a.version + ' · ' + a.id })),
        switchInput(a.enabled, async v => { try { await Native.call('addons.setEnabled', { id: a.id, enabled: v }); } catch (e) { toast(e.message, { error: true }); } })),
      a.error ? h('div', { class: 'error-box small', text: a.error }) : null,
      (a.permissions || []).length ? h('div', { class: 'small muted', style: { marginTop: '6px' }, text: 'Permissions: ' + a.permissions.join(', ') + ((a.network || []).length ? ' (' + a.network.join(', ') + ')' : '') }) : null,
      h('div', { class: 'row', style: { marginTop: '10px', gap: '8px' } },
        a.type === 'app' && a.enabled && a.manifest ? h('button', { class: 'btn', text: 'Open', onclick: () => App.go('app', { id: a.id }) }) : null,
        h('button', { class: 'btn danger', onclick: async () => {
        if (!await confirm('Uninstall ' + a.id + '?', 'Its files, stored data and effects are removed.', 'Uninstall', true)) return;
        await Native.call('addons.uninstall', { id: a.id }); toast('Uninstalled'); addonsView(root);
      } }, icon('trash-2'), h('span', { text: 'Uninstall' })))))));
  }

  // ---------- marketplace ----------
  let mpTab = 'extension', mpCatalog = null;
  async function marketplace(root, params) {
    App.setTitle('Marketplace');
    if (params && params.tab) mpTab = params.tab;
    const urls = await Native.call('addons.catalogs');
    if (!mpCatalog || !urls.includes(mpCatalog)) mpCatalog = urls[0];
    const sel = h('select', { onchange: e => { mpCatalog = e.target.value; marketplace(root); } }, urls.map(u => h('option', { value: u, text: u.startsWith('bundled:') ? 'Bundled catalog (offline)' : u, selected: u === mpCatalog })));
    const tabs = h('div', { class: 'chips' }, [['extension', 'Extensions'], ['theme', 'Themes'], ['snippet', 'Snippets']].map(([k, l]) =>
      h('button', { class: 'chip' + (mpTab === k ? ' active' : ''), text: l, onclick: () => { mpTab = k; marketplace(root); } })));
    const body = h('div');
    root.replaceChildren(h('div', { class: 'row', style: { margin: '4px 0 8px' } }, h('div', { class: 'grow' }, sel), btn('plus', 'Source', () => addCatalog(root))), tabs, body);
    Views.asyncView(body, () => Native.call('addons.fetchCatalog', { url: mpCatalog }), cat => {
      const entries = (cat.addons || []).filter(e => e.type === mpTab || (mpTab === 'extension' && e.type === 'app'));   // only added sources have apps
      if (!entries.length) return UI.empty('store', 'Nothing in this category.');
      return entries.map(e => entryCard(e, cat.url, root));
    }, () => UI.skeleton('rows', 4));
  }

  function entryCard(e, catalogUrl, root) {
    const inst = Addons.list().find(a => a.id === e.id);
    const actions = [];
    if (!inst) actions.push(btn('download', 'Install', () => install(e, catalogUrl, root), 'primary'));
    else {
      if (e.updateAvailable) actions.push(h('button', { class: 'btn primary', text: 'Update to ' + e.version, onclick: () => install(e, catalogUrl, root) }));
      actions.push(h('button', { class: 'btn', text: inst.enabled ? 'Disable' : 'Enable', onclick: async () => { await Native.call('addons.setEnabled', { id: e.id, enabled: !inst.enabled }); marketplace(root); } }));
      actions.push(h('button', { class: 'btn danger', onclick: async () => {
        if (!await confirm('Uninstall ' + e.name + '?', 'Its files, stored data and effects are removed.', 'Uninstall', true)) return;
        await Native.call('addons.uninstall', { id: e.id }); toast('Uninstalled'); marketplace(root);
      } }, icon('trash-2'), h('span', { text: 'Uninstall' })));
    }
    return h('div', { class: 'card-box addon-card' },
      h('div', { class: 'row' }, h('div', { class: 'grow' }, h('div', { class: 't1', text: e.name }), h('div', { class: 'small muted', text: 'v' + e.version + ' · ' + (e.author || 'unknown author') })),
        inst ? badge(true, 'Installed ' + inst.version) : null),
      h('p', { class: 'muted small', text: e.description || '' }),
      (e.permissions || []).length ? h('div', { class: 'small muted', text: 'Needs: ' + e.permissions.join(', ') }) : null,
      h('div', { class: 'row wrap', style: { marginTop: '10px', gap: '8px' } }, actions));
  }

  async function install(e, catalogUrl, root) {
    const perms = e.permissions || [], net = e.network || [];
    if (perms.length) {
      const body = h('div', null, h('p', { class: 'muted', text: e.name + ' asks for:' }),
        h('ul', null, perms.map(p => h('li', { text: PERM_TEXT[p] || p }))),
        net.length ? h('p', { class: 'small', text: 'Internet access limited to: ' + net.join(', ') }) : null,
        h('p', { class: 'small muted', text: 'Add-ons run sandboxed and cannot read other add-ons\' data or Modulo\'s private data. You can disable or uninstall it any time.' }));
      if (!await dialog('Allow ' + e.name + '?', body, [{ label: 'Cancel', value: false }, { label: 'Allow & install', primary: true, value: true }])) return;
    }
    try {
      toast('Installing ' + e.name + '…');
      await Native.call('addons.install', { catalog: catalogUrl, id: e.id, permissions: perms, network: net });
      await App.reloadAddons();
      toast(e.name + ' installed');
      if (e.type === 'theme' && await confirm('Apply theme?', 'Switch to ' + e.name + ' now?', 'Apply')) await set({ theme: e.id, colorScheme: null });
      marketplace(root);
    } catch (err) { toast('Install failed: ' + err.message, { error: true, duration: 6000 }); }
  }

  async function addCatalog(root) {
    const url = await UI.prompt('Add catalog source', 'https://raw.githubusercontent.com/', 'https://…/index.json');
    if (!url) return;
    const s = await Native.call('settings.get');
    await set({ catalogs: [...new Set([...(s.catalogs || []), url.trim()])] });
    mpCatalog = url.trim(); marketplace(root);
  }

  // ---------- diagnostics ----------
  async function diagnostics(root) {
    App.setTitle('Diagnostics');
    const info = await Native.call('app.info');
    const health = await Native.call('diag.health');
    const filter = h('input', { placeholder: 'Filter by video id (optional)' });
    const list = h('div');
    const load = async () => {
      const ev = await Native.call('diag.events', { limit: 300, videoId: filter.value.trim() || null });
      list.replaceChildren(ev.length ? h('div', null, ev.map(eventRow)) : h('div', { class: 'empty', text: 'No events.' }));
    };
    filter.addEventListener('change', load);
    root.replaceChildren(
      h('div', { class: 'row wrap', style: { margin: '4px 0', gap: '8px' } },
        btn('upload', 'Export', () => Native.call('diag.export').catch(e => toast(e.message, { error: true })), 'primary'),
        btn('refresh-cw', 'Refresh', () => diagnostics(root)),
        btn('trash-2', 'Clear', async () => { if (await confirm('Clear diagnostics?', 'All logged events are deleted.', 'Clear', true)) { await Native.call('diag.clear'); diagnostics(root); } }, 'danger'),
        info.debug ? h('button', { class: 'btn', text: 'Force URL expiry', title: 'Debug: break the current stream URL and reload at the same position (P2 test)',
          onclick: async () => toast((await Native.call('player.forceExpiry')).result) }) : null),
      h('h3', { text: 'Playback methods (in order)' }),
      h('div', { class: 'card-box' }, health.map(x => h('div', { class: 'setting' },
        h('div', { class: 'grow' }, h('div', { text: x.strategy }), h('div', { class: 'small muted', text: (info.strategies.find(s => s.id === x.strategy) || {}).description || '' })),
        !x.enabled ? h('span', { class: 'badge', text: 'off' }) : x.demotedUntil ? h('span', { class: 'badge bad', text: 'demoted' })
          : h('span', { class: 'row', style: { gap: '4px' } }, badge(true, String(x.successes)), badge(false, String(x.failures)))))),
      h('h3', { text: 'Events (newest first)' }), filter, list);
    load();
  }

  function eventRow(e) {
    const bad = !!e.kind;
    const when = new Date(e.ts).toLocaleTimeString();
    const head = [e.phase, e.event, e.strategy, e.httpStatus ? 'HTTP ' + e.httpStatus : null, e.kind].filter(Boolean).join(' · ');
    const extra = ['client', 'ttfaMs', 'ms', 'resumeMs', 'positionDeltaMs', 'network'].filter(k => e[k] != null).map(k => k + '=' + e[k]).join(' ');
    return h('div', { class: 'item', style: { alignItems: 'flex-start' } },
      badge(!bad),
      h('div', { class: 'grow' }, h('div', { class: 'small', text: when + ' · ' + (e.videoId || '–') + ' · ' + head }),
        e.message ? h('div', { class: 'small muted', style: { wordBreak: 'break-word' }, text: e.message.slice(0, 400) }) : null,
        extra ? h('div', { class: 'small muted', text: extra + ' · v' + e.appVersion }) : null));
  }

  // ---------- harness ----------
  let harnessIds = '';
  async function harness(root) {
    App.setTitle('Test harness');
    const info = await Native.call('app.info');
    const ids = h('textarea', { placeholder: 'One YouTube video id or URL per line (your fail list)' }); ids.value = harnessIds;
    ids.addEventListener('input', () => harnessIds = ids.value);
    const mode = h('select', null, [['start', 'Until first audio (+ stream check)'], ['seek', 'Seek to 50% and 95%'], ['full', 'Play every track to the end']].map(([v, l]) => h('option', { value: v, text: l })));
    const strat = h('select', null, [h('option', { value: '', text: 'Full chain (normal)' })].concat(info.strategies.map(s => h('option', { value: s.id, text: 'Only ' + s.id }))));
    const label = h('input', { placeholder: 'Label, e.g. wifi or mobile', value: 'run' });
    const mute = switchInput(true, () => {});
    const progress = h('div', { class: 'card-box small' });
    const reports = h('div');
    const refresh = async () => {
      const p = await Native.call('harness.progress');
      progress.textContent = p.running ? 'Running ' + (p.index + 1) + '/' + p.total + ': ' + p.current : (p.summary ? 'Last run: ' + JSON.stringify(p.summary) : 'Idle');
      const list = await Native.call('harness.reports');
      reports.replaceChildren(...list.map(r => h('div', { class: 'item', onclick: () => showReport(r.file) },
        h('div', { class: 'grow' }, h('div', { text: r.file }), h('div', { class: 'small muted', text: new Date(r.modified).toLocaleString() })), h('span', { class: 'trail' }, icon('chevron-right', { size: 20 })))));
    };
    root.replaceChildren(ids, h('div', { style: { height: '8px' } }), mode, h('div', { style: { height: '8px' } }), strat, h('div', { style: { height: '8px' } }), label,
      h('div', { class: 'setting' }, h('div', { class: 'grow', text: 'Mute while testing' }), mute),
      h('div', { class: 'row' },
        h('button', { class: 'btn primary', onclick: async () => {
          const list = ids.value.split(/[\s,]+/).filter(Boolean);
          try { await Native.call('harness.start', { ids: list, mode: mode.value, label: label.value, strategy: strat.value || null, mute: mute.checked }); toast('Harness started'); refresh(); }
          catch (e) { toast(e.message, { error: true }); }
        } }, icon('play', { fill: true }), h('span', { text: 'Start' })),
        h('button', { class: 'btn', text: 'Cancel', onclick: () => Native.call('harness.cancel').then(refresh) }),
        h('button', { class: 'btn', text: 'Refresh', onclick: refresh })),
      h('h3', { text: 'Progress' }), progress, h('h3', { text: 'Reports' }), reports);
    refresh();
  }

  async function showReport(file) {
    const r = await Native.call('harness.report', { file });
    const body = h('div', null,
      h('div', { class: 'small', text: [r.label, r.mode, r.strategy, r.network, r.device].join(' · ') }),
      h('pre', { class: 'log', text: JSON.stringify(r.summary, null, 1) }),
      ...r.results.map(x => h('div', { class: 'item', style: { alignItems: 'flex-start' } },
        badge(!!x.ok),
        h('div', { class: 'grow small' }, h('div', { text: x.id + (x.ok ? ' · ' + x.ttfaMs + ' ms · ' + x.strategy + ' (' + (x.client || '?') + ')' : ' · ' + x.failureKind) }),
          h('div', { class: 'muted', text: [x.message, x.canary, x.seek50 && 'seek50 ' + x.seek50, x.seek95 && 'seek95 ' + x.seek95, x.outcome && 'end: ' + x.outcome + ' @' + fmtTime(x.stoppedAtMs)].filter(Boolean).join(' · ') })))));
    dialog(file, body, [{ label: 'Export', onClick: () => Native.call('harness.export', { file }).then(() => false) }, { label: 'Close', primary: true }]);
  }

  return { offerRestore, offerUpdate, settings, appearance, hideParts, addonsView, marketplace, diagnostics, harness, errorBox };
})();
