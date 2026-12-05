package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentTool
import javax.inject.Inject
import javax.inject.Singleton

data class CapabilityRequest(
    val requestId: String,
    val toolId: String,
    val arguments: Map<String, String> = emptyMap(),
    val userApproved: Boolean = false,
    val trustedContext: Boolean = false
)

data class CapabilityResult(
    val requestId: String,
    val status: CapabilityStatus,
    val message: String
)

enum class CapabilityStatus { ALLOWED, APPROVAL_REQUIRED, DENIED }

@Singleton
class CapabilityBroker @Inject constructor(
    private val guard: ToolCallGuard
) {
    fun authorize(request: CapabilityRequest): CapabilityResult {
        if (request.requestId.length !in 1..MAX_REQUEST_ID_CHARS ||
            request.requestId.any { it.isISOControl() } ||
            request.requestId.any { Character.isSurrogate(it) &&
                !(Character.isHighSurrogate(it) && request.requestId.indexOf(it) + 1 < request.requestId.length &&
                    Character.isLowSurrogate(request.requestId[request.requestId.indexOf(it) + 1])) }) {
            return CapabilityResult("invalid-request", CapabilityStatus.DENIED, "Capability request ID is invalid")
        }
        if (request.toolId.length !in 1..MAX_TOOL_ID_CHARS ||
            !request.toolId.matches(TOOL_ID_PATTERN)) {
            return CapabilityResult(request.requestId, CapabilityStatus.DENIED, "Invalid capability ID")
        }
        val tool = AgentToolCatalogBridge.find(request.toolId)
            ?: return CapabilityResult(request.requestId, CapabilityStatus.DENIED, "Unknown capability")

        val decision = guard.check(tool, request.userApproved, request.trustedContext)
        return when {
            decision.allowed -> CapabilityResult(request.requestId, CapabilityStatus.ALLOWED, decision.reason)
            decision.requiresApproval -> CapabilityResult(request.requestId, CapabilityStatus.APPROVAL_REQUIRED, decision.reason)
            else -> CapabilityResult(request.requestId, CapabilityStatus.DENIED, decision.reason)
        }
    }
}

private const val MAX_REQUEST_ID_CHARS = 128
private const val MAX_TOOL_ID_CHARS = 128
private val TOOL_ID_PATTERN = Regex("[a-z0-9][a-z0-9._:-]{0,127}")

private object AgentToolCatalogBridge {
    fun find(id: String): AgentTool? =
        com.mojealterego.newgpt.domain.agent.AgentToolCatalog.find(id)
}
