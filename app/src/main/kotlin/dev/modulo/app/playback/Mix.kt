package dev.modulo.app.playback

import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.str
import dev.modulo.app.core.Wrapped
import kotlinx.serialization.json.JsonObject

/**
 * Picks what autoplay adds after a song: mostly songs from its radio (same style), with a liked song
 * in every [FAV_EVERY]th place. A liked song only qualifies when it is on that radio or its artist
 * is, which is what keeps it in style (YouTube Music exposes no genre). Nothing queued or played
 * recently comes back, also not as another upload of the same song.
 */
object Mix {
    const val FAV_EVERY = 4
    private const val RECENT = 50

    /** Pure; unit-tested. [history] is newest first. May return fewer than [count]. */
    fun pick(seed: JsonObject?, radio: List<JsonObject>, likes: List<JsonObject>, history: List<JsonObject>, queued: List<JsonObject>, count: Int = 10): List<JsonObject> {
        val blocked = (queued + history.take(RECENT) + listOfNotNull(seed)).flatMapTo(HashSet()) { listOf(it["id"].str(), song(it)) }
        val radioIds = radio.mapTo(HashSet()) { it["id"].str() }
        val radioArtists = (radio + listOfNotNull(seed)).flatMapTo(HashSet()) { artists(it) }
        val likedKeys = likes.flatMapTo(HashSet()) { listOf(it["id"].str(), song(it)) }
        val lastPlayed = history.associate { it["id"].str() to (it["playedAt"].long() ?: 0L) }
        val favs = ArrayDeque(likes.shuffled().filter { it["id"].str() in radioIds || artists(it).any(radioArtists::contains) }
            .sortedBy { lastPlayed[it["id"].str()] ?: 0L }.distinctBy { artists(it).firstOrNull() ?: it["id"].str() })
        val fresh = ArrayDeque(radio.filter { it["id"].str() !in likedKeys && song(it) !in likedKeys })
        val out = ArrayList<JsonObject>()
        fun take(from: ArrayDeque<JsonObject>): Boolean {
            while (from.isNotEmpty()) {
                val t = from.removeFirst()
                if (t["id"].str() in blocked || song(t) in blocked) continue
                blocked += t["id"].str(); blocked += song(t); out += t
                return true
            }
            return false
        }
        while (out.size < count) {
            val wantFav = out.size % FAV_EVERY == FAV_EVERY - 2
            if (!(wantFav && take(favs)) && !take(fresh)) break
        }
        return out
    }

    /** Same song across uploads: "Hello (Official Video)" by AdeleVEVO = "Hello" by Adele. */
    internal fun song(t: JsonObject): String? {
        val title = t["title"].str()?.replace(Regex("""\([^)]*\)|\[[^\]]*]"""), "")?.let(Wrapped::key)?.ifEmpty { null } ?: return t["id"].str()
        return title + "|" + (artists(t).firstOrNull() ?: "")
    }

    internal fun artists(t: JsonObject): List<String> = (t["artist"].str() ?: t["subtitle"].str()).orEmpty()
        .split(Regex(""",|&| • | x | feat\.? | ft\.? """, RegexOption.IGNORE_CASE)).mapNotNull { Wrapped.cleanArtist(it.trim())?.let(Wrapped::key)?.ifEmpty { null } }
}
