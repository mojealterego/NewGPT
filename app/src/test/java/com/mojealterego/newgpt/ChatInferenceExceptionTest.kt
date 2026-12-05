package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.repository.ChatInferenceException
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatInferenceExceptionTest {
    @Test
    fun inferenceFailureMessageIsFixedAndDoesNotExposeProviderDetails() {
        val failure = ChatInferenceException()
        assertEquals("Inference request failed.", failure.message)
        assertEquals(null, failure.cause)
    }
}
