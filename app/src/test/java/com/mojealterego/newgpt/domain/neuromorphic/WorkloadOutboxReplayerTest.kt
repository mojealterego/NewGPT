package com.mojealterego.newgpt.domain.neuromorphic

import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkloadOutboxReplayerTest {
    @Test
    fun successfulLeaseIsCompletedAndBatchIsBounded() = runBlocking {
        val fake = FakeOutbox(requests(3))
        val executor = WorkloadExecutor { request, _ ->
            WorkloadResult.Success("ok", 1L)
        }
        val summary = WorkloadOutboxReplayer(fake, executor).replayBatch(
            maxItems = 2,
            clock = { 100L }
        )
        assertEquals(2, summary.claimed)
        assertEquals(2, summary.completed)
        assertEquals(0, summary.deferred)
        assertEquals(0, summary.dead)
        assertEquals(2, fake.completedTokens.size)
        assertEquals(1, fake.remaining.size)
    }

    @Test
    fun transientFailureUsesBoundedExponentialBackoffAndDefers() = runBlocking {
        val fake = FakeOutbox(requests(1))
        val executor = WorkloadExecutor { _, _ ->
            WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "temporary", true, 1L)
        }
        val summary = WorkloadOutboxReplayer(fake, executor).replayBatch(
            clock = { 10_000L }
        )
        assertEquals(1, summary.claimed)
        assertEquals(1, summary.deferred)
        assertEquals(11_000L, fake.retryAt)
        assertEquals(WorkloadFailure.TRANSIENT, fake.failure)
    }

    @Test
    fun cancellationReleasesLeaseAndPropagates() = runBlocking {
        val fake = FakeOutbox(requests(1))
        val executor = WorkloadExecutor { _, _ -> throw CancellationException("cancel") }
        try {
            WorkloadOutboxReplayer(fake, executor).replayBatch(clock = { 500L })
            throw AssertionError("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertTrue(fake.released)
            assertEquals(0, fake.completedTokens.size)
        }
    }

    @Test
    fun invalidBatchAndLeaseBoundsAreRejected() = runBlocking {
        val fake = FakeOutbox(requests(1))
        val executor = WorkloadExecutor { _, _ -> WorkloadResult.Success("", 0L) }
        val replayer = WorkloadOutboxReplayer(fake, executor)
        try {
            replayer.replayBatch(maxItems = 0)
            throw AssertionError("Expected batch validation")
        } catch (_: IllegalArgumentException) {
            // Expected contract rejection.
        }
        try {
            replayer.replayBatch(leaseDurationMs = 999L)
            throw AssertionError("Expected lease validation")
        } catch (_: IllegalArgumentException) {
            // Expected contract rejection.
        }
    }

    private fun requests(count: Int): List<WorkloadRequest> = (0 until count).map { index ->
        WorkloadRequest(
            workloadId = "replay-$index",
            idempotencyKey = "idem-$index",
            kind = WorkloadKind.HYPERRAG_INDEX,
            scopeId = "test-scope",
            epoch = 0L,
            mode = WorkloadExecutionMode.STATELESS,
            payloadUtf8 = "payload-$index",
            budgetMs = 1_000L,
            maxAttempts = 3
        )
    }

    private class FakeOutbox(initial: List<WorkloadRequest>) : WorkloadOutbox {
        val remaining = initial.toMutableList()
        val completedTokens = mutableListOf<String>()
        var released = false
        var retryAt = -1L
        var failure: WorkloadFailure? = null

        override suspend fun enqueue(request: WorkloadRequest, nowEpochMs: Long) =
            WorkloadEnqueueResult.ENQUEUED

        override suspend fun claimNext(nowEpochMs: Long, leaseDurationMs: Long): WorkloadOutboxLease? {
            val request = remaining.firstOrNull() ?: return null
            remaining.removeAt(0)
            return WorkloadOutboxLease(request, "lease-${request.idempotencyKey}", 1, nowEpochMs + leaseDurationMs)
        }

        override suspend fun complete(lease: WorkloadOutboxLease): Boolean {
            completedTokens += lease.leaseToken
            return true
        }

        override suspend fun fail(
            lease: WorkloadOutboxLease,
            failure: WorkloadFailure,
            retryable: Boolean,
            retryAtEpochMs: Long
        ): Boolean {
            this.failure = failure
            this.retryAt = retryAtEpochMs
            return true
        }

        override suspend fun release(lease: WorkloadOutboxLease, nowEpochMs: Long): Boolean {
            released = true
            remaining.add(0, lease.request)
            return true
        }

        override suspend fun queuedCount() = remaining.size
        override suspend fun deadCount() = 0
    }
}
