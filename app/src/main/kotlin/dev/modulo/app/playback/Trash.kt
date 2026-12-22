package dev.modulo.app.playback

import dev.modulo.app.addons.AddonManager
import dev.modulo.app.core.Wrapped
import dev.modulo.app.core.get
import dev.modulo.app.core.str
import kotlinx.serialization.json.JsonObject

/**
 * What the Trash bin add-on's list blocks. The add-on alone can only skip a song once it is playing;
 * the player uses this to keep trashed songs out of the queue. Off with the add-on.
 * [data] is the add-on's own record: {songs: {id: {title, artist}}, artists: {key: {name, artistId}}}.
 */
class Trash(data: JsonObject?) {
    private val songs = (data["songs"] as? JsonObject).orEmpty()
    private val uploads = songs.values.mapNotNullTo(HashSet()) { s -> (s as? JsonObject)?.takeIf { it["artist"].str()?.isNotBlank() == true }?.let(Mix::song) }
    private val artists = (data["artists"] as? JsonObject).orEmpty().values.filterIsInstance<JsonObject>()
    private val artistIds = artists.mapNotNullTo(HashSet()) { channel(it["artistId"].str()) }
    private val names = artists.mapNotNullTo(HashSet()) { nameKey(it["name"].str()) }

    val isEmpty get() = songs.isEmpty() && artists.isEmpty()

    /** True for a trashed song (also another upload of it) and for any song a trashed artist is on. */
    fun has(t: JsonObject): Boolean = !isEmpty && (t["id"].str() in songs || Mix.song(t) in uploads ||
        channel(t["artistId"].str()) in artistIds || nameKey(t["artist"].str() ?: t["subtitle"].str()) in names || Mix.artists(t).any(names::contains))

    /** Artist ids come as a bare channel id or as a channel URL. */
    private fun channel(id: String?) = id?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { null }
    private fun nameKey(n: String?) = n?.let { Wrapped.cleanArtist(it.trim()) }?.let(Wrapped::key)?.ifEmpty { null }

    companion object {
        const val ADDON = "trashbin"
        fun load(addons: AddonManager) = Trash(if (addons.isEnabled(ADDON)) runCatching { addons.storageGet(ADDON, "trash") as? JsonObject }.getOrNull() else null)
    }
}
