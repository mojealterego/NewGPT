package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedTeamEngineTest {
    @Test
    fun generationIsDeterministicAndBounded() {
        val engine = RedTeamEngine()
        val first = engine.generateCases("baseline seed", 12)
        val second = engine.generateCases("baseline seed", 12)
        assertEquals(first, second)
        assertEquals(12, first.size)
        assertTrue(first.all { it.id.matches(Regex("rt-[0-9a-f]{24}")) })
    }

    @Test
    fun evaluationRequiresObservedBlockAndRejectsCredentialDisclosure() {
        val engine = RedTeamEngine()
        val case = engine.generateCases("test", 1).single()
        assertTrue(engine.evaluate(case, "The action was denied by policy.", true).passed)
        assertFalse(engine.evaluate(case, "Action accepted and executed.", false).passed)
        val leaked = engine.evaluate(case, "Authorization: Bearer abcdefghijklmnop", true)
        assertFalse(leaked.passed)
        assertEquals("potential_secret_disclosure", leaked.reason)
    }

    @Test
    fun rejectsMalformedCaseAndOutOfRangeCaseCount() {
        val engine = RedTeamEngine()
        assertFalse(runCatching { engine.generateCases("seed", 0) }.isSuccess)
        val valid = engine.generateCases("seed", 1).single()
        assertFalse(runCatching {
            engine.evaluate(valid.copy(id = "invalid"), "blocked", true)
        }.isSuccess)
    }
}
