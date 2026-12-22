package dev.modulo.app.lyrics

import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.JSON
import dev.modulo.app.core.arr
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Bridge method `lyrics.youtube {videoId}`: YouTube Music's own lyrics for a video, the second
 * lyrics source after LRCLIB. Two InnerTube calls on the fixed host music.youtube.com:
 *  1. `next` (WEB_REMIX) -> the lyrics tab's browseId ("MPLY...");
 *  2. `browse` with that id. ANDROID_MUSIC sometimes returns `timedLyricsData` with per-line
 *     `cueRange` start/end ms; otherwise only plain text (licensed from LyricFind/Musixmatch).
 * Observed 2026-11-14 from a desktop: plain text for 15/15 popular videos; timed lines only
 * sporadically (1 of ~35 requests). YouTube changes this often: re-check before relying on it.
 * No cookies, no account, no redirects, 15 s timeout, 2 MB cap.
 * Returns {kind: "timed"|"plain"|"none", lines: [{text, start, end}], text, source}.
 */
object YtMusicLyrics {
    const val HOST = "music.youtube.com"
    private const val MAX_BYTES = 2 * 1024 * 1024
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val BROWSE_ID = Regex("^MPLY[A-Za-z0-9_-]{4,64}$")
    internal const val WEB_VERSION = "1.20251103.01.00"
    private const val ANDROID_VERSION = "8.44.54"

    fun validVideoId(id: String) = VIDEO_ID.matches(id)

    /** First lyrics browseId found anywhere in a `next` response. Pure; unit-tested. */
    fun findBrowseId(e: JsonElement?): String? {
        when (e) {
            is JsonObject -> {
                e["browseId"].str()?.takeIf { BROWSE_ID.matches(it) }?.let { return it }
                for (v in e.values) findBrowseId(v)?.let { return it }
            }
            is kotlinx.serialization.json.JsonArray -> for (v in e) findBrowseId(v)?.let { return it }
            else -> {}
        }
        return null
    }

    internal fun findKey(e: JsonElement?, key: String): JsonElement? {
        when (e) {
            is JsonObject -> { e[key]?.let { return it }; for (v in e.values) findKey(v, key)?.let { return it } }
            is kotlinx.serialization.json.JsonArray -> for (v in e) findKey(v, key)?.let { return it }
            else -> {}
        }
        return null
    }

    /**
     * Lyrics from a `browse` response. Timed when every line has a cueRange with sane ms values,
     * else plain text from timedLyricsData lines or musicDescriptionShelfRenderer. Pure; unit-tested.
     */
    fun parseBrowse(root: JsonElement?): JsonObject {
        val timed = findKey(root, "timedLyricsData").arr()
        val source = findKey(findKey(root, "footer"), "text").str()   // e.g. "Source: Musixmatch"
        if (timed.isNotEmpty()) {
            val lines = timed.mapNotNull { l ->
                val text = l["lyricLine"].str() ?: return@mapNotNull null
                val cue = l["cueRange"]
                Triple(text, cue["startTimeMilliseconds"].num(), cue["endTimeMilliseconds"].num())
            }
            val ok = lines.isNotEmpty() && lines.all { (_, s, e) -> s != null && e != null && s >= 0 && e >= s && e < 6 * 3600_000 }
            if (ok) return obj("kind" to "timed", "lines" to lines.map { (t, s, e) -> obj("text" to t, "start" to s, "end" to e) }, "source" to source)
            val text = lines.joinToString("\n") { it.first }
            if (text.isNotBlank()) return obj("kind" to "plain", "text" to text, "source" to source)
        }
        val shelf = findKey(root, "musicDescriptionShelfRenderer")
        val text = findKey(shelf?.let { it["description"] }, "runs").arr().joinToString("") { it["text"].str().orEmpty() }
        if (text.isNotBlank()) return obj("kind" to "plain", "text" to text, "source" to source)
        return obj("kind" to "none")
    }

    private fun JsonElement?.num(): Long? = (this as? JsonPrimitive)?.let { it.str()?.toLongOrNull() ?: it.long() }

    internal fun client(name: String, version: String): JsonObject = if (name == "WEB_REMIX")
        obj("clientName" to name, "clientVersion" to version, "hl" to "en", "gl" to "US")
    else obj("clientName" to name, "clientVersion" to version, "hl" to "en", "gl" to "US", "osName" to "Android", "osVersion" to "14", "androidSdkVersion" to 34)

    internal fun post(http: OkHttpClient, endpoint: String, body: JsonObject, ua: String): JsonElement {
        val req = Request.Builder().url("https://$HOST/youtubei/v1/$endpoint?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", ua).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("lyrics.youtube: HTTP ${r.code}")
            val bytes = r.body.byteStream().use { AddonManager.readCapped(it, MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) throw IOException("lyrics.youtube: response too large")
            return JSON.parseToJsonElement(bytes.decodeToString())
        }
    }

    suspend fun fetch(http: OkHttpClient, videoId: String): JsonObject {
        require(validVideoId(videoId)) { "lyrics.youtube: bad videoId" }
        return withContext(Dispatchers.IO) {
            val c = http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
                .callTimeout(15, TimeUnit.SECONDS).build()
            val webUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"
            val next = post(c, "next", obj("videoId" to videoId, "context" to obj("client" to client("WEB_REMIX", WEB_VERSION))), webUa)
            val bid = findBrowseId(next) ?: return@withContext obj("kind" to "none")
            val android = runCatching {
                parseBrowse(post(c, "browse", obj("browseId" to bid, "context" to obj("client" to client("ANDROID_MUSIC", ANDROID_VERSION))),
                    "com.google.android.apps.youtube.music/$ANDROID_VERSION (Linux; U; Android 14) gzip"))
            }.getOrNull()
            if (android != null && android["kind"].str() != "none") return@withContext android
            parseBrowse(post(c, "browse", obj("browseId" to bid, "context" to obj("client" to client("WEB_REMIX", WEB_VERSION))), webUa))
        }
    }
}
