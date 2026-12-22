package dev.modulo.source.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import dev.modulo.source.FailureKind
import dev.modulo.source.PlaybackStrategy
import dev.modulo.source.ResolvedStream
import dev.modulo.source.SourceException
import dev.modulo.source.TrackMetadata
import dev.modulo.source.Transport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * On-device PO-token minting, implemented by the app (a WebView in a separate process).
 * [mint] returns a session token bound to [visitorData] and a content token bound to [videoId],
 * or null when the provider is unavailable. Values are secrets: never log them.
 */
interface PoTokenMinter {
    suspend fun mint(videoId: String, visitorData: String): MintedTokens?
    suspend fun invalidate() {}
}

class MintedTokens(val sessionToken: String, val contentToken: String) {
    override fun toString() = "MintedTokens(<redacted>)"
}

/**
 * Shared InnerTubeX plumbing (MetrolistGroup/innertubex, GPL-3.0). One ktor client over our OkHttp,
 * configured as Metrolist does (JSON negotiation + gzip). Remote "Faraday" player-config hints are
 * deliberately NOT enabled (no RemotePlayerConfigStore), so only YouTube hosts are contacted.
 */
@OptIn(ExperimentalSerializationApi::class)
class InnerTubeXEngine(okHttp: OkHttpClient) {
    val http: HttpClient = HttpClient(OkHttp) {
        engine { preconfigured = okHttp }
        expectSuccess = false
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }) }
        install(ContentEncoding) { gzip(0.9F); deflate(0.8F) }
    }
    private val tube = InnerTube(http)

    /** Set by [YouTubeSource]; used to feed PO tokens into SABR sessions that demand attestation. */
    @Volatile var minter: PoTokenMinter? = null

    fun visitorData(): String? = tube.sessionSnapshot().visitorData
    private val cipher = YouTubeCipherService(http)
    private val parser = YtConfigParserImpl(http, tube, cipherService = cipher)

    fun extractor(tokens: TokenProvider?): InnerTubeExtractor =
        InnerTubeExtractor(configParser = parser, cipherService = cipher, innerTube = tube, tokenProvider = tokens)
}

/** Adapts our [PoTokenMinter] to InnerTubeX's [TokenProvider] (web BotGuard kind). */
internal class MinterTokenProvider(private val minter: PoTokenMinter) : TokenProvider {
    override val capabilities = TokenProviderCapabilities(providers = setOf(PoTokenProviderKind.WEB_BOTGUARD), usesWebView = true)

    override suspend fun getPoToken(videoId: String, visitorData: String, cookie: String?): PoTokenResult? =
        minter.mint(videoId, visitorData)?.let { PoTokenResult(it.sessionToken, it.contentToken, visitorData) }

    override suspend fun invalidateAttestation() = minter.invalidate()
}

/**
 * One InnerTubeX configuration as a playback strategy:
 *  - itx-direct      : no PO token, progressive URLs only
 *  - itx-direct-pot  : with on-device PO token, progressive URLs only (unlocks web clients)
 *  - itx-sabr-pot    : with PO token, SABR transport allowed (needs the app's SABR DataSource)
 */
class InnerTubeXStrategy(
    override val id: String,
    private val engine: InnerTubeXEngine,
    private val minter: PoTokenMinter?,
    private val allowSabr: Boolean,
    override val timeoutMs: Long,
    /** InnerTubeX client names this strategy must not use (e.g. ones another strategy already covers). */
    private val excludeClients: Set<String> = emptySet(),
) : PlaybackStrategy {
    override val description = buildString {
        append("InnerTubeX v0.11.6, ")
        append(if (minter != null) "on-device PO token" else "no PO token")
        append(if (allowSabr) ", SABR transport" else ", progressive transport")
        if (excludeClients.isNotEmpty()) append(", excludes ${excludeClients.joinToString()}")
    }

    private val mutex = Mutex()
    private var extractor: InnerTubeExtractor? = null

    private suspend fun extractor() = mutex.withLock {
        extractor ?: engine.extractor(minter?.let { MinterTokenProvider(it) }).also { extractor = it }
    }

    override suspend fun resolve(trackId: String): ResolvedStream {
        // The SABR strategy is the last resort for tracks that only exist as SABR: ask for SABR first.
        val hints = ContentHints(sabrFirst = allowSabr).withStreamCapabilities(allowHls = false, allowSabr = allowSabr, allowBoundedRange = true)
        val stream = try {
            extractor().extract(trackId, hints, excludedClients = excludeClients)
        } catch (e: StreamResolveException) {
            val kind = when (e.reason) {
                StreamResolveException.Reason.UNAVAILABLE, StreamResolveException.Reason.NO_MUSIC_VIDEO -> FailureKind.UNAVAILABLE
                StreamResolveException.Reason.AGE_RESTRICTED, StreamResolveException.Reason.EXPLICIT_UNSUPPORTED -> FailureKind.AGE_OR_SIGN_IN
                StreamResolveException.Reason.NETWORK -> FailureKind.NETWORK
                StreamResolveException.Reason.NO_PLAYABLE_STREAM, StreamResolveException.Reason.UNKNOWN -> FailureKind.UNKNOWN
            }
            val tried = e.diagnostics?.attempts?.joinToString("; ") { a ->
                // Keep client/profile/outcome only; the user agent string is noise.
                a.toString().replace(Regex("userAgent=[^,]*, "), "")
            }.orEmpty()
            throw SourceException(kind, "${e.reason}: ${e.message} [$tried]".take(4000), cause = e)
        } ?: throw SourceException(FailureKind.UNAVAILABLE, "InnerTubeX returned no stream")

        val sabr = stream.sabrBootstrap
        if (sabr != null && !allowSabr) {
            throw SourceException(FailureKind.UNKNOWN, "Client ${stream.clientName} returned a SABR-only stream")
        }
        val meta = stream.mediaMetadata
        return ResolvedStream(
            trackId = trackId,
            strategyId = id,
            url = if (sabr != null) sabr.serverAbrStreamingUrl else stream.audioUrl,
            headers = stream.headers,
            mimeType = stream.mimeType,
            bitrate = stream.bitrate,
            contentLength = stream.contentLengthBytes,
            expiresAtMs = stream.expiresAt?.toEpochMilliseconds() ?: expiryFromUrl(stream.audioUrl),
            metadata = TrackMetadata(meta?.title, meta?.author, meta?.durationSeconds?.times(1000)),
            notes = mapOf(
                "client" to stream.clientName,
                "profile" to stream.profileId,
                "itag" to stream.itag.toString(),
                "poToken" to (minter != null).toString(),
                "transport" to if (sabr != null) "SABR" else "PROGRESSIVE",
            ),
            transport = if (sabr != null) Transport.SABR else Transport.PROGRESSIVE,
            handle = sabr,
        )
    }
}
