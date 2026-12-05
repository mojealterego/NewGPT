package com.mojealterego.newgpt.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.net.URI
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class ElevenSpeechRequest(val text: String, val model_id: String = "eleven_multilingual_v2")
@Serializable
private data class ElevenMusicRequest(val prompt: String, val model_id: String = "music_v2_5", val music_length_ms: Int? = null)
@Serializable
private data class XaiVideoRequest(
    val model: String = "grok-imagine-video-1.5",
    val prompt: String,
    val duration: Int = 6,
    val aspect_ratio: String = "16:9",
    val resolution: String = "720p"
)
@Serializable private data class XaiVideoStart(val request_id: String)
@Serializable private data class XaiVideoResult(val status: String, val video: XaiVideoOutput? = null)
@Serializable private data class XaiVideoOutput(val url: String)
@Serializable private data class CanvaDesignType(val type: String, val name: String)
@Serializable private data class CanvaCreateRequest(
    val type: String = "type_and_asset",
    val design_type: CanvaDesignType,
    val title: String
)
@Serializable private data class CanvaUrls(val edit_url: String, val view_url: String)
@Serializable private data class CanvaDesign(val id: String, val urls: CanvaUrls, val title: String? = null)
@Serializable private data class CanvaCreateResponse(val design: CanvaDesign)

@Singleton
class CreativeStudioService @Inject constructor(private val client: HttpClient) {
    suspend fun textToSpeech(apiKey: String, voiceId: String, text: String): ByteArray {
        validateSecret(apiKey, "ElevenLabs key")
        require(voiceId.matches(VOICE_ID_PATTERN)) { "Invalid voice ID." }
        validateText(text, MAX_TTS_TEXT_CHARS, "TTS text")
        val response = client.post("https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=mp3_44100_128") {
            header("xi-api-key", apiKey)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(ElevenSpeechRequest(text))
        }
        check(response.status.value in 200..299) { "ElevenLabs HTTP " + response.status.value }
        return readBoundedBytes(response.bodyAsChannel(), MAX_AUDIO_RESPONSE_BYTES)
    }

    suspend fun music(apiKey: String, prompt: String, lengthMs: Int? = null): ByteArray {
        validateSecret(apiKey, "ElevenLabs key")
        validateText(prompt, MAX_MUSIC_PROMPT_CHARS, "Music prompt")
        require(lengthMs == null || lengthMs in 1_000..300_000) { "Music length is outside the safe range." }
        val response = client.post("https://api.elevenlabs.io/v1/music?output_format=mp3_44100_128") {
            header("xi-api-key", apiKey)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(ElevenMusicRequest(prompt = prompt, music_length_ms = lengthMs))
        }
        check(response.status.value in 200..299) { "ElevenLabs HTTP " + response.status.value }
        return readBoundedBytes(response.bodyAsChannel(), MAX_MUSIC_RESPONSE_BYTES)
    }

    suspend fun createCanvaDesign(accessToken: String, title: String, preset: String = "presentation"): String {
        validateSecret(accessToken, "Canva access token")
        validateText(title, MAX_CANVA_TITLE_CHARS, "Canva title")
        require(preset in setOf("doc", "email", "presentation", "whiteboard")) { "Nieobsługiwany preset Canva." }
        val response = client.post("https://api.canva.com/rest/v1/designs") {
            header(HttpHeaders.Authorization, "Bearer " + accessToken)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(CanvaCreateRequest(design_type = CanvaDesignType("preset", preset), title = title.take(255)))
        }
        check(response.status.value in 200..299) { "Canva HTTP " + response.status.value }
        val payload = readBoundedText(response.bodyAsChannel(), MAX_JSON_RESPONSE_BYTES)
        val editUrl = Json.decodeFromString<CanvaCreateResponse>(payload).design.urls.edit_url
        require(isTrustedHttpsUrl(editUrl, "canva.com")) {
            "Canva returned an invalid design URL."
        }
        return editUrl
    }

