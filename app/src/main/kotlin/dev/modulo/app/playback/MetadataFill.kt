package dev.modulo.app.playback

import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.str
import dev.modulo.source.ArtworkUrls
import dev.modulo.source.TrackMetadata
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Fills metadata a queued track is missing (e.g. a track added by id only, from an extension's
 * `Modulo.Queue.add` or a test tool) once its stream has been resolved.
 *
 * Rules: only empty fields are filled; caller-supplied values are never overridden. A title equal
 * to the video id counts as missing (that is what id-only queue entries display).
 * The thumbnail falls back to YouTube's per-video image URL on i.ytimg.com, a host the UI's CSP
 * already allows for images: `mqdefault.jpg` (16:9 without the letterbox bars of hqdefault) for
 * lists and, only alongside that fallback, `maxresdefault.jpg` as the large `artwork`. A caller's
 * own thumbnail is never paired with a guessed artwork, since they could show different images.
 */
object MetadataFill {
    fun thumbnailFor(videoId: String) = ArtworkUrls.list(ytimg(videoId))!!
    fun artworkFor(videoId: String) = ArtworkUrls.large(ytimg(videoId))!!
    private fun ytimg(videoId: String) = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    /** Returns the completed track JSON, or null if nothing was missing. */
    fun fill(track: JsonObject, videoId: String, resolved: TrackMetadata?): JsonObject? {
        val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(track)
        fun missing(key: String) = track[key].str().isNullOrBlank()

        val title = track["title"].str()
        if ((title.isNullOrBlank() || title == videoId) && !resolved?.title.isNullOrBlank()) out["title"] = JsonPrimitive(resolved!!.title)
        if (missing("artist") && !resolved?.artist.isNullOrBlank()) out["artist"] = JsonPrimitive(resolved!!.artist)
        if (missing("thumbnail")) {
            out["thumbnail"] = JsonPrimitive(thumbnailFor(videoId))
            if (missing("artwork")) out["artwork"] = JsonPrimitive(artworkFor(videoId))
        }
        if (track["durationMs"].long() == null && (resolved?.durationMs ?: 0) > 0) out["durationMs"] = JsonPrimitive(resolved!!.durationMs)
        if (missing("kind")) out["kind"] = JsonPrimitive("TRACK")
        if (missing("id")) out["id"] = JsonPrimitive(videoId)

        val result = JsonObject(out)
        return if (result == track) null else result
    }
}
