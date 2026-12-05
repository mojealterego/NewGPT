package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CognitiveRuntime @Inject constructor() {
    fun decisionCycle(goal: String): DecisionCycle {
        val safeGoal = Utf8ByteLength.truncateToCodePoints(goal, MAX_GOAL_CHARS).trim()
        require(safeGoal.isNotBlank()) { "Decision goal must not be blank." }
        val goalNode = DecisionNode(
            id = UUID.randomUUID().toString(),
            label = safeGoal,
            kind = DecisionKind.GOAL,
            confidence = 1f
        )
        return DecisionCycle(goalNode)
    }

    fun add(
        cycle: DecisionCycle,
        label: String,
        kind: DecisionKind,
        confidence: Float = 0.5f,
        cost: Float = 0f,
        risk: Float = 0f,
        parents: List<String> = cycle.nodes.takeLast(1).map { it.id }
    ): DecisionCycle {
        validateCycle(cycle)
        require(cycle.nodes.size < MAX_DECISION_NODES) {
            "Decision cycle reached its node limit."
        }
        require(confidence.isFinite() && cost.isFinite() && risk.isFinite()) {
            "Decision scores must be finite."
        }
        require(cost in 0f..MAX_COST) { "Decision cost is outside its safe range." }
        require(parents.size <= MAX_PARENTS &&
            parents.all { it.length <= MAX_NODE_ID_CHARS && it.matches(NODE_ID_PATTERN) } &&
            parents.distinct().size == parents.size &&
            parents.all { parent -> cycle.nodes.any { it.id == parent } }) {
            "Decision parent references are invalid."
        }
        val safeLabel = Utf8ByteLength.truncateToCodePoints(label, MAX_LABEL_CHARS).trim()
        require(safeLabel.isNotBlank()) { "Decision label must not be blank." }
        val node = DecisionNode(
            id = UUID.randomUUID().toString(),
            label = safeLabel,
            kind = kind,
            parentIds = parents,
            confidence = confidence.coerceIn(0f, 1f),
            cost = cost,
            risk = risk.coerceIn(0f, 1f)
        )
        return cycle.copy(nodes = cycle.nodes + node)
    }

    fun choose(candidates: List<DecisionNode>): DecisionNode? {
        require(candidates.size <= MAX_CANDIDATES) { "Candidate set exceeds its safe limit." }
        return candidates.asSequence()
            .filter { it.confidence.isFinite() && it.risk.isFinite() && it.cost.isFinite() }
            .maxByOrNull {
                (it.confidence.coerceIn(0f, 1f) * 0.55f) -
                    (it.risk.coerceIn(0f, 1f) * 0.30f) -
                    (it.cost.coerceIn(0f, MAX_COST) * 0.15f)
            }
    }

    fun reflect(
        cycle: DecisionCycle,
        observation: String,
        correction: String
    ): DecisionCycle {
        val observationNode = add(cycle, observation, DecisionKind.OBSERVATION, 0.7f)
        return add(
            observationNode,
            correction,
            DecisionKind.REFLECTION,
            confidence = 0.8f,
            parents = observationNode.nodes.takeLast(1).map { it.id }
        )
    }

    private fun validateCycle(cycle: DecisionCycle) {
        require(cycle.nodes.isNotEmpty() && cycle.nodes.size <= MAX_DECISION_NODES) {
            "Decision cycle size is invalid."
        }
        require(cycle.nodes.firstOrNull()?.id == cycle.root.id) {
            "Decision cycle root identity is invalid."
        }
        val seen = HashSet<String>(cycle.nodes.size)
        cycle.nodes.forEach { node ->
            require(node.id.length <= MAX_NODE_ID_CHARS && node.id.matches(NODE_ID_PATTERN)) {
                "Decision node ID is invalid."
            }
            require(node.label.length <= MAX_LABEL_CHARS &&
                Utf8ByteLength.countUpTo(node.label, MAX_LABEL_BYTES.toLong()) != null) {
                "Decision node label is malformed or oversized."
            }
            require(node.parentIds.size <= MAX_PARENTS &&
                node.parentIds.all { it.length <= MAX_NODE_ID_CHARS && it.matches(NODE_ID_PATTERN) } &&
                node.parentIds.distinct().size == node.parentIds.size &&
                node.parentIds.all { it in seen }) {
                "Decision node parent references are invalid or cyclic."
            }
            require(node.confidence.isFinite() && node.confidence in 0f..1f &&
                node.cost.isFinite() && node.cost in 0f..MAX_COST &&
                node.risk.isFinite() && node.risk in 0f..1f) {
                "Decision node scores are invalid."
            }
            require(seen.add(node.id)) { "Decision node IDs must be unique." }
        }
    }

    companion object {
        const val MAX_DECISION_NODES = 1_024
        const val MAX_NODE_ID_CHARS = 128
        const val MAX_LABEL_BYTES = 4_096
        private val NODE_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        const val MAX_CANDIDATES = 4_096
        const val MAX_GOAL_CHARS = 500
        const val MAX_LABEL_CHARS = 1_000
        const val MAX_PARENTS = 64
        const val MAX_COST = 1_000_000f
    }
}

data class DecisionCycle(
    val root: DecisionNode,
    val nodes: List<DecisionNode> = listOf(root)
)
