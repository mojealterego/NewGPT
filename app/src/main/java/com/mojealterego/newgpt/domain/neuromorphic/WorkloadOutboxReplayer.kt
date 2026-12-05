package com.mojealterego.newgpt.domain.neuromorphic

import java.util.concurrent.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
/** Deterministic bounded replay policy; scheduling cadence belongs to the platform worker. */
class WorkloadOutboxReplayer(
    private val outbox: WorkloadOutbox,
    private val executor: WorkloadExecutor
) {
    suspend fun replayBatch(
        maxItems: Int = DEFAULT_BATCH_SIZE,
        leaseDurationMs: Long = DEFAULT_LEASE_MILLIS,
        clock: () -> Long = System::currentTimeMillis
    ): WorkloadReplaySummary {
        require(maxItems in 1..MAX_BATCH_SIZE) { "Replay batch size must be 1..$MAX_BATCH_SIZE." }
        require(leaseDurationMs in MIN_LEASE_MILLIS..MAX_LEASE_MILLIS) {
            "Lease duration must be between 1 second and 5 minutes."
        }
        var claimed = 0
        var completed = 0
        var deferred = 0
        var dead = 0

        var remaining = maxItems
        while (remaining > 0) {
            remaining--
            val now = clock()
            require(now >= 0L) { "Replay clock returned a negative timestamp." }
            val lease = outbox.claimNext(now, leaseDurationMs) ?: break
            claimed++
            val result = try {
                val job = currentCoroutineContext()[Job]
                executor.execute(lease.request, WorkloadCancellation { job?.isActive == false })
            } catch (cancelled: CancellationException) {
                try {
                    outbox.release(lease, clock().coerceAtLeast(0L))
                } catch (releaseFailure: Exception) {
                    cancelled.addSuppressed(releaseFailure)
                }
                throw cancelled
            } catch (_: Exception) {
                WorkloadResult.Failure(
                    WorkloadFailure.TRANSIENT,
                    "Workload adapter failed during offline replay.",
                    true,
                    0L
                )
            }

            when (result) {
                is WorkloadResult.Success -> {
                    if (outbox.complete(lease)) completed++
                }
                is WorkloadResult.Failure -> {
                    val retryNow = clock().coerceAtLeast(0L)
                    val delay = retryDelayMillis(lease.attempt)
                    val retryAt = if (retryNow > Long.MAX_VALUE - delay) Long.MAX_VALUE
                    else retryNow + delay
                    if (outbox.fail(lease, result.reason, result.retryable, retryAt)) {
                        if (result.retryable && lease.attempt < lease.request.maxAttempts) deferred++
                        else dead++
                    }
                }
            }
        }
        return WorkloadReplaySummary(claimed, completed, deferred, dead)
    }

    private fun retryDelayMillis(attempt: Int): Long {
        val exponent = (attempt - 1).coerceIn(0, 10)
        return (BASE_RETRY_DELAY_MILLIS * (1L shl exponent)).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 8
        const val MAX_BATCH_SIZE = 100
        const val DEFAULT_LEASE_MILLIS = 60_000L
        const val MIN_LEASE_MILLIS = 1_000L
        const val MAX_LEASE_MILLIS = 300_000L
        const val BASE_RETRY_DELAY_MILLIS = 1_000L
        const val MAX_RETRY_DELAY_MILLIS = 300_000L
    }
}
