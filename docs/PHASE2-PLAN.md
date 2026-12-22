# Phase 2 plan – Playback core (draft for approval)

Scope: requirements 1–6 of "Playback reliability" and acceptance criteria P1–P3. No web UI work. Phase 3 replaces the spike screen.
Engine decision (approved 2026-11-12): InnerTubeX main, NewPipeExtractor second, minimal client as backup, no SimpMusic code, everything behind `MusicSource`, versions pinned.

## 0. Groundwork
- **Pinning:** keep exact versions in `libs.versions.toml`, and add **Gradle dependency verification** (`gradle/verification-metadata.xml` with SHA-256 for every artifact, JitPack ones included). A JitPack rebuild or re-tag then fails the build instead of silently changing code.
- **Update procedure:** read InnerTubeX's CHANGELOG, run the harness on the fail list, and update only if the result is no worse.
- **Module layout:** `source-api` (pure Kotlin, tested on the JVM), `source-youtube` (JVM, plus an Android-only `potoken` piece in `app`), `app` (service, diagnostics, harness).

## 1. Strategy chain (req. 1)
Ordered, data-driven list. Each entry has an id, an engine, its options and a time budget.

| # | Strategy | What it is | Budget |
|---|---|---|---|
| 1 | `itx-direct` | InnerTubeX automatic client choice, direct (progressive) URLs, no PO token | 2.5 s |
| 2 | `itx-direct-pot` | Same, with our on-device PO-token provider. This unlocks the clients InnerTubeX skips today ("GVS PO-token provider unavailable"): WEB_REMIX, MWEB, TVHTML5_SIMPLY… | 4 s (first mint is slower) |
| 3 | `newpipe` | NewPipeExtractor (independent code; same VISIONOS client today) | 3 s |
| 4 | `minimal-visionos` | Own client (backup and early warning) | 1.5 s |
| 5 | `itx-sabr-pot` | SABR transport through a custom Media3 DataSource (§4). Off by default until it passes the harness | 5 s |

- Chain rules: on resolve error, a classified 403, unplayable, or a timeout, go to the next entry for the same track. The user sees an error only after the last entry fails, and the error lists every attempt (P3).
- **Health:** each strategy keeps a rolling success rate (persisted). A strategy that fails 3 times in a row is moved to the end of the list for 10 minutes, so one broken client doesn't add seconds to every track. InnerTubeX's own per-client health monitor stays on inside strategies 1, 2 and 5.
- **"Plays and then stops" check (new, from the sdkless and soak findings):** right after audio starts, a background **canary range request** fetches ~64 KiB at ~60% and ~95% of the file. A 403 there triggers a pre-emptive switch to the next strategy, keeping the position, before playback reaches the dead region. This costs about 2×64 KiB per track and no time-to-first-audio.

## 2. Mid-playback recovery and expiry (req. 2, P2)
- Tracks stay as `modulo://youtube/<id>` in the queue, and the real URL is resolved lazily in `ResolvingDataSource` (already true in the spike).
- **On an HTTP 403/410 from googlevideo while playing:** invalidate the cached URL, then re-resolve **the same strategy first** (most mid-track 403s are expiry), then the next ones. Resume with ExoPlayer's position preserved. Retry limit: 2 per track per strategy.
- **Proactive:** if the URL's `expire` timestamp is less than 10 minutes away when the user resumes after a long pause, re-resolve before the next read.
- **P2 test hook:** a debug-build button "Force URL expiry" swaps the cached URL for the same URL with a tampered signature parameter. I expect googlevideo to reject that with 403; this is not yet verified and will be checked first in step 2. It measures time from the 403 to audio resuming, with the target under 3 s. It's a real control in debug builds and absent from release builds.

## 3. On-device PO token (req. 3)
**How it works** (design follows NewPipe's and Metrolist's GPL-3.0 `PoTokenWebView`; we write our own copy and credit them):
1. A hidden WebView loads a tiny local HTML page with base URL `https://www.youtube.com`, so requests count as same-origin.
2. It POSTs `www.youtube.com/api/jnn/v1/Create`, which returns Google's **BotGuard** challenge: an obfuscated JS interpreter plus a program. The WebView runs it.
3. The BotGuard output goes to `…/jnn/v1/GenerateIT`, which returns an integrity token and a TTL.
4. A "minter" function created inside the WebView turns an identifier into a PO token. The identifier is `visitorData` for the session-bound player token, or the video ID for the content-bound GVS token, as InnerTubeX's `PoTokenRule` says per client.
5. Tokens are cached until the integrity TTL ends (hours). Minting a content token per video is local and fast after init.

**Sandbox and isolation** (this is remotely fetched code that we execute, so it gets the strongest box):
- The WebView runs in its **own app process** (`android:process=":potoken"`, bound service, AIDL with three calls). A BotGuard hang, renderer crash or memory blow-up can't stall or kill playback.
- The WebView has its own data directory (`setDataDirectorySuffix`) and no cookies shared with the phase-3 UI WebView. Its JS interface exposes only the callbacks it needs, no file or content access, and `shouldOverrideUrlLoading` denies all navigation. Android 8+ already runs the WebView renderer in an isolated sandboxed process.
- Timeouts: 10 s for init and 3 s per mint. On a timeout we kill the `:potoken` process and recreate it on the next attempt. Strategies without a PO token keep working meanwhile.

