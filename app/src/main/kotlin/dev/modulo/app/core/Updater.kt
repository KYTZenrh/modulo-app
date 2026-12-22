package dev.modulo.app.core

import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * App updates from the project's GitHub releases: [latestUrl] is the "latest release" API address.
 * Only downloads; Android's own installer asks the user and refuses an APK that is not signed with
 * the same key as this app. Blocking calls: use an IO thread.
 */
class Updater(http: OkHttpClient, private val latestUrl: String, private val allowHttp: Boolean = false) {
    class Release(val version: String, val notes: String, val url: String, val sha256: String?)

    // The APK link redirects to GitHub's file host; never down to plain http.
    private val http = http.newBuilder().followSslRedirects(false).build()

    /** The newest release, or null when there is none yet (or it has no APK). */
    fun latest(): Release? = get(latestUrl) { r ->
        if (r.code == 404) return@get null
        if (!r.isSuccessful) throw IOException("GitHub answered ${r.code}")
        parse(JSON.parseToJsonElement(r.peekBody(1L shl 20).string()) as JsonObject)
    }

    fun download(release: Release, dir: File): File {
        require(allowHttp || release.url.startsWith("https://")) { "Update link is not https" }
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".apk") }?.forEach { it.delete() }
        val out = File(dir, "Modulo-${release.version}.apk")
        val sha = MessageDigest.getInstance("SHA-256")
        get(release.url) { r ->
            if (!r.isSuccessful) throw IOException("Download failed (${r.code})")
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var total = 0L
                val body = r.body.byteStream()
                while (true) {
                    val n = body.read(buf); if (n < 0) break
                    total += n; if (total > MAX_BYTES) throw IOException("Update is too large")
                    sha.update(buf, 0, n); o.write(buf, 0, n)
                }
            }
        }
        val got = sha.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256 != null && got != release.sha256) { out.delete(); throw IOException("The download is damaged. Try again.") }
        return out
    }

    private fun <T> get(url: String, use: (okhttp3.Response) -> T): T =
        http.newCall(Request.Builder().url(url).header("User-Agent", "Modulo").build()).execute().use(use)

    companion object {
        private const val MAX_BYTES = 200L * 1024 * 1024

        fun parse(j: JsonObject): Release? {
            val version = j["tag_name"].str()?.removePrefix("v")?.takeIf { Regex("""\d+(\.\d+){1,3}""").matches(it) } ?: return null
            val apk = j["assets"].arr().filterIsInstance<JsonObject>().firstOrNull { it["name"].str()?.endsWith(".apk") == true } ?: return null
            return Release(version, j["body"].str().orEmpty().take(4000), apk["browser_download_url"].str() ?: return null,
                apk["digest"].str()?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase())
        }

        /** Numeric: 0.10.0 is newer than 0.9.1. */
        fun newer(a: String, than: String): Boolean {
            fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
            val x = parts(a); val y = parts(than)
            for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }
    }
}
