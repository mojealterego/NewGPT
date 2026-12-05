package com.mojealterego.newgpt.domain.neuromorphic

/**
 * Explicit workload dispatch table. Unknown or not-yet-integrated capabilities fail closed;
 * no payload is interpreted and no adapter is selected by caller-provided strings.
 */
class WorkloadExecutorRouter(
    executors: Map<WorkloadKind, WorkloadExecutor>
) : WorkloadExecutor {
    private val routes = executors.toMap()

    override suspend fun execute(
        request: WorkloadRequest,
        cancellation: WorkloadCancellation
    ): WorkloadResult {
        try {
            request.validate()
        } catch (_: IllegalArgumentException) {
            return WorkloadResult.Failure(
                WorkloadFailure.INVALID_INPUT,
                "Workload request rejected.",
                false,
                0L
            )
        }
        cancellation.throwIfCancelled()
        val executor = routes[request.kind] ?: return WorkloadResult.Failure(
            WorkloadFailure.PERMISSION_DENIED,
            "This workload capability is not enabled.",
            false,
            0L
        )
        return executor.execute(request, cancellation)
    }
}
