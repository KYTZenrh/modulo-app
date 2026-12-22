'use strict';
/* Typed native bridge client. Method names/params are documented in bridge.d.ts and docs/BRIDGE.md.
 * Transport: WebMessageListener object "ModuloNative" (injected only into the top-level page of
 * https://appassets.androidplatform.net; sandboxed add-on frames never receive it). */
const Native = (() => {
  let nextId = 1;
  const pending = new Map();
  const listeners = new Map();
  const port = window.ModuloNative;

  if (port) {
    port.onmessage = ev => {
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }
      if (msg.event) {
        (listeners.get(msg.event) || []).forEach(fn => { try { fn(msg.data); } catch (e) { console.error(e); } });
        (listeners.get('*') || []).forEach(fn => { try { fn(msg.event, msg.data); } catch (e) { console.error(e); } });
        return;
      }
      const p = pending.get(msg.id);
      if (!p) return;
      pending.delete(msg.id);
      if (msg.ok) p.resolve(msg.result);
      else { const e = new Error(msg.error && msg.error.message || 'Native error'); e.type = msg.error && msg.error.type; p.reject(e); }
    };
  }

  /** @returns {Promise<any>} */
  function call(method, params = {}) {
    if (!port) return Promise.reject(new Error('Native bridge unavailable'));
    const id = nextId++;
    return new Promise((resolve, reject) => {
      pending.set(id, { resolve, reject });
      port.postMessage(JSON.stringify({ id, method, params }));
    });
  }

  function on(event, fn) {
    if (!listeners.has(event)) listeners.set(event, []);
    listeners.get(event).push(fn);
    return () => listeners.set(event, listeners.get(event).filter(f => f !== fn));
  }

  return { call, on, available: !!port };
})();
