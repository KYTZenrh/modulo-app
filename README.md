# Modulo

A themeable, extensible music client for Android, in the spirit of Spicetify for Spotify desktop:
the look and behavior change through installable **themes**, **CSS snippets**, **JavaScript
extensions** and **custom apps** (extra pages), with an in-app **marketplace**. Music streams from
YouTube Music / YouTube. Free, no root, no account. GPL-3.0. Personal project, not for the Play Store.

- Native core (Kotlin, Media3/ExoPlayer): playback, strategy chain, diagnostics, data, permissions.
- UI: local HTML/CSS/JS in a WebView, talking to native over a typed bridge.
- YouTube is one replaceable `MusicSource` (module `source-youtube`).
- Built-in live lyrics in Now Playing (a card under the controls, expandable to full screen), in this order:
  word-by-word from LRCLIB when it has word timing for this exact recording (duration within 2 s);
  line-timed from LRCLIB, or from YouTube Music when it returns timed lines, with word fill marked
  "Estimated timing"; plain lyrics from YouTube Music or LRCLIB, spread over the song and marked
  "Approximate timing" (tap the line being sung to sync, or shift by 0.5 s). Songs neither source has
  show "No lyrics found". Code: `app/src/main/assets/web/lyrics/`.
- Autoplay mix: a song from Liked or Recently played starts its YouTube Music radio (same style) with a
  matching liked song in every fourth place; nothing from the last 50 plays returns (`playback/Mix.kt`).
  With the Trash bin add-on on, trashed songs and artists never enter the queue (`playback/Trash.kt`).
- Automatic backup to `Documents/Modulo`, which survives an uninstall; offered for restore on first start.
- Updates: the app checks this project's GitHub releases when it opens (can be switched off) and hands the
  new version to Android's installer. `tools/release.sh` publishes one.
- Wrapped: an on-device yearly story with music that opens by itself on 1 December and closes when the month ends.

Measured results: [docs/PHASE1.md](docs/PHASE1.md).

---

