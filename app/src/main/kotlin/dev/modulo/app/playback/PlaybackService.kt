package dev.modulo.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.arr
import dev.modulo.app.core.bool
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.str
import dev.modulo.app.diag.Diagnostics
import dev.modulo.app.ui.MainActivity
import dev.modulo.source.FailureKind
import dev.modulo.source.ItemKind
import dev.modulo.source.youtube.SabrReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * Media3 session service (background playback + media notification).
 * Queue items are `modulo://youtube/<videoId>?g=<generation>`; [ModuloDataSource] resolves them
 * lazily and repairs 403s in place. This class handles what the data source cannot:
 *  - format change after a re-resolve -> rebuild the item at the current position;
 *  - all strategies failed -> clear message + diagnostics (P3), optionally skip to next;
 *  - time-to-first-audio, canary checks, history, autoplay of related tracks.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var app: ModuloApp
    private var session: MediaSession? = null
    private val scope = MainScope()
    private val firstAudioDone = HashSet<String>()
    private val itemStartedAt = HashMap<String, Long>()
    private val meter = ListenMeter()

    /** Time actually played per track start, for Wrapped (only kept with the user's consent). */
    private inner class ListenMeter {
        var track: kotlinx.serialization.json.JsonObject? = null
        private var ms = 0L
        private var since = 0L   // elapsedRealtime while playing, 0 while paused
        private fun tick() { val now = SystemClock.elapsedRealtime(); if (since > 0) { ms += now - since; since = now } }
        fun playing(on: Boolean) { tick(); since = if (on) SystemClock.elapsedRealtime() else 0 }
        fun flush(stillPlaying: Boolean) {
            tick()
            val t = track
            if (t != null && app.settings.bool("wrappedConsent") && !app.harness.isRunning) runCatching { app.wrapped.record(t, ms) }
            track = null; ms = 0; since = if (stillPlaying) SystemClock.elapsedRealtime() else 0
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as ModuloApp
        val http = OkHttpDataSource.Factory(app.http)
        val ds = ModuloDataSource.Factory(app.resolver, http) { s, pos -> SabrReader.open(s, app.source.engine, pos) }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ds).setLoadErrorHandlingPolicy(FailFastPolicy()))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        restoreQueue(player)   // before the listener: restoring is not a track start
        events = Events(player)
        player.addListener(events)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setMediaButtonPreferences(listOf(heart(player)))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(LIKE).build()).build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    val item = session.player.currentMediaItem
                    if (command.customAction != LIKE.customAction || item == null) return super.onCustomCommand(session, controller, command, args)
                    app.library.setLiked(app.hub.trackJson(item), !app.library.isLiked(item.mediaId))   // the library listener redraws the heart
                    app.hub.onServiceEvent()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems.map { playable(it, 0) }.toMutableList())
            })
            .build()
        app.library.listen(likesListener)
        instance = this
    }

    // ---- heart in the notification / lock screen player ----
    private val likesListener: (String) -> Unit = { what -> if (what != "history" && what != "playlists") scope.launch { showHeart() } }

    private fun heart(p: Player): CommandButton {
        val liked = p.currentMediaItem?.let { app.library.isLiked(it.mediaId) } ?: false
        return CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setDisplayName(if (liked) "Remove from Liked" else "Like").setSessionCommand(LIKE).build()
    }

    private fun showHeart() { session?.let { it.setMediaButtonPreferences(listOf(heart(it.player))) } }

    // ---- trash bin ----
    private lateinit var events: Events

    /** The trash changed: takes what is in it out of the queue, moving on if it is playing. */
    fun dropTrashed() = events.dropTrashed()

    // ---- queue memory: Android may close the app at any time ----
    private val queueFile by lazy { dev.modulo.app.core.JsonFile(java.io.File(app.moduloDir, "queue.json")) }
    private val queueIo = Dispatchers.IO.limitedParallelism(1)   // keeps writes in order

    private fun saveQueue(player: ExoPlayer) {
        if (app.harness.isRunning) return
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val index = player.currentMediaItemIndex; val pos = player.currentPosition; val repeat = player.repeatMode; val shuffle = player.shuffleModeEnabled
        app.background.launch(queueIo) {
            queueFile.write(dev.modulo.app.core.obj("tracks" to items.map { app.hub.trackJson(it) }, "index" to index, "positionMs" to pos, "repeat" to repeat, "shuffle" to shuffle))
        }
    }

    private fun restoreQueue(player: ExoPlayer) {
        val q = queueFile.read()
        val items = q["tracks"].arr().filterIsInstance<JsonObject>().mapNotNull { t -> runCatching { playable(PlayerHub.mediaItem(t), 0) }.getOrNull() }
        if (items.isEmpty()) return
        val index = q["index"].long()?.toInt()?.takeIf { it in items.indices }
        player.setMediaItems(items, index ?: 0, if (index != null) q["positionMs"].long() ?: 0L else 0L)
        player.repeatMode = q["repeat"].long()?.toInt()?.takeIf { it in 0..2 } ?: Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = q["shuffle"].bool() ?: false
    }

    private fun playable(item: MediaItem, generation: Int): MediaItem =
        item.buildUpon().setUri(Uri.parse("modulo://youtube/${item.mediaId}?g=$generation")).setCustomCacheKey("yt:${item.mediaId}:$generation").build()

    private inner class Events(private val player: ExoPlayer) : Player.Listener {
        private fun currentId() = player.currentMediaItem?.mediaId

        /** How the current item became current; reported with first_audio ("auto" = gapless advance). */
        /** The song the user picked: its radio keeps the style from drifting as the queue grows. */
        private var mixSeed: MediaItem? = player.currentMediaItem
        private var mixJob: Job? = null

        private var transitionReason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            meter.flush(player.isPlaying)
            showHeart()
            val id = mediaItem?.mediaId ?: return

            transitionReason = reason
            firstAudioDone.remove(id)
            itemStartedAt[id] = app.hub.requestedAt.remove(id) ?: SystemClock.elapsedRealtime()
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) mixSeed = mediaItem
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) currentId()?.let { app.resolver.markStarted(it) }
            if (state == Player.STATE_ENDED) { meter.flush(false); currentId()?.let { firstAudioDone.remove(it) } }   // playing it again is a new start
            app.hub.onServiceEvent()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            meter.playing(isPlaying)
            val id = currentId() ?: return
            val forced = app.hub.expiryForcedAt
            if (isPlaying && forced != null) {
                app.hub.expiryForcedAt = null
                val ms = SystemClock.elapsedRealtime() - forced.first
                app.diagnostics.record(Diagnostics.Phase.RECOVERY, "resumed_after_expiry", id, app.resolver.current(id)?.strategyId,
                    extra = mapOf("resumeMs" to ms, "forcedAtMs" to forced.second, "resumedAtMs" to player.currentPosition,
                        "positionDeltaMs" to player.currentPosition - forced.second))
            }
            maybeTrackStarted()
            app.hub.onServiceEvent()
        }

        /**
         * Gapless auto-advance changes the current item while isPlaying stays true, so
         * onIsPlayingChanged never fires for it. Check after every relevant event batch instead.
         */
        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED)) maybeTrackStarted()
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) saveQueue(player)
        }

        /** Runs once per track start: diagnostics, strategy health, metadata fill, history, canary. */
        private fun maybeTrackStarted() {
            val id = currentId() ?: return
            if (!player.isPlaying || player.playbackState != Player.STATE_READY) return
            if (firstAudioDone.add(id)) {
                val ttfa = itemStartedAt[id]?.let { SystemClock.elapsedRealtime() - it }
                val s = app.resolver.current(id)
                val auto = transitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                app.diagnostics.record(Diagnostics.Phase.START, "first_audio", id, s?.strategyId,
                    extra = mapOf("ttfaMs" to ttfa, "client" to s?.notes?.get("client"), "poToken" to s?.notes?.get("poToken"),
                        "transport" to s?.transport?.name, "start" to if (auto) "auto-advance" else "requested"))
                s?.let { app.source.chain.reportPlaybackSuccess(it.strategyId) }
                player.currentMediaItem?.let { item ->
                    // Fill what the caller did not supply (id-only queue entries) from the resolved stream;
                    // caller-supplied values are never overridden. Same URI -> Media3 updates in place.
                    val track = app.hub.trackJson(item)
                    val filled = MetadataFill.fill(track, id, s?.metadata)
                    if (filled != null) {
                        // Measured on Media3 1.11: an in-place replace (same URI) emits no media-item
                        // transition, so this does not count as a new track start.
                        val updated = item.buildUpon().setMediaMetadata(PlayerHub.mediaItem(filled).mediaMetadata).build()
                        player.replaceMediaItem(player.currentMediaItemIndex, updated)
                    }
                    app.library.addHistory(filled ?: track)
                    meter.track = filled ?: track
                }
                if (app.settings.bool("canary")) runCanary(id)
                extendQueue()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val chain = generateSequence<Throwable>(error) { it.cause }.toList()
            val id = currentId()
            val changed = chain.filterIsInstance<StreamChangedException>().firstOrNull()
            if (changed != null && id == changed.videoId) { rebuildCurrent("format changed to ${changed.newStrategy}"); return }

            val failed = chain.filterIsInstance<ResolveFailedException>().firstOrNull()
            val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            val kind = when {
                failed != null -> failed.result.attempts.lastOrNull()?.failure ?: FailureKind.UNKNOWN
                http?.responseCode == 403 || http?.responseCode == 410 -> FailureKind.FORBIDDEN_403
                error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
                    error.errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> FailureKind.DECODE
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> FailureKind.TIMEOUT
                error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_NO_PERMISSION || chain.any { it is IOException } -> FailureKind.NETWORK
                else -> FailureKind.UNKNOWN
            }
            val title = player.currentMediaItem?.mediaMetadata?.title?.toString() ?: id ?: "track"
            val cause = when (kind) {
                FailureKind.FORBIDDEN_403 -> "YouTube refused the stream (HTTP 403) for every method"
                FailureKind.UNAVAILABLE -> "it is unavailable (removed, private or region-locked)"
                FailureKind.AGE_OR_SIGN_IN -> "it needs age verification or a sign-in"
                FailureKind.NETWORK -> "of a network problem"
                FailureKind.TIMEOUT -> "every method timed out"
                FailureKind.DECODE -> "the audio could not be decoded"
                FailureKind.PARSE -> "YouTube's response format changed"
                FailureKind.UNKNOWN -> "of an unexpected error"
            }
            val attempts = failed?.result?.attempts?.joinToString("; ") { "${it.strategyId}: ${it.failure ?: "ok"}${it.httpStatus?.let { s -> " ($s)" } ?: ""}" }
            app.diagnostics.record(Diagnostics.Phase.FINAL, "playback_failed", id, app.resolver.current(id ?: "")?.strategyId, kind.name, http?.responseCode,
                "${error.errorCodeName}: ${error.message}; attempts: ${attempts ?: "n/a"}")
            app.hub.reportError(id, "Couldn't play \"$title\" because $cause.", kind.name, attempts)
            id?.let { app.resolver.forget(it) }
            if (app.settings.bool("skipOnError") && player.hasNextMediaItem()) {
                player.seekToNextMediaItem(); player.prepare(); player.play()
            }
        }

        private fun rebuildCurrent(why: String) {
            val idx = player.currentMediaItemIndex
            val item = player.currentMediaItem ?: return
            val pos = player.currentPosition
            val gen = (item.localConfiguration?.uri?.getQueryParameter("g")?.toIntOrNull() ?: 0) + 1
            app.diagnostics.record(Diagnostics.Phase.RECOVERY, "rebuild_at_position", item.mediaId, app.resolver.current(item.mediaId)?.strategyId,
                message = why, extra = mapOf("positionMs" to pos))
            player.replaceMediaItem(idx, playable(item, gen))
            player.seekTo(idx, pos)
            player.prepare(); player.play()
        }

        private fun runCanary(id: String) {
            scope.launch {
                val before = app.resolver.current(id) ?: return@launch
                val switched = withContext(Dispatchers.IO) { runCatching { app.resolver.canary(id) }.getOrNull() } ?: return@launch
                if (currentId() == id && !app.resolver.compatible(before, switched)) rebuildCurrent("canary switch to ${switched.strategyId}")
            }
        }

        private fun needsMore(): Boolean {
            if (!app.settings.bool("autoplay") || app.harness.isRunning || player.repeatMode != Player.REPEAT_MODE_OFF || player.mediaItemCount == 0) return false
            var i = player.currentMediaItemIndex
            repeat(KEEP_AHEAD) { i = player.currentTimeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled); if (i == C.INDEX_UNSET) return true }
            return false
        }

        /** Playing when the current song was trashed with nothing after it: carry on once the mix arrives. */
        private var resumeAfterTrash = false

        fun dropTrashed() {
            val trash = Trash.load(app.addons)
            if (trash.isEmpty) return
            fun trashed(i: Int) = trash.has(app.hub.trackJson(player.getMediaItemAt(i)))
            for (i in player.mediaItemCount - 1 downTo 0) if (i != player.currentMediaItemIndex && trashed(i)) player.removeMediaItem(i)
            if (player.mediaItemCount > 0 && trashed(player.currentMediaItemIndex)) {
                if (player.hasNextMediaItem()) leaveCurrent() else resumeAfterTrash = player.playWhenReady
            }
            extendQueue()
        }

        private fun leaveCurrent() {
            val old = player.currentMediaItemIndex
            player.seekToNextMediaItem()
            if (player.currentMediaItemIndex == old) return   // repeat with a single song
            player.removeMediaItem(old)
            mixSeed = player.currentMediaItem
        }

        /** Keeps songs coming (see [Mix]); keeps trying while offline, so a tunnel does not end the music. */
        private fun extendQueue() {
            mixJob?.cancel()
            if (!needsMore()) return
            mixJob = scope.launch {
                var wait = 3_000L
                while (needsMore()) {
                    val seed = mixSeed ?: player.currentMediaItem
                    val current = player.currentMediaItem
                    for (item in listOfNotNull(seed, current).distinctBy { it.mediaId }) {
                        val radio = try { YtMusicRadio.upNext(app.http, item.mediaId) } catch (e: IOException) { null } ?: continue
                        val queued = (0 until player.mediaItemCount).map { app.hub.trackJson(player.getMediaItemAt(it)) }
                        val trash = Trash.load(app.addons)
                        val add = Mix.pick(app.hub.trackJson(item), radio.filter { it.kind == ItemKind.TRACK }.map { PlayerHub.itemJson(it) }.filterNot(trash::has),
                            app.library.likes().filterNot(trash::has), app.library.history(), queued)
                        if (add.size < 3) continue   // this radio is used up: try the current song's
                        val ended = player.playbackState == Player.STATE_ENDED
                        player.addMediaItems(add.map { playable(PlayerHub.mediaItem(it), 0) })
                        app.diagnostics.record(Diagnostics.Phase.START, "autoplay_appended", item.mediaId, message = "${add.size} tracks, ${add.count { app.library.isLiked(it["id"].str()!!) }} liked")
                        if (trash.has(app.hub.trackJson(player.currentMediaItem ?: return@launch))) { leaveCurrent(); if (resumeAfterTrash || ended) player.play() }
                        else if (ended) { player.seekToNextMediaItem(); player.play() }
                        resumeAfterTrash = false
                        return@launch
                    }
                    delay(wait); wait = (wait * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    /** Debug hook (P2): breaks the cached URL of the current track and forces a reload at the current position. */
    fun forceExpiry(): String {
        val p = session?.player ?: return "no player"
        val id = p.currentMediaItem?.mediaId ?: return "nothing playing"
        if (!app.resolver.tamper(id)) return "no progressive stream cached"
        val pos = p.currentPosition
        app.diagnostics.record(Diagnostics.Phase.RECOVERY, "force_expiry", id, app.resolver.current(id)?.strategyId, extra = mapOf("positionMs" to pos))
        app.hub.expiryForcedAt = SystemClock.elapsedRealtime() to pos
        (p as ExoPlayer).stop(); p.prepare(); p.play()   // stop() keeps the position; prepare() reopens the data source there
        return "forced at $pos ms"
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        instance = null
        app.library.unlisten(likesListener)
        meter.flush(false)   // shortcut: a listen in progress when the process is killed outright is lost
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    /**
     * ExoPlayer retries any IOException. Our resolve failures already ran the whole strategy chain
     * and a format change needs a rebuild, so retrying them only delays the clear error (P3).
     * Plain network errors keep ExoPlayer's normal retry behaviour.
     */
    private class FailFastPolicy : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (info.exception is ResolveFailedException || info.exception is StreamChangedException) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }

    companion object {
        /** Autoplay adds songs when fewer than this many are left. */
        private const val KEEP_AHEAD = 3
        private val LIKE = SessionCommand("dev.modulo.LIKE", Bundle.EMPTY)
        @Volatile var instance: PlaybackService? = null
    }
}
