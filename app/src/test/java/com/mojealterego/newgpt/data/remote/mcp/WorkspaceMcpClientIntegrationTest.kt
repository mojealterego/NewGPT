package com.mojealterego.newgpt.data.remote.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceMcpClientIntegrationTest {
    @Test
    fun initializesDiscoversAndInvokesToolOverStreamableHttp() = runBlocking {
        var requestIndex = 0
        val engine = MockEngine { request ->
            val current = requestIndex++
            if (current >= 2) {
                assertEquals("fixture-session", request.headers["Mcp-Session-Id"])
                assertEquals("Bearer fixture-token", request.headers[HttpHeaders.Authorization])
            }
            when (current) {
                0 -> respond(
                    content = """event: message
data: {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}}

event: message
data: {"jsonrpc":"2.0","id":999,"result":{"ignored":true}}

""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(
                        HttpHeaders.ContentType, "text/event-stream",
                        "Mcp-Session-Id", "fixture-session"
                    )
                )
                1 -> respond("", status = HttpStatusCode.Accepted)
                2 -> respond(
                    content = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search","description":"Search records","inputSchema":{"type":"object","properties":{}}}]}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                3 -> respond(
                    content = """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"found"}]}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected MCP request.")
            }
        }
        val http = HttpClient(engine)
        try {
            val client = WorkspaceMcpClient(
                http = http,
                endpoint = "https://workspace.example.com/mcp"
            ) { "fixture-token" }

            val server = client.initialize()
            assertEquals("2025-11-25", server.protocolVersion)
            assertTrue(server.statefulSession)

            val tools = client.listTools()
            assertEquals(1, tools.size)
            assertEquals("search", tools.single()["name"].toString().trim('"'))

            val result = client.callTool("search", buildJsonObject {})
            assertTrue(result.toString().contains("found"))
            assertEquals(4, requestIndex)
        } finally {
            http.close()
        }
    }


    @Test
    fun rejectsOversizedChunkedResponseBeforeFullMaterialization() = runBlocking {
        val oversized = "x".repeat(McpProtocol.MAX_RESPONSE_BYTES + 1)
        val engine = MockEngine {
            respond(
                content = ByteReadChannel(oversized),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val http = HttpClient(engine)
        try {
            val client = WorkspaceMcpClient(
                http = http,
                endpoint = "https://workspace.example.com/mcp"
            ) { null }
            val error = runCatching { client.initialize() }.exceptionOrNull()
            assertTrue(error is McpProtocolException)
        } finally {
            http.close()
        }
    }



    @Test
    fun rejectsResponseIdWithDifferentJsonType() = runBlocking {
        val engine = MockEngine {
            respond(
                """{"jsonrpc":"2.0","id":"1","result":{"protocolVersion":"2025-11-25","capabilities":{},"serverInfo":{"name":"fixture","version":"1"}}}""",
                status = HttpStatusCode.OK
            )
        }
        val http = HttpClient(engine)
        try {
            val client = WorkspaceMcpClient(
                http = http,
                endpoint = "https://workspace.example.com/mcp"
            ) { null }
            val error = runCatching { client.initialize() }.exceptionOrNull()
            assertTrue(error is McpProtocolException)
        } finally {
            http.close()
        }
    }

    @Test
    fun expiresSessionOnServerNotFoundAndRequiresReinitialization() = runBlocking {
        var requestIndex = 0
        val engine = MockEngine {
            when (requestIndex++) {
                0 -> respond(
                    """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{},"serverInfo":{"name":"fixture","version":"1"}}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf("Mcp-Session-Id", "expired-session")
                )
                1 -> respond("", status = HttpStatusCode.Accepted)
                else -> respond("", status = HttpStatusCode.NotFound)
            }
        }
        val http = HttpClient(engine)
        try {
            val client = WorkspaceMcpClient(
                http = http,
                endpoint = "https://workspace.example.com/mcp"
            ) { null }
            client.initialize()
            val error = runCatching { client.listTools() }.exceptionOrNull()
            assertTrue(error is McpSessionExpiredException)
            val secondError = runCatching { client.listTools() }.exceptionOrNull()
            assertTrue(secondError is McpProtocolException)
        } finally {
            http.close()
        }
    }

    @Test
    fun mapsUnauthorizedServerResponseToAuthenticationFailure() = runBlocking {
        val engine = MockEngine {
            respond("unauthorized", status = HttpStatusCode.Unauthorized)
        }
        val http = HttpClient(engine)
        try {
            val client = WorkspaceMcpClient(
                http = http,
                endpoint = "https://workspace.example.com/mcp"
            ) { null }
            val error = runCatching { client.initialize() }.exceptionOrNull()
            assertTrue(error is McpAuthenticationException)
        } finally {
            http.close()
        }
    }
}
