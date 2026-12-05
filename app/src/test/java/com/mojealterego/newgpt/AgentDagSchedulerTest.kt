package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.agent.AgentDagScheduler
import com.mojealterego.newgpt.domain.agent.AgentExecutionNode
import com.mojealterego.newgpt.domain.agent.AgentExecutionPlan
import com.mojealterego.newgpt.domain.agent.AgentNodeResult
import com.mojealterego.newgpt.domain.agent.AgentNodeStatus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDagSchedulerTest {
    @Test
    fun executesDependenciesBeforeDependents(): Unit = runBlocking {
        val scheduler = AgentDagScheduler()
        val a = AgentExecutionNode(id = "a", agentId = "researcher", input = "start")
        val b = AgentExecutionNode(id = "b", agentId = "writer", dependsOn = listOf("a"), input = "finish")
        val report = scheduler.execute(AgentExecutionPlan(nodes = listOf(a, b))) { node, previous ->
            AgentNodeResult(
                nodeId = node.id,
                agentId = node.agentId,
                status = AgentNodeStatus.SUCCEEDED,
                output = node.input + previous.values.joinToString { it.output }
            )
        }
        assertTrue(report.success)
        assertEquals(listOf("a", "b"), report.results.map { it.nodeId })
    }

    @Test
    fun rejectsOversizedOrControlNodeIdsBeforeScheduling() = runBlocking {
        val scheduler = AgentDagScheduler()
        listOf(
            AgentExecutionNode(id = "x".repeat(10_000), agentId = "agent", input = ""),
            AgentExecutionNode(id = "bad\u0000id", agentId = "agent", input = ""),
            AgentExecutionNode(id = "bad\uD800", agentId = "agent", input = ""),
            AgentExecutionNode(id = "valid", agentId = "a".repeat(10_000), input = ""),
            AgentExecutionNode(id = "dependency", agentId = "agent", dependsOn = listOf("d".repeat(10_000)), input = "")
        ).forEach { invalidNode ->
            val rejected = runCatching {
                scheduler.execute(AgentExecutionPlan(nodes = listOf(invalidNode))) { node, _ ->
                    AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
                }
            }
            assertTrue(rejected.isFailure)
        }
    }

    @Test
    fun rejectsCycles(): Unit = runBlocking {
        val scheduler = AgentDagScheduler()
        val a = AgentExecutionNode(id = "a", agentId = "a", dependsOn = listOf("b"), input = "")
        val b = AgentExecutionNode(id = "b", agentId = "b", dependsOn = listOf("a"), input = "")
        var rejected = false
        try {
            scheduler.execute(AgentExecutionPlan(nodes = listOf(a, b))) { node, _ ->
                AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
            }
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun prioritizesDownstreamCriticalPathWithoutInspectingPrompt(): Unit = runBlocking {
        val scheduler = AgentDagScheduler()
        val isolated = AgentExecutionNode(id = "isolated", agentId = "writer", input = "unrelated")
        val root = AgentExecutionNode(id = "root", agentId = "researcher", input = "private prompt")
        val middle = AgentExecutionNode(id = "middle", agentId = "architect", dependsOn = listOf("root"), input = "hidden")
        val leaf = AgentExecutionNode(id = "leaf", agentId = "coder", dependsOn = listOf("middle"), input = "hidden")
        val order = mutableListOf<String>()
        val report = scheduler.execute(AgentExecutionPlan(nodes = listOf(isolated, root, middle, leaf)), maxParallel = 1) { node, _ ->
            order += node.id
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
        }
        assertTrue(report.success)
        assertEquals(listOf("root", "middle", "leaf", "isolated"), order)
    }

    @Test
    fun preservesStableOrderForEqualPriority(): Unit = runBlocking {
        val scheduler = AgentDagScheduler()
        val a = AgentExecutionNode(id = "a", agentId = "writer", input = "a")
        val b = AgentExecutionNode(id = "b", agentId = "coder", input = "b")
        val order = mutableListOf<String>()
        scheduler.execute(AgentExecutionPlan(nodes = listOf(b, a)), maxParallel = 1) { node, _ ->
            order += node.id
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
        }
        assertEquals(listOf("b", "a"), order)
    }


    @Test
    fun failedNodeBlocksEntireDescendantChainWithoutStalling(): Unit = runBlocking {
        val plan = AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "failure", agentId = "a", input = ""),
            AgentExecutionNode(id = "child", agentId = "b", dependsOn = listOf("failure"), input = ""),
            AgentExecutionNode(id = "grandchild", agentId = "c", dependsOn = listOf("child"), input = ""),
            AgentExecutionNode(id = "independent", agentId = "d", input = "")
        ))
        val report = AgentDagScheduler().execute(plan, maxParallel = 2) { node, _ ->
            AgentNodeResult(node.id, node.agentId,
                if (node.id == "failure") AgentNodeStatus.FAILED else AgentNodeStatus.SUCCEEDED)
        }
        assertFalse(report.success)
        assertEquals(AgentNodeStatus.BLOCKED, report.results[1].status)
        assertEquals(AgentNodeStatus.BLOCKED, report.results[2].status)
        assertEquals(AgentNodeStatus.SUCCEEDED, report.results[3].status)
        assertEquals(4, report.results.size)
    }

    @Test
    fun wrongExecutorResultIdentityCannotSpoofAnotherNode(): Unit = runBlocking {
        val report = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "actual", agentId = "approved", input = "")
        ))) { _, _ ->
            AgentNodeResult("forged", "approved", AgentNodeStatus.SUCCEEDED, output = "untrusted")
        }
        assertFalse(report.success)
        assertEquals("actual", report.results.single().nodeId)
        assertEquals(AgentNodeStatus.FAILED, report.results.single().status)
        assertEquals("", report.results.single().output)
    }

    @Test
    fun releasingOneSlotStartsNewlyReadyNodeBeforeUnrelatedWorkEnds(): Unit = runBlocking {
        coroutineScope {
            val releaseBackground = CompletableDeferred<Unit>()
            val dependentStarted = CompletableDeferred<Unit>()
            val plan = AgentExecutionPlan(nodes = listOf(
                AgentExecutionNode(id = "slow", agentId = "a", input = ""),
                AgentExecutionNode(id = "root", agentId = "b", input = ""),
                AgentExecutionNode(id = "dependent", agentId = "c", input = "", dependsOn = listOf("root"))
            ))
            val job = async {
                AgentDagScheduler().execute(plan, maxParallel = 2) { node, _ ->
                    if (node.id == "slow") releaseBackground.await()
                    if (node.id == "dependent") dependentStarted.complete(Unit)
                    AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
                }
            }
            try {
                withTimeout(1500) { dependentStarted.await() }
                assertFalse(releaseBackground.isCompleted)
            } finally {
                releaseBackground.complete(Unit)
            }
            assertTrue(job.await().success)
        }
    }

    @Test
    fun nodeDeadlineConvertsTimeoutIntoBoundedFailureResult() = runBlocking {
        val report = AgentDagScheduler().execute(
            AgentExecutionPlan(nodes = listOf(
                AgentExecutionNode(id = "slow-node", agentId = "a", input = "", maxRetries = 0)
            )),
            maxNodeDurationMillis = 1_000L,
            maxPipelineDurationMillis = 5_000L
        ) { node, _ ->
            delay(2_000L)
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
        }
        assertFalse(report.success)
        assertEquals(AgentNodeStatus.FAILED, report.results.single().status)
        assertTrue(report.results.single().error.orEmpty().contains("deadline"))
    }

    @Test
    fun pipelineDeadlineCancelsRunningAndPendingNodesButReturnsReport() = runBlocking {
        val plan = AgentExecutionPlan(nodes = (0 until 5).map { index ->
            AgentExecutionNode(id = "node-$index", agentId = "a", input = "")
        })
        val report = AgentDagScheduler().execute(
            plan,
            maxParallel = 2,
            maxNodeDurationMillis = 5_000L,
            maxPipelineDurationMillis = 1_000L
        ) { node, _ ->
            delay(5_000L)
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED)
        }
        assertFalse(report.success)
        assertEquals(5, report.results.size)
        assertTrue(report.results.all { it.status == AgentNodeStatus.CANCELLED })
        assertTrue(report.results.all { it.error.orEmpty().contains("deadline") })
    }

    @Test
    fun failedReceiptIsRetriedButNonterminalReceiptFailsClosed(): Unit = runBlocking {
        var attempts = 0
        val recovered = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "retry", agentId = "a", input = "", maxRetries = 2)
        ))) { node, _ ->
            attempts++
            AgentNodeResult(node.id, node.agentId,
                if (attempts == 3) AgentNodeStatus.SUCCEEDED else AgentNodeStatus.FAILED)
        }
        assertTrue(recovered.success)
        assertEquals(3, recovered.results.single().attempts)

        var permanentAttempts = 0
        val permanent = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "permanent", agentId = "a", input = "", maxRetries = 4)
        ))) { node, _ ->
            permanentAttempts++
            AgentNodeResult(
                node.id, node.agentId, AgentNodeStatus.FAILED,
                error = "secret must not be copied", retryable = false
            )
        }
        assertFalse(permanent.success)
        assertEquals(1, permanentAttempts)
        assertFalse(permanent.results.single().error.orEmpty().contains("secret"))

        val notTerminal = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "still-running", agentId = "a", input = "")
        ))) { node, _ -> AgentNodeResult(node.id, node.agentId, AgentNodeStatus.RUNNING) }
        assertFalse(notTerminal.success)
        assertEquals(AgentNodeStatus.FAILED, notTerminal.results.single().status)
    }


    @Test
    fun executorReceivesOnlyDeclaredDependencyResults() = runBlocking {
        val plan = AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "unrelated", agentId = "a", input = ""),
            AgentExecutionNode(id = "source", agentId = "b", input = ""),
            AgentExecutionNode(id = "consumer", agentId = "c", input = "", dependsOn = listOf("source"))
        ))
        val report = AgentDagScheduler().execute(plan, maxParallel = 1) { node, previous ->
            if (node.id == "consumer") {
                assertEquals(setOf("source"), previous.keys)
            }
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED,
                output = if (node.id == "unrelated") "private unrelated result" else "dependency result")
        }
        assertTrue(report.success)
    }

    @Test
    fun rejectsOversizedExecutorOutputAndDoesNotRetainIt() = runBlocking {
        val report = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "large", agentId = "a", input = "")
        ))) { node, _ ->
            AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED,
                output = "x".repeat(256 * 1024 + 1))
        }
        assertFalse(report.success)
        assertEquals(AgentNodeStatus.FAILED, report.results.single().status)
        assertEquals("", report.results.single().output)
    }

    @Test
    fun cancelledReceiptDoesNotRetainExecutorOutputOrError() = runBlocking {
        val report = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "cancelled", agentId = "a", input = "")
        ))) { node, _ ->
            AgentNodeResult(
                node.id, node.agentId, AgentNodeStatus.CANCELLED,
                output = "cancelled-secret-output",
                error = "token=cancelled-secret",
                retryable = false
            )
        }
        val result = report.results.single()
        assertEquals(AgentNodeStatus.CANCELLED, result.status)
        assertEquals("", result.output)
        assertEquals("Executor cancelled node.", result.error)
    }

    @Test
    fun failureDetailsFromExecutorAreNotCopiedIntoReport() = runBlocking {
        val report = AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "failed", agentId = "a", input = "", maxRetries = 0)
        ))) { node, _ ->
            AgentNodeResult(
                node.id, node.agentId, AgentNodeStatus.FAILED,
                error = "access_token=do-not-leak"
            )
        }
        assertFalse(report.success)
        assertFalse(report.results.single().error.orEmpty().contains("do-not-leak"))
    }

    @Test
    fun rejectsNodeInputByUtf8BytesNotUtf16Length() = runBlocking {
        val invalidInput = "é".repeat(64 * 1024 + 1)
        var rejected = false
        try {
            AgentDagScheduler().execute(AgentExecutionPlan(nodes = listOf(
                AgentExecutionNode(id = "utf8", agentId = "a", input = invalidInput)
            ))) { node, _ -> AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED) }
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

}
