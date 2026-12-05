package com.mojealterego.newgpt.domain.cognitive

import javax.inject.Inject
import javax.inject.Singleton

data class VerificationReport(
    val accepted: Boolean,
    val score: Float,
    val reasons: List<String>
)

@Singleton
class Supervisor @Inject constructor(
    private val evidence: EvidenceLedger
) {
    fun verify(
        goal: String,
        output: String,
        requiredEvidence: Int = 0,
        riskThreshold: Float = 0.75f
    ): VerificationReport {
        require(requiredEvidence in 0..MAX_EVIDENCE_REQUIRED) {
            "requiredEvidence must be 0..$MAX_EVIDENCE_REQUIRED."
        }
        require(riskThreshold.isFinite() && riskThreshold in 0f..1f) {
            "riskThreshold must be finite and within 0..1."
        }
        require(goal.length <= MAX_GOAL_CHARS) { "goal exceeds the verification input limit." }
        val reasons = mutableListOf<String>()
        if (output.length > MAX_OUTPUT_CHARS) reasons += "output_too_large"
        val clean = if (output.length <= MAX_OUTPUT_CHARS) output.trim() else ""
        if (clean.isBlank()) reasons += "empty_output"
        val evidenceCount = evidence.snapshot().takeLast(MAX_EVIDENCE_WINDOW).count {
            it.type == EvidenceType.DOCUMENT ||
            it.type == EvidenceType.TOOL_RESULT ||
            it.type == EvidenceType.VERIFICATION
        }
        if (evidenceCount < requiredEvidence) reasons += "insufficient_evidence"
        val risk = if (goal.isBlank()) 1f else 0f
        if (risk > riskThreshold) reasons += "risk_threshold"
        val score = (
            (if (clean.isNotBlank()) 0.4f else 0f) +
            (if (clean.length in 1..MAX_OUTPUT_CHARS) 0.2f else 0f) +
            (if (evidenceCount >= requiredEvidence) 0.3f else 0f) +
            (if (risk <= riskThreshold) 0.1f else 0f)
        ).coerceIn(0f, 1f)
        return VerificationReport(reasons.isEmpty(), score, reasons)
    }

    companion object {
        const val MAX_OUTPUT_CHARS = 200_000
        const val MAX_GOAL_CHARS = 8_192
        const val MAX_EVIDENCE_REQUIRED = 500
        const val MAX_EVIDENCE_WINDOW = 500
    }
}
