package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

class WorkloadAdapterResilienceTest {
    private class SimulatedOfflineFirstLedger : WorkloadIdempotencyLedger {
        private data class Entry(val digest: String, val result: WorkloadResult)
        private val mutex = Mutex()
        private val committed = mutableMapOf<String, Entry>()
        override suspend fun executeOnce(
            scopeId: String, epoch: Long, idempotencyKey: String, fingerprint: String,
            operation: suspend () -> WorkloadResult
        ): WorkloadResult = mutex.withLock {
            val key = "$scopeId:$epoch:$idempotencyKey"
            val existing = committed[key]
            if (existing != null) {
                if (existing.digest != fingerprint) return@withLock WorkloadResult.Failure(
                    WorkloadFailure.CONFLICT, "Idempotency key conflict.", false, 0
                )
                return@withLock existing.result
            }
            val result = operation()
            // Retryable errors are not committed; successful and terminal outcomes are replay-safe.
            if (result is WorkloadResult.Success || result is WorkloadResult.Failure && !result.retryable) {
                committed[key] = Entry(fingerprint, result)
            }
            result
        }
    }

    private fun request(kind: WorkloadKind, body: String, key: String = "resilience-key") =
        WorkloadRequest("resilience-job", key, kind, "resilience-scope", 5,
            WorkloadExecutionMode.STATEFUL_SCOPED, body, 1_000, 3)

    private val hyperPayload = "{\"document\":\"offline-safe\"}"
    private val idePayload = "{\"workspaceId\":\"resilience-scope\",\"relativePath\":\"src/Test.kt\",\"sourceUtf8\":\"class Test\"}"
    private val ocafPayload = "{\"taskType\":\"document.reconcile\",\"payloadUtf8\":\"revision=1\"}"

    @Test fun hyperRagOfflineFailureCanRetryAndThenReplaysCommit() = runBlocking {
        var attempts = 0
        val adapter = HyperRagWorkloadAdapter(HyperRagIndexPort { _, _, _, _ ->
            attempts++
            if (attempts == 1) throw HyperRagAdapterException(WorkloadFailure.OFFLINE, "Simulated offline.", true)
            "indexed"
        }, SimulatedOfflineFirstLedger())
        val request = request(WorkloadKind.HYPERRAG_INDEX, hyperPayload)
        val token = WorkloadCancellation { false }
        assertEquals(WorkloadFailure.OFFLINE, (adapter.execute(request, token) as WorkloadResult.Failure).reason)
        assertTrue(adapter.execute(request, token) is WorkloadResult.Success)
        assertTrue(adapter.execute(request, token) is WorkloadResult.Success)
        assertEquals(2, attempts)
    }

    @Test fun ideTransientFailureDoesNotPoisonIdempotencyRecord() = runBlocking {
        var attempts = 0
        val adapter = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ ->
            attempts++
            if (attempts == 1) throw IdeAdapterException(WorkloadFailure.TRANSIENT, "Simulated provider outage.", true)
            "diagnostics:0"
        }, SimulatedOfflineFirstLedger())
        val request = request(WorkloadKind.IDE_ANALYSIS, idePayload)
        val token = WorkloadCancellation { false }
        assertEquals(WorkloadFailure.TRANSIENT, (adapter.execute(request, token) as WorkloadResult.Failure).reason)
        assertTrue(adapter.execute(request, token) is WorkloadResult.Success)
        assertEquals(2, attempts)
    }

    @Test fun ocafOfflineRecoveryIsScopedAndCommittedResultIsStable() = runBlocking {
        var attempts = 0
        val adapter = OcafWorkloadAdapter(OcafTaskPort { _, _, _, _, _ ->
            attempts++
            if (attempts == 1) throw OcafAdapterException(WorkloadFailure.OFFLINE, "Simulated offline.", true)
            "reconciled"
        }, SimulatedOfflineFirstLedger())
        val request = request(WorkloadKind.OCAF_TASK, ocafPayload)
        val token = WorkloadCancellation { false }
        assertEquals(WorkloadFailure.OFFLINE, (adapter.execute(request, token) as WorkloadResult.Failure).reason)
        val committed = adapter.execute(request, token)
        assertEquals("reconciled", (committed as WorkloadResult.Success).outputUtf8)
        assertEquals(committed, adapter.execute(request, token))
        assertEquals(2, attempts)
        assertTrue(adapter.execute(request.copy(epoch = 6), token) is WorkloadResult.Success)
        assertEquals(3, attempts)
    }

    @Test fun cancellationDuringBoundedWorkIsNotCommittedAndCanResume() = runBlocking {
        val cancelled = AtomicBoolean(false)
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(HyperRagIndexPort { _, _, _, token ->
            calls++
            delay(10)
            token.throwIfCancelled()
            "committed"
        }, SimulatedOfflineFirstLedger())
        val request = request(WorkloadKind.HYPERRAG_INDEX, hyperPayload, "cancel-resume")
        val cancellation = WorkloadCancellation { cancelled.get() }
        val pending = async { adapter.execute(request, cancellation) }
        delay(2)
        cancelled.set(true)
        val result = pending.await()
        assertEquals(WorkloadFailure.CANCELLED, (result as WorkloadResult.Failure).reason)
        assertTrue(adapter.execute(request, WorkloadCancellation { false }) is WorkloadResult.Success)
        assertEquals(2, calls)
    }

    @Test fun ledgerReturnsConflictForDifferentPayloadAndSameScopeEpochKey() = runBlocking {
        var calls = 0
        val adapter = HyperRagWorkloadAdapter(HyperRagIndexPort { _, _, _, _ -> calls++; "ok" },
            SimulatedOfflineFirstLedger())
        val token = WorkloadCancellation { false }
        adapter.execute(request(WorkloadKind.HYPERRAG_INDEX, hyperPayload), token)
        val changed = adapter.execute(request(WorkloadKind.HYPERRAG_INDEX, "{\"document\":\"different\"}"), token)
        assertEquals(WorkloadFailure.CONFLICT, (changed as WorkloadResult.Failure).reason)
        assertFalse(changed.retryable)
        assertEquals(1, calls)
    }
}
