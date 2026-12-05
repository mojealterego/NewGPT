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

class IdeAnalysisWorkloadAdapterTest {
    private class Ledger : WorkloadIdempotencyLedger {
        private data class Entry(val fingerprint: String, val result: WorkloadResult)
        private val mutex = Mutex()
        private val values = mutableMapOf<String, Entry>()
        override suspend fun executeOnce(
            scopeId: String, epoch: Long, idempotencyKey: String, fingerprint: String,
            operation: suspend () -> WorkloadResult
        ): WorkloadResult = mutex.withLock {
            val key = "$scopeId:$epoch:$idempotencyKey"
            val old = values[key]
            if (old != null) {
                if (old.fingerprint != fingerprint) return@withLock WorkloadResult.Failure(
                    WorkloadFailure.CONFLICT, "Idempotency key conflict.", false, 0
                )
                return@withLock old.result
            }
            val result = operation()
            if (result is WorkloadResult.Success || result is WorkloadResult.Failure && !result.retryable) {
                values[key] = Entry(fingerprint, result)
            }
            result
        }
    }

    private fun payload(path: String = "src/Main.kt", source: String = "fun main() {}",
                       workspace: String = "workspace-1", extra: Boolean = false): String {
        val fields = mutableMapOf(
            "workspaceId" to JsonPrimitive(workspace),
            "relativePath" to JsonPrimitive(path),
            "sourceUtf8" to JsonPrimitive(source)
        )
        if (extra) fields["extra"] = JsonPrimitive("not allowed")
        return JsonObject(fields).toString()
    }

    private fun request(json: String = payload(), budget: Long = 1_000,
                        kind: WorkloadKind = WorkloadKind.IDE_ANALYSIS) = WorkloadRequest(
        workloadId = "ide-job",
        idempotencyKey = "ide-idem",
        kind = kind,
        scopeId = "workspace-1",
        epoch = 7,
        mode = WorkloadExecutionMode.STATEFUL_SCOPED,
        payloadUtf8 = json,
        budgetMs = budget,
        maxAttempts = 2
    )

