package dev.modulo.app.potoken

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.webkit.WebView
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Hosts the BotGuard WebView in its own process (android:process=":potoken"), so a hang, renderer
 * crash or memory blow-up in Google's remotely served JavaScript cannot stall or kill playback.
 * The main process talks to it through a [Messenger]; it never receives anything but
 * (videoId, visitorData) and returns only the two tokens.
 */
class PoTokenService : Service() {
    private val scope = MainScope()
    private val lock = Mutex()
    private var session: BotGuardSession? = null
    private var sessionVisitor: String? = null
    private var sessionToken: String? = null
    private var lastInitFailureMs = 0L

    override fun onCreate() {
        super.onCreate()
        // Required on Android 9+ when more than one process uses WebView: separate data dirs.
        if (Build.VERSION.SDK_INT >= 28) runCatching { WebView.setDataDirectorySuffix("potoken") }
    }

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg -> handle(Message.obtain(msg)); true })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun handle(msg: Message) {
        val replyTo = msg.replyTo ?: return
        val reqId = msg.arg1
        when (msg.what) {
            MSG_PING -> reply(replyTo, MSG_PING, reqId, Bundle().apply { putInt("pid", Process.myPid()) })
            MSG_INVALIDATE -> scope.launch { lock.withLock { drop() }; reply(replyTo, MSG_INVALIDATE, reqId, Bundle()) }
            MSG_MINT -> {
                val videoId = msg.data.getString("videoId").orEmpty()
                val visitor = msg.data.getString("visitorData").orEmpty()
                scope.launch {
                    val out = Bundle()
                    try {
                        val (st, ct) = mint(videoId, visitor)
                        out.putString("session", st); out.putString("content", ct)
                    } catch (e: Exception) {
                        out.putString("error", "${e::class.simpleName}: ${e.message}")
                    }
                    reply(replyTo, MSG_MINT, reqId, out)
                }
            }
        }
    }

    private suspend fun mint(videoId: String, visitorData: String): Pair<String, String> = lock.withLock {
        var s = session
        val stale = s == null || s.dead || System.currentTimeMillis() > s.expiresAtMs || sessionVisitor != visitorData
        if (stale) {
            drop()
            // Back off after a failed init so a broken BotGuard can't cause a request storm.
            if (System.currentTimeMillis() - lastInitFailureMs < INIT_BACKOFF_MS) throw PoTokenException("init backoff after recent failure")
            s = try { BotGuardSession.create(applicationContext) } catch (e: Exception) { lastInitFailureMs = System.currentTimeMillis(); throw e }
            // The session-bound token must be minted first, once per BotGuard session.
            sessionToken = s.mint(visitorData)
            session = s; sessionVisitor = visitorData
        }
        val content = try { s!!.mint(videoId) } catch (e: Exception) { drop(); throw e }
        sessionToken!! to content
    }

    private fun drop() { session?.close(); session = null; sessionVisitor = null; sessionToken = null }

    private fun reply(to: Messenger, what: Int, reqId: Int, data: Bundle) {
        runCatching { to.send(Message.obtain(null, what, reqId, 0).apply { this.data = data }) }
    }

    override fun onDestroy() { drop(); super.onDestroy() }

    companion object {
        const val MSG_PING = 1
        const val MSG_MINT = 2
        const val MSG_INVALIDATE = 3
        const val INIT_BACKOFF_MS = 60_000L
    }
}
