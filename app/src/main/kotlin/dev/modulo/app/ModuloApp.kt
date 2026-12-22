package dev.modulo.app

import android.app.Application
import android.os.Process
import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.Library
import dev.modulo.app.core.Settings
import dev.modulo.app.diag.Diagnostics
import dev.modulo.app.harness.Harness
import dev.modulo.app.playback.PlayerHub
import dev.modulo.app.playback.ResolverEvents
import dev.modulo.app.playback.StreamResolver
import dev.modulo.app.potoken.PoTokenClient
import dev.modulo.source.CatalogSource
import dev.modulo.source.ChainResult
import dev.modulo.source.ResolvedStream
import dev.modulo.source.youtube.NewPipeCatalog
import dev.modulo.source.youtube.YouTubeSource
import okhttp3.OkHttpClient
import java.io.File

/**
 * Process-wide object graph (main process only; the ":potoken" process touches none of it).
 * Everything is lazy so the PO-token process, which also instantiates this class, stays light.
 */
class ModuloApp : Application() {
    val moduloDir: File by lazy { File(filesDir, "modulo").apply { mkdirs() } }
    val http: OkHttpClient by lazy { YouTubeSource.defaultHttp() }
    val settings by lazy { Settings(moduloDir) }
    val lyricsOffsets by lazy { dev.modulo.app.lyrics.LyricsOffsets(moduloDir) }
    val library by lazy { Library(moduloDir) }
    val wrapped by lazy { dev.modulo.app.core.Wrapped(File(moduloDir, "wrapped")) }
    val storyMusic by lazy { dev.modulo.app.playback.StoryMusic(this) }
    /** Outlives screens and the playback service: file writes that must finish. */
    val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    val backup by lazy { dev.modulo.app.core.Backup(this) }
    val updater by lazy { dev.modulo.app.core.Updater(http, BuildConfig.UPDATE_URL, allowHttp = BuildConfig.DEBUG) }
    val diagnostics by lazy { Diagnostics(this, moduloDir) }

    val poToken by lazy { PoTokenClient(this, diagnostics) { settings.bool("poToken") } }

    val source: YouTubeSource by lazy {
        YouTubeSource(http, poToken, isEnabled = { id ->
            when (id) {
                "itx-direct-pot" -> settings.bool("poToken")
                YouTubeSource.SABR_ID -> settings.bool("poToken") && settings.bool("sabr")
                else -> true
            }
        })
    }
    val catalog: CatalogSource by lazy { NewPipeCatalog(http) }

    /** Debug/harness override: force a single strategy (null = full chain). */
    @Volatile var forcedStrategy: String? = null

    val resolverEvents = object : ResolverEvents {
        override fun resolved(videoId: String, result: ChainResult, reason: String) {
            result.attempts.forEach { a ->
                diagnostics.record(
                    Diagnostics.Phase.RESOLVE, if (a.failure == null) "resolve_ok" else "resolve_failed", videoId, a.strategyId,
                    a.failure?.name, a.httpStatus, a.message,
                    mapOf("ms" to a.durationMs, "reason" to reason) + (result.stream?.takeIf { a.failure == null }?.notes ?: emptyMap()),
                )
            }
        }
        override fun forbidden(videoId: String, stream: ResolvedStream, status: Int, position: Long) {
            diagnostics.record(Diagnostics.Phase.MID_TRACK, "http_$status", videoId, stream.strategyId, "FORBIDDEN_403", status,
                "Media request refused at byte $position", mapOf("client" to stream.notes["client"], "bytePosition" to position))
            source.chain.reportPlaybackFailure(stream.strategyId)
        }
        override fun recovered(videoId: String, from: ResolvedStream, to: ResolvedStream, spliced: Boolean) {
            diagnostics.record(Diagnostics.Phase.RECOVERY, if (spliced) "recovered_same_position" else "recovered_rebuild", videoId, to.strategyId,
                message = "from ${from.strategyId} to ${to.strategyId}", extra = mapOf("client" to to.notes["client"]))
        }
        override fun canary(videoId: String, stream: ResolvedStream, results: Map<Int, Int?>) {
            val bad = results.values.any { it == 403 || it == 410 }
            diagnostics.record(Diagnostics.Phase.CANARY, if (bad) "canary_403" else "canary_ok", videoId, stream.strategyId,
                if (bad) "FORBIDDEN_403" else null, results.values.firstOrNull { it == 403 || it == 410 },
                results.entries.joinToString { "${it.key}%=${it.value ?: "err"}" })
        }
    }

    val resolver by lazy { StreamResolver(source, http, resolverEvents) { forcedStrategy } }
    val hub by lazy { PlayerHub(this) }
    val harness by lazy { Harness(this) }
    val addons by lazy { AddonManager(this) }

    override fun onCreate() {
        super.onCreate()
        if (!isMainProcess()) return
        dev.modulo.app.playback.ModuloDataSource.resolverEvents = resolverEvents
        library.listen { backup.dirty() }
    }

    private fun isMainProcess(): Boolean =
        (getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
            ?.firstOrNull { it.pid == Process.myPid() }?.processName ?: packageName) == packageName
}
