package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRouterTest {
    private val router = ModelRouter()

    @Test
    fun contextWindowAlwaysIncludesPromptAndIsCapped() {
        val plan = router.route(request(
            promptTokens = ModelRouter.MAX_PROMPT_TOKENS,
            requiresLongContext = true
        ))
        assertEquals(ModelRouter.MAX_CONTEXT_TOKENS, plan.maxContextTokens)
        assertTrue(plan.maxContextTokens >= ModelRouter.MAX_PROMPT_TOKENS + ModelRouter.CONTEXT_RESERVE_TOKENS)
    }

    @Test
    fun tokenCountOutsideSafeRangeIsRejected() {
        listOf(-1, ModelRouter.MAX_PROMPT_TOKENS + 1, Int.MAX_VALUE).forEach { tokens ->
            try {
                router.route(request(promptTokens = tokens))
                throw AssertionError("Expected token budget validation for $tokens")
            } catch (_: IllegalArgumentException) {
                // Expected fail-closed input validation.
            }
        }
    }

    @Test
    fun nonFiniteComplexityIsRejectedAndFiniteValuesAreClamped() {
        try {
            router.route(request(complexity = Float.NaN))
            throw AssertionError("NaN complexity must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
        assertEquals(
            ModelTier.CLOUD_DEEP,
            router.route(request(complexity = 2f)).tier
        )
        assertEquals(
            ModelTier.LOCAL_FAST,
            router.route(request(complexity = -2f, offline = true)).tier
        )
    }

    private fun request(
        promptTokens: Int = 100,
        complexity: Float = 0.4f,
        offline: Boolean = false,
        requiresLongContext: Boolean = false
    ) = InferenceRequest(
        promptTokens = promptTokens,
        taskComplexity = complexity,
        latencySensitive = false,
        offline = offline,
        requiresTools = false,
        requiresLongContext = requiresLongContext
    )
}
