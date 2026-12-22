package dev.modulo.app.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.JSON
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.source.ArtistNames
import dev.modulo.source.CatalogItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Main-process player API used by the UI bridge, extensions (via the bridge) and the harness.
 * Talks to [PlaybackService] through a Media3 [MediaController]. All calls must be on the main thread.
 */
class PlayerHub(private val app: ModuloApp) {
    private val main = Handler(Looper.getMainLooper())
    private var future: ListenableFuture<MediaController>? = null
    private val ready = CompletableDeferred<MediaController>()
    private val listeners = CopyOnWriteArrayList<(String, JsonObject) -> Unit>()

    /** elapsedRealtime when the user asked for a track (time-to-first-audio starts here). */
    val requestedAt = ConcurrentHashMap<String, Long>()
    @Volatile var expiryForcedAt: Pair<Long, Long>? = null
    @Volatile private var lastError: JsonObject? = null

    // Sleep timer (native, so it works with the screen off and the UI closed).
    private var sleepEndsAt = 0L
    private var sleepEndOfTrack = false
    private val sleepRunnable = Runnable { controller()?.pause(); clearSleep(); emit("sleep", sleepState()) }

    fun listen(l: (String, JsonObject) -> Unit) { listeners += l }
    fun unlisten(l: (String, JsonObject) -> Unit) { listeners -= l }
    private fun emit(type: String, data: JsonObject) = main.post { listeners.forEach { runCatching { it(type, data) } } }

