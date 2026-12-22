'use strict';
/*
 * Wrapped: a year-in-music story built from the on-device listening log (native `wrapped.*`).
 * - First start: asks once whether to keep that log (setting `wrappedConsent`).
 * - Wrapped for year Y opens by itself the first time the app starts on/after 1 December Y
 *   (setting `wrappedShown` remembers it), and can be reopened from Library or Settings until the
 *   month ends: native `wrapped.status` has no year outside December.
 * - Every page has its own music (`el.music`, native `wrapped.music`).
 * The story: full-screen slides with progress bars; tap right = next, left = back, hold = pause.
 */
const Wrapped = (() => {
  const { h, icon, toast } = UI;
  const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
  const SLIDE_MS = 7000;
  const nf = new Intl.NumberFormat();

  const css = (el, vars) => { for (const [k, v] of Object.entries(vars)) el.style.setProperty(k, v); return el; };
  /** Element that rises in when its slide shows; d = delay in seconds. */
  const a = (d, el, kind) => { el.dataset.a = kind || 'rise'; return css(el, { '--d': d + 's' }); };
  const cover = (t, cls) => {
    const box = UI.art([t && t.artwork, t && t.thumbnail], { cls: 'wr-art ' + (cls || ''), eager: true });
    const im = box.querySelector('img');
    if (im && /ytimg\.com\/vi\/[^/]+\/(hq|sd)default/.test(im.src)) im.classList.add('lb');
    return box;
  };
  const count = (n, d) => a(d, h('span', { class: 'wr-count', 'data-to': String(n), text: '0' }));
  const plural = (n, one, many) => nf.format(n) + ' ' + (n === 1 ? one : many);

  // ---------- consent ----------
  async function ask() {
    const body = h('div', { class: 'wr-ask' },
      h('div', { class: 'wr-ask-art' }, h('span', { text: 'Wrapped' })),
      h('p', { text: 'Modulo can remember what you listen to — songs, artists, when, and for how long — to make your yearly Wrapped, which opens on 1 December and closes when the month ends.' }),
      h('ul', {},
        h('li', { text: 'Stored only on this phone. Never uploaded or shared.' }),
        h('li', { text: 'A song counts after 30 seconds of listening.' }),
        h('li', { text: 'Turn it off or delete it any time in Settings → Wrapped.' })));
    const yes = await UI.dialog('Make your Wrapped?', body, [{ label: 'No thanks', value: false }, { label: 'Allow', primary: true, value: true }]);
    if (yes === undefined) return;   // dismissed with back: ask again next start
    await Native.call('settings.set', { changes: { wrappedConsent: !!yes } });
    if (yes) toast('Wrapped is on. See you on 1 December!');
  }

  /** On app start: ask once, then open this year's Wrapped by itself on/after 1 December. */
  async function onStart(settings) {
    if (settings.wrappedConsent == null) { await ask(); return; }
    if (!settings.wrappedConsent) return;
    const st = await Native.call('wrapped.status');
    if (!st.year || (settings.wrappedShown || 0) >= st.year) return;
    const s = await Native.call('wrapped.stats', { year: st.year });
    if (!s.plays) return;
    await Native.call('settings.set', { changes: { wrappedShown: st.year } });
    open(st.year, s);
  }

  // ---------- slides ----------
  const STYLES = {
    superfan: ['The Superfan', 'heart', 'One artist rules your year, and you keep coming back.'],
    repeater: ['The Repeater', 'repeat', 'When you love a song, you really play it. Again. And again.'],
    explorer: ['The Explorer', 'search', 'Always someone new. You rarely stay in one place.'],
    allrounder: ['The All-Rounder', 'audio-lines', 'Old favourites, new finds: you keep the balance.'],
  };

  /** Guess the top song before it is revealed; buttons do not count as taps on the story. */
  function quiz(s) {
    const list = s.topSongs.slice(0, 3), right = list[0].id;
    const order = [list[1], list[2], list[0]].sort((x, y) => (x.title || '').localeCompare(y.title || ''));
    const verdict = h('p', { class: 'wr-verdict', role: 'status' });
    const buttons = order.map((t, i) => a(0.5 + i * 0.15, h('button', { class: 'wr-choice', 'data-id': t.id, onclick: e => {
      if (box.classList.contains('answered')) return;
      box.classList.add('answered');
      buttons.forEach(b => b.classList.toggle('right', b.dataset.id === right));
      e.currentTarget.classList.add('picked');
      verdict.textContent = t.id === right ? 'You know yourself!' : 'Close! Here’s the real one…';
      box.closest('.wr').dispatchEvent(new CustomEvent('wr-next', { detail: 1700 }));
    } }, cover(t), h('span', { text: t.title || 'Unknown' }))));
    const box = h('section', { class: 'wr-slide g-ocean', 'data-ms': '12000' }, blobs(), h('div', { class: 'wr-center' },
      a(0.1, h('p', { class: 'wr-kicker', text: 'Take a guess' })),
      a(0.25, h('h2', { class: 'wr-title', text: 'Which song did you play the most?' })),
      h('div', { class: 'wr-choices' }, buttons), verdict));
    return box;
  }

  function journeySlide(s) {
    const j = s.topSongJourney, t = s.topSongs[0], max = Math.max(1, ...j.months);
    const W = 320, H = 150, pt = j.months.map((n, i) => [10 + i * (W - 20) / 11, H - 12 - n / max * (H - 30)]);
    const NS = 'http://www.w3.org/2000/svg';
    const el = (n, at) => { const e = document.createElementNS(NS, n); for (const k in at) e.setAttribute(k, at[k]); return e; };
    const svg = el('svg', { viewBox: '0 0 ' + W + ' ' + H, class: 'wr-line', 'aria-hidden': 'true' });
    svg.append(el('polyline', { points: pt.map(p => p.join(',')).join(' '), pathLength: '1' }));
    const pk = j.months.indexOf(max); if (pk >= 0) svg.append(el('circle', { cx: pt[pk][0], cy: pt[pk][1], r: 7 }));
    return h('section', { class: 'wr-slide g-lime dark' }, blobs(), h('div', { class: 'wr-center' },
      a(0.1, h('p', { class: 'wr-kicker', text: 'Your top song’s journey' })),
      a(0.25, h('h2', { class: 'wr-title', text: t.title || 'Unknown' })),
      a(0.4, h('div', { class: 'wr-journey' }, svg, h('div', { class: 'wr-axis' }, MONTHS.map(m => h('span', { text: m[0] }))))),
      a(1.3, h('p', { class: 'wr-sub', text: 'It all began on ' + fmtDate(j.first) + '.' + (j.bestDayPlays > 1 ? ' On ' + fmtDate(j.bestDay) + ' you played it ' + j.bestDayPlays + ' times.' : '') }))));
  }

  function slides(s, before) {
    const y = s.year, top = s.topSongs[0], art1 = s.topArtists[0];
    const out = [];
    // ---- music: a page's candidates, best first (native skips what is in the trash bin) ----
    const same = n => String(n || '').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
    const rest = s.playlist.slice(3);                                       // not an answer of the quiz
    const mild = rest.length ? rest : s.topSongs.slice(1).reverse();
    const ofTopArtist = art1 ? s.playlist.filter(t => t.id !== top.id && same(t.artist) === same(art1.name)).concat(art1.song) : [];
    const page = (music, el) => { el.music = music.filter(Boolean); out.push(el); };
    page(mild, h('section', { class: 'wr-slide g-violet intro' },
      h('div', { class: 'wr-tiles' }, s.topSongs.slice(0, 4).map((t, i) => a(0.15 + i * 0.12, cover(t, 'tile t' + i), 'pop'))),
      h('div', { class: 'wr-center' },
        a(0.2, h('div', { class: 'wr-kicker', text: 'Modulo' })),
        a(0.35, h('h1', { class: 'wr-huge' }, 'Your ', h('br'), String(y), h('br'), 'Wrapped')),
        a(0.7, h('p', { class: 'wr-sub', text: s.plays ? 'Your year in music is ready. Tap to start.' : 'Not enough listening yet — play some music and check back.' })))));
    if (!s.plays) return out;

    const days = s.minutes / 1440;
    page(mild.slice(1).concat(mild), h('section', { class: 'wr-slide g-coral' }, blobs(),
      h('div', { class: 'wr-center' },
        a(0.1, h('p', { class: 'wr-lead', text: 'This year you listened for' })),
        h('div', { class: 'wr-mega' }, count(s.minutes, 0.3)),
        a(0.5, h('p', { class: 'wr-lead strong', text: 'minutes' })),
        a(1.4, h('p', { class: 'wr-sub', text: (days >= 1 ? 'That’s ' + days.toFixed(1) + ' days of music, ' : 'That’s ') + 'across ' + plural(s.songCount, 'song', 'songs') + ' and ' + plural(s.artistCount, 'artist', 'artists') + '.' })),
        before && before.minutes ? a(1.8, h('p', { class: 'wr-chip', text: s.minutes >= before.minutes ? '▲ ' + nf.format(s.minutes - before.minutes) + ' more than in ' + before.year : '▼ ' + nf.format(before.minutes - s.minutes) + ' fewer than in ' + before.year })) : null)));

    if (s.topSongs.length >= 3) page(rest.slice(1).concat(rest), quiz(s));

    if (top) page([top], h('section', { class: 'wr-slide g-lime dark' }, blobs(),
      h('div', { class: 'wr-center' },
        a(0.1, h('p', { class: 'wr-kicker', text: 'Your top song' })),
        a(0.3, h('div', { class: 'wr-vinyl' }, h('div', { class: 'disc' }), cover(top, 'label')), 'spin'),
        a(0.9, h('h2', { class: 'wr-title', text: top.title || 'Unknown' })),
        a(1.05, h('p', { class: 'wr-lead', text: top.artist || '' })),
        a(1.4, h('p', { class: 'wr-sub', text: 'You played it ' + plural(top.plays, 'time', 'times') + ' — ' + plural(top.minutes, 'minute', 'minutes') + ' together.' })))));

    if (s.topSongJourney && top.plays > 1) page([top], journeySlide(s));
    page(s.topSongs.slice(1).concat(top), rankSlide('g-ink', 'Your top songs', s.topSongs.map(t => ({ t, a: t.title, b: t.artist, n: plural(t.plays, 'play', 'plays') }))));

    if (art1) {
      const pic = cover(art1.song, 'round big');
      page(ofTopArtist, h('section', { class: 'wr-slide g-sun dark' }, blobs(),
        h('div', { class: 'wr-center' },
          a(0.1, h('p', { class: 'wr-kicker', text: 'Your top artist' })),
          a(0.3, h('div', { class: 'wr-halo' }, pic), 'pop'),
          a(0.8, h('h2', { class: 'wr-title', text: art1.name })),
          a(1.1, h('p', { class: 'wr-lead' }, count(art1.minutes, 1.1), ' minutes')),
          a(1.5, h('p', { class: 'wr-sub', text: s.topArtistShare + '% of everything you played this year.' })))));
      artistPhoto(art1, pic);
    }

    page(s.topArtists.slice(1).map(x => x.song).concat(ofTopArtist), rankSlide('g-ocean', 'Your top artists', s.topArtists.map(x => ({ t: x.song, a: x.name, b: null, n: plural(x.minutes, 'min', 'min'), round: true }))));

    const st = STYLES[s.style];
    const byStyle = { superfan: ofTopArtist, repeater: [top], explorer: s.playlist.slice().reverse(), allrounder: mild }[s.style];
    if (st) page(byStyle, h('section', { class: 'wr-slide g-dusk' }, blobs(), h('div', { class: 'wr-center' },
      a(0.1, h('p', { class: 'wr-kicker', text: 'Your listening style' })),
      a(0.5, h('div', { class: 'wr-badge' }, h('div', { class: 'wr-orb' }, icon(st[1], { size: 64 })), h('h2', { class: 'wr-big', text: st[0] })), 'flip'),
      a(1.3, h('p', { class: 'wr-sub', text: st[2] })))));

    if (s.peakMonth) {
      const max = Math.max(1, ...s.months);
      page([s.peakMonthSong], h('section', { class: 'wr-slide g-violet' },
        h('div', { class: 'wr-center' },
          a(0.1, h('p', { class: 'wr-kicker', text: 'Your peak month' })),
          a(0.25, h('h2', { class: 'wr-big', text: MONTHS[s.peakMonth - 1] })),
          h('div', { class: 'wr-bars-chart' }, s.months.map((m, i) => h('div', { class: 'col' + (i === s.peakMonth - 1 ? ' peak' : '') },
            a(0.4 + i * 0.06, css(h('i'), { '--h': Math.max(3, Math.round(m / max * 100)) + '%' }), 'grow'),
            h('span', { text: MONTHS[i][0] })))),
          a(1.4, h('p', { class: 'wr-sub', text: plural(s.months[s.peakMonth - 1], 'minute', 'minutes') + ' in ' + MONTHS[s.peakMonth - 1] + ' alone.' })))));
    }

    if (s.timeOfDay) {
      const T = {
        morning: ['g-sun dark', 'sun', 'You’re an early bird', 'Most of your listening happened in the morning.'],
        afternoon: ['g-coral', 'sun', 'Afternoon is your time', 'Most of your listening happened in the afternoon.'],
        evening: ['g-dusk', 'moon', 'An evening listener', 'Most of your listening happened in the evening.'],
        night: ['g-night', 'moon', 'You’re a night owl', 'Most of your listening happened late at night.'],
      }[s.timeOfDay];
      page([s.timeOfDaySong], h('section', { class: 'wr-slide ' + T[0] }, s.timeOfDay === 'night' || s.timeOfDay === 'evening' ? stars() : blobs(),
        h('div', { class: 'wr-center' },
          a(0.1, h('div', { class: 'wr-orb' }, icon(T[1], { size: 64 })), 'pop'),
          a(0.5, h('h2', { class: 'wr-big', text: T[2] })),
          a(0.9, h('p', { class: 'wr-sub', text: T[3] })))));
    }

    const facts = [];
    if (s.longestStreak > 1) facts.push(['Longest streak', plural(s.longestStreak, 'day', 'days') + ' in a row']);
    if (s.topDay) facts.push(['Biggest day', fmtDate(s.topDay.date) + ' · ' + plural(s.topDay.minutes, 'minute', 'minutes')]);
    facts.push(['Days with music', plural(s.days, 'day', 'days')]);
    page([s.firstSong], h('section', { class: 'wr-slide g-coral' }, blobs(),
      h('div', { class: 'wr-center left' },
        a(0.1, h('p', { class: 'wr-kicker', text: 'Your habits' })),
        facts.map((f, i) => a(0.3 + i * 0.25, h('div', { class: 'wr-fact' }, h('div', { class: 'k', text: f[0] }), h('div', { class: 'v', text: f[1] })))),
        s.firstSong ? a(0.4 + facts.length * 0.25, h('div', { class: 'wr-first' }, cover(s.firstSong, 'sq'),
          h('div', {}, h('div', { class: 'k', text: 'Your first song of ' + y }), h('div', { class: 'v', text: s.firstSong.title || '' }),
            h('div', { class: 'k', text: (s.firstSong.artist || '') + ' · ' + fmtDate(s.firstSong.date) })))) : null)));

    page([top], summary(s));
    return out;
  }

  function rankSlide(theme, title, rows) {
    return h('section', { class: 'wr-slide ' + theme },
      h('div', { class: 'wr-center left' },
        a(0.1, h('p', { class: 'wr-kicker', text: title })),
        h('ol', { class: 'wr-rank' }, rows.map((r, i) => a(0.3 + i * 0.16, h('li', {},
          h('span', { class: 'n', text: String(i + 1) }), cover(r.t, r.round ? 'round' : ''),
          h('div', { class: 'grow' }, h('div', { class: 't1', text: r.a || 'Unknown' }), r.b ? h('div', { class: 't2', text: r.b }) : null),
          h('span', { class: 'c', text: r.n })), 'slide')))));
  }

  function summary(s) {
    const top = s.topSongs[0];
    const savePlaylist = async e => {
      const b = e.currentTarget; b.disabled = true;
      try {
        const name = 'Your Top Songs ' + s.year;
        if ((await Native.call('library.playlists')).some(p => p.name === name)) { toast('“' + name + '” is already in your playlists'); return; }
        const p = await Native.call('library.createPlaylist', { name });
        for (const track of s.playlist) await Native.call('library.addToPlaylist', { id: p.id, track });
        toast('Saved “' + name + '”');
      } catch (err) { b.disabled = false; toast(err.message, { error: true }); }
    };
    return h('section', { class: 'wr-slide g-ink summary' },
      h('div', { class: 'wr-center' },
        a(0.1, h('div', { class: 'wr-card' },
          h('div', { class: 'wr-card-top' }, cover(top, 'sq'), h('div', { class: 'wr-card-brand' }, h('b', { text: 'Modulo' }), h('span', { text: 'Wrapped ' + s.year }))),
          h('div', { class: 'wr-card-cols' },
            h('div', {}, h('div', { class: 'k', text: 'Top artists' }), h('ol', {}, s.topArtists.map(x => h('li', { text: x.name })))),
            h('div', {}, h('div', { class: 'k', text: 'Top songs' }), h('ol', {}, s.topSongs.map(t => h('li', { text: t.title || '' }))))),
          h('div', { class: 'wr-card-cols' },
            h('div', {}, h('div', { class: 'k', text: 'Minutes listened' }), h('div', { class: 'v', text: nf.format(s.minutes) })),
            h('div', {}, h('div', { class: 'k', text: 'Songs' }), h('div', { class: 'v', text: nf.format(s.songCount) })))), 'pop'),
        a(0.6, h('div', { class: 'wr-actions' },
          h('button', { class: 'wr-btn primary', onclick: e => { e.stopPropagation(); Player.play(s.playlist, 0); toast('Playing your top songs of ' + s.year); } },
            icon('play', { fill: true }), h('span', { text: 'Play your top songs' })),
          h('div', { class: 'wr-row' },
            h('button', { class: 'wr-btn', 'data-share': '' }, icon('upload'), h('span', { text: 'Share' })),
            h('button', { class: 'wr-btn', onclick: savePlaylist }, icon('list-plus'), h('span', { text: 'Save playlist' }))),
          h('button', { class: 'wr-btn', 'data-replay': '', onclick: e => e.stopPropagation() }, icon('rotate-ccw'), h('span', { text: 'Watch again' }))))));
  }

  const blobs = () => h('div', { class: 'wr-blobs' }, h('i'), h('i'), h('i'));
  const stars = () => h('div', { class: 'wr-stars' }, Array.from({ length: 28 }, (_, i) =>
    css(h('i'), { left: (i * 37 % 100) + '%', top: (i * 53 % 100) + '%', '--d': (i % 7) * 0.4 + 's' })));
  const fmtDate = d => { const [yy, mm, dd] = d.split('-').map(Number); return dd + ' ' + MONTHS[mm - 1].slice(0, 3); };

  /** Swap the song art for the artist's own photo when the catalog has one. */
  function artistPhoto(x, box) {
    if (!x.artistId) return;
    Native.call('catalog.artist', { id: x.artistId }).then(r => {
      const url = r && (r.artwork || r.thumbnail); if (!url) return;
      const im = box.querySelector('img') || box.appendChild(h('img', { alt: '' }));
      im.classList.remove('lb');
      im.onload = () => box.classList.add('loaded');
      im.src = url;
    }).catch(() => {});
  }

  // ---------- story player ----------
  async function open(year, stats) {
    let s = stats;
    try { s = s || await Native.call('wrapped.stats', { year }); } catch (e) { toast(e.message, { error: true }); return; }
    const years = (await Native.call('wrapped.status').catch(() => ({ years: [] }))).years;
    const before = years.includes(year - 1) ? await Native.call('wrapped.stats', { year: year - 1 }).catch(() => null) : null;
    const list = slides(s, before);
    const msOf = k => Number(list[k].dataset.ms) || SLIDE_MS;
    const bars = h('div', { class: 'wr-progress' }, list.map((_, k) => css(h('i', {}, h('b')), { '--ms': msOf(k) + 'ms' })));
    const root = h('div', { class: 'wr', role: 'dialog', 'aria-label': 'Wrapped ' + s.year },
      h('div', { class: 'wr-stage' }, list), bars,
      h('button', { class: 'wr-share wr-sound', 'aria-label': 'Turn music off', onclick: toggleSound }, icon('volume-2', { size: 22 })),
      h('button', { class: 'wr-share', 'data-share': '', 'aria-label': 'Share this slide' }, icon('upload', { size: 22 })),
      h('button', { class: 'wr-close', 'aria-label': 'Close', onclick: e => { e.stopPropagation(); close(); } }, icon('x', { size: 26 })));
    Native.call('wrapped.prepareMusic', { tracks: list.map(l => l.music && l.music[0]).filter(Boolean) }).catch(() => {});
    document.body.append(root);
    requestAnimationFrame(() => root.classList.add('in'));
    let i = -1, timer = null, left = SLIDE_MS, startedAt = 0, paused = false, closed = false;

    let muted = false;
    function toggleSound(e) {
      const b = e.currentTarget; muted = !muted;
      b.replaceChildren(icon(muted ? 'volume-x' : 'volume-2', { size: 22 }));
      b.setAttribute('aria-label', muted ? 'Turn music on' : 'Turn music off');
      Native.call('wrapped.mute', { on: muted }).catch(() => {});
    }
    function show(n) {
      n = Math.max(0, Math.min(list.length - 1, n));
      if (n === i) return;
      const prev = list[i];
      if (prev) { prev.classList.remove('on'); prev.classList.add(n > i ? 'past' : 'future'); }
      list.forEach((sl, k) => { if (k !== n && k !== i) { sl.classList.remove('on', 'past', 'future'); sl.classList.add(k < n ? 'past' : 'future'); } });
      i = n;
      const cur = list[i];
      cur.classList.remove('past', 'future');
      void cur.offsetWidth;   // restart the slide's animations
      cur.classList.add('on');
      [...bars.children].forEach((b, k) => { b.className = k < i ? 'done' : k === i ? 'run' : ''; });
      cur.classList.remove('answered');
      cur.querySelectorAll('.wr-choice').forEach(b => b.classList.remove('right', 'picked'));
      const v = cur.querySelector('.wr-verdict'); if (v) v.textContent = '';
      runCounts(cur);
      Native.call('wrapped.music', { tracks: cur.music || [], next: (list[i + 1] && list[i + 1].music) || [] }).catch(() => {});
      left = msOf(i); schedule();
    }
    function schedule() {
      clearTimeout(timer);
      if (paused || i >= list.length - 1) { if (i >= list.length - 1) bars.children[i].className = 'done'; return; }
      startedAt = performance.now();
      timer = setTimeout(() => show(i + 1), left);
    }
    function pause(on) {
      if (paused === on || closed) return;
      paused = on;
      root.classList.toggle('paused', on);
      if (on) { clearTimeout(timer); left = Math.max(300, left - (performance.now() - startedAt)); } else schedule();
    }
    function close() {
      if (closed) return; closed = true;
      clearTimeout(timer);
      Native.call('wrapped.musicStop').catch(() => {});
      root.classList.remove('in'); root.classList.add('out');
      setTimeout(() => root.remove(), UI.reduceMotion.matches ? 0 : 320);
      UI.backStack = UI.backStack.filter(f => f !== close);
    }
    UI.backStack.push(close);

    root.addEventListener('wr-next', e => { left = e.detail; schedule(); });
    /** Shares the slide as a picture, without the buttons and progress bars. */
    async function share() {
      if (root.classList.contains('shooting')) return;
      pause(true);
      root.classList.add('shooting');
      await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(() => setTimeout(r, 60))));
      const k = window.devicePixelRatio;
      try { await Native.call('wrapped.share', { x: 0, y: 0, width: Math.floor(window.innerWidth * k), height: Math.floor(window.innerHeight * k) }); }
      catch (e) { toast(e.message, { error: true }); }
      root.classList.remove('shooting');
      pause(false);
    }

    let downAt = 0, held = null, startX = 0, startY = 0;
    root.addEventListener('pointerdown', e => {
      if (e.target.closest('button')) return;
      downAt = performance.now(); startX = e.clientX; startY = e.clientY;
      held = setTimeout(() => pause(true), 220);
    });
    root.addEventListener('pointerup', e => {
      clearTimeout(held);
      if (e.target.closest('button')) {
        if (e.target.closest('[data-replay]')) show(0);
        if (e.target.closest('[data-share]')) share();
        return;
      }
      const dy = e.clientY - startY, dx = e.clientX - startX;
      if (paused) { pause(false); return; }
      if (dy > 90 && Math.abs(dy) > Math.abs(dx)) { close(); return; }   // swipe down closes
      if (performance.now() - downAt > 600) return;
      if (Math.abs(dx) > 50) { show(i + (dx < 0 ? 1 : -1)); return; }
      show(i + (e.clientX < window.innerWidth * 0.3 ? -1 : 1));
    });
    root.addEventListener('pointercancel', () => { clearTimeout(held); pause(false); });
    show(0);
  }

  function runCounts(slide) {
    slide.querySelectorAll('.wr-count').forEach(el => {
      const to = Number(el.dataset.to) || 0;
      const delay = parseFloat(el.style.getPropertyValue('--d')) * 1000 || 0;
      if (UI.reduceMotion.matches) { el.textContent = nf.format(to); return; }
      el.textContent = '0';
      const t0 = performance.now() + delay, dur = 1400;
      const step = now => {
        if (!slide.classList.contains('on')) return;
        const p = Math.min(1, Math.max(0, (now - t0) / dur));
        el.textContent = nf.format(Math.round(to * (1 - Math.pow(1 - p, 3))));
        if (p < 1) requestAnimationFrame(step);
      };
      requestAnimationFrame(step);
    });
  }

  // ---------- entry points ----------
  /** Library banner: this Wrapped (in December) or a countdown that gives nothing away. */
  function banner() {
    const box = h('div');
    (async () => {
      const set = await Native.call('settings.get');
      if (!set.wrappedConsent) return;
      const st = await Native.call('wrapped.status');
      const thisYear = Number(st.today.slice(0, 4));
      if (st.year && st.years.includes(st.year)) {
        const s = await Native.call('wrapped.stats', { year: st.year });
        if (s.plays) {
          box.replaceChildren(h('button', { class: 'wr-banner', onclick: () => open(st.year, s) },
            h('div', { class: 'grow' }, h('div', { class: 'k', text: 'Your ' + st.year }), h('div', { class: 'v', text: 'Wrapped' }),
              h('div', { class: 'k', text: nf.format(s.minutes) + ' minutes · ' + (s.topArtists[0] ? 'top artist ' + s.topArtists[0].name : '') })),
            h('span', { class: 'go' }, icon('play', { fill: true }))));
          return;
        }
      }
      if (!st.year) {   // countdown to this year's Wrapped
        const days = Math.ceil((new Date(thisYear, 11, 1) - new Date(st.today + 'T00:00')) / 864e5);
        box.replaceChildren(h('div', { class: 'wr-banner soon' },
          h('div', { class: 'grow' }, h('div', { class: 'k', text: 'Wrapped ' + thisYear }),
            h('div', { class: 'v sm', text: days <= 1 ? 'Opens tomorrow' : 'Opens in ' + days + ' days' }),
            h('div', { class: 'k', text: 'Your stats stay a surprise until then' })),
          h('span', { class: 'go' }, icon('clock'))));
      }
    })().catch(() => {});
    return box;
  }

  return { ask, onStart, open, banner };
})();
