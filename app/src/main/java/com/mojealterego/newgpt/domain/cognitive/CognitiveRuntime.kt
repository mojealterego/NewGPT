package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CognitiveRuntime @Inject constructor() {
    fun decisionCycle(goal: String): DecisionCycle {
        val safeGoal = Utf8ByteLength.truncateToCodePoints(goal.trim(), MAX_GOAL_CHARS)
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
        require(parents.size <= MAX_PARENTS && parents.distinct().size == parents.size &&
            parents.all { parent -> cycle.nodes.any { it.id == parent } }) {
            "Decision parent references are invalid."
        }
        val safeLabel = Utf8ByteLength.truncateToCodePoints(label.trim(), MAX_LABEL_CHARS)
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
        require(cycle.nodes.firstOrNull { it.id == cycle.root.id } != null &&
            cycle.nodes.map { it.id }.distinct().size == cycle.nodes.size) {
            "Decision cycle root or node identity is invalid."
        }
    }

    companion object {
        const val MAX_DECISION_NODES = 1_024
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
