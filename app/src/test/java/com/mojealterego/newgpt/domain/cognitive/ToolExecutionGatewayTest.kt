package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentToolCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ToolExecutionGatewayTest {
    private fun gateway(audit: ExecutionAudit = ExecutionAudit()): ToolExecutionGateway =
        ToolExecutionGateway(
            CapabilityBroker(ToolCallGuard(PolicyEngine())),
            audit
        )

    @Test
    fun adapterRegistryRejectsUnknownAndReplacementCapabilities() {
        val gateway = gateway()
        val first = object : ToolAdapter {
            override val toolId = "rag"
            override suspend fun execute(arguments: Map<String, String>): String = "first"
        }
        gateway.register(first)
        assertThrows(IllegalArgumentException::class.java) {
            gateway.register(object : ToolAdapter {
                override val toolId = "rag"
                override suspend fun execute(arguments: Map<String, String>): String = "replacement"
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            gateway.register(object : ToolAdapter {
                override val toolId = "unlisted-capability"
                override suspend fun execute(arguments: Map<String, String>): String = "unknown"
            })
        }
    }

    @Test
    fun adapterCancellationPropagatesInsteadOfBecomingToolFailure() = runBlocking {
        val gateway = gateway()
        gateway.register(object : ToolAdapter {
            override val toolId = "rag"
            override suspend fun execute(arguments: Map<String, String>): String {
                throw CancellationException("cancelled")
            }
        })
        try {
            gateway.execute(ToolExecutionRequest(
                executionId = "cancel-case",
                actor = "test",
                tool = requireNotNull(AgentToolCatalog.find("rag")),
                arguments = emptyMap()
            ))
            throw AssertionError("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertTrue(true)
        }
    }

    @Test
    fun adapterExceptionMessageIsNotReturnedOrWrittenToAudit() = runBlocking {
        val audit = ExecutionAudit()
        val gateway = gateway(audit)
        gateway.register(object : ToolAdapter {
            override val toolId = "rag"
            override suspend fun execute(arguments: Map<String, String>): String {
                throw IllegalStateException("credential=secret-token")
            }
        })
        val result = gateway.execute(ToolExecutionRequest(
            executionId = "failure-case",
            actor = "test",
            tool = requireNotNull(AgentToolCatalog.find("rag")),
            arguments = emptyMap()
        ))
        assertEquals(CapabilityStatus.DENIED, result.status)
        assertFalse(result.reason.contains("secret-token"))
        assertTrue(audit.recent().none { it.detail.contains("secret-token") })
    }

    @Test
    fun oversizedArgumentsAreRejectedBeforeAdapterRuns() = runBlocking {
        val gateway = gateway()
        var invoked = false
        gateway.register(object : ToolAdapter {
            override val toolId = "rag"
            override suspend fun execute(arguments: Map<String, String>): String {
                invoked = true
                return "unexpected"
            }
        })
        val result = gateway.execute(ToolExecutionRequest(
            executionId = "oversized-args",
            actor = "test",
            tool = requireNotNull(AgentToolCatalog.find("rag")),
            arguments = mapOf("query" to "Q".repeat(ToolExecutionGateway.MAX_ARGUMENT_VALUE_CHARS + 1))
        ))
        assertEquals(CapabilityStatus.DENIED, result.status)
        assertFalse(invoked)
        assertFalse(result.reason.contains("Q"))
    }

    @Test
    fun oversizedToolOutputIsRejectedWithSafeFailure() = runBlocking {
        val audit = ExecutionAudit()
        val gateway = gateway(audit)
        gateway.register(object : ToolAdapter {
            override val toolId = "rag"
            override suspend fun execute(arguments: Map<String, String>): String =
                "X".repeat(ToolExecutionGateway.MAX_TOOL_OUTPUT_BYTES + 1)
        })
        val result = gateway.execute(ToolExecutionRequest(
            executionId = "oversized-case",
            actor = "test",
            tool = requireNotNull(AgentToolCatalog.find("rag")),
            arguments = emptyMap()
        ))
        assertEquals(CapabilityStatus.DENIED, result.status)
        assertTrue(result.output.isEmpty())
        assertFalse(result.reason.contains("X"))
    }
}
