package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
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
        require(checkpoint.executionId.isNotBlank() && checkpoint.executionId.length <= MAX_ID_CHARS) {
            "Checkpoint execution ID is invalid."
        }
        require(checkpoint.stage.isNotBlank() && checkpoint.stage.length <= MAX_STAGE_CHARS) {
            "Checkpoint stage is invalid."
        }
        require(checkpoint.createdAt >= 0L) { "Checkpoint timestamp is invalid." }
        require(Utf8ByteLength.countUpTo(checkpoint.payload, MAX_PAYLOAD_BYTES.toLong()) != null) {
            "Checkpoint payload exceeds its UTF-8 byte budget or is malformed."
        }
        // Re-saving a run refreshes its retention order; payload size is capped
        // so the bounded entry count also yields a predictable memory ceiling.
        checkpoints.remove(checkpoint.executionId)
        checkpoints[checkpoint.executionId] = checkpoint
        while (checkpoints.size > MAX_CHECKPOINTS) {
            val oldestId = checkpoints.keys.firstOrNull() ?: break
            checkpoints.remove(oldestId)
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
        const val MAX_PAYLOAD_BYTES = 32 * 1024
        private const val MAX_ID_CHARS = 128
        private const val MAX_STAGE_CHARS = 64
    }
}
