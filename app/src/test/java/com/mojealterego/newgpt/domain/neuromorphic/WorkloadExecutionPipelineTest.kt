package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkloadExecutionPipelineTest {
    private fun request() = WorkloadRequest(
        workloadId = "pipeline-work",
        idempotencyKey = "pipeline-key",
        kind = WorkloadKind.OCAF_TASK,
        scopeId = "pipeline-scope",
        epoch = 0,
        mode = WorkloadExecutionMode.STATELESS,
        payloadUtf8 = "{\"taskType\":\"agent.run\",\"payloadUtf8\":\"task\"}",
        budgetMs = 1_000,
        maxAttempts = 5
    )

    @Test fun outerDeadlineBoundsRetrySequence() = runBlocking {
        var calls = 0
        val pipeline = WorkloadExecutionPipeline.create(
            adapter = WorkloadExecutor { _, _ ->
                calls++
                WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "safe transient", true, 1)
            },
            totalBudgetMs = { 45L },
            baseDelayMs = 30,
            maximumDelayMs = 30,
            wait = { delay(it) }
        )

        val result = pipeline.execute(request(), WorkloadCancellation { false })
        assertEquals(WorkloadFailure.TIMEOUT, (result as WorkloadResult.Failure).reason)
        assertTrue("Deadline must stop retrying before all 5 attempts.", calls < 5)
    }

    @Test fun pipelineCanFinishWithAdapterSuccessWithoutRetry() = runBlocking {
        var calls = 0
        val pipeline = WorkloadExecutionPipeline.create(
            adapter = WorkloadExecutor { _, _ -> calls++; WorkloadResult.Success("indexed", 2) },
            totalBudgetMs = { 500L },
            wait = { fail("success must not back off") }
        )

        assertEquals(WorkloadResult.Success("indexed", 2),
            pipeline.execute(request(), WorkloadCancellation { false }))
        assertEquals(1, calls)
    }
}
