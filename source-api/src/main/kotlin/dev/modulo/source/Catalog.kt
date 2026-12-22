package dev.modulo.source

/** What a catalog entry points at. Tracks use the source's track id; collections use an opaque id (URL). */
enum class ItemKind { TRACK, ALBUM, PLAYLIST, ARTIST }

data class CatalogItem(
    val kind: ItemKind,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val durationMs: Long? = null,
    /** List-size image (~300-544 px). See [ArtworkUrls]. */
    val thumbnail: String? = null,
    /** Large image (>= 1000 px where the host has one) for the now-playing screen and notification. */
    val artwork: String? = null,
)

data class Section(val title: String, val items: List<CatalogItem>)

data class CollectionPage(
    val kind: ItemKind,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnail: String? = null,
    val artwork: String? = null,
    val tracks: List<CatalogItem>,
)

data class ArtistPage(
    val id: String,
    val name: String,
    val thumbnail: String? = null,
    val artwork: String? = null,
    val sections: List<Section>,
)

enum class SearchFilter { SONGS, VIDEOS, ALBUMS, PLAYLISTS, ARTISTS }

/** Browsing/search side of a source. Separate from [MusicSource] so either can be swapped independently. */
interface CatalogSource {
    suspend fun search(query: String, filter: SearchFilter): List<CatalogItem>
    suspend fun suggestions(query: String): List<String>
    suspend fun home(): List<Section>
    suspend fun collection(id: String, kind: ItemKind): CollectionPage
    suspend fun artist(id: String): ArtistPage
    /** Tracks related to [trackId] (used for "radio"/autoplay). */
    suspend fun related(trackId: String): List<CatalogItem>
}
