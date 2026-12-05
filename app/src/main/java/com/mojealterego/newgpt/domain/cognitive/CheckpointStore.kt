package com.mojealterego.newgpt.domain.cognitive

import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ExecutionCheckpoint(
    val executionId: String,
    val stage: String,
    val payload: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Singleton
class CheckpointStore @Inject constructor() {
    private val lock = Any()
    private val checkpoints = linkedMapOf<String, ExecutionCheckpoint>()

    fun save(checkpoint: ExecutionCheckpoint) = synchronized(lock) {
        checkpoints[checkpoint.executionId] = checkpoint
        while (checkpoints.size > MAX_CHECKPOINTS) {
            val oldest = checkpoints.values.minByOrNull { it.createdAt } ?: break
            checkpoints.remove(oldest.executionId)
        }
    }

    fun load(executionId: String): ExecutionCheckpoint? = synchronized(lock) {
        checkpoints[executionId]
    }

    fun clear(executionId: String) = synchronized(lock) {
        checkpoints.remove(executionId)
    }

    fun size(): Int = synchronized(lock) { checkpoints.size }

    companion object {
        const val MAX_CHECKPOINTS = 256
    }
}
