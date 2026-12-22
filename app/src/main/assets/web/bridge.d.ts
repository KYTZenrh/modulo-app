/**
 * Type definitions of the Modulo JS <-> native bridge (host page only).
 * Native implementation: app/src/main/kotlin/dev/modulo/app/ui/Bridge.kt (validates every param).
 * Transport: Native.call(method, params) -> Promise<Result>; Native.on(event, handler).
 * Errors reject with Error{ type: 'BadRequest' | 'PermissionDenied' | 'NotReady' | string, message }.
 */

type Kind = 'TRACK' | 'ALBUM' | 'PLAYLIST' | 'ARTIST';
interface Item { kind: Kind; id: string; title: string; subtitle?: string; artist?: string; artistId?: string; durationMs?: number;
  /** List-size image (~300-544 px). */ thumbnail?: string;
  /** Large image (>= 1000 px where the host has one; may 404 for i.ytimg maxresdefault, fall back to thumbnail). */ artwork?: string; }
interface Track extends Item { kind: 'TRACK'; }
interface Section { title: string; items: Item[]; }
interface PlayerState {
  connected: boolean; current?: Track; index: number; queue: Track[]; isPlaying: boolean;
  state: 'idle' | 'buffering' | 'ready' | 'ended'; positionMs: number; durationMs?: number; bufferedMs: number;
  repeat: 'off' | 'one' | 'all'; shuffle: boolean; /** playback speed 0.5-2.0 */ speed: number; liked: boolean; strategy?: string;
  sleep: { endsAt?: number; endOfTrack: boolean }; lastError?: PlaybackError;
}
/** "#rrggbb" strings; null where the palette has no such swatch. */
interface ArtColors { url: string; dominant: string | null; vibrant: string | null; darkVibrant: string | null; muted: string | null;
  darkMuted: string | null; lightVibrant: string | null; onDominant: '#ffffff' | '#000000' | null; }
interface PlaybackError { videoId?: string; message: string; kind: string; attempts?: string; ts: number; }
/** History entry: newest first, one per track id; playCount = starts while the track stayed in history (max 200). */
interface HistoryEntry extends Track { playedAt: number; playCount: number; }
/** Host-computed "trackend" add-on event (see addons.js trackEndOf). */
interface TrackEnd { track: Track; playedMs: number; durationMs: number | null; completed: boolean; skipped: boolean; reason: 'completed' | 'skipped' | 'stopped'; }
interface Playlist { id: string; name: string; tracks: Track[]; count?: number; }
interface Settings { mode: 'system' | 'dark' | 'light'; theme: string | null; colorScheme: string | null; hiddenParts: string[];
  poToken: boolean; sabr: boolean; canary: boolean; autoplay: boolean; skipOnError: boolean; catalogs: string[]; debugNet: boolean;
  lyricsBetter: boolean; }
interface DiagEvent { ts: number; phase: string; event: string; videoId?: string; strategy?: string; kind?: string; httpStatus?: number;
  message?: string; appVersion: string; network: string; [extra: string]: unknown; }
interface InstalledAddon { id: string; version: string; type: 'theme' | 'snippet' | 'extension' | 'app'; enabled: boolean;
  permissions: string[]; network: string[]; source: string; installedAt: number; error?: string | null; manifest?: object; }

interface BridgeMethods {
  'app.info': [{}, { version: string; debug: boolean; device: string; android: string; strategies: { id: string; description: string }[] }];
  'app.openExternal': [{ url: string }, null];
  'ui.ready': [{}, null];   // Home is rendered: native drops the launch screen
  'ui.heartbeat': [{ activeAddon?: string | null }, null];

