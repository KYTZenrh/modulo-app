# Security model and threat model

## Assets to protect
1. Your private app data: library (likes, playlists, history), settings, diagnostics, other add-ons'
   storage, PO tokens / visitor data.
2. Your device and accounts: other apps, files, network identity.
3. App availability: playback must keep working whatever an add-on does.

## Trust boundaries

| Component | Trusted? | Where it runs |
|---|---|---|
| Native core (Kotlin) | yes | app process |
| Host page (`assets/web`) | yes (ours) | WebView, origin `https://appassets.androidplatform.net` |
| Extension code | **no** | Web Worker inside `<iframe sandbox="allow-scripts">` loading `/assets/runtime/ext-host.html` |
| Custom app code | **no** | `<iframe sandbox="allow-scripts">` loading `/app/<id>/…` |
| Theme / snippet CSS | **no** (but CSS cannot run code) | `<style>` in the host page |
| Catalog JSON, add-on downloads | **no** until verified | fetched natively |
| BotGuard JavaScript (from Google) | **no** | WebView in separate process `:potoken`, network blocked |
| YouTube responses, player JS | **no** | parsed by InnerTubeX / NewPipe; player JS interpreted by QuackJS (bounded, no I/O) |

## Controls (what is enforced, and where)

- **Native bridge reachable only by the host page.** `WebViewCompat.addWebMessageListener` is registered
  for the exact origin `https://appassets.androidplatform.net`, and native drops any message whose
  `isMainFrame` is false. Sandboxed iframes have an opaque origin, so the `ModuloNative` object is not
  injected into them; workers never get it.
- **Attribution.** The host maps each add-on message to an add-on id by `event.source` (the iframe's
  window), which add-on code cannot forge. It forwards to native `ext.*` methods with that id.
- **Permissions enforced natively.** Every `ext.*` method checks "add-on enabled" + "holds permission X"
  in Kotlin (`Bridge.perm`, `AddonManager.checkPermission`). UI hooks (`ui`) are checked by the host,
  which only renders; they cannot touch data.
- **No direct network for add-ons.** CSP on the runtime page and on app pages: `connect-src 'none'`, no
  remote scripts. Workers created from blob URLs inherit that CSP. Measured (acceptance C2): `fetch`,
  `XMLHttpRequest`, `WebSocket`, `importScripts(remote)` all fail.
- **Mediated network.** `Modulo.Net.fetch` → native OkHttp: https only, host must equal or be a
  subdomain of a domain approved at install, checked again on each redirect (manual, max 3), no cookie
  jar, `Cookie/Host/User-Agent/Proxy-Authorization` headers stripped, 2 MB response cap.
- **Isolation between add-ons.** Each extension has its own opaque origin (no shared IndexedDB, Cache,
  cookies). Storage is a per-add-on file accessed only via native with the attributed id; 1 MB cap.
- **Install integrity.** Catalog entries carry SHA-256 per file; mismatches abort the install. The
  downloaded manifest must request exactly the permissions you approved; strict manifest validation
  (ids, paths without `..`, file types, sizes). Only https sources (plus localhost in debug builds).
- **The WebView can only load our content.** All requests to `appassets.androidplatform.net` are served
  by our loader (`/assets/web`, `/assets/runtime`, `/app/<enabled app>/`); everything else there is 404.
  Navigation away is blocked; file and content access are disabled.
- **Image hosts in the CSP.** `i.ytimg.com` / `*.ytimg.com` serve video thumbnails (catalog results, and
  the fallback `https://i.ytimg.com/vi/<videoId>/mqdefault.jpg` / `maxresdefault.jpg` that native fills
  in for tracks queued by id only); `yt3.ggpht.com` / `*.ggpht.com` and `*.googleusercontent.com` serve artist avatars and album
  art. These are the only remote hosts the WebView may load anything from, and only images.
- **App updates.** `update.check` / `update.install` (host page only) ask GitHub's API for the latest release of
  the project and download its APK over https, checked against the SHA-256 GitHub reports. Android's installer
  asks the user and refuses an APK signed with another key. Automatic checks can be switched off.
