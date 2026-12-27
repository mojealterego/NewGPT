package com.mojealterego.newgpt.data.remote.mcp

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceMcpClientContractTest {
    @Test
    fun acceptsOnlyHttpsDnsEndpoints() {
        assertEquals(
            "https://workspace.example.com/mcp",
            McpEndpointValidator.normalize("https://workspace.example.com/mcp/")
        )
        assertFalse(runCatching {
            McpEndpointValidator.normalize("http://workspace.example.com/mcp")
        }.isSuccess)
        assertFalse(runCatching {
            McpEndpointValidator.normalize("https://user:pass@workspace.example.com/mcp")
        }.isSuccess)
        assertFalse(runCatching {
            McpEndpointValidator.normalize("https://127.0.0.1/mcp")
        }.isSuccess)
        assertFalse(runCatching {
            McpEndpointValidator.normalize("https://workspace.example.com/mcp?token=secret")
        }.isSuccess)
    }

    @Test
    fun decodesJsonAndLastSseDataEvent() {
        val direct = McpSseDecoder.decode("""{"jsonrpc":"2.0","id":1,"result":{}}""")
        assertEquals("2.0", direct["jsonrpc"]?.toString()?.trim('"'))
        val sse = McpSseDecoder.decode(
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"ok\":true}}\n\n"
        )
        assertTrue(sse["result"].toString().contains("ok"))
    }

    @Test
    fun rejectsMalformedOrMissingSseData() {
        assertThrows(McpProtocolException::class.java) {
            McpSseDecoder.decode("event: message\n: keepalive\n\n")
        }
        assertThrows(McpProtocolException::class.java) {
            McpSseDecoder.decode("data: not-json\n\n")
        }
    }

    @Test
    fun requiresExplicitApprovalAndDiscoveredToolName() {
        assertThrows(IllegalArgumentException::class.java) {
            McpToolInvocationPolicy.requireAllowed("send_email", setOf("search_mail"), true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpToolInvocationPolicy.requireAllowed("search_mail", setOf("search_mail"), false)
        }
        McpToolInvocationPolicy.requireAllowed("search_mail", setOf("search_mail"), true)
    }

    @Test
    fun enforcesProtocolBounds() {
        assertTrue(McpProtocol.MAX_TOOLS <= 512)
        assertTrue(McpProtocol.MAX_RESPONSE_BYTES <= 2 * 1024 * 1024)
        assertThrows(IllegalArgumentException::class.java) {
            McpEndpointValidator.normalize("x".repeat(2_049))
        }
    }
}
