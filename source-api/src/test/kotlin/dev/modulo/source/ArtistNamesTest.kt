package dev.modulo.source

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Runs the shared vectors in tools/tests/artist-names.vectors.json (also used by the web UI tests). */
class ArtistNamesTest {
    private val vectors = File("../tools/tests/artist-names.vectors.json").readText()

    /** Minimal extraction of {"artist":..,"title":..,"expect":..} objects (no JSON library in this module). */
    private fun objects(section: String): List<Map<String, String?>> {
        val body = Regex("\"$section\"\\s*:\\s*\\[(.*?)\\]", RegexOption.DOT_MATCHES_ALL).find(vectors)!!.groupValues[1]
        return Regex("\\{([^}]*)\\}").findAll(body).map { o ->
            Regex("\"(\\w+)\"\\s*:\\s*(null|true|false|\"((?:[^\"\\\\]|\\\\.)*)\")").findAll(o.groupValues[1])
                .associate { f -> f.groupValues[1] to (if (f.groupValues[2].startsWith("\"")) f.groupValues[3] else f.groupValues[2].takeIf { it != "null" }) }
        }.toList()
    }

    @Test fun displayVectors() {
        val cases = objects("display")
        check(cases.size >= 15) { "vectors not loaded" }
        for (c in cases) assertEquals("artist=${c["artist"]} title=${c["title"]}", c["expect"], ArtistNames.display(c["artist"], c["title"]))
    }

    @Test fun dateVectors() {
        for (c in objects("dateLike")) assertEquals(c["value"], c["expect"] == "true", ArtistNames.isDateLike(c["value"]))
    }
}
