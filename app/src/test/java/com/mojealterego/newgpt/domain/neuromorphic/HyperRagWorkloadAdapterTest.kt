package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class HyperRagWorkloadAdapterTest {
    private class SimulatedLedger : WorkloadIdempotencyLedger {
        private data class Stored(val fingerprint: String, val result: WorkloadResult)
        private val mutex = Mutex()
        private val results = mutableMapOf<String, Stored>()

        override suspend fun executeOnce(
            scopeId: String,
            epoch: Long,
            idempotencyKey: String,
            fingerprint: String,
            operation: suspend () -> WorkloadResult
        ): WorkloadResult = mutex.withLock {
            val key = "$scopeId:$epoch:$idempotencyKey"
            val prior = results[key]
            if (prior != null) {
                if (prior.fingerprint != fingerprint) {
                    return@withLock WorkloadResult.Failure(
                        WorkloadFailure.CONFLICT, "Idempotency key conflict.", false, 0
                    )
                }
                return@withLock prior.result
            }
            val result = operation()
            if (result is WorkloadResult.Success ||
                result is WorkloadResult.Failure && !result.retryable) {
                results[key] = Stored(fingerprint, result)
            }
            result
        }
    }

    private fun request(
        payload: String = "{\"id\":\"item-1\"}",
        kind: WorkloadKind = WorkloadKind.HYPERRAG_INDEX,
        scope: String = "scope-1",
        epoch: Long = 3,
        key: String = "index-1",
        budget: Long = 500
    ) = WorkloadRequest(
        workloadId = "hyperrag-job",
        idempotencyKey = key,
        kind = kind,
        scopeId = scope,
        epoch = epoch,
        mode = WorkloadExecutionMode.STATEFUL_SCOPED,
        payloadUtf8 = payload,
        budgetMs = budget,
        maxAttempts = 2
    )

    @Test fun indexesAndReplaysSameIdempotentRequest() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> calls++; "indexed:1" },
            SimulatedLedger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token)
        val second = adapter.execute(request(), token)
        assertEquals(WorkloadResult.Success("indexed:1", 0).outputUtf8,
            (first as WorkloadResult.Success).outputUtf8)
        assertEquals(first, second)
        assertEquals(1, calls)
    }

    @Test fun reusedKeyWithDifferentPayloadReturnsConflict() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> calls++; "ok" },
            SimulatedLedger()
        )
        val token = WorkloadCancellation { false }
        assertTrue(adapter.execute(request(), token) is WorkloadResult.Success)
        val conflict = adapter.execute(request(payload = "{\"id\":\"changed\"}"), token)
        assertEquals(WorkloadFailure.CONFLICT, (conflict as WorkloadResult.Failure).reason)
        assertFalse(conflict.retryable)
        assertEquals(1, calls)
    }

    @Test fun kindMismatchIsRejectedBeforeBackendAccess() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> calls++; "should-not-run" },
            SimulatedLedger()
        )
        val result = adapter.execute(
            request(kind = WorkloadKind.IDE_ANALYSIS),
            WorkloadCancellation { false }
        )
        assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
        assertEquals(0, calls)
    }

    @Test fun cancellationIsTerminalAndBackendIsNotCalledWhenAlreadyCancelled() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> calls++; "unexpected" },
            SimulatedLedger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { true })
        assertEquals(WorkloadFailure.CANCELLED, (result as WorkloadResult.Failure).reason)
        assertFalse((result as WorkloadResult.Failure).retryable)
        assertEquals(0, calls)
    }

    @Test fun adapterBudgetProducesRetryableTimeout() = runBlocking {
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> delay(100); "late" },
            SimulatedLedger()
        )
        val result = adapter.execute(request(budget = 10), WorkloadCancellation { false })
        assertEquals(WorkloadFailure.TIMEOUT, (result as WorkloadResult.Failure).reason)
        assertTrue((result as WorkloadResult.Failure).retryable)
    }

    @Test fun arbitraryBackendExceptionDoesNotLeakDetails() = runBlocking {
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> throw IllegalStateException("token=secret-document") },
            SimulatedLedger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false })
        assertEquals("HyperRAG adapter failed.", (result as WorkloadResult.Failure).safeMessage)
        assertFalse(result.safeMessage.contains("secret-document"))
    }

    @Test fun ledgerNamespaceIncludesScopeAndEpoch() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> calls++; "indexed:$calls" },
            SimulatedLedger()
        )
        val token = WorkloadCancellation { false }
        adapter.execute(request(), token)
        adapter.execute(request(scope = "scope-2"), token)
        adapter.execute(request(epoch = 4), token)
        assertEquals(3, calls)
    }

    @Test fun malformedSurrogateOutputIsClippedBeforeSuccessResult() = runBlocking {
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> "stable\uD800tail" },
            SimulatedLedger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Success)
        assertEquals("stable", (result as WorkloadResult.Success).outputUtf8)
    }

    @Test fun outputIsBoundedByUtf8BytesWithoutBreakingCodePoints() = runBlocking {
        val oversized = "🙂".repeat(WorkloadRequest.MAX_OUTPUT_BYTES / 4 + 20)
        val adapter = HyperRagWorkloadAdapter(
            HyperRagIndexPort { _, _, _, _ -> oversized },
            SimulatedLedger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Success)
        assertTrue((result as WorkloadResult.Success).outputUtf8.toByteArray(Charsets.UTF_8).size <=
            WorkloadRequest.MAX_OUTPUT_BYTES)
    }
}
