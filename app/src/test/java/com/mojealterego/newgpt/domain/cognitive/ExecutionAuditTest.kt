package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionAuditTest {
    @Test
    fun detailRedactsSecretsAndBoundsAllRetainedFields() {
        val audit = ExecutionAudit()
        audit.record(AuditEvent(
            executionId = "e".repeat(300),
            actor = "a".repeat(300),
            action = "x".repeat(100),
            capability = "c".repeat(300),
            decision = "d".repeat(100),
            detail = "token=alpha-secret password=\"private phrase\" authorization: Bearer auth-secret Bearer eyJhbGciOiJIUzI1NiJ9 " + "z".repeat(1_000),
            timestamp = -1L
        ))
        val event = audit.recent().single()
        assertFalse(event.detail.contains("alpha-secret"))
        assertFalse(event.detail.contains("private phrase"))
        assertFalse(event.detail.contains("auth-secret"))
        assertFalse(event.detail.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(event.detail.contains("[REDACTED]"))
        assertEquals(ExecutionAudit.MAX_ID_CHARS, event.executionId.length)
        assertEquals(ExecutionAudit.MAX_ACTOR_CHARS, event.actor.length)
        assertEquals(ExecutionAudit.MAX_ACTION_CHARS, event.action.length)
        assertEquals(ExecutionAudit.MAX_CAPABILITY_CHARS, event.capability?.length)
        assertEquals(ExecutionAudit.MAX_DECISION_CHARS, event.decision.length)
        assertTrue(event.detail.length <= ExecutionAudit.MAX_DETAIL_CHARS)
        assertEquals(0L, event.timestamp)
    }

    @Test
    fun redactionScansOnlyBoundedRawDetail() {
        val audit = ExecutionAudit()
        val oversized = "x".repeat(ExecutionAudit.MAX_DETAIL_INPUT_CHARS) + " password=tail-secret"
        audit.record(AuditEvent(
            executionId = "bounded",
            actor = "test",
            action = "record",
            decision = "OK",
            detail = oversized
        ))
        val detail = audit.recent().single().detail
        assertTrue(detail.length <= ExecutionAudit.MAX_DETAIL_CHARS)
        assertFalse(detail.contains("tail-secret"))
    }

    @Test
    fun eventRingRetainsOnlyNewestBoundedWindow() {
        val audit = ExecutionAudit()
        repeat(ExecutionAudit.MAX_EVENTS + 1) { index ->
            audit.record(AuditEvent(
                executionId = "event-$index",
                actor = "test",
                action = "record",
                decision = "OK"
            ))
        }
        val events = audit.recent(10_000)
        assertEquals(500, events.size) // public snapshot intentionally has a smaller read cap
        assertEquals("event-1501", events.first().executionId)
        assertEquals("event-2000", events.last().executionId)
    }
}
