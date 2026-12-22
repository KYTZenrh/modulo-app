package dev.modulo.app.core

import dev.modulo.app.playback.PlayerHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryHistoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun t(id: String, title: String = "T $id") = obj("kind" to "TRACK", "id" to id, "title" to title, "secret" to "x")

    @Test fun firstPlayCountsOne() {
        val h = Library.withPlay(emptyList(), t("a"), 10)!!
        assertEquals(1, h.size)
        assertEquals(1L, h[0]["playCount"].long())
        assertEquals(10L, h[0]["playedAt"].long())
        assertNull("unknown keys are dropped", h[0]["secret"])
    }

    @Test fun replayIncrementsAndMovesToFront() {
        var h: List<kotlinx.serialization.json.JsonObject> = emptyList()
        h = Library.withPlay(h, t("a"), 1)!!
        h = Library.withPlay(h, t("b"), 2)!!
        h = Library.withPlay(h, t("a", "New title"), 3)!!
        assertEquals(listOf("a", "b"), h.map { it["id"].str() })
        assertEquals(2L, h[0]["playCount"].long())
        assertEquals("New title", h[0]["title"].str())
        assertEquals(3L, h[0]["playedAt"].long())
        assertEquals(1L, h[1]["playCount"].long())
    }

    @Test fun legacyEntriesWithoutCountCountAsOne() {
        val legacy = listOf(obj("id" to "a", "title" to "A", "playedAt" to 1))
        assertEquals(2L, Library.withPlay(legacy, t("a"), 5)!![0]["playCount"].long())
    }

    @Test fun capAndMissingId() {
        var h: List<kotlinx.serialization.json.JsonObject> = emptyList()
        for (i in 0 until Library.HISTORY_MAX + 5) h = Library.withPlay(h, t("id$i"), i.toLong())!!
        assertEquals(Library.HISTORY_MAX, h.size)
        assertEquals("id${Library.HISTORY_MAX + 4}", h[0]["id"].str())
        assertNull(Library.withPlay(h, obj("title" to "no id"), 1))
    }

    @Test fun persistsAcrossInstances() {
        val dir = tmp.newFolder()
        Library(dir).apply { addHistory(t("a"), 1); addHistory(t("a"), 2) }
        val h = Library(dir).history()
        assertEquals(1, h.size)
        assertEquals(2L, h[0]["playCount"].long())
    }

    @Test fun speedClamp() {
        assertEquals(0.5f, PlayerHub.clampSpeed(0.1))
        assertEquals(2.0f, PlayerHub.clampSpeed(9.0))
        assertEquals(1.25f, PlayerHub.clampSpeed(1.25))
        assertEquals(1.33f, PlayerHub.clampSpeed(1.3333))
        assertThrows(IllegalArgumentException::class.java) { PlayerHub.clampSpeed(Double.NaN) }
    }
}
