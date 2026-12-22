package dev.modulo.source.youtube

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import kotlin.system.exitProcess

/**
 * Desktop probe: runs each strategy on its own for each video id, then fetches real media bytes
 * (first 256 KiB, and 256 KiB from the middle of the file) with the headers the strategy returned.
 * This is evidence from a PC on this network, NOT from the phone. Usage:
 *   gradlew :source-youtube:run --args="dQw4w9WgXcQ kJQP7kiw5Fk"
 */
fun main(args: Array<String>): Unit = runBlocking {
    if (args.isEmpty()) { System.err.println("usage: Probe <videoId> [...]"); exitProcess(2) }
    // PROBE_NET=1 logs every request made through the shared OkHttp client (all three engines use it),
    // so we can audit exactly which hosts are contacted. Query strings are dropped from the log.
    val http = if (System.getenv("PROBE_NET") != null) {
        YouTubeSource.defaultHttp().newBuilder().addInterceptor { chain ->
            val r = chain.request()
            val resp = chain.proceed(r)
            System.err.println("NET ${r.method} ${r.url.host}${r.url.encodedPath.take(70)} -> ${resp.code} ${resp.header("Content-Type") ?: ""}")
            resp
        }.build()
    } else YouTubeSource.defaultHttp()
    if (args[0] == "--tabs") { debugTabs(http, args[1]); Runtime.getRuntime().halt(0) }
    if (args[0] == "--catalog") { catalogProbe(http, args.drop(1).joinToString(" ")); Runtime.getRuntime().halt(0) }
    val source = YouTubeSource(http, isEnabled = { true }, defaultTimeoutMs = 30_000)
    println("trackId\tstrategy\tresult\tresolveMs\tfirstChunk\tmidChunk\tdetail")
    for (id in args) for (s in source.strategies) {
        val t0 = System.nanoTime()
        val r = source.resolve(id, s.id)
        val resolveMs = (System.nanoTime() - t0) / 1_000_000
        val stream = r.stream
        if (stream == null) {
            val a = r.attempts.single()
            val limit = if (System.getenv("PROBE_VERBOSE") != null) Int.MAX_VALUE else 300
            println("$id\t${s.id}\tFAIL:${a.failure}\t$resolveMs\t-\t-\t${a.message?.replace('\n', ' ')?.take(limit)}")
            continue
        }
        fun fetch(from: Long): String {
            val t = System.nanoTime()
            val req = Request.Builder().url(stream.url).apply {
                stream.headers.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=$from-${from + 262_143}")
            }.build()
            return try {
                http.newCall(req).execute().use { resp ->
                    val n = resp.body.bytes().size
                    "HTTP ${resp.code} ${n}B ${(System.nanoTime() - t) / 1_000_000}ms"
                }
            } catch (e: Exception) { "ERR ${e::class.simpleName}: ${e.message}" }
        }
        val first = fetch(0)
        val mid = stream.contentLength?.let { fetch(it / 2) } ?: "len?"
        println(
            "$id\t${s.id}\tOK\t$resolveMs\t$first\t$mid\t" +
                "${stream.mimeType} ${stream.bitrate}bps expires=${stream.expiresAtMs} " +
                "title=\"${stream.metadata.title}\" ${stream.notes}",
        )
    }
    System.out.flush()
    Runtime.getRuntime().halt(0) // InnerTubeX/OkHttp leave non-daemon threads; end the probe explicitly.
}

/** `--catalog <query>`: exercises search (all filters), an album, an artist, related and home. */
private suspend fun catalogProbe(http: okhttp3.OkHttpClient, query: String) {
    val c = NewPipeCatalog(http)
    fun line(s: String) = println(s.take(160))
    for (f in dev.modulo.source.SearchFilter.entries) {
        val t0 = System.currentTimeMillis()
        val r = runCatching { c.search(query, f) }
        line("search[$f] ${System.currentTimeMillis() - t0}ms -> " + r.fold({ "${it.size} items; first=${it.firstOrNull()}" }, { "ERR $it" }))
    }
    line("suggestions -> " + runCatching { c.suggestions(query) }.fold({ it.toString() }, { "ERR $it" }))
    val album = runCatching { c.search(query, dev.modulo.source.SearchFilter.ALBUMS).first() }.getOrNull()
    if (album != null) line("album ${album.title} -> " + runCatching { c.collection(album.id, album.kind) }.fold({ "${it.tracks.size} tracks; first=${it.tracks.firstOrNull()?.title}" }, { "ERR $it" }))
    val artist = runCatching { c.search(query, dev.modulo.source.SearchFilter.ARTISTS).first() }.getOrNull()
    if (artist != null) line("artist ${artist.title} -> " + runCatching { c.artist(artist.id) }.fold({ p -> p.sections.joinToString { "${it.title}:${it.items.size}" } }, { "ERR $it" }))
    line("related(dQw4w9WgXcQ) -> " + runCatching { c.related("dQw4w9WgXcQ") }.fold({ "${it.size} items; first=${it.firstOrNull()?.title}" }, { "ERR $it" }))
    line("home -> " + runCatching { c.home() }.fold({ s -> s.joinToString { "${it.title}:${it.items.size}" } }, { "ERR $it" }))
}

internal fun debugTabs(http: okhttp3.OkHttpClient, url: String) {
    NewPipeStrategy.ensureInit(http)
    val ch = org.schabi.newpipe.extractor.ServiceList.YouTube.getChannelExtractor(url)
    ch.fetchPage()
    println("tabs for ${ch.name}: " + ch.tabs.joinToString { "${it.contentFilters} ${it.url}" })
}
