package com.mojealterego.newgpt.data.remote.mcp

import com.mojealterego.newgpt.domain.cognitive.ToolAdapter
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject
import javax.inject.Singleton

data class WorkspaceMcpInvocation(
    val toolName: String,
    val arguments: JsonObject
)

/** Strict bridge from NewGPT's bounded string-map tool contract to MCP JSON arguments. */
object WorkspaceMcpInvocationCodec {
    private val json = Json { ignoreUnknownKeys = false; isLenient = false }

    fun decode(values: Map<String, String>): WorkspaceMcpInvocation {
        require(values.keys == setOf("tool_name", "arguments_json")) {
            "Workspace MCP invocation requires exactly tool_name and arguments_json."
        }
        val name = values["tool_name"].orEmpty()
        require(name.length in 1..McpProtocol.MAX_TOOL_NAME_CHARS &&
            name.none(Char::isISOControl)) { "Workspace MCP tool name is invalid." }
        val rawArguments = values["arguments_json"].orEmpty()
        require(
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                rawArguments, McpProtocol.MAX_AGENT_ARGUMENT_BYTES.toLong()
            ) != null
        ) { "Workspace MCP arguments exceed the agent bridge limit." }
        val parsed = try {
            json.parseToJsonElement(rawArguments).jsonObject
        } catch (_: SerializationException) {
            throw IllegalArgumentException("Workspace MCP arguments must be a JSON object.")
        } catch (_: IllegalStateException) {
            throw IllegalArgumentException("Workspace MCP arguments must be a JSON object.")
        }
        return WorkspaceMcpInvocation(name, parsed)
    }
}

/**
 * Registered only through ToolExecutionGateway. That gateway enforces the
 * CONNECTED_APPS approval policy before this adapter is invoked.
 */
@Singleton
class WorkspaceMcpToolAdapter @Inject constructor(
    private val gateway: WorkspaceMcpGateway
) : ToolAdapter {
    override val toolId: String = "workspace-mcp"

    override suspend fun execute(arguments: Map<String, String>): String {
        val invocation = WorkspaceMcpInvocationCodec.decode(arguments)
        return gateway.callTool(
            name = invocation.toolName,
            arguments = invocation.arguments,
            confirmationGranted = true
        ).toString()
    }
}
