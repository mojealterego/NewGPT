package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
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
        require(goal.length <= MAX_GOAL_CHARS &&
            Utf8ByteLength.countUpTo(goal, MAX_GOAL_BYTES.toLong()) != null) {
            "goal is malformed or exceeds the verification input limit."
        }
        val reasons = mutableListOf<String>()
        val outputValid = output.length <= MAX_OUTPUT_CHARS &&
            Utf8ByteLength.countUpTo(output, MAX_OUTPUT_BYTES.toLong()) != null
        if (!outputValid) reasons += "output_too_large_or_malformed"
        val clean = if (outputValid) output.trim() else ""
        if (clean.isBlank()) reasons += "empty_output"

        val relevanceTerms = tokens(goal + " " + clean)
        val evidenceCount = evidence.snapshot().takeLast(MAX_EVIDENCE_WINDOW).count { item ->
            item.type in ACCEPTED_EVIDENCE_TYPES &&
                item.confidence.isFinite() && item.confidence >= MIN_EVIDENCE_CONFIDENCE &&
                (relevanceTerms.isEmpty() || tokens(item.statement).any { it in relevanceTerms })
        }
        if (evidenceCount < requiredEvidence) reasons += "insufficient_relevant_evidence"
        val risk = when {
            goal.isBlank() -> 1f
            clean.isBlank() -> 1f
            else -> 0f
        }
        if (risk > riskThreshold) reasons += "risk_threshold"
        val score = (
            (if (clean.isNotBlank()) 0.4f else 0f) +
            (if (outputValid) 0.2f else 0f) +
            (if (evidenceCount >= requiredEvidence) 0.3f else 0f) +
            (if (risk <= riskThreshold) 0.1f else 0f)
        ).coerceIn(0f, 1f)
        return VerificationReport(reasons.isEmpty(), score, reasons)
    }

    private fun tokens(value: String): Set<String> =
        TOKEN_PATTERN.findAll(value.take(MAX_TOKEN_SCAN_CHARS))
            .map { it.value.lowercase() }
            .filter { it.length >= MIN_TOKEN_LENGTH && it !in STOP_WORDS }
            .take(MAX_TOKENS)
            .toSet()

    companion object {
        const val MAX_OUTPUT_CHARS = 200_000
        const val MAX_GOAL_CHARS = 8_192
        const val MAX_EVIDENCE_REQUIRED = 500
        const val MAX_EVIDENCE_WINDOW = 500
        const val MAX_OUTPUT_BYTES = 512 * 1024
        const val MAX_GOAL_BYTES = 32 * 1024
        private const val MAX_TOKEN_SCAN_CHARS = 16_384
        private const val MAX_TOKENS = 128
        private const val MIN_TOKEN_LENGTH = 3
        private const val MIN_EVIDENCE_CONFIDENCE = 0.25f
        private val TOKEN_PATTERN = Regex("[\\p{L}\\p{N}]{3,}")
        private val STOP_WORDS = setOf("the", "and", "for", "with", "from", "this", "that", "are", "was", "were", "you", "your", "not", "into", "has", "have", "will")
        private val ACCEPTED_EVIDENCE_TYPES = setOf(
            EvidenceType.DOCUMENT,
            EvidenceType.TOOL_RESULT,
            EvidenceType.VERIFICATION
        )
    }
}
