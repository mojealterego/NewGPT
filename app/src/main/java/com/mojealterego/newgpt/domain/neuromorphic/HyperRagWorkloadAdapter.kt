package com.mojealterego.newgpt.domain.neuromorphic

import java.security.MessageDigest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** Narrow capability boundary: this adapter can index only HyperRAG documents. */
fun interface HyperRagIndexPort {
    suspend fun index(
        scopeId: String,
        epoch: Long,
        payloadUtf8: String,
        cancellation: WorkloadCancellation
    ): String
}

/**
 * Storage port must atomically deduplicate by (scopeId, epoch, idempotencyKey),
 * replay identical requests and return CONFLICT for a different fingerprint.
 * Implementations are responsible for durable/offline-first persistence.
 */
interface WorkloadIdempotencyLedger {
    suspend fun executeOnce(
        scopeId: String,
        epoch: Long,
        idempotencyKey: String,
        fingerprint: String,
        operation: suspend () -> WorkloadResult
    ): WorkloadResult
}

class HyperRagWorkloadAdapter(
    private val index: HyperRagIndexPort,
    private val ledger: WorkloadIdempotencyLedger
) : WorkloadExecutor {
    override suspend fun execute(
        request: WorkloadRequest,
        cancellation: WorkloadCancellation
    ): WorkloadResult {
        val started = System.nanoTime()
        try {
            request.validate()
            if (request.kind != WorkloadKind.HYPERRAG_INDEX) {
                return failure(WorkloadFailure.INVALID_INPUT, "Unsupported workload kind.", false, started)
            }
            cancellation.throwIfCancelled()
            val fingerprint = fingerprint(request)
            return withTimeout(request.budgetMs) {
                ledger.executeOnce(
                    request.scopeId,
                    request.epoch,
                    request.idempotencyKey,
                    fingerprint
                ) {
                    cancellation.throwIfCancelled()
                    val output = index.index(
                        request.scopeId,
                        request.epoch,
                        request.payloadUtf8,
                        cancellation
                    )
                    cancellation.throwIfCancelled()
                    WorkloadResult.Success(truncateUtf8(output, WorkloadRequest.MAX_OUTPUT_BYTES), elapsedMs(started))
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.TIMEOUT, "HyperRAG workload timed out.", true, started)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.CANCELLED, "Workload cancelled.", false, started)
        } catch (invalid: IllegalArgumentException) {
            return failure(WorkloadFailure.INVALID_INPUT, "Workload request rejected.", false, started)
        } catch (error: HyperRagAdapterException) {
            return failure(error.reason, error.safeMessage, error.retryable, started)
        } catch (error: Exception) {
            // Never leak provider/file/payload details into logs or result text.
            return failure(WorkloadFailure.TRANSIENT, "HyperRAG adapter failed.", true, started)
        }
    }

    private fun failure(
        reason: WorkloadFailure,
        message: String,
        retryable: Boolean,
        started: Long
    ) = WorkloadResult.Failure(reason, message.take(256), retryable, elapsedMs(started))

    private fun elapsedMs(started: Long): Long =
        ((System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L)

    private fun truncateUtf8(value: String, maximumBytes: Int): String {
        val result = StringBuilder()
        var offset = 0
        var used = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            val bytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
            if (used + bytes > maximumBytes) break
            result.appendCodePoint(codePoint)
            used += bytes
            offset += Character.charCount(codePoint)
        }
        return result.toString()
    }

    private fun fingerprint(request: WorkloadRequest): String {
        val canonical = listOf(
            request.kind.name,
            request.mode.name,
            request.payloadUtf8
        ).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}

class HyperRagAdapterException(
    val reason: WorkloadFailure,
    val safeMessage: String,
    val retryable: Boolean
) : Exception(safeMessage) {
    init {
        require(safeMessage.length <= 256)
        require(reason != WorkloadFailure.CANCELLED || !retryable)
        require(reason != WorkloadFailure.INVALID_INPUT &&
            reason != WorkloadFailure.PERMISSION_DENIED || !retryable)
    }
}
