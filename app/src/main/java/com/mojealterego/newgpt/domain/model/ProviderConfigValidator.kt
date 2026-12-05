package com.mojealterego.newgpt.domain.model

import com.mojealterego.newgpt.domain.util.Utf8ByteLength

/** Input limits for persisted provider credentials and routing metadata. */
object ProviderConfigValidator {
    const val MAX_SECRET_CHARS = 8_192
    const val MAX_MODEL_CHARS = 256
    const val MAX_BASE_URL_CHARS = 2_048
    const val MAX_PRESET_ID_CHARS = 128
    const val MAX_LOCAL_PATH_CHARS = 4_096
    const val MAX_CANVA_TOKEN_CHARS = 16_384

    fun validate(config: ProviderConfig) {
        validateField(config.openAiKey, MAX_SECRET_CHARS, "OpenAI key")
        validateField(config.anthropicKey, MAX_SECRET_CHARS, "Anthropic key")
        validateField(config.geminiKey, MAX_SECRET_CHARS, "Gemini key")
        validateField(config.compatibleKey, MAX_SECRET_CHARS, "Compatible provider key")
        validateField(config.openAiModel, MAX_MODEL_CHARS, "OpenAI model")
        validateField(config.anthropicModel, MAX_MODEL_CHARS, "Anthropic model")
        validateField(config.geminiModel, MAX_MODEL_CHARS, "Gemini model")
        validateField(config.compatibleModel, MAX_MODEL_CHARS, "Compatible model")
        validateField(config.compatibleBaseUrl, MAX_BASE_URL_CHARS, "Compatible base URL")
        validateField(config.compatiblePresetId, MAX_PRESET_ID_CHARS, "Compatible preset ID")
        validateField(config.localModelPath, MAX_LOCAL_PATH_CHARS, "Local model path")
    }

    fun validateCanvaToken(token: String) {
        validateField(token, MAX_CANVA_TOKEN_CHARS, "Canva access token")
    }

    private fun validateField(value: String, maximumChars: Int, label: String) {
        require(value.length <= maximumChars) { "$label exceeds the character limit." }
        require(value.none { it.isISOControl() }) { "$label contains control characters." }
        require(Utf8ByteLength.countUpTo(value, maximumChars.toLong()) != null) {
            "$label is malformed or exceeds its UTF-8 byte limit."
        }
    }
}
