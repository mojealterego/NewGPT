package com.mojealterego.newgpt.domain.neuromorphic

import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Bridges the Java P/E dispatcher to the suspendable domain pipeline.
 *
 * The dispatcher owns a dedicated worker per lane; runBlocking is confined to that
 * worker and never invoked from the Android main thread. Cancellation remains
 * cooperative: the pipeline and its ports must observe WorkloadCancellation.
 */
class WorkloadDispatcherBridge(
    private val dispatcher: VirtualDeadlineDispatcher,
    private val executor: WorkloadExecutor,
    private val laneFor: (WorkloadRequest) -> VirtualDeadlineDispatcher.Lane,
    private val virtualDeadlineUs: (WorkloadRequest) -> Long = { 0L },
    private val dispatchBudgetMs: (WorkloadRequest) -> Double = { it.budgetMs.toDouble() }
    private val outbox: WorkloadOutbox? = null
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun execute(request: WorkloadRequest): WorkloadResult {
        try {
            request.validate()
        } catch (invalid: IllegalArgumentException) {
            return WorkloadResult.Failure(
                WorkloadFailure.INVALID_INPUT,
                "Workload request rejected.",
                false,
                0L
            )
        }
        val result = suspendCancellableCoroutine<WorkloadResult> { continuation ->
            val futureRef = AtomicReference<java.util.concurrent.CompletableFuture<VirtualDeadlineDispatcher.Receipt<WorkloadResult>>?>()
            val future = try {
                dispatcher.submitCancellable(
                    laneFor(request),
                    virtualDeadlineUs(request),
                    dispatchBudgetMs(request)
                ) { signal ->
                    val cancellation = WorkloadCancellation { signal.isCancellationRequested() }
                    runBlocking {
                        executor.execute(request, cancellation)
                    }
                }
            } catch (rejected: java.util.concurrent.RejectedExecutionException) {
                continuation.resume(
                    WorkloadResult.Failure(
                        WorkloadFailure.OFFLINE,
                        "Workload dispatcher is unavailable.",
                        true,
                        0L
                    )
                )
                return@suspendCancellableCoroutine
            } catch (invalid: IllegalArgumentException) {
                continuation.resume(
                    WorkloadResult.Failure(
                        WorkloadFailure.INVALID_INPUT,
                        "Workload dispatch policy rejected the request.",
                        false,
                        0L
                    )
                )
                return@suspendCancellableCoroutine
            } catch (policyFailure: RuntimeException) {
                // A policy callback is application code; never leak its exception across
                // the suspend boundary or expose its message (which may contain input data).
                continuation.resume(
                    WorkloadResult.Failure(
                        WorkloadFailure.TRANSIENT,
                        "Workload dispatch policy failed.",
                        true,
                        0L
                    )
                )
                return@suspendCancellableCoroutine
            }

            futureRef.set(future)
            if (!continuation.isActive) future.cancel(false)
            continuation.invokeOnCancellation {
                futureRef.get()?.cancel(false)
            }
            future.whenComplete { receipt, failure ->
                if (!continuation.isActive) return@whenComplete
                val result = when {
                    failure != null -> {
                        val cause = (failure as? CompletionException)?.cause ?: failure
                        if (cause is CancellationException) {
                            WorkloadResult.Failure(WorkloadFailure.CANCELLED, "Workload cancelled.", false, 0L)
                        } else {
                            WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "Dispatcher task failed.", true, 0L)
                        }
                    }
                    receipt == null -> WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "Dispatcher returned no receipt.", true, 0L)
                    receipt.outcome == VirtualDeadlineDispatcher.Outcome.LATE ->
                        WorkloadResult.Failure(WorkloadFailure.TIMEOUT, "Dispatcher execution budget exceeded.", true, receipt.elapsedMs.toLong().coerceAtLeast(0L))
                    receipt.outcome == VirtualDeadlineDispatcher.Outcome.CANCELLED ->
                        WorkloadResult.Failure(WorkloadFailure.CANCELLED, "Workload cancelled.", false, receipt.elapsedMs.toLong().coerceAtLeast(0L))
                    receipt.value != null -> receipt.value
                    else -> WorkloadResult.Failure(WorkloadFailure.TRANSIENT, "Dispatcher returned an invalid result.", true, 0L)
                }
                continuation.resume(result)
            }
        }
        val durableOutbox = outbox ?: return result
        if (result !is WorkloadResult.Failure || !result.retryable) return result
        if (!request.allowOfflinePersistence) {
            return result.copy(
                safeMessage = "Retryable workload failed; payload was not queued without explicit offline-persistence consent."
            )
        }
        val queued = try {
            durableOutbox.enqueue(request, clock())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return WorkloadResult.Failure(
                WorkloadFailure.OFFLINE,
                "Dispatcher is unavailable and durable queue storage failed.",
                true,
                result.elapsedMs
            )
        }
        return when (queued) {
            WorkloadEnqueueResult.ENQUEUED, WorkloadEnqueueResult.ALREADY_QUEUED ->
                result.copy(safeMessage = "Retryable workload failure; request was stored for offline replay.")
            WorkloadEnqueueResult.KEY_CONFLICT ->
                WorkloadResult.Failure(
                    WorkloadFailure.CONFLICT,
                    "Offline queue idempotency key conflict.",
                    false,
                    result.elapsedMs
                )
            WorkloadEnqueueResult.ALREADY_DEAD ->
                WorkloadResult.Failure(
                    WorkloadFailure.CONFLICT,
                    "Offline request already reached its terminal retry limit.",
                    false,
                    result.elapsedMs
                )
            WorkloadEnqueueResult.CAPACITY_REACHED ->
                WorkloadResult.Failure(
                    WorkloadFailure.OFFLINE,
                    "Offline queue capacity reached; workload was not stored.",
                    true,
                    result.elapsedMs
                )
            WorkloadEnqueueResult.CONSENT_REQUIRED ->
                WorkloadResult.Failure(
                    WorkloadFailure.PERMISSION_DENIED,
                    "Offline payload persistence requires explicit consent.",
                    false,
                    result.elapsedMs
                )
        }
    }
}
