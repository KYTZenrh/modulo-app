package dev.modulo.app.potoken

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import dev.modulo.app.diag.Diagnostics
import dev.modulo.source.youtube.MintedTokens
import dev.modulo.source.youtube.PoTokenMinter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Main-process side of the PO-token provider. Binds [PoTokenService] (":potoken" process) and
 * asks it for tokens. On timeout it kills that process, so a wedged WebView is replaced on the
 * next request instead of blocking playback; strategies without PO tokens keep working meanwhile.
 */
class PoTokenClient(private val context: Context, private val diag: Diagnostics, private val enabled: () -> Boolean) : PoTokenMinter {
    private val thread = HandlerThread("potoken-client").apply { start() }
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()
    private val ids = AtomicInteger()
    private val replies = Messenger(Handler(thread.looper) { m -> pending.remove(m.arg1)?.complete(Bundle(m.data)); true })
    private val bindLock = Mutex()
    @Volatile private var service: Messenger? = null
    @Volatile private var servicePid = 0
    @Volatile private var connected: CompletableDeferred<Messenger>? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder) { val m = Messenger(binder); service = m; connected?.complete(m) }
        override fun onServiceDisconnected(name: ComponentName?) { service = null; servicePid = 0 }
        override fun onBindingDied(name: ComponentName?) { unbind() }
    }

    private suspend fun messenger(): Messenger = bindLock.withLock {
        service?.let { return it }
        val d = CompletableDeferred<Messenger>(); connected = d
        check(context.bindService(Intent(context, PoTokenService::class.java), conn, Context.BIND_AUTO_CREATE)) { "cannot bind PoTokenService" }
        val m = withTimeout(5_000) { d.await() }
        servicePid = call(m, PoTokenService.MSG_PING, Bundle(), 3_000).getInt("pid")
        m
    }

    private suspend fun call(m: Messenger, what: Int, data: Bundle, timeoutMs: Long): Bundle {
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<Bundle>(); pending[id] = d
        m.send(Message.obtain(null, what, id, 0).apply { this.data = data; replyTo = replies })
        return try { withTimeout(timeoutMs) { d.await() } } finally { pending.remove(id) }
    }

    override suspend fun mint(videoId: String, visitorData: String): MintedTokens? {
        if (!enabled()) return null
        val t0 = System.currentTimeMillis()
        return try {
            val r = call(messenger(), PoTokenService.MSG_MINT, Bundle().apply { putString("videoId", videoId); putString("visitorData", visitorData) },
                BotGuardSession.INIT_TIMEOUT_MS + 5_000)
            val err = r.getString("error")
            if (err != null) {
                diag.record(Diagnostics.Phase.POTOKEN, "mint_failed", videoId, kind = "UNKNOWN", message = err, extra = mapOf("ms" to System.currentTimeMillis() - t0))
                null
            } else {
                diag.record(Diagnostics.Phase.POTOKEN, "minted", videoId, extra = mapOf("ms" to System.currentTimeMillis() - t0))
                MintedTokens(r.getString("session")!!, r.getString("content")!!)
            }
        } catch (e: TimeoutCancellationException) {
            diag.record(Diagnostics.Phase.POTOKEN, "timeout_killed", videoId, kind = "TIMEOUT", message = "PO-token process unresponsive; restarted")
            killService(); null
        } catch (e: Exception) {
            diag.record(Diagnostics.Phase.POTOKEN, "ipc_failed", videoId, kind = "UNKNOWN", message = "${e::class.simpleName}: ${e.message}")
            unbind(); null
        }
    }

    override suspend fun invalidate() {
        runCatching { service?.let { call(it, PoTokenService.MSG_INVALIDATE, Bundle(), 3_000) } }
    }

    private fun killService() {
        val pid = servicePid
        unbind()
        if (pid != 0 && pid != Process.myPid()) Process.killProcess(pid)
    }

    private fun unbind() {
        runCatching { context.unbindService(conn) }
        service = null; servicePid = 0
    }
}
