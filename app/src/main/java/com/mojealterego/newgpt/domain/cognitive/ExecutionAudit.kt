package com.mojealterego.newgpt.domain.cognitive

import kotlinx.serialization.Serializable
import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class AuditEvent(
    val id: String = UUID.randomUUID().toString(),
    val executionId: String,
    val actor: String,
    val action: String,
    val capability: String? = null,
    val decision: String,
    val detail: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

@Singleton
class ExecutionAudit @Inject constructor() {
    companion object {
        const val MAX_EVENTS = 2_000
        const val MAX_DETAIL_CHARS = 512
        const val MAX_DETAIL_INPUT_CHARS = 8_192
        const val MAX_ACTOR_CHARS = 128
        const val MAX_ACTION_CHARS = 64
        const val MAX_CAPABILITY_CHARS = 128
        const val MAX_DECISION_CHARS = 64
        const MAX_ID_CHARS = 128
        private val KEYED_SECRET = Regex(
            """(?i)((?:["']?(?:[a-z0-9]+[_-])*(?:token|secret|password|api[_-]?key|authorization)["']?\s*[:=]\s*))(?:(["'])(.*?)\2|((?:Bearer\s+)?[^\s,;}\]]+))"""
        )
        private val BEARER_SECRET = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/-]+=*""")
    }

    private val events = ArrayDeque<AuditEvent>()

    @Synchronized
    fun record(event: AuditEvent) {
        val boundedDetail = Utf8ByteLength.truncateToCodePoints(
            event.detail, MAX_DETAIL_INPUT_CHARS
        )
        val safeDetail = Utf8ByteLength.truncateToCodePoints(
            redact(boundedDetail), MAX_DETAIL_CHARS
        )
        events.addLast(event.copy(
            id = Utf8ByteLength.truncateToCodePoints(event.id, MAX_ID_CHARS),
            executionId = Utf8ByteLength.truncateToCodePoints(event.executionId, MAX_ID_CHARS),
            actor = Utf8ByteLength.truncateToCodePoints(event.actor, MAX_ACTOR_CHARS),
            action = Utf8ByteLength.truncateToCodePoints(event.action, MAX_ACTION_CHARS),
            capability = event.capability?.let {
                Utf8ByteLength.truncateToCodePoints(it, MAX_CAPABILITY_CHARS)
            },
            decision = Utf8ByteLength.truncateToCodePoints(event.decision, MAX_DECISION_CHARS),
            detail = safeDetail,
            timestamp = event.timestamp.coerceAtLeast(0L)
        ))
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    private fun redact(value: String): String {
        val keyed = KEYED_SECRET.replace(value) { match ->
            val quote = match.groupValues[2]
            if (quote.isNotEmpty()) match.groupValues[1] + quote + "[REDACTED]" + quote
            else match.groupValues[1] + "[REDACTED]"
        }
        return BEARER_SECRET.replace(keyed, "Bearer [REDACTED]")
    }

    @Synchronized
    fun recent(limit: Int = 100): List<AuditEvent> =
        events.takeLast(limit.coerceIn(1, 500))
}
