package com.mojealterego.newgpt.presentation.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojealterego.newgpt.data.local.AppPreferences
import com.mojealterego.newgpt.data.local.AppPreferencesStore
import com.mojealterego.newgpt.data.local.LocalRagStore
import com.mojealterego.newgpt.data.local.SecureSettings
import com.mojealterego.newgpt.data.local.gguf.GgufModelFileImporter
import com.mojealterego.newgpt.data.remote.HuggingFaceModelService
import com.mojealterego.newgpt.domain.model.ProviderConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val secureSettings: SecureSettings,
    private val appPreferences: AppPreferencesStore,
    private val rag: LocalRagStore,
    private val hf: HuggingFaceModelService,
    private val ggufImporter: GgufModelFileImporter
) : ViewModel() {
    val config: StateFlow<ProviderConfig> = secureSettings.config
    val preferences: StateFlow<AppPreferences> = appPreferences.preferences
    val canvaAccessToken: StateFlow<String> = secureSettings.canvaAccessToken
    private val saveStatusState = MutableStateFlow<String?>(null)
    val saveStatus: StateFlow<String?> = saveStatusState

    fun saveAll(config: ProviderConfig, preferences: AppPreferences, canvaToken: String): Boolean {
        saveStatusState.value = null
        return try {
            com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validate(config)
            com.mojealterego.newgpt.domain.model.ProviderConfigValidator.validateCanvaToken(canvaToken)
            appPreferences.update(preferences)
            secureSettings.update(config)
            secureSettings.updateCanvaAccessToken(canvaToken)
            saveStatusState.value = "Ustawienia zapisane."
            true
        } catch (_: Exception) {
            saveStatusState.value = "Nie udało się zapisać ustawień. Sprawdź długość i format pól."
            false
        }
    }

    fun update(config: ProviderConfig) = secureSettings.update(config)
    fun updateCanvaAccessToken(value: String) = secureSettings.updateCanvaAccessToken(value)
    fun updatePreferences(value: AppPreferences) = appPreferences.update(value)

    fun importRag(uri: Uri, onDone: (String) -> Unit) {
        viewModelScope.launch {
            safeResult { rag.importUri(uri) }
                .onSuccess(onDone)
                .onFailure { onDone("Błąd RAG: dokument nie został zaimportowany.") }
        }
    }

    fun importGguf(uri: Uri, onDone: (String) -> Unit) {
        viewModelScope.launch {
            val result = safeResult {
                val file = ggufImporter.import(uri)
                secureSettings.update(
                    config.value.copy(
                        localModelPath = file.absolutePath,
                        activeProvider = com.mojealterego.newgpt.domain.model.ProviderType.LOCAL_GGUF
                    )
                )
                file
            }
            result.onSuccess { file ->
                onDone("Zaimportowano GGUF do pamięci aplikacji: " + file.name)
            }.onFailure {
                onDone("Błąd importu GGUF: plik nie został zapisany.")
            }
        }
    }

    fun clearRag(onDone: (String) -> Unit) {
        viewModelScope.launch {
            safeResult { rag.clear() }
                .onSuccess { onDone("Indeks RAG wyczyszczony.") }
                .onFailure { onDone("Nie udało się wyczyścić indeksu RAG.") }
        }
    }

    fun downloadHf(
        repoId: String,
        fileName: String,
        revision: String,
        token: String,
        onDone: (String) -> Unit
    ) {
        viewModelScope.launch {
            val result = safeResult {
                val file = hf.download(repoId, fileName, revision, token.ifBlank { null }) { _, _ -> }
                secureSettings.update(
                    config.value.copy(
                        localModelPath = file.absolutePath,
                        activeProvider = com.mojealterego.newgpt.domain.model.ProviderType.LOCAL_GGUF
                    )
                )
                file
            }
            result.onSuccess { file -> onDone("Pobrano i ustawiono GGUF: " + file.name) }
                .onFailure { onDone("Błąd pobierania GGUF: model nie został ustawiony.") }
        }
    }
}

private suspend fun <T> safeResult(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }
