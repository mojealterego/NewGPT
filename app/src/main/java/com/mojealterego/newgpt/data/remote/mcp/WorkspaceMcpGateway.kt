package com.mojealterego.newgpt.data.remote.mcp

import com.mojealterego.newgpt.data.local.SecureSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

sealed interface McpConnectionState {
    data object Idle : McpConnectionState
    data object Loading : McpConnectionState
    data class Success(
        val protocolVersion: String,
        val statefulSession: Boolean,
        val tools: List<McpToolDescriptor>
    ) : McpConnectionState
    data object Empty : McpConnectionState
    data class Error(val code: String, val message: String) : McpConnectionState
}

data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val rawDescriptor: JsonObject
)

@Singleton
class WorkspaceMcpGateway @Inject constructor(
    private val factory: WorkspaceMcpClientFactory,
    private val secureSettings: SecureSettings
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<McpConnectionState>(McpConnectionState.Idle)
    val state: StateFlow<McpConnectionState> = mutableState.asStateFlow()
    private var client: WorkspaceMcpClient? = null
    private var discoveredTools: Map<String, McpToolDescriptor> = emptyMap()

    suspend fun connect(endpoint: String): McpConnectionState = mutex.withLock {
        mutableState.value = McpConnectionState.Loading
        client = null
        discoveredTools = emptyMap()
        try {
            val candidate = factory.create(endpoint) {
                secureSettings.workspaceMcpAccessToken.value.ifBlank { null }
            }
            val server = candidate.initialize()
            val tools = candidate.listTools().map { descriptor ->
                val name = descriptor["name"]?.jsonPrimitive?.content
                    ?: throw McpProtocolException("MCP tool descriptor omitted its name.")
                require(name.length in 1..McpProtocol.MAX_TOOL_NAME_CHARS &&
                    name.none(Char::isISOControl)) { "MCP server returned an invalid tool name." }
                McpToolDescriptor(
                    name = name,
                    description = descriptor["description"]?.jsonPrimitive?.content.orEmpty()
                        .take(McpProtocol.MAX_TOOL_DESCRIPTION_CHARS),
                    inputSchema = descriptor["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
                    rawDescriptor = descriptor
                )
            }
            require(tools.map { it.name }.distinct().size == tools.size) {
                "MCP server returned duplicate tool names."
            }
            client = candidate
            discoveredTools = tools.associateBy { it.name }
            mutableState.value = if (tools.isEmpty()) McpConnectionState.Empty else
                McpConnectionState.Success(server.protocolVersion, server.statefulSession, tools)
        } catch (error: McpAuthenticationException) {
            mutableState.value = McpConnectionState.Error("AUTH_REQUIRED", error.message.orEmpty())
        } catch (error: McpSessionExpiredException) {
            mutableState.value = McpConnectionState.Error("SESSION_EXPIRED", error.message.orEmpty())
        } catch (error: McpTimeoutException) {
            mutableState.value = McpConnectionState.Error("TIMEOUT", error.message.orEmpty())
        } catch (error: IllegalArgumentException) {
            mutableState.value = McpConnectionState.Error("INVALID_CONFIGURATION", error.message.orEmpty())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.value = McpConnectionState.Error("CONNECTION_FAILED", "MCP connection failed.")
        }
        mutableState.value
    }

    /**
     * A discovered tool is never implicitly authorized. The UI/policy layer must
     * pass a fresh explicit approval for each invocation until per-tool policy
     * and risk annotations are independently verified.
     */
    suspend fun callTool(
        name: String,
        arguments: JsonObject,
        confirmationGranted: Boolean
    ): JsonObject = mutex.withLock {
        McpToolInvocationPolicy.requireAllowed(name, discoveredTools.keys, confirmationGranted)
        val active = client ?: throw McpProtocolException("MCP server is not connected.")
        active.callTool(name, arguments)
    }

    suspend fun disconnect() = mutex.withLock {
        client?.reset()
        client = null
        discoveredTools = emptyMap()
        mutableState.value = McpConnectionState.Idle
    }
}

/** Pure fail-closed authorization gate shared by the gateway and its tests. */
object McpToolInvocationPolicy {
    fun requireAllowed(name: String, discoveredNames: Set<String>, confirmationGranted: Boolean) {
        require(name in discoveredNames) { "MCP tool is not in the current discovered tool set." }
        require(confirmationGranted) { "Explicit user approval is required for MCP tool execution." }
    }
}
