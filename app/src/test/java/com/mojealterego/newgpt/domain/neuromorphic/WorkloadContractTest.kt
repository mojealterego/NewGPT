package com.mojealterego.newgpt.domain.neuromorphic

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class WorkloadContractTest {
    private fun validRequest() = WorkloadRequest(
        workloadId = "job-01",
        idempotencyKey = "idem-01",
        kind = WorkloadKind.HYPERRAG_INDEX,
        scopeId = "scope-a",
        epoch = 0,
        mode = WorkloadExecutionMode.STATELESS,
        payloadUtf8 = "{\"documentId\":\"doc-1\"}",
        budgetMs = 5_000,
        maxAttempts = 3
    )

    @Test fun requestStringificationDoesNotExposePayload() {
        val secretPayload = "private-source-token-123"
        val rendered = validRequest().copy(payloadUtf8 = secretPayload).toString()
        assertFalse(rendered.contains(secretPayload))
        assertTrue(rendered.contains("payloadChars="))
    }

    @Test fun acceptsBoundedWellFormedRequest() {
        validRequest().validate()
    }

    @Test fun rejectsBlankOrMalformedIdentityAndIdempotencyKey() {
        listOf(
            validRequest().copy(workloadId = ""),
            validRequest().copy(workloadId = "contains spaces"),
            validRequest().copy(idempotencyKey = "../secret")
        ).forEach { request ->
            assertThrows(IllegalArgumentException::class.java) { request.validate() }
        }
    }

    @Test fun rejectsOverlongIdentifiersBeforePatternValidation() {
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(workloadId = "a".repeat(WorkloadRequest.MAX_IDENTIFIER_CHARS + 1)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(idempotencyKey = "a".repeat(WorkloadRequest.MAX_IDENTIFIER_CHARS + 1)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(scopeId = "a".repeat(WorkloadRequest.MAX_IDENTIFIER_CHARS + 1)).validate()
        }
    }

    @Test fun rejectsNegativeEpochAndInvalidBudgetOrAttempts() {
        listOf(
            validRequest().copy(epoch = -1),
            validRequest().copy(budgetMs = 0),
            validRequest().copy(budgetMs = WorkloadRequest.MAX_BUDGET_MS + 1),
            validRequest().copy(maxAttempts = 0),
            validRequest().copy(maxAttempts = WorkloadRequest.MAX_ATTEMPTS + 1)
        ).forEach { request ->
            assertThrows(IllegalArgumentException::class.java) { request.validate() }
        }
    }

    @Test fun enforcesUtf8InputLimitRatherThanCharacterCount() {
        val exact = "a".repeat(WorkloadRequest.MAX_INPUT_BYTES)
        validRequest().copy(payloadUtf8 = exact).validate()
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(payloadUtf8 = exact + "a").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(payloadUtf8 = "é".repeat(WorkloadRequest.MAX_INPUT_BYTES / 2 + 1)).validate()
        }
    }

    @Test fun rejectsEmptyPayload() {
        assertThrows(IllegalArgumentException::class.java) {
            validRequest().copy(payloadUtf8 = "").validate()
        }
    }

    @Test fun successResultEnforcesOutputBoundAndNonNegativeElapsed() {
        WorkloadResult.Success("done", 0)
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadResult.Success("x".repeat(WorkloadRequest.MAX_OUTPUT_BYTES + 1), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadResult.Success("done", -1)
        }
    }

    @Test fun cancellationAndPermanentFailuresCannotBeRetryable() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadResult.Failure(WorkloadFailure.CANCELLED, "cancelled", true, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadResult.Failure(WorkloadFailure.INVALID_INPUT, "invalid", true, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkloadResult.Failure(WorkloadFailure.PERMISSION_DENIED, "denied", true, 0)
        }
    }

    @Test fun cancellationPortThrowsCooperativeCancellation() {
        val token = WorkloadCancellation { true }
        assertTrue(token.isCancellationRequested())
        assertThrows(CancellationException::class.java) { token.throwIfCancelled() }
    }

    @Test fun transientOfflineTimeoutAndConflictCanBeExplicitlyRetryable() {
        listOf(WorkloadFailure.OFFLINE, WorkloadFailure.TIMEOUT, WorkloadFailure.TRANSIENT, WorkloadFailure.CONFLICT)
            .forEach { reason ->
                val result = WorkloadResult.Failure(reason, "simulated", true, 2)
                assertTrue((result as WorkloadResult.Failure).retryable)
            }
    }
}
