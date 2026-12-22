package dev.modulo.app.diag

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import dev.modulo.app.BuildConfig
import dev.modulo.app.core.JSON
import dev.modulo.app.core.obj
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Playback diagnostics (requirement 4). Every resolve attempt, playback start, mid-track failure,
 * recovery and final error becomes one JSON line in app-private storage.
 *
 * Never recorded: signed media URLs (reduced to host), visitorData, PO tokens, cookies.
 */
class Diagnostics(private val context: Context, dir: File) {
    private val file = File(dir, "diagnostics.jsonl")
    private val recent = ArrayDeque<JsonObject>()
    private val listeners = CopyOnWriteArrayList<(JsonObject) -> Unit>()

    enum class Phase { RESOLVE, START, MID_TRACK, CANARY, RECOVERY, FINAL, HARNESS, POTOKEN, ADDON, UI }

    fun listen(l: (JsonObject) -> Unit) { listeners += l }
    fun unlisten(l: (JsonObject) -> Unit) { listeners -= l }

    /**
     * @param kind failure class (FailureKind name) or null for success/info events.
     */
    fun record(
        phase: Phase,
        event: String,
        videoId: String? = null,
        strategy: String? = null,
        kind: String? = null,
        httpStatus: Int? = null,
        message: String? = null,
        extra: Map<String, Any?> = emptyMap(),
    ): JsonObject {
        val e = obj(
            "ts" to System.currentTimeMillis(),
            "phase" to phase,
            "event" to event,
            "videoId" to videoId,
            "strategy" to strategy,
            "kind" to kind,
            "httpStatus" to httpStatus,
            "message" to message?.let { redact(it) }?.take(1500),
            "appVersion" to BuildConfig.VERSION_NAME,
            "network" to networkType(),
        ).let { JsonObject(it + obj(*extra.map { (k, v) -> k to (if (v is String) redact(v) else v) }.toTypedArray())) }
        synchronized(this) {
            recent.addLast(e); while (recent.size > 2000) recent.removeFirst()
            try {
                if (file.length() > 5_000_000) file.renameTo(File(file.path + ".1"))
                file.appendText(e.toString() + "\n")
            } catch (_: Exception) { }
        }
        Log.i("ModuloDiag", e.toString())
        listeners.forEach { runCatching { it(e) } }
        return e
    }

    /** Most recent events first; loads from disk on first use after process start. */
    @Synchronized fun events(limit: Int = 500, videoId: String? = null): List<JsonObject> {
        if (recent.isEmpty() && file.exists()) {
            file.readLines().takeLast(2000).forEach { l -> runCatching { recent.addLast(JSON.parseToJsonElement(l) as JsonObject) } }
        }
        return recent.reversed().asSequence().filter { videoId == null || it["videoId"]?.toString()?.trim('"') == videoId }.take(limit).toList()
    }

    @Synchronized fun clear() { recent.clear(); file.delete(); File(file.path + ".1").delete() }

    /** Writes a full export (both rotation files) to [out] as a JSON document. */
    @Synchronized fun exportTo(out: File, header: JsonObject) {
        val lines = listOfNotNull(File(file.path + ".1").takeIf { it.exists() }, file.takeIf { it.exists() })
            .flatMap { it.readLines() }.filter { it.isNotBlank() }
        out.writeText("{\"header\":$header,\"events\":[" + lines.joinToString(",") + "]}")
    }

    fun networkType(): String = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    } catch (_: Exception) { "unknown" }

    companion object {
        /** Removes query strings from URLs and anything that looks like a token. */
        fun redact(s: String): String = s
            .replace(Regex("""(https?://[^\s/?#"]+)[^\s"]*"""), "$1/…")
            .replace(Regex("""(?i)(?<![A-Za-z0-9_-])(visitorData|poToken|cookie|sapisid)[=:]\s*[^\s,;&"]+"""), "$1=<redacted>")
            .replace(Regex("""(?i)(?<=[?&\s])pot=[^\s&,;"]+"""), "pot=<redacted>")
    }
}
