package dev.modulo.app.playback

import dev.modulo.source.ChainResult
import dev.modulo.source.FailureKind
import dev.modulo.source.MusicSource
import dev.modulo.source.PlaybackStrategy
import dev.modulo.source.ResolvedStream
import dev.modulo.source.SourceException
import dev.modulo.source.StrategyChain
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class StreamResolverTest {
    private val server = MockWebServer()
    @Before fun up() = server.start()
    @After fun down() = server.close()

    /** Fake strategy whose URL points at the mock server path "/<id>/<n>". */
    private inner class Fake(override val id: String, var works: Boolean = true, val length: Long = 4_000_000, val mime: String = "audio/webm") : PlaybackStrategy {
        var calls = 0
        override val description = id
        override suspend fun resolve(trackId: String): ResolvedStream {
            calls++
            if (!works) throw SourceException(FailureKind.FORBIDDEN_403, "403", 403)
            return ResolvedStream(trackId, id, server.url("/$id/$calls").toString(), contentLength = length, mimeType = mime)
        }
    }

    private class Source(val list: List<PlaybackStrategy>) : MusicSource {
        val chain = StrategyChain(list)
        override val id = "fake"
        override val strategies = list
        override suspend fun resolve(trackId: String, onlyStrategy: String?, preferFirst: String?, exclude: Set<String>): ChainResult =
            chain.resolve(trackId, onlyStrategy, preferFirst, exclude)
    }

    private val http = OkHttpClient()

    @Test fun cachesStreamAcrossOpens() = runTest {
        val a = Fake("a"); val r = StreamResolver(Source(listOf(a)), http)
        r.get("vid"); r.get("vid")
        assertEquals(1, a.calls)
    }

    @Test fun allFailingThrowsWithEveryAttempt() = runTest {
        val r = StreamResolver(Source(listOf(Fake("a", works = false), Fake("b", works = false))), http)
        try { r.get("vid"); fail() } catch (e: ResolveFailedException) {
            assertEquals(listOf("a", "b"), e.result.attempts.map { it.strategyId })
        }
    }

    /** Expiry: first re-resolve after a 403 uses the SAME strategy (fresh URL, same layout -> splice). */
    @Test fun forbiddenFirstRetriesSameStrategy() = runTest {
        val a = Fake("a"); val b = Fake("b")
        val r = StreamResolver(Source(listOf(b, a)), http)
        val old = ResolvedStream("vid", "a", "https://x/old", contentLength = 4_000_000, mimeType = "audio/webm")
        val n = r.replaceAfterForbidden("vid", old, attempt = 0)
        assertEquals("a", n.strategyId)
        assertEquals(0, b.calls)
        assertTrue(r.compatible(old, n))
    }

    /** Second 403 in a row: that strategy is excluded and the next one is used. */
    @Test fun repeatedForbiddenExcludesStrategy() = runTest {
        val a = Fake("a"); val b = Fake("b", length = 3_000_000)
        val r = StreamResolver(Source(listOf(a, b)), http)
        val first = r.get("vid")
        val n = r.replaceAfterForbidden("vid", first, attempt = 1)
        assertEquals("b", n.strategyId)
        assertTrue("different length cannot be spliced", !r.compatible(first, n))
        assertEquals(n, r.current("vid"))
    }

    @Test fun canaryOkKeepsStream() = runTest {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse.Builder().code(206).body("x").build() }
        val a = Fake("a"); val r = StreamResolver(Source(listOf(a, Fake("b"))), http)
        val s = r.get("vid")
        assertNull(r.canary("vid"))
        assertEquals(s, r.current("vid"))
        val ranges = (0 until server.requestCount).map { server.takeRequest().headers["Range"] }
        assertEquals(listOf("bytes=2400000-2465535", "bytes=3800000-3865535"), ranges)
    }

    /** "Plays then stops" (seen with android_sdkless): late ranges 403 -> pre-emptive switch. */
    @Test fun canary403SwitchesStrategy() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().code(if (request.url.encodedPath.startsWith("/a/")) 403 else 206).build()
        }
        val r = StreamResolver(Source(listOf(Fake("a"), Fake("b"))), http)
        r.get("vid")
        val n = r.canary("vid")
        assertNotNull(n)
        assertEquals("b", n!!.strategyId)
        assertEquals("b", r.current("vid")!!.strategyId)
    }

    @Test fun tamperBreaksSignature() = runTest {
        val r = StreamResolver(Source(listOf(object : PlaybackStrategy {
            override val id = "s"; override val description = "s"
            override suspend fun resolve(trackId: String) = ResolvedStream(trackId, "s", "https://h/videoplayback?expire=999&sig=ABCDEFG&x=1")
        })), http)
        r.get("vid")
        assertTrue(r.tamper("vid"))
        assertEquals("https://h/videoplayback?expire=999&sig=XXXXEFG&x=1", r.current("vid")!!.url)
    }
}
