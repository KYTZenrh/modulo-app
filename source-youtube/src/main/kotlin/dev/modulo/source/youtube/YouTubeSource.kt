package dev.modulo.source.youtube

import dev.modulo.source.ChainResult
import dev.modulo.source.MusicSource
import dev.modulo.source.PlaybackStrategy
import dev.modulo.source.StrategyChain
import dev.modulo.source.StrategyHealthSnapshot
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * YouTube implementation of [MusicSource] (approved engine order, 2026-11-12):
 *  1. itx-direct        InnerTubeX, no PO token, progressive
 *  2. itx-direct-pot    InnerTubeX + on-device PO token, progressive   (only if a minter is supplied)
 *  3. newpipe           NewPipeExtractor
 *  4. minimal-visionos  own minimal client (backup / canary)
 *  5. itx-sabr-pot      InnerTubeX + PO token, SABR transport          (only if a minter is supplied; off by default)
 */
class YouTubeSource(
    http: OkHttpClient = defaultHttp(),
    minter: PoTokenMinter? = null,
    isEnabled: (String) -> Boolean = { it != SABR_ID },
    defaultTimeoutMs: Long? = null,
) : MusicSource {
    override val id = "youtube"

    val engine = InnerTubeXEngine(http).also { it.minter = minter }

    override val strategies: List<PlaybackStrategy> = buildList {
        add(InnerTubeXStrategy("itx-direct", engine, null, allowSabr = false, timeoutMs = 6_000))
        // The PO-token strategies skip VISIONOS: strategies 1, 3 and 4 already use it, so these add real client diversity.
        if (minter != null) add(InnerTubeXStrategy("itx-direct-pot", engine, minter, allowSabr = false, timeoutMs = 12_000, excludeClients = NO_TOKEN_CLIENTS))
        add(NewPipeStrategy(http))
        add(MinimalVisionOsStrategy(http))
        if (minter != null) add(InnerTubeXStrategy(SABR_ID, engine, minter, allowSabr = true, timeoutMs = 12_000, excludeClients = NO_TOKEN_CLIENTS))
    }

    val chain = StrategyChain(strategies, isEnabled, defaultTimeoutMs)

    override suspend fun resolve(trackId: String, onlyStrategy: String?, preferFirst: String?, exclude: Set<String>): ChainResult {
        require(VIDEO_ID.matches(trackId)) { "Not a YouTube video id: $trackId" }
        return chain.resolve(trackId, onlyStrategy, preferFirst, exclude)
    }

    override fun health(): List<StrategyHealthSnapshot> = chain.snapshot()

    companion object {
        const val SABR_ID = "itx-sabr-pot"
        val NO_TOKEN_CLIENTS = setOf("VISIONOS")
        val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
