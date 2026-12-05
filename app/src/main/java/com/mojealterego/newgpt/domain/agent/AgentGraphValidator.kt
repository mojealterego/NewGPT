package com.mojealterego.newgpt.domain.agent

object AgentGraphValidator {
    data class Result(val valid: Boolean, val errors: List<String>)

    fun validate(agent: AgentDefinition, all: List<AgentDefinition>): Result {
        val errors = buildList {
            if (agent.id.isBlank() || agent.id.length > MAX_ID_LENGTH) {
                add("ID agenta musi mieć 1..$MAX_ID_LENGTH znaków.")
            }
            if (agent.name.isBlank() || agent.name.length > MAX_NAME_LENGTH) {
                add("Nazwa agenta musi mieć 1..$MAX_NAME_LENGTH znaków.")
            }
            if (agent.systemPrompt.isBlank() || agent.systemPrompt.length > MAX_PROMPT_LENGTH) {
                add("System prompt musi mieć 1..$MAX_PROMPT_LENGTH znaków.")
            }
            if (agent.handoffs.size > MAX_HANDOFFS) add("Agent przekracza limit handoffów.")
            if (agent.handoffs.any { it == agent.id }) add("Agent nie może przekazywać zadania sam do siebie.")
            if (agent.handoffs.distinct().size != agent.handoffs.size) add("Lista handoffs zawiera duplikaty.")
            if (agent.tools.size > MAX_DECLARATIONS || agent.skills.size > MAX_DECLARATIONS) {
                add("Agent przekracza limit deklaracji tools/skills.")
            }
            if (agent.tools.distinct().size != agent.tools.size) add("Lista tools zawiera duplikaty.")
            if (agent.skills.distinct().size != agent.skills.size) add("Lista skills zawiera duplikaty.")
            agent.tools.filter { AgentToolCatalog.find(it) == null }.forEach { add("Nieznane tool: $it") }
            val ids = all.map { it.id }.toSet()
            agent.handoffs.filterNot { it in ids }.forEach { add("Nieznany handoff: $it") }
            if (all.count { it.id == agent.id } > 1) add("ID agenta musi być unikalne.")
        }
        return Result(errors.isEmpty(), errors)
    }

    /**
     * Validate the persisted registry without recursive DFS. A malformed or very deep
     * user-created handoff graph cannot overflow the Android/JVM call stack.
     */
    fun validateGraph(all: List<AgentDefinition>): Result {
        val errors = mutableListOf<String>()
        if (all.size > MAX_AGENTS) {
            return Result(false, listOf("Registry przekracza limit $MAX_AGENTS agentów."))
        }

        val byId = LinkedHashMap<String, AgentDefinition>(all.size)
        all.forEach { agent ->
            if (agent.id.isBlank() || agent.id.length > MAX_ID_LENGTH) {
                errors += "Agent ma nieprawidłowe ID."
            }
            if (agent.name.isBlank() || agent.name.length > MAX_NAME_LENGTH) {
                errors += "Agent ma nieprawidłową nazwę."
            }
            if (agent.description.length > MAX_DESCRIPTION_LENGTH) {
                errors += "${agent.name}: opis przekracza limit."
            }
            if (agent.systemPrompt.isBlank() || agent.systemPrompt.length > MAX_PROMPT_LENGTH) {
                errors += "${agent.name}: system prompt jest pusty lub przekracza limit."
            }
            if (agent.tools.any { it.isBlank() || it.length > MAX_DECLARATION_LENGTH } ||
                agent.skills.any { it.isBlank() || it.length > MAX_DECLARATION_LENGTH }) {
                errors += "${agent.name}: deklaracja tool/skill ma nieprawidłowy rozmiar."
            }
            if (byId.putIfAbsent(agent.id, agent) != null) {
                errors += "Registry zawiera zduplikowane ID: '${agent.id}'."
            }
            if (agent.handoffs.size > MAX_HANDOFFS) {
                errors += "${agent.name}: przekroczono limit handoffów."
            }
            if (agent.handoffs.distinct().size != agent.handoffs.size) {
                errors += "${agent.name}: lista handoffs zawiera duplikaty."
            }
            if (agent.id in agent.handoffs) {
                errors += "${agent.name}: agent nie może przekazywać zadania sam do siebie."
            }
            if (agent.tools.size > MAX_DECLARATIONS || agent.skills.size > MAX_DECLARATIONS) {
                errors += "${agent.name}: przekroczono limit tools/skills."
            }
            agent.tools.filter { AgentToolCatalog.find(it) == null }
                .forEach { errors += "${agent.name}: nieznane tool '$it'." }
        }

        all.forEach { agent ->
            agent.handoffs.filterNot { it in byId }
                .forEach { errors += "${agent.name}: nieznany handoff '$it'." }
        }
        if (errors.isNotEmpty()) return Result(false, errors.distinct())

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
        if (visitedCount != all.size) errors += "Wykryto cykl handoffów w registry."
        return Result(errors.isEmpty(), errors.distinct())
    }

    private const val MAX_AGENTS = 4096
    private const val MAX_ID_LENGTH = 128
    private const val MAX_NAME_LENGTH = 256
    private const val MAX_DESCRIPTION_LENGTH = 2_048
    private const val MAX_DECLARATION_LENGTH = 128
    private const val MAX_PROMPT_LENGTH = 32_000
    private const val MAX_HANDOFFS = 64
    private const val MAX_DECLARATIONS = 128
}
