package dev.modulo.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcLibTest {
    @Test fun allowedPaths() {
        for (p in listOf("/api/get?artist_name=Luis%20Fonsi&track_name=Despacito&album_name=Vida&duration=229",
            "/api/search?q=despacito", "/api/search?track_name=A&artist_name=B", "/api/get", "/api/search", "/api/get/12345"))
            assertTrue(p, LrcLib.validPath(p))
    }

    @Test fun rejectedPaths() {
        for (p in listOf("", "/", "/api/publish", "/api/request-challenge", "/api/get/abc", "/api/get/1?x=1", "/api/gets?q=a",
            "/api/search#frag", "/api/search?q=a#frag", "//evil.com/api/get", "/api/../api/get", "api/get", "/API/get",
            "/api/search?q=a\r\nHost: evil", "/api/search?q=\u0000", "/api/get\\..\\x", "https://lrclib.net/api/get",
            "/api/search?q=" + "a".repeat(3000)))
            assertFalse(p, LrcLib.validPath(p))
    }

    @Test fun retryAfterSeconds() {
        assertEquals(120L, LrcLib.parseRetryAfter("120"))
        assertEquals(0L, LrcLib.parseRetryAfter("-5"))
        assertNull(LrcLib.parseRetryAfter(null)); assertNull(LrcLib.parseRetryAfter("")); assertNull(LrcLib.parseRetryAfter("soon"))
    }

    @Test fun retryAfterHttpDate() {
        val now = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse("Wed, 21 Oct 2026 07:28:00 GMT")!!.time
        assertEquals(30L, LrcLib.parseRetryAfter("Wed, 21 Oct 2026 07:28:30 GMT", now))
        assertEquals(0L, LrcLib.parseRetryAfter("Wed, 21 Oct 2026 07:27:00 GMT", now))
    }
}