- **Native fetches on behalf of the host page.** Two bridge methods, reachable only by the host page
  (never by add-ons, which have no bridge), fetch over the network for it:
  `art.colors` downloads cover art for colour extraction only from https URLs on the same image hosts
  as the CSP above (re-checked on each redirect, max 3; no cookies; 6 MB cap) and returns only colours;
  `lyrics.lrclib` does a GET to the fixed host `lrclib.net`, restricted to the paths `/api/get`,
  `/api/search` (with a query) and `/api/get/<id>` (no redirects followed, no cookies, 15 s timeout,
  2 MB cap); `lyrics.youtube` makes two InnerTube POSTs (`next`, `browse`) to the fixed host
  `music.youtube.com` for a validated 11-character video id (no account, no cookies, no redirects,
  15 s timeout, 2 MB cap); `lyrics.betterlyrics` does a GET to the fixed host `lyrics-api.boidu.dev`
  (`/getLyrics` with title, artist and a 1-7200 s duration as query parameters; no cookies, no
  redirects, 15 s timeout, 2 MB cap) and can be switched off in Settings (`lyricsBetter`). It receives
  the track's title, artist and duration. BetterLyrics data
  carries Apple-Music-style metadata, so its licensing is unclear. None of them can be pointed at
  another host. Artwork needs no new host: larger sizes are requested from the same image CDNs.
- **Themes can't phone home.** `img-src` is limited to YouTube image CDNs, `data:` and `blob:`;
  `font-src 'self' data:`; no remote `@import`. This blocks CSS-based exfiltration (attribute selectors
  + background URLs) to arbitrary servers.
- **Availability.**
  - Extensions run in Workers, so an infinite loop doesn't block the UI. The runtime pings each
    worker every 2 s; after 6 s of silence the worker is terminated and the add-on is disabled and
    reported.
  - A thrown exception at load → disabled and reported.
  - Custom apps share the renderer's main thread. The host sends a heartbeat every second; after 8 s
    of silence native disables the active app, **terminates the WebView renderer process** and rebuilds
    the UI.
  - A renderer crash triggers the same recovery.
  - Playback runs in the native service and is unaffected by all of the above. Measured: acceptance C5.
- **PO-token WebView.** Separate process (`:potoken`), own WebView data directory, `blockNetworkLoads`,
  no file/content access, no navigation. It receives only (videoId, visitorData) and returns tokens.
  The main process kills it on timeout.
- **Debug hooks.** The adb receiver exists in debug builds only (`BuildConfig.DEBUG`) and requires the
  `DUMP` permission, which only shell/system hold.
- **Secrets in logs.** Diagnostics reduce URLs to their host and redact visitorData/PO-token/cookie
  values.

### Wrapped listening log
- Written only after the user agrees in the first-start pop-up (setting `wrappedConsent`); off again any time in Settings → Wrapped, where "Delete Wrapped data" removes the files.
- Stored in app-private storage (`files/modulo/wrapped/plays-<year>.jsonl`: track id, title, artist, art URLs, time, ms listened). No network access. Included in the automatic backup and in exports that include the library.
- `wrapped.*` bridge methods are host-page only; add-ons have no `ext.wrapped.*` equivalent.

### Automatic backup
- `Backup.kt` writes the library, Wrapped log, settings and add-ons to `Documents/Modulo/modulo-backup-*.json.gz` (Android 10+, at most every 10 minutes and when leaving the app). On by default; Settings → Backup turns it off.
- Shared storage: the file outlives an uninstall on purpose, and apps you gave "all files" access can read it. It never leaves the phone by itself. After a reinstall Android hides the old file from the app, so it is restored through the system file picker, and older files stay until you delete them.
- "Delete Wrapped data" also rewrites the current backup file without it; files from an earlier installation are not touched.

## What the sandbox does NOT protect against
- **Data you granted.** An extension with `player:read` + `network` can send your listening activity
  to its approved domains. Approve `network` only for add-ons you trust with that data.
- **Misleading UI.** Themes and snippets can restyle or hide anything in the host page, e.g. make a
  button look like another. They cannot run code or read data.
- **Resource abuse within limits.** An extension can use CPU inside its worker until the watchdog
  fires, or make many approved requests. There is no per-add-on rate limit yet.
- **A malicious catalog you add.** Checksums prove integrity relative to the catalog, not that the
  author is benign. Only the bundled catalog is trusted by default.
- **WebView/Chromium vulnerabilities.** A renderer exploit could escape the sandbox iframe. Mitigation:
  keep Android System WebView updated; the renderer is still the OS-sandboxed process.
- **Android < 10 (API 26-28).** Renderer termination for hung custom apps needs API 29. On older
  devices the UI is rebuilt, but a looping app may keep that renderer busy until the app is restarted.
  The test device (Android 14) is not affected.
- **YouTube-side risks.** The yt-dlp guide warns that requests without valid tokens may lead to
  account/IP blocks. Modulo uses no account; IP-level blocking cannot be prevented by the app.
