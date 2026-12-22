// Example extension: sleep timer as a top-bar button.
// Note: extensions run in the UI's WebView, which Android may pause when the app is in the
// background; Modulo's built-in sleep timer (Now playing > Sleep) runs natively and is the
// reliable one with the screen off. This example shows the extension API.
const STEPS = [15, 30, 60, 0];
let step = -1, timer = null, endsAt = 0;

function label() { return endsAt ? 'Sleep timer: ' + Math.max(1, Math.ceil((endsAt - Date.now()) / 60000)) + ' min left (tap to change)' : 'Sleep timer (tap to start)'; }

function arm(minutes) {
  if (timer) clearTimeout(timer);
  timer = null; endsAt = 0;
  if (minutes > 0) {
    endsAt = Date.now() + minutes * 60000;
    timer = setTimeout(async () => { endsAt = 0; await Modulo.Player.pause(); Modulo.UI.showToast('Sleep timer: paused'); refresh(); }, minutes * 60000);
  }
  refresh();
}

function refresh() {
  Modulo.UI.addTopBarButton({ id: 'sleep', label: label(), icon: 'moon' }, () => {
    step = (step + 1) % STEPS.length;
    arm(STEPS[step]);
    Modulo.UI.showToast(STEPS[step] ? 'Pausing in ' + STEPS[step] + ' minutes' : 'Sleep timer off');
  });
}

refresh();
setInterval(() => { if (endsAt) refresh(); }, 60000);
