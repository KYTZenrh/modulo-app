# Word-by-word ("karaoke") lyrics for Modulo

Research date: 2026-11-13. Scope: research only, no project code changed.
Question: can the `lyrics` add-on show word-by-word live lyrics (like Spicetify's beautiful-lyrics /
lyrics-plus) from a free, keyless, non-Spotify source, and how should it be built?

**Short answer: yes, from LRCLIB itself.** LRCLIB now serves a `lyricsfile` (YAML) on every record, and
records with `hasWordSync: true` carry per-word start times. Of 15 popular tracks queried with their
canonical album and duration, **9 returned word-synced lyrics from `/api/get`**. No record contained
inline "enhanced LRC" word tags in `syncedLyrics`. For the rest, an *estimated* word fill computed from
line timings works, but it is visibly imprecise (measured median error about 0.25 s, p90 about 1 s), so it
must be labelled as estimated.

This replaces the line in `docs/research/spicetify-extensions.md` (Beautiful Lyrics row) that says
"LRCLIB is line-synced, so no word-by-word timing". That is no longer true.

---

## 1. What LRCLIB offers (from the API docs)

Sources: https://lrclib.net/docs.md (same content as https://lrclib.net/docs.txt, https://lrclib.net/llms-full.txt),
https://lrclib.net/llms.txt. The `/docs` and `/lyricsfile` pages are JS shells.

Record fields (shared by `/api/get`, `/api/get/{id}`, `/api/search`):

| Field | Type | Meaning (quoted or paraphrased from docs) |
| --- | --- | --- |
| `hasWordSync` | boolean | "`true` when `lyricsfile` contains word-level timings (`lines[].words`)" |
| `syncedLyrics` | string or null | LRC with **line** timestamps |
| `lyricsfile` | string | "Raw Lyricsfile YAML document. Every record is guaranteed to include one" |
| `plainLyrics`, `instrumental`, `duration`, ... | | unchanged |

- Records published with only `plainLyrics`/`syncedLyrics` "are never word-synced"; their `lyricsfile` is
  generated from the LRC (lines only, see excerpt C).
- `GET /api/v2/search` (beta) returns summaries without lyrics text, with `hasWordSync`, `hasSyncedLyrics`,
  `hasPlainLyrics`, `hasLyricsfile`; then fetch `/api/get/{id}`. Useful because v1 search payloads with
  `lyricsfile` are big (measured 120-710 KB per 20-result search).
- The docs never mention enhanced LRC / inline `<mm:ss.xx>` tags in `syncedLyrics`.
- Rate limits (approximate, not contractual): about 45 req/min generic client, about 90 req/min for a client
  with an app-identifying `User-Agent`, about 180 req/min with an optional registered `Lrclib-App-Id`.
  429 carries `Retry-After`; add up to 30% jitter. 503 `ServerOverloaded` also carries `Retry-After`.
  Clients should send requests sequentially with 200-500 ms gaps.

## 2. Lyricsfile format (exact structure)

Spec: https://github.com/tranxuanthang/lyricsfile/blob/main/SPECIFICATION.md ("Lyricsfile 1.0 Draft",
public domain; open issues in OPEN_QUESTIONS.md; examples in `/examples`). Status: **draft, may change**.

- One UTF-8 YAML document, top-level mapping, only mappings, sequences, strings, integers, booleans, null.
  No duplicate keys, no custom tags; writers should avoid anchors/aliases. Parse with a safe/JSON schema.
- **All times are integer milliseconds from the start of the audio.**

