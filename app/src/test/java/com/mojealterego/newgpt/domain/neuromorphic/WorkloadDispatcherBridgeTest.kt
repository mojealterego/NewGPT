package com.mojealterego.newgpt.domain.neuromorphic

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WorkloadDispatcherBridgeTest {
    private fun request() = WorkloadRequest(
        workloadId = "bridge-test",
        idempotencyKey = "bridge-key",
        kind = WorkloadKind.IDE_ANALYSIS,
        scopeId = "workspace-test",
        epoch = 0L,
        mode = WorkloadExecutionMode.STATELESS,
        payloadUtf8 = "{\"workspaceId\":\"workspace-test\",\"relativePath\":\"src/Test.kt\",\"sourceUtf8\":\"class Test\"}",
        budgetMs = 1000L,
        maxAttempts = 1
    )

    @Test
    fun successfulPipelineResultIsReturned() = runBlocking {
        VirtualDeadlineDispatcher(2).use { dispatcher ->
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, _ -> WorkloadResult.Success("analysis", 4L) },
                { VirtualDeadlineDispatcher.Lane.P_CRITICAL }
            )
            assertEquals(WorkloadResult.Success("analysis", 4L), bridge.execute(request()))
        }
    }

    @Test
    fun dispatcherLateOutcomeMapsToTimeoutWithoutOutput() = runBlocking {
        VirtualDeadlineDispatcher(1).use { dispatcher ->
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, _ ->
                    Thread.sleep(12)
                    WorkloadResult.Success("must-not-escape", 12L)
                },
                { VirtualDeadlineDispatcher.Lane.P_CRITICAL },
                dispatchBudgetMs = { 0.05 }
            )
            val result = bridge.execute(request())
            assertTrue(result is WorkloadResult.Failure)
            assertEquals(WorkloadFailure.TIMEOUT, (result as WorkloadResult.Failure).reason)
        }
    }

    @Test
    fun callerCancellationSignalsPipelineAndCancelsAwaitingResult() = runBlocking {
        val dispatcher = VirtualDeadlineDispatcher(1)
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        try {
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, cancellation ->
                    started.countDown()
                    try {
                        while (!cancellation.isCancellationRequested()) delay(3)
                        cancellation.throwIfCancelled()
                        WorkloadResult.Success("unexpected", 0L)
                    } finally {
                        stopped.countDown()
                    }
                },
                { VirtualDeadlineDispatcher.Lane.E_BACKGROUND }
            )
            val job = launch { bridge.execute(request()) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            job.join()
            withTimeout(5000) { while (stopped.count != 0L) delay(5) }
            assertEquals(0, dispatcher.pendingJobs())
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun closedDispatcherReturnsSafeOfflineFailure() = runBlocking {
        val dispatcher = VirtualDeadlineDispatcher(1)
        dispatcher.close()
        val bridge = WorkloadDispatcherBridge(
            dispatcher,
            WorkloadExecutor { _, _ -> WorkloadResult.Success("unused", 0L) },
            { VirtualDeadlineDispatcher.Lane.P_CRITICAL }
        )
        val result = bridge.execute(request())
        assertEquals(WorkloadFailure.OFFLINE, (result as WorkloadResult.Failure).reason)
    }

    @Test
    fun closedDispatcherPersistsOfflineRequestWhenOutboxIsConfigured() = runBlocking {
        val dispatcher = VirtualDeadlineDispatcher(1)
        dispatcher.close()
        var stored: WorkloadRequest? = null
        val outbox = object : WorkloadOutbox {
            override suspend fun enqueue(request: WorkloadRequest, nowEpochMs: Long): WorkloadEnqueueResult {
                stored = request
                return WorkloadEnqueueResult.ENQUEUED
            }
            override suspend fun claimNext(nowEpochMs: Long, leaseDurationMs: Long): WorkloadOutboxLease? = null
            override suspend fun complete(lease: WorkloadOutboxLease): Boolean = false
            override suspend fun fail(lease: WorkloadOutboxLease, failure: WorkloadFailure, retryable: Boolean, retryAtEpochMs: Long): Boolean = false
            override suspend fun release(lease: WorkloadOutboxLease, nowEpochMs: Long): Boolean = false
            override suspend fun queuedCount(): Int = if (stored == null) 0 else 1
            override suspend fun deadCount(): Int = 0
        }
        val bridge = WorkloadDispatcherBridge(
            dispatcher,
            WorkloadExecutor { _, _ -> WorkloadResult.Success("unused", 0L) },
            { VirtualDeadlineDispatcher.Lane.P_CRITICAL },
            outbox = outbox
        )
        val result = bridge.execute(request().copy(allowOfflinePersistence = true)) as WorkloadResult.Failure
        assertEquals(WorkloadFailure.OFFLINE, result.reason)
        assertTrue(result.safeMessage.contains("stored for offline replay"))
        assertEquals(request(), stored)
    }

    @Test
    fun retryableFailureDoesNotPersistOpaquePayloadWithoutConsent() = runBlocking {
        val dispatcher = VirtualDeadlineDispatcher(1)
        dispatcher.close()
        var enqueueCalls = 0
        val outbox = object : WorkloadOutbox {
            override suspend fun enqueue(request: WorkloadRequest, nowEpochMs: Long): WorkloadEnqueueResult {
                enqueueCalls++
                return WorkloadEnqueueResult.ENQUEUED
            }
            override suspend fun claimNext(nowEpochMs: Long, leaseDurationMs: Long): WorkloadOutboxLease? = null
            override suspend fun complete(lease: WorkloadOutboxLease): Boolean = false
            override suspend fun fail(lease: WorkloadOutboxLease, failure: WorkloadFailure, retryable: Boolean, retryAtEpochMs: Long): Boolean = false
            override suspend fun release(lease: WorkloadOutboxLease, nowEpochMs: Long): Boolean = false
            override suspend fun queuedCount(): Int = 0
            override suspend fun deadCount(): Int = 0
        }
        val bridge = WorkloadDispatcherBridge(
            dispatcher,
            WorkloadExecutor { _, _ -> WorkloadResult.Success("unused", 0L) },
            { VirtualDeadlineDispatcher.Lane.E_BACKGROUND },
            outbox = outbox
        )
        val result = bridge.execute(request()) as WorkloadResult.Failure
        assertEquals(WorkloadFailure.OFFLINE, result.reason)
        assertTrue(result.safeMessage.contains("without explicit offline-persistence consent"))
        assertEquals(0, enqueueCalls)
    }

    @Test
    fun invalidRequestIsRejectedBeforeSchedulerPolicyRuns() = runBlocking {
        VirtualDeadlineDispatcher(1).use { dispatcher ->
            var policyInvoked = false
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, _ -> WorkloadResult.Success("must-not-run", 0L) },
                {
                    policyInvoked = true
                    VirtualDeadlineDispatcher.Lane.P_CRITICAL
                }
            )
            val invalid = request().copy(workloadId = "../invalid")
            val result = bridge.execute(invalid)
            assertEquals(WorkloadFailure.INVALID_INPUT, (result as WorkloadResult.Failure).reason)
            assertTrue("scheduler policy must not inspect invalid request", !policyInvoked)
            assertEquals(0, dispatcher.pendingJobs())
        }
    }


    @Test
    fun requestAtMaximumContractBudgetIsAdmittedByDispatcher() = runBlocking {
        VirtualDeadlineDispatcher(1).use { dispatcher ->
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, _ -> WorkloadResult.Success("budget-boundary", 1L) },
                { VirtualDeadlineDispatcher.Lane.P_CRITICAL }
            )
            val maximumBudgetRequest = request().copy(budgetMs = WorkloadRequest.MAX_BUDGET_MS)
            assertEquals(WorkloadResult.Success("budget-boundary", 1L), bridge.execute(maximumBudgetRequest))
        }
    }

    @Test
    fun dispatcherAcceptsMaximumWholeOperationBudget() = runBlocking {
        VirtualDeadlineDispatcher(1).use { dispatcher ->
            val receipt = dispatcher.submit(
                VirtualDeadlineDispatcher.Lane.E_BACKGROUND,
                0L,
                600_000.0
            ) { "bounded" }.get(5, TimeUnit.SECONDS)
            assertEquals(VirtualDeadlineDispatcher.Outcome.COMPLETE, receipt.outcome)
            assertEquals("bounded", receipt.value)
        }
    }

    @Test
    fun runtimeFailureInDispatchPolicyIsMappedToSafeTransientResult() = runBlocking {
        VirtualDeadlineDispatcher(1).use { dispatcher ->
            val bridge = WorkloadDispatcherBridge(
                dispatcher,
                WorkloadExecutor { _, _ -> WorkloadResult.Success("must-not-run", 0L) },
                { throw IllegalStateException("private policy detail") }
            )
            val result = bridge.execute(request())
            assertTrue(result is WorkloadResult.Failure)
            assertEquals(WorkloadFailure.TRANSIENT, (result as WorkloadResult.Failure).reason)
            assertTrue(result.retryable)
            assertEquals(0, dispatcher.pendingJobs())
        }
    }

}
