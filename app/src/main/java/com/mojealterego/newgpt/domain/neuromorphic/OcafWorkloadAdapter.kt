package com.mojealterego.newgpt.domain.neuromorphic

import java.security.MessageDigest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Typed boundary for OCAF agent work; actual operation authorization stays in the backend registry. */
fun interface OcafTaskPort {
    suspend fun execute(scopeId: String, epoch: Long, taskType: String, payloadUtf8: String, cancellation: WorkloadCancellation): String
}

class OcafWorkloadAdapter(
    private val tasks: OcafTaskPort,
    private val ledger: WorkloadIdempotencyLedger
) : WorkloadExecutor {
    private val parser = Json { isLenient = false; ignoreUnknownKeys = false }

    override suspend fun execute(request: WorkloadRequest, cancellation: WorkloadCancellation): WorkloadResult {
        val started = System.nanoTime()
        try {
            request.validate()
            if (request.kind != WorkloadKind.OCAF_TASK) {
                return failure(WorkloadFailure.INVALID_INPUT, "Unsupported workload kind.", false, started)
            }
            cancellation.throwIfCancelled()
            val json = parser.decodeFromString<JsonObject>(request.payloadUtf8)
            require(json.keys == setOf("taskType", "payloadUtf8")) { "Invalid OCAF payload fields." }
            val taskType = json.getValue("taskType").jsonPrimitive.content
            val payload = json.getValue("payloadUtf8").jsonPrimitive.content
            require(taskType.matches(TASK_TYPE_PATTERN)) { "Invalid task type." }
            require(payload.toByteArray(Charsets.UTF_8).size <= WorkloadRequest.MAX_INPUT_BYTES) { "OCAF payload exceeds input limit." }
            val fingerprint = fingerprint(taskType, payload, request.mode)
            return withTimeout(request.budgetMs) {
                ledger.executeOnce(request.scopeId, request.epoch, request.idempotencyKey, fingerprint) {
                    cancellation.throwIfCancelled()
                    val output = tasks.execute(request.scopeId, request.epoch, taskType, payload, cancellation)
                    cancellation.throwIfCancelled()
                    WorkloadResult.Success(truncateUtf8(output, WorkloadRequest.MAX_OUTPUT_BYTES), elapsedMs(started))
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.TIMEOUT, "OCAF task timed out.", true, started)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.CANCELLED, "OCAF task cancelled.", false, started)
        } catch (invalid: SerializationException) {
            return failure(WorkloadFailure.INVALID_INPUT, "OCAF workload rejected.", false, started)
        } catch (invalid: IllegalArgumentException) {
            return failure(WorkloadFailure.INVALID_INPUT, "OCAF workload rejected.", false, started)
        } catch (backend: OcafAdapterException) {
            return failure(backend.reason, backend.safeMessage, backend.retryable, started)
        } catch (backend: Exception) {
            return failure(WorkloadFailure.TRANSIENT, "OCAF task backend failed.", true, started)
        }
    }

    private fun fingerprint(type: String, payload: String, mode: WorkloadExecutionMode): String =
        MessageDigest.getInstance("SHA-256").digest((mode.name + "\u0000" + type + "\u0000" + payload).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun truncateUtf8(value: String, maximumBytes: Int): String {
        val result = StringBuilder(); var offset = 0; var used = 0
        while (offset < value.length) {
            val point = value.codePointAt(offset)
            val bytes = String(Character.toChars(point)).toByteArray(Charsets.UTF_8).size
            if (used + bytes > maximumBytes) break
            result.appendCodePoint(point); used += bytes; offset += Character.charCount(point)
        }
        return result.toString()
    }

    private fun elapsedMs(started: Long) = ((System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L)
    private fun failure(reason: WorkloadFailure, message: String, retryable: Boolean, started: Long) =
        WorkloadResult.Failure(reason, message, retryable, elapsedMs(started))

    companion object {
        private val TASK_TYPE_PATTERN = Regex("[a-z][a-z0-9._-]{0,63}")
    }
}

class OcafAdapterException(val reason: WorkloadFailure, val safeMessage: String, val retryable: Boolean) : Exception(safeMessage) {
    init {
        require(safeMessage.length <= 256)
        require(reason != WorkloadFailure.CANCELLED || !retryable)
        require(reason != WorkloadFailure.INVALID_INPUT && reason != WorkloadFailure.PERMISSION_DENIED || !retryable)
    }
}
