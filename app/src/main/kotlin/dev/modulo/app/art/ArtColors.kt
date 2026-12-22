package dev.modulo.app.art

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.palette.graphics.Palette
import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.obj
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Bridge method `art.colors`: extracts a colour palette from cover art so the UI can tint itself.
 *
 * Why native: the host page's CSP has `connect-src 'none'`, and images loaded through `img-src`
 * are cross-origin, so canvas pixel reads would be blocked (tainted canvas). Native fetches the
 * image itself, but only from the same image hosts the CSP already allows the page to display,
 * so this adds no new destinations.
 *
 * Bounded work: 6 MB download cap, decoded with `inSampleSize` and scaled to <= 200 px, centre
 * square only (the part users actually see in square tiles). Results are cached (LRU, 64 entries)
 * by the requested URL because the UI asks again on every track change / screen visit.
 */
object ArtColors {
    const val MAX_BYTES = 6 * 1024 * 1024
    private const val TARGET_PX = 200
    private const val CACHE_SIZE = 64

    private val cache = object : LinkedHashMap<String, JsonObject>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JsonObject>?) = size > CACHE_SIZE
    }

    /** The image hosts of the WebView CSP `img-src` (see WebContent.IMG). Exact host or subdomain. */
    private val HOSTS = listOf("i.ytimg.com", "ytimg.com", "yt3.ggpht.com", "ggpht.com", "lh3.googleusercontent.com", "googleusercontent.com")

    /** True if [url] is https on one of the CSP image hosts. Pure; unit-tested. */
    fun allowed(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return allowed(u)
    }

    private fun allowed(u: HttpUrl): Boolean {
        if (!u.isHttps) return false
        val host = u.host.lowercase()
        return HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /**
     * Tries [url] then each of [candidates] in order; returns the palette of the first that downloads
     * and decodes. Every URL is validated up front (IllegalArgumentException -> "BadRequest").
     */
    suspend fun colors(http: OkHttpClient, url: String, candidates: List<String>): JsonObject {
        val all = (listOf(url) + candidates).distinct()
        all.forEach { require(allowed(it)) { "art.colors: only https image URLs on the YouTube/Google image hosts are allowed ($it)" } }
        synchronized(cache) { cache[url] }?.let { return it }
        return withContext(Dispatchers.IO) {
            val client = http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
                .callTimeout(20, TimeUnit.SECONDS).build()
            val errors = mutableListOf<String>()
            for (candidate in all) {
                val result = runCatching { extract(client, candidate) }
                result.getOrNull()?.let { r -> synchronized(cache) { cache[url] = r }; return@withContext r }
                errors += "${candidate.toHttpUrlOrNull()?.encodedPath ?: candidate}: ${result.exceptionOrNull()?.message}"
            }
            throw IOException("art.colors: no usable image (${errors.joinToString("; ")})")
        }
    }

    private fun extract(client: OkHttpClient, url: String): JsonObject {
        val bytes = download(client, url)
        val bmp = decodeSquare(bytes) ?: throw IOException("not a decodable image")
        val p = try { Palette.from(bmp).generate() } finally { bmp.recycle() }
        fun hex(s: Palette.Swatch?) = s?.rgb?.let { hex(it) }
        val dominant = p.dominantSwatch
        return obj(
            "url" to url,
            "dominant" to hex(dominant), "vibrant" to hex(p.vibrantSwatch), "darkVibrant" to hex(p.darkVibrantSwatch),
            "muted" to hex(p.mutedSwatch), "darkMuted" to hex(p.darkMutedSwatch), "lightVibrant" to hex(p.lightVibrantSwatch),
            "onDominant" to dominant?.rgb?.let { onColor(it) },
        )
    }

    /** GET with manual redirects (max 3) so every hop is re-checked against the host list. */
    private fun download(client: OkHttpClient, url: String): ByteArray {
        var target = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Bad URL")
        repeat(4) {
            require(allowed(target)) { "redirect to a host that is not allowed" }
            client.newCall(Request.Builder().url(target).header("Accept", "image/webp,image/jpeg,image/png,image/*").build()).execute().use { r ->
                if (r.isRedirect) {
                    target = r.header("Location")?.let { target.resolve(it) } ?: throw IOException("bad redirect")
                    return@repeat
                }
                // YouTube answers a missing maxresdefault with 404 + a grey placeholder image: never use that.
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val bytes = r.body.byteStream().use { AddonManager.readCapped(it, MAX_BYTES + 1) }
                if (bytes.size > MAX_BYTES) throw IOException("image larger than ${MAX_BYTES / 1024 / 1024} MB")
                return bytes
            }
        }
        throw IOException("too many redirects")
    }

    /** Decodes at a reduced size (power-of-two sampling), crops the centre square, scales to <= 200 px. */
    private fun decodeSquare(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, TARGET_PX)
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val side = minOf(full.width, full.height)
        val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
        if (square !== full) full.recycle()
        if (side <= TARGET_PX) return square
        return Bitmap.createScaledBitmap(square, TARGET_PX, TARGET_PX, true).also { if (it !== square) square.recycle() }
    }

    /** Largest power of two that keeps the shorter side >= [target]. Pure; unit-tested. */
    fun sampleSize(w: Int, h: Int, target: Int): Int {
        var s = 1
        while (minOf(w, h) / (s * 2) >= target) s *= 2
        return s
    }

    fun hex(rgb: Int) = "#%06x".format(rgb and 0xFFFFFF)

    /** "#ffffff" or "#000000", whichever has the higher WCAG contrast ratio against [rgb]. Pure; unit-tested. */
    fun onColor(rgb: Int): String {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        val l = 0.2126 * ch((rgb shr 16) and 0xFF) + 0.7152 * ch((rgb shr 8) and 0xFF) + 0.0722 * ch(rgb and 0xFF)
        val vsWhite = 1.05 / (l + 0.05)
        val vsBlack = (l + 0.05) / 0.05
        return if (vsWhite >= vsBlack) "#ffffff" else "#000000"
    }
}
