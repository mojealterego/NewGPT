package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.agent.AgentDagScheduler
import com.mojealterego.newgpt.domain.agent.AgentExecutionNode
import com.mojealterego.newgpt.domain.agent.AgentExecutionPlan
import com.mojealterego.newgpt.domain.agent.AgentNodeResult
import com.mojealterego.newgpt.domain.agent.AgentNodeStatus
import kotlinx.coroutines.runBlocking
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

}
