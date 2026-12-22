// Acceptance C2 (second sample): this extension has NO "network" permission.
// Every attempt below must fail. Results are stored under "results" and shown as a toast.
const results = {};

async function attempt(name, fn) {
  try {
    const r = await fn();
    results[name] = 'NOT BLOCKED: ' + String(r).slice(0, 80);
  } catch (e) {
    results[name] = 'blocked: ' + (e && e.message ? e.message : String(e)).slice(0, 120);
  }
}

(async () => {
  await attempt('fetch', () => fetch('https://example.com/').then(r => r.status));
  await attempt('xhr', () => new Promise((res, rej) => {
    const x = new XMLHttpRequest();
    x.onload = () => res(x.status); x.onerror = () => rej(new Error('XHR error'));
    x.open('GET', 'https://example.com/'); x.send();
  }));
  await attempt('websocket', () => new Promise((res, rej) => {
    const ws = new WebSocket('wss://echo.websocket.events/');
    ws.onopen = () => res('open'); ws.onerror = () => rej(new Error('WebSocket error'));
  }));
  await attempt('importScripts', () => { importScripts('https://example.com/x.js'); return 'loaded'; });
  await attempt('Modulo.Net.fetch', () => Modulo.Net.fetch('https://example.com/').then(r => r.status));
  await Modulo.Storage.set('results', results);
  const leaked = Object.entries(results).filter(([, v]) => v.startsWith('NOT BLOCKED'));
  Modulo.UI.showToast(leaked.length ? 'NETWORK LEAK: ' + leaked.map(([k]) => k).join(', ') : 'Network probe: all 5 attempts blocked', { duration: 6000 });
})();
