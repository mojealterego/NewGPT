package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.compose.runtime.Immutable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class AppPreferences(
    val language: String = "pl",
    val webAccess: Boolean = true,
    val ragEnabled: Boolean = true,
    val ragTopK: Int = 5,
    val workingMemoryEnabled: Boolean = true,
    val permanentMemoryEnabled: Boolean = true,
    val memoryTopK: Int = 5,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val maxTokens: Int = 512,
    val contextSize: Int = 4096,
    val threads: Int = 4,
    val gpuLayers: Int = 0,
    val repeatPenalty: Float = 1.05f,
    val elevenLabsKey: String = "",
    val xaiKey: String = ""
)

@Singleton
class AppPreferencesStore @Inject constructor(
    @ApplicationContext context: Context,
    private val secureSettings: SecureSettings
) {
    private val prefs = context.getSharedPreferences("newgpt_ui_preferences", Context.MODE_PRIVATE)

    init {
        // Older versions stored these API secrets in plaintext SharedPreferences.
        // Migrate only bounded values to encrypted storage, then erase plaintext keys.
        val legacyEleven = safeLegacySecret(prefs.getString("eleven_key", "") ?: "")
        val legacyXai = safeLegacySecret(prefs.getString("xai_key", "") ?: "")
        if (legacyEleven.isNotEmpty() || legacyXai.isNotEmpty()) {
            val current = secureSettings.creativeCredentials.value
            runCatching {
                secureSettings.updateCreativeCredentials(
                    legacyEleven.ifEmpty { current.elevenLabsKey },
                    legacyXai.ifEmpty { current.xaiKey }
                )
            }
        }
        prefs.edit().remove("eleven_key").remove("xai_key").apply()
    }

    private val state = MutableStateFlow(load())
    val preferences: StateFlow<AppPreferences> = state.asStateFlow()

    private fun load(): AppPreferences = normalize(
        AppPreferences(
            language = prefs.getString("language", "pl") ?: "pl",
            webAccess = prefs.getBoolean("web_access", true),
            ragEnabled = prefs.getBoolean("rag_enabled", true),
            ragTopK = prefs.getInt("rag_top_k", 5),
            workingMemoryEnabled = prefs.getBoolean("working_memory_enabled", true),
            permanentMemoryEnabled = prefs.getBoolean("permanent_memory_enabled", true),
            memoryTopK = prefs.getInt("memory_top_k", 5),
            temperature = prefs.getFloat("temperature", 0.7f),
            topP = prefs.getFloat("top_p", 0.9f),
            maxTokens = prefs.getInt("max_tokens", 512),
            contextSize = prefs.getInt("context_size", 4096),
            threads = prefs.getInt("threads", 4),
            gpuLayers = prefs.getInt("gpu_layers", 0),
            repeatPenalty = prefs.getFloat("repeat_penalty", 1.05f),
            elevenLabsKey = secureSettings.creativeCredentials.value.elevenLabsKey,
            xaiKey = secureSettings.creativeCredentials.value.xaiKey
        )
    )

    fun update(value: AppPreferences) {
        validateSecret(value.elevenLabsKey, "ElevenLabs key")
        validateSecret(value.xaiKey, "xAI key")
        val normalized = normalize(value)
        // Secrets are committed to encrypted storage before publishing the new state.
        secureSettings.updateCreativeCredentials(normalized.elevenLabsKey, normalized.xaiKey)
        prefs.edit()
            .putString("language", normalized.language)
            .putBoolean("web_access", normalized.webAccess)
            .putBoolean("rag_enabled", normalized.ragEnabled)
            .putInt("rag_top_k", normalized.ragTopK)
            .putBoolean("working_memory_enabled", normalized.workingMemoryEnabled)
            .putBoolean("permanent_memory_enabled", normalized.permanentMemoryEnabled)
            .putInt("memory_top_k", normalized.memoryTopK)
            .putFloat("temperature", normalized.temperature)
            .putFloat("top_p", normalized.topP)
            .putInt("max_tokens", normalized.maxTokens)
            .putInt("context_size", normalized.contextSize)
            .putInt("threads", normalized.threads)
            .putInt("gpu_layers", normalized.gpuLayers)
            .putFloat("repeat_penalty", normalized.repeatPenalty)
            .remove("eleven_key")
            .remove("xai_key")
            .apply()
        state.value = normalized
    }

    private fun normalize(value: AppPreferences): AppPreferences = value.copy(
        language = value.language.takeIf { it in SUPPORTED_LANGUAGES } ?: "pl",
        ragTopK = value.ragTopK.coerceIn(1, 12),
        memoryTopK = value.memoryTopK.coerceIn(1, 12),
        temperature = finiteClamp(value.temperature, 0.7f, 0f, 2f),
        topP = finiteClamp(value.topP, 0.9f, 0.05f, 1f),
        maxTokens = value.maxTokens.coerceIn(64, 8192),
        contextSize = value.contextSize.coerceIn(1024, 32768),
        threads = value.threads.coerceIn(1, 32),
        gpuLayers = value.gpuLayers.coerceIn(0, 128),
        repeatPenalty = finiteClamp(value.repeatPenalty, 1.05f, 0.8f, 2f)
    )

    private fun finiteClamp(value: Float, fallback: Float, minimum: Float, maximum: Float): Float =
        if (value.isFinite()) value.coerceIn(minimum, maximum) else fallback

    private fun safeLegacySecret(value: String): String =
        if (value.length <= SecureSettings.MAX_CREATIVE_SECRET_CHARS &&
            value.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, SecureSettings.MAX_CREATIVE_SECRET_CHARS.toLong()
            ) != null) value else ""

    private fun validateSecret(value: String, label: String) {
        require(value.length <= SecureSettings.MAX_CREATIVE_SECRET_CHARS &&
            value.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, SecureSettings.MAX_CREATIVE_SECRET_CHARS.toLong()
            ) != null) { "$label is invalid or exceeds its safe limit." }
    }

    companion object {
        private val SUPPORTED_LANGUAGES = setOf("pl", "en", "de", "fr", "es", "it", "uk")
        fun loadLanguage(context: Context): String =
            context.getSharedPreferences("newgpt_ui_preferences", Context.MODE_PRIVATE)
                .getString("language", "pl")?.takeIf { it in SUPPORTED_LANGUAGES } ?: "pl"
    }
}
