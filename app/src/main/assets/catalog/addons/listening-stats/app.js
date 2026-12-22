// Listening stats. Idea from Spicetify's "Stats" custom app; independent implementation.
// Data: Modulo.Library.getHistory() -> [{ id, title, artist, artistId, durationMs, thumbnail, playedAt, playCount }]
// (newest first, one entry per track, last 200 different tracks). Untrusted strings only go into textContent.
'use strict';
let tab = 'tracks';
let history = [];

const $ = id => document.getElementById(id);
function el(tag, cls, text) { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }

/** Display name for channel-style artists: "Foo - Topic" -> "Foo", "LuisFonsiVEVO" -> "Luis Fonsi". */
function cleanArtist(a) {
  let s = String(a || '').trim().replace(/\s*-\s*Topic$/i, '');
  if (/VEVO$/.test(s)) s = s.replace(/VEVO$/, '').replace(/([a-z])([A-Z])/g, '$1 $2');
  return s.trim();
}

const plays = h => (h.playCount > 0 ? h.playCount : 1);

function ago(ts) {
  const m = Math.round((Date.now() - ts) / 60000);
  if (m < 1) return 'just now';
  if (m < 60) return m + ' min ago';
  const h = Math.round(m / 60);
  if (h < 24) return h + ' h ago';
  const d = Math.round(h / 24);
  return d === 1 ? 'yesterday' : d + ' days ago';
}

function topTracks() {
  return history.slice().sort((a, b) => plays(b) - plays(a) || (b.playedAt || 0) - (a.playedAt || 0));
}

function topArtists() {
  const map = new Map();
  for (const h of history) {
    const name = cleanArtist(h.artist);
    if (!name) continue;
    const key = h.artistId || name.toLowerCase();
    const a = map.get(key) || { name, plays: 0, tracks: 0, last: 0, thumbnail: null };
    a.plays += plays(h); a.tracks += 1;
    if ((h.playedAt || 0) > a.last) { a.last = h.playedAt || 0; a.thumbnail = h.thumbnail || a.thumbnail; }
    map.set(key, a);
  }
  return [...map.values()].sort((a, b) => b.plays - a.plays || b.last - a.last);
}

function thumb(url, name, round) {
  if (url && /^https:\/\//.test(url)) {
    const img = el('img', 'thumb' + (round ? ' round' : ''));
    img.loading = 'lazy'; img.alt = ''; img.src = url;
    return img;
  }
  return el('div', 'thumb ph' + (round ? ' round' : ''), (name || '?').charAt(0).toUpperCase());
}

function row(rank, img, t1, t2, count, frac) {
  const r = el('div', 'row');
  if (frac != null) { const bar = el('div', 'bar'); bar.style.width = Math.max(4, Math.round(frac * 100)) + '%'; r.append(bar); }
  if (rank != null) r.append(el('div', 'rank', String(rank)));
  const meta = el('div', 'meta');
  meta.append(el('div', 't1', t1), el('div', 't2', t2));
  r.append(img, meta, el('div', 'count', count));
  return r;
}

function renderSummary() {
  const total = history.reduce((a, h) => a + plays(h), 0);
  const artists = topArtists().length;
  const box = $('summary');
  box.replaceChildren(...[[total, total === 1 ? 'play' : 'plays'], [history.length, 'different tracks'], [artists, artists === 1 ? 'artist' : 'artists']]
    .map(([n, label]) => { const s = el('div', 'stat'); s.append(el('b', null, String(n)), el('span', null, label)); return s; }));
}

function render() {
  renderSummary();
  const list = $('list');
  if (!history.length) { list.replaceChildren(el('p', 'state', 'No plays recorded yet. Play some music and come back.')); return; }
  let rows = [];
  if (tab === 'tracks') {
    const top = topTracks().slice(0, 50), max = plays(top[0]);
    rows = top.map((h, i) => row(i + 1, thumb(h.thumbnail, h.title), h.title || h.id, cleanArtist(h.artist) || 'Unknown artist',
      plays(h) + (plays(h) === 1 ? ' play' : ' plays'), plays(h) / max));
  } else if (tab === 'artists') {
    const top = topArtists().slice(0, 50), max = top.length ? top[0].plays : 1;
    rows = top.map((a, i) => row(i + 1, thumb(a.thumbnail, a.name, true), a.name, a.tracks + (a.tracks === 1 ? ' track' : ' tracks') + ', last ' + ago(a.last),
      a.plays + (a.plays === 1 ? ' play' : ' plays'), a.plays / max));
  } else {
    rows = history.slice(0, 100).map(h => row(null, thumb(h.thumbnail, h.title), h.title || h.id, cleanArtist(h.artist) || 'Unknown artist',
      h.playedAt ? ago(h.playedAt) : '', null));
  }
  list.replaceChildren(...rows);
}

async function load() {
  try {
    const h = await Modulo.Library.getHistory();
    history = Array.isArray(h) ? h.filter(x => x && x.id) : [];
    render();
  } catch (e) {
    $('list').replaceChildren(el('p', 'state', 'Could not read the play history: ' + e.message));
  }
}

$('tabs').addEventListener('click', e => {
  const b = e.target.closest('button[data-tab]');
  if (!b) return;
  tab = b.dataset.tab;
  for (const x of $('tabs').querySelectorAll('button')) x.setAttribute('aria-selected', String(x === b));
  render();
});
$('refresh').addEventListener('click', load);
document.addEventListener('visibilitychange', () => { if (!document.hidden) load(); });
setInterval(() => { if (!document.hidden) load(); }, 30000);
load();