**How it can fail** (documented in `docs/PO-TOKEN.md`):
- Google changes BotGuard or the jnn endpoints: init error, classified and logged, PO strategies skipped.
- The WebView or Chrome version is too old.
- The integrity token is rejected, giving 403s with a token. Diagnostics then show `client=X, pot=yes, 403`.
- Rate limits or the account/IP blocking the yt-dlp guide warns about. Mitigations: no Google account, token reuse within its TTL, at most one init per 10 minutes, and backoff on errors.
- Does a WebView BotGuard token satisfy GVS for *Android-type* clients? **Unknown.** Those need DroidGuard, which we can't run. We use web tokens only with web clients, as InnerTubeX's catalog maps them.

## 4. SABR-only clients
- **Problem:** some clients (web/WEB_REMIX today, per the yt-dlp guide and InnerTubeX's catalog) return only SABR. That's a stateful POST/UMP protocol, not a URL ExoPlayer can GET.
- **Plan:** InnerTubeX implements the protocol (`SabrAudioStream.chunks(): Flow<SabrChunk>`, seekable segmented source). We write a Media3 `DataSource` (`SabrDataSource`) that opens a SABR session at a byte or time position, feeds UMP media chunks to ExoPlayer as a plain WebM/MP4 stream, and reopens at a new position on seek.
- **Risk is high:** Metrolist, the main InnerTubeX consumer, does *not* play SABR ("SABR is not supported by this playback engine"), so we would be among the first. It ships as strategy 5, **disabled by default**, enabled only after it passes the harness on your fail list (full-length plus seeks). If it isn't reliable by the end of phase 2, it stays off and I'll report why. That decision isn't silent.

## 5. Failure classification and diagnostics (req. 4, P3)
- **Classes:** `FORBIDDEN_403`, `UNAVAILABLE` (region/removed/private), `AGE_OR_SIGN_IN` (age gate, bot check, premium), `NETWORK`, `TIMEOUT`, `DECODE` (Media3 `ERROR_CODE_DECODING_*` / `PARSING_*`), `PARSE` (YouTube response changed), `UNKNOWN`.
- **Each record holds:** video ID, strategy, InnerTubeX client/profile, PO token used (yes/no), HTTP status, class, message, phase (resolve / start / mid-track), position, timestamp, app version, network type (Wi-Fi/cellular).
- **Never stored:** signed URLs, visitorData, PO tokens. URLs are redacted to the host.
- **Storage:** an append-only JSON-lines file in app-private storage, rotated at 5 MB.
- **Diagnostics screen** (native for now, moves into the web UI in phase 3): filter by track, strategy or class; **Export** as `.json` through the Android share sheet; **Clear**.
- **When everything fails:** the user sees "Couldn't play <title>: <short cause>" with a "Details" link to that track's diagnostics. A failure is never silent.

## 6. Test harness (req. 5, P1)
- In-app harness screen, also startable from adb: `am start … --es trackList <file>` or a pasted list of IDs.
- It runs tracks one after another through the **real** `PlaybackService` pipeline, with the volume muted by default.
- Per track it records: success, strategy that won, attempts, time-to-first-audio, canary results, optional **full-length mode** (plays to the end) and **seek mode** (jumps to 50% and 95%, then checks 10 s of playback).
- Output: summary (success %, median/p90 TTFA) plus per-track causes, saved as JSON and exportable.
- `tools/harness.sh` pulls the report over adb and prints the table, so Wi-Fi and mobile-data runs are separate reports.

## 7. Unit and integration tests (req. 6)
- `source-api` (JVM): chain ordering, 403 fall-through, timeout, all-fail report, health demotion, expiry re-resolve choosing the same strategy first. All use fake strategies.
- `ResolvingDataSource` and recovery logic: JVM tests with OkHttp `MockWebServer` serving 206, then 403 at a byte offset, then 206 after re-resolve. They assert the position is kept and re-resolves are counted.
- Classification: table tests from real error strings collected by the harness.
- Live tests (network, opt-in, not in normal `test`): the probe and harness.

## 8. Order of work and checkpoints
1. Groundwork: verification metadata, chain v2 with health, classification v2, diagnostics store and screen.
2. Recovery: 403 re-resolve, expiry, the force-expiry hook, P2 measurement on the S24 Ultra.
3. Harness and canary checks, then a first P1 run on your fail list over Wi-Fi and mobile data. **Checkpoint report.**
4. `:potoken` process and `itx-direct-pot`, with the harness re-run. **Checkpoint report.**
5. SABR DataSource behind a flag, harness full-length plus seeks.
6. Phase 2 report: P1–P3 numbers per network, per-track causes for anything under target, and what's not done.

## 9. Open points for you
- **Fail list:** I need the track IDs (or URLs) and the SimpMusic error text.
- **P1 network:** P1 says Wi-Fi. I'll report mobile data too, but should mobile data have its own target?
- **Harness audio:** OK to keep the phone muted (media volume 0) during harness runs?
