# Phase 1 – Playback spike report

Date: 2026-11-12. Status: **built and measured on a Windows PC. Playback on the S24 Ultra is NOT tested** (device not connected yet).

## 1. Toolchain installed (user profile only)

| Component | Version | Location | Verification |
|---|---|---|---|
| Eclipse Temurin JDK | 17.0.21+9 | `%LOCALAPPDATA%\Programs\Temurin\jdk-17.0.21+9` | SHA-256 from Adoptium API: `98518ecf…f84b` ✔ |
| Android cmdline-tools | 23.0 (build 16111833) | `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest` | SHA-1 from Google `repository2-3.xml`: `57d04f2d…5f60` ✔ |
| platform-tools (adb) | 37.0.1 | `…\Sdk\platform-tools` | checked by `android sdk` installer |
| build-tools | 35.0.0, 36.1.0 | `…\Sdk\build-tools` | checked by installer |
| platforms | android-35, android-36, android-37.0 | `…\Sdk\platforms` | checked by installer |
| Gradle | 9.9.1 | `%LOCALAPPDATA%\Programs\Gradle\gradle-9.9.1` (+ wrapper pinned with `distributionSha256Sum`) | SHA-256 from services.gradle.org: `d8a18a7a…a228` ✔ |
| Emulator + system image | see §6 | `…\Sdk\emulator`, `…\Sdk\system-images\android-34` | checked by installer |

User environment variables set (user scope, not system): `JAVA_HOME`, `ANDROID_HOME`, and `PATH` += JDK `bin`, `platform-tools`, `cmdline-tools\latest\bin`. Downloads cached in `%LOCALAPPDATA%\Modulo-downloads`.

Deviations from the approved list, each needed by current libraries:
- **android-36 and android-37.0 platforms** are installed in addition to 35. Media3 1.11.1 declares `minCompileSdk=36`, and InnerTubeX 0.11.6, QuackJS 0.1.4 and OkHttp 5.5.1 declare 37. This is **compileSdk only**: `targetSdk = 35`, `minSdk = 26`.
- `sdkmanager` is now a shim over a new `android sdk` CLI. `--licenses` printed "no longer needed", and the new CLI installed packages without a separate license prompt.

## 2. Candidates – evidence

Data gathered 2026-11-12 from GitHub API and shallow clones of each repo.

| | (a) SimpMusic code | (b) NewPipeExtractor | (c) own minimal client | (d) **InnerTubeX** *(found during research)* |
|---|---|---|---|---|
| License (repo LICENSE file) | GPL-3.0 (app and `maxrave-dev/core` submodule; texts byte-identical to GPL-3.0) | GPL-3.0 | ours (GPL-3.0) | GPL-3.0; its QuackJS dependency is GPL-3.0 too |
| Shape | App (KMP, Android + desktop); YouTube code is in a git submodule, coupled to the app's data layer | Library (JitPack) | ~150 lines | Library (JitPack), KMP Android/JVM/iOS |
| Last push / releases | 2026-11-12; v2.5.0 2026-11-01, v2.4.0 10-25, v2.3.0 10-10 | 2026-11-11; v0.27.1 11-10, v0.27.0 11-07, **v0.26.5 08-15** (12-week gap) | – | 2026-11-10; v0.11.6 11-07, v0.11.5 11-06, v0.11.3 11-05, v0.11.2 10-22 … (created 2026-08-21) |
| How it gets audio URLs | WEB_REMIX for metadata, then **NewPipeExtractor** (pinned v0.26.1, plus its own fork `BravePipeExtractor`) for streams | **One client: VISIONOS**, no PO token. `setPoTokenProvider()` is a no-op "until SABR support is added" (YoutubeStreamExtractor.java javadoc) | One client: VISIONOS | Catalog of ~45 client profiles with lifecycle (STABLE/EXPERIMENTAL/BROKEN), priorities and dated evidence notes; health-scored fallback; PO-token provider interface (web BotGuard, webpage attestation, DroidGuard, iOS, external); SABR/UMP streaming; Kotlin-only cipher/n solver |
| Fallback chain | Whatever NewPipe does (none) | None inside the library | None | Yes: content-aware, excludes clients that failed recently |
| Users | ~13k stars, one app | NewPipe, SimpMusic, others | – | Metrolist (~14k stars) plus 17 other apps listed in its README |
| Bus factor / risk | One maintainer | Established team | Us | **Young (3 months), 29 stars**, small org |

