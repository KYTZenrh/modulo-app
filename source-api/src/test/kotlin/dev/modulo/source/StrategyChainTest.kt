package dev.modulo.source

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class StrategyChainTest {
    private class Fake(override val id: String, var behavior: suspend (String) -> ResolvedStream) : PlaybackStrategy {
        override val description = id
        override val timeoutMs = 5_000L
        var calls = 0
        override suspend fun resolve(trackId: String): ResolvedStream { calls++; return behavior(trackId) }
    }

    private fun stream(id: String, t: String = "x") = ResolvedStream(t, id, "https://example.invalid/$id")
    private fun ok(id: String) = Fake(id) { stream(id, it) }
    private fun forbidden(id: String) = Fake(id) { throw SourceException(FailureKind.FORBIDDEN_403, "403", 403) }

    private var now = 1_000_000L
    private fun chain(vararg s: PlaybackStrategy, enabled: (String) -> Boolean = { true }) =
        StrategyChain(s.toList(), isEnabled = enabled, clock = { now })

    @Test
    fun firstSuccessWinsAndLaterStrategiesAreNotCalled() = runTest {
        val a = ok("a"); val b = ok("b")
        val r = chain(a, b).resolve("x")
        assertEquals("a", r.stream?.strategyId)
        assertEquals(0, b.calls)
        assertEquals(1, r.attempts.size)
    }

    @Test
    fun forbiddenFallsThroughToNextStrategy() = runTest {
        val r = chain(forbidden("a"), ok("b")).resolve("x")
        assertEquals("b", r.stream?.strategyId)
        assertEquals(FailureKind.FORBIDDEN_403, r.attempts[0].failure)
        assertEquals(403, r.attempts[0].httpStatus)
        assertNull(r.attempts[1].failure)
    }

    @Test
    fun hangingStrategyTimesOutAndChainContinues() = runTest {
        val hang = Fake("hang") { delay(60_000); error("unreachable") }
        val r = StrategyChain(listOf(hang, ok("b")), defaultTimeoutMs = 1_000).resolve("x")
        assertEquals("b", r.stream?.strategyId)
        assertEquals(FailureKind.TIMEOUT, r.attempts[0].failure)
    }

    @Test
    fun perStrategyTimeoutIsUsedWhenNoDefault() = runTest {
        val hang = object : PlaybackStrategy {
            override val id = "slow"; override val description = id; override val timeoutMs = 300L
            override suspend fun resolve(trackId: String): ResolvedStream { delay(10_000); error("unreachable") }
        }
        val r = StrategyChain(listOf(hang, ok("b"))).resolve("x")
        assertEquals(FailureKind.TIMEOUT, r.attempts[0].failure)
        assertTrue(r.attempts[0].message!!.contains("300"))
    }

    @Test
    fun allFailingReportsEveryAttempt() = runTest {
        val net = Fake("net") { throw SocketTimeoutException("read timed out") }
        val boom = Fake("boom") { throw IllegalStateException("weird") }
        val r = chain(forbidden("a"), net, boom).resolve("x")
        assertFalse(r.succeeded)
        assertEquals(listOf(FailureKind.FORBIDDEN_403, FailureKind.TIMEOUT, FailureKind.UNKNOWN), r.attempts.map { it.failure })
    }

    @Test
    fun onlyStrategyRestrictsTheChain() = runTest {
        val a = ok("a"); val b = ok("b")
        val r = chain(a, b).resolve("x", onlyStrategy = "b")
        assertEquals("b", r.stream?.strategyId)
        assertEquals(0, a.calls)
    }

    @Test
    fun disabledStrategiesAreSkipped() = runTest {
        val a = ok("a"); val b = ok("b")
        val r = chain(a, b, enabled = { it != "a" }).resolve("x")
        assertEquals("b", r.stream?.strategyId)
        assertEquals(0, a.calls)
    }

    /** Expiry recovery: re-resolve with the strategy that was playing first, even if it is not first in order. */
    @Test
    fun preferFirstIsTriedFirst() = runTest {
        val a = ok("a"); val b = ok("b")
        val r = chain(a, b).resolve("x", preferFirst = "b")
        assertEquals("b", r.stream?.strategyId)
        assertEquals(0, a.calls)
    }

    /** Mid-track 403 that survives a same-strategy re-resolve: next attempt excludes it. */
    @Test
    fun excludeSkipsStrategy() = runTest {
        val a = ok("a"); val b = ok("b")
        val r = chain(a, b).resolve("x", exclude = setOf("a"))
        assertEquals("b", r.stream?.strategyId)
        assertEquals(0, a.calls)
    }

    @Test
    fun repeatedFailuresDemoteStrategyThenItRecovers() = runTest {
        val a = forbidden("a"); val b = ok("b")
        val c = chain(a, b)
        repeat(3) { c.resolve("x") }
        assertEquals(listOf("b", "a"), c.currentOrder().map { it.id })
        val before = a.calls
        c.resolve("x")
        assertEquals("demoted strategy not tried when a later one works", before, a.calls)
        now += 11 * 60_000L
        assertEquals(listOf("a", "b"), c.currentOrder().map { it.id })
        a.behavior = { stream("a", it) }
        assertEquals("a", c.resolve("x").stream?.strategyId)
        assertEquals(0, c.snapshot().first { it.strategyId == "a" }.consecutiveFailures)
    }

    @Test
    fun demotedStrategyIsStillTriedWhenEverythingElseFails() = runTest {
        val a = Fake("a") { stream("a", it) }
        val b = forbidden("b")
        val c = chain(a, b)
        repeat(3) { c.reportPlaybackFailure("a") }
        assertEquals(listOf("b", "a"), c.currentOrder().map { it.id })
        assertEquals("a", c.resolve("x").stream?.strategyId)
    }

    @Test
    fun unavailableTrackDoesNotHurtStrategyHealth() = runTest {
        val a = Fake("a") { throw SourceException(FailureKind.UNAVAILABLE, "Video unavailable") }
        val c = chain(a)
        repeat(5) { c.resolve("x") }
        assertEquals(0, c.snapshot().single().consecutiveFailures)
    }

    @Test
    fun classifyMapsCommonMessages() {
        assertEquals(FailureKind.FORBIDDEN_403, classify(RuntimeException("HTTP 403 Forbidden")).kind)
        assertEquals(FailureKind.AGE_OR_SIGN_IN, classify(RuntimeException("Sign in to confirm you're not a bot")).kind)
        assertEquals(FailureKind.UNAVAILABLE, classify(RuntimeException("Video unavailable")).kind)
        assertEquals(FailureKind.NETWORK, classify(java.net.UnknownHostException("www.youtube.com")).kind)
        assertEquals(FailureKind.TIMEOUT, classify(SocketTimeoutException("timeout")).kind)
    }
}
