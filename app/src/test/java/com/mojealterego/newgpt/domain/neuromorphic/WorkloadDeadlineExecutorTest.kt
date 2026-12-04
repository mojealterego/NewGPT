package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkloadDeadlineExecutorTest {
    private fun request() = WorkloadRequest(
        workloadId = "deadline-work",
        idempotencyKey = "deadline-key",
        kind = WorkloadKind.HYPERRAG_INDEX,
        scopeId = "deadline-scope",
        epoch = 0,
        mode = WorkloadExecutionMode.STATELESS,
        payloadUtf8 = "{\"doc\":\"bounded\"}",
        budgetMs = 1_000,
        maxAttempts = 3
    )

    @Test fun wholeOperationTimeoutReturnsClassifiedFailure() = runBlocking {
        var calls = 0
        val executor = WorkloadDeadlineExecutor(
            WorkloadExecutor { _, _ -> calls++; delay(250); WorkloadResult.Success("late", 250) },
            totalBudgetMs = { 30L }
        )

        val result = executor.execute(request(), WorkloadCancellation { false })
        assertEquals(1, calls)
        assertEquals(WorkloadFailure.TIMEOUT, (result as WorkloadResult.Failure).reason)
        assertTrue(result.retryable)
        assertTrue(result.safeMessage.contains("deadline"))
    }

    @Test fun successfulOperationCompletesWithinDeadline() = runBlocking {
        val executor = WorkloadDeadlineExecutor(
            WorkloadExecutor { _, _ -> WorkloadResult.Success("ok", 1) },
            totalBudgetMs = { 500L }
        )

        assertEquals(WorkloadResult.Success("ok", 1),
            executor.execute(request(), WorkloadCancellation { false }))
    }

    @Test fun cooperativeCancellationDoesNotInvokeDelegate() = runBlocking {
        var calls = 0
        val executor = WorkloadDeadlineExecutor(
            WorkloadExecutor { _, _ -> calls++; WorkloadResult.Success("bad", 0) },
            totalBudgetMs = { 500L }
        )

        val result = executor.execute(request(), WorkloadCancellation { true })
        assertEquals(0, calls)
        assertEquals(WorkloadFailure.CANCELLED, (result as WorkloadResult.Failure).reason)
        assertFalse(result.retryable)
    }

    @Test fun callerCoroutineCancellationPropagates() = runBlocking {
        val executor = WorkloadDeadlineExecutor(
            WorkloadExecutor { _, _ ->
                delay(10_000)
                WorkloadResult.Success("unreachable", 0)
            },
            totalBudgetMs = { 30_000L }
        )
        val job = async { executor.execute(request(), WorkloadCancellation { false }) }
        delay(20)
        job.cancel(CancellationException("test caller cancelled"))

        try {
            job.await()
            fail("Expected caller cancellation to propagate.")
        } catch (_: CancellationException) {
            // Structured cancellation must not be translated to TIMEOUT.
        }
    }

    @Test fun rejectsUnboundedOrZeroDeadlinePolicy() = runBlocking {
        val executor = WorkloadDeadlineExecutor(
            WorkloadExecutor { _, _ -> WorkloadResult.Success("never", 0) },
            totalBudgetMs = { WorkloadDeadlineExecutor.MAX_OPERATION_BUDGET_MS + 1 }
        )

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { executor.execute(request(), WorkloadCancellation { false }) }
        }
    }
}
