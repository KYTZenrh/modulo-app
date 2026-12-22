package dev.modulo.app.core

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class WrappedTest {
    private val z = ZoneId.of("Europe/Bucharest")
    private fun at(y: Int, m: Int, d: Int, h: Int) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, z).toInstant().toEpochMilli()
    private fun play(id: String, artist: String, t: Long, min: Long) = obj("at" to t, "ms" to min * 60_000, "id" to id, "title" to "T$id", "artist" to artist)

    @Test fun stats() {
        val plays = listOf(
            play("a", "Adele", at(2026, 1, 1, 9), 4),
            play("b", "Queen", at(2026, 1, 2, 23), 6),
            play("a", "Adele", at(2026, 1, 3, 23), 4),
            play("a", "adele ", at(2026, 3, 10, 23), 4),
            play("c", "Queen", at(2026, 3, 10, 22), 3),
            play("x", "Old", at(2025, 12, 31, 23), 50),   // other year: ignored
        )
        val s = Wrapped.compute(2026, plays, z)
        assertEquals(5L, s["plays"].long()); assertEquals(21L, s["minutes"].long())
        assertEquals("a", s["topSongs"].arr()[0].objOrNull()!!["id"].str())
        assertEquals(3L, s["topSongs"].arr()[0].objOrNull()!!["plays"].long())
        assertEquals("Adele", s["topArtists"].arr()[0].objOrNull()!!["name"].str())   // case/space-insensitive grouping
        assertEquals(2L, s["artistCount"].long())
        assertEquals(57L, s["topArtistShare"].long())   // 12 of 21 minutes
        assertEquals(1L, s["peakMonth"].long())
        assertEquals("night", s["timeOfDay"].str())
        assertEquals("a", s["timeOfDaySong"]["id"].str()); assertEquals("a", s["peakMonthSong"]["id"].str())
        assertEquals(3L, s["longestStreak"].long())
        assertEquals("2026-01-01", s["firstSong"].objOrNull()!!["date"].str())
    }

    @Test fun topArtistKeepsItsIdAndSpellingsMerge() {
        val p = listOf(play("a", "Luis Fonsi", at(2026, 2, 1, 9), 4), JsonObject(play("b", "LuisFonsiVEVO", at(2026, 3, 1, 9), 4) + ("artistId" to toJson("UC1"))))
        val s = Wrapped.compute(2026, p, z)
        assertEquals(1L, s["artistCount"].long())
        assertEquals("UC1", s["topArtists"].arr()[0]["artistId"].str())
        assertEquals("2026-02-01", s["topSongJourney"]["first"].str())
    }

    @Test fun styles() {
        assertEquals("superfan", Wrapped.style(40, 100, 50, 20)); assertEquals("repeater", Wrapped.style(10, 100, 20, 15))
        assertEquals("explorer", Wrapped.style(5, 100, 90, 60)); assertEquals("allrounder", Wrapped.style(10, 100, 60, 30))
    }

    @Test fun exportImportMergesWithoutDuplicates() {
        val dir = java.nio.file.Files.createTempDirectory("wrapped").toFile()
        try {
            val a = Wrapped(java.io.File(dir, "a")) { z }; val b = Wrapped(java.io.File(dir, "b")) { z }
            a.record(obj("id" to "x"), 40_000, at(2026, 1, 1, 9)); b.record(obj("id" to "y"), 40_000, at(2026, 1, 2, 9))
            b.import(a.export()); b.import(a.export())
            assertEquals(listOf("x", "y"), b.plays(2026).map { it["id"].str() })
        } finally { dir.deleteRecursively() }
    }

    @Test fun artistNames() {
        assertEquals("psy", Wrapped.cleanArtist("officialpsy")); assertEquals("Official HIGE DANdism", Wrapped.cleanArtist("Official HIGE DANdism"))
        assertEquals("LuisFonsi", Wrapped.cleanArtist("LuisFonsiVEVO"))
        assertEquals("Adele", Wrapped.cleanArtist("Adele - Topic"))
        assertEquals("Queen", Wrapped.cleanArtist("Queen Official"))
        assertEquals("Simon & Garfunkel", Wrapped.cleanArtist("Simon & Garfunkel"))
    }

    @Test fun empty() {
        val s = Wrapped.compute(2026, emptyList(), z)
        assertEquals(0L, s["plays"].long()); assertEquals(null, s["peakMonth"].str())
    }

    @Test fun openOnlyInDecember() {
        assertEquals(null, Wrapped.openYear(LocalDate.of(2026, 11, 30)))
        assertEquals(2026, Wrapped.openYear(LocalDate.of(2026, 12, 1)))
        assertEquals(2026, Wrapped.openYear(LocalDate.of(2026, 12, 31)))
        assertEquals(null, Wrapped.openYear(LocalDate.of(2027, 1, 1)))
    }
}
