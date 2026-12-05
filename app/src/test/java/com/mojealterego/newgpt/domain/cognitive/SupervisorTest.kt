package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupervisorTest {
    private val supervisor = Supervisor(EvidenceLedger())

    @Test
    fun rejectsOversizedOutputBeforeTrimmingOrScoring() {
        val report = supervisor.verify("goal", "x".repeat(Supervisor.MAX_OUTPUT_CHARS + 1))
        assertFalse(report.accepted)
        assertTrue(report.reasons.contains("output_too_large"))
    }

    @Test
    fun rejectsInvalidEvidenceAndRiskThresholds() {
        listOf(-1, Supervisor.MAX_EVIDENCE_REQUIRED + 1).forEach { required ->
            try {
                supervisor.verify("goal", "result", requiredEvidence = required)
                throw AssertionError("Invalid evidence requirement must fail")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
        listOf(Float.NaN, -0.1f, 1.1f).forEach { threshold ->
            try {
                supervisor.verify("goal", "result", riskThreshold = threshold)
                throw AssertionError("Invalid risk threshold must fail")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun unrelatedEvidenceDoesNotSatisfyRequiredEvidence() {
        val ledger = EvidenceLedger()
        ledger.record(EvidenceType.DOCUMENT, "weather forecast and rainfall", "report")
        val report = Supervisor(ledger).verify(
            goal = "verify local model integrity",
            output = "GGUF model header verified",
            requiredEvidence = 1
        )
        assertFalse(report.accepted)
        assertTrue(report.reasons.contains("insufficient_relevant_evidence"))
    }

    @Test
    fun relevantEvidenceCanSatisfyRequiredEvidence() {
        val ledger = EvidenceLedger()
        ledger.record(EvidenceType.DOCUMENT, "GGUF model header and integrity verified", "local test")
        val report = Supervisor(ledger).verify(
            goal = "verify local model integrity",
            output = "GGUF model header verified",
            requiredEvidence = 1
        )
        assertTrue(report.accepted)
    }

    @Test
    fun boundedOutputWithNoRequiredEvidenceCanPass() {
        assertTrue(supervisor.verify("goal", "verified output").accepted)
    }
}