  'catalog.search': [{ query: string; filter?: 'SONGS' | 'VIDEOS' | 'ALBUMS' | 'PLAYLISTS' | 'ARTISTS' }, Item[]];
  'catalog.suggest': [{ query: string }, string[]];
  'catalog.home': [{}, Section[]];
  'catalog.collection': [{ id: string; kind?: Kind }, { kind: Kind; id: string; title: string; subtitle?: string; thumbnail?: string; artwork?: string; tracks: Track[] }];
  'catalog.artist': [{ id: string }, { id: string; name: string; thumbnail?: string; artwork?: string; sections: Section[] }];
  /** YouTube Music song radio ("RDAMVM" + id), music only; also what autoplay appends. */
  'catalog.related': [{ id: string }, Track[]];
  /** Wrapped (host page only; data stays on the device). year = the Wrapped shown now (rolls over on 1 December). */
  'wrapped.status': [{}, { year: number | null;   /* null outside December */ today: string; years: number[] }];
  'wrapped.stats': [{ year: number }, object];
  'wrapped.clear': [{}, null];
  'wrapped.prepareMusic': [{ tracks: Track[] }, null];
  'wrapped.music': [{ tracks: Track[]; next: Track[] }, { id: string | null }];   // plays the first one not in the trash; [] = silence
  'wrapped.mute': [{ on: boolean }, null];
  'wrapped.musicStop': [{}, null];   // the user's own music goes on
  'wrapped.share': [{ x: number; y: number; width: number; height: number }, null];   // that part of the screen (device px) as PNG -> share sheet
  'update.check': [{}, { current: string; latest: string | null; notes: string | null; available: boolean }];
  'update.install': [{}, null];                                                           // downloads, then Android's installer asks
  'backup.status': [{}, { lastAt: number | null; supported: boolean; libraryEmpty: boolean }];
  'backup.now': [{}, null];                                                               // writes Documents/Modulo/modulo-backup-*.json.gz

  // url, then each candidate in order (https on the CSP image hosts only); result.url = the one that decoded. Cached by url.
  'art.colors': [{ url: string; candidates?: string[] }, ArtColors];
  // GET https://lrclib.net + path; path must be /api/get?..., /api/search?... or /api/get/<id>. HTTP errors resolve with their status.
  'lyrics.lrclib': [{ path: string }, { status: number; body: string | null; retryAfter: number | null }];
  // YouTube Music's own lyrics (music.youtube.com InnerTube next + browse). Timed lines are rare; usually plain text.
  'lyrics.youtube': [{ videoId: string }, { kind: 'timed' | 'plain' | 'none'; lines?: { text: string; start: number; end: number }[]; text?: string; source?: string | null }];
  // GET https://lyrics-api.boidu.dev/getLyrics?s&a&d -> {ttml}; cached songs only; rejects when Settings.lyricsBetter is off.
  'lyrics.betterlyrics': [{ title: string; artist?: string; durationSec: number }, { status: number; body: string | null; retryAfter: number | null }];
  /** Per-track manual lyrics offset in ms (positive = lyrics later), clamped to ±30000; 0 removes. */
  'lyrics.offset.get': [{ id: string }, number];
  'lyrics.offset.set': [{ id: string; ms: number }, number];

  'player.state': [{}, PlayerState];
  'player.playTracks': [{ tracks: Track[]; startIndex?: number }, null];
  'player.enqueue': [{ tracks: Track[]; next?: boolean }, null];
  'player.toggle': [{}, null]; 'player.play': [{}, null]; 'player.pause': [{}, null];
  'player.next': [{}, null]; 'player.previous': [{}, null]; 'player.clear': [{}, null];
  'player.seek': [{ ms: number }, null];
  'player.skipTo': [{ index: number }, null];
  'player.remove': [{ index: number }, null];
  'player.move': [{ from: number; to: number }, null];
  'player.repeat': [{ mode: 'off' | 'one' | 'all' }, null];
  'player.setSpeed': [{ speed: number }, number];
  'player.shuffle': [{ on: boolean }, null];
  'player.sleep': [{ minutes?: number; endOfTrack?: boolean }, { endsAt?: number; endOfTrack: boolean }];
  'player.forceExpiry': [{}, { result: string }];           // debug builds only (P2 test)

  'library.likes': [{}, Track[]];
  'library.setLiked': [{ track: Track; liked: boolean }, null];
  'library.playlists': [{}, Playlist[]];
  'library.playlist': [{ id: string }, Playlist];
  'library.createPlaylist': [{ name: string }, Playlist];
  'library.renamePlaylist': [{ id: string; name: string }, null];
  'library.deletePlaylist': [{ id: string }, null];
  'library.addToPlaylist': [{ id: string; track: Track }, null];
  'library.removeFromPlaylist': [{ id: string; index: number }, null];
  'library.history': [{}, HistoryEntry[]];

