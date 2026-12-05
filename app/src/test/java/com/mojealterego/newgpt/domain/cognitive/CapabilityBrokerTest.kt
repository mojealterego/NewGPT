package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Test

class CapabilityBrokerTest {
    private val broker = CapabilityBroker(ToolCallGuard(PolicyEngine()))

    @Test
    fun rejectsMalformedRequestIdAtBrokerBoundary() {
        val result = broker.authorize(
            CapabilityRequest(
                requestId = "bad\uD800",
                toolId = "rag"
            )
        )
        assertEquals(CapabilityStatus.DENIED, result.status)
        assertEquals("invalid-request", result.requestId)
    }

    @Test
    fun rejectsUnknownCapabilityWithoutAdapterExecution() {
        val result = broker.authorize(
            CapabilityRequest(
                requestId = "request-1",
                toolId = "unknown-capability"
            )
        )
        assertEquals(CapabilityStatus.DENIED, result.status)
    }
}
