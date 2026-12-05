package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DigitalGenotypeEngineTest {
    private val engine = DigitalGenotypeEngine()

    @Test
    fun fingerprintIsDeterministicAndMapOrderIndependent() {
        val first = AgentGenotype("coder", 1, linkedMapOf("temperature" to "0.2", "mode" to "safe"))
        val second = AgentGenotype("coder", 1, linkedMapOf("mode" to "safe", "temperature" to "0.2"))
        assertEquals(engine.fingerprint(first), engine.fingerprint(second))
    }

    @Test
    fun lengthDelimitedCanonicalizationPreventsDelimiterCollisions() {
        val first = AgentGenotype("agent", 1, mapOf("a=b" to "c"))
        val second = AgentGenotype("agent", 1, mapOf("a" to "b=c"))
        assertNotEquals(engine.fingerprint(first), engine.fingerprint(second))
    }

    @Test
    fun mutationIncrementsVersionAndRecordsParentHash() {
        val parent = AgentGenotype("agent", 4, mapOf("mode" to "safe"))
        val child = engine.mutate(parent, mapOf("mode" to "strict"))
        assertEquals(5, child.version)
        assertEquals(engine.fingerprint(parent), child.parentHash)
        assertEquals("strict", child.traits["mode"])
    }

    @Test
    fun malformedAndOversizedGenotypesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            engine.fingerprint(AgentGenotype("bad id", 0, emptyMap()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.fingerprint(AgentGenotype("agent", Int.MAX_VALUE, emptyMap()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.fingerprint(AgentGenotype("agent", 0, mapOf("x" to "\uD800")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.fingerprint(AgentGenotype("agent", 0, mapOf("x" to "v".repeat(65_537))))
        }
    }
}
