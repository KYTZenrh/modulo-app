package dev.modulo.app.lyrics

import dev.modulo.app.BuildConfig
import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.obj
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * An extra, anonymous word-sync lyrics source (found by reading SimpMusic 2.5.0, GPL-3.0; no code copied).
 * SimpMusic's own lyrics API is not used: it refuses other clients (HTTP 403, checked 2026-11-14).
 *
 * - `lyrics.betterlyrics`: GET https://lyrics-api.boidu.dev/getLyrics?s=&a=&d=. Returns `{ttml}` with word
 *   timing. Only songs already in its cache are served anonymously (else 401/404), and `d` (seconds)
 *   must match the cached entry exactly. The TTML carries Apple-Music-style metadata, so the data's
 *   licensing is unclear; it can be switched off in Settings (`lyricsBetter`).
 *
 * Same rules as [LrcLib]: fixed host, GET only, no cookies, no redirects, 15 s timeout, 2 MB cap,
 * inputs validated; HTTP errors resolve with their status.
 */
object LyricsSources {
    const val BETTER_HOST = "lyrics-api.boidu.dev"
    private const val MAX_BYTES = 2 * 1024 * 1024

    fun betterUrl(title: String, artist: String, durationSec: Int): HttpUrl {
        require(title.isNotBlank() && title.length <= 300) { "lyrics.betterlyrics: bad title" }
        require(artist.length <= 300) { "lyrics.betterlyrics: bad artist" }
        require(durationSec in 1..7200) { "lyrics.betterlyrics: bad duration" }
        return HttpUrl.Builder().scheme("https").host(BETTER_HOST).addPathSegment("getLyrics")
            .addQueryParameter("s", title).addQueryParameter("a", artist).addQueryParameter("d", durationSec.toString()).build()
    }

    suspend fun better(http: OkHttpClient, title: String, artist: String, durationSec: Int): JsonObject =
        get(http, betterUrl(title, artist, durationSec), BETTER_HOST)

    private suspend fun get(http: OkHttpClient, url: HttpUrl, host: String): JsonObject {
        require(url.isHttps && url.host == host)
        return withContext(Dispatchers.IO) {
            val client = http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
                .callTimeout(15, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(url).get()
                .header("User-Agent", "Modulo/${BuildConfig.VERSION_NAME} (personal music player)")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { r ->
                val bytes = r.body.byteStream().use { AddonManager.readCapped(it, MAX_BYTES + 1) }
                if (bytes.size > MAX_BYTES) throw IOException("lyrics: response larger than 2 MB")
                obj(
                    "status" to r.code,
                    "body" to bytes.takeIf { it.isNotEmpty() && r.code in 200..299 }?.decodeToString(),
                    "retryAfter" to if (r.code == 429) LrcLib.parseRetryAfter(r.header("Retry-After")) else null,
                )
            }
        }
    }
}
