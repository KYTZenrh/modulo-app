package dev.modulo.source.youtube

import dev.modulo.source.ArtistNames
import dev.modulo.source.ArtistPage
import dev.modulo.source.ArtworkUrls
import dev.modulo.source.CatalogItem
import dev.modulo.source.CatalogSource
import dev.modulo.source.CollectionPage
import dev.modulo.source.FailureKind
import dev.modulo.source.ItemKind
import dev.modulo.source.SearchFilter
import dev.modulo.source.Section
import dev.modulo.source.SourceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory as Q
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * Catalog (search / browse) backed by NewPipeExtractor's YouTube Music support (GPL-3.0).
 * Collection and artist ids are the YouTube URLs NewPipe returns; track ids are video ids.
 */
class NewPipeCatalog(private val http: OkHttpClient) : CatalogSource {
    private val yt get() = ServiceList.YouTube

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        NewPipeStrategy.ensureInit(http)
        try { block() } catch (e: SourceException) { throw e } catch (e: Exception) {
            throw SourceException(FailureKind.NETWORK.takeIf { e is java.io.IOException } ?: FailureKind.PARSE, "${e::class.simpleName}: ${e.message}", cause = e)
        }
    }

    override suspend fun search(query: String, filter: SearchFilter): List<CatalogItem> = io {
        val f = when (filter) {
            SearchFilter.SONGS -> Q.MUSIC_SONGS; SearchFilter.VIDEOS -> Q.MUSIC_VIDEOS
            SearchFilter.ALBUMS -> Q.MUSIC_ALBUMS; SearchFilter.PLAYLISTS -> Q.MUSIC_PLAYLISTS
            SearchFilter.ARTISTS -> Q.MUSIC_ARTISTS
        }
        val ex = yt.getSearchExtractor(query, listOf(f), "")
        ex.fetchPage()
        ex.initialPage.items.mapNotNull { map(it, if (filter == SearchFilter.ALBUMS) ItemKind.ALBUM else ItemKind.PLAYLIST) }
    }

    override suspend fun suggestions(query: String): List<String> = io {
        if (query.isBlank()) emptyList() else yt.suggestionExtractor.suggestionList(query).take(8)
    }

    override suspend fun home(): List<Section> = io {
        val kiosk = yt.kioskList.getExtractorById("trending_music", null)
        kiosk.fetchPage()
        val items = kiosk.initialPage.items.mapNotNull { map(it, ItemKind.PLAYLIST) }
        listOf(Section(kiosk.name ?: "Trending music", items)).filter { it.items.isNotEmpty() }
    }

    override suspend fun collection(id: String, kind: ItemKind): CollectionPage = io {
        val ex = yt.getPlaylistExtractor(id)
        ex.fetchPage()
        val cover = best(runCatching { ex.thumbnails }.getOrNull())
        CollectionPage(
            kind = kind, id = id, title = ex.name,
            subtitle = runCatching { ex.uploaderName }.getOrNull(),
            thumbnail = ArtworkUrls.list(cover), artwork = ArtworkUrls.large(cover),
            tracks = ex.initialPage.items.mapNotNull { map(it, ItemKind.PLAYLIST) }.filter { it.kind == ItemKind.TRACK },
        )
    }

    override suspend fun artist(id: String): ArtistPage = io {
        val ch = yt.getChannelExtractor(if (id.startsWith("UC")) "https://www.youtube.com/channel/$id" else id)   // YouTube Music data has bare ids
        ch.fetchPage()
        val sections = mutableListOf<Section>()
        val wanted = listOf(ChannelTabs.TRACKS to "Songs", ChannelTabs.VIDEOS to "Videos", ChannelTabs.ALBUMS to "Albums", ChannelTabs.PLAYLISTS to "Playlists")
        for ((tab, title) in wanted) {
            val handler = ch.tabs.firstOrNull { it.contentFilters.firstOrNull() == tab } ?: continue
            runCatching {
                val tx = yt.getChannelTabExtractor(handler)
                tx.fetchPage()
                val items = tx.initialPage.items.mapNotNull { map(it, if (tab == ChannelTabs.ALBUMS) ItemKind.ALBUM else ItemKind.PLAYLIST) }
                if (items.isNotEmpty()) sections += Section(title, items.take(30))
            }
            if (sections.size >= 3) break
        }
        val name = ch.name.removeSuffix(" - Topic")
        if (sections.isEmpty()) {
            // YouTube Music artists are often auto-generated "Topic" channels, which NewPipe exposes
            // without tabs. Fall back to music searches restricted to this exact artist name.
            fun mine(items: List<CatalogItem>) = items.filter { it.artist.equals(name, ignoreCase = true) || it.artist?.startsWith("$name ", ignoreCase = true) == true }
            fun run(f: String, kind: ItemKind): List<CatalogItem> = runCatching {
                val ex = yt.getSearchExtractor(name, listOf(f), ""); ex.fetchPage()
                ex.initialPage.items.mapNotNull { map(it, kind) }
            }.getOrDefault(emptyList())
            mine(run(Q.MUSIC_SONGS, ItemKind.PLAYLIST)).takeIf { it.isNotEmpty() }?.let { sections += Section("Songs", it) }
            mine(run(Q.MUSIC_ALBUMS, ItemKind.ALBUM)).takeIf { it.isNotEmpty() }?.let { sections += Section("Albums", it) }
        }
        val avatar = best(runCatching { ch.avatars }.getOrNull())
        ArtistPage(id = id, name = name, thumbnail = ArtworkUrls.list(avatar), artwork = ArtworkUrls.large(avatar), sections = sections)
    }

    override suspend fun related(trackId: String): List<CatalogItem> = io {
        val ex = yt.getStreamExtractor("https://www.youtube.com/watch?v=$trackId")
        ex.fetchPage()
        ex.relatedItems?.items.orEmpty().mapNotNull { map(it, ItemKind.PLAYLIST) }.filter { it.kind == ItemKind.TRACK }
    }

    private fun map(item: InfoItem, collectionKind: ItemKind): CatalogItem? = when (item) {
        is StreamInfoItem -> {
            if (item.streamType == StreamType.LIVE_STREAM) null else {
                val vid = runCatching { yt.streamLHFactory.getId(item.url) }.getOrNull() ?: return null
                // Some YouTube Music video results carry the upload date in the uploader field ("4 Apr 2013").
                val uploader = item.uploaderName?.takeUnless { ArtistNames.isDateLike(it) }
                CatalogItem(
                    kind = ItemKind.TRACK, id = vid, title = item.name,
                    subtitle = item.uploaderName, artist = uploader, artistId = item.uploaderUrl.takeIf { uploader != null },
                    durationMs = item.duration.takeIf { it > 0 }?.times(1000),
                    thumbnail = list(item.thumbnails), artwork = large(item.thumbnails),
                )
            }
        }
        is PlaylistInfoItem -> CatalogItem(
            kind = collectionKind, id = item.url, title = item.name,
            subtitle = listOfNotNull(item.uploaderName, item.streamCount.takeIf { it > 0 }?.let { "$it tracks" }).joinToString(" · "),
            artist = item.uploaderName, thumbnail = list(item.thumbnails), artwork = large(item.thumbnails),
        )
        is ChannelInfoItem -> CatalogItem(kind = ItemKind.ARTIST, id = item.url, title = item.name,
            thumbnail = list(item.thumbnails), artwork = large(item.thumbnails))
        else -> null
    }

    /** List-size and large variants of the biggest image NewPipe reported (see [ArtworkUrls]). */
    private fun list(images: List<Image>?) = ArtworkUrls.list(best(images))
    private fun large(images: List<Image>?) = ArtworkUrls.large(best(images))

    private fun best(images: List<Image>?): String? =
        images?.maxByOrNull { it.width.takeIf { w -> w > 0 } ?: it.height }?.url?.let { if (it.startsWith("//")) "https:$it" else it }
}
