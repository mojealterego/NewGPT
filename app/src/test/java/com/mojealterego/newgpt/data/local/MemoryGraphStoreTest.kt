package com.mojealterego.newgpt.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MemoryGraphStoreTest {
    private lateinit var context: Context
    private lateinit var store: MemoryGraphStore
    private lateinit var stateFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "memory").deleteRecursively()
        store = MemoryGraphStore(context)
        stateFile = File(context.filesDir, "memory/memory_graph.json")
    }

    @Test
    fun concurrentWritesPreserveAllRecordsAndGraphReferences() = runBlocking {
        coroutineScope {
            (0 until 10).map { index ->
                async(Dispatchers.IO) { store.remember("working", "memory record $index with unique lamp") }
            }.awaitAll()
        }
        val graph = store.graph()
        val records = store.retrieve("lamp", limit = 12)
        assertEquals(10, store.retrieve("memory record", limit = 12).size)
        assertEquals(10, graph.nodes.count { it.id.startsWith("memory:") })
        assertTrue(graph.nodes.isNotEmpty())
        val ids = graph.nodes.map { it.id }.toSet()
        assertTrue(graph.edges.all { it.from in ids && it.to in ids })
        assertEquals(10, records.size)
    }

    @Test
    fun persistentRecordTruncationNeverSplitsSurrogatePairs() = runBlocking {
        val rocket = String(Character.toChars(0x1F680))
        store.rememberPermanent("x".repeat(MemoryGraphStore.MAX_RECORD_CHARS - 1) + rocket + "tail")
        val stored = store.retrieve("x".repeat(4), limit = 12).single().text
        assertTrue(stored.endsWith(rocket))
        assertTrue(stored.codePoints().toArray().isNotEmpty())
        var index = 0
        while (index < stored.length) {
            val current = stored[index]
            if (Character.isHighSurrogate(current)) {
                assertTrue(index + 1 < stored.length)
                assertTrue(Character.isLowSurrogate(stored[index + 1]))
                index += 2
            } else {
                assertFalse(Character.isLowSurrogate(current))
                index++
            }
        }
    }

    @Test
    fun tokenizerKeepsShortWordsContainingExcludedRegexCharacters() = runBlocking {
        store.rememberPermanent("lamp")
        assertEquals("lamp", store.retrieve("lamp").single().text)
    }

    @Test
    fun retrievalBoundsAdversarialQueryTokenization() = runBlocking {
        store.rememberPermanent("lamp query budget sentinel")
        val hostileQuery = "lamp " + ("distinctword ".repeat(20_000))
        assertEquals("lamp query budget sentinel", store.retrieve(hostileQuery, limit = 12).single().text)
    }

    @Test
    fun corruptGraphIsReportedWithoutReplacingOriginalBytes() = runBlocking {
        stateFile.parentFile?.mkdirs()
        val corrupt = "{broken graph json".toByteArray(Charsets.UTF_8)
        stateFile.writeBytes(corrupt)
        try {
            store.remember("working", "new record")
            throw AssertionError("Corrupt graph was overwritten.")
        } catch (_: MemoryPersistenceException) {
            assertArrayEquals(corrupt, stateFile.readBytes())
        }
    }

    @Test
    fun clearWorkingRemovesWorkingRecordsAndDanglingEdges() = runBlocking {
        store.rememberWorking("ephemeral retrieval marker")
        store.rememberPermanent("stable retrieval marker")
        store.clearWorking()

        assertTrue(store.retrieve("ephemeral", limit = 12).isEmpty())
        assertEquals("stable retrieval marker", store.retrieve("stable", limit = 12).single().text)
        val graph = store.graph()
        val ids = graph.nodes.map { it.id }.toSet()
        assertTrue(graph.edges.all { it.from in ids && it.to in ids })
        assertFalse(graph.nodes.any { it.label.contains("ephemeral", ignoreCase = true) })
    }

    @Test
    fun clearAllDeletesAtomicFileBackupToo() = runBlocking {
        store.rememberPermanent("persisted memory")
        stateFile.parentFile?.mkdirs()
        File(stateFile.path + ".bak").writeText("backup")
        store.clearAll()
        assertFalse(stateFile.exists())
        assertFalse(File(stateFile.path + ".bak").exists())
        assertTrue(store.graph().nodes.isEmpty())
    }
}
