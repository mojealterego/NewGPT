package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.agent.AgentExecutionNode
import com.mojealterego.newgpt.domain.agent.AgentExecutionPlan
import com.mojealterego.newgpt.domain.agent.AgentNodeResult
import com.mojealterego.newgpt.domain.agent.AgentNodeStatus
import com.mojealterego.newgpt.domain.agent.ExecutionReport
import com.mojealterego.newgpt.presentation.agents.AgentOperationStatus
import com.mojealterego.newgpt.presentation.agents.pipelineOperationState
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentOperationUiStateTest {
    @Test
    fun mapsSuccessfulPipelineToSuccessWithFullReport() {
        val plan = AgentExecutionPlan(nodes = listOf(AgentExecutionNode(id = "a", agentId = "a", input = "")))
        val report = ExecutionReport(
            plan,
            listOf(AgentNodeResult("a", "a", AgentNodeStatus.SUCCEEDED)),
            success = true,
            durationMs = 12
        )
        val state = pipelineOperationState(report)
        assertEquals(AgentOperationStatus.SUCCESS, state.status)
        assertEquals(report, state.report)
    }

    @Test
    fun mapsPartialFailureToErrorWithoutDroppingReport() {
        val plan = AgentExecutionPlan(nodes = listOf(
            AgentExecutionNode(id = "a", agentId = "a", input = ""),
            AgentExecutionNode(id = "b", agentId = "b", input = "")
        ))
        val report = ExecutionReport(
            plan,
            listOf(
                AgentNodeResult("a", "a", AgentNodeStatus.SUCCEEDED),
                AgentNodeResult("b", "b", AgentNodeStatus.BLOCKED)
            ),
            success = false,
            durationMs = 20
        )
        val state = pipelineOperationState(report)
        assertEquals(AgentOperationStatus.ERROR, state.status)
        assertEquals(report, state.report)
        assertEquals("Pipeline zakończony z błędami: 1 sukcesów, 1 nieukończonych.", state.message)
    }

    @Test
    fun mapsEmptyReportToEmptyState() {
        val report = ExecutionReport(AgentExecutionPlan(nodes = emptyList()), emptyList(), false, 0)
        assertEquals(AgentOperationStatus.EMPTY, pipelineOperationState(report).status)
    }
}
