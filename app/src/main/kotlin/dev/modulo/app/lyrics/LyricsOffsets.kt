package dev.modulo.app.lyrics

import dev.modulo.app.core.JsonFile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * Per-track manual lyrics offset (ms, positive = lyrics later), saved by video id in
 * `lyrics-offsets.json`. Bounded: ±30 s, at most [MAX] tracks (oldest entries dropped). 0 removes.
 */
class LyricsOffsets(dir: File) {
    private val file = JsonFile(File(dir, "lyrics-offsets.json"))
    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    @Synchronized fun get(id: String): Long {
        require(ID.matches(id)) { "bad track id" }
        return ((file.read() as? JsonObject)?.get(id) as? JsonPrimitive)?.longOrNull ?: 0L
    }

    @Synchronized fun set(id: String, ms: Long): Long {
        require(ID.matches(id)) { "bad track id" }
        val v = ms.coerceIn(-30_000, 30_000)
        val m = LinkedHashMap((file.read() as? JsonObject).orEmpty())
        m.remove(id)
        if (v != 0L) m[id] = JsonPrimitive(v)
        while (m.size > MAX) m.remove(m.keys.first())
        file.write(JsonObject(m))
        return v
    }

    companion object { const val MAX = 5000 }
}
