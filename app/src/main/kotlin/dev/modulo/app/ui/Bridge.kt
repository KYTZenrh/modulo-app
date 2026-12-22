package dev.modulo.app.ui

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import androidx.core.content.FileProvider
import androidx.webkit.JavaScriptReplyProxy
import dev.modulo.app.BuildConfig
import dev.modulo.app.ModuloApp
import dev.modulo.app.art.ArtColors
import dev.modulo.app.core.JSON
import dev.modulo.app.core.arr
import dev.modulo.app.core.bool
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.app.lyrics.LrcLib
import dev.modulo.app.lyrics.YtMusicLyrics
import dev.modulo.app.lyrics.LyricsSources
import dev.modulo.app.playback.PlaybackService
import dev.modulo.app.playback.PlayerHub
import dev.modulo.source.ItemKind
import dev.modulo.source.SearchFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Typed JS <-> native bridge (see docs/BRIDGE.md and app/src/main/assets/web/bridge.d.ts).
 *
 * Request  (page -> native): {"id": n, "method": "player.seek", "params": {...}}
 * Response (native -> page): {"id": n, "ok": true, "result": ...} | {"id": n, "ok": false, "error": {"type", "message"}}
 * Event    (native -> page): {"event": "player.state", "data": ...}
 *
 * Methods under "ext." are the ones add-ons reach through the host page; each one re-checks the
 * calling add-on's granted permission here, natively, before doing anything.
 */
class Bridge(private val app: ModuloApp, private val activity: MainActivity, private val webView: WebView) {
    private val scope = MainScope()
    private var proxy: JavaScriptReplyProxy? = null

    private val playerListener: (String, JsonObject) -> Unit = { type, data -> emit("player.$type", data) }
    private val diagListener: (JsonObject) -> Unit = { e -> emit("diag.event", e) }
    private val addonListener: () -> Unit = { emit("addons.changed", null) }
    private val settingsListener: (JsonObject) -> Unit = { s -> emit("settings.changed", s) }
    private val libraryListener: (String) -> Unit = { what -> emit("library.changed", obj("what" to what)) }

    init {
        app.hub.listen(playerListener)
        app.diagnostics.listen(diagListener)
        app.addons.listen(addonListener)
        app.settings.listen(settingsListener)
        app.library.listen(libraryListener)
    }

    fun dispose() {
        app.hub.unlisten(playerListener)
        app.storyMusic.stop(resume = false)
        app.diagnostics.unlisten(diagListener)
        app.addons.unlisten(addonListener)
        app.settings.unlisten(settingsListener)
        app.library.unlisten(libraryListener)
        scope.cancel()
    }

    fun emit(event: String, data: JsonElement?) {
        val p = proxy ?: return
        val msg = obj("event" to event, "data" to data).toString()
        webView.post { runCatching { p.postMessage(msg) } }
    }

