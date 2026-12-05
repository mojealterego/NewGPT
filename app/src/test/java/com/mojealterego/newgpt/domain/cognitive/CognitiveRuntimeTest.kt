package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CognitiveRuntimeTest {
    private val runtime = CognitiveRuntime()

    @Test
    fun decisionCycleClipsGoalWithoutSplittingSupplementaryCharacters() {
        val rocket = String(Character.toChars(0x1F680))
        val cycle = runtime.decisionCycle("a".repeat(499) + rocket + "tail")
        assertTrue(cycle.root.label.endsWith(rocket))
        assertEquals(500, cycle.root.label.codePointCount(0, cycle.root.label.length))
    }

    @Test
    fun addRejectsNonFiniteScoresAndInvalidParents() {
        val cycle = runtime.decisionCycle("goal")
        assertRejected { runtime.add(cycle, "node", DecisionKind.ACTION, confidence = Float.NaN) }
        assertRejected { runtime.add(cycle, "node", DecisionKind.ACTION, cost = Float.POSITIVE_INFINITY) }
        assertRejected { runtime.add(cycle, "node", DecisionKind.ACTION, parents = listOf("missing")) }
    }

    @Test
    fun nodeLimitAndParentCountAreEnforced() {
        var cycle = runtime.decisionCycle("goal")
        repeat(CognitiveRuntime.MAX_DECISION_NODES - 1) {
            cycle = runtime.add(cycle, "node", DecisionKind.OBSERVATION)
        }
        assertEquals(CognitiveRuntime.MAX_DECISION_NODES, cycle.nodes.size)
        assertRejected { runtime.add(cycle, "overflow", DecisionKind.ACTION) }
        assertRejected {
            runtime.add(
                runtime.decisionCycle("goal"),
                "too-many-parents",
                DecisionKind.ACTION,
                parents = List(CognitiveRuntime.MAX_PARENTS + 1) { "root" }
            )
        }
    }

    @Test
    fun chooseSkipsNonFiniteCandidatesAndReturnsBestValidNode() {
        val valid = DecisionNode("valid", "valid", DecisionKind.ACTION, confidence = 0.9f)
        val invalid = DecisionNode("invalid", "invalid", DecisionKind.ACTION, confidence = Float.NaN)
        assertEquals(valid, runtime.choose(listOf(invalid, valid)))
        assertNull(runtime.choose(listOf(invalid)))
        assertNotNull(runtime.choose(emptyList()))
    }

    private fun assertRejected(action: () -> Unit) {
        try {
            action()
            throw AssertionError("Invalid cognitive graph input should be rejected.")
        } catch (_: IllegalArgumentException) {
            assertFalse(false)
        }
    }
}
