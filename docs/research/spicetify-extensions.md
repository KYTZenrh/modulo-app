# Spicetify extensions in Modulo: what can be supported?

Research date: 2026-11-13. Scope: research only, no code changed.
Question: "add support for all of the extensions that Spicetify has (check if even possible)".

**Short answer: no, not all of them, and you can't run them unchanged.** Spicetify extensions are scripts
injected into Spotify's desktop client. They use Spotify's React tree, its DOM class names, its internal
services (`Spicetify.Platform`, `CosmosAsync`, `GraphQL`) and Spotify URIs. Modulo extensions run in a
sandboxed Worker with no DOM and no Spotify backend, and v1 has no Spotify integration. What *is* possible is
to **re-create the user-facing idea** of most player, queue, lyrics and stats extensions as Modulo add-ons.
About half need small API additions, and most of those are already implemented in native code and just
not exposed yet (see section 4).

---

## 1. What Modulo offers today (verified in code)

Sources: `README.md` (Extension API, Manifest, Security, Spicetify compatibility),
`app/src/main/assets/runtime/modulo-api.js`, `app/src/main/kotlin/dev/modulo/app/ui/Bridge.kt` (`ext.*`).

| Area | Exposed to add-ons | Permission |
|---|---|---|
| Player | `getState()` (current track, isPlaying, position, duration, queue, index, repeat, shuffle, liked, sleep); `play/pause/toggle/next/previous/seek`; events `songchange`, `playpause`, `progress` (~1/s), `queuechange` | `player:read` / `player:control` |
| Queue | `get()`, `add(tracks, {next})` | `queue` |
| Library | `getLikes()`, `getPlaylists()` (full playlist objects **including their tracks** and `count`), `setLiked()` | `library:read` / `library:write` |
| Catalog | `search(q, SONGS/VIDEOS/ALBUMS/PLAYLISTS/ARTISTS)` | none |
| UI | top-bar button, track ⋯ menu item, toast | `ui` |
| Storage | private KV, 1 MB, async | `storage` |
| Net | `Modulo.Net.fetch` over https to the domains in the manifest, ≤2 MB, no cookies | `network` |

Hard constraints: extensions have **no DOM** (Worker in an opaque-origin iframe). Apps are sandboxed iframes
with their own DOM, but they only run while open. Each add-on has exactly one type, so an extension and an
app can't share storage. Direct `fetch`/`WebSocket` is blocked by CSP, and http is blocked. Themes and
snippets are CSS only, with no remote resources. A track object has no `explicit`, album, year or genre
field.

**Native code already has these, but they're not exposed to add-ons** (`PlayerHub.kt`, `Library.kt`):
`skipTo(index)`, `removeAt(index)`, `move(from,to)`, `setRepeat`, `setShuffle`, `sleep(...)`,
`createPlaylist`, `renamePlaylist`, `deletePlaylist`, `addToPlaylist`, `removeFromPlaylist`, and `history()`
(the last 200 tracks, de-duplicated, with `playedAt`, but **no play counts**). So many "API additions" below
are just new bridge methods plus permissions.

Modulo already ships these add-ons: `lyrics` (LRCLIB, synced), `sleep-timer`, `now-playing-toast`,
`midnight-theme`, `compact-rows`, `round-art`, `network-probe`. It also has a native marketplace and native
config export.

## 2. Verdict legend

- **NOW**: can be built as a Modulo extension, app or snippet with today's API.
- **API**: possible after a small, named API addition (IDs refer to section 4).
- **N/A**: not applicable or impossible. The reason is given: Spotify-only backend or data, Spotify DOM,
  ad-blocking Spotify, desktop-only, conflicts with "no Spotify in v1", or needs a paid or hosted service.

"Spotify deps" lists what the original relies on. For the built-ins it comes from grepping their source for
`Spicetify.*` and DOM calls. For marketplace items it comes from the repo descriptions and READMEs, **not a
full source read** (see section 7).

---

## 3. Inventory

### 3a. Spicetify built-in extensions (spicetify/cli `Extensions/`, 10 files)

