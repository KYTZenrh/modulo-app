package dev.modulo.source

/**
 * Derives list-size and large artwork URLs from an image URL a source returned.
 *
 * Why: the catalog often hands back small images (YouTube Music album art at `=w60-h60`, avatars at
 * `=s88`), which look blurry on the now-playing screen and the notification, while video thumbnails
 * such as `hqdefault.jpg` carry black letterbox bars that look wrong in square list tiles.
 * Both CDNs can serve other sizes of the same image by URL, so no extra request is needed:
 *
 * - Google image CDNs (`*.googleusercontent.com`, `*.ggpht.com`): the size lives in the trailing
 *   `=…` parameter string (`=w60-h60-l90-rj`, `=s88-c-k-c0x00ffffff-no-rj`). Only the `w`/`h`/`s`
 *   tokens are rewritten; crop/format tokens are kept.
 * - `i.ytimg.com/vi/<id>/…`: list = `mqdefault.jpg` (320x180, 16:9, no bars),
 *   large = `maxresdefault.jpg` (1280x720; not every video has one, so callers keep a fallback).
 * - Anything else is returned unchanged.
 *
 * Pure string logic (no network) so it is unit-tested in source-api.
 */
object ArtworkUrls {
    const val LIST_PX = 544
    const val LARGE_PX = 1200

    /** URL suited to list rows / tiles (~300-544 px). Null in, null out. */
    fun list(url: String?): String? = url?.let { rewrite(it, large = false) }

    /** URL for the now-playing screen and notification (>= 1000 px where the host supports it). */
    fun large(url: String?): String? = url?.let { rewrite(it, large = true) }

    private val YTIMG = Regex("""^https?://i\d*\.ytimg\.com/(?:vi|vi_webp)/([A-Za-z0-9_-]{11})/[^/?#]+\.(?:jpg|webp)(?:[?#].*)?$""", RegexOption.IGNORE_CASE)

    private fun rewrite(raw: String, large: Boolean): String {
        val url = if (raw.startsWith("//")) "https:$raw" else raw
        YTIMG.matchEntire(url)?.let { m ->
            val id = m.groupValues[1]
            return "https://i.ytimg.com/vi/$id/${if (large) "maxresdefault" else "mqdefault"}.jpg"
        }
        if (isGoogleCdn(url)) return googleSized(url, if (large) LARGE_PX else LIST_PX) ?: url
        return url
    }

    private fun isGoogleCdn(url: String): Boolean {
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()
        return url.startsWith("https://", ignoreCase = true) &&
            (host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") || host == "ggpht.com" || host.endsWith(".ggpht.com"))
    }

    private val W = Regex("^w(\\d+)$"); private val H = Regex("^h(\\d+)$"); private val S = Regex("^s(\\d+)$")

    /**
     * Rewrites the size tokens of the `=…` parameter string in the last path segment so the longer
     * side becomes [px] (aspect ratio of an explicit w/h pair is kept). Returns null when the URL has
     * no parameter string, i.e. we don't know the format and leave it alone.
     */
    private fun googleSized(url: String, px: Int): String? {
        val cut = url.indexOfAny(charArrayOf('?', '#')).takeIf { it >= 0 } ?: url.length
        val path = url.substring(0, cut); val tail = url.substring(cut)
        val slash = path.lastIndexOf('/')
        val eq = path.indexOf('=', slash + 1)
        if (slash < 0 || eq < 0) return null
        val tokens = path.substring(eq + 1).split('-').filter { it.isNotEmpty() }
        val w = tokens.firstNotNullOfOrNull { W.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        val h = tokens.firstNotNullOfOrNull { H.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        val hasS = tokens.any { S.matches(it) }
        val rest = tokens.filterNot { W.matches(it) || H.matches(it) || S.matches(it) }
        val size = when {
            w != null && h != null && w > 0 && h > 0 && w != h ->
                if (w >= h) listOf("w$px", "h${(h.toLong() * px / w).toInt()}") else listOf("w${(w.toLong() * px / h).toInt()}", "h$px")
            w != null || h != null -> listOf("w$px", "h$px")
            hasS -> listOf("s$px")
            else -> listOf("w$px", "h$px")
        }
        return path.substring(0, eq + 1) + (size + rest).joinToString("-") + tail
    }
}
