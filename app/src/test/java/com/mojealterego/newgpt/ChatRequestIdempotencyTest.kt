package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.model.ProviderConfig
import com.mojealterego.newgpt.domain.model.ProviderType
import com.mojealterego.newgpt.domain.repository.ChatRequestIdempotency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRequestIdempotencyTest {
    @Test
    fun stableMessageIdsAreDeterministicScopedAndDoNotExposeOperationKey() {
        val first = ChatRequestIdempotency.messageIds("conversation-1", "pipeline:node:run")
        val retry = ChatRequestIdempotency.messageIds("conversation-1", "pipeline:node:run")
        val otherConversation = ChatRequestIdempotency.messageIds("conversation-2", "pipeline:node:run")
        assertEquals(first, retry)
        assertNotEquals(first, otherConversation)
        assertFalse(first.userId.contains("pipeline:node:run"))
        assertFalse(first.assistantId.contains("pipeline:node:run"))
    }

    @Test
    fun logicalRequestFingerprintChangesWithBaseInputAndProviderConfig() {
        val config = ProviderConfig()
        val baseline = ChatRequestIdempotency.fingerprint("prompt", "system", config)
        assertEquals(baseline, ChatRequestIdempotency.fingerprint("prompt", "system", config))
        assertNotEquals(baseline, ChatRequestIdempotency.fingerprint("changed", "system", config))
        assertNotEquals(baseline, ChatRequestIdempotency.fingerprint("prompt", "changed", config))
        assertNotEquals(
            baseline,
            ChatRequestIdempotency.fingerprint(
                "prompt", "system", config.copy(activeProvider = ProviderType.GEMINI)
            )
        )
        assertTrue(ChatRequestIdempotency.isValidFingerprint(baseline))
    }

    @Test
    fun responseReuseRejectsPendingUserBlankAndSafeFailureRows() {
        assertTrue(ChatRequestIdempotency.isReusableAssistant("completed", false, false))
        assertFalse(ChatRequestIdempotency.isReusableAssistant("in progress", false, true))
        assertFalse(ChatRequestIdempotency.isReusableAssistant("user prompt", true, false))
        assertFalse(ChatRequestIdempotency.isReusableAssistant("", false, false))
        assertFalse(ChatRequestIdempotency.isReusableAssistant("Nie udało się wygenerować odpowiedzi.", false, false))
        assertFalse(ChatRequestIdempotency.isReusableAssistant("Generowanie zostało anulowane.", false, false))
    }

    @Test
    fun rejectsBlankOversizedAndMalformedOperationKeys() {
        listOf("", "x".repeat(257), "\uD800").forEach { key ->
            assertFalse(runCatching {
                ChatRequestIdempotency.messageIds("conversation", key)
            }.isSuccess)
        }
    }
}