  'settings.get': [{}, Settings];
  'settings.set': [{ changes: Partial<Settings> }, Settings];

  'diag.events': [{ limit?: number; videoId?: string | null }, DiagEvent[]];
  'diag.health': [{}, { strategy: string; enabled: boolean; successes: number; failures: number; consecutiveFailures: number; demotedUntil?: number }[]];
  'diag.clear': [{}, null];
  'diag.export': [{}, { file: string }];                       // opens the Android share sheet

  'harness.start': [{ ids: string[]; mode?: 'start' | 'seek' | 'full'; label?: string; strategy?: string | null; mute?: boolean }, { file: string }];
  'harness.cancel': [{}, null];
  'harness.progress': [{}, { running: boolean; index?: number; total?: number; current?: string; file?: string; summary?: object }];
  'harness.reports': [{}, { file: string; size: number; modified: number }[]];
  'harness.report': [{ file: string }, object];
  'harness.export': [{ file: string }, null];

  'addons.list': [{}, InstalledAddon[]];
  'addons.catalogs': [{}, string[]];
  'addons.fetchCatalog': [{ url: string }, object];
  'addons.install': [{ catalog: string; id: string; permissions: string[]; network: string[] }, InstalledAddon];
  'addons.uninstall': [{ id: string }, null];
  'addons.setEnabled': [{ id: string; enabled: boolean }, null];
  'addons.readFile': [{ id: string; path: string }, { text: string }];
  'addons.reportFailure': [{ id: string; reason: string; kind?: string }, null];
  'addons.restoreDefaults': [{}, null];
  'config.export': [{ includeLibrary?: boolean }, { saved: boolean; bytes?: number }];   // system "save as" dialog
  'config.import': [{}, { imported: boolean }];                                          // system file picker

  // Extension API (called by the host on behalf of an add-on; addonId is set by the host, never by add-on code)
  'ext.player.state': [{ addonId: string }, PlayerState];
  'ext.player.control': [{ addonId: string; action: 'toggle' | 'play' | 'pause' | 'next' | 'previous' | 'seek'; ms?: number }, null];
  'ext.queue.get': [{ addonId: string }, Track[]];
  'ext.queue.add': [{ addonId: string; tracks: Track[]; next?: boolean }, null];
  'ext.queue.remove': [{ addonId: string; index: number }, null];
  'ext.queue.move': [{ addonId: string; from: number; to: number }, null];
  'ext.queue.clear': [{ addonId: string }, null];
  /** player:control; clamped to 0.5-2.0, returns the applied speed */
  'ext.player.setSpeed': [{ addonId: string; speed: number }, number];
  'ext.player.getSpeed': [{ addonId: string }, number];
  'ext.library.history': [{ addonId: string }, HistoryEntry[]];
  'ext.library.likes': [{ addonId: string }, Track[]];
  'ext.library.playlists': [{ addonId: string }, Playlist[]];
  'ext.library.setLiked': [{ addonId: string; track: Track; liked: boolean }, null];
  'ext.storage.get': [{ addonId: string; key: string }, unknown];
  'ext.storage.set': [{ addonId: string; key: string; value: unknown }, null];
  'ext.net.fetch': [{ addonId: string; url: string; method?: string; headers?: Record<string, string>; body?: string | null },
    { status: number; headers: Record<string, string[]>; body: string; url: string }];
  'ext.catalog.search': [{ addonId: string; query: string; filter?: string }, Item[]];
  'ext.check': [{ addonId: string; permission: string }, null];
}

interface BridgeEvents {
  'player.state': PlayerState; 'player.error': PlaybackError; 'player.sleep': { endsAt?: number; endOfTrack: boolean };
  'settings.changed': Settings; 'addons.changed': null; 'library.changed': { what: string }; 'diag.event': DiagEvent; 'app.resume': null;
}

declare const Native: {
  call<M extends keyof BridgeMethods>(method: M, params: BridgeMethods[M][0]): Promise<BridgeMethods[M][1]>;
  on<E extends keyof BridgeEvents>(event: E, handler: (data: BridgeEvents[E]) => void): () => void;
  available: boolean;
};
