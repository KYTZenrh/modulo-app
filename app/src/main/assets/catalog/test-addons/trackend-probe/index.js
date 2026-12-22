// Test probe (acceptance EXT2): records "trackend" events in storage key "ends" (newest last, max 20).
let chain = Promise.resolve();
Modulo.Player.addEventListener('trackend', e => {
  chain = chain.then(async () => {
    const ends = (await Modulo.Storage.get('ends')) || [];
    ends.push({ id: e.track && e.track.id, playedMs: e.playedMs, durationMs: e.durationMs, completed: e.completed, skipped: e.skipped, reason: e.reason, at: Date.now() });
    await Modulo.Storage.set('ends', ends.slice(-20));
  });
});
