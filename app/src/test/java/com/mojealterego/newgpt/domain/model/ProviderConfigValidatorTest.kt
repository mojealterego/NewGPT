package com.mojealterego.newgpt.domain.model

import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderConfigValidatorTest {
    @Test
    fun acceptsDefaultsAndRejectsOversizedCredentialOrMetadata() {
        ProviderConfigValidator.validate(ProviderConfig())
        assertRejected {
            ProviderConfigValidator.validate(
                ProviderConfig(openAiKey = "k".repeat(ProviderConfigValidator.MAX_SECRET_CHARS + 1))
            )
        }
        assertRejected {
            ProviderConfigValidator.validate(
                ProviderConfig(compatibleBaseUrl = "u".repeat(ProviderConfigValidator.MAX_BASE_URL_CHARS + 1))
            )
        }
        assertRejected {
            ProviderConfigValidator.validate(
                ProviderConfig(localModelPath = "p".repeat(ProviderConfigValidator.MAX_LOCAL_PATH_CHARS + 1))
            )
        }
    }

    @Test
    fun malformedUtf16AndControlCharactersAreRejected() {
        assertRejected {
            ProviderConfigValidator.validate(ProviderConfig(compatibleKey = "bad\uD800"))
        }
        assertRejected {
            ProviderConfigValidator.validate(ProviderConfig(openAiModel = "model\nInjected: value"))
        }
    }

    @Test
    fun canvaTokenHasIndependentBound() {
        ProviderConfigValidator.validateCanvaToken("")
        assertRejected {
            ProviderConfigValidator.validateCanvaToken(
                "t".repeat(ProviderConfigValidator.MAX_CANVA_TOKEN_CHARS + 1)
            )
        }
    }

    private fun assertRejected(action: () -> Unit) {
        try {
            action()
            throw AssertionError("Invalid provider configuration should be rejected.")
        } catch (_: IllegalArgumentException) {
            assertTrue(true)
        }
    }
}
