package com.mojealterego.newgpt.domain.repository

import com.mojealterego.newgpt.domain.model.ProviderConfig
import com.mojealterego.newgpt.domain.model.ProviderConfigValidator
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Stable, secret-free identities for retrying the same agent chat operation. */
object ChatRequestIdempotency {
    data class MessageIds(val userId: String, val assistantId: String)

    fun messageIds(conversationId: String, rawKey: String): MessageIds {
        require(conversationId.isNotBlank() && conversationId.length <= MAX_CONVERSATION_ID_CHARS &&
            conversationId.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(conversationId, MAX_CONVERSATION_ID_BYTES) != null) {
            "Conversation identifier is invalid."
        }
        require(rawKey.isNotBlank() && rawKey.length <= MAX_KEY_CHARS &&
            rawKey.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(rawKey, MAX_KEY_BYTES) != null) {
            "Chat idempotency key is invalid."
        }
        val digest = fingerprintFields(conversationId, rawKey)
        return MessageIds("agent-user-$digest", "agent-assistant-$digest")
    }

    fun fingerprint(
        prompt: String,
        systemPrompt: String?,
        config: ProviderConfig
    ): String {
        require(Utf8ByteLength.countUpTo(prompt, MAX_PROMPT_BYTES) != null) {
            "Prompt exceeds the idempotency fingerprint input limit."
        }
        if (systemPrompt != null) {
            require(systemPrompt.length <= MAX_SYSTEM_PROMPT_CHARS &&
                Utf8ByteLength.countUpTo(systemPrompt, MAX_SYSTEM_PROMPT_BYTES) != null) {
                "System prompt exceeds the idempotency fingerprint input limit."
            }
        }
        ProviderConfigValidator.validate(config)
        return fingerprintFields(
            prompt,
            systemPrompt.orEmpty(),
            config.activeProvider.name,
            config.openAiKey,
            config.openAiModel,
            config.anthropicKey,
            config.anthropicModel,
            config.geminiKey,
            config.geminiModel,
            config.compatibleBaseUrl,
            config.compatibleKey,
            config.compatibleModel,
            config.compatiblePresetId,
            config.localModelPath
        )
    }

    /** Length-prefix every field so embedded separators/NULs cannot create collisions. */
    fun fingerprintFields(vararg fields: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        fields.forEach { field ->
            require(field.length <= MAX_FINGERPRINT_FIELD_CHARS) {
                "Fingerprint field exceeds its character limit."
            }
            val fieldBytes = Utf8ByteLength.countUpTo(
                field, MAX_FINGERPRINT_INPUT_BYTES
            ) ?: throw IllegalArgumentException("Fingerprint field is malformed or too large.")
            totalBytes += fieldBytes + Int.SIZE_BYTES
            require(totalBytes <= MAX_FINGERPRINT_INPUT_BYTES) {
                "Fingerprint input exceeds its aggregate byte limit."
            }
            val bytes = field.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isReusableAssistant(content: String, isUser: Boolean, isPending: Boolean): Boolean =
        !isUser && !isPending && content.isNotBlank() &&
            content != INFERENCE_FAILURE_MARKER && content != CANCELLATION_MARKER

    fun isValidFingerprint(value: String): Boolean = FINGERPRINT_PATTERN.matches(value)

    private const val MAX_KEY_CHARS = 256
    private const val MAX_KEY_BYTES = 1_024L
    private const val MAX_CONVERSATION_ID_CHARS = 160
    private const val MAX_CONVERSATION_ID_BYTES = 512L
    const val MAX_PROMPT_BYTES = 128 * 1024L
    const val MAX_FINGERPRINT_INPUT_BYTES = 512 * 1024L
    const val MAX_FINGERPRINT_FIELD_CHARS = 128 * 1024
    private const val MAX_SYSTEM_PROMPT_CHARS = 32_000
    private const val MAX_SYSTEM_PROMPT_BYTES = 128 * 1024L
    private val FINGERPRINT_PATTERN = Regex("[0-9a-f]{64}")
    private const val INFERENCE_FAILURE_MARKER = "Nie udało się wygenerować odpowiedzi."
    private const val CANCELLATION_MARKER = "Generowanie zostało anulowane."
}
