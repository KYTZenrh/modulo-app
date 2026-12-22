# JS ↔ native bridge

- **Transport:** AndroidX `WebViewCompat.addWebMessageListener`. It injects a `ModuloNative` object only
  into top-level frames of `https://appassets.androidplatform.net`. Native also ignores messages that
  are not from the main frame.
- **Request:** `{"id": 7, "method": "player.seek", "params": {"ms": 60000}}`
- **Response:** `{"id": 7, "ok": true, "result": null}` or
  `{"id": 7, "ok": false, "error": {"type": "BadRequest", "message": "param 'ms' (number) required"}}`
- **Event (native → page):** `{"event": "player.state", "data": {...}}`
- **Error types:** `BadRequest` (invalid params or unknown method), `PermissionDenied` (an add-on lacks
  a permission), `NotReady` (player not connected yet), other exception names.

The complete typed list of methods and events is in
[`app/src/main/assets/web/bridge.d.ts`](../app/src/main/assets/web/bridge.d.ts). The native side is
[`Bridge.kt`](../app/src/main/kotlin/dev/modulo/app/ui/Bridge.kt): one `when` table, every parameter
read through validating accessors.

**Artwork and lyrics helpers.** Catalog items carry `thumbnail` (list size) and `artwork` (large,
used for the notification too). `art.colors {url, candidates?}` downloads the first of those image
URLs that works (only https on the CSP image hosts), and returns Palette colours as `#rrggbb`
(`dominant`, `vibrant`, `darkVibrant`, `muted`, `darkMuted`, `lightVibrant`, `onDominant`), cached
per URL. `lyrics.lrclib {path}` is the built-in lyrics view's network path, since the host page has
`connect-src 'none'`: a GET to `https://lrclib.net` + an allowed `/api/get` / `/api/search` path,
resolving `{status, body, retryAfter}` for any HTTP status. `lyrics.youtube {videoId}` is the
second source: YouTube Music's own lyrics for an 11-character video id, resolving
`{kind: 'timed'|'plain'|'none', lines?: [{text, start, end}], text?, source?}`. `lyrics.betterlyrics {title, artist?, durationSec}` (word-timed TTML, cached songs only, exact
duration) resolves `{status, body, retryAfter}` like `lyrics.lrclib`, and rejects when switched off in Settings.
`lyrics.offset.get {id}` / `lyrics.offset.set {id, ms}` read and save the per-track manual offset
(ms, clamped to ±30 s, 0 removes it).

Add-ons never see this bridge. They use the `Modulo` API (README "Extension API"), which the host page
translates into `ext.*` methods, adding the add-on id it determined from `event.source`.
