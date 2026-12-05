package com.mojealterego.newgpt.domain.neuromorphic

import com.mojealterego.newgpt.domain.util.Utf8ByteLength

/**
 * Stable domain boundary for application workloads scheduled through the P/E runtime.
 * Payloads are opaque UTF-8 data: admission policy must never inspect their contents.
 */
enum class WorkloadKind { HYPERRAG_INDEX, IDE_ANALYSIS, OCAF_TASK }
enum class WorkloadExecutionMode { STATELESS, STATEFUL_SCOPED }

data class WorkloadRequest(
    val workloadId: String,
    val idempotencyKey: String,
    val kind: WorkloadKind,
    val scopeId: String,
    val epoch: Long,
    val mode: WorkloadExecutionMode,
    val payloadUtf8: String,
    val budgetMs: Long,
    val maxAttempts: Int = 1,
    /** Explicit consent to persist opaque input payloads in the app-private outbox. */
    val allowOfflinePersistence: Boolean = false
) {
    override fun toString(): String =
        "WorkloadRequest(workloadId=" + workloadId + ", idempotencyKey=" + idempotencyKey +
            ", kind=" + kind + ", scopeId=" + scopeId + ", epoch=" + epoch + ", mode=" + mode +
            ", payloadChars=" + payloadUtf8.length + ", budgetMs=" + budgetMs +
            ", maxAttempts=" + maxAttempts + ", allowOfflinePersistence=" + allowOfflinePersistence + ")"

    fun validate() {
        require(workloadId.length <= MAX_IDENTIFIER_CHARS && workloadId.matches(ID_PATTERN)) {
            "Invalid workloadId."
        }
        require(idempotencyKey.length <= MAX_IDENTIFIER_CHARS &&
            idempotencyKey.matches(IDEMPOTENCY_PATTERN)) {
            "Invalid idempotencyKey."
        }
        require(scopeId.length <= MAX_IDENTIFIER_CHARS && scopeId.matches(SCOPE_PATTERN)) {
            "Invalid scopeId."
        }
        require(epoch >= 0L) { "epoch must be non-negative." }
        require(payloadUtf8.isNotEmpty() && Utf8ByteLength.countUpTo(payloadUtf8, MAX_INPUT_BYTES.toLong()) != null) {
            "Payload must contain 1..$MAX_INPUT_BYTES UTF-8 bytes."
        }
        require(budgetMs in 1L..MAX_BUDGET_MS) { "budgetMs must be 1..$MAX_BUDGET_MS." }
        require(maxAttempts in 1..MAX_ATTEMPTS) { "maxAttempts must be 1..$MAX_ATTEMPTS." }
    }

    companion object {
        const val MAX_IDENTIFIER_CHARS = 128
        const val MAX_INPUT_BYTES = 262_144
        const val MAX_OUTPUT_BYTES = 1_048_576
        const val MAX_BUDGET_MS = 120_000L
        const val MAX_ATTEMPTS = 5
        private val ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val IDEMPOTENCY_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
        private val SCOPE_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }
}

enum class WorkloadFailure {
    OFFLINE, TIMEOUT, TRANSIENT, CONFLICT, INVALID_INPUT, PERMISSION_DENIED, CANCELLED
}

sealed interface WorkloadResult {
    data class Success(val outputUtf8: String, val elapsedMs: Long) : WorkloadResult {
        init {
            require(elapsedMs >= 0L) { "elapsedMs must be non-negative." }
            require(Utf8ByteLength.countUpTo(outputUtf8, WorkloadRequest.MAX_OUTPUT_BYTES.toLong()) != null) {
                "Output exceeds the contract limit."
            }
        }
    }

    data class Failure(
        val reason: WorkloadFailure,
        val safeMessage: String,
        val retryable: Boolean,
        val elapsedMs: Long
    ) : WorkloadResult {
        init {
            require(safeMessage.length <= 256) { "safeMessage is too long." }
            require(elapsedMs >= 0L) { "elapsedMs must be non-negative." }
            require(reason != WorkloadFailure.CANCELLED || !retryable) {
                "Cancellation must not be retried."
            }
            require(reason != WorkloadFailure.INVALID_INPUT &&
                reason != WorkloadFailure.PERMISSION_DENIED || !retryable) {
                "Permanent failures must not be retried."
            }
        }
    }
}

/** Cooperative cancellation port; adapters must check it before and during work. */
fun interface WorkloadCancellation {
    fun isCancellationRequested(): Boolean

    fun throwIfCancelled() {
        if (isCancellationRequested()) throw java.util.concurrent.CancellationException("Workload cancelled.")
    }
}

/** Domain port. Implementations must deduplicate idempotencyKey within scopeId + epoch. */
fun interface WorkloadExecutor {
    suspend fun execute(request: WorkloadRequest, cancellation: WorkloadCancellation): WorkloadResult
}
