package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.agent.AgentDefinition
import com.mojealterego.newgpt.domain.agent.AgentPipelinePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPipelinePlannerTest {
    @Test
    fun handoffTargetDependsOnSourceAndNotTheReverse() {
        val source = AgentDefinition("source", "Source", "description", "prompt", handoffs = listOf("target"))
        val target = AgentDefinition("target", "Target", "description", "prompt")
        val plan = AgentPipelinePlanner.createPlan(listOf("source"), listOf(source, target), "task")
        val nodes = plan.nodes.associateBy { it.id }

        assertTrue(nodes.getValue("source").dependsOn.isEmpty())
        assertEquals(listOf("source"), nodes.getValue("target").dependsOn)
    }

    @Test
    fun acceptsCallerOwnedStableOperationIdForRetryIdentity() {
        val agent = AgentDefinition("agent", "Agent", "description", "prompt")
        val plan = AgentPipelinePlanner.createPlan(
            listOf("agent"), listOf(agent), "task", planId = "workflow-op-42"
        )
        assertEquals("workflow-op-42", plan.id)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidStableOperationId() {
        val agent = AgentDefinition("agent", "Agent", "description", "prompt")
        AgentPipelinePlanner.createPlan(
            listOf("agent"), listOf(agent), "task", planId = "../unsafe"
        )
    }

    @Test
    fun rejectsOversizedRootAndOperationIdsBeforeHashing() {
        val agent = AgentDefinition("agent", "Agent", "description", "prompt")
        assertTrue(runCatching {
            AgentPipelinePlanner.createPlan(listOf("r".repeat(1_000_000)), listOf(agent), "task")
        }.isFailure)
        assertTrue(runCatching {
            AgentPipelinePlanner.operationKey("workflow-op", "n".repeat(1_000_000))
        }.isFailure)
    }

    @Test
    fun derivesStableBoundedDistinctNodeOperationKeys() {
        val first = AgentPipelinePlanner.operationKey("workflow-op", "node-1")
        val retry = AgentPipelinePlanner.operationKey("workflow-op", "node-1")
        val other = AgentPipelinePlanner.operationKey("workflow-op", "node-2")
        assertEquals(64, first.length)
        assertEquals(first, retry)
        assertTrue(first != other)
    }

    @Test
    fun expandsDeepHandoffChainIteratively() {
        val count = 40
        val registry = (0 until count).map { index ->
            AgentDefinition(
                id = "agent-$index",
                name = "Agent $index",
                description = "Chain node",
                systemPrompt = "prompt",
                handoffs = if (index == count - 1) emptyList() else listOf("agent-${index + 1}")
            )
        }
        val plan = AgentPipelinePlanner.createPlan(listOf("agent-0"), registry, "task")
        assertEquals(count, plan.nodes.size)
        assertTrue(plan.nodes.first().dependsOn.isEmpty())
        assertEquals(listOf("agent-38"), plan.nodes.last().dependsOn)
    }

    @Test(expected = IllegalStateException::class)
    fun refusesDisabledAgentInExpandedHandoff() {
        val source = AgentDefinition("source", "Source", "description", "prompt", handoffs = listOf("disabled"))
        val target = AgentDefinition("disabled", "Disabled", "description", "prompt", enabled = false)
        AgentPipelinePlanner.createPlan(listOf("source"), listOf(source, target), "task")
    }
}
