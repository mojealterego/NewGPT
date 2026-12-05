package com.mojealterego.newgpt.domain.agent

import com.mojealterego.newgpt.data.local.BitemporalMemoryStore
import com.mojealterego.newgpt.domain.cognitive.CheckpointStore
import com.mojealterego.newgpt.domain.cognitive.CognitiveRuntime
import com.mojealterego.newgpt.domain.cognitive.DecisionKind
import com.mojealterego.newgpt.domain.cognitive.ExecutionCheckpoint
import com.mojealterego.newgpt.domain.cognitive.MemoryKind
import com.mojealterego.newgpt.domain.cognitive.Supervisor
import com.mojealterego.newgpt.domain.model.ProviderConfig
import com.mojealterego.newgpt.domain.repository.ChatRepository
import com.mojealterego.newgpt.domain.repository.ChatRequestValidator
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import kotlinx.coroutines.flow.first
import javax.inject.Inject

data class AgentRunResult(val agentId: String, val response: String)

class AgentRuntime @Inject constructor(
    private val agents: AgentRepository,
    private val chat: ChatRepository,
    private val memory: BitemporalMemoryStore,
    private val cognition: CognitiveRuntime,
    private val scheduler: AgentDagScheduler,
    private val supervisor: Supervisor,
    private val checkpoints: CheckpointStore
) {
    suspend fun run(
        agentId: String,
        conversationId: String,
        prompt: String,
        config: ProviderConfig,
        operationId: String? = null
    ): AgentRunResult {
        val agent = agents.get(agentId) ?: error("Nie znaleziono agenta: " + agentId)
        check(agent.enabled) { "Agent jest wyłączony: " + agent.name }
        require(operationId == null || operationId.matches(PIPELINE_OPERATION_ID_PATTERN)) {
            "Agent operation ID is invalid."
        }
        ChatRequestValidator.validate(conversationId, prompt, agent.systemPrompt)

        val cycle = cognition.decisionCycle(prompt)
        memory.remember(
            content = "GOAL: " + prompt,
            kind = MemoryKind.WORKING,
            source = "agent:" + agentId,
            confidence = 1f,
            importance = 0.8f,
            idempotencyKey = operationId?.let { "$it:goal" }
        )

        val relevant = memory.query(prompt, limit = 6)
        val grounding = relevant.joinToString("\n") {
            "[" + it.kind + "] " + it.content
        }.let { Utf8ByteLength.truncateToCodePoints(it, 12_000) }

        val enrichedPrompt = Utf8ByteLength.truncateToBytes(
            if (grounding.isBlank()) prompt else prompt + "\n\nCognitive context:\n" + grounding,
            ChatRequestValidator.MAX_PROMPT_BYTES.toLong()
        )

        val requestFingerprint = operationId?.let {
            val baseFingerprint = com.mojealterego.newgpt.domain.repository.ChatRequestIdempotency
                .fingerprint(prompt, agent.systemPrompt, config)
            com.mojealterego.newgpt.domain.repository.ChatRequestIdempotency
                .fingerprintFields(it, agentId, baseFingerprint)
        }
        val response = chat.sendAgentMessage(
            conversationId,
            enrichedPrompt,
            config,
            agent.systemPrompt,
            idempotencyKey = operationId,
            requestFingerprint = requestFingerprint
        )

        memory.remember(
            content = response,
            kind = MemoryKind.EPISODIC,
            source = "agent:" + agentId,
            confidence = 0.65f,
            importance = 0.6f,
            idempotencyKey = operationId?.let { "$it:response:${sha256(response)}" }
        )

        cognition.add(
            cycle,
            "Agent " + agentId + " completed generation",
            DecisionKind.RESULT,
            confidence = 0.65f
        )

        return AgentRunResult(agentId, response)
    }

    suspend fun runPipeline(
        agentIds: List<String>,
        conversationId: String,
        prompt: String,
        config: ProviderConfig,
        operationId: String? = null
    ): ExecutionReport {
        require(agentIds.isNotEmpty()) { "Pipeline wymaga co najmniej jednego agenta." }
        require(operationId == null || operationId.matches(PIPELINE_OPERATION_ID_PATTERN)) {
            "Pipeline operation ID is invalid."
        }

        val registry = agents.agents.first()
        val plan = AgentPipelinePlanner.createPlan(
            agentIds, registry, prompt, maxRetries = 1,
            planId = operationId ?: java.util.UUID.randomUUID().toString()
        )
        checkpoints.save(ExecutionCheckpoint(plan.id, "planned", "nodes=" + plan.nodes.size))

        val report = scheduler.execute(plan, maxParallel = 4) { node, previous ->
            val dependencyOutput = node.dependsOn.mapNotNull { previous[it]?.output }
                .joinToString("\n\n--- DEPENDENCY RESULT ---\n")
                .let { Utf8ByteLength.truncateToCodePoints(it, MAX_DEPENDENCY_CONTEXT_CHARS) }
            val instruction = (if (dependencyOutput.isBlank()) {
                node.input
            } else {
                node.input + "\n\nVerified upstream results:\n" + dependencyOutput
            }).let { Utf8ByteLength.truncateToCodePoints(it, MAX_AGENT_INPUT_CHARS) }
            val result = run(node.agentId, conversationId, instruction, config, operationId = AgentPipelinePlanner.operationKey(plan.id, node.id))
            val verification = supervisor.verify(instruction, result.response)
            checkpoints.save(
                ExecutionCheckpoint(
                    plan.id,
                    "agent:" + node.agentId.take(58),
                    "accepted=" + verification.accepted + ";score=" + verification.score
                )
            )
            if (!verification.accepted) {
                AgentNodeResult(
                    node.id, node.agentId, AgentNodeStatus.FAILED,
                    error = ("Supervisor rejected output: " + verification.reasons.joinToString(",")).take(AgentNodeResult.MAX_ERROR_CHARS),
                    retryable = false
                )
            } else {
                AgentNodeResult(node.id, node.agentId, AgentNodeStatus.SUCCEEDED, result.response)
            }
        }

        checkpoints.save(
            ExecutionCheckpoint(
                plan.id,
                "completed",
                "success=" + report.success + ";durationMs=" + report.durationMs
            )
        )
        return report
    }
    private fun sha256(value: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        private const val MAX_DEPENDENCY_CONTEXT_CHARS = 32_000
        private const val MAX_AGENT_INPUT_CHARS = 32_000
        private val PIPELINE_OPERATION_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }

}
