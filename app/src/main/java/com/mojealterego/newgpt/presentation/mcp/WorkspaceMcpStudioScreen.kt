package com.mojealterego.newgpt.presentation.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mojealterego.newgpt.data.local.SecureSettings
import com.mojealterego.newgpt.data.remote.mcp.McpConnectionState
import com.mojealterego.newgpt.data.remote.mcp.WorkspaceMcpGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WorkspaceMcpStudioViewModel @Inject constructor(
    private val gateway: WorkspaceMcpGateway,
    private val secureSettings: SecureSettings
) : ViewModel() {
    val state = gateway.state

    fun saveBearerToken(token: String) {
        secureSettings.updateWorkspaceMcpAccessToken(token.trim())
    }

    fun clearBearerToken() {
        secureSettings.updateWorkspaceMcpAccessToken("")
    }

    fun connect(endpoint: String) {
        viewModelScope.launch { gateway.connect(endpoint.trim()) }
    }

    fun disconnect() {
        viewModelScope.launch { gateway.disconnect() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceMcpStudioScreen(
    onBack: () -> Unit,
    viewModel: WorkspaceMcpStudioViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var endpoint by rememberSaveable { mutableStateOf("") }
    var bearerToken by rememberSaveable { mutableStateOf("") }
    var credentialMessage by remember { mutableStateOf("") }
    var credentialError by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("NEWGPT · MCP STUDIO") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        Text("‹", style = MaterialTheme.typography.headlineMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("REMOTE MCP CONNECTION", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Text(
                    "Połącz NewGPT z zaufanym serwerem MCP przez HTTPS. Wykryte narzędzia pozostają nieaktywne do czasu jawnej zgody na wywołanie.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("HTTPS MCP endpoint") },
                    placeholder = { Text("https://workspace.example.com/mcp") },
                    singleLine = true
                )
            }
            item {
                OutlinedTextField(
                    value = bearerToken,
                    onValueChange = { bearerToken = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Bearer access token — tryb ręczny") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                Text(
                    "Wprowadź wyłącznie krótkotrwały access token. Nie wprowadzaj Google OAuth client secret ani refresh tokenu. Token jest przechowywany w szyfrowanych ustawieniach Androida. Pełny OAuth 2.1/PKCE pozostaje osobnym etapem.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        try {
                            viewModel.saveBearerToken(bearerToken)
                            bearerToken = ""
                            credentialMessage = "Token zapisany w szyfrowanych ustawieniach."
                            credentialError = false
                        } catch (error: IllegalArgumentException) {
                            credentialMessage = error.message ?: "Nieprawidłowy token."
                            credentialError = true
                        }
                    }) { Text("Zapisz token") }
                    OutlinedButton(onClick = {
                        viewModel.clearBearerToken()
                        bearerToken = ""
                        credentialMessage = "Token usunięty z ustawień aplikacji."
                        credentialError = false
                    }) { Text("Wyczyść token") }
                }
                if (credentialMessage.isNotBlank()) {
                    Text(
                        credentialMessage,
                        color = if (credentialError) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = endpoint.isNotBlank() && state !is McpConnectionState.Loading,
                        onClick = { viewModel.connect(endpoint) }
                    ) { Text("Połącz i wykryj narzędzia") }
                    OutlinedButton(
                        enabled = state !is McpConnectionState.Idle && state !is McpConnectionState.Loading,
                        onClick = { viewModel.disconnect() }
                    ) { Text("Rozłącz") }
                }
            }
            when (val current = state) {
                McpConnectionState.Idle -> item {
                    Text("Stan: rozłączono", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                McpConnectionState.Loading -> item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text("Nawiązywanie sesji MCP i pobieranie katalogu narzędzi…")
                    }
                }
                McpConnectionState.Empty -> item {
                    Text("Połączenie działa, ale serwer nie udostępnił narzędzi.")
                }
                is McpConnectionState.Error -> item {
                    Text("Błąd [${current.code}]: ${current.message}", color = MaterialTheme.colorScheme.error)
                }
                is McpConnectionState.Success -> {
                    item {
                        Text(
                            "Połączono · MCP ${current.protocolVersion} · sesja stanowa: ${current.statefulSession}",
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Wykryto ${current.tools.size} narzędzi. Katalog jest informacyjny; samo wykrycie nie nadaje uprawnień.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    items(current.tools, key = { it.name }) { tool ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        ) {
                            Text(tool.name, style = MaterialTheme.typography.titleSmall)
                            if (tool.description.isNotBlank()) {
                                Text(tool.description, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text("Wykryto · brak automatycznego uprawnienia",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
        }
    }
}
