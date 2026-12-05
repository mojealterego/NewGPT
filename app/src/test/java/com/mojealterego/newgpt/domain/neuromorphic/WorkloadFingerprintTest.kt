package com.mojealterego.newgpt.domain.neuromorphic

import org.junit.Assert.assertNotEquals
import org.junit.Test

class WorkloadFingerprintTest {
    @Test
    fun lengthPrefixPreventsDelimiterAmbiguity() {
        val left = WorkloadFingerprint.sha256("first\u0000second", "third")
        val right = WorkloadFingerprint.sha256("first", "second\u0000third")
        assertNotEquals(left, right)
    }

    @Test
    fun rejectsMalformedUtf16AndOversizedFields() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            WorkloadFingerprint.sha256("bad\uD800")
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            WorkloadFingerprint.sha256("x".repeat(WorkloadRequest.MAX_INPUT_BYTES + 1))
        }
    }
}
