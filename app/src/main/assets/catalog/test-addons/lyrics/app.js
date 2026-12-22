// Lyrics custom app. Uses LRCLIB's public API (https://lrclib.net/docs): GET /api/get with
// track_name, artist_name and duration (seconds); falls back to /api/search. Honors Retry-After
// on HTTP 429 and caches answers in this app's private storage to keep requests low.
(function () {
  'use strict';
  const linesEl = document.getElementById('lines');
  const titleEl = document.getElementById('title');
  const subEl = document.getElementById('sub');
  let track = null, synced = null, lineEls = [], lastIdx = -1, blockedUntil = 0, loadToken = 0;

  function state(text) { linesEl.replaceChildren(Object.assign(document.createElement('p'), { className: 'state', textContent: text })); synced = null; lineEls = []; }

  function parseLrc(text) {
    const out = [];
    for (const raw of text.split('\n')) {
      const tags = [...raw.matchAll(/\[(\d+):(\d+(?:\.\d+)?)\]/g)];
      const words = raw.replace(/\[[^\]]*\]/g, '').trim();
      for (const t of tags) out.push({ ms: Math.round((parseInt(t[1], 10) * 60 + parseFloat(t[2])) * 1000), text: words });
    }
    return out.sort((a, b) => a.ms - b.ms);
  }

  async function lrclib(path) {
    if (Date.now() < blockedUntil) throw new Error('LRCLIB asked us to wait (rate limit)');
    const r = await Modulo.Net.fetch('https://lrclib.net' + path);
    if (r.status === 429) {
      const wait = parseInt((r.headers['retry-after'] || r.headers['Retry-After'] || ['30'])[0], 10) || 30;
      blockedUntil = Date.now() + wait * 1000 * (1 + Math.random() * 0.3);   // + jitter, per LRCLIB docs
      throw new Error('LRCLIB rate limit: retrying in ' + wait + ' s');
    }
    if (r.status === 404) return null;
    if (!r.ok) throw new Error('LRCLIB HTTP ' + r.status);
    return JSON.parse(r.body);
  }

  const NONE_TTL_MS = 7 * 24 * 3600 * 1000;   // retry "not found" after a week

  async function find(t) {
    const key = 'lyr2:' + t.id;
    const cached = await Modulo.Storage.get(key);
    if (cached && !(cached.none && Date.now() - (cached.at || 0) > NONE_TTL_MS)) return cached;
    const p = LyricsMatch.plan(t);
    let hit = null;
    for (const step of p.steps) {
      const r = await lrclib(step.path);
      if (step.kind === 'get') {
        if (r && (r.syncedLyrics || r.plainLyrics || r.instrumental)) hit = r;
      } else {
        hit = LyricsMatch.pick(r || [], p.clean, p.durationSec);
      }
      if (hit) break;
    }
    const result = hit
      ? { synced: hit.syncedLyrics || null, plain: hit.plainLyrics || null, instrumental: !!hit.instrumental, name: hit.trackName, artist: hit.artistName, at: Date.now() }
      : { none: true, query: p.clean, at: Date.now() };
    // Small private cache (storage is limited to 1 MB per add-on).
    await Modulo.Storage.set(key, result).catch(() => {});
    return result;
  }

  async function load(t) {
    const token = ++loadToken;
    track = t; lastIdx = -1;
    if (!t) { titleEl.textContent = 'Lyrics'; subEl.textContent = ''; state('Nothing is playing.'); return; }
    titleEl.textContent = t.title || t.id; subEl.textContent = t.artist || '';
    if (!LyricsMatch.clean(t).title || t.title === t.id) return state('Waiting for track info…');
    state('Looking up lyrics…');
    try {
      const r = await find(t);
      if (token !== loadToken) return;
      if (r.none) return state('No lyrics found on LRCLIB for this track.');
      if (r.instrumental) return state('Instrumental.');
      if (r.synced) {
        synced = parseLrc(r.synced);
        lineEls = synced.map(l => {
          const p = Object.assign(document.createElement('p'), { className: 'line', textContent: l.text || '…' });
          p.addEventListener('click', () => Modulo.Player.seek(l.ms));
          return p;
        });
        linesEl.replaceChildren(...lineEls);
      } else {
        synced = null; lineEls = [];
        linesEl.replaceChildren(Object.assign(document.createElement('div'), { className: 'plain', textContent: r.plain }));
      }
    } catch (e) {
      if (token === loadToken) state('Could not load lyrics: ' + e.message);
    }
  }

  function onProgress(p) {
    if (!synced || !synced.length) return;
    let i = -1;
    for (let k = 0; k < synced.length; k++) { if (synced[k].ms <= p.positionMs + 250) i = k; else break; }
    if (i === lastIdx) return;
    lastIdx = i;
    lineEls.forEach((el, k) => { el.classList.toggle('now', k === i); el.classList.toggle('past', k < i); });
    if (i >= 0) lineEls[i].scrollIntoView({ block: 'center', behavior: 'smooth' });
  }

  // Reload when the track changes, or when the same track's title/artist become known.
  const sig = t => t ? t.id + '|' + (t.title || '') + '|' + (t.artist || '') : '';
  Modulo.Player.addEventListener('songchange', t => { if (sig(t) !== sig(track)) load(t); });
  Modulo.Player.addEventListener('progress', onProgress);
  Modulo.Player.getState().then(s => { load(s.current); if (s.positionMs != null) onProgress(s); })
    .catch(e => state('Cannot read the player: ' + e.message));
})();
