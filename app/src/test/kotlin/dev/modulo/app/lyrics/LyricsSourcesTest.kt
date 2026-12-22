package dev.modulo.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricsSourcesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun betterUrlEncodesQueryOnFixedHost() {
        val u = LyricsSources.betterUrl("Bohemian Rhapsody & more", "Queen", 354)
        assertEquals("lyrics-api.boidu.dev", u.host); assertEquals("/getLyrics", u.encodedPath)
        assertEquals("Bohemian Rhapsody & more", u.queryParameter("s")); assertEquals("354", u.queryParameter("d"))
        assertThrows(IllegalArgumentException::class.java) { LyricsSources.betterUrl("", "a", 10) }
        assertThrows(IllegalArgumentException::class.java) { LyricsSources.betterUrl("t", "a", 0) }
        assertThrows(IllegalArgumentException::class.java) { LyricsSources.betterUrl("t", "a", 99999) }
    }

    @Test fun offsetsAreClampedPersistedAndRemovedAtZero() {
        val o = LyricsOffsets(tmp.root)
        assertEquals(0L, o.get("fJ9rUzIMcZQ"))
        assertEquals(1500L, o.set("fJ9rUzIMcZQ", 1500))
        assertEquals(30_000L, o.set("kJQP7kiw5Fk", 99_999))
        assertEquals(1500L, LyricsOffsets(tmp.root).get("fJ9rUzIMcZQ"))
        o.set("fJ9rUzIMcZQ", 0); assertEquals(0L, o.get("fJ9rUzIMcZQ"))
        assertThrows(IllegalArgumentException::class.java) { o.get("../x") }
    }
}
