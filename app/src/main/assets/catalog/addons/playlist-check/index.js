// "Which playlists contain this?" Idea from Spicetify playlist-membership extensions; independent implementation.
Modulo.UI.addMenuItem({ id: 'which', label: 'Which playlists contain this?' }, async track => {
  if (!track || !track.id) return;
  try {
    const [playlists, likes] = await Promise.all([Modulo.Library.getPlaylists(), Modulo.Library.getLikes()]);
    const hits = playlists
      .map(p => ({ name: p.name, n: (p.tracks || []).filter(t => t.id === track.id).length }))
      .filter(p => p.n > 0);
    const liked = likes.some(t => t.id === track.id);
    const title = '"' + (track.title || track.id) + '"';
    if (!hits.length) {
      Modulo.UI.showToast(title + ' is not in any of your ' + playlists.length + ' playlist(s)' + (liked ? ', but it is a liked song' : ''));
      return;
    }
    const names = hits.map(p => p.name + (p.n > 1 ? ' (' + p.n + 'x)' : ''));
    Modulo.UI.showToast(title + ' is in ' + hits.length + ' playlist(s): ' + names.join(', ') + (liked ? '. Also a liked song.' : ''), { duration: 6000 });
  } catch (e) {
    Modulo.UI.showToast('Could not read your playlists: ' + e.message);
  }
});
