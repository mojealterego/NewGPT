package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceLedgerTest {
    @Test
    fun statementsAndSourcesAreCodePointBounded() {
        val ledger = EvidenceLedger()
        val rocket = String(Character.toChars(0x1F680))
        val item = ledger.record(
            EvidenceType.USER_INPUT,
            "a".repeat(EvidenceLedger.MAX_STATEMENT_CHARS - 1) + rocket + "tail",
            source = "s".repeat(EvidenceLedger.MAX_SOURCE_CHARS + 100)
        )
        assertTrue(item.statement.endsWith(rocket))
        assertEquals(EvidenceLedger.MAX_SOURCE_CHARS, item.source?.length)
        var index = 0
        while (index < item.statement.length) {
            val current = item.statement[index]
            if (Character.isHighSurrogate(current)) {
                assertTrue(index + 1 < item.statement.length)
                assertTrue(Character.isLowSurrogate(item.statement[index + 1]))
                index += 2
            } else {
                assertFalse(Character.isLowSurrogate(current))
                index++
            }
        }
    }

    @Test
    fun nonFiniteConfidenceIsNormalizedAndFiniteValuesAreClamped() {
        val ledger = EvidenceLedger()
        assertEquals(0.5f, ledger.record(EvidenceType.ASSUMPTION, "fallback", confidence = Float.NaN).confidence)
        assertEquals(1f, ledger.record(EvidenceType.VERIFICATION, "high", confidence = 4f).confidence)
        assertEquals(0f, ledger.record(EvidenceType.VERIFICATION, "low", confidence = -3f).confidence)
    }

    @Test
    fun ledgerRetainsOnlyItsBoundedNewestWindow() {
        val ledger = EvidenceLedger()
        repeat(EvidenceLedger.MAX_ITEMS + 10) { index ->
            ledger.record(EvidenceType.MEMORY, "evidence-$index")
        }
        val snapshot = ledger.snapshot()
        assertEquals(EvidenceLedger.MAX_ITEMS, snapshot.size)
        assertEquals("evidence-10", snapshot.first().statement)
        assertEquals("evidence-2009", snapshot.last().statement)
    }

    @Test
    fun blankEvidenceIsRejected() {
        try {
            EvidenceLedger().record(EvidenceType.ASSUMPTION, "   ")
            throw AssertionError("Blank evidence must not be stored.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
