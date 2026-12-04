package com.mojealterego.newgpt.domain.neuromorphic

/**
 * Canonical composition order for workload execution:
 * adapter -> bounded retries -> whole-operation deadline.
 *
 * The adapter retains its idempotency ledger and per-attempt timeout. This
 * factory adds policy without bypassing the adapter or persisting retry errors.
 */
object WorkloadExecutionPipeline {
    fun create(
        adapter: WorkloadExecutor,
        totalBudgetMs: (WorkloadRequest) -> Long,
        baseDelayMs: Long = 100L,
        maximumDelayMs: Long = 2_000L,
        wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
    ): WorkloadExecutor {
        val retrying = WorkloadRetryExecutor(
            delegate = adapter,
            baseDelayMs = baseDelayMs,
            maximumDelayMs = maximumDelayMs,
            wait = wait
        )
        return WorkloadDeadlineExecutor(retrying, totalBudgetMs)
    }
}
