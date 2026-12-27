package com.mojealterego.newgpt.data.remote.mcp

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readUTF8Line
import java.io.ByteArrayOutputStream
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.util.concurrent.atomic.AtomicLong

/**
 * Streamable HTTP MCP client for trusted remote MCP servers.
 *
 * The client intentionally does not persist credentials. The caller must provide
 * a short-lived access token from the platform's secure credential boundary.
 * Calls are serialized because MCP session IDs and protocol negotiation are stateful.
 */
class WorkspaceMcpClient(
    private val http: HttpClient,
    endpoint: String,
    private val accessToken: suspend () -> String?
) {
    private val endpoint = McpEndpointValidator.normalize(endpoint)
    private val mutex = Mutex()
    private val requestIds = AtomicLong(0)
    private val json = Json { ignoreUnknownKeys = true; isLenient = false }
    private var sessionId: String? = null
    private var protocolVersion: String? = null
    private var initialized = false

    suspend fun initialize(): McpServerInfo = mutex.withLock {
        if (initialized) return@withLock McpServerInfo(protocolVersion.orEmpty(), sessionId != null)
        val response = send(
            method = "initialize",
            params = buildJsonObject {
                put("protocolVersion", McpProtocol.VERSION)
                put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject {
                    put("name", "NewGPT-Android")
                    put("version", "1.0.0")
                })
            },
            allowBeforeInitialization = true
        )
        val result = response.resultOrThrow("initialize")
        val negotiated = result.jsonObject["protocolVersion"]?.jsonPrimitive?.content
            ?: throw McpProtocolException("MCP initialize response omitted protocolVersion.")
        if (negotiated !in McpProtocol.SUPPORTED_VERSIONS) {
            throw McpProtocolException("MCP server selected an unsupported protocol version.")
        }
        protocolVersion = negotiated
        notifyInitialized()
        initialized = true
        McpServerInfo(negotiated, sessionId != null)
    }

    suspend fun listTools(): List<JsonObject> = mutex.withLock {
        ensureInitialized()
        val result = send("tools/list", buildJsonObject {}).resultOrThrow("tools/list")
        val tools = result.jsonObject["tools"] as? JsonArray
            ?: throw McpProtocolException("MCP tools/list response has no tools array.")
        if (tools.size > McpProtocol.MAX_TOOLS) {
            throw McpProtocolException("MCP server exceeded the tool catalog limit.")
        }
        tools.map {
            it as? JsonObject ?: throw McpProtocolException("MCP tool descriptor is not an object.")
        }
    }

    suspend fun callTool(name: String, arguments: JsonObject): JsonObject = mutex.withLock {
        ensureInitialized()
        require(name.length in 1..McpProtocol.MAX_TOOL_NAME_CHARS &&
            name.none(Char::isISOControl)) { "Invalid MCP tool name." }
        val payload = json.encodeToString(JsonObject.serializer(), arguments)
        require(payload.toByteArray(Charsets.UTF_8).size <= McpProtocol.MAX_ARGUMENT_BYTES) {
            "MCP tool arguments exceed the configured limit."
        }
        val result = send(
            "tools/call",
            buildJsonObject {
                put("name", name)
                put("arguments", arguments)
            }
        ).resultOrThrow("tools/call")
        if (result is JsonObject && result["isError"]?.jsonPrimitive?.content == "true") {
            throw McpProtocolException("MCP tool reported an execution error.")
        }
        result as? JsonObject ?: throw McpProtocolException("MCP tool result is not an object.")
    }

    suspend fun reset() = mutex.withLock {
        sessionId = null
        protocolVersion = null
        initialized = false
    }

    private suspend fun ensureInitialized() {
        if (!initialized) throw McpProtocolException("MCP client is not initialized.")
    }

    private suspend fun notifyInitialized() {
        post(buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/initialized")
        }, expectJsonResponse = false)
    }

    private suspend fun send(
        method: String,
        params: JsonObject,
        allowBeforeInitialization: Boolean = false
    ): JsonObject {
        if (!allowBeforeInitialization) ensureInitialized()
        val requestId = requestIds.incrementAndGet()
        val request = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", requestId)
            put("method", method)
            put("params", params)
        }
        return post(request, expectJsonResponse = true)
    }

    private suspend fun post(request: JsonObject, expectJsonResponse: Boolean): JsonObject {
        return try {
            withTimeout(McpProtocol.REQUEST_TIMEOUT_MS) {
                postWithinTimeout(request, expectJsonResponse)
            }
        } catch (_: TimeoutCancellationException) {
            throw McpTimeoutException("MCP request timed out.")
        }
    }

    private suspend fun postWithinTimeout(request: JsonObject, expectJsonResponse: Boolean): JsonObject {
        val token = accessToken()?.trim().orEmpty()
        if (token.isNotEmpty()) {
            require(token.length <= McpProtocol.MAX_TOKEN_CHARS && token.none(Char::isISOControl)) {
                "MCP access token is invalid."
            }
        }
        val response = http.post(endpoint) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            header("MCP-Protocol-Version", protocolVersion ?: McpProtocol.VERSION)
            sessionId?.let { header("Mcp-Session-Id", it) }
            if (token.isNotEmpty()) header(HttpHeaders.Authorization, "Bearer $token")
            setBody(json.encodeToString(JsonObject.serializer(), request))
        }
        if (response.status.value == 401 || response.status.value == 403) {
            response.bodyAsChannel().cancel()
            throw McpAuthenticationException("MCP server requires authorization or denied access.")
        }
        if (response.status.value == 404 && sessionId != null) {
            sessionId = null
            initialized = false
            response.bodyAsChannel().cancel()
            throw McpSessionExpiredException("MCP session expired; initialize again.")
        }
        if (response.status.value !in 200..299) {
            response.bodyAsChannel().cancel()
            throw McpProtocolException("MCP server returned HTTP ${response.status.value}.")
        }
        response.headers["Mcp-Session-Id"]?.let { candidate ->
            if (candidate.length <= McpProtocol.MAX_SESSION_ID_CHARS &&
                candidate.none(Char::isISOControl)) sessionId = candidate
        }
        response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { length ->
            if (length > McpProtocol.MAX_RESPONSE_BYTES) {
                response.bodyAsChannel().cancel()
                throw McpProtocolException("MCP response exceeded the configured limit.")
            }
        }
        if (!expectJsonResponse) {
            response.bodyAsChannel().cancel()
            return buildJsonObject {}
        }
        val expectedId = request["id"]?.jsonPrimitive?.content
            ?: throw McpProtocolException("MCP request omitted its JSON-RPC ID.")
        val body = readBodyBounded(response, expectedId)
        val message = McpSseDecoder.decode(body, json)
        if (message["jsonrpc"]?.jsonPrimitive?.content != "2.0") {
            throw McpProtocolException("MCP server returned an unsupported JSON-RPC version.")
        }
        val responseId = request["id"]?.jsonPrimitive?.content
        val actualId = message["id"]?.jsonPrimitive?.content
        if (responseId != actualId) throw McpProtocolException("MCP response ID mismatch.")
        return message
    }

    /**
     * Reads in fixed chunks and refuses the first byte beyond the limit.
     * This keeps chunked/SSE responses bounded before full materialization.
     */
    private suspend fun readBodyBounded(
        response: io.ktor.client.statement.HttpResponse,
        expectedId: String
    ): String {
        val channel = response.bodyAsChannel()
        val isSse = response.headers[HttpHeaders.ContentType]
            ?.startsWith("text/event-stream", ignoreCase = true) == true
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(McpProtocol.READ_BUFFER_BYTES)
        var total = 0
        try {
            if (isSse) {
                val dataLines = mutableListOf<String>()
                while (true) {
                    val line = channel.readUTF8Line(McpProtocol.MAX_SSE_LINE_CHARS) ?: break
                    total += line.toByteArray(Charsets.UTF_8).size + 1
                    if (total > McpProtocol.MAX_RESPONSE_BYTES) {
                        throw McpProtocolException("MCP SSE response exceeded the configured limit.")
                    }
                    if (line.isEmpty()) {
                        if (dataLines.isNotEmpty()) {
                            val payload = dataLines.joinToString("\n")
                            dataLines.clear()
                            val candidate = runCatching { json.parseToJsonElement(payload).jsonObject }
                                .getOrNull()
                            if (candidate?.get("id")?.jsonPrimitive?.content == expectedId) {
                                return payload
                            }
                        }
                    } else if (line.startsWith("data:")) {
                        dataLines += line.removePrefix("data:").removePrefix(" ")
                    }
                }
                throw McpProtocolException("MCP SSE stream ended before the matching response.")
            }
            while (true) {
                val count = channel.readAvailable(buffer, 0, buffer.size)
                if (count < 0) break
                if (count == 0) continue
                total += count
                if (total > McpProtocol.MAX_RESPONSE_BYTES) {
                    throw McpProtocolException("MCP response exceeded the configured limit.")
                }
                output.write(buffer, 0, count)
            }
            return output.toByteArray().toString(Charsets.UTF_8)
        } finally {
            channel.cancel()
        }
    }
}

