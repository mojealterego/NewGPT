package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class OcafWorkloadAdapterTest {
    private class Ledger : WorkloadIdempotencyLedger {
        private data class Entry(val fingerprint: String, val result: WorkloadResult)
        private val mutex = Mutex()
        private val stored = mutableMapOf<String, Entry>()
        override suspend fun executeOnce(
            scopeId: String, epoch: Long, idempotencyKey: String, fingerprint: String,
            operation: suspend () -> WorkloadResult
        ): WorkloadResult = mutex.withLock {
            val key = "$scopeId:$epoch:$idempotencyKey"
            val old = stored[key]
            if (old != null) {
                if (old.fingerprint != fingerprint) return@withLock WorkloadResult.Failure(
                    WorkloadFailure.CONFLICT, "Idempotency key conflict.", false, 0
                )
                return@withLock old.result
            }
            val result = operation()
            if (result is WorkloadResult.Success || result is WorkloadResult.Failure && !result.retryable) {
                stored[key] = Entry(fingerprint, result)
            }
            result
        }
    }

    private fun payload(type: String = "document.reconcile", data: String = "{\"revision\":2}",
                        extra: Boolean = false): String {
        val fields = mutableMapOf("taskType" to JsonPrimitive(type), "payloadUtf8" to JsonPrimitive(data))
        if (extra) fields["arbitraryCommand"] = JsonPrimitive("rm -rf")
        return JsonObject(fields).toString()
    }

    private fun request(json: String = payload(), budget: Long = 1_000,
                        kind: WorkloadKind = WorkloadKind.OCAF_TASK) = WorkloadRequest(
        workloadId = "ocaf-job",
        idempotencyKey = "ocaf-idem",
        kind = kind,
        scopeId = "ocaf-scope",
        epoch = 12,
        mode = WorkloadExecutionMode.STATEFUL_SCOPED,
        payloadUtf8 = json,
        budgetMs = budget,
        maxAttempts = 2
    )

    @Test fun executesWhitelistedTypedTaskAndReplaysSameKey() = runBlocking {
        var calls = 0
        val allowed = setOf("document.reconcile")
        val adapter = OcafWorkloadAdapter(
            OcafTaskPort { _, _, type, payload, _ ->
                require(type in allowed) { "Task type is not registered." }
                calls++
                "committed:$payload"
            }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token)
        val second = adapter.execute(request(), token)
        assertTrue(first is WorkloadResult.Success)
        assertEquals(first, second)
        assertEquals(1, calls)
    }

    @Test fun rejectsUnknownAndMalformedTaskTypeBeforeBackend() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(OcafTaskPort { _, _, _, _, _ -> calls++; "x" }, Ledger())
        listOf("Uppercase", "../escape", "task;execute", "").forEach { type ->
            val result = adapter.execute(request(payload(type)), WorkloadCancellation { false })
            assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
        }
        assertEquals(0, calls)
    }

    @Test fun rejectsUnexpectedFieldsAndWrongWorkloadKind() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(OcafTaskPort { _, _, _, _, _ -> calls++; "x" }, Ledger())
        val token = WorkloadCancellation { false }
        assertEquals(WorkloadFailure.INVALID_INPUT,
            (adapter.execute(request(payload(extra = true)), token) as WorkloadResult.Failure).reason)
        assertEquals(WorkloadFailure.INVALID_INPUT,
            (adapter.execute(request(kind = WorkloadKind.IDE_ANALYSIS), token) as WorkloadResult.Failure).reason)
        assertEquals(0, calls)
    }

    @Test fun timeoutCancellationAndTransientBackendFailureAreClassified() = runBlocking {
        val slow = OcafWorkloadAdapter(OcafTaskPort { _, _, _, _, _ -> delay(80); "late" }, Ledger())
        assertEquals(WorkloadFailure.TIMEOUT,
            (slow.execute(request(budget = 5), WorkloadCancellation { false }) as WorkloadResult.Failure).reason)
        assertEquals(WorkloadFailure.CANCELLED,
            (slow.execute(request(), WorkloadCancellation { true }) as WorkloadResult.Failure).reason)

        val failing = OcafWorkloadAdapter(
            OcafTaskPort { _, _, _, _, _ -> throw IllegalStateException("private-state") }, Ledger()
        )
        val result = failing.execute(request(), WorkloadCancellation { false }) as WorkloadResult.Failure
        assertEquals(WorkloadFailure.TRANSIENT, result.reason)
        assertTrue(result.retryable)
        assertFalse(result.safeMessage.contains("private-state"))
    }

    @Test fun payloadLimitAndEpochIsolationAreEnforced() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(OcafTaskPort { _, _, _, _, _ -> calls++; "ok" }, Ledger())
        val oversized = request(payload(data = "x".repeat(WorkloadRequest.MAX_INPUT_BYTES + 1)))
        assertEquals(WorkloadFailure.INVALID_INPUT,
            (adapter.execute(oversized, WorkloadCancellation { false }) as WorkloadResult.Failure).reason)
        adapter.execute(request(), WorkloadCancellation { false })
        adapter.execute(request().copy(epoch = 13), WorkloadCancellation { false })
        assertEquals(2, calls)
    }

    @Test fun sameIdempotencyKeyWithDifferentTaskPayloadReturnsConflict() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(
            OcafTaskPort { _, _, _, _, _ -> calls++; "result-$calls" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(payload(data = JsonObject(mapOf("revision" to JsonPrimitive(2))).toString())), token)
        val conflict = adapter.execute(request(payload(data = JsonObject(mapOf("revision" to JsonPrimitive(3))).toString())), token) as WorkloadResult.Failure
        assertTrue(first is WorkloadResult.Success)
        assertEquals(WorkloadFailure.CONFLICT, conflict.reason)
        assertFalse(conflict.retryable)
        assertEquals(1, calls)
    }

    @Test fun sameIdempotencyKeyWithDifferentExecutionModeReturnsConflict() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(
            OcafTaskPort { _, _, _, _, _ -> calls++; "mode-result" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token)
        val changedMode = adapter.execute(request().copy(mode = WorkloadExecutionMode.STATELESS), token)
        assertTrue(first is WorkloadResult.Success)
        assertEquals(WorkloadFailure.CONFLICT, (changedMode as WorkloadResult.Failure).reason)
        assertFalse(changedMode.retryable)
        assertEquals(1, calls)
    }

    @Test fun malformedSurrogateOutputIsClippedBeforeSuccessResult() = runBlocking {
        val adapter = OcafWorkloadAdapter(
            OcafTaskPort { _, _, _, _, _ -> "stable\uD800tail" },
            Ledger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Success)
        assertEquals("stable", (result as WorkloadResult.Success).outputUtf8)
    }

    @Test fun concurrentReplayExecutesTaskExactlyOnce() = runBlocking {
        var calls = 0
        val adapter = OcafWorkloadAdapter(
            OcafTaskPort { _, _, _, _, _ -> calls++; delay(25); "single-commit" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val results = (1..12).map { async { adapter.execute(request(), token) } }.awaitAll()
        assertTrue(results.all { it is WorkloadResult.Success })
        assertTrue(results.all { it == results.first() })
        assertEquals(1, calls)
    }
}