| # | Extension | What it does | Spotify deps | Modulo verdict |
|---|---|---|---|---|
| 1 | autoSkipExplicit ("Christian Spotify") | Skips explicit tracks; toggle in profile menu | `Player.data` explicit metadata, `Menu.Item`, sync `LocalStorage`, `Events.webpackLoaded` | **API**: A5 `track.explicit` (YouTube Music shows an "E" badge, which is not parsed today). Toggle via top-bar button works now |
| 2 | autoSkipVideo | Skips Spotify video/region-locked items | Spotify video/canvas content types | **N/A**: Spotify-specific content. Every Modulo source is a YouTube video, so the idea doesn't map |
| 3 | bookmark | Bookmarks pages, tracks, timestamps | `Platform.History`, `GraphQL`, `Topbar.Button`, Tippy popups, DOM | **NOW** for tracks + timestamps (menu item + storage; replay = `Queue.add(next)`+`next()`+`seek`), cleaner with A3. Page bookmarks need A10 `navigate` |
| 4 | fullAppDisplay | Full-screen art + blurred background + info | DOM overlay, `Player.data` | **NOW** as an app (iframe has DOM; YouTube thumbnails allowed). Better with A10 `openApp`/fullscreen and A11 |
| 5 | keyboardShortcut | Vim-style navigation + playback keys | Spotify DOM (scroll, sidebar), key handlers | Navigation: **N/A** (Spotify DOM). Playback/seek keys: **API** A9 key events (hardware keyboard only on Android) |
| 6 | loopyLoop | A-B loop part of a song | Progress-bar DOM, `Player.seek`, `Playbar.Button` | **API**: A13 native A-B loop (a JS loop on the 1/s `progress` event is only ±1 s) |
| 7 | popupLyrics | Lyrics in a separate pop-up window | Desktop pop-up, Musixmatch/Netease | **NOW** (in effect done: the bundled `lyrics` app). No separate windows on Android |
| 8 | shuffle+ | True Fisher-Yates shuffle of a context/selection | `Platform.PlayerAPI`, `GraphQL`, `CosmosAsync`, `ContextMenu` | **API**: A1 `Queue.set(tracks, start)` (playlist tracks are already readable) |
| 9 | trashbin | Never play a trashed song/artist (auto-skip) | `Player.data/next`, `URI`, sync `LocalStorage`, `Playbar.Widget`, DOM, `PopupModal` | **NOW**: menu item "Trash song/artist" (track has `artistId`) + storage + `songchange`→`next()`. A1 `Queue.remove` avoids the brief play-then-skip |
| 10 | webnowplaying | Sends now-playing to Rainmeter on Windows | localhost WebSocket to a desktop plugin | **N/A**: desktop-only. Android already gets a system media session |

Source: https://github.com/spicetify/cli/tree/main/Extensions ,
https://spicetify.app/docs/advanced-usage/extensions

### 3b. Spicetify built-in custom apps

| App | What it does | Spotify deps | Verdict |
|---|---|---|---|
| lyrics-plus | Synced lyrics (Musixmatch, Netease, LRCLIB) | Spotify track metadata, provider tokens | **NOW** (already exists: `lyrics` app with LRCLIB). Musixmatch/Netease need tokens or unofficial APIs, so stay with LRCLIB |
| new-releases | New releases from followed artists/podcasts | Spotify follow graph, `GraphQL` | **API**: needs "followed artists" (Modulo has no follows) + A16 `Catalog.getArtist(id)` (releases) |
| reddit | Music posts from chosen subreddits, playable | Reddit JSON + Spotify links | **NOW** as an app (`Net.fetch` to reddit.com, map titles via `Catalog.search`). Reddit rate-limits unauthenticated clients, so not verified |
| marketplace | Browse/install add-ons | GitHub topic search | **NOW** (already native: Modulo Marketplace with catalog sources) |

Sources: https://github.com/spicetify/cli/tree/main/CustomApps ,
https://spicetify.app/docs/customization/custom-apps , https://github.com/spicetify/marketplace/wiki
(the Marketplace finds add-ons through the GitHub topic `spicetify-extensions`).

### 3c. Popular Marketplace extensions and apps

Popularity = GitHub stars of repos with topic `spicetify-extensions` / `spicetify-apps`, read via the GitHub
search API on 2026-11-13. There are 529 repos in the extensions topic and 76 in apps. Collection repos hold
several extensions; names come from each repo's marketplace `manifest.json`. **Install counts aren't
public, so stars are only a proxy.**

