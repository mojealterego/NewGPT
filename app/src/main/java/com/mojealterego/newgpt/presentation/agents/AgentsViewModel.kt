package com.mojealterego.newgpt.presentation.agents

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojealterego.newgpt.data.local.SecureSettings
import com.mojealterego.newgpt.domain.agent.AgentDefinition
import com.mojealterego.newgpt.domain.agent.AgentRepository
import com.mojealterego.newgpt.domain.agent.AgentRuntime
import com.mojealterego.newgpt.domain.agent.AgentNodeStatus
import com.mojealterego.newgpt.domain.agent.ExecutionReport
import com.mojealterego.newgpt.domain.model.Message
import com.mojealterego.newgpt.domain.repository.ChatRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class AgentOperationStatus { IDLE, LOADING, SUCCESS, EMPTY, ERROR, CANCELLED }

data class AgentOperationUiState(
    val status: AgentOperationStatus = AgentOperationStatus.IDLE,
    val message: String? = null,
    val report: ExecutionReport? = null
)

data class AgentsUiState(
    val agents: List<AgentDefinition> = emptyList(),
    val selectedAgentId: String = "coordinator",
    val messages: List<Message> = emptyList(),
    val inputEnabled: Boolean = true,
    val operation: AgentOperationUiState = AgentOperationUiState()
) {
    val selectedAgent: AgentDefinition?
        get() = agents.firstOrNull { it.id == selectedAgentId }
}

@HiltViewModel
class AgentsViewModel @Inject constructor(
    private val agentRepository: AgentRepository,
    private val agentRuntime: AgentRuntime,
    private val chatRepository: ChatRepository,
    private val settings: SecureSettings
) : ViewModel() {
    private val selected = MutableStateFlow("coordinator")
    private val sending = MutableStateFlow(false)
    private val operation = MutableStateFlow(AgentOperationUiState())
    private var runningJob: Job? = null

    private val messages = selected.flatMapLatest { id ->
        if (id.isBlank()) flowOf(emptyList()) else chatRepository.observeMessages("agent:$id")
    }

    val state: StateFlow<AgentsUiState> = combine(
        agentRepository.agents, selected, messages, sending, operation
    ) { list, id, items, busy, operationUi ->
        val actualId = if (list.any { it.id == id }) id else list.firstOrNull()?.id.orEmpty()
        AgentsUiState(list, actualId, items, !busy, operationUi)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AgentsUiState())

    fun selectAgent(id: String) {
        selected.value = id
        operation.value = AgentOperationUiState()
    }

    fun send(text: String) {
        if (text.isBlank() || sending.value) return
        val agentId = state.value.selectedAgentId
        if (agentId.isBlank()) {
            operation.value = AgentOperationUiState(AgentOperationStatus.EMPTY, "Wybierz agenta.")
            return
        }
        runningJob = viewModelScope.launch {
            sending.value = true
            operation.value = AgentOperationUiState(AgentOperationStatus.LOADING, "Agent wykonuje zadanie.")
            try {
                val result = agentRuntime.run(agentId, "agent:$agentId", text.trim(), settings.config.value)
                operation.value = if (result.response.isBlank()) {
                    AgentOperationUiState(AgentOperationStatus.EMPTY, "Agent zwrócił pustą odpowiedź.")
                } else {
                    AgentOperationUiState(AgentOperationStatus.SUCCESS, "Agent zakończył zadanie.")
                }
            } catch (cancelled: CancellationException) {
                operation.value = AgentOperationUiState(AgentOperationStatus.CANCELLED, "Operacja została anulowana.")
                throw cancelled
            } catch (_: Exception) {
                operation.value = AgentOperationUiState(AgentOperationStatus.ERROR, "Nie udało się wykonać zadania. Sprawdź konfigurację i spróbuj ponownie.")
            } finally {
                sending.value = false
                runningJob = null
            }
        }
    }

    fun runHandoffPipeline(text: String) {
        if (text.isBlank() || sending.value) return
        val root = state.value.selectedAgent
        if (root == null) {
            operation.value = AgentOperationUiState(AgentOperationStatus.EMPTY, "Wybierz agenta startowego.")
            return
        }
        runningJob = viewModelScope.launch {
            sending.value = true
            operation.value = AgentOperationUiState(AgentOperationStatus.LOADING, "Uruchomiono pipeline agentów.")
            try {
                val report = agentRuntime.runPipeline(
                    listOf(root.id),
                    "agent:${root.id}",
                    text.trim(),
                    settings.config.value
                )
                val succeeded = report.results.count { it.status == AgentNodeStatus.SUCCEEDED }
                val failed = report.results.size - succeeded
                operation.value = when {
                    report.results.isEmpty() -> AgentOperationUiState(
                        AgentOperationStatus.EMPTY, "Pipeline nie zawiera węzłów.", report
                    )
                    report.success -> AgentOperationUiState(
                        AgentOperationStatus.SUCCESS,
                        "Pipeline zakończony: $succeeded/${report.results.size} agentów.",
                        report
                    )
                    else -> AgentOperationUiState(
                        AgentOperationStatus.ERROR,
                        "Pipeline zakończony z błędami: $succeeded sukcesów, $failed nieukończonych.",
                        report
                    )
                }
            } catch (cancelled: CancellationException) {
                operation.value = AgentOperationUiState(AgentOperationStatus.CANCELLED, "Pipeline został anulowany.")
                throw cancelled
            } catch (_: Exception) {
                operation.value = AgentOperationUiState(AgentOperationStatus.ERROR, "Nie udało się uruchomić pipeline. Sprawdź definicje handoff i konfigurację.")
            } finally {
                sending.value = false
                runningJob = null
            }
        }
    }

    fun stop() { runningJob?.cancel() }

    fun clear() {
        val id = state.value.selectedAgentId
        if (id.isBlank() || sending.value) return
        viewModelScope.launch {
            try {
                chatRepository.clearHistory("agent:$id")
                operation.value = AgentOperationUiState(AgentOperationStatus.SUCCESS, "Historia agenta została wyczyszczona.")
            } catch (_: Exception) {
                operation.value = AgentOperationUiState(AgentOperationStatus.ERROR, "Nie udało się wyczyścić historii.")
            }
        }
    }
}
