package dev.modulo.app.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Local library: liked tracks, local playlists, play history. Tracks are stored as the catalog
 * item JSON the UI passed in ({id,title,artist,artistId,durationMs,thumbnail}).
 */
class Library(dir: File) {
    private val file = JsonFile(File(dir, "library.json"))
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    private var likes = mutableListOf<JsonObject>()
    private var playlists = mutableListOf<JsonObject>()
    private var history = mutableListOf<JsonObject>()

    init {
        val j = file.read()
        likes = j["likes"].arr().filterIsInstance<JsonObject>().toMutableList()
        playlists = j["playlists"].arr().filterIsInstance<JsonObject>().toMutableList()
        history = j["history"].arr().filterIsInstance<JsonObject>().toMutableList()
    }

    fun listen(l: (String) -> Unit) { listeners += l }
    fun unlisten(l: (String) -> Unit) { listeners -= l }
    private fun save(what: String) {
        file.write(obj("likes" to likes, "playlists" to playlists, "history" to history))
        listeners.forEach { it(what) }
    }

    @Synchronized fun likes(): List<JsonObject> = likes.toList()
    @Synchronized fun isLiked(id: String) = likes.any { it["id"].str() == id }

    @Synchronized fun setLiked(track: JsonObject, liked: Boolean) {
        val id = requireNotNull(track["id"].str()) { "track.id required" }
        likes.removeAll { it["id"].str() == id }
        if (liked) likes.add(0, clean(track))
        save("likes")
    }

    @Synchronized fun playlists(): List<JsonObject> = playlists.map { p ->
        JsonObject(p + ("count" to JsonPrimitive(p["tracks"].arr().size)))
    }

    @Synchronized fun playlist(id: String): JsonObject? = playlists.firstOrNull { it["id"].str() == id }

    @Synchronized fun createPlaylist(name: String): JsonObject {
        require(name.isNotBlank() && name.length <= 100) { "Playlist name must be 1-100 characters" }
        val p = obj("id" to UUID.randomUUID().toString(), "name" to name.trim(), "tracks" to emptyList<Any>())
        playlists.add(p); save("playlists"); return p
    }

    @Synchronized fun renamePlaylist(id: String, name: String) = edit(id) { it + ("name" to JsonPrimitive(name.trim())) }
    @Synchronized fun deletePlaylist(id: String) { require(playlists.removeAll { it["id"].str() == id }) { "No playlist $id" }; save("playlists") }

    @Synchronized fun addToPlaylist(id: String, track: JsonObject) = edit(id) {
        it + ("tracks" to JsonArray(it["tracks"].arr() + clean(track)))
    }

    @Synchronized fun removeFromPlaylist(id: String, index: Int) = edit(id) {
        val t = it["tracks"].arr().toMutableList(); require(index in t.indices) { "Bad index" }; t.removeAt(index)
        it + ("tracks" to JsonArray(t))
    }

    private fun edit(id: String, f: (Map<String, JsonElement>) -> Map<String, JsonElement>) {
        val i = playlists.indexOfFirst { it["id"].str() == id }
        require(i >= 0) { "No playlist $id" }
        playlists[i] = JsonObject(f(playlists[i])); save("playlists")
    }

    /**
     * Records a track start. The entry moves to the front (history stays de-duplicated, max
     * [HISTORY_MAX]); `playCount` counts starts of the same track id while it stays in history.
     */
    @Synchronized fun addHistory(track: JsonObject, now: Long = System.currentTimeMillis()) {
        history = withPlay(history, track, now) ?: return
        save("history")
    }

    @Synchronized fun history(): List<JsonObject> = history.toList()

    @Synchronized fun export(): JsonObject = obj("likes" to likes, "playlists" to playlists, "history" to history)
    @Synchronized fun isEmpty() = likes.isEmpty() && playlists.isEmpty() && history.isEmpty()

    /** Merges: nothing on this phone is removed; for a playlist that exists in both, the one here stays. */
    @Synchronized fun import(j: JsonObject) {
        fun merge(mine: List<JsonObject>, key: String) = (mine + j[key].arr().filterIsInstance<JsonObject>().filter { it["id"].str() != null }).distinctBy { it["id"].str() }
        likes = merge(likes, "likes").toMutableList()
        playlists = merge(playlists, "playlists").toMutableList()
        history = merge(history, "history").sortedByDescending { it["playedAt"].long() ?: 0L }.take(HISTORY_MAX).toMutableList()
        save("all")
    }

    private fun clean(t: JsonObject) = JsonObject(t.filterKeys { it in TRACK_KEYS })

    companion object {
        val TRACK_KEYS = setOf("kind", "id", "title", "subtitle", "artist", "artistId", "durationMs", "thumbnail", "artwork")
        const val HISTORY_MAX = 200

        /**
         * Pure history update: [track] (cleaned) moves to the front with `playedAt` = [now] and
         * `playCount` = previous count + 1 (entries written before counts existed count as 1 play).
         * Returns null when the track has no id.
         */
        fun withPlay(history: List<JsonObject>, track: JsonObject, now: Long): MutableList<JsonObject>? {
            val id = track["id"].str() ?: return null
            val old = history.firstOrNull { it["id"].str() == id }
            val count = (old?.let { it["playCount"].long() ?: 1L } ?: 0L) + 1
            val entry = JsonObject(JsonObject(track.filterKeys { it in TRACK_KEYS }) +
                ("playedAt" to JsonPrimitive(now)) + ("playCount" to JsonPrimitive(count)))
            return (listOf(entry) + history.filter { it["id"].str() != id }).take(HISTORY_MAX).toMutableList()
        }
    }
}
