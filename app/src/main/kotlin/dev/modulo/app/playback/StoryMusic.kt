package dev.modulo.app.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.str
import dev.modulo.app.diag.Diagnostics
import dev.modulo.source.youtube.SabrReader
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Music behind the Wrapped pages. Its own player, so the queue, the history and the Wrapped log stay
 * untouched. The user's music pauses meanwhile and goes on in [stop]. Main thread only.
 */
@OptIn(UnstableApi::class)
class StoryMusic(private val app: ModuloApp) {
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var id: String? = null
    private var next: ExoPlayer? = null      // the following page's song, loaded and waiting
    private var nextId: String? = null
    private var resumeUser = false
    private var gaveUp = false       // the user started something else or unplugged the headphones: stay silent
    private var muted = false
    private var foreground = true

    /** Looks the streams up ahead of time, so a page's song starts quickly. */
    fun prepare(tracks: List<JsonObject>) {
        tracks.mapNotNull { it["id"].str() }.distinct().forEach { app.background.launch { runCatching { app.resolver.get(it) } } }
    }

    /** Fades to the first of [tracks] that is not in the trash bin (silence if there is none) and loads [upcoming]. Returns its id. */
    suspend fun play(tracks: List<JsonObject>, upcoming: List<JsonObject>): String? {
        val trash = Trash.load(app.addons)
        fun pick(l: List<JsonObject>) = l.firstOrNull { it["id"].str() != null && !trash.has(it) }
        if (gaveUp) return id
        val track = pick(tracks); val wanted = track?.get("id").str()
        if (wanted != id) {
            if (id == null && player == null && wanted != null && !resumeUser) {
                val user = app.hub.await()
                resumeUser = user.playWhenReady && (user.playbackState == Player.STATE_READY || user.playbackState == Player.STATE_BUFFERING)
                if (resumeUser) user.pause()
            }
            val old = player
            id = wanted
            player = if (track == null) null else if (wanted == nextId) next.also { next = null; nextId = null } else load(track)
            fadeOut(old) { player?.playWhenReady = foreground; fadeIn() }
        }
        val after = pick(upcoming); val afterId = after?.get("id").str()
        if (after != null && afterId != id && afterId != nextId) { next?.release(); next = load(after); nextId = afterId }
        return id
    }

    fun mute(on: Boolean) { muted = on; fadeIn() }

    /** The app left or came back to the screen. */
    fun foreground(on: Boolean) { foreground = on; if (id != null && !gaveUp) player?.playWhenReady = on }

    /** Ends the music; [resume] lets the user's own music go on if it was playing before. */
    fun stop(resume: Boolean) {
        main.removeCallbacksAndMessages(null)
        (leaving + listOfNotNull(player, next)).forEach { it.release() }
        leaving.clear(); player = null; id = null; next = null; nextId = null
        if (resume && resumeUser) app.hub.play()
        resumeUser = false; gaveUp = false; muted = false
    }

    private val leaving = mutableListOf<ExoPlayer>()

    private fun fadeOut(old: ExoPlayer?, then: () -> Unit) {
        main.removeCallbacksAndMessages(null)
        old?.let { leaving += it }
        main.post(object : Runnable {
            override fun run() {
                leaving.forEach { it.volume = (it.volume - 0.1f).coerceAtLeast(0f) }
                if (leaving.any { it.volume > 0f }) { main.postDelayed(this, 25); return }
                leaving.forEach { it.release() }; leaving.clear()
                then()
            }
        })
    }

    private fun fadeIn() {
        if (leaving.isNotEmpty()) return   // fadeOut gets here when it is done
        main.removeCallbacksAndMessages(null)
        main.post(object : Runnable {
            override fun run() {
                val p = player ?: return
                p.volume = if (muted) 0f else (p.volume + 0.05f).coerceAtMost(1f)
                if (!muted && p.volume < 1f) main.postDelayed(this, 25)
            }
        })
    }

    /** A silent, paused player that is already loading [track] from about a third into the song. */
    private fun load(track: JsonObject): ExoPlayer = build().apply {
        val id = track["id"].str()!!
        setMediaItem(MediaItem.Builder().setMediaId(id).setUri("modulo://youtube/$id?g=0").build(), (track["durationMs"].long() ?: 100_000L) * 3 / 10)
        prepare()
    }

    private fun build(): ExoPlayer {
        val ds = ModuloDataSource.Factory(app.resolver, OkHttpDataSource.Factory(app.http)) { s, pos -> SabrReader.open(s, app.source.engine, pos) }
        return ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ds))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(10_000, 15_000, 500, 1_000).build())   // short clips: save data
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build().apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                val self = this
                addListener(object : Player.Listener {
                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (self !== player || playWhenReady || (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) return
                        gaveUp = true; resumeUser = false
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) app.diagnostics.record(Diagnostics.Phase.START, "wrapped_music", currentMediaItem?.mediaId, extra = mapOf("positionMs" to currentPosition))
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        app.diagnostics.record(Diagnostics.Phase.START, "wrapped_music_failed", currentMediaItem?.mediaId, message = error.message)
                        // a later page that wants it tries again
                        if (self === player) id = null else if (self === next) nextId = null
                    }
                })
            }
    }
}
