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
        require(checkpoint.executionId.isNotBlank() && checkpoint.executionId.length <= MAX_ID_CHARS &&
            checkpoint.executionId.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(checkpoint.executionId, MAX_ID_BYTES.toLong()) != null) {
            "Checkpoint execution ID is invalid."
        }
        require(checkpoint.stage.isNotBlank() && checkpoint.stage.length <= MAX_STAGE_CHARS &&
            checkpoint.stage.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(checkpoint.stage, MAX_STAGE_BYTES.toLong()) != null) {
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

    fun load(executionId: String): ExecutionCheckpoint? {
        if (!isValidId(executionId)) return null
        return synchronized(lock) { checkpoints[executionId] }
    }

    fun clear(executionId: String) {
        if (!isValidId(executionId)) return
        synchronized(lock) { checkpoints.remove(executionId) }
    }

    private fun isValidId(value: String): Boolean =
        value.isNotBlank() && value.length <= MAX_ID_CHARS &&
            value.none { it.isISOControl() } &&
            Utf8ByteLength.countUpTo(value, MAX_ID_BYTES.toLong()) != null

    fun size(): Int = synchronized(lock) { checkpoints.size }

    companion object {
        const val MAX_CHECKPOINTS = 256
        const val MAX_PAYLOAD_BYTES = 32 * 1024
        private const val MAX_ID_CHARS = 128
        private const val MAX_ID_BYTES = 512
        private const val MAX_STAGE_BYTES = 256
        private const val MAX_STAGE_CHARS = 64
    }
}
