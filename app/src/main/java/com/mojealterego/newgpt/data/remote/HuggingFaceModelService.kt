package com.mojealterego.newgpt.data.remote

import android.content.Context
import android.os.StatFs
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HuggingFaceModelService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: HttpClient
) {
    private val downloadMutex = Mutex()

    suspend fun download(
        repoId: String,
        fileName: String,
        revision: String,
        token: String?,
        onProgress: (Long, Long?) -> Unit
    ): File = withContext(Dispatchers.IO) {
        validateRepoId(repoId)
        validateRepoPath(fileName)
        val revisionName = revision.ifBlank { "main" }
        validateRevision(revisionName)
        validateToken(token)

        val modelDirectory = File(context.filesDir, "models")
        require(modelDirectory.exists() || modelDirectory.mkdirs()) {
            "Model storage directory could not be created."
        }
        val safeBasename = fileName.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        require(safeBasename.isNotBlank() && safeBasename.length <= MAX_BASENAME_CHARS &&
            safeBasename.endsWith(".gguf", ignoreCase = true)) {
            "Model filename must be a bounded .gguf file."
        }
        val stablePrefix = sha256("$repoId\u0000$revisionName\u0000$fileName").take(20)
        val destination = File(modelDirectory, "$stablePrefix-$safeBasename")
        val temporary = File(modelDirectory, "$stablePrefix.download")
        downloadMutex.withLock {
            val url = "https://huggingface.co/$repoId/resolve/" +
                encodePath(revisionName) + "/" + encodePath(fileName)
            val response = fetchModelResponse(url, token)
            val channel = response.bodyAsChannel()
            try {
                check(response.status.value == 200) {
                    "Hugging Face model endpoint did not return a complete successful response."
                }
                val total = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                require(total == null || total in 1L..MAX_MODEL_BYTES) {
                    "Model download exceeds the safe file-size limit."
                }
                val available = StatFs(modelDirectory.path).availableBytes
                val usableBytes = (available - STORAGE_RESERVE_BYTES).coerceAtLeast(0L)
                require(usableBytes > 0L && (total == null || total <= usableBytes)) {
                    "Insufficient free storage for the model download."
                }
                temporary.delete()
                var written = 0L
                try {
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (!channel.isClosedForRead) {
                            val count = channel.readAvailable(buffer, 0, buffer.size)
                            if (count < 0) break
                            if (count == 0) continue
                            written += count
                            if (written > MAX_MODEL_BYTES || written > usableBytes ||
                                (total != null && written > total)) {
                                throw IllegalStateException(
                                    "Model download exceeded the declared or available storage limit."
                                )
                            }
                            output.write(buffer, 0, count)
                            onProgress(written, total)
                        }
                    }
                    require(written >= GGUF_HEADER_BYTES && (total == null || written == total)) {
                        "Model download ended before a complete GGUF file was received."
                    }
                    require(hasGgufHeader(temporary)) {
                        "Downloaded file does not have a GGUF header."
                    }
                    Files.move(
                        temporary.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    destination
                } catch (failure: Exception) {
                    temporary.delete()
                    throw failure
                } catch (failure: Error) {
                    temporary.delete()
                    throw failure
                }
            } finally {
                channel.cancel()
            }
        }
    }

    private suspend fun fetchModelResponse(initialUrl: String, token: String?): HttpResponse {
        var current = URI(initialUrl)
        repeat(MAX_REDIRECTS + 1) { hop ->
            validateRedirectTarget(current)
            val response = client.get(current.toASCIIString()) {
                // A repository token is sent only to the canonical Hugging Face
                // origin, never to signed CDN/Xet redirect targets.
                if (current.host.equals("huggingface.co", ignoreCase = true) &&
                    !token.isNullOrBlank()) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
            }
            if (response.status.value == 200) return response
            if (response.status.value !in REDIRECT_STATUSES || hop == MAX_REDIRECTS) {
                response.bodyAsChannel().cancel()
                error("Hugging Face model download failed with HTTP ${response.status.value}.")
            }
            val location = response.headers[HttpHeaders.Location]
                ?: run {
                    response.bodyAsChannel().cancel()
                    error("Hugging Face redirect omitted its Location header.")
                }
            val next = current.resolve(location)
            response.bodyAsChannel().cancel()
            validateRedirectTarget(next)
            current = next
        }
        error("Hugging Face redirect limit exceeded.")
    }

    private fun validateRedirectTarget(uri: URI) {
        require(isTrustedRedirect(uri)) {
            "Model redirect target is outside the trusted HTTPS host set."
        }
    }

    private fun validateRepoId(value: String) {
        val parts = value.split('/')
        require(value.length <= MAX_REPO_ID_CHARS && parts.size == 2 &&
            parts.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")) &&
                it != "." && it != ".." }) {
            "Invalid Hugging Face repository ID."
        }
    }

    private fun validateRepoPath(value: String) {
        require(value.length in 1..MAX_REPO_PATH_CHARS && !value.startsWith('/') &&
            !value.startsWith('\\') && !value.contains('\\') &&
            value.split('/').all { segment ->
                segment.isNotEmpty() && segment != "." && segment != ".." &&
                    segment.none { it.isISOControl() || it == ':' }
            }) { "Invalid model repository path." }
    }

    private fun validateRevision(value: String) {
        require(value.length in 1..MAX_REVISION_CHARS && !value.startsWith('/') &&
            !value.endsWith('/') && !value.contains("..") &&
            value.split('/').all { segment ->
                segment.isNotEmpty() && segment != "." && segment != ".." &&
                    segment.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}"))
            }) { "Invalid model revision." }
    }

    private fun validateToken(value: String?) {
        if (value.isNullOrBlank()) return
        require(value.length <= MAX_TOKEN_CHARS && value.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, MAX_TOKEN_CHARS.toLong()
            ) != null) { "Hugging Face token is invalid." }
    }

    private fun encodePath(value: String): String =
        value.split('/').joinToString("/") {
            URLEncoder.encode(it, Charsets.UTF_8.name()).replace("+", "%20")
        }

    private fun hasGgufHeader(file: File): Boolean =
        file.inputStream().use { input ->
            val header = ByteArray(GGUF_HEADER_BYTES)
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) return false
                offset += count
            }
            header.contentEquals(GGUF_MAGIC)
        }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        internal fun isTrustedRedirect(uri: URI): Boolean {
            val host = uri.host?.lowercase() ?: return false
            val allowedHost = host == "huggingface.co" || host.endsWith(".huggingface.co") ||
                host == "hf.co" || host.endsWith(".hf.co") || host.endsWith(".xethub.hf.co")
            return uri.scheme.equals("https", true) && uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port == 443) && allowedHost &&
                !host.startsWith("[") && !host.all { it.isDigit() || it == '.' }
        }

        private const val GGUF_HEADER_BYTES = 4
        private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
        const val MAX_REDIRECTS = 5
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        const val MAX_MODEL_BYTES = 20L * 1024L * 1024L * 1024L
        const val STORAGE_RESERVE_BYTES = 100L * 1024L * 1024L
        const val MAX_REPO_ID_CHARS = 193
        const val MAX_REPO_PATH_CHARS = 512
        const val MAX_REVISION_CHARS = 128
        const val MAX_TOKEN_CHARS = 8_192
        const val MAX_BASENAME_CHARS = 180
    }
}