    @Test fun acceptsRelativeSupportedSourceAndCachesReplay() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, path, _, _, _ -> calls++; "analyzed:$path" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token)
        val second = adapter.execute(request(), token)
        assertEquals("analyzed:src/Main.kt", (first as WorkloadResult.Success).outputUtf8)
        assertEquals(first, second)
        assertEquals(1, calls)
    }

    @Test fun rejectsTraversalAbsoluteAndWindowsPaths() = runBlocking {
        val adapter = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ -> "should-not-run" }, Ledger())
        listOf("../secret.kt", "/etc/passwd.kt", "C:/workspace/Main.kt", "src\\..\\secret.kt", "src//Main.kt")
            .forEach { path ->
                val result = adapter.execute(request(payload(path)), WorkloadCancellation { false })
                assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
            }
    }

    @Test fun rejectsUnsupportedExtensionScopeMismatchAndExtraFields() = runBlocking {
        val adapter = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ -> "should-not-run" }, Ledger())
        val token = WorkloadCancellation { false }
        listOf(
            request(payload("script.sh")),
            request(payload(workspace = "other-workspace")),
            request(payload(extra = true))
        ).forEach { request ->
            assertEquals(WorkloadFailure.INVALID_INPUT,
                (adapter.execute(request, token) as WorkloadResult.Failure).reason)
        }
    }

    @Test fun wrongWorkloadKindDoesNotInvokePort() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ -> calls++; "x" }, Ledger())
        val result = adapter.execute(request(kind = WorkloadKind.OCAF_TASK), WorkloadCancellation { false })
        assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
        assertEquals(0, calls)
    }

    @Test fun timeoutAndCancellationAreNotMisclassifiedAsInputErrors() = runBlocking {
        val slow = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ -> delay(80); "late" }, Ledger())
        val timed = slow.execute(request(budget = 5), WorkloadCancellation { false })
        assertEquals(WorkloadFailure.TIMEOUT, (timed as WorkloadResult.Failure).reason)
        val cancelled = slow.execute(request(), WorkloadCancellation { true })
        assertEquals(WorkloadFailure.CANCELLED, (cancelled as WorkloadResult.Failure).reason)
        assertFalse((cancelled as WorkloadResult.Failure).retryable)
    }

    @Test fun backendErrorIsSanitizedAndRetryable() = runBlocking {
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> throw IllegalStateException("source=private-code") }, Ledger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false }) as WorkloadResult.Failure
        assertEquals(WorkloadFailure.TRANSIENT, result.reason)
        assertTrue(result.retryable)
        assertFalse(result.safeMessage.contains("private-code"))
    }

    @Test fun sourceByteLimitIsCheckedBeforePort() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(IdeAnalysisPort { _, _, _, _, _ -> calls++; "ok" }, Ledger())
        val source = "x".repeat(WorkloadRequest.MAX_INPUT_BYTES + 1)
        val result = adapter.execute(request(payload(source = source)), WorkloadCancellation { false })
        assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
        assertEquals(0, calls)
    }

    @Test fun sameIdempotencyKeyWithDifferentSourceReturnsConflict() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> calls++; "result-$calls" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(payload(source = "val x = 1")), token)
        val conflict = adapter.execute(request(payload(source = "val x = 2")), token) as WorkloadResult.Failure
        assertTrue(first is WorkloadResult.Success)
        assertEquals(WorkloadFailure.CONFLICT, conflict.reason)
        assertFalse(conflict.retryable)
        assertEquals(1, calls)
    }

    @Test fun sameIdempotencyKeyWithDifferentExecutionModeReturnsConflict() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> calls++; "mode-result" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token)
        val changedMode = adapter.execute(request().copy(mode = WorkloadExecutionMode.STATELESS), token)
        assertTrue(first is WorkloadResult.Success)
        assertEquals(WorkloadFailure.CONFLICT, (changedMode as WorkloadResult.Failure).reason)
        assertFalse(changedMode.retryable)
        assertEquals(1, calls)
    }

    @Test fun outputTruncationPreservesUtf8AndContractByteLimit() = runBlocking {
        val oversizedUnicode = "😀".repeat(WorkloadRequest.MAX_OUTPUT_BYTES / 4 + 8)
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> oversizedUnicode }, Ledger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false }) as WorkloadResult.Success
        val bytes = result.outputUtf8.toByteArray(Charsets.UTF_8)
        assertTrue(bytes.size <= WorkloadRequest.MAX_OUTPUT_BYTES)
        assertEquals(0, bytes.size % 4)
        assertEquals(bytes.size / 4, result.outputUtf8.codePointCount(0, result.outputUtf8.length))
    }

    @Test fun malformedSurrogateOutputIsClippedBeforeSuccessResult() = runBlocking {
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> "stable\uD800tail" },
            Ledger()
        )
        val result = adapter.execute(request(), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Success)
        assertEquals("stable", (result as WorkloadResult.Success).outputUtf8)
    }

    @Test fun concurrentReplayExecutesBackendExactlyOnce() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ -> calls++; delay(25); "single-result" }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val results = (1..12).map { async { adapter.execute(request(), token) } }.awaitAll()
        assertTrue(results.all { it is WorkloadResult.Success })
        assertTrue(results.all { it == results.first() })
        assertEquals(1, calls)
    }

    @Test fun transientFailureIsNotCachedAndCanSucceedOnRetry() = runBlocking {
        var calls = 0
        val adapter = IdeAnalysisWorkloadAdapter(
            IdeAnalysisPort { _, _, _, _, _ ->
                calls++
                if (calls == 1) throw IllegalStateException("temporary backend failure")
                "recovered"
            }, Ledger()
        )
        val token = WorkloadCancellation { false }
        val first = adapter.execute(request(), token) as WorkloadResult.Failure
        val second = adapter.execute(request(), token) as WorkloadResult.Success
        assertEquals(WorkloadFailure.TRANSIENT, first.reason)
        assertTrue(first.retryable)
        assertEquals("recovered", second.outputUtf8)
        assertEquals(2, calls)
    }
}
