// Sample extension (acceptance C2): reads the current track, reacts to track changes,
// adds a top-bar button and shows toasts. Runs in a sandboxed Worker; only the Modulo API is available.
let current = null;

async function bump(track) {
  const counts = (await Modulo.Storage.get('playCounts')) || {};
  counts[track.id] = (counts[track.id] || 0) + 1;
  await Modulo.Storage.set('playCounts', counts);
  return counts[track.id];
}

Modulo.Player.addEventListener('songchange', async track => {
  if (!track || (current && current.id === track.id)) return;
  current = track;
  const n = await bump(track);
  Modulo.UI.showToast('Now playing: ' + track.title + (n > 1 ? ' (played ' + n + '×)' : ''));
});

Modulo.UI.addTopBarButton({ id: 'whats-playing', label: 'What is playing?', icon: 'music' }, async () => {
  const s = await Modulo.Player.getState();
  Modulo.UI.showToast(s.current ? s.current.title + ' — ' + (s.current.artist || 'unknown') + (s.isPlaying ? '' : ' (paused)') : 'Nothing is playing');
});

Modulo.Player.getState().then(s => { current = s.current; });
