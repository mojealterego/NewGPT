package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.cognitive.ToolCallGuard
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.core.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WebAccessService @Inject constructor(
    private val client: HttpClient,
    private val guard: ToolCallGuard
) {
    private val urlPattern = Regex("""https?://[^\s<>]+""", RegexOption.IGNORE_CASE)

    suspend fun fetchUrlFromPrompt(prompt: String): String? {
        val url = urlPattern.find(prompt)?.value?.trimEnd('.', ',', ')', ']', '}', ';') ?: return null
        return fetch(url)
    }

    suspend fun fetch(url: String): String {
        val safeUrl = try {
            withTimeout(URL_VALIDATION_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { guard.validateHttpUrl(url).getOrThrow() }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("Outbound URL validation timed out.", timeout)
        }
        val response = client.get(safeUrl) {
            header(HttpHeaders.UserAgent, "NewGPT-Mojealterego/2.0")
        }
        val body = response.bodyAsChannel()
        if (!response.status.isSuccess()) {
            body.cancel()
            throw IllegalStateException("Web fetch returned a non-success status.")
        }
        val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declaredLength != null && declaredLength > MAX_HTML_BYTES) {
            body.cancel()
            throw IllegalStateException("Web response exceeds the content limit.")
        }
        val packet = body.readRemaining(MAX_HTML_BYTES + 1L)
        val bytes = packet.readBytes()
        if (bytes.size > MAX_HTML_BYTES) {
            body.cancel()
            throw IllegalStateException("Web response exceeds the content limit.")
        }
        val html = String(bytes, Charsets.UTF_8)

        return html
            .replace(Regex("(?is)<script.*?</script>"), " ")
            .replace(Regex("(?is)<style.*?</style>"), " ")
            .replace(Regex("(?is)<[^>]+>"), " ")
            .replace(Regex("&nbsp;"), " ")
            .replace(Regex("&amp;"), "&")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .let { Utf8ByteLength.truncateToCodePoints(it, MAX_EXTRACTED_CHARS) }
    }

    companion object {
        private const val URL_VALIDATION_TIMEOUT_MS = 5_000L
        private const val MAX_HTML_BYTES = 512 * 1024
        private const val MAX_EXTRACTED_CHARS = 20_000
    }
}