```
version: "1.0"                 # required; exact string. Readers must NOT treat other versions as 1.0
metadata:                      # required
  title: string                # required
  artist: string               # required
  album: string                # optional
  duration_ms: int >= 0        # optional
  offset_ms: int               # optional; meaning unsettled, writers should omit; readers: ignore
  language: string             # optional, ISO 639-1
  instrumental: bool           # optional, default false; if true, lines/plain must be empty
lines:                         # optional sequence, ordered by start_ms (overlaps and equal starts allowed)
  - text: string               # required, the full line
    start_ms: int >= 0         # required
    end_ms: int >= start_ms    # optional (no standard rule when missing)
    words:                     # optional; "word- or segment-level synchronization"
      - text: string           # required; includes its trailing space; join(words.text) should == line.text
        start_ms: int >= 0     # required
        end_ms: int >= start   # optional
plain: string                  # optional, unsynced lyrics (may contain section labels etc.)
```

Rules that matter for a renderer: lines may overlap (several active at once, e.g. duets); readers must not
assume a line ends when the next starts; when `words` is non-empty, use it for highlighting, `line.text`
is the fallback; languages without spaces have no space segments; words may be syllables/segments
(e.g. `Oh-`, `di-` in excerpt B).

### What real LRCLIB data looks like (measured)

Over 300 search results (15 tracks x 20): 8,096 lines in word-synced records, 8,089 with `words`,
58,153 words. **Every line had `end_ms`; zero words had `end_ms`.** In the 9 `/api/get` word-synced
records (3,569 word starts checked): no word outside its line's [start, end], no non-monotonic words, no
overlapping lines. Also:

- In word-synced records, `syncedLyrics` and `lyricsfile` are **separate texts**: segmentation and wording
  can differ (Despacito VIDA, id 1017357: LRC line `[00:19.64] Sí, sabes que ya llevo...` vs Lyricsfile
  lines `Go!` / `Sí` / `Sabes que ...`). Render one source only; never merge word times into LRC lines.
- Line `start_ms` is often a little before the first word (Blinding Lights: 27170 vs 27209), sometimes
  much earlier (Despacito "¡Ay!": line 440, word 2440). Use word starts for the fill, line start for
  "line becomes current".
- Line-only records' `lyricsfile` sets `end_ms` = next line's start (generated from LRC), so it is not
  a real "singing ends" time.
- YAML scalar styles seen: plain (`text: call`), single-quoted with `''` escape (`'I''ve '`); lrc.red
  (section 3) uses double quotes. A hand-rolled regex parser is fragile; use a real YAML parser.

### Example excerpts (verbatim, from live API, 2026-11-13)

A. LRCLIB `/api/get/390` (The Weeknd, Blinding Lights, After Hours), `lyricsfile`, line header:
```
- text: I've been tryna call
  start_ms: 27170
  end_ms: 28268
  words:
```
B. Same record, its `words` (start only, no `end_ms`):
```
  - text: 'I''ve '
    start_ms: 27209
  - text: 'been '
    start_ms: 27598
```
C. LRCLIB `/api/get/1462` (Bad Bunny, Tití Me Preguntó), `hasWordSync: false`, generated Lyricsfile:
```
- text: Hoy tengo a una, mañana a otra
  start_ms: 24800
  end_ms: 28140
- text: Me las voy a llevar a todas pa un VIP, un VIP, ey, saluden a Tití
```
D. lrc.red `/s/USUG11904206.lrc` (enhanced LRC with word tags; not from LRCLIB):
```
[00:27.40]<00:27.40>I <00:27.55>been <00:27.74>tryna <00:28.08>call <00:28.96>
```

## 3. Measured availability

Method: `scratchpad/probe.py` and `probe_get.py` (Python urllib, `User-Agent: Modulo-research (personal
music player)`, sequential, 1.2-1.5 s apart, no 429 received). `search` = `/api/search?track_name&artist_name`
(20 results each). `get` = `/api/get` with canonical album + duration. Inline tags = regex
`<\d{1,3}:\d{2}([.:]\d{1,3})?>` in `syncedLyrics`.

