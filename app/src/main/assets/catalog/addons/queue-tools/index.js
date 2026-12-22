// Queue tools. Ideas from Spicetify's Quick Queue / Queue Time extensions; independent implementation.
// Indices are positions in the queue as Modulo.Queue.get() returns it (playback order unless shuffle is on).
// player:read is needed for the index of the current track.

async function snapshot() {
  const s = await Modulo.Player.getState();
  return { queue: s.queue || [], index: typeof s.index === 'number' ? s.index : -1, current: s.current || null };
}

/** Removes the given indices, highest first, so earlier indices stay valid. */
async function removeAll(indices) {
  const sorted = [...new Set(indices)].sort((a, b) => b - a);
  for (const i of sorted) await Modulo.Queue.remove(i);
  return sorted.length;
}

const plural = (n, word) => n + ' ' + word + (n === 1 ? '' : 's');

async function removeDuplicates() {
  const { queue, index } = await snapshot();
  // Keep one copy per track id: the current track if it is one of the copies, otherwise the first one.
  const keep = new Map();
  queue.forEach((t, i) => { if (!keep.has(t.id)) keep.set(t.id, i); });
  if (index >= 0 && queue[index]) keep.set(queue[index].id, index);
  const drop = queue.map((t, i) => (keep.get(t.id) === i ? -1 : i)).filter(i => i >= 0);
  const n = await removeAll(drop);
  Modulo.UI.showToast(n ? 'Removed ' + plural(n, 'duplicate') + ' from the queue' : 'No duplicates in the queue');
}

async function clearUpcoming() {
  const { queue, index } = await snapshot();
  const drop = [];
  for (let i = index + 1; i < queue.length; i++) drop.push(i);
  const n = await removeAll(drop);
  Modulo.UI.showToast(n ? 'Removed ' + plural(n, 'upcoming track') : 'Nothing is queued after the current track');
}

async function removePlayed() {
  const { index } = await snapshot();
  const drop = [];
  for (let i = 0; i < index; i++) drop.push(i);
  const n = await removeAll(drop);
  Modulo.UI.showToast(n ? 'Removed ' + plural(n, 'played track') : 'No played tracks in the queue');
}

const guard = fn => async () => { try { await fn(); } catch (e) { Modulo.UI.showToast('Queue tools: ' + e.message); } };

Modulo.UI.addMenuItem({ id: 'dedupe', label: 'Queue: remove duplicates' }, guard(removeDuplicates));
Modulo.UI.addMenuItem({ id: 'clear-upcoming', label: 'Queue: clear upcoming' }, guard(clearUpcoming));
Modulo.UI.addMenuItem({ id: 'remove-played', label: 'Queue: remove played' }, guard(removePlayed));

const fmt = ms => { const m = Math.round(ms / 60000); return m >= 60 ? Math.floor(m / 60) + ' h ' + (m % 60) + ' min' : m + ' min'; };

Modulo.UI.addTopBarButton({ id: 'queue', label: 'Queue summary', icon: 'list' }, guard(async () => {
  const s = await Modulo.Player.getState();
  const queue = s.queue || [], index = s.index || 0;
  if (!queue.length) { Modulo.UI.showToast('The queue is empty'); return; }
  const upcoming = queue.slice(index + 1);
  const known = upcoming.filter(t => t.durationMs > 0);
  let left = known.reduce((a, t) => a + t.durationMs, 0);
  if (s.durationMs) left += Math.max(0, s.durationMs - (s.positionMs || 0));
  const unknown = upcoming.length - known.length;
  Modulo.UI.showToast(plural(queue.length, 'track') + ' in the queue, ' + upcoming.length + ' upcoming, about ' + fmt(left) + ' left' +
    (unknown ? ' (' + unknown + ' without a known length)' : '') + '. Queue tools are in every track menu.', { duration: 6000 });
}));
