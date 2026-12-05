package com.mojealterego.newgpt.domain.cognitive

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EvidenceLedger @Inject constructor() {
    private val items = ArrayDeque<EvidenceItem>()

    @Synchronized
    fun record(
        type: EvidenceType,
        statement: String,
        source: String? = null,
        confidence: Float = 0.5f
    ): EvidenceItem {
        val safeStatement = Utf8ByteLength.truncateToCodePoints(statement, MAX_STATEMENT_CHARS).trim()
        require(safeStatement.isNotBlank()) { "Evidence statement must not be blank." }
        val safeSource = source?.let {
            Utf8ByteLength.truncateToCodePoints(it, MAX_SOURCE_CHARS).trim()
                .takeIf(String::isNotBlank)
        }
        val safeConfidence = if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0.5f
        val item = EvidenceItem(
            id = UUID.randomUUID().toString(),
            type = type,
            statement = safeStatement,
            source = safeSource,
            confidence = safeConfidence
        )
        items.addLast(item)
        while (items.size > MAX_ITEMS) items.removeFirst()
        return item
    }

    @Synchronized
    fun snapshot(): List<EvidenceItem> = items.toList()

    @Synchronized
    fun clear() = items.clear()

    companion object {
        const val MAX_ITEMS = 2_000
        const val MAX_STATEMENT_CHARS = 8_000
        const val MAX_SOURCE_CHARS = 512
    }
}
