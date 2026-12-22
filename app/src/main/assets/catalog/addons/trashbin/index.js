// Trash bin: skip songs and artists you never want to hear.
// Idea from Spicetify's "Trashbin" extension; this is an independent implementation on the Modulo API.
// Runs in a sandboxed Worker: only the Modulo API is available.
const KEY = 'trash';
let trash = { songs: {}, artists: {} };      // songs: id -> {title, artist}; artists: key -> {name, artistId}
let lastSkip = { id: null, at: 0 };

const norm = s => String(s || '').trim().toLowerCase();
function artistKey(t) { return t.artistId ? 'id:' + t.artistId : (t.artist ? 'name:' + norm(t.artist) : null); }

/** Key of the trash entry matching this track's artist (by channel id or by name), or null. */
function artistEntry(t) {
  if (!t) return null;
  for (const [k, a] of Object.entries(trash.artists)) {
    if ((t.artistId && a.artistId === t.artistId) || (t.artist && a.name && norm(a.name) === norm(t.artist))) return k;
  }
  return null;
}

function reason(t) {
  if (!t || !t.id) return null;
  if (trash.songs[t.id]) return 'song';
  if (artistEntry(t)) return 'artist';
  return null;
}

async function save() { await Modulo.Storage.set(KEY, trash); }

async function skipIfTrashed(t) {
  const why = reason(t);
  if (!why) return;
  // songchange can fire twice for one track (metadata filled after resolve): act once.
  if (lastSkip.id === t.id && Date.now() - lastSkip.at < 5000) return;
  lastSkip = { id: t.id, at: Date.now() };
  const s = await Modulo.Player.getState();
  if (!s.current || s.current.id !== t.id) return;
  const label = '"' + (t.title || t.id) + '"' + (why === 'artist' ? ' (trashed artist)' : '');
  if (s.index < (s.queue || []).length - 1 || s.repeat === 'all') {
    await Modulo.Player.next();
    Modulo.UI.showToast('Skipped ' + label);
  } else {
    await Modulo.Player.pause();
    Modulo.UI.showToast('Paused: ' + label + ' is in the trash bin and nothing is queued after it');
  }
}

async function checkCurrent() {
  const s = await Modulo.Player.getState();
  if (s.current) await skipIfTrashed(s.current);
}

Modulo.UI.addMenuItem({ id: 'trash-song', label: 'Trash this song' }, async t => {
  if (!t || !t.id) return;
  trash.songs[t.id] = { title: t.title || t.id, artist: t.artist || '' };
  await save();
  Modulo.UI.showToast('Trashed "' + (t.title || t.id) + '"');
  checkCurrent();
});

Modulo.UI.addMenuItem({ id: 'trash-artist', label: 'Trash this artist' }, async t => {
  const k = t && artistKey(t);
  if (!k) { Modulo.UI.showToast('This track has no artist to trash'); return; }
  trash.artists[k] = { name: t.artist || '', artistId: t.artistId || null };
  await save();
  Modulo.UI.showToast('Trashed artist ' + (t.artist || t.artistId));
  checkCurrent();
});

Modulo.UI.addMenuItem({ id: 'untrash', label: 'Untrash this song / artist' }, async t => {
  if (!t) return;
  const removed = [];
  if (trash.songs[t.id]) { delete trash.songs[t.id]; removed.push('"' + (t.title || t.id) + '"'); }
  const k = artistEntry(t);
  if (k) { removed.push('artist ' + (trash.artists[k].name || t.artist)); delete trash.artists[k]; }
  if (!removed.length) { Modulo.UI.showToast('Neither this song nor its artist is in the trash bin'); return; }
  await save();
  Modulo.UI.showToast('Removed from the trash bin: ' + removed.join(', '));
});

Modulo.UI.addTopBarButton({ id: 'trash', label: 'Trash bin', icon: 'trash-2' }, () => {
  const songs = Object.values(trash.songs), artists = Object.values(trash.artists);
  if (!songs.length && !artists.length) { Modulo.UI.showToast('The trash bin is empty. Use a track menu to trash a song or an artist.'); return; }
  const names = songs.slice(0, 3).map(s => s.title).concat(artists.slice(0, 3).map(a => a.name));
  Modulo.UI.showToast(songs.length + ' song(s) and ' + artists.length + ' artist(s) in the trash bin: ' + names.join(', ') +
    (songs.length > 3 || artists.length > 3 ? ', ...' : ''), { duration: 6000 });
});

Modulo.Player.addEventListener('songchange', t => { if (t) skipIfTrashed(t); });

Modulo.Storage.get(KEY).then(v => {
  if (v && typeof v === 'object') trash = { songs: v.songs || {}, artists: v.artists || {} };
  return checkCurrent();
});
