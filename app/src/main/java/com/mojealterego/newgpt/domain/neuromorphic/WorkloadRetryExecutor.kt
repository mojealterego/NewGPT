package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Bounded retry decorator. It retries only adapter-classified retryable failures,
 * checks cooperative cancellation before waiting and before each attempt, and
 * keeps the wait strategy injectable so tests need no wall-clock sleeps.
 *
 * Each delegated execution owns its request budget. maxAttempts bounds total
 * delegate calls, not retries after the first call.
 */
class WorkloadRetryExecutor(
    private val delegate: WorkloadExecutor,
    private val baseDelayMs: Long = 100L,
    private val maximumDelayMs: Long = 2_000L,
    private val wait: suspend (Long) -> Unit = { delay(it) }
) : WorkloadExecutor {
    init {
        require(baseDelayMs >= 0L) { "baseDelayMs must be non-negative." }
        require(maximumDelayMs >= baseDelayMs) { "maximumDelayMs must be >= baseDelayMs." }
        require(maximumDelayMs <= MAX_DELAY_MS) { "maximumDelayMs exceeds the safety limit." }
    }

    override suspend fun execute(
        request: WorkloadRequest,
        cancellation: WorkloadCancellation
    ): WorkloadResult {
        val started = System.nanoTime()
        try {
            request.validate()
            cancellation.throwIfCancelled()

            var attempt = 1
            while (true) {
                cancellation.throwIfCancelled()
                val result = delegate.execute(request, cancellation)
                if (result !is WorkloadResult.Failure || !result.retryable ||
                    attempt >= request.maxAttempts) {
                    return result
                }

                val delayMs = backoffMs(attempt)
                cancellation.throwIfCancelled()
                if (delayMs > 0L) wait(delayMs)
                cancellation.throwIfCancelled()
                attempt++
            }
        } catch (cancelled: CancellationException) {
            // Preserve structured coroutine cancellation; translate only cooperative
            // workload cancellation into the domain's terminal result.
            currentCoroutineContext().ensureActive()
            return WorkloadResult.Failure(
                WorkloadFailure.CANCELLED,
                "Workload cancelled.",
                false,
                ((System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L)
            )
        }
    }

    private fun backoffMs(retryNumber: Int): Long {
        if (baseDelayMs == 0L) return 0L
        val shift = (retryNumber - 1).coerceIn(0, MAX_BACKOFF_SHIFT)
        val multiplier = 1L shl shift
        val exponential = if (baseDelayMs > maximumDelayMs / multiplier) {
            maximumDelayMs
        } else {
            baseDelayMs * multiplier
        }
        return exponential.coerceAtMost(maximumDelayMs)
    }

    companion object {
        private const val MAX_DELAY_MS = 30_000L
        private const val MAX_BACKOFF_SHIFT = 20
    }
}
