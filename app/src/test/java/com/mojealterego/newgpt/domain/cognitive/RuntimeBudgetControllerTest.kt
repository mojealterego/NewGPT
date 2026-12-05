package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeBudgetControllerTest {
    private val controller = RuntimeBudgetController()

    @Test
    fun budgetsRemainWithinDocumentedCaps() {
        val low = controller.budget(0f, false)
        val high = controller.budget(1f, false)
        assertEquals(4_096, low.maxTokens)
        assertEquals(16_384, high.maxTokens)
        assertTrue(high.maxToolCalls <= 10)
        assertTrue(high.maxRetries <= 3)
        assertTrue(high.maxParallelBranches <= 4)
        assertEquals(90_000L, high.deadlineMs)
    }

    @Test
    fun nonFiniteComplexityIsRejected() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { value ->
            try {
                controller.budget(value, false)
                throw AssertionError("Expected finite complexity validation")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun latencySensitiveBudgetIsDeterministicallyReduced() {
        val budget = controller.budget(1f, true)
        assertEquals(2_048, budget.maxTokens)
        assertEquals(15_000L, budget.deadlineMs)
    }
}
