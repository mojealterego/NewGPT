package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.data.local.BitemporalMemoryStore
import com.mojealterego.newgpt.data.local.LocalRagStore
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import javax.inject.Inject
import javax.inject.Singleton

data class RagHit(
    val text: String,
    val source: String,
    val score: Float,
    val temporal: Boolean
)

@Singleton
class HybridRagEngine @Inject constructor(
    private val documents: LocalRagStore,
    private val memory: BitemporalMemoryStore
) {
    suspend fun search(
        query: String,
        temporalAt: Long? = null,
        topK: Int = 8,
        includeDocuments: Boolean = true,
        includeMemory: Boolean = true
    ): List<RagHit> {
        require(topK in 1..MAX_TOP_K) { "RAG topK must be 1..$MAX_TOP_K." }
        require(temporalAt == null || temporalAt >= 0L) { "RAG temporal timestamp must be non-negative." }
        val safeQuery = Utf8ByteLength.truncateToCodePoints(query, MAX_QUERY_CHARS).trim()
        require(safeQuery.isNotBlank() &&
            Utf8ByteLength.countUpTo(safeQuery, MAX_QUERY_BYTES.toLong()) != null) {
            "RAG query is blank, malformed or oversized."
        }

        if (!includeDocuments && !includeMemory) return emptyList()
        val documentHits = if (includeDocuments) documents.retrieve(safeQuery, topK)
            .take(topK)
            .mapIndexed { index, doc ->
                RagHit(
                    text = Utf8ByteLength.truncateToCodePoints(doc.text, MAX_HIT_CHARS),
                    source = Utf8ByteLength.truncateToCodePoints(doc.name, MAX_SOURCE_CHARS),
                    score = DOCUMENT_SCORE_BASE / (index + 1),
                    temporal = false
                )
            } else emptyList()

        val memoryHits = if (includeMemory) memory.query(
            query = safeQuery,
            atValidTime = temporalAt,
            atRecordedTime = temporalAt,
            limit = topK
        ).take(topK).map { item ->
            val confidence = if (item.confidence.isFinite()) item.confidence.coerceIn(0f, 1f) else 0f
            val importance = if (item.importance.isFinite()) item.importance.coerceIn(0f, 1f) else 0f
            RagHit(
                text = Utf8ByteLength.truncateToCodePoints(item.content, MAX_HIT_CHARS),
                source = Utf8ByteLength.truncateToCodePoints(item.source, MAX_SOURCE_CHARS),
                score = (MEMORY_CONFIDENCE_WEIGHT * confidence +
                    MEMORY_IMPORTANCE_WEIGHT * importance).coerceIn(0f, 1f),
                temporal = temporalAt != null
            )
        } else emptyList()

        return (documentHits + memoryHits)
            .sortedByDescending { it.score }
            .distinctBy { it.source to it.text }
            .take(topK)
    }

    companion object {
        const val MAX_TOP_K = 20
        const val MAX_QUERY_CHARS = 4_096
        const val MAX_QUERY_BYTES = 16 * 1024
        const val MAX_HIT_CHARS = 8_192
        const val MAX_SOURCE_CHARS = 512
        private const val DOCUMENT_SCORE_BASE = 0.6f
        private const val MEMORY_CONFIDENCE_WEIGHT = 0.6f
        private const val MEMORY_IMPORTANCE_WEIGHT = 0.4f
    }
}
