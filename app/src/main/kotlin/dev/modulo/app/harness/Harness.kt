package dev.modulo.app.harness

import android.os.Build
import android.util.Log
import dev.modulo.app.BuildConfig
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.app.diag.Diagnostics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Test harness (requirement 5 / P1): plays a fixed list of track ids through the REAL pipeline
 * (PlayerHub -> PlaybackService -> strategy chain) one after another and reports success rate and
 * time-to-first-audio per track.
 *
 * Modes: "start" = until first audio (+ canary result); "seek" = also jump to 50% and 95% and
 * require playback to continue; "full" = play every track to the end.
 */
class Harness(private val app: ModuloApp) {
    private val scope = MainScope()
    private var job: Job? = null
    @Volatile var progress: JsonObject = obj("running" to false); private set
    val dir = File(app.moduloDir, "harness").apply { mkdirs() }

    fun reports(): List<JsonObject> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .sortedByDescending { it.lastModified() }.take(30)
        .map { obj("file" to it.name, "size" to it.length(), "modified" to it.lastModified()) }

    val isRunning get() = job?.isActive == true

    fun cancel() { job?.cancel(); progress = obj("running" to false, "cancelled" to true) }

    fun start(ids: List<String>, mode: String, label: String, strategy: String?, mute: Boolean): String {
        require(job?.isActive != true) { "Harness already running" }
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.map { extractId(it) }
        require(clean.isNotEmpty()) { "No track ids" }
        require(mode in setOf("start", "seek", "full")) { "mode must be start|seek|full" }
        require(strategy == null || app.source.strategies.any { it.id == strategy }) { "Unknown strategy $strategy" }
        val name = "${label.ifBlank { "run" }.replace(Regex("[^A-Za-z0-9_-]"), "_")}-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.json"
        job = scope.launch { run(clean, mode, label, strategy, mute, File(dir, name)) }
        return name
    }

    private suspend fun run(ids: List<String>, mode: String, label: String, strategy: String?, mute: Boolean, out: File) {
        val c = app.hub.await()
        val oldVolume = c.volume
        if (mute) c.volume = 0f
        app.forcedStrategy = strategy
        val results = mutableListOf<JsonObject>()
        val startedAt = System.currentTimeMillis()
        try {
            for ((i, id) in ids.withIndex()) {
                progress = obj("running" to true, "index" to i, "total" to ids.size, "current" to id, "file" to out.name)
                Log.i(TAG, "[$label] ${i + 1}/${ids.size} $id")
                results += runOne(id, mode)
                Log.i(TAG, "[$label] result ${results.last()}")
            }
        } finally {
            c.stop(); c.clearMediaItems()
            if (mute) c.volume = oldVolume
            app.forcedStrategy = null
        }
        val ok = results.filter { it["ok"].toString() == "true" }
        val ttfas = ok.mapNotNull { it["ttfaMs"].long() }.sorted()
        fun pct(p: Double) = ttfas.getOrNull(((ttfas.size - 1) * p).toInt())
        val summary = obj(
            "tracks" to results.size, "ok" to ok.size,
            "successPct" to if (results.isEmpty()) 0 else Math.round(ok.size * 1000.0 / results.size) / 10.0,
            "medianTtfaMs" to pct(0.5), "p90TtfaMs" to pct(0.9),
            "under4sPct" to if (results.isEmpty()) 0 else Math.round(ok.count { (it["ttfaMs"].long() ?: Long.MAX_VALUE) < 4000 } * 1000.0 / results.size) / 10.0,
        )
        val report = obj(
            "label" to label, "mode" to mode, "strategy" to (strategy ?: "chain"),
            "startedAt" to startedAt, "finishedAt" to System.currentTimeMillis(),
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.RELEASE,
            "appVersion" to BuildConfig.VERSION_NAME, "network" to app.diagnostics.networkType(),
            "summary" to summary, "results" to results,
        )
        out.writeText(report.toString())
        progress = obj("running" to false, "file" to out.name, "summary" to summary)
        app.diagnostics.record(Diagnostics.Phase.HARNESS, "harness_done", message = "$label: $summary")
        Log.i(TAG, "[$label] SUMMARY $summary file=${out.absolutePath}")
    }

