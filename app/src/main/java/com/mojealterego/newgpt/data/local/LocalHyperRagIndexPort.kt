package com.mojealterego.newgpt.data.local

import com.mojealterego.newgpt.domain.neuromorphic.HyperRagIndexPort
import com.mojealterego.newgpt.domain.neuromorphic.WorkloadCancellation
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class LocalRagIndexPayload(
    val documentId: String,
    val name: String,
    val text: String
)

/** Production local adapter: deterministic document identity and atomic Room-backed upsert. */
@Singleton
class LocalHyperRagIndexPort @Inject constructor(
    private val store: LocalRagStore
) : HyperRagIndexPort {
    private val json = Json { ignoreUnknownKeys = false }

    override suspend fun index(
        scopeId: String,
        epoch: Long,
        payloadUtf8: String,
        cancellation: WorkloadCancellation
    ): String {
        cancellation.throwIfCancelled()
        val payload = try {
            json.decodeFromString<LocalRagIndexPayload>(payloadUtf8)
        } catch (_: SerializationException) {
            throw IllegalArgumentException("Invalid HyperRAG index payload.")
        }
        require(payload.documentId.isNotBlank()) { "Document ID is required." }
        require(payload.name.isNotBlank()) { "Document name is required." }
        require(payload.text.isNotBlank()) { "Document text is required." }
        cancellation.throwIfCancelled()
        val stableId = stableDocumentId(scopeId, epoch, payload.documentId)
        val storedId = store.upsertDocument(stableId, payload.name, payload.text)
        cancellation.throwIfCancelled()
        return "indexed:$storedId"
    }

    private fun stableDocumentId(scopeId: String, epoch: Long, documentId: String): String {
        val canonical = "$scopeId\u0000$epoch\u0000$documentId"
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}
