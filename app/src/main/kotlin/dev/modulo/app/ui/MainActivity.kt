package dev.modulo.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.window.OnBackInvokedDispatcher
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.modulo.app.BuildConfig
import dev.modulo.app.ModuloApp
import dev.modulo.app.diag.Diagnostics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference

/**
 * Hosts the web UI. Native owns playback, data and permissions; the page only renders and asks.
 * Robustness (C5): if the page stops sending heartbeats (e.g. a custom app looping on the shared
 * renderer thread) or the renderer dies, the add-on that was active is disabled and reported and
 * the WebView is rebuilt. Playback runs in PlaybackService and is never affected.
 */
class MainActivity : Activity() {
    private lateinit var app: ModuloApp
    private var webView: WebView? = null
    private var bridge: Bridge? = null
    private val retired = mutableListOf<WebView>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var lastHeartbeat = 0L
    @Volatile var activeAddon: String? = null
    private var pageLoaded = false
    private var resumed = false
    private val pendingResults = HashMap<Int, (Int, Intent?) -> Unit>()
    private var nextRequest = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as ModuloApp
        current = WeakReference(this)
        app.hub.connect()
        buildWebView()
        holdLaunchScreen()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
    }

    /** Set by the page once Home is on screen ("ui.ready"). */
    @Volatile var uiReady = false

    /** Android 12+: keeps the launch logo until the page has something to show, at most [LAUNCH_MAX_MS]. */
    private fun holdLaunchScreen() {
        if (Build.VERSION.SDK_INT < 31) return
        val content = findViewById<android.view.View>(android.R.id.content)
        val until = SystemClock.elapsedRealtime() + LAUNCH_MAX_MS
        content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!uiReady && SystemClock.elapsedRealtime() < until) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView() {
        webView?.let { old ->
            // All WebViews of an app share one renderer process. If the old page is stuck in an
            // infinite loop, destroying the view does not stop it, and the new page would load into
            // the same frozen renderer. Kill that renderer first (API 29+).
            retired += old
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_TERMINATE)) {
                runCatching { WebViewCompat.getWebViewRenderProcess(old)?.terminate() }
            }
            (old.parent as? android.view.ViewGroup)?.removeView(old)
            runCatching { old.destroy() }
        }
        bridge?.dispose()
        pageLoaded = false
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val wv = WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false        // all state lives natively
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
        }
        val loader = WebContent.loader(this) { app.addons }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.url.host == "appassets.androidplatform.net") loader.shouldInterceptRequest(request.url)
                    ?: WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), null)
                else null
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true // never navigate away
            override fun onPageFinished(view: WebView, url: String) { pageLoaded = true; lastHeartbeat = SystemClock.elapsedRealtime() }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view !== webView) return true   // a retired view whose renderer we terminated on purpose
                app.diagnostics.record(Diagnostics.Phase.UI, "renderer_gone", message = "crash=${detail.didCrash()} activeAddon=$activeAddon")
                activeAddon?.let { app.addons.disable(it, "WebView renderer died while it was active", "CRASH") }
                main.post { buildWebView() }
                return true
            }
        }
        if (BuildConfig.DEBUG) wv.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                android.util.Log.i("ModuloConsole", "${m.messageLevel()} ${m.message()} (${m.sourceId()?.substringAfterLast('/')}:${m.lineNumber()})")
                return true
            }
        }
        val b = Bridge(app, this, wv)
        check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { "WebView too old (needs WebMessageListener)" }
        WebViewCompat.addWebMessageListener(wv, "ModuloNative", setOf(WebContent.ORIGIN)) { _, message, sourceOrigin, isMainFrame, reply ->
            // Only the top-level host page may talk to native; sandboxed add-on frames have opaque origins anyway.
            if (isMainFrame && sourceOrigin.toString() == WebContent.ORIGIN) b.onMessage(message.data ?: "", reply)
        }
        bridge = b
        webView = wv
        setContentView(wv)
        wv.loadUrl(WebContent.HOST_URL)
    }

    // ---- watchdog ----
    private val watchdog = object : Runnable {
        override fun run() {
            val since = SystemClock.elapsedRealtime() - lastHeartbeat
            if (resumed && pageLoaded && lastHeartbeat > 0 && since > STALL_MS) {
                val suspect = activeAddon
                app.diagnostics.record(Diagnostics.Phase.UI, "ui_stall", message = "no heartbeat for ${since}ms; active add-on: ${suspect ?: "none"}")
                suspect?.let { app.addons.disable(it, "UI became unresponsive for ${since / 1000}s while it was active (infinite loop?)", "HANG") }
                activeAddon = null
                lastHeartbeat = 0
                buildWebView()
            }
            main.postDelayed(this, 2_000)
        }
    }

    override fun onResume() { super.onResume(); resumed = true; app.storyMusic.foreground(true); lastHeartbeat = SystemClock.elapsedRealtime(); main.postDelayed(watchdog, 2_000); bridge?.emit("app.resume", null) }
    override fun onPause() { resumed = false; app.storyMusic.foreground(false); app.backup.flush(); main.removeCallbacks(watchdog); super.onPause() }

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        bridge?.dispose()
        webView?.destroy()
        super.onDestroy()
    }

    // ---- back navigation: ask the page first ----
    private fun handleBack() {
        val wv = webView ?: return finish()
        wv.evaluateJavascript("window.moduloBack ? window.moduloBack() : false") { r -> if (r != "true") moveTaskToBack(true) }
    }

    // Without android:enableOnBackInvokedCallback the system still delivers back here on API 33+
    // (the registered OnBackInvokedCallback is ignored), so this must ask the page too; calling
    // super here finished the activity and closed the app from any screen.
    @Deprecated("Legacy back handling")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = handleBack()

    // ---- activity results for file pickers ----
    fun startForResult(intent: Intent, cb: (Int, Intent?) -> Unit) {
        val code = nextRequest++
        pendingResults[code] = cb
        @Suppress("DEPRECATION") startActivityForResult(intent, code)
    }

    @Deprecated("Uses the platform API on purpose (no AndroidX activity dependency)")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        pendingResults.remove(requestCode)?.invoke(resultCode, data) ?: super.onActivityResult(requestCode, resultCode, data)
    }

    fun openExternal(url: String) {
        val u = Uri.parse(url)
        require(u.scheme == "https") { "Only https links can be opened" }
        startActivity(Intent(Intent.ACTION_VIEW, u))
    }

    companion object {
        const val STALL_MS = 8_000L
        private const val LAUNCH_MAX_MS = 2_000L
        @Volatile private var current: WeakReference<MainActivity>? = null

        /** Debug-only: evaluate JS in the host page and return the result (used by DebugReceiver). */
        suspend fun evalForDebug(js: String): String {
            val a = current?.get() ?: return "no activity"
            val wv = a.webView ?: return "no webview"
            val d = CompletableDeferred<String>()
            wv.evaluateJavascript(js) { d.complete(it) }
            return withTimeoutOrNull(10_000) { d.await() } ?: "timeout (page unresponsive?)"
        }
    }
}
