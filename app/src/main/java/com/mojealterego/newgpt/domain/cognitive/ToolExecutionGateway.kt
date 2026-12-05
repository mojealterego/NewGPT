package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentTool
import com.mojealterego.newgpt.domain.agent.AgentToolCatalog
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class ToolExecutionRequest(
    val executionId: String = UUID.randomUUID().toString(),
    val actor: String,
    val tool: AgentTool,
    val arguments: Map<String, String>,
    val explicitApproval: Boolean = false,
    val trustedContext: Boolean = false
)

data class ToolExecutionResult(
    val executionId: String,
    val status: CapabilityStatus,
    val output: String = "",
    val reason: String
)

interface ToolAdapter {
    val toolId: String
    suspend fun execute(arguments: Map<String, String>): String
}

@Singleton
class ToolExecutionGateway @Inject constructor(
    private val broker: CapabilityBroker,
    private val audit: ExecutionAudit
) {
    private val adapters = LinkedHashMap<String, ToolAdapter>()

    companion object {
        const val MAX_TOOL_OUTPUT_BYTES = 262_144
        const val MAX_ARGUMENT_BYTES = 65_536
        const val MAX_ARGUMENT_COUNT = 32
        const val MAX_ARGUMENT_KEY_CHARS = 128
        const val MAX_ARGUMENT_VALUE_CHARS = 16_384
        const val MAX_ACTOR_CHARS = 128
        const val MAX_REQUEST_ID_CHARS = 128
        private val REQUEST_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private const val MAX_TOOL_ID_CHARS = 128
        const val MAX_REGISTERED_ADAPTERS = 256
        private val TOOL_ID_PATTERN = Regex("[a-z0-9][a-z0-9._:-]{0,127}")
    }

    @Synchronized
    fun register(adapter: ToolAdapter) {
        require(adapter.toolId.length <= MAX_TOOL_ID_CHARS &&
            adapter.toolId.matches(TOOL_ID_PATTERN) &&
            AgentToolCatalog.find(adapter.toolId) != null) {
            "Tool adapter ID is invalid or not present in the approved catalog."
        }
        val existing = adapters[adapter.toolId]
        require(existing == null || existing === adapter) {
            "A tool adapter is already registered for this capability."
        }
        require(existing != null || adapters.size < MAX_REGISTERED_ADAPTERS) {
            "Tool adapter registry reached its capacity."
        }
        adapters[adapter.toolId] = adapter
    }

    private fun isBoundedRequest(request: ToolExecutionRequest): Boolean {
        if (request.executionId.length > MAX_REQUEST_ID_CHARS ||
            !request.executionId.matches(REQUEST_ID_PATTERN)) return false
        if (request.tool.id.length > MAX_TOOL_ID_CHARS ||
            !request.tool.id.matches(TOOL_ID_PATTERN)) return false
        if (request.actor.length !in 1..MAX_ACTOR_CHARS ||
            request.actor.any { it.isISOControl() }) return false
        if (request.arguments.size > MAX_ARGUMENT_COUNT) return false
        var totalBytes = 0L
        for ((key, value) in request.arguments) {
            if (key.isEmpty() || key.length > MAX_ARGUMENT_KEY_CHARS ||
                value.length > MAX_ARGUMENT_VALUE_CHARS) return false
            val keyBytes = com.mojealterego.newgpt.domain.util.Utf8ByteLength
                .countUpTo(key, MAX_ARGUMENT_BYTES.toLong()) ?: return false
            val valueBytes = com.mojealterego.newgpt.domain.util.Utf8ByteLength
                .countUpTo(value, MAX_ARGUMENT_BYTES.toLong()) ?: return false
            totalBytes += keyBytes + valueBytes
            if (totalBytes > MAX_ARGUMENT_BYTES) return false
        }
        return true
    }

    suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult {
        if (!isBoundedRequest(request)) {
            return ToolExecutionResult("invalid-request", CapabilityStatus.DENIED,
                reason = "Tool request exceeded the gateway input limits.")
        }
        val authorization = broker.authorize(
            CapabilityRequest(
                requestId = request.executionId,
                toolId = request.tool.id,
                arguments = request.arguments,
                userApproved = request.explicitApproval,
                trustedContext = request.trustedContext
            )
        )
        audit.record(AuditEvent(
            executionId = request.executionId, actor = request.actor,
            action = "authorize_tool", capability = request.tool.id,
            decision = authorization.status.name, detail = authorization.message
        ))
        if (authorization.status != CapabilityStatus.ALLOWED) {
            return ToolExecutionResult(request.executionId, authorization.status,
                reason = authorization.message)
        }
        val adapter = synchronized(this) { adapters[request.tool.id] }
            ?: return ToolExecutionResult(request.executionId, CapabilityStatus.DENIED,
                reason = "No adapter registered.")
        try {
            val output = adapter.execute(request.arguments)
            require(
                com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                    output, MAX_TOOL_OUTPUT_BYTES.toLong()
                ) != null
            ) { "Tool output exceeded the gateway limit." }
            audit.record(AuditEvent(
                executionId = request.executionId, actor = request.actor,
                action = "tool_completed", capability = request.tool.id, decision = "SUCCEEDED"
            ))
            ToolExecutionResult(request.executionId, CapabilityStatus.ALLOWED, output, "executed")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Exception messages often contain credentials, request URLs, or user payloads.
            // Keep the audit and UI failure contract deliberately content-free.
            audit.record(AuditEvent(
                executionId = request.executionId, actor = request.actor,
                action = "tool_failed", capability = request.tool.id, decision = "FAILED",
                detail = "Adapter failure or output rejected."
            ))
            ToolExecutionResult(request.executionId, CapabilityStatus.DENIED,
                reason = "Tool execution failed or returned oversized output.")
        }
    }
}
