// Playback speed cycler (an idea from the Spicetify add-on study); independent implementation on the Modulo API.
// player:read is only used to read the speed the player really has (it survives add-on restarts).
const STEPS = [1, 1.25, 1.5, 0.75];

function button(speed) {
  return Modulo.UI.addTopBarButton({ id: 'speed', label: 'Playback speed ' + speed + 'x (tap to change)', icon: 'timer' }, async () => {
    const cur = await Modulo.Player.getSpeed();
    const i = STEPS.findIndex(s => Math.abs(s - cur) < 0.01);
    const next = STEPS[(i + 1) % STEPS.length];        // a speed not in STEPS (i = -1) goes back to 1.0x
    const applied = await Modulo.Player.setSpeed(next);
    Modulo.UI.showToast('Playback speed ' + applied + 'x');
    button(applied);
  });
}

Modulo.Player.getSpeed().then(button, () => button(1));
