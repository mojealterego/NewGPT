package com.mojealterego.newgpt.domain.agent

import com.mojealterego.newgpt.domain.util.Utf8ByteLength

object AgentGraphValidator {
    data class Result(val valid: Boolean, val errors: List<String>)

    fun validate(agent: AgentDefinition, all: List<AgentDefinition>): Result {
        val errors = mutableListOf<String>()
        if (all.size > MAX_AGENTS) return Result(false, listOf("Registry exceeds the safe agent count."))
        validateDefinition(agent, errors)
        all.forEach { validateDefinition(it, errors) }
        if (errors.isNotEmpty()) return Result(false, errors)
        if (all.count { it.id == agent.id } > 1) addError(errors, "Agent ID must be unique.")
        val ids = all.map { it.id }.toSet() + agent.id
        agent.handoffs.filterNot { it in ids }.forEach { addError(errors, "Unknown agent handoff.") }
        return Result(errors.isEmpty(), errors)
    }

    /**
     * Validate the persisted registry without recursive DFS. A malformed or very deep
     * user-created handoff graph cannot overflow the Android/JVM call stack.
     */
    fun validateGraph(all: List<AgentDefinition>): Result {
        val errors = mutableListOf<String>()
        if (all.size > MAX_AGENTS) {
            return Result(false, listOf("Registry exceeds the safe agent count."))
        }

        all.forEach { agent -> validateDefinition(agent, errors) }
        // Do not hash or retain any identity until the entire registry passed
        // its per-field length and grammar checks.
        if (errors.isNotEmpty()) return Result(false, errors)

        val byId = LinkedHashMap<String, AgentDefinition>(all.size)
        all.forEach { agent ->
            if (byId.putIfAbsent(agent.id, agent) != null) {
                addError(errors, "Registry contains duplicate agent IDs.")
            }
        }
        if (errors.isNotEmpty()) return Result(false, errors)

        all.forEach { agent ->
            agent.handoffs.filterNot { it in byId }
                .forEach { addError(errors, "Agent references an unknown handoff.") }
        }
        if (errors.isNotEmpty()) return Result(false, errors)

        val indegree = HashMap<String, Int>(all.size)
        val successors = HashMap<String, MutableList<String>>(all.size)
        all.forEach { agent ->
            indegree[agent.id] = agent.handoffs.size
            agent.handoffs.forEach { target ->
                successors.getOrPut(target) { ArrayList() }.add(agent.id)
            }
        }

        // Kahn's algorithm runs in O(V + E) time and O(V + E) memory.
        val ready = java.util.ArrayDeque<String>()
        all.forEach { agent -> if (indegree.getValue(agent.id) == 0) ready.addLast(agent.id) }
        var visitedCount = 0
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            visitedCount++
            successors[id].orEmpty().forEach { dependent ->
                val remaining = indegree.getValue(dependent) - 1
                indegree[dependent] = remaining
                if (remaining == 0) ready.addLast(dependent)
            }
        }
        if (visitedCount != all.size) addError(errors, "Graf handoffów zawiera cykl.")
        return Result(errors.isEmpty(), errors)
    }

    private fun validateDefinition(agent: AgentDefinition, errors: MutableList<String>) {
        if (!isValidAgentId(agent.id)) addError(errors, "Agent ID is invalid.")
        if (agent.name.length !in 1..MAX_NAME_LENGTH ||
            agent.name.any { it.isISOControl() } || agent.name.isBlank()) {
            addError(errors, "Agent name is invalid.")
        }
        if (agent.description.length > MAX_DESCRIPTION_LENGTH ||
            agent.description.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) {
            addError(errors, "Agent description is invalid.")
        }
        if (agent.systemPrompt.length !in 1..MAX_PROMPT_LENGTH ||
            Utf8ByteLength.countUpTo(agent.systemPrompt, MAX_PROMPT_BYTES.toLong()) == null ||
            agent.systemPrompt.isBlank()) {
            addError(errors, "Agent system prompt is invalid or oversized.")
        }
        if (agent.tools.size > MAX_DECLARATIONS) {
            addError(errors, "Agent tool declarations exceed their limit.")
        } else {
            val toolsWellFormed = agent.tools.all {
                it.length <= MAX_DECLARATION_LENGTH && it.matches(DECLARATION_PATTERN)
            }
            if (!toolsWellFormed) {
                addError(errors, "Agent tool declaration is invalid.")
            } else {
                if (agent.tools.distinct().size != agent.tools.size) {
                    addError(errors, "Agent tool declarations contain duplicates.")
                }
                agent.tools.filter { AgentToolCatalog.find(it) == null }
                    .forEach { addError(errors, "Agent declares an unknown tool.") }
            }
        }
        if (agent.skills.size > MAX_DECLARATIONS) {
            addError(errors, "Agent skill declarations exceed their limit.")
        } else {
            if (agent.skills.any { it.length > MAX_DECLARATION_LENGTH || !it.matches(DECLARATION_PATTERN) }) {
                addError(errors, "Agent skill declaration is invalid.")
            }
            if (agent.skills.distinct().size != agent.skills.size) {
                addError(errors, "Agent skill declarations contain duplicates.")
            }
        }
        if (agent.handoffs.size > MAX_HANDOFFS) {
            addError(errors, "Agent handoff list exceeds its limit.")
        } else {
            val handoffsWellFormed = agent.handoffs.all(::isValidAgentId)
            if (!handoffsWellFormed) {
                addError(errors, "Agent handoff declaration is invalid.")
            } else {
                if (agent.handoffs.distinct().size != agent.handoffs.size) {
                    addError(errors, "Agent handoff list contains duplicates.")
                }
                if (agent.id in agent.handoffs) addError(errors, "Agent cannot hand off to itself.")
            }
        }
    }

    private fun isValidAgentId(value: String): Boolean =
        value.length <= MAX_ID_LENGTH && value.matches(ID_PATTERN)

    private fun addError(errors: MutableList<String>, message: String) {
        if (errors.size < MAX_ERRORS) errors += message
    }

    private const val MAX_AGENTS = 4096
    private const val MAX_ERRORS = 64
    private const val MAX_ID_LENGTH = 128
    private const val MAX_NAME_LENGTH = 256
    private const val MAX_DESCRIPTION_LENGTH = 2_048
    private const val MAX_DECLARATION_LENGTH = 128
    private const val MAX_PROMPT_LENGTH = 32_000
    private const val MAX_PROMPT_BYTES = 128 * 1024
    private const val MAX_HANDOFFS = 64
    private const val MAX_DECLARATIONS = 128
    private val ID_PATTERN = Regex("[a-z0-9][a-z0-9._-]{0,127}")
    private val DECLARATION_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
}
