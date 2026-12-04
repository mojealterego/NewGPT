package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkloadRetryExecutorTest {
    private fun request(maxAttempts: Int = 3) = WorkloadRequest(
        workloadId = "retry-work",
        idempotencyKey = "retry-key",
        kind = WorkloadKind.OCAF_TASK,
        scopeId = "retry-scope",
        epoch = 4,
        mode = WorkloadExecutionMode.STATEFUL_SCOPED,
        payloadUtf8 = "{\"taskType\":\"sync.run\",\"payloadUtf8\":\"x\"}",
        budgetMs = 1_000,
        maxAttempts = maxAttempts
    )

    private fun failure(retryable: Boolean) = WorkloadResult.Failure(
        WorkloadFailure.TRANSIENT, "safe retry status", retryable, 1
    )

    @Test fun retriesRetryableFailuresAndReturnsFirstSuccess() = runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ ->
                calls++
                if (calls < 3) failure(true) else WorkloadResult.Success("committed", 2)
            },
            baseDelayMs = 10,
            maximumDelayMs = 100,
            wait = { waits += it }
        )

        val result = retry.execute(request(), WorkloadCancellation { false })
        assertEquals(WorkloadResult.Success("committed", 2), result)
        assertEquals(3, calls)
        assertEquals(listOf(10L, 20L), waits)
    }

    @Test fun neverExceedsRequestAttemptLimit() = runBlocking {
        var calls = 0
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ -> calls++; failure(true) },
            baseDelayMs = 0,
            wait = { fail("zero delay must not invoke waiter") }
        )

        val result = retry.execute(request(maxAttempts = 2), WorkloadCancellation { false })
        assertEquals(2, calls)
        assertEquals(WorkloadFailure.TRANSIENT, (result as WorkloadResult.Failure).reason)
        assertTrue(result.retryable)
    }

    @Test fun terminalFailureIsReturnedWithoutRetry() = runBlocking {
        var calls = 0
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ -> calls++; failure(false) },
            wait = { fail("terminal result must not wait") }
        )

        val result = retry.execute(request(), WorkloadCancellation { false })
        assertEquals(1, calls)
        assertFalse((result as WorkloadResult.Failure).retryable)
    }

    @Test fun cancellationDuringBackoffStopsBeforeNextAttempt() = runBlocking {
        var calls = 0
        var cancelled = false
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ -> calls++; failure(true) },
            baseDelayMs = 1,
            wait = { cancelled = true }
        )

        val result = retry.execute(request(), WorkloadCancellation { cancelled })
        assertEquals(1, calls)
        assertEquals(WorkloadFailure.CANCELLED, (result as WorkloadResult.Failure).reason)
        assertFalse(result.retryable)
    }

    @Test fun callerCancellationIsPropagatedNotConvertedToFailure() = runBlocking {
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ ->
                currentCoroutineContext().cancel(CancellationException("caller cancelled"))
                WorkloadResult.Success("unreachable", 0)
            },
            wait = { fail("cancellation must not retry") }
        )

        try {
            retry.execute(request(), WorkloadCancellation { false })
            fail("expected cancellation")
        } catch (_: CancellationException) {
            // Expected: cancellation remains control flow.
        }
    }

    @Test fun backoffIsCappedAndConstructorRejectsUnsafeBounds() = runBlocking {
        val waits = mutableListOf<Long>()
        val retry = WorkloadRetryExecutor(
            WorkloadExecutor { _, _ -> failure(true) },
            baseDelayMs = 8,
            maximumDelayMs = 16,
            wait = { waits += it }
        )

        retry.execute(request(maxAttempts = 5), WorkloadCancellation { false })
        assertEquals(listOf(8L, 16L, 16L, 16L), waits)
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadRetryExecutor(WorkloadExecutor { _, _ -> failure(true) },
                baseDelayMs = 1, maximumDelayMs = 30_001)
        }
    }
}
