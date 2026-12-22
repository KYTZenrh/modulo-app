package dev.modulo.source

/**
 * A replaceable provider of playable audio. The YouTube implementation lives in its own module;
 * the app only depends on this interface, so a source can be swapped or disabled.
 */
interface MusicSource {
    /** Stable id, e.g. "youtube". */
    val id: String

    /** All strategies in configured order (including disabled ones). */
    val strategies: List<PlaybackStrategy>

    /**
     * Resolve [trackId] to a playable stream. Tries enabled strategies in health-adjusted order
     * (or only [onlyStrategy]); [preferFirst] is tried first (used to re-resolve with the strategy
     * that was playing), [exclude] are skipped. Returns every attempt so failures are never silent.
     */
    suspend fun resolve(
        trackId: String,
        onlyStrategy: String? = null,
        preferFirst: String? = null,
        exclude: Set<String> = emptySet(),
    ): ChainResult

    /** Current per-strategy health, for diagnostics. */
    fun health(): List<StrategyHealthSnapshot> = emptyList()
}

/** One way of turning a track id into a stream URL (client type, PO token or not, HLS/adaptive...). */
interface PlaybackStrategy {
    val id: String
    val description: String

    /** Time budget for one resolve attempt. */
    val timeoutMs: Long get() = 15_000

    /** Returns a stream or throws [SourceException] (any other throwable is classified). */
    suspend fun resolve(trackId: String): ResolvedStream
}

data class TrackMetadata(
    val title: String? = null,
    val artist: String? = null,
    val durationMs: Long? = null,
)

/** How the bytes are delivered. PROGRESSIVE = plain HTTP GET with ranges; SABR = source-specific session. */
enum class Transport { PROGRESSIVE, SABR }

data class ResolvedStream(
    val trackId: String,
    val strategyId: String,
    val url: String,
    /** Headers the HTTP layer must send when fetching [url] (User-Agent, etc.). */
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val bitrate: Int? = null,
    val contentLength: Long? = null,
    /** Epoch millis after which the URL is expected to stop working, if known. */
    val expiresAtMs: Long? = null,
    val metadata: TrackMetadata = TrackMetadata(),
    /** Free-form details for diagnostics (client name, itag, whether a PO token was used...). */
    val notes: Map<String, String> = emptyMap(),
    val transport: Transport = Transport.PROGRESSIVE,
    /** Source-private handle needed for non-progressive transports (never inspected by the app). */
    val handle: Any? = null,
)
