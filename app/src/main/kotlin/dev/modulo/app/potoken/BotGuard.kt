/*
 * On-device PO-token generation via BotGuard in a WebView.
 * Adapted from NewPipe's PoTokenWebView / JavaScriptUtil (TeamNewPipe/NewPipe, GPL-3.0) and
 * Metrolist's version of them (MetrolistGroup/Metrolist, GPL-3.0). Licensed GPL-3.0.
 *
 * Runs ONLY in the ":potoken" process (see PoTokenService). The WebView has network loads
 * blocked; the two BotGuard HTTP calls are made natively with OkHttp.
 */
package dev.modulo.app.potoken

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class PoTokenException(message: String) : Exception(message)

/** One initialized BotGuard session: holds the minter created from an integrity token. */
@SuppressLint("SetJavaScriptEnabled")
class BotGuardSession private constructor(context: Context) {
    private val webView = WebView(context)
    private val scope = MainScope()
    private val init = CompletableDeferred<Unit>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val counter = AtomicLong()
    @Volatile var expiresAtMs = 0L; private set
    @Volatile var dead = false; private set

    init {
        webView.settings.javaScriptEnabled = true
        webView.settings.userAgentString = USER_AGENT
        webView.settings.blockNetworkLoads = true      // no network from page JS at all
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.message().contains("Uncaught")) fail("JS: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true // no navigation
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail("WebView renderer gone (crash=${detail.didCrash()})"); return true
            }
        }
    }

    private fun load() {
        scope.launch {
            val html = withContext(Dispatchers.IO) { webView.context.assets.open("po_token.html").bufferedReader().use { it.readText() } }
            val page = html.replaceFirst("</script>", "\n$JS_INTERFACE.downloadAndRunBotguard()</script>")
            webView.loadDataWithBaseURL("https://www.youtube.com", page, "text/html", "utf-8", null)
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        request(CREATE_URL, "[ \"$REQUEST_KEY\" ]") { body ->
            val challenge = parseChallengeData(body)
            webView.evaluateJavascript(
                """try { data = $challenge
                    runBotGuard(data).then(function (r) { this.webPoSignalOutput = r.webPoSignalOutput; $JS_INTERFACE.onRunBotguardResult(r.botguardResponse) },
                                           function (e) { $JS_INTERFACE.onJsInitializationError(e + "\n" + e.stack) })
                } catch (e) { $JS_INTERFACE.onJsInitializationError(e + "\n" + e.stack) }""", null,
            )
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) = fail("BotGuard init: ${error.take(300)}")

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        request(GENERATE_IT_URL, "[ \"$REQUEST_KEY\", \"$botguardResponse\" ]") { body ->
            val (integrityToken, ttlSeconds) = parseIntegrityTokenData(body)
            expiresAtMs = System.currentTimeMillis() + ttlSeconds * 1000 - 10 * 60_000
            webView.evaluateJavascript(
                """try { this.integrityToken = $integrityToken
                    createPoTokenMinter(webPoSignalOutput, integrityToken).then(function () { $JS_INTERFACE.onMinterCreated() })
                        .catch(function (e) { $JS_INTERFACE.onJsInitializationError(e + "\n" + (e.stack || '')) })
                } catch (e) { $JS_INTERFACE.onJsInitializationError(e + "\n" + e.stack) }""", null,
            )
        }
    }

    @JavascriptInterface
    fun onMinterCreated() { init.complete(Unit) }

    /** Mints a PO token bound to [identifier] (visitorData or a video id). */
    suspend fun mint(identifier: String): String {
        if (dead) throw PoTokenException("session dead")
        val key = "${counter.incrementAndGet()}"
        val d = CompletableDeferred<String>(); pending[key] = d
        withContext(Dispatchers.Main) {
            webView.evaluateJavascript(
                """(function () { var k = "$key"; try {
                    obtainPoToken(${stringToU8(identifier)}).then(function (t) { $JS_INTERFACE.onToken(k, t.join(",")) })
                        .catch(function (e) { $JS_INTERFACE.onTokenError(k, e + "") })
                } catch (e) { $JS_INTERFACE.onTokenError(k, e + "") } })()""", null,
            )
        }
        return try { withTimeout(MINT_TIMEOUT_MS) { d.await() } } finally { pending.remove(key) }
    }

    @JavascriptInterface
    fun onToken(key: String, u8: String) { pending[key]?.complete(u8ToBase64(u8)) }

    @JavascriptInterface
    fun onTokenError(key: String, error: String) { pending[key]?.completeExceptionally(PoTokenException("mint: ${error.take(200)}")) }

    private fun fail(reason: String) {
        Log.w(TAG, reason)
        dead = true
        init.completeExceptionally(PoTokenException(reason))
        pending.values.forEach { it.completeExceptionally(PoTokenException(reason)) }
    }

    private fun request(url: String, body: String, onBody: (String) -> Unit) {
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(url).post(body.toRequestBody()).headers(
                        mapOf(
                            "User-Agent" to USER_AGENT, "Accept" to "application/json",
                            "Content-Type" to "application/json+protobuf",
                            "x-goog-api-key" to GOOGLE_API_KEY, "x-user-agent" to "grpc-web-javascript/0.1",
                        ).toHeaders(),
                    ).build()
                    http.newCall(req).execute().use { r ->
                        if (r.code != 200) throw PoTokenException("${url.substringAfterLast('/')} HTTP ${r.code}")
                        r.body.string().ifEmpty { throw PoTokenException("${url.substringAfterLast('/')} empty body") }
                    }
                }
                onBody(text)
            } catch (e: Exception) { fail(e.message ?: e.toString()) }
        }
    }

    fun close() {
        dead = true
        scope.cancel()
        val destroy = { runCatching { webView.loadUrl("about:blank"); webView.destroy() } }
        if (Looper.myLooper() == Looper.getMainLooper()) destroy() else Handler(Looper.getMainLooper()).post { destroy() }
    }

    companion object {
        private const val TAG = "ModuloPoToken"
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        // Public values embedded in YouTube's web client; same constants NewPipe/Metrolist use.
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
        private const val JS_INTERFACE = "ModuloPoToken"
        const val INIT_TIMEOUT_MS = 20_000L
        const val MINT_TIMEOUT_MS = 5_000L
        private val http = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

        /** Creates and fully initializes a session (Create → BotGuard → GenerateIT → minter). Main thread. */
        suspend fun create(context: Context): BotGuardSession = withContext(Dispatchers.Main) {
            val s = BotGuardSession(context)
            s.load()
            try { withTimeout(INIT_TIMEOUT_MS) { s.init.await() }; s } catch (e: Exception) {
                s.close(); throw if (e is PoTokenException) e else PoTokenException("init: ${e::class.simpleName} ${e.message}")
            }
        }

        // ---- data conversion (from NewPipe's JavaScriptUtil.kt) ----
        fun parseChallengeData(raw: String): String {
            val scrambled = Json.parseToJsonElement(raw).jsonArray
            val data = if (scrambled.size > 1 && scrambled[1] is JsonPrimitive && scrambled[1].jsonPrimitive.isString) {
                Json.parseToJsonElement(descramble(scrambled[1].jsonPrimitive.content)).jsonArray
            } else scrambled[0].jsonArray
            fun firstString(e: kotlinx.serialization.json.JsonElement) =
                (e.takeIf { it !is JsonNull } as? JsonArray)?.firstOrNull { it is JsonPrimitive && it.isString } ?: JsonNull
            return JsonObject(
                mapOf(
                    "messageId" to data[0],
                    "interpreterJavascript" to JsonObject(
                        mapOf(
                            "privateDoNotAccessOrElseSafeScriptWrappedValue" to firstString(data[1]),
                            "privateDoNotAccessOrElseTrustedResourceUrlWrappedValue" to firstString(data[2]),
                        ),
                    ),
                    "interpreterHash" to data[3], "program" to data[4], "globalName" to data[5],
                    "clientExperimentsStateBlob" to data[7],
                ),
            ).toString()
        }

        fun parseIntegrityTokenData(raw: String): Pair<String, Long> {
            val a = Json.parseToJsonElement(raw).jsonArray
            return newUint8Array(b64(a[0].jsonPrimitive.content)) to a[1].jsonPrimitive.long
        }

        fun stringToU8(s: String) = newUint8Array(s.toByteArray())

        fun u8ToBase64(u8: String): String =
            Base64.getEncoder().encodeToString(u8.split(",").map { it.trim().toInt().toByte() }.toByteArray())
                .replace('+', '-').replace('/', '_')

        private fun descramble(s: String) = b64(s).map { (it + 97).toByte() }.toByteArray().decodeToString()
        private fun b64(s: String): ByteArray = Base64.getDecoder().decode(s.replace('-', '+').replace('_', '/').replace('.', '='))
        private fun newUint8Array(b: ByteArray) = "new Uint8Array([" + b.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
    }
}
