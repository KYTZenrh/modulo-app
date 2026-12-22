package dev.modulo.app.lyrics

import dev.modulo.app.BuildConfig
import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.obj
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Bridge method `lyrics.lrclib`: the built-in lyrics view's only network path.
 *
 * Why native: the host page runs with CSP `connect-src 'none'`, so it cannot fetch. Rather than
 * loosening the CSP, native performs exactly one kind of request: GET on the fixed host lrclib.net,
 * for the read-only API paths `/api/get`, `/api/search` and `/api/get/<id>`. No cookies, no
 * redirects followed, 15 s timeout, 2 MB cap. HTTP errors are returned as a status (the UI decides
 * what "not found" or "rate limited" means), only transport failures reject.
 */
object LrcLib {
    const val BASE = "https://lrclib.net"
    const val HOST = "lrclib.net"
    const val MAX_BYTES = 2 * 1024 * 1024

    private val QUERY_PATH = Regex("""^/api/(get|search)(\?[^#]*)?$""")
    private val ID_PATH = Regex("""^/api/get/\d+$""")

    /** True for the allowed lrclib API paths. Pure; unit-tested. Control characters and huge paths are rejected. */
    fun validPath(path: String): Boolean =
        path.length <= 2048 && path.none { it.code < 0x20 || it.code == 0x7f || it == '\\' } &&
            (QUERY_PATH.matches(path) || ID_PATH.matches(path))

    /** Seconds from a Retry-After header (delta-seconds or HTTP-date), or null. Pure; unit-tested. */
    fun parseRetryAfter(value: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val v = value?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        v.toLongOrNull()?.let { return it.coerceAtLeast(0) }
        val date = runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(v)
        }.getOrNull() ?: return null
        return ((date.time - nowMs + 999) / 1000).coerceAtLeast(0)
    }

    suspend fun fetch(http: OkHttpClient, path: String): JsonObject {
        require(validPath(path)) { "lyrics.lrclib: path not allowed" }
        val url = "$BASE$path".toHttpUrlOrNull() ?: throw IllegalArgumentException("lyrics.lrclib: bad path")
        require(url.isHttps && url.host == HOST) { "lyrics.lrclib: bad path" }
        return withContext(Dispatchers.IO) {
            val client = http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
                .callTimeout(15, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(url).get()
                .header("User-Agent", "Modulo/${BuildConfig.VERSION_NAME} (personal music player)")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { r ->
                val bytes = r.body.byteStream().use { AddonManager.readCapped(it, MAX_BYTES + 1) }
                if (bytes.size > MAX_BYTES) throw IOException("lyrics.lrclib: response larger than ${MAX_BYTES / 1024 / 1024} MB")
                obj(
                    "status" to r.code,
                    "body" to bytes.takeIf { it.isNotEmpty() }?.decodeToString(),
                    "retryAfter" to if (r.code == 429) parseRetryAfter(r.header("Retry-After")) else null,
                )
            }
        }
    }
}
