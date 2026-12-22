package dev.modulo.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.modulo.app.BuildConfig
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.obj
import dev.modulo.app.playback.PlaybackService
import dev.modulo.app.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * adb automation for testing on a device (debug builds only; the receiver is protected by the
 * DUMP permission, which only the shell/system hold, so other apps cannot send these).
 *
 *   adb shell am broadcast -a dev.modulo.debug.PLAY    --es ids "id1,id2" [--es strategy itx-direct]
 *   adb shell am broadcast -a dev.modulo.debug.HARNESS --es ids "id1,id2" --es mode start|seek|full --es label wifi [--es strategy X] [--ez mute true]
 *   adb shell am broadcast -a dev.modulo.debug.EXPIRE      (P2: break the current URL and reload at position)
 *   adb shell am broadcast -a dev.modulo.debug.STATE
 *   adb shell am broadcast -a dev.modulo.debug.SETTING --es key sabr --es value true
 *   adb shell am broadcast -a dev.modulo.debug.EVAL --es js "1+1"   (runs in the UI WebView, result to logcat)
 * Output goes to logcat tag "ModuloDebug".
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext as ModuloApp
        val pending = goAsync()
        MainScope().launch {
            try {
                val out: String = when (intent.action?.substringAfterLast('.')) {
                    "PLAY" -> {
                        app.hub.await()
                        app.forcedStrategy = intent.getStringExtra("strategy")
                        val ids = intent.getStringExtra("ids").orEmpty().split(",").filter { it.isNotBlank() }
                        app.hub.playTracks(ids.map { obj("kind" to "TRACK", "id" to it.trim(), "title" to it.trim()) }); "playing ${ids.size}"
                    }
                    "HARNESS" -> app.harness.start(
                        intent.getStringExtra("ids").orEmpty().split(","), intent.getStringExtra("mode") ?: "start",
                        intent.getStringExtra("label") ?: "adb", intent.getStringExtra("strategy"), intent.getBooleanExtra("mute", false),
                    )
                    "EXPIRE" -> PlaybackService.instance?.forceExpiry() ?: "service not running"
                    "STATE" -> app.hub.state().toString() + " health=" + app.source.health()
                    "SETTING" -> { app.settings.update(obj(intent.getStringExtra("key")!! to dev.modulo.app.core.JSON.parseToJsonElement(intent.getStringExtra("value")!!))); app.settings.all().toString() }
                    "EVAL" -> MainActivity.evalForDebug(intent.getStringExtra("js").orEmpty())
                    else -> "unknown action ${intent.action}"
                }
                Log.i("ModuloDebug", "${intent.action}: $out")
            } catch (e: Exception) {
                Log.e("ModuloDebug", "${intent.action} failed: $e")
            } finally {
                pending.finish()
            }
        }
    }
}