    fun connect() {
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        future = MediaController.Builder(app, token).buildAsync().also { f ->
            f.addListener({
                val c = f.get()
                c.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        // "End of this track": only a real end (auto-advance / repeat), not queue edits
                        // or the service's metadata refresh of the same item.
                        val ended = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                        if (sleepEndOfTrack && ended) { c.pause(); clearSleep(); emit("sleep", sleepState()) }
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (sleepEndOfTrack && state == Player.STATE_ENDED) { clearSleep(); emit("sleep", sleepState()) }
                    }
                    override fun onEvents(player: Player, events: Player.Events) { emit("state", state()) }
                })
                ready.complete(c)
                emit("state", state())
            }, { main.post(it) })
        }
    }

    suspend fun await(): MediaController { connect(); return ready.await() }
    private fun controller(): MediaController? = if (ready.isCompleted) ready.getCompleted() else null
    private fun c(): MediaController = controller() ?: throw IllegalStateException("Player not connected yet")

    /** Called by the service for changes the controller may report late (errors, readiness). */
    fun onServiceEvent() = emit("state", state())

    fun reportError(videoId: String?, message: String, kind: String, attempts: String?) {
        val e = obj("videoId" to videoId, "message" to message, "kind" to kind, "attempts" to attempts, "ts" to System.currentTimeMillis())
        lastError = e
        emit("error", e)
    }

    // ---- commands ----
    fun playTracks(tracks: List<JsonObject>, startIndex: Int = 0, startPositionMs: Long = 0) {
        require(tracks.isNotEmpty()) { "No tracks" }
        require(startIndex in tracks.indices) { "Bad start index" }
        val c = c()
        val keep = wanted(tracks)
        val start = tracks.take(startIndex).count { it in keep }.coerceAtMost(keep.lastIndex)
        lastError = null
        keep[start]["id"].str()?.let { requestedAt[it] = SystemClock.elapsedRealtime() }
        c.setMediaItems(keep.map { mediaItem(it) }, start, if (keep[start] == tracks[startIndex]) startPositionMs else 0)
        c.prepare(); c.play()
    }

    fun enqueue(tracks: List<JsonObject>, next: Boolean) {
        val c = c()
        val items = wanted(tracks).map { mediaItem(it) }
        if (c.mediaItemCount == 0) { playTracks(tracks); return }
        if (next) c.addMediaItems(c.currentMediaItemIndex + 1, items) else c.addMediaItems(items)
    }

    /** Without what is in the trash bin; an error the UI shows when nothing is left. */
    private fun wanted(tracks: List<JsonObject>): List<JsonObject> {
        if (app.harness.isRunning) return tracks
        val trash = Trash.load(app.addons)
        return tracks.filterNot(trash::has).ifEmpty { throw IllegalStateException("In the trash bin. Untrash it from the song's menu to play it.") }
    }

    fun skipTo(index: Int) {
        val c = c(); require(index in 0 until c.mediaItemCount) { "Bad index" }
        requestedAt[c.getMediaItemAt(index).mediaId] = SystemClock.elapsedRealtime()
        c.seekTo(index, 0); c.prepare(); c.play()
    }

    fun removeAt(index: Int) { val c = c(); require(index in 0 until c.mediaItemCount) { "Bad index" }; c.removeMediaItem(index) }
    fun move(from: Int, to: Int) { val c = c(); require(from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount) { "Bad index" }; c.moveMediaItem(from, to) }
    fun clearQueue() = c().clearMediaItems()
    fun play() { val c = c(); if (c.playbackState == Player.STATE_IDLE) c.prepare(); c.play() }
    fun pause() = c().pause()
    fun toggle() { val c = c(); if (c.isPlaying) c.pause() else play() }
    fun next() { val c = c(); if (c.hasNextMediaItem()) { requestedAt[c.getMediaItemAt(c.nextMediaItemIndex).mediaId] = SystemClock.elapsedRealtime(); c.seekToNextMediaItem() } }
    fun previous() = c().seekToPrevious()
    fun seek(ms: Long) = c().seekTo(ms.coerceAtLeast(0))
    fun setRepeat(mode: String) { c().repeatMode = when (mode) { "one" -> Player.REPEAT_MODE_ONE; "all" -> Player.REPEAT_MODE_ALL; "off" -> Player.REPEAT_MODE_OFF; else -> throw IllegalArgumentException("repeat must be off|one|all") } }
    fun setShuffle(on: Boolean) { c().shuffleModeEnabled = on }
    /** Playback speed (pitch follows speed, Media3 default). Clamped to [MIN_SPEED]..[MAX_SPEED]; returns the applied value. */
    fun setSpeed(speed: Double): Float { val v = clampSpeed(speed); c().setPlaybackSpeed(v); return v }
    fun speed(): Float = controller()?.playbackParameters?.speed ?: 1f

    fun sleep(minutes: Int?, endOfTrack: Boolean) {
        clearSleep()
        when {
            endOfTrack -> sleepEndOfTrack = true
            minutes != null -> { require(minutes in 1..600) { "minutes must be 1-600" }; sleepEndsAt = System.currentTimeMillis() + minutes * 60_000L; main.postDelayed(sleepRunnable, minutes * 60_000L) }
        }
        emit("sleep", sleepState())
    }
    private fun clearSleep() { main.removeCallbacks(sleepRunnable); sleepEndsAt = 0; sleepEndOfTrack = false }
    fun sleepState() = obj("endsAt" to sleepEndsAt.takeIf { it > 0 }, "endOfTrack" to sleepEndOfTrack)

    // ---- state ----
    fun state(): JsonObject {
        val c = controller() ?: return obj("connected" to false)
        val cur = c.currentMediaItem
        return obj(
            "connected" to true,
            "current" to cur?.let { trackJson(it) },
            "index" to c.currentMediaItemIndex,
            "queue" to (0 until c.mediaItemCount).map { trackJson(c.getMediaItemAt(it)) },
            "isPlaying" to c.isPlaying,
            "state" to when (c.playbackState) { Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "idle" },
            "positionMs" to c.currentPosition,
            "durationMs" to c.duration.takeIf { it > 0 },
            "bufferedMs" to c.bufferedPosition,
            "repeat" to when (c.repeatMode) { Player.REPEAT_MODE_ONE -> "one"; Player.REPEAT_MODE_ALL -> "all"; else -> "off" },
            "shuffle" to c.shuffleModeEnabled,
            "speed" to c.playbackParameters.speed,
            "liked" to (cur?.mediaId?.let { app.library.isLiked(it) } ?: false),
            "strategy" to cur?.mediaId?.let { app.resolver.current(it)?.strategyId },
            "sleep" to sleepState(),
            "lastError" to lastError,
        )
    }

    /** Reconstructs the catalog-track JSON stored in a queue item. */
    fun trackJson(item: MediaItem): JsonObject =
        item.mediaMetadata.extras?.getString(EXTRA_TRACK)?.let { runCatching { JSON.parseToJsonElement(it) as JsonObject }.getOrNull() }
            ?: obj("kind" to "TRACK", "id" to item.mediaId, "title" to item.mediaMetadata.title?.toString(), "artist" to item.mediaMetadata.artist?.toString())

    companion object {
        const val EXTRA_TRACK = "modulo.track"
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f

        /** Clamps a requested speed to 0.5-2.0 (rounded to 0.01); rejects NaN/infinity. */
        fun clampSpeed(x: Double): Float {
            require(x.isFinite()) { "speed must be a finite number" }
            return (Math.round(x.coerceIn(MIN_SPEED.toDouble(), MAX_SPEED.toDouble()) * 100) / 100.0).toFloat()
        }

        fun itemJson(i: CatalogItem): JsonObject = obj(
            "kind" to i.kind.name, "id" to i.id, "title" to i.title, "subtitle" to i.subtitle, "artist" to i.artist,
            "artistId" to i.artistId, "durationMs" to i.durationMs, "thumbnail" to i.thumbnail,
            "artwork" to i.artwork,
        )

        /**
         * Image for the notification / lock screen. Media3 has no fallback if the URL 404s, and
         * YouTube's maxresdefault.jpg does not exist for every video, so for that one case use
         * hqdefault.jpg (always present). Google CDN artwork (lh3/yt3) is used as is.
         */
        fun notificationArtwork(track: JsonObject): String? {
            val art = track["artwork"].str()?.takeIf { it.isNotBlank() } ?: return track["thumbnail"].str()
            return Regex("""^https://i\.ytimg\.com/vi/([A-Za-z0-9_-]{11})/maxresdefault\.jpg$""").find(art)
                ?.let { "https://i.ytimg.com/vi/${it.groupValues[1]}/hqdefault.jpg" } ?: art
        }

        fun mediaItem(track: JsonObject): MediaItem {
            val id = requireNotNull(track["id"].str()) { "track.id required" }
            require(Regex("^[A-Za-z0-9_-]{11}$").matches(id)) { "Not a track id: $id" }
            val meta = MediaMetadata.Builder()
                .setTitle(track["title"].str() ?: id)
                // Notification/lock screen show the cleaned display name; the raw value stays in the extras.
                .setArtist(ArtistNames.display(track["artist"].str(), track["title"].str())
                    ?: track["subtitle"].str()?.takeUnless { ArtistNames.isDateLike(it) })
                // Notification / lock screen are large surfaces: prefer the large artwork, fall back to the list thumbnail.
                .setArtworkUri(notificationArtwork(track)?.let { Uri.parse(it) })
                .setDurationMs(track["durationMs"].long())
                .setExtras(Bundle().apply { putString(EXTRA_TRACK, track.toString()) })
                .build()
            return MediaItem.Builder().setMediaId(id).setMediaMetadata(meta).build()
        }
    }
}
