package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkloadExecutorRouterTest {
    private fun request(kind: WorkloadKind = WorkloadKind.HYPERRAG_INDEX) = WorkloadRequest(
        workloadId = "router-test",
        idempotencyKey = "router-key",
        kind = kind,
        scopeId = "scope",
        epoch = 0,
        mode = WorkloadExecutionMode.STATELESS,
        payloadUtf8 = "safe",
        budgetMs = 1_000
    )

    @Test
    fun routesOnlyToExactKindExecutor() = runBlocking {
        var hyperCalls = 0
        var ideCalls = 0
        val hyper = WorkloadExecutor { _, _ ->
            hyperCalls++
            WorkloadResult.Success("indexed", 1)
        }
        val ide = WorkloadExecutor { _, _ ->
            ideCalls++
            WorkloadResult.Success("analyzed", 1)
        }
        val router = WorkloadExecutorRouter(
            mapOf(WorkloadKind.HYPERRAG_INDEX to hyper, WorkloadKind.IDE_ANALYSIS to ide)
        )
        assertTrue(router.execute(request(), WorkloadCancellation { false }) is WorkloadResult.Success)
        assertTrue(router.execute(request(WorkloadKind.IDE_ANALYSIS), WorkloadCancellation { false }) is WorkloadResult.Success)
        assertEquals(1, hyperCalls)
        assertEquals(1, ideCalls)
    }

    @Test
    fun absentCapabilityFailsClosedWithoutRetry() = runBlocking {
        val router = WorkloadExecutorRouter(emptyMap())
        val result = router.execute(request(WorkloadKind.OCAF_TASK), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Failure)
        result as WorkloadResult.Failure
        assertEquals(WorkloadFailure.PERMISSION_DENIED, result.reason)
        assertTrue(!result.retryable)
    }

    @Test
    fun malformedRequestIsRejectedBeforeAdapterCall() = runBlocking {
        var calls = 0
        val router = WorkloadExecutorRouter(
            mapOf(WorkloadKind.HYPERRAG_INDEX to WorkloadExecutor { _, _ ->
                calls++
                WorkloadResult.Success("unexpected", 0)
            })
        )
        val result = router.execute(request().copy(idempotencyKey = "../bad"), WorkloadCancellation { false })
        assertTrue(result is WorkloadResult.Failure)
        assertEquals(0, calls)
    }
}