| Track | search: word-synced / 20 | `get` record (album, dur) | get `hasWordSync` | inline tags in LRC | lrc.red `sync` |
| --- | --- | --- | --- | --- | --- |
| Queen - Bohemian Rhapsody | 0 | A Night at the Opera, 355 | no | 0 | word |
| The Weeknd - Blinding Lights | 16 | After Hours, 200 | **yes** | 0 | word |
| Billie Eilish - bad guy | 17 | WHEN WE ALL FALL ASLEEP..., 194 | **yes** | 0 | - |
| Taylor Swift - Anti-Hero | 14 | Midnights, 201 | **yes** | 0 | - |
| Luis Fonsi - Despacito | 16 | VIDA, 229 | **yes** | 0 | - |
| Bad Bunny - Tití Me Preguntó | 0 | Un Verano Sin Ti, 244 | no | 0 | not found (ASCII query) |
| O-Zone - Dragostea Din Tei | 0 | DiscO-Zone, 214 | no | 0 | word (model-generated) |
| Arijit Singh - Tum Hi Ho | 0 | Aashiqui 2, 261 | no | 0 | word |
| Ed Sheeran - Shape of You | 1 (a compilation) | ÷ (Deluxe), 234 | no | 0 | word (model-generated) |
| Adele - Hello | 17 | 25, 296 | **yes** | 0 | - |
| Dua Lipa - Levitating | 17 | Future Nostalgia, 204 | **yes** | 0 | - |
| Michael Jackson - Billie Jean | 16 | Thriller, 294 | **yes** | 0 | - |
| Nirvana - Smells Like Teen Spirit | 12 | Nevermind, 301 | **yes** | 0 | - |
| BTS - Dynamite | 17 | BE, 199 | **yes** | 0 | - |
| Daft Punk - Get Lucky | 0 | Random Access Memories, 367 | no | 0 | word |

Totals: `/api/get` word sync **9/15**; all 15 had line-synced lyrics; inline word tags in `syncedLyrics`
**0/300** records. `hasWordSync` agreed with `lyricsfile` containing `words:` in every record. lrc.red was
only checked for the 6 LRCLIB gaps ("-" = not checked). Word sync clusters on certain releases: for a track
that has it, `/api/get` returned it whenever the duration matched those records; YouTube-style durations
(music-video cuts, e.g. 261-263 s for Blinding Lights) only matched line-synced records.

Sample is small (15 global hits); expect lower word-sync coverage for long-tail music. Language-wise:
English/Spanish/Korean-group hits had it, Hindi/Romanian/Latin-trap did not.

## 4. How Spicetify lyrics extensions get word sync (and whether Modulo can use it)

| Source | Used by | Usable by Modulo? |
| --- | --- | --- |
| Spotify `spclient.wg.spotify.com/color-lyrics/v2` | lyrics-plus (`Providers.js`, line sync only there) | **No**: Spotify auth, and Spotify integration is forbidden |
| Own backend `beautiful-lyrics.socalifornian.live/lyrics/{spotifyTrackId}` with `Authorization: Bearer <Spotify token>` | beautiful-lyrics (`Extension/Spices/Spicetify/Services/Player/mod.ts`) | **No**: Spotify IDs + Spotify token |
| Musixmatch richsync (desktop API + user token) | lyrics-plus until **2026-11-12** (commit 9d604897 "remove `musixmatch` integration & add `lrc.red`") | **No**: token-based, ToS, and removed upstream |
| Netease `klyric` via third-party proxy `music.xianqiao.wang/neteaseapiv2` | lyrics-plus `ProviderNetease.js` | **No** (unofficial proxy, mainly Chinese catalogue) |
| **LRCLIB `lyricsfile`** (parsed with js-yaml JSON_SCHEMA, words -> karaoke) | lyrics-plus `ProviderLRCLIB.js` + `Lyricsfile.js` | **Yes**: free, keyless, already Modulo's source |
| **lrc.red** `/s/<ISRC>.lyricsfile.yaml`, `.lrc`, `.ttml`, `/search.json?q=` | lyrics-plus `ProviderLRCRed.js` (new) | **Technically yes** (free, no account, CORS `*`), but see caveats |

