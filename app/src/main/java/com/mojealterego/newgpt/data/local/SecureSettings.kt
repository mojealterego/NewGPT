package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.mojealterego.newgpt.domain.model.ProviderConfig
import com.mojealterego.newgpt.domain.model.ProviderType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SecureSettings @Inject constructor(@ApplicationContext context: Context) {
    companion object { const val MAX_CREATIVE_SECRET_CHARS = 8_192; const val MAX_MCP_TOKEN_CHARS = 8_192 }
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "newgpt_secure_settings",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private val state = MutableStateFlow(load())
    private val creativeState = MutableStateFlow(loadCreativeCredentials())
    private val canvaState = MutableStateFlow(loadCanvaToken())
    private val workspaceMcpTokenState = MutableStateFlow(loadWorkspaceMcpToken())
    val config: StateFlow<ProviderConfig> = state.asStateFlow()
    val canvaAccessToken: StateFlow<String> = canvaState.asStateFlow()
    val creativeCredentials: StateFlow<CreativeCredentials> = creativeState.asStateFlow()
    val workspaceMcpAccessToken: StateFlow<String> = workspaceMcpTokenState.asStateFlow()

    private fun loadCreativeCredentials(): CreativeCredentials {
        fun read(key: String): String = runCatching {
            val value = prefs.getString(key, "") ?: ""
            require(value.length <= MAX_CREATIVE_SECRET_CHARS && value.none { it.isISOControl() } &&
                com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                    value, MAX_CREATIVE_SECRET_CHARS.toLong()
                ) != null)
            value
        }.getOrDefault("")
        return CreativeCredentials(
            elevenLabsKey = read("elevenlabs_key"),
            xaiKey = read("xai_key")
        )
    }

    fun updateCreativeCredentials(elevenLabsKey: String, xaiKey: String) {
        validateCreativeSecret(elevenLabsKey, "ElevenLabs key")
        validateCreativeSecret(xaiKey, "xAI key")
        prefs.edit()
            .putString("elevenlabs_key", elevenLabsKey)
            .putString("xai_key", xaiKey)
            .apply()
        creativeState.value = CreativeCredentials(elevenLabsKey, xaiKey)
    }

    private fun validateCreativeSecret(value: String, label: String) {
        require(value.length <= MAX_CREATIVE_SECRET_CHARS && value.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, MAX_CREATIVE_SECRET_CHARS.toLong()
            ) != null) { "$label is invalid or exceeds its safe limit." }
    }

    private fun loadCanvaToken(): String {
        val token = prefs.getString("canva_access_token", "") ?: ""
        return runCatching {
            com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validateCanvaToken(token)
            token
        }.getOrDefault("")
    }

    private fun load(): ProviderConfig {
        val loaded = ProviderConfig(
        activeProvider = prefs.getString("provider", ProviderType.OPENAI.name)
            ?.let { runCatching { ProviderType.valueOf(it) }.getOrDefault(ProviderType.OPENAI) }
            ?: ProviderType.OPENAI,
        openAiKey = prefs.getString("openai_key", "") ?: "",
        openAiModel = prefs.getString("openai_model", "gpt-4.1-mini") ?: "gpt-4.1-mini",
        anthropicKey = prefs.getString("anthropic_key", "") ?: "",
        anthropicModel = prefs.getString("anthropic_model", "claude-sonnet-4-20250514") ?: "claude-sonnet-4-20250514",
        geminiKey = prefs.getString("gemini_key", "") ?: "",
        geminiModel = prefs.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash",
        compatibleBaseUrl = prefs.getString("compatible_url", "") ?: "",
        compatibleKey = prefs.getString("compatible_key", "") ?: "",
        compatibleModel = prefs.getString("compatible_model", "") ?: "",
        compatiblePresetId = prefs.getString("compatible_preset", "") ?: "",
        localModelPath = prefs.getString("local_model", "") ?: ""
        )
        return runCatching {
            com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validate(loaded)
            loaded
        }.getOrElse {
            // Preserve encrypted bytes on disk but do not expose malformed legacy
            // values to request construction or HTTP headers.
            ProviderConfig(activeProvider = loaded.activeProvider)
        }
    }

    fun updateCanvaAccessToken(value: String) {
        com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validateCanvaToken(value)
        prefs.edit().putString("canva_access_token", value).apply()
        canvaState.value = value
    }


    private fun loadWorkspaceMcpToken(): String = runCatching {
        val token = prefs.getString("workspace_mcp_access_token", "") ?: ""
        validateWorkspaceMcpToken(token)
        token
    }.getOrDefault("")

    private fun validateWorkspaceMcpToken(token: String) {
        require(token.length <= MAX_MCP_TOKEN_CHARS && token.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                token, MAX_MCP_TOKEN_CHARS.toLong()
            ) != null) { "Workspace MCP access token is invalid or exceeds its safe limit." }
    }

    /** Stores only a bearer token; OAuth client secrets must never be stored here. */
    fun updateWorkspaceMcpAccessToken(token: String) {
        validateWorkspaceMcpToken(token)
        prefs.edit().putString("workspace_mcp_access_token", token).apply()
        workspaceMcpTokenState.value = token
    }

    data class CreativeCredentials(val elevenLabsKey: String, val xaiKey: String)

    fun update(value: ProviderConfig) {
        com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validate(value)
        prefs.edit()
            .putString("provider", value.activeProvider.name)
            .putString("openai_key", value.openAiKey)
            .putString("openai_model", value.openAiModel)
            .putString("anthropic_key", value.anthropicKey)
            .putString("anthropic_model", value.anthropicModel)
            .putString("gemini_key", value.geminiKey)
            .putString("gemini_model", value.geminiModel)
            .putString("compatible_url", value.compatibleBaseUrl)
            .putString("compatible_key", value.compatibleKey)
            .putString("compatible_model", value.compatibleModel)
            .putString("compatible_preset", value.compatiblePresetId)
            .putString("local_model", value.localModelPath)
            .apply()
        state.value = value
    }
}
