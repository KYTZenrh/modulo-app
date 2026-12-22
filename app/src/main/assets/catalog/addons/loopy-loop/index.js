// A-B loop. Idea from Spicetify's "Loopy Loop"; independent implementation on the Modulo API.
// Progress events arrive about once a second, so the jump back happens within ~1 s after B.
let loop = { stage: 0, trackId: null, a: 0, b: 0 };   // stage 0 = off, 1 = A set, 2 = looping
let seeking = false;

const fmt = ms => { const s = Math.max(0, Math.round(ms / 1000)); return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0'); };

function button() {
  const label = loop.stage === 0 ? 'A-B loop: tap to set the start (A)'
    : loop.stage === 1 ? 'A-B loop: start ' + fmt(loop.a) + ', tap to set the end (B)'
    : 'A-B loop: looping ' + fmt(loop.a) + '-' + fmt(loop.b) + ', tap to clear';
  return Modulo.UI.addTopBarButton({ id: 'loop', label, icon: 'repeat' }, onTap);
}

function clear(msg) { loop = { stage: 0, trackId: null, a: 0, b: 0 }; button(); if (msg) Modulo.UI.showToast(msg); }

async function onTap() {
  if (loop.stage === 2) { clear('A-B loop cleared'); return; }
  const s = await Modulo.Player.getState();
  if (!s.current) { Modulo.UI.showToast('Play something first'); return; }
  if (loop.stage === 0 || loop.trackId !== s.current.id) {
    loop = { stage: 1, trackId: s.current.id, a: s.positionMs || 0, b: 0 };
    Modulo.UI.showToast('Loop start (A) at ' + fmt(loop.a) + '. Tap again at the end point (B).');
  } else {
    const b = s.positionMs || 0;
    if (b < loop.a + 2000) { Modulo.UI.showToast('B must be at least 2 s after A (' + fmt(loop.a) + ')'); return; }
    loop.b = b; loop.stage = 2;
    Modulo.UI.showToast('Looping ' + fmt(loop.a) + ' - ' + fmt(loop.b) + '. Tap again to stop.');
    await Modulo.Player.seek(loop.a);
  }
  button();
}

Modulo.Player.addEventListener('progress', async ({ positionMs }) => {
  if (loop.stage !== 2 || seeking || positionMs < loop.b) return;
  seeking = true;
  try { await Modulo.Player.seek(loop.a); } finally { setTimeout(() => { seeking = false; }, 800); }
});

Modulo.Player.addEventListener('songchange', t => {
  if (loop.stage !== 0 && (!t || t.id !== loop.trackId)) clear('Track changed: A-B loop cleared');
});

button();
