package dev.modulo.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

data class Attempt(
    val trackId: String,
    val strategyId: String,
    val startedAtMs: Long,
    val durationMs: Long,
    val failure: FailureKind?,
    val httpStatus: Int?,
    val message: String?,
)

data class ChainResult(
    val trackId: String,
    val stream: ResolvedStream?,
    val attempts: List<Attempt>,
) {
    val succeeded get() = stream != null
}

data class StrategyHealthSnapshot(
    val strategyId: String,
    val enabled: Boolean,
    val successes: Int,
    val failures: Int,
    val consecutiveFailures: Int,
    val demotedUntilMs: Long,
)

/**
 * Tries strategies in order until one returns a stream.
 *
 * Health: a strategy that fails [demoteAfter] times in a row (resolve failures or failures reported
 * later through [reportPlaybackFailure]) is moved to the end of the order for [demoteForMs], so one
 * broken client does not add seconds to every track. It is never removed: if everything else fails
 * it is still tried. A success resets its counter.
 */
class StrategyChain(
    private val strategies: List<PlaybackStrategy>,
    private val isEnabled: (String) -> Boolean = { true },
    private val defaultTimeoutMs: Long? = null,
    private val demoteAfter: Int = 3,
    private val demoteForMs: Long = 10 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Health {
        var successes = 0
        var failures = 0
        var consecutive = 0
        var demotedUntil = 0L
    }

    private val health = ConcurrentHashMap<String, Health>()
    private fun h(id: String) = health.getOrPut(id) { Health() }

    /** The order the next resolve would use (enabled strategies only). */
    fun currentOrder(preferFirst: String? = null, exclude: Set<String> = emptySet()): List<PlaybackStrategy> {
        val now = clock()
        val candidates = strategies.filter { isEnabled(it.id) && it.id !in exclude }
        val (demoted, healthy) = candidates.partition { h(it.id).demotedUntil > now }
        val ordered = healthy + demoted
        val first = ordered.firstOrNull { it.id == preferFirst }
        return if (first != null) listOf(first) + (ordered - first) else ordered
    }

    suspend fun resolve(
        trackId: String,
        onlyStrategy: String? = null,
        preferFirst: String? = null,
        exclude: Set<String> = emptySet(),
    ): ChainResult {
        val chosen = if (onlyStrategy != null) {
            strategies.filter { it.id == onlyStrategy }.also {
                require(it.isNotEmpty()) { "No strategy matches '$onlyStrategy'" }
            }
        } else currentOrder(preferFirst, exclude)
        val attempts = mutableListOf<Attempt>()
        for (strategy in chosen) {
            val start = clock()
            val budget = defaultTimeoutMs ?: strategy.timeoutMs
            try {
                val stream = withTimeout(budget) { strategy.resolve(trackId) }
                attempts += Attempt(trackId, strategy.id, start, clock() - start, null, null, null)
                recordSuccess(strategy.id)
                return ChainResult(trackId, stream, attempts)
            } catch (e: TimeoutCancellationException) {
                attempts += Attempt(trackId, strategy.id, start, clock() - start, FailureKind.TIMEOUT, null, "No result after $budget ms")
                recordFailure(strategy.id)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val se = classify(t)
                attempts += Attempt(trackId, strategy.id, start, clock() - start, se.kind, se.httpStatus, se.message)
                // A track that is genuinely unavailable says nothing about the strategy's health.
                if (se.kind != FailureKind.UNAVAILABLE && se.kind != FailureKind.AGE_OR_SIGN_IN) recordFailure(strategy.id)
            }
        }
        return ChainResult(trackId, null, attempts)
    }

    /** Called by the player when a stream from [strategyId] failed after resolving (e.g. 403 mid-track). */
    fun reportPlaybackFailure(strategyId: String) { recordFailure(strategyId) }

    fun reportPlaybackSuccess(strategyId: String) { recordSuccess(strategyId) }

    private fun recordSuccess(id: String): Unit = synchronized(this) {
        h(id).apply { successes++; consecutive = 0; demotedUntil = 0 }
        Unit
    }

    private fun recordFailure(id: String): Unit = synchronized(this) {
        h(id).apply {
            failures++; consecutive++
            if (consecutive >= demoteAfter) demotedUntil = clock() + demoteForMs
        }
        Unit
    }

    fun snapshot(): List<StrategyHealthSnapshot> = strategies.map {
        val x = h(it.id)
        StrategyHealthSnapshot(it.id, isEnabled(it.id), x.successes, x.failures, x.consecutive, x.demotedUntil)
    }
}
