package dev.modulo.app.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * App settings as one JSON object. Defaults live in [DEFAULTS]; stored values override them key by
 * key, and "Restore defaults" simply deletes the stored file.
 */
class Settings(dir: File) {
    private val file = JsonFile(File(dir, "settings.json"))
    private val listeners = CopyOnWriteArrayList<(JsonObject) -> Unit>()
    @Volatile private var current: JsonObject = merge(file.read() as? JsonObject)

    fun all(): JsonObject = current

    operator fun get(key: String): JsonElement? = current[key]
    fun bool(key: String) = current[key].bool() ?: false
    fun string(key: String) = current[key].str()

    @Synchronized fun update(changes: JsonObject) {
        val unknown = changes.keys - DEFAULTS.keys
        require(unknown.isEmpty()) { "Unknown setting(s): $unknown" }
        val stored = (file.read() as? JsonObject).orEmpty() + changes
        file.write(JsonObject(stored))
        current = merge(JsonObject(stored))
        listeners.forEach { it(current) }
    }

    @Synchronized fun reset() {
        file.delete(); current = merge(null); listeners.forEach { it(current) }
    }

    /** Raw stored overrides (for config export). */
    fun overrides(): JsonObject = (file.read() as? JsonObject) ?: JsonObject(emptyMap())

    fun listen(l: (JsonObject) -> Unit) { listeners += l }
    fun unlisten(l: (JsonObject) -> Unit) { listeners -= l }

    private fun merge(stored: JsonObject?) = JsonObject(DEFAULTS + (stored.orEmpty().filterKeys { it in DEFAULTS }))

    companion object {
        val DEFAULTS: Map<String, JsonElement> = obj(
            "mode" to "system",                 // "system" | "dark" | "light"
            "theme" to null,                    // installed theme add-on id, null = built-in
            "colorScheme" to null,              // scheme name inside the theme
            "hiddenParts" to emptyList<String>(),
            "poToken" to true,                  // on-device PO token strategies enabled
            "sabr" to false,                    // SABR strategy (experimental) enabled
            "canary" to true,                   // mid/late-file canary checks after playback starts
            "autoplay" to true,                 // append related tracks when the queue ends
            "skipOnError" to true,              // after a clear error message, move on to the next track
            "catalogs" to emptyList<String>(),  // extra marketplace catalog URLs
            "debugNet" to false,
            "lyricsBetter" to true,             // BetterLyrics cache (word sync; data provenance unclear, see docs/SECURITY.md)
            "wrappedConsent" to null,           // null = not asked yet; true = keep the on-device Wrapped listening log
            "autoBackup" to true,               // keep a backup file in Documents/Modulo (survives an uninstall)
            "restoreAsked" to false,            // the first-start "restore your music?" question was answered
            "updateCheck" to true,              // look for a new version when the app opens
            "updateLater" to null,              // version the user postponed: not offered again on start
            "wrappedShown" to 0,                // last Wrapped year opened automatically on/after 1 December
        )
    }
}
