package com.mojealterego.newgpt.domain.agent

/**
 * Converts directed handoff declarations (source -> target) into scheduler dependencies.
 * A handoff target runs after the agent that hands work to it has completed.
 */
object AgentPipelinePlanner {
    fun createPlan(
        agentIds: List<String>,
        registry: List<AgentDefinition>,
        prompt: String,
        maxRetries: Int = 1,
        planId: String = java.util.UUID.randomUUID().toString()
    ): AgentExecutionPlan {
        require(agentIds.isNotEmpty()) { "Pipeline requires at least one root agent." }
        require(agentIds.size <= MAX_PIPELINE_NODES) { "Too many root agents." }
        require(agentIds.all { it.length <= MAX_IDENTIFIER_CHARS && it.matches(AGENT_ID_PATTERN) }) {
            "Root agent identifier is invalid."
        }
        require(agentIds.distinct().size == agentIds.size) { "Duplicate root agent id." }
        require(maxRetries in 0..5) { "maxRetries must be 0..5." }
        require(planId.length <= MAX_IDENTIFIER_CHARS && planId.matches(PLAN_ID_PATTERN)) {
            "Invalid pipeline operation ID."
        }

        val graph = AgentGraphValidator.validateGraph(registry)
        check(graph.valid) { graph.errors.joinToString(" ") }
        val byId = registry.associateBy { it.id }
        val selected = LinkedHashSet<String>()
        val pending = java.util.ArrayDeque<String>()
        agentIds.forEach(pending::addLast)

        // Iterative expansion avoids call-stack growth from imported/custom registries.
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!selected.add(id)) continue
            require(selected.size <= MAX_PIPELINE_NODES) {
                "Expanded pipeline exceeds $MAX_PIPELINE_NODES nodes."
            }
            val agent = byId[id] ?: error("Unknown pipeline agent: $id")
            check(agent.enabled) { "Agent is disabled: ${agent.name}" }
            agent.handoffs.forEach(pending::addLast)
        }

        val predecessors = selected.associateWith { mutableListOf<String>() }
        selected.forEach { sourceId ->
            byId.getValue(sourceId).handoffs.forEach { targetId ->
                if (targetId in selected) predecessors.getValue(targetId).add(sourceId)
            }
        }
        val nodes = selected.map { id ->
            AgentExecutionNode(
                id = id,
                agentId = id,
                dependsOn = predecessors.getValue(id).toList(),
                input = prompt,
                maxRetries = maxRetries
            )
        }
        return AgentExecutionPlan(id = planId, nodes = nodes)
    }

    /** Stable bounded key used for per-node chat/memory idempotency across pipeline retries. */
    fun operationKey(planId: String, nodeId: String): String {
        require(planId.length <= MAX_IDENTIFIER_CHARS && nodeId.length <= MAX_IDENTIFIER_CHARS &&
            planId.matches(PLAN_ID_PATTERN) && nodeId.matches(PLAN_ID_PATTERN)) {
            "Invalid pipeline or node identity."
        }
        val value = "$planId\u0000$nodeId"
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private const val MAX_IDENTIFIER_CHARS = 128
    private val AGENT_ID_PATTERN = Regex("[a-z0-9][a-z0-9._-]{0,127}")
    private val PLAN_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    private const val MAX_PIPELINE_NODES = 1024
}