Other sources:
- yt-dlp PO Token Guide (wiki, last edited **2026-07-12**): web/web_safari/mweb/web_music need a GVS PO token (web_safari's HLS formats do not); `tv`, `web_embedded` and `android_vr` are "not required"; it warns of 403s and possible account/IP blocks without tokens.
- InnerTubeX's catalog (evidence dated Aug–Oct 2026) marks `ANDROID_VR_1_65_10` as **BROKEN**, noting that segments past ~30 s are refused. SimpMusic's source comments, measured 2026-10-01, say the same for live streams. **The yt-dlp guide is already out of date on android_vr.** This is why the phase 2 design must not hard-code one source's claims.
- I did not find the "androidSdkless" client from your prompt in any of these four codebases. InnerTubeX/NewPipe Android profiles still send `androidSdkVersion`, and the profiles that do are currently marked BROKEN or EXPERIMENTAL. **Unverified; I need the library name to check it.**

## 3. Measurements (this PC, Wi-Fi/Ethernet of this machine, NOT the phone)

`gradlew :source-youtube:run --args="<ids>"` resolves each track with each strategy in isolation, then fetches 256 KiB from the start and from the middle of the file with the returned headers.

| Track | innertubex | newpipe | minimal-visionos |
|---|---|---|---|
| dQw4w9WgXcQ | OK 1434 ms (first call, cold), 206/206 | OK 1263 ms, 206 | OK 213 ms, 206/206 |
| kJQP7kiw5Fk | OK 132 ms, 206/206 | OK 1365 ms, 206 | OK 197 ms, 206/206 |
| 9bZkp7q19f0 | OK 106 ms, 206/206 | OK 1279 ms, 206 | OK 162 ms, 206/206 |
| fJ9rUzIMcZQ | OK 161 ms, 206/206 | OK 1357 ms, 206 | OK 187 ms, 206/206 |

(The newpipe mid-file check was skipped because NewPipe doesn't expose content length on this path.) Tracks are 4 popular music videos chosen by me, **not your fail list**.

**Key finding:** all three paths currently land on the **same client, VISIONOS** (InnerTubeX reports `profile=VISIONOS_0_1__nopo`). They aren't independent today. If YouTube breaks VISIONOS, all three fail at once. InnerTubeX's other clients were all skipped, with the reason "GVS PO-token provider unavailable". Real diversity therefore needs an on-device PO-token provider, which is requirement 3 and phase 2 work.

Problems hit and fixed during the spike:
1. InnerTubeX failed 4/4 because my ktor client lacked JSON ContentNegotiation and gzip. Fixed by copying Metrolist's configuration.
2. InnerTubeX then returned SABR-only streams. Fixed with `ContentHints.withStreamCapabilities(allowSabr = false, allowHls = false)`, as Metrolist does.

## 4. Recommendation

Not exactly any of (a)/(b)/(c). **I need your approval before phase 2 builds on it.**

- **Architecture stays as specified:** our own `MusicSource` interface and our own ordered strategy chain, with diagnostics and harness. (Started: `source-api`, with 6 unit tests on fake 403/timeout/failure strategies.)
- **Primary engine: InnerTubeX** behind that interface. It is the only candidate that already models client types, PO-token requirements, SABR, client health and dated evidence, and it ships fixes weekly. Its `TokenProvider` interface is where our on-device WebView PO-token generator plugs in. Metrolist has a GPL-3.0 reference implementation (`PoTokenWebView`).
- **Secondary engine: NewPipeExtractor**, kept as a separate strategy because it is an independent codebase from an established team. Today it is not independent at the client level (both use VISIONOS).
- **Own minimal client:** keep it as a fast, dependency-free strategy and canary. It costs ~150 lines and is the fastest today. Once YouTube requires cipher/n-transform or PO tokens for its client, it stops working, and that is acceptable for a canary.
- **Don't reuse SimpMusic code:** its stream resolution *is* NewPipeExtractor (pinned older version plus its own fork) underneath app-coupled KMP code. Option (a) collapses into (b) with extra coupling and no extra resilience.

Risks of this choice: InnerTubeX is 3 months old with a small team. Mitigations: it sits behind our interface, versions are pinned, the code is GPL so we can vendor it if it's abandoned, and NewPipe stays as a second engine. It also forces compileSdk 37 and adds JitPack as a dependency source.

## 5. App spike (built, not run on a device)

- `:app`: Media3 `MediaSessionService` with ExoPlayer and OkHttp data source. Tracks are queued as `modulo://youtube/<id>?s=<strategy>` and resolved lazily through `ResolvingDataSource` on the loader thread. On HTTP 403 during playback it drops the cached URL and re-resolves once, keeping the position (a first version of requirement 2; P2 is measured in phase 2). The media notification and background playback come from Media3's session service.
- Spike screen: video ID or URL field, strategy picker (auto, innertubex, newpipe, minimal-visionos), Play, Pause/Resume, Stop and Copy log. The log shows each resolve attempt, the player state, and **time-to-first-audio** from the Play tap to first `isPlaying=true`. Everything also goes to logcat under tag `Modulo`.
- APK: `app/build/outputs/apk/debug/app-debug.apk`, ~11 MB, `dev.modulo.app`, targetSdk 35, compileSdk 37.

## 6. What was tested and how

- ✔ `gradlew test`: 6/6 unit tests pass (strategy chain: first-success, 403 fall-through, timeout, all-fail report, strategy filter, failure classification).
- ✔ JVM probe from this PC: 12/12 resolves OK, all media range requests HTTP 206.
- ✔ `assembleDebug` builds. `aapt2 dump badging` confirms package and SDK levels.
- ✖ **Not tested:** anything on the S24 Ultra (install, playback, TTFA, background playback, notification). See §7 for emulator results.
- ✖ Not tested: your fail-list tracks, region-restricted, age-restricted or "music-only" (ATV) tracks, or URL expiry mid-track.

## 7. Emulator (supplementary, not a substitute for the device)

Android 14 (API 34) x86_64 emulator image (AOSP `default`, no Google Play services), WHPX acceleration, host network.
Driven through the real UI code path: an automation intent fills the same field and picker and presses the same Play button.
`adb shell am start -n dev.modulo.app/.SpikeActivity --es videoId <id> --es strategy <id> --ez autoplay true`.
The app was force-stopped before each strategy, so its first track includes a cold process start.
Raw log: `docs/phase1-emulator-log.txt`.

| Strategy | dQw4w9WgXcQ (cold) | kJQP7kiw5Fk | 9bZkp7q19f0 | fJ9rUzIMcZQ |
|---|---|---|---|---|
| innertubex | 3715 ms | 1647 ms | 1082 ms | 721 ms |
| newpipe | 5261 ms | 3143 ms | 2593 ms | 2400 ms |
| minimal-visionos | 3032 ms | 1611 ms | 711 ms | 2107 ms |

The numbers are time-to-first-audio: Play tap to first `isPlaying=true`.
- 12/12 played. In a separate manual run (strategy auto, which resolved via innertubex), playback was still advancing at 32.9 s (`dumpsys media_session`: PLAYING, position=32934). The Media3 MediaStyle notification was present (`dumpsys notification`).
- Emulator numbers are **not** acceptance numbers: they come from a different network path, a virtual CPU and no Play services. P1 must be measured on the S24 Ultra.
- Not tested on the emulator: screen-off or 30-minute background playback (G1), mid-track URL expiry (P2), audio-focus behavior.
