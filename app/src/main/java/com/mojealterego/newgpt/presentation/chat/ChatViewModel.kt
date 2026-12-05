package com.mojealterego.newgpt.presentation.chat

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojealterego.newgpt.data.local.SecureSettings
import com.mojealterego.newgpt.domain.model.Message
import com.mojealterego.newgpt.domain.repository.ChatInferenceException
import com.mojealterego.newgpt.domain.repository.ChatInputException
import com.mojealterego.newgpt.domain.usecase.ClearHistoryUseCase
import com.mojealterego.newgpt.domain.usecase.ObserveMessagesUseCase
import com.mojealterego.newgpt.domain.usecase.SendMessageUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
enum class ChatUiStatus { IDLE, LOADING, SUCCESS, EMPTY, ERROR }

object ChatUiStatusResolver {
    fun resolve(hasMessages: Boolean, isSending: Boolean, error: String?, succeeded: Boolean): ChatUiStatus =
        when {
            error != null -> ChatUiStatus.ERROR
            isSending -> ChatUiStatus.LOADING
            !hasMessages -> ChatUiStatus.EMPTY
            succeeded -> ChatUiStatus.SUCCESS
            else -> ChatUiStatus.IDLE
        }
}

data class ChatUiState(
    val messages: ImmutableList<Message> = persistentListOf(),
    val inputEnabled: Boolean = true,
    val error: String? = null,
    val status: ChatUiStatus = ChatUiStatus.EMPTY
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    observeMessages: ObserveMessagesUseCase,
    private val sendMessage: SendMessageUseCase,
    private val clearHistory: ClearHistoryUseCase,
    private val settings: SecureSettings
) : ViewModel() {
    companion object { const val CONVERSATION_ID = "default" }

    private val sending = MutableStateFlow(false)
    private val errorMessage = MutableStateFlow<String?>(null)
    private val lastSendSucceeded = MutableStateFlow(false)
    private val admissionLock = Any()

    private val messages = observeMessages(CONVERSATION_ID)
        .catch {
            errorMessage.value = "Nie można odczytać historii rozmowy."
            emit(emptyList())
        }

    val state: StateFlow<ChatUiState> =
        combine(messages, sending, errorMessage, lastSendSucceeded) { items, isSending, error, succeeded ->
            val status = ChatUiStatusResolver.resolve(
                hasMessages = items.isNotEmpty(),
                isSending = isSending,
                error = error,
                succeeded = succeeded
            )
            ChatUiState(
                messages = items.toImmutableList(),
                inputEnabled = status != ChatUiStatus.LOADING,
                error = error,
                status = status
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    fun send(text: String) {
        if (text.isBlank()) return
        synchronized(admissionLock) {
            if (!sending.compareAndSet(false, true)) return
            errorMessage.value = null
            lastSendSucceeded.value = false
        }
        viewModelScope.launch {
            try {
                try {
                    sendMessage(CONVERSATION_ID, text.trim(), settings.config.value)
                    lastSendSucceeded.value = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: ChatInputException) {
                    errorMessage.value = failure.message ?: "Nieprawidłowa wiadomość."
                } catch (failure: ChatInferenceException) {
                    errorMessage.value = failure.message ?: "Nie udało się wykonać inferencji."
                } catch (_: Exception) {
                    errorMessage.value = "Nie udało się wysłać wiadomości. Sprawdź konfigurację i spróbuj ponownie."
                }
            } finally {
                synchronized(admissionLock) { sending.value = false }
            }
        }
    }

    fun clear() {
        synchronized(admissionLock) {
            if (sending.value) return
            sending.value = true
            errorMessage.value = null
            lastSendSucceeded.value = false
        }
        viewModelScope.launch {
            try {
                clearHistory(CONVERSATION_ID)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorMessage.value = "Nie udało się wyczyścić historii rozmowy."
            } finally {
                synchronized(admissionLock) { sending.value = false }
            }
        }
    }
}
