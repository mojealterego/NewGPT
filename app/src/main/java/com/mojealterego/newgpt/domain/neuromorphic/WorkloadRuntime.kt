package com.mojealterego.newgpt.domain.neuromorphic

import javax.inject.Inject
import javax.inject.Singleton

/** Application-facing workload entry point; all execution passes through policy and durable replay. */
@Singleton
class WorkloadRuntime @Inject constructor(
    private val dispatcherBridge: WorkloadDispatcherBridge,
    private val outboxReplayer: WorkloadOutboxReplayer,
    private val dispatcher: VirtualDeadlineDispatcher
) {
    suspend fun submit(request: WorkloadRequest): WorkloadResult =
        dispatcherBridge.execute(request)

    suspend fun replayPending(maxItems: Int = WorkloadOutboxReplayer.DEFAULT_BATCH_SIZE): WorkloadReplaySummary =
        outboxReplayer.replayBatch(maxItems = maxItems)

    /** Explicit process/test shutdown hook; dispatcher workers are daemon threads. */
    fun close() {
        dispatcher.close()
    }
}