lrc.red caveats (from https://lrc.red/llms.txt and https://lrc.red/stats.json): 29.8 M tracks, but only
157,661 word-synced (as of 2026-09-19). Keyed by ISRC (YouTube-sourced tracks rarely have one, so you need
its search). Content is stored as TTML with Apple-Music-like metadata (genres, songwriters, cover colours);
provenance and licensing are not stated. Some files are marked `lrc:byModel="true"` (machine-aligned timing,
seen for Dragostea Din Tei and Shape of You). No published rate limits or client-identification rules.
Behind Cloudflare. Adding it needs a second allowed host in the native `lyrics.lrclib` bridge (the page CSP is
`connect-src 'none'`). Recommendation: **LRCLIB only for now**; lrc.red as an opt-in "extra source" later,
if the user accepts the provenance question.

## 5. Implementation proposal

### 5a. Parsers

Normalize everything into one model, timed in ms:

```
Lyrics = { kind: 'word' | 'line' | 'plain' | 'instrumental', estimated: bool,
           lines: [{ start, end, text, words: [{ text, start, end }] }] }
```

**(1) Lyricsfile 1.0** (primary; from `record.lyricsfile`, use when `hasWordSync` is true)

- Parsing YAML: the add-on page cannot load a CDN. Two options: vendor `js-yaml` 4.1.x (MIT, about 40 KB
  minified) into `catalog/test-addons/lyrics/` and call `jsyaml.load(text, { schema: jsyaml.JSON_SCHEMA })`
  (what lyrics-plus does); or parse natively in Kotlin (snakeyaml-engine) and return JSON over the bridge.
  Vendoring is simpler and keeps native untouched. Either way it is a new dependency, so it needs approval.
- Validation (mirror lyrics-plus `Lyricsfile.js`, which follows the spec): reject size > 1 MB, nesting > 32,
  `version !== "1.0"`, missing `metadata.title/artist`; every `start_ms` a non-negative safe integer; any
  `end_ms` >= `start_ms`; cap total words (for example 50,000). On failure fall back to `syncedLyrics`.
- If `metadata.instrumental` is true, show "Instrumental".
- Sort lines by `start_ms`, words by `start_ms`. If `words.map(w => w.text).join('') !== line.text`, keep
  the words anyway but render from the words (LRCLIB data matched in all checked lines; lyrics-plus drops
  words on mismatch, which is the safer option if you prefer). Ignore `offset_ms` (unsettled in spec).
- **End-time inference** (needed: LRCLIB words never have `end_ms`):
  - `line.end = line.end_ms ?? max(lastWord.start + 1000, nextLine.start)` (bounded by track duration).
  - `word.end = word.end_ms ?? (nextWord ? nextWord.start : line.end)`.
  - Optional fill cap so a word followed by a long held gap does not crawl:
    `fillEnd = min(word.end, word.start + 250 + 120 * word.text.trim().length)`; fill completes at
    `fillEnd`, the word stays lit until `word.end`.
- Overlapping lines (duets) are valid: "current" is a set, not an index.

**(2) Enhanced LRC / A2 word tags** (local `.lrc` sidecars, lrc.red `.lrc`; never seen in LRCLIB)

```
file      = { line "\n" }
line      = { linetag } [ wordpart ]       ; also skip metadata lines "[ti:...]" "[ar:...]" "[length:...]" "[offset:...]"
linetag   = "[" time "]"
time      = 1*3DIGIT ":" 2DIGIT [ ("." | ":") 1*3DIGIT ]   ; mm:ss, mm:ss.xx, mm:ss.xxx (fraction = decimal seconds)
wordtag   = "<" time ">"
wordpart  = A: { wordtag text } [ wordtag ]   ; tag BEFORE word = start (Wikipedia "A2", lrc.red);
                                                trailing tag = end of last word
          | B: text wordtag { text wordtag }  ; tag AFTER word = end of that word (format parsed by lyrics-plus
                                                Utils.parseLocalLyrics: /(\S+ ?)<time>/g)
```

Detection per line: if non-space text precedes the first `<time>`, it is form B; otherwise form A. Times
convert as `ms = (min*60 + sec) * 1000`; fraction "xx" means hundredths. `[offset:+/-N]` shifts all times by
N ms (LRC convention: positive = lyrics earlier). Word text keeps its trailing space. A line with several
`[time]` tags (repeated chorus) and word tags is ambiguous; treat the word tags as belonging to the first
line tag and ignore word timing on the others. Lines without word tags become line-only lines.

**(3) Plain LRC** (current `parseLrc`): unchanged; feeds 5b.

**Source selection** in `find()`:
1. `/api/get` (current plan). If `hasWordSync`, use `lyricsfile`. Else if `syncedLyrics`, use LRC + estimate.
2. Optional upgrade, at most once per track and cached: if the hit is not word-synced, call
   `/api/v2/search?track_name&artist_name` (needs `/api/v2/search` added to `LrcLib.validPath`); if a result
   has `hasWordSync`, matching title/artist (existing `LyricsMatch` rules) and `|duration - track| <= 2 s`,
   fetch `/api/get/{id}`. In `LyricsMatch.pick`, prefer `hasWordSync` among otherwise equal candidates.
3. Cache: add-on storage is 1 MB total, and word-synced YAML is 4-38 KB. Store a compact form, not YAML:
   `{v:2, kind, lines:[[start, end, text, [[len, startDelta], ...]]]}` (word text = slices of `text`), and keep
   an LRU of about 40 tracks. Bump the cache key prefix (`lyr2:` to `lyr3:`) so old entries refetch once.

### 5b. Estimated word progress for line-only lyrics

Algorithm (per line with >= 2 words):
- Split `text` into words keeping trailing spaces (split on `/(?<=\s)/`; for CJK/Thai with no spaces, split
  per grapheme with `Intl.Segmenter` when available).
- Weight = number of letters/digits in the word (`/[\p{L}\p{N}]/gu`), minimum 1.
- `gap = nextLine.start - line.start` (or `line.end_ms` if present and real).
  `dur = min(0.85 * gap, max(800, 70 * line.text.length))`.
- `word.start = line.start + dur * (sum of previous weights / total weight)`; `word.end` = next start, last
  word ends at `line.start + dur`.

Measured accuracy (`scratchpad/est.py`): applied to the 9 word-synced songs using only their line starts,
then compared with real word starts (3,569 words):

| End estimate | Weighting | Median error | p90 error |
| --- | --- | --- | --- |
| true line end (not available for LRC) | chars | 139 ms | 634 ms |
| next line start | chars | 402 ms | 1,459 ms |
| next line start, capped as above (70 ms/char, 0.85 gap) | chars | about 245-265 ms | about 1,070-1,100 ms |
| next line start | equal per word | 457 ms | 1,563 ms |

So the estimate tracks speech roughly, but is often a word or two off. Honest UI:
- A small "Estimated timing" chip in the header when `estimated` is true, and "Word-synced (LRCLIB)" when
  real. Tooltip: "This song only has line timings. Word highlighting is approximated."
- Use a softer style for estimated mode (lower contrast fill, no per-word glow or lift) and a setting
  "Word highlight for line-synced lyrics: Estimated / Off (line only)". Default to **Off** if you want zero
  pretend-precision; default Estimated if the user prefers the look.

### 5c. Rendering on Android WebView

Clock (progress events arrive about 1 per second, from the 1 s `player.state` poll in `web/app.js`):
- Keep an anchor `{posMs, at: performance.now(), playing, rate}` updated on `progress` and `playpause`.
  `now() = playing ? posMs + (performance.now() - at) * rate : posMs`.
- On a new sample, compare it with `now()`. If `|diff| > 400 ms` (seek, stall), snap. Otherwise slew: spread
  the correction over about 300 ms, and never let the displayed time go backwards while playing.
- Freeze on `playpause` false; snap on `songchange` and on seek (tap on a line already calls `Player.seek`).
- Optional bridge improvements: include `isPlaying` and `playbackSpeed` in the `progress` payload; a
  user-adjustable lyrics offset (+/-, for Bluetooth latency) stored per device.

DOM:
- Build each line once: `<p class="line"><span class="w" style="--d:..">word </span>...</p>`.
  For word mode each `.w` holds two layers:
  `<span class="w"><span class="base">word </span><span class="fill" aria-hidden="true"><span class="ink">word </span></span></span>`
  with `.w{position:relative;display:inline-block;white-space:pre}`,
  `.fill{position:absolute;inset:0;overflow:hidden;transform:translateX(calc(-100% + var(--p)))}` and
  `.ink{display:block;transform:translateX(calc(100% - var(--p)))}`. Rather than a CSS var, write the two
  transforms directly. Transform-only changes are composited: no layout, no text repaint per frame.
  (Simpler alternative with a small repaint per active word per frame:
  `background:linear-gradient(90deg,var(--hi) var(--p),var(--lo) calc(var(--p) + 8%));-webkit-background-clip:text;color:transparent`,
  as beautiful-lyrics does with its `--gradient-progress`.)
- One `requestAnimationFrame` loop, running only while the lyrics app is visible and playing:
  1. `t = now()`; find active lines by binary search over line starts (handle overlaps by also checking the
     previous few lines' `end`).
  2. On line change only: toggle `.now/.past` classes, and `scrollIntoView({block:'center'})` unless the
     user scrolled in the last 3 s.
  3. For words of active lines only (typically 3-15 spans): `p = clamp((t - start) / (fillEnd - start))`;
     write transforms only when `p` changed by >= 0.005; words before are set to 1 once, words after to 0.
- Reading layout in the loop (`offsetWidth`, `getBoundingClientRect`) is not allowed; measure once per
  resize if ever needed. Use `contain: layout paint` on `.line` and `will-change: transform` only on the
  active line's `.fill/.ink`.
- `prefers-reduced-motion: reduce`: step each word to fully lit at its start time, no sliding fill.
- Background tab / app hidden: stop the rAF loop (`visibilitychange`), resume and snap on return.
- Accessibility: the visible text stays in `.base`; `.fill` is `aria-hidden`.

## 6. Files and sources

Scratch scripts and raw data (not part of the repo):
(temporary folder, not kept)
`probe.py`, `probe_get.py`, `stats.py`, `q.py`, `est.py`, `red.py`, `probe.json`, `probe_get.json`.

- LRCLIB API docs: https://lrclib.net/docs.md, https://lrclib.net/llms.txt
- Lyricsfile spec: https://github.com/tranxuanthang/lyricsfile/blob/main/SPECIFICATION.md,
  https://github.com/tranxuanthang/lyricsfile/blob/main/OPEN_QUESTIONS.md,
  https://github.com/tranxuanthang/lyricsfile/tree/main/examples
- lyrics-plus: https://github.com/spicetify/cli/tree/main/CustomApps/lyrics-plus (`Lyricsfile.js`,
  `ProviderLRCLIB.js`, `ProviderLRCRed.js`, `ProviderNetease.js`, `Providers.js`, `Utils.js`), commit
  https://github.com/spicetify/cli/commit/9d604897
- beautiful-lyrics: https://github.com/surfbryce/beautiful-lyrics
  (`Extension/Spices/Spicetify/Services/Player/mod.ts`, `Extension/Source/Stylings/Lyrics.scss`)
- lrc.red: https://lrc.red/llms.txt, https://lrc.red/stats.json
- Enhanced LRC (A2 word tags): https://en.wikipedia.org/wiki/LRC_(file_format)
