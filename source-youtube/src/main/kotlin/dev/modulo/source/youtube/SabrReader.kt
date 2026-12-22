package dev.modulo.source.youtube

import com.metrolist.innertubex.sabr.SabrAudioStream
import com.metrolist.innertubex.sabr.SabrBootstrap
import dev.modulo.source.ResolvedStream
import dev.modulo.source.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream

/**
 * Blocking byte reader over an InnerTubeX SABR audio session, for use from a Media3 DataSource
 * (which runs on ExoPlayer's loader thread).
 *
 * SABR is time-addressed while ExoPlayer seeks by byte offset. Phase-2 approach (simple, correct,
 * wasteful): every open starts the session at t=0 and discards bytes up to the requested offset.
 * For a 3-6 MB audio file that costs at most one extra download of the skipped part on seek.
 */
class SabrReader private constructor(private val bootstrap: SabrBootstrap, engine: InnerTubeXEngine, private var skip: Long) : InputStream() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val chunks = Channel<Result<ByteArray>>(capacity = 8)
    private var current: ByteArray = ByteArray(0)
    private var offset = 0
    private var finished = false

    init {
        // When the server asks for attestation mid-stream, mint a content-bound PO token on device.
        val supplier: (suspend () -> ByteArray?)? = engine.minter?.let { m ->
            suspend {
                val visitor = engine.visitorData()
                if (visitor.isNullOrBlank()) null
                else m.mint(bootstrap.videoId, visitor)?.contentToken?.let { java.util.Base64.getUrlDecoder().decode(it.trimEnd('=')) }
            }
        }
        @OptIn(com.metrolist.innertubex.sabr.ExperimentalSabrApi::class)
        val stream = SabrAudioStream(engine.http, bootstrap, tokenSupplier = supplier)
        scope.launch {
            try {
                stream.bytes().collect { chunks.send(Result.success(it)) }
                chunks.close()
            } catch (t: Throwable) {
                chunks.send(Result.failure(t)); chunks.close()
            }
        }
    }

    val contentLength: Long? get() = bootstrap.contentLengthBytes

    private fun fill(): Boolean {
        while (offset >= current.size) {
            if (finished) return false
            val next = runBlocking { chunks.receiveCatching() }
            val r = next.getOrNull() ?: run { finished = true; return false }
            current = r.getOrElse { throw IOException("SABR session failed: ${it.message}", it) }
            offset = 0
            if (skip > 0) {
                val drop = minOf(skip, current.size.toLong()).toInt()
                offset = drop; skip -= drop
            }
        }
        return true
    }

    override fun read(): Int = if (!fill()) -1 else current[offset++].toInt() and 0xff

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, current.size - offset)
        System.arraycopy(current, offset, b, off, n)
        offset += n
        return n
    }

    override fun close() { scope.cancel(); chunks.cancel() }

    companion object {
        /** Opens [stream] (which must be [Transport.SABR]) positioned at byte [position]. */
        fun open(stream: ResolvedStream, engine: InnerTubeXEngine, position: Long): SabrReader {
            require(stream.transport == Transport.SABR) { "Not a SABR stream" }
            val bootstrap = stream.handle as? SabrBootstrap ?: throw IOException("SABR handle missing")
            return SabrReader(bootstrap, engine, position)
        }
    }
}
