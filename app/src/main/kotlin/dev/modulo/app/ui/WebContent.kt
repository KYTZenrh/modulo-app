package dev.modulo.app.ui

import android.content.Context
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.get
import dev.modulo.app.core.str
import java.io.ByteArrayInputStream

/**
 * Serves the UI from https://appassets.androidplatform.net with a Content-Security-Policy header on
 * every response. Only three path families exist:
 *   /assets/web/...      the host UI (trusted, ours)                       -> HOST_CSP
 *   /assets/runtime/...  the extension runtime page + API prelude          -> RUNTIME_CSP
 *   /app/<id>/...        files of an ENABLED custom-app add-on              -> per-app CSP (sandboxed iframe)
 * Nothing else (add-on data, settings, other files) is reachable from the WebView.
 */
object WebContent {
    const val ORIGIN = "https://appassets.androidplatform.net"
    const val HOST_URL = "$ORIGIN/assets/web/index.html"

    /** Images only from YouTube's image CDNs: themes/CSS cannot beacon data to arbitrary servers. */
    private const val IMG = "img-src 'self' data: blob: https://i.ytimg.com https://*.ytimg.com https://yt3.ggpht.com https://*.ggpht.com https://lh3.googleusercontent.com https://*.googleusercontent.com"

    val HOST_CSP = listOf(
        "default-src 'none'", "script-src 'self'", "style-src 'self' 'unsafe-inline'", IMG, "font-src 'self' data:",
        "connect-src 'none'", "frame-src 'self'", "worker-src 'none'", "media-src 'none'", "base-uri 'none'", "form-action 'none'",
    ).joinToString("; ")

    /** Extension runtime iframe (sandboxed, opaque origin): can create blob workers, can fetch nothing. */
    val RUNTIME_CSP = listOf(
        "default-src 'none'", "script-src $ORIGIN/assets/runtime/ blob:", "worker-src blob:", "connect-src 'none'", "img-src 'none'",
        "style-src 'none'", "base-uri 'none'", "form-action 'none'",
    ).joinToString("; ")

    fun appCsp(id: String) = listOf(
        "default-src 'none'",
        "script-src $ORIGIN/app/$id/ $ORIGIN/assets/runtime/modulo-api.js 'unsafe-inline'",
        "style-src $ORIGIN/app/$id/ 'unsafe-inline'", IMG, "font-src data:",
        "connect-src 'none'", "frame-src 'none'", "worker-src 'none'", "media-src 'none'", "base-uri 'none'", "form-action 'none'",
        "sandbox allow-scripts",
    ).joinToString("; ")

    fun loader(context: Context, addons: () -> AddonManager): WebViewAssetLoader {
        val assets = WebViewAssetLoader.AssetsPathHandler(context)
        return WebViewAssetLoader.Builder()
            .setDomain("appassets.androidplatform.net")
            .addPathHandler("/assets/") { path ->
                val csp = when {
                    path.startsWith("web/") -> HOST_CSP
                    path.startsWith("runtime/") -> RUNTIME_CSP
                    else -> return@addPathHandler null
                }
                assets.handle(path)?.withHeaders(csp)
            }
            .addPathHandler("/app/") { path -> appFile(addons(), path) }
            .build()
    }

    private fun appFile(addons: AddonManager, path: String): WebResourceResponse? {
        val id = path.substringBefore('/')
        val rel = path.substringAfter('/', "")
        val st = addons.get(id) ?: return null
        if (st["type"].str() != "app" || !addons.isEnabled(id)) return null
        val file = addons.fileFor(id, rel) ?: return null
        val mime = when (file.extension) {
            "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"
            "svg" -> "image/svg+xml"; "png" -> "image/png"; "webp" -> "image/webp"; else -> "text/plain"
        }
        var bytes = file.readBytes()
        if (file.extension == "html") {
            // Every app page gets the Modulo API prelude first.
            val tag = "<script src=\"$ORIGIN/assets/runtime/modulo-api.js\"></script>"
            val html = String(bytes)
            bytes = (if (html.contains("<head>", true)) html.replaceFirst(Regex("<head>", RegexOption.IGNORE_CASE), "<head>$tag") else tag + html).toByteArray()
        }
        return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(bytes)).withHeaders(appCsp(id))
    }

    private fun WebResourceResponse.withHeaders(csp: String) = apply {
        responseHeaders = (responseHeaders ?: emptyMap()) + mapOf(
            "Content-Security-Policy" to csp, "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store",
        )
    }
}
