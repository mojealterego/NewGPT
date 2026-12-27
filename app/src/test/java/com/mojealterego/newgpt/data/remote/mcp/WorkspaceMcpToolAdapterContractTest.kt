package com.mojealterego.newgpt.data.remote.mcp

import org.junit.Assert.assertEquals
import com.mojealterego.newgpt.domain.agent.AgentToolCatalog
import com.mojealterego.newgpt.domain.cognitive.PolicyEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkspaceMcpToolAdapterContractTest {
    @Test
    fun decodesOnlyStrictToolNameAndJsonObjectArguments() {
        val decoded = WorkspaceMcpInvocationCodec.decode(
            mapOf("tool_name" to "search_gmail_messages", "arguments_json" to """{"query":"is:unread"}""")
        )
        assertEquals("search_gmail_messages", decoded.toolName)
        assertEquals("is:unread", decoded.arguments["query"]?.toString()?.trim('"'))
    }

    @Test
    fun rejectsUnknownFieldsInvalidJsonAndOversizedArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceMcpInvocationCodec.decode(
                mapOf("tool_name" to "search", "arguments_json" to "{}", "unexpected" to "x")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceMcpInvocationCodec.decode(
                mapOf("tool_name" to "search", "arguments_json" to "[]")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceMcpInvocationCodec.decode(
                mapOf(
                    "tool_name" to "search",
                    "arguments_json" to "{\"payload\":\"" + "x".repeat(McpProtocol.MAX_AGENT_ARGUMENT_BYTES) + "\"}"
                )
            )
        }
    }

    @Test
    fun workspaceMcpCapabilityCannotRunWithoutExplicitApproval() {
        val tool = AgentToolCatalog.find("workspace-mcp")!!
        val denied = PolicyEngine().evaluate(tool)
        assertFalse(denied.allowed)
        assertTrue(denied.requiresApproval)
        assertTrue(PolicyEngine().evaluate(tool, explicitApproval = true).allowed)
    }
}
