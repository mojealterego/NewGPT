package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.agent.AgentDefinition
import com.mojealterego.newgpt.domain.agent.AgentGraphValidator
import com.mojealterego.newgpt.domain.agent.defaultAgents
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentGraphValidatorTest {
    @Test fun acceptsDefaultAgentGraph() {
        val result = AgentGraphValidator.validateGraph(defaultAgents())
        assertTrue(result.errors.joinToString(), result.valid)
    }

    @Test fun rejectsSelfHandoff() {
        val agent = AgentDefinition("a", "A", "A", "prompt", handoffs = listOf("a"))
        assertFalse(AgentGraphValidator.validate(agent, listOf(agent)).valid)
    }

    @Test fun rejectsUnknownHandoff() {
        val agent = AgentDefinition("a", "A", "A", "prompt", handoffs = listOf("missing"))
        assertFalse(AgentGraphValidator.validate(agent, listOf(agent)).valid)
    }

    @Test fun rejectsCycle() {
        val a = AgentDefinition("a", "A", "A", "prompt", handoffs = listOf("b"))
        val b = AgentDefinition("b", "B", "B", "prompt", handoffs = listOf("a"))
        assertFalse(AgentGraphValidator.validateGraph(listOf(a, b)).valid)
    }

    @Test fun rejectsDuplicateHandoffs() {
        val a = AgentDefinition("a", "A", "A", "prompt", handoffs = listOf("b", "b"))
        val b = AgentDefinition("b", "B", "B", "prompt")
        assertFalse(AgentGraphValidator.validateGraph(listOf(a, b)).valid)
    }

    @Test fun validatesDeepGraphWithoutRecursiveStackOverflow() {
        val size = 3000
        val agents = (0 until size).map { index ->
            AgentDefinition(
                id = "node-$index",
                name = "Node $index",
                description = "Graph validation stress test",
                systemPrompt = "prompt",
                handoffs = if (index == size - 1) listOf("node-0") else listOf("node-${index + 1}")
            )
        }
        val result = AgentGraphValidator.validateGraph(agents)
        assertFalse(result.valid)
        assertTrue(result.errors.any { it.contains("cykl", ignoreCase = true) })
    }

    @Test fun rejectsOversizedPersistedSystemPrompt() {
        val malformed = AgentDefinition("agent", "Agent", "Description", "x".repeat(32_001))
        assertFalse(AgentGraphValidator.validateGraph(listOf(malformed)).valid)
    }

    @Test fun rejectsUnsafeAgentIdentifierAndOversizedDeclarations() {
        val invalidId = AgentDefinition("bad id", "Agent", "Description", "prompt")
        assertFalse(AgentGraphValidator.validateGraph(listOf(invalidId)).valid)

        val invalidTool = AgentDefinition(
            "agent-safe",
            "Agent",
            "Description",
            "prompt",
            tools = listOf("t".repeat(129))
        )
        assertFalse(AgentGraphValidator.validateGraph(listOf(invalidTool)).valid)
    }

    @Test fun rejectsSystemPromptBeyondCharacterBudget() {
        val malformed = AgentDefinition("agent-safe", "Agent", "Description", "🚀".repeat(32_001))
        assertFalse(AgentGraphValidator.validateGraph(listOf(malformed)).valid)
    }

    @Test fun rejectsHugeWhitespaceFieldsBeforeBlankScanning() {
        val malformedName = AgentDefinition("agent", " ".repeat(1_000_000), "description", "prompt")
        val malformedPrompt = AgentDefinition("agent", "Agent", "description", " ".repeat(1_000_000))
        assertFalse(AgentGraphValidator.validateGraph(listOf(malformedName)).valid)
        assertFalse(AgentGraphValidator.validateGraph(listOf(malformedPrompt)).valid)
    }

    @Test fun rejectsOversizedRegistryIdentityBeforeMapConstruction() {
        val malformed = AgentDefinition("x".repeat(1_000_000), "Agent", "Description", "prompt")
        assertFalse(AgentGraphValidator.validateGraph(listOf(malformed)).valid)
    }

    @Test fun rejectsRegistryAboveExplicitBound() {
        val agents = (0..4096).map { index ->
            AgentDefinition("agent-$index", "Agent $index", "description", "prompt")
        }
        assertFalse(AgentGraphValidator.validateGraph(agents).valid)
    }

}
