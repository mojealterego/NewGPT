package com.mojealterego.newgpt.domain.cognitive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticIndexTest {
    @Test
    fun upsertAndSearchRetainTermsWithinBoundedDocument() {
        val index = SemanticIndex()
        val document = "prefix " + "filler ".repeat(1_500) + "distinctiveconcept at the end"
        index.upsert("doc-1", document)
        val hits = index.search("distinctiveconcept")
        assertEquals(1, hits.size)
        assertTrue(hits.single().text.endsWith("distinctiveconcept at the end"))
    }

    @Test
    fun repeatedUpsertReplacesEntryAndMaintainsByteAccounting() {
        val index = SemanticIndex()
        index.upsert("same-id", "old content with keyword")
        val oldBytes = index.retainedTextBytes()
        index.upsert("same-id", "new content with keyword")
        assertEquals(1, index.size())
        assertTrue(index.retainedTextBytes() < oldBytes + 100)
        assertFalse(index.search("old content").isNotEmpty())
        assertTrue(index.search("new content").isNotEmpty())
    }

    @Test
    fun entryCountAndQueryTermsAreBounded() {
        val index = SemanticIndex()
        repeat(SemanticIndex.MAX_ENTRIES + 1) { position ->
            index.upsert("entry-$position", "uniquevalue$position stabletoken")
        }
        assertEquals(SemanticIndex.MAX_ENTRIES, index.size())
        assertFalse(index.search("uniquevalue0").isNotEmpty())
        assertTrue(index.search("stabletoken", Int.MAX_VALUE).size <= SemanticIndex.MAX_RESULTS)
        val hostile = "stabletoken " + ("distinctterm ".repeat(10_000))
        assertTrue(index.search(hostile).isNotEmpty())
    }

    @Test
    fun malformedTextIsClippedWithoutPersistingUnpairedSurrogate() {
        val index = SemanticIndex()
        index.upsert("unicode", "validword " + "\uD800" + "badtail")
        val result = index.search("validword").single().text
        assertFalse(result.any { Character.isSurrogate(it) })
    }

    @Test
    fun invalidIdsAndOversizedInputAreRejectedOrClipped() {
        val index = SemanticIndex()
        try {
            index.upsert("bad id", "content")
            throw AssertionError("Invalid ID should be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
        index.upsert("large", "a".repeat(SemanticIndex.MAX_ENTRY_CHARS + 100))
        assertTrue(index.search("aaaa").isNotEmpty())
    }
}
