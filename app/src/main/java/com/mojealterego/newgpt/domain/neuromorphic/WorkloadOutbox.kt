package com.mojealterego.newgpt.domain.neuromorphic

/** Durable, retry-safe local queue for workloads that cannot run while offline or saturated. */
data class WorkloadOutboxLease(
    val request: WorkloadRequest,
    val leaseToken: String,
    val attempt: Int,
    val leaseUntilEpochMs: Long
)

enum class WorkloadEnqueueResult { ENQUEUED, ALREADY_QUEUED, ALREADY_DEAD, KEY_CONFLICT, CAPACITY_REACHED, CONSENT_REQUIRED }

interface WorkloadOutbox {
    suspend fun enqueue(request: WorkloadRequest, nowEpochMs: Long): WorkloadEnqueueResult
    suspend fun claimNext(nowEpochMs: Long, leaseDurationMs: Long): WorkloadOutboxLease?
    suspend fun complete(lease: WorkloadOutboxLease): Boolean
    /** Retryable failure: backoff and return to queue, or transition to DEAD after maxAttempts. */
    suspend fun fail(lease: WorkloadOutboxLease, failure: WorkloadFailure, retryable: Boolean, retryAtEpochMs: Long): Boolean
    suspend fun release(lease: WorkloadOutboxLease, nowEpochMs: Long): Boolean
    suspend fun queuedCount(): Int
    suspend fun deadCount(): Int
}

data class WorkloadReplaySummary(
    val claimed: Int,
    val completed: Int,
    val deferred: Int,
    val dead: Int
)
