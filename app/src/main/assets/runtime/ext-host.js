/*
 * Extension runtime: one instance per extension, inside a sandboxed iframe (opaque origin).
 * Runs the extension's code in a dedicated Web Worker (own thread: an infinite loop cannot freeze
 * the UI) and relays messages between that worker and the host page. Watchdog: if the worker stops
 * answering pings for 6 s it is terminated and reported as hung.
 */
'use strict';
window.__MODULO_RUNTIME__ = true;
(function () {
  var worker = null, lastPong = 0, loaded = false, addonId = null, watchdog = null;
  function toHost(m) { m.__modulo = 1; window.parent.postMessage(m, '*'); }

  function start(msg) {
    addonId = msg.addonId;
    var src = '"use strict";\n(' + __moduloInstall.toString() + ')("worker", ' + JSON.stringify({ addonId: msg.addonId }) + ');\n' +
      'self.addEventListener("unhandledrejection", function (e) { self.postMessage({ __modulo: 1, type: "log", level: "error", text: "Unhandled rejection: " + (e.reason && e.reason.stack || e.reason) }); });\n' +
      'try {\n' + msg.code + '\n;self.postMessage({ __modulo: 1, type: "loaded" });\n} catch (e) { self.postMessage({ __modulo: 1, type: "loadError", message: String(e && e.stack || e) }); }\n';
    var url = URL.createObjectURL(new Blob([src], { type: 'text/javascript' }));
    try { worker = new Worker(url); } catch (e) { toHost({ type: 'loadError', message: 'Worker could not start: ' + e }); return; }
    worker.onerror = function (e) {
      // Syntax errors and errors thrown at top level outside our try (e.g. parse failures) land here.
      e.preventDefault();
      toHost({ type: loaded ? 'log' : 'loadError', level: 'error', message: (e.message || 'error') + ' (line ' + e.lineno + ')', text: e.message });
      if (!loaded) stop();
    };
    worker.onmessage = function (e) {
      var d = e.data;
      if (!d || d.__modulo !== 1) return;
      if (d.type === 'pong') { lastPong = Date.now(); return; }
      if (d.type === 'loaded') { loaded = true; lastPong = Date.now(); }
      if (d.type === 'loadError') { toHost(d); stop(); return; }
      toHost(d);
    };
    lastPong = Date.now();
    watchdog = setInterval(function () {
      if (!worker) return;
      if (Date.now() - lastPong > 6000) {
        toHost({ type: 'hang', message: 'Extension did not respond for ' + Math.round((Date.now() - lastPong) / 1000) + ' s (infinite loop?)' });
        stop();
        return;
      }
      worker.postMessage({ __modulo: 1, type: 'ping' });
    }, 2000);
  }

  function stop() {
    if (watchdog) clearInterval(watchdog);
    watchdog = null;
    if (worker) worker.terminate();
    worker = null;
  }

  window.addEventListener('message', function (e) {
    if (e.source !== window.parent) return;
    var d = e.data;
    if (!d || d.__modulo !== 1) return;
    if (d.type === 'load') {
      if (worker) return;
      try { start(d); } catch (err) { toHost({ type: 'loadError', message: 'Runtime failed to start: ' + err }); }
      return;
    }
    if (d.type === 'stop') { stop(); return; }
    if (d.type === 'hostPing') { toHost({ type: 'hostPong' }); return; }
    if (worker) worker.postMessage(d);   // results and events for the extension
  });
  // Announce readiness only after every script of this page (including modulo-api.js) has run.
  if (document.readyState === 'complete') toHost({ type: 'runtimeReady' });
  else window.addEventListener('load', function () { toHost({ type: 'runtimeReady' }); });
})();
