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

/** Read-only source analysis port. It must not compile, execute, or mutate workspace files. */
fun interface IdeAnalysisPort {
    suspend fun analyze(workspaceId: String, relativePath: String, sourceUtf8: String, epoch: Long, cancellation: WorkloadCancellation): String
}

class IdeAnalysisWorkloadAdapter(
    private val analysis: IdeAnalysisPort,
    private val ledger: WorkloadIdempotencyLedger
) : WorkloadExecutor {
    private val parser = Json { isLenient = false; ignoreUnknownKeys = false }

    override suspend fun execute(request: WorkloadRequest, cancellation: WorkloadCancellation): WorkloadResult {
        val started = System.nanoTime()
        try {
            request.validate()
            if (request.kind != WorkloadKind.IDE_ANALYSIS) {
                return failure(WorkloadFailure.INVALID_INPUT, "Unsupported workload kind.", false, started)
            }
            cancellation.throwIfCancelled()
            val payload = parser.decodeFromString<JsonObject>(request.payloadUtf8)
            require(payload.keys == setOf("workspaceId", "relativePath", "sourceUtf8")) { "Invalid IDE payload fields." }
            val workspace = payload.getValue("workspaceId").jsonPrimitive.content
            val relativePath = payload.getValue("relativePath").jsonPrimitive.content
            val source = payload.getValue("sourceUtf8").jsonPrimitive.content
            require(workspace == request.scopeId) { "Workspace scope mismatch." }
            validateRelativePath(relativePath)
            require(source.toByteArray(Charsets.UTF_8).size <= WorkloadRequest.MAX_INPUT_BYTES) { "Source exceeds input limit." }
            val fingerprint = fingerprint(relativePath, source, request.mode)
            return withTimeout(request.budgetMs) {
                ledger.executeOnce(request.scopeId, request.epoch, request.idempotencyKey, fingerprint) {
                    cancellation.throwIfCancelled()
                    val output = analysis.analyze(workspace, relativePath, source, request.epoch, cancellation)
                    cancellation.throwIfCancelled()
                    WorkloadResult.Success(truncateUtf8(output, WorkloadRequest.MAX_OUTPUT_BYTES), elapsedMs(started))
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.TIMEOUT, "IDE analysis timed out.", true, started)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(WorkloadFailure.CANCELLED, "IDE analysis cancelled.", false, started)
        } catch (invalid: SerializationException) {
            return failure(WorkloadFailure.INVALID_INPUT, "IDE workload rejected.", false, started)
        } catch (invalid: IllegalArgumentException) {
            return failure(WorkloadFailure.INVALID_INPUT, "IDE workload rejected.", false, started)
        } catch (backend: IdeAdapterException) {
            return failure(backend.reason, backend.safeMessage, backend.retryable, started)
        } catch (backend: Exception) {
            return failure(WorkloadFailure.TRANSIENT, "IDE analysis backend failed.", true, started)
        }
    }

    private fun validateRelativePath(path: String) {
        require(path.isNotBlank() && path.length <= 512) { "Invalid path length." }
        require(!path.startsWith('/') && '\\' !in path && ':' !in path) { "Path must be relative and normalized." }
        val segments = path.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) { "Path traversal rejected." }
        val extension = segments.last().substringAfterLast('.', "").lowercase()
        require(extension in ALLOWED_EXTENSIONS) { "Unsupported source extension." }
    }

    private fun fingerprint(path: String, source: String, mode: WorkloadExecutionMode): String {
        val bytes = (mode.name + "\u0000" + path + "\u0000" + source).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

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
        private val ALLOWED_EXTENSIONS = setOf("kt", "java", "kts", "gradle", "py", "js", "jsx", "ts", "tsx", "json", "xml", "md", "txt", "yaml", "yml", "c", "h", "cpp", "hpp", "rs", "go", "swift")
    }
}

class IdeAdapterException(val reason: WorkloadFailure, val safeMessage: String, val retryable: Boolean) : Exception(safeMessage) {
    init {
        require(safeMessage.length <= 256)
        require(reason != WorkloadFailure.CANCELLED || !retryable)
        require(reason != WorkloadFailure.INVALID_INPUT && reason != WorkloadFailure.PERMISSION_DENIED || !retryable)
    }
}
