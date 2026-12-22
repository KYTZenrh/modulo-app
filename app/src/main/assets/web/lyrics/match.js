// Lyrics matching rules (pure; unit-tested in tools/tests/lyrics-match.test.js). Copy shared with the lyrics add-on.
// Turns YouTube-style metadata ("LuisFonsiVEVO", "Artist - Title (Official Video)") into clean
// artist/title guesses and picks the best LRCLIB result.
(function (root) {
  'use strict';

  // Channel suffixes that are not part of an artist's name.
  const CHANNEL_SUFFIX = /\s*(?:-\s*Topic|VEVO|Official(?:\s+(?:Channel|Music|YouTube(?:\s+Channel)?))?|Oficial)\s*$/i;
  // Bracketed noise in video titles (several languages).
  const NOISE = /\s*[\(\[][^)\]]*\b(official|oficial|officiel|video|vídeo|audio|lyrics?|letra|paroles|visuali[sz]er|remaster(ed)?|4k|hd|hq|mv|clip|full song|from\s+["“].+["”])[^)\]]*[\)\]]/ig;
  const FEAT = /\s*[\(\[]?\b(feat\.?|ft\.?|featuring|con|x)\s+[^)\]\-|]*[\)\]]?/i;

  /** "LuisFonsi" -> "Luis Fonsi"; leaves names with spaces, all-caps names and "Mc"/"Mac" prefixes alone. */
  function splitCamel(name) {
    if (!name || /\s/.test(name)) return name;
    return name
      .replace(/(Ma?c)([A-Z])/g, '$1\u0000$2')               // protect McCartney / MacDonald
      .replace(/([a-zß-ÿ])([A-ZÀ-Þ])/g, '$1 $2')
      .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')              // "ABBAGold" -> "ABBA Gold"
      .replace(/\u0000/g, '');
  }

  function cleanArtist(raw) {
    if (!raw) return '';
    let a = String(raw).trim();
    for (let i = 0; i < 3 && CHANNEL_SUFFIX.test(a); i++) a = a.replace(CHANNEL_SUFFIX, '').trim();
    return splitCamel(a).trim();
  }

  function stripTitle(t) {
    let s = String(t || '').replace(NOISE, '');
    s = s.replace(/\s*[|｜].*$/, '');                         // "Song | Movie | Singer" -> "Song"
    s = s.replace(FEAT, ' ');
    return s.replace(/["“”]/g, '').replace(/\s{2,}/g, ' ').trim();
  }

  /** Returns { title, artist } guesses from a track's title/artist. */
  function clean(track) {
    let title = stripTitle(track.title);
    let artist = cleanArtist(track.artist);
    const m = title.match(/^(.+?)\s+[-–—]\s+(.+)$/);
    if (m) {
      const left = cleanArtist(m[1]);
      const sameAsChannel = !artist || norm(left).includes(norm(artist)) || norm(artist).includes(norm(left));
      // "Artist - Title": trust the left part as the artist when it matches the channel or no artist is known.
      if (sameAsChannel || !artist) { artist = left; title = stripTitle(m[2]); }
    }
    return { title: title.trim(), artist: artist.trim() };
  }

  function norm(s) {
    return String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase()
      .replace(/&/g, ' and ').replace(/[^a-z0-9ऀ-ॿ]+/g, ' ').trim();
  }

  function similar(a, b) {
    const x = norm(a), y = norm(b);
    if (!x || !y) return 0;
    if (x === y) return 1;
    if (x.includes(y) || y.includes(x)) return 0.8;
    const A = new Set(x.split(' ')), B = new Set(y.split(' '));
    let common = 0; A.forEach(w => { if (B.has(w)) common++; });
    return common / Math.max(A.size, B.size);
  }

  /** Lookup plan, most specific first. Each step is a path for https://lrclib.net. */
  function plan(track) {
    const c = clean(track);
    const q = encodeURIComponent;
    const steps = [];
    const dur = track.durationMs ? Math.round(track.durationMs / 1000) : null;
    if (c.artist && dur) steps.push({ kind: 'get', path: '/api/get?track_name=' + q(c.title) + '&artist_name=' + q(c.artist) + '&duration=' + dur });
    if (c.artist) steps.push({ kind: 'search', path: '/api/search?track_name=' + q(c.title) + '&artist_name=' + q(c.artist) });
    steps.push({ kind: 'search', path: '/api/search?track_name=' + q(c.title) });   // title-only fallback
    return { clean: c, durationSec: dur, steps };
  }

  /**
   * Picks the best search result. A title-only search can return other songs with the same name,
   * so a hit must match the title AND either the artist or the duration (±5 s).
   */
  function pick(results, c, durationSec) {
    const ok = [];
    for (const r of results || []) {
      if (!r || (!r.syncedLyrics && !r.plainLyrics && !r.instrumental)) continue;
      const t = similar(stripTitle(r.trackName || r.name), c.title);
      if (t < 0.8) continue;
      const a = c.artist ? similar(r.artistName, c.artist) : 0;
      const dd = durationSec && r.duration ? Math.abs(r.duration - durationSec) : null;
      const durOk = dd != null && dd <= 5;
      if (a < 0.5 && !durOk) continue;
      ok.push({ r, score: t + a + (durOk ? 1 - dd / 10 : 0) });
    }
    // Among acceptable matches, synced lyrics always win over plain ones.
    const synced = ok.filter(x => x.r.syncedLyrics);
    const pool = synced.length ? synced : ok;
    pool.sort((x, y) => y.score - x.score);
    return pool.length ? pool[0].r : null;
  }

  const api = { splitCamel, cleanArtist, stripTitle, clean, norm, similar, plan, pick };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.LyricsMatch = api;
})(typeof window !== 'undefined' ? window : globalThis);
