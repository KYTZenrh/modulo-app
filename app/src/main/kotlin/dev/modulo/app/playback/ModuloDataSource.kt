package dev.modulo.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import dev.modulo.source.ResolvedStream
import dev.modulo.source.Transport
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream

/**
 * DataSource for `modulo://youtube/<videoId>[?g=n]` URIs. Runs on ExoPlayer's loader thread.
 *
 * Open: get (or resolve) the stream, then open it at the requested byte position.
 * On HTTP 403/410: ask [StreamResolver] for a replacement (same strategy first, then others) and
 * reopen at the SAME byte position, so ExoPlayer sees no error and the playback position is kept
 * (requirement 2 / P2). If the replacement has a different byte layout after playback started,
 * throw [StreamChangedException]; the service then rebuilds the item at its current position.
 */
@OptIn(UnstableApi::class)
class ModuloDataSource(
    private val resolver: StreamResolver,
    private val http: HttpDataSource.Factory,
    private val openSabr: (ResolvedStream, Long) -> InputStream,
) : BaseDataSource(/* isNetwork = */ true) {

    private var upstream: DataSource? = null
    private var sabr: InputStream? = null
    private var uri: Uri? = null
    private var opened = false
    private var bytesRemaining = C.LENGTH_UNSET.toLong()

    class Factory(
        private val resolver: StreamResolver,
        private val http: HttpDataSource.Factory,
        private val openSabr: (ResolvedStream, Long) -> InputStream,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = ModuloDataSource(resolver, http, openSabr)
    }

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        if (dataSpec.uri.scheme != "modulo") {
            val ds = http.createDataSource(); upstream = ds
            return ds.open(dataSpec).also { opened = true }
        }
        val videoId = dataSpec.uri.lastPathSegment ?: throw IOException("Bad uri ${dataSpec.uri}")
        transferInitializing(dataSpec)
        var stream = runBlocking { resolver.get(videoId) }
        var attempt = 0
        while (true) {
            try {
                val len = openStream(stream, dataSpec)
                opened = true
                transferStarted(dataSpec)
                return len
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                closeQuietly()
                if (e.responseCode != 403 && e.responseCode != 410) throw e
                if (attempt >= 3) throw e
                resolverEvents?.forbidden(videoId, stream, e.responseCode, dataSpec.position)
                val previous = stream
                stream = runBlocking { resolver.replaceAfterForbidden(videoId, previous, attempt) }
                attempt++
                val spliceable = resolver.compatible(previous, stream)
                resolverEvents?.recovered(videoId, previous, stream, spliceable || !resolver.hasStarted(videoId))
                if (!spliceable && resolver.hasStarted(videoId)) throw StreamChangedException(videoId, stream.strategyId)
            }
        }
    }

    private fun openStream(stream: ResolvedStream, spec: DataSpec): Long = when (stream.transport) {
        Transport.PROGRESSIVE -> {
            val ds = http.createDataSource(); upstream = ds
            val real = spec.buildUpon()
                .setUri(Uri.parse(stream.url))
                .setHttpRequestHeaders(spec.httpRequestHeaders + stream.headers)
                .build()
            ds.open(real)
        }
        Transport.SABR -> {
            val input = openSabr(stream, spec.position); sabr = input
            val total = stream.contentLength
            if (total != null) (total - spec.position).also { bytesRemaining = it } else C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val n = upstream?.read(buffer, offset, length)
            ?: sabr?.read(buffer, offset, length)?.let { if (it < 0) C.RESULT_END_OF_INPUT else it }
            ?: throw IOException("Not opened")
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closeQuietly()
        if (opened) { opened = false; transferEnded() }
    }

    private fun closeQuietly() {
        runCatching { upstream?.close() }; upstream = null
        runCatching { sabr?.close() }; sabr = null
    }

    companion object {
        /** Set by the app so the data source can report recoveries to diagnostics. */
        @Volatile var resolverEvents: ResolverEvents? = null
    }
}
