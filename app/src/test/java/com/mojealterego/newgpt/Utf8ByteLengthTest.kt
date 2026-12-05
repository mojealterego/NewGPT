package com.mojealterego.newgpt

import com.mojealterego.newgpt.domain.util.Utf8ByteLength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Utf8ByteLengthTest {
    @Test
    fun countsAsciiBmpCjkAndSupplementaryCodePoints() {
        assertEquals(4L, Utf8ByteLength.countUpTo("test", 4))
        assertEquals(2L, Utf8ByteLength.countUpTo("é", 2))
        assertEquals(3L, Utf8ByteLength.countUpTo("界", 3))
        assertEquals(4L, Utf8ByteLength.countUpTo("😀", 4))
        assertEquals(10L, Utf8ByteLength.countUpTo("aé界😀", 10))
    }

    @Test
    fun stopsAtFirstBudgetOverflowWithoutFullEncoding() {
        assertNull(Utf8ByteLength.countUpTo("😀".repeat(1_000_000), 16))
        assertTrue(Utf8ByteLength.fits("a".repeat(128), 128))
    }

    @Test
    fun truncatesByUtf8BudgetWithoutSplittingCodePoints() {
        assertEquals("é", Utf8ByteLength.truncateToBytes("é界", 2))
        assertEquals("😀", Utf8ByteLength.truncateToBytes("😀a", 4))
        assertEquals("", Utf8ByteLength.truncateToBytes("\uD800a", 4))
    }

    @Test
    fun truncatesByCodePointWithoutSplittingSupplementaryCharacters() {
        assertEquals("a😀", Utf8ByteLength.truncateToCodePoints("a😀b", 2))
        assertEquals("a", Utf8ByteLength.truncateToCodePoints("a\uD800b", 3))
        assertEquals("", Utf8ByteLength.truncateToCodePoints("abc", 0))
    }

    @Test
    fun rejectsUnpairedSurrogateInsteadOfMiscalculatingEncoding() {
        assertNull(Utf8ByteLength.countUpTo("\uD800", 3))
        assertNull(Utf8ByteLength.countUpTo("\uDC00", 4))
    }
}
