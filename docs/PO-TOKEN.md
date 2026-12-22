# On-device PO tokens (requirement 3)

## Why
YouTube requires a "Proof of Origin" (PO) token for streaming (GVS) and/or player requests from
several clients (web, mweb, WEB_REMIX…). Without it those clients' URLs return HTTP 403 or the client
is unusable. InnerTubeX's client catalog encodes which client needs which token. On 2026-11-12/13,
strategy 1 (`itx-direct`) worked without tokens via the VISIONOS client; the token-backed strategy 2
(`itx-direct-pot`) exists so that playback survives when that client breaks, using **different** clients
(it explicitly excludes VISIONOS).

## How it works
1. InnerTubeX asks our `TokenProvider` (`MinterTokenProvider` → `PoTokenClient`) for tokens when it
   selects a client that needs them, passing the video id and the session's `visitorData`.
2. `PoTokenClient` (main process) binds `PoTokenService`, which runs in its own process `:potoken`,
   and sends `MINT(videoId, visitorData)` over a `Messenger`.
3. If no BotGuard session exists, or it expired, or the visitorData changed, `PoTokenService` creates
   one:
   - A hidden WebView (network loads blocked) loads `po_token.html` with base URL
     `https://www.youtube.com`.
   - Natively, `POST https://www.youtube.com/api/jnn/v1/Create` returns Google's BotGuard challenge:
     an interpreter script plus a program. The page runs it and produces a BotGuard response.
   - Natively, `POST …/jnn/v1/GenerateIT` returns an integrity token and its lifetime.
   - The page creates a *minter* from the integrity token.
   - The first token minted is the **session token**, bound to visitorData and used for the player
     request.
4. Each request then mints a **content token** bound to the video id, used for the stream URLs (GVS).
   Measured on the emulator: first session about 1.8–1.9 s, later mints about 0.35–0.4 s.
5. Tokens are never logged or written to disk (diagnostics only record "minted", timings and errors).

Code: `app/.../potoken/BotGuard.kt`, `PoTokenService.kt`, `PoTokenClient.kt`; page
`assets/po_token.html` (adapted from NewPipe/Metrolist, GPL-3.0).

## How it can fail (and what happens)

| Failure | Symptom | Handling |
|---|---|---|
| Google changes BotGuard / jnn endpoints | `Create`/`GenerateIT` HTTP error, or JS error during init | session creation fails → logged (`POTOKEN mint_failed`) → strategy 2 fails over to strategies 3-4; new attempts at most once a minute (backoff) |
| Android System WebView too old / broken | init JS error | same as above |
| Renderer killed (memory) | "renderer gone" | session dropped, recreated on next request |
| WebView hangs | no reply within 25 s | main process kills `:potoken`, logs `timeout_killed`; next request starts a fresh process |
| Token rejected by YouTube | HTTP 403 with a token present | diagnostics show `client=… poToken=true 403`; chain moves on; consecutive failures demote the strategy |
| Rate limiting / IP flagged | 403/429 across clients | visible in diagnostics; not preventable by the app (no account used) |
| Android-type clients (DroidGuard) | – | not supported: WebView produces web (BotGuard) tokens only; only used with web clients |

## SABR
Some clients deliver audio only via SABR (a stateful protocol). Strategy `itx-sabr-pot` (off by
default) plays SABR through a custom Media3 data source (`SabrReader`). Measured on the emulator on
2026-11-13: playback starts (4.5 s to first audio), then after about 60 s the server answers "SABR stream
protection requires attestation". InnerTubeX did not call our token supplier in that path. So SABR is
**not reliable** and stays disabled. Diagnostics classify the failure; the chain does not depend on it.
