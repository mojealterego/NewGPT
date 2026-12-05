package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.agent.AgentTool
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineApprovalTest {
    private val engine = PolicyEngine()

    @Test
    fun approvalRequiredMetadataCannotFallThroughToAllow() {
        val gatedReadOnly = tool(AgentTool.Capability.READ_ONLY, requiresApproval = true)
        val gatedFileSystem = tool(AgentTool.Capability.FILE_SYSTEM, requiresApproval = true)
        assertFalse(engine.evaluate(gatedReadOnly).allowed)
        assertFalse(engine.evaluate(gatedFileSystem).allowed)
        assertTrue(engine.evaluate(gatedReadOnly, explicitApproval = true).allowed)
        assertTrue(engine.evaluate(gatedFileSystem, explicitApproval = true).allowed)
    }

    @Test
    fun explicitlySafeReadOnlyToolRemainsAvailableWithoutApproval() {
        assertTrue(engine.evaluate(
            tool(AgentTool.Capability.READ_ONLY, requiresApproval = false)
        ).allowed)
    }

    @Test
    fun networkApprovalAndTrustedContextAreBothRespected() {
        val network = tool(AgentTool.Capability.NETWORK, requiresApproval = true)
        assertFalse(engine.evaluate(network).allowed)
        assertTrue(engine.evaluate(network, explicitApproval = true).allowed)
        assertTrue(engine.evaluate(network, trustedContext = true).allowed)
        val metadataOptOutNetwork = tool(AgentTool.Capability.NETWORK, requiresApproval = false)
        assertFalse(engine.evaluate(metadataOptOutNetwork).allowed)
        assertTrue(engine.evaluate(metadataOptOutNetwork, trustedContext = true).allowed)
        assertTrue(engine.evaluate(metadataOptOutNetwork, explicitApproval = true).allowed)
    }

    @Test
    fun deviceNotificationAndConnectedAppActionsRequireExplicitApproval() {
        listOf(
            AgentTool.Capability.ANDROID_UI,
            AgentTool.Capability.NOTIFICATIONS,
            AgentTool.Capability.CONNECTED_APPS
        ).forEach { capability ->
            val action = tool(capability, requiresApproval = false)
            assertFalse("Expected approval gate for $capability", engine.evaluate(action).allowed)
            assertTrue("Expected explicit approval for $capability",
                engine.evaluate(action, explicitApproval = true).allowed)
        }
    }

    @Test
    fun trustedContextCannotBypassCodeExecutionApproval() {
        val code = tool(AgentTool.Capability.CODE_EXECUTION, requiresApproval = false)
        assertFalse(engine.evaluate(code, trustedContext = true).allowed)
        assertTrue(engine.evaluate(code, explicitApproval = true).allowed)
    }

    private fun tool(
        capability: AgentTool.Capability,
        requiresApproval: Boolean
    ) = AgentTool(
        id = "policy-test",
        name = "Policy test",
        description = "Synthetic policy fixture",
        capability = capability,
        requiresApproval = requiresApproval
    )
}
