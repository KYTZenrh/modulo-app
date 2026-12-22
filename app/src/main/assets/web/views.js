'use strict';
/* Music views: home, search, album/playlist, artist, library, local playlist, queue. */
const Views = (() => {
  const { h, icon, iconBtn, btn, art, fmtTime, fmtTotal, toast, sheet, prompt, confirm, errorBox, empty, skeleton } = UI;

  /** Generic async view: shows a skeleton, then render(result) or an error box with Retry. */
  function asyncView(root, load, render, sk) {
    root.replaceChildren(sk ? sk() : skeleton('rows'));
    load().then(r => root.replaceChildren(...[].concat(render(r)))).catch(e => {
      root.replaceChildren(errorBox(e), btn('refresh-cw', 'Retry', () => asyncView(root, load, render, sk)));
    });
  }

  // Letterboxed 4:3 video thumbnails (hq/sddefault) look wrong in square tiles: try the 16:9 one first.
  const YT_BOXED = /^https:\/\/i\d*\.ytimg\.com\/vi\/([A-Za-z0-9_-]{11})\/(?:hq|sd)default\.jpg(?:\?.*)?$/;
  const unboxed = u => { const m = u && YT_BOXED.exec(u); return m ? 'https://i.ytimg.com/vi/' + m[1] + '/mqdefault.jpg' : null; };
  const thumbOf = t => [unboxed(t.thumbnail), t.thumbnail, t.artwork];
  const largeOf = t => [t.artwork, t.thumbnail];
  const isCurrent = t => !!(App.state.current && App.state.current.id === t.id);

  // ---------- track rows & menus ----------
  function trackRow(t, opts = {}) {
    const sub = [Names.artistOf(t), t.durationMs && !opts.noDuration ? fmtTime(t.durationMs) : null].filter(Boolean).join(' · ');
    const row = h('div', { class: 'item' + (isCurrent(t) ? ' playing' : ''), 'data-track': t.id, role: 'button',
      onclick: e => { if (!e.target.closest('.more')) opts.onPlay ? opts.onPlay() : Player.play([t], 0); } },
      opts.rank ? h('div', { class: 'rank', text: String(opts.rank) }) : null,
      art(thumbOf(t)),
      h('div', { class: 'grow' },
        h('div', { class: 't1 ellipsis', text: t.title || t.id }),
        h('div', { class: 't2 ellipsis', text: sub })),
      icon('audio-lines', { cls: 'eq', size: 18 }),
      iconBtn('ellipsis-vertical', 'More', () => trackMenu(t, opts.menuExtra), 'more', { size: 20 }));
    return row;
  }

  function trackList(tracks, extra, opts = {}) {
    if (!tracks.length) return empty(opts.emptyIcon || 'music', opts.emptyText || 'Nothing here yet.');
    return h('div', { class: 'list' }, tracks.map((t, i) => trackRow(t, { onPlay: () => opts.mix ? Player.mix(tracks, i) : Player.play(tracks, i), menuExtra: extra && extra(t, i), rank: opts.ranked ? i + 1 : 0 })));
  }

  function sheetHead(t) {
    return h('div', { class: 'sheet-head' }, art(thumbOf(t), { eager: true }),
      h('div', { class: 'grow' }, h('div', { class: 't1 ellipsis', text: t.title || t.id }), h('div', { class: 't2 ellipsis', text: Names.artistOf(t) })));
  }

  async function trackMenu(t, extra) {
    const liked = (await Native.call('library.likes')).some(x => x.id === t.id);
    sheet(t.title, [
      { icon: 'play', label: 'Play', onClick: () => Player.play([t], 0) },
      { icon: 'list-start', label: 'Play next', onClick: () => Native.call('player.enqueue', { tracks: [t], next: true }).then(() => toast('Playing next')) },
      { icon: 'list-end', label: 'Add to queue', onClick: () => Native.call('player.enqueue', { tracks: [t], next: false }).then(() => toast('Added to queue')) },
      { icon: liked ? 'heart-off' : 'heart', label: liked ? 'Remove from Liked' : 'Add to Liked', onClick: () => Native.call('library.setLiked', { track: t, liked: !liked }).then(() => toast(liked ? 'Removed' : 'Liked')) },
      { icon: 'list-plus', label: 'Add to playlist…', onClick: () => addToPlaylist(t) },
      t.artistId ? { icon: 'user', label: 'Go to artist', onClick: () => App.go('artist', { id: t.artistId }) } : null,
      ...(extra || []),
      ...Addons.trackMenuEntries(t).map(e => Object.assign({ icon: 'puzzle' }, e)),
    ], { head: sheetHead(t) });
  }

  async function addToPlaylist(t) {
    const lists = await Native.call('library.playlists');
    sheet('Add to playlist', [
      { icon: 'plus', label: 'New playlist…', onClick: async () => {
        const name = await prompt('New playlist', '', 'Name'); if (!name) return;
        const p = await Native.call('library.createPlaylist', { name });
        await Native.call('library.addToPlaylist', { id: p.id, track: t }); toast('Added to ' + name);
      } },
      ...lists.map(p => ({ icon: 'list-music', label: p.name + ' (' + p.count + ')', onClick: () => Native.call('library.addToPlaylist', { id: p.id, track: t }).then(() => toast('Added to ' + p.name)) })),
    ]);
  }

  const kindLabel = k => k === 'ALBUM' ? 'Album' : k === 'ARTIST' ? 'Artist' : k === 'PLAYLIST' ? 'Playlist' : 'Song';
  const phFor = k => k === 'ARTIST' ? 'user' : k === 'TRACK' ? 'music' : k === 'PLAYLIST' ? 'list-music' : 'disc-3';

  function card(item, onPlay) {
    const go = () => item.kind === 'TRACK' ? (onPlay ? onPlay() : Player.play([item], 0))
      : item.kind === 'ARTIST' ? App.go('artist', { id: item.id })
      : App.go('collection', { id: item.id, kind: item.kind, thumbnail: item.thumbnail, artwork: item.artwork });
    const artist = item.kind === 'ARTIST';
    return h('div', { class: 'card' + (artist ? ' artist' : ''), role: 'button', onclick: go }, art(thumbOf(item), { cls: 'cover', round: artist, ph: phFor(item.kind) }),
      h('div', { class: 't1 ellipsis', text: item.title || item.id }),
      h('div', { class: 't2 ellipsis', text: artist ? 'Artist' : Names.artistOf(item) || item.subtitle || '' }));
  }

  function itemRow(item) {
    if (item.kind === 'TRACK') return trackRow(item);
    return h('div', { class: 'item', role: 'button', onclick: () => item.kind === 'ARTIST' ? App.go('artist', { id: item.id }) : App.go('collection', { id: item.id, kind: item.kind, thumbnail: item.thumbnail, artwork: item.artwork }) },
      art(thumbOf(item), { round: item.kind === 'ARTIST', ph: phFor(item.kind) }),
      h('div', { class: 'grow' }, h('div', { class: 't1 ellipsis', text: item.title }),
        h('div', { class: 't2 ellipsis', text: kindLabel(item.kind) + (item.subtitle ? ' · ' + item.subtitle : '') })),
      h('span', { class: 'trail' }, icon('chevron-right', { size: 20 })));
  }

  function sectionHead(title, extra) { return h('div', { class: 'section-head' }, h('h2', { class: 'ellipsis', text: title }), extra || null); }

  /** Track section on Home: a "quick picks" grid (columns of 4 rows) for long lists, else a list. */
  function trackSection(s) {
    const tracks = s.items.filter(i => i.kind === 'TRACK');
    if (tracks.length !== s.items.length) return [sectionHead(s.title), h('div', { class: 'shelf' }, s.items.map(i => card(i)))];
    if (tracks.length < 8) return [sectionHead(s.title), trackList(tracks)];
    return [sectionHead(s.title, h('button', { class: 'btn ghost', onclick: () => Player.play(tracks, 0) }, icon('play', { fill: true, size: 16 }), h('span', { text: 'Play all' }))),
      h('div', { class: 'picks' }, tracks.map((t, i) => trackRow(t, { onPlay: () => Player.play(tracks, i), noDuration: true })))];
  }

  /** Home: songs like the last ones played (their radio), then the catalog's own sections; playlists for a new user. */
  async function homeSections() {
    const hist = (await Native.call('library.history')).filter(t => t.title && t.title !== t.id);
    const seeds = hist.filter((t, i) => hist.findIndex(x => Names.artistOf(x) === Names.artistOf(t)) === i).slice(0, 2);
    const known = new Set(hist.slice(0, 50).map(t => t.id));
    const none = () => [];
    const [catalog, ...radios] = await Promise.all([Native.call('catalog.home').catch(none), ...seeds.map(t => Native.call('catalog.related', { id: t.id }).catch(none))]);
    const out = radios.map((r, i) => ({ title: 'Because you played ' + seeds[i].title, items: r.filter(t => !known.has(t.id) && known.add(t.id)).slice(0, 16) }))
      .concat(catalog).filter(s => s.items.length);
    if (out.length) return out;
    return [{ title: 'Popular playlists', items: await Native.call('catalog.search', { query: 'top hits', filter: 'PLAYLISTS' }) }].filter(s => s.items.length);
  }

  // ---------- views ----------
  function home(root) {
    App.setTitle('Home');
    const recent = h('section', { class: 'home-recent' });
    Native.call('library.history').then(hist => {
      const seen = new Set();
      const items = hist.filter(t => t.title && t.title !== t.id && !seen.has(t.id) && seen.add(t.id)).slice(0, 15);
      if (!items.length) return;
      recent.replaceChildren(sectionHead('Recently played'), h('div', { class: 'shelf' }, items.map((t, i) => card(t, () => Player.mix(items, i)))));
    }).catch(() => {});
    const charts = h('section', { class: 'home-charts' });
    asyncView(charts, homeSections, secs => secs.length ? secs.map(trackSection).flat() : empty('music', 'Nothing to show right now.'),
      () => h('div', null, skeleton('shelf'), skeleton('rows', 4)));
    root.replaceChildren(recent, charts);
  }

  let lastQuery = '', lastFilter = 'SONGS';
  function search(root) {
    App.setTitle('Search');
    const input = h('input', { type: 'search', placeholder: 'Songs, artists, albums', value: lastQuery, enterkeyhint: 'search', 'aria-label': 'Search' });
    const clear = iconBtn('x', 'Clear', () => { input.value = ''; lastQuery = ''; sugg.replaceChildren(); results.replaceChildren(); updateClear(); input.focus(); }, 'clear', { size: 20 });
    const updateClear = () => clear.classList.toggle('hidden', !input.value);
    const field = h('div', { class: 'search-field' }, icon('search'), input, clear);
    const sugg = h('div', { class: 'list search-suggestions' });
    const results = h('div');
    const filters = ['SONGS', 'ALBUMS', 'ARTISTS', 'PLAYLISTS'];   // no Videos: Modulo is for music, not YouTube videos
    const chips = h('div', { class: 'chips' }, filters.map(f => h('button', { class: 'chip' + (f === lastFilter ? ' active' : ''), text: f[0] + f.slice(1).toLowerCase(),
      onclick: e => { lastFilter = f; chips.querySelectorAll('.chip').forEach(c => c.classList.remove('active')); e.currentTarget.classList.add('active'); run(); } })));
    let timer = null, searched = null;
    function run() {
      const q = input.value.trim(); lastQuery = q; searched = q; clearTimeout(timer); sugg.replaceChildren();
      if (!q) { results.replaceChildren(); return; }
      asyncView(results, () => Native.call('catalog.search', { query: q, filter: lastFilter }),
        items => items.length ? h('div', { class: 'list' }, items.map(itemRow)) : empty('search', 'No results for “' + q + '”.'));
    }
    input.addEventListener('input', () => {
      clearTimeout(timer); updateClear(); searched = null;
      const q = input.value.trim();
      if (document.body.classList.contains('hide-search-suggestions') || q.length < 2) { sugg.replaceChildren(); return; }
      timer = setTimeout(() => Native.call('catalog.suggest', { query: q }).then(list => {
        if (input.value.trim() !== q || searched === q) return;
        sugg.replaceChildren(...list.map(s => h('div', { class: 'item suggest', role: 'button', onclick: () => { input.value = s; updateClear(); run(); } },
          icon('search', { size: 18 }), h('div', { class: 'grow ellipsis', text: s }))));
      }).catch(() => {}), 250);
    });
    input.addEventListener('keydown', e => { if (e.key === 'Enter') { input.blur(); run(); } });
    updateClear();
    root.replaceChildren(field, chips, sugg, results);
    if (lastQuery) run(); else setTimeout(() => input.focus(), 100);
  }

  /** Header tint from the artwork's colors (quiet; falls back to no tint). */
  function tintHeader(el, item) {
    const url = item.artwork || item.thumbnail;
    if (!url) return;
    App.artColors(url, [item.artwork, item.thumbnail].filter(Boolean)).then(c => {
      const p = c && UI.artPalette(c, document.documentElement.dataset.mode === 'light');
      if (p && p.tint) el.style.setProperty('--hero-tint', p.tint);
    });
  }

  function playActions(tracks, extra) {
    return h('div', { class: 'actions-row' },
      iconBtn('shuffle', 'Shuffle play', () => Player.play(shuffle(tracks), 0), null, { size: 22 }),
      ...(extra || []),
      h('div', { class: 'grow' }),
      h('button', { class: 'play-fab', 'aria-label': 'Play', disabled: !tracks.length, onclick: () => Player.play(tracks, 0) }, icon('play', { fill: true })));
  }

  function collection(root, { id, kind, thumbnail, artwork }) {
    App.setTitle(kind === 'ALBUM' ? 'Album' : 'Playlist');
    asyncView(root, () => Native.call('catalog.collection', { id, kind }), c => {
      const total = c.tracks.reduce((a, t) => a + (t.durationMs || 0), 0);
      // The collection page may come without art: fall back to the card's art, then the first track's.
      const first = c.tracks.find(t => t.thumbnail || t.artwork) || {};
      const hero = { artwork: c.artwork || artwork || (c.thumbnail || thumbnail ? null : first.artwork), thumbnail: c.thumbnail || thumbnail || first.thumbnail };
      const album = c.kind === 'ALBUM';
      const hdr = h('div', { class: 'header' }, art(largeOf(hero), { cls: 'cover', eager: true, ph: album ? 'disc-3' : 'list-music' }),
        h('h1', { text: c.title }), c.subtitle ? h('div', { class: 'sub', text: c.subtitle }) : null,
        h('div', { class: 'meta', text: [kindLabel(c.kind), c.tracks.length + (c.tracks.length === 1 ? ' song' : ' songs'), fmtTotal(total)].filter(Boolean).join(' · ') }));
      tintHeader(hdr, hero);
      const list = trackList(c.tracks, null, { ranked: album });
      if (album) list.classList.add('no-art');      // every row would repeat the album cover
      return [hdr, playActions(c.tracks), list];
    }, () => skeleton('header'));
  }

  function artist(root, { id }) {
    App.setTitle('Artist');
    asyncView(root, () => Native.call('catalog.artist', { id }), a => {
      const hdr = h('div', { class: 'header' }, art(largeOf(a), { cls: 'cover', round: true, eager: true, ph: 'user' }), h('h1', { text: a.name }));
      tintHeader(hdr, a);
      return [hdr, ...(a.sections.length ? a.sections.map(s => [sectionHead(s.title),
        s.items.every(i => i.kind === 'TRACK') ? trackList(s.items.slice(0, 10), null, { ranked: true }) : h('div', { class: 'shelf' }, s.items.map(i => card(i)))]).flat()
        : [empty('user', 'No songs or albums found for this artist.')])];
    }, () => skeleton('header'));
  }

  let libTab = 'likes';
  function library(root) {
    App.setTitle('Library');
    const body = h('div');
    const tabs = h('div', { class: 'chips' }, [['likes', 'Liked'], ['playlists', 'Playlists'], ['history', 'History']].map(([k, l]) =>
      h('button', { class: 'chip' + (libTab === k ? ' active' : ''), text: l, onclick: () => { libTab = k; library(root); } })));
    root.replaceChildren(Wrapped.banner(), tabs, body);
    if (libTab === 'likes') asyncView(body, () => Native.call('library.likes'), likes => likes.length ? [
      h('div', { class: 'actions-row' }, h('div', { class: 'grow muted small', text: likes.length + (likes.length === 1 ? ' song' : ' songs') }),
        iconBtn('shuffle', 'Shuffle play', () => Player.play(shuffle(likes), 0), null, { size: 22 }),
        h('button', { class: 'play-fab', 'aria-label': 'Play all', onclick: () => Player.play(likes, 0) }, icon('play', { fill: true }))),
      trackList(likes, null, { mix: true })] : empty('heart', 'Songs you like appear here.'));
    if (libTab === 'history') asyncView(body, () => Native.call('library.history'), hist => trackList(hist, null, { mix: true, emptyIcon: 'history', emptyText: 'Nothing played yet.' }));
    if (libTab === 'playlists') asyncView(body, () => Native.call('library.playlists'), lists => h('div', { class: 'list' },
      h('div', { class: 'item', role: 'button', onclick: async () => {
        const name = await prompt('New playlist', '', 'Name'); if (!name) return;
        try { await Native.call('library.createPlaylist', { name }); library(root); } catch (e) { toast(e.message, { error: true }); }
      } }, h('div', { class: 'thumb tile' }, icon('plus')), h('div', { class: 'grow' }, h('div', { class: 't1', text: 'New playlist' }))),
      lists.map(p => h('div', { class: 'item', role: 'button', onclick: () => App.go('playlist', { id: p.id }) },
        h('div', { class: 'thumb tile' }, icon('list-music')),
        h('div', { class: 'grow' }, h('div', { class: 't1 ellipsis', text: p.name }), h('div', { class: 't2', text: p.count + (p.count === 1 ? ' song' : ' songs') })),
        h('span', { class: 'trail' }, icon('chevron-right', { size: 20 }))))));
  }

  function playlist(root, { id }) {
    App.setTitle('Playlist');
    asyncView(root, () => Native.call('library.playlist', { id }), p => {
      const total = p.tracks.reduce((a, t) => a + (t.durationMs || 0), 0);
      const first = p.tracks.find(t => t.thumbnail || t.artwork);
      return [
        h('div', { class: 'header' }, art(first ? largeOf(first) : [], { cls: 'cover', eager: true, ph: 'list-music' }), h('h1', { text: p.name }),
          h('div', { class: 'meta', text: ['Playlist', p.tracks.length + (p.tracks.length === 1 ? ' song' : ' songs'), fmtTotal(total)].filter(Boolean).join(' · ') })),
        playActions(p.tracks, [
          iconBtn('pencil', 'Rename', async () => { const n = await prompt('Rename playlist', p.name); if (n) { await Native.call('library.renamePlaylist', { id, name: n }); playlist(root, { id }); } }, null, { size: 21 }),
          iconBtn('trash-2', 'Delete', async () => { if (await confirm('Delete playlist?', p.name + ' will be deleted.', 'Delete', true)) { await Native.call('library.deletePlaylist', { id }); App.back(); } }, null, { size: 21 })]),
        trackList(p.tracks, (t, i) => [{ icon: 'x', label: 'Remove from this playlist', onClick: async () => { await Native.call('library.removeFromPlaylist', { id, index: i }); playlist(root, { id }); } }],
          { emptyIcon: 'list-music', emptyText: 'Add songs from any track menu.' }),
      ];
    }, () => skeleton('header'));
  }

  function queue(root) {
    App.setTitle('Queue');
    const s = App.state;
    const q = s.queue || [];
    root.replaceChildren(
      h('div', { class: 'actions-row' }, h('div', { class: 'grow muted small', text: q.length + (q.length === 1 ? ' track' : ' tracks') }),
        btn('x', 'Clear', () => Native.call('player.clear'), 'ghost', { disabled: !q.length })),
      q.length ? h('div', { class: 'list' }, q.map((t, i) => h('div', { class: 'item' + (i === s.index ? ' playing' : '') },
        art(thumbOf(t)),
        h('div', { class: 'grow', role: 'button', onclick: () => Native.call('player.skipTo', { index: i }) }, h('div', { class: 't1 ellipsis', text: t.title || t.id }), h('div', { class: 't2 ellipsis', text: Names.artistOf(t) })),
        Object.assign(iconBtn('arrow-up', 'Move up', () => Native.call('player.move', { from: i, to: i - 1 }), null, { size: 20 }), { disabled: i === 0 }),
        Object.assign(iconBtn('arrow-down', 'Move down', () => Native.call('player.move', { from: i, to: i + 1 }), null, { size: 20 }), { disabled: i === q.length - 1 }),
        iconBtn('x', 'Remove', () => Native.call('player.remove', { index: i }), null, { size: 20 }))))
        : empty('list-music', 'The queue is empty.'));
  }

  function apps(root) {
    App.setTitle('Apps');
    const list = Addons.apps();
    root.replaceChildren(list.length ? h('div', { class: 'list' }, list.map(a => h('div', { class: 'item', role: 'button', onclick: () => App.go('app', { id: a.id }) },
      h('div', { class: 'thumb tile' }, UI.iconOrText(a.manifest.app.icon || 'layout-grid')),
      h('div', { class: 'grow' }, h('div', { class: 't1', text: a.manifest.app.title }), h('div', { class: 't2 ellipsis', text: a.manifest.description || '' })),
      h('span', { class: 'trail' }, icon('chevron-right', { size: 20 })))))
      : empty('layout-grid', 'No custom apps installed.', h('button', { class: 'btn', text: 'Open the Marketplace', onclick: () => App.go('marketplace', { tab: 'app' }) })));
  }

  function customApp(root, { id }) {
    const a = Addons.list().find(x => x.id === id);
    App.setTitle(a && a.manifest ? a.manifest.app.title : id);
    root.replaceChildren();
    try { Addons.openApp(id, root); } catch (e) { root.append(errorBox(e)); }
  }

  function shuffle(a) { const b = a.slice(); for (let i = b.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [b[i], b[j]] = [b[j], b[i]]; } return b; }

  return { home, search, collection, artist, library, playlist, queue, apps, customApp, trackMenu, asyncView, trackList };
})();

/* Player helper used by views. */
const Player = {
  /** One song from Liked / recently played: it plays, then autoplay mixes its radio with a few matching
   *  liked songs (native Mix). With autoplay off, the list itself is the queue. */
  mix(tracks, index) { return App.settings.autoplay ? this.play([tracks[index]], 0) : this.play(tracks, index); },
  play(tracks, index) {
    return Native.call('player.playTracks', { tracks, startIndex: index }).catch(e => UI.toast(e.message, { error: true }));
  },
};