data class McpServerInfo(val protocolVersion: String, val statefulSession: Boolean)

open class McpProtocolException(message: String) : IllegalStateException(message)
class McpAuthenticationException(message: String) : McpProtocolException(message)
class McpSessionExpiredException(message: String) : McpProtocolException(message)
class McpTimeoutException(message: String) : McpProtocolException(message)

object McpProtocol {
    const val VERSION = "2025-11-25"
    val SUPPORTED_VERSIONS = setOf("2025-11-25", "2025-06-18")
    const val MAX_TOOLS = 512
    const val REQUEST_TIMEOUT_MS = 30_000L
    const val MAX_TOOL_NAME_CHARS = 128
    const val MAX_TOOL_DESCRIPTION_CHARS = 2_048
    const val MAX_ARGUMENT_BYTES = 64 * 1024
    const val MAX_AGENT_ARGUMENT_BYTES = 16 * 1024
    const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    const val READ_BUFFER_BYTES = 8 * 1024
    const val MAX_SSE_LINE_CHARS = 2 * 1024 * 1024
    const val MAX_TOKEN_CHARS = 8_192
    const val MAX_SESSION_ID_CHARS = 512
}

object McpEndpointValidator {
    fun normalize(raw: String): String {
        require(raw.length in 1..2_048 && raw.none(Char::isISOControl)) {
            "MCP endpoint is empty, malformed or too long."
        }
        val uri = try {
            URI(raw.trim())
        } catch (error: Exception) {
            throw IllegalArgumentException("MCP endpoint URI is malformed.", error)
        }
        val host = uri.host?.lowercase()
            ?: throw IllegalArgumentException("MCP endpoint must contain a DNS hostname.")
        val validHost = host.length <= 253 && host.contains('.') && !host.endsWith('.') &&
            host.split('.').all { label ->
                label.length in 1..63 && label.first().isLetterOrDigit() &&
                    label.last().isLetterOrDigit() &&
                    label.all { it.isLetterOrDigit() || it == '-' }
            }
        require(uri.scheme.equals("https", true) && validHost &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
            uri.rawQuery == null && uri.rawFragment == null) {
            "MCP endpoint must be HTTPS on a public DNS hostname without credentials, query or fragment."
        }
        return uri.normalize().toASCIIString().removeSuffix("/")
    }
}

object McpSseDecoder {
    fun decode(body: String, json: Json = Json): JsonObject {
        val candidate = if (body.trimStart().startsWith("{")) {
            body.trim()
        } else {
            body.lineSequence()
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .lastOrNull { it.isNotEmpty() }
                ?: throw McpProtocolException("MCP SSE response contained no data event.")
        }
        return try {
            json.parseToJsonElement(candidate).jsonObject
        } catch (_: SerializationException) {
            throw McpProtocolException("MCP server returned malformed JSON.")
        } catch (_: IllegalStateException) {
            throw McpProtocolException("MCP server returned a non-object JSON response.")
        }
    }
}

private fun JsonObject.resultOrThrow(operation: String): JsonElement {
    this["error"]?.let {
        throw McpProtocolException("MCP $operation failed: remote JSON-RPC error.")
    }
    return this["result"] ?: throw McpProtocolException("MCP $operation response omitted result.")
}
