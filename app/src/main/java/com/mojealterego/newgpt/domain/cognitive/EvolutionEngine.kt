package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EvolutionEngine @Inject constructor() {
    fun proposeMutation(
        parentId: String,
        genotype: Map<String, String>,
        hypothesis: String
    ): MutationCandidate {
        require(parentId.length <= MAX_PARENT_ID_CHARS && parentId.matches(PARENT_ID_PATTERN)) {
            "Mutation parent ID is invalid."
        }
        validateGenotype(genotype)
        val cleanHypothesis = Utf8ByteLength.truncateToCodePoints(
            hypothesis, MAX_HYPOTHESIS_CHARS
        ).trim()
        require(cleanHypothesis.isNotBlank() &&
            Utf8ByteLength.countUpTo(cleanHypothesis, MAX_HYPOTHESIS_BYTES.toLong()) != null) {
            "Mutation hypothesis is empty or malformed."
        }
        return MutationCandidate(
            id = UUID.randomUUID().toString(),
            parentId = parentId,
            genotype = genotype.toMap(),
            hypothesis = cleanHypothesis
        )
    }

    fun evaluate(
        candidate: MutationCandidate,
        testsPassed: Boolean,
        regressionFree: Boolean
    ): MutationCandidate {
        validateGenotype(candidate.genotype)
        require(candidate.id.length <= MAX_CANDIDATE_ID_CHARS &&
            candidate.id.matches(CANDIDATE_ID_PATTERN)) { "Mutation candidate ID is invalid." }
        require(candidate.parentId.length <= MAX_PARENT_ID_CHARS &&
            candidate.parentId.matches(PARENT_ID_PATTERN)) { "Mutation parent ID is invalid." }
        require(candidate.hypothesis.length <= MAX_HYPOTHESIS_CHARS &&
            Utf8ByteLength.countUpTo(candidate.hypothesis, MAX_HYPOTHESIS_BYTES.toLong()) != null) {
            "Mutation hypothesis exceeds its input budget."
        }
        return candidate.copy(
            status = if (testsPassed && regressionFree) MutationStatus.ACCEPTED else MutationStatus.REJECTED
        )
    }

    private fun validateGenotype(genotype: Map<String, String>) {
        require(genotype.size <= MAX_GENOTYPE_FIELDS) { "Mutation genotype exceeds its field limit." }
        var totalBytes = 0L
        genotype.forEach { (key, value) ->
            require(key.length <= MAX_KEY_CHARS && key.matches(KEY_PATTERN)) {
                "Mutation genotype key is invalid."
            }
            require(value.length <= MAX_VALUE_CHARS) { "Mutation genotype value is too long." }
            val keyBytes = Utf8ByteLength.countUpTo(key, MAX_GENOTYPE_BYTES.toLong())
                ?: throw IllegalArgumentException("Mutation genotype key is malformed.")
            val valueBytes = Utf8ByteLength.countUpTo(value, MAX_GENOTYPE_BYTES.toLong())
                ?: throw IllegalArgumentException("Mutation genotype value is malformed.")
            totalBytes += keyBytes + valueBytes
            require(totalBytes <= MAX_GENOTYPE_BYTES) {
                "Mutation genotype exceeds its aggregate UTF-8 budget."
            }
        }
    }

    companion object {
        const val MAX_GENOTYPE_FIELDS = 128
        const val MAX_GENOTYPE_BYTES = 64 * 1024
        const val MAX_HYPOTHESIS_CHARS = 2_000
        const val MAX_HYPOTHESIS_BYTES = 8 * 1024
        private const val MAX_PARENT_ID_CHARS = 128
        private const val MAX_CANDIDATE_ID_CHARS = 64
        private const val MAX_KEY_CHARS = 128
        private const val MAX_VALUE_CHARS = 4_096
        private val PARENT_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val CANDIDATE_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")
        private val KEY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }
}
