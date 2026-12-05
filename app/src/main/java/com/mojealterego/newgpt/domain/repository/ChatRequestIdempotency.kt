package com.mojealterego.newgpt.domain.repository

import com.mojealterego.newgpt.domain.model.ProviderConfig
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.security.MessageDigest

/** Stable, secret-free identities for retrying the same agent chat operation. */
object ChatRequestIdempotency {
    data class MessageIds(val userId: String, val assistantId: String)

    fun messageIds(conversationId: String, rawKey: String): MessageIds {
        require(rawKey.isNotBlank() && rawKey.length <= MAX_KEY_CHARS &&
            Utf8ByteLength.countUpTo(rawKey, MAX_KEY_BYTES) != null) {
            "Chat idempotency key is invalid."
        }
        val digest = sha256(conversationId + "\u0000" + rawKey)
        return MessageIds("agent-user-$digest", "agent-assistant-$digest")
    }

    fun fingerprint(
        prompt: String,
        systemPrompt: String?,
        config: ProviderConfig
    ): String = sha256(prompt + "\u0000" + (systemPrompt ?: "") + "\u0000" + config.toString())

    fun isReusableAssistant(content: String, isUser: Boolean, isPending: Boolean): Boolean =
        !isUser && !isPending && content.isNotBlank() &&
            content != INFERENCE_FAILURE_MARKER && content != CANCELLATION_MARKER

    fun isValidFingerprint(value: String): Boolean = FINGERPRINT_PATTERN.matches(value)

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private const val MAX_KEY_CHARS = 256
    private const val MAX_KEY_BYTES = 1_024L
    private val FINGERPRINT_PATTERN = Regex("[0-9a-f]{64}")
    private const val INFERENCE_FAILURE_MARKER = "Nie udało się wygenerować odpowiedzi."
    private const val CANCELLATION_MARKER = "Generowanie zostało anulowane."
}
