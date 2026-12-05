package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.repository.ChatInputException
import com.mojealterego.newgpt.domain.repository.ChatRequestValidator
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatRequestValidatorTest {
    @Test
    fun acceptsPromptExactlyAtUtf8ByteLimit() {
        val prompt = "a".repeat(ChatRequestValidator.MAX_PROMPT_BYTES)
        ChatRequestValidator.validate("conversation", prompt)
    }

    @Test
    fun rejectsMultibytePromptBeyondUtf8ByteLimit() {
        val prompt = "é".repeat(ChatRequestValidator.MAX_PROMPT_BYTES / 2 + 1)
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation", prompt)
        }
    }

    @Test
    fun acceptsPrefixedMaximumLengthAgentConversationId() {
        val conversationId = "agent:" + "a".repeat(128)
        ChatRequestValidator.validate(conversationId, "valid prompt")
    }

    @Test
    fun rejectsMalformedUtf16SystemPrompt() {
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation", "valid", "safe\uD800tail")
        }
    }

    @Test
    fun rejectsBlankPromptAndInvalidConversationId() {
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation", "  ")
        }
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("x".repeat(ChatRequestValidator.MAX_CONVERSATION_ID_CHARS + 1), "hello")
        }
    }

    @Test
    fun rejectsControlAndMalformedConversationIdentifiers() {
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation\\nother", "valid")
        }
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation\\uD800", "valid")
        }
    }

    @Test
    fun rejectsOversizedAgentSystemPrompt() {
        assertThrows(ChatInputException::class.java) {
            ChatRequestValidator.validate("conversation", "hello", "x".repeat(ChatRequestValidator.MAX_SYSTEM_PROMPT_CHARS + 1))
        }
    }
}
