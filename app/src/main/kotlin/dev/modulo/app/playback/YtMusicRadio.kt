package dev.modulo.app.playback

import dev.modulo.app.core.arr
import dev.modulo.app.core.get
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.app.lyrics.YtMusicLyrics
import dev.modulo.source.ArtworkUrls
import dev.modulo.source.CatalogItem
import dev.modulo.source.ItemKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * "Up next" for autoplay: YouTube Music's song radio, the same source SimpMusic uses
 * (InnerTube WEB_REMIX `next` with playlistId "RDAMVM" + videoId; seen in SimpMusic 2.5.0's
 * kotlinYtmusicScraper). Music only, unlike the YouTube watch page's related videos.
 * Anonymous, so not personalised to an account.
 */
object YtMusicRadio {
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

    suspend fun upNext(http: OkHttpClient, videoId: String): List<CatalogItem> {
        require(ID.matches(videoId)) { "radio: bad videoId" }
        return withContext(Dispatchers.IO) {
            val c = http.newBuilder().followRedirects(false).cookieJar(CookieJar.NO_COOKIES).callTimeout(15, TimeUnit.SECONDS).build()
            val body = obj("videoId" to videoId, "playlistId" to "RDAMVM$videoId", "isAudioOnly" to true,
                "context" to obj("client" to YtMusicLyrics.client("WEB_REMIX", YtMusicLyrics.WEB_VERSION)))
            parse(YtMusicLyrics.post(c, "next", body, UA)).filter { it.id != videoId }
        }
    }

    /** Pure; unit-tested. */
    fun parse(root: JsonElement): List<CatalogItem> =
        YtMusicLyrics.findKey(YtMusicLyrics.findKey(root, "playlistPanelRenderer"), "contents").arr().mapNotNull { c ->
            val r = (c["playlistPanelVideoRenderer"] ?: c["playlistPanelVideoWrapperRenderer"]?.get("primaryRenderer")?.get("playlistPanelVideoRenderer")) as? JsonObject
            val id = r?.get("videoId").str()?.takeIf { ID.matches(it) } ?: return@mapNotNull null
            val runs = r["longBylineText"]?.get("runs").arr()
            // byline: "Artist & Artist • 9.1B views • 56M likes" (videos) or "Artist • Album • 2017" (songs)
            val artistRuns = runs.takeWhile { it["text"].str() != " • " }
            val artist = artistRuns.joinToString("") { it["text"].str().orEmpty() }.trim().ifEmpty { null }
            val artistId = artistRuns.firstNotNullOfOrNull { it["navigationEndpoint"]?.get("browseEndpoint")?.get("browseId").str() }
            val thumb = r["thumbnail"]?.get("thumbnails").arr().lastOrNull()?.get("url").str()
            CatalogItem(
                kind = ItemKind.TRACK, id = id, title = r["title"]?.get("runs").arr().joinToString("") { it["text"].str().orEmpty() },
                subtitle = artist, artist = artist, artistId = artistId,
                durationMs = r["lengthText"]?.get("runs").arr().firstOrNull()?.get("text").str()?.let(::clockMs),
                thumbnail = ArtworkUrls.list(thumb), artwork = ArtworkUrls.large(thumb),
            )
        }

    /** "4:42" / "1:02:03" -> ms, or null. */
    fun clockMs(s: String): Long? = s.split(':').takeIf { p -> p.size in 2..3 && p.all { it.toLongOrNull() != null } }
        ?.fold(0L) { a, x -> a * 60 + x.toLong() }?.times(1000)
}