    fun onMessage(text: String, reply: JavaScriptReplyProxy) {
        proxy = reply
        val req = runCatching { JSON.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
        val id = req["id"].long() ?: return
        val method = req["method"].str() ?: return
        val params = (req["params"] as? JsonObject) ?: JsonObject(emptyMap())
        scope.launch {
            val out = try {
                obj("id" to id, "ok" to true, "result" to call(method, params))
            } catch (e: Throwable) {
                val type = when (e) { is SecurityException -> "PermissionDenied"; is IllegalArgumentException -> "BadRequest"; is IllegalStateException -> "NotReady"; else -> e::class.simpleName ?: "Error" }
                if (BuildConfig.DEBUG) Log.w("ModuloBridge", "$method failed: $e")
                obj("id" to id, "ok" to false, "error" to obj("type" to type, "message" to (e.message ?: e.toString())))
            }
            runCatching { reply.postMessage(out.toString()) }
        }
    }

    // ---- param helpers (throw IllegalArgumentException -> "BadRequest") ----
    private fun JsonObject.s(k: String) = this[k].str() ?: throw IllegalArgumentException("param '$k' (string) required")
    private fun JsonObject.sOpt(k: String) = this[k].str()
    private fun JsonObject.l(k: String) = this[k].long() ?: throw IllegalArgumentException("param '$k' (number) required")
    private fun JsonObject.i(k: String) = l(k).toInt()
    private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull() ?: throw IllegalArgumentException("param '$k' (number) required")
    private fun JsonObject.b(k: String) = this[k].bool() ?: throw IllegalArgumentException("param '$k' (boolean) required")
    private fun JsonObject.o(k: String) = this[k] as? JsonObject ?: throw IllegalArgumentException("param '$k' (object) required")
    private fun JsonObject.tracks(k: String) = this[k].arr().map { it as? JsonObject ?: throw IllegalArgumentException("'$k' must be track objects") }
    private fun list(v: List<Any?>) = dev.modulo.app.core.toJson(v)

    private suspend fun call(method: String, p: JsonObject): JsonElement? = when (method) {
        // ---------- app ----------
        "app.info" -> obj("version" to BuildConfig.VERSION_NAME, "debug" to BuildConfig.DEBUG, "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "android" to Build.VERSION.RELEASE, "strategies" to app.source.strategies.map { obj("id" to it.id, "description" to it.description) })
        "app.openExternal" -> { activity.openExternal(p.s("url")); null }
        "ui.ready" -> { activity.uiReady = true; null }
        "ui.heartbeat" -> { activity.lastHeartbeat = SystemClock.elapsedRealtime(); activity.activeAddon = p.sOpt("activeAddon"); null }

        // ---------- catalog ----------
        "catalog.search" -> list(app.catalog.search(p.s("query"), SearchFilter.valueOf(p.sOpt("filter") ?: "SONGS")).map { PlayerHub.itemJson(it) })
        "catalog.suggest" -> list(app.catalog.suggestions(p.s("query")))
        "catalog.home" -> list(app.catalog.home().map { s -> obj("title" to s.title, "items" to s.items.map { PlayerHub.itemJson(it) }) })
        "catalog.collection" -> app.catalog.collection(p.s("id"), ItemKind.valueOf(p.sOpt("kind") ?: "PLAYLIST")).let { c ->
            obj("kind" to c.kind, "id" to c.id, "title" to c.title, "subtitle" to c.subtitle, "thumbnail" to c.thumbnail, "artwork" to c.artwork, "tracks" to c.tracks.map { PlayerHub.itemJson(it) })
        }
        "catalog.artist" -> app.catalog.artist(p.s("id")).let { a ->
            obj("id" to a.id, "name" to a.name, "thumbnail" to a.thumbnail, "artwork" to a.artwork, "sections" to a.sections.map { s -> obj("title" to s.title, "items" to s.items.map { PlayerHub.itemJson(it) }) })
        }
        "catalog.related" -> list(dev.modulo.app.playback.YtMusicRadio.upNext(app.http, p.s("id")).map { PlayerHub.itemJson(it) })

        // ---------- art / lyrics (host page only; fixed hosts, see docs/SECURITY.md) ----------
        "art.colors" -> ArtColors.colors(app.http, p.s("url"), p["candidates"].arr().map { it.str() ?: throw IllegalArgumentException("'candidates' must be strings") }.take(8))
        "lyrics.lrclib" -> LrcLib.fetch(app.http, p.s("path"))
        "lyrics.youtube" -> YtMusicLyrics.fetch(app.http, p.s("videoId"))
        "lyrics.betterlyrics" -> { require(app.settings.bool("lyricsBetter")) { "BetterLyrics is switched off in Settings" }
            LyricsSources.better(app.http, p.s("title"), p.sOpt("artist") ?: "", p.i("durationSec")) }
        "lyrics.offset.get" -> JsonPrimitive(app.lyricsOffsets.get(p.s("id")))
        "lyrics.offset.set" -> JsonPrimitive(app.lyricsOffsets.set(p.s("id"), p.l("ms")))

        // ---------- player ----------
        "player.state" -> { app.hub.await(); app.hub.state() }
        "player.playTracks" -> { app.hub.await(); app.hub.playTracks(p.tracks("tracks"), p["startIndex"].long()?.toInt() ?: 0); null }
        "player.enqueue" -> { app.hub.await(); app.hub.enqueue(p.tracks("tracks"), p["next"].bool() ?: false); null }
        "player.toggle" -> { app.hub.await(); app.hub.toggle(); null }
        "player.play" -> { app.hub.await(); app.hub.play(); null }
        "player.pause" -> { app.hub.await(); app.hub.pause(); null }
        "player.next" -> { app.hub.await(); app.hub.next(); null }
        "player.previous" -> { app.hub.await(); app.hub.previous(); null }
        "player.seek" -> { app.hub.await(); app.hub.seek(p.l("ms")); null }
        "player.skipTo" -> { app.hub.await(); app.hub.skipTo(p.i("index")); null }
        "player.remove" -> { app.hub.await(); app.hub.removeAt(p.i("index")); null }
        "player.move" -> { app.hub.await(); app.hub.move(p.i("from"), p.i("to")); null }
        "player.clear" -> { app.hub.await(); app.hub.clearQueue(); null }
        "player.repeat" -> { app.hub.await(); app.hub.setRepeat(p.s("mode")); null }
        "player.shuffle" -> { app.hub.await(); app.hub.setShuffle(p.b("on")); null }
        "player.setSpeed" -> { app.hub.await(); JsonPrimitive(app.hub.setSpeed(p.d("speed"))) }
        "player.sleep" -> { app.hub.sleep(p["minutes"].long()?.toInt(), p["endOfTrack"].bool() ?: false); app.hub.sleepState() }
        "player.forceExpiry" -> { require(BuildConfig.DEBUG) { "debug builds only" }; obj("result" to (PlaybackService.instance?.forceExpiry() ?: "service not running")) }

        // ---------- library ----------
        "library.likes" -> list(app.library.likes())
        "library.setLiked" -> { app.library.setLiked(p.o("track"), p.b("liked")); app.hub.onServiceEvent(); null }
        "library.playlists" -> list(app.library.playlists())
        "library.playlist" -> app.library.playlist(p.s("id")) ?: throw IllegalArgumentException("No such playlist")
        "library.createPlaylist" -> app.library.createPlaylist(p.s("name"))
        "library.renamePlaylist" -> { app.library.renamePlaylist(p.s("id"), p.s("name")); null }
        "library.deletePlaylist" -> { app.library.deletePlaylist(p.s("id")); null }
        "library.addToPlaylist" -> { app.library.addToPlaylist(p.s("id"), p.o("track")); null }
        "library.removeFromPlaylist" -> { app.library.removeFromPlaylist(p.s("id"), p.i("index")); null }
        "library.history" -> list(app.library.history())

        // ---------- wrapped (on-device only) ----------
        "wrapped.status" -> {
            val today = p["now"].long()?.takeIf { BuildConfig.DEBUG }?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }
                ?: java.time.LocalDate.now()
            obj("year" to dev.modulo.app.core.Wrapped.openYear(today), "today" to today.toString(), "years" to app.wrapped.years())
        }
        "wrapped.stats" -> app.wrapped.stats(p.i("year"))
        "wrapped.clear" -> { app.wrapped.clear(); withContext(Dispatchers.IO) { if (app.settings.bool("autoBackup") && app.backup.lastAt() != null) app.backup.write() }; null }
        "wrapped.prepareMusic" -> { app.storyMusic.prepare(p.tracks("tracks")); null }
        "wrapped.music" -> obj("id" to app.storyMusic.play(p.tracks("tracks"), p.tracks("next")))
        "wrapped.mute" -> { app.storyMusic.mute(p.b("on")); null }
        "wrapped.musicStop" -> { app.storyMusic.stop(resume = true); null }
        "wrapped.share" -> { shareScreen(p.i("x"), p.i("y"), p.i("width"), p.i("height")); null }

        // ---------- automatic backup ----------
        "backup.status" -> obj("lastAt" to app.backup.lastAt(), "supported" to (Build.VERSION.SDK_INT >= 29), "libraryEmpty" to app.library.isEmpty())
        "backup.now" -> { withContext(Dispatchers.IO) { app.backup.write() }; null }

        // ---------- app updates ----------
        "update.check" -> {
            val r = withContext(Dispatchers.IO) { app.updater.latest() }
            obj("current" to BuildConfig.VERSION_NAME, "latest" to r?.version, "notes" to r?.notes,
                "available" to (r != null && dev.modulo.app.core.Updater.newer(r.version, than = BuildConfig.VERSION_NAME)))
        }
        "update.install" -> {
            val apk = withContext(Dispatchers.IO) {
                val r = app.updater.latest() ?: throw IllegalStateException("No release found")
                app.updater.download(r, File(app.cacheDir, "exports"))
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", apk)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            null
        }

        // ---------- settings ----------
        "settings.get" -> app.settings.all()
        "settings.set" -> { app.settings.update(p.o("changes")); app.settings.all() }

        // ---------- diagnostics ----------
        "diag.events" -> list(app.diagnostics.events(p["limit"].long()?.toInt() ?: 300, p.sOpt("videoId")))
        "diag.health" -> list(app.source.health().map { obj("strategy" to it.strategyId, "enabled" to it.enabled, "successes" to it.successes,
            "failures" to it.failures, "consecutiveFailures" to it.consecutiveFailures, "demotedUntil" to it.demotedUntilMs.takeIf { t -> t > System.currentTimeMillis() }) })
        "diag.clear" -> { app.diagnostics.clear(); null }
        "diag.export" -> {
            val f = File(File(app.cacheDir, "exports").apply { mkdirs() }, "modulo-diagnostics-${System.currentTimeMillis()}.json")
            withContext(Dispatchers.IO) {
                app.diagnostics.exportTo(f, obj("app" to "Modulo", "version" to BuildConfig.VERSION_NAME, "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "android" to Build.VERSION.RELEASE, "exportedAt" to System.currentTimeMillis(), "health" to app.source.health().map { it.toString() }))
            }
            share(f, "application/json"); obj("file" to f.name)
        }

        // ---------- harness ----------
        "harness.start" -> obj("file" to app.harness.start(p["ids"].arr().mapNotNull { it.str() }, p.sOpt("mode") ?: "start", p.sOpt("label") ?: "ui",
            p.sOpt("strategy"), p["mute"].bool() ?: true))
        "harness.cancel" -> { app.harness.cancel(); null }
        "harness.progress" -> app.harness.progress
        "harness.reports" -> list(app.harness.reports())
        "harness.report" -> JSON.parseToJsonElement(File(app.harness.dir, safeName(p.s("file"))).readText())
        "harness.export" -> { share(File(app.harness.dir, safeName(p.s("file"))), "application/json"); null }

        // ---------- add-ons (host only) ----------
        "addons.list" -> list(app.addons.list())
        "addons.catalogs" -> list(app.addons.catalogUrls())
        "addons.fetchCatalog" -> app.addons.fetchCatalog(p.s("url"))
        "addons.install" -> app.addons.install(p.s("catalog"), p.s("id"), p["permissions"].arr().mapNotNull { it.str() }, p["network"].arr().mapNotNull { it.str() })
        "addons.uninstall" -> { app.addons.uninstall(p.s("id")); null }
        "addons.setEnabled" -> { app.addons.setEnabled(p.s("id"), p.b("enabled")); null }
        "addons.readFile" -> obj("text" to app.addons.readFile(p.s("id"), p.s("path")))
        "addons.reportFailure" -> { app.addons.disable(p.s("id"), p.s("reason"), p.sOpt("kind") ?: "ERROR"); null }
        "addons.restoreDefaults" -> { app.addons.restoreDefaults(); null }
        "config.export" -> exportConfig(p["includeLibrary"].bool() ?: false)
        "config.import" -> importConfig()

        // ---------- extension API (permission-checked per add-on) ----------
        "ext.player.state" -> { perm(p, "player:read"); app.hub.await(); app.hub.state().let { JsonObject(it - "lastError") } }
        "ext.player.control" -> {
            perm(p, "player:control"); app.hub.await()
            when (p.s("action")) {
                "toggle" -> app.hub.toggle(); "play" -> app.hub.play(); "pause" -> app.hub.pause()
                "next" -> app.hub.next(); "previous" -> app.hub.previous(); "seek" -> app.hub.seek(p.l("ms"))
                else -> throw IllegalArgumentException("unknown action")
            }; null
        }
        "ext.queue.get" -> { perm(p, "queue"); app.hub.await(); app.hub.state()["queue"] }
        "ext.queue.add" -> { perm(p, "queue"); app.hub.await(); app.hub.enqueue(p.tracks("tracks"), p["next"].bool() ?: false); null }
        "ext.queue.remove" -> { perm(p, "queue"); app.hub.await(); app.hub.removeAt(p.i("index")); null }
        "ext.queue.move" -> { perm(p, "queue"); app.hub.await(); app.hub.move(p.i("from"), p.i("to")); null }
        "ext.queue.clear" -> { perm(p, "queue"); app.hub.await(); app.hub.clearQueue(); null }
        "ext.player.setSpeed" -> { perm(p, "player:control"); app.hub.await(); JsonPrimitive(app.hub.setSpeed(p.d("speed"))) }
        "ext.player.getSpeed" -> { perm(p, "player:read"); app.hub.await(); JsonPrimitive(app.hub.speed()) }
        "ext.library.history" -> { perm(p, "library:read"); list(app.library.history()) }
        "ext.library.likes" -> { perm(p, "library:read"); list(app.library.likes()) }
        "ext.library.playlists" -> { perm(p, "library:read"); list(app.library.playlists()) }
        "ext.library.setLiked" -> { perm(p, "library:write"); app.library.setLiked(p.o("track"), p.b("liked")); null }
        "ext.storage.get" -> app.addons.storageGet(p.s("addonId"), p.s("key"))
        "ext.storage.set" -> { app.addons.storageSet(p.s("addonId"), p.s("key"), p["value"] ?: JsonNull); if (p.s("addonId") == dev.modulo.app.playback.Trash.ADDON) PlaybackService.instance?.dropTrashed(); null }
        "ext.net.fetch" -> app.addons.netFetch(p.s("addonId"), p.s("url"), p.sOpt("method") ?: "GET",
            (p["headers"] as? JsonObject)?.mapValues { it.value.str() ?: "" } ?: emptyMap(), p.sOpt("body"))
        "ext.catalog.search" -> { perm(p, null); list(app.catalog.search(p.s("query"), SearchFilter.valueOf(p.sOpt("filter") ?: "SONGS")).map { PlayerHub.itemJson(it) }) }
        "ext.check" -> { perm(p, p.s("permission")); null }

        else -> throw IllegalArgumentException("Unknown method $method")
    }

    /** Checks that the calling add-on is enabled and holds [permission] (null = enabled only). */
    private fun perm(p: JsonObject, permission: String?) {
        val id = p.s("addonId")
        require(app.addons.isEnabled(id)) { "Add-on $id is not enabled" }
        if (permission != null) app.addons.checkPermission(id, permission)
    }

    private fun safeName(n: String) = n.also { require(Regex("^[A-Za-z0-9_.-]+\\.json$").matches(it)) { "bad file name" } }

    private fun share(f: File, mime: String) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = android.content.ClipData.newRawUri(null, uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(send, f.name))
    }

    /** Shares what is on screen in this rectangle (device pixels in the page) as a PNG. */
    private suspend fun shareScreen(x: Int, y: Int, w: Int, ht: Int) {
        val at = IntArray(2).also { webView.getLocationInWindow(it) }
        val r = android.graphics.Rect(x, y, x + w, y + ht)
        require(w > 0 && ht > 0 && r.intersect(0, 0, webView.width, webView.height)) { "Nothing to share" }
        r.offset(at[0], at[1])
        val bmp = android.graphics.Bitmap.createBitmap(r.width(), r.height(), android.graphics.Bitmap.Config.ARGB_8888)
        val done = kotlinx.coroutines.CompletableDeferred<Int>()
        android.view.PixelCopy.request(activity.window, r, bmp, { done.complete(it) }, android.os.Handler(android.os.Looper.getMainLooper()))
        check(done.await() == android.view.PixelCopy.SUCCESS) { "Could not capture the screen" }
        val f = File(File(app.cacheDir, "exports").apply { mkdirs() }, "modulo-wrapped.png")
        withContext(Dispatchers.IO) { f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        share(f, "image/png")
    }

    private suspend fun exportConfig(includeLibrary: Boolean): JsonElement {
        val json = withContext(Dispatchers.IO) { app.addons.exportConfig(includeLibrary).toString() }
        val d = kotlinx.coroutines.CompletableDeferred<JsonElement>()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "modulo-config.json")
        activity.startForResult(intent) { code, data ->
            val uri = data?.data
            if (code != android.app.Activity.RESULT_OK || uri == null) { d.complete(obj("saved" to false)); return@startForResult }
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.use { it.write(json.toByteArray()) } } }
                    .onSuccess { d.complete(obj("saved" to true, "bytes" to json.length)) }.onFailure { d.completeExceptionally(it) }
            }
        }
        return d.await()
    }

    private suspend fun importConfig(): JsonElement {
        val d = kotlinx.coroutines.CompletableDeferred<JsonElement>()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, dev.modulo.app.core.Backup.FOLDER)
        activity.startForResult(intent) { code, data ->
            val uri = data?.data
            if (code != android.app.Activity.RESULT_OK || uri == null) { d.complete(obj("imported" to false)); return@startForResult }
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val text = app.contentResolver.openInputStream(uri)!!.use { dev.modulo.app.core.Backup.readText(it) }
                        app.addons.importConfig(JSON.parseToJsonElement(text) as JsonObject)
                    }
                }.onSuccess { d.complete(obj("imported" to true)) }.onFailure { d.completeExceptionally(it) }
            }
        }
        return d.await()
    }
}