## Contents
1. [Build & run](#build--run)
2. [Architecture](#architecture)
3. [Add-on types](#add-on-types)
4. [Manifest schema (`modulo.json`)](#manifest-schema-modulojson)
5. [Extension API](#extension-api)
6. [Custom apps](#custom-apps)
7. [Theme format](#theme-format)
8. [Publishing an add-on](#publishing-an-add-on)
9. [Security model (summary)](#security-model-summary)
10. [Testing](#testing)
11. [Spicetify compatibility](#spicetify-compatibility)
12. [Licenses](#licenses)

---

## Build & run

Requirements: JDK 17, Android SDK with platform 37 (compile SDK), `local.properties` with `sdk.dir`.

```bash
./gradlew test                    # JVM unit tests (strategy chain, resolver, manifests, ...)
./gradlew :app:assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`minSdk 26`, `targetSdk 35`, `compileSdk 37` (required by InnerTubeX 0.11.6 / OkHttp 5.5).

## Architecture

```
app/                      Android app
  playback/               PlaybackService (Media3 session), PlayerHub, ModuloDataSource, StreamResolver
  potoken/                BotGuard WebView in its own process (":potoken") + client
  diag/ harness/          diagnostics log, test harness
  addons/                 AddonManager (install/verify/permissions/storage/net), Manifest
  ui/                     MainActivity (WebView host, CSP, watchdog), Bridge (typed JS<->native)
  assets/web/             host UI (index.html, app.js, views, theme engine, add-on host)
  assets/runtime/         extension runtime page + Modulo API prelude
  assets/catalog/         bundled marketplace catalog + sample add-ons
source-api/               MusicSource / CatalogSource interfaces, StrategyChain, failure classes
source-youtube/           YouTube strategies (InnerTubeX, NewPipeExtractor, own minimal client), catalog
tools/                    build_catalog.py, acceptance.py, soak.sh
```

**Playback strategy chain** (YouTube source, in order): `itx-direct` (InnerTubeX, no PO token) →
`itx-direct-pot` (InnerTubeX + on-device PO token, web clients) → `newpipe` (NewPipeExtractor) →
`minimal-visionos` (own client) → `itx-sabr-pot` (experimental, off by default). On 403 / unplayable /
timeout the next strategy is tried; strategies that keep failing are demoted for 10 minutes; a 403
mid-track is repaired inside the data source at the same byte position. See [docs/PO-TOKEN.md](docs/PO-TOKEN.md).

## Add-on types

| type | what it is | runs where |
|---|---|---|
| `theme` | CSS + named color schemes | host page `<style>` (CSS only) |
| `snippet` | one CSS file, toggled individually | host page `<style>` (CSS only) |
| `extension` | JavaScript with access to the Modulo API | a Web Worker inside a sandboxed iframe |
| `app` | a page (HTML/JS/CSS) opened from *Settings › Installed add-ons* | a sandboxed iframe |

## Manifest schema (`modulo.json`)

Every add-on is a folder with a `modulo.json` and the files it lists.

```json
{
  "id": "lyrics",                       // required, 3-64 chars: a-z 0-9 . _ -  (unique)
  "name": "Lyrics",                     // required, 1-80 chars
  "version": "1.0.0",                   // required, semver (1.2.3 or 1.2.3-beta.1)
  "type": "app",                        // required: theme | snippet | extension | app
  "description": "…",                   // optional, ≤500 chars
  "author": "…",                        // optional
  "main": "index.html",                 // required: .css (theme/snippet), .js (extension), .html (app)
  "files": ["modulo.json", "index.html", "app.js", "style.css"],  // every file in the package
  "permissions": ["player:read", "network"],                       // see below
  "network": ["lrclib.net"],            // required iff "network" permission; host or parent domain
  "app": { "title": "Lyrics", "icon": "mic-vocal" },                // required for type "app"; icon: see Extension API
  "schemes": { "Dark": { "--bg": "#000" } }                         // themes only (see Theme format)
}
```

Rules (enforced by `Manifest.kt`; an invalid manifest is never installed or loaded):
file paths are relative, no `..`, extensions `.js .css .html .json .svg .png .webp .txt .md`;
≤50 files, ≤2 MB each, ≤10 MB total; themes and snippets cannot request permissions.

**Permissions** (shown to you and approved on install; re-checked natively on every call):

| permission | allows |
|---|---|
| `player:read` | `Modulo.Player.getState()`, `getSpeed()` and player events (incl. `trackend`) |
| `player:control` | play / pause / toggle / next / previous / seek / setSpeed |
| `queue` | read the queue, add, remove and move tracks, clear it |
| `library:read` | read liked songs, playlists and play history (with play counts) |
| `library:write` | like / unlike tracks |
| `storage` | private key-value storage (1 MB) |
| `ui` | top-bar buttons, track-menu items, toasts |
| `network` | `Modulo.Net.fetch` to the domains in `"network"` (https only) |

## Extension API

Available as the global `Modulo` in extensions (Web Worker: no DOM) and in custom apps (page).
All methods return Promises. Calls without the needed permission reject with `PermissionDenied`.

```js
// Player  (player:read / player:control)
const s = await Modulo.Player.getState();
// s = { current: {id,title,artist,artistId,durationMs,thumbnail}, isPlaying, positionMs, durationMs,
//       queue: [...], index, repeat: 'off'|'one'|'all', shuffle, speed, liked, strategy, sleep }
await Modulo.Player.play(); await Modulo.Player.pause(); await Modulo.Player.toggle();
await Modulo.Player.next(); await Modulo.Player.previous(); await Modulo.Player.seek(60000);
await Modulo.Player.setSpeed(1.25);   // player:control; clamped natively to 0.5-2.0, resolves to the applied speed
await Modulo.Player.getSpeed();       // player:read
Modulo.Player.addEventListener('songchange', track => {});            // track or null; fires again when the
                                                                      // same track's title/artist become known
Modulo.Player.addEventListener('playpause', ({ isPlaying }) => {});
Modulo.Player.addEventListener('progress', ({ positionMs, durationMs }) => {});   // ~1/s while playing
Modulo.Player.addEventListener('queuechange', ({ queue }) => {});
Modulo.Player.addEventListener('trackend', ({ track, playedMs, durationMs, completed, skipped, reason }) => {});
// Fired when a track stops being current (next track, queue cleared, repeat-one wrap, end of queue).
// playedMs = listening time actually observed (seeks excluded; host sees ~1 update/s, so +-1 s);
// completed = played >= 90 % of durationMs, or it ran to (within 3 s of) the end; skipped = !completed and
// another track took over; reason: 'completed' | 'skipped' | 'stopped'.

// Queue  (queue)
await Modulo.Queue.get();
await Modulo.Queue.add([track], { next: true });
await Modulo.Queue.remove(3);          // index into Queue.get() / state.queue
await Modulo.Queue.move(5, 1);
await Modulo.Queue.clear();            // whole queue, including the current track (playback stops)

// Library  (library:read / library:write)
await Modulo.Library.getLikes(); await Modulo.Library.getPlaylists();
await Modulo.Library.getHistory();   // newest first, one entry per track (last 200 different tracks):
                                     // [{ ...track, playedAt, playCount }]  playCount = starts of that track
await Modulo.Library.setLiked(track, true);

// Catalog search (no permission)
await Modulo.Catalog.search('daft punk', 'SONGS');   // SONGS|VIDEOS|ALBUMS|PLAYLISTS|ARTISTS

// UI hooks  (ui)
await Modulo.UI.addTopBarButton({ id: 'x', label: 'Tooltip', icon: 'star' }, () => { /* tapped */ });
// icon: a built-in icon name (lowercase, e.g. 'trash-2', 'repeat', 'list', 'timer') or short text (first 2 characters shown)
await Modulo.UI.removeTopBarButton('x');
await Modulo.UI.addMenuItem({ id: 'y', label: 'Do something' }, track => { /* from a track's More menu */ });
await Modulo.UI.removeMenuItem('y');
await Modulo.UI.showToast('Hello', { duration: 3000 });

// Storage  (storage) – private to this add-on, JSON values, 1 MB total
await Modulo.Storage.set('key', { any: 'json' }); await Modulo.Storage.get('key'); await Modulo.Storage.remove('key');

// Network  (network + domain listed in the manifest)
const r = await Modulo.Net.fetch('https://lrclib.net/api/search?q=…', { method: 'GET', headers: {} });
// r = { status, ok, headers, body, url, text(), json() }   – https only, ≤2 MB, no cookies, redirects re-checked

Modulo.Platform   // { context: 'worker' | 'window', addonId }
```

A *track* object is `{ kind:'TRACK', id, title, subtitle?, artist?, artistId?, durationMs?, thumbnail? }`
(`id` = YouTube video id).

**Icon names** accepted by `addTopBarButton({ icon })` and an app's `app.icon` (Lucide icons, drawn in
the current text color; any other value shows its first 2 characters as text): `house`, `search`, `library`, `heart`, `layout-grid`, `settings`, `play`, `pause`, `skip-back`, `skip-forward`, `shuffle`, `repeat`, `repeat-1`, `moon`, `list-music`, `ellipsis`, `ellipsis-vertical`, `chevron-left`, `chevron-down`, `chevron-right`, `x`, `arrow-up`, `arrow-down`, `plus`, `list-plus`, `list-end`, `user`, `check`, `triangle-alert`, `music`, `disc-3`, `trash-2`, `rotate-ccw`, `refresh-cw`, `puzzle`, `store`, `palette`, `eye-off`, `activity`, `flask-conical`, `info`, `history`, `download`, `upload`, `list`, `mic-vocal`, `headphones`, `timer`, `star`, `bell`, `sun`, `clock`, `circle-check`, `circle-x`, `pencil`, `radio`, `sliders-horizontal`, `power`, `list-start`, `heart-off`.

Direct network APIs (`fetch`, `XMLHttpRequest`, `WebSocket`, `importScripts` of remote URLs) are blocked
by Content-Security-Policy in every add-on context; use `Modulo.Net.fetch`.

Example extension (`now-playing-toast`):

```js
Modulo.Player.addEventListener('songchange', t => t && Modulo.UI.showToast('Now playing: ' + t.title));
Modulo.UI.addTopBarButton({ id: 'np', label: 'What is playing?', icon: 'music' }, async () => {
  const s = await Modulo.Player.getState();
  Modulo.UI.showToast(s.current ? s.current.title : 'Nothing is playing');
});
```

## Custom apps

An `app` add-on's `main` HTML page is loaded from `https://appassets.androidplatform.net/app/<id>/`
in `<iframe sandbox="allow-scripts">`; it may reference its own files relatively
(`<script src="app.js">`, `<link href="style.css">`). The Modulo API is injected automatically before
your scripts. Inline scripts are allowed inside the app; images may come from YouTube image hosts or
`data:` URLs. Open it from *Settings › Installed add-ons*; `app.title` is the page title.

## Theme format

A theme is `theme.css` plus optional `schemes` in the manifest. Schemes set CSS variables; the user picks
one under *Settings › Appearance*. Built-in variables (all may be overridden):

| variable | used for |
|---|---|
| `--bg`, `--bg-elev`, `--bg-elev-2` | page, cards/sheets, inputs/chips/mini-player |
| `--fg`, `--fg-muted` | text, secondary text |
| `--accent`, `--accent-fg` | highlights, primary buttons; text on accent |
| `--border`, `--danger`, `--ok` | borders, errors, success |
| `--radius`, `--font`, `--nav-h`, `--mini-h` | corner radius, font stack, bar heights |
| `--art`, `--art-on` | current track's artwork color and text on it (`#rrggbb`; only defined while known) |
| `--art-tint`, `--art-accent` | artwork-derived background tint (now playing, mini player) and progress/active color; fall back to neutral / `--accent` |

Stable selectors for theme CSS: `.topbar`, `#title`, `#view`, `.nav`, `.nav button(.active)`, `#mini`,
`#np` (now playing), `#np .np-bg` (artwork tint layer), `#np .art`, `.controls .play`, `.item`, `.item .t1/.t2`,
`.thumb`, `.card`, `.card .cover`, `.header .cover` (album/artist art), `.shelf`, `.icon` (every SVG icon),
`.chip(.active)`, `.btn(.primary)`, `.card-box`, `.setting`, `.sheet`, `.dialog`, `.toast`,
`iframe.custom-app`. `:root[data-mode="light"|"dark"]` reflects the current mode; `body.hide-<part>`
classes reflect hidden UI parts.

Scheme values are plain CSS values (no `url()`, `;`, `{}`). Theme CSS cannot load remote resources:
images only from YouTube image hosts, `data:` or `blob:`; fonts only `data:`; `@import` of remote CSS is
blocked. Snippets follow the same rules.

## Publishing an add-on

1. Create a folder `app/src/main/assets/catalog/addons/<id>/` (or any repo with the same layout)
   containing `modulo.json` and your files.
2. Build the catalog with checksums:
   ```bash
   python tools/build_catalog.py --base-url https://raw.githubusercontent.com/<you>/<repo>/main/app/src/main/assets/catalog/ --out catalog/index.json
   ```
3. Push the repo to GitHub (public). The catalog URL is the raw URL of the generated `index.json`.
4. In Modulo: *Settings › Marketplace › Source* → paste the catalog URL.

Catalog format (`schemaVersion` 1): `{ "schemaVersion": 1, "name": "...", "addons": [ { id, name, version,
type, description, author, permissions, network, baseUrl, files: [ { path, sha256, size } ] } ] }`.
The app downloads `baseUrl + path` over https, refuses any file whose SHA-256 differs, and refuses a
package whose manifest asks for permissions other than the ones you approved. Updates: bump `version`,
rebuild the catalog; the marketplace shows "Update". If an update asks for new permissions you are
asked again.

## Security model (summary)

Full threat model: [docs/SECURITY.md](docs/SECURITY.md). In short: add-ons are untrusted; extensions run
in a Worker inside an opaque-origin sandboxed iframe with no network (CSP), no DOM of the host, no shared
storage; every privileged action goes through the host to native code, which checks the add-on's
approved permissions; network access is limited to declared https domains; broken or hanging add-ons
are disabled and reported. **Not** protected: an extension with `player:read` can see what you listen to
and, with `network`, send it to its approved domains; a theme can make the UI misleading.

## Testing

```bash
./gradlew test                                 # unit tests (fake strategies: 403, expiry, timeout, ...)
python tools/acceptance.py -s <adb-serial>     # C1-C5 + P2 on a device (debug build)
bash tools/soak.sh <serial> <label> <videoId>  # full-length play per strategy
```
In the app: *Settings › Test harness* (paste your fail list; modes: first audio / seek / full length) and
*Settings › Diagnostics* (per-attempt log, method health, export). The same harness is reachable over
adb: `adb shell am broadcast -n dev.modulo.app/.debug.DebugReceiver -a dev.modulo.debug.HARNESS --es ids "id1,id2" --es mode start --es label wifi`.

## Spicetify compatibility

Existing Spicetify extensions target Spotify's internal React tree and `Spicetify.*` globals
(`Spicetify.Player`, `Spicetify.Platform`, `Spicetify.CosmosAsync`, `Spicetify.React`, DOM class names of
Spotify's client). A small shim could map only the thin, data-level part:

| Spicetify | Modulo equivalent | shim effort |
|---|---|---|
| `Spicetify.Player.data/getProgress/play/pause/next/back/seek`, `addEventListener('songchange'/'onplaypause'/'onprogress')` | `Modulo.Player` | easy, ~1:1 |
| `Spicetify.showNotification` | `Modulo.UI.showToast` | easy |
| `Spicetify.Topbar.Button`, `Spicetify.ContextMenu.Item` (tracks only) | `Modulo.UI.addTopBarButton/addMenuItem` | medium (different constructor shapes) |
| `Spicetify.LocalStorage` | `Modulo.Storage` (async!) | medium: sync→async breaks many extensions |
| `Spicetify.CosmosAsync`, `Spicetify.Platform.*`, GraphQL | Spotify-only backends | **impossible** |
| `Spicetify.React/ReactDOM` + Spotify DOM selectors | no Spotify DOM; extensions run in a Worker | **impossible** without giving up the sandbox |
| Spicetify themes (`color.ini` + `user.css`) | `schemes` + `theme.css` | color.ini converts mechanically; user.css targets Spotify class names → must be rewritten |

Estimate (measured in [docs/research/spicetify-extensions.md](docs/research/spicetify-extensions.md) §6):
**0 of the 10 Spicetify built-in extensions** would run on a data-level shim, and under 5 % of the
inventory would run unchanged (maybe 5-10 % with a heavy shim faking Spotify URIs, sync storage and
metadata) — so Modulo has no shim. Anything that
renders UI with React or reads Spotify's internal APIs would not, and enabling DOM access would defeat
the security model. Converting `color.ini` color schemes is practical; `user.css` is not.

Instead, the most useful Spicetify ideas are **re-created as Modulo add-ons** (bundled catalog, no
Spicetify code): Trash bin (`trashbin`), A-B loop (`loopy-loop`), Playback speed (`playback-speed`),
Queue tools (`queue-tools`), Playlists containing this (`playlist-check`) and the Cover ambience snippet (`cover-ambience`). Mapping and the API additions
they needed: [docs/research/spicetify-extensions.md](docs/research/spicetify-extensions.md) §9.

## Licenses

Modulo is GPL-3.0 (see `LICENSE`). It uses InnerTubeX, QuackJS and NewPipeExtractor (GPL-3.0),
Media3, OkHttp, Ktor, kotlinx, AndroidX (Apache-2.0), Rhino (MPL-2.0, via NewPipeExtractor). The
PO-token page and BotGuard glue are adapted from NewPipe / Metrolist (GPL-3.0). Lyrics come from LRCLIB
(lrclib.net; its documentation states no license for the lyrics data) and from YouTube Music's own
lyrics (licensed by YouTube from LyricFind/Musixmatch; fetched anonymously, as the YouTube app does).
The lyrics view parses LRCLIB's Lyricsfile YAML with js-yaml 4.1.0 (MIT, license in
`app/src/main/assets/web/lyrics/vendor/js-yaml.LICENSE.txt`). UI icons are a subset of
[Lucide](https://lucide.dev) 1.60.0 (ISC; icons derived from Feather are MIT), license text in the header of
`app/src/main/assets/web/icons.js`. Word-synced lyrics can also come from BetterLyrics
(lyrics-api.boidu.dev; no terms published; its TTML carries Apple-Music-style metadata, so the data's
licensing is unclear; switch it off in Settings > Lyrics sources). The lyrics renderer's look (word
glow, interlude dots, background vocals, rotating blurred cover) follows Beautiful Lyrics / Spicy Lyrics
but is written from scratch (Beautiful Lyrics has no license; no code from either was copied). The
`sp-theme-*` and `sp-snip-*` catalog add-ons are converted from spicetify-themes and the Spicetify
Marketplace snippets (MIT; notices in each add-on). Ideas for the lyrics sources and artwork handling came
from reading SimpMusic (GPL-3.0); no SimpMusic code is included.