    suspend fun generateVideo(apiKey: String, prompt: String): String {
        validateSecret(apiKey, "xAI API key")
        validateText(prompt, MAX_VIDEO_PROMPT_CHARS, "Video prompt")
        val start = client.post("https://api.x.ai/v1/videos/generations") {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(XaiVideoRequest(prompt = prompt))
        }
        check(start.status.value in 200..299) { "xAI HTTP " + start.status.value }
        val startPayload = readBoundedText(start.bodyAsChannel(), MAX_JSON_RESPONSE_BYTES)
        val requestId = Json.decodeFromString<XaiVideoStart>(startPayload).request_id
        require(requestId.matches(REQUEST_ID_PATTERN)) { "xAI returned an invalid request ID." }
        repeat(60) {
            delay(5000)
            val result = client.get("https://api.x.ai/v1/videos/$requestId") {
                header(HttpHeaders.Authorization, "Bearer $apiKey")
            }
            check(result.status.value in 200..299) { "xAI HTTP " + result.status.value }
            val resultPayload = readBoundedText(result.bodyAsChannel(), MAX_JSON_RESPONSE_BYTES)
            val data = Json.decodeFromString<XaiVideoResult>(resultPayload)
            if (data.status == "done") {
                val url = data.video?.url ?: error("xAI nie zwrócił URL filmu.")
                require(url.length <= MAX_MEDIA_URL_CHARS && isTrustedHttpsUrl(url)) {
                    "xAI returned an unsafe media URL."
                }
                return url
            }
            if (data.status == "failed" || data.status == "expired") {
                error("Generowanie filmu zakończone statusem " + data.status + ".")
            }
        }
        error("Przekroczono limit oczekiwania na generowanie filmu.")
    }
    private fun isTrustedHttpsUrl(raw: String, requiredDomain: String? = null): Boolean {
        return runCatching {
            val uri = URI(raw)
            val host = uri.host?.lowercase() ?: return false
            uri.scheme.equals("https", true) && uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port == 443) &&
                (requiredDomain == null || host == requiredDomain || host.endsWith(".$requiredDomain")) &&
                !host.all { it.isDigit() || it == '.' }
        }.getOrDefault(false)
    }

    private fun validateSecret(value: String, label: String) {
        require(value.isNotBlank() && value.length <= MAX_SECRET_CHARS &&
            value.none { it.isISOControl() } &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, MAX_SECRET_CHARS.toLong()
            ) != null) { "$label is invalid." }
    }

    private fun validateText(value: String, maximumChars: Int, label: String) {
        require(value.isNotBlank() && value.length <= maximumChars &&
            com.mojealterego.newgpt.domain.util.Utf8ByteLength.countUpTo(
                value, maximumChars.toLong()
            ) != null) { "$label is invalid or exceeds its size limit." }
    }

    private suspend fun readBoundedBytes(
        channel: ByteReadChannel,
        maximumBytes: Int
    ): ByteArray {
        val output = ByteArrayOutputStream(minOf(16 * 1024, maximumBytes))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = channel.readAvailable(buffer, 0, buffer.size)
            if (count < 0) break
            if (count == 0) {
                kotlinx.coroutines.yield()
                continue
            }
            total += count
            if (total > maximumBytes) {
                channel.cancel()
                throw IllegalStateException("Provider response exceeds the safe size limit.")
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private suspend fun readBoundedText(channel: ByteReadChannel, maximumBytes: Int): String =
        String(readBoundedBytes(channel, maximumBytes), Charsets.UTF_8)

    companion object {
        const val MAX_SECRET_CHARS = 8_192
        const val MAX_TTS_TEXT_CHARS = 16_000
        const val MAX_MUSIC_PROMPT_CHARS = 4_000
        const val MAX_VIDEO_PROMPT_CHARS = 4_000
        const val MAX_CANVA_TITLE_CHARS = 255
        const val MAX_AUDIO_RESPONSE_BYTES = 20 * 1024 * 1024
        const val MAX_MUSIC_RESPONSE_BYTES = 50 * 1024 * 1024
        const val MAX_JSON_RESPONSE_BYTES = 1024 * 1024
        const val MAX_MEDIA_URL_CHARS = 2_048
        private val VOICE_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
        private val REQUEST_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
    }

}
