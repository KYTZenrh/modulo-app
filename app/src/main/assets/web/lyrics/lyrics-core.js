'use strict';
/*
 * Lyrics engine (pure; unit-tested in tools/tests/lyrics-core.test.js). No DOM, no network.
 *
 * Sources, in order of preference (see docs/research/word-sync-lyrics.md):
 *   1. LRCLIB `lyricsfile` (Lyricsfile 1.0 YAML) when `hasWordSync` is true -> real word timings.
 *   2. `syncedLyrics` (LRC; enhanced LRC <mm:ss.xx> word tags are honoured if present) -> line timings,
 *      word timings ESTIMATED by letter count (marked `estimated: true`, shown as such in the UI).
 *   3. `plainLyrics` -> static text.
 * One record's sources are never merged: lyricsfile and syncedLyrics can split lines differently.
 *
 * Model: { kind: 'word'|'line'|'plain'|'instrumental'|'none', estimated: bool,
 *          lines: [{ start, end, text, words: [{ text, start, end }] }], plain?: string }
 * All times in milliseconds.
 */
(function (root) {
  const MAX_YAML = 1024 * 1024, MAX_WORDS = 50000;

  // ---------- Lyricsfile 1.0 ----------
  /** Parses a Lyricsfile YAML string with js-yaml (JSON schema, no custom types). Throws on invalid data. */
  function parseLyricsfile(text, yaml) {
    if (typeof text !== 'string' || !text || text.length > MAX_YAML) throw new Error('lyricsfile: empty or too large');
    const doc = yaml.load(text, { schema: yaml.JSON_SCHEMA });
    if (!doc || typeof doc !== 'object') throw new Error('lyricsfile: not a mapping');
    if (String(doc.version) !== '1.0') throw new Error('lyricsfile: unsupported version ' + doc.version);
    if (!Array.isArray(doc.lines)) throw new Error('lyricsfile: no lines');
    const ms = v => { if (!Number.isSafeInteger(v) || v < 0) throw new Error('lyricsfile: bad time ' + v); return v; };
    let words = 0;
    const lines = doc.lines.map(l => {
      const start = ms(l.start_ms);
      const end = l.end_ms == null ? null : ms(l.end_ms);
      if (end != null && end < start) throw new Error('lyricsfile: end before start');
      const w = Array.isArray(l.words) ? l.words.map(x => {
        const s = ms(x.start_ms), e = x.end_ms == null ? null : ms(x.end_ms);
        if (e != null && e < s) throw new Error('lyricsfile: word end before start');
        return { text: String(x.text == null ? '' : x.text), start: s, end: e };
      }) : [];
      words += w.length;
      if (words > MAX_WORDS) throw new Error('lyricsfile: too many words');
      return { start, end, text: String(l.text == null ? w.map(x => x.text).join('') : l.text), words: w };
    }).sort((a, b) => a.start - b.start);
    const hasWords = lines.some(l => l.words.length);
    finishEnds(lines);
    if (hasWords) {
      // Word end times are absent in practice: a word ends where the next word starts; the last at line end.
      for (const l of lines) {
        l.words.sort((a, b) => a.start - b.start);
        l.words.forEach((w, i) => { if (w.end == null) w.end = i + 1 < l.words.length ? l.words[i + 1].start : Math.max(l.end, w.start + 1); });
        if (!l.words.length) l.words = estimateLineWords(l);
      }
    }
    return {
      kind: hasWords ? 'word' : 'line', estimated: !hasWords, lines,
      instrumental: !!(doc.metadata && doc.metadata.instrumental),
      plain: typeof doc.plain === 'string' ? doc.plain : null,
    };
  }

  // ---------- LRC (with optional enhanced word tags) ----------
  const TAG = /\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)\]/g;
  const WORD_TAG = /<(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)>/g;
  const toMs = (m, s) => Math.round((parseInt(m, 10) * 60 + parseFloat(String(s).replace(':', '.'))) * 1000);

  function parseLrc(text) {
    let offset = 0;
    const m = /\[offset:\s*([+-]?\d+)\]/i.exec(text || ''); if (m) offset = parseInt(m[1], 10);
    const out = [];
    let enhanced = false;
    for (const raw of String(text || '').split(/\r?\n/)) {
      const tags = [...raw.matchAll(TAG)];
      if (!tags.length) continue;
      const body = raw.replace(TAG, '');
      const wordTags = [...body.matchAll(WORD_TAG)];
      for (const t of tags) {
        const start = Math.max(0, toMs(t[1], t[2]) - offset);
        let words = [];
        if (wordTags.length) {
          enhanced = true;
          // "<t1> word <t2> word2 <t3>": each tag starts the text that follows it; a final tag ends the line.
          const parts = body.split(WORD_TAG); // [pre, m, s, text, m, s, text, ...]
          for (let i = 1; i + 1 < parts.length; i += 3) {
            const wText = parts[i + 2] || '';
            const ws = Math.max(0, toMs(parts[i], parts[i + 1]) - offset);
            if (wText.trim()) words.push({ text: wText, start: ws, end: null });
            else if (words.length && words[words.length - 1].end == null) words[words.length - 1].end = ws;
          }
        }
        const text = body.replace(WORD_TAG, '').replace(/\s+/g, ' ').trim();
        out.push({ start, end: null, text, words });
      }
    }
    out.sort((a, b) => a.start - b.start);
    finishEnds(out);
    for (const l of out) {
      if (l.words.length) l.words.forEach((w, i) => { if (w.end == null) w.end = i + 1 < l.words.length ? l.words[i + 1].start : l.end; });
      else l.words = estimateLineWords(l);
    }
    return { kind: enhanced ? 'word' : 'line', estimated: !enhanced, lines: out.filter(l => l.text || l.words.length) };
  }

  /** Sets missing line ends: next line's start, or start + a duration estimate for the last line. */
  function finishEnds(lines) {
    lines.forEach((l, i) => {
      if (l.end == null) l.end = i + 1 < lines.length ? lines[i + 1].start : l.start + Math.max(2500, 70 * l.text.length);
    });
  }

  // ---------- estimated word timing (line-only lyrics) ----------
  /**
   * Spreads words over the time a line is probably sung: min(0.85 x gap to next line, max(800 ms, 70 ms x chars)),
   * weighted by letter count. Measured against real word timings: median error ~250 ms (docs/research).
   */
  function estimateLineWords(line) {
    const tokens = String(line.text).match(/\S+\s*/g) || [];
    if (!tokens.length) return [];
    const gap = Math.max(0, line.end - line.start);
    const sung = Math.max(1, Math.min(0.85 * gap || Infinity, Math.max(800, 70 * line.text.length)));
    const weight = t => Math.max(1, t.replace(/[^\p{L}\p{N}]/gu, '').length);
    const total = tokens.reduce((a, t) => a + weight(t), 0);
    let at = line.start;
    return tokens.map(t => {
      const d = sung * weight(t) / total;
      const w = { text: t, start: Math.round(at), end: Math.round(at + d) };
      at += d;
      return w;
    });
  }

  // ---------- record -> model ----------
  function fromRecord(rec, yaml) {
    if (!rec) return { kind: 'none', estimated: false, lines: [] };
    if (rec.instrumental) return { kind: 'instrumental', estimated: false, lines: [] };
    if (rec.hasWordSync && rec.lyricsfile && yaml) {
      try { const m = parseLyricsfile(rec.lyricsfile, yaml); if (m.kind === 'word') return m; } catch (e) { /* fall back to LRC */ }
    }
    if (rec.syncedLyrics) { const m = parseLrc(rec.syncedLyrics); if (m.lines.length) return m; }
    if (rec.plainLyrics) return { kind: 'plain', estimated: false, lines: [], plain: rec.plainLyrics };
    return { kind: 'none', estimated: false, lines: [] };
  }

  /** Line-timed lyrics from YouTube Music cue ranges ({text, start, end} ms) -> model with estimated words. */
  function fromTimedLines(raw) {
    const lines = (raw || []).filter(l => l && Number.isFinite(l.start) && Number.isFinite(l.end) && l.end >= l.start)
      .map(l => ({ start: l.start, end: l.end, text: String(l.text || '').replace(/^♪$/, '').trim() }))
      .filter(l => l.text);
    lines.sort((a, b) => a.start - b.start);
    lines.forEach(l => { l.words = estimateLineWords(l); });
    return lines.length ? { kind: 'line', estimated: true, lines } : { kind: 'none', estimated: false, lines: [] };
  }

  /**
   * APPROXIMATE timing for plain lyrics: there is no timing data, so lines are spread over the song
   * by syllable count, with stanza breaks as pauses, after an assumed intro (min(8% of the song, 15 s))
   * and before an assumed outro (6%). It drifts on real songs; the view labels it "Approximate timing"
   * and lets the listener shift it. Not a substitute for synced lyrics.
   */
  function approximatePlain(text, durationMs) {
    const raw = String(text || '').split(/\r?\n/).map(t => t.trim());
    if (!durationMs || durationMs < 20000 || !raw.some(Boolean)) return null;
    const syl = t => Math.max(1, (t.toLowerCase().match(/[aeiouyà-ÿ]+/g) || []).length || Math.ceil(t.length / 3));
    const units = [];
    let pendingBreak = false;
    for (const t of raw) {
      if (!t) { pendingBreak = units.length > 0; continue; }
      units.push({ text: t, pause: pendingBreak ? 4 : 0.6, w: syl(t) });
      pendingBreak = false;
    }
    const intro = Math.min(15000, durationMs * 0.08), outro = durationMs * 0.06;
    const span = durationMs - intro - outro;
    const total = units.reduce((a, u) => a + u.w + u.pause, 0);
    const per = span / total;
    let at = intro;
    const lines = units.map(u => {
      at += u.pause * per;
      const start = at, end = at + u.w * per;
      at = end;
      const l = { start: Math.round(start), end: Math.round(end), text: u.text };
      l.words = estimateLineWords(l);
      return l;
    });
    return { kind: 'line', estimated: true, approximate: true, lines, plain: text };
  }


  // ---------- TTML (word-timed, e.g. BetterLyrics) ----------
  const ENT = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
  const unent = t => t.replace(/&(#x[0-9a-f]+|#\d+|[a-z]+);/gi, (m, e) =>
    e[0] === '#' ? String.fromCodePoint(e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10)) : (ENT[e.toLowerCase()] ?? m));
  /** TTML clock value -> ms ("12.3", "1:02.345", "1:02:03.4", "12.3s"); NaN if invalid. */
  function ttmlTime(v) {
    if (v == null) return NaN;
    const s = String(v).trim().replace(/s$/, '');
    if (!/^\d+(?::\d+){0,2}(?:\.\d+)?$/.test(s)) return NaN;
    return Math.round(s.split(':').reduce((a, x) => a * 60 + parseFloat(x), 0) * 1000);
  }
  const attr = (tag, name) => { const m = new RegExp('\\s' + name + '="([^"]*)"').exec(tag); return m ? m[1] : null; };

  /**
   * Parses TTML lyrics into the model without a DOM (unit-testable). <p begin end> = line;
   * <span begin end> inside = word or syllable (spans not separated by whitespace form one word);
   * <span ttm:role="x-bg"> = background vocals; a second singer's ttm:agent = duet line (opposite).
   * Line-timed TTML (no word spans) gets estimated words.
   */
  function parseTtml(xml) {
    const text = String(xml || '');
    if (!text || text.length > 4 * 1024 * 1024) return { kind: 'none', estimated: false, lines: [] };
    const lines = [];
    let wordTimed = false, words = 0;
    // Singers declared in <head> (<ttm:agent type="person" xml:id="v1"/>): the first person is the lead;
    // lines of any other person are the duet partner (shown opposite). Groups/"other" are never opposite.
    const persons = [...text.matchAll(/<ttm:agent\b([^>]*)>/g)].map(m => m[1])
      .filter(a => attr(a, 'type') === 'person').map(a => attr(a, 'xml:id')).filter(Boolean);
    const lead = persons[0] || null;
    const P = /<p\b([^>]*)>([\s\S]*?)<\/p>/g;
    let pm;
    while ((pm = P.exec(text))) {
      const start = ttmlTime(attr(pm[1], 'begin')), end = ttmlTime(attr(pm[1], 'end'));
      if (!Number.isFinite(start)) continue;
      const agent = attr(pm[1], 'ttm:agent');
      const main = { words: [] }, bg = { words: [] };
      const stack = [];   // per open span: {bg, timed}
      const T = /<(\/?)span\b([^>]*)>|<br\s*\/?>|<[^>]+>|([^<]+)/g;
      let tm;
      while ((tm = T.exec(pm[2]))) {
        const inBg = stack.some(x => x.bg);
        const target = inBg ? bg : main;
        if (tm[3] != null) {
          const t = unent(tm[3]);
          const timed = stack.length && stack[stack.length - 1].timed;
          if (timed) target.words.push({ text: t, start: stack[stack.length - 1].start, end: stack[stack.length - 1].end });
          else if (target.words.length) target.words[target.words.length - 1].text += t;
          else if (t.trim()) target.words.push({ text: t, start: NaN, end: NaN });
        } else if (tm[0].startsWith('<span') || tm[0].startsWith('</span')) {
          if (tm[1]) { stack.pop(); continue; }
          const role = attr(tm[2], 'ttm:role');
          const b = ttmlTime(attr(tm[2], 'begin')), e = ttmlTime(attr(tm[2], 'end'));
          stack.push({ bg: role === 'x-bg', timed: Number.isFinite(b) && Number.isFinite(e), start: b, end: e });
        }
      }
      const finish = part => {
        let ws = part.words.filter(w => w.text);
        // background vocals are usually wrapped in parentheses in the text; keep them as sung
        const txt = ws.map(w => w.text).join('').replace(/\s+/g, ' ').trim();
        const timed = ws.length && ws.every(w => Number.isFinite(w.start) && Number.isFinite(w.end));
        if (timed) { wordTimed = true; words += ws.length; ws = ws.map(w => ({ text: w.text.replace(/\s+/g, ' '), start: w.start, end: Math.max(w.start, w.end) })); }
        return { text: txt, words: timed ? ws : null };
      };
      const m = finish(main), g = finish(bg);
      if (words > MAX_WORDS) break;
      const lineEnd = Number.isFinite(end) ? end : null;
      const line = { start, end: lineEnd, text: m.text, words: m.words || [] };
      if (g.text) {
        const gs = g.words ? g.words[0].start : start, ge = g.words ? g.words[g.words.length - 1].end : (lineEnd ?? start);
        line.bg = [{ start: gs, end: ge, text: g.text, words: g.words || [] }];
      }
      if (agent && lead && agent !== lead && persons.includes(agent)) line.opposite = true;
      if (line.text || line.bg) lines.push(line);
    }
    lines.sort((a, b) => a.start - b.start);
    finishEnds(lines);
    for (const l of lines) {
      if (!l.words.length) l.words = estimateLineWords(l);
      if (l.bg) for (const b of l.bg) { if (b.end == null) b.end = l.end; if (!b.words.length) b.words = estimateLineWords(b); }
    }
    if (!lines.length) return { kind: 'none', estimated: false, lines: [] };
    return { kind: wordTimed ? 'word' : 'line', estimated: !wordTimed, lines };
  }

  /** Reads `<body dur="5:54.320">` (ms) or null. */
  function ttmlDuration(xml) { const m = /<body\b[^>]*\sdur="([^"]+)"/.exec(String(xml || '')); const v = m ? ttmlTime(m[1]) : NaN; return Number.isFinite(v) ? v : null; }


  // ---------- aligning album word timing to another recording ----------
  const normLine = t => String(t || '').toLowerCase().normalize('NFKD').replace(/[^\p{L}\p{N}]+/gu, '');
  /**
   * Shifts a word-timed model (e.g. timed to the album audio) onto the audio a line-timed reference
   * belongs to (e.g. LRCLIB lyrics for the music video). Each reference line is found in the model's word
   * stream by its first three words (in order, so line splits may differ); the shift is the median of the
   * start differences. Accepted only when at least half of the reference lines are found and 80% of them
   * agree with the shift within 400 ms (one constant shift explains the timing; a video with an extra
   * break mid-song fails). Returns { model, offsetMs, paired, agree } or null.
   */
  function alignToReference(model, ref) {
    if (!model || !ref || !model.lines.length || !ref.lines.length) return null;
    // Word stream of the model; syllables ("fan","ta","sy ") are merged into words.
    const toks = [];
    for (const l of model.lines) {
      let cur = null;
      l.words.forEach((w, i) => {
        if (!cur) cur = { k: '', t: w.start };
        cur.k += w.text;
        if (/\s$/.test(w.text) || i === l.words.length - 1) { const k = normLine(cur.k); if (k) toks.push({ k, t: cur.t }); cur = null; }
      });
    }
    // Each reference line is located by its first (up to) three words; line splits may differ.
    const anchors = [];   // { t: model time, d: reference - model }
    let p = 0, usable = 0;
    for (const rl of ref.lines) {
      const words = String(rl.text).split(/\s+/).map(normLine).filter(Boolean);
      if (words.length < 2) continue;
      usable++;
      const n = Math.min(3, words.length);
      for (let i = p; i <= Math.min(toks.length - n, p + 80); i++) {
        let ok = true;
        for (let k = 0; k < n && ok; k++) ok = toks[i + k].k === words[k];
        if (ok) { anchors.push({ t: toks[i].t, d: rl.start - toks[i].t }); p = i + 1; break; }
      }
    }
    if (anchors.length < Math.max(3, 0.5 * usable)) return null;
    const median = xs => { const v = xs.slice().sort((x, y) => x - y); return v[v.length >> 1]; };
    const off = median(anchors.map(x => x.d));
    const agree = anchors.filter(x => Math.abs(x.d - off) <= 400).length / anchors.length;
    let shiftAt, piecewise = false, kept = anchors;
    if (agree >= 0.8) shiftAt = () => off;
    else {
      // Edited version (different intro, cuts, breaks): shift per segment between found lines. Outliers
      // (a line found at the wrong repeat) are dropped by comparing with the neighbours' median.
      kept = anchors.filter((x, i) => Math.abs(x.d - median(anchors.slice(Math.max(0, i - 2), i + 3).map(y => y.d))) <= 1000);
      if (kept.length < Math.max(3, 0.5 * usable)) return null;
      piecewise = true;
      shiftAt = t => { let d = kept[0].d; for (const x of kept) { if (x.t - 150 <= t) d = x.d; else break; } return d; };
    }
    const shiftLine = l => {
      const d = shiftAt(l.start);
      const f = x => Math.max(0, Math.round(x + d));   // one shift per line keeps the words' rhythm intact
      return Object.assign({}, l, { start: f(l.start), end: f(l.end), words: l.words.map(w => ({ text: w.text, start: f(w.start), end: f(w.end) })),
        bg: l.bg ? l.bg.map(b => Object.assign({}, b, { start: f(b.start), end: f(b.end), words: b.words.map(w => ({ text: w.text, start: f(w.start), end: f(w.end) })) })) : undefined });
    };
    const lines = model.lines.map(shiftLine);
    for (let i = 1; i < lines.length; i++) if (lines[i].start < lines[i - 1].start) lines[i].start = lines[i - 1].start;   // keep order after per-segment shifts
    const out = Object.assign({}, model, { lines, aligned: piecewise ? 'per-line' : 'constant' });
    return { model: out, offsetMs: off, paired: kept.length, agree, piecewise };
  }

  /** Index of the line being sung at time t (last line with start <= t), or -1 before the first. */
  function lineAt(lines, t) {
    let lo = 0, hi = lines.length - 1, ans = -1;
    while (lo <= hi) { const mid = (lo + hi) >> 1; if (lines[mid].start <= t) { ans = mid; lo = mid + 1; } else hi = mid - 1; }
    return ans;
  }

  /** 0..1 progress of a word at time t. */
  function wordProgress(w, t) {
    if (t <= w.start) return 0;
    if (t >= w.end) return 1;
    return (t - w.start) / Math.max(1, w.end - w.start);
  }

  // ---------- playback clock ----------
  /**
   * Interpolates the player position between (≈1 s) state updates. Jumps > 400 ms (seek, track change)
   * snap; smaller differences are absorbed over ~300 ms; it never runs backwards while playing.
   */
  class Clock {
    constructor() { this.base = 0; this.at = 0; this.playing = false; this.rate = 1; this.correction = 0; this.corrAt = 0; this.last = 0; }
    update(positionMs, playing, now, rate) {
      const predicted = this.now(now);
      this.rate = rate || 1;
      const diff = positionMs - predicted;
      if (!this.playing || !playing || Math.abs(diff) > 400) { this.correction = 0; this.last = positionMs; }
      else { this.correction = diff; this.corrAt = now; positionMs = predicted; }
      this.base = positionMs; this.at = now; this.playing = !!playing;
    }
    now(now) {
      if (!this.playing) return this.base;
      let t = this.base + (now - this.at) * this.rate;
      if (this.correction) { const k = Math.min(1, (now - this.corrAt) / 300); t += this.correction * k; }
      if (t < this.last) t = this.last;          // monotonic while playing
      this.last = t;
      return t;
    }
  }

  const api = { parseLyricsfile, parseLrc, parseTtml, alignToReference, ttmlDuration, ttmlTime, estimateLineWords, fromRecord, fromTimedLines, approximatePlain, lineAt, wordProgress, Clock };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.LyricsCore = api;
})(typeof window !== 'undefined' ? window : globalThis);
