'use strict';
/*
 * Built-in lyrics lookup (host page). All network goes through fixed-host native bridge methods
 * (the page itself has connect-src 'none'): lyrics.lrclib, lyrics.betterlyrics,
 * lyrics.youtube.
 *
 * Order (best first; a source is only used when its timing belongs to THIS audio):
 *  1. Word timing: BetterLyrics TTML whose duration is within ±2.5 s of the track (queried with the
 *     track's and LRCLIB's catalogue durations, since it needs the exact one), LRCLIB Lyricsfile word
 *     sync within ±2 s.
 *  2. Line timing: BetterLyrics line TTML, LRCLIB `syncedLyrics` (closest duration wins), YouTube
 *     Music timed lines. Word timing inside a line is ESTIMATED and labelled so.
 * SimpMusic's lyrics API was evaluated and NOT used: it answers 403 "only available to SimpMusic
 * clients" to any other user agent (checked 2026-11-14).
 *  3. Plain text spread over the song ("Approximate timing").
 * LRCLIB candidates must match the title and the artist or duration (LyricsMatch); BetterLyrics is
 * queried by exact title/artist/duration.
 * Results are cached in memory per track. 429 -> back off for Retry-After, per host.
 */
(function (root) {
  const cache = new Map();
  const inflight = new Map();
  const blockedUntil = {};
  const MAX_CACHE = 60;

  async function bridge(method, params, host) {
    if (Date.now() < (blockedUntil[host] || 0)) return null;
    let r;
    try { r = await Native.call(method, params); } catch (e) { return null; }   // switched off / transport error
    if (r.status === 429) { blockedUntil[host] = Date.now() + (r.retryAfter || 30) * 1000 * (1 + Math.random() * 0.3); return null; }
    if (r.status < 200 || r.status >= 300 || !r.body) return null;
    try { return JSON.parse(r.body); } catch (e) { return null; }
  }

  /** Share of letters that are Latin script (0..1), or null when there are too few letters. */
  function latinShare(text) {
    const letters = String(text || '').match(/\p{L}/gu) || [];
    if (letters.length < 20) return null;
    return letters.filter(c => /\p{Script=Latin}/u.test(c)).length / letters.length;
  }
  function sameScript(text, ref) {
    const a = latinShare(text), b = latinShare(ref);
    return a == null || b == null || Math.abs(a - b) < 0.5;
  }

  /** LRCLIB records that match the track, best first: synced before plain, then closest duration. */
  function rankLrclib(records, c, durSec) {
    const seen = new Set(), out = [];
    for (const r of records) {
      if (!r || seen.has(r.id) || (!r.syncedLyrics && !r.plainLyrics && !r.instrumental && !r.hasWordSync)) continue;
      seen.add(r.id);
      const t = LyricsMatch.similar(LyricsMatch.stripTitle(r.trackName || r.name), c.title);
      if (t < 0.8) continue;
      const a = c.artist ? LyricsMatch.similar(r.artistName, c.artist) : 0;
      const dd = durSec && r.duration ? Math.abs(r.duration - durSec) : null;
      if (a < 0.5 && !(dd != null && dd <= 5)) continue;
      out.push({ r, t, a, dd, synced: !!r.syncedLyrics });
    }
    out.sort((x, y) => (y.synced - x.synced) || ((x.dd ?? 99) - (y.dd ?? 99)) || ((y.t + y.a) - (x.t + x.a)));
    return out;
  }

  /** Back-compat for tests/tools: best LRCLIB record with tier (3 word ±2 s, 2 synced ±5 s, 1 other). */
  function rank(records, c, durSec) {
    const list = rankLrclib(records, c, durSec);
    const w = list.find(x => x.r.hasWordSync && x.dd != null && x.dd <= 2);
    if (w) return { r: w.r, tier: 3 };
    const b = list[0];
    if (!b) return null;
    return { r: b.r, tier: b.synced && (b.dd == null || b.dd <= 5) ? 2 : 1 };
  }

  async function lookup(track) {
    const p = LyricsMatch.plan(track);
    if (!p.clean.title || p.clean.title === track.id) return { kind: 'none', estimated: false, lines: [], reason: 'waiting' };
    const durSec = p.durationSec;
    const isVideoId = /^[A-Za-z0-9_-]{11}$/.test(track.id);
    const tried = [];

    // 1. LRCLIB (also the reference text and the album durations for BetterLyrics)
    const recs = [];
    for (const step of p.steps) {
      const res = await bridge('lyrics.lrclib', { path: step.path }, 'lrclib');
      const arr = Array.isArray(res) ? res : res ? [res] : [];
      recs.push(...arr);
      const best = rankLrclib(recs, p.clean, durSec)[0];
      if (best && best.synced && (best.dd == null || best.dd <= 2)) break;
    }
    const lrc = rankLrclib(recs, p.clean, durSec);
    tried.push({ provider: 'LRCLIB', candidates: lrc.length, synced: lrc.filter(x => x.synced).length });
    const refText = lrc.length ? (lrc[0].r.plainLyrics || lrc[0].r.syncedLyrics || '') : '';
    const lrcWord = lrc.find(x => x.r.hasWordSync && x.dd != null && x.dd <= 2);
    if (lrc.length && lrc[0].r.instrumental && !lrc[0].synced) return finish({ kind: 'instrumental', estimated: false, lines: [] }, { provider: 'LRCLIB' }, tried);

    let simpLine = null;   // best non-LRCLIB line-timed candidate (BetterLyrics line TTML)

    // 3. BetterLyrics (word TTML; it needs the exact catalogue duration, so try the track's and LRCLIB's).
    //    TTML for another recording (album vs music video) is shifted onto this audio only when LRCLIB has
    //    line timing for THIS length and one constant shift explains it (LyricsCore.alignToReference).
    const lrcHere = lrc.find(x => x.synced && x.dd != null && x.dd <= 2);
    const refModel = lrcHere ? LyricsCore.parseLrc(lrcHere.r.syncedLyrics) : null;
    if (durSec) {
      const near = lrc.filter(x => x.r.duration).map(x => Math.round(x.r.duration)).filter(d => d !== durSec)
        .sort((a, b) => Math.abs(a - durSec) - Math.abs(b - durSec));
      let ds = [...new Set([durSec, ...near])].filter(d => Math.abs(d - durSec) <= 3).slice(0, 2);
      // A music video's audio is longer/shorter than the album's: get the song version's length from
      // YouTube Music (a Songs search for title + artist) so BetterLyrics can be asked for the album timing.
      if (refModel) ds = [...new Set(ds.concat(await songDurations(track, p.clean)))].slice(0, 4);
      for (const d of ds) {
        const j = await bridge('lyrics.betterlyrics', { title: p.clean.title, artist: p.clean.artist || '', durationSec: d }, 'better');
        tried.push({ provider: 'BetterLyrics', d, hit: !!(j && j.ttml) });
        if (!j || typeof j.ttml !== 'string') continue;
        const m = LyricsCore.parseTtml(j.ttml);
        if (m.lines.length < 3) continue;
        const tDur = LyricsCore.ttmlDuration(j.ttml);
        const sameAudio = tDur == null ? Math.abs(d - durSec) <= 2 : Math.abs(tDur / 1000 - durSec) <= 2.5;
        if (m.kind === 'word' && sameAudio) return finish(m, { provider: 'BetterLyrics' }, tried);
        if (m.kind === 'word' && refModel) {
          const a = LyricsCore.alignToReference(m, refModel);
          tried.push({ provider: 'BetterLyrics', align: a ? { offsetMs: a.offsetMs, paired: a.paired, agree: +a.agree.toFixed(2), piecewise: a.piecewise } : 'rejected' });
          if (a) return finish(a.model, { provider: 'BetterLyrics', credit: a.piecewise ? 'album timing aligned line by line to this version (LRCLIB)'
            : 'album timing shifted ' + (a.offsetMs >= 0 ? '+' : '') + (a.offsetMs / 1000).toFixed(1) + ' s to this version' }, tried);
        }
        if (m.kind === 'line' && sameAudio && !simpLine) simpLine = { m, credit: null, provider: 'BetterLyrics' };
      }
    }

    // 4. LRCLIB word sync, then the best line-synced source
    if (lrcWord) {
      const m = LyricsCore.fromRecord(lrcWord.r, window.jsyaml);
      if (m.kind === 'word') return finish(m, lrcSource(lrcWord), tried);
    }
    if (simpLine) return finish(simpLine.m, { provider: simpLine.provider, credit: simpLine.credit }, tried);
    const lrcSynced = lrc.find(x => x.synced);
    if (lrcSynced) {
      const m = LyricsCore.fromRecord(Object.assign({}, lrcSynced.r, { hasWordSync: false }), null);
      if (m.kind === 'line' || m.kind === 'word') return finish(m, lrcSource(lrcSynced), tried);
    }

    // 5. YouTube Music (sometimes line-timed, usually plain)
    let yt = null;
    if (isVideoId) { try { yt = await Native.call('lyrics.youtube', { videoId: track.id }); } catch (e) { yt = null; } }
    tried.push({ provider: 'YouTube Music', kind: yt && yt.kind });
    const ytSource = { provider: 'YouTube Music', credit: (yt && yt.source) || null };
    if (yt && yt.kind === 'timed') {
      const m = LyricsCore.fromTimedLines(yt.lines);
      if (m.kind === 'line') return finish(m, ytSource, tried);
    }
    const lrcPlain = lrc.find(x => x.r.plainLyrics);
    const plainText = (yt && yt.kind === 'plain' && yt.text) || (lrcPlain && lrcPlain.r.plainLyrics);
    const plainSource = yt && yt.kind === 'plain' && yt.text ? ytSource : lrcPlain ? lrcSource(lrcPlain) : null;
    if (plainText) {
      const m = LyricsCore.approximatePlain(plainText, durSec ? durSec * 1000 : 0);
      if (m) return finish(m, plainSource, tried);
      return finish({ kind: 'plain', estimated: false, lines: [], plain: plainText }, plainSource, tried);
    }
    return finish({ kind: 'none', estimated: false, lines: [] }, null, tried);
  }

  /** Lengths (s) of matching YouTube Music song versions of a track, closest first (max 2). */
  async function songDurations(track, c) {
    if (!c.artist) return [];
    let items = [];
    try { items = await Native.call('catalog.search', { query: c.title + ' ' + c.artist, filter: 'SONGS' }); } catch (e) { return []; }
    const out = [];
    for (const it of (items || []).slice(0, 6)) {
      if (it.kind !== 'TRACK' || !it.durationMs || it.id === track.id) continue;
      if (LyricsMatch.similar(LyricsMatch.stripTitle(it.title || ''), c.title) < 0.8) continue;
      if (LyricsMatch.similar(LyricsMatch.cleanArtist(it.artist || it.subtitle || ''), c.artist) < 0.5) continue;
      out.push(Math.round(it.durationMs / 1000));
    }
    const d0 = track.durationMs ? track.durationMs / 1000 : 0;
    return [...new Set(out)].sort((a, b) => Math.abs(a - d0) - Math.abs(b - d0)).slice(0, 2);
  }

  function lrcSource(x) {
    return { provider: 'LRCLIB', name: x.r.trackName, artist: x.r.artistName, id: x.r.id, durationSec: x.r.duration, durationDiff: x.dd };
  }
  function finish(model, source, tried) {
    if (source) model.source = source;
    model.tried = tried;
    return model;
  }

  /** Lyrics model for a track (cached). Concurrent calls for the same track share one lookup. */
  function get(track) {
    if (!track || !track.id) return Promise.resolve({ kind: 'none', estimated: false, lines: [] });
    const key = track.id + '|' + (track.title || '') + '|' + (track.artist || '');
    if (cache.has(key)) return Promise.resolve(cache.get(key));
    if (inflight.has(key)) return inflight.get(key);
    const pr = lookup(track).then(m => {
      if (m.reason !== 'waiting') { cache.set(key, m); if (cache.size > MAX_CACHE) cache.delete(cache.keys().next().value); }
      return m;
    }).finally(() => inflight.delete(key));
    inflight.set(key, pr);
    return pr;
  }

  root.LyricsService = { get, rank, rankLrclib, sameScript };
})(window);
