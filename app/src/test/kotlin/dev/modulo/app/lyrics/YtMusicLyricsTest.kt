package dev.modulo.app.lyrics

import dev.modulo.app.core.JSON
import dev.modulo.app.core.arr
import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtMusicLyricsTest {
    private fun j(s: String) = JSON.parseToJsonElement(s)

    @Test fun videoIds() {
        assertTrue(YtMusicLyrics.validVideoId("dQw4w9WgXcQ"))
        for (bad in listOf("", "short", "dQw4w9WgXcQx", "dQw4w9WgXc/", "../../etc/pa")) assertFalse(bad, YtMusicLyrics.validVideoId(bad))
    }

    @Test fun browseIdFound() {
        val next = j("""{"a":[{"tab":{"endpoint":{"browseEndpoint":{"browseId":"FEmusic_x"}}}},{"tab":{"endpoint":{"browseEndpoint":{"browseId":"MPLYt_6AEOVn4k62q"}}}}]}""")
        assertEquals("MPLYt_6AEOVn4k62q", YtMusicLyrics.findBrowseId(next))
        assertNull(YtMusicLyrics.findBrowseId(j("""{"browseId":"MPLY../x"}""")))
    }

    @Test fun timedLines() {
        val r = YtMusicLyrics.parseBrowse(j("""{"x":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[
            {"lyricLine":"one","cueRange":{"startTimeMilliseconds":"0","endTimeMilliseconds":"1500"}},
            {"lyricLine":"two","cueRange":{"startTimeMilliseconds":"1500","endTimeMilliseconds":"4000"}}]}}},"footer":{"runs":[{"text":"Source: LyricFind"}]}}"""))
        assertEquals("timed", r["kind"].str())
        assertEquals(1500L, r["lines"].arr()[1]["start"].long())
        assertEquals("Source: LyricFind", r["source"].str())
    }

    @Test fun untimedLinesBecomePlain() {
        val r = YtMusicLyrics.parseBrowse(j("""{"timedLyricsData":[{"lyricLine":"one"},{"lyricLine":"two","cueRange":{"startTimeMilliseconds":"5","endTimeMilliseconds":"9"}}]}"""))
        assertEquals("plain", r["kind"].str()); assertEquals("one\ntwo", r["text"].str())
    }

    @Test fun badCueRangeIsPlain() {
        val r = YtMusicLyrics.parseBrowse(j("""{"timedLyricsData":[{"lyricLine":"a","cueRange":{"startTimeMilliseconds":"900","endTimeMilliseconds":"100"}}]}"""))
        assertEquals("plain", r["kind"].str())
    }

    @Test fun shelfPlain() {
        val r = YtMusicLyrics.parseBrowse(j("""{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"Is this the real life?\nIs this"},{"text":" just fantasy?"}]},"footer":{"runs":[{"text":"Source: Musixmatch"}]}}}"""))
        assertEquals("plain", r["kind"].str()); assertEquals("Is this the real life?\nIs this just fantasy?", r["text"].str())
        assertEquals("Source: Musixmatch", r["source"].str())
    }

    @Test fun nothing() = assertEquals("none", YtMusicLyrics.parseBrowse(j("""{"contents":{}}"""))["kind"].str())
}