    private suspend fun runOne(id: String, mode: String): JsonObject {
        val events = mutableListOf<JsonObject>()
        val firstAudio = CompletableDeferred<JsonObject>()
        val failed = CompletableDeferred<JsonObject>()
        val canary = CompletableDeferred<JsonObject>()
        val listener: (JsonObject) -> Unit = { e ->
            if (e["videoId"].str() == id) {
                synchronized(events) { events += e }
                when (e["event"].str()) {
                    "first_audio" -> firstAudio.complete(e)
                    "playback_failed" -> failed.complete(e)
                    "canary_ok", "canary_403" -> canary.complete(e)
                }
            }
        }
        app.diagnostics.listen(listener)
        app.resolver.forget(id)
        val t0 = System.currentTimeMillis()
        try {
            app.hub.playTracks(listOf(obj("kind" to "TRACK", "id" to id, "title" to id)))
            val first = withTimeoutOrNull(TRACK_TIMEOUT_MS) {
                kotlinx.coroutines.selects.select<JsonObject?> {
                    firstAudio.onAwait { it }
                    failed.onAwait { null }
                }
            }
            val base = mutableMapOf<String, Any?>("id" to id)
            if (first == null) {
                val f = if (failed.isCompleted) failed.getCompleted() else null
                base += mapOf("ok" to false, "failureKind" to (f?.get("kind").str() ?: "TIMEOUT"),
                    "message" to (f?.get("message").str() ?: "no audio within ${TRACK_TIMEOUT_MS / 1000}s"))
            } else {
                base += mapOf("ok" to true, "ttfaMs" to first["ttfaMs"].long(), "strategy" to first["strategy"].str(),
                    "client" to first["client"].str(), "poToken" to first["poToken"].str())
                if (app.settings.bool("canary")) withTimeoutOrNull(8_000) { canary.await() }?.let {
                    base["canary"] = it["event"].str(); base["canaryDetail"] = it["message"].str()
                }
                when (mode) {
                    "seek" -> base += seekCheck()
                    "full" -> base += fullCheck(id, failed)
                }
            }
            base["attempts"] = synchronized(events) { events.filter { it["phase"].str() == "RESOLVE" } }
                .map { obj("strategy" to it["strategy"].str(), "event" to it["event"].str(), "kind" to it["kind"].str(), "ms" to it["ms"].long(), "message" to it["message"].str()?.take(300)) }
            base["recoveries"] = synchronized(events) { events.filter { it["phase"].str() in setOf("RECOVERY", "MID_TRACK") }.map { it["event"].str() } }
            base["wallMs"] = System.currentTimeMillis() - t0
            return obj(*base.toList().toTypedArray())
        } finally {
            app.diagnostics.unlisten(listener)
        }
    }

    /** Seek to 50% and 95%; each time playback must advance by >= 3 s within 15 s. */
    private suspend fun seekCheck(): Map<String, Any?> {
        val c = app.hub.await()
        val dur = c.duration.takeIf { it > 0 } ?: return mapOf("seek" to "no duration")
        val out = mutableMapOf<String, Any?>()
        for (pct in listOf(50, 95)) {
            val target = dur * pct / 100 - if (pct == 95) 6_000 else 0
            c.seekTo(target)
            val okAdvance = withTimeoutOrNull(15_000) {
                while (!(c.isPlaying && c.currentPosition > target + 3_000)) delay(250); true
            } ?: false
            out["seek$pct"] = if (okAdvance) "ok" else "stalled at ${c.currentPosition} (state ${c.playbackState})"
        }
        return out
    }

    /** Plays to the end; reports where it stopped if it did not reach the end. */
    private suspend fun fullCheck(id: String, failed: CompletableDeferred<JsonObject>): Map<String, Any?> {
        val c = app.hub.await()
        // The controller can briefly still show the previous run's state (seen on the S24: "ended" at 0 ms
        // after 6.8 s). Start measuring only once it reports THIS track playing with a known duration.
        val synced = withTimeoutOrNull(15_000) {
            while (!(c.currentMediaItem?.mediaId == id && c.isPlaying && c.duration > 0)) delay(250); true
        } ?: false
        if (!synced) return mapOf("endReached" to false, "outcome" to "not_playing", "stoppedAtMs" to c.currentPosition, "durationMs" to c.duration)
        val dur = c.duration
        var maxPos = c.currentPosition
        var last = maxPos
        var stalledFor = 0L
        var outcome = "timeout"
        withTimeoutOrNull(dur + 90_000) {
            while (outcome == "timeout") {
                val leftTrack = c.playbackState == androidx.media3.common.Player.STATE_ENDED || c.currentMediaItem?.mediaId != id
                when {
                    failed.isCompleted -> outcome = "error"
                    // "ended" only counts if playback actually got to the end of the track.
                    leftTrack -> outcome = if (maxPos >= dur - END_TOLERANCE_MS) "ended" else "stopped_early"
                    stalledFor > 30_000 -> outcome = "stalled"
                    else -> {
                        delay(1_000)
                        val p = c.currentPosition
                        if (p == last) stalledFor += 1_000 else { stalledFor = 0; last = p }
                        if (c.currentMediaItem?.mediaId == id) maxPos = maxOf(maxPos, p)
                    }
                }
            }
        }
        return mapOf("endReached" to (outcome == "ended"), "outcome" to outcome, "stoppedAtMs" to maxPos, "durationMs" to dur)
    }

    companion object {
        const val TAG = "ModuloHarness"
        const val TRACK_TIMEOUT_MS = 45_000L
        /** Positions are sampled once a second, so "reached the end" allows this much slack. */
        const val END_TOLERANCE_MS = 3_000L
        fun extractId(s: String): String =
            Regex("""(?:v=|youtu\.be/|/watch/|^)([A-Za-z0-9_-]{11})(?:\b|$)""").find(s)?.groupValues?.get(1)
                ?: throw IllegalArgumentException("Not a video id or URL: $s")
    }
}
