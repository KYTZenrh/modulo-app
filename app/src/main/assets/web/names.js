'use strict';
/* Display-only cleanup of channel-style artist names. Mirrors source-api ArtistNames.kt; both are
 * tested against tools/tests/artist-names.vectors.json. Stored track data is never modified. */
(function (root) {
  const SUFFIX = /\s*(?:-\s*Topic|VEVO|Official(?:\s+(?:Channel|Music))?|Oficial)\s*$/i;
  const GLUED = /(?<=[\p{L}\p{N}])(?:VEVO|Official|Oficial)$/iu;
  const MONTH = '(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?';
  const DATES = [
    new RegExp('^\\d{1,2}\\s+' + MONTH + '\\s+\\d{4}$', 'i'),
    new RegExp('^' + MONTH + '\\s+\\d{1,2},?\\s+\\d{4}$', 'i'),
    /^\d{4}-\d{2}-\d{2}$/,
    /^\d+\s+(?:second|minute|hour|day|week|month|year)s?\s+ago$/i,
  ];

  function isDateLike(s) { return s != null && DATES.some(r => r.test(String(s).trim())); }
  const compact = s => String(s).toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');

  function splitCamel(s) {
    if (/\s/.test(s)) return s;
    return s.replace(/(Ma?c)([A-Z])/g, '$1\u0000$2')
      .replace(/([a-zß-ÿ])([A-ZÀ-Þ])/g, '$1 $2')
      .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
      .replace(/\u0000/g, '');
  }

  function display(artist, title) {
    const raw = (artist == null ? '' : String(artist)).trim();
    if (!raw || isDateLike(raw)) return null;
    const stripped = raw.replace(SUFFIX, '').trim() || raw;
    const m = title ? String(title).trim().match(/^(.+?)\s+[-–—]\s+.+$/) : null;
    if (m) {
      const left = m[1].trim(), a = compact(left), b = compact(stripped);
      if (a && b && (a === b || a.startsWith(b) || b.startsWith(a))) return left;
    }
    return GLUED.test(raw) ? splitCamel(stripped) : stripped;
  }

  /** Artist line for a track object: cleaned artist, else a non-date subtitle. */
  function artistOf(t) {
    if (!t) return '';
    return display(t.artist, t.title) || (t.subtitle && !isDateLike(t.subtitle) ? t.subtitle : '') || '';
  }

  const api = { display, isDateLike, splitCamel, artistOf };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.Names = api;
})(typeof window !== 'undefined' ? window : globalThis);
