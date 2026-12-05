package com.mojealterego.newgpt.domain.repository

import com.mojealterego.newgpt.domain.model.Message
import com.mojealterego.newgpt.domain.model.ProviderConfig
import kotlinx.coroutines.flow.Flow

interface ChatRepository {
    fun observeMessages(conversationId: String): Flow<List<Message>>
    suspend fun sendMessage(conversationId: String, prompt: String, config: ProviderConfig): String
    suspend fun sendAgentMessage(
        conversationId: String,
        prompt: String,
        config: ProviderConfig,
        systemPrompt: String,
        idempotencyKey: String? = null,
        requestFingerprint: String? = null
    ): String
    suspend fun clearHistory(conversationId: String)
}


/** Safe domain failure surfaced when provider inference did not complete. */
class ChatInferenceException : Exception("Inference request failed.")
