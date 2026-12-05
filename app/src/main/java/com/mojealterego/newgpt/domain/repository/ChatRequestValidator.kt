package com.mojealterego.newgpt.domain.repository

import com.mojealterego.newgpt.domain.util.Utf8ByteLength

class ChatInputException(message: String) : IllegalArgumentException(message)

object ChatRequestValidator {
    const val MAX_CONVERSATION_ID_BYTES = 512L
    const val MAX_PROMPT_BYTES = 128 * 1024
    const val MAX_RESPONSE_BYTES = 256 * 1024
    const val MAX_CONVERSATION_ID_CHARS = 160 // Allows the "agent:" prefix plus a 128-char agent ID.
    const val MAX_SYSTEM_PROMPT_CHARS = 32_000
    const val MAX_SYSTEM_PROMPT_BYTES = 128 * 1024

    fun validate(conversationId: String, prompt: String, systemPrompt: String? = null) {
        if (conversationId.isBlank() || conversationId.length > MAX_CONVERSATION_ID_CHARS ||
            conversationId.any { it.isISOControl() } ||
            Utf8ByteLength.countUpTo(conversationId, MAX_CONVERSATION_ID_BYTES) == null) {
            throw ChatInputException("Conversation identifier is invalid.")
        }
        if (prompt.isBlank() || Utf8ByteLength.countUpTo(prompt, MAX_PROMPT_BYTES.toLong()) == null) {
            throw ChatInputException("Message is blank or exceeds the UTF-8 input limit.")
        }
        if (systemPrompt != null && (systemPrompt.length > MAX_SYSTEM_PROMPT_CHARS ||
            Utf8ByteLength.countUpTo(systemPrompt, MAX_SYSTEM_PROMPT_BYTES.toLong()) == null)) {
            throw ChatInputException("Agent system prompt exceeds the input limit.")
        }
    }
}
