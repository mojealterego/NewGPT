package com.mojealterego.newgpt.domain.agent

import com.mojealterego.newgpt.domain.neuromorphic.OmegaXAgentDeadlinePolicy
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bounded, dependency-aware agent scheduler. Virtual deadlines are soft admission priorities;
 * neither the application nor the SNN performs hardware preemption.
 * Only topology metadata is passed to the admission policy (never prompts or memory contents).
 */
@Singleton
class AgentDagScheduler @Inject constructor() {
    suspend fun execute(
        plan: AgentExecutionPlan,
        maxParallel: Int = 4,
        maxNodeDurationMillis: Long = DEFAULT_NODE_TIMEOUT_MS,
        maxPipelineDurationMillis: Long = DEFAULT_PIPELINE_TIMEOUT_MS,
        executor: suspend (AgentExecutionNode, Map<String, AgentNodeResult>) -> AgentNodeResult
    ): ExecutionReport = coroutineScope {
        require(maxParallel in 1..16) { "maxParallel must be 1..16." }
        require(maxNodeDurationMillis in 1_000L..MAX_NODE_TIMEOUT_MS) {
            "maxNodeDurationMillis must be 1s..5min."
        }
        require(maxPipelineDurationMillis in 1_000L..MAX_PIPELINE_TIMEOUT_MS) {
            "maxPipelineDurationMillis must be 1s..15min."
        }
        val deadlines = calculateDeadlines(plan)
        val originalOrder = plan.nodes.withIndex().associate { it.value.id to it.index }
        val results = linkedMapOf<String, AgentNodeResult>()
        var retainedOutputBytes = 0L
        val pending = plan.nodes.associateByTo(linkedMapOf()) { it.id }
        val running = linkedMapOf<String, Deferred<AgentNodeResult>>()
        val startedNanos = System.nanoTime()
        val pipelineDeadlineNanos = startedNanos +
            maxPipelineDurationMillis.coerceAtMost(Long.MAX_VALUE / 1_000_000L) * 1_000_000L
        var pipelineTimedOut = false

        while (pending.isNotEmpty() || running.isNotEmpty()) {
            // Fail-closed transitive propagation. A->B->C with failed A must not stall at C.
            var propagated: Boolean
            do {
                val blocked = pending.values.filter { node ->
                    node.dependsOn.any { dependency ->
                        val status = results[dependency]?.status
                        status == AgentNodeStatus.FAILED || status == AgentNodeStatus.BLOCKED ||
                            status == AgentNodeStatus.CANCELLED
                    }
                }
                blocked.forEach { node ->
                    pending.remove(node.id)
                    results[node.id] = AgentNodeResult(
                        nodeId = node.id,
                        agentId = node.agentId,
                        status = AgentNodeStatus.BLOCKED,
                        error = "Dependency failed, was cancelled or was blocked."
                    )
                }
                propagated = blocked.isNotEmpty()
            } while (propagated)

            val available = (maxParallel - running.size).coerceAtLeast(0)
            if (available > 0) {
                pending.values.filter { node ->
                    node.dependsOn.all { dep -> results[dep]?.status == AgentNodeStatus.SUCCEEDED }
                }.sortedWith(
                    compareBy<AgentExecutionNode> { deadlines.getValue(it.id) }
                        .thenBy { originalOrder.getValue(it.id) }
                ).take(available).forEach { node ->
                    pending.remove(node.id)
                    // Each running task receives a snapshot of *completed* prerequisite outputs.
                    val completed = node.dependsOn.mapNotNull { dependency ->
                        results[dependency]?.let { dependency to it }
                    }.toMap()
                    var dependencyBytes = 0L
                    for (dependencyResult in completed.values) {
                        if (dependencyBytes > MAX_DEPENDENCY_OUTPUT_BYTES) break
                        val remainingBudget = MAX_DEPENDENCY_OUTPUT_BYTES - dependencyBytes
                        val bytes = Utf8ByteLength.countUpTo(dependencyResult.output, remainingBudget)
                        if (bytes == null) {
                            dependencyBytes = MAX_DEPENDENCY_OUTPUT_BYTES.toLong() + 1L
                            break
                        }
                        dependencyBytes += bytes
                    }
                    if (dependencyBytes > MAX_DEPENDENCY_OUTPUT_BYTES) {
                        results[node.id] = AgentNodeResult(
                            nodeId = node.id,
                            agentId = node.agentId,
                            status = AgentNodeStatus.FAILED,
                            error = "Direct dependency outputs exceeded the node input budget."
                        )
                    } else {
                        running[node.id] = async { runWithRetry(node, completed, maxNodeDurationMillis, executor) }
                    }
                }
            }

            if (running.isEmpty()) {
                if (pending.isNotEmpty()) error("DAG stalled: unresolved dependency.")
                break
            }
            // Start the next ready node as soon as any slot opens (no batch head-of-line blocking).
            val remainingNanos = pipelineDeadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) {
                pipelineTimedOut = true
                break
            }
            val remainingMillis = (remainingNanos / 1_000_000L).coerceAtLeast(1L)
            val completion = withTimeoutOrNull(remainingMillis) {
                select<Pair<String, AgentNodeResult>> {
                    running.forEach { (id, task) -> task.onAwait { id to it } }
                }
            }
            if (completion == null) {
                pipelineTimedOut = true
                break
            }
            val (completedId, result) = completion
            running.remove(completedId)
            val boundedResult = if (result.status == AgentNodeStatus.SUCCEEDED) {
                val outputBytes = Utf8ByteLength.countUpTo(
                    result.output, MAX_NODE_OUTPUT_BYTES.toLong()
                )
                if (outputBytes == null ||
                    retainedOutputBytes + outputBytes > MAX_TOTAL_OUTPUT_BYTES) {
                    result.copy(
                        status = AgentNodeStatus.FAILED,
                        output = "",
                        error = "Agent output exceeded the retained DAG result budget."
                    )
                } else {
                    retainedOutputBytes += outputBytes
                    result
                }
            } else result
            results[completedId] = boundedResult
        }
        if (pipelineTimedOut) {
            running.forEach { (id, task) ->
                task.cancel()
                val node = pending[id] ?: plan.nodes.first { it.id == id }
                results[id] = AgentNodeResult(
                    nodeId = node.id,
                    agentId = node.agentId,
                    status = AgentNodeStatus.CANCELLED,
                    error = "Pipeline execution deadline exceeded.",
                    retryable = false
                )
            }
            running.clear()
            pending.values.forEach { node ->
                results[node.id] = AgentNodeResult(
                    nodeId = node.id,
                    agentId = node.agentId,
                    status = AgentNodeStatus.CANCELLED,
                    error = "Pipeline execution deadline exceeded.",
                    retryable = false
                )
            }
            pending.clear()
        }
        val ordered = plan.nodes.map { results.getValue(it.id) }
        ExecutionReport(
            plan = plan,
            results = ordered,
            success = ordered.all { it.status == AgentNodeStatus.SUCCEEDED },
            durationMs = ((System.nanoTime() - startedNanos).coerceAtLeast(0L)) / 1_000_000L
        )
    }

    private suspend fun runWithRetry(
        node: AgentExecutionNode,
        completed: Map<String, AgentNodeResult>,
        nodeTimeoutMillis: Long,
        executor: suspend (AgentExecutionNode, Map<String, AgentNodeResult>) -> AgentNodeResult
    ): AgentNodeResult {
        var attempts = 0
        var firstStartedAt: Long? = null
        var lastFailure = "Execution failed."
        while (attempts <= node.maxRetries) {
            attempts++
            if (firstStartedAt == null) firstStartedAt = System.currentTimeMillis()
            try {
                val receipt = withTimeoutOrNull(nodeTimeoutMillis) {
                    executor(node, completed)
                }
                if (receipt == null) {
                    lastFailure = "Node execution exceeded its deadline."
                    continue
                }
                // A faulty or hostile adapter cannot forge another DAG node's identity.
                if (receipt.nodeId != node.id || receipt.agentId != node.agentId) {
                    return AgentNodeResult(
                        nodeId = node.id, agentId = node.agentId,
                        status = AgentNodeStatus.FAILED, error = "Executor returned incorrect node identity.",
                        attempts = attempts, startedAt = firstStartedAt,
                        finishedAt = System.currentTimeMillis()
                    )
                }
                if (Utf8ByteLength.countUpTo(receipt.output, MAX_NODE_OUTPUT_BYTES.toLong()) == null) {
                    return AgentNodeResult(
                        nodeId = node.id, agentId = node.agentId,
                        status = AgentNodeStatus.FAILED,
                        error = "Executor output exceeded the node UTF-8 byte limit.",
                        attempts = attempts, startedAt = firstStartedAt,
                        finishedAt = System.currentTimeMillis()
                    )
                }
                when (receipt.status) {
                    AgentNodeStatus.SUCCEEDED -> return receipt.copy(
                        error = null,
                        attempts = attempts,
                        startedAt = receipt.startedAt ?: firstStartedAt,
                        finishedAt = receipt.finishedAt ?: System.currentTimeMillis()
                    )
                    AgentNodeStatus.CANCELLED -> return receipt.copy(
                        output = "",
                        error = "Executor cancelled node.",
                        retryable = false,
                        attempts = attempts,
                        startedAt = receipt.startedAt ?: firstStartedAt,
                        finishedAt = receipt.finishedAt ?: System.currentTimeMillis()
                    )
                    AgentNodeStatus.FAILED -> {
                        if (!receipt.retryable) {
                            return receipt.copy(
                                error = "Executor reported a non-retryable failure.",
                                attempts = attempts,
                                startedAt = receipt.startedAt ?: firstStartedAt,
                                finishedAt = receipt.finishedAt ?: System.currentTimeMillis()
                            )
                        }
                        lastFailure = "Executor reported failure."
                    }
                    AgentNodeStatus.BLOCKED, AgentNodeStatus.PENDING, AgentNodeStatus.RUNNING -> {
                        return AgentNodeResult(
                            nodeId = node.id, agentId = node.agentId,
                            status = AgentNodeStatus.FAILED,
                            error = "Executor returned a non-executable or non-terminal status.",
                            attempts = attempts, startedAt = firstStartedAt,
                            finishedAt = System.currentTimeMillis()
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Do not swallow VM errors or structured coroutine cancellation.
                lastFailure = "Execution error (${failure.javaClass.simpleName})."
            }
        }
        return AgentNodeResult(
            nodeId = node.id, agentId = node.agentId,
            status = AgentNodeStatus.FAILED, error = lastFailure,
            attempts = attempts, startedAt = firstStartedAt,
            finishedAt = System.currentTimeMillis()
        )
    }

    private fun calculateDeadlines(plan: AgentExecutionPlan): Map<String, Long> {
        require(plan.nodes.isNotEmpty() && plan.nodes.size <= 1024) {
            "Execution plan must contain 1..1024 nodes."
        }
        // Validate attacker-controlled identities before any map/set hashing.
        plan.nodes.forEach { node ->
            require(node.id.length <= MAX_IDENTIFIER_CHARS &&
                node.id.matches(IDENTIFIER_PATTERN)) { "Invalid node id." }
            require(node.agentId.length <= MAX_IDENTIFIER_CHARS &&
                node.agentId.matches(IDENTIFIER_PATTERN)) { "Invalid agent id." }
        }
        val byId = plan.nodes.associateBy { it.id }
        require(byId.size == plan.nodes.size) { "Duplicate node id." }
        var totalInputBytes = 0L
        val indegrees = linkedMapOf<String, Int>()
        val successors = mutableMapOf<String, MutableList<String>>()
        plan.nodes.forEach { node ->
            val nodeInputBytes = Utf8ByteLength.countUpTo(node.input, MAX_NODE_INPUT_BYTES.toLong())
            require(nodeInputBytes != null) { "Node input exceeds the UTF-8 byte limit or is malformed." }
            totalInputBytes += nodeInputBytes
            require(totalInputBytes <= MAX_TOTAL_INPUT_BYTES) {
                "Execution plan inputs exceed the total UTF-8 byte limit."
            }
            require(node.maxRetries in 0..5) { "maxRetries must be 0..5." }
            require(node.dependsOn.size <= 64) { "Too many dependencies." }
            require(node.dependsOn.all {
                it.length <= MAX_IDENTIFIER_CHARS && it.matches(IDENTIFIER_PATTERN)
            }) { "Dependency identifier is invalid." }
            require(node.dependsOn.distinct().size == node.dependsOn.size) {
                "Duplicate dependencies."
            }
            require(node.id !in node.dependsOn) { "Self dependency." }
            require(node.dependsOn.all { it in byId }) { "Unknown dependency." }
            indegrees[node.id] = node.dependsOn.size
            node.dependsOn.forEach { dependency ->
                successors.getOrPut(dependency) { mutableListOf() }.add(node.id)
            }
        }
        // Kahn topological traversal avoids unbounded recursive DFS stack consumption.
        val ready = java.util.ArrayDeque<String>(
            plan.nodes.filter { indegrees.getValue(it.id) == 0 }.map { it.id }
        )
        val order = ArrayList<String>(plan.nodes.size)
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            order += id
            successors[id].orEmpty().forEach { child ->
                indegrees[child] = indegrees.getValue(child) - 1
                if (indegrees.getValue(child) == 0) ready.add(child)
            }
        }
        check(order.size == plan.nodes.size) { "Cycle detected." }
        val depth = mutableMapOf<String, Int>()
        order.asReversed().forEach { id ->
            depth[id] = successors[id].orEmpty().maxOfOrNull { child -> depth.getValue(child) + 1 } ?: 0
        }
        val maximumDepth = depth.values.maxOrNull() ?: 0
        return plan.nodes.associate { node ->
            node.id to OmegaXAgentDeadlinePolicy.deadlineForDagNode(
                node.dependsOn.size, depth.getValue(node.id), maximumDepth
            )
        }
    }
    companion object {
        private const val MAX_NODE_INPUT_BYTES = 128 * 1024
        private const val MAX_TOTAL_INPUT_BYTES = 1024 * 1024
        private const val MAX_NODE_OUTPUT_BYTES = 256 * 1024
        private const val MAX_TOTAL_OUTPUT_BYTES = 8 * 1024 * 1024
        private const val MAX_IDENTIFIER_CHARS = 128
        private val IDENTIFIER_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private const val DEFAULT_NODE_TIMEOUT_MS = 120_000L
        private const val DEFAULT_PIPELINE_TIMEOUT_MS = 600_000L
        private const val MAX_NODE_TIMEOUT_MS = 300_000L
        private const val MAX_PIPELINE_TIMEOUT_MS = 900_000L
    }

}
