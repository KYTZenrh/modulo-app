package dev.modulo.app.playback

import dev.modulo.source.ChainResult
import dev.modulo.source.MusicSource
import dev.modulo.source.ResolvedStream
import dev.modulo.source.Transport
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** All strategies failed; carries every attempt for the error message and diagnostics (P3). */
class ResolveFailedException(val videoId: String, val result: ChainResult) :
    IOException("No strategy could play $videoId: " + result.attempts.joinToString { "${it.strategyId}=${it.failure}" })

/**
 * The stream for [videoId] changed format/size after a re-resolve, so bytes cannot be spliced at the
 * current offset. The player must rebuild the item and seek back to its position (fast, keeps place).
 */
class StreamChangedException(val videoId: String, val newStrategy: String) :
    IOException("Stream for $videoId switched to $newStrategy with a different format")

/** Hooks for diagnostics; kept as an interface so this class has no Android dependency (unit-testable). */
interface ResolverEvents {
    fun resolved(videoId: String, result: ChainResult, reason: String) {}
    fun forbidden(videoId: String, stream: ResolvedStream, status: Int, position: Long) {}
    fun recovered(videoId: String, from: ResolvedStream, to: ResolvedStream, spliced: Boolean) {}
    fun canary(videoId: String, stream: ResolvedStream, results: Map<Int, Int?>) {}
}

/**
 * Owns the per-track stream cache and all re-resolve decisions:
 *  - first play: run the chain;
 *  - HTTP 403/410 while loading: re-resolve the SAME strategy first (most mid-track 403s are URL
 *    expiry), then exclude strategies that failed for this track;
 *  - canary: after playback starts, probe 60% and 95% of the file; a 403 there triggers a
 *    pre-emptive switch before playback reaches the dead region.
 */
class StreamResolver(
    private val source: MusicSource,
    private val http: OkHttpClient,
    private val events: ResolverEvents = object : ResolverEvents {},
    private val onlyStrategy: () -> String? = { null },
) {
    private val cache = ConcurrentHashMap<String, ResolvedStream>()
    private val failed = ConcurrentHashMap<String, MutableSet<String>>()

    fun current(videoId: String): ResolvedStream? = cache[videoId]

    private val started = ConcurrentHashMap.newKeySet<String>()

    fun forget(videoId: String) { cache.remove(videoId); failed.remove(videoId); started.remove(videoId) }

    /** The player has read media for this track: from now on a format change cannot be spliced. */
    fun markStarted(videoId: String) { started += videoId }
    fun hasStarted(videoId: String) = videoId in started

    /** Forces the next open to re-resolve (debug "force expiry" uses [tamper] instead). */
    fun invalidate(videoId: String) { cache.remove(videoId) }

    /** Debug hook for P2: replaces the cached URL with one whose signature is broken, so the next read gets a 403. */
    fun tamper(videoId: String): Boolean {
        val s = cache[videoId] ?: return false
        if (s.transport != Transport.PROGRESSIVE) return false
        val broken = s.url.replace(Regex("([?&](?:sig|lsig|signature)=)([^&]{4})"), "$1XXXX")
            .let { if (it == s.url) it.replace(Regex("([?&]expire=)\\d+"), "$1" + (System.currentTimeMillis() / 1000 - 3600)) else it }
        cache[videoId] = s.copy(url = broken)
        return true
    }

    suspend fun get(videoId: String): ResolvedStream {
        cache[videoId]?.let { return it }
        val r = source.resolve(videoId, onlyStrategy = onlyStrategy())
        events.resolved(videoId, r, "initial")
        val s = r.stream ?: throw ResolveFailedException(videoId, r)
        cache[videoId] = s
        return s
    }

    /**
     * Called after [old] returned 403/410. Returns the replacement stream, or throws
     * [ResolveFailedException] if nothing works. [attempt] 0 = same strategy first.
     */
    suspend fun replaceAfterForbidden(videoId: String, old: ResolvedStream, attempt: Int): ResolvedStream {
        val bad = failed.getOrPut(videoId) { ConcurrentHashMap.newKeySet() }
        val only = onlyStrategy()
        val r = if (attempt == 0) {
            source.resolve(videoId, onlyStrategy = only, preferFirst = old.strategyId)
        } else {
            bad += old.strategyId
            if (only != null) source.resolve(videoId, onlyStrategy = only)
            else source.resolve(videoId, exclude = bad.toSet())
        }
        events.resolved(videoId, r, if (attempt == 0) "re-resolve after 403 (same strategy first)" else "re-resolve after 403 (excluding ${bad.joinToString()})")
        val s = r.stream ?: throw ResolveFailedException(videoId, r)
        cache[videoId] = s
        return s
    }

    /** Can bytes from [b] continue a read that started on [a]? Same byte layout = same length and type. */
    fun compatible(a: ResolvedStream, b: ResolvedStream): Boolean =
        a.transport == b.transport && a.contentLength != null && a.contentLength == b.contentLength && a.mimeType == b.mimeType

    /**
     * Range-probes the late parts of a progressive stream. Returns status per percentage
     * (null = network error). If any probe is 403/410, swaps in a stream from another strategy and
     * returns it (or null if no switch was needed/possible).
     */
    suspend fun canary(videoId: String): ResolvedStream? {
        val s = cache[videoId] ?: return null
        val len = s.contentLength ?: return null
        if (s.transport != Transport.PROGRESSIVE || len < 512 * 1024) return null
        val results = linkedMapOf<Int, Int?>()
        for (pct in listOf(60, 95)) {
            val from = len * pct / 100
            val req = Request.Builder().url(s.url).apply {
                s.headers.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=$from-${minOf(len - 1, from + 65_535)}")
            }.build()
            results[pct] = try { http.newCall(req).execute().use { it.code } } catch (_: IOException) { null }
        }
        events.canary(videoId, s, results)
        if (results.values.none { it == 403 || it == 410 }) return null
        if (cache[videoId] !== s) return null // already replaced meanwhile
        val bad = failed.getOrPut(videoId) { ConcurrentHashMap.newKeySet() }.apply { add(s.strategyId) }
        val r = source.resolve(videoId, exclude = bad.toSet())
        events.resolved(videoId, r, "pre-emptive switch after canary 403")
        val n = r.stream ?: return null
        cache[videoId] = n
        return n
    }
}