| Extension (repo, ★) | What it does | Spotify deps | Verdict |
|---|---|---|---|
| Beautiful Lyrics (surfbryce/beautiful-lyrics, 2378) | Animated live lyrics, dynamic background, immersive view | Own backend keyed by Spotify IDs, React/DOM | **Built in** (word-sync from LRCLIB `lyricsfile`, estimated fallback otherwise) on the Now Playing screen, not an add-on. Correction: LRCLIB is **not** line-synced only: its `lyricsfile` field (Lyricsfile 1.0 YAML) carries per-word timings (`hasWordSync`), measured on 9 of 15 popular tracks (docs/research/word-sync-lyrics.md) |
| Spicy Lyrics (Spikerko/spicy-lyrics, 717) | Same category, word-synced | Own API keyed by Spotify IDs, DOM | **Built in** (word-sync from LRCLIB `lyricsfile`, estimated fallback otherwise) on the Now Playing screen, not an add-on |
| Liquid Lyrics (NMWplays, 272) | Word lyrics, romanization, mini-player | DOM, theme-specific | **Built in** (word-sync from LRCLIB `lyricsfile`, estimated fallback otherwise) on the Now Playing screen, not an add-on (romanization see below) |
| Adblock / adblockify (CharlieS1103, rxri) | Blocks Spotify audio/UI ads | Spotify ad services | **N/A**: Spotify-only. Modulo has no Spotify ads |
| Song Stats (rxri/CharlieS1103) | Shows audio features (danceability, BPM…) | Spotify Web API audio-features (closed to new apps since Nov 2024) | **N/A**: Spotify data. No free equivalent for YouTube tracks |
| Feature Shuffle (same) | Playlist by audio features | Same | **N/A** |
| WikiFy (same) | Artist's Wikipedia page | Wikipedia API | **NOW** as an app (`Net.fetch` wikipedia.org) |
| Phrase to Playlist (same) | Builds a playlist whose titles spell a phrase | Spotify search + playlist create | **API**: A6 `Library.createPlaylist/addToPlaylist` (search already exists) |
| Writeify (same) | Notes on songs/artists | DOM, LocalStorage | **NOW** as an app (note for current track). Better with A12 |
| Format colors (same) | Exports Spotify CSS vars to `color.ini` | Spotify theme internals | **N/A** (theme-dev tool for Spotify) |
| Full App Display Modified / Full Screen (huhridge, daksh2k) | Enhanced FAD | DOM | **NOW** as an app (see built-in #4) |
| SkipStats (huhridge) | Skip counts per playlist/album | `Player`, DOM rows | **NOW** for counting (`songchange`+`progress`). Showing counts in rows is **N/A** (no DOM). A4 makes it exact |
| listPlaylistsWithSong / ViewPlaylistsWithSong (huhridge, spotify-util) | "Which of my playlists contain this song?" | `ContextMenu`, Platform library | **NOW**: menu item + `getPlaylists()` (includes tracks) → toast |
| GoToSong (huhridge) | Scrolls to the playing song in its playlist | `Platform.History`, DOM | **API**: A10 `UI.navigate(route, {highlight})` |
| playlistIntersection (huhridge) | Songs shared by two playlists | `ContextMenu`, Platform | **NOW** as an app |
| Display full album date (huhridge) | Full release date | Spotify metadata/DOM | **N/A** (Spotify DOM; YouTube rarely has exact dates) |
| Save Playlists (daksh2k) | Copies any public playlist into yours | Spotify playlist API | **API**: A6 + A16 `Catalog.getPlaylist(id)` |
| Auto Skip (daksh2k) | Skips remixes/acoustic/live etc. | `Player`, settings DOM | **NOW**: title keyword rules + `next()` (settings UI via top-bar button cycle or a companion app; A12 helps) |
| Play Next (daksh2k) | Context menu "play next" | `ContextMenu`, queue API | **NOW** (`Queue.add(t,{next:true})`; probably native already) |
| Volume Percentage (daksh2k, jeroentvb, ohitstom) | Shows/sets exact volume % | Playbar DOM, `Player.setVolume` | **API**: A8 `Player.getVolume/setVolume` + event (and a place to show it: A10 status slot) |
| Sort By Play Count (Tetrax-10) | Sorts playlist by Last.fm scrobbles | Last.fm API + Spotify playlist reorder | **API**: A6 + `movePlaylistItem` (needs a free Last.fm key) |
| Play on YouTube (Tetrax-10) | Opens the song's YouTube video | YouTube search | **N/A** (moot: Modulo already plays YouTube) |
| Image Opener (Tetrax-10) | Opens high-res cover/artist image | DOM, Spotify image CDN | **API**: A10 `openApp(id,payload)` from a menu item (current track only is NOW in an app) |
| Spotify Genres / What's That Genre (Tetrax-10, LucasOe) | Shows genres of the current track/artist | Spotify artist genres + Last.fm | **NOW** as re-creation with MusicBrainz or Last.fm tags via `Net.fetch` (accuracy for YouTube artist names not verified) |
| Spotify Backup (Tetrax-10, ohitstom) | Back up settings/playlists, Gist | Spotify local storage, GitHub | **N/A** as an add-on: native config export already exists |
| Seek Song (Tetrax-10) | Keys 1-9 seek to 10-90 % | Key events | **API**: A9 |
| Play Enhanced Songs (Tetrax-10) | Plays Spotify "Enhance" songs only | Spotify feature | **N/A** |
| Skip or Play Liked Songs (Tetrax-10) | Skips (or only plays) liked songs | `Player`, library | **NOW** (`state.liked` / `getLikes()` + `next()`) |
| Immersive View (ohitstom) | Hides UI chrome | DOM/CSS | **NOW** as a snippet (`body.hide-*`, `.topbar`, `.nav`) |
| NPV Ambience / Cover Ambience (ohitstom, Theblockbuster1) | Colored glow behind the cover | DOM, cover color | **API**: A11 host sets `--np-art` / `--np-color` CSS variables (CSS can't read the art URL today) |
| Pixelated Images (ohitstom) | Pixel-art covers | CSS/canvas | **NOW** as a snippet (approximate: `image-rendering`) |
| Toggle DJ (ohitstom) | Hides Spotify DJ | Spotify feature | **N/A** |
| Gamepad (ohitstom) | Controls with a gamepad | Gamepad API + DOM focus | **API**: A9 (forward controller keycodes). DOM focus navigation **N/A** |
| No Controls (ohitstom) | Removes desktop title bar | Electron/CEF window | **N/A** (desktop) |
| Playbar Clock (ohitstom) | Clock in the playbar | Playbar DOM | **API**: A10 status/badge slot (low value on a phone) |
| Quick Queue (ohitstom) | Add/remove queue from track rows | DOM rows, queue API | Add: **NOW** (menu item). Remove: **API** A1 `Queue.remove` |
| Scannables (ohitstom) | Spotify Codes for tracks | Spotify Codes service | **N/A** (Spotify service; a QR of a YouTube link would be a different feature) |
| Sleep Timer (ohitstom, Theblockbuster1) | Pause after N minutes/songs | `Player` | **NOW** (exists: `sleep-timer` + native sleep incl. end-of-track). "After N songs" needs A4 or counts `songchange` (NOW) |
| Tracks To Edges (ohitstom) | Moves tracks to top/bottom of playlist | Spotify playlist API | **API**: A6 `movePlaylistItem` |
| Queue Time (Theblockbuster1) | Time left in queue | `Player`, playbar DOM | **NOW** on tap (sum `durationMs`), persistent display needs A10 status slot |
| Extended copy (Pithaya) | Copy names/IDs/URLs | Clipboard, `ContextMenu` | **API**: A10 `UI.copyText` (Worker has no clipboard) |
| Romaji / Romaja / furigana / Convert japanese (41pha1, duffey, Pithaya) | Romanize lyrics | Lyrics DOM + kuroshiro/kuromoji | **NOW** inside the `lyrics` app: Korean is algorithmic. Japanese needs a dictionary (kuromoji is ~15-20 MB) above the 10 MB package limit, or a remote API. Not verified |
| "Made for you" shortcut (Pithaya) | Sidebar link | Spotify page | **N/A** |
| Statistics (harbassan/spicetify-apps, 677) | Top artists/tracks/genres, library analysis | Spotify Web API top items, Last.fm | **API**: A7 `Library.getHistory()` + a play-count store, or A4 + A12 |
| Library (harbassan) | Extended library page | Spotify library internals | **N/A** as-is (Modulo's library is native; improve it natively) |
| History in Sidebar (Bergbok) | Shortcut to recently played | Spotify page/DOM | **API**: A7 (or native: history already exists in the host) |
| Playlist Tags (Bergbok) / tagify (alexk218, 171) | Tag & filter playlists/tracks, smart playlists | DOM, Spotify playlists | Tags: **NOW** as an app. Smart playlists: **API** A6 |
| Auto Skip Tracks by Duration (Bergbok) | Skip too-short/long tracks | `Player` | **NOW** |
| playlist-icons (jeroentvb) | Playlist icons in sidebar | Sidebar DOM | **N/A** (Spotify DOM) |
| hide-podcasts (theRealPadster, 257) | Hides podcasts | Spotify DOM | **N/A** |
| cat-jam-synced (BlafKing, 216) | Cat GIF bobbing to the beat | Spotify audio-analysis beats + DOM | **N/A** (beat data). An unsynced decoration would be a snippet |
| oneko (kyrie25, 177) | Cat chases the mouse | Host DOM + mouse | **N/A** (no host DOM, no mouse) |
| sort-play (hoeci, 174) | Sort/filter playlists by plays, date, etc. | Spotify + Last.fm APIs, DOM | **API**: A6 `movePlaylistItem`/reorder (sort keys limited to what YouTube exposes) |
| Spicetify-Canvas (itsmeow, 99) | Spotify Canvas loop videos | Spotify Canvas API | **N/A** |
| SpiceDL (FoxRefire, 86) | Downloads Spotify songs | Spotify + third-party rippers | **N/A** (Spotify + legal/ToS) |
| AI Band Blocker (Reginald-Gillespie, 80) / Basify (54) | Skip AI-generated or flagged artists via a list | List service + `Player` | **NOW** (`Net.fetch` list + `songchange` skip). Matching YouTube channel names to the list is not verified |
| power-bar (jeroentvb, 78) | Spotlight-style search | DOM + Spotify search | **NOW** as an app (`Catalog.search` + `Queue.add(next)`+`next()`). Hot-key needs A9 |
| dj-info (L3-N0X, 73) | BPM/key/popularity per row | Spotify audio features + DOM | **N/A** |
| smooth-scrolling / Speedify | Spotify client perf tweaks | Spotify DOM | **N/A** |
| Spicetify last.fm (Taeko-ar, 38) and scrobblers | Scrobble / show Last.fm data | Last.fm API | **API**: A4 `trackend` + A10 `openUrl` for the Last.fm auth step (Last.fm API is free; MD5 signing works in JS) |
| star-ratings (brimell, 36) | Rate tracks 1-5 | DOM rows, `ContextMenu` | **NOW** (menu items + storage). A list view needs A12 (an app can't read the extension's storage) |
| listen-together / spicetify-jam | Synced group listening | WebSocket relay server | **N/A** for v1 (WebSocket blocked; needs a hosted server) |
| dynamic-lights-homeassistant (muckelba, 46) | Lights follow cover color | Home Assistant over LAN | **API**: A14 user-approved http LAN host (security trade-off) + dominant color (A11) |
| Visualizer (Konsl, 307) | Audio visualizer | Spotify audio analysis | **API (large)**: A15 audio-spectrum stream from native (Android `Visualizer` needs RECORD_AUDIO) |
| listening-stats (Xndr2, 122) | Real-time stats dashboard | Local tracking + Spotify | **API**: A7/A4 + A12 |
| name-that-tune (theRealPadster, 71) | Heardle-style guessing game | Spotify playback | **NOW** as an app (search, queue, `seek`, `pause`) |
| Lyrixed (Nuzair46, 121) | Lyrics for Spotify Free | Spotify lyrics gate | **N/A**: moot, lyrics already free in Modulo |

Sources:
https://api.github.com/search/repositories?q=topic:spicetify-extensions&sort=stars ,
https://api.github.com/search/repositories?q=topic:spicetify-apps&sort=stars ,
and each repo's `manifest.json`: https://github.com/rxri/spicetify-extensions ,
https://github.com/CharlieS1103/spicetify-extensions , https://github.com/huhridge/huh-spicetify-extensions ,
https://github.com/daksh2k/Spicetify-stuff , https://github.com/Tetrax-10/Spicetify-Extensions ,
https://github.com/ohitstom/spicetify-extensions , https://github.com/Theblockbuster1/spicetify-extensions ,
https://github.com/Pithaya/spicetify-apps , https://github.com/harbassan/spicetify-apps ,
https://github.com/Bergbok/Spicetify-Creations , https://github.com/41pha1/spicetify-extensions ,
https://github.com/surfbryce/beautiful-lyrics , https://github.com/Spikerko/spicy-lyrics ,
https://github.com/hoeci/sort-play , https://github.com/jeroentvb/spicetify-volume-percentage .
Audio-features deprecation: https://developer.spotify.com/blog/2024-11-27-changes-to-the-web-api .

### 3d. Verdict counts (rows of 3a-3c, 81 rows; multi-part rows counted by their main verdict, e.g. keyboardShortcut = API)

| | Built-in ext (10) | Built-in apps (4) | Marketplace (67 rows) | Total (81) |
|---|---|---|---|---|
| Possible now | 4 | 3 | 25 | **32 (~40 %)** |
| Possible with API addition | 4 | 1 | 19 | **24 (~30 %)** |
| N/A / impossible | 2 | 0 | 23 | **25 (~31 %)** |

These are **re-creations**, not ports. "Possible now" means the user gets the same benefit, not that the
Spicetify code runs. Several "now" items (lyrics, sleep timer, marketplace, popup lyrics, play next) already
exist in Modulo.

---

## 4. Proposed API additions (smallest first)

Status in the right column: **host has it** = native method exists, only the bridge and a permission are missing.

| ID | Addition | Unlocks | Status |
|---|---|---|---|
| A1 | `Modulo.Queue.remove(i)`, `move(from,to)`, `skipTo(i)`, `set(tracks, startIndex)`; `Player.setShuffle/setRepeat` | shuffle+, trashbin pre-removal, Quick Queue, power-bar | host has remove/move/skipTo/shuffle/repeat. `set` is new |
| A2 | `Modulo.Player.setSleep(min | 'endOfTrack')` | sleep timer parity | host has it |
| A3 | `Modulo.Player.playTrack(track, { positionMs })` | bookmark, name-that-tune, power-bar | new, trivial |
| A4 | `trackend` event `{track, reason:'completed'|'skipped'|'stopped', playedMs}` | scrobbling, skip stats, "sleep after N songs", stats | new, small (PlayerHub transition hook) |
| A5 | Track fields `explicit`, `album`, `year` when YouTube Music provides them | autoSkipExplicit, sorting | new: parse the explicit badge in the catalog mapper |
| A6 | `Library.createPlaylist/renamePlaylist/addToPlaylist/removeFromPlaylist/movePlaylistItem`, new permission `library:playlists` | phrase-to-playlist, save playlists, sorting, tracks-to-edges, smart playlists | host has everything but `move` |
| A7 | `Library.getHistory()` (+ optional per-track play counts) | statistics, history | host has history (200, de-duplicated). Counts would be a new store |
| A8 | `Player.getVolume/setVolume` (Media3 player volume), `setSpeed`, `volumechange` event | volume percentage, speed control | new, small |
| A9 | `Modulo.Input` key events (hardware keyboard, media, gamepad keycodes), permission `input` | keyboard shortcuts, seek-song, gamepad | new, medium (forward from Activity) |
| A10 | `UI.openApp(id, payload)`, `UI.navigate(route)`, `UI.openUrl(url)` (user-confirmed), `UI.copyText`, `UI.prompt/choose`, `UI.setStatus(text)` slot | image opener, go-to-song, Last.fm auth, extended copy, settings UIs, queue time, clock | new, medium |
| A11 | Host-set CSS variables `--np-art` (url) and `--np-color` (dominant color) | cover ambience, theming | new, small (themes may already style `#np .art`) |
| A12 | One add-on with both `extension` and `app` entry points sharing storage | stats dashboards, ratings, notes, settings pages | new, medium (manifest + loader) |
| A13 | `Player.setLoop(startMs, endMs)` (native A-B loop) or a 100 ms progress option | loopyLoop | new, small |
| A14 | User-approved `http://` LAN hosts for `Net.fetch` | Home Assistant lights | new, security trade-off. **Recommend not in v1** |
| A15 | Audio spectrum stream | visualizers | new, large (needs RECORD_AUDIO or a custom audio processor). **Not recommended** |
| A16 | `Catalog.getArtist(id)` / `getAlbum(id)` / `getPlaylist(id)` | new-releases, save playlists | new, small to medium (the app probably browses these already) |

## 5. Recommended shortlist to re-create natively (by value)

1. **Trash bin + Auto-skip rules**: blocklist songs/artists, keyword rules (remix/live/acoustic), duration limits, optional AI-artist list. NOW. Better with A1 (remove from queue before it plays).
2. **Last.fm scrobbler**: the most requested integration in desktop clients. Needs A4 + A10 `openUrl`. The Last.fm key is free.
3. **Listening statistics app**: top tracks/artists, skip counts. Needs A7 (+ play counts) or A4 + A12.
4. **Lyrics upgrades** (Beautiful/Spicy Lyrics style): word-by-word lyrics are being **built into the Now Playing screen** (word-sync from LRCLIB `lyricsfile`, estimated fallback otherwise), not as an add-on. Korean romanization still open.
5. **Full App Display** app: big art, progress, controls. NOW. A10 `openApp` from a top-bar button.
6. **Shuffle+ / playlist sorter**: true shuffle of a playlist, sort by title/artist/date added/plays. Needs A1 `Queue.set` + A6.
7. **Queue tools**: Quick Queue remove, Play Next, Queue Time. Needs A1 (Queue Time works NOW).
8. **Bookmarks** (track + timestamp): NOW. Cleaner with A3.
9. **Playlists containing this song / playlist intersection**: NOW.
10. **Auto-skip explicit**: needs A5.
11. **Volume % and playback speed**: needs A8.
12. **Loopy Loop (A-B repeat)**: needs A13. Useful for practising music.
13. **Tags / star ratings / song notes**: NOW in a basic form. Good with A12.
14. **Cover Ambience snippet**: needs A11 (tiny).
15. **Keyboard / gamepad shortcuts**: needs A9. Low priority on a phone.

Bundling A1 + A3 + A4 + A6 + A7 + A10 (`openApp`, `openUrl`, `copyText`) unlocks about 80 % of the shortlist,
and half of that is already in native code.

## 6. Is a Spicetify compatibility shim worth it?

**No.** Measured on the built-ins (counting `Spicetify.*`/DOM calls in source):
- `autoSkipExplicit`, the simplest, still uses `Spicetify.Menu.Item` (profile menu),
  `Spicetify.Events.webpackLoaded`, **synchronous** `LocalStorage`, and Spotify's explicit metadata.
- `trashbin` uses `Spicetify.URI` (Spotify URIs), `Playbar.Widget`, `PopupModal` and `document.createElement` (7).
- `loopyLoop` uses `document.createElement` (17) for its progress-bar UI.
- `bookmark` and `shuffle+` use `Platform.History`/`PlayerAPI`, `GraphQL` and `CosmosAsync`.

So **0 of 10 built-ins** would run unchanged on a shim limited to the data-level API (Player, notification,
top-bar, context menu, async storage). Two (autoSkipExplicit, trashbin) might run with a heavy shim: fake
`Spicetify.URI` over YouTube ids, sync storage preloaded in the Worker, a stub `Menu`/`Playbar`, and
fake Spotify `metadata` objects. The marketplace list looks worse: nearly every popular entry renders React
UI into Spotify's DOM or calls Spotify services. **Estimate: under 5 % of the inventory would run unchanged,
maybe 5-10 % with a heavy shim.** That is lower than the README's "10-20 %", which should be corrected.
Re-creating the ~15 valuable ideas natively costs less, gets a phone-native UX, and keeps the sandbox
intact. Converting `color.ini` theme color schemes is still worth doing (it's mechanical); `user.css` is not.

## 7. Conflicts with Modulo rules

- **No Spotify integration in v1**: rules out every item needing Spotify accounts, data or backends
  (adblock, song stats, canvas, DJ, Codes, Spotify genres/audio features, new-releases for Spotify follows,
  SpiceDL). Re-creations use YouTube Music data, LRCLIB, Wikipedia, MusicBrainz or Last.fm instead.
- **Sandbox / no DOM**: rules out anything that injects into rows, sidebar or playbar (row stats, playlist
  icons, oneko, playbar widgets). The substitutes are apps, toasts, the top bar and the proposed A10 status slot.
- **No paid services**: Last.fm, MusicBrainz, Wikipedia and LRCLIB are free (Last.fm needs a free API key).
  Listen-together needs a hosted relay server, so it's excluded.
- **Security**: A9 (key events), A10 `openUrl` and A14 (http LAN) widen the attack surface. Each needs its
  own permission, and `openUrl` needs a user confirmation.

## 8. What I could not verify

- Install counts (the Marketplace doesn't publish them). Stars are a proxy, and the shortlist is judgement.
- Marketplace dependencies come from repo descriptions/READMEs. Only the 5 built-ins named in section 6 were
  source-grepped (I didn't grep fullAppDisplay, keyboardShortcut, popupLyrics, webnowplaying or autoSkipVideo).
- Whether YouTube Music responses carry an explicit badge for every track (A5), and how well MusicBrainz,
  Last.fm or AI-artist lists match YouTube channel names.
- The size of a Japanese romanization dictionary versus the 10 MB package limit (roughly 15-20 MB from memory).
- Reddit's current policy for unauthenticated JSON endpoints.
- The built-in Extensions/CustomApps listings were read from the GitHub web page, which may truncate. The
  10 extensions match the official docs page.

## 9. Implemented in Modulo

Re-created as bundled add-ons (`app/src/main/assets/catalog/addons/`), written from scratch on the Modulo API
(no Spicetify code copied). Each one declares only the permissions it uses; native code re-checks them.

| Spicetify idea | Modulo add-on (type) | Permissions | Notes |
|---|---|---|---|
| trashbin | `trashbin` (extension) | player:read, player:control, ui, storage | Track menu: trash song / trash artist / untrash. Trashed tracks are skipped on `songchange` (`Player.next`, or pause at the end of the queue). Top-bar button: summary toast. Matches artists by channel id or name |
| loopyLoop | `loopy-loop` (extension) | player:read, player:control, ui | Top-bar button: set A, set B (looping), clear. Uses the ~1/s `progress` event, so B is accurate to about a second (A13 native loop not built) |
| playback speed (A8 idea) | `playback-speed` (extension) | player:read, player:control, ui | Cycles 1.0 / 1.25 / 1.5 / 0.75x via `Player.setSpeed`. Volume % (rest of A8) not done |
| Quick Queue (remove), Queue Time | `queue-tools` (extension) | player:read, queue, ui | Track menu: remove duplicates, clear upcoming (keeps current), remove played. Top-bar: queue length + time left |
| listPlaylistsWithSong / ViewPlaylistsWithSong | `playlist-check` (extension) | library:read, ui | Track menu: "Which playlists contain this?" toast (also says whether it is liked) |
| Statistics / listening-stats | `listening-stats` (app) | library:read | Top tracks, top artists (play count, then recency) and recent plays from `Library.getHistory()`. Limited to the 200-track history; skip counts not shown (would need A12 or an always-on extension) |
| NPV Ambience / Cover Ambience | `cover-ambience` (snippet) | none | Soft radial glow from the host's `--art` colour (A11, provided as `--art` by the host UI). No effect if `--art` is missing |
| Beautiful / Spicy / Liquid Lyrics | built in (not an add-on) | n/a | See the rows in 3c |

API additions made for these (README "Extension API"; enforced in `Bridge.kt` `ext.*`):

| ID | Added | Permission |
|---|---|---|
| A1 (part) | `Modulo.Queue.remove(index)`, `Queue.move(from, to)`, `Queue.clear()` | queue |
| A8 (part) | `Modulo.Player.setSpeed(x)` (clamped 0.5-2.0 natively) / `getSpeed()`; `speed` in player state | player:control / player:read |
| A7 | `Modulo.Library.getHistory()`; history entries now carry `playCount` (starts of that track while it stays in the 200-entry history) | library:read |
| A4 | `trackend` player event `{ track, playedMs, durationMs, completed, skipped, reason }`, computed in the host from successive player states | player:read |

Still not done from section 4: A1 `skipTo/set/setShuffle/setRepeat`, A2, A3, A5, A6, A8 volume, A9, A10, A11 `--np-art` url,
A12, A13, A16. So Last.fm scrobbling (needs A10 `openUrl` for auth), bookmarks with `playTrack`, and
playlist sorting are still open.
