package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/**
 * Enforces a whole-operation deadline around an executor (normally the retry
 * decorator). Adapter request.budgetMs remains a per-attempt soft budget.
 *
 * The deadline policy is injected and must return a bounded positive duration.
 * No payload or workload contents are inspected to determine scheduling policy.
 */
class WorkloadDeadlineExecutor(
    private val delegate: WorkloadExecutor,
    private val totalBudgetMs: (WorkloadRequest) -> Long
) : WorkloadExecutor {
    override suspend fun execute(
        request: WorkloadRequest,
        cancellation: WorkloadCancellation
    ): WorkloadResult {
        val started = System.nanoTime()
        request.validate()
        cancellation.throwIfCancelled()

        val deadlineMs = totalBudgetMs(request)
        require(deadlineMs in 1L..MAX_OPERATION_BUDGET_MS) {
            "Whole-operation deadline must be 1..$MAX_OPERATION_BUDGET_MS ms."
        }

        return try {
            withTimeout(deadlineMs) {
                cancellation.throwIfCancelled()
                delegate.execute(request, cancellation)
            }
        } catch (timeout: TimeoutCancellationException) {
            // If the caller cancelled the enclosing coroutine, preserve that
            // cancellation instead of reporting this layer's timeout.
            currentCoroutineContext().ensureActive()
            WorkloadResult.Failure(
                WorkloadFailure.TIMEOUT,
                "Whole workload deadline exceeded.",
                true,
                elapsedMs(started)
            )
        } catch (cancelled: java.util.concurrent.CancellationException) {
            currentCoroutineContext().ensureActive()
            WorkloadResult.Failure(
                WorkloadFailure.CANCELLED,
                "Workload cancelled.",
                false,
                elapsedMs(started)
            )
        }
    }

    private fun elapsedMs(started: Long): Long =
        ((System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L)

    companion object {
        const val MAX_OPERATION_BUDGET_MS = 600_000L
    }
}
