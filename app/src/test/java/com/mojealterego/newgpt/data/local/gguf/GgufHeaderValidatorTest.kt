package com.mojealterego.newgpt.data.local.gguf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufHeaderValidatorTest {
    private fun header(): ByteArray = ByteArray(GgufHeaderValidator.HEADER_BYTES).apply {
        this[0] = 0x47
        this[1] = 0x47
        this[2] = 0x55
        this[3] = 0x46
        this[4] = 3
        this[8] = 1
    }

    @Test
    fun acceptsKnownVersionWithBoundedTensorCount() {
        assertTrue(GgufHeaderValidator.isValid(header()))
    }

    @Test
    fun rejectsBadMagicVersionAndOversizedUnsignedCounts() {
        val badMagic = header().also { it[0] = 0 }
        assertFalse(GgufHeaderValidator.isValid(badMagic))
        val badVersion = header().also { it[4] = 9 }
        assertFalse(GgufHeaderValidator.isValid(badVersion))
        val hugeTensorCount = header().also { it[8] = 0x41; it[9] = 0x42; it[10] = 0x0f }
        assertFalse(GgufHeaderValidator.isValid(hugeTensorCount))
        assertFalse(GgufHeaderValidator.isValid(ByteArray(4)))
    }
}
