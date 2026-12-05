package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class AgentGenotype(
    val agentId: String,
    val version: Int,
    val traits: Map<String, String>,
    val parentHash: String? = null
)

@Singleton
class DigitalGenotypeEngine @Inject constructor() {
    fun fingerprint(genotype: AgentGenotype): String {
        validate(genotype)
        val canonical = buildString {
            appendField(genotype.agentId)
            append(genotype.version).append('|')
            genotype.traits.toSortedMap().forEach { (key, value) ->
                appendField(key)
                appendField(value)
            }
            appendField(genotype.parentHash.orEmpty())
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun mutate(
        parent: AgentGenotype,
        changes: Map<String, String>
    ): AgentGenotype {
        validate(parent)
        require(parent.version < MAX_VERSION) { "Genotype version reached its maximum." }
        require(changes.isNotEmpty()) { "Genotype mutation must change at least one trait." }
        validateTraits(changes)
        val child = parent.copy(
            version = parent.version + 1,
            traits = parent.traits + changes,
            parentHash = fingerprint(parent)
        )
        validate(child)
        return child
    }

    private fun validate(genotype: AgentGenotype) {
        require(genotype.agentId.length <= MAX_AGENT_ID_CHARS && genotype.agentId.matches(AGENT_ID_PATTERN)) { "Genotype agent ID is invalid." }
        require(genotype.version in 0..MAX_VERSION) { "Genotype version is invalid." }
        require(genotype.parentHash == null || (genotype.parentHash.length == HASH_LENGTH && genotype.parentHash.matches(HASH_PATTERN))) {
            "Genotype parent fingerprint is invalid."
        }
        validateTraits(genotype.traits)
    }

    private fun validateTraits(traits: Map<String, String>) {
        require(traits.size <= MAX_TRAITS) { "Genotype exceeds its trait count limit." }
        var totalBytes = 0L
        traits.forEach { (key, value) ->
            require(key.length <= MAX_TRAIT_KEY_CHARS && key.matches(TRAIT_KEY_PATTERN)) { "Genotype trait key is invalid." }
            require(value.length <= MAX_TRAIT_VALUE_CHARS) { "Genotype trait value is too long." }
            val keyBytes = Utf8ByteLength.countUpTo(key, MAX_TRAIT_BYTES.toLong())
                ?: throw IllegalArgumentException("Genotype trait key is malformed.")
            val valueBytes = Utf8ByteLength.countUpTo(value, MAX_TRAIT_BYTES.toLong())
                ?: throw IllegalArgumentException("Genotype trait value is malformed.")
            totalBytes += keyBytes + valueBytes
            require(totalBytes <= MAX_TOTAL_TRAIT_BYTES) {
                "Genotype trait payload exceeds its byte budget."
            }
        }
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length).append(':').append(value).append('|')
    }

    companion object {
        const val MAX_TRAITS = 128
        const val MAX_AGENT_ID_CHARS = 128
        const val MAX_TRAIT_KEY_CHARS = 128
        const val HASH_LENGTH = 64
        const val MAX_TRAIT_VALUE_CHARS = 4_096
        const val MAX_TOTAL_TRAIT_BYTES = 64 * 1024
        const val MAX_VERSION = 1_000_000
        private const val MAX_TRAIT_BYTES = 16_384
        private val AGENT_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val TRAIT_KEY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val HASH_PATTERN = Regex("[0-9a-f]{64}")
    }
}
